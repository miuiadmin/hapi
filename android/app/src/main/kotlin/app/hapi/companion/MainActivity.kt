package app.hapi.companion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.lifecycleScope
import androidx.compose.material3.MaterialTheme
import app.hapi.companion.di.AppGraph
import app.hapi.companion.di.LocalAppGraph
import app.hapi.companion.fcm.PushNotifications
import app.hapi.companion.feature.chat.ChatSurfaces
import app.hapi.companion.feature.chat.LocalChatSettings
import app.hapi.companion.feature.chat.LocalChatSurfaceColors
import app.hapi.companion.feature.settings.ChatSettings
import app.hapi.companion.feature.settings.DisplaySettings
import app.hapi.companion.feature.settings.ThemeMode
import app.hapi.companion.feature.settings.ThemeSettings
import app.hapi.companion.feature.share.parseSharedIntent
import app.hapi.companion.push.PushBinding
import app.hapi.companion.ui.components.HapiAppRoot
import app.hapi.companion.ui.markdown.CodeWrapState
import app.hapi.companion.ui.markdown.LocalCodeWrap
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.companion.ui.theme.HapiTypeScale
import app.hapi.companion.ui.theme.LocalHapiTypeStyles
import app.hapi.protocol.pairing.BindLink
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The scrims `enableEdgeToEdge()` draws behind the bar icons by default (Android 8–9 only). */
private val LightScrim: Int = android.graphics.Color.argb(0xE6, 0xFF, 0xFF, 0xFF)
private val DarkScrim: Int = android.graphics.Color.argb(0x80, 0x1B, 0x1B, 0x1B)

/**
 * Single-activity entry point (`launchMode="singleTask"`). Hosts the
 * Navigation Compose graph under the persisted theme choice
 * ([AppGraph.themePrefs], B-M4e) and feeds three intent routes — cold start and
 * [onNewIntent] — into [AppGraph] flows the navigation layer consumes:
 *
 *  - `hapicompanion://bind?hub=…&code=…` pairing deep links (parsing stays in
 *    [BindLink]) → [AppGraph.pendingBindLink];
 *  - the **internal** notification-tap route ([PushNotifications.ACTION_OPEN_SESSION]
 *    + session-id extra, B-M4a — explicit intent, deliberately no public URI)
 *    → [AppGraph.pendingOpenSessionId];
 *  - system shares (ACTION_SEND / ACTION_SEND_MULTIPLE) parsed by
 *    [parseSharedIntent] → [AppGraph.receiveShare] → the share inbox.
 */
// AppCompatActivity (not ComponentActivity) since B-M5a: the appcompat base
// class is what applies AppCompatDelegate.setApplicationLocales on API < 33
// (per-app language switching); on API 33+ the framework handles it.
class MainActivity : AppCompatActivity() {

    private val appGraph: AppGraph get() = (application as HapiApp).appGraph

    private val notificationPermissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // Denial is respected silently: pushes still arrive and update in-app
            // state via SSE; only the OS notification surface stays quiet.
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 30) {
            // Compose's imePadding is the single keyboard-inset owner. With the
            // default adjust mode, the AppCompat subdecor ALSO resizes the
            // window for the IME (device-observed: a keyboard-sized gap above
            // the keyboard). ADJUST_NOTHING kills the legacy resize; IME
            // insets are always delivered on 30+ regardless of soft-input
            // mode. On 26–29 the ime() backport requires adjustResize, so
            // those keep the default (and tolerate the legacy behavior).
            @Suppress("DEPRECATION")
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        }
        if (savedInstanceState == null) {
            // Only a fresh launch consumes the launching intent — after a
            // config change / process restore the same (already-consumed)
            // intent is redelivered and must not resurrect the confirm card
            // (or re-trigger a notification navigation).
            handleBindIntent(intent)
            handleOpenSessionIntent(intent)
            handleShareIntent(intent)
        }
        setContent {
            // Follow-system default renders for the first frames while the
            // DataStore read completes; the persisted choice then applies.
            val theme by appGraph.themePrefs.settings.collectAsState(initial = ThemeSettings())
            val codeWrap by appGraph.codeWrapPrefs.wrap.collectAsState(initial = false)
            val scope = rememberCoroutineScope()
            // P2 Display font scale: unscaled (1f) for the first frames, then
            // the persisted tier. The factor composes with the platform's sp
            // scaling inside the chat typography tiers.
            val display by appGraph.displayPrefs.settings.collectAsState(initial = DisplaySettings())
            val typeStyles = remember(display.fontScale) {
                HapiTypeScale.stylesFor(display.fontScale.factor)
            }
            // P2 Chat settings: composer Enter behavior + collapse defaults +
            // surface-color presets (default frame = pre-settings behavior).
            val chatSettings by appGraph.chatPrefs.settings.collectAsState(initial = ChatSettings())
            val darkTheme = when (theme.mode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK, ThemeMode.OLED -> true
            }
            // The system bars' icons follow the app's theme — as the web's
            // `theme-color` does — not the system's dark mode: the two differ
            // whenever the theme is pinned in Settings. Re-applied whenever the
            // choice changes; the scrims are the library's own defaults.
            LaunchedEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(LightScrim, DarkScrim) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(LightScrim, DarkScrim) { darkTheme },
                )
            }
            HapiTheme(
                darkTheme = darkTheme,
                dynamicColor = theme.dynamicColor,
                oled = theme.mode == ThemeMode.OLED,
                preset = theme.preset,
            ) {
                // Resolved inside the theme: both surfaces mix their preset
                // accents onto the live themed neutral (surfaceContainerLow),
                // re-mixed when the theme or a preference flips.
                val surfaceBase = MaterialTheme.colorScheme.surfaceContainerLow
                val chatSurfaceColors = remember(chatSettings, darkTheme, surfaceBase) {
                    ChatSurfaces.resolveAll(chatSettings, surfaceBase, darkTheme)
                }
                CompositionLocalProvider(
                    LocalAppGraph provides appGraph,
                    // The DataStore flow re-emits after every write, so all
                    // code blocks recompose together (web same-tab broadcast).
                    LocalCodeWrap provides CodeWrapState(codeWrap) { enabled ->
                        scope.launch { appGraph.codeWrapPrefs.setWrap(enabled) }
                    },
                    LocalHapiTypeStyles provides typeStyles,
                    LocalChatSettings provides chatSettings,
                    LocalChatSurfaceColors provides chatSurfaceColors,
                ) {
                    // Pages pad themselves past the status and navigation bars
                    // (edge-to-edge); the display cutout is kept clear for all
                    // of them at once here.
                    HapiAppRoot { HapiNavigation() }
                }
            }
        }
        maybeRequestNotificationPermission()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleBindIntent(intent)
        handleOpenSessionIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        val input = intent?.let(::parseSharedIntent) ?: return
        appGraph.receiveShare(input)
        // The inbox owns the handoff now. Do not replay external extras if
        // Android later recreates this activity from its current Intent.
        setIntent(Intent(intent).apply {
            removeExtra(Intent.EXTRA_STREAM)
            removeExtra(Intent.EXTRA_TEXT)
            removeExtra(Intent.EXTRA_HTML_TEXT)
            clipData = null
        })
    }

    private fun handleBindIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val data = intent.data ?: return
        val link = BindLink.parse(data.toString())
        if (link != null) {
            appGraph.pendingBindLink.value = link
        } else if (BindLink.SCHEME.equals(data.scheme, ignoreCase = true)) {
            // Ours but malformed (truncated QR, mangled copy/paste).
            appGraph.pairingNotice.value = getString(R.string.pairing_invalid_link)
        }
    }

    /** Notification tap: stash the target session (and hub) and kick off tap-time tail prefetch immediately. */
    private fun handleOpenSessionIntent(intent: Intent?) {
        if (intent?.action != PushNotifications.ACTION_OPEN_SESSION) return
        val sessionId = intent.getStringExtra(PushNotifications.EXTRA_SESSION_ID) ?: return
        val hubUrl = intent.getStringExtra(PushNotifications.EXTRA_HUB_URL)?.takeIf { it.isNotBlank() }
        appGraph.pendingOpenSessionHubUrl.value = hubUrl
        appGraph.pendingOpenSessionId.value = sessionId
        appGraph.prefetchSessionTail(sessionId, hubUrl)
    }

    /**
     * POST_NOTIFICATIONS (API 33+) — asked only once a hub is actually
     * paired (never on the pristine first open) and only when push can work
     * at all ([PushBinding.isAvailable]). Waiting on the roster flow means a
     * fresh pairing in this very session triggers the prompt right away.
     */
    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        if (!PushBinding.isAvailable(this)) return
        lifecycleScope.launch {
            appGraph.hubRegistry.state.first { it.hubs.isNotEmpty() }
            val granted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
