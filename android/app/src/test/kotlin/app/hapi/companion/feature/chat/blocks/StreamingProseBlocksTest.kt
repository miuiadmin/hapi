package app.hapi.companion.feature.chat.blocks

import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.protocol.chat.AgentTextBlock
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * P7b: a message the agent is still writing is drawn as the blocks it has
 * finished plus the one live tail, so a growing message never re-parses (or
 * re-lays-out) its own history on every token.
 *
 * What the reader sees must not change: the same words, the same gap between two
 * blocks (the split takes the blank line with it — [streamingSeamGap] puts the
 * measured gap back), and one selectable surface over the whole message so a
 * selection still runs across a block boundary.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rUS-w412dp-h915dp-xxhdpi")
class StreamingProseBlocksTest {
    @get:Rule val compose = createComposeRule()

    private val twoBlocksAndATail = "First paragraph\n\nSecond paragraph\n\nStreaming tail"

    private fun mount(text: String, streaming: Boolean) {
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false, oled = false) {
                Surface {
                    CompositionLocalProvider(
                        LocalStreamingBlocks provides if (streaming) setOf("a1") else emptySet(),
                    ) {
                        AgentTextBlockView(AgentTextBlock(id = "a1", localId = null, createdAt = 0, invokedAt = null, text = text, meta = null))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun tagCount(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size

    // ------------------------------------------------------------ the split --

    @Test
    fun `finished blocks and the live tail are drawn on their own`() {
        mount(twoBlocksAndATail, streaming = true)
        compose.onNodeWithText("First paragraph").assertExists()
        compose.onNodeWithText("Second paragraph").assertExists()
        compose.onNodeWithText("Streaming tail").assertExists()
        assertEquals(1, tagCount("agent-text-block-0"))
        assertEquals(1, tagCount("agent-text-block-1"))
        assertEquals(1, tagCount("agent-text-tail"))
        // Two seams, one between each pair of pieces.
        assertEquals(1, tagCount("agent-text-seam-1"))
        assertEquals(1, tagCount("agent-text-seam-2"))
        // And it is still ONE selectable surface, so a drag across the boundary
        // is one selection and not two.
        assertEquals(1, tagCount("agent-text-selectable"))
    }

    @Test
    fun `a settled message is one piece, as it always was`() {
        mount(twoBlocksAndATail, streaming = false)
        compose.onNodeWithText("First paragraph").assertExists()
        compose.onNodeWithText("Streaming tail").assertExists()
        assertEquals(1, tagCount("agent-text-tail"))
        assertEquals(0, tagCount("agent-text-block-0"))
        assertEquals(0, tagCount("agent-text-seam-1"))
    }

    @Test
    fun `a live fence is never cut in half`() {
        // The tail holds an unclosed fence, so it is one piece — the block above
        // it is finished and the fence below it is not.
        mount("Intro\n\n```ts\nconst a = 1\n\nconst b = 2", streaming = true)
        assertEquals(1, tagCount("agent-text-block-0"))
        assertEquals(1, tagCount("agent-text-tail"))
        assertEquals(1, tagCount("agent-text-seam-1"))
    }

    @Test
    fun `a message with no finished block stays one piece`() {
        mount("Only the paragraph being written", streaming = true)
        assertEquals(1, tagCount("agent-text-tail"))
        assertEquals(0, tagCount("agent-text-block-0"))
    }

    @Test
    fun `a reference definition keeps the message whole`() {
        // `[ref]` resolves document-wide: splitting would parse the definition
        // and its use separately, and the link would stop resolving.
        mount("Uses [ref] here\n\n[ref]: https://example.org/a", streaming = true)
        assertEquals(0, tagCount("agent-text-block-0"))
        assertEquals(1, tagCount("agent-text-tail"))
    }

    // ------------------------------------------------------------- the seam --

    @Test
    fun `the seam gap is the gap the split took out`() {
        // Paragraph to paragraph: the unsplit render gives `max(12dp, 12dp)` (the
        // reading gap this client uses), the split gives nothing (each side drops
        // its own outer margin).
        assertDp(12.dp, streamingSeamGap("First paragraph", "Second paragraph"))
        // Paragraph to list: the break before a block of its own is 16dp, and the
        // split side already carries the paragraph's 12dp bottom margin.
        assertDp(4.dp, streamingSeamGap("First paragraph", "- one\n- two"))
        // A fence has no margins of its own; the paragraph after it keeps its 10dp.
        assertDp(12.dp, streamingSeamGap("```\ncode\n```", "After"))
        // A list followed by a paragraph: the list's bottom margin survives the
        // split as the block's own trailing padding.
        assertDp(0.dp, streamingSeamGap("- one\n- two", "After"))
        // Nothing to measure on an empty side.
        assertDp(0.dp, streamingSeamGap("", "After"))
    }

    private fun assertDp(expected: androidx.compose.ui.unit.Dp, actual: androidx.compose.ui.unit.Dp) {
        assertTrue(abs(expected.value - actual.value) < 0.05f, "expected $expected but was $actual")
    }
}
