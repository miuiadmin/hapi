package app.hapi.companion.feature.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import app.hapi.companion.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.hapi.companion.R
import app.hapi.companion.feature.sessions.modelUnavailableReason
import app.hapi.companion.feature.sessions.words
import app.hapi.companion.ui.components.ChatActionButton
import app.hapi.companion.ui.components.ChatActionProminence
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.companion.ui.theme.hapi
import app.hapi.companion.ui.theme.hapiTokens
import app.hapi.protocol.catalog.CatalogOption
import app.hapi.protocol.catalog.CodexCollaborationMode
import app.hapi.protocol.catalog.CopilotAgentMode
import app.hapi.protocol.catalog.ModelCatalog
import app.hapi.protocol.catalog.PermissionMode
import app.hapi.protocol.catalog.PermissionModes
import app.hapi.companion.ui.components.HapiBottomSheet


/**
 * Session config sheet (B-M3b + slice C): permission mode / model / effort /
 * fast mode (codex service tier) / cursor variant sections, catalog-driven per
 * flavor. Pickers apply optimistically through the ViewModel
 * ([ChatViewModel.setPermissionMode] & co.); a flavor without a known catalog
 * simply hides that section (web parity).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionConfigSheet(
    config: SessionConfigUi,
    contextUsage: ContextUsageIndicator?,
    onDismiss: () -> Unit,
    onSetPermissionMode: (PermissionMode) -> Unit,
    onSetModel: (String?) -> Unit,
    onSetEffort: (String?) -> Unit,
    onLoadModelOptions: () -> Unit,
    onSetServiceTier: (String) -> Unit = {},
    /** Terminal→remote hand-over (web `onSwitchToRemote`); null ⇒ no button (tests / previews). */
    onSwitchToRemote: (() -> Unit)? = null,
    /**
     * Web `onShowMoreModels`: the way from the model rows into the hub's
     * model catalog ("Show more models…", the list's last row) for the hub
     * owner; null ⇒ no row. The sheet gives way to it (web closes its
     * settings on the tap), so the screen closes this sheet first.
     */
    onShowMoreModels: (() -> Unit)? = null,
    /** Pi's pick (web `handleModelChange({provider, modelId})`): the pair the runner resolves. */
    onSetPiModel: (provider: String, modelId: String) -> Unit = { _, _ -> },
    /** Codex collaboration mode (web `onCollaborationModeChange`). */
    onSetCollaborationMode: (CodexCollaborationMode) -> Unit = {},
    /** Copilot agent mode (web `onCopilotAgentModeChange`). */
    onSetCopilotAgentMode: (CopilotAgentMode) -> Unit = {},
) {
    // Re-run on flavor change: a reopened session of another flavor must fetch
    // its own catalogs ([ChatViewModel.loadModelOptions] dedupes per flavor).
    LaunchedEffect(config.flavor) { onLoadModelOptions() }

    HapiBottomSheet(onDismissRequest = onDismiss) {
        SessionConfigSheetContent(
            config = config,
            contextUsage = contextUsage,
            onSetPermissionMode = onSetPermissionMode,
            onSetModel = onSetModel,
            onSetEffort = onSetEffort,
            onSetServiceTier = onSetServiceTier,
            onSwitchToRemote = onSwitchToRemote,
            onShowMoreModels = onShowMoreModels,
            onSetPiModel = onSetPiModel,
            onSetCollaborationMode = onSetCollaborationMode,
            onSetCopilotAgentMode = onSetCopilotAgentMode,
        )
    }
}

@Composable
internal fun SessionConfigSheetContent(
    config: SessionConfigUi,
    onSetPermissionMode: (PermissionMode) -> Unit,
    onSetModel: (String?) -> Unit,
    onSetEffort: (String?) -> Unit,
    onSetServiceTier: (String) -> Unit = {},
    contextUsage: ContextUsageIndicator? = null,
    /** Terminal→remote hand-over (web `onSwitchToRemote`); null ⇒ no button (tests / previews). */
    onSwitchToRemote: (() -> Unit)? = null,
    /** Web `onShowMoreModels`; null ⇒ no "Show more models…" row. */
    onShowMoreModels: (() -> Unit)? = null,
    /** Pi's pick, the provider and the model together (web `handleModelChange`). */
    onSetPiModel: (provider: String, modelId: String) -> Unit = { _, _ -> },
    /** Codex collaboration mode (web `onCollaborationModeChange`). */
    onSetCollaborationMode: (CodexCollaborationMode) -> Unit = {},
    /** Copilot agent mode (web `onCopilotAgentModeChange`). */
    onSetCopilotAgentMode: (CopilotAgentMode) -> Unit = {},
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (!config.active) {
            Notice(stringResource(R.string.chat_config_offline_note))
        } else if (config.controlledByUser) {
            Notice(stringResource(R.string.chat_config_terminal_note))
        }

        // The terminal note's answer (web: the composer's switch button,
        // `showSwitchButton = Boolean(controlledByUser && onSwitchToRemote)` —
        // ComposerButtons.tsx renders it as `composer.switchRemote`). It waits
        // while its request is out, and goes with the note once the hub has
        // the session back under remote control; an ordinary session never
        // sees it.
        if (config.controlledByUser && onSwitchToRemote != null) {
            ChatActionButton(
                onClick = onSwitchToRemote,
                // Unconfirmed holds it too: a POST on the stale word would be
                // read by the CLI as the opposite switch.
                enabled = !config.switchRemotePending && !config.switchRemoteUnconfirmed,
                prominence = ChatActionProminence.Primary,
                modifier = Modifier.fillMaxWidth().testTag("chat-config-switch-remote"),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (config.switchRemotePending) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                    Text(stringResource(R.string.chat_config_switch_remote))
                }
            }
            val switchRefusal = config.switchRemoteRefusal
            when {
                // The ack came but the landing did not: not a failure — nothing
                // may be asked again on the stale word, only waited on.
                config.switchRemoteUnconfirmed -> Text(
                    text = stringResource(R.string.chat_config_switch_unconfirmed),
                    color = MaterialTheme.hapi.hint,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                // What the last hand-over was refused with, said under the
                // button for as long as the sheet is open (the toast says it
                // once, as for every change not confirmed; the button is the
                // retry, and it is back — a failure clears the latch at once).
                switchRefusal != null -> Text(
                    text = switchRefusal.words(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }

        // Context remaining lives here rather than in a strip above the
        // composer, which cost a transcript line on every screen.
        if (contextUsage != null) {
            SectionTitle(stringResource(R.string.chat_config_context))
            ContextUsageChip(indicator = contextUsage, modifier = Modifier.padding(vertical = 6.dp))
        }

        // Web parity: the permission section disappears only when the switch
        // callback is withheld — copilot sessions under local terminal
        // control (SessionChat.tsx:2159-2163 hides it via
        // HappyComposer.tsx:1595). Inactive sessions keep switching: web
        // passes `allowSendWhenInactive` unconditionally (SessionChat.tsx:
        // 2140) and the send path auto-resumes, so the offline notice above
        // stays informational only.
        val permissionSwitchWithheld = config.flavor == "copilot" && config.controlledByUser
        if (config.permissionModes.isNotEmpty() && !permissionSwitchWithheld) {
            SectionTitle(stringResource(R.string.chat_config_permission_mode))
            config.permissionModes.forEach { mode ->
                OptionRow(
                    label = mode.label,
                    selected = mode.wireId == (config.permissionMode ?: "default"),
                    tone = mode.tone,
                    onClick = { onSetPermissionMode(mode) },
                )
            }
        }

        val modelOptions = config.modelOptions
        if (modelOptions != null || config.modelOptionsLoading) {
            SectionTitle(stringResource(R.string.chat_config_model))
            if (config.modelOptionsLoading) {
                Row(
                    modifier = Modifier.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(
                        text = stringResource(R.string.chat_config_loading_models),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.hapi.hint,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            } else if (modelOptions.isNullOrEmpty()) {
                Text(
                    text = stringResource(R.string.chat_config_models_unavailable),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.hapi.hint,
                )
            } else {
                val currentModel = normalizedCurrentModel(config)
                // A list the hub's catalog answered marks the session's row itself; any other list is compared by value.
                val listMarksCurrent = modelOptions.any { it.isCurrent }
                // Each gateway's rows under its name; a long list gets a filter and folds its gateways; a gateway
                // that cannot be reached is folded to its name, saying why (web `HappyComposer`'s model menu).
                ModelPickerRows(
                    options = modelOptions,
                    isSelected = { option -> if (listMarksCurrent) option.isCurrent else option.value == currentModel },
                    pickEnabled = { option -> option.enabled && config.modelChangeEnabled },
                    // Why a row the machine cannot use is greyed out, in the page's words.
                    disabledReason = { option -> modelUnavailableReason(context, option.unavailableReason) },
                    onPick = { option ->
                        // Pi's rows carry the provider that sits beside them as their
                        // heading ([CatalogOption.sourceId]): the pick posts the pair,
                        // since a bare id cannot be resolved by the runner.
                        val provider = option.sourceId
                        val modelId = option.value
                        if (config.flavor == "pi" && provider != null && modelId != null) {
                            onSetPiModel(provider, modelId)
                        } else {
                            onSetModel(modelId)
                        }
                    },
                    gatewayReason = { code -> modelUnavailableReason(context, code) },
                )
                // Web: the list's last row, over a hairline, in the link colour —
                // the hub owner's way into the model catalog.
                if (config.showMoreModels && onShowMoreModels != null) {
                    ShowMoreModelsRow(onClick = onShowMoreModels)
                }
            }
        }

        val variantOptions = config.variantOptions
        if (!variantOptions.isNullOrEmpty()) {
            SectionTitle(stringResource(R.string.chat_config_variant))
            val selectedVariant = SessionConfigSections.cursorVariantSelected(config.model, variantOptions)
            variantOptions.forEach { option ->
                OptionRow(
                    label = option.label,
                    selected = option.value == selectedVariant,
                    onClick = { onSetModel(option.value) },
                )
            }
        }

        val effortOptions = config.effortOptions
        if (effortOptions != null) {
            val reasoningFlavor = config.flavor == "codex" ||
                config.flavor == "opencode" ||
                config.flavor == "dsh"
            SectionTitle(
                stringResource(
                    if (reasoningFlavor) R.string.chat_config_reasoning_effort else R.string.chat_config_effort,
                ),
            )
            val currentEffort = normalizedCurrentEffort(config)
            // Pi only: tapping the selected level toggles it off (posts null);
            // other flavors re-post the same value (web parity).
            val piToggleOff = config.flavor == "pi"
            effortOptions.forEach { option ->
                OptionRow(
                    label = option.label,
                    selected = option.value == currentEffort,
                    onClick = {
                        if (piToggleOff && option.value != null && option.value == currentEffort) {
                            onSetEffort(null)
                        } else {
                            onSetEffort(option.value)
                        }
                    },
                )
            }
        }

        if (config.fastModeAvailable) {
            SectionTitle(stringResource(R.string.chat_config_fast_mode))
            val displayedTier = SessionConfigSections.displayedServiceTier(config.serviceTier)
            OptionRow(
                label = stringResource(R.string.chat_config_fast_mode_standard),
                selected = displayedTier == "standard",
                onClick = { onSetServiceTier("standard") },
            )
            OptionRow(
                label = stringResource(R.string.chat_config_fast_mode_fast),
                selected = displayedTier == "fast",
                onClick = { onSetServiceTier("fast") },
            )
        }

        // Web `showCollaborationSettings` / `showCopilotAgentModeSettings`: the
        // rows exist for one flavor each, and only while the session is running
        // and not driven from a local terminal (SessionChat.tsx:3158-3170
        // withholds the callback otherwise, and a withheld callback hides the
        // section — a POST would be refused 409).
        val modesWritable = config.active && !config.controlledByUser
        if (modesWritable && config.flavor == "codex") {
            SectionTitle(stringResource(R.string.chat_config_collaboration_mode))
            val current = CodexCollaborationMode.fromWireId(config.collaborationMode) ?: CodexCollaborationMode.Default
            CodexCollaborationMode.entries.forEach { mode ->
                OptionRow(
                    label = mode.label,
                    selected = mode == current,
                    onClick = { onSetCollaborationMode(mode) },
                    modifier = Modifier.testTag("chat-config-collaboration-${mode.wireId}"),
                )
            }
        }
        if (modesWritable && config.flavor == "copilot") {
            SectionTitle(stringResource(R.string.chat_config_copilot_agent_mode))
            val current = CopilotAgentMode.normalize(config.copilotAgentMode)
            CopilotAgentMode.entries.forEach { mode ->
                OptionRow(
                    label = mode.label,
                    selected = mode == current,
                    onClick = { onSetCopilotAgentMode(mode) },
                    modifier = Modifier.testTag("chat-config-agent-mode-${mode.wireId}"),
                )
            }
        }
    }
}

/** Claude models normalize `auto`/`default` to the null Default row. */
private fun normalizedCurrentModel(config: SessionConfigUi): String? =
    if (config.flavor == "claude") ModelCatalog.normalizeClaudeModel(config.model) else config.model

private fun normalizedCurrentEffort(config: SessionConfigUi): String? =
    if (config.flavor == "claude") ModelCatalog.normalizeClaudeEffort(config.effort) else config.effort

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
    )
}

/**
 * Web `isMoreRow`: `sticky bottom-0 border-t px-3 py-2 text-sm`, its label
 * in the link colour, no radio — a way onward, not a pick.
 */
@Composable
internal fun ShowMoreModelsRow(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = MaterialTheme.hapiTokens
    Column(modifier.fillMaxWidth().testTag("chat-config-show-more-models")) {
        HorizontalDivider(color = tokens.divider)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .padding(vertical = 10.dp),
        ) {
            Text(
                text = stringResource(R.string.chat_config_show_more_models),
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.link,
            )
        }
    }
}

@Composable
private fun Notice(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.hapi.hint,
            modifier = Modifier.padding(8.dp),
        )
    }
}

// -------------------------------------------------------------- previews --

@Preview(showBackground = true)
@Composable
private fun SessionConfigSheetPreview() {
    HapiTheme {
        Surface {
            SessionConfigSheetContent(
                config = SessionConfigUi(
                    flavor = "claude",
                    active = true,
                    controlledByUser = false,
                    permissionMode = "acceptEdits",
                    permissionModes = PermissionModes.forFlavor("claude"),
                    model = "opus",
                    modelOptions = ModelCatalog.claudeModelOptions("opus"),
                    modelOptionsLoading = false,
                    effort = "high",
                    effortOptions = ModelCatalog.claudeEffortOptions("high"),
                ),
                onSetPermissionMode = {},
                onSetModel = {},
                onSetEffort = {},
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun SessionConfigSheetCodexFastPreview() {
    HapiTheme {
        Surface {
            SessionConfigSheetContent(
                config = SessionConfigUi(
                    flavor = "codex",
                    active = true,
                    controlledByUser = false,
                    permissionMode = "default",
                    permissionModes = PermissionModes.forFlavor("codex"),
                    model = "gpt-5.3-codex",
                    modelOptions = emptyList(),
                    modelOptionsLoading = false,
                    effort = "high",
                    effortOptions = SessionConfigSections.codexReasoningEffortOptions("high", listOf("low", "medium", "high")),
                    serviceTier = "priority",
                    fastModeAvailable = true,
                ),
                onSetPermissionMode = {},
                onSetModel = {},
                onSetEffort = {},
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun SessionConfigSheetCodexLoadingPreview() {
    HapiTheme {
        Surface {
            SessionConfigSheetContent(
                config = SessionConfigUi(
                    flavor = "codex",
                    active = true,
                    controlledByUser = false,
                    permissionMode = "read-only",
                    permissionModes = PermissionModes.forFlavor("codex"),
                    model = null,
                    modelOptions = emptyList<CatalogOption>(),
                    modelOptionsLoading = true,
                    effort = null,
                    effortOptions = null,
                ),
                onSetPermissionMode = {},
                onSetModel = {},
                onSetEffort = {},
            )
        }
    }
}
