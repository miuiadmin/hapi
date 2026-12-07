package app.hapi.companion.feature.chat.blocks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hapi.companion.ui.components.HapiIcons
import app.hapi.companion.R
import app.hapi.companion.feature.chat.LocalChatInteractions
import app.hapi.companion.feature.chat.LocalChatSettings
import app.hapi.companion.feature.chat.PermissionRowOverride
import app.hapi.companion.ui.theme.HapiPalette
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.companion.ui.theme.LocalHapiTypeStyles
import app.hapi.companion.ui.theme.HapiTypography
import app.hapi.companion.ui.theme.hapi
import app.hapi.companion.ui.theme.hapiTokens
import app.hapi.protocol.chat.ChatToolCall
import app.hapi.protocol.chat.ToolCallBlock
import app.hapi.protocol.chat.ToolPermission
import app.hapi.protocol.chat.ToolState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Conversation summary; ordinary payloads and sidechains live in screen-owned
 * destinations. Plan proposals start expanded inline before approval controls
 * and retain explicit folding across input updates.
 */
@Composable
fun ToolCallBlockView(block: ToolCallBlock, basePath: String?, modifier: Modifier = Modifier, processSteps: Int? = null) {
    if (isQuestionDetailsTool(block.tool.name)) {
        QuestionToolCard(block, modifier)
    } else {
        ActivityToolCard(block, basePath, modifier, processSteps)
    }
}

@Composable
private fun ActivityToolCard(block: ToolCallBlock, basePath: String?, modifier: Modifier, processSteps: Int?) {
    val tool = block.tool
    val resources = LocalContext.current.resources
    val presentation = remember(tool.name, tool.input, tool.description, basePath, resources) {
        app.hapi.companion.feature.chat.toolSummaryPresentation(tool, basePath, resources)
    }
    val inspection = app.hapi.companion.feature.chat.LocalChatInspection.current
    val steps = processSteps ?: block.children.size.takeIf { app.hapi.companion.feature.chat.opensToolProcess(block) }
    val planProposal = isPlanProposalTool(tool.name)
    // An output-first placeholder can acquire its real tool name later. Open a
    // newly recognized plan, but retain explicit folding across input updates.
    // The *initial* fold follows the P2 Chat `toolCardsCollapsed` preference
    // (default keeps plans expanded — web `codex-exploration-collapsed`'s
    // nearest Android surface is this plan card, the only inline-foldable
    // tool content; groups and ordinary calls open the inspector).
    // Read outside the initializer: the rememberSaveable lambda is not
    // composable, and only the *initial* fold follows the preference anyway.
    val chatSettings = LocalChatSettings.current
    var expanded by rememberSaveable(block.id, planProposal, chatSettings.toolCardDisplayMode) {
        mutableStateOf(
            planProposal && (
                chatSettings.toolCardDisplayMode == app.hapi.companion.feature.settings.ToolCardDisplayMode.DETAILED ||
                    !chatSettings.toolCardsCollapsed
                ),
        )
    }

    val pendingApproval = tool.permission?.takeIf { it.status == "pending" }
    val interactions = LocalChatInteractions.current
    LaunchedEffect(block.id, planProposal, expanded) {
        if (planProposal && expanded) interactions?.ensureFullMessage?.invoke(block.id)
    }

    ToolCardSurface(modifier) {
        Column {
            // A plan's body is inline, as on the web, whose card keeps the
            // details chevron: tapping the header opens the tool's details
            // (the web: a dialog with the proposal, its input and result).
            // The chevron only turns into a fold mark, and the tap into a
            // fold, when the Chat settings ask for plan cards to start folded
            // (Android's own setting).
            ToolSummaryRow(
                presentation, tool.state, expanded = expanded.takeIf { planProposal && chatSettings.toolCardsCollapsed },
                tool = tool,
                // The card under the header owns the pending state ("Waiting for
                // approval…" inside it); a "pending" chip beside it would repeat it (iOS showsStatus).
                showStatus = pendingApproval == null,
                onClick = {
                    if (planProposal && chatSettings.toolCardsCollapsed) expanded = !expanded else inspection?.openTool(block.id)
                },
            )

            // A to-do or plan tool that has a checklist shows it in the card,
            // as on the web (`TodoWriteView`, `UpdatePlanView`).
            val checklist = isChecklistTool(tool.name) && hasChecklist(tool.input)
            if ((planProposal && expanded) || checklist) {
                // web: a `px-3 pb-3 pt-1` box around the body, 4px further
                // down (`mt-1`) under a detail line.
                ToolCallBody(
                    tool = tool,
                    basePath = basePath,
                    modifier = Modifier.padding(
                        start = 12.dp, end = 12.dp, bottom = 12.dp,
                        top = if (presentation.subtitle == null) 4.dp else 8.dp,
                    ),
                    showSourceToggle = false,
                    checklistOnly = checklist,
                )
            }

            if (planProposalMarkdown(tool) != null) {
                interactions?.let { CodexPlanActionsView(planId = tool.id, interactions = it) }
            }

            tool.permission?.let { permission ->
                if (pendingApproval != null && interactions != null) {
                    // Web `CardContent` (`px-3 pb-3 pt-1`) around `PermissionFooter`.
                    Box(Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp)) {
                        PendingPermissionFooter(
                            tool = tool, requestId = permission.id, flavor = interactions.flavor,
                            override = interactions.permissionOverrides[permission.id],
                            onAction = interactions.resolvePermission,
                        )
                    }
                } else PermissionStateFooter(permission, tool)
            }
            if (steps != null) {
                ToolCardLink(
                    text = stringResource(R.string.chat_view_process, steps),
                    onClick = { inspection?.openTool(block.id) },
                )
            }
        }
    }
}

/** Neutral rounded card shared by tool, group and approval rows: the web's `--app-tool-card-bg` at `rounded-[20px]`. */
@Composable
internal fun ToolCardSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.hapi.cardSurface,
        modifier = modifier.fillMaxWidth(),
        content = content,
    )
}

/** Caption-sized navigation row inside a tool card ("View process · 4 steps ›"). */
@Composable
private fun ToolCardLink(text: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 40.dp)
            .padding(horizontal = 12.dp),
    ) {
        Text(
            text, style = HapiTypography.rowSubtitle, color = MaterialTheme.hapi.textSecondary,
            modifier = Modifier.weight(1f),
        )
        // web `DetailsIcon`: a 16px chevron.
        Icon(
            HapiIcons.ToolDetails, contentDescription = null,
            tint = MaterialTheme.hapi.textSecondary, modifier = Modifier.size(16.dp),
        )
    }
}

/**
 * One tool summary: the web tool card's header — the tool's glyph, a 14/17.5
 * medium title that wraps as any text does, a monospace detail line under it
 * (where there is one), the elapsed time, the status ring and the chevron.
 * At large font scales the trailing icons move under the text.
 */
@Composable
internal fun ToolSummaryRow(
    presentation: app.hapi.companion.feature.chat.ToolCardPresentation,
    state: String,
    expanded: Boolean? = null,
    showStatus: Boolean = true,
    /** The call whose timing closes the title line; null leaves it out. */
    tool: ChatToolCall? = null,
    onClick: () -> Unit,
) {
    ToolSummaryLayout(
        icon = presentation.icon,
        title = presentation.title,
        subtitle = presentation.subtitle,
        expanded = expanded,
        onClick = onClick,
    ) {
        // The web lists a finished tool with its duration and a green check.
        tool?.let { ToolTiming(it) }
        if (showStatus) ToolStatusIndicator(state)
    }
}

/**
 * [title] with a word joiner (U+2060) after every `/`, which is where the
 * web's engine never ends a line and Android's does. Zero width, and the
 * caller keeps the text as written for whatever reads it.
 */
internal fun unbrokenPaths(title: String): String =
    if ('/' in title) title.replace("/", "/\u2060") else title

@Composable
internal fun ToolSummaryLayout(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    expanded: Boolean? = null,
    onClick: () -> Unit,
    status: @Composable () -> Unit,
) {
    val stacked = LocalDensity.current.fontScale >= 1.5f
    val tokens = MaterialTheme.hapiTokens
    val hint = MaterialTheme.hapi.hint
    // The web tool card header (`CardHeader p-3`, `pb-2` under a detail line):
    // 12px of padding — 8px below when there is a detail line — then a column
    // (`flex-1 flex-col gap-1`) of a row and, 4px under it, the detail line.
    // The row: a 14px glyph 8px before a 14/17.5 medium title (`break-words`:
    // it wraps). The detail line starts where the column does, under the glyph
    // too, in monospace at 12/16 (`font-mono text-xs text-[tool-card-subtitle]
    // break-all`). The trailing icons sit beside the column, centred on it,
    // 2px up when there is a detail line.
    Column(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 38.dp)
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = if (subtitle == null) 12.dp else 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // The web's glyph for the tool, 14px, stroked at 1.8.
                    Icon(
                        imageVector = icon, contentDescription = null, tint = tokens.toolCardAccent,
                        modifier = Modifier.padding(top = 1.75.dp, end = 8.dp).size(14.dp),
                    )
                    // web: `break-words`. Chrome never breaks a line after a
                    // `/`, so a path in the title is one word, cut where it
                    // stops fitting; Android's line breaker breaks after every
                    // `/`. A word joiner after each keeps it whole, and the
                    // node still reads as written.
                    Text(
                        unbrokenPaths(title),
                        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 17.5.sp, fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = if (stacked) 2 else Int.MAX_VALUE,
                        overflow = if (stacked) TextOverflow.Ellipsis else TextOverflow.Clip,
                        modifier = Modifier
                            .weight(1f)
                            .clearAndSetSemantics { text = AnnotatedString(title) },
                    )
                }
                subtitle?.let {
                    Text(
                        it,
                        style = HapiTypography.code.copy(fontSize = 12.sp, lineHeight = 16.sp),
                        color = tokens.toolCardSubtitle,
                        maxLines = if (stacked) 2 else Int.MAX_VALUE,
                        overflow = if (stacked) TextOverflow.Ellipsis else TextOverflow.Clip,
                    )
                }
            }
            if (!stacked) SummaryTrailing(expanded, status, if (subtitle == null) Modifier else Modifier.offset(y = -2.dp))
        }
        if (stacked) Row(Modifier.padding(start = 22.dp, top = 6.dp)) { SummaryTrailing(expanded, status) }
    }
}

@Composable
private fun SummaryTrailing(expanded: Boolean?, status: @Composable () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        status()
        // web `DetailsIcon`; an expanded card (Android's inline body) points down.
        Icon(
            imageVector = if (expanded == true) HapiIcons.ChevronDown else HapiIcons.ToolDetails,
            contentDescription = null,
            tint = MaterialTheme.hapi.hint,
            modifier = Modifier.size(16.dp),
        )
    }
}

/**
 * The web's `ToolStatusIcon`: a 12px glyph and no label — a ring that turns
 * while the tool runs, an amber lock while it waits on the operator, a red
 * crossed circle when it failed, a green circled check when it is done.
 */
@Composable
internal fun ToolStatusIndicator(state: String) {
    // Tailwind's `animate-spin`: one turn a second, in a straight line.
    val turn by rememberInfiniteTransition(label = "tool-running").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing)),
        label = "tool-running-turn",
    )
    when (state) {
        ToolState.RUNNING -> Icon(
            imageVector = HapiIcons.ToolStatusRunning,
            contentDescription = stringResource(R.string.chat_tool_status_running),
            tint = MaterialTheme.hapi.hint,
            modifier = Modifier.size(12.dp).rotate(turn),
        )
        ToolState.PENDING -> Icon(
            imageVector = HapiIcons.ToolStatusPending,
            contentDescription = stringResource(R.string.chat_tool_status_pending),
            tint = HapiPalette.amber600,
            modifier = Modifier.size(12.dp),
        )
        ToolState.ERROR -> Icon(
            imageVector = HapiIcons.ToolStatusError,
            contentDescription = stringResource(R.string.chat_tool_status_error),
            tint = HapiPalette.red600,
            modifier = Modifier.size(12.dp),
        )
        else -> Icon(
            imageVector = HapiIcons.ToolStatusDone,
            contentDescription = stringResource(R.string.chat_tool_status_done),
            tint = HapiPalette.emerald600,
            modifier = Modifier.size(12.dp),
        )
    }
}

/**
 * What the card shows of its request when no answer can be given here, or
 * once none is waited for (web `permissionFooterContent` and the two other
 * renderings of `PermissionFooter`): the line that says it is waiting; one
 * line for a request resolved elsewhere; the reason, in a red block, for a
 * refusal or a cancellation that gave one; and nothing for an approval or a
 * refusal without a reason — the card's own status shows that. Each sits in
 * the web's `CardContent` (`px-3 pb-3 pt-1`), `mt-2` under what precedes it.
 */
@Composable
private fun PermissionStateFooter(permission: ToolPermission, tool: ChatToolCall) {
    val reason = permission.reason?.takeIf { it.isNotBlank() }
    val summary = when {
        permission.status == "pending" -> stringResource(R.string.tool_waiting_for_approval)
        permission.status == "resolved" -> stringResource(R.string.tool_resolved)
        permission.status == "canceled" && isQuestionDetailsTool(tool.name) ->
            stringResource(R.string.tool_canceled) + (reason?.let { ": $it" } ?: "")
        permission.status == "denied" || permission.status == "canceled" -> {
            // The reason alone, in red; nothing at all when there is none.
            if (reason != null) {
                Box(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)) {
                    PermissionReplyError(reason)
                }
            }
            return
        }
        else -> return
    }
    Box(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)) {
        Text(text = summary, style = HapiTypography.wholeLines(HapiTypography.caption), color = MaterialTheme.hapi.hint)
    }
}

// -------------------------------------------------------------- previews --

internal fun previewToolCall(
    id: String,
    name: String,
    state: String = ToolState.COMPLETED,
    input: Map<String, String> = emptyMap(),
    permission: ToolPermission? = null,
): ToolCallBlock = ToolCallBlock(
    id = id,
    localId = null,
    createdAt = 0,
    invokedAt = null,
    tool = ChatToolCall(
        id = id,
        name = name,
        state = state,
        input = JsonObject(input.mapValues { (_, value) -> JsonPrimitive(value) }),
        createdAt = 0,
        description = null,
        permission = permission,
    ),
    children = emptyList(),
    meta = null,
)

@Preview(showBackground = true)
@Composable
private fun ToolCallBlockPreview() {
    HapiTheme {
        Surface {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ToolCallBlockView(
                    previewToolCall("t1", "Bash", ToolState.RUNNING, mapOf("command" to "bun test --watch")),
                    basePath = null,
                )
                ToolCallBlockView(
                    previewToolCall("t2", "Read", input = mapOf("file_path" to "/repo/web/src/chat/reducer.ts")),
                    basePath = "/repo",
                )
                ToolCallBlockView(
                    previewToolCall(
                        "t3",
                        "Bash",
                        ToolState.PENDING,
                        mapOf("command" to "rm -rf build"),
                        permission = ToolPermission(
                            id = "p1",
                            status = "pending",
                            presence = setOf("id", "status"),
                        ),
                    ),
                    basePath = null,
                )
            }
        }
    }
}

