package com.example.giftbag.scheduler

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.giftbag.MainActivity
import com.example.giftbag.R
import com.example.giftbag.capture.FloatingTriggerService
import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.GiftBagRepository
import com.example.giftbag.launcher.DouyinLauncher
import com.example.giftbag.launcher.LaunchResult
import com.example.giftbag.patrol.AfkPatrolPausePolicy
import com.example.giftbag.patrol.LoopPatrolCoordinator

class GiftAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        triggerDueAlarms(context, source = "alarm_broadcast", toleranceMs = 1500L)
    }

    companion object {
        private const val TAG = "GiftBagAlarm"
        private const val LEGACY_CHANNEL_ID = "gift_events"
        const val CHANNEL_ID = "gift_events_v2"
        private const val TEST_NOTIFICATION_ID = 9801
        private val VIBRATION_PATTERN = longArrayOf(0L, 260L, 140L, 260L)
        private val triggerLock = Any()

        /**
         * Synchronized entrypoint shared by both system AlarmManager broadcasts and
         * FloatingTriggerService's 200ms in-process backup ticker so an alarm is NEVER
         * delayed by OEM batching AND never double-fires.
         */
        fun triggerDueAlarms(
            context: Context,
            source: String,
            toleranceMs: Long = 1500L,
        ): Boolean = synchronized(triggerLock) {
            val appContext = context.applicationContext
            val repo = GiftBagRepository.getInstance(appContext)
            val settings = repo.getSettings()
            val nowElapsed = SystemClock.elapsedRealtime()
            val nowWall = System.currentTimeMillis()
            var activeProtection = JumpProtectionStore.getActiveProtection(appContext, nowElapsed, nowWall)
            val dueItems = GiftQueuePlanner.findDueItems(
                rooms = repo.getRoomsSnapshot(),
                settings = settings,
                nowElapsed = nowElapsed,
                nowWall = nowWall,
                toleranceMs = toleranceMs,
                activeProtectedUntilElapsed = activeProtection?.protectedUntilElapsedMs ?: 0L,
            )
            if (dueItems.isEmpty()) {
                if (source == "alarm_broadcast") {
                    GiftScheduler.scheduleNext(appContext)
                }
                return@synchronized false
            }

            Log.i(TAG, "triggerDueAlarms source=$source count=${dueItems.size} forceJump=${settings.forceJumpEnabled}")
            ensureChannel(appContext)
            val powerManager = appContext.getSystemService(PowerManager::class.java)
            val keyguardManager = appContext.getSystemService(KeyguardManager::class.java)
            val isUnlocked = powerManager?.isInteractive == true && keyguardManager?.isKeyguardLocked == false
            val inAfkBlackScreen = FloatingTriggerService.isAfkActive

            dueItems.forEach { item ->
                val isRelayRetry = item.event.status == EventStatus.RELAY_PENDING
                val drawElapsedMs = nowElapsed + item.remainingToTriggerMillis.coerceAtLeast(0L)

                // Overdue guard: if OEM delayed wakeup > 15s past 00:00 draw, do NOT yank user into an already-finished bag
                if (GiftQueuePlanner.isTooOverdueForAutoJump(item.remainingToTriggerMillis)) {
                    repo.updateEventStatus(item.event.id, EventStatus.EXPIRED)
                    Log.w(TAG, "Skipped overdue auto-jump room=${item.room.name} overdueMs=${-item.remainingToTriggerMillis}")
                    if (!inAfkBlackScreen && !isRelayRetry && (settings.notificationEnabled || settings.forceJumpEnabled)) {
                        val note = "系统延迟唤醒，该场福袋可能已开奖，点击可查看直播间"
                        postNotification(
                            context = appContext,
                            roomId = item.room.id,
                            eventId = item.event.id,
                            roomName = item.room.name,
                            url = item.room.url,
                            statusText = note,
                        )
                    }
                    return@forEach
                }

                if (!settings.forceJumpEnabled) {
                    repo.updateEventStatus(item.event.id, EventStatus.TRIGGERED)
                    if (!inAfkBlackScreen && !isRelayRetry && settings.notificationEnabled) {
                        val statusNote = "福袋即将开奖，点击进入直播间确认"
                        postNotification(
                            context = appContext,
                            roomId = item.room.id,
                            eventId = item.event.id,
                            roomName = item.room.name,
                            url = item.room.url,
                            statusText = statusNote,
                        )
                        if (isUnlocked && Settings.canDrawOverlays(appContext)) {
                            FloatingTriggerService.showAlertBanner(
                                context = appContext,
                                title = "福袋即将开奖 · ${item.room.name}",
                                subtitle = statusNote,
                                jumpUrl = item.room.url,
                            )
                        }
                    }
                    return@forEach
                }

                when (val decision = GiftQueuePlanner.decideForceJump(item, activeProtection, nowElapsed)) {
                    ForceJumpDecision.JumpNow -> {
                        repo.updateEventStatus(item.event.id, EventStatus.TRIGGERED)
                        var launchStatusNote = "福袋即将开奖，点击进入直播间确认"
                        var jumpedNow = false
                        if (isUnlocked) {
                            val launchResult = DouyinLauncher.open(
                                context = appContext,
                                url = item.room.url,
                                checkBroadcastEnded = true,
                                fromAutoAlarm = true,
                            )
                            if (inAfkBlackScreen && item.remainingToTriggerMillis > AfkPatrolPausePolicy.PRE_DRAW_BRIGHT_LEAD_MS) {
                                FloatingTriggerService.reassertAfkBlackScreen(appContext)
                            }
                            Log.i(TAG, "Auto-jump room=${item.room.name} result=$launchResult source=$source afk=$inAfkBlackScreen")
                            launchStatusNote = when (launchResult) {
                                LaunchResult.Success -> {
                                    jumpedNow = true
                                    activeProtection = JumpProtectionStore.recordActiveJump(
                                        context = appContext,
                                        roomId = item.room.id,
                                        drawElapsedMs = drawElapsedMs,
                                        drawWallMs = item.event.triggerAt,
                                        nowElapsed = nowElapsed,
                                        nowWall = nowWall,
                                    )
                                    LoopPatrolCoordinator.notifyTier1JumpExecuted(appContext, item.room.id)
                                    if (isRelayRetry) {
                                        "上一场已开奖，已自动接力跳转至当前直播间"
                                    } else {
                                        "已跳转抖音，请手动确认并参与福袋"
                                    }
                                }
                                LaunchResult.NotInstalled -> "未检测到抖音，请安装后重试"
                                LaunchResult.InvalidUrl -> "链接无效，请检查直播间设置"
                                is LaunchResult.Failed -> "后台跳转被系统拦截，请点击通知进入"
                            }
                        } else {
                            launchStatusNote = "手机处于锁屏状态，请解锁后点击进入直播间"
                        }

                        // During OLED AFK pure-black mode, suppress heads-up notification & Super Island
                        // so SystemUI never wakes status bar / lights up pixels over the black overlay.
                        if (!inAfkBlackScreen) {
                            postNotification(
                                context = appContext,
                                roomId = item.room.id,
                                eventId = item.event.id,
                                roomName = item.room.name,
                                url = item.room.url,
                                statusText = launchStatusNote,
                            )
                            if (isUnlocked && !jumpedNow && Settings.canDrawOverlays(appContext)) {
                                FloatingTriggerService.showAlertBanner(
                                    context = appContext,
                                    title = "福袋即将开奖 · ${item.room.name}",
                                    subtitle = launchStatusNote,
                                    jumpUrl = item.room.url,
                                )
                            }
                        }
                    }

                    is ForceJumpDecision.DeferRelay -> {
                        Log.i(
                            TAG,
                            "DeferRelay room=${item.room.name} relayInMs=${(decision.relayAtElapsedMs - nowElapsed).coerceAtLeast(0L)} remAtRelayMs=${decision.remainingAtRelayMs} retry=$isRelayRetry",
                        )
                        if (!isRelayRetry) {
                            repo.updateEventStatus(item.event.id, EventStatus.RELAY_PENDING)
                            if (!inAfkBlackScreen) {
                                val note = "上一场开奖后将自动接力跳转，也可点击立即进入"
                                postNotification(
                                    context = appContext,
                                    roomId = item.room.id,
                                    eventId = item.event.id,
                                    roomName = item.room.name,
                                    url = item.room.url,
                                    statusText = note,
                                )
                                if (isUnlocked && Settings.canDrawOverlays(appContext)) {
                                    FloatingTriggerService.showAlertBanner(
                                        context = appContext,
                                        title = "等待接力 · ${item.room.name}",
                                        subtitle = note,
                                        jumpUrl = item.room.url,
                                    )
                                }
                            }
                        }
                    }

                    is ForceJumpDecision.NotifyOnlyTooClose -> {
                        Log.i(TAG, "NotifyOnlyTooClose room=${item.room.name} drawGapMs=${decision.drawGapMillis} retry=$isRelayRetry")
                        repo.updateEventStatus(item.event.id, EventStatus.TRIGGERED)
                        if (!inAfkBlackScreen && !isRelayRetry) {
                            val gapSec = ((decision.drawGapMillis + 500L) / 1000L).coerceAtLeast(0L)
                            val note = if (gapSec > 0L) {
                                "距上一场开奖仅差 ${gapSec} 秒，已跳过自动跳转防打断"
                            } else {
                                "与上一场开奖重叠，已跳过自动跳转防打断"
                            }
                            postNotification(
                                context = appContext,
                                roomId = item.room.id,
                                eventId = item.event.id,
                                roomName = item.room.name,
                                url = item.room.url,
                                statusText = note,
                            )
                            if (isUnlocked && Settings.canDrawOverlays(appContext)) {
                                FloatingTriggerService.showAlertBanner(
                                    context = appContext,
                                    title = "仅提醒不抢跳 · ${item.room.name}",
                                    subtitle = note,
                                    jumpUrl = item.room.url,
                                )
                            }
                        }
                    }
                }
            }

            GiftScheduler.scheduleNext(appContext)
            if ((settings.loopPatrolEnabled ||
                    FloatingTriggerService.isAfkActive ||
                    FloatingTriggerService.isAfkStandbyArmed) &&
                Settings.canDrawOverlays(appContext)
            ) {
                FloatingTriggerService.notifyPatrolStateChanged(appContext)
            }
            true
        }

        fun notificationIdFor(roomId: Long): Int = (2000 + (roomId % 5000L)).toInt()

        fun ensureChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            // Remove legacy channel that OEMs (e.g. HyperOS) may have locked silent/no-banner
            runCatching { manager.deleteNotificationChannel(LEGACY_CHANNEL_ID) }

            val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val audioAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()

            val channel = NotificationChannel(
                CHANNEL_ID,
                "福袋开奖提醒",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "福袋倒计时即将结束时的高优先级弹窗、响铃与振动提醒"
                setSound(soundUri, audioAttrs)
                enableVibration(true)
                vibrationPattern = VIBRATION_PATTERN
                enableLights(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setShowBadge(true)
            }
            manager.createNotificationChannel(channel)
        }

        fun sendTestNotification(context: Context): Boolean {
            ensureChannel(context)
            val manager = context.getSystemService(NotificationManager::class.java) ?: return false
            val enabled = manager.areNotificationsEnabled()

            if (enabled) {
                val openAppIntent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                val openPending = PendingIntent.getActivity(
                    context,
                    TEST_NOTIFICATION_ID,
                    openAppIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_tyche_stat)
                    .setColor(0xFFF5A524.toInt())
                    .setContentTitle("Tyche · 通知测试")
                    .setContentText("系统通知通道正常，若未顶部横幅弹出请在通知设置中开启「悬浮通知」")
                    .setStyle(
                        NotificationCompat.BigTextStyle()
                            .bigText("系统通知通道正常，若未顶部横幅弹出请在通知设置中开启「悬浮通知」"),
                    )
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setDefaults(NotificationCompat.DEFAULT_ALL)
                    .setVibrate(VIBRATION_PATTERN)
                    .setAutoCancel(true)
                    .setContentIntent(openPending)
                    .build()
                manager.notify(TEST_NOTIFICATION_ID, notification)
            }

            if (Settings.canDrawOverlays(context)) {
                FloatingTriggerService.showAlertBanner(
                    context = context,
                    title = "Tyche · 通知测试",
                    subtitle = "到点时将通过系统通知与顶部柔光横幅双重提醒",
                    jumpUrl = null,
                )
            }
            return enabled
        }

        fun postNotification(
            context: Context,
            roomId: Long,
            eventId: Long,
            roomName: String,
            url: String,
            statusText: String,
        ) {
            ensureChannel(context)
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= 33 && !manager.areNotificationsEnabled()) return

            val notificationId = notificationIdFor(roomId)
            val launchIntent = DouyinLauncher.intent(url)
            val openPending = PendingIntent.getActivity(
                context,
                notificationId,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val confirmIntent = GiftNotificationActionReceiver.confirmIntent(
                context = context,
                eventId = eventId,
                notificationId = notificationId,
            )
            val confirmPending = PendingIntent.getBroadcast(
                context,
                notificationId + 10_000,
                confirmIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_tyche_stat)
                .setColor(0xFFF5A524.toInt())
                .setContentTitle("福袋即将开奖 · $roomName")
                .setContentText(statusText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(statusText))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setVibrate(VIBRATION_PATTERN)
                .setAutoCancel(true)
                .setContentIntent(openPending)
                .addAction(0, "进入直播间", openPending)
                .addAction(0, "已确认", confirmPending)
                .build()
            manager.notify(notificationId, notification)
        }
    }
}
