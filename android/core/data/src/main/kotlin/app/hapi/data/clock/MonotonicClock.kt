package app.hapi.data.clock

import android.os.SystemClock

/**
 * The one monotonic reading this app measures elapsed time on:
 * `SystemClock.elapsedRealtime()`.
 *
 * Three properties matter here, and they are the reason this is a single entry
 * point rather than a lambda copied into every constructor default:
 *
 * 1. **It counts through deep sleep** (`CLOCK_BOOTTIME`). `System.nanoTime()`
 *    does not: it is the time the CPU was awake. A phone locked overnight wakes
 *    with a `nanoTime()` that advanced by a few minutes while the hub — and the
 *    wall clock — advanced by eight hours. A hub epoch aged on that reading is
 *    eight hours behind, so a meter the hub stopped touching before the user
 *    went to sleep still reads `live` in the morning, and `· stale` never
 *    appears (`HubClock`).
 * 2. **It counts from boot, not from an arbitrary origin.** The value is a boot
 *    uptime in milliseconds: a device twenty days up reports ~1.7e9, where
 *    `nanoTime()` would report milliseconds since some unspecified moment (the
 *    JVM's process start on Android). The two are *different domains* and must
 *    never be mixed: a sample stamped with one and aged with the other is off by
 *    roughly a whole boot, which turns every `live` meter `stale` at once.
 *    Everything that stamps or ages a sample reads this same source.
 * 3. **It goes back to zero after a reboot.** Uptime restarts, so a reading
 *    below a sample's is proof that the boot changed; `HubClock` drops such a
 *    sample instead of ageing it (`HubClock` KDoc, `HubClockTest`).
 *
 * It is read through an injectable `() -> Long` everywhere it is used
 * ([HubClock], `SseEngine`, `UsageQuotaStore`), so tests drive elapsed time by
 * hand; this object is only the production default. (A JVM unit test has no
 * Android runtime: the mockable `android.jar` answers `0` for it — see
 * `unitTests.isReturnDefaultValues` in `core/data/build.gradle.kts` — which is
 * monotonic but standing still, and why a test that measures elapsed time
 * passes its own reading.)
 */
object MonotonicClock {
    /** Milliseconds since boot, sleep included (`CLOCK_BOOTTIME`). */
    fun nowMs(): Long = SystemClock.elapsedRealtime()
}
