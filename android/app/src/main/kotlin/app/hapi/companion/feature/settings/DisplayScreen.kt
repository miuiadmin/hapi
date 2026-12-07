package app.hapi.companion.feature.settings

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import app.hapi.companion.R

/**
 * Display subpage of the settings hub (P2): the web `/settings/display` page
 * scoped to this roadmap slice — session-list preferences (preview limit,
 * active-only, pin-in-progress, status mode), the eleven session-header
 * metadata switches, and the font-scale tiers. Appearance (theme/Material You) stays
 * on the General subpage; fields whose Android consumption surface has not
 * landed on this branch still persist here, defaults aligned with the web.
 */
@Composable
fun SettingsDisplayScreen(
    viewModel: DisplayViewModel,
    onBack: () -> Unit,
) {
    val settings by viewModel.settings.collectAsState()

    SettingsDisplayContent(
        settings = settings,
        onSetSessionPreviewLimit = viewModel::setSessionPreviewLimit,
        onSetShowActiveSessionsOnly = viewModel::setShowActiveSessionsOnly,
        onSetPinInProgressSessions = viewModel::setPinInProgressSessions,
        onSetPinInProgressMode = viewModel::setPinInProgressMode,
        onSetKeepUnreadSessionsVisible = viewModel::setKeepUnreadSessionsVisible,
        onSetCompactRows = viewModel::setCompactRows,
        onSetShowPresenceBadge = viewModel::setShowPresenceBadge,
        onSetEagerLoading = viewModel::setEagerLoading,
        onSetBaselineMode = viewModel::setBaselineMode,
        onSetSessionListStatusMode = viewModel::setSessionListStatusMode,
        onSetFontScale = viewModel::setFontScale,
        onSetHeaderMetadata = viewModel::setHeaderMetadata,
        onBack = onBack,
    )
}

/** State-injected body of [SettingsDisplayScreen] — previewable without a VM. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsDisplayContent(
    settings: DisplaySettings,
    onSetSessionPreviewLimit: (Int) -> Unit,
    onSetShowActiveSessionsOnly: (Boolean) -> Unit,
    onSetPinInProgressSessions: (Boolean) -> Unit,
    onSetSessionListStatusMode: (SessionListStatusMode) -> Unit,
    onSetFontScale: (AppFontScale) -> Unit,
    onSetHeaderMetadata: (SessionHeaderMetadata) -> Unit,
    onBack: () -> Unit,
    onSetPinInProgressMode: (PinInProgressMode) -> Unit = { onSetPinInProgressSessions(it != PinInProgressMode.OFF) },
    onSetKeepUnreadSessionsVisible: (Boolean) -> Unit = {},
    onSetCompactRows: (Boolean) -> Unit = {},
    onSetShowPresenceBadge: (Boolean) -> Unit = {},
    onSetEagerLoading: (Boolean) -> Unit = {},
    onSetBaselineMode: (Boolean) -> Unit = {},
) {
    SettingsPage(
        title = stringResource(R.string.settings_category_display),
        onBack = onBack,
        description = stringResource(R.string.settings_category_display_summary),
    ) {
        SettingsSection(title = stringResource(R.string.settings_section_display_sessions)) {
            StepperRow(
                label = stringResource(R.string.settings_display_preview_limit),
                description = stringResource(R.string.settings_display_preview_limit_description),
                value = settings.sessionPreviewLimit,
                onValueChange = onSetSessionPreviewLimit,
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_active_only),
                description = stringResource(R.string.settings_display_active_only_description),
                checked = settings.showActiveSessionsOnly,
                onCheckedChange = onSetShowActiveSessionsOnly,
            )
            SettingsDivider()
            SettingsChoiceGroup(
                label = stringResource(R.string.settings_display_pin_in_progress),
                description = stringResource(R.string.settings_display_pin_in_progress_description),
                options = PinInProgressMode.entries.map {
                    SettingsChoice(value = it, label = stringResource(pinInProgressModeLabelRes(it)))
                },
                selected = settings.pinInProgressMode,
                onSelect = onSetPinInProgressMode,
                columns = 3,
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_keep_unread),
                description = stringResource(R.string.settings_display_keep_unread_description),
                checked = settings.keepUnreadSessionsVisible,
                onCheckedChange = onSetKeepUnreadSessionsVisible,
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_compact_rows),
                description = stringResource(R.string.settings_display_compact_rows_description),
                checked = settings.compactRows,
                onCheckedChange = onSetCompactRows,
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_show_presence_badge),
                description = stringResource(R.string.settings_display_show_presence_badge_description),
                checked = settings.showPresenceBadge,
                onCheckedChange = onSetShowPresenceBadge,
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_eager_loading),
                description = stringResource(R.string.settings_display_eager_loading_description),
                checked = settings.eagerLoading,
                onCheckedChange = onSetEagerLoading,
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_baseline_mode),
                description = stringResource(R.string.settings_display_baseline_mode_description),
                checked = settings.baselineMode,
                onCheckedChange = onSetBaselineMode,
            )
            SettingsDivider()
            ChoiceRow(
                label = stringResource(R.string.settings_display_status_mode),
                options = SessionListStatusMode.entries.map {
                    ChoiceOption(label = stringResource(statusModeLabelRes(it)), value = it)
                },
                selected = settings.sessionListStatusMode,
                onSelect = onSetSessionListStatusMode,
            )
        }

        // web: the switches in its order — labels, agent, project, machine,
        // active time, model, effort, fast mode, created, updated, worktree.
        SettingsSection(
            title = stringResource(R.string.settings_section_header_metadata),
            description = stringResource(R.string.settings_section_header_metadata_description),
        ) {
            val meta = settings.headerMetadata
            SwitchRow(
                label = stringResource(R.string.settings_display_meta_show_labels),
                checked = meta.showLabels,
                onCheckedChange = { onSetHeaderMetadata(meta.copy(showLabels = it)) },
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_meta_agent),
                checked = meta.agent,
                onCheckedChange = { onSetHeaderMetadata(meta.copy(agent = it)) },
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_meta_project),
                checked = meta.project,
                onCheckedChange = { onSetHeaderMetadata(meta.copy(project = it)) },
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_meta_machine),
                checked = meta.machine,
                onCheckedChange = { onSetHeaderMetadata(meta.copy(machine = it)) },
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_meta_last_active),
                checked = meta.lastActive,
                onCheckedChange = { onSetHeaderMetadata(meta.copy(lastActive = it)) },
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_meta_model),
                checked = meta.model,
                onCheckedChange = { onSetHeaderMetadata(meta.copy(model = it)) },
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_meta_reasoning),
                checked = meta.reasoning,
                onCheckedChange = { onSetHeaderMetadata(meta.copy(reasoning = it)) },
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_meta_fast_mode),
                checked = meta.fastMode,
                onCheckedChange = { onSetHeaderMetadata(meta.copy(fastMode = it)) },
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_meta_created_at),
                checked = meta.createdAt,
                onCheckedChange = { onSetHeaderMetadata(meta.copy(createdAt = it)) },
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_meta_updated_at),
                checked = meta.updatedAt,
                onCheckedChange = { onSetHeaderMetadata(meta.copy(updatedAt = it)) },
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_display_meta_worktree),
                checked = meta.worktree,
                onCheckedChange = { onSetHeaderMetadata(meta.copy(worktree = it)) },
            )
        }

        SettingsSection(title = stringResource(R.string.settings_section_display_typography)) {
            // web: the six sizes in one row of 12px cells (`columns={6}`).
            ChoiceRow(
                label = stringResource(R.string.settings_display_font_scale),
                options = AppFontScale.entries.map { ChoiceOption(label = it.label, value = it) },
                selected = settings.fontScale,
                onSelect = onSetFontScale,
                columns = 6,
            )
        }
    }
}

// ------------------------------------------------------------- parts --
@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    description: String? = null,
) {
    SettingsSwitchRow(label = label, checked = checked, onCheckedChange = onCheckedChange, description = description)
}

/**
 * The web's session preview limit row: the label, and its number control at
 * the end (`SessionPreviewLimitControl`). The buttons disable at the bounds;
 * every change is clamped anyway so a racing stale value can never escape
 * the range.
 */
@Composable
private fun StepperRow(
    label: String,
    description: String,
    value: Int,
    onValueChange: (Int) -> Unit,
) {
    val decrease = stringResource(R.string.settings_display_preview_limit_decrease)
    val increase = stringResource(R.string.settings_display_preview_limit_increase)
    val field = stringResource(R.string.settings_display_preview_limit)
    SettingsRow(
        label = label,
        description = description,
        trailing = {
            SettingsStepper(
                value = value,
                onValueChange = onValueChange,
                min = SessionPreviewLimit.MIN,
                max = SessionPreviewLimit.MAX,
                decreaseLabel = decrease,
                increaseLabel = increase,
                fieldLabel = field,
            )
        },
    )
}

/** One-of-N choice under its label, in the web's grid (`SettingsChoiceGroup`). */
@Composable
private fun <T> ChoiceRow(
    label: String,
    options: List<ChoiceOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    columns: Int = 2,
) {
    SettingsChoiceGroup(
        label = label,
        options = options.map { SettingsChoice(value = it.value, label = it.label) },
        selected = selected,
        onSelect = onSelect,
        columns = columns,
    )
}

private fun statusModeLabelRes(mode: SessionListStatusMode): Int = when (mode) {
    SessionListStatusMode.STANDARD -> R.string.settings_display_status_standard
    SessionListStatusMode.DETAILED -> R.string.settings_display_status_detailed
}

private fun pinInProgressModeLabelRes(mode: PinInProgressMode): Int = when (mode) {
    PinInProgressMode.OFF -> R.string.settings_display_pin_in_progress_off
    PinInProgressMode.JOBS -> R.string.settings_display_pin_in_progress_jobs
    PinInProgressMode.ALL -> R.string.settings_display_pin_in_progress_all
}
