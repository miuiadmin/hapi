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
import androidx.compose.runtime.getValue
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

/**
 * "Restart all sessions": one confirm that says how many sessions it takes and
 * that a turn in flight can go with them, then the run itself, session by
 * session, until it ends — the native twin of
 * `web/src/components/settings/RestartSessionsDialog.tsx`.
 *
 * The hub does the restarting; this only asks how it goes and offers the two
 * things a page can do about it: cancel the rest, or ask again for what failed.
 */
@Composable
internal fun RestartSessionsDialog(
    state: RestartSessionsState,
    /** How many sessions this ask would restart: the page's online ones, or one machine's. */
    onlineCount: Int,
    /** A machine's name, for the one reason that names a machine (`permission_needed`). */
    machineName: (String) -> String? = { null },
    /** A session's name for its row; the id's first eight characters when there is none. */
    sessionName: (String) -> String? = { null },
    onStart: (includeBusy: Boolean) -> Unit,
    onCancel: () -> Unit,
    onRetryFailed: () -> Unit,
    /** The page stopped asking and the operator asked it to pick the run up again (web `keepWatching`). */
    onResumeWatching: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    // Kept across asks, as the web's `useState` is: the operator's choice of a second ask is the first one's.
    var interruptBusy by remember { mutableStateOf(false) }

    if (state.confirming) {
        RestartConfirm(
            onlineCount = onlineCount,
            interruptBusy = interruptBusy,
            onInterruptBusyChange = { interruptBusy = it },
            starting = state.stage == RestartStage.STARTING,
            ownerOnly = state.error == RestartFailure.OWNER_ONLY,
            // A start the hub refused says which refusal it was (409 run in progress, 503 switched off, …): the confirm
            // that asked is where it is read, and it is not a run that failed (2026-12-11 audit).
            refusal = state.refusal.takeIf { state.error != null && state.error != RestartFailure.OWNER_ONLY },
            onStart = { onStart(interruptBusy) },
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

/** The confirm: how many sessions, the tick that takes the ones with a turn in flight, and the way out. */
@Composable
private fun RestartConfirm(
    onlineCount: Int,
    interruptBusy: Boolean,
    onInterruptBusyChange: (Boolean) -> Unit,
    starting: Boolean,
    ownerOnly: Boolean,
    /** What the hub said when it refused the start; null when there is nothing to add to the confirm. */
    refusal: RestartRefusal? = null,
    onStart: () -> Unit,
    onDismiss: () -> Unit,
) {
    HapiAlertDialog(
        onDismissRequest = { if (!starting) onDismiss() },
        title = { Text(stringResource(R.string.restart_all_title)) },
        text = { Text(stringResource(R.string.restart_all_description, onlineCount)) },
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
                HapiButton(
                    label = stringResource(R.string.restart_all_retry_failed, state.failed.size),
                    onClick = onRetryFailed,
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
