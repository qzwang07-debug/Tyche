package com.example.giftbag.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.example.giftbag.automation.GiftAccessibilityService
import com.example.giftbag.data.GiftBagRepository
import com.example.giftbag.data.Room
import com.example.giftbag.data.ShareLinkParser
import com.example.giftbag.patrol.LoopPatrolCoordinator
import com.example.giftbag.scheduler.GiftScheduler
import com.example.giftbag.scheduler.JumpProtectionStore
import java.util.concurrent.Executors

sealed class LaunchResult {
    data object Success : LaunchResult()
    data object NotInstalled : LaunchResult()
    data object InvalidUrl : LaunchResult()
    data class Failed(val reason: String) : LaunchResult()
}

object DouyinLauncher {
    const val DOUYIN_PACKAGE = "com.ss.android.ugc.aweme"
    private const val ENDED_CHECK_WINDOW_MS = 15_000L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val resolveExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "DouyinProfileJumpThread").apply { isDaemon = true }
    }

    @Volatile
    private var lastLaunchedUrl: String? = null

    @Volatile
    private var lastLaunchedElapsedMs: Long = 0L

    fun intent(url: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(url.trim())).apply {
        setPackage(DOUYIN_PACKAGE)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun isInstalled(context: Context): Boolean {
        return runCatching {
            context.packageManager.getPackageInfo(DOUYIN_PACKAGE, 0)
            true
        }.getOrDefault(false)
    }

    fun open(
        context: Context,
        url: String,
        checkBroadcastEnded: Boolean = true,
        fromAutoAlarm: Boolean = false,
    ): LaunchResult {
        val cleanUrl = url.trim()
        if (!ShareLinkParser.isValidUrl(cleanUrl)) return LaunchResult.InvalidUrl
        if (!isInstalled(context)) return LaunchResult.NotInstalled
        return runCatching {
            context.startActivity(intent(cleanUrl))
            LoopPatrolCoordinator.notifyForegroundRoomByUrl(context, cleanUrl)
            val nowElapsed = SystemClock.elapsedRealtime()
            val nowWall = System.currentTimeMillis()
            if (checkBroadcastEnded) {
                lastLaunchedUrl = cleanUrl
                lastLaunchedElapsedMs = nowElapsed
                GiftAccessibilityService.instance?.scheduleEndedStreamCheck()
            } else {
                clearEndedCheck()
            }
            if (!fromAutoAlarm) {
                runCatching {
                    val consumed = GiftBagRepository.getInstance(context)
                        .consumeImminentEventByUrl(cleanUrl, nowElapsed, nowWall)
                    val ev = consumed?.event
                    if (consumed != null && ev != null) {
                        val rem = ev.remainingMillisAt(nowElapsed, nowWall)
                        if (rem > 0L) {
                            JumpProtectionStore.recordActiveJump(
                                context = context,
                                roomId = consumed.room.id,
                                drawElapsedMs = nowElapsed + rem,
                                drawWallMs = ev.triggerAt,
                                nowElapsed = nowElapsed,
                                nowWall = nowWall,
                            )
                        }
                        GiftScheduler.scheduleNext(context)
                    }
                }
            }
            LaunchResult.Success
        }.getOrElse { error ->
            LaunchResult.Failed(error.message ?: "启动抖音失败")
        }
    }

    fun openProfile(context: Context, secUserId: String): LaunchResult {
        val cleanUid = secUserId.trim()
        if (cleanUid.isBlank()) return LaunchResult.InvalidUrl
        if (!isInstalled(context)) return LaunchResult.NotInstalled
        clearEndedCheck()
        return runCatching {
            context.startActivity(intent(DouyinHostResolver.buildProfileUri(cleanUid)))
            LaunchResult.Success
        }.getOrElse { error ->
            LaunchResult.Failed(error.message ?: "打开主播主页失败")
        }
    }

    /**
     * Unified jump entrypoint for room rows:
     * - Active/normal rooms: opens `room.url` and arms the post-jump ended-stream check.
     * - Expired rooms (`room.linkExpired == true`): ALWAYS skips ended-stream probing (zero overhead);
     *   if [expiredJumpToProfile] is ON, jumps directly to the streamer's Douyin profile via cached
     *   or freshly resolved `sec_user_id` (smoothly falling back to `room.url` if offline/unavailable).
     */
    fun openRoom(
        context: Context,
        room: Room,
        expiredJumpToProfile: Boolean,
        onResult: (LaunchResult) -> Unit = {},
    ) {
        if (!room.linkExpired) {
            onResult(open(context, room.url, checkBroadcastEnded = true))
            return
        }

        // Expired room: NEVER trigger Accessibility ended-stream detection again
        clearEndedCheck()

        if (!expiredJumpToProfile) {
            onResult(open(context, room.url, checkBroadcastEnded = false))
            return
        }

        val cachedSecUid = room.hostSecUserId ?: DouyinHostResolver.extractSecUserId(room.url)
        if (!cachedSecUid.isNullOrBlank()) {
            val profileRes = openProfile(context, cachedSecUid)
            if (profileRes is LaunchResult.Success) {
                onResult(profileRes)
            } else {
                onResult(open(context, room.url, checkBroadcastEnded = false))
            }
            return
        }

        if (!isInstalled(context)) {
            onResult(LaunchResult.NotInstalled)
            return
        }

        val appContext = context.applicationContext
        resolveExecutor.execute {
            val resolvedUid = DouyinHostResolver.resolveSecUserIdBlocking(room.url, timeoutMs = 1800)
            if (!resolvedUid.isNullOrBlank()) {
                runCatching {
                    GiftBagRepository.getInstance(appContext).updateRoomHostSecUserId(room.id, resolvedUid)
                }
            }
            mainHandler.post {
                val res = if (!resolvedUid.isNullOrBlank()) {
                    val profileRes = openProfile(appContext, resolvedUid)
                    if (profileRes is LaunchResult.Success) {
                        profileRes
                    } else {
                        open(appContext, room.url, checkBroadcastEnded = false)
                    }
                } else {
                    open(appContext, room.url, checkBroadcastEnded = false)
                }
                onResult(res)
            }
        }
    }

    /** Returns the recently launched room URL if still inside the post-jump ended-stream check window. */
    fun activeEndedCheckUrl(nowElapsed: Long = SystemClock.elapsedRealtime()): String? {
        val url = lastLaunchedUrl ?: return null
        return if (nowElapsed - lastLaunchedElapsedMs in 0L..ENDED_CHECK_WINDOW_MS) {
            url
        } else {
            null
        }
    }

    fun clearEndedCheck() {
        lastLaunchedUrl = null
        lastLaunchedElapsedMs = 0L
    }
}
