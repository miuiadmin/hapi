package app.hapi.companion.feature.chat.blocks

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import app.hapi.companion.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.hapi.companion.ui.components.HapiIcons
import app.hapi.companion.R
import app.hapi.companion.feature.chat.LocalChatInteractions
import app.hapi.companion.feature.chat.LocalChatSettings
import app.hapi.companion.ui.markdown.LocalMarkdownStreaming
import app.hapi.companion.ui.markdown.Markdown
import app.hapi.companion.ui.markdown.MarkdownStreaming
import app.hapi.protocol.markdown.MarkdownTransforms
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.companion.ui.theme.hapi
import app.hapi.companion.ui.theme.hapiTokens
import app.hapi.protocol.chat.AgentReasoningBlock
import app.hapi.protocol.chat.AgentTextBlock
import app.hapi.protocol.chat.NotifySummary
import app.hapi.protocol.chat.NotifySummaryParser
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import app.hapi.companion.feature.chat.SearchMatchTarget
import app.hapi.companion.feature.chat.searchMatchRanges

// ── the transcript's tail, and a search jump's word ─────────────────────────

/**
 * Block ids the agent is still writing — the transcript's live tail (web
 * `reasoning.tsx` `status.type === 'running'`). The transcript names the
 * assistant's trailing reasoning part here while its turn is on; nothing is
 * listed once the turn ends.
 */
internal val LocalStreamingBlocks = staticCompositionLocalOf<Set<String>> { emptySet() }

/**
 * The word a search jump carried and where it first hits the located message
 * (web `HappyThread` `searchTarget`). Provided for that one card only; every
 * other block reads null and draws its text as it always does.
 */
internal val LocalSearchMatch = staticCompositionLocalOf<SearchMatchTarget?> { null }

/**
 * Where the painted word landed, in root coordinates: the transcript scrolls
 * the match into view (`scrollIntoView` there). Null when nobody listens.
 */
internal val LocalSearchWordAnchor = staticCompositionLocalOf<((yInRoot: Float) -> Unit)?> { null }

/** The text with the search runs, and the first run (what a reader is scrolled to). */
internal data class HighlightedText(val text: AnnotatedString, val first: IntRange)

/**
 * Web `HappyThread`'s match highlight: every occurrence of [query] painted on
 * the search background. Occurrences inside [excluded] — text drawn by the
 * code renderer, which cannot carry a span here — are left alone, so a hit
 * that only lands in a code fence paints nothing and the located card's own
 * outline says where it is.
 */
internal fun highlightSearchMatches(
    source: AnnotatedString,
    query: String,
    excluded: List<IntRange>,
    background: Color,
    foreground: Color?,
): HighlightedText? {
    val ranges = searchMatchRanges(source.text, query, excluded)
    if (ranges.isEmpty()) return null
    val style = SpanStyle(background = background, color = foreground ?: Color.Unspecified)
    val painted = buildAnnotatedString {
        append(source)
        ranges.forEach { range -> addStyle(style, range.first, range.last + 1) }
    }
    return HighlightedText(painted, ranges.first())
}

/** Web `ShimmerDot`: the pulse beside "Reasoning" while its part is still being written. */
@Composable
internal fun StreamingPulseDot(modifier: Modifier = Modifier, tint: Color) {
    val transition = rememberInfiniteTransition(label = "reasoning-pulse")
    val alpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 900), RepeatMode.Reverse),
        label = "reasoning-pulse-alpha",
    )
    Box(modifier.size(6.dp).clip(CircleShape).background(tint.copy(alpha = alpha)).testTag("reasoning-streaming"))
}

/** Assistant prose: full-width markdown (strips/renders AGENT_NOTIFY_SUMMARY per hub setting). */
@Composable
fun AgentTextBlockView(block: AgentTextBlock, modifier: Modifier = Modifier) {
    val showSummary = LocalChatInteractions.current?.showSessionSummaryInChat == true
    val split = remember(block.text) { NotifySummaryParser.splitNotifySummary(block.text) }
    val displayMarkdown = remember(block.text, split) {
        split?.visibleText ?: NotifySummaryParser.stripNotifySummaryFooter(block.text)
    }
    val footerSummary = if (showSummary) split?.summary else null
    // A part the agent is still writing (P7a): the markdown pass holds a mermaid
    // fence whose closer has not arrived at its source instead of asking mermaid
    // to parse half a diagram (web `MermaidStreamingContext`).
    val streaming = block.id in LocalStreamingBlocks.current
    val unclosedFence = remember(displayMarkdown, streaming) {
        streaming && MarkdownTransforms.hasUnclosedTrailingFence(displayMarkdown)
    }
    Column(modifier = modifier.fillMaxWidth()) {
        if (displayMarkdown.isNotEmpty() || footerSummary == null) {
            // The assistant's prose is the reader's to select and copy in part
            // (web `markdown-text`, an ordinary selectable body): links keep
            // their own taps inside it, and nothing outside it is wrapped.
            CompositionLocalProvider(
                LocalMarkdownStreaming provides MarkdownStreaming(
                    isStreaming = streaming,
                    hasUnclosedFence = unclosedFence,
                ),
            ) {
                SelectionContainer(modifier = Modifier.testTag("agent-text-selectable")) {
                    Markdown(text = displayMarkdown, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        footerSummary?.let { summary ->
            NotifySummaryFooter(summary = summary)
        }
    }
}

@Composable
internal fun NotifySummaryFooter(summary: NotifySummary, modifier: Modifier = Modifier) {
    val tokens = MaterialTheme.hapiTokens
    val summaryText = summary.summary?.trim().orEmpty()
    val actionText = summary.action?.trim().orEmpty()
    val rawStatus = summary.status?.trim()?.lowercase().orEmpty()
    if (summaryText.isEmpty() && actionText.isEmpty() && rawStatus.isEmpty()) return

    val statusLabel = when (rawStatus) {
        "done" -> stringResource(R.string.session_summary_status_done)
        "blocked" -> stringResource(R.string.session_summary_status_blocked)
        "needs_review" -> stringResource(R.string.session_summary_status_needs_review)
        "needs_decision" -> stringResource(R.string.session_summary_status_needs_decision)
        "failed" -> stringResource(R.string.session_summary_status_failed)
        "stalled" -> stringResource(R.string.session_summary_status_stalled)
        "" -> stringResource(R.string.session_summary_label)
        else -> rawStatus.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
    val dotColor = when (rawStatus) {
        "failed" -> tokens.badgeErrorText
        "blocked", "needs_review", "needs_decision", "stalled" -> tokens.badgeWarningText
        else -> MaterialTheme.hapi.hint
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .testTag("notify-summary-footer"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        HorizontalDivider(color = tokens.divider)
        Row(
            modifier = Modifier.padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (rawStatus == "done") {
                Icon(
                    imageVector = HapiIcons.Check,
                    contentDescription = statusLabel,
                    tint = tokens.badgeSuccessText,
                    modifier = Modifier.size(16.dp),
                )
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.hapi.hint,
                    )
                }
            }
            if (summaryText.isNotEmpty()) {
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.fg,
                )
            }
        }
        if (actionText.isNotEmpty() && actionText != summaryText) {
            Text(
                text = "→ $actionText",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.hapi.hint,
            )
        }
    }
}

/**
 * Extended thinking, drawn as the web's `ReasoningGroup` (`reasoning.tsx`):
 * a rounded card on the reasoning background, 12px above and below
 * (`my-3`), whose one line — a 12px chevron, then "Reasoning" at 12px medium
 * in the hint color, 14px in from the sides and 10px from the top and
 * bottom — opens the reasoning under a hairline: a 1px rule, then the text
 * at 12px from the rule and 14 from the sides, in the foreground color like
 * any other Markdown, in a box at most 60% of the window high that scrolls
 * inside. The initial fold follows the Chat settings `reasoningCollapsed`
 * preference.
 *
 * A part the agent is still writing is the web's live card: it opens itself
 * while it streams, wears the pulsing dot beside its title, and keeps its
 * own tail in view as the text grows. A reader who folds it by hand keeps it
 * folded — streaming never forces it open again — and once the turn ends the
 * card goes quiet: no dot, no auto-open, no inner follow.
 */
@Composable
fun AgentReasoningBlockView(block: AgentReasoningBlock, modifier: Modifier = Modifier) {
    // Read outside the initializer: the rememberSaveable lambda is not
    // composable, and only the *initial* fold follows the preference anyway
    // (stack Chat settings `reasoningCollapsed`; Android ships collapsed).
    val chatSettings = LocalChatSettings.current
    val interactions = LocalChatInteractions.current
    val streaming = block.id in LocalStreamingBlocks.current
    var expanded by rememberSaveable(block.id) { mutableStateOf(chatSettings.reasoningCollapsed.not()) }
    // The reader's own fold, remembered for this block: while it is set the
    // live card stays shut (`reasoningCollapsed` in the web's effect).
    var foldedByReader by rememberSaveable(block.id) { mutableStateOf(false) }
    // Whether the card follows its tail: on when it opens itself, off once
    // the reader drags it away from the bottom.
    var followsTail by remember(block.id) { mutableStateOf(true) }
    LaunchedEffect(streaming, foldedByReader) {
        // web: `if (!isStreaming) return; const nextOpen = !reasoningCollapsed; setIsOpen(nextOpen)`.
        if (!streaming || foldedByReader) return@LaunchedEffect
        expanded = true
        followsTail = true
    }
    LaunchedEffect(block.id, expanded) {
        if (expanded) interactions?.ensureFullMessage?.invoke(block.id)
    }
    val hint = MaterialTheme.hapi.hint
    val chevronRotation by animateFloatAsState(if (expanded) 90f else 0f, label = "reasoning-chevron")
    val divider = MaterialTheme.hapi.divider
    val stateLabel = stringResource(if (expanded) R.string.chat_reasoning_state_expanded else R.string.chat_reasoning_state_collapsed)
    // web: `max-h-[60vh]` — three fifths of the window.
    val bodyMaxHeight = with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.height.toDp() * 0.6f
    }
    val bodyScroll = rememberScrollState()
    // A finger on the card is the reader taking the inside over: the follow
    // stops until they put it back at the bottom.
    LaunchedEffect(bodyScroll, streaming, expanded) {
        bodyScroll.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) followsTail = false
        }
    }
    // web `useLayoutEffect`: a live card holds its tail while the text grows.
    LaunchedEffect(streaming, expanded, block.text, followsTail) {
        if (!streaming || !expanded || !followsTail) return@LaunchedEffect
        bodyScroll.scrollTo(bodyScroll.maxValue)
    }

    // web: `aui-reasoning-group my-3 rounded-2xl bg-[var(--app-reasoning-bg)]`.
    Column(
        modifier
            .testTag("reasoning-card")
            .fillMaxWidth()
            .padding(vertical = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.hapi.reasoningBackground),
    ) {
        // web: `flex items-center gap-1.5 px-3.5 py-2.5 text-xs font-medium text-[var(--app-hint)]`.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) {
                    val next = !expanded
                    expanded = next
                    foldedByReader = !next
                    if (next) followsTail = true
                }
                .semantics { stateDescription = stateLabel }
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag("reasoning-toggle"),
        ) {
            // web: a 12px chevron that turns a quarter once the block is open.
            Icon(
                imageVector = HapiIcons.ReasoningChevron,
                contentDescription = null,
                tint = hint,
                modifier = Modifier.size(12.dp).rotate(chevronRotation),
            )
            Text(
                text = stringResource(R.string.chat_reasoning),
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = hint,
            )
            // web: `{isStreaming && <span className="ml-1 …"><ShimmerDot /></span>}`.
            if (streaming) {
                StreamingPulseDot(modifier = Modifier.padding(start = 4.dp), tint = hint)
            }
        }
        if (expanded) {
            // web `aui-reasoning-scroll`: `border-t px-3.5 py-3` — the rule
            // takes a pixel of the box — and the text is ordinary Markdown, in
            // the foreground color.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = bodyMaxHeight)
                    .verticalScroll(bodyScroll),
            ) {
                Column(
                    modifier = Modifier
                        .testTag("reasoning-body")
                        .fillMaxWidth()
                        .drawBehind {
                            drawLine(
                                color = divider,
                                start = Offset(0f, 0f),
                                end = Offset(size.width, 0f),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }
                        .padding(start = 14.dp, end = 14.dp, top = 13.dp, bottom = 12.dp),
                ) {
                    // The same live-tail rules as prose (P7a): a fence this card
                    // is still writing waits at its source for its closer.
                    val unclosedFence = remember(block.text, streaming) {
                        streaming && MarkdownTransforms.hasUnclosedTrailingFence(block.text)
                    }
                    CompositionLocalProvider(
                        LocalMarkdownStreaming provides MarkdownStreaming(
                            isStreaming = streaming,
                            hasUnclosedFence = unclosedFence,
                        ),
                    ) {
                        Markdown(text = block.text, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun AgentTextBlockPreview() {
    HapiTheme {
        Surface {
            Column(modifier = Modifier.padding(12.dp)) {
                AgentTextBlockView(
                    AgentTextBlock(
                        id = "a1",
                        localId = null,
                        createdAt = 0,
                        invokedAt = null,
                        text = "The failing test was a **cursor regression**:\n\n" +
                            "1. `beforeSeq` lost its `beforeAt` half\n" +
                            "2. the hub returned `reset: true`\n\n" +
                            "```kotlin\nval cursor = MessagePosition(at, seq)\n```",
                        meta = null,
                    ),
                )
                AgentReasoningBlockView(
                    AgentReasoningBlock(
                        id = "r1",
                        localId = null,
                        createdAt = 0,
                        invokedAt = null,
                        text = "The user wants pagination fixed. Let me check the cursor pair first…",
                        meta = null,
                    ),
                )
            }
        }
    }
}
