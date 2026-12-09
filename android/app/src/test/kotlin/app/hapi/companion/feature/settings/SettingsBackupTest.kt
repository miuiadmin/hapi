package app.hapi.companion.feature.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.hapi.companion.di.DataStoreSessionGroupDisplayPrefs
import app.hapi.companion.feature.chat.composer.DataStoreDictationPrefs
import app.hapi.companion.feature.directorybrowser.DataStoreDirectoryBrowserPrefs
import app.hapi.companion.feature.files.DirectorySort
import app.hapi.companion.feature.files.DirectorySortDirection
import app.hapi.companion.feature.files.DirectorySortField
import app.hapi.companion.feature.files.DirectorySortPrefs
import app.hapi.companion.feature.files.MarkdownPreviewPrefs
import app.hapi.companion.feature.sessions.DataStoreSessionExportFormatStore
import app.hapi.companion.feature.sessions.GroupDisplaySettings
import app.hapi.companion.feature.sessions.SessionListOrderPrefs
import app.hapi.companion.feature.sessions.SessionListStatus
import app.hapi.companion.feature.terminal.TerminalFontPrefs
import app.hapi.companion.ui.theme.ColorThemePreset
import app.hapi.companion.ui.theme.ThemeColorAppearance
import app.hapi.companion.ui.theme.ThemeColorKey
import app.hapi.protocol.chat.SessionExportFormat
import app.hapi.protocol.wire.SessionListOrder
import app.hapi.protocol.wire.SessionListSort
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsBackupTest {
    @get:Rule val tmp = TemporaryFolder()

    private class TerminalFont : TerminalFontPrefs {
        private var current: Int? = null
        override fun load() = current
        override fun save(sizeSp: Int) { current = sizeSp }
        override fun reset() { current = null }
    }

    private class Stores(scope: CoroutineScope, file: File) {
        val data = PreferenceDataStoreFactory.create(scope = scope) { file }
        val theme = ThemePrefs(data)
        val language = LanguagePrefs(data)
        val display = DataStoreDisplayPrefs(data)
        val chat = DataStoreChatPrefs(data)
        val wrap = CodeWrapPrefs(data)
        val markdown = MarkdownPreviewPrefs(data)
        val order = SessionListOrderPrefs(data)
        val format = DataStoreSessionExportFormatStore(data)
        val dictation = DataStoreDictationPrefs(data)
        val groups = DataStoreSessionGroupDisplayPrefs(data)
        val voice = DataStoreVoicePrefs(data)
        val shortcuts = DataStoreChatShortcutsPrefs(data)
        val directorySort = DirectorySortPrefs(data)
        val browser = DataStoreDirectoryBrowserPrefs(data)
        val terminal = TerminalFont()

        fun gateway() = SettingsBackupGateway(
            hubUrl = HUB,
            themePrefs = theme,
            languagePrefs = language,
            displayPrefs = display,
            chatPrefs = chat,
            codeWrapPrefs = wrap,
            markdownPreviewPrefs = markdown,
            sessionListOrderPrefs = order,
            sessionExportFormatStore = format,
            dictationPrefs = dictation,
            sessionGroupDisplayPrefs = groups,
            voicePrefs = voice,
            chatShortcutsPrefs = shortcuts,
            directorySortPrefs = directorySort,
            directoryBrowserPrefs = browser,
            terminalFontPrefs = terminal,
            passthrough = SettingsBackupPassthrough(data),
            nowIso = { "2026-12-06T20:00:00Z" },
        )
    }

    private suspend fun withStores(block: suspend (Stores) -> Unit) {
        val job = SupervisorJob()
        val scope = CoroutineScope(Dispatchers.IO + job)
        try {
            block(Stores(scope, File(tmp.root, "settings.preferences_pb")))
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `Web full fixture applies, old aliases lose, and export remains a v1 file`() = runTest {
        withStores { s ->
            val fixture = fixture()
            assertEquals(54, fixture.settings.size)
            assertEquals(fixture.settings.keys, WebSettingsKey.entries.map { it.storageKey }.toSet())
            assertEquals(AppLanguage.SIMPLIFIED_CHINESE, s.gateway().importJson(encode(fixture)))
            assertEquals(ThemeMode.OLED, s.theme.settings.first().mode)
            assertEquals(ColorThemePreset.NORD, s.theme.settings.first().preset)
            assertEquals("#a0b1c2", s.theme.themeColors.first()[ThemeColorAppearance.LIGHT]?.get(ThemeColorKey.BACKGROUND)?.hex)
            assertEquals("#aaccee", s.theme.themeColors.first()[ThemeColorAppearance.DARK]?.get(ThemeColorKey.ACCENT)?.hex)
            assertEquals("#123456", s.theme.themeColors.first()[ThemeColorAppearance.OLED]?.get(ThemeColorKey.USER_BUBBLE)?.hex)
            assertEquals(17, s.terminal.load())
            assertEquals(DirectorySort(DirectorySortField.MODIFIED, DirectorySortDirection.DESC), s.directorySort.sort.first())
            assertTrue(s.browser.readShowHidden())
            assertTrue(s.display.settings.first().appBadgeEnabled)
            assertEquals(AppFontScale.XL, s.display.settings.first().fontScale)
            assertEquals(12, s.display.settings.first().sessionPreviewLimit)
            assertEquals(PinInProgressMode.JOBS, s.display.settings.first().pinInProgressMode)
            assertFalse(s.display.settings.first().headerMetadata.agent)
            assertTrue(s.display.settings.first().headerMetadata.createdAt)
            assertEquals(SessionListStatus.Archived, s.order.status.first())
            assertEquals(true, s.order.unreadOnly.first())
            assertEquals(SessionListOrder(SessionListSort.Created, activeFirst = false), s.order.order.first())
            assertEquals(ToolCardDisplayMode.COMPACT, s.chat.settings.first().toolCardDisplayMode)
            assertEquals(ChatSurfaceColor.SOFT_BLUE, s.chat.settings.first().toolGroupBackground)
            assertEquals(ComposerEnterBehavior.SEND, s.chat.settings.first().enterBehavior)
            assertEquals("alt+k", s.shortcuts.shortcuts.first()[ChatShortcutAction.SEND])
            assertTrue(s.wrap.wrap.first())
            assertTrue(s.markdown.source.first())
            assertEquals(SessionExportFormat.MARKDOWN, s.format.read())
            assertEquals(GroupDisplaySettings(mapOf("m1::/repo" to "Repo"), setOf("m1::/repo")), s.groups.settings(HUB).first())
            assertEquals("groq", s.dictation.providerId.first())
            assertEquals("ja", s.dictation.language.first())
            assertEquals(VoiceSettings(
                voiceMode = VoiceInputMode.ASSISTANT, backend = "gemini-live", elevenLabsVoiceId = "modern-voice",
                geminiVoiceId = "Kore", qwenVoiceId = "Tina", transcriptionMode = "realtime", proactiveOpening = true,
                responseLength = VoiceResponseLength.BRIEF, preset = VoicePersonalityPreset.WARM, identity = "Guide", character = "Patient",
            ), s.voice.settings.first())

            // A new gateway reads the opaque Web settings from DataStore. Native edits own their fields.
            s.voice.update { it.copy(identity = "Updated on Android") }
            val androidExport = decode(s.gateway().exportJson())
            assertEquals("hapi-web-settings", androidExport.format)
            assertEquals(1, androidExport.version)
            assertEquals("2026-12-06T20:00:00Z", androidExport.exportedAt)
            assertEquals("zh-CN", androidExport.settings["hapi-lang"])
            assertEquals("archived", androidExport.settings["hapi-session-list-status"])
            assertEquals("true", androidExport.settings["hapi-session-list-unread-only"])
            assertEquals("compact", androidExport.settings["hapi-tool-card-display-mode"])
            assertEquals("modern-voice", androidExport.settings["hapi-voice-elevenlabs"])
            assertEquals("custom:#abcdef", androidExport.settings["hapi-user-message-bg"])
            val legacy = setOf("hapi-show-active-sessions-only", "hapi-tool-grouping-mode", "hapi-terminal-tool-display-mode", "hapi-voice-id")
            assertEquals(fixture.settings.keys - legacy, androidExport.settings.keys)
            for (key in WebSettingsKey.entries.filter { it.webOnly }) {
                assertEquals(fixture.settings[key.storageKey], androidExport.settings[key.storageKey], key.storageKey)
            }
            val personality = androidExport.settings.getValue("hapi-voice-personality").asSettingsObject()!!
            assertEquals("Updated on Android", personality.string("identity"))
            assertEquals(JsonPrimitive(0.62), (personality["elevenLabs"] as JsonObject)["stability"])
            assertEquals(JsonPrimitive(false), (personality["gemini"] as JsonObject)["affective_dialog"])
            val toolbar = androidExport.settings.getValue("hapi-composer-toolbar-layout").asSettingsObject()!!
            assertEquals(listOf("terminal", "voiceMic", "switch", "abort").map(::JsonPrimitive), (toolbar["hidden"] as JsonArray).toList())
        }
    }

    @Test
    fun `legacy aliases resolve and output modern canonical keys`() = runTest {
        withStores { s ->
            val legacy = SettingsBackupFile(settings = mapOf(
                "hapi-lang" to "zh-Hans",
                "hapi-show-active-sessions-only" to "true",
                "hapi-tool-grouping-mode" to "classified",
                "hapi-terminal-tool-display-mode" to "detailed",
                "hapi-voice-id" to "old-voice",
                "hapi-voice-personality" to """{"customPrompt":" Legacy notes "}""",
            ))
            assertEquals(AppLanguage.SIMPLIFIED_CHINESE, s.gateway().importJson(encode(legacy)))
            val out = decode(s.gateway().exportJson()).settings
            assertEquals("zh-CN", out["hapi-lang"])
            assertEquals("active", out["hapi-session-list-status"])
            assertEquals("detailed", out["hapi-tool-card-display-mode"])
            assertEquals("old-voice", out["hapi-voice-elevenlabs"])
            assertEquals("Legacy notes", out["hapi-voice-personality"]?.asSettingsObject()?.string("character"))

            s.gateway().importJson(encode(legacy.copy(settings = legacy.settings + ("hapi-session-list-status" to "all"))))
            assertEquals(SessionListStatus.All, s.order.status.first())
        }
    }

    @Test
    fun `empty replacement resets shared fields and residuals but not Android-only preferences or another Hub`() = runTest {
        withStores { s ->
            s.gateway().importJson(encode(fixture()))
            s.theme.setDynamicColor(true)
            s.voice.update { it.copy(soundChimes = false, diagnosticLog = true) }
            s.groups.setName("https://other.test", "m2::/repo", "Do not touch")

            val cleared = s.gateway().importJson("""{"format":"hapi-web-settings","version":1,"settings":{}}""")
            assertEquals(AppLanguage.SYSTEM, cleared)
            assertEquals(ThemeSettings(dynamicColor = true), s.theme.settings.first())
            assertTrue(s.theme.themeColors.first().isEmpty())
            assertEquals(DisplaySettings(), s.display.settings.first())
            assertEquals(ChatSettings(), s.chat.settings.first())
            assertEquals(SessionListOrder.Default, s.order.order.first())
            assertEquals(SessionListStatus.All, s.order.status.first())
            assertEquals(false, s.order.unreadOnly.first())
            assertEquals(DirectorySort.DEFAULT, s.directorySort.sort.first())
            assertFalse(s.browser.readShowHidden())
            assertFalse(s.wrap.wrap.first())
            assertFalse(s.markdown.source.first())
            assertNull(s.terminal.load())
            assertNull(s.dictation.providerId.first())
            assertNull(s.dictation.language.first())
            assertEquals(SessionExportFormat.JSON, s.format.read())
            assertEquals(GroupDisplaySettings(), s.groups.settings(HUB).first())
            assertEquals(mapOf("m2::/repo" to "Do not touch"), s.groups.settings("https://other.test").first().names)
            assertEquals(VoiceSettings(soundChimes = false, diagnosticLog = true), s.voice.settings.first())
            assertEquals(ChatShortcuts.DEFAULT, s.shortcuts.shortcuts.first())
            val out = decode(s.gateway().exportJson()).settings
            assertTrue(WebSettingsKey.entries.filter { it.webOnly }.all { it.storageKey !in out })
            assertNull(out["hapi-voice-personality"])
            assertNull(out["hapi-composer-toolbar-layout"])
            assertEquals("default", out["hapi-user-message-bg"])
        }
    }

    @Test
    fun `bad envelopes are zero writes and unknown or oversized passthrough entries are ignored`() = runTest {
        withStores { s ->
            s.gateway().importJson(encode(fixture()))
            val before = s.data.data.first().asMap()
            val exportBefore = s.gateway().exportJson()
            val invalid = listOf(
                "not-json", "null", "[]", "{}",
                """{"format":"other","version":1,"settings":{}}""",
                """{"format":"hapi-web-settings","version":"1","settings":{}}""",
                """{"format":"hapi-web-settings","version":2,"settings":{}}""",
                """{"format":"hapi-web-settings","version":01,"settings":{}}""",
                """{"format":"hapi-web-settings","version":1,"settings":{"hapi-lang":unguarded}}""",
                """{"format":"hapi-web-settings","version":1,"settings":[]}""",
                """{"format":"hapi-web-settings","version":1,"settings":null}""",
                """{"format":"hapi-web-settings","version":1,"settings":{}} trailing""",
                " ".repeat(MAX_SETTINGS_BACKUP_BYTES) + "{}",
            )
            for (raw in invalid) {
                assertFailsWith<Exception> { s.gateway().importJson(raw) }
                assertEquals(before, s.data.data.first().asMap())
                assertEquals(exportBefore, s.gateway().exportJson())
            }
            val settings = buildJsonObject {
                put("hapi-lang", 12) // native reset, not string-coercion
                put("hapi-machine-labels", "中".repeat(24_000)) // 72 KiB UTF-8
                put("hapi-smooth-list-indicators", true) // removes the old opaque string value
                put("hapi.composer.richMentions", "0")
                put("hapi_hub_url", "https://external.test")
                put("hapi-auth", "fixture-value")
                put("hapi-voice-personality", """{"unexpected":"ignore","preset":"bogus","responseLength":"bogus"}""")
            }
            s.gateway().importJson(buildJsonObject {
                put("format", "hapi-web-settings")
                put("version", 1)
                put("settings", settings)
            }.toString())
            val out = decode(s.gateway().exportJson()).settings
            assertEquals("0", out["hapi.composer.richMentions"])
            assertTrue(setOf("hapi-lang", "hapi-auth", "hapi_hub_url", "hapi-machine-labels", "hapi-smooth-list-indicators", "hapi-voice-personality").none(out::containsKey))
        }
    }

    private fun fixture(): SettingsBackupFile = decode(checkNotNull(javaClass.getResource("/settings/web-settings-v1.json")).readText())
    private fun decode(raw: String): SettingsBackupFile = Json.decodeFromString(SettingsBackupFile.serializer(), raw)
    private fun encode(file: SettingsBackupFile): String = Json { encodeDefaults = true }.encodeToString(SettingsBackupFile.serializer(), file)

    private companion object { const val HUB = "https://hub.test" }
}
