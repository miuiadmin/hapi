package app.hapi.companion.feature.settings

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import app.hapi.companion.R
import app.hapi.companion.feature.chat.ChatSurfaces
import app.hapi.companion.ui.theme.hapiTokens

/**
 * Chat subpage of the settings hub (P2): the web `/settings/chat` page scoped
 * to this roadmap slice — the composer Enter behavior, the concise view, the
 * reasoning and tool-card collapse defaults, and the tool-card / user-bubble
 * surface presets. The web's toolbar-layout and terminal-display fields have no
 * Android surface on this branch and stay out (web-only custom hex pickers
 * likewise; Android offers the shared presets).
 */
@Composable
fun SettingsChatScreen(
    viewModel: ChatSettingsViewModel,
    onBack: () -> Unit,
) {
    val settings by viewModel.settings.collectAsState()

    SettingsChatContent(
        settings = settings,
        onSetEnterBehavior = viewModel::setEnterBehavior,
        onSetReasoningCollapsed = viewModel::setReasoningCollapsed,
        onSetToolCardsCollapsed = viewModel::setToolCardsCollapsed,
        onSetToolGroupBackground = viewModel::setToolGroupBackground,
        onSetUserMessageBackground = viewModel::setUserMessageBackground,
        onSetConciseView = viewModel::setConciseView,
        onSetToolCardDisplayMode = viewModel::setToolCardDisplayMode,
        onBack = onBack,
    )
}

/** State-injected body of [SettingsChatScreen] — previewable without a VM. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsChatContent(
    settings: ChatSettings,
    onSetEnterBehavior: (ComposerEnterBehavior) -> Unit,
    onSetReasoningCollapsed: (Boolean) -> Unit,
    onSetToolCardsCollapsed: (Boolean) -> Unit,
    onSetToolGroupBackground: (ChatSurfaceColor) -> Unit,
    onSetUserMessageBackground: (ChatSurfaceColor) -> Unit,
    onSetConciseView: (Boolean) -> Unit,
    onBack: () -> Unit,
    onSetToolCardDisplayMode: (ToolCardDisplayMode) -> Unit = {},
) {
    SettingsPage(
        title = stringResource(R.string.settings_category_chat),
        onBack = onBack,
        description = stringResource(R.string.settings_category_chat_summary),
    ) {
        SettingsSection(title = stringResource(R.string.settings_section_chat_input)) {
            ChoiceRow(
                label = stringResource(R.string.settings_chat_enter_behavior),
                options = ComposerEnterBehavior.entries.map {
                    ChatChoiceOption(label = stringResource(enterBehaviorLabelRes(it)), value = it)
                },
                selected = settings.enterBehavior,
                onSelect = onSetEnterBehavior,
            )
        }

        SettingsSection(title = stringResource(R.string.settings_section_chat_tools)) {
            // The web's first switch of this section (web `settings.chat.conciseView`).
            SwitchRow(
                label = stringResource(R.string.settings_chat_concise_view),
                description = stringResource(R.string.settings_chat_concise_view_description),
                checked = settings.conciseView,
                onCheckedChange = onSetConciseView,
            )
            SettingsDivider()
            SettingsChoiceGroup(
                label = stringResource(R.string.settings_chat_tool_card_display),
                options = ToolCardDisplayMode.entries.map {
                    SettingsChoice(value = it, label = stringResource(toolCardDisplayModeLabelRes(it)))
                },
                selected = settings.toolCardDisplayMode,
                onSelect = onSetToolCardDisplayMode,
                columns = 3,
            )
            SettingsDivider()
            SwitchRow(
                label = stringResource(R.string.settings_chat_reasoning_collapsed),
                description = stringResource(R.string.settings_chat_reasoning_collapsed_description),
                checked = settings.reasoningCollapsed,
                onCheckedChange = onSetReasoningCollapsed,
            )
            SettingsDivider()
            SettingsSwitchRow(
                label = stringResource(R.string.settings_chat_tool_cards_collapsed),
                description = stringResource(R.string.settings_chat_tool_cards_collapsed_description),
                checked = settings.toolCardsCollapsed,
                onCheckedChange = onSetToolCardsCollapsed,
                enabled = settings.toolCardDisplayMode != ToolCardDisplayMode.GROUPED,
            )
        }

        SettingsSection(title = stringResource(R.string.settings_section_chat_colors)) {
            ColorChoiceRow(
                label = stringResource(R.string.settings_chat_tool_group_background),
                selected = settings.toolGroupBackground,
                onSelect = onSetToolGroupBackground,
                defaultColor = MaterialTheme.hapiTokens.toolGroupBg,
            )
            SettingsDivider()
            ColorChoiceRow(
                label = stringResource(R.string.settings_chat_user_message_background),
                selected = settings.userMessageBackground,
                onSelect = onSetUserMessageBackground,
                defaultColor = MaterialTheme.hapiTokens.chatUserBg,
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

private data class ChatChoiceOption<T>(val label: String, val value: T)

/** One-of-N choice under its label, in the web's grid (`SettingsChoiceGroup`). */
@Composable
private fun <T> ChoiceRow(
    label: String,
    options: List<ChatChoiceOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    SettingsChoiceGroup(
        label = label,
        options = options.map { SettingsChoice(value = it.value, label = it.label) },
        selected = selected,
        onSelect = onSelect,
    )
}

/**
 * Surface-color picker: the web's `ChatSurfaceColorControl` — a two-column
 * grid of the presets, each with a 12px dot of its color in front of the
 * name. The default option shows the color the theme gives that surface.
 */
@Composable
private fun ColorChoiceRow(
    label: String,
    selected: ChatSurfaceColor,
    onSelect: (ChatSurfaceColor) -> Unit,
    /** What the theme paints the surface when no preset is chosen (the default option's dot). */
    defaultColor: Color,
) {
    SettingsChoiceGroup(
        label = label,
        options = ChatSurfaceColor.entries.map { option ->
            SettingsChoice(value = option, label = stringResource(surfaceColorLabelRes(option)), dot = swatchColor(option, defaultColor))
        },
        selected = selected,
        onSelect = onSelect,
    )
}

/** Fixed dot per preset; the default option shows the surface's themed color. */
private fun swatchColor(option: ChatSurfaceColor, defaultColor: Color): Color = when (option) {
    ChatSurfaceColor.DEFAULT -> defaultColor
    ChatSurfaceColor.SOFT_BLUE -> ChatSurfaces.SOFT_BLUE_ACCENT
    ChatSurfaceColor.SOFT_GREEN -> ChatSurfaces.SOFT_GREEN_ACCENT
    ChatSurfaceColor.SOFT_YELLOW -> ChatSurfaces.SOFT_YELLOW_ACCENT
}

private fun enterBehaviorLabelRes(behavior: ComposerEnterBehavior): Int = when (behavior) {
    ComposerEnterBehavior.SEND -> R.string.settings_chat_enter_send
    ComposerEnterBehavior.NEWLINE -> R.string.settings_chat_enter_newline
}

private fun toolCardDisplayModeLabelRes(mode: ToolCardDisplayMode): Int = when (mode) {
    ToolCardDisplayMode.GROUPED -> R.string.settings_chat_tool_card_display_grouped
    ToolCardDisplayMode.COMPACT -> R.string.settings_chat_tool_card_display_compact
    ToolCardDisplayMode.DETAILED -> R.string.settings_chat_tool_card_display_detailed
}

private fun surfaceColorLabelRes(option: ChatSurfaceColor): Int = when (option) {
    ChatSurfaceColor.DEFAULT -> R.string.settings_chat_surface_default
    ChatSurfaceColor.SOFT_BLUE -> R.string.settings_chat_surface_soft_blue
    ChatSurfaceColor.SOFT_GREEN -> R.string.settings_chat_surface_soft_green
    ChatSurfaceColor.SOFT_YELLOW -> R.string.settings_chat_surface_soft_yellow
}
