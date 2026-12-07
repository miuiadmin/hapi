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
import app.hapi.companion.ui.markdown.Markdown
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

/** Assistant prose: full-width markdown (strips/renders AGENT_NOTIFY_SUMMARY per hub setting). */
@Composable
fun AgentTextBlockView(block: AgentTextBlock, modifier: Modifier = Modifier) {
    val showSummary = LocalChatInteractions.current?.showSessionSummaryInChat == true
    val split = remember(block.text) { NotifySummaryParser.splitNotifySummary(block.text) }
    val displayMarkdown = remember(block.text, split) {
        split?.visibleText ?: NotifySummaryParser.stripNotifySummaryFooter(block.text)
    }
    val footerSummary = if (showSummary) split?.summary else null
    Column(modifier = modifier.fillMaxWidth()) {
        if (displayMarkdown.isNotEmpty() || footerSummary == null) {
            Markdown(text = displayMarkdown, modifier = Modifier.fillMaxWidth())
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
 * preference. (The web adds a pulsing dot there while the part streams;
 * Android's block does not know yet whether it is streaming.)
 */
@Composable
fun AgentReasoningBlockView(block: AgentReasoningBlock, modifier: Modifier = Modifier) {
    // Read outside the initializer: the rememberSaveable lambda is not
    // composable, and only the *initial* fold follows the preference anyway
    // (stack Chat settings `reasoningCollapsed`; Android ships collapsed).
    val chatSettings = LocalChatSettings.current
    val interactions = LocalChatInteractions.current
    var expanded by rememberSaveable(block.id) { mutableStateOf(chatSettings.reasoningCollapsed.not()) }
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
                .clickable(role = Role.Button) { expanded = !expanded }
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
        }
        if (expanded) {
            // web `aui-reasoning-scroll`: `border-t px-3.5 py-3` — the rule
            // takes a pixel of the box — and the text is ordinary Markdown, in
            // the foreground color.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = bodyMaxHeight)
                    .verticalScroll(rememberScrollState()),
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
                    Markdown(text = block.text, modifier = Modifier.fillMaxWidth())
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
