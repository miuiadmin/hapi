package app.hapi.companion.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import app.hapi.companion.ui.theme.HapiTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The web's toasts (read off it with `webref/toast-shoot.cjs`, and
 * `lib/toast-context.tsx`, `components/ToastContainer.tsx`): where one stands,
 * how they stack, how long they stay and what takes them down.
 *
 * The web's numbers, on a phone 412 wide: a toast at 14 from the left, 16
 * from the top, 384 wide and 50 tall with nothing under its title (66 with a
 * line there), its title at 27 and 29, a second one at 74.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class HapiToastTest {
    @get:Rule val compose = createComposeRule()

    /** The web's clock for the toasts, turned by hand: what it has been asked to run, and when. */
    private class FakeTimer : HapiToastTimer {
        private var now = 0L
        private val pending = ArrayList<Pair<Long, () -> Unit>>()

        override fun after(delayMs: Long, action: () -> Unit): () -> Unit {
            val entry = now + delayMs to action
            pending.add(entry)
            return { pending.remove(entry) }
        }

        fun advanceBy(ms: Long) {
            val until = now + ms
            while (true) {
                val next = pending.filter { it.first <= until }.minByOrNull { it.first } ?: break
                pending -= next
                now = next.first
                next.second()
            }
            now = until
        }
    }

    private fun mount(timer: HapiToastTimer? = null): HapiToastHostState {
        val state = HapiToastHostState(timer ?: HapiToastTimer.Main)
        compose.setContent {
            HapiTheme(dynamicColor = false) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize()) {
                        HapiToastHost(state, Modifier.align(Alignment.TopCenter))
                    }
                }
            }
        }
        compose.waitForIdle()
        return state
    }

    /** In dp, to a hundredth: a pixel is a third of one at 3x. */
    private fun boxOf(node: SemanticsNode): DpRect = with(compose.density) {
        fun Float.dp100() = Dp(kotlin.math.round(this * 100f) / 100f)
        DpRect(
            node.positionInRoot.x.toDp().value.dp100(), node.positionInRoot.y.toDp().value.dp100(),
            (node.positionInRoot.x + node.size.width).toDp().value.dp100(), (node.positionInRoot.y + node.size.height).toDp().value.dp100(),
        )
    }

    private fun box(tag: String) = boxOf(compose.onAllNodesWithTag(tag, useUnmergedTree = true)[0].fetchSemanticsNode())

    private fun up(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun `with nothing up the strip draws nothing`() {
        val state = mount()
        compose.onAllNodesWithTag("toast", useUnmergedTree = true).assertCountEquals(0)

        state.show(HapiToastWords(title = "Cancelled"))
        compose.waitForIdle()
        compose.onAllNodesWithTag("toast", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun `one with nothing under its title stands where the web's does`() {
        val state = mount()
        state.show(HapiToastWords(title = "Cancelled"))
        compose.waitForIdle()

        // As wide as the screen less its 12px margins allow, at most 384: centred, so 14 in on a 412 screen.
        val card = box("toast")
        assertEquals(14.dp, card.left)
        assertEquals(16.dp, card.top)
        assertEquals(384.dp, card.right - card.left)
        assertEquals(50.dp, card.bottom - card.top)
        // The 1px border is inside: the title starts 13 in, and as far down.
        val title = box("toast-title")
        assertEquals(27.dp, title.left)
        assertEquals(29.dp, title.top)
        assertEquals(20.dp, title.bottom - title.top)
        // Nothing under it: the web keeps an empty block there, so the toast is 24 within its padding.
        assertEquals(0, up("toast-body"))
        // The "x", in the line of the title, 13 short of the card's end.
        val close = box("toast-close")
        assertEquals(29.dp, close.top)
        assertEquals(385.dp, close.right)
        assertEquals(0, up("toast-action"))
    }

    @Test
    fun `one that says why is taller, with that under its title`() {
        val state = mount()
        state.show(HapiToastWords(title = "Could not cancel — the message is still there", body = "Failed to fetch"))
        compose.waitForIdle()

        assertEquals(66.dp, box("toast").bottom - box("toast").top)
        val body = box("toast-body")
        assertEquals(27.dp, body.left)
        // 4 under the title, as the web's `mt-1`.
        assertEquals(53.dp, body.top)
        assertEquals(16.dp, body.bottom - body.top)
    }

    @Test
    fun `two stand one under another, 8 apart, the first shown on top`() {
        val state = mount()
        state.show(HapiToastWords(title = "Cancelled"))
        state.show(HapiToastWords(title = "Could not cancel — the message is still there", body = "Failed to fetch"))
        compose.waitForIdle()

        val cards = compose.onAllNodesWithTag("toast", useUnmergedTree = true).fetchSemanticsNodes().map { boxOf(it) }
        assertEquals(2, cards.size)
        assertEquals(16.dp, cards[0].top)
        assertEquals(74.dp, cards[1].top, "16 + the first's 50 + 8")
        assertEquals(140.dp, cards[1].bottom, "74 + 66")
        assertEquals("Cancelled", title())
    }

    @Test
    fun `a toast stays six seconds, then goes`() {
        val clock = FakeTimer()
        val state = mount(clock)
        state.show(HapiToastWords(title = "Cancelled"))
        compose.waitForIdle()
        assertEquals(1, up("toast"))

        clock.advanceBy(5_999)
        compose.waitForIdle()
        assertEquals(1, up("toast"), "a moment sooner it is still up")

        clock.advanceBy(2)
        compose.waitForIdle()
        assertEquals(0, up("toast"))
    }

    @Test
    fun `shown again under the same name it takes the other's place, and its time starts over`() {
        val clock = FakeTimer()
        val state = mount(clock)
        state.show(HapiToastWords(title = "Cancelling…", key = "this send"))
        compose.waitForIdle()
        clock.advanceBy(4_000)

        state.show(HapiToastWords(title = "Cancelled", key = "this send"))
        compose.waitForIdle()
        assertEquals(1, up("toast"), "one toast, not a line of them")
        assertEquals(16.dp, box("toast").top)
        assertEquals("Cancelled", title())

        // Six seconds from the second showing — at 4 seconds, so gone at 10 — not from the first.
        clock.advanceBy(5_999)
        compose.waitForIdle()
        assertEquals(1, up("toast"), "a moment sooner it is still up: the first showing's time would have been up at 6")
        clock.advanceBy(1)
        compose.waitForIdle()
        assertEquals(0, up("toast"))
    }

    /** What the first toast up says. */
    private fun title() = compose.onAllNodesWithTag("toast-title", useUnmergedTree = true)[0]
        .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text

    @Test
    fun `one shown until it is closed stays past any time, and goes when its name is dismissed`() {
        val clock = FakeTimer()
        val state = mount(clock)
        state.show(HapiToastWords(title = "Stopping", key = "the stop", durationMs = null))
        state.show(HapiToastWords(title = "Cancelled"))
        compose.waitForIdle()
        assertEquals(2, up("toast"))

        clock.advanceBy(60_000)
        compose.waitForIdle()
        assertEquals(1, up("toast"), "the other one went with its time")
        assertEquals("Stopping", title())

        state.dismiss("a name nothing was shown under")
        compose.waitForIdle()
        assertEquals(1, up("toast"))
        state.dismiss("the stop")
        compose.waitForIdle()
        assertEquals(0, up("toast"))
    }

    @Test
    fun `a timer that went off as its toast was shown again takes nothing down`() {
        // A clock that runs what it was asked only when told, after the toast was shown again meanwhile.
        val fired = mutableListOf<() -> Unit>()
        val state = HapiToastHostState(
            HapiToastTimer { _, action ->
                fired.add(action)
                // Not written as a bare block after the call: that would be read as the call's own last argument.
                val cancel: () -> Unit = { fired.remove(action) }
                cancel
            },
        )
        state.show(HapiToastWords(title = "Stopping", key = "the stop"))
        val firstTimer = fired.single()
        state.show(HapiToastWords(title = "Stopped", key = "the stop", durationMs = null))
        assertEquals(1, state.toasts.size)

        firstTimer()
        assertEquals("Stopped", state.toasts.single().words.title, "the old timer's going off takes nothing down")
    }

    @Test
    fun `a touch on it, its x or its word takes it down - and a touch elsewhere on the page does not`() {
        val state = mount()
        var acted = 0
        var touched = 0
        state.show(HapiToastWords(title = "Sent", action = HapiToastAction("Open") { acted += 1 }, onClick = { touched += 1 }))
        compose.waitForIdle()
        assertEquals(1, up("toast"))

        // The word: the toast goes, then the word does what it says.
        compose.onNodeWithTag("toast-action", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertEquals(0, up("toast"))
        assertEquals(1, acted)

        // A touch on the card: it goes, and that touch is heard of.
        state.show(HapiToastWords(title = "Sent", onClick = { touched += 1 }))
        compose.waitForIdle()
        compose.onNodeWithTag("toast-title", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertEquals(0, up("toast"))
        assertEquals(1, touched)

        // The "x".
        state.show(HapiToastWords(title = "Sent"))
        compose.waitForIdle()
        compose.onNodeWithTag("toast-close", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertEquals(0, up("toast"))
    }

    @Test
    fun `a word may be told to leave the toast up - the notice of a stop says the next thing in its place`() {
        val state = mount()
        var forced = 0
        state.show(HapiToastWords(title = "Stopping", key = "the stop", durationMs = null, actionDismisses = false, action = HapiToastAction("Force stop") { forced += 1 }))
        compose.waitForIdle()
        compose.onNodeWithTag("toast-action", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertEquals(1, forced)
        assertEquals(1, up("toast"))
    }

    @Test
    fun `dismissAll takes the strip down`() {
        val state = mount()
        state.show(HapiToastWords(title = "One", key = "a"))
        state.show(HapiToastWords(title = "Two"))
        compose.waitForIdle()
        assertEquals(2, up("toast"))

        state.dismissAll()
        compose.waitForIdle()
        assertEquals(0, up("toast"))
        assertTrue(state.toasts.isEmpty())
    }
}
