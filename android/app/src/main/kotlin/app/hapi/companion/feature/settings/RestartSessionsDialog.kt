package app.hapi.companion.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import app.hapi.companion.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.hapi.companion.R
import app.hapi.companion.feature.newsession.WebCheckbox
import app.hapi.companion.ui.components.HapiAlertDialog
import app.hapi.companion.ui.components.HapiButton
import app.hapi.companion.ui.components.HapiButtonVariant
import app.hapi.companion.ui.components.HapiDialogDismissButton
import app.hapi.companion.ui.theme.HapiPalette
import app.hapi.companion.ui.theme.hapi
import app.hapi.companion.ui.theme.hapiTokens
import app.hapi.protocol.wire.SessionRestartRunResult
import app.hapi.protocol.wire.SessionRestartStaleJob
import kotlinx.coroutines.delay

/**
 * "Restart all sessions": one confirm that says what a run would actually do —
 * the hub's own plan, not the count of online sessions the page happens to hold
 * — and that a turn in flight can go with them, then the run itself, session by
 * session, until it ends — the native twin of
 * `web/src/components/settings/RestartSessionsDialog.tsx`.
 *
 * The hub does the restarting; this only asks how it goes and offers what a page
 * can do about it: cancel the rest, ask again for what failed, or — P6s — clear
 * a background-job record the restart would leave behind.
 */
@Composable
internal fun RestartSessionsDialog(
    state: RestartSessionsState,
    /**
     * How many sessions the page holds as online in this ask's scope — the
     * ceiling, not the number a run restarts. The confirm's number comes from
     * the hub's own plan ([RestartSessionsState.preview]); this one is what the
     * page can say when the plan could not be read.
     */
    onlineCount: Int,
    /** A machine's name, for the one reason that names a machine (`permission_needed`). */
    machineName: (String) -> String? = { null },
    /** A session's name for its row; the id's last eight characters when there is none. */
    sessionName: (String) -> String? = { null },
    onStart: (includeBusy: Boolean) -> Unit,
    onCancel: () -> Unit,
    onRetryFailed: () -> Unit,
    /** The page stopped asking and the operator asked it to pick the run up again (web `keepWatching`). */
    onResumeWatching: () -> Unit = {},
    /** Ticking the box changes what would be queued, so the plan is asked again with it (web `previewPlan`). */
    onPreviewPlan: (includeBusy: Boolean) -> Unit = {},
    /** Removes one stale background-job record the plan named (web `clearStaleMeter`). */
    onClearStaleMeter: (SessionRestartStaleJob) -> Unit = {},
    onDismiss: () -> Unit,
) {
    // Kept across asks, as the web's `useState` is: the operator's choice of a second ask is the first one's.
    var interruptBusy by remember { mutableStateOf(false) }

    if (state.confirming) {
        RestartConfirm(
            state = state,
            onlineCount = onlineCount,
            sessionName = sessionName,
            interruptBusy = interruptBusy,
            onInterruptBusyChange = { checked ->
                interruptBusy = checked
                // A number that does not move when the box does would be the wrong number for the ask that follows.
                onPreviewPlan(checked)
            },
            starting = state.stage == RestartStage.STARTING,
            ownerOnly = state.error == RestartFailure.OWNER_ONLY,
            // A start the hub refused says which refusal it was (409 run in progress, 503 switched off, …): the confirm
            // that asked is where it is read, and it is not a run that failed (2026-12-11 audit).
            refusal = state.refusal.takeIf { state.error != null && state.error != RestartFailure.OWNER_ONLY },
            onStart = { onStart(interruptBusy) },
            onClearStaleMeter = onClearStaleMeter,
            onDismiss = onDismiss,
        )
        return
    }
    if (!state.showing) return

    RestartProgress(
        state = state,
        sessionName = sessionName,
        machineName = machineName,
        onCancel = onCancel,
        onRetryFailed = onRetryFailed,
        onResumeWatching = onResumeWatching,
        onDismiss = onDismiss,
    )
}

/**
 * The confirm: what a run would restart and why the rest are left alone (the
 * hub's own plan), the tick that takes the ones with a turn in flight, the stale
 * background-job records the restart would not clear, and the way out.
 */
@Composable
private fun RestartConfirm(
    state: RestartSessionsState,
    onlineCount: Int,
    sessionName: (String) -> String?,
    interruptBusy: Boolean,
    onInterruptBusyChange: (Boolean) -> Unit,
    starting: Boolean,
    ownerOnly: Boolean,
    /** What the hub said when it refused the start; null when there is nothing to add to the confirm. */
    refusal: RestartRefusal? = null,
    onStart: () -> Unit,
    onClearStaleMeter: (SessionRestartStaleJob) -> Unit,
    onDismiss: () -> Unit,
) {
    // The hub's plan, when it answered: the numbers, the gates behind them, and the records it named. Without one the
    // confirm falls back to the count of online sessions the page holds and says it is estimating (web `preview`).
    val plan = state.preview
    val description = if (plan == null) {
        stringResource(R.string.restart_all_description, onlineCount)
    } else {
        stringResource(R.string.restart_all_plan_counts, plan.queued, onlineCount, plan.skipped)
    }
    val someMachine = stringResource(R.string.restart_all_plan_some_machine)
    val reasons = restartPlanReasons(plan?.byReason ?: emptyMap()).map { reason ->
        val words = if (reason.namesMachine) stringResource(reason.words, someMachine) else stringResource(reason.words)
        stringResource(R.string.restart_all_plan_reason_item, reason.count, words)
    }
    val staleJobs = plan?.staleJobsOrNull ?: 0
    HapiAlertDialog(
        onDismissRequest = { if (!starting) onDismiss() },
        title = { Text(stringResource(R.string.restart_all_title)) },
        text = { Text(description) },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = interruptBusy,
                            enabled = !starting,
                            role = Role.Checkbox,
                            onValueChange = onInterruptBusyChange,
                        )
                        .padding(vertical = 2.dp)
                        .testTag("restart-include-busy"),
                    verticalAlignment = Alignment.Top,
                ) {
                    WebCheckbox(interruptBusy, Modifier.padding(top = 2.dp))
                    Text(
                        text = stringResource(R.string.restart_all_interrupt_busy),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.hapiTokens.fg,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                if (reasons.isNotEmpty()) {
                    // The two or three gates that leave the most sessions alone: "11 of 82" without a reason reads as a bug.
                    Text(
                        text = stringResource(R.string.restart_all_plan_reasons, reasons.joinToString("; ")),
                        style = MaterialTheme.typography.bodySmall,
                        color = hintColor(),
                        modifier = Modifier.testTag("restart-plan-reasons"),
                    )
                }
                if (staleJobs > 0) {
                    // A queued session whose background-job meter still says `running` although its supervisor stopped
                    // reporting: a restart does not clear it, and a confirm that said nothing left the operator to find
                    // the chip still there afterwards (2026-12-11 audit, I-4).
                    Text(
                        text = stringResource(R.string.restart_all_plan_stale_jobs, staleJobs),
                        style = MaterialTheme.typography.bodySmall,
                        color = hintColor(),
                        modifier = Modifier.testTag("restart-plan-stale-jobs"),
                    )
                }
                if (state.staleMeters.isNotEmpty()) {
                    // The records behind that count, when the hub names them: each is a row the operator can remove
                    // here, because a restart will not.
                    Text(
                        text = stringResource(R.string.restart_all_stale_list),
                        style = MaterialTheme.typography.bodySmall,
                        color = hintColor(),
                        modifier = Modifier.testTag("restart-stale-list-title"),
                    )
                    state.staleMeters.forEach { meter ->
                        StaleMeterRow(
                            meter = meter,
                            name = sessionName(meter.sessionId) ?: meter.sessionId.takeLast(8),
                            clearing = state.clearingMeter == meter.sessionId,
                            enabled = state.clearingMeter == null && !starting,
                            onClear = { onClearStaleMeter(meter) },
                        )
                    }
                }
                state.meterClear?.let { clear ->
                    // Not a failure unless it says so: `changed` is the hub holding a different record now, and the
                    // plan has just been read again under this line.
                    Text(
                        text = stringResource(
                            restartMeterClearWords(clear),
                            sessionName(clear.sessionId) ?: clear.sessionId.takeLast(8),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (clear.outcome == RestartMeterOutcome.FAILED) errorColor() else hintColor(),
                        modifier = Modifier.testTag("restart-stale-result"),
                    )
                }
                if (ownerOnly) {
                    // `403`: nothing is broken — this account is not the hub's owner.
                    Text(
                        text = stringResource(R.string.machines_restart_owner_only),
                        style = MaterialTheme.typography.bodyMedium,
                        color = errorColor(),
                        modifier = Modifier.testTag("restart-owner-only"),
                    )
                } else if (refusal != null) {
                    // Any other refusal, in the operator's language and by the code the hub gave (`run_in_progress`,
                    // `restart_disabled`, `body_too_large`, …), with the status standing in for a code this version has
                    // not learned.
                    Text(
                        text = stringResource(restartFailureWords(RestartFailure.START, refusal)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = errorColor(),
                        modifier = Modifier.testTag("restart-start-error"),
                    )
                }
            }
        },
        confirmButton = {
            HapiButton(
                label = stringResource(
                    if (starting) R.string.restart_all_confirming else R.string.restart_all_confirm,
                ),
                onClick = onStart,
                enabled = !starting,
                variant = HapiButtonVariant.Destructive,
                modifier = Modifier.testTag("restart-confirm"),
            )
        },
        dismissButton = {
            HapiDialogDismissButton(
                label = stringResource(R.string.restart_all_cancel),
                enabled = !starting,
                onClick = onDismiss,
            )
        },
    )
}

/**
 * The run as it goes: one live line of progress (`polite`: it announces itself
 * without cutting off what a screen reader is saying), a row per session with
 * its state and the hub's reason, and what the page can still do — stop the
 * rest, ask again for what failed, or close.
 */
@Composable
private fun RestartProgress(
    state: RestartSessionsState,
    sessionName: (String) -> String?,
    machineName: (String) -> String?,
    onCancel: () -> Unit,
    onRetryFailed: () -> Unit,
    onResumeWatching: () -> Unit,
    onDismiss: () -> Unit,
) {
    val hint = MaterialTheme.hapi.hint
    // The countdown to the next attempt is read against a clock that moves a minute at a time — never a
    // second: the dialog already has the run's one-second poll for what it says, and a minute is what the
    // retry button counts in ([SESSION_RESTART_RETRY_TICK_MS]).
    val retryAt = state.retryAtMillis
    var retryNow by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(retryAt) {
        if (retryAt == null) return@LaunchedEffect
        while (true) {
            val left = retryAt - System.currentTimeMillis()
            if (left <= 0L) break
            delay(SESSION_RESTART_RETRY_TICK_MS)
            retryNow = System.currentTimeMillis()
        }
        retryNow = System.currentTimeMillis()
    }
    HapiAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.restart_all_progress_title)) },
        text = { ProgressLine(state, sessionName) },
        content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                (state.run?.results ?: emptyList()).forEach { result ->
                    RestartRow(
                        result = result,
                        name = sessionName(result.sessionId) ?: result.sessionId.take(8),
                        machineName = machineName,
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.stage == RestartStage.CANCELLED) {
                    Text(
                        text = stringResource(R.string.restart_all_cancelled_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = hint,
                        modifier = Modifier.padding(top = 8.dp).testTag("restart-cancelled-note"),
                    )
                }
                // The wait the retry button counts is said here, with the rest of what the dialog says of the run:
                // a footer row is the buttons' own, and a sentence that long there pushed them off the dialog.
                if (!state.watching && state.failed.isNotEmpty() && retryMinutesLeft(state.retryAtMillis, retryNow) != null) {
                    Text(
                        text = stringResource(R.string.restart_all_retry_window),
                        style = MaterialTheme.typography.bodySmall,
                        color = hint,
                        modifier = Modifier.padding(top = 8.dp).testTag("restart-retry-window"),
                    )
                }
                val error = state.error
                if (error != null && error != RestartFailure.OWNER_ONLY) {
                    // An error, not a state of the run: kept under the rows the failures are still in, and said by the
                    // refusal's code and then its status — a run this page lost track of is not a run that failed.
                    Text(
                        text = stringResource(restartFailureWords(error, state.refusal)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = errorColor(),
                        modifier = Modifier.padding(top = 8.dp).testTag("restart-error"),
                    )
                }
            }
        },
        footer = {
            if (state.watching && state.error != null) {
                // The page stopped asking, the hub did not stop working: the way back in is to ask again, not to cancel
                // a run the page can no longer see (web `keepWatching`).
                HapiDialogDismissButton(
                    label = stringResource(R.string.restart_all_keep_watching),
                    onClick = onResumeWatching,
                    modifier = Modifier.testTag("restart-keep-watching"),
                )
            } else if (state.watching) {
                HapiDialogDismissButton(
                    label = stringResource(
                        if (state.cancelling) R.string.restart_all_cancelling else R.string.restart_all_cancel,
                    ),
                    enabled = !state.cancelling,
                    onClick = onCancel,
                    modifier = Modifier.testTag("restart-cancel"),
                )
            }
            if (!state.watching && state.failed.isNotEmpty()) {
                // The hub restarts one session at most every 30 s, so a retry pressed inside that window is
                // refused for every row of it (`restart_too_soon`). Where the hub (or its window) named the
                // moment, the button says how long is left and waits; where nothing named one, it is the plain
                // retry — the words without a countdown rather than an invented one (P6r).
                val minutesLeft = retryMinutesLeft(state.retryAtMillis, retryNow)
                HapiButton(
                    label = if (minutesLeft != null) {
                        stringResource(R.string.restart_all_retry_in, minutesLeft)
                    } else {
                        stringResource(R.string.restart_all_retry_failed, state.failed.size)
                    },
                    onClick = onRetryFailed,
                    enabled = minutesLeft == null,
                    variant = HapiButtonVariant.Outline,
                    modifier = Modifier.testTag("restart-retry-failed"),
                )
            }
            if (!state.watching) {
                HapiDialogDismissButton(
                    label = stringResource(R.string.dialog_close),
                    onClick = onDismiss,
                    modifier = Modifier.testTag("restart-close"),
                )
            }
        },
    )
}

/** The dialog's one line of progress, in a polite live region (web `<span role="status" aria-live="polite">`). */
@Composable
private fun ProgressLine(state: RestartSessionsState, sessionName: (String) -> String?) {
    val text = when (val line = restartProgressLine(state.run)) {
        RestartProgressLine.Starting -> stringResource(R.string.restart_all_starting)
        is RestartProgressLine.Count -> stringResource(
            R.string.restart_all_progress_count,
            line.done,
            line.total,
        )
        is RestartProgressLine.Current -> stringResource(
            R.string.restart_all_progress,
            line.done,
            line.total,
            sessionName(line.sessionId) ?: line.sessionId.take(8),
        )
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.hapi.hint,
        modifier = Modifier
            .testTag("restart-progress")
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** One session of the run: its name, its state in words, and the hub's reason where there is one. */
@Composable
private fun RestartRow(
    result: SessionRestartRunResult,
    name: String,
    machineName: (String) -> String?,
) {
    val tone = restartRowTone(result)
    val color = when (tone) {
        RestartRowTone.FAILED -> errorColor()
        RestartRowTone.RESTARTED -> if (MaterialTheme.hapiTokens.isDark) {
            HapiPalette.emerald400
        } else {
            HapiPalette.emerald700
        }
        RestartRowTone.WORKING -> MaterialTheme.hapiTokens.fg
        RestartRowTone.SKIPPED -> MaterialTheme.hapi.hint
    }
    val detail = restartRowLine(result, machineName)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag("restart-session-row"),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.hapiTokens.fg,
                maxLines = 1,
            )
            if (detail != null) {
                Text(
                    text = when (detail) {
                        is RestartRowLine.Words -> {
                            val machine = detail.machine
                            if (machine != null) {
                                stringResource(detail.id, machine)
                            } else {
                                stringResource(detail.id)
                            }
                        }
                        is RestartRowLine.HubWords -> detail.text
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = color,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        val label = restartStatusLabel(result.status)
        if (label != null) {
            Text(
                text = stringResource(label),
                style = MaterialTheme.typography.bodySmall,
                color = color,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
}

@Composable
private fun errorColor(): Color =
    if (MaterialTheme.hapiTokens.isDark) HapiPalette.red400 else HapiPalette.red600

/** The colour of a sentence that is not an error: the plan's numbers, its reasons, and what a clear came to. */
@Composable
private fun hintColor(): Color = MaterialTheme.hapi.hint

/**
 * One stale background-job record the plan named, with the one button that
 * removes it: the name is in the button's own label, because a list of identical
 * "Clear the record" buttons tells a screen reader nothing about which one it is
 * on (web `staleJobs.clearFor`). One clear at a time — two in flight would both
 * re-read the plan, and the second read would answer the first click.
 */
@Composable
private fun StaleMeterRow(
    meter: SessionRestartStaleJob,
    name: String,
    clearing: Boolean,
    enabled: Boolean,
    onClear: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("restart-stale-row"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.hapiTokens.fg,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        HapiButton(
            label = stringResource(
                if (clearing) R.string.restart_all_stale_clearing else R.string.restart_all_stale_clear,
            ),
            onClick = onClear,
            enabled = enabled,
            variant = HapiButtonVariant.Outline,
            modifier = Modifier.testTag("restart-clear-stale-${meter.sessionId}"),
        )
    }
}

/**
 * How many minutes are left of the hub's window before the failed rows may be
 * asked again: null when nothing named a moment ([RestartSessionsState.retryAtMillis])
 * or the window has run out. Rounded up — 30 s left is "1 min", not "0".
 */
internal fun retryMinutesLeft(retryAtMillis: Long?, nowMs: Long): Long? {
    val at = retryAtMillis ?: return null
    val left = at - nowMs
    if (left <= 0L) return null
    return (left + 59_999L) / 60_000L
}
