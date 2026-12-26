package com.arengineering.aegis.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build
import com.arengineering.aegis.R
import com.arengineering.aegis.core.AvatarMode
import com.arengineering.aegis.core.AvatarSurfacePolicy

/**
 * Floating avatar without SYSTEM_ALERT_WINDOW: Android Bubble
 * (API 30+, conversation shortcut) hosting [AvatarActivity]; where
 * bubbles are unavailable/disallowed the same notification simply
 * opens the avatar activity on tap. Overlay is used only when the
 * user already granted it — never required, never re-asked.
 */
object BubbleAvatar {
    private const val CHANNEL = "aegis-avatar"
    private const val SHORTCUT = "aegis-avatar"
    const val NOTIFICATION_ID = 1002

    fun bubblesAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching { manager.areBubblesAllowed() }.getOrDefault(false)
    }

    fun surface(context: Context, overlayGranted: Boolean) =
        AvatarSurfacePolicy.decide(overlayGranted, bubblesAllowed(context))

    fun show(context: Context, mode: AvatarMode) {
        if (!AvatarSurfacePolicy.shouldPost(mode)) { hide(context); return }
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "AEGIS avatar", NotificationManager.IMPORTANCE_LOW)
                    .apply { if (Build.VERSION.SDK_INT >= 30) setAllowBubbles(true) }
            )
            val intent = Intent(context, AvatarActivity::class.java)
                .putExtra(AvatarActivity.EXTRA_MODE, mode.name)
            val pending = PendingIntent.getActivity(
                context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            val icon = Icon.createWithResource(context, R.drawable.ic_launcher)
            val person = Person.Builder().setName("AEGIS").setIcon(icon).setKey(SHORTCUT).build()
            if (Build.VERSION.SDK_INT >= 30) {
                context.getSystemService(ShortcutManager::class.java)?.pushDynamicShortcut(
                    ShortcutInfo.Builder(context, SHORTCUT)
                        .setShortLabel("AEGIS").setLongLived(true).setPerson(person)
                        .setIcon(icon).setIntent(intent).build()
                )
            }
            val builder = Notification.Builder(context, CHANNEL)
                .setContentTitle("AEGIS")
                .setContentText("Say \"Aegis, ...\" — tap for the avatar")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pending)
                .setShortcutId(SHORTCUT)
                .setStyle(
                    Notification.MessagingStyle(person)
                        .addMessage("AEGIS is listening", System.currentTimeMillis(), person)
                )
            if (Build.VERSION.SDK_INT >= 30 && bubblesAllowed(context)) {
                builder.setBubbleMetadata(
                    Notification.BubbleMetadata.Builder(pending, icon)
                        .setDesiredHeight(420).setAutoExpandBubble(false)
                        .setSuppressNotification(false).build()
                )
            }
            manager.notify(NOTIFICATION_ID, builder.build())
        }
    }

    fun hide(context: Context) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
    }

    /** Tap target for the foreground-service notification. */
    fun avatarPendingIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 1,
        Intent(context, AvatarActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
