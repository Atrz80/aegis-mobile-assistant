package com.arengineering.aegis.android

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Fires local reminders as notifications.
 *
 * Play-Protect-safe by design: uses INEXACT alarms only
 * (setWindow / setAndAllowWhileIdle), so no SCHEDULE_EXACT_ALARM
 * permission is requested. Delivery may slip by a few minutes in Doze —
 * stated honestly in the README. Reminders are rescheduled after reboot
 * (RECEIVE_BOOT_COMPLETED, a normal permission) and on app start.
 */
object ReminderScheduler {
    const val EXTRA_ID = "reminder_id"
    const val EXTRA_TEXT = "reminder_text"
    private const val CHANNEL = "aegis-reminders"

    fun schedule(context: Context, id: Long, text: String, dueAtMillis: Long) {
        runCatching { scheduleUnsafe(context, id, text, dueAtMillis) }
    }

    private fun scheduleUnsafe(context: Context, id: Long, text: String, dueAtMillis: Long) {
        if (dueAtMillis <= System.currentTimeMillis()) return
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(context, ReminderReceiver::class.java)
            .putExtra(EXTRA_ID, id)
            .putExtra(EXTRA_TEXT, text.take(200))
        val pending = PendingIntent.getBroadcast(
            context, id.toInt(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // 10-minute inexact window: no exact-alarm permission needed.
        alarms.setWindow(AlarmManager.RTC_WAKEUP, dueAtMillis, 10 * 60 * 1000L, pending)
        DebugLogStore(context).append("I", "reminder", "scheduled id=$id")
    }

    fun rescheduleAll(context: Context) {
        runCatching {
            MemoryStore(context).pendingReminders()
                .forEach { schedule(context, it.id, it.text, it.dueAtMillis ?: 0L) }
        }
    }

    fun notify(context: Context, id: Long, text: String) {
        runCatching { notifyUnsafe(context, id, text) }
    }

    private fun notifyUnsafe(context: Context, id: Long, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "AEGIS reminders", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = android.app.Notification.Builder(context, CHANNEL)
            .setContentTitle("AEGIS reminder")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify((2000 + id).toInt(), notification)
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching { onReceiveUnsafe(context, intent) }
    }

    private fun onReceiveUnsafe(context: Context, intent: Intent) {
        val id = intent.getLongExtra(ReminderScheduler.EXTRA_ID, -1L)
        val text = intent.getStringExtra(ReminderScheduler.EXTRA_TEXT).orEmpty()
        if (text.isNotBlank()) ReminderScheduler.notify(context, id, text)
        if (id >= 0) MemoryStore(context).markReminderFired(id)
        DebugLogStore(context).append("I", "reminder", "fired id=$id")
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching {
            if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
                ReminderScheduler.rescheduleAll(context)
            }
        }
    }
}
