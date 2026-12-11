import { attachedJobStateProjection } from '@hapi/protocol'
import type { AttachedJob, AttachedJobPrimaryState } from '@hapi/protocol'
import type { Context } from 'hono'
import type { WebAppEnv } from './middleware/auth'

/**
 * The opt-in that puts the hub's job verdict on a *list* row.
 *
 * Until v29.256 the verdict (`attachedJobPrimaryState`: `live` / `stale` /
 * `none`) only reached `GET /sessions/:id/jobs`, so every list surface — iOS,
 * Android, web — re-derived "is this session busy?" from the raw projection,
 * each with its own staleness window and its own clock (2026-12-11 audit, A).
 *
 * The list cannot simply grow the field: `attachedJob` is parsed strictly, and
 * an unknown key inside it (or at the top level of a `session-updated` patch)
 * makes a shipped client return `null` for the whole object and *stop updating
 * that row's meter* — silently. So the verdict is a second pair of keys beside
 * `attachedJob`, behind a
 * query switch, and a request without the switch gets byte-for-byte what it got
 * before.
 *
 * Delete the switch once every client in the field sends it; the contract doc
 * (`docs/api/client-contract/rest.md`) says when and how.
 */
export const JOB_STATES_QUERY_PARAM = 'jobStates'

/** Whether this request asked for the verdict. */
export function wantsJobStates(c: Context<WebAppEnv>): boolean {
    return c.req.query(JOB_STATES_QUERY_PARAM) === 'true'
}

export type JobStateFields = {
    attachedJobState: AttachedJobPrimaryState
    /**
     * Hub-clock ms after which a `live` verdict is no longer true
     * (`attachedJobLiveUntil`), `null` for `stale`/`none`. A cached row ages the
     * answer by comparing this to `serverTime`-corrected now — it never needs
     * the window, a heartbeat instant, or its own clock.
     */
    attachedJobLiveUntil: number | null
}

/**
 * The two keys `?jobStates=true` adds to a row, or `{}` for everyone else — an
 * empty spread leaves the row's bytes untouched.
 *
 * Beside `attachedJob`, never inside it (the strict-parse rule above).
 *
 * Cheap by construction: the verdict is computed from the row's own
 * `attachedJob`, which the route already read in one batched query. Nothing
 * here touches the store, so the list keeps its per-request cost gate — one
 * job query for all sessions, never one per session.
 */
export function jobStateFields(job: AttachedJob | null, now: number): JobStateFields {
    const projection = attachedJobStateProjection(job, now)
    return { attachedJobState: projection.state, attachedJobLiveUntil: projection.liveUntil }
}
