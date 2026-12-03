package app.hapi.companion.feature.chat.blocks

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import app.hapi.companion.ui.components.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.hapi.companion.ui.components.HapiIcons
import app.hapi.companion.R
import app.hapi.companion.feature.chat.LocalChatInspection
import app.hapi.companion.feature.chat.LocalChatInteractions
import app.hapi.companion.feature.chat.PermissionAction
import app.hapi.companion.feature.chat.PermissionRowOverride
import app.hapi.companion.feature.sessions.words
import app.hapi.companion.ui.theme.HapiPalette
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.companion.ui.theme.HapiTypography
import app.hapi.companion.ui.theme.hapi
import app.hapi.protocol.chat.ChatToolCall
import app.hapi.protocol.chat.ToolCallBlock
import app.hapi.protocol.chat.ToolPermission
import app.hapi.protocol.chat.isRequestUserInputToolName
import app.hapi.protocol.wire.HapiJson

/**
 * Questions are conversations, not permission approvals (iOS
 * `QuestionToolCard` twin). Pending questions own one inline step; settled
 * records collapse to a summary that opens the read-only inspector.
 */
@Composable
internal fun QuestionToolCard(block: ToolCallBlock, modifier: Modifier = Modifier) {
    val tool = block.tool
    val interactions = LocalChatInteractions.current
    val inspection = LocalChatInspection.current
    val details = remember(tool) { questionToolDetails(tool) }
    val permission = tool.permission
    val override = permission?.let { interactions?.permissionOverrides?.get(it.id) }
    val state = QuestionCardState.of(tool, details, override)
    Surface(
        shape = RoundedCornerShape(20.dp),
        // The tool card's own surface (web `--app-tool-card-bg`, `rounded-[20px]`).
        color = MaterialTheme.hapi.cardSurface,
        modifier = modifier.fillMaxWidth(),
    ) {
        if ((state == QuestionCardState.Answering || state == QuestionCardState.Submitting) && permission != null) {
            QuestionAnswerFormView(
                tool = tool,
                requestId = permission.id,
                enabled = interactions != null,
                submitting = state == QuestionCardState.Submitting,
                // An answer the hub did not take is said in the form, as on the web's question footers.
                refusal = (override as? PermissionRowOverride.Failed)?.refusal?.words(fallback = R.string.chat_notice_request_failed),
                openDetails = inspection?.let { { it.openTool(block.id) } },
                onSubmit = { action -> interactions?.resolvePermission?.invoke(permission.id, action) },
            )
        } else {
            QuestionSummary(tool, details, state, onClick = { inspection?.openTool(block.id) })
        }
    }
}

/**
 * A settled question (and one being answered on another screen): the web's
 * tool card header — the question's own header for a title (`questionToolPresentation`),
 * the question itself under it once the card is closed — over the answers.
 */
@Composable
private fun QuestionSummary(tool: ChatToolCall, details: QuestionToolDetails, state: QuestionCardState, onClick: () -> Unit) {
    val otherLabel = stringResource(R.string.chat_perm_none_of_the_above)
    val emptyLabel = stringResource(R.string.chat_empty_snippet)
    // While the answer form is open the card body shows the question text, so
    // the header does not repeat it (web `questionToolPresentation`, whose
    // "pending" is a permission awaiting a decision). A question whose turn is
    // still pending with no form to fill in reads its text under the header.
    val awaiting = state == QuestionCardState.Answering || state == QuestionCardState.Submitting
    val first = details.questions.firstOrNull()
    val count = details.questions.size
    val question = first?.question?.trim().orEmpty()
    val header = first?.header?.trim().orEmpty()
    // Codex's `request_user_input` names a settled card by its question when
    // the request carries no header (web: "otherwise always read 'Question'
    // and hide the question text").
    val requestInput = isRequestUserInputToolName(toolPresentationName(tool.name))
    val title = when {
        count > 1 -> stringResource(R.string.tool_questions, count)
        awaiting && requestInput -> stringResource(R.string.tool_question)
        header.isNotEmpty() -> header
        requestInput && question.isNotEmpty() -> question.take(120)
        else -> stringResource(R.string.tool_question)
    }
    // web `ToolCard.tsx`: `presentation.subtitle ?? tool.description`.
    val subtitle = when {
        awaiting -> null
        count > 1 && question.isNotEmpty() -> stringResource(R.string.tool_questions_more, question.take(100), count - 1)
        question.isNotEmpty() -> question.take(120)
        else -> null
    } ?: tool.description?.trim()?.takeIf { it.isNotEmpty() }

    Column(Modifier.fillMaxWidth()) {
        ToolSummaryLayout(
            icon = HapiIcons.ToolQuestion,
            title = title,
            subtitle = subtitle,
            onClick = onClick,
        ) {
            ToolTiming(tool)
            ToolStatusIndicator(tool.state)
        }
        // The answers; a question's own line only when there are several. A
        // question nothing has answered yet (the web's closed pending card)
        // leaves the box out altogether rather than reserving room under it.
        val hasAnswers = details.questions.any { question ->
            (count > 1 && !(question.header ?: question.question).isNullOrEmpty()) ||
                questionAnswerSummary(question, otherLabel, emptyLabel) != null
        }
        if (hasAnswers) {
            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                details.questions.forEach { q ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (count > 1) {
                            (q.header ?: q.question).takeIf { it.isNotEmpty() }?.let {
                                Text(it, style = HapiTypography.caption, color = MaterialTheme.hapi.hint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        questionAnswerSummary(q, otherLabel, emptyLabel)?.let { answer ->
                            Text(
                                answer, style = MaterialTheme.typography.bodyMedium,
                                maxLines = if (count == 1) 2 else 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}


/**
 * One question per page: options as selectable rows, an optional collapsed
 * note/other-answer field and a single primary action. Sign-in requests
 * (validated `input.url`) open the page together with submitting once the
 * confirmation option is selected — web's opener-null `window.open` analogue.
 *
 * [refusal] is what the hub said of an answer it did not take (web
 * `permissionReplyFailed`); it is said where the form's own complaints are.
 */
@Composable
internal fun QuestionAnswerFormView(
    tool: ChatToolCall,
    requestId: String,
    enabled: Boolean,
    submitting: Boolean,
    openDetails: (() -> Unit)?,
    onSubmit: (PermissionAction) -> Unit,
    modifier: Modifier = Modifier,
    refusal: String? = null,
) {
    val form = remember(tool.name, tool.input) { QuestionAnswerForm(tool) }
    var draft by rememberSaveable(requestId, stateSaver = QuestionAnswerDraft.Saver) { mutableStateOf(QuestionAnswerDraft()) }
    var error by remember(requestId) { mutableStateOf<String?>(null) }
    val focusManager = LocalFocusManager.current
    val textFocus = remember(requestId) { FocusRequester() }
    var focusRequests by remember(requestId) { mutableIntStateOf(0) }
    val context = LocalContext.current
    val interactive = enabled && !submitting
    val index = draft.currentPage(form)

    LaunchedEffect(focusRequests) { if (focusRequests > 0) runCatching { textFocus.requestFocus() } }
    LaunchedEffect(draft.page) { focusManager.clearFocus() }
    LaunchedEffect(submitting) { if (submitting) focusManager.clearFocus() }

    Column(modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val field = form.fields.getOrNull(index)
        Column {
            FormHeader(field?.header, index, form.fields.size, openDetails, requestId)
            // What the form could not do, or what the hub said of an answer it did not take
            // (web: `mt-2 text-xs text-red-600` under the footers' header).
            (error ?: refusal)?.let {
                Text(
                    text = it,
                    style = HapiTypography.wholeLines(HapiTypography.caption),
                    color = HapiPalette.red600,
                    modifier = Modifier.padding(top = 8.dp).testTag("question-error"),
                )
            }
        }
        if (field == null) {
            Text(
                stringResource(R.string.chat_question_unavailable),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.hapi.hint,
            )
            return@Column
        }

        Column(Modifier.semantics { heading() }.testTag("question-prompt-$index")) {
            QuestionMarkdown(field.question.ifEmpty { stringResource(R.string.chat_perm_type_answer) })
        }
        val hints = listOfNotNull(
            if (field.multiple) stringResource(R.string.chat_question_select_all) else null,
            if (!field.required) stringResource(R.string.chat_question_optional) else null,
        )
        if (hints.isNotEmpty()) {
            Text(hints.joinToString(" · "), style = HapiTypography.caption, color = MaterialTheme.hapi.hint)
        }

        if (field.options.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                field.options.forEachIndexed { optionIndex, option ->
                    val other = field.isOtherOption(optionIndex)
                    QuestionSelectionRow(
                        label = if (other) stringResource(R.string.chat_perm_none_of_the_above) else option.label,
                        description = if (other) stringResource(R.string.chat_perm_other_note_optional) else option.description,
                        selected = optionIndex in draft.selected(index),
                        multiple = field.multiple,
                        enabled = interactive,
                        onClick = {
                            error = null
                            draft = draft.select(optionIndex, index, form)
                            if (other) focusRequests++ else focusManager.clearFocus()
                        },
                        modifier = Modifier.testTag("question-$index-choice-$optionIndex"),
                    )
                }
            }
        }

        val textLabel = textTitle(field)
        if (draft.showsText(index, form)) {
            OutlinedTextField(
                value = draft.text(index, form),
                onValueChange = {
                    error = null
                    draft = draft.withText(it, index, form)
                },
                enabled = interactive,
                placeholder = { Text(field.placeholder ?: textLabel) },
                textStyle = MaterialTheme.typography.bodyMedium,
                shape = RoundedCornerShape(10.dp),
                minLines = 2,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth().focusRequester(textFocus).testTag("question-$index-text"),
            )
        }

        val last = index == form.fields.lastIndex
        val submission = if (last) draft.submission(form)?.takeIf { form.isUrlConfirmed(draft) } else null
        val openFailed = stringResource(R.string.chat_perm_open_signin_failed)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (index > 0) {
                IconButton(
                    onClick = { draft = draft.previous(form) },
                    enabled = interactive,
                    modifier = Modifier.testTag("question-previous"),
                ) {
                    Icon(
                        imageVector = HapiIcons.ArrowLeft,
                        modifier = Modifier.size(18.dp),
                        contentDescription = stringResource(R.string.chat_question_previous),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            if (form.cursorQuestion) {
                TextButton(onClick = { onSubmit(PermissionAction.Deny) }, enabled = interactive,
                    modifier = Modifier.testTag("question-skip")) {
                    Text(stringResource(R.string.chat_question_skip))
                }
            } else if (field.options.isNotEmpty()) {
                val expanded = draft.showsText(index, form)
                TextButton(
                    onClick = {
                        draft = draft.toggleText(index, form)
                        if (draft.showsText(index, form)) focusRequests++ else focusManager.clearFocus()
                    },
                    enabled = interactive,
                    modifier = Modifier.testTag("question-$index-expand-text"),
                ) {
                    Icon(
                        imageVector = if (expanded) HapiIcons.Minus else HapiIcons.Plus,
                        contentDescription = null, modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (expanded && !field.allowsCustomAnswer) stringResource(R.string.chat_question_hide_note) else textLabel,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = {
                    if (!last) {
                        draft = draft.next(form)
                        return@Button
                    }
                    val action = submission ?: return@Button
                    form.url?.let { url ->
                        if (!openSignInUrl(context, url)) {
                            error = openFailed
                            return@Button
                        }
                    }
                    onSubmit(action)
                },
                enabled = interactive && (if (last) submission != null else draft.isAnswered(index, form)),
                shape = RoundedCornerShape(10.dp),
                contentPadding = ButtonDefaults.ContentPadding,
                modifier = Modifier.heightIn(min = 44.dp).testTag(if (last) "question-submit" else "question-next"),
            ) {
                if (submitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    stringResource(
                        when {
                            submitting -> R.string.chat_question_submitting
                            last -> R.string.chat_question_submit
                            else -> R.string.chat_question_next
                        },
                    ),
                )
            }
        }
    }
}

@Composable
private fun FormHeader(header: String?, index: Int, count: Int, openDetails: (() -> Unit)?, requestId: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = HapiIcons.ToolQuestion, contentDescription = null,
            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp),
        )
        Text(
            header ?: stringResource(R.string.chat_question_your_answer),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.hapi.hint,
            modifier = Modifier.padding(start = 8.dp).weight(1f),
        )
        if (count > 1) {
            val a11y = stringResource(R.string.chat_question_progress_a11y, index + 1, count)
            Text(
                "${index + 1}/$count",
                style = HapiTypography.caption,
                color = MaterialTheme.hapi.hint,
                modifier = Modifier.padding(horizontal = 4.dp)
                    .clearAndSetSemantics { contentDescription = a11y }
                    .testTag("question-progress"),
            )
        }
        if (openDetails != null) {
            TextButton(onClick = openDetails, modifier = Modifier.testTag("question-details-$requestId")) {
                Text(stringResource(R.string.chat_question_details), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun textTitle(field: QuestionAnswerForm.Field): String = stringResource(
    when {
        field.options.isEmpty() -> R.string.chat_question_your_answer
        field.allowsCustomAnswer -> R.string.chat_question_other_answer
        else -> R.string.chat_perm_add_note
    },
)

@Composable
private fun QuestionSelectionRow(
    label: String,
    description: String?,
    selected: Boolean,
    multiple: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    val accent = MaterialTheme.colorScheme.primary
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .background(if (selected) accent.copy(alpha = 0.10f) else MaterialTheme.colorScheme.surface, shape)
            .border(BorderStroke(1.dp, if (selected) accent else MaterialTheme.hapi.divider), shape)
            .selectable(selected = selected, enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Semantics belong to the row; null callbacks keep indicators passive.
        if (multiple) {
            Checkbox(checked = selected, onCheckedChange = null, enabled = enabled, modifier = Modifier.clearAndSetSemantics {})
        } else {
            RadioButton(selected = selected, onClick = null, enabled = enabled, modifier = Modifier.clearAndSetSemantics {})
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            QuestionOptionLabel(label)
            description?.takeIf { it.isNotEmpty() }?.let {
                Text(it, style = HapiTypography.caption, color = MaterialTheme.hapi.hint)
            }
        }
    }
}

@Composable
private fun QuestionOptionLabel(label: String) {
    val title = QuestionOptionTitle.of(label)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title.text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        if (title.recommended) {
            Text(
                stringResource(R.string.chat_question_recommended),
                style = HapiTypography.caption,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f), CircleShape)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

/** False (≈ web's popup-blocked return) when no handler takes the intent. */
private fun openSignInUrl(context: Context, url: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    true
} catch (_: Exception) {
    false
}

// -------------------------------------------------------------- previews --

private fun previewQuestionTool(answers: String? = null): ToolCallBlock {
    val base = previewToolCall(
        "q1", "AskUserQuestion", state = if (answers == null) "running" else "completed",
        permission = ToolPermission(
            id = "q1", status = if (answers == null) "pending" else "approved", presence = emptySet(),
            answers = answers?.let(HapiJson::parseToJsonElement),
        ),
    )
    base.tool = base.tool.copy(
        input = HapiJson.parseToJsonElement(
            """{"questions":[{"header":"Deploy","question":"Where should this ship first?","options":[""" +
                """{"label":"Staging (Recommended)","description":"Safe for testing"},""" +
                """{"label":"Production","description":"Live traffic"}]}]}""",
        ),
    )
    return base
}

@Preview(showBackground = true)
@Composable
private fun QuestionToolCardPreview() {
    HapiTheme {
        Surface {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                QuestionAnswerFormView(
                    tool = previewQuestionTool().tool, requestId = "q1", enabled = true, submitting = false,
                    openDetails = {}, onSubmit = {},
                )
                QuestionToolCard(previewQuestionTool(answers = """{"0":["Staging (Recommended)"]}"""))
            }
        }
    }
}
