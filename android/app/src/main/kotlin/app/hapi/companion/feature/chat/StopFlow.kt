package app.hapi.companion.feature.chat

import android.content.Context
import app.hapi.companion.R
import app.hapi.data.api.ApiError
import app.hapi.protocol.chat.ChatBlock
import app.hapi.protocol.chat.ToolCallBlock
import app.hapi.protocol.chat.VisibleChatBlock
import app.hapi.protocol.wire.ForceStopOutcome
import app.hapi.protocol.wire.ForceStopResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * How long the agent is given after Stop before the session is made to stop
 * (web `STOP_FORCE_AFTER_MS`). A turn that is going to stop on an abort has
 * stopped well within this.
 */
internal const val STOP_FORCE_AFTER_MS = 5_000L

/**
 * Past this a stop the hub has not answered is reported as failed (web
 * `FORCE_STOP_DEADLINE_MS`): the hub ends a process within about half a minute.
 */
internal const val FORCE_STOP_DEADLINE_MS = 35_000L

/**
 * - [STOPPING]: the abort is out; the agent has not stopped yet.
 * - [FORCING]: the hub is ending the session's process.
 * - [STOPPED]: the agent stopped.
 * - [FORCED]: the hub ended the process; the session is offline until its next message.
 * - [DETACHED]: the hub could only mark the session stopped here.
 * - [FAILED]: the hub could not be made to stop the session.
 */
internal enum class StopPhase { STOPPING, FORCING, STOPPED, FORCED, DETACHED, FAILED }

/** How the hub's word for a forced stop is shown (web `PHASE_OF_OUTCOME`). */
internal val PHASE_OF_OUTCOME: Map<ForceStopOutcome, StopPhase> = mapOf(
    ForceStopOutcome.ALREADY_IDLE to StopPhase.STOPPED,
    ForceStopOutcome.ABORTED to StopPhase.STOPPED,
    ForceStopOutcome.KILLED to StopPhase.FORCED,
    ForceStopOutcome.DETACHED to StopPhase.DETACHED,
)

/** Whether a stop is under way: the button is spinning and does nothing. */
internal fun stopIsUnderWay(phase: StopPhase?): Boolean = phase == StopPhase.STOPPING || phase == StopPhase.FORCING

/**
 * Whether the last stop of the session is over and left it as it is. What is
 * in the queue then is not on its way: the agent is free and did not take it.
 */
internal fun stopLeftRowsWaiting(phase: StopPhase?): Boolean =
    phase == StopPhase.STOPPED || phase == StopPhase.FORCED || phase == StopPhase.DETACHED

/**
 * Web `hasAbortableAgentRun`: a child agent (a `CodexAgent` tool call) is
 * running or pending, in the blocks or in a tool call's children.
 */
internal fun hasAbortableAgentRun(blocks: List<VisibleChatBlock>): Boolean = blocks.any { block ->
    block is ToolCallBlock && (
        (block.tool.name == "CodexAgent" && (block.tool.state == "running" || block.tool.state == "pending")) ||
            hasAbortableAgentRun(block.children)
        )
}

/**
 * Where a stop of the session stands, and what its notice is to say.
 *
 * [phase] is null until a stop is asked for, and once the agent works again
 * after a stop that left rows waiting.
 */
internal data class StopProgress(
    val phase: StopPhase? = null,
    /** Scheduled tasks paused because their prompt was waiting. */
    val pausedTasks: Int = 0,
    /**
     * A stop that could only be marked on the hub's side (`DETACHED`) is over
     * for the rows: the turn it was about is back. Its notice stays its time.
     */
    val over: Boolean = false,
    /** The notice was closed — its time up, or a touch on it: it stays closed for the rest of that stop. */
    val dismissed: Boolean = false,
) {
    /** A stop is under way. */
    val busy: Boolean get() = stopIsUnderWay(phase)

    /** The last stop left rows in the queue: they are parked at once. */
    val parkedAtOnce: Boolean get() = stopLeftRowsWaiting(phase) && !over

    /**
     * The notice that is up, given how many rows are parked. None while no
     * stop is on, or once it was closed — unless the stop failed, which is
     * said even then.
     */
    fun notice(parkedCount: Int): StopNoticeFacts? {
        val phase = phase ?: return null
        if (dismissed && phase != StopPhase.FAILED) return null
        return StopNoticeFacts(phase, parkedCount, pausedTasks)
    }
}

/** What a notice of a stop is said about (web `StopNoticeFacts`). */
internal data class StopNoticeFacts(
    val phase: StopPhase,
    /** Messages parked in the queue: sent, and the agent has not taken them. */
    val parkedCount: Int,
    /** Scheduled tasks paused because their prompt was waiting. */
    val pausedTasks: Int,
)

/** What the user can do from the notice (web `StopNoticeActions`). */
internal data class StopNoticeActions(
    /** Ends the session's process now, without waiting. */
    val force: () -> Unit,
    /** Asks for the stop again. */
    val retry: () -> Unit,
    /** Sends what is parked. */
    val send: () -> Unit,
)

/** A word to press on the notice. */
internal class StopNoticeAction(val label: String, val onClick: () -> Unit)

/** The notice as it is drawn (web `StopNoticeView`). */
internal class StopNoticeView(
    val title: String,
    val body: String,
    val action: StopNoticeAction? = null,
    /** How long it stays up; null until the user closes it or it is done for. */
    val durationMs: Long?,
)

/** How long a notice that asks nothing of the user stays up (web `LINGER_MS`). */
private val LINGER_MS: Map<StopPhase, Long> = mapOf(
    StopPhase.STOPPED to 2_000L,
    StopPhase.FORCED to 8_000L,
    StopPhase.DETACHED to 8_000L,
)

/**
 * How long the notice of these facts stays up: null while the stop is under
 * way or could not be made, and once it counts parked rows — that is the one
 * thing left to decide, so it stays until they are sent or it is closed.
 */
internal fun stopNoticeLingerMs(facts: StopNoticeFacts): Long? {
    if (facts.phase !in LINGER_MS) return null
    return if (facts.parkedCount > 0) null else LINGER_MS.getValue(facts.phase)
}

/**
 * The notice of a stop at each stage of it (web `stopNoticeFor`).
 *
 * While the stop is under way it says so and stays: the user asked for
 * something and is to see it being seen to, with the way to make it final at
 * hand. Once the session has stopped it says that, and if messages are parked
 * in the queue it says how many and offers to send them.
 */
internal fun stopNoticeFor(facts: StopNoticeFacts, actions: StopNoticeActions, context: Context): StopNoticeView {
    /** The same view, with what is parked said after its body and "Send" to press; it then stays. */
    fun withParked(view: StopNoticeView): StopNoticeView =
        if (facts.parkedCount > 0) {
            StopNoticeView(
                title = view.title,
                body = listOf(view.body, context.getString(R.string.stop_notice_stopped_parked, facts.parkedCount))
                    .filter { it.isNotEmpty() }.joinToString(" "),
                action = StopNoticeAction(context.getString(R.string.stop_notice_send), actions.send),
                durationMs = null,
            )
        } else {
            view
        }

    return when (val phase = facts.phase) {
        StopPhase.STOPPING -> StopNoticeView(
            title = context.getString(R.string.stop_notice_stopping),
            body = context.getString(R.string.stop_notice_stopping_body),
            action = StopNoticeAction(context.getString(R.string.stop_notice_force), actions.force),
            durationMs = null,
        )
        StopPhase.FORCING -> StopNoticeView(
            title = context.getString(R.string.stop_notice_forcing),
            body = "",
            durationMs = null,
        )
        StopPhase.STOPPED -> withParked(StopNoticeView(context.getString(R.string.stop_notice_stopped), "", durationMs = LINGER_MS.getValue(phase)))
        StopPhase.FORCED -> {
            val paused = if (facts.pausedTasks > 0) context.getString(R.string.stop_notice_forced_tasks, facts.pausedTasks) else ""
            withParked(
                StopNoticeView(
                    title = context.getString(R.string.stop_notice_forced),
                    body = listOf(context.getString(R.string.stop_notice_forced_body), paused).filter { it.isNotEmpty() }.joinToString(" "),
                    durationMs = LINGER_MS.getValue(phase),
                ),
            )
        }
        StopPhase.DETACHED -> withParked(
            StopNoticeView(
                title = context.getString(R.string.stop_notice_detached),
                body = context.getString(R.string.stop_notice_detached_body),
                durationMs = LINGER_MS.getValue(phase),
            ),
        )
        StopPhase.FAILED -> StopNoticeView(
            title = context.getString(R.string.stop_notice_failed),
            body = "",
            action = StopNoticeAction(context.getString(R.string.stop_notice_retry), actions.retry),
            durationMs = null,
        )
    }
}

/**
 * Stop the session, and keep what is becoming of it (web `useStopSession`).
 *
 * A stop is asked for with [stop]: the notice is up at once, before anything
 * is asked of the hub. What it says follows the hub — a session is stopped
 * when the hub reports its turn as over ([running]), whatever became of the
 * abort request. An abort that could not reach the agent (its CLI socket is
 * gone, or it did not answer) has the hub end the process at once. So does an
 * agent still running five seconds on, or the user pressing "force".
 *
 * Everything runs on [scope]'s dispatcher, one thread: [stop] and [force] are
 * called from it too (the UI thread).
 */
internal class StopFlow(
    private val scope: CoroutineScope,
    private val sessionId: String,
    /** `POST /abort`; throws what the hub or the network said of it. */
    private val abort: suspend (sessionId: String) -> Unit,
    /** `POST /force-stop`; throws when it could not be made. */
    private val forceStop: suspend (sessionId: String, kill: Boolean) -> ForceStopResponse,
    /** The session can be picked up again once its process is ended, so the process may be ended. Read when due. */
    private val canKill: () -> Boolean,
    /** The hub took the abort: what it holds for the session is read again. */
    private val onAborted: () -> Unit,
) {
    private val mutable = MutableStateFlow(StopProgress())

    /** Where the stop stands. */
    val progress: StateFlow<StopProgress> = mutable.asStateFlow()

    /** The turn the Stop button is for is still on: the hub's word, as the view model last heard it. */
    val running = MutableStateFlow(false)

    private var attempt = 0
    private var forcing = false
    private var wasRunning = running.value
    private var forceTimer: Job? = null

    init {
        // What the hub says of the session is what the notice goes by.
        scope.launch {
            running.collect { runningEffect() }
        }
    }

    /** Starts a stop: the notice is up at once. Does nothing while one is under way. */
    fun stop() {
        if (mutable.value.busy) return
        val asked = ++attempt
        forcing = false
        // A new stop is a new notice, though the last one was closed.
        mutable.value = mutable.value.copy(dismissed = false)
        publish(StopPhase.STOPPING)
        // Five seconds in, an agent still running is made to stop.
        forceTimer?.cancel()
        forceTimer = scope.launch {
            delay(STOP_FORCE_AFTER_MS)
            if (mutable.value.phase == StopPhase.STOPPING) beginForce(asked)
        }
        scope.launch {
            try {
                abort(sessionId)
                if (asked == attempt) onAborted()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                if (asked != attempt || mutable.value.phase != StopPhase.STOPPING) return@launch
                if (error is ApiError && error.code == "session_inactive") {
                    // The hub already calls the session inactive.
                    publish(StopPhase.STOPPED)
                } else {
                    // Nothing took the abort (no CLI socket in the session, or one that did not
                    // answer): ending the process is not to wait the five seconds for.
                    beginForce(asked)
                }
            }
        }
    }

    /** Ends the process now: from the notice while the agent is still running, or again after the hub could not. */
    fun force() {
        val phase = mutable.value.phase
        if (phase == null || phase == StopPhase.FORCING) return
        beginForce(attempt)
    }

    /** Closes the notice. The stop itself goes on. */
    fun dismiss() {
        mutable.value = mutable.value.copy(dismissed = true)
    }

    /** Have the hub end the session's process. The request's answer ends the stop, one way or the other. */
    private fun beginForce(asked: Int) {
        if (asked != attempt || forcing) return
        forcing = true
        publish(StopPhase.FORCING)
        scope.launch {
            // No answer in time is a failed stop: the request is left to end on its own.
            val result = try {
                withTimeoutOrNull(FORCE_STOP_DEADLINE_MS) { forceStop(sessionId, canKill()) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                null
            }
            if (asked != attempt) return@launch
            forcing = false
            publish(result?.let { PHASE_OF_OUTCOME.getValue(it.outcome) } ?: StopPhase.FAILED, result?.pausedTasks ?: 0)
        }
    }

    private fun publish(next: StopPhase?, pausedTasksNow: Int = 0) {
        mutable.value = StopProgress(phase = next, pausedTasks = pausedTasksNow, dismissed = mutable.value.dismissed)
        runningEffect()
    }

    /**
     * What the hub says of the session is what the notice goes by: read
     * whenever the turn is said to be on or off, and again whenever the stop
     * moves on. `wasRunning` is what the turn was at the last reading.
     */
    private fun runningEffect() {
        val phase = mutable.value.phase
        val running = running.value
        val wasRunning = wasRunning
        this.wasRunning = running
        if (phase == StopPhase.STOPPING) {
            if (!running) publish(StopPhase.STOPPED)
            return
        }
        if (phase == StopPhase.FAILED && !running) {
            // It stopped after all.
            publish(StopPhase.STOPPED)
            return
        }
        // From here: the stop is over and left rows waiting, and it is about whether the agent works again.
        if (!stopLeftRowsWaiting(phase) || wasRunning || !running) return
        if (phase == StopPhase.DETACHED) {
            // Not a new turn: the one that could not be stopped, back with its machine's answer.
            // The Stop button is back with it, and the notice stays its time to say what became of the stop.
            mutable.value = mutable.value.copy(over = true)
            return
        }
        // A notice of a session that has stopped is history once the agent works again.
        publish(null)
    }
}
