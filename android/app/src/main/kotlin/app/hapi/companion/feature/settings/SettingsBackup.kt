package app.hapi.companion.feature.settings

import app.hapi.companion.feature.chat.composer.DictationPrefs
import app.hapi.companion.feature.files.MarkdownPreviewPrefs
import app.hapi.companion.feature.sessions.GroupDisplaySettings
import app.hapi.companion.feature.sessions.SessionExportFormatStore
import app.hapi.companion.feature.sessions.SessionGroupDisplayPrefs
import app.hapi.companion.feature.sessions.SessionListOrderStore
import app.hapi.companion.ui.theme.ColorThemePreset
import app.hapi.protocol.chat.SessionExportFormat
import app.hapi.protocol.wire.HapiJson
import app.hapi.protocol.wire.SessionListOrder
import app.hapi.protocol.wire.SessionListSort
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val SETTINGS_BACKUP_FORMAT = "hapi-web-settings"
const val SETTINGS_BACKUP_VERSION = 1

@Serializable
data class SettingsBackupFile(
    val format: String = SETTINGS_BACKUP_FORMAT,
    val version: Int = SETTINGS_BACKUP_VERSION,
    val exportedAt: String = "",
    val settings: Map<String, String> = emptyMap(),
)

/** Gateway wrapping every local preference store for backup export and import. */
class SettingsBackupGateway(
    private val hubUrl: String,
    private val themePrefs: ThemePrefs,
    private val languagePrefs: LanguagePrefs,
    private val displayPrefs: DisplayPrefs,
    private val chatPrefs: ChatPrefs,
    private val codeWrapPrefs: CodeWrapPrefs,
    private val markdownPreviewPrefs: MarkdownPreviewPrefs,
    private val sessionListOrderPrefs: SessionListOrderStore,
    private val sessionExportFormatStore: SessionExportFormatStore,
    private val dictationPrefs: DictationPrefs,
    private val sessionGroupDisplayPrefs: SessionGroupDisplayPrefs,
    private val nowIso: () -> String = { Instant.now().toString() },
    private val voicePrefs: VoicePrefs = InMemoryVoicePrefs(),
    private val chatShortcutsPrefs: ChatShortcutsPrefs = InMemoryChatShortcutsPrefs(),
) {
    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    suspend fun exportJson(): String {
        val theme = themePrefs.settings.first()
        val language = languagePrefs.language.first()
        val display = displayPrefs.settings.first()
        val chat = chatPrefs.settings.first()
        val codeWrap = codeWrapPrefs.wrap.first()
        val markdownSource = markdownPreviewPrefs.source.first()
        val order = sessionListOrderPrefs.order.first()
        val exportFormat = sessionExportFormatStore.read()
        val dictationProvider = dictationPrefs.providerId.first()
        val dictationLang = dictationPrefs.language.first()
        val voice = voicePrefs.settings.first()
        val shortcuts = chatShortcutsPrefs.shortcuts.first()
        val groupDisplay = sessionGroupDisplayPrefs.settings(hubUrl).first()

        val map = linkedMapOf<String, String>()
        map["hapi-appearance"] = theme.mode.storageKey
        map["hapi-color-theme"] = theme.preset.storageKey
        if (language != AppLanguage.SYSTEM) {
            map["hapi-lang"] = language.storageKey
        }
        map["hapi-font-scale"] = formatFontScale(display.fontScale)
        map["hapi-session-preview-limit"] = display.sessionPreviewLimit.toString()
        map["hapi-show-active-sessions-only"] = display.showActiveSessionsOnly.toString()
        map["hapi-pin-in-progress-sessions"] = display.pinInProgressMode.storageKey
        map["hapi-keep-unread-sessions-visible"] = display.keepUnreadSessionsVisible.toString()
        map["hapi-session-list-compact-rows"] = display.compactRows.toString()
        map["hapi-session-list-show-presence-badge"] = display.showPresenceBadge.toString()
        map["hapi-session-list-eager-loading"] = display.eagerLoading.toString()
        map["hapi-session-list-baseline-mode"] = display.baselineMode.toString()
        map["hapi-session-list-status-mode"] = display.sessionListStatusMode.storageKey
        map["hapi-session-header-metadata"] = encodeHeaderMetadata(display.headerMetadata)
        map["hapi-code-wrap"] = codeWrap.toString()
        if (markdownSource) {
            map["hapi.filePreview.markdownMode.v1"] = "source"
        }
        map["hapi-composer-enter-behavior"] = chat.enterBehavior.storageKey
        map["hapi-reasoning-collapsed"] = chat.reasoningCollapsed.toString()
        map["hapi-codex-exploration-collapsed"] = chat.toolCardsCollapsed.toString()
        map["hapi-tool-card-display-mode"] = chat.toolCardDisplayMode.storageKey
        map["hapi-tool-group-bg"] = exportSurfaceColor(chat.toolGroupBackground)
        map["hapi-user-message-bg"] = exportSurfaceColor(chat.userMessageBackground)
        map["hapi-concise-chat-mode"] = chat.conciseView.toString()
        if (chat.composerToolbarLayout != ComposerToolbarLayout.DEFAULT) {
            map["hapi-composer-toolbar-layout"] = chat.composerToolbarLayout.encodeJson()
        }
        map["hapi.sessionExportFormat"] = exportFormat.storageValue
        dictationProvider?.let { map["hapi-transcription-provider"] = it }
        dictationLang?.let { map["hapi-voice-lang"] = it }
        map["hapi-voice-mode"] = voice.voiceMode.storageKey
        voice.backend?.let { map["hapi-voice-backend"] = it }
        if (voice.proactiveOpening) map["hapi-voice-proactive"] = "true"
        voice.elevenLabsVoiceId?.let { map["hapi-voice-elevenlabs"] = it }
        voice.geminiVoiceId?.let { map["hapi-voice-gemini"] = it }
        voice.qwenVoiceId?.let { map["hapi-voice-qwen"] = it }
        if (shortcuts != ChatShortcuts.DEFAULT) {
            map["hapi-chat-shortcuts"] = ChatShortcuts.encodeJson(shortcuts)
        }
        map["hapi-session-list-sort"] = order.sort.storageKey
        map["hapi-session-list-active-first"] = order.activeFirst.toString()
        if (groupDisplay.names.isNotEmpty() || groupDisplay.pinned.isNotEmpty()) {
            map["hapi.groupSettings.v1"] = SessionGroupDisplayPrefs.encode(groupDisplay)
        }

        val file = SettingsBackupFile(
            format = SETTINGS_BACKUP_FORMAT,
            version = SETTINGS_BACKUP_VERSION,
            exportedAt = nowIso(),
            settings = map,
        )
        return prettyJson.encodeToString(SettingsBackupFile.serializer(), file)
    }

    /**
     * Validates [rawJson] and replaces every supported setting (missing keys
     * reset to defaults, matching web `importSettings`). Returns the resolved
     * [AppLanguage] so the caller can apply per-app locales immediately.
     */
    suspend fun importJson(rawJson: String): AppLanguage {
        val parsed = HapiJson.parseToJsonElement(rawJson) as? JsonObject
            ?: throw IllegalArgumentException("Not a HAPI settings file")
        val format = (parsed["format"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val versionNum = (parsed["version"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()
        val settingsObj = parsed["settings"] as? JsonObject
        if (format != SETTINGS_BACKUP_FORMAT || versionNum != SETTINGS_BACKUP_VERSION || settingsObj == null) {
            throw IllegalArgumentException("Not a HAPI settings file")
        }
        val settings = buildMap {
            for ((k, v) in settingsObj) {
                val prim = v as? JsonPrimitive ?: continue
                if (prim.isString) put(k, prim.content)
            }
        }

        themePrefs.setMode(ThemeMode.fromStorageKey(settings["hapi-appearance"]))
        themePrefs.setPreset(ColorThemePreset.fromStorageKey(settings["hapi-color-theme"]))

        val targetLang = AppLanguage.fromStorageKey(settings["hapi-lang"])
        languagePrefs.setLanguage(targetLang)

        val defaultDisplay = DisplaySettings()
        displayPrefs.update {
            DisplaySettings(
                sessionPreviewLimit = settings["hapi-session-preview-limit"]?.toIntOrNull()
                    ?.let(SessionPreviewLimit::coerce)
                    ?: defaultDisplay.sessionPreviewLimit,
                showActiveSessionsOnly = settings["hapi-show-active-sessions-only"]?.toBooleanStrictOrNull()
                    ?: defaultDisplay.showActiveSessionsOnly,
                pinInProgressMode = settings["hapi-pin-in-progress-sessions"]
                    ?.let(PinInProgressMode::fromStorageKey)
                    ?: defaultDisplay.pinInProgressMode,
                keepUnreadSessionsVisible = settings["hapi-keep-unread-sessions-visible"]?.toBooleanStrictOrNull()
                    ?: defaultDisplay.keepUnreadSessionsVisible,
                compactRows = settings["hapi-session-list-compact-rows"]?.toBooleanStrictOrNull()
                    ?: defaultDisplay.compactRows,
                showPresenceBadge = settings["hapi-session-list-show-presence-badge"]?.toBooleanStrictOrNull()
                    ?: defaultDisplay.showPresenceBadge,
                eagerLoading = settings["hapi-session-list-eager-loading"]?.toBooleanStrictOrNull()
                    ?: defaultDisplay.eagerLoading,
                baselineMode = settings["hapi-session-list-baseline-mode"]?.toBooleanStrictOrNull()
                    ?: defaultDisplay.baselineMode,
                sessionListStatusMode = SessionListStatusMode.fromStorageKey(settings["hapi-session-list-status-mode"]),
                headerMetadata = decodeHeaderMetadata(settings["hapi-session-header-metadata"]),
                fontScale = settings["hapi-font-scale"]?.toFloatOrNull()
                    ?.let(AppFontScale::fromFactor)
                    ?: defaultDisplay.fontScale,
            )
        }

        val defaultChat = ChatSettings()
        chatPrefs.update {
            ChatSettings(
                enterBehavior = ComposerEnterBehavior.fromStorageKey(settings["hapi-composer-enter-behavior"]),
                reasoningCollapsed = settings["hapi-reasoning-collapsed"]?.toBooleanStrictOrNull()
                    ?: defaultChat.reasoningCollapsed,
                toolCardsCollapsed = settings["hapi-codex-exploration-collapsed"]?.toBooleanStrictOrNull()
                    ?: defaultChat.toolCardsCollapsed,
                toolGroupBackground = parseSurfaceColor(settings["hapi-tool-group-bg"]),
                userMessageBackground = parseSurfaceColor(settings["hapi-user-message-bg"]),
                conciseView = settings["hapi-concise-chat-mode"]?.toBooleanStrictOrNull()
                    ?: defaultChat.conciseView,
                toolCardDisplayMode = ToolCardDisplayMode.fromStorageKey(settings["hapi-tool-card-display-mode"]),
                composerToolbarLayout = ComposerToolbarLayout.decodeJson(settings["hapi-composer-toolbar-layout"]),
            )
        }

        codeWrapPrefs.setWrap(settings["hapi-code-wrap"]?.toBooleanStrictOrNull() ?: false)
        markdownPreviewPrefs.setSource(settings["hapi.filePreview.markdownMode.v1"] == "source")
        sessionListOrderPrefs.setSort(SessionListSort.fromStorageKey(settings["hapi-session-list-sort"]))
        sessionListOrderPrefs.setActiveFirst(
            settings["hapi-session-list-active-first"]?.toBooleanStrictOrNull()
                ?: SessionListOrder.Default.activeFirst,
        )
        sessionExportFormatStore.write(SessionExportFormat.fromStorageValue(settings["hapi.sessionExportFormat"]))
        dictationPrefs.setProviderId(settings["hapi-transcription-provider"]?.takeIf { it.isNotBlank() })
        dictationPrefs.setLanguage(settings["hapi-voice-lang"]?.takeIf { it.isNotBlank() })
        voicePrefs.update { cur ->
            cur.copy(
                voiceMode = VoiceInputMode.fromStorageKey(settings["hapi-voice-mode"]),
                backend = settings["hapi-voice-backend"]?.takeIf { it.isNotBlank() },
                proactiveOpening = settings["hapi-voice-proactive"] == "true",
                elevenLabsVoiceId = settings["hapi-voice-elevenlabs"]?.takeIf { it.isNotBlank() },
                geminiVoiceId = settings["hapi-voice-gemini"]?.takeIf { it.isNotBlank() },
                qwenVoiceId = settings["hapi-voice-qwen"]?.takeIf { it.isNotBlank() },
            )
        }
        chatShortcutsPrefs.setShortcuts(ChatShortcuts.decodeJson(settings["hapi-chat-shortcuts"]))

        val nextGroups = settings["hapi.groupSettings.v1"]
            ?.let(SessionGroupDisplayPrefs::decode)
            ?: GroupDisplaySettings()
        val currentGroups = sessionGroupDisplayPrefs.settings(hubUrl).first()
        for (removedKey in currentGroups.names.keys - nextGroups.names.keys) {
            sessionGroupDisplayPrefs.setName(hubUrl, removedKey, null)
        }
        for ((key, name) in nextGroups.names) {
            sessionGroupDisplayPrefs.setName(hubUrl, key, name)
        }
        for (removedPin in currentGroups.pinned - nextGroups.pinned) {
            sessionGroupDisplayPrefs.setPinned(hubUrl, removedPin, false)
        }
        for (key in nextGroups.pinned) {
            sessionGroupDisplayPrefs.setPinned(hubUrl, key, true)
        }

        return targetLang
    }

    private companion object {
        fun formatFontScale(scale: AppFontScale): String = when (scale) {
            AppFontScale.M -> "1"
            else -> scale.factor.toString()
        }

        fun exportSurfaceColor(color: ChatSurfaceColor): String = when (color) {
            ChatSurfaceColor.DEFAULT -> "default"
            else -> "preset:${color.storageKey}"
        }

        fun parseSurfaceColor(raw: String?): ChatSurfaceColor =
            ChatSurfaceColor.fromStorageKey(raw?.removePrefix("preset:"))

        fun encodeHeaderMetadata(meta: SessionHeaderMetadata): String = buildJsonObject {
            put("showLabels", meta.showLabels)
            put("agent", meta.agent)
            put("project", meta.project)
            put("machine", meta.machine)
            put("lastActive", meta.lastActive)
            put("model", meta.model)
            put("reasoning", meta.reasoning)
            put("fastMode", meta.fastMode)
            put("createdAt", meta.createdAt)
            put("updatedAt", meta.updatedAt)
            put("worktree", meta.worktree)
        }.toString()

        fun decodeHeaderMetadata(raw: String?): SessionHeaderMetadata {
            val default = SessionHeaderMetadata()
            if (raw.isNullOrBlank()) return default
            val obj = runCatching { HapiJson.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return default
            fun bool(key: String, fallback: Boolean): Boolean =
                (obj[key] as? JsonPrimitive)?.booleanOrNull ?: fallback
            return SessionHeaderMetadata(
                showLabels = bool("showLabels", default.showLabels),
                agent = bool("agent", default.agent),
                project = bool("project", default.project),
                machine = bool("machine", default.machine),
                lastActive = bool("lastActive", default.lastActive),
                model = bool("model", default.model),
                reasoning = bool("reasoning", default.reasoning),
                fastMode = bool("fastMode", default.fastMode),
                createdAt = bool("createdAt", default.createdAt),
                updatedAt = bool("updatedAt", default.updatedAt),
                worktree = bool("worktree", default.worktree),
            )
        }
    }
}
