package app.hapi.companion.feature.terminal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hapi.companion.R
import app.hapi.companion.ui.components.HapiAlertDialog
import app.hapi.companion.ui.components.HapiDialogConfirmButton
import app.hapi.companion.ui.components.HapiDialogDismissButton
import app.hapi.companion.ui.components.Text

/** The terminal can quote the active buffer (including scrollback) or a user-selected span. */
@Composable
internal fun TerminalDraftActions(
    snapshot: TerminalSnapshot,
    supported: Boolean,
    onAppendToComposer: (String) -> Unit,
) {
    // Freeze a frame during range selection; running output must not move a user's endpoints.
    var selectionBuffer by remember(supported) { mutableStateOf<String?>(null) }
    val available = supported && remember(snapshot) {
        snapshot.lines.any { line -> line.runs.any { it.text.isNotBlank() } }
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            onClick = {
                terminalBufferText(snapshot.lines).takeIf { it.isNotBlank() }?.let {
                    onAppendToComposer(formatTerminalDraft(it, selection = false))
                }
            },
            enabled = available,
            modifier = Modifier.weight(1f).testTag("terminal-quote-buffer"),
        ) { Text(stringResource(R.string.terminal_to_agent_buffer)) }
        OutlinedButton(
            onClick = { selectionBuffer = terminalBufferText(snapshot.lines).takeIf { it.isNotBlank() } },
            enabled = available,
            modifier = Modifier.weight(1f).testTag("terminal-quote-select"),
        ) { Text(stringResource(R.string.terminal_to_agent_selection)) }
    }
    selectionBuffer?.let { text ->
        var field by remember(text) { mutableStateOf(TextFieldValue(text)) }
        val selection = field.text.substring(field.selection.min, field.selection.max).trimEnd()
        HapiAlertDialog(
            onDismissRequest = { selectionBuffer = null },
            title = { Text(stringResource(R.string.terminal_to_agent_selection)) },
            text = {
                OutlinedTextField(
                    value = field,
                    onValueChange = { next -> if (next.text == text) field = next },
                    readOnly = true,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("terminal-quote-selection"),
                )
            },
            confirmButton = {
                HapiDialogConfirmButton(
                    label = stringResource(R.string.terminal_to_agent_selection),
                    modifier = Modifier.testTag("terminal-quote-confirm"),
                    enabled = selection.isNotBlank(),
                    onClick = {
                        selectionBuffer = null
                        onAppendToComposer(formatTerminalDraft(selection, selection = true))
                    },
                )
            },
            dismissButton = {
                HapiDialogDismissButton(label = stringResource(R.string.home_cancel), onClick = { selectionBuffer = null })
            },
        )
    }
}

/**
 * What a terminal copy action reads: the rows the reader has on screen right now, or everything
 * the buffer holds (scrollback + screen).
 */
internal enum class TerminalCopyTarget { VISIBLE, BUFFER }

/**
 * The text a copy action hands over, or null when there is nothing to copy.
 *
 * Both targets read the snapshot they are given — the frame is frozen the moment the action is
 * taken, so output that arrives while the copy runs cannot change what was copied. [VISIBLE] takes
 * whole logical lines: the window is widened to the lines it cuts through, because half of a wrapped
 * line is not something to paste anywhere.
 */
internal fun terminalCopyText(
    snapshot: TerminalSnapshot,
    target: TerminalCopyTarget,
    firstVisibleLine: Int,
    lastVisibleLine: Int,
): String? {
    val lines = snapshot.lines
    if (lines.isEmpty()) return null
    val text = when (target) {
        TerminalCopyTarget.BUFFER -> terminalBufferText(lines)
        TerminalCopyTarget.VISIBLE -> {
            val first = firstVisibleLine.coerceIn(0, lines.lastIndex)
            val last = lastVisibleLine.coerceIn(first, lines.lastIndex)
            var start = first
            while (start > 0 && lines[start].isWrapped) start--
            var end = last
            while (end + 1 < lines.size && lines[end + 1].isWrapped) end++
            terminalBufferText(lines.subList(start, end + 1))
        }
    }
    return text.takeIf { it.isNotBlank() }
}

/**
 * The terminal output's copy actions — "copy what I can see" and "copy the whole buffer" — the
 * app's stand-in for selecting text in the web's xterm canvas. Both write to the clipboard and
 * confirm with the long-press haptic the file menu's copy uses; the visible window is read when the
 * button is tapped, so scrolling between reading and tapping still copies what is on screen.
 */
@Composable
internal fun TerminalCopyActions(
    snapshot: TerminalSnapshot,
    visibleRange: () -> IntRange,
    modifier: Modifier = Modifier,
) {
    // Sync clipboard API is the deliberate choice (PathRow / FileActionsMenu precedent).
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current
    val enabled = snapshot.lines.any { line -> line.runs.any { it.text.isNotBlank() } }

    fun copy(target: TerminalCopyTarget) {
        val range = visibleRange()
        val text = terminalCopyText(snapshot, target, range.first, range.last) ?: return
        clipboard.setText(AnnotatedString(text))
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    Row(
        modifier = modifier.padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(
            onClick = { copy(TerminalCopyTarget.VISIBLE) },
            enabled = enabled,
            modifier = Modifier.weight(1f).testTag("terminal-copy-visible"),
        ) { Text(stringResource(R.string.terminal_copy_visible)) }
        TextButton(
            onClick = { copy(TerminalCopyTarget.BUFFER) },
            enabled = enabled,
            modifier = Modifier.weight(1f).testTag("terminal-copy-buffer"),
        ) { Text(stringResource(R.string.terminal_copy_buffer)) }
    }
}

/** Collapse visual rows; a wrap boundary is not a newline and keeps its trailing spaces. */
internal fun terminalBufferText(lines: List<TerminalSnapshotLine>): String {
    val logical = mutableListOf<StringBuilder>()
    lines.forEachIndexed { index, line ->
        if (!line.isWrapped || logical.isEmpty()) logical += StringBuilder()
        val current = logical.last()
        val rowStart = current.length
        line.runs.forEach { current.append(it.text) }
        if (lines.getOrNull(index + 1)?.isWrapped != true) {
            // xterm trimRight removes the final row's terminal spaces, not the spaces of an earlier wrap.
            while (current.length > rowStart && current.last() == ' ') current.setLength(current.length - 1)
        }
    }
    while (logical.lastOrNull()?.isBlank() == true) logical.removeAt(logical.lastIndex)
    return logical.joinToString("\n")
}

/** The exact Web draft block (headings are Web format literals, not translatable UI). */
internal fun formatTerminalDraft(text: String, selection: Boolean): String {
    var longest = 0
    var run = 0
    for (character in text) {
        run = if (character == '`') run + 1 else 0
        longest = maxOf(longest, run)
    }
    val fence = "`".repeat(maxOf(3, longest + 1))
    val label = if (selection) "Terminal selection" else "Terminal output"
    return "### $label\n\n${fence}text\n$text\n$fence"
}
