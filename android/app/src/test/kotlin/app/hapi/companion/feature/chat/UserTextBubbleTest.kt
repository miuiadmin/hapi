package app.hapi.companion.feature.chat

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.data.store.ChatHistoryPagingState
import app.hapi.protocol.chat.BranchImport
import app.hapi.protocol.chat.UserTextBlock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en")
class UserTextBubbleTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `copy follows the transcript translation toggle in either direction`() {
        val original = "日本語の指示"
        val sent = "The English instruction"
        mount(prompt(sent, meta = JsonObject(mapOf("translatedFrom" to JsonPrimitive(original)))))

        compose.onNodeWithText(original).assertExists()
        compose.onNodeWithText(sent).assertDoesNotExist()
        assertCopied(original)
        compose.onNodeWithTag("chat-user-translation-toggle").performClick()
        compose.onNodeWithText(sent).assertExists()
        compose.onNodeWithText(original).assertDoesNotExist()
        assertCopied(sent)
        compose.onNodeWithTag("chat-user-translation-toggle").performClick()
        assertCopied(original)
    }

    @Test fun `the branch reference starts folded and copying the prompt leaves it out`() {
        val reference = "Reference from the original conversation"
        val instruction = "Carry on from here"
        mount(prompt(reference + BranchImport.MARKER + instruction, localId = "branch-request"), branch = true)

        compose.onNodeWithText(instruction).assertExists()
        compose.onNodeWithText("Imported conversation reference").assertExists()
        compose.onNodeWithText(reference).assertDoesNotExist()
        assertCopied(instruction)
        compose.onNodeWithTag("chat-branch-reference-toggle").performClick()
        compose.onNodeWithTag("chat-branch-reference").assertExists()
        assertCopied(instruction)
        compose.onNodeWithTag("chat-branch-reference-toggle").performClick()
        compose.onNodeWithTag("chat-branch-reference").assertDoesNotExist()
    }

    @Test fun `a translation failure marks a task prompt without making it a failed send`() {
        mount(prompt("Untranslated prompt", localId = "hapi-task:one:1", meta = JsonObject(mapOf("translationFailed" to JsonPrimitive(true)))))

        compose.onNodeWithTag("chat-user-from-task").assertExists()
        compose.onNodeWithText("Not translated").assertExists()
        compose.onNodeWithContentDescription("Translation failed, so your original text was sent to the agent.").assertExists()
        compose.onNodeWithTag("user-send-line").assertDoesNotExist()
        assertCopied("Untranslated prompt")
    }

    @Test fun `only an ordinary prompt waiting on the wire shows translating`() {
        val sending = prompt("Please translate this", status = "sending")
        val waiting = mutableStateOf(inFlight(sending))
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                TranscriptFixture(thread(null, translate = true), waiting.value)
            }
        }

        compose.onNodeWithText("Translating…").assertExists()
        compose.runOnIdle { waiting.value = inFlight(prompt("/help", status = "sending")) }
        compose.onNodeWithText("Translating…").assertDoesNotExist()
    }

    private fun assertCopied(expected: String) {
        compose.onNodeWithTag("chat-message-copy").performClick()
        compose.runOnIdle {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            assertEquals(expected, clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
        }
    }

    private fun mount(block: UserTextBlock, branch: Boolean = false) {
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) { TranscriptFixture(thread(block, branch = branch)) }
        }
    }

    @Composable
    private fun TranscriptFixture(state: ChatUiState, waiting: ThreadWaitingRow? = null) {
        ChatTranscript(
            state = state,
            paging = ChatHistoryPagingState(),
            jumpToken = 0,
            jumpingLatest = false,
            onViewport = { _, _ -> },
            onLayout = { _, _ -> },
            onRetryHistory = {},
            onJumpToLatest = {},
            waitingRow = waiting,
        )
    }

    private fun thread(block: UserTextBlock?, translate: Boolean = false, branch: Boolean = false) = ChatUiState(
        sessionId = "words",
        header = ChatHeaderUi("Conversation", active = true, thinking = false, translateInput = translate, hasConversationBranch = branch),
        flavor = null, basePath = null, blocks = listOfNotNull(block), permissionOverrides = emptyMap(),
        hasMore = false, isLoadingOlder = false, isSyncingTail = false, isInitialLoading = false,
        loadFailed = false, warning = null, tailRevision = 0,
    )

    private fun prompt(
        text: String,
        localId: String = "local",
        status: String = "sent",
        meta: JsonObject? = null,
    ) = UserTextBlock("prompt", localId, 1, null, text, null, status, null, meta)

    private fun inFlight(block: UserTextBlock) = ThreadWaitingRow(
        row = QueuedRowUi(
            id = block.id, localId = block.localId, text = block.text, attachmentNames = emptyList(), scheduledAt = null,
            canAct = false, canSteer = false, sending = true,
        ),
        block = block,
        phase = SendPhase.Sending,
        arrived = false,
    )
}
