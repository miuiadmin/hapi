package app.hapi.companion.feature.sessions

import app.hapi.protocol.wire.SessionSummary

/**
 * The "in progress" section's buckets — a port of `bucketRunningSessions` /
 * `isPinnedInProgressSession` and of `lib/sessionInProgress.ts` in the web
 * client. Pure Kotlin so JVM tests pin the bucketing semantics without
 * Compose.
 *
 * When "pin in progress" is on, work floats above the directory groups in
 * three buckets: sessions with a running attached job, sessions whose agent
 * is working, sessions waiting on the operator. A session that is merely
 * connected — the socket is up, nothing is being done — never floats: that
 * is not in-progress work (tiann/hapi#1404), and keepalive-idle zombies
 * must not read as a fleet of ready sessions (#1820). Explicit pins stay
 * where pins go.
 */
enum class RunningBucket { JOBS, WORKING, PENDING }

/** Row lists per bucket: the pinned prefix first, then the buckets, then the rest. */
data class SessionBucketsUi(
    val pinned: List<SessionRowUi>,
    val jobs: List<SessionRowUi>,
    val working: List<SessionRowUi>,
    val pending: List<SessionRowUi>,
    /** Sessions that do not float: pinned rows past the prefix, and disconnected ones. */
    val rest: List<SessionRowUi>,
)

object SessionBuckets {

    /** `SESSION_LIFECYCLE_ARCHIVED` (`shared/src/sessionLifecycle.ts`). */
    const val LIFECYCLE_ARCHIVED: String = "archived"

    /** `hasRunningAttachedJob`. */
    fun hasRunningAttachedJob(summary: SessionSummary): Boolean = summary.attachedJob?.isRunning == true

    /**
     * `hasUnarchivedJob`: a process can outlive its session. Its meter stays
     * on the project row, but it does not move an archived conversation back
     * among the active ones.
     */
    fun hasUnarchivedJob(summary: SessionSummary): Boolean =
        summary.metadata?.lifecycleState != LIFECYCLE_ARCHIVED && hasRunningAttachedJob(summary)

    /** `hasInProgressJobSession`: a running job whose heartbeat is live (the newest running one when the hub names it). */
    fun hasInProgressJobSession(summary: SessionSummary, nowMs: Long): Boolean =
        summary.attachedJob?.let { hasUnarchivedJob(summary) && !it.isStaleForSection(nowMs) } ?: false

    /**
     * `isAgentForegroundThinking`: the hub's `thinking` that belongs in
     * Running. A session waiting on the operator is not thinking for this
     * purpose, whatever the flag says.
     */
    fun isAgentForegroundThinking(summary: SessionSummary): Boolean =
        summary.active && summary.thinking && summary.pendingRequestsCount <= 0

    /** `hasAgentForegroundWork`: agent work for the Running bucket — background tasks, or thinking. */
    fun hasAgentForegroundWork(summary: SessionSummary): Boolean =
        summary.active && (summary.backgroundTaskCount > 0 || isAgentForegroundThinking(summary))

    /** `hasAgentInProgressActivity`: the agent is working, or waiting on the operator. */
    fun hasAgentInProgressActivity(summary: SessionSummary): Boolean =
        summary.active && (hasAgentForegroundWork(summary) || summary.pendingRequestsCount > 0)

    /**
     * `isPinnedInProgressSession` with the preference on "working & pending"
     * (the web's `all`): a live job, or an agent at work or waiting. Quiet
     * connected never floats.
     */
    fun isPinnedInProgressSession(summary: SessionSummary, nowMs: Long): Boolean =
        hasInProgressJobSession(summary, nowMs) || hasAgentInProgressActivity(summary)

    /**
     * Which bucket a session floats into, or null when it stays where it is:
     * pins keep their pinned section and nothing else floats without work.
     * Operator action outranks the Jobs meter when both apply.
     */
    fun bucketOf(summary: SessionSummary, nowMs: Long): RunningBucket? {
        if (summary.globalPinned == true || summary.pinned == true) return null
        if (!isPinnedInProgressSession(summary, nowMs)) return null
        val agentWorking = hasAgentForegroundWork(summary)
        val agentPending = summary.active && summary.pendingRequestsCount > 0 && !agentWorking
        return when {
            agentWorking -> RunningBucket.WORKING
            agentPending -> RunningBucket.PENDING
            hasRunningAttachedJob(summary) -> RunningBucket.JOBS
            else -> null
        }
    }

    /**
     * Split the rendered rows (canonical order, pinned prefix first — the sort
     * contract) into the pinned section, the in-progress buckets, and the
     * rest. Order-preserving: the canonical Android sort already orders the
     * rows, so within-bucket order follows it.
     */
    fun bucketSessionRows(rows: List<SessionRowUi>, nowMs: () -> Long): SessionBucketsUi {
        val pinned = rows.takeWhile { it.summary.globalPinned == true || it.summary.pinned == true }
        val jobs = mutableListOf<SessionRowUi>()
        val working = mutableListOf<SessionRowUi>()
        val pending = mutableListOf<SessionRowUi>()
        val rest = mutableListOf<SessionRowUi>()
        for (row in rows.drop(pinned.size)) {
            when (bucketOf(row.summary, nowMs())) {
                RunningBucket.JOBS -> jobs += row
                RunningBucket.WORKING -> working += row
                RunningBucket.PENDING -> pending += row
                null -> rest += row
            }
        }
        return SessionBucketsUi(pinned = pinned, jobs = jobs, working = working, pending = pending, rest = rest)
    }

    /**
     * Web `actionOnlyGroups` (`SessionList.tsx:2754-2760`): the directory
     * groups of the same corpus the list groups, minus the ones still drawn —
     * a project whose every session floated to the pinned sections keeps a
     * header of its own, so "copy path" and "new session here" stay reachable.
     * Order follows [allGroups], and a group that is back in [visibleKeys]
     * (one session stopped floating, or never floated) is not repeated.
     */
    fun actionOnlyGroups(
        allGroups: List<SessionDirectoryGroups.GroupUi>,
        visibleKeys: Set<String>,
    ): List<SessionDirectoryGroups.GroupUi> = allGroups.filter { it.key !in visibleKeys }
}
