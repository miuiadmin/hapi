package app.hapi.companion.fcm

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.hapi.companion.MainActivity
import app.hapi.companion.R
import app.hapi.companion.di.localizedForAppLanguage
import app.hapi.companion.feature.sessions.SessionBadgeUpdate
import app.hapi.companion.feature.settings.AppLanguage

/** Android has no portable bare launcher-badge API: post one silent, private count notification. */
internal class AppBadgeNotifier(context: Context) {
    private val app = context.applicationContext

    @SuppressLint("MissingPermission") // Explicit Android 13+ and package checks, plus a revoke-race guard.
    fun apply(update: SessionBadgeUpdate, language: AppLanguage) {
        if (update == SessionBadgeUpdate.Hold) return
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        try {
            if (update !is SessionBadgeUpdate.Count || update.value <= 0 || !hasNotificationPermission()) {
                manager.cancel(TAG, NOTIFICATION_ID)
                return
            }
            val localized = app.localizedForAppLanguage(language)
            NotificationChannels.ensureAppBadgeCreated(localized, manager)
            val channel = manager.getNotificationChannel(NotificationChannels.APP_BADGE_CHANNEL)
            if (channel == null || channel.importance == NotificationManager.IMPORTANCE_NONE || !channel.canShowBadge()) {
                manager.cancel(TAG, NOTIFICATION_ID)
                return
            }
            val title = localized.getString(R.string.channel_app_badge)
            val text = localized.resources.getQuantityString(R.plurals.app_badge_unread_sessions, update.value, update.value)
            // Query the OS slot, not just a cached number: after a permission change or dismissal the slot may be gone.
            val previous = manager.activeNotifications.firstOrNull { it.tag == TAG && it.id == NOTIFICATION_ID }?.notification
            if (previous != null && previous.number == update.value &&
                previous.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() == text
            ) return
            val launch = Intent(app, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val notification = NotificationCompat.Builder(localized, NotificationChannels.APP_BADGE_CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_hapi)
                .setContentTitle(title)
                .setContentText(text)
                .setNumber(update.value)
                .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
                .setContentIntent(PendingIntent.getActivity(app, NOTIFICATION_ID, launch, PendingIntent.FLAG_IMMUTABLE))
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setLocalOnly(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .build()
            manager.notify(TAG, NOTIFICATION_ID, notification)
        } catch (_: RuntimeException) {
            // Permission could be revoked mid-update; launchers/ROMs may not expose app-icon badges.
        }
    }

    private fun hasNotificationPermission(): Boolean =
        (Build.VERSION.SDK_INT < 33 || app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(app).areNotificationsEnabled()

    companion object {
        internal const val TAG = "hapi-local-unread-badge"
        internal const val NOTIFICATION_ID = 0x4842 // HB; distinct from the FCM slot and all its tags.
    }
}
