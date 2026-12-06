package app.hapi.companion.feature.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.hapi.companion.feature.chat.composer.DictationPrefs
import app.hapi.companion.feature.files.MarkdownPreviewPrefs
import app.hapi.companion.feature.sessions.GroupDisplaySettings
import app.hapi.companion.feature.sessions.InMemorySessionGroupDisplayPrefs
import app.hapi.companion.feature.sessions.InMemorySessionListOrderStore
import app.hapi.companion.feature.sessions.SessionExportFormatStore
import app.hapi.companion.ui.theme.ColorThemePreset
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.protocol.chat.SessionExportFormat
import app.hapi.protocol.wire.HapiJson
import app.hapi.protocol.wire.SessionListSort
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private class BackupFakeDictationPrefs : DictationPrefs {
    val providerFlow = MutableStateFlow<String?>(null)
    val langFlow = MutableStateFlow<String?>(null)
    override val providerId: Flow<String?> = providerFlow
    override val language: Flow<String?> = langFlow
    override suspend fun setProviderId(providerId: String?) { providerFlow.value = providerId }
    override suspend fun setLanguage(code: String?) { langFlow.value = code }
}

private class BackupFakeExportFormatStore : SessionExportFormatStore {
    var current: SessionExportFormat = SessionExportFormat.JSON
    override suspend fun read(): SessionExportFormat = current
    override suspend fun write(format: SessionExportFormat) { current = format }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class SettingsBackupTest {
    @get:Rule val compose = createComposeRule()

    private fun newGateway(tempDir: File): Triple<SettingsBackupGateway, ThemePrefs, LanguagePrefs> {
        val dsScope = CoroutineScope(Dispatchers.IO + Job())
        val dataStore = PreferenceDataStoreFactory.create(scope = dsScope) {
            File(tempDir, "prefs-${System.nanoTime()}.preferences_pb")
        }
        val themePrefs = ThemePrefs(dataStore)
        val languagePrefs = LanguagePrefs(dataStore)
        val gw = SettingsBackupGateway(
            hubUrl = "https://hub.test",
            themePrefs = themePrefs,
            languagePrefs = languagePrefs,
            displayPrefs = InMemoryDisplayPrefs(),
            chatPrefs = InMemoryChatPrefs(),
            codeWrapPrefs = CodeWrapPrefs(dataStore),
            markdownPreviewPrefs = MarkdownPreviewPrefs(dataStore),
            sessionListOrderPrefs = InMemorySessionListOrderStore(),
            sessionExportFormatStore = BackupFakeExportFormatStore(),
            dictationPrefs = BackupFakeDictationPrefs(),
            sessionGroupDisplayPrefs = InMemorySessionGroupDisplayPrefs(),
            nowIso = { "2026-12-06T20:00:00Z" },
        )
        return Triple(gw, themePrefs, languagePrefs)
    }

    @Test
    fun `exports web-compatible hapi-web-settings v1 json and restores into a fresh store`() = runBlocking {
        val tmp = kotlin.io.path.createTempDirectory("hapi-backup-test").toFile()
        try {
            val dsScope = CoroutineScope(Dispatchers.IO + Job())
            val ds1 = PreferenceDataStoreFactory.create(scope = dsScope) { File(tmp, "p1.preferences_pb") }
            val theme1 = ThemePrefs(ds1)
            val lang1 = LanguagePrefs(ds1)
            val display1 = InMemoryDisplayPrefs()
            val chat1 = InMemoryChatPrefs()
            val wrap1 = CodeWrapPrefs(ds1)
            val md1 = MarkdownPreviewPrefs(ds1)
            val order1 = InMemorySessionListOrderStore()
            val export1 = BackupFakeExportFormatStore()
            val dict1 = BackupFakeDictationPrefs()
            val groups1 = InMemorySessionGroupDisplayPrefs()

            theme1.setMode(ThemeMode.OLED)
            theme1.setPreset(ColorThemePreset.NORD)
            lang1.setLanguage(AppLanguage.SIMPLIFIED_CHINESE)
            display1.update {
                it.copy(
                    sessionPreviewLimit = 12,
                    showActiveSessionsOnly = true,
                    fontScale = AppFontScale.L,
                )
            }
            chat1.update {
                it.copy(
                    enterBehavior = ComposerEnterBehavior.SEND,
                    toolGroupBackground = ChatSurfaceColor.SOFT_BLUE,
                    conciseView = true,
                )
            }
            wrap1.setWrap(true)
            md1.setSource(true)
            order1.setSort(SessionListSort.Created)
            order1.setActiveFirst(false)
            export1.write(SessionExportFormat.MARKDOWN)
            dict1.setProviderId("groq")
            dict1.setLanguage("zh-CN")
            groups1.setName("https://hub.test", "m1::/repo", "Main App")
            groups1.setPinned("https://hub.test", "m1::/repo", true)

            val gw1 = SettingsBackupGateway(
                hubUrl = "https://hub.test",
                themePrefs = theme1,
                languagePrefs = lang1,
                displayPrefs = display1,
                chatPrefs = chat1,
                codeWrapPrefs = wrap1,
                markdownPreviewPrefs = md1,
                sessionListOrderPrefs = order1,
                sessionExportFormatStore = export1,
                dictationPrefs = dict1,
                sessionGroupDisplayPrefs = groups1,
                nowIso = { "2026-12-06T20:00:00Z" },
            )
            val json = gw1.exportJson()
            val decoded = HapiJson.decodeFromString(SettingsBackupFile.serializer(), json)
            assertEquals("hapi-web-settings", decoded.format)
            assertEquals(1, decoded.version)
            assertEquals("oled", decoded.settings["hapi-appearance"])
            assertEquals("preset:soft-blue", decoded.settings["hapi-tool-group-bg"])

            val ds2 = PreferenceDataStoreFactory.create(scope = dsScope) { File(tmp, "p2.preferences_pb") }
            val theme2 = ThemePrefs(ds2)
            val lang2 = LanguagePrefs(ds2)
            val display2 = InMemoryDisplayPrefs()
            val chat2 = InMemoryChatPrefs()
            val wrap2 = CodeWrapPrefs(ds2)
            val md2 = MarkdownPreviewPrefs(ds2)
            val order2 = InMemorySessionListOrderStore()
            val export2 = BackupFakeExportFormatStore()
            val dict2 = BackupFakeDictationPrefs()
            val groups2 = InMemorySessionGroupDisplayPrefs()
            val gw2 = SettingsBackupGateway(
                hubUrl = "https://hub.test",
                themePrefs = theme2,
                languagePrefs = lang2,
                displayPrefs = display2,
                chatPrefs = chat2,
                codeWrapPrefs = wrap2,
                markdownPreviewPrefs = md2,
                sessionListOrderPrefs = order2,
                sessionExportFormatStore = export2,
                dictationPrefs = dict2,
                sessionGroupDisplayPrefs = groups2,
            )

            val importedLang = gw2.importJson(json)
            assertEquals(AppLanguage.SIMPLIFIED_CHINESE, importedLang)
            assertEquals(ThemeMode.OLED, theme2.settings.first().mode)
            assertEquals(ColorThemePreset.NORD, theme2.settings.first().preset)
            assertEquals(12, display2.settings.first().sessionPreviewLimit)
            assertTrue(display2.settings.first().showActiveSessionsOnly)
            assertEquals(AppFontScale.L, display2.settings.first().fontScale)
            assertEquals(ComposerEnterBehavior.SEND, chat2.settings.first().enterBehavior)
            assertEquals(ChatSurfaceColor.SOFT_BLUE, chat2.settings.first().toolGroupBackground)
            assertTrue(chat2.settings.first().conciseView)
            assertTrue(wrap2.wrap.first())
            assertTrue(md2.source.first())
            assertEquals(SessionListSort.Created, order2.order.first().sort)
            assertFalse(order2.order.first().activeFirst)
            assertEquals(SessionExportFormat.MARKDOWN, export2.read())
            assertEquals("groq", dict2.providerId.first())
            assertEquals("zh-CN", dict2.language.first())
            assertEquals(
                GroupDisplaySettings(names = mapOf("m1::/repo" to "Main App"), pinned = setOf("m1::/repo")),
                groups2.settings("https://hub.test").first(),
            )

            // Importing minimal valid file resets omitted keys back to defaults.
            val resetLang = gw2.importJson("""{"format":"hapi-web-settings","version":1,"settings":{}}""")
            assertEquals(AppLanguage.SYSTEM, resetLang)
            assertEquals(ThemeMode.SYSTEM, theme2.settings.first().mode)
            assertFalse(wrap2.wrap.first())
            assertNull(dict2.providerId.first())
            assertEquals(GroupDisplaySettings(), groups2.settings("https://hub.test").first())
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `rejects invalid settings files without touching existing preferences`() = runBlocking {
        val tmp = kotlin.io.path.createTempDirectory("hapi-backup-bad").toFile()
        try {
            val (gw, theme, lang) = newGateway(tmp)
            theme.setMode(ThemeMode.DARK)
            lang.setLanguage(AppLanguage.JAPANESE)

            assertFailsWith<Exception> { gw.importJson("not-json") }
            assertFailsWith<IllegalArgumentException> { gw.importJson("""{"format":"other","version":1,"settings":{}}""") }
            assertFailsWith<IllegalArgumentException> { gw.importJson("""{"format":"hapi-web-settings","version":2,"settings":{}}""") }
            assertEquals(ThemeMode.DARK, theme.settings.first().mode)
            assertEquals(AppLanguage.JAPANESE, lang.language.first())
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `backup row renders export import buttons and inline import error`() {
        var exported = 0
        var imported = 0
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                SettingsGeneralContent(
                    theme = ThemeSettings(),
                    language = AppLanguage.SYSTEM,
                    hubUrl = "https://hub.test",
                    hubInfo = HubInfoState.Loading,
                    isOwner = false,
                    hubSettings = null,
                    hubSettingsSaveError = null,
                    onUpdateHubSettings = {},
                    dictationState = DictationSettingsUiState(),
                    onSetDictationProvider = {},
                    onSetDictationLanguage = {},
                    onOpenMachines = {},
                    onSetThemeMode = {},
                    onSetDynamicColor = {},
                    onSetPreset = {},
                    onSetLanguage = {},
                    onRetryHubInfo = {},
                    backupSupported = true,
                    backupImportError = true,
                    onExportBackup = { exported++ },
                    onImportBackup = { imported++ },
                    onBack = {},
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("settings-backup-export").performScrollTo().performClick()
        compose.onNodeWithTag("settings-backup-import").performScrollTo().performClick()
        compose.onNodeWithTag("settings-backup-import-error").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("This file is not a HAPI settings export.").assertIsDisplayed()
        assertEquals(1, exported)
        assertEquals(1, imported)
    }
}
