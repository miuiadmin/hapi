package app.hapi.data.sse

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest

/**
 * Why an SSE attempt ended — the Android twin of the web reference's
 * reconnect reasons (`web/src/hooks/useSSE.ts`): each maps to a localized
 * label on the reconnecting banner (`ReconnectingBanner.tsx`).
 */
enum class DisconnectReason {
    /** No frame of any kind for 90 s while foregrounded (staleness watchdog). */
    HeartbeatTimeout,

    /** A background→foreground resume found a stale connection (45 s rule). */
    VisibilityRecovery,

    /** The handshake did not arrive within the 10 s connect deadline. */
    ConnectTimeout,

    /** The transport reported a failure — HTTP status rides in [ConnectionFailure.httpCode]. */
    TransportError,

    /** The stream ended without a failure (clean server EOF / socket close). */
    Closed,

    /**
     * The hub rejected the token (401) and the forced re-exchange that the
     * recovery demanded came back empty — [SseTokenProvider.freshToken] with
     * `forceRefresh = true` returned null. No attempt reached the wire, so this
     * is not a transport outcome: it is the sign-in itself failing, and it is
     * surfaced on its own (web `useAuth`'s `connectionError` after
     * `handleSseClosed`, whose banner is `reconnecting.authRefreshFailed`).
     */
    AuthRefreshFailure,
}

/** The failure behind an outage: attributed reason + optional HTTP status. */
data class ConnectionFailure(
    val reason: DisconnectReason,
    val httpCode: Int? = null,
)

/** Transport state is separate from the ordered, cursor-bearing message stream. */
data class ConnectionState(
    val phase: Phase = Phase.Idle,
    /**
     * When the current outage started, on **the engine's own clock** — `SystemClock.elapsedRealtime()`
     * (boot uptime, which counts through deep sleep), the one [SseEngine] is built with.
     *
     * The name says which clock on purpose (2026-12-12 audit, C). This is a *duration origin*, not an
     * instant a page can compare with its own `now`: [SseEngine]'s `reconnectNotice` /
     * [reconnectOutageNotice] subtract it from that same clock, and every other reader must first
     * convert it to its own domain (e.g. by stamping the moment it learned the outage began).
     * Subtracting it from a hub epoch or a wall clock is not a duration at all: the grace comes out
     * decades old (so a fallback asks at once) or decades long (so a `delay` never returns) — the
     * one bug this field's old name invited.
     */
    val outageStartedAtUptimeMs: Long? = null,
    /**
     * The failure behind the current/last outage, for banner labeling.
     * Cleared on the next successful handshake; retained (invisible) while
     * [phase] is [Phase.Suspended].
     */
    val lastFailure: ConnectionFailure? = null,
) {
    enum class Phase { Idle, Connecting, Connected, Backoff, Suspended }
}

/** Route identity excludes metering/validation: a LAN hub need not reach the internet. */
data class NetworkRoute(
    val networkId: Long?,
    val interfaceName: String? = null,
    val routes: Set<String> = emptySet(),
    val addresses: Set<String> = emptySet(),
)

@OptIn(ExperimentalCoroutinesApi::class)
fun Flow<ConnectionState>.reconnectNotice(nowMs: () -> Long): Flow<Boolean> = transformLatest { state ->
    val start = state.outageStartedAtUptimeMs
    if (start == null || state.phase == ConnectionState.Phase.Suspended) {
        emit(false)
    } else {
        val remaining = start + ReconnectPolicy.RECONNECTING_BANNER_DELAY_MS - nowMs()
        if (remaining > 0) {
            emit(false)
            delay(remaining)
        }
        emit(true)
    }
}.distinctUntilChanged()

/**
 * A reconnecting outage that has outlived the [reconnectNotice] grace.
 * Visibility is independent of the optional failure reason: [failure] is null
 * when no transport attempt attributed a reason yet — e.g. a stale JWT whose
 * refresh keeps failing publishes [ConnectionState.Phase.Backoff] cycles
 * without a transport attempt ever running — and the outage still shows.
 */
data class OutageNotice(val failure: ConnectionFailure?)

/**
 * The [reconnectNotice] grace applied to outage visibility: null until the
 * outage has spanned the 2 s visible grace (or once recovered), then an
 * [OutageNotice] wrapping the current [ConnectionState.lastFailure] so a
 * banner can label the reason when one is known. A suspended (backgrounded)
 * pipe is always hidden — its banner host is invisible, and returning to the
 * foreground starts the grace fresh from wake so a held stream ended by the
 * hub while hidden never flashes the banner on wake.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun Flow<ConnectionState>.reconnectOutageNotice(nowMs: () -> Long): Flow<OutageNotice?> =
    transformLatest { state ->
        val start = state.outageStartedAtUptimeMs
        if (start == null || state.phase == ConnectionState.Phase.Suspended) {
            emit(null)
        } else {
            val remaining = start + ReconnectPolicy.RECONNECTING_BANNER_DELAY_MS - nowMs()
            if (remaining > 0) {
                emit(null)
                delay(remaining)
            }
            emit(OutageNotice(state.lastFailure))
        }
    }.distinctUntilChanged()
