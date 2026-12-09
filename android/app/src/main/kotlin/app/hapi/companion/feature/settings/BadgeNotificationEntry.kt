package app.hapi.companion.feature.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.compositionLocalOf
import app.hapi.companion.fcm.BadgeNotificationStatus
import app.hapi.companion.fcm.NotificationChannels

/** Shared with the activity's push-permission prompt; the Display screen owns no launcher. */
internal data class BadgeNotificationAccess(
    val status: BadgeNotificationStatus = BadgeNotificationStatus.UNAVAILABLE,
    val requestPermission: () -> Unit = {},
)

internal val LocalBadgeNotificationAccess = compositionLocalOf { BadgeNotificationAccess() }

/** Some Settings implementations omit an activity or decline to start it. Try from narrow to broad. */
internal fun openBadgeNotificationSettings(context: Context, launch: (Intent) -> Unit = context::startActivity): Boolean {
    val packageName = context.packageName
    val candidates = listOf(
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, NotificationChannels.APP_BADGE_CHANNEL),
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
    )
    for (intent in candidates) {
        // Don't preflight with resolveActivity: package-visibility filtering can hide capable handlers.
        try {
            launch(intent)
            return true
        } catch (_: ActivityNotFoundException) {
            // Try the next Settings destination.
        } catch (_: SecurityException) {
            // A vendor-provided Settings activity can exist but reject callers.
        }
    }
    return false
}
