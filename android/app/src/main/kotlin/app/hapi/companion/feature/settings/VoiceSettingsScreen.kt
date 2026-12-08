package app.hapi.companion.feature.settings

import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hapi.companion.R
import app.hapi.companion.feature.chat.composer.PRODUCTION_REALTIME_PROVIDERS
import app.hapi.companion.ui.components.HapiAlertDialog
import app.hapi.companion.ui.components.HapiButton
import app.hapi.companion.ui.components.HapiButtonSize
import app.hapi.companion.ui.components.HapiButtonVariant
import app.hapi.companion.ui.components.HapiDialogDismissButton
import app.hapi.companion.ui.components.HapiTextField
import app.hapi.companion.ui.components.Text
import app.hapi.companion.ui.theme.HapiPalette
import app.hapi.companion.ui.theme.hapi
import app.hapi.companion.ui.theme.hapiTokens
import app.hapi.protocol.wire.TranscriptionCredentialStatus
import app.hapi.protocol.wire.TranscriptionProviderInfo
import app.hapi.protocol.wire.VoiceCatalogs
import app.hapi.protocol.wire.VoiceCredentialEntry
import app.hapi.protocol.wire.VoiceInfo

class AndroidVoicePreviewPlayer : VoicePreviewPlayer {
    private var player: MediaPlayer? = null

    override fun play(url: String, onEnded: () -> Unit) {
        stop()
        runCatching {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build(),
                )
                setDataSource(url)
                setOnPreparedListener { it.start() }
                setOnCompletionListener {
                    stop()
                    onEnded()
                }
                setOnErrorListener { _, _, _ ->
                    stop()
                    onEnded()
                    true
                }
                prepareAsync()
            }
            player = mp
        }.onFailure {
            stop()
            onEnded()
        }
    }

    override fun stop() {
        player?.runCatching {
            if (isPlaying) stop()
            release()
        }
        player = null
    }
}

@Composable
fun SettingsVoiceScreen(
    viewModel: VoiceSettingsViewModel,
    onOpenVoices: () -> Unit,
    onOpenAdvanced: () -> Unit,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    LaunchedEffect(viewModel) { viewModel.start() }

    SettingsVoiceContent(
        state = state,
        onSetVoiceMode = viewModel::setVoiceMode,
        onSetBackend = viewModel::setBackend,
        onSetDictationProvider = viewModel::setDictationProvider,
        onSetTranscriptionMode = viewModel::setTranscriptionMode,
        onSetLanguage = viewModel::setLanguage,
        onSetProactiveOpening = viewModel::setProactiveOpening,
        onSetResponseLength = viewModel::setResponseLength,
        onSaveCredential = viewModel::saveCredential,
        onClearCredential = viewModel::clearCredential,
        onSaveOpenAiCompatible = viewModel::saveOpenAiCompatible,
        onSaveMaxDuration = viewModel::saveElevenLabsMaxDuration,
        onOpenVoices = onOpenVoices,
        onOpenAdvanced = onOpenAdvanced,
        onBack = onBack,
    )
}

@Composable
internal fun SettingsVoiceContent(
    state: VoiceSettingsUiState,
    onSetVoiceMode: (VoiceInputMode) -> Unit,
    onSetBackend: (String) -> Unit,
    onSetDictationProvider: (String?) -> Unit,
    onSetTranscriptionMode: (String) -> Unit,
    onSetLanguage: (String?) -> Unit,
    onSetProactiveOpening: (Boolean) -> Unit,
    onSetResponseLength: (VoiceResponseLength) -> Unit,
    onSaveCredential: (String, String) -> Unit,
    onClearCredential: (String) -> Unit,
    onSaveOpenAiCompatible: (String, String, String) -> Unit,
    onSaveMaxDuration: (Int) -> Unit,
    onOpenVoices: () -> Unit,
    onOpenAdvanced: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showCredentials by remember { mutableStateOf(false) }
    var languagePickerOpen by remember { mutableStateOf(false) }
    val s = state.settings
    val nativeProviders = remember(state.providers) { nativeDictationProviders(state.providers) }
    val selectedVoiceName = state.voices
        .firstOrNull { it.id == s.voiceIdFor(state.effectiveBackend) }
        ?.name ?: stringResource(R.string.settings_voice_voice_default)
    val languageLabel = findDictationLanguage(state.language)?.label
        ?: stringResource(R.string.settings_dictation_language_auto)
    val needsAssistantOnboard = s.voiceMode == VoiceInputMode.ASSISTANT &&
        state.backendsLoaded && state.configuredBackends.isEmpty()
    val needsDictationOnboard = s.voiceMode == VoiceInputMode.DICTATION &&
        state.providersLoaded && nativeProviders.isEmpty()
    val credentialsOpen = state.isOwner && (showCredentials || needsAssistantOnboard || needsDictationOnboard)

    SettingsPage(
        title = stringResource(R.string.settings_voice_title),
        onBack = onBack,
        description = stringResource(R.string.settings_voice_description),
        modifier = modifier,
    ) {
        SettingsSection(
            title = stringResource(R.string.settings_voice_input_mode),
            description = stringResource(R.string.settings_voice_input_mode_hint),
        ) {
            SettingsChoiceGroup(
                label = stringResource(R.string.settings_voice_input_mode),
                showLabel = false,
                options = listOf(
                    SettingsChoice(
                        value = VoiceInputMode.ASSISTANT,
                        label = stringResource(R.string.settings_voice_mode_assistant),
                        description = stringResource(R.string.settings_voice_mode_assistant_hint),
                    ),
                    SettingsChoice(
                        value = VoiceInputMode.DICTATION,
                        label = stringResource(R.string.settings_voice_mode_dictation),
                        description = stringResource(R.string.settings_voice_mode_dictation_hint),
                    ),
                ),
                selected = s.voiceMode,
                onSelect = {
                    onSetVoiceMode(it)
                    showCredentials = false
                },
            )
        }

        SettingsSection(
            title = stringResource(R.string.settings_voice_connection),
            description = stringResource(R.string.settings_voice_group_hint),
        ) {
            if (s.voiceMode == VoiceInputMode.ASSISTANT) {
                if (state.configuredBackends.size > 1 && state.effectiveBackend != null) {
                    SettingsChoiceGroup(
                        label = stringResource(R.string.settings_voice_backend),
                        options = state.configuredBackends.map { id ->
                            SettingsChoice(value = id, label = VoiceCatalogs.backendLabel(id))
                        },
                        selected = state.effectiveBackend,
                        onSelect = onSetBackend,
                    )
                    SettingsDivider()
                } else if (state.backendsLoaded && state.configuredBackends.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_voice_no_backend),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.hapi.hint,
                        modifier = Modifier.padding(14.dp),
                    )
                    SettingsDivider()
                }
            } else {
                if (nativeProviders.isNotEmpty()) {
                    DictationSourceSettings(
                        providers = nativeProviders,
                        storedProvider = state.storedProviderId,
                        storedMode = s.transcriptionMode,
                        onSetProvider = onSetDictationProvider,
                        onSetMode = onSetTranscriptionMode,
                    )
                } else if (state.providersLoaded) {
                    Text(
                        text = stringResource(R.string.settings_voice_no_provider),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.hapi.hint,
                        modifier = Modifier.padding(14.dp),
                    )
                    SettingsDivider()
                }
            }

            if (state.isOwner) {
                if (!credentialsOpen) {
                    SettingsLinkRow(
                        label = stringResource(R.string.settings_voice_credentials_manage),
                        description = stringResource(
                            if (s.voiceMode == VoiceInputMode.ASSISTANT) R.string.settings_voice_credentials_manage_assistant_hint
                            else R.string.settings_voice_credentials_manage_hint,
                        ),
                        onClick = { showCredentials = true },
                    )
                } else {
                    VoiceCredentialsPanel(
                        mode = s.voiceMode,
                        credentials = state.credentials,
                        busy = state.credentialsBusy,
                        error = state.credentialsError,
                        onSaveKey = onSaveCredential,
                        onClearKey = onClearCredential,
                        onSaveOpenAiCompatible = onSaveOpenAiCompatible,
                        onSaveMaxDuration = onSaveMaxDuration,
                    )
                }
                SettingsDivider()
            }

            SettingsRow(
                label = stringResource(R.string.settings_voice_language),
                value = languageLabel,
                onClick = { languagePickerOpen = true },
            )

            if (s.voiceMode == VoiceInputMode.ASSISTANT) {
                SettingsDivider()
                SettingsLinkRow(
                    label = stringResource(R.string.settings_voice_voice),
                    description = selectedVoiceName,
                    onClick = onOpenVoices,
                )
            }
        }

        if (s.voiceMode == VoiceInputMode.ASSISTANT) {
            SettingsSection(title = stringResource(R.string.settings_voice_behavior)) {
                SettingsChoiceGroup(
                    label = stringResource(R.string.settings_voice_opening),
                    options = listOf(
                        SettingsChoice(false, stringResource(R.string.settings_voice_opening_greet)),
                        SettingsChoice(true, stringResource(R.string.settings_voice_opening_brief)),
                    ),
                    selected = s.proactiveOpening,
                    onSelect = onSetProactiveOpening,
                )
                SettingsDivider()
                SettingsChoiceGroup(
                    label = stringResource(R.string.settings_voice_response_length),
                    options = listOf(
                        SettingsChoice(VoiceResponseLength.BRIEF, stringResource(R.string.settings_voice_length_brief)),
                        SettingsChoice(VoiceResponseLength.BALANCED, stringResource(R.string.settings_voice_length_balanced)),
                        SettingsChoice(VoiceResponseLength.DETAILED, stringResource(R.string.settings_voice_length_detailed)),
                    ),
                    selected = s.responseLength,
                    onSelect = onSetResponseLength,
                    columns = 3,
                )
                SettingsDivider()
                SettingsLinkRow(
                    label = stringResource(R.string.settings_voice_advanced),
                    description = stringResource(R.string.settings_voice_advanced_summary),
                    onClick = onOpenAdvanced,
                )
            }
        }
    }

    if (languagePickerOpen) {
        HapiAlertDialog(
            onDismissRequest = { languagePickerOpen = false },
            title = { Text(stringResource(R.string.settings_voice_language)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    LanguageOptionRow(
                        label = stringResource(R.string.settings_dictation_language_auto),
                        selected = state.language == null,
                        onClick = {
                            onSetLanguage(null)
                            languagePickerOpen = false
                        },
                    )
                    DICTATION_LANGUAGES.forEach { lang ->
                        LanguageOptionRow(
                            label = lang.label,
                            selected = state.language == lang.code,
                            onClick = {
                                onSetLanguage(lang.code)
                                languagePickerOpen = false
                            },
                        )
                    }
                }
            },
            confirmButton = {
                HapiDialogDismissButton(label = stringResource(R.string.home_cancel), onClick = { languagePickerOpen = false })
            },
        )
    }
}

/** Web `useVoiceInputPreferences`: stored mode, then first advertised mode, then standard. */
@Composable
internal fun DictationSourceSettings(
    providers: List<TranscriptionProviderInfo>,
    storedProvider: String?,
    storedMode: String,
    onSetProvider: (String) -> Unit,
    onSetMode: (String) -> Unit,
) {
    val activeProvider = providers.firstOrNull { it.id == storedProvider } ?: providers.firstOrNull() ?: return
    SettingsChoiceGroup(
        label = stringResource(R.string.settings_dictation_provider),
        options = providers.map { SettingsChoice(value = it.id, label = it.label) },
        selected = activeProvider.id,
        onSelect = { providerId ->
            onSetProvider(providerId)
            val nextMode = resolveCaptureMode(providers.first { it.id == providerId }.captureModes(), storedMode)
            if (nextMode != storedMode) onSetMode(nextMode)
        },
    )
    SettingsDivider()
    val modes = activeProvider.captureModes()
    if (modes.size > 1) {
        SettingsChoiceGroup(
            label = stringResource(R.string.settings_voice_transcription_mode),
            options = modes.map { mode ->
                val realtime = mode == "realtime"
                SettingsChoice(
                    value = mode,
                    label = stringResource(
                        if (realtime) R.string.settings_voice_transcription_mode_realtime
                        else R.string.settings_voice_transcription_mode_standard,
                    ),
                    description = stringResource(
                        if (realtime) R.string.settings_voice_transcription_mode_realtime_hint
                        else R.string.settings_voice_transcription_mode_standard_hint,
                    ),
                )
            },
            selected = resolveCaptureMode(modes, storedMode),
            onSelect = onSetMode,
        )
        SettingsDivider()
    }
}

internal fun nativeDictationProviders(providers: List<TranscriptionProviderInfo>): List<TranscriptionProviderInfo> =
    providers.mapNotNull { provider ->
        val modes = provider.captureModes().filter { it == "standard" || provider.id in PRODUCTION_REALTIME_PROVIDERS }
        provider.copy(modes = modes).takeIf { it.id != "browser-local" && modes.isNotEmpty() }
    }

private fun TranscriptionProviderInfo.captureModes(): List<String> =
    modes.filter { it == "standard" || it == "realtime" }.distinct()

private fun resolveCaptureMode(modes: List<String>, storedMode: String): String =
    storedMode.takeIf { it in modes } ?: modes.firstOrNull() ?: "standard"

@Composable
private fun LanguageOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.hapiTokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) tokens.link else tokens.fg,
        )
    }
}

@Composable
private fun VoiceCredentialsPanel(
    mode: VoiceInputMode,
    credentials: TranscriptionCredentialStatus?,
    busy: Boolean,
    error: String?,
    onSaveKey: (String, String) -> Unit,
    onClearKey: (String) -> Unit,
    onSaveOpenAiCompatible: (String, String, String) -> Unit,
    onSaveMaxDuration: (Int) -> Unit,
) {
    val tokens = MaterialTheme.hapiTokens
    val providers = if (mode == VoiceInputMode.ASSISTANT) {
        listOf(
            "elevenlabs" to "ElevenLabs",
            "gemini-live" to "Gemini Live",
            "qwen-realtime" to "Qwen Realtime",
        )
    } else {
        listOf(
            "openai" to "OpenAI",
            "elevenlabs" to "ElevenLabs",
            "groq" to "Groq",
            "deepgram" to "Deepgram",
            "openai-compatible" to "OpenAI Compatible",
        )
    }
    var selectedProvider by remember(mode) { mutableStateOf(providers.first().first) }
    var apiKeyDraft by remember(selectedProvider) { mutableStateOf("") }
    var baseUrlDraft by remember(credentials) { mutableStateOf(credentials?.openaiCompatible?.baseUrl ?: "") }
    var modelDraft by remember(credentials) { mutableStateOf(credentials?.openaiCompatible?.model ?: "") }
    var durationDraft by remember(credentials) {
        mutableStateOf((credentials?.elevenLabsMaxDurationSeconds?.value ?: 1800).toString())
    }

    val entry: VoiceCredentialEntry? = when (selectedProvider) {
        "openai" -> credentials?.openai
        "elevenlabs" -> credentials?.elevenlabs
        "groq" -> credentials?.groq
        "deepgram" -> credentials?.deepgram
        "gemini-live" -> credentials?.voiceBackends?.geminiLive
        "qwen-realtime" -> credentials?.voiceBackends?.qwenRealtime
        "openai-compatible" -> credentials?.openaiCompatible?.apiKey
        else -> null
    }

    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsChoiceGroup(
            label = stringResource(R.string.settings_voice_credentials_manage),
            showLabel = false,
            options = providers.map { (id, label) -> SettingsChoice(value = id, label = label) },
            selected = selectedProvider,
            onSelect = { selectedProvider = it },
        )

        entry?.let { e ->
            Text(
                text = if (e.configured) {
                    stringResource(R.string.settings_voice_credentials_configured, e.hint ?: e.source)
                } else {
                    stringResource(R.string.settings_voice_credentials_not_configured)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (e.configured) tokens.badgeSuccessText else MaterialTheme.hapi.hint,
            )
        }

        if (selectedProvider == "openai-compatible") {
            HapiTextField(
                value = baseUrlDraft,
                onValueChange = { baseUrlDraft = it },
                placeholder = "https://…/v1",
                label = stringResource(R.string.settings_voice_credentials_base_url),
                onDone = {},
                onEscape = {},
                tag = "voice-cred-base-url",
                enabled = !busy && (credentials?.openaiCompatible?.baseUrlEditable != false),
            )
            HapiTextField(
                value = modelDraft,
                onValueChange = { modelDraft = it },
                placeholder = "whisper-1",
                label = stringResource(R.string.settings_voice_credentials_model),
                onDone = {},
                onEscape = {},
                tag = "voice-cred-model",
                enabled = !busy && (credentials?.openaiCompatible?.modelEditable != false),
            )
        }

        HapiTextField(
            value = apiKeyDraft,
            onValueChange = { apiKeyDraft = it },
            placeholder = "",
            label = stringResource(R.string.settings_voice_credentials_api_key),
            onDone = {},
            onEscape = {},
            tag = "voice-cred-api-key",
            enabled = !busy && (entry?.editable != false),
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HapiButton(
                label = stringResource(R.string.settings_save),
                onClick = {
                    if (selectedProvider == "openai-compatible") {
                        onSaveOpenAiCompatible(baseUrlDraft, modelDraft, apiKeyDraft)
                    } else {
                        onSaveKey(selectedProvider, apiKeyDraft)
                    }
                    apiKeyDraft = ""
                },
                enabled = !busy && (selectedProvider == "openai-compatible" || apiKeyDraft.trim().isNotEmpty()),
                size = HapiButtonSize.Small,
                variant = HapiButtonVariant.Filled,
            )
            if (entry?.configured == true && entry.editable) {
                HapiButton(
                    label = stringResource(R.string.settings_voice_credentials_clear),
                    onClick = { onClearKey(selectedProvider) },
                    enabled = !busy,
                    size = HapiButtonSize.Small,
                    variant = HapiButtonVariant.Outline,
                )
            }
        }

        if (selectedProvider == "elevenlabs" && mode == VoiceInputMode.ASSISTANT) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    HapiTextField(
                        value = durationDraft,
                        onValueChange = { durationDraft = it },
                        placeholder = "1800",
                        label = stringResource(R.string.settings_voice_credentials_max_duration),
                        onDone = {},
                        onEscape = {},
                        tag = "voice-cred-max-duration",
                        enabled = !busy && (credentials?.elevenLabsMaxDurationSeconds?.editable != false),
                    )
                }
                HapiButton(
                    label = stringResource(R.string.settings_save),
                    onClick = {
                        durationDraft.trim().toIntOrNull()?.let(onSaveMaxDuration)
                    },
                    enabled = !busy && durationDraft.trim().toIntOrNull() != null,
                    size = HapiButtonSize.Small,
                    variant = HapiButtonVariant.Outline,
                )
            }
        }

        error?.takeIf { it.isNotBlank() }?.let { msg ->
            Text(msg, style = MaterialTheme.typography.bodySmall, color = if (tokens.isDark) HapiPalette.red400 else HapiPalette.red600)
        }
    }
}

@Composable
fun SettingsVoiceVoicesScreen(
    viewModel: VoiceSettingsViewModel,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    LaunchedEffect(viewModel) { viewModel.start() }
    DisposableEffect(viewModel) {
        onDispose { viewModel.stopPreview() }
    }
    SettingsVoiceVoicesContent(
        state = state,
        onSelectVoice = viewModel::setVoice,
        onTogglePreview = viewModel::togglePreviewVoice,
        onBack = onBack,
    )
}

@Composable
internal fun SettingsVoiceVoicesContent(
    state: VoiceSettingsUiState,
    onSelectVoice: (String?) -> Unit,
    onTogglePreview: (VoiceInfo) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.hapiTokens
    val selectedVoiceId = state.settings.voiceIdFor(state.effectiveBackend)
    SettingsPage(
        title = stringResource(R.string.settings_voice_voice),
        onBack = onBack,
        description = stringResource(R.string.settings_voice_voices_description),
        modifier = modifier,
    ) {
        SettingsSection(title = null) {
            VoiceChoiceRow(
                name = stringResource(R.string.settings_voice_voice_default),
                description = null,
                selected = selectedVoiceId == null,
                canPreview = false,
                playing = false,
                onSelect = { onSelectVoice(null) },
                onPreview = {},
            )
            state.voices.forEach { voice ->
                SettingsDivider()
                val canPreview = state.effectiveBackend == "elevenlabs" && voice.previewUrl.isNotBlank()
                VoiceChoiceRow(
                    name = voice.name,
                    description = voice.description,
                    selected = selectedVoiceId == voice.id,
                    canPreview = canPreview,
                    playing = state.playingVoiceId == voice.id,
                    onSelect = { onSelectVoice(voice.id) },
                    onPreview = { onTogglePreview(voice) },
                    modifier = Modifier.testTag("voice-option-${voice.id}"),
                )
            }
        }
    }
}

@Composable
private fun VoiceChoiceRow(
    name: String,
    description: String?,
    selected: Boolean,
    canPreview: Boolean,
    playing: Boolean,
    onSelect: () -> Unit,
    onPreview: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.hapiTokens
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) tokens.link else tokens.fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!description.isNullOrBlank()) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.hapi.hint,
                )
            }
        }
        if (canPreview) {
            HapiButton(
                label = stringResource(if (playing) R.string.settings_voice_preview_stop else R.string.settings_voice_preview_play),
                onClick = onPreview,
                size = HapiButtonSize.Small,
                variant = HapiButtonVariant.Outline,
            )
        }
    }
}

@Composable
fun SettingsVoiceAdvancedScreen(
    viewModel: VoiceSettingsViewModel,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    LaunchedEffect(viewModel) { viewModel.start() }

    SettingsVoiceAdvancedContent(
        settings = state.settings,
        onSetPreset = viewModel::setPreset,
        onSetIdentity = viewModel::setIdentity,
        onSetCharacter = viewModel::setCharacter,
        onSetSoundChimes = viewModel::setSoundChimes,
        onSetDiagnosticLog = viewModel::setDiagnosticLog,
        onBack = onBack,
    )
}

@Composable
internal fun SettingsVoiceAdvancedContent(
    settings: VoiceSettings,
    onSetPreset: (VoicePersonalityPreset) -> Unit,
    onSetIdentity: (String) -> Unit,
    onSetCharacter: (String) -> Unit,
    onSetSoundChimes: (Boolean) -> Unit,
    onSetDiagnosticLog: (Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var identityDraft by remember(settings.identity) { mutableStateOf(settings.identity) }
    var characterDraft by remember(settings.character) { mutableStateOf(settings.character) }

    SettingsPage(
        title = stringResource(R.string.settings_voice_advanced),
        onBack = onBack,
        description = stringResource(R.string.settings_voice_advanced_summary),
        modifier = modifier,
    ) {
        SettingsSection(title = stringResource(R.string.settings_voice_preset)) {
            SettingsChoiceGroup(
                label = stringResource(R.string.settings_voice_preset),
                showLabel = false,
                options = VoicePersonalityPreset.entries.map { p ->
                    SettingsChoice(value = p, label = stringResource(presetLabelRes(p)))
                },
                selected = settings.preset,
                onSelect = onSetPreset,
            )
            SettingsDivider()
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HapiTextField(
                    value = identityDraft,
                    onValueChange = { identityDraft = it; onSetIdentity(it) },
                    placeholder = "",
                    label = stringResource(R.string.settings_voice_identity_title),
                    onDone = { onSetIdentity(identityDraft) },
                    onEscape = {},
                    tag = "voice-identity-input",
                    enabled = true,
                )
                Text(stringResource(R.string.settings_voice_identity_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.hapi.hint)
                HapiButton(
                    label = stringResource(R.string.settings_voice_reset),
                    onClick = { identityDraft = ""; onSetIdentity("") },
                    size = HapiButtonSize.Small,
                    variant = HapiButtonVariant.Outline,
                )
                SettingsDivider()
                HapiTextField(
                    value = characterDraft,
                    onValueChange = { characterDraft = it; onSetCharacter(it) },
                    placeholder = "",
                    label = stringResource(R.string.settings_voice_character_title),
                    onDone = { onSetCharacter(characterDraft) },
                    onEscape = {},
                    tag = "voice-character-input",
                    enabled = true,
                )
                Text(stringResource(R.string.settings_voice_character_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.hapi.hint)
                HapiButton(
                    label = stringResource(R.string.settings_voice_reset),
                    onClick = { characterDraft = ""; onSetCharacter("") },
                    size = HapiButtonSize.Small,
                    variant = HapiButtonVariant.Outline,
                )
            }
        }

        SettingsSection(title = stringResource(R.string.settings_voice_sounds_title)) {
            SettingsSwitchRow(
                label = stringResource(R.string.settings_voice_sounds_chimes),
                checked = settings.soundChimes,
                onCheckedChange = onSetSoundChimes,
            )
            SettingsDivider()
            SettingsSwitchRow(
                label = stringResource(R.string.settings_voice_diagnostics),
                checked = settings.diagnosticLog,
                onCheckedChange = onSetDiagnosticLog,
            )
        }
    }
}

private fun presetLabelRes(preset: VoicePersonalityPreset): Int = when (preset) {
    VoicePersonalityPreset.BALANCED -> R.string.settings_voice_preset_balanced
    VoicePersonalityPreset.WARM -> R.string.settings_voice_preset_warm
    VoicePersonalityPreset.CALM -> R.string.settings_voice_preset_calm
    VoicePersonalityPreset.DIRECT -> R.string.settings_voice_preset_direct
    VoicePersonalityPreset.CUSTOM -> R.string.settings_voice_preset_custom
}
