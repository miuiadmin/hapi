package app.hapi.companion.feature.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

enum class VoiceInputMode(val storageKey: String) {
    ASSISTANT("assistant"),
    DICTATION("dictation");

    companion object {
        fun fromStorageKey(raw: String?): VoiceInputMode =
            entries.firstOrNull { it.storageKey == raw } ?: DICTATION
    }
}

enum class VoiceResponseLength(val storageKey: String) {
    BRIEF("brief"),
    BALANCED("balanced"),
    DETAILED("detailed");

    companion object {
        fun fromStorageKey(raw: String?): VoiceResponseLength =
            entries.firstOrNull { it.storageKey == raw } ?: BALANCED
    }
}

enum class VoicePersonalityPreset(val storageKey: String) {
    BALANCED("balanced"),
    WARM("warm"),
    CALM("calm"),
    DIRECT("direct"),
    CUSTOM("custom");

    companion object {
        fun fromStorageKey(raw: String?): VoicePersonalityPreset =
            entries.firstOrNull { it.storageKey == raw } ?: BALANCED
    }
}

internal fun normalizeVoiceTranscriptionMode(raw: String?): String = if (raw == "realtime") "realtime" else "standard"

data class VoiceSettings(
    val voiceMode: VoiceInputMode = VoiceInputMode.DICTATION,
    val backend: String? = null,
    val elevenLabsVoiceId: String? = null,
    val geminiVoiceId: String? = null,
    val qwenVoiceId: String? = null,
    val transcriptionMode: String = "standard",
    val proactiveOpening: Boolean = false,
    val responseLength: VoiceResponseLength = VoiceResponseLength.BALANCED,
    val preset: VoicePersonalityPreset = VoicePersonalityPreset.BALANCED,
    val identity: String = "",
    val character: String = "",
    val soundChimes: Boolean = true,
    val diagnosticLog: Boolean = false,
) {
    fun voiceIdFor(backend: String?): String? = when (backend) {
        "gemini-live" -> geminiVoiceId
        "qwen-realtime" -> qwenVoiceId
        else -> elevenLabsVoiceId
    }

    fun withVoiceId(backend: String?, voiceId: String?): VoiceSettings = when (backend) {
        "gemini-live" -> copy(geminiVoiceId = voiceId)
        "qwen-realtime" -> copy(qwenVoiceId = voiceId)
        else -> copy(elevenLabsVoiceId = voiceId)
    }
}

interface VoicePrefs {
    val settings: Flow<VoiceSettings>
    suspend fun update(transform: (VoiceSettings) -> VoiceSettings)
}

class InMemoryVoicePrefs(initial: VoiceSettings = VoiceSettings()) : VoicePrefs {
    private val state = MutableStateFlow(initial)
    override val settings: StateFlow<VoiceSettings> = state.asStateFlow()
    override suspend fun update(transform: (VoiceSettings) -> VoiceSettings) {
        state.update(transform)
    }
}

class DataStoreVoicePrefs(private val dataStore: DataStore<Preferences>) : VoicePrefs {

    override val settings: Flow<VoiceSettings> = dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map(::read)
        .distinctUntilChanged()

    override suspend fun update(transform: (VoiceSettings) -> VoiceSettings) {
        dataStore.edit { prefs ->
            val next = transform(read(prefs))
            writeTransferable(prefs, next)
            prefs[CHIMES_KEY] = next.soundChimes
            prefs[DIAGNOSTIC_LOG_KEY] = next.diagnosticLog
        }
    }

    companion object {
        internal fun read(prefs: Preferences): VoiceSettings = VoiceSettings(
            voiceMode = VoiceInputMode.fromStorageKey(prefs[MODE_KEY]),
            backend = prefs[BACKEND_KEY]?.takeIf { it.isNotBlank() },
            elevenLabsVoiceId = prefs[ELEVENLABS_VOICE_KEY]?.takeIf { it.isNotBlank() },
            geminiVoiceId = prefs[GEMINI_VOICE_KEY]?.takeIf { it.isNotBlank() },
            qwenVoiceId = prefs[QWEN_VOICE_KEY]?.takeIf { it.isNotBlank() },
            transcriptionMode = normalizeVoiceTranscriptionMode(prefs[TRANSCRIPTION_MODE_KEY]),
            proactiveOpening = prefs[PROACTIVE_KEY] ?: false,
            responseLength = VoiceResponseLength.fromStorageKey(prefs[RESPONSE_LENGTH_KEY]),
            preset = VoicePersonalityPreset.fromStorageKey(prefs[PRESET_KEY]),
            identity = prefs[IDENTITY_KEY].orEmpty(),
            character = prefs[CHARACTER_KEY].orEmpty(),
            soundChimes = prefs[CHIMES_KEY] ?: true,
            diagnosticLog = prefs[DIAGNOSTIC_LOG_KEY] ?: false,
        )

        internal fun writeTransferable(prefs: MutablePreferences, next: VoiceSettings) {
            prefs[MODE_KEY] = next.voiceMode.storageKey
            if (next.backend.isNullOrBlank()) prefs.remove(BACKEND_KEY) else prefs[BACKEND_KEY] = next.backend
            if (next.elevenLabsVoiceId.isNullOrBlank()) prefs.remove(ELEVENLABS_VOICE_KEY) else prefs[ELEVENLABS_VOICE_KEY] = next.elevenLabsVoiceId
            if (next.geminiVoiceId.isNullOrBlank()) prefs.remove(GEMINI_VOICE_KEY) else prefs[GEMINI_VOICE_KEY] = next.geminiVoiceId
            if (next.qwenVoiceId.isNullOrBlank()) prefs.remove(QWEN_VOICE_KEY) else prefs[QWEN_VOICE_KEY] = next.qwenVoiceId
            prefs[TRANSCRIPTION_MODE_KEY] = normalizeVoiceTranscriptionMode(next.transcriptionMode)
            prefs[PROACTIVE_KEY] = next.proactiveOpening
            prefs[RESPONSE_LENGTH_KEY] = next.responseLength.storageKey
            prefs[PRESET_KEY] = next.preset.storageKey
            prefs[IDENTITY_KEY] = next.identity
            prefs[CHARACTER_KEY] = next.character
        }

        val MODE_KEY = stringPreferencesKey("voice_input_mode")
        val BACKEND_KEY = stringPreferencesKey("voice_backend")
        val ELEVENLABS_VOICE_KEY = stringPreferencesKey("voice_elevenlabs_id")
        val GEMINI_VOICE_KEY = stringPreferencesKey("voice_gemini_id")
        val QWEN_VOICE_KEY = stringPreferencesKey("voice_qwen_id")
        val TRANSCRIPTION_MODE_KEY = stringPreferencesKey("voice_transcription_mode")
        val PROACTIVE_KEY = booleanPreferencesKey("voice_proactive_opening")
        val RESPONSE_LENGTH_KEY = stringPreferencesKey("voice_response_length")
        val PRESET_KEY = stringPreferencesKey("voice_personality_preset")
        val IDENTITY_KEY = stringPreferencesKey("voice_personality_identity")
        val CHARACTER_KEY = stringPreferencesKey("voice_personality_character")
        val CHIMES_KEY = booleanPreferencesKey("voice_sound_chimes")
        val DIAGNOSTIC_LOG_KEY = booleanPreferencesKey("voice_diagnostic_log")
    }
}
