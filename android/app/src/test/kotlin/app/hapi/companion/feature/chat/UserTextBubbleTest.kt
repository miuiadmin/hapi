package app.hapi.companion.feature.chat

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.performFirstLinkClick
import app.hapi.companion.feature.chat.blocks.userPromptParts
import app.hapi.companion.ui.markdown.LocalMarkdownLinkHandler
import app.hapi.companion.ui.markdown.MarkdownLinkHandler
import app.hapi.protocol.markdown.HrefDecision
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

    @OptIn(ExperimentalTestApi::class)
    @Test fun `user prompt only links session citations and retains the wire when copied`() {
        val wire = "Keep **bold** [web](https://example.test) [Peer \\[title\\]](/sessions/full%2Fpeer-id) /sessions/other-id"
        val shown = "Keep **bold** [web](https://example.test) Peer [title] /sessions/other-id"
        val opened = mutableListOf<String>()
        val handler = object : MarkdownLinkHandler {
            override fun onFilePath(path: String, line: Int?) = error("user text must not open files")
            override fun onUrl(url: String, decision: HrefDecision) = error("user text must not open other URLs")
            override fun onSessionReference(sessionId: String) { opened += sessionId }
            override fun onSpaRoute(target: String) = error("user text must not open app pages")
        }
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                CompositionLocalProvider(LocalMarkdownLinkHandler provides handler) {
                    TranscriptFixture(thread(prompt(wire)))
                }
            }
        }
        val node = compose.onNodeWithText(shown)
        val text = node.fetchSemanticsNode().config[SemanticsProperties.Text].first { it.text == shown }
        val links = text.getLinkAnnotations(0, text.length)
        assertEquals(listOf("hapi-session:full/peer-id", "hapi-session:other-id"), links.map { (it.item as LinkAnnotation.Clickable).tag })
        node.performFirstLinkClick { (it.item as? LinkAnnotation.Clickable)?.tag == "hapi-session:full/peer-id" }
        compose.runOnIdle { assertEquals(listOf("full/peer-id"), opened) }
        assertCopied(wire)
    }

    @Test fun `ordinary markdown and invalid session destinations remain literal`() {
        val source = "**bold** [file](/sessions/chat.kt) [invalid](/sessions/id?query) [web](https://example.test)"
        val parts = userPromptParts(source)
        assertEquals(source, parts.joinToString("") { it.text })
        assertEquals(emptyList(), parts.mapNotNull { it.sessionId })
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
