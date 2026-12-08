package app.hapi.companion.feature.sessions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import app.hapi.companion.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.hapi.companion.R
import app.hapi.companion.ui.components.HapiAlertDialog
import app.hapi.companion.ui.components.HapiButton
import app.hapi.companion.ui.components.HapiButtonVariant
import app.hapi.companion.ui.components.HapiDialogConfirmButton
import app.hapi.companion.ui.components.HapiDialogDismissButton
import app.hapi.companion.ui.components.HapiDialogError
import app.hapi.companion.ui.components.HapiTextField
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.data.api.isAttachedJobDeleteConflict
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Session-op confirmation dialogs (B-M3ce), shared by the session-list sheet
 * and the chat top-bar overflow menu. The rename and delete dialogs wait for
 * the answer of what they asked (web `RenameSessionDialog`,
 * `DeleteSessionDialog`): the button says the request is on its way, a
 * refusal is said inside the dialog, and it closes only when the hub did it.
 */

/** What the rename dialog could not do, and the web's one sentence for it. */
private enum class RenameFailure(val words: Int) {
    /** The hub refused the save (`dialog.rename.error`). */
    Save(R.string.sessions_rename_error),

    /** No title came back (`dialog.rename.generateError`). */
    Generate(R.string.sessions_rename_suggest_error),
}

/**
 * Rename prompt (web `RenameSessionDialog`): the name in a field, and a
 * footer with Cancel at the start of the row and Save at its end — with
 * "Generate" (outlined) before Save when the hub suggests titles (capability
 * `titleSuggestion`).
 *
 * It mirrors the web's save semantics: an **unedited** generated title saves
 * via [onConfirmGenerated] (the hub summary), while anything typed or edited
 * saves via [onConfirm] (a plain rename); an untouched name closes without a
 * request.
 *
 * The dialog waits for the hub's answer (web `isPending`): while a save or a
 * generation is on its way Cancel is disabled, and Save reads "Saving…"
 * (the web's `isPending` is true for the suggestion's request as well). What
 * failed is said in the red block under the field — one sentence for a save
 * the hub refused (`dialog.rename.error`), one for a generation
 * (`dialog.rename.generateError`) — and the dialog stays, asking again. The
 * close button, back and a touch outside still close it, as on the web; of a
 * request that fails after that nothing is said, as on the web.
 */
@Composable
fun RenameSessionDialog(
    initialName: String,
    /** Saves; throws when the hub refused (web `onRename` / `onUpdateSummary`). */
    onConfirm: suspend (String) -> Unit,
    onDismiss: () -> Unit,
    onSuggestTitle: (suspend () -> String)? = null,
    onConfirmGenerated: (suspend (String) -> Unit)? = null,
) {
    var name by remember { mutableStateOf(initialName) }
    // Web's draftSource: 'manual' | 'generated'. Typing flips generated → manual,
    // so an edited suggestion saves as a rename, an untouched one as the summary.
    var generatedDraft by remember { mutableStateOf(false) }
    var generating by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<RenameFailure?>(null) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val busy = generating || saving

    // The web's field is disabled from the moment the form is asked to work, so it loses the focus
    // (and the phone its keyboard): the ring and the caret go, and what failed is not behind the keys.
    fun leaveTheField() = focus.clearFocus()

    fun submit() {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || busy) return
        // Unedited manual no-op: the web closes without a request.
        if (!generatedDraft && trimmed == initialName.trim()) {
            onDismiss()
            return
        }
        leaveTheField()
        scope.launch {
            saving = true
            failure = null
            try {
                if (generatedDraft && onConfirmGenerated != null) {
                    onConfirmGenerated(trimmed)
                } else {
                    onConfirm(trimmed)
                }
                // Saved: the dialog goes, once the caller's action has run to its answer.
                onDismiss()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (refusal: Exception) {
                // Whatever the hub said of it, the web's is one sentence.
                failure = RenameFailure.Save
            } finally {
                saving = false
            }
        }
    }

    HapiAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sessions_rename_title)) },
        text = {
            // The web's form is `mt-4` — 16px under the title (10px more than the slot's 6) —
            // and its parts 16px apart (`gap-4`): the field, what failed, then the footer.
            Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                // The web's form field: 16px of text in a 46px box, a ring in the button color while it has the focus.
                HapiTextField(
                    value = name,
                    onValueChange = {
                        name = it.take(255)
                        generatedDraft = false
                    },
                    enabled = !busy,
                    placeholder = stringResource(R.string.sessions_rename_placeholder),
                    label = stringResource(R.string.sessions_rename_title),
                    tag = "rename-session-field",
                    onDone = { submit() },
                    onEscape = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    maxLength = 255,
                    autoFocus = true,
                )
                failure?.let { HapiDialogError(stringResource(it.words)) }
            }
        },
        confirmButton = {},
        // The web's footer: Cancel at the start of the row; Generate (outlined) and Save at its end.
        footer = {
            // The start of the row: the button takes what its label needs, inside the free space.
            Box(Modifier.weight(1f)) {
                HapiDialogDismissButton(stringResource(R.string.sessions_cancel), onClick = onDismiss, enabled = !busy)
            }
            if (onSuggestTitle != null) {
                HapiButton(
                    label = stringResource(if (generating) R.string.sessions_rename_suggesting else R.string.sessions_rename_suggest),
                    onClick = {
                        if (busy) return@HapiButton
                        leaveTheField()
                        scope.launch {
                            generating = true
                            failure = null
                            try {
                                val suggested = onSuggestTitle().trim()
                                if (suggested.isEmpty()) {
                                    failure = RenameFailure.Generate
                                } else {
                                    name = suggested.take(255)
                                    generatedDraft = true
                                }
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (refusal: Exception) {
                                failure = RenameFailure.Generate
                            } finally {
                                generating = false
                            }
                        }
                    },
                    enabled = !busy,
                    variant = HapiButtonVariant.Outline,
                )
            }
            HapiDialogConfirmButton(
                stringResource(if (saving) R.string.sessions_rename_saving else R.string.sessions_action_rename_save),
                onClick = { submit() },
                enabled = name.isNotBlank() && !busy,
            )
        },
    )
}

/**
 * Web `ArchiveSessionDialog`: ask before taking the conversation away, then
 * wait for both the session request and any linked bot archive. Losing the
 * connection is progress, not the hub's confirmation that cleanup finished.
 */
@Composable
internal fun ArchiveSessionDialog(
    sessionTitle: String,
    active: Boolean,
    botName: String?,
    /** Runs in the ViewModel's scope and reports a session failure to the app's failure dialog. */
    onConfirm: suspend () -> Unit,
    onDismiss: () -> Unit,
) {
    var pending by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val cleaning = pending && !active
    HapiAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sessions_archive_title)) },
        text = {
            val description = when {
                cleaning -> stringResource(R.string.sessions_archive_cleaning_message)
                pending -> stringResource(R.string.sessions_archive_pending_message)
                else -> {
                    val asking = stringResource(R.string.sessions_archive_message, sessionTitle)
                    if (botName != null) "$asking " + stringResource(R.string.sessions_bot_home_archive_warning, botName)
                    else asking
                }
            }
            Box(Modifier.padding(top = 8.dp)) {
                Text(description, style = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Start))
            }
        },
        confirmButton = {
            HapiDialogConfirmButton(
                label = stringResource(
                    when {
                        cleaning -> R.string.sessions_archive_cleaning
                        pending -> R.string.sessions_archive_pending
                        else -> R.string.sessions_action_archive
                    },
                ),
                onClick = {
                    if (pending) return@HapiDialogConfirmButton
                    pending = true
                    scope.launch {
                        try {
                            onConfirm()
                            onDismiss()
                        } finally {
                            pending = false
                        }
                    }
                },
                enabled = !pending,
                variant = HapiButtonVariant.Destructive,
            )
        },
        dismissButton = {
            HapiDialogDismissButton(
                label = stringResource(if (pending) R.string.dialog_close else R.string.sessions_cancel),
                onClick = onDismiss,
            )
        },
    )
}

/**
 * Delete confirmation — destructive and irreversible on the hub.
 *
 * Web `SessionHeader` also warns about the scratchlist entries that will go
 * with the session. Both the header and the list warn about a running attached
 * job before allowing a confirm to clear it; bot ownership is mentioned last.
 *
 * While the request runs, Delete reads “Deleting…” and both buttons are
 * disabled. An error appears below the description and leaves the dialog open
 * for another confirmation. The close button, back and a touch outside still
 * dismiss it, as on the web.
 */
@Composable
fun DeleteSessionDialog(
    sessionTitle: String,
    /** Deletes; throws when the hub refused (web `DeleteSessionDialog`'s `onConfirm`). */
    onConfirm: suspend () -> Unit,
    onDismiss: () -> Unit,
    scratchlistCount: Int = 0,
    botName: String? = null,
    hasRunningAttachedJob: Boolean = false,
) {
    var pending by remember { mutableStateOf(false) }
    var refusal by remember { mutableStateOf<DialogRefusal?>(null) }
    val scope = rememberCoroutineScope()
    val said = refusal
    HapiAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sessions_delete_title)) },
        text = {
            val base = stringResource(R.string.sessions_delete_message, sessionTitle)
            // Web uses the singular sentence for exactly one entry, even in Russian.
            val scratchlistWarning = when {
                scratchlistCount == 1 -> stringResource(R.string.sessions_delete_scratchlist_one)
                scratchlistCount > 1 -> stringResource(R.string.sessions_delete_scratchlist_other, scratchlistCount.toString())
                else -> null
            }
            val jobWarning = if (hasRunningAttachedJob) stringResource(R.string.sessions_delete_attached_job) else null
            val botWarning = botName?.let { stringResource(R.string.sessions_bot_home_delete_warning, it) }
            // The web's description sits 8px under the title and reads from the left.
            Box(Modifier.padding(top = 8.dp)) {
                Text(
                    text = listOfNotNull(base, scratchlistWarning, jobWarning, botWarning).joinToString(" "),
                    style = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Start),
                )
            }
        },
        // The web's `mt-3`: what the dialog says of a refusal, 12px under its description
        // (the slot's own 12; the buttons follow 16px under, as ever).
        content = if (said == null) {
            null
        } else {
            { HapiDialogError(said.words()) }
        },
        confirmButton = {
            HapiDialogConfirmButton(
                // Web: `isPending ? 'dialog.delete.confirming' : 'dialog.delete.confirm'`.
                stringResource(if (pending) R.string.sessions_delete_pending else R.string.sessions_action_delete),
                onClick = {
                    if (pending) return@HapiDialogConfirmButton
                    pending = true
                    refusal = null
                    scope.launch {
                        try {
                            onConfirm()
                            // Deleted: the dialog goes.
                            onDismiss()
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (error: Exception) {
                            // Both Web entry points format the conflict before it reaches the
                            // confirm dialog, even when the 409 includes the job's label.
                            refusal = if (isAttachedJobDeleteConflict(error)) {
                                DialogRefusal.AttachedJobConflict
                            } else {
                                deleteRefusal(error)
                            }
                        } finally {
                            pending = false
                        }
                    }
                },
                enabled = !pending,
                variant = HapiButtonVariant.Destructive,
            )
        },
        dismissButton = {
            HapiDialogDismissButton(stringResource(R.string.sessions_cancel), onClick = onDismiss, enabled = !pending)
        },
    )
}

/**
 * Mark-all-read confirmation — local device state, but irreversible in the
 * "unread markers are gone" sense, so it shares the confirm-dialog pattern
 * with the destructive ops (web parity).
 */
@Composable
fun MarkAllReadDialog(
    count: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    HapiAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sessions_mark_all_read_title)) },
        text = {
            Text(stringResource(R.string.sessions_mark_all_read_description, count))
        },
        // The web's plain confirm dialog: both buttons secondary.
        confirmButton = {
            HapiDialogConfirmButton(stringResource(R.string.sessions_mark_all_read_confirm), onClick = onConfirm, variant = HapiButtonVariant.Secondary)
        },
        dismissButton = {
            HapiDialogDismissButton(stringResource(R.string.sessions_cancel), onClick = onDismiss)
        },
    )
}

// -------------------------------------------------------------- previews --

@Preview
@Composable
private fun RenameSessionDialogPreview() {
    HapiTheme {
        RenameSessionDialog(initialName = "Fixture sweep", onConfirm = {}, onDismiss = {})
    }
}

@Preview
@Composable
private fun RenameSessionDialogRefusedPreview() {
    HapiTheme {
        RenameSessionDialog(
            initialName = "Fixture sweep",
            onConfirm = { throw IllegalStateException("refused") },
            onDismiss = {},
            onSuggestTitle = { "A swept fixture" },
        )
    }
}

@Preview
@Composable
private fun DeleteSessionDialogPreview() {
    HapiTheme {
        DeleteSessionDialog(sessionTitle = "Fixture sweep", onConfirm = {}, onDismiss = {})
    }
}

@Preview
@Composable
private fun DeleteSessionDialogWithScratchlistPreview() {
    HapiTheme {
        DeleteSessionDialog(sessionTitle = "Fixture sweep", scratchlistCount = 3, onConfirm = {}, onDismiss = {})
    }
}

@Preview
@Composable
private fun MarkAllReadDialogPreview() {
    HapiTheme {
        MarkAllReadDialog(count = 3, onConfirm = {}, onDismiss = {})
    }
}
