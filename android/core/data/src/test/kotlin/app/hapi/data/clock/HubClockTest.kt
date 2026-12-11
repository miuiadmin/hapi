package app.hapi.data.clock

import app.hapi.protocol.wire.AttachedJob
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P6t A: the hub's clock (web `web/src/lib/hubClock.ts` and its test).
 *
 * Every judgement the session list makes compares two timestamps the hub wrote.
 * The phone's wall clock is the third number, and it is the one that is wrong
 * when a device sits in another time zone, an NTP step lands, or someone sets
 * the clock by hand: a job's heartbeat would then read as hours stale (a live
 * run drawn as a leaked zombie, tiann/hapi#1820) or as hours in the future.
 */
class HubClockTest {

    private var wall: Long = 1_700_000_000_000L
    private var monotonic: Long = 100L

    private fun clock() = HubClock(wallMs = { wall }, monotonicMs = { monotonic })

    @Test
    fun `ages a job against the hub when the phone's clock is off by hours`() {
        for (direction in listOf(-1, 1)) {
            wall = 10_000L
            monotonic = 100L
            val hub = clock()
            hub.observe(10_000L)
            // The phone's own clock is three hours off the hub's, whichever way.
            wall = 10_000L + direction * 3 * 60 * 60 * 1000L
            val job = job(heartbeatAt = 10_000L)
            assertFalse(job.isStale(hub.now()), "a fresh heartbeat is not stale with a ${direction}h skew")

            monotonic += 16 * 60_000L
            assertTrue(job.isStale(hub.now()), "16 minutes later it is stale, skew or no skew")
        }
    }

    @Test
    fun `advances by the monotonic clock, not by the wall clock`() {
        val hub = clock()
        hub.observe(5_000_000L)
        assertEquals(5_000_000L, hub.now())
        // The wall clock jumps an hour forward; nothing the hub said moved.
        wall += 3_600_000L
        assertEquals(5_000_000L, hub.now())
        // The monotonic reading is what moves the clock.
        monotonic += 60_000L
        assertEquals(5_060_000L, hub.now())
    }

    @Test
    fun `accepts a backward hub correction but rejects the answer to an older request`() {
        val hub = clock()
        hub.observe(4_000_000L)
        val olderRequest = hub.beginSample()
        // A newer heartbeat corrects the hub's clock backwards (NTP on the hub itself): taken.
        hub.observe(1_000L)
        // The answer to a request that started before both: not taken.
        hub.observe(4_000_100L, olderRequest)
        assertEquals(1_000L, hub.now())
        assertFalse(job(heartbeatAt = 1_000L).isStale(hub.now()))
    }

    @Test
    fun `without a sample it falls back to a monotonic wall clock`() {
        wall = 1_700_000_000_000L
        monotonic = 50L
        val hub = clock()
        assertFalse(hub.hasSample)
        assertEquals(wall, hub.now())

        // The device's clock steps backwards: the fallback does not follow it back.
        wall -= 3_600_000L
        monotonic += 1_000L
        assertEquals(1_700_000_000_000L + 1_000L, hub.now())
        assertFalse(hub.hasSample)

        // A sample that lands after that takes over, and the fallback is forgotten.
        hub.observe(9_000_000L)
        assertTrue(hub.hasSample)
        assertEquals(9_000_000L, hub.now())
        wall += 7_200_000L
        assertEquals(9_000_000L, hub.now())
    }

    @Test
    fun `an epoch that is not an instant is not a sample`() {
        val hub = clock()
        hub.observe(0L)
        assertFalse(hub.hasSample)
        hub.observe(-5L)
        assertFalse(hub.hasSample)
        assertEquals(wall, hub.now())
    }

    private fun job(heartbeatAt: Long) = AttachedJob(
        key = "import",
        label = "Import",
        status = AttachedJob.STATUS_RUNNING,
        heartbeatAt = heartbeatAt,
        startedAt = heartbeatAt - 60_000L,
        updatedAt = heartbeatAt,
    )
}
