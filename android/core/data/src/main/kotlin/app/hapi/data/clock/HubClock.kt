package app.hapi.data.clock

/**
 * Heartbeat timestamps belong to the Hub, not the phone's wall clock — the
 * Android twin of `web/src/lib/hubClock.ts`.
 *
 * Every judgement the list makes about a moment it was told by the hub — "5
 * minutes ago", which bucket a session floats into, whether a background job's
 * heartbeat has gone quiet — compares two numbers that both came from the hub.
 * The phone's own clock is a third number, and it is the one that is wrong: a
 * device two hours off (a wrong time zone, an NTP step, a manual clock) would
 * age every job by two hours, or by minus two hours, and a session that is
 * being worked on would read as a leaked keepalive zombie (#1820) — or the
 * reverse, a dead run reading as live for as long as the skew lasts.
 *
 * So the clock is learned from the hub instead:
 *
 * - REST: `GET /api/sessions` carries `serverTime` (web `client.ts`: a sample
 *   is reserved before the request and the answer is observed against it);
 * - SSE: every `heartbeat` frame carries the hub's `timestamp`.
 *
 * A sample is `(hub epoch, monotonic reading when it arrived)`, and [now] is
 * that epoch plus the monotonic time since. Because the monotonic reading never
 * steps, [now] never runs backwards and never jumps, whatever the wall clock or
 * NTP does afterwards. A later sample whose request started earlier (an answer
 * that was still in flight when a newer one landed) does not replace the newer
 * one: [beginSample] orders reservations, and only an observation at least as
 * new as the current one is taken. A hub that corrects itself backwards is
 * taken all the same — an ordered, newer sample wins even when its epoch is
 * smaller.
 *
 * With no sample yet (a hub of an earlier build, or a list read before the
 * first heartbeat) the clock falls back to the phone's wall reading **anchored
 * once and advanced monotonically** from there: still epoch-shaped, so relative
 * times work, and still unable to step backwards under the reader. That fallback
 * is for **ages**. A *claim* about the Hub's work asks [hubNowMs], which answers
 * `null` instead of a number measured on a clock nobody shares — the cold start
 * is exactly that state, because the snapshot keeps the rows but not the sample
 * (`SessionSummary.jobClaim`).
 *
 * Not a wall clock: [now] is for the list's own arithmetic. Anything shown as a
 * date or a time of day keeps using the device's zone on these epoch values.
 */
class HubClock(
    /** The device's wall clock, epoch milliseconds. */
    private val wallMs: () -> Long = System::currentTimeMillis,
    /** A monotonic reading in milliseconds: never steps, never repeats. */
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private class Sample(val epochMs: Long, val receivedAtMs: Long, val order: Long)

    private val lock = Any()

    /** Reservation counter: one per REST request, sampled before it is sent. */
    private var order: Long = 0L

    /** The newest accepted hub sample, or null until one arrives. */
    private var sample: Sample? = null

    /** The fallback's anchor: the wall reading and monotonic reading of first use. */
    private var fallback: Sample? = null

    /** Reserves an order for a REST request whose answer may carry `serverTime` ([observe]). */
    fun beginSample(): Long = synchronized(lock) { ++order }

    /**
     * Takes a hub timestamp as the clock's truth. [order] is the reservation a
     * REST request took before it was sent ([beginSample]); a heartbeat is a
     * fresh observation and reserves its own, so it always lands. An epoch that
     * is not a positive instant is not a sample (a hub that wrote nothing).
     */
    fun observe(epochMs: Long, order: Long = beginSample()) {
        if (epochMs <= 0L) return
        synchronized(lock) {
            val current = sample
            if (current != null && order < current.order) return
            sample = Sample(epochMs, monotonicMs(), order)
        }
    }

    /** The hub's clock as of now: the newest sample advanced monotonically, else the wall fallback. */
    fun now(): Long = synchronized(lock) {
        val s = sample
        if (s != null) return s.epochMs + (monotonicMs() - s.receivedAtMs)
        val anchor = fallback ?: Sample(wallMs(), monotonicMs(), 0L).also { fallback = it }
        anchor.epochMs + (monotonicMs() - anchor.receivedAtMs)
    }

    /**
     * The hub's instant, or `null` when this device has no sample.
     *
     * [now] answers with the device's wall clock when there is no sample, which is
     * right for an age ("5 minutes ago", measured for a human) and wrong for a
     * verdict. A verdict is a claim about the hub's work — "this session is busy",
     * "this meter is a record that may be erased" — and a device twenty minutes fast
     * turns a live meter into a zombie while one twenty minutes slow keeps a dead
     * meter pulsing. With no sample there is no claim to make: not `live`, not
     * `stale`, and not `none` either (which would quietly say "Stopped").
     *
     * So callers that claim read this and `SessionSummary.jobClaim(nowMs:)`, which
     * answers `null` — unknown — and the row falls back to what the session itself
     * says (`active` / `thinking`) plus the meter chip it already has. The `null` is
     * not a hedge: it is the honest answer, and it ends with the first answer that
     * carries a clock (`X-Hapi-Server-Time`, or `serverTime` from a hub older than
     * the header).
     *
     * Ages keep the wall-clock fallback ([now]): a relative time that is off by the
     * skew is a lesser evil than a blank one, and nothing acts on it.
     */
    val hubNowMs: Long? get() = synchronized(lock) {
        val s = sample ?: return@synchronized null
        s.epochMs + (monotonicMs() - s.receivedAtMs)
    }

    /** Whether a hub timestamp has been taken yet (false = [now] is the monotonic wall fallback). */
    val hasSample: Boolean get() = synchronized(lock) { sample != null }
}
