package app.hapi.companion.feature.settings

import app.hapi.data.api.isSessionRestartOwnerOnly
import app.hapi.data.api.isSessionRestartPollFatal
import app.hapi.data.api.isSessionRestartRunNotRunning
import app.hapi.data.api.sessionRestartRunInProgressId
import app.hapi.protocol.wire.SessionRestartAllRequest
import app.hapi.protocol.wire.SessionRestartCancelResponse
import app.hapi.protocol.wire.SessionRestartRun
import app.hapi.protocol.wire.SessionRestartRunResult
import app.hapi.protocol.wire.SessionRestartRunStarted
import app.hapi.protocol.wire.SessionRestartRunStates
import app.hapi.protocol.wire.SessionRestartStatuses
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * "Restart all sessions", from the click to the last session of the run — the
 * native twin of the web's `useSessionRestartAll` (`web/src/hooks/useSessionRestartAll.ts`).
 *
 * The hub carries the restarts out in its own process and this only asks how it
 * goes: one page's poll a second while its dialog is open, and nothing when it
 * is closed. The hub's run is its own and goes on either way.
 */

/** How often the run is asked about. One request a second while the page has the dialog open, and no more. */
const val SESSION_RESTART_POLL_MS: Long = 1_000L

/** How many times in a row a failed poll is tried again before the page stops asking. */
const val SESSION_RESTART_POLL_RETRIES: Int = 3

/**
 * Where the page is: nothing open ([IDLE]), asking ([CONFIRM]), the ask is on
 * its way ([STARTING]), a run is being watched ([RUNNING]), or it came to an
 * end ([DONE], [CANCELLED]).
 */
enum class RestartStage {
    IDLE,
    CONFIRM,
    STARTING,
    RUNNING,
    DONE,
    CANCELLED,
}

/** Why the page could not start, or could no longer watch, a run. */
enum class RestartFailure {
    /** The restart-all was refused (or answered nothing) and the confirm stands again. */
    START,

    /** A poll failed for good: the run goes on, this page just stopped asking. */
    WATCH,

    /** The cancel was refused in a way that is not "it ended already". */
    CANCEL,

    /** `403`: restarting every session is the hub owner's call — nothing is broken. */
    OWNER_ONLY,
}

/**
 * The page's state: what is open, the run as last seen (kept after it ends so
 * the page can say what came of it), the machines this ask is about, and why
 * nothing could be started or watched.
 */
data class RestartSessionsState(
    val stage: RestartStage = RestartStage.IDLE,
    val run: SessionRestartRun? = null,
    /** The machines this ask is about; null = every session the plan would restart. */
    val machineIds: List<String>? = null,
    val error: RestartFailure? = null,
    /** A cancel is on its way: the button says so and takes no second click. */
    val cancelling: Boolean = false,
) {
    /** The sessions of the run that failed: the only ones a retry names. */
    val failed: List<SessionRestartRunResult> get() = run?.failed ?: emptyList()

    /** The confirm is the page's surface (web `confirming`): asking, or the ask on its way. */
    val confirming: Boolean get() = stage == RestartStage.CONFIRM || stage == RestartStage.STARTING

    /** The progress surface is the page's own surface. */
    val showing: Boolean get() = stage != RestartStage.IDLE

    /** The run is over: the dialog says what came of it and offers a way out. */
    val watching: Boolean get() = stage == RestartStage.RUNNING
}

/** Transport seam over the restart endpoints (fake in JVM tests); a page restarts machines or sessions through a run. */
interface SessionRestartGateway {
    /** `POST /api/maintenance/sessions/restart-all` — 202, and the run to watch. */
    suspend fun runAll(request: SessionRestartAllRequest): SessionRestartRunStarted

    /** `GET /api/maintenance/sessions/restart-all` — the run of the moment, or null. */
    suspend fun currentRun(): SessionRestartRun?

    /** `GET /api/maintenance/sessions/restart-all/:runId` — the run as it stands. */
    suspend fun run(runId: String): SessionRestartRun

    /** `POST /api/maintenance/sessions/restart-all/:runId/cancel` — stops what has not started yet. */
    suspend fun cancelRun(runId: String): SessionRestartCancelResponse
}

/** The stage a run that is no longer running has come to (web `stageOf`). */
internal fun restartStageOf(run: SessionRestartRun?): RestartStage = when {
    run == null -> RestartStage.RUNNING
    run.state == SessionRestartRunStates.RUNNING -> RestartStage.RUNNING
    run.state == SessionRestartRunStates.CANCELLED -> RestartStage.CANCELLED
    else -> RestartStage.DONE
}

/**
 * The state machine of one "restart all sessions" ask.
 *
 * Everything the page does goes through here — ask, start, retry what failed,
 * cancel, dismiss — so the confirm and the progress dialog read one state and
 * cannot disagree. The machine is the only thing that polls: [watch] holds the
 * job, [cancel] and [dismiss] end it, and a page that leaves ends it too (its
 * view model's scope dies with it).
 */
class RestartSessionsMachine(
    private val gateway: SessionRestartGateway,
    private val scope: CoroutineScope,
    private val pollMs: Long = SESSION_RESTART_POLL_MS,
    private val pollRetries: Int = SESSION_RESTART_POLL_RETRIES,
) {
    private val mutableState = MutableStateFlow(RestartSessionsState())

    val state: StateFlow<RestartSessionsState> = mutableState.asStateFlow()

    /** What the operator asked to be restarted: everything, or only these machines. */
    private var machineIds: List<String>? = null

    private var watchJob: Job? = null

    /**
     * Opens the confirm, and picks up a run another page left going in this
     * namespace: that run is what this click would start, so its progress is
     * shown rather than a second confirm asking about the same thing.
     */
    fun ask(machines: List<String>? = null) {
        machineIds = machines?.takeIf { it.isNotEmpty() }
        stopWatching()
        mutableState.value = RestartSessionsState(stage = RestartStage.CONFIRM, machineIds = machineIds)
        scope.launch {
            val current = try {
                gateway.currentRun()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // The confirm stands on its own; a hub that cannot say falls back to the ask.
                null
            }
            // Only a confirm still open takes the run up: a click that came first already started one.
            if (current != null && current.isRunning && mutableState.value.stage == RestartStage.CONFIRM) {
                mutableState.value = mutableState.value.copy(stage = RestartStage.RUNNING)
                watch(current.runId)
            }
        }
    }

    /**
     * The page was entered: a run this namespace left going is one this page
     * keeps watching (web `ask`'s `getCurrentSessionRestartRun` on open). Does
     * nothing while a dialog of this page's own is up.
     */
    fun resumeCurrentRun() {
        if (mutableState.value.stage != RestartStage.IDLE) return
        scope.launch {
            val current = try {
                gateway.currentRun()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                null
            }
            if (current != null && current.isRunning && mutableState.value.stage == RestartStage.IDLE) {
                mutableState.value = mutableState.value.copy(stage = RestartStage.RUNNING)
                watch(current.runId)
            }
        }
    }

    /** Starts the run the confirm describes; a refusal is said where the confirm is, except "one is already running". */
    suspend fun start(includeBusy: Boolean = false) {
        mutableState.value = mutableState.value.copy(stage = RestartStage.STARTING, error = null)
        begin(machineIds = machineIds, sessionIds = null, includeBusy = includeBusy, refusalStage = RestartStage.CONFIRM)
    }

    /** Asks again for the failed sessions only — never for the ones that were merely left alone. */
    suspend fun retryFailed() {
        val failedIds = mutableState.value.failed.map { it.sessionId }
        if (failedIds.isEmpty()) return
        val keep = restartStageOf(mutableState.value.run)
        mutableState.value = mutableState.value.copy(stage = RestartStage.STARTING, error = null)
        begin(machineIds = machineIds, sessionIds = failedIds, includeBusy = false, refusalStage = keep)
    }

    /**
     * Stops the run from starting anything more: what is in flight finishes.
     * The watching ends with the click — what is left is one answer from the
     * hub, not another second of polls.
     */
    suspend fun cancel() {
        val runId = mutableState.value.run?.runId
        stopWatching()
        if (runId == null) {
            mutableState.value = mutableState.value.copy(stage = RestartStage.CANCELLED)
            return
        }
        mutableState.value = mutableState.value.copy(cancelling = true)
        try {
            gateway.cancelRun(runId)
            mutableState.value = mutableState.value.copy(stage = RestartStage.CANCELLED, cancelling = false)
        } catch (cancellation: CancellationException) {
            mutableState.value = mutableState.value.copy(cancelling = false)
            throw cancellation
        } catch (thrown: Exception) {
            // It came to an end between the click and the ask: read once where it came to, and say that instead.
            if (isSessionRestartRunNotRunning(thrown)) {
                val next = try {
                    gateway.run(runId)
                } catch (cancellation: CancellationException) {
                    mutableState.value = mutableState.value.copy(cancelling = false)
                    throw cancellation
                } catch (_: Exception) {
                    null
                }
                if (next != null) {
                    mutableState.value = mutableState.value.copy(
                        run = next,
                        stage = restartStageOf(next),
                        cancelling = false,
                    )
                    return
                }
            }
            mutableState.value = mutableState.value.copy(
                stage = RestartStage.CANCELLED,
                error = RestartFailure.CANCEL,
                cancelling = false,
            )
        }
    }

    /** Closes the dialog; the hub's run (if any) is its own and goes on. */
    fun dismiss() {
        stopWatching()
        machineIds = null
        mutableState.value = RestartSessionsState()
    }

    /** Ends the polling when the page that owns this machine goes away. */
    fun close() {
        stopWatching()
    }

    private suspend fun begin(
        machineIds: List<String>?,
        sessionIds: List<String>?,
        includeBusy: Boolean,
        refusalStage: RestartStage,
    ) {
        try {
            val started = gateway.runAll(
                SessionRestartAllRequest(
                    machineIds = machineIds,
                    sessionIds = sessionIds,
                    includeBusy = includeBusy,
                ),
            )
            mutableState.value = mutableState.value.copy(stage = RestartStage.RUNNING, run = null, error = null)
            watch(started.runId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (thrown: Exception) {
            // A run of this namespace is already going: take it up, it is what the click would have done.
            val runningId = sessionRestartRunInProgressId(thrown)
            if (runningId != null) {
                mutableState.value = mutableState.value.copy(stage = RestartStage.RUNNING, run = null, error = null)
                watch(runningId)
                return
            }
            mutableState.value = mutableState.value.copy(
                stage = refusalStage,
                error = if (isSessionRestartOwnerOnly(thrown)) RestartFailure.OWNER_ONLY else RestartFailure.START,
            )
        }
    }

    /** Polls one run until it ends, the page stops it, or the hub stops answering in a way asking again cannot fix. */
    private fun watch(runId: String) {
        stopWatching()
        if (runId.isEmpty()) return
        watchJob = scope.launch {
            var failures = 0
            while (isActive) {
                val next = try {
                    gateway.run(runId)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (thrown: Exception) {
                    // Signed out (401) or the hub cannot say what it is running (503): asking again asks the same.
                    if (isSessionRestartPollFatal(thrown)) {
                        mutableState.value = mutableState.value.copy(error = RestartFailure.WATCH)
                        return@launch
                    }
                    failures += 1
                    if (failures >= pollRetries) {
                        mutableState.value = mutableState.value.copy(error = RestartFailure.WATCH)
                        return@launch
                    }
                    delay(pollMs)
                    continue
                }
                failures = 0
                mutableState.value = mutableState.value.copy(run = next, stage = RestartStage.RUNNING)
                if (!next.isRunning) {
                    mutableState.value = mutableState.value.copy(stage = restartStageOf(next))
                    return@launch
                }
                delay(pollMs)
            }
        }
    }

    private fun stopWatching() {
        watchJob?.cancel()
        watchJob = null
    }
}

/** The statuses a run's row can carry, in the order a page may meet them (for tests and the word table). */
internal val RESTART_RUN_STATUSES: List<String> = listOf(
    SessionRestartStatuses.QUEUED,
    SessionRestartStatuses.ENDING,
    SessionRestartStatuses.RESUMING,
    SessionRestartStatuses.RESTARTED,
    SessionRestartStatuses.SKIPPED,
    SessionRestartStatuses.FAILED,
)
