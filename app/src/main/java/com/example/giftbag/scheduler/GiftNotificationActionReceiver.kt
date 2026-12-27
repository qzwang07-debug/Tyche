package com.example.giftbag.scheduler

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.giftbag.data.EventStatus
import com.example.giftbag.data.GiftBagRepository

class GiftNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_CONFIRM) return
        val eventId = intent.getLongExtra(EXTRA_EVENT_ID, -1L)
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
        if (eventId > 0L) {
            GiftBagRepository.getInstance(context).updateEventStatus(eventId, EventStatus.CONFIRMED)
        }
        if (notificationId >= 0) {
            context.getSystemService(NotificationManager::class.java)?.cancel(notificationId)
        }
    }

    companion object {
        const val ACTION_CONFIRM = "com.example.giftbag.CONFIRM_EVENT"
        const val EXTRA_EVENT_ID = "event_id"
        const val EXTRA_NOTIFICATION_ID = "notification_id"

        fun confirmIntent(context: Context, eventId: Long, notificationId: Int): Intent =
            Intent(context, GiftNotificationActionReceiver::class.java).apply {
                action = ACTION_CONFIRM
                putExtra(EXTRA_EVENT_ID, eventId)
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            }
    }
}
