package app.hapi.companion.feature.chat

import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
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
 * The model rows of the session's settings sheet as the web's model menu lists
 * them (`HappyComposer`, over `modelOptions.ts`): each gateway's rows under its
 * name, a model the machine cannot use greyed out with the reason beside it
 * and not pickable, the session's row the selected one; a gateway no model of
 * which can be used folded to its name, saying why; a long list filtered over
 * model and gateway names with every gateway but the session's folded to its
 * name. Names are made up.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rUS-w412dp-h915dp-xxhdpi")
class SessionConfigSheetTest {
    @get:Rule val compose = createComposeRule()

    private val default = CatalogOption(value = null, label = "Default")
    private val home = CatalogOption(
        value = """["hapi-11111111","made-up-model"]""", label = "Made-up", group = "gw-home", isCurrent = true,
    )
    private val away = CatalogOption(
        value = """["hapi-22222222","made-up-model"]""", label = "Made-up", group = "gw-away",
        enabled = false, unavailableReason = "machine-offline",
    )

    private fun config(modelOptions: List<CatalogOption>?) = SessionConfigUi(
        flavor = "dsh",
        active = true,
        controlledByUser = false,
        permissionMode = "yolo",
        permissionModes = emptyList(),
        // The stored value names no row: the list's own mark says where the session is.
        model = "auto",
        modelOptions = modelOptions,
        modelOptionsLoading = false,
        effort = null,
        effortOptions = null,
    )

    private fun show(options: List<CatalogOption>, picked: MutableList<String?> = mutableListOf()) {
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false, oled = false) {
                Surface {
                    SessionConfigSheetContent(
                        config = config(options),
                        onSetPermissionMode = {},
                        onSetModel = { picked += it },
                        onSetEffort = {},
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    /** A long list: Default, two rows of the session's gateway and eleven of another — more than a dozen rows, two gateways. */
    private fun longList(): List<CatalogOption> = listOf(
        default,
        CatalogOption("src-home:m1", "Home model 1", group = "gw-home"),
        CatalogOption("src-home:m2", "Home model 2", group = "gw-home", isCurrent = true),
    ) + (1..11).map { CatalogOption("src-away:a$it", "Away model $it", group = "gw-away") }

    /** A gateway's heading that can be folded, by its name. */
    private fun gateway(name: String) =
        compose.onNode(hasTestTag(MODEL_PICKER_GATEWAY_TAG) and hasText(name))

    @Test
    fun `each gateway heads its rows and a model the machine cannot use says why`() {
        show(listOf(default, home, away))
        // A short list: the reachable gateway's name is a plain title over its rows.
        compose.onNodeWithText("gw-home").assertIsDisplayed()
        compose.onNodeWithText("Made-up").assertIsDisplayed()
        compose.onAllNodesWithText("Made-up").assertCountEquals(1)
    }

    @Test
    fun `a gateway no model of which can be used is folded to its name, saying why and how many, and opens on its heading`() {
        show(listOf(default, home, away))
        // Every row of gw-away is greyed: it starts folded to its name, with what its rows say and how many are under it.
        val heading = gateway("gw-away")
        heading.assertIsDisplayed()
        compose.onNodeWithText("That machine is offline · 1").assertIsDisplayed()
        compose.onAllNodesWithText("Made-up").assertCountEquals(1)

        heading.performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Made-up").assertCountEquals(2)
        compose.onNodeWithText("That machine is offline").assertIsDisplayed()

        // Once more, it folds again.
        heading.performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Made-up").assertCountEquals(1)
    }

    @Test
    fun `a gateway whose greyed rows disagree says only that it cannot be connected to`() {
        show(
            listOf(
                default, home,
                CatalogOption("src-away:a1", "Away one", group = "gw-away", enabled = false, unavailableReason = "machine-offline"),
                CatalogOption("src-away:a2", "Away two", group = "gw-away", enabled = false, unavailableReason = "http-401"),
            ),
        )
        gateway("gw-away").assertIsDisplayed()
        compose.onNodeWithText("Cannot connect · 2").assertIsDisplayed()
        compose.onAllNodesWithTag(MODEL_PICKER_ROW_TAG).assertCountEquals(2) // Default and the session's row
    }

    @Test
    fun `a model the machine cannot use cannot be picked`() {
        val picked = mutableListOf<String?>()
        show(listOf(default, home, away), picked)
        gateway("gw-away").performClick()
        compose.waitForIdle()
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
        show(listOf(default, home, away))
        gateway("gw-away").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Made-up")[0].assertIsSelected()
        compose.onAllNodesWithText("Made-up")[1].assertIsNotSelected()
        compose.onNodeWithText("Default").assertIsNotSelected()
    }

    // ------------------------------------------------------ long lists --

    @Test
    fun `a short list has no filter`() {
        show(listOf(default, home, away))
        compose.onNodeWithTag(MODEL_PICKER_FILTER_TAG).assertDoesNotExist()
    }

    @Test
    fun `more than a dozen models get a filter, and every gateway but the session's starts folded to its name`() {
        show(longList())
        compose.onNodeWithTag(MODEL_PICKER_FILTER_TAG).assertIsDisplayed()
        compose.onNodeWithText("Filter models or gateways…").assertIsDisplayed()

        // The session's gateway: open, its heading saying how many models are under it.
        gateway("gw-home").assertIsDisplayed()
        compose.onNodeWithText("2 models").assertIsDisplayed()
        compose.onNodeWithText("Home model 1").assertIsDisplayed()
        compose.onNodeWithText("Home model 2").assertIsSelected()
        // The other: folded to its name with its count, none of its rows in sight.
        compose.onNodeWithText("11 models").assertIsDisplayed()
        compose.onAllNodesWithText("Away model 1").assertCountEquals(0)

        // A heading opens its gateway's rows, and folds them again.
        gateway("gw-away").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Away model 1").assertIsDisplayed()
        compose.onNodeWithText("Away model 11").assertIsDisplayed()
        gateway("gw-away").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Away model 1").assertCountEquals(0)

        // And the session's own can be folded by hand.
        gateway("gw-home").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Home model 1").assertCountEquals(0)
    }

    @Test
    fun `the filter narrows the rows to the model or the gateway typed, opens what was folded, and drops Default`() {
        show(longList())
        compose.onNodeWithTag(MODEL_PICKER_FILTER_TAG).performTextInput("away model 1")
        compose.waitForIdle()
        // Nothing is folded while a filter is typed: the rows that match are in sight — by model, case and spaces aside.
        compose.onNodeWithText("Away model 1").assertIsDisplayed()
        compose.onNodeWithText("Away model 11").assertIsDisplayed()
        compose.onNodeWithText("Away model 2").assertDoesNotExist()
        compose.onAllNodesWithText("Home model 1").assertCountEquals(0)
        compose.onAllNodesWithText("Default").assertCountEquals(0)

        // By gateway.
        compose.onNodeWithTag(MODEL_PICKER_FILTER_TAG).performTextReplacement(" GW-home ")
        compose.waitForIdle()
        compose.onNodeWithText("Home model 1").assertIsDisplayed()
        compose.onNodeWithText("Home model 2").assertIsDisplayed()
        compose.onAllNodesWithText("Away model 1").assertCountEquals(0)

        // Cleared: the list is as it was, folded as by default.
        compose.onNodeWithTag(MODEL_PICKER_FILTER_TAG).performTextReplacement("")
        compose.waitForIdle()
        compose.onNodeWithText("Default").assertIsDisplayed()
        compose.onAllNodesWithText("Away model 1").assertCountEquals(0)
    }

    @Test
    fun `the filter says so when no model or gateway matches`() {
        show(longList())
        compose.onNodeWithTag(MODEL_PICKER_FILTER_TAG).performTextInput("nothing like this")
        compose.waitForIdle()
        compose.onNodeWithText("No model or gateway matches").assertIsDisplayed()
        compose.onAllNodesWithTag(MODEL_PICKER_ROW_TAG).assertCountEquals(0)
    }

    @Test
    fun `the filter keeps a greyed row that matches, and a gateway that cannot be reached stays folded until its name is tapped`() {
        show(
            listOf(
                default,
                CatalogOption("src-home:m1", "Home model 1", group = "gw-home", isCurrent = true),
                CatalogOption("src-away:q1", "Company Qwen 1", group = "gw-company", enabled = false, unavailableReason = "machine-offline"),
                CatalogOption("src-away:q2", "Company Qwen 2", group = "gw-company", enabled = false, unavailableReason = "machine-offline"),
            ) + (1..9).map { CatalogOption("src-home:h$it", "Home model ${it + 1}", group = "gw-home") },
        )
        compose.onNodeWithTag(MODEL_PICKER_FILTER_TAG).performTextInput("qwen")
        compose.waitForIdle()
        // The gateway is still folded to its name — which says why — and opens on it.
        compose.onNodeWithText("That machine is offline · 2").assertIsDisplayed()
        compose.onAllNodesWithText("Company Qwen 1").assertCountEquals(0)
        gateway("gw-company").performClick()
        compose.waitForIdle()
        val row = compose.onNodeWithText("Company Qwen 1")
        row.assertIsDisplayed()
        row.assertIsNotEnabled()
        // Each greyed row says why beside its label.
        compose.onAllNodesWithText("That machine is offline").assertCountEquals(2)
    }

    @Test
    fun `more than two gateways get a filter and headings with counts, but none folded by default`() {
        show(
            listOf(
                default,
                CatalogOption("a1", "A one", group = "gw-a", isCurrent = true),
                CatalogOption("b1", "B one", group = "gw-b"),
                CatalogOption("b2", "B two", group = "gw-b"),
                CatalogOption("c1", "C one", group = "gw-c"),
            ),
        )
        compose.onNodeWithTag(MODEL_PICKER_FILTER_TAG).assertIsDisplayed()
        // Each heading says how many models are under it.
        compose.onAllNodesWithText("1 model").assertCountEquals(2)
        compose.onNodeWithText("2 models").assertIsDisplayed()
        compose.onNodeWithText("B two").assertIsDisplayed()
        compose.onNodeWithText("C one").assertIsDisplayed()
        gateway("gw-b").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("B two").assertCountEquals(0)
        compose.onNodeWithText("A one").assertIsDisplayed()
    }
}
