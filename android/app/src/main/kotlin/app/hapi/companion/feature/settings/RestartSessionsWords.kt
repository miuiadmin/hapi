package app.hapi.companion.feature.settings

import androidx.annotation.StringRes
import app.hapi.companion.R
import app.hapi.protocol.wire.SessionRestartCodes
import app.hapi.protocol.wire.SessionRestartRun
import app.hapi.protocol.wire.SessionRestartRunResult
import app.hapi.protocol.wire.SessionRestartStatuses

/**
 * What the restart dialog says of a run, in the operator's language — the
 * native twin of `RestartSessionsDialog.tsx`'s `SKIP_WORDS` /
 * `restartResultWords` / `statusClass`.
 *
 * The hub's `code` is what a page can say in its own language; its `reason` is
 * its own sentence, shown only where this version has no words for the code
 * (a made-up reason would be worse than the hub's own).
 */

/** One row's line under its session's name. */
sealed interface RestartRowLine {
    /** A sentence of this app's own ([id]); [machine] fills the one code that names a machine. */
    data class Words(@StringRes val id: Int, val machine: String? = null) : RestartRowLine

    /** The hub's own words for a code this version has no translation of. */
    data class HubWords(val text: String) : RestartRowLine
}

/** How a row reads: a failure, a restart that happened, the session being worked on, or a skip. */
enum class RestartRowTone { FAILED, RESTARTED, WORKING, SKIPPED }

/** The 20 reasons the hub's plan leaves a session alone, each with the words this app has for it. */
internal val RESTART_SKIP_WORDS: Map<String, Int> = linkedMapOf(
    "archived" to R.string.restart_all_skip_archived,
    "busy_turn" to R.string.restart_all_skip_busy_turn,
    "machine_offline" to R.string.restart_all_skip_machine_offline,
    "not_dsh" to R.string.restart_all_skip_not_dsh,
    "not_runner_started" to R.string.restart_all_skip_not_runner_started,
    "not_running" to R.string.restart_all_skip_not_running,
    "runner_not_on_installed_build" to R.string.restart_all_skip_runner_not_on_installed_build,
    "session_job_running" to R.string.restart_all_skip_session_job_running,
    "stop_in_flight" to R.string.restart_all_skip_stop_in_flight,
    "pty" to R.string.restart_all_skip_pty,
    "shared_process" to R.string.restart_all_skip_shared_process,
    "no_resume_target" to R.string.restart_all_skip_no_resume_target,
    "agent_request_pending" to R.string.restart_all_skip_agent_request_pending,
    "derived_tool_work" to R.string.restart_all_skip_derived_tool_work,
    "history_action_in_flight" to R.string.restart_all_skip_history_action_in_flight,
    "archived_fork_pending" to R.string.restart_all_skip_archived_fork_pending,
    "opencode_rewind_pending" to R.string.restart_all_skip_opencode_rewind_pending,
    "runner_build_changed" to R.string.restart_all_skip_runner_build_changed,
    "over_cap" to R.string.restart_all_skip_over_cap,
    "not_idle" to R.string.restart_all_skip_not_idle,
)

/**
 * What a row of the run says under its session's name: why it was left alone,
 * or what went wrong — or null where there is nothing more to say than the
 * status itself.
 *
 * `permission_needed` is not a failure and is not said as one: nothing is
 * broken; that machine has not been told yet that the hub may touch the
 * session's files, and one allowed window on it settles that for all of them.
 */
internal fun restartRowLine(
    result: SessionRestartRunResult,
    machineName: (String) -> String? = { null },
): RestartRowLine? {
    val gate = result.gate
    if (gate == SessionRestartCodes.PERMISSION_NEEDED) {
        return RestartRowLine.Words(
            R.string.restart_all_skip_permission_needed,
            machine = machineName(result.machineId) ?: result.machineId,
        )
    }
    val hubWords = result.reason?.takeIf { it.isNotEmpty() } ?: result.code?.takeIf { it.isNotEmpty() }
    return when (result.status) {
        SessionRestartStatuses.SKIPPED -> {
            RESTART_SKIP_WORDS[gate]?.let { RestartRowLine.Words(it) }
                ?: hubWords?.let(RestartRowLine::HubWords)
                ?: RestartRowLine.Words(R.string.restart_all_skip_other)
        }
        SessionRestartStatuses.FAILED -> hubWords?.let(RestartRowLine::HubWords)
        else -> null
    }
}

/** The status of a row in words; null for a status this version has no label for. */
@StringRes
internal fun restartStatusLabel(status: String): Int? = when (status) {
    SessionRestartStatuses.QUEUED -> R.string.restart_all_status_queued
    SessionRestartStatuses.ENDING -> R.string.restart_all_status_ending
    SessionRestartStatuses.RESUMING -> R.string.restart_all_status_resuming
    SessionRestartStatuses.RESTARTED -> R.string.restart_all_status_restarted
    SessionRestartStatuses.SKIPPED -> R.string.restart_all_status_skipped
    SessionRestartStatuses.FAILED -> R.string.restart_all_status_failed
    else -> null
}

/**
 * How a row is coloured: a failure in the red of a tool that failed, a
 * restart that happened in green, the session being ended or opened again in
 * the foreground, everything else (skips, `over_cap` included) in the hint
 * colour — a session left alone is not an error.
 */
internal fun restartRowTone(result: SessionRestartRunResult): RestartRowTone = when {
    result.gate == SessionRestartCodes.PERMISSION_NEEDED -> RestartRowTone.SKIPPED
    result.status == SessionRestartStatuses.FAILED -> RestartRowTone.FAILED
    result.status == SessionRestartStatuses.RESTARTED -> RestartRowTone.RESTARTED
    result.status == SessionRestartStatuses.ENDING || result.status == SessionRestartStatuses.RESUMING -> RestartRowTone.WORKING
    else -> RestartRowTone.SKIPPED
}

/** The dialog's one line of progress: it is starting, how far it is, and which session it is on. */
sealed interface RestartProgressLine {
    /** No run has been read yet: the ask is on its way. */
    data object Starting : RestartProgressLine

    /** `done/total`, with the session whose process is being ended or opened again named. */
    data class Current(val done: Int, val total: Int, val sessionId: String) : RestartProgressLine

    /** `done/total`, between two sessions. */
    data class Count(val done: Int, val total: Int) : RestartProgressLine
}

/** What the dialog's live region says (web `progressLine`). */
internal fun restartProgressLine(run: SessionRestartRun?): RestartProgressLine {
    if (run == null) return RestartProgressLine.Starting
    val current = run.current ?: return RestartProgressLine.Count(run.done, run.total)
    return RestartProgressLine.Current(run.done, run.total, current.sessionId)
}
