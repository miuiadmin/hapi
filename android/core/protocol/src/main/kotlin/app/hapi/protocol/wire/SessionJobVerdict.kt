package app.hapi.protocol.wire

/**
 * The row's job verdict, in one place.
 *
 * There is exactly one rule for "is this session busy?" and "is this meter a
 * record that can be cleared?": `attachedJobPrimaryState` / [attachedJobVerdict]
 * (`shared/src/sessionJobs.ts`), which is what the Hub itself computes. A list
 * row may additionally carry the Hub's answer for its own projection
 * ([SessionSummary.attachedJobState] + [SessionSummary.attachedJobLiveUntil],
 * `?jobStates=true`), and then this client's only job is to *age* that answer on
 * the Hub's clock — [attachedJobStateHolds]. No window, no heartbeat
 * arithmetic, no device clock.
 *
 * A row without a verdict — patched by SSE after the read, restored from the
 * snapshot of an older Hub, or served by a Hub that predates the switch — falls
 * back to the shared predicate. That fallback is a second *caller*, never a
 * second opinion: both paths run the same function the Hub ran (web
 * `sessionJobState`, iOS `SessionJobVerdict`, 2026-12-11 audit, A).
 */

/**
 * A verdict the Hub sent earlier, as it still stands at [nowMs] — measured on
 * the Hub's clock, the one it was computed on (`serverTime`).
 *
 * The Android port of `attachedJobStateHolds` in `shared/src/sessionJobs.ts`,
 * and the *only* arithmetic a client is allowed to do with a delivered verdict:
 *
 * - only `live` can expire — a heartbeat that stopped never starts again by
 *   itself, and a supervisor that comes back sends a patch that replaces both
 *   the projection and this verdict;
 * - the deadline is exclusive (`now > until`), the same `>` boundary
 *   `isAttachedJobStale` measures, so a row read exactly at its own deadline is
 *   still work in progress;
 * - a `live` with no deadline is an unconditional statement (a Hub that names
 *   `live` and no instant), not a deadline of zero.
 */
fun attachedJobStateHolds(
    state: AttachedJobPrimaryState,
    liveUntil: Long?,
    nowMs: Long,
): AttachedJobPrimaryState {
    if (state != AttachedJobPrimaryState.LIVE) return state
    if (liveUntil == null) return AttachedJobPrimaryState.LIVE
    return if (nowMs > liveUntil) AttachedJobPrimaryState.STALE else AttachedJobPrimaryState.LIVE
}

/**
 * What this row's job is, as of [nowMs] on the **Hub's** clock: `live` work, a
 * `stale` record that can be cleared, or `none` (web `sessionJobState`).
 *
 * [reported] is the Hub's answer for this row ([SessionSummary.attachedJobState]),
 * null when it sent none; [liveUntil] is the instant that answer stops being
 * true ([SessionSummary.attachedJobLiveUntil]). An unknown word a newer Hub
 * invented reads [AttachedJobPrimaryState.NONE] — it promises nothing — rather
 * than throwing or being read as work.
 */
fun sessionJobState(
    job: AttachedJob?,
    reported: String?,
    liveUntil: Long?,
    nowMs: Long,
): AttachedJobPrimaryState {
    val state = reported?.let(AttachedJobPrimaryState::fromWire)
        ?: return attachedJobVerdict(job, nowMs)
    return attachedJobStateHolds(state, liveUntil, nowMs)
}

/**
 * What this row's job is, as of [nowMs] on the Hub's clock — the single
 * consumption point. The row's job line, the stale-record question and the
 * delete confirmations all ask this, so no surface re-derives liveness with its
 * own window and its own clock.
 */
fun SessionSummary.jobState(nowMs: Long): AttachedJobPrimaryState =
    sessionJobState(attachedJob, attachedJobState, attachedJobLiveUntil, nowMs)

/**
 * Work in progress (web `hasInProgressJobSession`'s half, iOS
 * `hasLiveAttachedJob`): the verdict says `live`. This — not "a `running` row
 * is on the row" — is the "busy?" answer the delete warning and the in-progress
 * lens read, so a phone a few minutes off can no longer age a live meter into a
 * zombie (or the reverse).
 */
fun SessionSummary.hasLiveAttachedJob(nowMs: Long): Boolean =
    jobState(nowMs) == AttachedJobPrimaryState.LIVE

/**
 * A meter whose supervisor stopped reporting (web `hasStaleAttachedJob`): a
 * record, not work — the thing `clear-stale` exists for. Answered by the same
 * verdict, so the row that says "not busy" is the row that says "clearable"
 * instead of each surface choosing.
 *
 * The list's answer is never a licence to erase: an erase is asked about
 * through `GET /sessions/:id/jobs`'s `primaryState`, at the moment it happens.
 */
fun SessionSummary.hasStaleAttachedJob(nowMs: Long): Boolean =
    jobState(nowMs) == AttachedJobPrimaryState.STALE
