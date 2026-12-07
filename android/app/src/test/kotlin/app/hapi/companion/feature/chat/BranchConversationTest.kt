package app.hapi.companion.feature.chat

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.protocol.wire.BranchConversationRequest
import app.hapi.protocol.wire.branchRequestModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class BranchConversationTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `branchRequestModel clears empty auto and default`() {
        assertNull(branchRequestModel(""))
        assertNull(branchRequestModel("  "))
        assertNull(branchRequestModel("auto"))
        assertNull(branchRequestModel("default"))
        assertEquals("claude-sonnet-4-6", branchRequestModel("claude-sonnet-4-6"))
    }

    @Test
    fun `dialog submits chosen harness model boundary workspace and instruction`() {
        var submitted: BranchConversationRequest? = null
        composeRule.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                BranchConversationDialog(
                    sourceAgent = "claude",
                    messageLocalId = "local-1",
                    loadModels = { agent ->
                        Result.success(
                            if (agent == "codex") listOf(BranchModelOption("gpt-5", "GPT-5"))
                            else listOf(BranchModelOption("claude-sonnet-4-6", "Sonnet 4.6")),
                        )
                    },
                    onSubmit = { req -> submitted = req },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("branch-conversation-dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Create branch").assertIsNotEnabled()

        composeRule.onNodeWithText("After this message").performClick()
        composeRule.onNodeWithText("Codex").performClick()
        composeRule.onNodeWithText("New git worktree").performClick()
        composeRule.onNodeWithTag("branch-instruction-input").performTextInput("Explore option B")
        composeRule.onNodeWithText("Create branch").performClick()

        composeRule.waitForIdle()
        assertEquals("codex", submitted?.agent)
        assertEquals("after", submitted?.boundary)
        assertEquals("worktree", submitted?.workspace)
        assertEquals("local-1", submitted?.messageLocalId)
        assertEquals("Explore option B", submitted?.instruction)
    }
}
