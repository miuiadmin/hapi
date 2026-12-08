package app.hapi.companion.feature.settings

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.protocol.wire.SqliteStorageUsageResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rUS-w412dp-h900dp", application = Application::class)
class StorageScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `weak network keeps last chart, but a forbidden response removes it`() {
        val use = SqliteStorageUsageResponse("/first/db.sqlite", 5L, 2L, 1L, 8L)
        val source = MutableStateFlow<StorageUiState>(StorageUiState.Loading)
        var refreshes = 0
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                StorageDashboard(rememberStoragePresentation(source), onRefresh = { refreshes++ }, onBack = {})
            }
        }
        compose.onNodeWithText("Refreshing…").assertIsNotEnabled()
        compose.onNodeWithTag("storage-pie").assertDoesNotExist()
        compose.runOnIdle { source.value = StorageUiState.Data(use) }
        compose.onNodeWithText("/first/db.sqlite").assertExists()
        compose.onNodeWithText("Refresh").performClick()
        compose.runOnIdle {
            assertEquals(1, refreshes)
            source.value = StorageUiState.Data(use, isRefreshing = true)
        }
        compose.onNodeWithTag("storage-pie").assertExists()
        compose.onNodeWithText("Refreshing…").assertIsNotEnabled()
        compose.runOnIdle { source.value = StorageUiState.Data(use, refreshError = "Offline") }
        compose.onNodeWithText("Unable to load storage usage").assertExists()
        compose.onNodeWithText("Offline").assertExists()
        compose.onNodeWithText("/first/db.sqlite").assertExists()
        compose.runOnIdle { source.value = StorageUiState.Error("403", isForbidden = true) }
        compose.onNodeWithTag("storage-pie").assertDoesNotExist()
        compose.onNodeWithText("/first/db.sqlite").assertDoesNotExist()
        compose.onNodeWithText("This dashboard is only available to the hub owner (default namespace).").assertExists()
    }

    @Test
    fun `changed source has no prior hub chart`() {
        val use = SqliteStorageUsageResponse("/first/db.sqlite", 5L, 2L, 1L, 8L)
        val first = MutableStateFlow<StorageUiState>(StorageUiState.Data(use))
        val second = MutableStateFlow<StorageUiState>(StorageUiState.Error("Offline", isForbidden = false))
        val source = mutableStateOf(first)
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                StorageDashboard(rememberStoragePresentation(source.value), onRefresh = {}, onBack = {})
            }
        }
        compose.onNodeWithTag("storage-pie").assertExists()
        compose.runOnIdle { source.value = second }
        compose.onNodeWithText("Offline").assertExists()
        compose.onNodeWithTag("storage-pie").assertDoesNotExist()
    }

    @Test
    fun `website row opens the canonical HAPI site`() {
        var target: String? = null
        val handler = object : UriHandler {
            override fun openUri(uri: String) { target = uri }
        }
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                CompositionLocalProvider(LocalUriHandler provides handler) { SettingsWebsiteRow() }
            }
        }
        compose.onNodeWithText("Website").assertExists()
        compose.onNodeWithText("hapi.run").assertExists()
        compose.onNodeWithTag("settings-about-website").performClick()
        compose.runOnIdle { assertEquals("https://hapi.run", target) }
    }
}
