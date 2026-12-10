package app.hapi.companion.feature.chat.blocks

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hapi.companion.R
import app.hapi.companion.feature.chat.LocalChatInteractions
import app.hapi.companion.feature.chat.rememberMessageTimestamp
import app.hapi.companion.ui.components.FitCentered
import app.hapi.companion.ui.components.FlexRow
import app.hapi.companion.ui.components.HapiIcons
import app.hapi.companion.ui.markdown.Markdown
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.companion.ui.theme.HapiTypography
import app.hapi.companion.ui.theme.hapi
import app.hapi.companion.ui.theme.hapiTokens
import app.hapi.protocol.chat.AgentEvent
import app.hapi.protocol.chat.AgentEventBlock
import app.hapi.protocol.chat.getCompactionPresentation
import app.hapi.protocol.chat.getEventPresentation
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The `'event'` family (ready / limits / compaction / switch / errors / turn
 * duration / …), drawn as the web draws it (`HappySystemMessage`): a
 * compaction with a summary or token facts is the `CompactSummaryCard`,
 * anything else is the one centred status line. Wording comes
 * from the shared protocol presentation (`getEventPresentation`),
 * the web `chat/presentation.ts` port), and its icon is an emoji the web shows
 * as-is — so does this, in the system's emoji font.
 */
/**
 * A time inside a 12/16 line, as the web's `MessageTimestamp` without
 * `leading-none` is (`text-[10px]` under `text-xs`): 10px type on a line of
 * 10 × 4/3, and narrow enough to wrap when the row is tight.
 */
private val lineTime = HapiTypography.wholeLines(
    HapiTypography.caption.copy(fontSize = 10.sp, lineHeight = (40f / 3).sp, fontFeatureSettings = "tnum"),
)

@Composable
fun AgentEventBlockView(block: AgentEventBlock, modifier: Modifier = Modifier) {
    val compact = remember(block) { getCompactionPresentation(block.event) }
    if (compact != null && (compact.hasSummary || compact.tokenDelta != null)) {
        var expanded by rememberSaveable(block.id) { mutableStateOf(false) }
        val interactions = LocalChatInteractions.current
        LaunchedEffect(block.id, expanded) {
            if (expanded) interactions?.ensureFullMessage?.invoke(block.id)
        }
        val hint = MaterialTheme.hapi.hint
        val tokens = MaterialTheme.hapiTokens
        // (Lines whole, as the web's 16px line boxes are.)
        val body = HapiTypography.wholeLines(MaterialTheme.typography.bodySmall)
        // A message is padded 4px above and below; the card is a block at most
        // 92% of the row wide, centred: `mx-auto max-w-[92%] rounded-lg border
        // border-[app-border] bg-[app-subtle-bg] px-3 py-2`.
        Box(modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
            // The border is drawn outside the padding, as a CSS border takes
            // a pixel of the box: 1px, then the 12px of `px-3 py-2`.
            Surface(
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .border(1.dp, tokens.border, RoundedCornerShape(8.dp))
                    .testTag("compaction-card-${block.id}"),
                shape = RoundedCornerShape(8.dp),
                color = tokens.subtleBg,
            ) {
                Box(Modifier.padding(1.dp)) {
                Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp)) {
                    // The header is a button when there is a summary to open —
                    // the header alone (web: the `button` is the flex row, the
                    // summary under it is not part of it); its 8px of padding
                    // above is in the button's reach, since the row can be one
                    // 16px line.
                    // What TalkBack says of the fold: the app's own words, so
                    // it is said in the reader's language (P6f; it was the
                    // English "Expanded"/"Collapsed" for every locale).
                    val foldState = stringResource(
                        if (expanded) R.string.chat_reasoning_state_expanded else R.string.chat_reasoning_state_collapsed,
                    )
                    val header = if (compact.hasSummary) {
                        Modifier
                            .clickable(role = Role.Button) { expanded = !expanded }
                            .semantics { stateDescription = foldState }
                            .testTag("compaction-header-${block.id}")
                    } else {
                        Modifier.testTag("compaction-header-${block.id}")
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .then(header)
                            .padding(top = 8.dp),
                    ) {
                        // 📦, "Context compacted" in medium, "· <delta>", the time
                        // and — when there is a summary — a chevron at the far
                        // end that turns around once the summary is open.
                        FlexRow(Modifier.fillMaxWidth(), gap = 6.dp, fill = true) {
                            StatusEmoji("\uD83D\uDCE6", Modifier.noShrink())
                            Text("Context compacted", style = body.copy(fontWeight = FontWeight.Medium), color = hint)
                            compact.tokenDelta?.let { Text("· $it", style = body, color = hint) }
                            Text(
                                text = rememberMessageTimestamp(block.createdAt),
                                style = lineTime,
                                color = hint,
                            )
                            if (compact.hasSummary) Icon(
                                imageVector = HapiIcons.ChevronDown,
                                contentDescription = null,
                                tint = hint,
                                modifier = Modifier
                                    .noShrink()
                                    .autoStart()
                                    .size(14.dp)
                                    .rotate(if (expanded) 180f else 0f)
                                    // (Drawn, not read: a tag is the node's one property.)
                                    .clearAndSetSemantics { this.testTag = "compaction-chevron" },
                            )
                        }
                    }
                    if (compact.hasSummary && expanded) Markdown(
                        text = compact.summary,
                        // web: `max-h-96 overflow-y-auto pr-1`.
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 384.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(end = 4.dp)
                            .testTag("compaction-summary-${block.id}"),
                    )
                }
            }
        }
        }
        return
    }
    val presentation = remember(block) { getEventPresentation(block.event) }
    val hint = MaterialTheme.hapi.hint
    val body = HapiTypography.wholeLines(MaterialTheme.typography.bodySmall)
    val time = lineTime
    // web `SystemStatusLine`: a message padded 4px above and below, its line
    // centred and at most 92% of the row wide — `mx-auto w-fit max-w-[92%] px-2
    // text-center text-xs text-[app-hint] opacity-80` — one flex row of the
    // event's emoji, the text 4px on, the time (`inline-flex items-center
    // gap-1`). A long text wraps inside its own box; the emoji and the time
    // keep their width either way.
    Box(
        modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        FitCentered {
            FlexRow(
                modifier = Modifier.padding(horizontal = 8.dp).alpha(0.8f),
                gap = 4.dp,
            ) {
                presentation.icon?.let { StatusEmoji(it, Modifier.noShrink()) }
                Text(text = presentation.text, style = body, color = hint, textAlign = TextAlign.Center)
                // web `MessageTimestamp`: the event's own time, 10px on a 13.3px
                // line; a time with its date in it wraps when the row is tight.
                Text(
                    text = rememberMessageTimestamp(block.createdAt), style = time, color = hint,
                    modifier = Modifier.testTag("status-time"),
                )
            }
        }
    }
}

private fun previewEvent(vararg pairs: Pair<String, String>): AgentEvent =
    AgentEvent.of(JsonObject(pairs.associate { (k, v) -> k to JsonPrimitive(v) }))

@Preview(showBackground = true)
@Composable
private fun AgentEventBlockPreview() {
    HapiTheme {
        Surface {
            Column(modifier = Modifier.padding(vertical = 8.dp)) {
                listOf(
                    previewEvent("type" to "switch", "mode" to "remote"),
                    previewEvent("type" to "compact"),
                    previewEvent("type" to "error", "message" to "Agent process exited unexpectedly"),
                    previewEvent("type" to "title-changed", "title" to "Pagination fix"),
                ).forEachIndexed { index, event ->
                    AgentEventBlockView(
                        AgentEventBlock(
                            id = "e$index",
                            createdAt = 0,
                            invokedAt = null,
                            event = event,
                            meta = null,
                        ),
                    )
                }
            }
        }
    }
}

/**
 * An event's emoji as the web shows it: in a 15px box of a 12px line (the
 * system emoji font draws larger than the web's at the same size, so it is
 * drawn a little smaller), and not part of the line's text.
 */
@Composable
private fun StatusEmoji(emoji: String, modifier: Modifier = Modifier) {
    Text(
        text = emoji,
        style = HapiTypography.wholeLines(MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp)),
        color = MaterialTheme.hapi.hint,
        textAlign = TextAlign.Center,
        // (Drawn, not read: a tag is the node's one property.)
        modifier = modifier.width(15.dp).clearAndSetSemantics { this.testTag = "status-emoji" },
    )
}
