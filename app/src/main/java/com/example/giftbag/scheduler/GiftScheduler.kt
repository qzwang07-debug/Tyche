package com.example.giftbag.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.example.giftbag.MainActivity
import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.GiftBagRepository

object GiftScheduler {
    private const val TAG = "GiftBagAlarm"
    private const val REQUEST_CODE = 7301
    private const val SHOW_REQUEST_CODE = 7302
    private const val MIN_DELAY_MS = 300L

    fun scheduleNext(context: Context) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val pendingIntent = pendingIntent(context)
        alarmManager.cancel(pendingIntent)

        val repo = GiftBagRepository.getInstance(context)
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val activeProtectedUntil = JumpProtectionStore
            .getActiveProtection(context, nowElapsed, nowWall)
            ?.protectedUntilElapsedMs ?: 0L
        val next = GiftQueuePlanner.planQueue(
            rooms = repo.getRoomsSnapshot(),
            settings = repo.getSettings(),
            nowElapsed = nowElapsed,
            nowWall = nowWall,
            activeProtectedUntilElapsed = activeProtectedUntil,
        ).firstOrNull() ?: return

        val relayBufferMs = if (next.event.status == EventStatus.RELAY_PENDING) 150L else 0L
        val triggerAtElapsed = maxOf(nowElapsed + MIN_DELAY_MS, next.alarmAtElapsed + relayBufferMs)
        val delayMs = (triggerAtElapsed - nowElapsed).coerceAtLeast(MIN_DELAY_MS)
        val triggerAtWall = nowWall + delayMs
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()

        if (canExact) {
            // setAlarmClock is strictly exempt from Android Doze, App Standby, and HyperOS SSRU alarm alignment
            val alarmClockInfo = AlarmManager.AlarmClockInfo(triggerAtWall, showIntent(context))
            val scheduledClock = runCatching {
                alarmManager.setAlarmClock(alarmClockInfo, pendingIntent)
                true
            }.getOrDefault(false)
            if (scheduledClock) {
                Log.i(TAG, "Scheduled setAlarmClock room=${next.room.name} in ${delayMs}ms status=${next.event.status}")
            } else {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAtElapsed,
                    pendingIntent,
                )
                Log.i(TAG, "Scheduled setExactAndAllowWhileIdle room=${next.room.name} in ${delayMs}ms")
            }
        } else {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerAtElapsed,
                pendingIntent,
            )
            Log.w(TAG, "Exact alarm unavailable; scheduled inexact alarm room=${next.room.name} in ${delayMs}ms")
        }
    }

    fun cancel(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(pendingIntent(context))
    }

    fun recoverAfterBoot(context: Context) {
        GiftBagRepository.getInstance(context).rebaseAfterBoot()
        scheduleNext(context)
    }

    fun reconcileAfterTimeChange(context: Context) {
        GiftBagRepository.getInstance(context).reconcileAfterTimeChange()
        scheduleNext(context)
    }

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, GiftAlarmReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun showIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        SHOW_REQUEST_CODE,
        Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
