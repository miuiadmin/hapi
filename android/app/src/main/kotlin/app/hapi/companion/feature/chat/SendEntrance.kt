package app.hapi.companion.feature.chat

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** How long a sent message takes to settle into the thread (web `SEND_ENTRANCE_MS`). */
internal const val SEND_ENTRANCE_MS = 320

/** The thread's gap between two messages (web `ROW_GAP_PX`, `happy-thread-messages gap-3`). */
internal const val ROW_GAP_DP = 12

/** Web `SEND_ENTRANCE_EASING`. */
internal val SendEntranceEasing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

/**
 * - [Hidden]: the row is drawn, and nothing of it is shown until it is known
 *   how it arrives (it is below the fold until the tail moves for it).
 * - [Rising]: the bubble rises 20px and fades in, from 97% of its size.
 * - [Sliding]: the bubble is there at once, at 96% of its size, and the list
 *   settles its last 12px.
 * - [Shown]: simply there — a row that was already waiting when the
 *   conversation opened, or one that has arrived.
 */
internal enum class SendEntranceMode { Hidden, Rising, Sliding, Shown }

/**
 * Web `roomToGlide`: the conversation is long enough that there is a row and
 * two gaps of it above what is shown, so the list can be moved down by the new
 * row's height and its gap without a gap showing above.
 *
 * [distanceAbove] is how much of the thread is above the viewport's top edge
 * while the list is at its bottom (the web's `scrollHeight - clientHeight`);
 * [glide] is how far the list moves for the new row — its height and its gap.
 */
internal fun roomToGlide(distanceAbove: Float, glide: Float, gap: Float): Boolean = distanceAbove > glide + gap

/**
 * How far the list is short of its bottom while the entrance plays. The web
 * moves its whole list down by [glide] and glides it up, but its scroll
 * container is pinned to the bottom and follows the list down as long as the
 * list is moved by more than the row gap: what is seen of the glide is its
 * last [gap] pixels (measured on the web: the row before the new one stands
 * 12px lower than it ends for 110ms, then settles by those 12px; the rest of
 * the glide is a jump).
 *
 * [travel] is how far the list still is moved down: [glide] at first, 0 at the end.
 */
internal fun listShortfall(travel: Float, glide: Float, gap: Float): Float = if (glide <= 0f) 0f else minOf(travel, gap)

/**
 * How a message just sent arrives in the thread (web `playUserBubbleEntrance`,
 * `lib/userBubbleEntrance.ts`).
 *
 * A row that arrives while the reader is elsewhere simply rises where it is. A
 * row that arrives while the reader is at the bottom waits ([Hidden]) until
 * the tail has moved for it: then the thread is long enough to settle
 * ([Sliding]) or is not ([Rising]). If nothing settles it — the tail had
 * nothing to do and did not say so — it rises all the same after [PATIENCE_MS].
 */
internal class SendEntrance(arrived: Boolean, following: Boolean) {
    val mode = mutableStateOf(
        when {
            !arrived -> SendEntranceMode.Shown
            // Not following the tail: the web plays the row's own rise, seen or not.
            !following -> SendEntranceMode.Rising
            else -> SendEntranceMode.Hidden
        },
    )

    /** The new row's height and its gap, in pixels: how far the list travels. Known once it slides. */
    var glidePx: Float = 0f
        private set

    /** The list is short of its bottom while the entrance plays: the tail is not to correct that. */
    var settling by mutableStateOf(false)
        private set

    /** Settles a row still waiting to know: into a slide when there is [room], else into a rise. */
    fun settle(room: Boolean, glidePx: Float = 0f) {
        if (mode.value != SendEntranceMode.Hidden) return
        this.glidePx = glidePx
        mode.value = if (room) SendEntranceMode.Sliding else SendEntranceMode.Rising
    }

    /**
     * Puts the list the row gap short of its bottom, which is where it settles
     * from (see [listShortfall]). Called the moment the tail has moved for the
     * row, before that is drawn, so that the row's jump is never seen to end
     * anywhere but there. From then on the list is short of its bottom on
     * purpose, and the tail is not to correct it.
     */
    fun beginSettling(listState: LazyListState, gapPx: Float) {
        if (settling || gapPx <= 0f || glidePx <= 0f) return
        settling = true
        listState.dispatchRawDelta(-gapPx)
    }

    /**
     * The list's part of a slide: it settles onto its bottom with the
     * entrance's time and easing, read frame by frame where the list stands.
     * Leaves the list at its bottom when it is done, and wherever it is if
     * it is cut short.
     */
    suspend fun settleList(listState: LazyListState, gapPx: Float) {
        val glide = glidePx
        if (!settling || glide <= 0f || gapPx <= 0f) return
        var short = gapPx
        try {
            val duration = SEND_ENTRANCE_MS * 1_000_000L
            var start = -1L
            while (true) {
                val now = withFrameNanos { it }
                if (start < 0L) start = now
                val played = (now - start).coerceAtMost(duration).toFloat() / duration
                val wanted = listShortfall(glide * (1f - SendEntranceEasing.transform(played)), glide, gapPx)
                if (wanted != short) {
                    listState.dispatchRawDelta(short - wanted)
                    short = wanted
                }
                if (now - start >= duration) break
            }
        } finally {
            settling = false
        }
    }

    companion object {
        /** How long a row stays hidden for the tail to have its say. */
        const val PATIENCE_MS = 250L
    }
}
