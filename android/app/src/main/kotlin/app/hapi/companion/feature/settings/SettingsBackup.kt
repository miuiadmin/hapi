package app.hapi.companion.feature.settings

import app.hapi.companion.feature.chat.composer.DictationPrefs
import app.hapi.companion.feature.directorybrowser.DirectoryBrowserPrefs
import app.hapi.companion.feature.files.DirectorySortPrefs
import app.hapi.companion.feature.files.MarkdownPreviewPrefs
import app.hapi.companion.feature.sessions.SessionExportFormatStore
import app.hapi.companion.feature.sessions.SessionGroupDisplayPrefs
import app.hapi.companion.feature.sessions.SessionListOrderStore
import app.hapi.companion.feature.sessions.sessionListStatusFromSettings
import app.hapi.companion.feature.settings.WebSettingsKey.*
import app.hapi.companion.feature.terminal.TerminalFontPrefs
import app.hapi.companion.feature.terminal.TerminalFontSizes
import app.hapi.companion.ui.theme.ColorThemePreset
import app.hapi.protocol.chat.SessionExportFormat
import app.hapi.protocol.wire.SessionListOrder
import app.hapi.protocol.wire.SessionListSort
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

const val SETTINGS_BACKUP_FORMAT = "hapi-web-settings"
const val SETTINGS_BACKUP_VERSION = 1
internal const val MAX_SETTINGS_BACKUP_BYTES = 1024 * 1024

@Serializable
data class SettingsBackupFile(
    val format: String = SETTINGS_BACKUP_FORMAT,
    val version: Int = SETTINGS_BACKUP_VERSION,
    val exportedAt: String = "",
    val settings: Map<String, String> = emptyMap(),
)

/** Gateway wrapping the local preference stores; this never writes Hub settings or credentials. */
internal class SettingsBackupGateway(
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
    private val voicePrefs: VoicePrefs,
    private val chatShortcutsPrefs: ChatShortcutsPrefs,
    private val directorySortPrefs: DirectorySortPrefs,
    private val directoryBrowserPrefs: DirectoryBrowserPrefs,
    private val terminalFontPrefs: TerminalFontPrefs,
    private val passthrough: SettingsBackupPassthrough,
    private val nowIso: () -> String = { Instant.now().toString() },
) {
    suspend fun exportJson(): String {
        val theme = themePrefs.settings.first()
        val language = languagePrefs.language.first()
        val display = displayPrefs.settings.first()
        val chat = chatPrefs.settings.first()
        val order = sessionListOrderPrefs.order.first()
        val status = sessionListOrderPrefs.status.first() ?: sessionListStatusFromSettings(null, display.showActiveSessionsOnly)
        val groupDisplay = sessionGroupDisplayPrefs.settings(hubUrl).first()
        val voice = voicePrefs.settings.first()
        val shortcuts = chatShortcutsPrefs.shortcuts.first()
        val residual = passthrough.read()

        val map = buildMap {
            for ((key, value) in residual) if (key.webOnly) put(key, value)
            put(APPEARANCE, theme.mode.storageKey)
            put(COLOR_THEME, theme.preset.storageKey)
            val colors = themePrefs.themeColors.first()
            if (colors.isNotEmpty()) put(THEME_COLORS, SettingsBackupValueCodecs.themeColors(colors))
            if (language != AppLanguage.SYSTEM) put(LANGUAGE, language.storageKey)
            put(FONT_SCALE, if (display.fontScale == AppFontScale.M) "1" else display.fontScale.factor.toString())
            terminalFontPrefs.load()?.takeIf { it in TerminalFontSizes.values }?.let { put(TERMINAL_FONT_SIZE, it.toString()) }
            put(SESSION_PREVIEW_LIMIT, display.sessionPreviewLimit.toString())
            put(PIN_IN_PROGRESS, display.pinInProgressMode.storageKey)
            put(KEEP_UNREAD, display.keepUnreadSessionsVisible.toString())
            put(COMPACT_ROWS, display.compactRows.toString())
            put(SHOW_PRESENCE_BADGE, display.showPresenceBadge.toString())
            put(EAGER_LOADING, display.eagerLoading.toString())
            put(BASELINE_LOADING, display.baselineMode.toString())
            put(SESSION_STATUS_MODE, display.sessionListStatusMode.storageKey)
            put(HEADER_METADATA, encodeHeaderMetadata(display.headerMetadata))
            put(APP_BADGE, display.appBadgeEnabled.toString())
            put(CODE_WRAP, codeWrapPrefs.wrap.first().toString())
            if (markdownPreviewPrefs.source.first()) put(MARKDOWN_MODE, "source")
            put(COMPOSER_ENTER, chat.enterBehavior.storageKey)
            put(REASONING_COLLAPSED, chat.reasoningCollapsed.toString())
            put(EXPLORATION_COLLAPSED, chat.toolCardsCollapsed.toString())
            put(TOOL_CARD_MODE, chat.toolCardDisplayMode.storageKey)
            put(TOOL_GROUP_BACKGROUND, exportSurfaceColor(chat.toolGroupBackground, residual[TOOL_GROUP_BACKGROUND]))
            put(USER_MESSAGE_BACKGROUND, exportSurfaceColor(chat.userMessageBackground, residual[USER_MESSAGE_BACKGROUND]))
            put(CONCISE_CHAT, chat.conciseView.toString())
            SettingsBackupValueCodecs.encodeToolbar(chat.composerToolbarLayout, residual[COMPOSER_TOOLBAR])?.let { put(COMPOSER_TOOLBAR, it) }
            put(SESSION_EXPORT_FORMAT, sessionExportFormatStore.read().storageValue)
            dictationPrefs.providerId.first()?.let { put(TRANSCRIPTION_PROVIDER, it) }
            dictationPrefs.language.first()?.let { put(VOICE_LANGUAGE, it) }
            put(TRANSCRIPTION_MODE, normalizeVoiceTranscriptionMode(voice.transcriptionMode))
            put(VOICE_MODE, voice.voiceMode.storageKey)
            voice.backend?.let { put(VOICE_BACKEND, it) }
            if (voice.proactiveOpening) put(VOICE_PROACTIVE, "true")
            voice.elevenLabsVoiceId?.let { put(ELEVENLABS_VOICE, it) }
            voice.geminiVoiceId?.let { put(GEMINI_VOICE, it) }
            voice.qwenVoiceId?.let { put(QWEN_VOICE, it) }
            SettingsBackupValueCodecs.encodeVoicePersonality(voice, residual[VOICE_PERSONALITY])?.let { put(VOICE_PERSONALITY, it) }
            if (shortcuts != ChatShortcuts.DEFAULT) put(CHAT_SHORTCUTS, ChatShortcuts.encodeJson(shortcuts))
            put(SESSION_SORT, order.sort.storageKey)
            put(SESSION_ACTIVE_FIRST, order.activeFirst.toString())
            put(SESSION_STATUS, status.storageKey)
            put(SESSION_UNREAD_ONLY, (sessionListOrderPrefs.unreadOnly.first() ?: false).toString())
            put(DIRECTORY_SORT, SettingsBackupValueCodecs.directorySort(directorySortPrefs.sort.first()))
            put(SHOW_HIDDEN, if (directoryBrowserPrefs.readShowHidden()) "1" else "0")
            if (groupDisplay.names.isNotEmpty() || groupDisplay.pinned.isNotEmpty()) {
                put(GROUP_SETTINGS, SessionGroupDisplayPrefs.encode(groupDisplay))
            }
        }

        val file = SettingsBackupFile(exportedAt = nowIso(), settings = map.mapKeys { it.key.storageKey })
        return prettyJson.encodeToString(SettingsBackupFile.serializer(), file)
    }

    /** Validate the whole envelope before touching any store. Missing v1 keys act as removal, not merge. */
    suspend fun importJson(rawJson: String): AppLanguage {
        val settings = readSettings(rawJson)
        fun bool(key: WebSettingsKey, default: Boolean = false) = settings[key]?.toBooleanStrictOrNull() ?: default
        fun nonBlank(key: WebSettingsKey) = settings[key]?.takeIf { it.isNotBlank() }

        themePrefs.setMode(ThemeMode.fromStorageKey(settings[APPEARANCE]))
        themePrefs.setPreset(ColorThemePreset.fromStorageKey(settings[COLOR_THEME]))
        themePrefs.replaceColors(SettingsBackupValueCodecs.themeColors(settings[THEME_COLORS]))
        val targetLang = AppLanguage.fromStorageKey(settings[LANGUAGE])
        languagePrefs.setLanguage(targetLang)

        val defaultDisplay = DisplaySettings()
        displayPrefs.update {
            DisplaySettings(
                sessionPreviewLimit = settings[SESSION_PREVIEW_LIMIT]?.toIntOrNull()
                    ?.let(SessionPreviewLimit::coerce) ?: defaultDisplay.sessionPreviewLimit,
                pinInProgressMode = PinInProgressMode.fromStorageKey(settings[PIN_IN_PROGRESS]),
                keepUnreadSessionsVisible = bool(KEEP_UNREAD, defaultDisplay.keepUnreadSessionsVisible),
                compactRows = bool(COMPACT_ROWS),
                showPresenceBadge = bool(SHOW_PRESENCE_BADGE, defaultDisplay.showPresenceBadge),
                eagerLoading = bool(EAGER_LOADING),
                baselineMode = bool(BASELINE_LOADING),
                sessionListStatusMode = SessionListStatusMode.fromStorageKey(settings[SESSION_STATUS_MODE]),
                headerMetadata = decodeHeaderMetadata(settings[HEADER_METADATA]),
                fontScale = AppFontScale.fromFactor(settings[FONT_SCALE]?.toFloatOrNull()),
                appBadgeEnabled = bool(APP_BADGE),
            )
        }
        sessionListOrderPrefs.replaceFilters(sessionListStatusFromSettings(settings[SESSION_STATUS], bool(LEGACY_ACTIVE_ONLY)), bool(SESSION_UNREAD_ONLY))
        sessionListOrderPrefs.setSort(SessionListSort.fromStorageKey(settings[SESSION_SORT]))
        sessionListOrderPrefs.setActiveFirst(bool(SESSION_ACTIVE_FIRST, SessionListOrder.Default.activeFirst))

        val defaultChat = ChatSettings()
        chatPrefs.update {
            ChatSettings(
                enterBehavior = ComposerEnterBehavior.fromStorageKey(settings[COMPOSER_ENTER]),
                reasoningCollapsed = bool(REASONING_COLLAPSED, defaultChat.reasoningCollapsed),
                toolCardsCollapsed = bool(EXPLORATION_COLLAPSED, defaultChat.toolCardsCollapsed),
                toolGroupBackground = parseSurfaceColor(settings[TOOL_GROUP_BACKGROUND]),
                userMessageBackground = parseSurfaceColor(settings[USER_MESSAGE_BACKGROUND]),
                conciseView = bool(CONCISE_CHAT),
                toolCardDisplayMode = SettingsBackupValueCodecs.toolCardMode(settings[TOOL_CARD_MODE], settings[LEGACY_TOOL_GROUPING], settings[LEGACY_TERMINAL_TOOL_MODE]),
                composerToolbarLayout = SettingsBackupValueCodecs.decodeToolbar(settings[COMPOSER_TOOLBAR]),
            )
        }
        codeWrapPrefs.setWrap(bool(CODE_WRAP))
        markdownPreviewPrefs.setSource(settings[MARKDOWN_MODE] == "source")
        directorySortPrefs.setSort(SettingsBackupValueCodecs.directorySort(settings[DIRECTORY_SORT]))
        directoryBrowserPrefs.writeShowHidden(settings[SHOW_HIDDEN] == "1")
        val font = TerminalFontSizes.parse(settings[TERMINAL_FONT_SIZE])
        if (font == null) terminalFontPrefs.reset() else terminalFontPrefs.save(font)
        sessionExportFormatStore.write(SessionExportFormat.fromStorageValue(settings[SESSION_EXPORT_FORMAT]))
        dictationPrefs.setProviderId(nonBlank(TRANSCRIPTION_PROVIDER))
        dictationPrefs.setLanguage(nonBlank(VOICE_LANGUAGE))
        voicePrefs.update { current ->
            SettingsBackupValueCodecs.applyVoicePersonality(current, settings[VOICE_PERSONALITY]).copy(
                voiceMode = VoiceInputMode.fromStorageKey(settings[VOICE_MODE]),
                backend = nonBlank(VOICE_BACKEND),
                proactiveOpening = bool(VOICE_PROACTIVE),
                transcriptionMode = normalizeVoiceTranscriptionMode(settings[TRANSCRIPTION_MODE]),
                elevenLabsVoiceId = nonBlank(ELEVENLABS_VOICE) ?: nonBlank(LEGACY_ELEVENLABS_VOICE),
                geminiVoiceId = nonBlank(GEMINI_VOICE),
                qwenVoiceId = nonBlank(QWEN_VOICE),
            )
        }
        chatShortcutsPrefs.setShortcuts(ChatShortcuts.decodeJson(settings[CHAT_SHORTCUTS]))
        sessionGroupDisplayPrefs.replace(hubUrl, SessionGroupDisplayPrefs.decode(settings[GROUP_SETTINGS]))
        passthrough.replace(settings)
        return targetLang
    }

    private companion object {
        val prettyJson = Json {
            prettyPrint = true
            encodeDefaults = true
        }
        val jsonNumber = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")

        fun readSettings(raw: String): Map<WebSettingsKey, String> {
            require(raw.length <= MAX_SETTINGS_BACKUP_BYTES && raw.toByteArray().size <= MAX_SETTINGS_BACKUP_BYTES) {
                "HAPI settings file is too large"
            }
            val obj = Json.parseToJsonElement(raw) as? JsonObject
                ?: throw IllegalArgumentException("Not a HAPI settings file")
            requireValidJsonLiterals(obj)
            val version = (obj["version"] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
            val settings = obj["settings"] as? JsonObject
            require(obj.string("format") == SETTINGS_BACKUP_FORMAT && version == SETTINGS_BACKUP_VERSION.toDouble() && settings != null) {
                "Not a HAPI settings file"
            }
            // Like Web, exportedAt is informational and non-string values are absent.
            return buildMap { for (key in WebSettingsKey.entries) settings.string(key.storageKey)?.let { put(key, it) } }
        }

        /** JsonElement decoding can represent a bare token as an unquoted JsonPrimitive. */
        fun requireValidJsonLiterals(element: JsonElement) {
            val pending = ArrayDeque<JsonElement>()
            pending.add(element)
            while (pending.isNotEmpty()) {
                when (val next = pending.removeLast()) {
                    is JsonObject -> pending.addAll(next.values)
                    is JsonArray -> pending.addAll(next)
                    is JsonPrimitive -> require(next.isString || next.content in setOf("true", "false", "null") || jsonNumber.matches(next.content)) {
                        "Not a HAPI settings file"
                    }
                }
            }
        }

        fun exportSurfaceColor(color: ChatSurfaceColor, residual: String?): String = when (color) {
            ChatSurfaceColor.DEFAULT -> residual ?: "default"
            else -> "preset:${color.storageKey}"
        }

        fun parseSurfaceColor(raw: String?): ChatSurfaceColor = ChatSurfaceColor.fromStorageKey(raw?.removePrefix("preset:"))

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
            val obj = raw?.asSettingsObject() ?: return default
            fun bool(key: String, fallback: Boolean): Boolean =
                (obj[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: fallback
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
