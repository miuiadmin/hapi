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
import androidx.compose.ui.res.pluralStringResource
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
import app.hapi.companion.ui.components.HapiTextField
import app.hapi.companion.ui.theme.HapiPalette
import app.hapi.companion.ui.theme.HapiTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Session-op confirmation dialogs (B-M3ce), shared by the session-list sheet
 * and the chat top-bar overflow menu.
 */

/**
 * Rename prompt: prefilled text field, confirm disabled while blank (hub: 1–255 chars).
 *
 * When [onSuggestTitle] is present (hub capability `titleSuggestion`) an
 * extra Suggest button appears. It mirrors the web `RenameSessionDialog`
 * save semantics: an **unedited** generated title saves via
 * [onConfirmGenerated] (the hub summary), while anything typed or edited
 * saves via [onConfirm] (a plain rename).
 */
@Composable
fun RenameSessionDialog(
    initialName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    onSuggestTitle: (suspend () -> String)? = null,
    onConfirmGenerated: ((String) -> Unit)? = null,
) {
    var name by remember { mutableStateOf(initialName) }
    // Web's draftSource: 'manual' | 'generated'. Typing flips generated → manual,
    // so an edited suggestion saves as a rename, an untouched one as the summary.
    var generatedDraft by remember { mutableStateOf(false) }
    var generating by remember { mutableStateOf(false) }
    var suggestFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun submit() {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        // Unedited manual no-op: the web closes without a request.
        if (!generatedDraft && trimmed == initialName.trim()) {
            onDismiss()
            return
        }
        if (generatedDraft && onConfirmGenerated != null) {
            onConfirmGenerated(trimmed)
        } else {
            onConfirm(trimmed)
        }
        // The caller closes the dialog after wiring its action.
        onDismiss()
    }

    HapiAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sessions_rename_title)) },
        text = {
            // The web's form is `mt-4`: 16px under the title (10px more than the slot's 6).
            Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // The web's form field: 16px of text in a 46px box, a ring in the button color while it has the focus.
                HapiTextField(
                    value = name,
                    onValueChange = {
                        name = it.take(255)
                        generatedDraft = false
                        suggestFailed = false
                    },
                    enabled = !generating,
                    placeholder = stringResource(R.string.sessions_rename_placeholder),
                    label = stringResource(R.string.sessions_rename_title),
                    tag = "rename-session-field",
                    onDone = { submit() },
                    onEscape = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    maxLength = 255,
                    autoFocus = true,
                )
                if (suggestFailed) {
                    Text(
                        text = stringResource(R.string.sessions_rename_suggest_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = HapiPalette.red500,
                    )
                }
            }
        },
        confirmButton = {},
        // The web's footer: Cancel at the start of the row; Suggest (outlined) and Save at its end.
        footer = {
            // The start of the row: the button takes what its label needs, inside the free space.
            Box(Modifier.weight(1f)) {
                HapiDialogDismissButton(stringResource(R.string.sessions_cancel), onClick = onDismiss, enabled = !generating)
            }
            if (onSuggestTitle != null) {
                HapiButton(
                    label = stringResource(if (generating) R.string.sessions_rename_suggesting else R.string.sessions_rename_suggest),
                    onClick = {
                        scope.launch {
                            generating = true
                            suggestFailed = false
                            try {
                                val suggested = onSuggestTitle().trim()
                                if (suggested.isEmpty()) {
                                    suggestFailed = true
                                } else {
                                    name = suggested.take(255)
                                    generatedDraft = true
                                }
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (failure: Exception) {
                                suggestFailed = true
                            } finally {
                                generating = false
                            }
                        }
                    },
                    enabled = !generating,
                    variant = HapiButtonVariant.Outline,
                )
            }
            HapiDialogConfirmButton(
                stringResource(if (generating) R.string.sessions_rename_suggesting else R.string.sessions_action_rename_save),
                onClick = { submit() },
                enabled = name.isNotBlank() && !generating,
            )
        },
    )
}

/**
 * Delete confirmation — destructive and irreversible on the hub.
 *
 * Web `SessionHeader`: when the session holds scratchlist entries the
 * description additionally warns that deleting it cascades to them
 * ("This will also delete N scratchlist entries." — attachment-only entries
 * count too); at [scratchlistCount] 0 (or no wired store) the base copy alone
 * shows, with no scratchlist mention. Only the chat screen (web: the session
 * detail header) passes a count — the list-page delete stays bare, as on web.
 */
@Composable
fun DeleteSessionDialog(
    sessionTitle: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    scratchlistCount: Int = 0,
) {
    HapiAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sessions_delete_title)) },
        text = {
            val base = stringResource(R.string.sessions_delete_message, sessionTitle)
            // The web's description sits 8px under the title and reads from the left.
            Box(Modifier.padding(top = 8.dp)) {
                Text(
                    text = if (scratchlistCount > 0) {
                        "$base " + pluralStringResource(
                            R.plurals.sessions_delete_scratchlist_entries,
                            scratchlistCount,
                            scratchlistCount,
                        )
                    } else {
                        base
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Start),
                )
            }
        },
        confirmButton = {
            HapiDialogConfirmButton(stringResource(R.string.sessions_action_delete), onClick = onConfirm, variant = HapiButtonVariant.Destructive)
        },
        dismissButton = {
            HapiDialogDismissButton(stringResource(R.string.sessions_cancel), onClick = onDismiss)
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
