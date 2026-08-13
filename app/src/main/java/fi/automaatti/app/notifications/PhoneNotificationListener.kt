package fi.automaatti.app.notifications

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import fi.automaatti.app.AutoMaattiApplication
import fi.automaatti.app.model.NotificationInfo

class PhoneNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        activeNotifications?.sortedByDescending { it.postTime }?.forEach(::recordNotification)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) = recordNotification(sbn)

    private fun recordNotification(sbn: StatusBarNotification) {
        if (!getSharedPreferences("settings", MODE_PRIVATE).getBoolean("notifications", false)) return
        if (sbn.packageName == packageName || !sbn.isClearable) return
        val appLabel = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        }.getOrDefault(sbn.packageName)
        val extras = sbn.notification.extras
        val sender = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)
        (application as AutoMaattiApplication).driveRepository.addNotification(
            NotificationInfo(appLabel, sender?.toString()?.take(80), sbn.postTime, sbn.key)
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        (application as AutoMaattiApplication).driveRepository.removeNotification(sbn.key)
    }
}
