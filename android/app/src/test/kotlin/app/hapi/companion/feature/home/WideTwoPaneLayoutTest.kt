package app.hapi.companion.feature.home

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.hapi.companion.ui.theme.HapiTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w960dp-h600dp-xxhdpi")
class WideTwoPaneLayoutTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `breakpoints distinguish phone from tablet wide workspace`() {
        assertFalse(isWideWorkspace(412))
        assertFalse(isWideWorkspace(839))
        assertTrue(isWideWorkspace(840))
        assertTrue(isWideWorkspace(1280))
        assertEquals(320.dp, wideSidebarWidth(960))
        assertEquals(360.dp, wideSidebarWidth(1280))
        assertFalse(isWideFilesPanelAvailable(1199))
        assertTrue(isWideFilesPanelAvailable(1200))
        assertEquals(360.dp, wideFilesPanelWidth(1200))
        assertEquals(420.dp, wideFilesPanelWidth(1440))
    }

    @Test
    fun `empty wide workspace pane renders prompt and launches new session`() {
        var clicked = 0
        composeRule.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                WideEmptySessionPane(onNewSession = { clicked++ })
            }
        }
        composeRule.onNodeWithTag("wide-empty-session-pane").assertIsDisplayed()
        composeRule.onNodeWithText("Select a session").assertIsDisplayed()
        composeRule.onNodeWithText("New session").performClick()
        assertEquals(1, clicked)
    }
}
