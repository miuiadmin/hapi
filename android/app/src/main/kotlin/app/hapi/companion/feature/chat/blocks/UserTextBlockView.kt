package app.hapi.companion.feature.chat.blocks

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.CircleShape
import app.hapi.companion.ui.components.FlexRow
import app.hapi.companion.ui.components.HapiIcons
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import app.hapi.companion.ui.components.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hapi.companion.R
import app.hapi.companion.feature.chat.FromTaskChip
import app.hapi.companion.feature.chat.LocalChatInteractions
import app.hapi.companion.feature.chat.SendLineButton
import app.hapi.companion.feature.chat.SendLineSurface
import app.hapi.companion.feature.chat.SendPhase
import app.hapi.companion.feature.chat.UserSendLine
import app.hapi.companion.ui.theme.HapiPalette
import app.hapi.companion.feature.chat.LocalChatInspection
import app.hapi.companion.feature.chat.LocalChatSurfaceColors
import app.hapi.companion.feature.chat.messagePreview
import app.hapi.companion.feature.chat.rememberMessageTimestamp
import app.hapi.companion.feature.chat.composer.ComposerSegments
import app.hapi.companion.ui.markdown.LocalMarkdownLinkHandler
import app.hapi.protocol.markdown.SessionPathLinks
import app.hapi.companion.ui.theme.LocalHapiTypeStyles
import app.hapi.companion.ui.theme.HapiTypography
import app.hapi.companion.ui.theme.hapi
import app.hapi.companion.ui.theme.hapiTokens
import app.hapi.companion.feature.chat.attachments.AttachmentPolicy
import app.hapi.companion.feature.chat.attachments.PreviewImage
import app.hapi.companion.feature.chat.attachments.rememberFullPreviewImage
import app.hapi.companion.feature.chat.attachments.rememberLazyPreviewImage
import app.hapi.companion.feature.chat.attachments.rememberPreviewImage
import app.hapi.companion.ui.components.HapiImageGlyph
import app.hapi.companion.ui.components.HapiPaperclipGlyph
import app.hapi.companion.ui.components.ZoomableImage
import app.hapi.companion.ui.components.ZoomableImageContent
import app.hapi.companion.ui.components.ZoomableImageViewerDialog
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.protocol.chat.ChatAttachment
import app.hapi.protocol.chat.UserTextBlock
import app.hapi.protocol.chat.UserTextTranslationState
import app.hapi.protocol.chat.splitBranchImportText
import app.hapi.protocol.chat.translatedFrom
import app.hapi.protocol.chat.translationFailed
import app.hapi.protocol.chat.userTextTranslationState
import app.hapi.protocol.wire.isSessionTaskMessageLocalId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.util.Locale
import kotlin.math.roundToLong
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot

/** Web `text-[10px] leading-none`: the lines under a prompt's text. */
private val Caption = TextStyle(fontSize = 10.sp, lineHeight = 10.sp)

private val LeadingDirective = Regex("""^([$\/][a-z0-9][\w-]*)(?=\s|$)""", RegexOption.IGNORE_CASE)

/** Web `extractLeadingDirectives`: the `/command`s and `$variables` a prompt opens with, and what follows them. */
internal fun extractLeadingDirectives(text: String): Pair<List<String>, String> {
    var rest = text.trimStart()
    val directives = mutableListOf<String>()
    while (rest.isNotEmpty()) {
        val match = LeadingDirective.find(rest) ?: break
        directives += match.groupValues[1]
        rest = rest.substring(match.value.length).trimStart()
    }
    return directives to rest
}

/** Web `formatDirectiveLabel`: the chip's words — no leading `/` or `$`, dashes and underscores as spaces. */
internal fun formatDirectiveLabel(value: String): String =
    value.removePrefix("$").removePrefix("/").replace(Regex("[_-]+"), " ").trim()

internal class UserTextPresentation(
    val text: String,
    val branchReference: String?,
    val translation: UserTextTranslationState,
    val showingSent: Boolean,
    val toggleTranslation: () -> Unit,
)

/** The transcript and its copy action use the very same visible variant. */
@Composable
internal fun rememberUserTextPresentation(
    block: UserTextBlock,
    translationEnabled: Boolean = false,
    hasConversationBranch: Boolean = false,
): UserTextPresentation {
    val (reference, instruction) = remember(block.text, hasConversationBranch, block.localId) {
        splitBranchImportText(block.text, hasConversationBranch, block.localId)
    }
    val state = userTextTranslationState(block, translationEnabled)
    val translation = if (reference != null && state == UserTextTranslationState.TRANSLATED) {
        // A branch prompt begins with imported context, not the text the user typed.
        if (block.translationFailed) UserTextTranslationState.FAILED else UserTextTranslationState.NONE
    } else state
    var showSent by rememberSaveable(block.localId ?: block.id) { mutableStateOf(false) }
    val text = if (translation == UserTextTranslationState.TRANSLATED && !showSent) {
        block.translatedFrom ?: instruction
    } else instruction
    return UserTextPresentation(text, reference, translation, showSent) { showSent = !showSent }
}

/**
 * The hub injects notices of its own into a conversation as user rows — a job
 * that woke the agent, a reminder it put there (`meta.sentFrom ===
 * "hapi-system"`, web `assistant-runtime.ts` `isSystemNoteMeta`). They are not
 * the operator's words: the row is a centred line, and nothing on it can be
 * copied, forked, branched or shared.
 */
internal fun UserTextBlock.isSystemNote(): Boolean {
    val sentFrom = ((meta as? kotlinx.serialization.json.JsonObject)?.get("sentFrom")
        as? kotlinx.serialization.json.JsonPrimitive)
        ?.takeIf { it.isString }?.content
    return sentFrom == SYSTEM_NOTE_SENT_FROM
}

/** Web `sentFrom: 'hapi-system'`: the hub is the one that said this row. */
internal const val SYSTEM_NOTE_SENT_FROM = "hapi-system"

/**
 * Operator prompt: a right-aligned bubble with attachments, translation and
 * task/branch annotations, and a send line when it did not reach the agent.
 * [bubbleModifier] marks the bubble itself (rather than the full message row).
 */
@Composable
fun UserTextBlockView(
    block: UserTextBlock,
    modifier: Modifier = Modifier,
    sendLine: (@Composable () -> Unit)? = null,
    bubbleModifier: Modifier = Modifier,
    translationEnabled: Boolean = false,
    hasConversationBranch: Boolean = false,
) = UserTextBlockView(
    block, rememberUserTextPresentation(block, translationEnabled, hasConversationBranch), modifier, sendLine, bubbleModifier,
)

@Composable
internal fun UserTextBlockView(
    block: UserTextBlock,
    presentation: UserTextPresentation,
    modifier: Modifier = Modifier,
    sendLine: (@Composable () -> Unit)? = null,
    bubbleModifier: Modifier = Modifier,
) {
    // Web `UserMessage.tsx`: a system note is a line, not a bubble — it has no
    // send state, no attachments of the operator's and no actions of its own.
    if (block.isSystemNote()) {
        SystemNoteLine(block, presentation, modifier)
        return
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // web `user-bubble.tsx`: max-w-[92%] of the message row.
        val maxBubbleWidth = maxWidth * 0.92f
        Row(modifier = Modifier.fillMaxWidth()) {
            Spacer(modifier = Modifier.width(48.dp).weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                // The bubble is the web's (`user-bubble.tsx`): filled with
                // --app-chat-user-surface-bg, text in --app-chat-user-fg. The chat
                // `userMessageBackground` setting (web --app-user-message-bg) replaces
                // the fill only; the text color stays the theme's.
                val tokens = MaterialTheme.hapiTokens
                Surface(
                    color = LocalChatSurfaceColors.current.userMessage ?: tokens.chatUserSurfaceBg,
                    contentColor = tokens.chatUserFg,
                    // web: rounded-2xl, px-4 py-2.5.
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.widthIn(max = maxBubbleWidth).then(bubbleModifier).testTag("chat-user-bubble"),
                ) {
                    if (sendLine != null || block.status == "failed") {
                        // A line under the text decides with it how wide the bubble is.
                        SendBubble(
                            body = { BubbleBody(block, presentation) },
                            line = { if (sendLine != null) sendLine() else FailedSendLine(block) },
                            after = { BubbleAnnotations(block, presentation) },
                        )
                    } else {
                        // web: px-4 py-2.5.
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            BubbleBody(block, presentation)
                            BubbleAnnotations(block, presentation)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BubbleAnnotations(block: UserTextBlock, presentation: UserTextPresentation) {
    Column {
        val hint = MaterialTheme.hapi.hint
        when (presentation.translation) {
            UserTextTranslationState.TRANSLATED -> {
                val action = stringResource(
                    if (presentation.showingSent) R.string.chat_translated_show_original else R.string.chat_translated_show_sent,
                )
                // Web: label · action inside the bubble, beneath the body.
                Text(
                    text = "${stringResource(R.string.chat_translated_label)} · $action",
                    style = Caption,
                    color = hint,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .clickable(role = Role.Button, onClick = presentation.toggleTranslation)
                        .testTag("chat-user-translation-toggle"),
                )
            }
            UserTextTranslationState.FAILED -> {
                val explanation = stringResource(R.string.chat_translated_failed_title)
                Text(
                    text = stringResource(R.string.chat_translated_failed),
                    style = Caption,
                    color = hint,
                    modifier = Modifier.padding(top = 4.dp).semantics { contentDescription = explanation },
                )
            }
            UserTextTranslationState.PENDING -> Text(
                text = stringResource(R.string.chat_translated_pending),
                style = Caption,
                color = hint,
                modifier = Modifier.padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
            UserTextTranslationState.NONE -> Unit
        }
        SteeredMark(block)
    }
}

/**
 * Web `UserMessage.tsx`'s system-note branch: a bullet, the hub's words or the
 * operator's, and when it was said — centred, at the hint colour, in the
 * small print, and no wider than 92% of the row. Nothing about it is
 * actionable: what the hub wrote is not a prompt to copy, fork, branch or
 * share.
 */
@Composable
private fun SystemNoteLine(block: UserTextBlock, presentation: UserTextPresentation, modifier: Modifier) {
    val hint = MaterialTheme.hapi.hint
    val text = presentation.text.ifEmpty { block.text }
    val timestamp = rememberMessageTimestamp(block.invokedAt ?: block.createdAt)
    BoxWithConstraints(modifier.fillMaxWidth().testTag("chat-system-note")) {
        // Read out here: a layout scope's own values are not reachable by
        // implicit receiver inside the row's.
        val cap = maxWidth * 0.92f
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier.widthIn(max = cap),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // `aria-hidden` on the web: the bullet says nothing.
                Text(text = "•", style = HapiTypography.caption, color = hint, modifier = Modifier.alpha(0.8f))
                Text(
                    text = text,
                    style = LocalHapiTypeStyles.current.caption,
                    color = hint.copy(alpha = 0.8f),
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = timestamp,
                    style = HapiTypography.caption.copy(fontSize = 10.sp, lineHeight = 12.sp),
                    color = hint.copy(alpha = 0.8f),
                    maxLines = 1,
                )
            }
        }
    }
}

/** The words of a prompt and what it carries (web `UserBubbleContent`, `MessageAttachments`). */
@Composable
private fun BubbleBody(block: UserTextBlock, presentation: UserTextPresentation) {
    if (isSessionTaskMessageLocalId(block.localId)) {
        FromTaskChip(tag = "chat-user-from-task", bottomPadding = 6.dp)
    }
    if (presentation.text.isNotEmpty()) PromptText(block, presentation.text)
    presentation.branchReference?.takeIf { it.isNotEmpty() }?.let { reference ->
        BranchReference(block.id, reference)
    }
    block.attachments?.takeIf { it.isNotEmpty() }?.let { attachments ->
        Column(
            modifier = Modifier.padding(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.End,
        ) {
            // The viewer pages through the message's images (web
            // `MessageAttachments` collects them into one gallery): each
            // thumbnail opens the same list, on itself.
            attachments.forEach { attachment ->
                AttachmentView(attachment, messageId = block.id, viewer = messageImageViewer(attachments, attachment.id))
            }
        }
    }
}

@Composable
private fun BranchReference(blockId: String, reference: String) {
    var expanded by rememberSaveable(blockId) { mutableStateOf(false) }
    val foldState = stringResource(if (expanded) R.string.chat_reasoning_state_expanded else R.string.chat_reasoning_state_collapsed)
    Column(Modifier.padding(top = 8.dp)) {
        Row(
            modifier = Modifier
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = foldState }
                .testTag("chat-branch-reference-toggle"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = if (expanded) HapiIcons.ChevronDown else HapiIcons.ToolDetails,
                contentDescription = null,
                modifier = Modifier.size(12.dp),
            )
            Text(text = stringResource(R.string.branch_imported_reference), style = HapiTypography.caption)
        }
        if (expanded) {
            Column(Modifier.padding(top = 8.dp).heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                SelectionContainer {
                    Text(text = reference, style = HapiTypography.code, modifier = Modifier.testTag("chat-branch-reference"))
                }
            }
        }
    }
}

internal data class UserPromptPart(val text: String, val sessionId: String? = null)

/**
 * Session-only linkification. Do not feed user text to the general Markdown renderer: formatting,
 * file paths, other links, etc. keep their original characters. Explicit non-session Markdown
 * links are left whole, rather than treating a fragment of an invalid destination as a citation.
 */
internal fun userPromptParts(source: String): List<UserPromptPart> = buildList {
    fun appendPlain(text: String) {
        var cursor = 0
        for (citation in SessionPathLinks.detectBareSessionCitations(text)) {
            if (citation.range.first > cursor) add(UserPromptPart(text.substring(cursor, citation.range.first)))
            add(UserPromptPart(citation.display, citation.sessionId))
            cursor = citation.range.last + 1
        }
        if (cursor < text.length) add(UserPromptPart(text.substring(cursor)))
    }
    var cursor = 0
    for (link in ComposerSegments.markdownLinks(source)) {
        appendPlain(source.substring(cursor, link.range.first))
        val id = link.sessionId
        if (id != null) add(UserPromptPart(link.label.ifEmpty { id.take(8) }, id))
        else add(UserPromptPart(source.substring(link.range.first, link.range.last + 1)))
        cursor = link.range.last + 1
    }
    appendPlain(source.substring(cursor))
}

@Composable
private fun SessionOnlyPromptText(text: String, style: TextStyle) {
    val parts = remember(text) { userPromptParts(text) }
    val handler = LocalMarkdownLinkHandler.current
    val ink = MaterialTheme.hapi.link
    val annotated = remember(parts, handler, ink) {
        buildAnnotatedString {
            for (part in parts) {
                val id = part.sessionId
                if (id == null) append(part.text) else {
                    val linkStyle = TextLinkStyles(style = SpanStyle(color = ink, textDecoration = TextDecoration.Underline))
                    withLink(LinkAnnotation.Clickable("hapi-session:$id", linkStyle,
                        LinkInteractionListener { handler.onSessionReference(id) })) { append(part.text) }
                }
            }
        }
    }
    // A search jump's word (web `HappyThread`'s match highlight) over the
    // prompt's own words, and where it landed, for the transcript to scroll to.
    val searchTarget = LocalSearchMatch.current
    val tokens = MaterialTheme.hapiTokens
    val highlighted = remember(annotated, searchTarget, tokens) {
        searchTarget?.takeIf { it.active }?.let { target ->
            highlightSearchMatches(annotated, target.query, emptyList(), tokens.searchMatchBg, tokens.searchMatchFg)
        }
    }
    val anchor = LocalSearchWordAnchor.current
    var coordinates by remember(annotated) { mutableStateOf<LayoutCoordinates?>(null) }
    // Web `LazyRainbowText`: a prompt's special words come out coloured letter by
    // letter. Lazy in the web's sense — a prompt without one of them costs a
    // lowercase scan and nothing else — and only the words this bubble draws are
    // coloured (the preview it shows, never the whole message behind "view full").
    val drawn = highlighted?.text ?: annotated
    val rainbow = remember(drawn) { withRainbowWords(drawn) }
    Text(
        text = rainbow,
        style = style,
        onTextLayout = { result ->
            val first = highlighted?.first
            val placed = coordinates
            if (anchor != null && first != null && placed != null && placed.isAttached) {
                anchor(placed.positionInRoot().y + result.getBoundingBox(first.first).top)
            }
        },
        modifier = if (anchor == null) Modifier else Modifier.onGloballyPositioned { coordinates = it },
    )
}

@Composable
private fun PromptText(block: UserTextBlock, text: String) {
    // A prompt that opens with `/command`s shows each as a chip before its
    // words (web `UserBubbleContent`); the words are what follows them.
    val (directives, words) = remember(text) { extractLeadingDirectives(text) }
    val preview = remember(words) { messagePreview(words) }
    val inspection = LocalChatInspection.current
    SelectionContainer {
        val style = LocalHapiTypeStyles.current.body
        if (directives.isEmpty()) {
            SessionOnlyPromptText(text = preview.text, style = style)
        } else if (preview.text.isNotBlank() && !preview.text.contains('\n') && !preview.text.contains('\r')) {
            // On one line with its words: `inline-flex items-center gap-x-1`.
            FlexRow(gap = 4.dp) {
                directives.forEach { DirectiveChip(it, Modifier.noShrink()) }
                SessionOnlyPromptText(text = preview.text, style = style)
            }
        } else {
            // …or over them, 8px above: `flex-col gap-2`.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlexRow(gap = 6.dp) {
                    directives.forEach { DirectiveChip(it, Modifier.noShrink()) }
                }
                if (preview.text.isNotBlank()) SessionOnlyPromptText(text = preview.text, style = style)
            }
        }
    }
    if (preview.end < words.length) {
        TextButton(onClick = { inspection?.openMessage(block.id) }, enabled = inspection != null) {
            Text(stringResource(R.string.chat_view_full_message))
        }
    }
}

/** Live-only steered marker (web: hint-colored 10px span inside the bubble, below everything else). */
@Composable
private fun SteeredMark(block: UserTextBlock) {
    if (!block.steered) return
    val steeredHint = stringResource(R.string.chat_steered_badge_hint)
    Text(
        text = stringResource(R.string.chat_steered_badge),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(top = 2.dp)
            .semantics { contentDescription = steeredHint },
    )
}

/**
 * A bubble with a send line under its text (web `w-fit` with `max-w-[92%]`):
 * as wide as the wider of the two asks, and no wider than its cap; told its
 * width, the line spans it, so that what can be done stands at the bubble's
 * end. The padding is the bubble's, `px-4 py-2.5`, with the line 4px under
 * the text (`mt-1`).
 */
@Composable
private fun SendBubble(body: @Composable () -> Unit, line: @Composable () -> Unit, after: @Composable () -> Unit) {
    // Spelled out: a list of composables is not inferred as one otherwise.
    // The line and what follows are told how wide to be (a Box hands its min constraints
    // to its content only when asked); the text is asked how wide it is.
    val contents: List<@Composable () -> Unit> = listOf(
        { Column(Modifier.padding(start = 16.dp, top = 10.dp, end = 16.dp)) { body() } },
        { Box(Modifier.padding(start = 16.dp, end = 16.dp), propagateMinConstraints = true) { line() } },
        { Box(Modifier.padding(start = 16.dp, end = 16.dp), propagateMinConstraints = true) { after() } },
    )
    Layout(contents = contents) { slots, constraints ->
        // One thing in each slot: the text, the line, what comes after it.
        val body = slots[0].single()
        val line = slots[1].single()
        val after = slots[2].single()
        val free = Constraints(maxWidth = constraints.maxWidth, maxHeight = Constraints.Infinity)
        val text = body.measure(free)
        // The line spans at least the text's width — what can be done stands at the bubble's end —
        // and grows for its own parts, up to the cap.
        val spanning = line.measure(Constraints(minWidth = text.width, maxWidth = constraints.maxWidth, maxHeight = Constraints.Infinity))
        val width = spanning.width
        val rest = after.measure(Constraints(minWidth = width, maxWidth = width, maxHeight = Constraints.Infinity))
        val height = text.height + spanning.height + rest.height + 10.dp.roundToPx()
        layout(width, height) {
            text.placeRelative(width - text.width, 0)
            spanning.placeRelative(width - spanning.width, text.height)
            rest.placeRelative(width - rest.width, text.height + spanning.height)
        }
    }
}

/**
 * A send that failed says so under its text, with what can be done about it
 * at the end of the line (web `UserMessage`'s failed row): it was not sent,
 * it can be said again from here, its text can go back to the composer —
 * unless it carries files, which could only follow a new send — and the row
 * can be dropped.
 */
@Composable
private fun FailedSendLine(block: UserTextBlock) {
    val interactions = LocalChatInteractions.current
    val localId = block.localId
    val ink = app.hapi.companion.feature.chat.sendLineInk(SendLineSurface.Bubble)
    if (interactions == null || localId == null) {
        // Nothing here can act on it (a preview, a read-only embedding): the row only says it.
        UserSendLine(phase = SendPhase.Failed, surface = SendLineSurface.Bubble) {}
        return
    }
    // Web `keepsItsFiles`: what it carries is in the request that failed, for a retry only.
    // Web `awaitingCancel`: a copy kept for an edit, of a message that may still go out, offers
    // neither Retry nor Edit until the hub has said its cancel stands.
    val awaitingCancel = localId in interactions.sendAwaitingCancel?.collectAsState()?.value.orEmpty()
    val canEdit = block.attachments.isNullOrEmpty() && !awaitingCancel
    // Why it failed, after the word for it (web `getSendFailure`) — or why it waits, as a kept copy does.
    val failures = interactions.sendFailures?.collectAsState()?.value.orEmpty()
    // A send whose session could not come back says the page's sentence for that (web `resumeFailure.message`), not the line's message.
    val resumeFailure = interactions.sendResumeFailures?.collectAsState()?.value?.get(localId)
    val awaitingWords = stringResource(R.string.send_awaiting_cancel)
    val resumeWords = resumeFailure?.let { stringResource(it.message) }
    UserSendLine(
        phase = SendPhase.Failed,
        surface = SendLineSurface.Bubble,
        failure = if (awaitingCancel) awaitingWords else resumeWords ?: failures[localId],
        onRetry = { interactions.retryFailedMessage(localId) }.takeIf { !awaitingCancel },
    ) {
        SendLineButton(
            stringResource(R.string.pending_action_edit), canEdit, { interactions.editFailedMessage(localId) },
            "pending-row-edit", ink, overhang = true,
        ) {
            Icon(HapiIcons.QueueEdit, contentDescription = null, tint = ink, modifier = Modifier.size(14.dp))
        }
        SendLineButton(
            stringResource(R.string.send_action_dismiss_failed), true, { interactions.dropFailedMessage(localId) },
            "pending-row-cancel", HapiPalette.red500, overhang = true,
        ) {
            Icon(HapiIcons.QueueCross, contentDescription = null, tint = HapiPalette.red500, modifier = Modifier.size(14.dp))
        }
    }
}

/**
 * One bubble attachment: image mimes with a decodable `previewUrl` render a
 * thumbnail (web `MessageAttachments` split) that opens the shared zoomable
 * viewer on tap; everything else — plus decode failures — falls back to the
 * filename chip.
 *
 * An image whose inline preview the message page left out (`hasPreview`, its
 * base64 too large to ride along) fetches its bytes lazily once the row
 * composes and shows the same thumbnail — web `LazyImageAttachment` — with the
 * chip in place until it arrives, and for good when the hub has none (404, an
 * older hub, offline).
 */
@Composable
private fun AttachmentView(attachment: ChatAttachment, messageId: String, viewer: MessageImageViewer?) {
    val isImage = attachment.mimeType.startsWith("image/")
    if (!isImage) {
        AttachmentChip(attachment)
        return
    }
    if (attachment.previewUrl == null) {
        if (!attachment.hasPreview) {
            AttachmentChip(attachment)
            return
        }
        AttachmentPreviewThumbnail(attachment, messageId, viewer)
        return
    }
    val preview by rememberPreviewImage(attachment.previewUrl)
    when (val state = preview) {
        is PreviewImage.Ready -> {
            var viewerOpen by remember { mutableStateOf(false) }
            Image(
                bitmap = state.bitmap,
                contentDescription = attachment.filename,
                contentScale = ContentScale.Fit,
                alignment = Alignment.CenterEnd,
                modifier = Modifier
                    .heightIn(max = 180.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { viewerOpen = true },
            )
            if (viewerOpen) {
                // Zoom the original, like the web viewer; the downsampled
                // thumbnail is the stand-in while it decodes.
                val fullImage by rememberFullPreviewImage(attachment.previewUrl)
                MessageImageViewerDialog(
                    viewer = viewer,
                    tapped = ZoomableImage(
                        ZoomableImageContent.Decoded(fullImage ?: state.bitmap),
                        attachment.filename,
                        attachment.size.toLong(),
                    ),
                    onDismiss = { viewerOpen = false },
                )
            }
        }
        // Sized placeholder while decoding keeps the bubble from jumping.
        PreviewImage.Loading -> Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.4f),
            shape = RoundedCornerShape(10.dp),
        ) {
            Spacer(modifier = Modifier.size(width = 120.dp, height = 90.dp))
        }
        PreviewImage.Unavailable -> AttachmentChip(attachment)
    }
}

/**
 * The images of one message the viewer can page through, and which one was
 * tapped (web `MessageAttachments`: the gallery is the message's, not the
 * thumbnail's).
 */
internal data class MessageImageViewer(val attachments: List<ChatAttachment>, val index: Int) {
    /**
     * Every one of them carries its own bytes (`previewUrl`). A picture the
     * page left out — fetched lazily once its row composes — has none on hand
     * to decode yet, and a gallery built without it would not be the message's.
     */
    val complete: Boolean get() = attachments.all { it.previewUrl != null }
}

/**
 * What a tapped thumbnail opens: the message's images in the order the bubble
 * shows them, with where the tapped one sits. Null when the row's attachments
 * hold no such image (a chip, a file).
 */
internal fun messageImageViewer(attachments: List<ChatAttachment>?, tappedId: String): MessageImageViewer? {
    val images = attachments.orEmpty().filter { it.mimeType.startsWith("image/") }
    val index = images.indexOfFirst { it.id == tappedId }
    if (index < 0) return null
    return MessageImageViewer(images, index)
}

/**
 * The viewer for one tapped picture: the message's whole gallery where every
 * image can be read here, and that one picture otherwise — a lazy preview that
 * has not landed yet, or a message whose images the hub sent one at a time.
 * The gallery is decoded while the viewer is open, so the page it opens on is
 * the one tapped and the pictures beside it are there to page to.
 */
@Composable
private fun MessageImageViewerDialog(viewer: MessageImageViewer?, tapped: ZoomableImage, onDismiss: () -> Unit) {
    val gallery = viewer?.takeIf { it.complete }?.let { rememberMessageGallery(it, tapped) }
    when {
        viewer != null && gallery != null ->
            ZoomableImageViewerDialog(images = gallery, initialIndex = viewer.index, onDismiss = onDismiss)
        else -> ZoomableImageViewerDialog(images = listOf(tapped), onDismiss = onDismiss)
    }
}

/**
 * Every image of the message, decoded: the tapped one as the caller decoded it
 * (its original, or the thumbnail standing in for it), its neighbours at their
 * own size. Null until they are all there — and for good when one cannot be
 * decoded, so that the viewer falls back to the single picture it was opened on
 * rather than paging to a hole.
 */
@Composable
private fun rememberMessageGallery(viewer: MessageImageViewer, tapped: ZoomableImage): List<ZoomableImage>? {
    var images by remember(viewer) { mutableStateOf<List<ZoomableImage>?>(null) }
    LaunchedEffect(viewer, tapped) {
        images = withContext(Dispatchers.Default) {
            val tappedId = viewer.attachments[viewer.index].id
            val decoded = viewer.attachments.map { attachment ->
                if (attachment.id == tappedId) return@map tapped
                val bytes = attachment.previewUrl?.let(AttachmentPolicy::bytesFromDataUrl)
                val bitmap = bytes?.let {
                    try {
                        BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap()
                    } catch (_: OutOfMemoryError) {
                        null
                    }
                }
                bitmap?.let { ZoomableImage(ZoomableImageContent.Decoded(it), attachment.filename, attachment.size.toLong()) }
            }
            decoded.takeIf { list -> list.all { it != null } }?.filterNotNull()
        }
    }
    return images
}

/**
 * A prompt's leading `/command` (web `DirectiveChip`): `inline-flex
 * items-center gap-[0.2rem] rounded-full bg-[chat-user-chip-bg] px-2 py-px
 * leading-[1.4] text-[chat-user-chip-fg]` — a small sparkle, then the
 * command's name.
 */
@Composable
private fun DirectiveChip(value: String, modifier: Modifier = Modifier) {
    val tokens = MaterialTheme.hapiTokens
    val fontSize = LocalHapiTypeStyles.current.body.fontSize
    // The sparkle is `0.92em` of that size.
    val glyph = with(LocalDensity.current) { (fontSize * 0.92f).toDp() }
    Surface(
        color = tokens.chatUserChipBg, contentColor = tokens.chatUserChipFg, shape = CircleShape,
        // Read as the command it stands for ("/goal"), not as its label.
        modifier = modifier.semantics { contentDescription = value }.testTag("directive-chip"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.2.dp),
        ) {
            Icon(
                imageVector = HapiIcons.ToolSparkles,
                contentDescription = null,
                tint = tokens.chatUserChipFg,
                modifier = Modifier.size(glyph).testTag("directive-sparkle"),
            )
            Text(
                text = formatDirectiveLabel(value),
                modifier = Modifier.testTag("directive-label"),
                style = HapiTypography.wholeLines(TextStyle(fontSize = fontSize, lineHeight = fontSize * 1.4f)),
                maxLines = 1,
            )
        }
    }
}

/**
 * The lazily fetched twin of an inline preview (`rememberLazyPreviewImage`):
 * same thumbnail, same viewer, the chip while the bytes are on their way and
 * when there are none to be had.
 */
@Composable
private fun AttachmentPreviewThumbnail(attachment: ChatAttachment, messageId: String, viewer: MessageImageViewer?) {
    val preview by rememberLazyPreviewImage(
        messageId = messageId,
        attachmentId = attachment.id,
        fetch = LocalChatInteractions.current?.attachmentPreviewBytes,
    )
    when (val state = preview) {
        is PreviewImage.Ready -> {
            var viewerOpen by remember { mutableStateOf(false) }
            Image(
                bitmap = state.bitmap,
                contentDescription = attachment.filename,
                contentScale = ContentScale.Fit,
                alignment = Alignment.CenterEnd,
                modifier = Modifier
                    .heightIn(max = 180.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { viewerOpen = true },
            )
            if (viewerOpen) {
                MessageImageViewerDialog(
                    viewer = viewer,
                    tapped = ZoomableImage(ZoomableImageContent.Decoded(state.bitmap), attachment.filename, attachment.size.toLong()),
                    onDismiss = { viewerOpen = false },
                )
            }
        }
        // Sized placeholder while the bytes are fetched keeps the bubble from jumping.
        PreviewImage.Loading -> Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.4f),
            shape = RoundedCornerShape(10.dp),
        ) {
            Spacer(modifier = Modifier.size(width = 120.dp, height = 90.dp))
        }
        PreviewImage.Unavailable -> AttachmentChip(attachment)
    }
}

/**
 * Human-readable attachment size (web `MessageAttachments.tsx` `formatFileSize`):
 * whole bytes under 1 KiB, one decimal of KiB/MiB above. Null when the size is
 * not a usable number — the chip is then the filename alone, as the web's row
 * drops the line it cannot say.
 */
internal fun formatAttachmentSize(bytes: Double?): String? {
    if (bytes == null || !bytes.isFinite() || bytes < 0) return null
    if (bytes < 1024) return "${bytes.toLong()} B"
    if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024)
    return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

@Composable
private fun AttachmentChip(attachment: ChatAttachment) {
    val size = remember(attachment.size) { formatAttachmentSize(attachment.size) }
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Icon(
                imageVector = if (attachment.mimeType.startsWith("image/")) HapiImageGlyph else HapiPaperclipGlyph,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            // web `FileAttachment`: the filename over its size, in the hint color.
            Column {
                Text(
                    text = attachment.filename,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (size != null) {
                    Text(
                        text = size,
                        style = HapiTypography.caption,
                        color = MaterialTheme.hapi.hint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("chat-attachment-size"),
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun UserTextBlockPreview() {
    HapiTheme {
        Surface {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            UserTextBlockView(
                UserTextBlock(
                    id = "u1",
                    localId = null,
                    createdAt = 0,
                    invokedAt = null,
                    text = "Fix the failing pagination test and explain the root cause",
                    attachments = null,
                    status = null,
                    originalText = null,
                    meta = null,
                ),
            )
            UserTextBlockView(
                UserTextBlock(
                    id = "u2",
                    localId = null,
                    createdAt = 0,
                    invokedAt = null,
                    text = "Here is the screenshot",
                    attachments = listOf(
                        ChatAttachment(
                            id = "a1",
                            filename = "screenshot.png",
                            mimeType = "image/png",
                            size = 1024.0,
                            path = "/uploads/screenshot.png",
                        ),
                    ),
                    status = "failed",
                    originalText = null,
                    meta = null,
                ),
            )
            UserTextBlockView(
                UserTextBlock(
                    id = "u3",
                    localId = null,
                    createdAt = 0,
                    invokedAt = null,
                    text = "Bend this turn while it runs",
                    attachments = null,
                    status = "sent",
                    originalText = null,
                    meta = null,
                    steered = true,
                ),
            )
            UserTextBlockView(
                UserTextBlock(
                    id = "u4",
                    localId = null,
                    createdAt = 0,
                    invokedAt = null,
                    text = "Fix the login bug",
                    attachments = null,
                    status = null,
                    originalText = null,
                    meta = buildJsonObject { put("translatedFrom", JsonPrimitive("修复登录问题")) },
                ),
            )
            }
        }
    }
}

// ------------------------------------------------------------- rainbow words --

/**
 * Web `LazyRainbowText`'s `RAINBOW_WORDS`, verbatim and in its order: the words
 * a prompt has coloured letter by letter. The order is the web's because the
 * scan below is one alternation — the first word of the list that matches at a
 * position wins, exactly as `new RegExp(words.join('|'), 'gi')` decides it.
 */
internal val PromptRainbowWords: List<String> = listOf(
    "ultrathink",
    "fuck",
    "step by step",
    "ELI5",
    "lgtm",
    "impl it",
    "pls fix",
    "stop changing",
    "用中文",
    "我说了",
    "别又",
    "为什么又",
    "根本不",
    "还是报错",
    "大哥",
    "求你",
    "就改这里",
    "弱智",
)

/** Web `escapeRegExp`: nothing in a word is a metacharacter of the alternation. */
private fun escapeRegExp(word: String): String =
    word.replace(Regex("""[.*+?^$(){}|\[\]\\]""")) { "\\" + it.value }

private val RainbowWordPattern: Regex by lazy {
    Regex(PromptRainbowWords.joinToString("|") { escapeRegExp(it) }, RegexOption.IGNORE_CASE)
}

/** Web `hasAnySpecialWord`: the quick lower-case test that keeps a plain prompt out of the scan. */
internal fun promptHasRainbowWord(text: String): Boolean {
    val lower = text.lowercase()
    return PromptRainbowWords.any { lower.contains(it.lowercase()) }
}

/** Web's `RAINBOW_PATTERN.exec` loop: where the special words sit in [text], case-insensitively and in order. */
internal fun promptRainbowRanges(text: String): List<IntRange> =
    RainbowWordPattern.findAll(text).map { it.range }.toList()

/**
 * The web's `rainbow-wave` stops (`index.css`), red → orange → yellow → green →
 * cyan → blue → magenta → red again, as `0xAARRGGBB`.
 */
internal val PromptRainbowStops: List<Long> = listOf(
    0xFFFF5555, 0xFFFFAA00, 0xFFFFFF55, 0xFF55FF55, 0xFF55FFFF, 0xFF5555FF, 0xFFFF55FF, 0xFFFF5555,
)

/** One letter of a special word: the span it takes in the text, and the colour the wave gives it. */
data class PromptRainbowSpan(val start: Int, val end: Int, val color: Long)

/**
 * The wave's colour at [position] (a fraction of the two-second cycle), between
 * the two stops it falls between — what CSS interpolates inside `rainbow-wave`.
 */
internal fun promptRainbowColorAt(position: Float): Long {
    val cycle = ((position % 1f) + 1f) % 1f
    val scaled = cycle * (PromptRainbowStops.size - 1)
    val index = scaled.toInt().coerceIn(0, PromptRainbowStops.size - 2)
    val t = scaled - index
    val from = PromptRainbowStops[index]
    val to = PromptRainbowStops[index + 1]
    fun channel(shift: Int): Long {
        val a = (from shr shift) and 0xFF
        val b = (to shr shift) and 0xFF
        return (a + (b - a) * t).roundToLong() shl shift
    }
    return channel(24) or channel(16) or channel(8) or channel(0)
}

/**
 * The letters of the words [promptRainbowRanges] found, each with its colour:
 * the web staggers every letter of a word around the cycle (`colorDelay =
 * i / totalLetters * 2s`), so a word is a small travelling wave rather than one
 * flat colour. [phase] moves the whole wave (0 = the web's first frame).
 */
internal fun promptRainbowSpans(text: String, phase: Float = 0f): List<PromptRainbowSpan> {
    val spans = ArrayList<PromptRainbowSpan>()
    for (range in promptRainbowRanges(text)) {
        val length = range.last - range.first + 1
        for (offset in 0 until length) {
            val position = (phase + offset.toFloat() / length) % 1f
            val at = range.first + offset
            spans += PromptRainbowSpan(at, at + 1, promptRainbowColorAt(position))
        }
    }
    return spans
}

/**
 * Web `LazyRainbowText`'s `processChildrenForRainbow`: the text with its special
 * words coloured, every other character — and every link, match highlight and
 * style already on it — left as it was.
 */
internal fun withRainbowWords(base: AnnotatedString, phase: Float = 0f): AnnotatedString {
    if (!promptHasRainbowWord(base.text)) return base
    val spans = promptRainbowSpans(base.text, phase)
    if (spans.isEmpty()) return base
    return buildAnnotatedString {
        append(base)
        for (span in spans) {
            addStyle(SpanStyle(color = Color(span.color), fontWeight = FontWeight.SemiBold), span.start, span.end)
        }
    }
}
