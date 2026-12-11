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
