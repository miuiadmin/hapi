package app.hapi.companion

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.rememberNavController
import app.hapi.companion.ui.components.HapiToastWords
import app.hapi.companion.ui.components.LocalHapiToasts
import app.hapi.companion.ui.components.Text
import app.hapi.companion.ui.theme.HapiTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The app's toasts (web `ToastProvider` + `ToastContainer`, once at the root):
 * a page composed under [AppToasts] shows into the one strip, and the strip
 * is drawn over the page, where the web's is.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class AppToastsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `what a page says is drawn by the one strip over the page`() {
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                AppToasts(rememberNavController(), hubGraph = null) {
                    // Any page of the app: here one that says a pin could not be updated when touched.
                    val toasts = LocalHapiToasts.current
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Box(
                            Modifier.fillMaxSize().clickable {
                                toasts.show(HapiToastWords(title = "Could not update pin", body = "HTTP 500"))
                            },
                        ) {
                            Text("The list", Modifier.align(Alignment.Center))
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag("toast").assertCountEquals(0)

        compose.onNodeWithText("The list").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("toast-title", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("HTTP 500").assertIsDisplayed()
        // The page is still there, under the strip.
        compose.onNodeWithText("The list").assertIsDisplayed()
    }
}
