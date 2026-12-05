package app.hapi.protocol.wire

import kotlinx.serialization.Serializable

// Wire types of the session tasks: prompts the hub sends into a session on its
// own schedule — `repeat` (the same prompt every `intervalMs`, until paused or
// deleted) and `queue` (a list of prompts sent one at a time, each `intervalMs`
// after the agent took the previous one). Shapes are `shared/src/sessionTasks.ts`
// (`SessionTaskSchema` and the requests beside it); the routes are
// `hub/src/web/routes/sessionTasks.ts`, as the web reads them
// (`web/src/api/client.ts` `listSessionTasks` … `runSessionTask`).

/** The limits the hub keeps (`SESSION_TASK_*` in `shared/src/sessionTasks.ts`). */
object SessionTaskLimits {
    const val MIN_INTERVAL_MS: Long = 60_000L
    const val MAX_INTERVAL_MS: Long = 30L * 24 * 60 * 60 * 1000
    const val MAX_ITEMS: Int = 50
    const val MAX_TEXT_LENGTH: Int = 20_000
    const val MAX_RUNS: Int = 10_000
    /** How far ahead a task's first run may be. */
    const val MAX_START_OFFSET_MS: Long = 366L * 24 * 60 * 60 * 1000
    /** Tolerance for a first-run time that is already in the past (clock skew, a slow request). */
    const val START_GRACE_MS: Long = 60_000L
    /** A session may not hold more active tasks than this; the hub answers `too_many_tasks`. */
    const val MAX_ACTIVE_PER_SESSION: Int = 20
}

/** One prompt of a task. */
@Serializable
data class SessionTaskItem(
    val text: String,
)

/**
 * One task of a session (`SessionTaskSchema`). Every key is always on the
 * wire, the nullable ones as `null`.
 */
@Serializable
data class SessionTask(
    val id: String,
    val sessionId: String,
    /** [KIND_REPEAT] or [KIND_QUEUE]. */
    val kind: String,
    /** [STATE_ACTIVE] or [STATE_PAUSED]. */
    val state: String,
    /** `repeat`: one entry. `queue`: the prompts in sending order. */
    val items: List<SessionTaskItem> = emptyList(),
    val intervalMs: Long = 0L,
    /** `repeat`: stop after this many sends. `queue`: null (the item list bounds it). */
    val maxRuns: Int? = null,
    /** Prompts sent so far. */
    val runCount: Int = 0,
    /** Total sends when the task ends on its own, else null. */
    val totalRuns: Int? = null,
    /**
     * When the next prompt goes out: null while paused, and also while a
     * `queue` task waits for the agent to take the prompt it just sent.
     */
    val nextRunAt: Long? = null,
    /** A prompt this task sent has not been taken by the agent yet. */
    val pending: Boolean = false,
    /** When the task was meant to run first (epoch ms). */
    val startAt: Long = 0L,
    val lastRunAt: Long? = null,
    /** A [SessionTaskError]: why the last run did not go out. Clears on the next successful run. */
    val lastError: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    val isRepeat: Boolean get() = kind == KIND_REPEAT
    val isQueue: Boolean get() = kind == KIND_QUEUE
    val isPaused: Boolean get() = state == STATE_PAUSED

    companion object {
        const val KIND_REPEAT = "repeat"
        const val KIND_QUEUE = "queue"
        const val STATE_ACTIVE = "active"
        const val STATE_PAUSED = "paused"
    }
}

/**
 * Why the last run did not go out (`SessionTaskErrorCodeSchema`). None of
 * them pauses the task by itself: the hub keeps a due task due and shows the
 * reason, so it goes on by itself once the cause is gone.
 */
object SessionTaskError {
    /** The session's machine has no runner. */
    const val MACHINE_OFFLINE = "machine_offline"
    /** The session cannot be resumed right now. */
    const val SESSION_UNAVAILABLE = "session_unavailable"
    /** The session is archived; nothing wakes an archived session. */
    const val SESSION_ARCHIVED = "session_archived"
    /** The prompt was sent, but whether the agent took it is unknown. */
    const val PROMPT_INDETERMINATE = "prompt_indeterminate"
    /** The prompt was sent and the session was woken repeatedly, but the agent never took it. */
    const val PROMPT_NOT_TAKEN = "prompt_not_taken"
    /** Anything else that stopped a run. */
    const val SEND_FAILED = "send_failed"
}

/**
 * `PATCH /api/sessions/:id/tasks/:taskId` — a change to one task. The body
 * carries only what changes; which fields apply depends on the task's kind
 * (the hub answers `wrong_task_kind` otherwise).
 */
@Serializable
data class UpdateSessionTaskRequest(
    val paused: Boolean? = null,
)

/** The answer to reading a task, making one and changing one. */
@Serializable
data class SessionTaskResponse(
    val task: SessionTask,
)

/** `GET /api/sessions/:id/tasks`. */
@Serializable
data class SessionTaskListResponse(
    val tasks: List<SessionTask> = emptyList(),
)

/**
 * `DELETE /api/sessions/:id/tasks/:taskId`: what became of a prompt the task
 * had sent and the agent had not taken yet.
 */
@Serializable
data class SessionTaskDeleteResponse(
    val ok: Boolean = true,
    /** [PROMPT_NONE] (there was no such prompt), [PROMPT_CANCELLED], [PROMPT_TAKEN] (the agent got it first), or [PROMPT_UNCONFIRMED]. */
    val prompt: String = PROMPT_NONE,
) {
    companion object {
        const val PROMPT_NONE = "none"
        const val PROMPT_CANCELLED = "cancelled"
        const val PROMPT_TAKEN = "taken"
        const val PROMPT_UNCONFIRMED = "unconfirmed"
    }
}
