package app.hapi.companion.feature.sessions

import app.hapi.data.clock.HubClock
import app.hapi.protocol.wire.AttachedJob
import app.hapi.protocol.wire.SessionSummary
import app.hapi.protocol.wire.SessionSummaryMetadata
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P6t A: the list's grouping, its relative times and its stale-job judgement
 * read the hub's clock (`HubClock`), not the phone's wall clock.
 *
 * A device in another time zone, an NTP step, or a hand-set clock puts the
 * phone hours away from the hub. Every moment on a row was written by the hub,
 * so comparing them with the phone's "now" is comparing two clocks: a job that
 * is being worked on would read as a leaked keepalive zombie (tiann/hapi#1820),
 * and a dead run as live for as long as the skew lasts.
 */
class SessionListHubClockTest {

    private val minute = 60_000L
    private val hubNow = 1_700_000_000_000L

    private var wall = hubNow - 5 * 60 * minute
    private var monotonic = 100L

    private val clock = HubClock(wallMs = { wall }, monotonicMs = { monotonic })

    private fun job(heartbeatAt: Long) = AttachedJob(
        key = "import",
        label = "Import",
        status = AttachedJob.STATUS_RUNNING,
        heartbeatAt = heartbeatAt,
        startedAt = heartbeatAt - 60 * minute,
        updatedAt = heartbeatAt,
    )

    private fun summary(job: AttachedJob?, updatedAt: Long = hubNow - 3 * minute) = SessionSummary(
        id = "s",
        active = true,
        activeAt = hubNow,
        updatedAt = updatedAt,
        attachedJob = job,
        metadata = SessionSummaryMetadata(path = "/repo/app", flavor = "claude"),
    )

    @Test
    fun `a row's age is read against the hub, whatever the phone's clock says`() {
        clock.observe(hubNow)
        assertEquals(hubNow, clock.now())

        // Three minutes before the hub's now — the phone's clock is five hours behind and does not matter.
        assertEquals(
            SessionListTime.Ago(RelativeMoment.MinutesAgo(3)),
            sessionListTime(summary(job = null), clock.now(), showStoppedTime = false),
        )

        // Five minutes later on the monotonic clock (the phone's wall clock has not moved): six minutes ago.
        monotonic += 5 * minute
        assertEquals(
            SessionListTime.Ago(RelativeMoment.MinutesAgo(8)),
            sessionListTime(summary(job = null), clock.now(), showStoppedTime = false),
        )
    }

    @Test
    fun `a job with a fresh hub heartbeat stays in the running section under a skewed wall clock`() {
        clock.observe(hubNow)
        val fresh = summary(job(heartbeatAt = hubNow))

        assertTrue(SessionBuckets.hasInProgressJobSession(fresh, clock.now()))
        assertFalse(fresh.attachedJob!!.isStale(clock.now()))

        // Sixteen minutes of the hub's own time later it is stale — no more, no less.
        monotonic += 16 * minute
        assertFalse(SessionBuckets.hasInProgressJobSession(fresh, clock.now()))
        assertTrue(fresh.attachedJob!!.isStale(clock.now()))
    }

    @Test
    fun `without a sample the list falls back to a monotonic wall clock`() {
        // No REST answer and no heartbeat yet: the phone's reading, anchored once, is what there is.
        val start = clock.now()
        assertEquals(start, wall)
        assertFalse(clock.hasSample)

        // The wall clock steps back an hour; the list's clock does not follow it back.
        wall -= 60 * minute
        monotonic += 1_000L
        assertEquals(start + 1_000L, clock.now())
    }
}
