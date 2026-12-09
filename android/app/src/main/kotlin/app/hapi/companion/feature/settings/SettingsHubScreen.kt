package app.hapi.companion.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.hapi.companion.BuildConfig
import app.hapi.companion.R
import app.hapi.companion.Routes
import app.hapi.companion.di.LocalAppGraph
import app.hapi.companion.ui.theme.hapiTokens
import kotlin.math.roundToInt

/**
 * Settings hub (P2 IA): the category directory that replaced the former
 * single-column settings screen. Rows come from [SettingsHubCatalog] — the
 * owner-only Usage/Storage rows hide for non-owners exactly like the old
 * Insights section did (and like the web's owner-only nav categories).
 * Subpages are flat `settings/...` routes; back from a subpage lands here.
 *
 * Drawn as the web's index of a phone (`SettingsNav.tsx`): the settings
 * header, one line saying what the page is for, then the categories.
 */
@Composable
fun SettingsHubScreen(
    viewModel: SettingsViewModel,
    onOpenCategory: (String) -> Unit,
    onBack: () -> Unit,
) {
    val isOwner by viewModel.isOwner.collectAsState()
    val language by viewModel.language.collectAsState()
    val theme by viewModel.themeSettings.collectAsState()
    // The display and chat pages write app-wide prefs the graph holds; the
    // rows read the same stores, so a change there shows here at once.
    val graph = LocalAppGraph.current
    val display by graph.displayPrefs.settings.collectAsState(initial = DisplaySettings())
    val chat by graph.chatPrefs.settings.collectAsState(initial = ChatSettings())
    SettingsHubContent(
        entries = SettingsHubCatalog.visibleEntries(SettingsHubState(isOwner = isOwner)),
        onOpenCategory = onOpenCategory,
        onBack = onBack,
        summaries = SettingsHubSummaries(
            // Web: the locale's own name. Following the device names the
            // language the app is actually showing.
            language = languageLabel(if (language == AppLanguage.SYSTEM) systemAppLanguage() else language),
            appearance = stringResource(themeModeLabelRes(theme.mode)),
            fontScalePercent = displayFontScalePercent(display),
            enterBehavior = stringResource(enterBehaviorLabelRes(chat.enterBehavior)),
            versionName = BuildConfig.VERSION_NAME,
        ),
    )
}

/** The display page's font scale as the web summary prints it (`Math.round(fontScale * 100)`). */
private fun displayFontScalePercent(display: DisplaySettings): Int = (display.fontScale.factor * 100f).roundToInt()

/** Entries-injected body of [SettingsHubScreen] — previewable without a VM. */
@Composable
internal fun SettingsHubContent(
    entries: List<SettingsHubEntry>,
    onOpenCategory: (String) -> Unit,
    onBack: () -> Unit,
    summaries: SettingsHubSummaries? = null,
) {
    val tokens = MaterialTheme.hapiTokens
    val rows = settingsIndexRows(entries, selectedRoute = null, onOpenCategory = onOpenCategory, summaries = summaries)
    Column(Modifier.fillMaxSize().background(tokens.bg).navigationBarsPadding()) {
        SettingsHeader(title = stringResource(R.string.settings_title), onBack = onBack)
        SettingsIndex(rows, Modifier.weight(1f))
    }
}

internal fun isWideSettings(widthDp: Int): Boolean = widthDp >= 1024

/** The settings index defaults to Display on tablet; child routes highlight their parent. */
internal fun settingsCategoryRoute(route: String?): String? = when (route) {
    Routes.SETTINGS -> Routes.SETTINGS_DISPLAY
    Routes.SETTINGS_VOICE_VOICES, Routes.SETTINGS_VOICE_ADVANCED -> Routes.SETTINGS_VOICE
    else -> SettingsHubCatalog.entries.firstOrNull { it.route == route }?.route
}

@Composable
internal fun SettingsWideLayout(
    entries: List<SettingsHubEntry>,
    selectedRoute: String,
    onOpenCategory: (String) -> Unit,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    val tokens = MaterialTheme.hapiTokens
    Column(Modifier.fillMaxSize().background(tokens.bg).navigationBarsPadding()) {
        SettingsHeader(stringResource(R.string.settings_title), onBack)
        Row(Modifier.weight(1f)) {
            SettingsIndex(
                // web: the desktop rail names the categories only (`mobile` shows the summaries).
                entries = settingsIndexRows(entries, selectedRoute, onOpenCategory, summaries = null),
                modifier = Modifier.width(224.dp).fillMaxHeight().testTag("settings-wide-categories").selectableGroup(),
            )
            Box(Modifier.width(1.dp).fillMaxHeight().background(tokens.divider))
            Box(Modifier.weight(1f).fillMaxHeight().testTag("settings-wide-detail")) {
                CompositionLocalProvider(LocalWideSettings provides true) { content() }
            }
        }
    }
}

@Composable
private fun settingsIndexRows(
    entries: List<SettingsHubEntry>,
    selectedRoute: String?,
    onOpenCategory: (String) -> Unit,
    summaries: SettingsHubSummaries? = null,
): List<SettingsIndexEntry> = entries.map { entry ->
    SettingsIndexEntry(
        label = stringResource(entry.titleRes),
        // The live summary where the category has one (web `summaries[category.id]`), else what it is for.
        description = summaries?.let { s -> entry.summary?.invoke(s) } ?: entry.descriptionRes?.let { stringResource(it) },
        onClick = { onOpenCategory(entry.route) },
        route = entry.route,
        selected = selectedRoute?.let { it == entry.route },
    )
}
