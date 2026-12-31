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
import com.example.giftbag.data.NormalizedRect
import com.example.giftbag.launcher.DouyinLauncher
import com.example.giftbag.ocr.CountdownParser
import com.example.giftbag.ocr.DouyinVisualLocator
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
        FloatingTriggerService.notifyAccessibilityServiceChanged()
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

    fun isDouyinInForeground(): Boolean = douyinRoots().isNotEmpty()

    /**
     * True only when Douyin is foreground AND an actual live room is on screen (not home feed /
     * 推荐 / SplashActivity tab host). Used to keep loop-patrol auto-AFK off non-live pages.
     */
    fun isDouyinLiveRoomOnScreen(): Boolean {
        if (!isDouyinInForeground()) return false
        if (runCatching { isSuperGiftSheetOpenByNode() }.getOrDefault(false)) return true
        val (_, screenH) = screenDimensions()
        if (screenH <= 0) return false
        val minInputY = (screenH * 0.84f).toInt()
        val rect = Rect()
        val hasLiveCommentInput = douyinRoots().any { root ->
            findFirstNode(root) { node ->
                val text = node.text?.toString()?.replace("\uFEFF", "")?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.replace("\uFEFF", "")?.trim().orEmpty()
                if (!text.startsWith("说点什么") && !desc.startsWith("说点什么")) {
                    return@findFirstNode false
                }
                node.getBoundsInScreen(rect)
                !rect.isEmpty && rect.centerY() >= minInputY
            } != null
        }
        if (hasLiveCommentInput) return true
        // Fallback if a transient panel covers the comment box: top-left header reads like a room name.
        return runCatching { readLiveRoomHeaderName() != null }.getOrDefault(false)
    }

    fun isLiveBroadcastEndedOnScreen(): Boolean {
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

    /**
     * Strictly READ-ONLY 0-flash detection of Douyin's outer top-left gift-bag badge
     * from the Accessibility node tree (for OLED AFK patrol without removing black overlay).
     * NEVER clicks or interacts with any gift-bag node.
     */
    fun detectOuterGiftBagByNode(): Boolean {
        if (isSuperGiftSheetOpenByNode()) return false
        val (screenW, screenH) = screenDimensions()
        if (screenW <= 0 || screenH <= 0) return false
        val minY = (screenH * 0.112f).toInt()
        val maxY = (screenH * 0.36f).toInt()
        val maxX = (screenW * 0.62f).toInt()
        val maxBadgeW = (screenW * 0.45f).toInt()
        val maxBadgeH = (screenH * 0.16f).toInt()
        val rect = Rect()
        return douyinRoots().any { root ->
            findFirstNode(root) { node ->
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                if (text.isEmpty() && desc.isEmpty()) return@findFirstNode false
                node.getBoundsInScreen(rect)
                if (rect.isEmpty ||
                    rect.centerY() !in minY..maxY ||
                    rect.centerX() > maxX ||
                    rect.width() > maxBadgeW ||
                    rect.height() > maxBadgeH
                ) {
                    return@findFirstNode false
                }
                val combined = "$text $desc".trim()
                if (DouyinVisualLocator.matchesOuterGiftBadgeLabel(text) ||
                    DouyinVisualLocator.matchesOuterGiftBadgeLabel(desc)
                ) {
                    // Reject settling/dying countdowns (< 15s) on the same badge node
                    val parsed = CountdownParser.parse(combined)
                    if (parsed.isNotEmpty()) {
                        return@findFirstNode parsed.any { it.seconds >= DouyinVisualLocator.MIN_FRESH_OUTER_BADGE_SECONDS }
                    }
                    return@findFirstNode true
                }
                // 「待参与」 / 「已参与」 bottom pill on outer gift icon (compact top-left badge strip)
                if ((DouyinVisualLocator.matchesPendingParticipationLabel(combined) ||
                        DouyinVisualLocator.matchesParticipatedOuterPill(combined)) &&
                    rect.centerX() <= screenW * 0.35f &&
                    rect.width() <= screenW * 0.20f &&
                    rect.height() <= screenH * 0.06f
                ) {
                    return@findFirstNode true
                }
                // Pure MM:SS timer pill under pink gift icon without explicit 福袋 label (same rule as tap)
                val compact = combined.replace(Regex("""\s+"""), "")
                if (rect.centerX() <= screenW * 0.35f &&
                    rect.width() <= screenW * 0.20f &&
                    rect.height() <= screenH * 0.06f &&
                    compact.length in 4..10 &&
                    compact.none { it in '\u4e00'..'\u9fff' } &&
                    CountdownParser.parse(compact).let { parsed ->
                        parsed.isNotEmpty() && parsed.all { it.seconds >= DouyinVisualLocator.MIN_FRESH_OUTER_BADGE_SECONDS }
                    }
                ) {
                    return@findFirstNode true
                }
                false
            } != null
        }
    }

    /**
     * Strictly READ-ONLY check for outer 「已参与」 pill (without 「待参与」 pill) in the top-left badge strip.
     * Never clicks or interacts with any node.
     */
    fun isOuterGiftBagAlreadyParticipatedByNode(): Boolean {
        if (isSuperGiftSheetOpenByNode()) return false
        val (screenW, screenH) = screenDimensions()
        if (screenW <= 0 || screenH <= 0) return false
        val minY = (screenH * 0.112f).toInt()
        val maxY = (screenH * 0.36f).toInt()
        val rect = Rect()

        fun hasMatchingPillInZone(matcher: (String) -> Boolean): Boolean {
            return douyinRoots().any { root ->
                findFirstNode(root) { node ->
                    val text = node.text?.toString()?.trim().orEmpty()
                    val desc = node.contentDescription?.toString()?.trim().orEmpty()
                    if (text.isEmpty() && desc.isEmpty()) return@findFirstNode false
                    if (!matcher(text) && !matcher(desc)) return@findFirstNode false
                    node.getBoundsInScreen(rect)
                    !rect.isEmpty &&
                        rect.centerY() in minY..maxY &&
                        rect.centerX() <= screenW * 0.35f &&
                        rect.width() <= screenW * 0.20f &&
                        rect.height() <= screenH * 0.06f
                } != null
            }
        }

        if (!hasMatchingPillInZone(DouyinVisualLocator::matchesParticipatedOuterPill)) return false
        return !hasMatchingPillInZone(DouyinVisualLocator::matchesPendingParticipationLabel)
    }

    /**
     * Strictly READ-ONLY detection of Douyin's super gift-bag completed-task state.
     * Only considers nodes INSIDE an open Super Gift sheet, ignores chat-colon messages
     * and never reports completed while 「一键发表评论」 button is still visible without strong header.
     */
    fun isSuperGiftTaskCompletedByNode(): Boolean {
        if (!isSuperGiftSheetOpenByNode()) return false
        val (_, screenH) = screenDimensions()
        if (screenH <= 0) return false
        val minCompletedY = (screenH * 0.46f).toInt()
        val minCtaY = (screenH * 0.70f).toInt()
        val rect = Rect()
        var hasStrongCompleted = false
        var hasWeakCompleted = false
        var hasOneKeyCta = false
        for (root in douyinRoots()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 500) {
                val node = queue.removeFirst()
                visited += 1
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                if (text.isNotEmpty() || desc.isNotEmpty()) {
                    node.getBoundsInScreen(rect)
                    if (!rect.isEmpty && rect.centerY() >= minCompletedY) {
                        val candidates = if (text.isNotEmpty() && desc.isNotEmpty()) listOf(text, desc) else listOf(text.ifEmpty { desc })
                        for (raw in candidates) {
                            val compact = raw.replace("\uFEFF", "").replace(Regex("""\s+"""), "").trim()
                            // Exclude chat messages like "张三:等待开奖" and long sentences.
                            if (compact.length !in 3..28 || compact.contains(':') || compact.contains('：')) continue
                            if (compact.contains("任务已完成") &&
                                !compact.contains("未完成") &&
                                !compact.contains("去完成")
                            ) {
                                hasStrongCompleted = true
                            } else if (DouyinVisualLocator.matchesTaskCompletedLabel(compact)) {
                                hasWeakCompleted = true
                            }
                            if (rect.centerY() >= minCtaY && DouyinVisualLocator.matchesOneKeyCommentButtonLabel(compact)) {
                                hasOneKeyCta = true
                            }
                        }
                    }
                }
                if (hasStrongCompleted) return true
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    queue.add(child)
                }
            }
        }
        return hasWeakCompleted && !hasOneKeyCta
    }

    override fun onInterrupt() {
        // No continuous work to interrupt.
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        mainHandler.post { cancelScheduledEndedChecksLocked() }
        if (instance === this) {
            instance = null
            FloatingTriggerService.notifyAccessibilityServiceChanged()
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cancelScheduledEndedChecksLocked()
        if (instance === this) {
            instance = null
            FloatingTriggerService.notifyAccessibilityServiceChanged()
        }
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
            "经验", "商城", "团购", "同城", "短剧", "热点",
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

    /** Detects Douyin's post-draw result modal (未中奖/祝你一句祝福/超级福袋助手/等N人抽中) via Accessibility nodes. */
    fun isDrawResultDialogOpenByNode(): Boolean {
        if (!isDouyinInForeground()) return false
        val (screenW, screenH) = screenDimensions()
        if (screenW <= 0 || screenH <= 0) return false
        val rect = Rect()
        var hasStrongDrawResult = false
        var hasNotWon = false
        var hasAck = false
        var hasWinningClaimCta = false

        for (root in douyinRoots()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 1000) {
                val node = queue.removeFirst()
                visited += 1
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                if (text.isNotEmpty() || desc.isNotEmpty()) {
                    node.getBoundsInScreen(rect)
                    val candidates = if (text.isNotEmpty() && desc.isNotEmpty()) listOf(text, desc) else listOf(text.ifEmpty { desc })
                    for (raw in candidates) {
                        if (!rect.isEmpty &&
                            rect.centerY() in (screenH * 0.44f).toInt()..(screenH * 0.82f).toInt() &&
                            DouyinVisualLocator.isWinningClaimDialogText(raw)
                        ) {
                            hasWinningClaimCta = true
                        }
                        if (DouyinVisualLocator.isDrawResultDialogText(raw)) {
                            hasStrongDrawResult = true
                        }
                        val compact = raw.replace("\uFEFF", "").replace(Regex("""\s+"""), "").trim()
                        if (!rect.isEmpty && !compact.contains(':') && !compact.contains('：')) {
                            if (compact.length in 2..24 &&
                                compact.contains("未中奖") &&
                                rect.centerY() in (screenH * 0.15f).toInt()..(screenH * 0.58f).toInt()
                            ) {
                                hasNotWon = true
                            }
                            if (DouyinVisualLocator.matchesDrawResultAckButtonLabel(compact) &&
                                rect.centerX() in (screenW * 0.15f).toInt()..(screenW * 0.85f).toInt() &&
                                rect.centerY() in (screenH * 0.42f).toInt()..(screenH * 0.82f).toInt()
                            ) {
                                hasAck = true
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
        return !hasWinningClaimCta && (hasStrongDrawResult || (hasNotWon && hasAck))
    }

    /**
     * Closes ONLY a confirmed draw-result modal by clicking its 「我知道了」 / 「开心收下」 button node
     * (or bottom-center close × node if the ack button text is not exposed). Uses ACTION_CLICK first
     * and falls back to a verified-bounds gesture tap when Lynx/custom views ignore ACTION_CLICK.
     * NEVER sends BACK, NEVER taps blind coordinates.
     */
    fun tapDrawResultDialogAckByNode(preferGesture: Boolean = false): Boolean {
        if (!isDrawResultDialogOpenByNode()) return false
        val (screenW, screenH) = screenDimensions()
        if (screenW <= 0 || screenH <= 0) return false
        val minAckW = (screenW * 0.06f).toInt().coerceAtLeast(24)
        val maxAckW = (screenW * 0.90f).toInt()
        val maxAckH = (screenH * 0.18f).toInt()
        val rect = Rect()

        for (root in douyinRoots()) {
            val ackNode = findFirstNode(root) { node ->
                val text = node.text?.toString().orEmpty()
                val desc = node.contentDescription?.toString().orEmpty()
                val matched = DouyinVisualLocator.matchesDrawResultAckButtonLabel(text) ||
                    DouyinVisualLocator.matchesDrawResultAckButtonLabel(desc) ||
                    DouyinVisualLocator.matchesDrawResultAckButtonLabel("$text $desc")
                if (!matched || !node.refresh()) return@findFirstNode false
                node.getBoundsInScreen(rect)
                !rect.isEmpty &&
                    rect.width() in minAckW..maxAckW &&
                    rect.height() in 1..maxAckH &&
                    rect.centerX() in (screenW * 0.15f).toInt()..(screenW * 0.85f).toInt() &&
                    rect.centerY() in (screenH * 0.42f).toInt()..(screenH * 0.82f).toInt()
            } ?: continue

            val ackRect = Rect().also { ackNode.getBoundsInScreen(it) }
            var target: AccessibilityNodeInfo? = if (ackNode.isClickable) ackNode else null
            if (target == null) {
                var cur = ackNode.parent
                var depth = 0
                while (cur != null && depth < 5 && target == null) {
                    if (cur.isClickable && cur.refresh()) {
                        val pRect = Rect().also { cur.getBoundsInScreen(it) }
                        if (!pRect.isEmpty && pRect.width() <= screenW * 0.92f && pRect.height() <= screenH * 0.22f) {
                            target = cur
                        }
                    }
                    if (target == null) cur = cur.parent
                    depth += 1
                }
            }
            if (!preferGesture && target != null && target.refresh() &&
                target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ) {
                return true
            }
            val tapBounds = target?.let { t ->
                Rect().also { t.getBoundsInScreen(it) }.takeIf { !it.isEmpty }
            } ?: ackRect
            if (!tapBounds.isEmpty) {
                return FloatingTriggerService.withAfkTouchPassThrough {
                    tapScreenPoint(tapBounds.exactCenterX(), tapBounds.exactCenterY())
                }
            }
        }

        // Secondary node fallback: bottom-center circular close (×) button directly under the result card
        for (root in douyinRoots()) {
            val closeNode = findFirstNode(root) { node ->
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val isClose = desc == "关闭" || desc.startsWith("关闭") || text == "关闭" ||
                    desc.equals("close", ignoreCase = true)
                if (!isClose || !node.refresh()) return@findFirstNode false
                node.getBoundsInScreen(rect)
                !rect.isEmpty &&
                    rect.centerX() in (screenW * 0.36f).toInt()..(screenW * 0.64f).toInt() &&
                    rect.centerY() in (screenH * 0.62f).toInt()..(screenH * 0.86f).toInt() &&
                    rect.width() in 1..(screenW * 0.22f).toInt() &&
                    rect.height() in 1..(screenH * 0.12f).toInt()
            } ?: continue
            val closeRect = Rect().also { closeNode.getBoundsInScreen(it) }
            if (!preferGesture && clickNodeOrParent(closeNode)) return true
            val tapBounds = clickableParentBounds(closeNode)?.takeIf {
                it.width() <= screenW * 0.28f && it.height() <= screenH * 0.14f
            } ?: closeRect
            if (!tapBounds.isEmpty) {
                return FloatingTriggerService.withAfkTouchPassThrough {
                    tapScreenPoint(tapBounds.exactCenterX(), tapBounds.exactCenterY())
                }
            }
        }
        return false
    }

    /** Loop-patrol OCR fallback for tapping a verified draw-result modal 「我知道了」 button. */
    fun tapDrawResultDialogAckAt(bounds: NormalizedRect): Boolean {
        if (!isDouyinInForeground() || !bounds.isValid()) return false
        return FloatingTriggerService.withAfkTouchPassThrough {
            tapNormalizedPoint(bounds.centerX, bounds.centerY)
        }
    }

    fun isSuperGiftSheetOpenByNode(): Boolean {
        if (isDrawResultDialogOpenByNode()) return false
        val (screenW, screenH) = screenDimensions()
        if (screenW <= 0 || screenH <= 0) return false
        val rect = Rect()
        for (root in douyinRoots()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            var hasCompactClose = false
            var hasSheetContentEvidence = false
            while (queue.isNotEmpty() && visited < 600) {
                val node = queue.removeFirst()
                visited += 1
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val resId = node.viewIdResourceName.orEmpty()
                node.getBoundsInScreen(rect)
                if (!rect.isEmpty) {
                    val centerYNorm = rect.centerY().toFloat() / screenH.toFloat()
                    val headerCandidate = (text.isNotEmpty() && (text.contains("超级福袋") || text.contains("后开奖"))) ||
                        (desc.isNotEmpty() && (desc.contains("超级福袋") || desc.contains("后开奖")))
                    if (headerCandidate) {
                        val label = if (text.isNotEmpty()) text else desc
                        if (matchesSuperGiftSheetHeaderText(label, centerYNorm)) {
                            return true
                        }
                    }

                    // :id/bf9 is a shared close id on non-gift bottom popups (product/scent sheets etc.).
                    // It is never sufficient alone; it must pair with real Super Gift content evidence.
                    if (resId.endsWith(":id/bf9") || desc == "关闭" || desc.startsWith("关闭 ")) {
                        if (rect.width() <= screenW * 0.30f && rect.height() <= screenH * 0.12f) {
                            hasCompactClose = true
                        }
                    }

                    if (centerYNorm in 0.46f..0.96f) {
                        val compact = text.replace("\uFEFF", "").replace(Regex("""\s+"""), "")
                        if (DouyinVisualLocator.matchesOneKeyCommentButtonLabel(text) ||
                            DouyinVisualLocator.matchesOneKeyCommentButtonLabel(desc) ||
                            (compact.contains("任务已完成") && !compact.contains("未完成") && compact.length <= 24) ||
                            (compact.contains("福袋奖品") && compact.length <= 20)
                        ) {
                            hasSheetContentEvidence = true
                        }
                    }
                }
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    queue.add(child)
                }
            }
            if (hasCompactClose && hasSheetContentEvidence) return true
        }
        return false
    }

    /**
     * Closes ONLY a verified compact close (X) button of a non-gift bottom popup via ACTION_CLICK.
     * Never clicks full-screen scrims, never taps coordinates, never sends BACK.
     */
    fun closeCompactPopupCloseButton(): Boolean {
        if (!isDouyinInForeground()) return false
        val (screenW, screenH) = screenDimensions()
        if (screenW <= 0 || screenH <= 0) return false
        val rect = Rect()
        for (root in douyinRoots()) {
            val closeNode = findFirstNode(root) { node ->
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val resId = node.viewIdResourceName.orEmpty()
                node.getBoundsInScreen(rect)
                if (rect.isEmpty || rect.centerY() < screenH * 0.35f) return@findFirstNode false
                val compactBox = rect.width() <= screenW * 0.30f && rect.height() <= screenH * 0.12f
                if (!compactBox) return@findFirstNode false
                resId.endsWith(":id/bf9") || desc == "关闭" || desc.startsWith("关闭 ")
            } ?: continue
            var target: AccessibilityNodeInfo? = if (closeNode.isClickable) closeNode else null
            if (target == null) {
                var cur = closeNode.parent
                var depth = 0
                while (cur != null && depth < 2 && target == null) {
                    if (cur.isClickable && cur.refresh()) {
                        val pRect = Rect().also { cur.getBoundsInScreen(it) }
                        if (pRect.width() <= screenW * 0.30f && pRect.height() <= screenH * 0.12f) {
                            target = cur
                        }
                    }
                    if (target == null) cur = cur.parent
                    depth += 1
                }
            }
            if (target != null && target.refresh() &&
                target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Loop-patrol auto-open: clicks the verified fresh outer gift-bag icon so the Super Gift sheet opens.
     * Only taps when [detectOuterGiftBagByNode] (or the same label criteria) confirms a fresh badge is present.
     */
    fun tapOuterGiftBagBadge(): Boolean {
        if (!isDouyinInForeground() || isSuperGiftSheetOpenByNode()) return false
        val (screenW, screenH) = screenDimensions()
        if (screenW <= 0 || screenH <= 0) return false
        val minY = (screenH * 0.112f).toInt()
        val maxY = (screenH * 0.36f).toInt()
        val maxX = (screenW * 0.62f).toInt()
        val maxBadgeW = (screenW * 0.45f).toInt()
        val maxBadgeH = (screenH * 0.16f).toInt()
        val maxTimerW = (screenW * 0.20f).toInt()
        val maxTimerH = (screenH * 0.06f).toInt()
        val rect = Rect()
        // Triple(node, nodeBounds, priority: 2=福袋 label, 1=待参与 pill, 0=pure timer chip)
        val candidates = mutableListOf<Triple<AccessibilityNodeInfo, Rect, Int>>()

        for (root in douyinRoots()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 500) {
                val node = queue.removeFirst()
                visited += 1
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                if (text.isNotEmpty() || desc.isNotEmpty()) {
                    node.getBoundsInScreen(rect)
                    if (!rect.isEmpty &&
                        rect.centerY() in minY..maxY &&
                        rect.centerX() <= maxX &&
                        rect.width() <= maxBadgeW &&
                        rect.height() <= maxBadgeH
                    ) {
                        val combined = "$text $desc".trim()
                        val labelMatch = DouyinVisualLocator.matchesOuterGiftBadgeLabel(text) ||
                            DouyinVisualLocator.matchesOuterGiftBadgeLabel(desc)
                        if (labelMatch) {
                            val parsed = CountdownParser.parse(combined)
                            if (parsed.isEmpty() || parsed.any { it.seconds >= DouyinVisualLocator.MIN_FRESH_OUTER_BADGE_SECONDS }) {
                                candidates += Triple(node, Rect(rect), 2)
                            }
                        } else if ((DouyinVisualLocator.matchesPendingParticipationLabel(combined) ||
                                DouyinVisualLocator.matchesParticipatedOuterPill(combined)) &&
                            rect.centerX() <= screenW * 0.35f &&
                            rect.width() <= maxTimerW &&
                            rect.height() <= maxTimerH
                        ) {
                            candidates += Triple(node, Rect(rect), 1)
                        } else if (rect.centerX() <= screenW * 0.35f &&
                            rect.width() <= maxTimerW &&
                            rect.height() <= maxTimerH
                        ) {
                            // Custom gift icons may expose ONLY the countdown text node (e.g. "16:09")
                            // without a "福袋" label; restrict to far-left badge strip (same as detectOuterGiftBagByNode)
                            // so center-screen coupon/activity timers are never mistaken for the gift bag.
                            val compact = combined.replace(Regex("""\s+"""), "")
                            val pureTimerChip = compact.length in 4..10 &&
                                compact.none { it in '\u4e00'..'\u9fff' } &&
                                CountdownParser.parse(compact).let { parsed ->
                                    parsed.isNotEmpty() &&
                                        parsed.all { it.seconds >= DouyinVisualLocator.MIN_FRESH_OUTER_BADGE_SECONDS }
                                }
                            if (pureTimerChip) {
                                candidates += Triple(node, Rect(rect), 0)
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

        // Prefer explicit 福袋 label nodes, then tightest compact target rect; use clickable parent
        // bounds for coordinates so tapping always follows the live container wherever it moved.
        val target = candidates.minWithOrNull(
            compareByDescending<Triple<AccessibilityNodeInfo, Rect, Int>> { it.third }
                .thenBy {
                    val parentBounds = clickableParentBounds(it.first)
                    val w = if (parentBounds != null && parentBounds.width() <= maxBadgeW) parentBounds.width() else it.second.width()
                    val h = if (parentBounds != null && parentBounds.height() <= maxBadgeH) parentBounds.height() else it.second.height()
                    w * h
                },
        )
        if (target != null) {
            if (clickNodeOrParent(target.first)) return true
            val parentBounds = clickableParentBounds(target.first)
            val tapBounds = if (parentBounds != null && parentBounds.width() <= maxBadgeW && parentBounds.height() <= maxBadgeH) {
                parentBounds
            } else {
                target.second
            }
            if (!tapBounds.isEmpty) {
                // For standalone bottom text strips (福袋 / 待参与 pill), tap slightly above the text
                // so the gesture lands on the icon body itself rather than below it.
                val tapY = if (tapBounds == target.second && tapBounds.height() <= maxTimerH) {
                    (tapBounds.exactCenterY() - tapBounds.height() * 0.9f).toFloat()
                } else {
                    tapBounds.exactCenterY()
                }
                return FloatingTriggerService.withAfkTouchPassThrough {
                    tapScreenPoint(tapBounds.exactCenterX(), tapY)
                }
            }
        }
        // Never tap a hardcoded left-slot coordinate: icon may have shifted right or disappeared.
        return false
    }

    /**
     * Loop-patrol auto-participate: clicks ONLY the 「一键发表评论」 CTA button when the
     * Super Gift sheet is open and the participation task is not yet completed.
     */
    fun tapOneKeyCommentButtonByNode(): Boolean {
        if (!isSuperGiftSheetOpenByNode() || isSuperGiftTaskCompletedByNode()) return false
        val (_, screenH) = screenDimensions()
        if (screenH <= 0) return false
        val minCenterY = (screenH * 0.70f).toInt()
        val rect = Rect()
        for (root in douyinRoots()) {
            val target = findFirstNode(root) { node ->
                val text = node.text?.toString()
                val desc = node.contentDescription?.toString()
                if (!DouyinVisualLocator.matchesOneKeyCommentButtonLabel(text) &&
                    !DouyinVisualLocator.matchesOneKeyCommentButtonLabel(desc)
                ) {
                    return@findFirstNode false
                }
                node.getBoundsInScreen(rect)
                !rect.isEmpty && rect.centerY() >= minCenterY
            } ?: continue
            target.getBoundsInScreen(rect)
            if (clickNodeOrParent(target)) return true
            val tapBounds = clickableParentBounds(target) ?: rect
            if (!tapBounds.isEmpty) {
                return FloatingTriggerService.withAfkTouchPassThrough {
                    tapScreenPoint(tapBounds.exactCenterX(), tapBounds.exactCenterY())
                }
            }
        }
        return false
    }

    /** Loop-patrol OCR fallback for tapping the center of a verified 「一键发表评论」 button. */
    fun tapOneKeyCommentButtonAt(bounds: NormalizedRect): Boolean {
        // Bounds were already OCR-verified as 「一键发表评论」 on the current frame; do NOT gate on
        // isSuperGiftSheetOpenByNode() because custom-drawn sheets may omit header text nodes.
        if (!isDouyinInForeground() || isSuperGiftTaskCompletedByNode()) return false
        return FloatingTriggerService.withAfkTouchPassThrough {
            tapNormalizedPoint(bounds.centerX, bounds.centerY)
        }
    }

    fun dismissSuperGiftSheet(): Boolean {
        val (screenW, screenH) = screenDimensions()
        val rect = Rect()
        for (root in douyinRoots()) {
            val closeNode = findFirstNode(root) { node ->
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val resId = node.viewIdResourceName.orEmpty()
                if (!node.isClickable) return@findFirstNode false
                if (resId.endsWith(":id/bf9")) return@findFirstNode true
                if (desc == "关闭") {
                    node.getBoundsInScreen(rect)
                    rect.width() >= (screenW * 0.80f).toInt() && rect.height() >= (screenH * 0.60f).toInt()
                } else {
                    false
                }
            }
            if (closeNode != null && clickNodeOrParent(closeNode)) {
                return true
            }
        }
        // Tap neutral upper video backdrop (never hits gift bag buttons)
        return tapNormalizedPoint(0.50f, 0.25f)
    }

    /**
     * Closes the open Super Gift sheet ONLY via ACTION_CLICK on its verified clickable scrim/close node.
     * Never sends GLOBAL_ACTION_BACK or blind coordinate taps, so a room switch or sheet already closed
     * in the timing gap can never pop the live room Activity.
     */
    fun closeSuperGiftSheetByNode(): Boolean {
        if (!isSuperGiftSheetOpenByNode() || !isDouyinInForeground()) return false
        val (screenW, screenH) = screenDimensions()
        val rect = Rect()
        for (root in douyinRoots()) {
            val closeNode = findFirstNode(root) { node ->
                if (!node.refresh()) return@findFirstNode false
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val resId = node.viewIdResourceName.orEmpty()
                if (resId.endsWith(":id/bf9")) {
                    node.getBoundsInScreen(rect)
                    return@findFirstNode rect.width() <= screenW * 0.45f
                }
                if (desc == "关闭" || desc.startsWith("关闭 ")) {
                    node.getBoundsInScreen(rect)
                    val fullBackdrop = rect.width() >= screenW * 0.80f && rect.height() >= screenH * 0.60f
                    val compactClose = rect.width() in 1..(screenW * 0.30f).toInt() &&
                        rect.height() in 1..(screenH * 0.12f).toInt()
                    return@findFirstNode fullBackdrop || compactClose
                }
                false
            } ?: continue
            // Walk up at most 2 ancestors to find a verified clickable container that stays compact
            var target: AccessibilityNodeInfo? = if (closeNode.isClickable) closeNode else null
            if (target == null) {
                var cur = closeNode.parent
                var depth = 0
                while (cur != null && depth < 2 && target == null) {
                    if (cur.isClickable && cur.refresh()) {
                        val pRect = Rect().also { cur.getBoundsInScreen(it) }
                        if (pRect.width() <= screenW * 0.35f && pRect.height() <= screenH * 0.12f) {
                            target = cur
                        }
                    }
                    if (target == null) cur = cur.parent
                    depth += 1
                }
            }
            if (target != null && target.refresh() &&
                target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ) {
                return true
            }
        }
        return false
    }

    fun pressBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun lockScreenNow(): Boolean = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)

    fun tapShareButton(): Boolean {
        if (isShareSheetOpen()) return true
        val (screenW, screenH) = screenDimensions()
        val toolbarMinCenterY = (screenH * 0.89f).toInt()
        val toolbarMinLeft = (screenW * 0.72f).toInt()
        val productExcludeKeywords = listOf("商品", "领券", "抢购", "购买", "优惠", "讲解", "小黄车", "加购")
        val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()

        for (root in douyinRoots()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 500) {
                val node = queue.removeFirst()
                visited += 1
                val label = "${node.text?.toString().orEmpty()} ${node.contentDescription?.toString().orEmpty()}".trim()
                if ((label.contains("分享") || label.contains("转发")) &&
                    productExcludeKeywords.none { kw -> label.contains(kw) }
                ) {
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    // Strictly restrict to the bottom-right live toolbar strip so floating product cards above NEVER match
                    if (!rect.isEmpty &&
                        rect.centerY() >= toolbarMinCenterY &&
                        rect.left >= toolbarMinLeft &&
                        rect.width() <= (screenW * 0.28f).toInt()
                    ) {
                        candidates += node to rect
                    }
                }
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    queue.add(child)
                }
            }
        }

        // Prefer the bottom-most, right-most toolbar Share button
        val best = candidates.maxWithOrNull(
            compareBy<Pair<AccessibilityNodeInfo, Rect>> { it.second.centerY() }
                .thenBy { it.second.centerX() },
        )
        if (best != null) {
            if (clickNodeOrParent(best.first)) return true
            if (tapScreenPoint(best.second.exactCenterX(), best.second.exactCenterY())) return true
        }
        // Fallback: bottom-right Share arrow center on Douyin live screen (verified on 1440x3200 at y≈0.946)
        return tapNormalizedPoint(0.925f, 0.945f)
    }

    /**
     * Dismisses a floating product recommendation / shopping cart card ("小黄车商品推荐卡")
     * sitting above the bottom-right Share button when it blocks opening the Share sheet.
     * Strictly matches ONLY small close '×' buttons inside the lower floating card zone
     * (y in 0.60..0.915, x >= 0.72), NEVER the top-right live exit '×' or any gift/buy buttons.
     */
    fun dismissFloatingProductCardIfPresent(): Boolean {
        if (isShareSheetOpen()) return false
        val (screenW, screenH) = screenDimensions()
        val minCenterY = (screenH * 0.60f).toInt()
        val maxCenterY = (screenH * 0.915f).toInt()
        val minCenterX = (screenW * 0.72f).toInt()
        val maxIconW = (screenW * 0.16f).toInt()
        val maxIconH = (screenH * 0.09f).toInt()
        val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()

        for (root in douyinRoots()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 500) {
                val node = queue.removeFirst()
                visited += 1
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val isCloseLabel = desc == "关闭" ||
                    text == "关闭" ||
                    desc.startsWith("关闭") ||
                    desc.equals("close", ignoreCase = true)
                if (isCloseLabel) {
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    if (!rect.isEmpty &&
                        rect.centerY() in minCenterY..maxCenterY &&
                        rect.centerX() >= minCenterX &&
                        rect.width() in 1..maxIconW &&
                        rect.height() in 1..maxIconH
                    ) {
                        candidates += node to rect
                    }
                }
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    queue.add(child)
                }
            }
        }

        val target = candidates.maxWithOrNull(
            compareBy<Pair<AccessibilityNodeInfo, Rect>> { it.second.centerY() }
                .thenBy { it.second.centerX() },
        ) ?: return false

        if (clickNodeOrParent(target.first)) return true
        return tapScreenPoint(target.second.exactCenterX(), target.second.exactCenterY())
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
        // Hard safety gate: NEVER dispatch a swipe unless the Share sheet is genuinely open,
        // preventing accidental swipes on the live stream that could switch rooms.
        if (!isShareSheetOpen()) return false
        val (w, h) = screenDimensions()
        var swipeY = h * 0.755f
        val rect = Rect()
        for (root in douyinRoots()) {
            val scrollRow = findFirstNode(root) { node ->
                val cls = node.className?.toString().orEmpty()
                if (!node.isScrollable || (!cls.contains("HorizontalScrollView") && !cls.contains("RecyclerView"))) {
                    return@findFirstNode false
                }
                node.getBoundsInScreen(rect)
                rect.top >= (h * 0.62f).toInt() &&
                    rect.bottom <= (h * 0.96f).toInt() &&
                    rect.width() >= (w * 0.70f).toInt() &&
                    rect.height() in (h * 0.06f).toInt()..(h * 0.22f).toInt()
            }
            if (scrollRow != null) {
                scrollRow.getBoundsInScreen(rect)
                if (!rect.isEmpty) {
                    swipeY = rect.exactCenterY()
                    break
                }
            }
        }
        val path = Path().apply {
            moveTo(w * 0.86f, swipeY)
            lineTo(w * 0.16f, swipeY)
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
        maxVisits: Int = 1000,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < maxVisits) {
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

        internal fun matchesSuperGiftSheetHeaderText(raw: String?, centerYNormalized: Float): Boolean {
            if (centerYNormalized !in 0.46f..0.78f) return false
            val cleaned = raw?.replace("\uFEFF", "")?.trim().orEmpty()
            if (cleaned.length !in 3..28) return false
            if (cleaned.contains('：')) return false
            if (cleaned.contains("后开奖")) return true
            if (cleaned.contains("超级福袋")) {
                if (cleaned.contains("超级福袋助手") || cleaned.contains("查看全部名单")) return false
                if (cleaned.length > 16 || cleaned.contains('：') || cleaned.contains(':')) return false
                return true
            }
            return false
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
