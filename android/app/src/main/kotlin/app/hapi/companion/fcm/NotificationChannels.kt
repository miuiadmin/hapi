package app.hapi.companion.fcm

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import app.hapi.companion.R
import app.hapi.companion.di.localizedForAppLanguage
import app.hapi.companion.feature.settings.AppLanguage
import app.hapi.data.push.PushPayload

internal enum class BadgeNotificationStatus(val isBlocked: Boolean = false) {
    AVAILABLE,
    PERMISSION_REQUIRED(true),
    APP_BLOCKED(true),
    CHANNEL_BLOCKED(true),
    CHANNEL_BADGES_DISABLED(true),
    UNAVAILABLE,
}

/**
 * The app's notification channels, created idempotently on app start
 * (`HapiApp.onCreate`) so they exist before the first FCM message — channel
 * routing itself lives in [PushPayload.channelId]:
 *
 *  - `permission_requests` — HIGH: an agent is blocked on the operator; the
 *    heads-up + sound interruption is the point.
 *  - `input_requests` — HIGH: an agent needs an answer, not tool approval.
 *  - `model_errors` — HIGH: the agent hit a model-side failure (rate limit,
 *    quota, crash); same urgency as a blocked permission, event-tagged so
 *    distinct errors do not overwrite each other.
 *  - `ready` — DEFAULT: the agent finished and is waiting for input.
 *  - [PushPayload.CHANNEL_OTHER] — DEFAULT: the bucket for unknown types /
 *    contract versions (never heads-up for those).
 *
 * minSdk is 26, so the channel APIs are unconditionally available. Importance
 * is only a creation-time default — operators can retune per channel in
 * system settings, which is exactly why these are separate channels.
 */
object NotificationChannels {

    internal const val APP_BADGE_CHANNEL = "app_unread_badge"

    /** The silent launcher marker has a channel even at zero unread; never reset OS choices. */
    internal fun ensureAppBadgeCreated(context: Context, manager: NotificationManager): NotificationChannel? {
        val title = context.getString(R.string.channel_app_badge)
        val description = context.getString(R.string.channel_app_badge_desc)
        val existing = manager.getNotificationChannel(APP_BADGE_CHANNEL)
        if (existing != null && existing.name.toString() == title && existing.description == description) return existing
        val channel = existing ?: NotificationChannel(APP_BADGE_CHANNEL, title, NotificationManager.IMPORTANCE_MIN).apply {
            setShowBadge(true)
            setSound(null, null)
            enableVibration(false)
        }
        channel.name = title
        channel.description = description
        manager.createNotificationChannel(channel)
        return manager.getNotificationChannel(APP_BADGE_CHANNEL)
    }

    internal fun needsNotificationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    internal fun appBadgeStatus(
        context: Context,
        language: AppLanguage,
        manager: NotificationManager? = context.getSystemService(NotificationManager::class.java),
    ): BadgeNotificationStatus {
        // Creation is independent of permission and unread count. A channel lookup failure is
        // not evidence of a block, but must not mask a confirmed runtime or package-level block.
        val channel = try {
            manager?.let { ensureAppBadgeCreated(context.localizedForAppLanguage(language), it) }
        } catch (_: RuntimeException) {
            null
        }
        if (needsNotificationPermission(context)) return BadgeNotificationStatus.PERMISSION_REQUIRED
        val appEnabled = try {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        } catch (_: RuntimeException) {
            null
        }
        return when {
            appEnabled == false -> BadgeNotificationStatus.APP_BLOCKED
            channel?.importance == NotificationManager.IMPORTANCE_NONE -> BadgeNotificationStatus.CHANNEL_BLOCKED
            channel != null && !channel.canShowBadge() -> BadgeNotificationStatus.CHANNEL_BADGES_DISABLED
            appEnabled == true && channel != null -> BadgeNotificationStatus.AVAILABLE
            else -> BadgeNotificationStatus.UNAVAILABLE
        }
    }

    fun ensureCreated(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(
                    PushPayload.CHANNEL_PERMISSION_REQUESTS,
                    context.getString(R.string.channel_permission_requests),
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = context.getString(R.string.channel_permission_requests_desc)
                },
                NotificationChannel(
                    PushPayload.CHANNEL_INPUT_REQUESTS,
                    context.getString(R.string.channel_input_requests),
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = context.getString(R.string.channel_input_requests_desc)
                },
                NotificationChannel(
                    PushPayload.CHANNEL_MODEL_ERROR,
                    context.getString(R.string.channel_model_errors),
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = context.getString(R.string.channel_model_errors_desc)
                },
                NotificationChannel(
                    PushPayload.CHANNEL_READY,
                    context.getString(R.string.channel_ready),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = context.getString(R.string.channel_ready_desc)
                },
                NotificationChannel(
                    PushPayload.CHANNEL_OTHER,
                    context.getString(R.string.channel_other),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = context.getString(R.string.channel_other_desc)
                },
            )
        )
    }
}
