package app.hapi.companion.feature.chat.blocks

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hapi.companion.R
import app.hapi.companion.feature.chat.LocalChatInteractions
import app.hapi.companion.feature.chat.SendLineButton
import app.hapi.companion.feature.chat.SendLineSurface
import app.hapi.companion.feature.chat.SendPhase
import app.hapi.companion.feature.chat.UserSendLine
import app.hapi.companion.ui.theme.HapiPalette
import app.hapi.companion.feature.chat.LocalChatInspection
import app.hapi.companion.feature.chat.LocalChatSurfaceColors
import app.hapi.companion.feature.chat.messagePreview
import app.hapi.companion.ui.theme.LocalHapiTypeStyles
import app.hapi.companion.ui.theme.HapiTypography
import app.hapi.companion.ui.theme.hapi
import app.hapi.companion.ui.theme.hapiTokens
import app.hapi.companion.feature.chat.attachments.PreviewImage
import app.hapi.companion.feature.chat.attachments.rememberFullPreviewImage
import app.hapi.companion.feature.chat.attachments.rememberPreviewImage
import app.hapi.companion.ui.components.HapiImageGlyph
import app.hapi.companion.ui.components.HapiPaperclipGlyph
import app.hapi.companion.ui.components.ZoomableImage
import app.hapi.companion.ui.components.ZoomableImageContent
import app.hapi.companion.ui.components.ZoomableImageViewerDialog
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.protocol.chat.ChatAttachment
import app.hapi.protocol.chat.UserTextBlock
import app.hapi.protocol.chat.translatedFrom
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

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

/**
 * Operator prompt: right-aligned bubble (whitespace preserved — prompts are
 * not rendered as markdown, matching the web user bubble), attachments as
 * image thumbnails (decoded from the wire `previewUrl` data URL — both
 * Android- and web-sent messages carry one, and optimistic rows do too, so
 * thumbnails appear instantly on send) or filename chips, and a failed-send
 * tap-to-retry hint (B-M3f upgrades the former chips-only rendering).
 *
 * Hub-translated prompts (`meta.translatedFrom`) show what the user typed by
 * default; a caption under the bubble flips to the English actually sent to
 * the agent (web `HappyUserMessage`). Selection copies the visible variant.
 *
 * Under the text, inside the bubble, a message the agent does not have yet
 * says what is becoming of it and what can still be done with it (web
 * `UserSendLine`): a send that failed draws it on its own; [sendLine] is the
 * one of a message on its way, which the thread draws after its own messages.
 */
@Composable
fun UserTextBlockView(
    block: UserTextBlock,
    modifier: Modifier = Modifier,
    sendLine: (@Composable () -> Unit)? = null,
    /**
     * Goes on the bubble itself, the box that wraps the text, and not on the
     * row: something drawn on it — an entrance that scales it — turns about
     * the bubble's own centre, as the web's does on `.happy-user-bubble`.
     */
    bubbleModifier: Modifier = Modifier,
) {
    val translatedFrom = block.translatedFrom
    var showSentText by rememberSaveable(block.id) { mutableStateOf(false) }
    val visibleText = if (translatedFrom != null && !showSentText) translatedFrom else block.text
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
                            body = { BubbleBody(block, visibleText) },
                            line = { if (sendLine != null) sendLine() else FailedSendLine(block) },
                            after = { SteeredMark(block) },
                        )
                    } else {
                        // web: px-4 py-2.5.
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            BubbleBody(block, visibleText)
                            SteeredMark(block)
                        }
                    }
                }
                if (translatedFrom != null) {
                    // web: `mt-1 inline-flex items-center gap-1 text-[10px]
                    // leading-none text-[var(--app-hint)] hover:underline`, the
                    // label, a middle dot, then what the tap shows.
                    val action = stringResource(
                        if (showSentText) R.string.chat_translated_show_original else R.string.chat_translated_show_sent,
                    )
                    Row(
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .clickable(role = Role.Button, onClick = { showSentText = !showSentText })
                            .semantics(mergeDescendants = true) {},
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(stringResource(R.string.chat_translated_label), style = Caption, color = MaterialTheme.hapi.hint)
                        Text("·", style = Caption, color = MaterialTheme.hapi.hint)
                        Text(action, style = Caption, color = MaterialTheme.hapi.hint)
                    }
                }
            }
        }
    }
}

/** The words of a prompt and what it carries (web `UserBubbleContent`, `MessageAttachments`): what a bubble holds above anything else. */
@Composable
private fun BubbleBody(block: UserTextBlock, text: String) {
    // A prompt that opens with `/command`s shows each as a chip before its
    // words (web `UserBubbleContent`); the words are what follows them.
    val (directives, words) = remember(text) { extractLeadingDirectives(text) }
    val preview = remember(words) { messagePreview(words) }
    val inspection = LocalChatInspection.current
    SelectionContainer {
        val style = LocalHapiTypeStyles.current.body
        if (directives.isEmpty()) {
            Text(text = preview.text, style = style)
        } else if (preview.text.isNotBlank() && !preview.text.contains('\n') && !preview.text.contains('\r')) {
            // On one line with its words: `inline-flex items-center gap-x-1`.
            FlexRow(gap = 4.dp) {
                directives.forEach { DirectiveChip(it, Modifier.noShrink()) }
                Text(text = preview.text, style = style)
            }
        } else {
            // …or over them, 8px above: `flex-col gap-2`.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlexRow(gap = 6.dp) {
                    directives.forEach { DirectiveChip(it, Modifier.noShrink()) }
                }
                if (preview.text.isNotBlank()) Text(text = preview.text, style = style)
            }
        }
    }
    if (preview.end < words.length) {
        TextButton(onClick = { inspection?.openMessage(block.id) }, enabled = inspection != null) {
            Text(stringResource(R.string.chat_view_full_message))
        }
    }
    block.attachments?.takeIf { it.isNotEmpty() }?.let { attachments ->
        Column(
            modifier = Modifier.padding(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.End,
        ) {
            attachments.forEach { AttachmentView(it) }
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
 */
@Composable
private fun AttachmentView(attachment: ChatAttachment) {
    val isImage = attachment.mimeType.startsWith("image/")
    if (!isImage || attachment.previewUrl == null) {
        AttachmentChip(attachment)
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
                ZoomableImageViewerDialog(
                    images = listOf(
                        ZoomableImage(
                            ZoomableImageContent.Decoded(fullImage ?: state.bitmap),
                            attachment.filename,
                        ),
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

@Composable
private fun AttachmentChip(attachment: ChatAttachment) {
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
            Text(
                text = attachment.filename,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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
