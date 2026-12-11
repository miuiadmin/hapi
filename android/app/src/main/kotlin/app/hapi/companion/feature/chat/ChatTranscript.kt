package app.hapi.companion.feature.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import app.hapi.companion.ui.components.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hapi.companion.ui.components.HapiIcons
import app.hapi.companion.ui.theme.hapiTokens
import app.hapi.companion.R
import app.hapi.companion.feature.chat.blocks.HistoryActionsRow
import app.hapi.companion.feature.chat.blocks.UserTextBlockView
import app.hapi.companion.feature.chat.blocks.isSystemNote
import app.hapi.companion.feature.chat.blocks.rememberUserTextPresentation
import app.hapi.companion.feature.chat.share.ShareTurnSelection
import app.hapi.data.store.ChatHistoryPagingState
import app.hapi.protocol.chat.AggregatedAssistantMeta
import app.hapi.protocol.chat.AgentEventBlock
import app.hapi.protocol.chat.AgentReasoningBlock
import app.hapi.protocol.chat.AgentTextBlock
import app.hapi.protocol.chat.ChatBlock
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
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.math.abs
import androidx.compose.runtime.CompositionLocalProvider
import app.hapi.companion.feature.chat.blocks.LocalSearchMatch
import app.hapi.companion.feature.chat.blocks.LocalSearchWordAnchor
import app.hapi.companion.feature.chat.blocks.LocalStreamingBlocks
import kotlinx.coroutines.withTimeoutOrNull

private const val HISTORY_KEY = "chat-history-control"

/** Where a search jump's word lands in the window: a third down from the top (web `scrollIntoView`). */
private const val SEARCH_WORD_ANCHOR_FRACTION = 0.32f

private data class TranscriptItem(val block: VisibleChatBlock) {
    val id: String get() = block.stableId
    val key: String get() = block.transcriptKey
}

/**
 * Snapshot of the blocks the reader had already seen when they left the tail
 * (web `UnseenWatermark`): compared against the blocks now in the window to
 * answer "how much new content is below me". Tracks localId beside the block
 * id because a block's id is not stable — an optimistic row is replaced by
 * the stored row carrying the same localId under a new server id — so
 * without it the reader's own message would read as new content the moment
 * its echo arrives.
 */
internal data class UnseenWatermark(val ids: Set<String>, val localIds: Set<String>)

/** Web `createUnseenWatermark`: what the window held, in both of its ids. */
internal fun createUnseenWatermark(blocks: List<VisibleChatBlock>): UnseenWatermark {
    val ids = HashSet<String>()
    val localIds = HashSet<String>()
    for (block in blocks) {
        ids.add(block.stableId)
        if (block is ToolGroupBlock) {
            // A display-mode switch can replace a group with its member
            // tool-call blocks: keep those ids too, so the same historical
            // tools are not reported as new content.
            for (tool in block.tools) {
                ids.add(tool.id)
                tool.localId?.let(localIds::add)
            }
        }
        localIdOf(block)?.let(localIds::add)
    }
    return UnseenWatermark(ids, localIds)
}

/** The localId a block carries, or null where the kind has none (web `getLocalId`). */
private fun localIdOf(block: VisibleChatBlock): String? = when (block) {
    is ToolGroupBlock -> null
    is ChatBlock -> when (block) {
        is UserTextBlock -> block.localId
        is AgentTextBlock -> block.localId
        is AgentReasoningBlock -> block.localId
        is CodexReviewBlock -> block.localId
        is CliOutputBlock -> block.localId
        is GeneratedImageBlock -> block.localId
        is ToolCallBlock -> block.localId
        is AgentEventBlock -> null
    }
}

/** Web `isKnownBlock`: the watermark saw this block, by either id, or as a group it absorbed. */
private fun isKnownBlock(block: VisibleChatBlock, watermark: UnseenWatermark): Boolean {
    if (block.stableId in watermark.ids) return true
    val localId = localIdOf(block)
    if (localId != null && localId in watermark.localIds) return true
    // A lone tool-call renders under its own id until a second eligible tool
    // arrives and absorbs it into a group; match on the member ids so the
    // absorption itself is not read as new content.
    if (block is ToolGroupBlock) {
        return block.firstToolId in watermark.ids || block.lastToolId in watermark.ids
    }
    return false
}

/**
 * Web `countRenderedRowsAfter`: the rows that appeared after the anchor.
 * Blocks are not rows — a run of adjacent assistant-role blocks renders as
 * one card, so reasoning + text + a tool call is a single new row. The role
 * assignment is the protocol's own [visibleBlockRole], as on the web.
 */
private fun countRenderedRowsAfter(blocks: List<VisibleChatBlock>, anchor: Int): Int {
    var rows = 0
    var previousRole = visibleBlockRole(blocks[anchor])
    for (index in anchor + 1 until blocks.size) {
        val role = visibleBlockRole(blocks[index])
        if (role != "assistant" || previousRole != "assistant") rows += 1
        previousRole = role
    }
    return rows
}

/**
 * Web `countUnseenBlocks`: the rendered rows that appeared after the last
 * block the watermark knows about — what the reader would find by scrolling
 * down. Anchor-based, not timestamp-based: the window is not monotonic in
 * time, and prepended history lands before the anchor, so it is free. If
 * every seen block was trimmed out of the window, nothing is claimed rather
 * than the whole window being called new.
 */
internal fun countUnseenBlocks(blocks: List<VisibleChatBlock>, watermark: UnseenWatermark?): Int {
    if (watermark == null || watermark.ids.isEmpty()) return 0
    for (index in blocks.indices.reversed()) {
        if (isKnownBlock(blocks[index], watermark)) return countRenderedRowsAfter(blocks, index)
    }
    return 0
}

/** The cap the pill shows before it stops counting ("99+", web `HappyThread`). */
internal const val UNSEEN_COUNT_CAP: Int = 99


/** Positive-order keys preserve the TOP reading anchor, including tall rows
 * whose bottom is still streaming. Ordinary prepends never request a jump. */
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
    /**
     * Ask for one forward page of the gap between a search-jump context
     * window and the live head (web `onLoadNewer`). [preserveMessageId] is the
     * topmost visible row — the one the page's old-end trim must not take
     * away. `null` when nothing has been laid out yet.
     */
    onLoadNewer: (preserveMessageId: String?) -> Unit = {},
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
    onOpenWaitingActions: (() -> Unit)? = null,
    targetMessageId: String? = null,
    /** The word that jump carried and where it first hits the located message (web `searchTarget`). */
    targetSearch: SearchMatchTarget? = null,
    targetVersion: Int = 0,
    targetScrollPending: Boolean = true,
    onTargetConsumed: () -> Unit = {},
) {
    val rowState = rememberSaveableStateHolder()
    val stateKeys = remember(state.sessionId) { mutableSetOf<String>() }
    val rows = remember(state.blocks) { state.blocks.map(::TranscriptItem) }
    val targetRow = remember(rows, targetMessageId) {
        targetMessageId?.let { id ->
            rows.withIndex().firstNotNullOfOrNull { (index, row) ->
                when {
                    row.id == id -> LocateRow(index + 1, row.key, memberId = null)
                    (row.block as? ToolGroupBlock)?.tools?.any { it.id == id } == true -> LocateRow(index + 1, row.key, id)
                    else -> null
                }
            }
        }
    }
    val currentTargetId by rememberUpdatedState(targetMessageId)
    val targetPending by rememberUpdatedState(targetScrollPending)
    var targetHandled by remember(state.sessionId, listState, targetMessageId, targetVersion) { mutableStateOf(false) }
    // Pending can turn on after the raw ID is resolved to the same block ID.
    // Keep the effect alive when successful consumption then turns pending off.
    val locateRequested = targetScrollPending || targetHandled
    var targetCancelled by remember(state.sessionId, listState, targetMessageId, targetVersion) { mutableStateOf(false) }
    var targetBounds by remember(state.sessionId, listState, targetMessageId, targetVersion, targetRow?.key) {
        mutableStateOf<LocateBounds?>(null)
    }
    var viewportTop by remember(listState) { mutableStateOf<Float?>(null) }
    // Where the highlighted word landed, in root coordinates (web `scrollIntoView`).
    var wordAnchorY by remember(state.sessionId, targetMessageId, targetVersion) { mutableStateOf<Float?>(null) }
    // The assistant's live tail: its trailing reasoning part, while the turn is on
    // (`reasoning.tsx` `isStreaming`). Nothing is live once the turn ends.
    val streamingBlocks = remember(state.blocks, state.header.thinking) {
        if (!state.header.thinking) emptySet()
        else state.blocks.lastOrNull()?.takeIf { it is AgentReasoningBlock }?.let { setOf(it.stableId) } ?: emptySet()
    }
    val heights = remember(state.sessionId) { mutableMapOf<String, Int>() }
    // The history row's own height, as last laid out (the 1px anchor while it draws nothing).
    var historyHeight by remember(state.sessionId) { mutableIntStateOf(0) }
    // Web `showSessionSummaryInChat` (the Display setting): copy keeps the
    // agent's summary trailer only while the chat shows that summary.
    val showSessionSummaryInChat = LocalChatInteractions.current?.showSessionSummaryInChat == true
    val responseFooters = remember(state.blocks, messageAggregates, showSessionSummaryInChat) {
        buildResponseFooters(state.blocks, messageAggregates, showSessionSummaryInChat)
    }
    // Where the web's messages start and end among the rows (see [messageLayout]).
    val messages = remember(rows) { messageLayout(rows.map { it.block }) }
    val density = LocalDensity.current
    val estimatedHeight = with(density) { 100.dp.roundToPx() }
    val isDragged by listState.interactionSource.collectIsDraggedAsState()
    // Restore intent with LazyListState, otherwise the first tail effect
    // overwrites a saved history position on navigation/activity recreation.
    var followsTail by readingState::followsTail
    // The "N new messages" pill (web `useUnseenBlockCount`): the watermark of
    // what was seen is taken in this recomposition, the moment the reader
    // leaves the tail, and cleared on return — so the first frame after
    // leaving already reports 0 rather than a stale count. It is seeded from
    // the reading state the session was left in: returning to a session that
    // was left in history mode is not a fresh leave, and captures nothing.
    var unseenLeftTailAt by remember(state.sessionId) { mutableStateOf(followsTail) }
    var unseenWatermark by remember(state.sessionId) { mutableStateOf<UnseenWatermark?>(null) }
    if (followsTail != unseenLeftTailAt) {
        unseenLeftTailAt = followsTail
        unseenWatermark = if (followsTail) null else createUnseenWatermark(state.blocks)
    }
    val unseenCount = remember(state.blocks, unseenWatermark) { countUnseenBlocks(state.blocks, unseenWatermark) }
    var consumedJumpToken by rememberSaveable(state.sessionId) { mutableLongStateOf(0) }
    var correctingTail by remember(state.sessionId) { mutableStateOf(false) }
    var correctingTarget by remember(state.sessionId) { mutableStateOf(false) }
    var renderedHistoryVersion by remember(state.sessionId) { mutableLongStateOf(-1) }
    var renderedMessagesVersion by remember(state.sessionId) { mutableLongStateOf(-1) }
    val currentRows by rememberUpdatedState(rows)
    // If a delivered version reaches composition before the waiting projection,
    // there is already a row under that key; never insert a second copy.
    val rowIDs = remember(rows) { rows.mapTo(HashSet()) { it.key } }
    val pending = waitingRow?.takeUnless { it.presentationKey in rowIDs }
    val currentWaiting by rememberUpdatedState(pending)
    val waitingItemKey = pending?.presentationKey
    val lastItemIndex = rows.size + if (pending != null) 1 else 0
    val hasTimelineContent = lastItemIndex > 0
    var entryPositionRequested by remember(state.sessionId, listState) { mutableStateOf(false) }
    var previousPendingKey by remember(state.sessionId, listState) { mutableStateOf<String?>(null) }
    var firstViewportReady by remember(state.sessionId, listState) { mutableStateOf(false) }
    // The list state is owned above this screen and normally exists before the first
    // page. Its default index (0) isn't the initial viewport for a live chat. Request
    // the tail in the first content commit, not in an effect reacting to a rendered
    // layout; that old order visibly painted the oldest rows first on every entry.
    // Never replace a saved reading position when this screen is restored.
    SideEffect {
        val firstContent = hasTimelineContent && !entryPositionRequested
        val newWaiting = waitingItemKey != null && waitingItemKey != previousPendingKey
        if (targetMessageId != null) readingState.followsTail = false
        if (targetMessageId == null && (firstContent || newWaiting) && readingState.followsTail &&
            !isDragged && !listState.isScrollInProgress) {
            // A new optimistic bubble lands at its final position at once.
            // An echo or acknowledgement never asks the list to move again.
            listState.requestScrollToItem(lastItemIndex, Int.MAX_VALUE)
        }
        if (firstContent) entryPositionRequested = true
        previousPendingKey = waitingItemKey
    }
    val currentIDs by rememberUpdatedState(rowIDs)
    val currentState by rememberUpdatedState(state)
    val currentJumpToken by rememberUpdatedState(jumpToken)
    val reportViewport by rememberUpdatedState(onViewport)
    val reportLayout by rememberUpdatedState(onLayout)
    val reportTail by rememberUpdatedState(onTailDisplayed)
    val isForeground by rememberUpdatedState(foreground)
    val requestNewerPage by rememberUpdatedState(onLoadNewer)
    // Forward paging: a search jump's window stops short of the read head, so
    // the list's own bottom is the end of the loaded rows rather than the end
    // of the conversation. The reader asks for the next page from there (web
    // `requestForwardPage`), or — when a coalesced window renders shorter than
    // the viewport — straight away, since no scroll could ever ask. One request
    // per applied window: `historyVersion` moves as each page lands, and the
    // stamp is what keeps a layout frame from asking twice for the same one.
    var forwardRequestedAt by remember(state.sessionId) { mutableLongStateOf(-1L) }

    fun requestForwardPageIfDue() {
        val window = currentState
        if (!window.hasMoreNewer || window.isLoadingOlder) return
        // A target still being located owns the viewport: filling the window
        // under it would move the row it is about to anchor on.
        if (currentTargetId != null && targetPending) return
        if (window.historyVersion == forwardRequestedAt) return
        forwardRequestedAt = window.historyVersion
        val index = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index >= 1 }?.index
        val anchorId = index?.let { row -> currentRows.getOrNull(row - 1)?.block?.stableId }
        requestNewerPage(anchorId)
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
            val currentWaitingKey = currentWaiting?.presentationKey
            val matches = layoutMatchesTranscript(info, current, currentWaitingKey)
            var distance = listState.firstVisibleItemScrollOffset
            for (index in 0 until listState.firstVisibleItemIndex) {
                // Measured row heights include their role-based top gap.
                distance += if (index == 0) historyHeight
                    else heights[current.getOrNull(index - 1)?.key] ?: estimatedHeight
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
                hasContent = current.isNotEmpty() || currentWaitingKey != null,
                short = short,
                nearTop = !listState.canScrollBackward || distance <= height,
                atBottom = !listState.canScrollForward,
                scrolling = listState.isScrollInProgress,
                ownScroll = correctingTail || correctingTarget,
                // The loaded window stops short of the head: its bottom is the
                // end of the rows on hand, not the conversation's, so it never
                // counts as following the live tail (web `searchTargetHistoryLock`).
                following = followsTail && currentTargetId == null && !currentState.hasMoreNewer,
                locating = currentTargetId != null && targetPending && !targetHandled,
                ids = currentIDs,
                visibleHeight = info.visibleItemsInfo.sumOf { it.size },
            )
        }.collect { report ->
            if (report.readRevision == null || !report.following || !report.atBottom || report.scrolling) {
                lastDisplayedRevision = null
            }
            if (!report.matches) return@collect
            if (report.hasContent && !firstViewportReady) {
                // A pre-correction measure must not be reported as painted or
                // become an anchor for history/read tracking during entry.
                if (report.following && !report.atBottom) return@collect
                firstViewportReady = true
            }
            if (report.scrolling && !report.ownScroll) {
                readerWasScrolling = true
                followsTail = false
            } else if (!report.scrolling && readerWasScrolling) {
                followsTail = currentTargetId == null && report.atBottom && !currentState.hasMoreNewer
                readerWasScrolling = false
            }
            val following = followsTail && currentTargetId == null && !currentState.hasMoreNewer
            val demand = following to (!report.locating && (report.short || (!following && report.nearTop)))
            if (demand != lastReadingDemand) {
                lastReadingDemand = demand
                reportViewport(demand.first, demand.second)
            }
            if (report.readRevision != null && following && report.atBottom && !report.scrolling &&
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

    // Forward paging's short-window half (web `HappyThread`'s rAF effect over
    // `hasMoreNewerMessages` / `historyVersion` / `messagesVersion`): a
    // coalesced window can render shorter than the viewport, where nothing can
    // scroll and the reader would be stranded with no way to ask for the next
    // page. Keyed on the applied window as well as the flag, so a page that
    // lands is measured before the next ask.
    LaunchedEffect(
        state.sessionId,
        state.hasMoreNewer,
        state.isLoadingOlder,
        state.historyVersion,
        state.messagesVersion,
    ) {
        if (!state.hasMoreNewer || state.isLoadingOlder) return@LaunchedEffect
        withFrameNanos { }
        if (listState.layoutInfo.visibleItemsInfo.isEmpty() || listState.canScrollForward) return@LaunchedEffect
        requestForwardPageIfDue()
    }

    // Forward paging's reader half (web `requestForwardPageRef` from the
    // scroll handler): the end of the loaded rows came into view. The list's
    // own bottom is the end of the window, not the conversation's, so this asks
    // for the next page instead of reporting the live tail — `following` above
    // stays false while the gap is open.
    LaunchedEffect(state.sessionId, listState) {
        snapshotFlow {
            listState.canScrollForward to listState.layoutInfo.visibleItemsInfo.size
        }.collect { (canScrollForward, visibleRows) ->
            if (!canScrollForward && visibleRows > 0) requestForwardPageIfDue()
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
    LaunchedEffect(state.sessionId, jumpToken, targetMessageId != null) {
        if (targetMessageId != null) return@LaunchedEffect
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
            if (currentTargetId != null || !followsTail || isDragged) null else {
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
        }.collectLatest { tail ->
            if (tail == null || tail.lastIndex == 0 || tail.viewportHeight == 0 ||
                tail.itemCount != tail.lastIndex + 1 || (!tail.canScrollForward && tail.lastHeight != null)
            ) return@collectLatest
            // Geometry notifications can arrive during placement. Queue the
            // correction outside that pass; scrollToItem forces remeasurement.
            withContext(Dispatchers.Main) {
                if (currentTargetId != null || !followsTail || isDragged) return@withContext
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
    LaunchedEffect(state.sessionId, listState, targetMessageId, targetVersion, locateRequested) {
        if (targetMessageId == null || !targetPending) return@LaunchedEffect
        // Observe the start itself, not just a sampled isDragged flag: a short
        // finger gesture must still cancel a pending recenter after remeasure.
        if (!isDragged) listState.interactionSource.interactions.first { it is DragInteraction.Start }
        targetCancelled = true
    }
    LaunchedEffect(state.sessionId, listState, targetMessageId, targetVersion, targetRow, targetCancelled, locateRequested) {
        val row = targetRow ?: return@LaunchedEffect
        if (targetHandled || !targetPending) return@LaunchedEffect
        if (targetCancelled || isDragged) {
            targetHandled = true
            onTargetConsumed()
            return@LaunchedEffect
        }
        // Context can replace a bounded window with a same-size page. Wait for
        // its keys, not just the item count, before addressing a row by index.
        snapshotFlow {
            renderedHistoryVersion == currentState.historyVersion && renderedMessagesVersion == currentState.messagesVersion &&
                layoutMatchesTranscript(listState.layoutInfo, currentRows, currentWaiting?.presentationKey)
        }.first { it }

        suspend fun locateScroll(scroll: suspend () -> Unit) {
            if (targetCancelled || isDragged) return
            correctingTarget = true
            try {
                scroll()
            } finally {
                correctingTarget = false
            }
        }
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == row.index && it.key == row.key }) {
            locateScroll { listState.scrollToItem(row.index) }
        }
        // For a grouped tool the lazy item is the whole group. Measure the
        // expanded member itself, not the group's header or total height.
        val measurements = snapshotFlow {
            val bounds = targetBounds
            val top = viewportTop
            val info = listState.layoutInfo
            if (bounds == null || !bounds.coordinates.isAttached || top == null || info.viewportSize.height == 0 ||
                info.visibleItemsInfo.none { it.index == row.index && it.key == row.key }) null
            else {
                val height = info.viewportSize.height
                val desiredTop = if (bounds.height <= height) (height - bounds.height) / 2f else info.beforeContentPadding.toFloat()
                LocateGeometry(height, bounds.height, bounds.top - top - desiredTop)
            }
        }.filterNotNull()
        val initial = measurements.first()
        if (!targetPending || targetCancelled || isDragged) return@LaunchedEffect
        if (abs(initial.scrollBy) >= 1f) locateScroll { listState.scrollBy(initial.scrollBy) }
        // Web `searchTarget`'s `scrollIntoView`: the word the search found is
        // what the reader came for, so the card's own centring is followed by
        // one correction that puts the painted word in the upper third.
        if (targetSearch?.active == true) {
            val wordY = withTimeoutOrNull(1_000) { snapshotFlow { wordAnchorY }.filterNotNull().first() }
            val top = viewportTop
            if (wordY != null && top != null && !targetCancelled && !isDragged) {
                val viewportHeight = listState.layoutInfo.viewportSize.height
                val delta = wordY - (top + viewportHeight * SEARCH_WORD_ANCHOR_FRACTION)
                if (abs(delta) >= 1f) locateScroll { listState.scrollBy(delta) }
            }
        }
        if (targetCancelled || isDragged) return@LaunchedEffect
        targetHandled = true
        onTargetConsumed()

        // Markdown/media or the composer can settle at a different height
        // once. Do not fight the reader or follow a streaming card forever.
        val changed = measurements.first {
            (it.viewportHeight != initial.viewportHeight || it.cardHeight != initial.cardHeight) && abs(it.scrollBy) >= 1f
        }
        locateScroll { listState.scrollBy(changed.scrollBy) }
    }
    LaunchedEffect(rows) {
        val live = rows.mapTo(mutableSetOf()) { it.key }
        heights.keys.retainAll(live)
        // Inspectors own their state; only retained transcript rows need leases here.
        val retained = live
        (stateKeys - retained).forEach(rowState::removeState)
        stateKeys.retainAll(retained)
        stateKeys.addAll(retained)
    }

    Box(modifier.fillMaxSize()) {
        // Only the assistant's trailing reasoning part is live; every other
        // card reads an empty set and draws itself as it always does.
        CompositionLocalProvider(LocalStreamingBlocks provides streamingBlocks) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().testTag("chat-transcript").drawWithContent {
                // If the initial request and the data/viewport measure land in
                // different passes, only reveal the first real rows once they
                // match the current content at the intended end (or saved
                // history position). After entry the latch stays open: never
                // blink the list on streaming, pagination, or layout changes.
                if (firstViewportReady || !hasTimelineContent ||
                    ((targetMessageId != null || !readingState.followsTail || !listState.canScrollForward) &&
                        renderedHistoryVersion == state.historyVersion && renderedMessagesVersion == state.messagesVersion &&
                        layoutMatchesTranscript(listState.layoutInfo, rows, waitingItemKey))
                ) drawContent()
            }.layout { measurable, constraints ->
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
            }.onGloballyPositioned { viewportTop = it.positionInRoot().y },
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
            itemsIndexed(rows, key = { _, row -> row.key }, contentType = { _, row -> row.block.contentKind }) { index, row ->
                // The located row is the only one a search word paints and the
                // only one that reports where its painted word landed.
                val rowSearch = targetSearch?.takeIf { targetRow?.key == row.key }
                CompositionLocalProvider(
                    LocalSearchMatch provides rowSearch,
                    LocalSearchWordAnchor provides if (rowSearch == null) null else { y: Float -> wordAnchorY = y },
                ) {
                rowState.SaveableStateProvider(row.key) {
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
                        .onSizeChanged { heights[row.key] = it.height }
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
                            val cardTarget = targetRow?.takeIf { it.key == row.key }?.let { match ->
                                TranscriptCardTarget(
                                    memberId = match.memberId,
                                    revealKey = if (targetScrollPending && !targetHandled) "$targetVersion:$targetMessageId" else null,
                                    modifier = locatedCardModifier().onGloballyPositioned {
                                        targetBounds = LocateBounds(it, it.positionInRoot().y, it.size.height)
                                    },
                                )
                            }
                            val userBlock = row.block as? UserTextBlock
                            val userPresentation = userBlock?.let {
                                rememberUserTextPresentation(
                                    it, state.header.translateInput, state.header.hasConversationBranch,
                                )
                            }
                            if (userBlock != null && userPresentation != null) {
                                UserTextBlockView(
                                    userBlock,
                                    userPresentation,
                                    bubbleModifier = cardTarget?.modifier ?: Modifier,
                                )
                            } else {
                                ChatBlockCard(
                                    block = row.block,
                                    basePath = state.basePath,
                                    // A tool part's own padding (`py-1`).
                                    modifier = if (row.block.isToolPart()) Modifier.padding(vertical = 4.dp) else Modifier,
                                    processSteps = state.processSteps[row.id],
                                    target = cardTarget,
                                )
                            }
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
                                is UserTextBlock -> userPresentation?.text
                                is CliOutputBlock -> block.text.takeIf { block.source == "user" }
                                else -> null
                            }
                            val isUserRow = historyRole == "user"
                            // Web `UserMessage.tsx`: the hub's own notices are a centred line with
                            // no actions at all — nothing to copy, fork, branch or share.
                            val systemNote = (row.block as? UserTextBlock)?.isSystemNote() == true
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
                            val showsRow = showsMessageActionsRow(
                                isUserRow = isUserRow,
                                systemNote = systemNote,
                                shareable = shareable,
                                hasHistory = hasHistory,
                                hasText = userText != null,
                                hasTime = userTime != null,
                                hasFooter = footer != null,
                            )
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
            }
            pending?.let { waiting ->
                item(key = waiting.presentationKey, contentType = waiting.block.contentKind) {
                    rowState.SaveableStateProvider(waiting.presentationKey) {
                        app.hapi.companion.ui.theme.ReadingColumn(
                            modifier = Modifier
                                .padding(top = if (rows.isEmpty()) 0.dp else 12.dp)
                                .testTag("chat-row-waiting"),
                            horizontal = 12.dp,
                        ) {
                            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                                // Same bubble and footer as a delivered prompt; while
                                // translation is pending the bubble also says so.
                                UserTextBlockView(
                                    block = waiting.block,
                                    modifier = Modifier.testTag("chat-waiting-row"),
                                    translationEnabled = state.header.translateInput,
                                    hasConversationBranch = state.header.hasConversationBranch,
                                )
                                MessageActionsRow(alignEnd = true, sendStatus = {
                                    WaitingMessageStatus(waiting, onOpenWaitingActions)
                                })
                            }
                        }
                    }
                }
            }
        }
        }
        // Web: the count pill shows whenever something is unseen
        // (`NewMessagesIndicator`); the plain button shows only while nothing
        // is (`shouldRenderScrollToBottomButton`).
        if (targetMessageId != null || !followsTail || state.requiresLatestReset || jumpingLatest || unseenCount > 0) {
            JumpToLatestButton(
                jumping = jumpingLatest,
                onClick = onJumpToLatest,
                unseenCount = unseenCount,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 12.dp),
            )
        }
    }
}

/**
 * Floating round button to jump back to the latest messages in the thread —
 * matches the web's circular `ScrollToBottomButton` and native iOS/Android
 * circular floating controls rather than a labelled text pill. While
 * [unseenCount] rows landed below the reader, the web swaps the chevron for
 * the button's filled form with the count in it (10px tabular numerals, 99
 * at most — `ScrollToBottomButton`'s `99+`), so the button itself says how
 * much is waiting; the circle keeps this port's 40dp reach under a finger.
 */
/**
 * Web `MessageActions`: the line under a message — copy, the history actions,
 * share-a-turn, details and the time. A user message has one when there is
 * anything on it (its words, a turn to share, a fork, a time); an assistant
 * message's is its response footer's. A system note has none at all: what the
 * hub wrote is not the operator's to copy, fork, branch or share.
 */
internal fun showsMessageActionsRow(
    isUserRow: Boolean,
    systemNote: Boolean,
    shareable: Boolean,
    hasHistory: Boolean,
    hasText: Boolean,
    hasTime: Boolean,
    hasFooter: Boolean,
): Boolean = if (isUserRow) {
    !systemNote && (shareable || hasHistory || hasText || hasTime)
} else {
    hasFooter
}

@Composable
internal fun JumpToLatestButton(
    jumping: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** How many rendered rows landed below the reader; 0 draws the chevron. */
    unseenCount: Int = 0,
) {
    val tokens = MaterialTheme.hapiTokens
    val hasCount = unseenCount > 0
    val label = if (hasCount) {
        // Web: `${t('misc.newMessage')} — ${t('misc.scrollToBottom')}`.
        "${pluralStringResource(R.plurals.chat_new_messages, unseenCount, unseenCount)} — ${
            stringResource(R.string.chat_scroll_to_bottom)
        }"
    } else {
        stringResource(R.string.chat_scroll_to_bottom)
    }
    Surface(
        shape = CircleShape,
        // Web: the count form is `bg-[var(--app-button)]` with its own border
        // and text; the plain form is the secondary surface with a hairline.
        color = if (hasCount) tokens.button else tokens.dialogBg,
        contentColor = if (hasCount) tokens.buttonText else tokens.fg,
        border = BorderStroke(1.dp, if (hasCount) tokens.button else tokens.border),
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
            } else if (hasCount) {
                // `text-[10px] font-semibold leading-none tabular-nums`, the 99+ cap included.
                Text(
                    text = if (unseenCount > UNSEEN_COUNT_CAP) "${UNSEEN_COUNT_CAP}+" else unseenCount.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        lineHeight = 10.sp,
                        fontFeatureSettings = "tnum",
                    ),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("chat-latest-unseen"),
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

/** Web `PendingUserMessage`: words and the actions affordance share the settled message's footer. */
@Composable
private fun WaitingMessageStatus(waiting: ThreadWaitingRow, onOpenActions: (() -> Unit)?) {
    // The phase already says what the web's status key says — including the
    // three unsettled wordings, and "outcome unknown" for a row that must be
    // resolved (its clock keeps the settled look, as on the web).
    val status = stringResource(waiting.phase.label)
    val ink = sendLineInk(SendLineSurface.Panel)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f, fill = false).testTag("chat-waiting-status"),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SendStatusIcon(waiting.phase, ink)
            Text(text = status, style = sendLineStyle, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onOpenActions != null) {
            MessageActionButton(
                onClick = onOpenActions,
                tag = "chat-waiting-actions",
                description = stringResource(R.string.pending_row_actions),
            ) {
                Icon(HapiIcons.MoreHorizontal, contentDescription = null, tint = ink, modifier = Modifier.size(14.dp))
            }
        }
    }
}

private fun layoutMatchesTranscript(
    info: LazyListLayoutInfo,
    rows: List<TranscriptItem>,
    waitingKey: String?,
): Boolean = info.totalItemsCount == rows.size + 1 + (if (waitingKey != null) 1 else 0) &&
    info.viewportSize.height > 0 && info.visibleItemsInfo.isNotEmpty() &&
    info.visibleItemsInfo.all { item ->
        when {
            item.index == 0 -> item.key == HISTORY_KEY
            waitingKey != null && item.index == rows.size + 1 -> item.key == waitingKey
            else -> rows.getOrNull(item.index - 1)?.key == item.key
        }
    }

private data class LayoutReport(
    val version: Long,
    val readRevision: Long?,
    val matches: Boolean,
    val hasContent: Boolean,
    val short: Boolean,
    val nearTop: Boolean,
    val atBottom: Boolean,
    val scrolling: Boolean,
    val ownScroll: Boolean,
    val following: Boolean,
    val locating: Boolean,
    val ids: Set<String>,
    val visibleHeight: Int,
)

private data class LocateRow(val index: Int, val key: String, val memberId: String?)
private data class LocateBounds(val coordinates: LayoutCoordinates, val top: Float, val height: Int)
private data class LocateGeometry(val viewportHeight: Int, val cardHeight: Int, val scrollBy: Float)

@Composable
private fun locatedCardModifier(): Modifier {
    val tokens = MaterialTheme.hapiTokens
    val corner = 8.dp
    // A light wash also shows over opaque user/tool surfaces; no reflow or
    // change to text rendering, links, or the card's hit area.
    val tint = tokens.searchMatchBg.copy(alpha = minOf(tokens.searchMatchBg.alpha, 0.3f))
    return Modifier.testTag("chat-located-card")
        .border(1.dp, tokens.searchMatchOutline, RoundedCornerShape(corner))
        .drawWithContent {
            drawContent()
            drawRoundRect(tint, cornerRadius = CornerRadius(corner.toPx()))
        }
}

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
