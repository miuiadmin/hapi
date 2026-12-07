package app.hapi.companion.feature.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import app.hapi.companion.ui.components.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hapi.companion.ui.components.HapiIcons
import app.hapi.companion.ui.theme.hapiTokens
import app.hapi.companion.R
import app.hapi.companion.feature.chat.blocks.HistoryActionsRow
import app.hapi.companion.feature.chat.blocks.UserTextBlockView
import app.hapi.companion.feature.chat.share.ShareTurnSelection
import app.hapi.data.store.ChatHistoryPagingState
import app.hapi.protocol.chat.AggregatedAssistantMeta
import app.hapi.protocol.chat.AgentReasoningBlock
import app.hapi.protocol.chat.CliOutputBlock
import app.hapi.protocol.chat.CodexReviewBlock
import app.hapi.protocol.chat.GeneratedImageBlock
import app.hapi.protocol.chat.ToolCallBlock
import app.hapi.protocol.chat.ToolGroupBlock
import app.hapi.protocol.chat.UserTextBlock
import app.hapi.protocol.chat.VisibleChatBlock
import app.hapi.protocol.chat.buildMessageMetadataLabels
import app.hapi.protocol.chat.messageMetadataForBlock
import app.hapi.protocol.chat.threadKey
import app.hapi.protocol.chat.visibleBlockRole
import app.hapi.protocol.wire.SessionReadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private const val HISTORY_KEY = "chat-history-control"

/** The key of the thread's waiting row, which follows the thread's own messages. */
private fun waitingKey(id: String) = "chat-waiting-$id"

/** What the thread's waiting row can do: the pending panel's callbacks. */
internal data class WaitingRowActions(
    val steer: (String) -> Unit = {},
    val deliverNow: (String) -> Unit = {},
    val retry: (String) -> Unit = {},
    val edit: (String) -> Unit = {},
    val cancel: (String) -> Unit = {},
)

private data class TranscriptItem(val block: VisibleChatBlock) {
    val id: String get() = block.stableId
}

/** Positive-order keys preserve the TOP reading anchor, including tall rows
 * whose bottom is still streaming. No prepend invokes scrollToItem. */
@Composable
internal fun ChatTranscript(
    state: ChatUiState,
    paging: ChatHistoryPagingState,
    jumpToken: Long,
    jumpingLatest: Boolean,
    onViewport: (Boolean, Boolean) -> Unit,
    onLayout: (Long, Boolean) -> Unit,
    onRetryHistory: () -> Unit,
    onJumpToLatest: () -> Unit,
    foreground: Boolean = true,
    onTailDisplayed: (Long?, SessionReadState?) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    readingState: TranscriptReadingState = rememberTranscriptReadingState(state.sessionId),
    messageAggregates: Map<String, AggregatedAssistantMeta> = emptyMap(),
    onShowMessageInfo: (VisibleChatBlock) -> Unit = {},
    onShareTurn: (VisibleChatBlock) -> Unit = {},
    onBranchMessage: ((localId: String?, messageId: String?) -> Unit)? = null,
    /**
     * The message on its way to the agent that the thread shows after its own
     * messages, for as long as the agent has not taken it (web
     * `PendingUserMessages`): at most one, the first in line while the agent is free.
     */
    waitingRow: ThreadWaitingRow? = null,
    waitingActions: WaitingRowActions = WaitingRowActions(),
) {
    val rowState = rememberSaveableStateHolder()
    val stateKeys = remember(state.sessionId) { mutableSetOf<String>() }
    val rows = remember(state.blocks) { state.blocks.map(::TranscriptItem) }
    val heights = remember(state.sessionId) { mutableMapOf<String, Int>() }
    // The history row's own height, as last laid out (the 1px anchor while it draws nothing).
    var historyHeight by remember(state.sessionId) { mutableIntStateOf(0) }
    val responseFooters = remember(state.blocks, messageAggregates) {
        buildResponseFooters(state.blocks, messageAggregates)
    }
    // Where the web's messages start and end among the rows (see [messageLayout]).
    val messages = remember(rows) { messageLayout(rows.map { it.block }) }
    val density = LocalDensity.current
    val estimatedHeight = with(density) { 100.dp.roundToPx() }
    val isDragged by listState.interactionSource.collectIsDraggedAsState()
    // Restore intent with LazyListState, otherwise the first tail effect
    // overwrites a saved history position on navigation/activity recreation.
    var followsTail by readingState::followsTail
    var consumedJumpToken by rememberSaveable(state.sessionId) { mutableLongStateOf(0) }
    var correctingTail by remember(state.sessionId) { mutableStateOf(false) }
    var renderedHistoryVersion by remember(state.sessionId) { mutableLongStateOf(-1) }
    var renderedMessagesVersion by remember(state.sessionId) { mutableLongStateOf(-1) }
    val currentRows by rememberUpdatedState(rows)
    // The waiting row is the list's last item while there is one; the list's checks below count on it.
    val currentWaiting by rememberUpdatedState(waitingRow)
    val currentWaitingKey = waitingRow?.let { waitingKey(it.id) }
    // How the waiting row arrives if it is new (web `playUserBubbleEntrance`):
    // said once as it first shows, from whether the reader is at the bottom then.
    val sendEntrance = waitingRow?.let { waiting ->
        remember(waiting.id) { SendEntrance(arrived = waiting.arrived, following = followsTail) }
    }
    val currentEntrance by rememberUpdatedState(sendEntrance)
    val rowIDs = remember(rows) { rows.mapTo(mutableSetOf()) { it.id } }
    val currentIDs by rememberUpdatedState(rowIDs)
    val currentState by rememberUpdatedState(state)
    val currentJumpToken by rememberUpdatedState(jumpToken)
    val reportViewport by rememberUpdatedState(onViewport)
    val reportLayout by rememberUpdatedState(onLayout)
    val reportTail by rememberUpdatedState(onTailDisplayed)
    val isForeground by rememberUpdatedState(foreground)
    // A row that waits for the tail to say how it arrives, and nothing does in
    // time (the tail had nothing to move, or the reader is holding the list):
    // it rises all the same, and is never left unseen.
    LaunchedEffect(sendEntrance) {
        val entrance = sendEntrance ?: return@LaunchedEffect
        if (entrance.mode.value != SendEntranceMode.Hidden) return@LaunchedEffect
        val settled = withTimeoutOrNull(SendEntrance.PATIENCE_MS) {
            snapshotFlow { entrance.mode.value }.first { it != SendEntranceMode.Hidden }
        }
        if (settled == null) entrance.settle(room = false)
    }
    // The list's part of a slide: it was put the row gap short of its bottom
    // as the tail moved for the row, and settles onto it. Left wherever it is
    // if the reader takes the list meanwhile.
    val entranceMode = sendEntrance?.mode?.value
    LaunchedEffect(sendEntrance, entranceMode, followsTail) {
        val entrance = sendEntrance ?: return@LaunchedEffect
        if (!followsTail || entranceMode != SendEntranceMode.Sliding) return@LaunchedEffect
        entrance.settleList(listState, with(density) { ROW_GAP_DP.dp.toPx() })
    }

    LaunchedEffect(state.sessionId, listState) {
        var lastVersion = -1L
        var lastDisplayedRevision: Long? = null
        var readerWasScrolling = false
        var previousIDs = emptySet<String>()
        var previousVisibleHeight = 0
        var lastReadingDemand: Pair<Boolean, Boolean>? = null
        snapshotFlow {
            val info = listState.layoutInfo
            val current = currentRows
            val height = info.viewportEndOffset - info.viewportStartOffset
            // Wait until visible keys occupy their NEW indices. A same-size
            // bounded-window replacement is not identified by count alone.
            val waiting = currentWaiting != null
            val matches = info.totalItemsCount == current.size + 1 + (if (waiting) 1 else 0) &&
                info.visibleItemsInfo.all { item ->
                    when {
                        item.index == 0 -> item.key == HISTORY_KEY
                        waiting && item.index == current.size + 1 -> item.key == currentWaitingKey
                        else -> current.getOrNull(item.index - 1)?.id == item.key
                    }
                }
            var distance = listState.firstVisibleItemScrollOffset
            for (index in 0 until listState.firstVisibleItemIndex) {
                // Measured row heights include their role-based top gap.
                distance += if (index == 0) historyHeight
                    else heights[current.getOrNull(index - 1)?.id] ?: estimatedHeight
                if (distance > height) break
            }
            val short = !listState.canScrollBackward && !listState.canScrollForward
            LayoutReport(
                version = currentState.historyVersion,
                readRevision = currentState.readThroughRevision.takeIf { isForeground &&
                    !currentState.isSyncingTail && currentState.warning == null && !currentState.requiresLatestReset },
                matches = matches && renderedHistoryVersion == currentState.historyVersion &&
                    renderedMessagesVersion == currentState.messagesVersion &&
                    height > 0 && info.visibleItemsInfo.isNotEmpty(),
                short = short,
                nearTop = !listState.canScrollBackward || distance <= height,
                atBottom = !listState.canScrollForward,
                scrolling = listState.isScrollInProgress,
                ownScroll = correctingTail,
                following = followsTail,
                ids = currentIDs,
                visibleHeight = info.visibleItemsInfo.sumOf { it.size },
            )
        }.collect { report ->
            if (report.readRevision == null || !report.following || !report.atBottom || report.scrolling) {
                lastDisplayedRevision = null
            }
            if (!report.matches) return@collect
            if (report.scrolling && !report.ownScroll) {
                readerWasScrolling = true
                followsTail = false
            } else if (!report.scrolling && readerWasScrolling) {
                followsTail = report.atBottom
                readerWasScrolling = false
            }
            val demand = followsTail to (report.short || (!followsTail && report.nearTop))
            if (demand != lastReadingDemand) {
                lastReadingDemand = demand
                reportViewport(demand.first, demand.second)
            }
            if (report.readRevision != null && followsTail && report.atBottom && !report.scrolling &&
                report.readRevision != lastDisplayedRevision) {
                lastDisplayedRevision = report.readRevision
                reportTail(report.readRevision, currentState.renderedReadState)
            }
            if (report.version != lastVersion) {
                val progress = report.ids.any { it !in previousIDs } ||
                    (report.ids == previousIDs && report.visibleHeight > previousVisibleHeight + 1)
                lastVersion = report.version
                reportLayout(report.version, progress)
            }
            previousIDs = report.ids
            previousVisibleHeight = report.visibleHeight
        }
    }

    LaunchedEffect(isDragged) {
        if (isDragged) {
            followsTail = false
            // Publish history mode at gesture start, before a live update can
            // use tail-mode trimming while the reader is moving away.
            // snapshotFlow observes followsTail and reports actual demand;
            // do not cancel a valid near-top load on every new finger-down.
        }
    }
    LaunchedEffect(state.sessionId, jumpToken) {
        if (jumpToken > 0 && jumpToken != consumedJumpToken) followsTail = true
        // Tokens are scoped to the ViewModel; it may restart at zero after
        // process recreation. Rebase without treating zero as a jump.
        consumedJumpToken = jumpToken
    }

    // layoutInfo changes on every scroll frame. Reading it in composition
    // invalidates the ENTIRE transcript, even while browsing old messages.
    // Observe tail geometry in an effect instead; drop geometry observation
    // altogether while not following. collectLatest cancels our correction
    // immediately when a reader takes over the scroll.
    LaunchedEffect(state.sessionId, listState) {
        snapshotFlow {
            if (!followsTail || isDragged) null else {
                // A sent message settling in leaves the list the row gap short
                // of its bottom on purpose; that is not the tail's to correct.
                if (currentEntrance?.settling == true) null else {
                val info = listState.layoutInfo
                // The waiting row, when there is one, is what the tail follows to.
                val lastIndex = currentRows.size + (if (currentWaiting != null) 1 else 0)
                TailLayout(
                    lastIndex = lastIndex,
                    itemCount = info.totalItemsCount,
                    viewportHeight = info.viewportSize.height,
                    lastHeight = info.visibleItemsInfo.lastOrNull()?.takeIf { it.index == lastIndex }?.size,
                    canScrollForward = listState.canScrollForward,
                    messagesVersion = currentState.messagesVersion,
                    jumpToken = currentJumpToken,
                )
                }
            }
        }.collectLatest { tail ->
            if (tail == null || tail.lastIndex == 0 || tail.viewportHeight == 0 ||
                tail.itemCount != tail.lastIndex + 1) return@collectLatest
            val gapPx = with(density) { ROW_GAP_DP.dp.toPx() }
            // How much of the thread is above the viewport's top edge, as far
            // as rows have been measured (the web's `scrollHeight - clientHeight`).
            fun distanceAbove(): Int {
                val info = listState.layoutInfo
                var distance = info.beforeContentPadding + listState.firstVisibleItemScrollOffset
                for (index in 0 until listState.firstVisibleItemIndex) {
                    distance += if (index == 0) historyHeight
                        else heights[currentRows.getOrNull(index - 1)?.id] ?: estimatedHeight
                }
                return distance
            }
            if (!tail.canScrollForward && tail.lastHeight != null) {
                val entrance = currentEntrance
                // The last row is in place: nothing for the tail to do. It is also the moment
                // a row that just arrived knows how it arrives (the tail's correction for it
                // is cut short by this very look, so it is said here and not after it): with a
                // row and two gaps of thread above what is shown (web `roomToGlide`), the list
                // settles by its last gap with the bubble at 96%; otherwise the bubble rises
                // and fades in.
                // The row's own height counts the gap above it (its padding).
                if (entrance?.mode?.value == SendEntranceMode.Hidden && tail.lastHeight > 0) {
                    val glide = tail.lastHeight.toFloat()
                    val room = roomToGlide(distanceAbove().toFloat(), glide, gapPx)
                    entrance.settle(room = room, glidePx = glide)
                    if (room) entrance.beginSettling(listState, gapPx)
                }
                return@collectLatest
            }
            // Geometry notifications can arrive during placement. Queue the
            // correction outside that pass; scrollToItem forces remeasurement.
            withContext(Dispatchers.Main) {
                if (!followsTail || isDragged) return@withContext
                correctingTail = true
                try {
                    // Includes the fixed history header. The large offset
                    // clamps to the end even for a multi-screen last message.
                    listState.scrollToItem(tail.lastIndex, Int.MAX_VALUE)
                } finally {
                    correctingTail = false
                }
            }
        }
    }
    LaunchedEffect(rows) {
        val live = rows.mapTo(mutableSetOf()) { it.id }
        heights.keys.retainAll(live)
        // Inspectors own their state; only retained transcript rows need leases here.
        val retained = live
        (stateKeys - retained).forEach(rowState::removeState)
        stateKeys.retainAll(retained)
        stateKeys.addAll(retained)
    }

    Box(modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().testTag("chat-transcript").layout { measurable, constraints ->
                // A same-key page can still resize rows. Reading the version
                // here forces a measure/placement pass even for a hidden-only
                // page; acknowledging composition alone is too early.
                val version = state.historyVersion
                val messagesVersion = state.messagesVersion
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    placeable.place(0, 0)
                    renderedHistoryVersion = version
                    renderedMessagesVersion = messagesVersion
                }
            },
            // web: the thread's content box is `p-3`, and its messages sit
            // 12px apart (`happy-thread-messages gap-3`), the first right under
            // the padding.
            contentPadding = PaddingValues(vertical = 12.dp),
            // web: the thread is a column from the top — a short conversation
            // starts under the padding, it does not sink to the composer.
            verticalArrangement = Arrangement.Top,
        ) {
            // The row stays first (the list's indices count on it); it draws
            // only while there is something to ask for or to report. With the
            // whole conversation in hand it is nothing, as on the web, which
            // loads older messages as the reader reaches the top.
            item(key = HISTORY_KEY, contentType = HISTORY_KEY) {
                // Loading, retrying, failed and paused all mean there is more to load.
                val showsControl = state.hasMore
                // The row is the thread's 1px anchor even when it draws nothing (web `h-px w-full`).
                Box(
                    Modifier
                        .heightIn(min = 1.dp)
                        .onSizeChanged { historyHeight = it.height },
                ) {
                    if (showsControl) {
                        HistoryControl(paging.phase, state.hasMore, state.isSyncingTail, onRetryHistory)
                    }
                }
            }
            itemsIndexed(rows, key = { _, row -> row.id }, contentType = { _, row -> row.block.contentKind }) { index, row ->
                rowState.SaveableStateProvider(row.id) {
                    // The web stacks the parts of one message with nothing between
                    // them — a tool part brings its own 4px (`py-1`) — and puts
                    // 12px between messages (`happy-thread-messages gap-3`). A
                    // message of nothing but tool parts is padded 4px at either
                    // end as a whole; any other has no vertical padding.
                    val starts = messages.starts[index]
                    val toolOnly = messages.toolOnly[index]
                    // (The first message follows the thread's own 12px of padding.)
                    val rootPad = if (toolOnly) 4.dp else 0.dp
                    val gap = if (index == 0) rootPad else if (starts) 12.dp + rootPad else 0.dp
                    val rowModifier = Modifier
                        .onSizeChanged { heights[row.id] = it.height }
                        .padding(
                            top = gap,
                            bottom = if (messages.ends[index] && toolOnly) 4.dp else 0.dp,
                        )
                        .testTag("chat-row-" + row.id)
                    // web: the thread's content box is `p-3` (12px at either side).
                    app.hapi.companion.ui.theme.ReadingColumn(modifier = rowModifier, horizontal = 12.dp) {
                        // History actions ride under EVERY top-level row, not
                        // just text blocks: the latest completed boundary can
                        // head an assistant run with a tool group, reasoning,
                        // generated image, codex review, or cli output (web
                        // renders MessageActions on every message regardless
                        // of block kind). Sidechain children (ChatHost) never
                        // pass through here.
                        val historyRole = visibleBlockRole(row.block)
                        // web: an assistant message's root is inset 4px
                        // (`px-1`) unless it is nothing but tool parts
                        // (`py-1` then); the user's own bubble runs out to the
                        // 12px margin; a system event's line is centred anyway.
                        val inset = Modifier.padding(horizontal = 4.dp)
                        val insetRoot = historyRole == "assistant" && !toolOnly
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (insetRoot) inset else Modifier),
                            horizontalAlignment =
                                if (historyRole == "user") Alignment.End else Alignment.Start,
                        ) {
                            ChatBlockCard(
                                block = row.block,
                                basePath = state.basePath,
                                // A tool part's own padding (`py-1`).
                                modifier = if (row.block.isToolPart()) Modifier.padding(vertical = 4.dp) else Modifier,
                                processSteps = state.processSteps[row.id],
                            )
                            // One row under the message (web `MessageActions`):
                            // copy, the history actions, share-a-turn, details
                            // and the time — a user message's in reverse.
                            // Only user-role rows consume the local id
                            // (fork-at-message / rewind native points);
                            // assistant gating keys off the block key alone.
                            val localId = when (val block = row.block) {
                                is UserTextBlock -> block.localId
                                is CliOutputBlock -> block.localId
                                else -> null
                            }
                            val blockKey = row.block.threadKey
                            val historyGate = LocalChatInteractions.current?.historyGate
                            val hasHistory = historyGate != null &&
                                !messageHistoryActions(historyRole, localId, blockKey, historyGate).isEmpty
                            val footer = responseFooters[row.id]
                            // Stack share-turn: an anchored turn can be shared
                            // as an image from its closing row.
                            val shareable = remember(row.block) {
                                ShareTurnSelection.canAnchorShareTurn(row.block)
                            }
                            val userText = when (val block = row.block) {
                                is UserTextBlock -> block.text
                                is CliOutputBlock -> block.text.takeIf { block.source == "user" }
                                else -> null
                            }
                            val isUserRow = historyRole == "user"
                            // web `MessageTimestamp`: the message's own time, for a user message too.
                            // A user's command output is a message with a time too (web `MessageActions align="end"`).
                            val userTime = when (val block = row.block) {
                                is UserTextBlock -> block.invokedAt ?: block.createdAt
                                is CliOutputBlock -> block.invokedAt ?: block.createdAt
                                else -> null
                            }?.takeIf { isUserRow }
                            // The web draws one action row per assistant message, under its
                            // last part ([buildResponseFooters]); a text part that is followed
                            // by a tool or more text in the same run gets none, share button
                            // included. A user message always has its own.
                            val showsRow = if (isUserRow) (shareable || hasHistory || userText != null || userTime != null) else (footer != null)
                            if (showsRow) {
                                val messageAnchorId = blockKey.takeIf { it.isNotBlank() && localId == null }
                                val branchAction = if (onBranchMessage != null && (localId != null || messageAnchorId != null)) {
                                    { onBranchMessage(localId, messageAnchorId) }
                                } else {
                                    null
                                }
                                MessageActionsRow(
                                    alignEnd = isUserRow,
                                    copyText = footer?.copyText ?: userText,
                                    history = { HistoryActionsRow(role = historyRole, localId = localId, blockKey = blockKey) },
                                    branch = branchAction,
                                    share = if (shareable) ({ onShareTurn(row.block) }) else null,
                                    info = footer?.detailsBlock?.let { details -> { onShowMessageInfo(details) } },
                                    timestamp = (footer?.timestamp ?: userTime)?.let { rememberMessageTimestamp(it) },
                                    afterEndMargin = endMarginOf(row.block),
                                )
                            }
                        }
                    }
                }
            }
            waitingRow?.let { waiting ->
                item(key = waitingKey(waiting.id), contentType = "user-text") {
                    // Said once, as the row is first drawn: whether it rises into the thread.
                    val arrived = remember(waiting.id) { waiting.arrived }
                    WaitingRowEntrance(if (arrived) sendEntrance else null) { bubbleModifier ->
                        // web `happy-thread-messages gap-3`: 12px under the last message, as
                        // between any two; a thread with no message yet starts under its own padding.
                        app.hapi.companion.ui.theme.ReadingColumn(
                            modifier = Modifier
                                .padding(top = if (rows.isEmpty()) 0.dp else 12.dp)
                                .testTag("chat-row-waiting"),
                            horizontal = 12.dp,
                        ) {
                            UserTextBlockView(
                                block = waiting.block,
                                modifier = Modifier.fillMaxWidth().testTag("chat-waiting-row"),
                                bubbleModifier = bubbleModifier,
                                sendLine = {
                                    UserSendLine(phase = waiting.phase, surface = SendLineSurface.Bubble) {
                                        WaitingRowActions(
                                            row = waiting.row,
                                            surface = SendLineSurface.Bubble,
                                            onSteer = waitingActions.steer,
                                            onDeliverNow = waitingActions.deliverNow,
                                            onRetry = waitingActions.retry,
                                            onEdit = waitingActions.edit,
                                            onCancel = waitingActions.cancel,
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        if (!followsTail || state.requiresLatestReset || jumpingLatest) {
            JumpToLatestButton(
                jumping = jumpingLatest,
                onClick = onJumpToLatest,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 12.dp),
            )
        }
    }
}

/**
 * Floating round button to jump back to the latest messages in the thread —
 * matches the web's circular `ScrollToBottomButton` and native iOS/Android
 * circular floating controls rather than a labelled text pill.
 */
@Composable
internal fun JumpToLatestButton(
    jumping: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.hapiTokens
    val label = stringResource(R.string.chat_back_to_latest)
    Surface(
        shape = CircleShape,
        color = tokens.dialogBg,
        contentColor = tokens.fg,
        border = BorderStroke(1.dp, tokens.border),
        shadowElevation = 6.dp,
        tonalElevation = 0.dp,
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(enabled = !jumping, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                role = Role.Button
            }
            .testTag("chat-latest"),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (jumping) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = tokens.fg,
                )
            } else {
                Icon(
                    imageVector = HapiIcons.ChevronDown,
                    contentDescription = null,
                    tint = tokens.fg,
                    modifier = Modifier.size(20.dp).offset(y = 0.5.dp),
                )
            }
        }
    }
}

/**
 * How a message just sent arrives in the thread (web `playUserBubbleEntrance`),
 * played on the bubble itself — it turns about its own centre, as the web's
 * does on `.happy-user-bubble` — over 320ms:
 *
 * - hidden, until the tail has said how it arrives ([SendEntrance] knows);
 * - rising: the bubble rises 20px and fades in, from 97% of its size — a
 *   conversation too short to scroll has nowhere else for it to come from;
 * - settling: the bubble is there at once at 96% of its size while the list
 *   settles its last 12px (web `roomToGlide`; see [listShortfall]);
 * - or simply there: a row that was already waiting when the conversation
 *   opened, or was drawn here before.
 */
@Composable
private fun WaitingRowEntrance(entrance: SendEntrance?, content: @Composable (Modifier) -> Unit) {
    val density = LocalDensity.current
    val mode = entrance?.mode?.value ?: SendEntranceMode.Shown
    val rise = remember(entrance) { Animatable(0f) }
    val scale = remember(entrance) { Animatable(0.96f) }
    LaunchedEffect(entrance, mode) {
        when (mode) {
            SendEntranceMode.Rising -> rise.animateTo(1f, tween(SEND_ENTRANCE_MS, easing = SendEntranceEasing))
            SendEntranceMode.Sliding -> scale.animateTo(1f, tween(SEND_ENTRANCE_MS, easing = SendEntranceEasing))
            else -> Unit
        }
    }
    val modifier = when (mode) {
        SendEntranceMode.Shown -> Modifier
        SendEntranceMode.Hidden -> Modifier.graphicsLayer { alpha = 0f }
        SendEntranceMode.Rising -> Modifier.graphicsLayer {
            alpha = rise.value
            translationY = (1f - rise.value) * with(density) { 20.dp.toPx() }
            val size = 0.97f + 0.03f * rise.value
            scaleX = size
            scaleY = size
        }
        SendEntranceMode.Sliding -> Modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }
    }
    content(modifier)
}

private data class LayoutReport(
    val version: Long,
    val readRevision: Long?,
    val matches: Boolean,
    val short: Boolean,
    val nearTop: Boolean,
    val atBottom: Boolean,
    val scrolling: Boolean,
    val ownScroll: Boolean,
    val following: Boolean,
    val ids: Set<String>,
    val visibleHeight: Int,
)

private data class TailLayout(
    val lastIndex: Int,
    val itemCount: Int,
    val viewportHeight: Int,
    val lastHeight: Int?,
    val canScrollForward: Boolean,
    val messagesVersion: Long,
    val jumpToken: Long,
)

@Composable
private fun HistoryControl(
    phase: ChatHistoryPagingState.Phase,
    hasMore: Boolean,
    syncing: Boolean,
    onClick: () -> Unit,
) {
    val busy = phase == ChatHistoryPagingState.Phase.Loading ||
        phase == ChatHistoryPagingState.Phase.Retrying || phase is ChatHistoryPagingState.Phase.AwaitingLayout
    TextButton(
        onClick = onClick, enabled = hasMore && !busy && !syncing,
        modifier = Modifier.fillMaxWidth().height(44.dp).testTag("chat-history"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hasMore && busy) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            Text(
                stringResource(when {
                    !hasMore -> R.string.chat_history_beginning
                    busy -> R.string.chat_loading_older
                    phase == ChatHistoryPagingState.Phase.Failed -> R.string.chat_history_retry
                    phase == ChatHistoryPagingState.Phase.Paused -> R.string.chat_history_continue
                    hasMore -> R.string.chat_history_load
                    else -> R.string.chat_history_beginning
                }),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}


/** A part the web pads 4px above and below (`py-1` in `ToolMessage.tsx`). */
internal fun VisibleChatBlock.isToolPart(): Boolean =
    this is ToolCallBlock || this is ToolGroupBlock || this is GeneratedImageBlock

/** For each row of the thread: where the web's messages start and end (see [messageLayout]). */
internal class MessageLayout(
    val starts: BooleanArray,
    val ends: BooleanArray,
    val toolOnly: BooleanArray,
)

/**
 * How the web's thread divides into messages (`HappyThread` → one root per
 * runtime message; the runtime joins consecutive blocks of the same role):
 * a message is a run of consecutive blocks under one role — the user's, the
 * assistant's, or a system event's — and it is tool-only when it is the
 * assistant's and every part of it is a tool part (`toolOnly` in
 * `AssistantMessage.tsx`, which then pads the root `py-1` instead of `px-1`).
 */
/** The margin the web gives a block at its end, which the action row's `mt-1` folds into. */
private fun endMarginOf(block: VisibleChatBlock): Dp = when (block) {
    // `aui-reasoning-group my-3`
    is AgentReasoningBlock -> 12.dp
    // `CodexReviewCard`: `my-1`
    is CodexReviewBlock -> 4.dp
    else -> 0.dp
}

internal fun messageLayout(blocks: List<VisibleChatBlock>): MessageLayout {
    val n = blocks.size
    val starts = BooleanArray(n)
    val ends = BooleanArray(n)
    val toolOnly = BooleanArray(n)
    var from = 0
    while (from < n) {
        val role = visibleBlockRole(blocks[from])
        var to = from
        while (to + 1 < n && visibleBlockRole(blocks[to + 1]) == role) to++
        val only = role == "assistant" && (from..to).all { blocks[it].isToolPart() }
        starts[from] = true
        ends[to] = true
        toolOnly.fill(only, from, to + 1)
        from = to + 1
    }
    return MessageLayout(starts, ends, toolOnly)
}
