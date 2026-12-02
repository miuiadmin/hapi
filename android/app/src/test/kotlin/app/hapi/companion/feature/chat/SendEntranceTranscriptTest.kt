package app.hapi.companion.feature.chat

import android.graphics.Bitmap
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.data.store.ChatHistoryPagingState
import app.hapi.protocol.chat.AgentTextBlock
import app.hapi.protocol.chat.UserTextBlock
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * How a message just sent arrives in the thread, on the whole transcript (web
 * `playUserBubbleEntrance`, as measured playing on the web), with the clock
 * turned by hand a frame at a time (16ms).
 *
 * In a conversation long enough to scroll, at its bottom, the web's thread
 * moves up by its new row less the row gap at once, and settles by that gap
 * over the entrance's 320ms while the bubble, whole from the first frame,
 * grows from 96% of its size. In a conversation too short to scroll the
 * thread does not move, and the bubble rises 20px and fades in from 97%.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class SendEntranceTranscriptTest {
    @get:Rule val compose = createComposeRule()

    private val waiting = mutableStateOf<ThreadWaitingRow?>(null)
    private val listState = LazyListState()
    private var view: View? = null
    private val density get() = compose.density.density

    /** A conversation of [turns] questions and answers. */
    private fun thread(turns: Int): ChatUiState {
        val blocks = (1..turns).flatMap { i ->
            listOf(
                UserTextBlock("u$i", null, i * 2L, i * 2L, "Question $i: could you look at the failing build and tell me what changed since yesterday?", null, null, null, null),
                AgentTextBlock("a$i", null, i * 2L + 1, i * 2L + 1, text = "Answer $i. " + "The hub stores sessions and messages, fans out events to clients, and forwards permission decisions back to the CLI. ".repeat(2), meta = null),
            )
        }
        return ChatUiState(
            sessionId = "s", header = ChatHeaderUi("T", active = true, thinking = false), flavor = "claude", basePath = null,
            blocks = blocks, permissionOverrides = emptyMap(), hasMore = false, isLoadingOlder = false, isSyncingTail = false,
            isInitialLoading = false, loadFailed = false, warning = null, tailRevision = 0,
        )
    }

    private val row = QueuedRowUi(
        id = "w-1", localId = "w-1", text = TEXT, attachmentNames = emptyList(), scheduledAt = null,
        // On its way: the hub has not echoed it yet.
        canAct = false, canSteer = false, indeterminate = false, sending = true,
    )
    private val block = UserTextBlock(
        id = "w-1", localId = "w-1", createdAt = 0, invokedAt = null, text = TEXT,
        attachments = null, status = "sending", originalText = null, meta = null,
    )

    /** The conversation, with the clock held, its tail found. */
    private fun mount(state: ChatUiState) {
        compose.mainClock.autoAdvance = false
        compose.setContent { Page(state) }
        repeat(10) { frame() }
    }

    @Composable
    private fun Page(state: ChatUiState) {
        view = LocalView.current
        HapiTheme(dynamicColor = false) {
            Surface(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) {
                    ChatTranscript(
                        state = state, paging = ChatHistoryPagingState(), jumpToken = 0, jumpingLatest = false,
                        onViewport = { _, _ -> }, onLayout = { _, _ -> }, onRetryHistory = {}, onJumpToLatest = {},
                        listState = listState, waitingRow = waiting.value, waitingActions = WaitingRowActions(),
                    )
                }
            }
        }
    }

    /** One frame of the clock: 16ms, and what it sets off. */
    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun node(t: String): SemanticsNode = compose.onNodeWithTag(t, useUnmergedTree = true).fetchSemanticsNode()

    /** In dp, to a hundredth: a pixel is a third of one at 3x, and sums of thirds differ in the last place. */
    private fun boxOf(n: SemanticsNode): DpRect = with(compose.density) {
        fun Float.dp100(): Dp = Dp(kotlin.math.round(this * 100f) / 100f)
        DpRect(
            n.positionInRoot.x.toDp().value.dp100(), n.positionInRoot.y.toDp().value.dp100(),
            (n.positionInRoot.x + n.size.width).toDp().value.dp100(), (n.positionInRoot.y + n.size.height).toDp().value.dp100(),
        )
    }

    private fun box(t: String): DpRect = boxOf(node(t))

    private fun height(t: String): Dp = box(t).let { it.bottom - it.top }

    private fun lastRow(state: ChatUiState) = "chat-row-${state.blocks.last().stableId}"

    private val bubble: SemanticsNode
        get() = compose.onNode(hasTestTag("chat-user-bubble") and hasAnyAncestor(hasTestTag("chat-row-waiting")), useUnmergedTree = true)
            .fetchSemanticsNode()

    /** The bubble's size as drawn over its own size: what a scale on it comes to. */
    private fun scale(): Float = bubble.let { it.boundsInRoot.width / it.size.width }

    /** What the page shows at a point of the composition, in dp. */
    private fun pixelAt(x: Float, y: Float): Color {
        val v = checkNotNull(view)
        val sheet = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(sheet))
        val px = sheet.asImageBitmap().toPixelMap()
        return px[(x * density).roundToInt(), (y * density).roundToInt()]
    }

    /** The centre of the waiting bubble's own box, in dp. */
    private fun bubbleCentre(): Pair<Float, Float> = with(compose.density) {
        val b = bubble
        Pair(b.positionInRoot.x.toDp().value + b.size.width.toDp().value / 2f, b.positionInRoot.y.toDp().value + b.size.height.toDp().value / 2f)
    }

    private fun send() {
        waiting.value = ThreadWaitingRow(row, block, SendPhase.Sending, arrived = true)
        compose.waitForIdle()
    }

    /** Frames until the tail has moved for the row and left the list short of its bottom, as it settles. */
    private fun untilSettling() {
        repeat(10) { if (!listState.canScrollForward) frame() }
        assertTrue(listState.canScrollForward, "the list is short of its bottom while the entrance plays")
    }

    /** The reader drags the thread down the screen — up into its history — and lets it come to rest. */
    private fun upIntoTheHistory() {
        compose.onNodeWithTag("chat-transcript").performTouchInput { swipeDown() }
        repeat(80) { frame() }
    }

    /** The entrance's easing at [ms] into its 320ms. */
    private fun eased(ms: Int): Float = SendEntranceEasing.transform(ms.coerceIn(0, 320) / 320f)

    @Test
    fun `in a long conversation at its bottom, the list jumps for the row less its gap and settles by the gap while the bubble grows from 96 percent`() {
        val state = thread(14)
        mount(state)
        val last = lastRow(state)
        val before = box(last).top
        assertTrue(listState.canScrollBackward, "the conversation is meant to scroll")

        send()
        // The row is drawn under the fold, unseen, and the tail moves for it: the thread's last row
        // ends the row's height less its gap higher, at once — and the list stands the row gap
        // short of its bottom, which is where it settles from.
        untilSettling()
        // The row is 68 tall with the thread's 12px gap above it: the list moves 80 for it.
        val rowHeight = height("chat-row-waiting") + 12.dp
        val end = before - rowHeight
        assertEquals(end + 12.dp, box(last).top, "the jump ends the row gap short of where the thread ends")
        assertTrue(listState.canScrollForward)

        // Frame by frame. The entrance begins a frame or two after the jump: its first frames
        // show where it starts from, and those are what the frames after them are read against.
        val samples = mutableListOf<Pair<Float, Float>>()
        val centre = bubbleCentre()
        repeat(26) {
            samples += listState.firstVisibleItemScrollOffset.toFloat() to scale()
            frame()
        }
        val rest = listState.firstVisibleItemScrollOffset
        assertTrue(!listState.canScrollForward, "the list is at its bottom once the entrance is over")
        assertEquals(end, box(last).top)
        assertEquals(1f, scale(), 0.004f)

        val start = samples.indexOfLast { it.second < 0.962f }
        assertTrue(start in 1..4, "the entrance starts with the bubble at 96% (frame $start)")
        val glidePx = with(compose.density) { rowHeight.toPx() }
        val gapPx = with(compose.density) { 12.dp.toPx() }
        for (index in start until samples.size) {
            val ms = 16 * (index - start)
            // The bubble grows from 96% with the easing…
            assertEquals(0.96f + 0.04f * eased(ms), samples[index].second, 0.004f, "size of the bubble ${ms}ms in")
            // …and the list, moved by more than the row gap still, stands that gap short of its
            // bottom; within the gap it follows the travel.
            assertEquals(minOf(glidePx * (1f - eased(ms)), gapPx), (rest - samples[index].first), 1.6f, "short of the bottom ${ms}ms in")
        }
        // Whole from the first frame of it, not faded in: where the bubble stands the page is not plain.
        assertTrue(pixelAt(centre.first, centre.second) != pixelAt(2f, 2f), "the bubble is drawn")
    }

    @Test
    fun `in a conversation too short to scroll, the list does not move and the bubble rises 20px and fades in from 97 percent`() {
        val state = thread(1)
        mount(state)
        val last = lastRow(state)
        val before = box(last).top
        send()
        frame()
        assertTrue(!listState.canScrollForward, "nothing for the tail to move")

        // Where the top of the bubble stands each frame (its position takes the rise with it),
        // and how big it is drawn, against where it is laid out once it has settled.
        val samples = mutableListOf<Pair<Float, Float>>()
        repeat(26) {
            val b = bubble
            samples += b.positionInRoot.y to (b.boundsInRoot.width / b.size.width)
            assertEquals(before, box(last).top, "the list does not move")
            frame()
        }
        val laidOut = bubble.positionInRoot.y
        val risePx = with(compose.density) { 20.dp.toPx() }
        val bubbleHeight = bubble.size.height.toFloat()
        // The rise starts from 20px down at 97%: its first frames show that, and the rest follow.
        val start = samples.indexOfLast { it.first - laidOut >= risePx - 1.6f }
        assertTrue(start in 0..3, "the rise starts 20px down (frame $start of ${samples.size}: " +
            samples.take(6).joinToString { "%.1f".format(it.first - laidOut) } + ")")
        val centre = bubbleCentre()
        val plain = pixelAt(2f, 2f)
        val colours = mutableListOf<Color>()
        for (index in start until samples.size) {
            val ms = 16 * (index - start)
            val size = 0.97f + 0.03f * eased(ms)
            assertEquals(size, samples[index].second, 0.004f, "size of the bubble ${ms}ms in")
            assertEquals(risePx * (1f - eased(ms)) + bubbleHeight * (1f - size) / 2f, samples[index].first - laidOut, 1.6f, "where the bubble stands ${ms}ms in")
        }
        // Faded in: plain where the bubble will be, then the bubble's own colour — the same as
        // the other prompt's in the thread.
        frame()
        colours += pixelAt(centre.first, centre.second)
        assertTrue(colours.last() != plain, "the bubble is drawn at the end")
        val other = compose.onNode(hasTestTag("chat-user-bubble") and hasAnyAncestor(hasTestTag("chat-row-${state.blocks.first().stableId}")), useUnmergedTree = true)
            .fetchSemanticsNode()
        val otherCentre = with(compose.density) {
            Pair(other.positionInRoot.x.toDp().value + other.size.width.toDp().value / 2f, other.positionInRoot.y.toDp().value + other.size.height.toDp().value / 2f)
        }
        assertEquals(pixelAt(otherCentre.first, otherCentre.second), colours.last(), "a prompt's own colour")
    }

    @Test
    fun `a row that arrives while the reader is up in the history rises there, and the list stays put`() {
        val state = thread(14)
        mount(state)
        upIntoTheHistory()
        val first = listState.firstVisibleItemIndex
        assertTrue(first < 20, "the reader left the bottom (first visible row $first)")
        send()
        val offset = listState.firstVisibleItemScrollOffset
        repeat(26) {
            frame()
            assertEquals(first, listState.firstVisibleItemIndex, "the list stays where the reader is")
            assertEquals(offset, listState.firstVisibleItemScrollOffset)
        }
    }

    @Test
    fun `a reader who takes the list while it settles is left where they put it`() {
        val state = thread(14)
        mount(state)
        send()
        untilSettling()
        repeat(6) { frame() }
        assertTrue(listState.canScrollForward, "still settling")
        upIntoTheHistory()
        repeat(24) { frame() }
        assertTrue(listState.canScrollForward, "the list is not brought back to its bottom for them")
        assertTrue(listState.firstVisibleItemIndex < 28, "and it is where their swipe left it")
    }

    private companion object {
        const val TEXT = "再帮我把测试补上"
    }
}
