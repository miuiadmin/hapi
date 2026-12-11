/** Missing supervisor heartbeats make progress unconfirmed, not proof of process exit. */
export const ATTACHED_JOB_STALE_MS = 15 * 60 * 1000

export function isAttachedJobStale(job: { heartbeatAt: number }, now: number = Date.now()): boolean {
    return now - job.heartbeatAt > ATTACHED_JOB_STALE_MS
}

/**
 * The one answer to "is this session busy with a background job?".
 *
 * A `running` row is only work while its supervisor still reports: the same
 * predicate the hub's session delete refuses on (`getPrimaryLiveRunning`) and
 * the one `primaryState: 'live'` is derived from. A `running` row whose
 * heartbeat stopped is a *record* — it must not read as work in progress, and
 * it must not block anything (2026-12-11 audit).
 *
 * In the list projection `latestRunningHeartbeatAt` is the newest heartbeat
 * across the session's running jobs, so a session keeps reading as live while
 * any of them reports even when the projected primary row is an old one.
 */
export function isAttachedJobLive(
    job: { status: string; heartbeatAt: number; latestRunningHeartbeatAt?: number } | null | undefined,
    now: number = Date.now()
): boolean {
    if (job == null || job.status !== 'running') return false
    return !isAttachedJobStale({ heartbeatAt: job.latestRunningHeartbeatAt ?? job.heartbeatAt }, now)
}

/**
 * What a job projection says about the session's work, for clients that need
 * to choose words rather than compute liveness themselves.
 *
 * - `live`  — a running job is still reporting; the session is busy and the
 *             hub will answer `409 attached_job_running` to a delete.
 * - `stale` — the projection is a `running` row whose supervisor stopped
 *             reporting; it is a record that can be removed (`clear-stale`),
 *             not work in progress.
 * - `none`  — there is no running row at all.
 */
export type AttachedJobPrimaryState = 'live' | 'stale' | 'none'

export function attachedJobPrimaryState(
    job: { status: string; heartbeatAt: number; latestRunningHeartbeatAt?: number } | null | undefined,
    now: number = Date.now()
): AttachedJobPrimaryState {
    if (job == null || job.status !== 'running') return 'none'
    return isAttachedJobLive(job, now) ? 'live' : 'stale'
}

/**
 * The hub-clock instant a `live` projection stops being work in progress: the
 * newest heartbeat plus the window `isAttachedJobStale` measures. `null` when
 * there is no running row.
 *
 * This is not a second predicate — it is the *boundary* the one predicate uses,
 * handed to a client as an instant instead of as a rule. A row that sits in a
 * list cache keeps reading as busy only until the hub's own clock passes this,
 * so it flips to `stale` without a refetch, without the client knowing
 * `ATTACHED_JOB_STALE_MS`, and without trusting the client's clock.
 */
export function attachedJobLiveUntil(
    job: { status: string; heartbeatAt: number; latestRunningHeartbeatAt?: number } | null | undefined
): number | null {
    if (job == null || job.status !== 'running') return null
    return (job.latestRunningHeartbeatAt ?? job.heartbeatAt) + ATTACHED_JOB_STALE_MS
}

/**
 * Everything a list row needs to answer "busy?" and "clearable?" — the words
 * `GET /sessions/:id/jobs` sends as `primaryState`, plus the instant they stop
 * holding.
 *
 * Sent only to clients that ask for it (`?jobStates=true`): the key cannot ride
 * inside `attachedJob` (that projection is parsed strictly — an unknown field
 * there makes an un-upgraded client drop the whole object and stop updating the
 * row's meter), so it rides beside it, and a request that does not ask gets the
 * bytes it got before (2026-12-11 audit, A).
 */
export type AttachedJobStateProjection = {
    /** `attachedJobPrimaryState` for the row's own projection. */
    state: AttachedJobPrimaryState
    /** Hub-clock ms after which `live` is no longer true; `null` unless `live`. */
    liveUntil: number | null
}

export function attachedJobStateProjection(
    job: { status: string; heartbeatAt: number; latestRunningHeartbeatAt?: number } | null | undefined,
    now: number = Date.now()
): AttachedJobStateProjection {
    const state = attachedJobPrimaryState(job, now)
    return { state, liveUntil: state === 'live' ? attachedJobLiveUntil(job) : null }
}

/**
 * A verdict that was sent earlier, as it still stands at `now` — measured on the
 * hub's clock, the one it was computed on (`serverTime`).
 *
 * Only `live` can expire: a heartbeat that stopped never starts again by
 * itself, and a supervisor that comes back sends a patch that replaces both the
 * projection and this verdict. So this comparison is the whole of what a client
 * is allowed to do with the answer: no window, no heartbeat arithmetic, no
 * local clock.
 */
export function attachedJobStateHolds(
    projection: { state: AttachedJobPrimaryState; liveUntil: number | null },
    now: number
): AttachedJobPrimaryState {
    if (projection.state !== 'live') return projection.state
    return projection.liveUntil !== null && now > projection.liveUntil ? 'stale' : 'live'
}
