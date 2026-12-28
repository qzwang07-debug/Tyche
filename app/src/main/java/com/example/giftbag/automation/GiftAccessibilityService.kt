package com.example.giftbag.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.example.giftbag.capture.FloatingTriggerService
import com.example.giftbag.data.GiftBagRepository
import com.example.giftbag.launcher.DouyinLauncher
import com.example.giftbag.scheduler.GiftScheduler
import com.example.giftbag.scheduler.JumpProtectionStore
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

sealed class AccessibilityShotResult {
    data class Success(val bitmap: Bitmap) : AccessibilityShotResult()
    data object RateLimited : AccessibilityShotResult()
    data object NoAccess : AccessibilityShotResult()
    data class Failed(val errorCode: Int) : AccessibilityShotResult()
}

/**
 * Strictly-scoped AccessibilityService used ONLY when the user actively triggers
 * a quick capture with auto-share-link enabled:
 *   1) Dismiss the super gift bag sheet
 *   2) Tap the Share arrow button
 *   3) Locate and tap "分享链接" / "复制链接" / "复制口令"
 *
 * NEVER searches for or clicks any gift bag participation, comment, or follow button.
 */
class GiftAccessibilityService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val endedProbeDebounceRunnable = Runnable { runEndedBroadcastProbe() }
    private val scheduledEndedProbes = mutableListOf<Runnable>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        if (DouyinLauncher.activeEndedCheckUrl() != null) {
            scheduleEndedStreamCheck()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Completely idle unless within post-jump check window after DouyinLauncher.open
        if (DouyinLauncher.activeEndedCheckUrl() == null) return
        mainHandler.removeCallbacks(endedProbeDebounceRunnable)
        mainHandler.postDelayed(endedProbeDebounceRunnable, ENDED_DEBOUNCE_MS)
    }

    fun scheduleEndedStreamCheck() {
        mainHandler.post {
            cancelScheduledEndedChecksLocked()
            val checkpointsMs = longArrayOf(900L, 1900L, 3400L, 5500L, 8500L, 12_000L)
            for (delayMs in checkpointsMs) {
                val task = Runnable { runEndedBroadcastProbe() }
                scheduledEndedProbes += task
                mainHandler.postDelayed(task, delayMs)
            }
        }
    }

    private fun cancelScheduledEndedChecksLocked() {
        mainHandler.removeCallbacks(endedProbeDebounceRunnable)
        for (task in scheduledEndedProbes) {
            mainHandler.removeCallbacks(task)
        }
        scheduledEndedProbes.clear()
    }

    private fun runEndedBroadcastProbe() {
        val pendingUrl = DouyinLauncher.activeEndedCheckUrl()
        if (pendingUrl == null) {
            cancelScheduledEndedChecksLocked()
            return
        }
        if (!isLiveBroadcastEndedOnScreen()) return

        DouyinLauncher.clearEndedCheck()
        cancelScheduledEndedChecksLocked()
        val expiredRoom = runCatching {
            GiftBagRepository.getInstance(applicationContext).markRoomLinkExpiredByUrl(pendingUrl)
        }.getOrNull() ?: return

        runCatching {
            JumpProtectionStore.clearIfRoom(applicationContext, expiredRoom.id)
            GiftScheduler.scheduleNext(applicationContext)
        }

        if (Settings.canDrawOverlays(applicationContext)) {
            FloatingTriggerService.showAlertBanner(
                context = applicationContext,
                title = "直播链接已失效",
                subtitle = "${expiredRoom.name} · 直播已结束，下次采集将自动更新",
                jumpUrl = null,
            )
        } else {
            Toast.makeText(
                applicationContext,
                "检测到「${expiredRoom.name}」直播已结束，已标记为已失效",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun isLiveBroadcastEndedOnScreen(): Boolean {
        val (_, screenH) = screenDimensions()
        val maxHeaderTop = (screenH * 0.62f).toInt()
        val rect = Rect()
        return douyinRoots().any { root ->
            findFirstNode(root) { node ->
                val textMatched = matchesEndedBroadcastLabel(node.text?.toString())
                val descMatched = matchesEndedBroadcastLabel(node.contentDescription?.toString())
                if (!textMatched && !descMatched) return@findFirstNode false
                node.getBoundsInScreen(rect)
                rect.isEmpty || rect.top < maxHeaderTop
            } != null
        }
    }

    override fun onInterrupt() {
        // No continuous work to interrupt.
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        mainHandler.post { cancelScheduledEndedChecksLocked() }
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cancelScheduledEndedChecksLocked()
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun isShareSheetOpen(): Boolean {
        val keywords = listOf("分享给", "分享链接", "保存图片", "复制链接")
        return douyinRoots().any { root ->
            findFirstNode(root) { node ->
                val text = node.text?.toString()?.trim().orEmpty()
                keywords.any { kw -> text == kw || text.contains(kw) }
            } != null
        }
    }

    /**
     * Detects Douyin's post-share confirmation toast/sheet ("链接已复制成功，去粘贴分享" / "链接复制成功")
     * so we keep Douyin in foreground until its async UrlShorter write finishes, avoiding premature
     * focus takeover by ClipboardBridgeActivity.
     */
    fun isShareCopyConfirmed(): Boolean {
        val keywords = listOf("链接已复制成功", "链接复制成功", "去粘贴分享", "已复制链接", "复制成功")
        return douyinRoots().any { root ->
            findFirstNode(root) { node ->
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                keywords.any { kw -> text.contains(kw) || desc.contains(kw) }
            } != null
        }
    }

    /**
     * Reads the live streamer/room title directly from Douyin's Accessibility tree in 0ms
     * (top-left header band), avoiding an extra header-strip OCR call whenever available.
     */
    fun readLiveRoomHeaderName(): String? {
        val (screenW, screenH) = screenDimensions()
        val rect = Rect()
        val maxY = (screenH * 0.102f).toInt()
        val minY = (screenH * 0.052f).toInt()
        val minX = (screenW * 0.09f).toInt()
        val maxX = (screenW * 0.28f).toInt()
        val ignoreWords = listOf(
            "关注", "已关注", "粉丝团", "在线", "人气", "小时榜", "点赞",
            "本场点赞", "推荐", "直播", "购物", "关闭", "分享", "超级福袋",
            "抖音旗舰", "服务保障", "带货总榜", "官方自营", "抖音商城",
        )
        val ignoreSubstrings = listOf(
            "好评率", "人搜过", "无理由退货", "加购过", "人已买", "万人", "推荐榜", "配件榜",
            "狂欢季", "年终狂欢", "新年焕新", "年货节", "人气榜", "纸品榜",
        )
        var best: String? = null
        var bestScore = -1
        for (root in douyinRoots()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 220) {
                val node = queue.removeFirst()
                visited += 1
                val raw = node.text?.toString()?.trim().orEmpty()
                if (raw.length in 2..28) {
                    node.getBoundsInScreen(rect)
                    if (!rect.isEmpty && rect.centerY() in minY..maxY && rect.left in minX..maxX) {
                        val cleaned = raw.replace("\n", " ").trim()
                        val isPureNumberOrStat = cleaned.matches(Regex("^[0-9.,万wW+%:：\\s人]+$"))
                        val isIgnored = ignoreWords.any { cleaned == it || cleaned.startsWith("本场") || cleaned.endsWith("赞") } ||
                            ignoreSubstrings.any { cleaned.contains(it) }
                        if (!isPureNumberOrStat && !isIgnored) {
                            val score = (if (rect.centerY() < (screenH * 0.095f).toInt()) 40 else 15) +
                                (if (cleaned.length in 3..18) 20 else 5)
                            if (score > bestScore) {
                                bestScore = score
                                best = cleaned
                            }
                        }
                    }
                }
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    queue.add(child)
                }
            }
        }
        return best
    }

    fun isSuperGiftSheetOpenByNode(): Boolean {
        return douyinRoots().any { root ->
            findFirstNode(root) { node ->
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val resId = node.viewIdResourceName.orEmpty()
                resId.endsWith(":id/bf9") ||
                    (node.isClickable && desc == "关闭") ||
                    text.contains("超级福袋") ||
                    text.contains("后开奖")
            } != null
        }
    }

    fun dismissSuperGiftSheet(): Boolean {
        for (root in douyinRoots()) {
            val closeNode = findFirstNode(root) { node ->
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val resId = node.viewIdResourceName.orEmpty()
                node.isClickable && (desc == "关闭" || resId.endsWith(":id/bf9"))
            }
            if (closeNode != null && clickNodeOrParent(closeNode)) {
                return true
            }
        }
        // Tap neutral upper video backdrop (never hits gift bag buttons)
        return tapNormalizedPoint(0.50f, 0.25f)
    }

    fun pressBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun lockScreenNow(): Boolean = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)

    fun tapShareButton(): Boolean {
        if (isShareSheetOpen()) return true
        val (screenW, screenH) = screenDimensions()
        val rect = Rect()
        for (root in douyinRoots()) {
            val shareNode = findFirstNode(root) { node ->
                val label = "${node.text?.toString().orEmpty()} ${node.contentDescription?.toString().orEmpty()}"
                if (!label.contains("分享") && !label.contains("转发")) return@findFirstNode false
                node.getBoundsInScreen(rect)
                rect.top >= (screenH * 0.78f).toInt() && rect.left >= (screenW * 0.70f).toInt()
            }
            if (shareNode != null && clickNodeOrParent(shareNode)) {
                return true
            }
        }
        // Fallback: bottom-right Share arrow on Douyin live screen (verified on 1440x3200)
        return tapNormalizedPoint(0.925f, 0.940f)
    }

    /**
     * Locates and taps the live share-link action in Douyin's bottom share sheet.
     * Verified on live Xiaomi Android 17 dump (`share_page_now.xml`):
     *   - container: id="com.ss.android.ugc.aweme:id/da", bounds=[593,2253][879,2584]
     *   - label child: id="com.ss.android.ugc.aweme:id/n_l", text="分享链接", bounds=[593,2509][879,2569]
     */
    fun tapShareLinkByNode(): Boolean {
        val (_, screenH) = screenDimensions()
        val minCenterY = (screenH * 0.50f).toInt()
        val priorityLabels = listOf("分享链接", "复制链接", "复制口令")

        for (targetLabel in priorityLabels) {
            for (root in douyinRoots()) {
                val rect = Rect()
                val target = findFirstNode(root) { node ->
                    val text = node.text?.toString()?.trim().orEmpty()
                    val desc = node.contentDescription?.toString()?.trim().orEmpty()
                    val matched = text == targetLabel || desc == targetLabel ||
                        text.contains(targetLabel) || desc.contains(targetLabel)
                    if (!matched) return@findFirstNode false
                    node.getBoundsInScreen(rect)
                    rect.centerY() >= minCenterY
                } ?: continue

                if (clickNodeOrParent(target)) return true

                val tapBounds = clickableParentBounds(target) ?: Rect().also { target.getBoundsInScreen(it) }
                if (!tapBounds.isEmpty && tapScreenPoint(tapBounds.exactCenterX(), tapBounds.exactCenterY())) {
                    return true
                }
            }
        }
        return false
    }

    fun tapSecondaryCopyIfPresent(): Boolean {
        if (isShareCopyConfirmed()) return false
        val copyLabels = listOf("复制链接", "复制口令")
        for (targetLabel in copyLabels) {
            for (root in douyinRoots()) {
                val target = findFirstNode(root) { node ->
                    val text = node.text?.toString()?.trim().orEmpty()
                    val desc = node.contentDescription?.toString()?.trim().orEmpty()
                    text == targetLabel || desc == targetLabel ||
                        text.contains(targetLabel) || desc.contains(targetLabel)
                } ?: continue

                if (clickNodeOrParent(target)) return true
                val tapBounds = clickableParentBounds(target) ?: Rect().also { target.getBoundsInScreen(it) }
                if (!tapBounds.isEmpty && tapScreenPoint(tapBounds.exactCenterX(), tapBounds.exactCenterY())) {
                    return true
                }
            }
        }
        return false
    }

    fun swipeShareSheetLeft(): Boolean {
        val (w, h) = screenDimensions()
        // Swipe row 1 of share sheet action grid where 「分享链接」 resides (y ≈ 0.755)
        val path = Path().apply {
            moveTo(w * 0.86f, h * 0.755f)
            lineTo(w * 0.16f, h * 0.755f)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 280L)
        return dispatchBlocking(GestureDescription.Builder().addStroke(stroke).build())
    }

    fun tapNormalizedPoint(nx: Float, ny: Float): Boolean {
        val (w, h) = screenDimensions()
        val x = (nx.coerceIn(0.01f, 0.99f) * w)
        val y = (ny.coerceIn(0.01f, 0.99f) * h)
        return tapScreenPoint(x, y)
    }

    /**
     * Captures a single downsampled software ARGB_8888 bitmap via Android 11+ official
     * AccessibilityService.takeScreenshot API (zero MediaProjection consent popup).
     */
    fun captureScreenBlocking(executor: Executor): AccessibilityShotResult {
        val latch = CountDownLatch(1)
        var outcome: AccessibilityShotResult = AccessibilityShotResult.Failed(-1)

        runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                executor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val buffer = screenshot.hardwareBuffer
                        try {
                            val hwBitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                            if (hwBitmap == null) {
                                outcome = AccessibilityShotResult.Failed(-2)
                                return
                            }
                            val softBitmap = try {
                                hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                            } finally {
                                hwBitmap.recycle()
                            }
                            if (softBitmap == null) {
                                outcome = AccessibilityShotResult.Failed(-3)
                                return
                            }
                            val shortSide = minOf(softBitmap.width, softBitmap.height)
                            val finalBitmap = if (shortSide > TARGET_SHOT_SHORT_SIDE) {
                                val scale = TARGET_SHOT_SHORT_SIDE.toFloat() / shortSide.toFloat()
                                val outW = (softBitmap.width * scale).roundToInt().coerceAtLeast(360)
                                val outH = (softBitmap.height * scale).roundToInt().coerceAtLeast(640)
                                val scaled = Bitmap.createScaledBitmap(softBitmap, outW, outH, true)
                                if (scaled !== softBitmap) softBitmap.recycle()
                                scaled
                            } else {
                                softBitmap
                            }
                            outcome = AccessibilityShotResult.Success(finalBitmap)
                        } catch (_: Throwable) {
                            outcome = AccessibilityShotResult.Failed(-4)
                        } finally {
                            buffer.close()
                            latch.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        outcome = when (errorCode) {
                            ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> AccessibilityShotResult.RateLimited
                            ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> AccessibilityShotResult.NoAccess
                            else -> AccessibilityShotResult.Failed(errorCode)
                        }
                        latch.countDown()
                    }
                },
            )
        }.onFailure {
            outcome = AccessibilityShotResult.Failed(-5)
            latch.countDown()
        }

        latch.await(3000L, TimeUnit.MILLISECONDS)
        return outcome
    }

    private fun douyinRoots(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        val windowList = runCatching { windows }.getOrNull().orEmpty()
            .sortedByDescending { it.layer }
        for (window in windowList) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg == DOUYIN_PACKAGE) {
                roots += root
            }
        }
        val active = rootInActiveWindow
        if (active != null && active.packageName?.toString() == DOUYIN_PACKAGE) {
            if (roots.none { it.windowId == active.windowId }) {
                roots += active
            }
        }
        return roots
    }

    private fun tapScreenPoint(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        return dispatchBlocking(GestureDescription.Builder().addStroke(stroke).build())
    }

    private fun dispatchBlocking(gesture: GestureDescription): Boolean {
        val latch = CountDownLatch(1)
        var completed = false
        val accepted = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    completed = true
                    latch.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    latch.countDown()
                }
            },
            null,
        )
        if (!accepted) return false
        latch.await(900L, TimeUnit.MILLISECONDS)
        return completed
    }

    private fun screenDimensions(): Pair<Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        val bounds = wm?.currentWindowMetrics?.bounds
        return if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
            bounds.width() to bounds.height()
        } else {
            resources.displayMetrics.widthPixels to resources.displayMetrics.heightPixels
        }
    }

    private fun clickableParentBounds(node: AccessibilityNodeInfo): Rect? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        val rect = Rect()
        while (current != null && depth < 5) {
            if (current.isClickable) {
                current.getBoundsInScreen(rect)
                if (!rect.isEmpty) return rect
            }
            current = current.parent
            depth += 1
        }
        return null
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            current = current.parent
            depth += 1
        }
        return false
    }

    private fun findFirstNode(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 500) {
            val node = queue.removeFirst()
            visited += 1
            if (predicate(node)) return node
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                queue.add(child)
            }
        }
        return null
    }

    companion object {
        private const val DOUYIN_PACKAGE = "com.ss.android.ugc.aweme"
        private const val TARGET_SHOT_SHORT_SIDE = 720
        private const val ENDED_DEBOUNCE_MS = 280L
        private val ENDED_KEYWORDS = listOf(
            "直播已结束",
            "主播已下播",
            "本场直播已结束",
            "该场直播已结束",
            "直播结束了",
        )

        internal fun matchesEndedBroadcastLabel(raw: String?): Boolean {
            val cleaned = raw?.replace("\uFEFF", "")?.trim().orEmpty()
            if (cleaned.length !in 4..24) return false
            return ENDED_KEYWORDS.any { kw -> cleaned.contains(kw) }
        }

        @Volatile
        var instance: GiftAccessibilityService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            val expected = ComponentName(context, GiftAccessibilityService::class.java).flattenToString()
            return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }
}
