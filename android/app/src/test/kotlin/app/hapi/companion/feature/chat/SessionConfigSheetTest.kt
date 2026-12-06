package app.hapi.companion.feature.chat

import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.protocol.catalog.CatalogOption
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The model rows of the session's settings sheet when the hub's catalog
 * answered (web `HappyComposer`'s model menu): each gateway's rows under its
 * name, a model the machine cannot use greyed out with the reason beside it
 * and not pickable, the session's row the selected one. Names are made up.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rUS-w412dp-h915dp-xxhdpi")
class SessionConfigSheetTest {
    @get:Rule val compose = createComposeRule()

    private val home = CatalogOption(
        value = """["hapi-11111111","made-up-model"]""", label = "Made-up", group = "gw-home", isCurrent = true,
    )
    private val away = CatalogOption(
        value = """["hapi-22222222","made-up-model"]""", label = "Made-up", group = "gw-away",
        enabled = false, unavailableReason = "machine-offline",
    )

    private fun show(picked: MutableList<String?>) {
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false, oled = false) {
                Surface {
                    SessionConfigSheetContent(
                        config = SessionConfigUi(
                            flavor = "dsh",
                            active = true,
                            controlledByUser = false,
                            permissionMode = "yolo",
                            permissionModes = emptyList(),
                            // The stored value names no row: the list's own mark says where the session is.
                            model = "auto",
                            modelOptions = listOf(CatalogOption(null, "Default"), home, away),
                            modelOptionsLoading = false,
                            effort = null,
                            effortOptions = null,
                        ),
                        onSetPermissionMode = {},
                        onSetModel = { picked += it },
                        onSetEffort = {},
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `each gateway heads its rows and a model the machine cannot use says why`() {
        show(mutableListOf())
        compose.onNodeWithText("gw-home").assertIsDisplayed()
        compose.onNodeWithText("gw-away").assertIsDisplayed()
        compose.onNodeWithText("That machine is offline").assertIsDisplayed()
        // Two gateways, two rows of the same name: each under its own gateway.
        compose.onAllNodesWithText("Made-up").assertCountEquals(2)
    }

    @Test
    fun `a model the machine cannot use cannot be picked`() {
        val picked = mutableListOf<String?>()
        show(picked)
        val rows = compose.onAllNodesWithText("Made-up")
        rows[1].assertIsNotEnabled()
        rows[1].performClick()
        compose.waitForIdle()
        assertTrue(picked.isEmpty(), "the unreachable row was picked: $picked")

        rows[0].assertIsEnabled()
        rows[0].performClick()
        compose.waitForIdle()
        assertEquals(listOf(home.value), picked)
    }

    @Test
    fun `the row the list marks as the session's is the selected one`() {
        show(mutableListOf())
        compose.onAllNodesWithText("Made-up")[0].assertIsSelected()
        compose.onAllNodesWithText("Made-up")[1].assertIsNotSelected()
        compose.onNodeWithText("Default").assertIsNotSelected()
    }
}
