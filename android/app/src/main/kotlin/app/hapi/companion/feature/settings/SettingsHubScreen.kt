package app.hapi.companion.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.hapi.companion.R
import app.hapi.companion.ui.theme.hapiTokens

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
    SettingsHubContent(
        entries = SettingsHubCatalog.visibleEntries(SettingsHubState(isOwner = isOwner)),
        onOpenCategory = onOpenCategory,
        onBack = onBack,
    )
}

/** Entries-injected body of [SettingsHubScreen] — previewable without a VM. */
@Composable
internal fun SettingsHubContent(
    entries: List<SettingsHubEntry>,
    onOpenCategory: (String) -> Unit,
    onBack: () -> Unit,
) {
    val tokens = MaterialTheme.hapiTokens
    val rows = entries.map { entry ->
        SettingsIndexEntry(
            label = stringResource(entry.titleRes),
            description = entry.descriptionRes?.let { stringResource(it) },
            onClick = { onOpenCategory(entry.route) },
        )
    }
    Column(Modifier.fillMaxSize().background(tokens.bg).navigationBarsPadding()) {
        SettingsHeader(title = stringResource(R.string.settings_title), onBack = onBack)
        SettingsIndex(rows, Modifier.weight(1f))
    }
}
