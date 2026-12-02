package app.hapi.companion.feature.chat

import androidx.compose.runtime.getValue
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The rules of how a sent message arrives in the thread (web
 * `playUserBubbleEntrance`, as measured playing on the web); the frame-by-frame
 * play itself is `SendEntranceTranscriptTest`.
 */
class SendEntranceTest {

    @Test
    fun `there is room to settle when a row and two gaps of thread are above what is shown`() {
        // The web: scrollHeight - clientHeight > glide + ROW_GAP_PX, with glide the row and its gap.
        val row = 68f
        val gap = 12f
        val glide = row + gap
        assertFalse(roomToGlide(distanceAbove = glide + gap, glide = glide, gap = gap), "exactly as much is not more")
        assertTrue(roomToGlide(distanceAbove = glide + gap + 0.5f, glide = glide, gap = gap))
        assertFalse(roomToGlide(distanceAbove = 80f, glide = glide, gap = gap))
        // A tall row needs more above it.
        assertFalse(roomToGlide(distanceAbove = 150f, glide = 300f, gap = gap))
    }

    @Test
    fun `of the list's glide only the last row gap is seen`() {
        // While the list is moved by more than the gap the list stays that gap short of its bottom;
        // within it, the list follows the travel.
        assertEquals(12f, listShortfall(travel = 80f, glide = 80f, gap = 12f))
        assertEquals(12f, listShortfall(travel = 12.81f, glide = 80f, gap = 12f))
        assertEquals(9.47f, listShortfall(travel = 9.47f, glide = 80f, gap = 12f))
        assertEquals(0.71f, listShortfall(travel = 0.71f, glide = 80f, gap = 12f))
        assertEquals(0f, listShortfall(travel = 0f, glide = 80f, gap = 12f))
        // A row shorter than the gap never leaves the list short by more than the travel.
        assertEquals(6f, listShortfall(travel = 6f, glide = 16f, gap = 12f))
        assertEquals(0f, listShortfall(travel = 6f, glide = 0f, gap = 12f), "nothing to travel")
    }

    @Test
    fun `the easing is the one the web's entrance was measured with`() {
        // How far the bubble had grown, read frame by frame while the web played the
        // entrance on a long conversation (webref/glide-shoot.cjs, `glide-long.play.json`).
        val measured = listOf(
            16.7f to 0.2110f, 33.3f to 0.4113f, 50f to 0.5777f, 66.7f to 0.6984f, 83.3f to 0.7814f,
            100f to 0.8398f, 116.7f to 0.8816f, 133.4f to 0.9123f, 150f to 0.9351f, 166.7f to 0.9524f,
            200f to 0.9758f, 250f to 0.9935f, 300f to 0.9997f,
        )
        for ((ms, progress) in measured) {
            assertEquals(progress, SendEntranceEasing.transform(ms / 320f), 0.0025f, "$ms ms in")
        }
    }

    @Test
    fun `a row that did not just arrive is simply there`() {
        assertEquals(SendEntranceMode.Shown, SendEntrance(arrived = false, following = true).mode.value)
        assertEquals(SendEntranceMode.Shown, SendEntrance(arrived = false, following = false).mode.value)
    }

    @Test
    fun `a row that arrives while the reader is elsewhere rises where it is`() {
        assertEquals(SendEntranceMode.Rising, SendEntrance(arrived = true, following = false).mode.value)
    }

    @Test
    fun `a row that arrives at the bottom waits for the tail, and settles once`() {
        val entrance = SendEntrance(arrived = true, following = true)
        assertEquals(SendEntranceMode.Hidden, entrance.mode.value)
        entrance.settle(room = true, glidePx = 80f)
        assertEquals(SendEntranceMode.Sliding, entrance.mode.value)
        assertEquals(80f, entrance.glidePx)
        // Said once: the tail looking again does not change its mind.
        entrance.settle(room = false, glidePx = 20f)
        assertEquals(SendEntranceMode.Sliding, entrance.mode.value)
        assertEquals(80f, entrance.glidePx)

        val rising = SendEntrance(arrived = true, following = true)
        rising.settle(room = false)
        assertEquals(SendEntranceMode.Rising, rising.mode.value)
        assertEquals(0f, rising.glidePx)
    }
}
