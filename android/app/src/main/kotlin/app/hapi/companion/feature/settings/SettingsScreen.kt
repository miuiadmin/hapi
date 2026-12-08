package app.hapi.companion.feature.settings

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import app.hapi.companion.ui.components.HapiButton
import app.hapi.companion.ui.components.HapiButtonSize
import app.hapi.companion.ui.components.HapiIcons
import app.hapi.companion.ui.components.HapiToastWords
import app.hapi.companion.ui.components.LocalHapiToasts
import androidx.compose.material3.RadioButton
import app.hapi.companion.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.os.LocaleListCompat
import app.hapi.companion.BuildConfig
import app.hapi.companion.R
import app.hapi.companion.ui.theme.ColorThemePreset
import app.hapi.companion.ui.theme.HapiPalette
import app.hapi.companion.ui.theme.hapiTokens
import app.hapi.protocol.wire.SUPPORTED_PROTOCOL_VERSION
import app.hapi.protocol.wire.TranscriptionProviderInfo
import app.hapi.protocol.wire.UpdateHubSettingsRequest
import app.hapi.companion.ui.components.HapiAlertDialog
import app.hapi.companion.ui.components.HapiDialogConfirmButton
import app.hapi.companion.ui.components.HapiDialogDismissButton
import app.hapi.companion.ui.theme.hapi
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


/**
 * General subpage of the settings hub (P2 IA): the catch-all category for
 * everything without a dedicated category on this branch — Appearance (theme
 * mode + color theme + Material You), Language, Dictation (provider +
 * language when the hub offers standard transcription), the Machines entry,
 * the owner-only hub switches (web Settings → General parity: session
 * summaries, per-turn title rewrite and peer-session tools where the hub
 * speaks the fork extension), and About (app/protocol versions + hub
 * health). The former owner-only Usage/Storage rows moved hub-level (see
 * [SettingsHubCatalog]); their owner gate is unchanged.
 * mode + color theme + Material You), Language, and About (app/protocol
 * versions + hub health). The former owner-only Usage/Storage rows moved
 * hub-level (see [SettingsHubCatalog]); their owner gate is unchanged.
 */
@Composable
fun SettingsGeneralScreen(
    viewModel: SettingsViewModel,
    dictation: DictationSettingsViewModel,
    onOpenMachines: () -> Unit,
    onBack: () -> Unit,
) {
    val theme by viewModel.themeSettings.collectAsState()
    val language by viewModel.language.collectAsState()
    val isOwner by viewModel.isOwner.collectAsState()
    val hubInfo by viewModel.hubInfo.collectAsState()
    val hubSettings by viewModel.hubSettings.collectAsState()
    val hubSettingsSaveError by viewModel.hubSettingsSaveError.collectAsState()
    val hubFeatures by viewModel.hubFeatures.collectAsState()
    val githubPrAwarenessPending by viewModel.githubPrAwarenessPending.collectAsState()
    val githubPrAwarenessError by viewModel.githubPrAwarenessError.collectAsState()
    val dictationState by dictation.state.collectAsState()
    val fallbackUrls by viewModel.fallbackUrls.collectAsState()
    val activeBaseUrl by viewModel.activeBaseUrl.collectAsState()
    val backupImportError by viewModel.backupImportError.collectAsState()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toasts = LocalHapiToasts.current
    var pendingExportJson by remember { mutableStateOf<String?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val payload = pendingExportJson
        pendingExportJson = null
        if (uri == null || payload == null) return@rememberLauncherForActivityResult
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(payload.toByteArray(Charsets.UTF_8))
                    }
                }
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        input.readBytes().toString(Charsets.UTF_8)
                    }
                }.getOrNull()
            }
            val importedLang = if (raw != null) viewModel.importBackupJson(raw) else null
            if (importedLang != null) {
                AppCompatDelegate.setApplicationLocales(
                    LocaleListCompat.forLanguageTags(importedLang.localeTags),
                )
                toasts.show(
                    HapiToastWords(
                        title = context.getString(R.string.settings_about_backup_imported),
                    ),
                )
            }
        }
    }

    LaunchedEffect(dictation) { dictation.start() }
    val cursorRetry by viewModel.cursorRetry.collectAsState()

    SettingsGeneralContent(
        theme = theme,
        language = language,
        hubUrl = viewModel.hubUrl,
        activeBaseUrl = activeBaseUrl,
        fallbackUrls = fallbackUrls,
        canEditFallbackUrls = viewModel.canEditFallbackUrls,
        onSaveFallbackUrls = viewModel::updateFallbackUrlsInput,
        hubInfo = hubInfo,
        isOwner = isOwner,
        hubSettings = hubSettings,
        hubSettingsSaveError = hubSettingsSaveError,
        onUpdateHubSettings = viewModel::updateHubSettings,
        hubFeatures = hubFeatures,
        githubPrAwarenessPending = githubPrAwarenessPending,
        githubPrAwarenessError = githubPrAwarenessError,
        onSetGithubPrAwareness = viewModel::setGithubPrAwareness,
        dictationState = dictationState,
        onSetDictationProvider = dictation::setProvider,
        onSetDictationLanguage = dictation::setLanguage,
        onOpenMachines = onOpenMachines,
        onSetThemeMode = viewModel::setThemeMode,
        onSetDynamicColor = viewModel::setDynamicColor,
        onSetPreset = viewModel::setPreset,
        onSetLanguage = viewModel::setLanguage,
        onRetryHubInfo = viewModel::retryHubInfo,
        cursorRetry = cursorRetry,
        onSetCursorRetry = viewModel::setCursorRetry,
        onRefreshCursorRetry = viewModel::refreshCursorRetry,
        backupSupported = viewModel.canTransferSettings,
        backupImportError = backupImportError,
        onExportBackup = {
            scope.launch {
                val payload = viewModel.exportBackupJson() ?: return@launch
                pendingExportJson = payload
                exportLauncher.launch("hapi-settings-${LocalDate.now()}.json")
            }
        },
        onImportBackup = {
            viewModel.clearBackupImportError()
            importLauncher.launch(arrayOf("application/json", "*/*"))
        },
        onBack = onBack,
    )
}

/** State-injected body of [SettingsGeneralScreen] — previewable without a VM. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsGeneralContent(
    theme: ThemeSettings,
    language: AppLanguage,
    hubUrl: String,
    activeBaseUrl: String = hubUrl,
    fallbackUrls: List<String> = emptyList(),
    canEditFallbackUrls: Boolean = false,
    onSaveFallbackUrls: (String) -> Unit = {},
    hubInfo: HubInfoState,
    isOwner: Boolean,
    hubSettings: HubSettingsState?,
    hubSettingsSaveError: String?,
    onUpdateHubSettings: (UpdateHubSettingsRequest) -> Unit,
    hubFeatures: HubFeaturesState? = null,
    githubPrAwarenessPending: Boolean = false,
    githubPrAwarenessError: String? = null,
    onSetGithubPrAwareness: (Boolean) -> Unit = {},
    dictationState: DictationSettingsUiState,
    onSetDictationProvider: (String) -> Unit,
    onSetDictationLanguage: (String?) -> Unit,
    onOpenMachines: () -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetDynamicColor: (Boolean) -> Unit,
    onSetPreset: (ColorThemePreset) -> Unit,
    onSetLanguage: (AppLanguage) -> Unit,
    onRetryHubInfo: () -> Unit,
    cursorRetry: CursorRetrySetting = CursorRetrySetting(),
    onSetCursorRetry: (Boolean) -> Unit = {},
    onRefreshCursorRetry: () -> Unit = {},
    backupSupported: Boolean = false,
    backupImportError: Boolean = false,
    onExportBackup: () -> Unit = {},
    onImportBackup: () -> Unit = {},
    onBack: () -> Unit,
) {
    var showDictationProviderDialog by rememberSaveable { mutableStateOf(false) }
    var showDictationLanguageDialog by rememberSaveable { mutableStateOf(false) }
    var showFallbackUrlsDialog by rememberSaveable { mutableStateOf(false) }

    SettingsPage(
        title = stringResource(R.string.settings_category_general),
        onBack = onBack,
        description = stringResource(R.string.settings_category_general_summary),
    ) {
        SettingsSection(title = stringResource(R.string.settings_section_appearance)) {
            // web: the display mode is a two-column grid of the modes, the chosen
            // one in the link color (no dialog).
            SettingsChoiceGroup(
                label = stringResource(R.string.settings_theme),
                options = ThemeMode.entries.map { mode ->
                    SettingsChoice(value = mode, label = stringResource(themeModeLabelRes(mode)))
                },
                selected = theme.mode,
                onSelect = onSetThemeMode,
            )
            SettingsDivider()
            // web `ColorThemePicker`: every theme with its light/dark swatch.
            SettingsChoiceGroup(
                label = stringResource(R.string.settings_color_theme),
                options = ColorThemePreset.entries.map { preset ->
                    SettingsChoice(
                        value = preset,
                        label = stringResource(colorThemePresetLabelRes(preset)),
                        swatch = colorThemePresetSwatch(preset),
                    )
                },
                selected = theme.preset,
                onSelect = onSetPreset,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Material You cannot run under the OLED scheme or a color
                // theme preset (both pin their own palettes), so the switch
                // reflects that and explains why it is off.
                val dynamicColorAvailable =
                    theme.mode != ThemeMode.OLED && theme.preset == ColorThemePreset.DEFAULT
                SettingsDivider()
                SettingsSwitchRow(
                    label = stringResource(R.string.settings_dynamic_color),
                    description = stringResource(
                        when {
                            theme.mode == ThemeMode.OLED -> R.string.settings_dynamic_color_oled_note
                            theme.preset != ColorThemePreset.DEFAULT ->
                                R.string.settings_dynamic_color_preset_note
                            else -> R.string.settings_dynamic_color_description
                        }
                    ),
                    checked = theme.dynamicColor && dynamicColorAvailable,
                    enabled = dynamicColorAvailable,
                    onCheckedChange = onSetDynamicColor,
                )
            }
        }

        // The Cursor automatic retry setting: a switch while the hub reports
        // it, otherwise a row that asks again.
        if (cursorRetry.enabled != null || cursorRetry.error != null) {
            SettingsSection(title = "Cursor") {
                if (cursorRetry.enabled != null) {
                    SettingsSwitchRow(
                        label = stringResource(R.string.settings_cursor_retry),
                        checked = cursorRetry.enabled,
                        enabled = !cursorRetry.pending,
                        onCheckedChange = onSetCursorRetry,
                    )
                } else {
                    SettingsLinkRow(
                        label = stringResource(R.string.settings_cursor_retry),
                        value = stringResource(R.string.settings_retry),
                        onClick = onRefreshCursorRetry,
                    )
                }
                cursorRetry.error?.takeIf { it.isNotBlank() }?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }

        SettingsSection(title = stringResource(R.string.settings_section_language)) {
            // web: a two-column grid of the languages under the section's own
            // title, with no label of its own (`hideLabel`).
            SettingsChoiceGroup(
                label = stringResource(R.string.settings_language),
                showLabel = false,
                options = AppLanguage.entries.map { choice ->
                    SettingsChoice(value = choice, label = languageLabel(choice))
                },
                selected = language,
                onSelect = { choice ->
                    onSetLanguage(choice)
                    // Apply immediately (B-M5a): appcompat recreates the activity
                    // with the new locale and, thanks to autoStoreLocales in the
                    // manifest, re-applies it on every cold start. The DataStore
                    // write above keeps the settings row in sync.
                    AppCompatDelegate.setApplicationLocales(
                        LocaleListCompat.forLanguageTags(choice.localeTags),
                    )
                },
            )
        }

        // Web: the owner's GitHub PR awareness, from the hub's features — where the hub's environment pins it, the
        // switch stays as it is and says so.
        if (isOwner) {
            val awareness = (hubFeatures as? HubFeaturesState.Loaded)?.features?.githubPrAwareness
            val awarenessError = githubPrAwarenessError
            SettingsSection(title = stringResource(R.string.settings_github_pr_awareness)) {
                SettingsSwitchRow(
                    label = stringResource(R.string.settings_github_pr_awareness),
                    description = when {
                        awarenessError != null -> awarenessError
                        awareness?.source == "env" -> stringResource(R.string.settings_github_pr_awareness_env_pinned)
                        else -> stringResource(R.string.settings_github_pr_awareness_desc)
                    },
                    checked = awareness?.enabled == true,
                    enabled = awareness != null && awareness.source != "env" && !githubPrAwarenessPending,
                    onCheckedChange = onSetGithubPrAwareness,
                )
            }
        }

        if (isOwner && hubSettings is HubSettingsState.Loaded) {
            val settings = (hubSettings as HubSettingsState.Loaded).settings

            // Web: only where the hub has a translation provider; a hub that predates the setting omits it.
            if ((hubFeatures as? HubFeaturesState.Loaded)?.features?.inputTranslationAvailable == true) {
                settings.translateInputByDefault?.let { translate ->
                    SettingsSection(title = stringResource(R.string.settings_section_input_translation)) {
                        SettingsSwitchRow(
                            label = stringResource(R.string.settings_translate_input_by_default),
                            description = stringResource(R.string.settings_translate_input_by_default_desc),
                            checked = translate,
                            enabled = true,
                            onCheckedChange = { checked ->
                                onUpdateHubSettings(UpdateHubSettingsRequest(translateInputByDefault = checked))
                            },
                        )
                    }
                }
            }

            // Web twin: settings/general.tsx — sections render only when
            // the query has data; the fork's extra fields are absent on
            // upstream hubs (null ⇒ hide, matching upstream web).
            SettingsSection(title = stringResource(R.string.settings_section_summaries), description = stringResource(R.string.settings_summaries_description)) {
                SettingsSwitchRow(
                    label = stringResource(R.string.settings_summary_contract),
                    description = stringResource(R.string.settings_summary_contract_desc),
                    checked = settings.sessionSummaryContract,
                    enabled = true,
                    onCheckedChange = { checked ->
                        onUpdateHubSettings(
                            UpdateHubSettingsRequest(sessionSummaryContract = checked),
                        )
                    },
                )
                SettingsDivider()
                SettingsSwitchRow(
                    label = stringResource(R.string.settings_summary_in_chat),
                    description = stringResource(R.string.settings_summary_in_chat_desc),
                    checked = settings.sessionSummaryInChat,
                    enabled = true,
                    onCheckedChange = { checked ->
                        onUpdateHubSettings(
                            UpdateHubSettingsRequest(sessionSummaryInChat = checked),
                        )
                    },
                )
            }

            settings.autoTitlePerTurn?.let { autoTitle ->
                SettingsSection(title = stringResource(R.string.settings_section_titles), description = stringResource(R.string.settings_titles_description)) {
                    SettingsSwitchRow(
                        label = stringResource(R.string.settings_auto_title_per_turn),
                        description = stringResource(R.string.settings_auto_title_per_turn_desc),
                        checked = autoTitle,
                        enabled = true,
                        onCheckedChange = { checked ->
                            onUpdateHubSettings(
                                UpdateHubSettingsRequest(autoTitlePerTurn = checked),
                            )
                        },
                    )
                }
            }

            settings.disablePeerTools?.let { disablePeerTools ->
                SettingsSection(
                    title = stringResource(R.string.settings_section_peer_tools),
                    description = stringResource(R.string.settings_peer_tools_description),
                ) {
                    SettingsSwitchRow(
                        label = stringResource(R.string.settings_disable_peer_tools),
                        description = stringResource(R.string.settings_disable_peer_tools_desc),
                        checked = disablePeerTools,
                        enabled = true,
                        onCheckedChange = { checked ->
                            onUpdateHubSettings(
                                UpdateHubSettingsRequest(disablePeerTools = checked),
                            )
                        },
                    )
                    // Web: only meaningful while the tools are off for everyone else; one field per request.
                    if (disablePeerTools) {
                        SettingsDivider()
                        SettingsSwitchRow(
                            label = stringResource(R.string.settings_peer_tools_bots_only),
                            description = stringResource(R.string.settings_peer_tools_bots_only_desc),
                            // A hub that predates the field omits it; that reads as off.
                            checked = settings.peerToolsBotsOnly == true,
                            enabled = true,
                            onCheckedChange = { checked ->
                                onUpdateHubSettings(UpdateHubSettingsRequest(peerToolsBotsOnly = checked))
                            },
                        )
                    }
                }
            }

            settings.telemetryLevel?.let { level ->
                // Web: an opt-in switch — on is level 1, off is 0; where the hub's environment pins the level, it says so.
                val pinned = settings.telemetryLevelSource == "env"
                SettingsSection(
                    title = stringResource(R.string.settings_section_developer_mode),
                    description = stringResource(R.string.settings_developer_mode_description),
                ) {
                    SettingsSwitchRow(
                        label = stringResource(R.string.settings_telemetry),
                        description = stringResource(if (pinned) R.string.settings_telemetry_env_pinned else R.string.settings_telemetry_desc),
                        checked = level > 0,
                        enabled = !pinned,
                        onCheckedChange = { checked ->
                            onUpdateHubSettings(UpdateHubSettingsRequest(telemetryLevel = if (checked) 1 else 0))
                        },
                    )
                }
            }

            // Web: the agents block — the hub's defaults for a new session and for a peer spawn.
            settings.peerSpawnDefaults?.let { defaults ->
                SpawnDefaultsSection(
                    defaults,
                    onChange = { next -> onUpdateHubSettings(UpdateHubSettingsRequest(peerSpawnDefaults = next)) },
                )
            }

            if (hubSettingsSaveError != null) {
                Text(
                    text = stringResource(R.string.settings_hub_save_failed, hubSettingsSaveError!!),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        // Hidden until the hub confirms a standard-capable provider — the
        // chat mic button follows the same availability rule.
        if (dictationState.loaded && dictationState.providers.isNotEmpty()) {
            SettingsSection(title = stringResource(R.string.settings_section_dictation)) {
                SettingsLinkRow(
                    label = stringResource(R.string.settings_dictation_provider),
                    value = dictationState.providers
                        .firstOrNull { it.id == dictationState.resolvedProviderId }
                        ?.label,
                    onClick = { showDictationProviderDialog = true },
                )
                SettingsDivider()
                SettingsLinkRow(
                    label = stringResource(R.string.settings_dictation_language),
                    value = dictationLanguageValue(dictationState.language),
                    onClick = { showDictationLanguageDialog = true },
                )
            }
        }

        SettingsSection(title = stringResource(R.string.settings_machines)) {
            SettingsLinkRow(
                label = stringResource(R.string.settings_machines),
                description = stringResource(R.string.settings_machines_summary),
                onClick = onOpenMachines,
            )
        }

        SettingsSection(title = stringResource(R.string.settings_section_about)) {
            SettingsWebsiteRow()
            SettingsDivider()
            SettingsRow(
                label = stringResource(R.string.settings_app_version),
                value = BuildConfig.VERSION_NAME,
            )
            SettingsDivider()
            SettingsRow(
                label = stringResource(R.string.settings_protocol_version),
                value = SUPPORTED_PROTOCOL_VERSION.toString(),
            )
            SettingsDivider()
            // The row is a link only while the hub is unreachable (tap to retry).
            val unreachable = hubInfo is HubInfoState.Failed
            SettingsRow(
                label = stringResource(R.string.settings_hub),
                value = hubUrl,
                description = when (val info = hubInfo) {
                    is HubInfoState.Loading -> stringResource(R.string.settings_hub_checking)
                    is HubInfoState.Loaded -> stringResource(
                        R.string.settings_hub_health,
                        info.health.status,
                        info.health.protocolVersion,
                    )
                    is HubInfoState.Failed -> stringResource(R.string.settings_hub_unreachable)
                },
                onClick = if (unreachable) onRetryHubInfo else null,
                trailing = if (unreachable) {
                    { Icon(imageVector = HapiIcons.Chevron, contentDescription = null, tint = MaterialTheme.hapi.hint, modifier = Modifier.size(16.dp)) }
                } else {
                    null
                },
            )
            if (canEditFallbackUrls) {
                SettingsDivider()
                val activeNote = if (activeBaseUrl != hubUrl) {
                    stringResource(R.string.settings_hub_fallback_active_note, activeBaseUrl)
                } else {
                    stringResource(R.string.settings_hub_fallback_urls_description)
                }
                SettingsRow(
                    label = stringResource(R.string.settings_hub_fallback_urls),
                    value = if (fallbackUrls.isEmpty()) {
                        stringResource(R.string.settings_hub_fallback_urls_none)
                    } else {
                        fallbackUrls.joinToString(", ")
                    },
                    description = activeNote,
                    onClick = { showFallbackUrlsDialog = true },
                    trailing = {
                        Icon(
                            imageVector = HapiIcons.Chevron,
                            contentDescription = null,
                            tint = MaterialTheme.hapi.hint,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
            }
            if (backupSupported) {
                SettingsDivider()
                SettingsRow(
                    label = stringResource(R.string.settings_about_backup_title),
                    description = stringResource(R.string.settings_about_backup_description),
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            HapiButton(
                                label = stringResource(R.string.settings_about_backup_export),
                                onClick = onExportBackup,
                                size = HapiButtonSize.Small,
                                modifier = Modifier.testTag("settings-backup-export"),
                            )
                            HapiButton(
                                label = stringResource(R.string.settings_about_backup_import),
                                onClick = onImportBackup,
                                size = HapiButtonSize.Small,
                                modifier = Modifier.testTag("settings-backup-import"),
                            )
                        }
                    },
                )
                if (backupImportError) {
                    val errorTint = if (MaterialTheme.hapiTokens.isDark) HapiPalette.red400 else HapiPalette.red600
                    Text(
                        text = stringResource(R.string.settings_about_backup_import_error),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = errorTint,
                        modifier = Modifier
                            .padding(horizontal = 14.dp)
                            .padding(bottom = 12.dp)
                            .testTag("settings-backup-import-error"),
                    )
                }
            }
            SettingsDivider()
            app.hapi.companion.ui.components.PrivacyPolicyLink()
        }
    }

    if (showFallbackUrlsDialog) {
        FallbackUrlsDialog(
            initialValue = fallbackUrls.joinToString(", "),
            onSave = { input ->
                showFallbackUrlsDialog = false
                onSaveFallbackUrls(input)
            },
            onDismiss = { showFallbackUrlsDialog = false },
        )
    }

    if (showDictationProviderDialog) {
        DictationProviderDialog(
            providers = dictationState.providers,
            selectedId = dictationState.resolvedProviderId,
            onSelect = { providerId ->
                showDictationProviderDialog = false
                onSetDictationProvider(providerId)
            },
            onDismiss = { showDictationProviderDialog = false },
        )
    }

    if (showDictationLanguageDialog) {
        DictationLanguageDialog(
            selectedCode = dictationState.language,
            onSelect = { code ->
                showDictationLanguageDialog = false
                onSetDictationLanguage(code)
            },
            onDismiss = { showDictationLanguageDialog = false },
        )
    }
}

@Composable
internal fun SettingsWebsiteRow() {
    val uriHandler = LocalUriHandler.current
    SettingsRow(
        label = stringResource(R.string.settings_about_website),
        trailing = { Text("hapi.run", color = MaterialTheme.hapiTokens.link) },
        onClick = { runCatching { uriHandler.openUri("https://hapi.run") } },
        modifier = Modifier.testTag("settings-about-website"),
    )
}

// ---------------------------------------------------------------- dialogs --

/** Dialog to configure comma-separated fallback origins for multi-URL failover (OPT-20). */
@Composable
private fun FallbackUrlsDialog(
    initialValue: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by rememberSaveable(initialValue) { mutableStateOf(initialValue) }
    HapiAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_hub_fallback_urls)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.settings_hub_fallback_urls_dialog_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.hapi.hint,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = { Text(stringResource(R.string.settings_hub_fallback_urls_placeholder)) },
                    singleLine = false,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            HapiDialogConfirmButton(stringResource(R.string.settings_save), onClick = { onSave(draft) })
        },
        dismissButton = {
            HapiDialogDismissButton(stringResource(R.string.settings_cancel), onClick = onDismiss)
        },
    )
}

/** Transcription provider picker — the hub's standard-capable entries only. */
@Composable
private fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

/** Transcription provider picker — the hub's standard-capable entries only. */
@Composable
private fun DictationProviderDialog(
    providers: List<TranscriptionProviderInfo>,
    selectedId: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    HapiAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_dictation_provider)) },
        text = {
            Column {
                providers.forEach { provider ->
                    RadioRow(
                        label = provider.label,
                        selected = provider.id == selectedId,
                        onClick = { onSelect(provider.id) },
                    )
                }
            }
        },
        confirmButton = {
            HapiDialogConfirmButton(stringResource(R.string.settings_cancel), onClick = onDismiss)
        },
    )
}

/** Dictation language picker: localized Auto-detect row + native-name rows. */
@Composable
private fun DictationLanguageDialog(
    selectedCode: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    HapiAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_dictation_language)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                RadioRow(
                    label = stringResource(R.string.settings_dictation_language_auto),
                    selected = selectedCode == null,
                    onClick = { onSelect(null) },
                )
                DICTATION_LANGUAGES.forEach { language ->
                    RadioRow(
                        label = language.label,
                        selected = language.code == selectedCode,
                        onClick = { onSelect(language.code) },
                    )
                }
            }
        },
        confirmButton = {
            HapiDialogConfirmButton(stringResource(R.string.settings_cancel), onClick = onDismiss)
        },
    )
}

/** Language row value: catalog label, or Auto-detect for null. */
@Composable
private fun dictationLanguageValue(code: String?): String =
    findDictationLanguage(code)?.label ?: stringResource(R.string.settings_dictation_language_auto)


private fun themeModeLabelRes(mode: ThemeMode): Int = when (mode) {
    ThemeMode.SYSTEM -> R.string.settings_theme_system
    ThemeMode.LIGHT -> R.string.settings_theme_light
    ThemeMode.DARK -> R.string.settings_theme_dark
    ThemeMode.OLED -> R.string.settings_theme_oled
}

private fun colorThemePresetLabelRes(preset: ColorThemePreset): Int = when (preset) {
    ColorThemePreset.DEFAULT -> R.string.settings_color_theme_default
    ColorThemePreset.NOTION -> R.string.settings_color_theme_notion
    ColorThemePreset.ONE -> R.string.settings_color_theme_one
    ColorThemePreset.PROOF -> R.string.settings_color_theme_proof
    ColorThemePreset.RAYCAST -> R.string.settings_color_theme_raycast
    ColorThemePreset.ROSE_PINE -> R.string.settings_color_theme_rose_pine
    ColorThemePreset.SOLARIZED -> R.string.settings_color_theme_solarized
    ColorThemePreset.VERCEL -> R.string.settings_color_theme_vercel
    ColorThemePreset.VS_CODE_PLUS -> R.string.settings_color_theme_vs_code_plus
    ColorThemePreset.XCODE -> R.string.settings_color_theme_xcode
    ColorThemePreset.LINEAR -> R.string.settings_color_theme_linear
    ColorThemePreset.LOBSTER -> R.string.settings_color_theme_lobster
    ColorThemePreset.MATERIAL -> R.string.settings_color_theme_material
    ColorThemePreset.MATRIX -> R.string.settings_color_theme_matrix
    ColorThemePreset.MONOKAI -> R.string.settings_color_theme_monokai
    ColorThemePreset.NIGHT_OWL -> R.string.settings_color_theme_night_owl
    ColorThemePreset.NORD -> R.string.settings_color_theme_nord
}

/**
 * Language names are shown in their own language (standard picker
 * convention), so they are string literals, not resources; only the
 * follow-system row translates with the app language.
 */
@Composable
private fun languageLabel(language: AppLanguage): String = when (language) {
    AppLanguage.SYSTEM -> stringResource(R.string.settings_language_system)
    AppLanguage.ENGLISH -> "English"
    AppLanguage.SIMPLIFIED_CHINESE -> "简体中文"
    AppLanguage.RUSSIAN -> "Русский"
    AppLanguage.JAPANESE -> "日本語"
}
