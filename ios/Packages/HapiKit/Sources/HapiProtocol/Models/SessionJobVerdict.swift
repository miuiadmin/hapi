import Foundation

extension AttachedJob {
    /// What this projection means for its session — `attachedJobPrimaryState`
    /// (`shared/src/sessionJobs.ts`), the word `GET /api/sessions/:id/jobs`
    /// sends as `primaryState` and the hub also sends beside each list row as
    /// `attachedJobState` when the request asks (`?jobStates=true`).
    ///
    /// Only a `running` row can be `live` or `stale`; everything else is
    /// `none`. `live` is the *session* reading (`isLiveForSection`: the newest
    /// running heartbeat the projection names), because a session keeps being
    /// busy while any of its jobs reports.
    public func primaryState(nowMs: Int) -> AttachedJobPrimaryState {
        guard isRunning else { return .none }
        return isLiveForSection(nowMs: nowMs) ? .live : .stale
    }
}

/// The row's job verdict, in one place.
///
/// There is exactly one rule for "is this session busy?" and "is this meter a
/// record that can be cleared?": `AttachedJob.primaryState(nowMs:)`, which is
/// what the hub itself computes. A list row may additionally carry the hub's
/// answer (`attachedJobState` / `attachedJobLiveUntil`, `?jobStates=true`) —
/// and then the client's only job is to *age* that answer on the hub's clock
/// (`attachedJobStateHolds`): `live` holds until the deadline the hub sent, and
/// past it the row is a record. No window, no heartbeat arithmetic, no device
/// clock.
///
/// A row without a verdict — patched by SSE after the read, restored from the
/// cache of an older hub, or served by a hub that predates the switch — falls
/// back to the shared predicate. That fallback is a second *caller*, never a
/// second opinion: both paths run the same function the hub ran.
public enum SessionJobVerdict {
    /// The row's verdict as it still stands at `nowMs` (hub clock).
    ///
    /// - `reported` is the hub's answer for this row, `nil` when it sent none.
    /// - `liveUntil` is the hub-clock instant that answer stops being true;
    ///   `nil` for `stale`/`none`, and for a `live` with no deadline (which
    ///   then simply holds — a hub that sends `live` without `until` is
    ///   making an unconditional statement).
    public static func state(
        job: AttachedJob?,
        reported: AttachedJobPrimaryState?,
        liveUntil: Int?,
        nowMs: Int
    ) -> AttachedJobPrimaryState {
        guard let reported else {
            return job?.primaryState(nowMs: nowMs) ?? .none
        }
        guard reported == .live, let liveUntil else { return reported }
        // `attachedJobStateHolds`: the deadline is exclusive (`now > until`), so
        // a row read exactly at its own deadline is still work in progress.
        return nowMs > liveUntil ? .stale : .live
    }
}

extension SessionSummary {
    /// What this row's job is, as of `now` on the **hub's** clock
    /// (`HubClock.now()`): `live` work, a `stale` record that can be cleared,
    /// or `none`.
    ///
    /// The single consumption point: the row's presence badge, the
    /// stale-record menu gate and the delete confirmations all ask this, so no
    /// surface re-derives liveness with its own window and its own clock
    /// (web `sessionJobState`, 2026-12-11 audit, A).
    public func jobState(nowMs: Int) -> AttachedJobPrimaryState {
        SessionJobVerdict.state(
            job: attachedJob,
            reported: attachedJobState,
            liveUntil: attachedJobLiveUntil,
            nowMs: nowMs
        )
    }

    /// Work in progress (web `hasInProgressJobSession`): the verdict says
    /// `live`. This — not "a `running` row is on the row" — is the "busy?"
    /// answer every surface reads, so a laptop a few minutes off can no longer
    /// age a live meter into a zombie (or the reverse).
    public func hasLiveAttachedJob(nowMs: Int) -> Bool {
        jobState(nowMs: nowMs) == .live
    }

    /// A meter whose supervisor stopped reporting (web `hasStaleAttachedJob`):
    /// a record, not work — the thing `clear-stale` exists for.
    public func hasStaleAttachedJob(nowMs: Int) -> Bool {
        jobState(nowMs: nowMs) == .stale
    }
}
