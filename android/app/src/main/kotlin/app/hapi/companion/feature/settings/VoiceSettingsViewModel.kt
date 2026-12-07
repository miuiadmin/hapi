package app.hapi.companion.feature.settings

import app.hapi.companion.feature.chat.composer.DictationApi
import app.hapi.companion.feature.chat.composer.DictationPrefs
import app.hapi.data.api.VoiceApi
import app.hapi.protocol.wire.OptionalField
import app.hapi.protocol.wire.TranscriptionCredentialStatus
import app.hapi.protocol.wire.TranscriptionCredentialsUpdate
import app.hapi.protocol.wire.TranscriptionProviderInfo
import app.hapi.protocol.wire.VoiceCatalogs
import app.hapi.protocol.wire.VoiceInfo
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

interface VoicePreviewPlayer {
    fun play(url: String, onEnded: () -> Unit)
    fun stop()
}

data class VoiceSettingsUiState(
    val settings: VoiceSettings = VoiceSettings(),
    val isOwner: Boolean = false,
    val backendsLoaded: Boolean = false,
    val configuredBackends: List<String> = emptyList(),
    val effectiveBackend: String? = null,
    val providersLoaded: Boolean = false,
    val providers: List<TranscriptionProviderInfo> = emptyList(),
    val storedProviderId: String? = null,
    val language: String? = null,
    val voices: List<VoiceInfo> = VoiceCatalogs.ELEVENLABS_FALLBACK_VOICES,
    val playingVoiceId: String? = null,
    val credentials: TranscriptionCredentialStatus? = null,
    val credentialsBusy: Boolean = false,
    val credentialsError: String? = null,
)

class VoiceSettingsViewModel(
    private val voicePrefs: VoicePrefs,
    private val dictationPrefs: DictationPrefs,
    private val voiceApi: VoiceApi,
    private val dictationApi: DictationApi,
    private val isOwner: Boolean = false,
    private val scope: CoroutineScope,
    private val previewPlayer: VoicePreviewPlayer? = null,
    private val resolveIsOwner: (suspend () -> Boolean)? = null,
) {
    private val ownerState = MutableStateFlow(isOwner)
    private val backendState = MutableStateFlow<Pair<Boolean, Pair<String?, List<String>>>>(false to (null to emptyList()))
    private val providersState = MutableStateFlow<Pair<Boolean, List<TranscriptionProviderInfo>>>(false to emptyList())
    private val dynamicVoices = MutableStateFlow<List<VoiceInfo>?>(null)
    private val playingVoiceId = MutableStateFlow<String?>(null)
    private val credentialsState = MutableStateFlow<TranscriptionCredentialStatus?>(null)
    private val credentialsBusy = MutableStateFlow(false)
    private val credentialsError = MutableStateFlow<String?>(null)

    private val mutableState = MutableStateFlow(VoiceSettingsUiState(isOwner = isOwner))
    val state: StateFlow<VoiceSettingsUiState> = mutableState.asStateFlow()

    private var started = false
    private var loadedDynamicVoices = false

    fun start() {
        if (started) return
        started = true
        if (resolveIsOwner != null) {
            scope.launch {
                val resolved = runCatching { resolveIsOwner.invoke() }.getOrDefault(false)
                ownerState.value = resolved
                if (resolved) refreshCredentials()
            }
        }
        scope.launch {
            combine(
                voicePrefs.settings,
                dictationPrefs.providerId,
                dictationPrefs.language,
                backendState,
                providersState,
            ) { s, provId, lang, backendPair, provPair ->
                val (bLoaded, bVal) = backendPair
                val (hubDefaultBackend, backends) = bVal
                val effectiveBackend = when {
                    s.backend != null && s.backend in backends -> s.backend
                    hubDefaultBackend != null && hubDefaultBackend in backends -> hubDefaultBackend
                    backends.isNotEmpty() -> backends.first()
                    else -> s.backend ?: hubDefaultBackend
                }
                val (pLoaded, providers) = provPair
                VoiceSettingsUiState(
                    settings = s,
                    isOwner = ownerState.value,
                    backendsLoaded = bLoaded,
                    configuredBackends = backends,
                    effectiveBackend = effectiveBackend,
                    providersLoaded = pLoaded,
                    providers = providers,
                    storedProviderId = provId,
                    language = lang,
                )
            }.combine(ownerState) { ui, owner ->
                ui.copy(isOwner = owner)
            }.combine(
                combine(dynamicVoices, playingVoiceId, credentialsState, credentialsBusy, credentialsError) { dv, playing, creds, cBusy, cErr ->
                    Quint(dv, playing, creds, cBusy, cErr)
                },
            ) { base, extra ->
                val voices = when (base.effectiveBackend) {
                    "gemini-live" -> VoiceCatalogs.GEMINI_LIVE_VOICES
                    "qwen-realtime" -> VoiceCatalogs.QWEN_REALTIME_VOICES
                    else -> extra.dv?.takeIf { it.isNotEmpty() } ?: VoiceCatalogs.ELEVENLABS_FALLBACK_VOICES
                }
                base.copy(
                    voices = voices,
                    playingVoiceId = extra.playing,
                    credentials = extra.creds,
                    credentialsBusy = extra.cBusy,
                    credentialsError = extra.cErr,
                )
            }.collect { next ->
                mutableState.value = next
                if (next.effectiveBackend == "elevenlabs" && !loadedDynamicVoices) {
                    loadedDynamicVoices = true
                    loadElevenLabsVoices()
                }
            }
        }
        refreshBackends()
        refreshProviders()
        if (ownerState.value) refreshCredentials()
    }

    fun refreshBackends() {
        scope.launch {
            try {
                val res = voiceApi.getVoiceBackend()
                backendState.value = true to (res.backend to res.backends)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                backendState.value = true to (null to emptyList())
            }
        }
    }

    fun refreshProviders() {
        scope.launch {
            try {
                val list = dictationApi.transcriptionProviders().providers
                providersState.value = true to list
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                providersState.value = true to emptyList()
            }
        }
    }

    fun refreshCredentials() {
        if (!ownerState.value) return
        scope.launch {
            try {
                credentialsState.value = voiceApi.getTranscriptionCredentials()
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                credentialsState.value = null
            }
        }
    }

    private fun loadElevenLabsVoices() {
        scope.launch {
            try {
                dynamicVoices.value = voiceApi.getVoices().voices
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                dynamicVoices.value = null
            }
        }
    }

    fun setVoiceMode(mode: VoiceInputMode) = write { it.copy(voiceMode = mode) }
    fun setBackend(backend: String) = write { it.copy(backend = backend) }
    fun setVoice(voiceId: String?) {
        val backend = mutableState.value.effectiveBackend
        write { it.withVoiceId(backend, voiceId) }
    }

    fun setDictationProvider(id: String?) {
        scope.launch { dictationPrefs.setProviderId(id) }
    }

    fun setLanguage(code: String?) {
        scope.launch { dictationPrefs.setLanguage(code) }
    }

    fun setTranscriptionMode(mode: String) = write { it.copy(transcriptionMode = mode) }
    fun setProactiveOpening(brief: Boolean) = write { it.copy(proactiveOpening = brief) }
    fun setResponseLength(length: VoiceResponseLength) = write { it.copy(responseLength = length) }
    fun setPreset(preset: VoicePersonalityPreset) = write { it.copy(preset = preset) }
    fun setIdentity(identity: String) = write { it.copy(identity = identity) }
    fun setCharacter(character: String) = write { it.copy(character = character) }
    fun setSoundChimes(enabled: Boolean) = write { it.copy(soundChimes = enabled) }
    fun setDiagnosticLog(enabled: Boolean) = write { it.copy(diagnosticLog = enabled) }

    fun togglePreviewVoice(voice: VoiceInfo) {
        val player = previewPlayer ?: return
        if (voice.previewUrl.isBlank()) return
        if (playingVoiceId.value == voice.id) {
            stopPreview()
            return
        }
        setVoice(voice.id)
        player.stop()
        playingVoiceId.value = voice.id
        player.play(voice.previewUrl) {
            if (playingVoiceId.value == voice.id) playingVoiceId.value = null
        }
    }

    fun stopPreview() {
        previewPlayer?.stop()
        playingVoiceId.value = null
    }

    fun saveCredential(providerKey: String, apiKey: String) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) return
        val patch = when (providerKey) {
            "openai" -> TranscriptionCredentialsUpdate(openaiApiKey = OptionalField.Present(trimmed))
            "elevenlabs" -> TranscriptionCredentialsUpdate(elevenlabsApiKey = OptionalField.Present(trimmed))
            "groq" -> TranscriptionCredentialsUpdate(groqApiKey = OptionalField.Present(trimmed))
            "deepgram" -> TranscriptionCredentialsUpdate(deepgramApiKey = OptionalField.Present(trimmed))
            "gemini-live" -> TranscriptionCredentialsUpdate(geminiApiKey = OptionalField.Present(trimmed))
            "qwen-realtime" -> TranscriptionCredentialsUpdate(qwenApiKey = OptionalField.Present(trimmed))
            else -> return
        }
        applyCredentialPatch(patch)
    }

    fun clearCredential(providerKey: String) {
        val patch = when (providerKey) {
            "openai" -> TranscriptionCredentialsUpdate(openaiApiKey = OptionalField.Present(null))
            "elevenlabs" -> TranscriptionCredentialsUpdate(elevenlabsApiKey = OptionalField.Present(null))
            "groq" -> TranscriptionCredentialsUpdate(groqApiKey = OptionalField.Present(null))
            "deepgram" -> TranscriptionCredentialsUpdate(deepgramApiKey = OptionalField.Present(null))
            "gemini-live" -> TranscriptionCredentialsUpdate(geminiApiKey = OptionalField.Present(null))
            "qwen-realtime" -> TranscriptionCredentialsUpdate(qwenApiKey = OptionalField.Present(null))
            "openai-compatible" -> TranscriptionCredentialsUpdate(
                openaiCompatibleApiKey = OptionalField.Present(null),
                openaiCompatibleBaseUrl = OptionalField.Present(null),
                openaiCompatibleModel = OptionalField.Present(null),
            )
            else -> return
        }
        applyCredentialPatch(patch)
    }

    fun saveOpenAiCompatible(baseUrl: String, model: String, apiKey: String) {
        applyCredentialPatch(
            TranscriptionCredentialsUpdate(
                openaiCompatibleBaseUrl = OptionalField.Present(baseUrl.trim().takeIf { it.isNotEmpty() }),
                openaiCompatibleModel = OptionalField.Present(model.trim().takeIf { it.isNotEmpty() }),
                openaiCompatibleApiKey = if (apiKey.trim().isNotEmpty()) {
                    OptionalField.Present(apiKey.trim())
                } else {
                    OptionalField.Absent
                },
            ),
        )
    }

    fun saveElevenLabsMaxDuration(seconds: Int) {
        applyCredentialPatch(
            TranscriptionCredentialsUpdate(
                elevenLabsMaxDurationSeconds = OptionalField.Present(seconds.coerceIn(60, 7200)),
            ),
        )
    }

    private fun applyCredentialPatch(patch: TranscriptionCredentialsUpdate) {
        if (!ownerState.value || credentialsBusy.value) return
        credentialsBusy.value = true
        credentialsError.value = null
        scope.launch {
            try {
                credentialsState.value = voiceApi.updateTranscriptionCredentials(patch)
                credentialsBusy.value = false
                refreshBackends()
                refreshProviders()
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                credentialsBusy.value = false
                credentialsError.value = e.message?.takeIf { it.isNotBlank() } ?: ""
            }
        }
    }

    private fun write(transform: (VoiceSettings) -> VoiceSettings) {
        scope.launch { voicePrefs.update(transform) }
    }

    private data class Quint(
        val dv: List<VoiceInfo>?,
        val playing: String?,
        val creds: TranscriptionCredentialStatus?,
        val cBusy: Boolean,
        val cErr: String?,
    )
}
