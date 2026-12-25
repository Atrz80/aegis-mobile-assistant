package com.atrz80.aegis.android

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * OPTIONAL notification tracking. Disabled until the user grants
 * notification access in Android settings. Only the app name and title are
 * stored locally — never message bodies by default.
 */
class AegisNotificationListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val title = notification.extras.getCharSequence("android.title")?.toString().orEmpty()
        if (title.isBlank()) return
        MemoryStore(this).remember("notification", "${sbn.packageName}: $title")
    }
}
