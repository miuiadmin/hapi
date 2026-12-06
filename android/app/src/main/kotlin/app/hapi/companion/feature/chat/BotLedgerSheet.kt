package app.hapi.companion.feature.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.hapi.companion.R
import app.hapi.companion.ui.components.HapiAlertDialog
import app.hapi.companion.ui.components.HapiButton
import app.hapi.companion.ui.components.HapiButtonSize
import app.hapi.companion.ui.components.HapiButtonVariant
import app.hapi.companion.ui.components.HapiDialogConfirmButton
import app.hapi.companion.ui.components.HapiDialogDismissButton
import app.hapi.companion.ui.components.HapiIcons
import app.hapi.companion.ui.components.HapiTextField
import app.hapi.companion.ui.components.Text
import app.hapi.companion.ui.theme.HapiPalette
import app.hapi.companion.ui.theme.hapi
import app.hapi.companion.ui.theme.hapiTokens
import app.hapi.protocol.wire.BOT_ITEM_COMMENT_MAX_LENGTH
import app.hapi.protocol.wire.BOT_ITEM_DETAIL_MAX_LENGTH
import app.hapi.protocol.wire.BOT_ITEM_TITLE_MAX_LENGTH
import app.hapi.protocol.wire.BotDisplayStatus
import app.hapi.protocol.wire.BotItem
import app.hapi.protocol.wire.BotItemDraftError
import app.hapi.protocol.wire.BotItemEvent
import app.hapi.protocol.wire.BotItemTab
import app.hapi.protocol.wire.BotStatusKey
import app.hapi.protocol.wire.BotStatusTone
import app.hapi.protocol.wire.BotSummary
import app.hapi.protocol.wire.BotWorker
import app.hapi.protocol.wire.BotWorkerActivity
import app.hapi.protocol.wire.NeedsYouEntry
import app.hapi.protocol.wire.OptionalField
import app.hapi.protocol.wire.UpdateBotItemRequest
import app.hapi.protocol.wire.botDisplayStatus
import app.hapi.protocol.wire.botWorkerActivity
import app.hapi.protocol.wire.isBotItemSnoozed
import app.hapi.protocol.wire.snoozeOneHourFrom
import app.hapi.protocol.wire.splitBotItems
import app.hapi.protocol.wire.tomorrowNineAm
import app.hapi.protocol.wire.validateBotItemComment
import app.hapi.protocol.wire.validateBotItemDetail
import app.hapi.protocol.wire.validateBotItemTitle
import java.text.DateFormat
import java.util.Date
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/** Phone bar below the chat header (`web/src/components/Bots/BotLedgerBar.tsx`). */
@Composable
fun BotLedgerBar(
    bot: BotSummary,
    active: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.hapiTokens
    val needs = bot.counts.needsYou
    val desc = stringResource(if (active) R.string.bots_ledger_close else R.string.bots_ledger_open)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(tokens.bg)
                .clickable(onClick = onToggle)
                .semantics { contentDescription = desc }
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .testTag("bot-ledger-bar"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = HapiIcons.Ledger,
                contentDescription = null,
                tint = MaterialTheme.hapi.hint,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.bots_ledger_title),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = tokens.fg,
                modifier = Modifier.weight(1f),
            )
            if (needs > 0) {
                val badgeText = if (needs > 99) "99+" else needs.toString()
                val badgeDesc = stringResource(R.string.bots_needs_you_badge, needs)
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 18.dp, minHeight = 16.dp)
                        .clip(CircleShape)
                        .background(HapiPalette.red600)
                        .padding(horizontal = 5.dp)
                        .semantics { contentDescription = badgeDesc }
                        .testTag("bot-ledger-bar-badge"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = badgeText, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                }
            }
            Icon(
                imageVector = if (active) HapiIcons.ChevronDown else HapiIcons.Chevron,
                contentDescription = null,
                tint = MaterialTheme.hapi.hint,
                modifier = Modifier.size(14.dp),
            )
        }
        HorizontalDivider(color = tokens.divider)
    }
}

/** Full-screen modal ledger drawer on phone (`web/src/components/Bots/BotLedgerSheet.tsx`). */
@Composable
fun BotLedgerSheet(
    viewModel: BotLedgerViewModel,
    ledgerTick: Long,
    onDismiss: () -> Unit,
    onOpenSession: (String) -> Unit,
    onBotGone: () -> Unit,
) {
    val state by viewModel.state.collectAsState()

    LaunchedEffect(viewModel.botId, ledgerTick) {
        viewModel.refreshNow(showLoading = state.bot == null && state.loading)
    }

    LaunchedEffect(state.notFound) {
        if (state.notFound) {
            onBotGone()
            onDismiss()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BotLedgerSheetContent(
            state = state,
            onDismiss = onDismiss,
            onOpenSession = { sid ->
                onDismiss()
                onOpenSession(sid)
            },
            onRetry = { viewModel.refresh(showLoading = true) },
            onSelectTab = viewModel::setTab,
            onTogglePaused = viewModel::togglePaused,
            onArchiveBot = {
                viewModel.archiveBot()
                onDismiss()
            },
            onSetAddingItem = viewModel::setAddingItem,
            onSetDraft = viewModel::setDraft,
            onCreateItem = viewModel::createItem,
            onPatchItem = viewModel::patchItem,
            onCommentItem = viewModel::commentItem,
            onExpandItem = viewModel::loadItemEvents,
            onDismissActionError = viewModel::dismissActionError,
        )
    }
}

@Composable
internal fun BotLedgerSheetContent(
    state: BotLedgerUiState,
    onDismiss: () -> Unit,
    onOpenSession: (String) -> Unit,
    onRetry: () -> Unit,
    onSelectTab: (BotItemTab) -> Unit,
    onTogglePaused: () -> Unit,
    onArchiveBot: suspend () -> Unit,
    onSetAddingItem: (Boolean) -> Unit,
    onSetDraft: (String, String) -> Unit,
    onCreateItem: suspend (String, String?) -> Unit,
    onPatchItem: suspend (String, UpdateBotItemRequest) -> Boolean,
    onCommentItem: suspend (String, String) -> String?,
    onExpandItem: (String) -> Unit,
    onDismissActionError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.hapiTokens
    val scope = rememberCoroutineScope()
    val bot = state.bot
    val split = remember(state.items, state.needsYou) { splitBotItems(state.items, state.needsYou) }
    val status = bot?.let(::botDisplayStatus)
    val pausable = bot != null && bot.state != "creating" && bot.state != "failed" && bot.state != "archived"

    var archiveConfirmOpen by remember { mutableStateOf(false) }
    var archiveError by remember { mutableStateOf<String?>(null) }

    fun sessionLabel(sessionId: String): String {
        if (bot != null && sessionId == bot.homeChatSessionId) return bot.name
        return state.workers.firstOrNull { it.sessionId == sessionId }?.name ?: sessionId.take(8)
    }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .testTag("bot-ledger-sheet"),
        color = tokens.bg,
        contentColor = tokens.fg,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = bot?.name ?: stringResource(R.string.bots_ledger_title),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (status != null) {
                        val toneColor = when (status.tone) {
                            BotStatusTone.NORMAL -> MaterialTheme.hapi.hint
                            BotStatusTone.WARNING -> tokens.badgeWarningText
                            BotStatusTone.DANGER -> if (tokens.isDark) HapiPalette.red400 else HapiPalette.red600
                        }
                        Text(
                            text = stringResource(ledgerStatusLabelRes(status)),
                            fontSize = 12.sp,
                            color = toneColor,
                        )
                    }
                }
                if (pausable) {
                    val isPaused = bot?.state == "paused"
                    HapiButton(
                        label = stringResource(if (isPaused) R.string.bots_ledger_resume else R.string.bots_ledger_pause),
                        onClick = onTogglePaused,
                        enabled = !state.pauseBusy,
                        size = HapiButtonSize.Small,
                        variant = if (isPaused) HapiButtonVariant.Filled else HapiButtonVariant.Outline,
                        modifier = Modifier.testTag("bot-ledger-pause-button"),
                    )
                }
                if (bot != null && bot.state != "creating") {
                    IconButton(
                        onClick = {
                            archiveError = null
                            archiveConfirmOpen = true
                        },
                        enabled = !state.archiveBusy,
                        modifier = Modifier.size(32.dp).testTag("bot-ledger-archive-button"),
                    ) {
                        Icon(
                            imageVector = HapiIcons.Archive,
                            contentDescription = stringResource(R.string.bots_ledger_archive),
                            tint = MaterialTheme.hapi.hint,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(32.dp).testTag("bot-ledger-close-button"),
                ) {
                    Icon(
                        imageVector = HapiIcons.X,
                        contentDescription = stringResource(R.string.bots_ledger_close),
                        tint = MaterialTheme.hapi.hint,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            if (bot?.state == "paused") {
                Text(
                    text = stringResource(R.string.bots_ledger_pause_hint),
                    fontSize = 12.sp,
                    color = MaterialTheme.hapi.hint,
                    modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp),
                )
            }
            if (state.pauseError != null) {
                Text(
                    text = state.pauseError.takeIf { it.isNotBlank() } ?: stringResource(R.string.bots_ledger_pause_failed),
                    fontSize = 12.sp,
                    color = if (tokens.isDark) HapiPalette.red400 else HapiPalette.red600,
                    modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp),
                )
            }
            HorizontalDivider(color = tokens.border)

            // Tabs
            Row(modifier = Modifier.fillMaxWidth()) {
                LedgerTabButton(
                    label = stringResource(R.string.bots_ledger_tab_needs_you),
                    count = state.needsYou.size,
                    selected = state.activeTab == BotItemTab.NEEDS_YOU,
                    badgeUrgent = true,
                    onClick = { onSelectTab(BotItemTab.NEEDS_YOU) },
                    modifier = Modifier.weight(1f).testTag("bot-tab-needs-you"),
                )
                LedgerTabButton(
                    label = stringResource(R.string.bots_ledger_tab_in_progress),
                    count = split.inProgress.size,
                    selected = state.activeTab == BotItemTab.IN_PROGRESS,
                    badgeUrgent = false,
                    onClick = { onSelectTab(BotItemTab.IN_PROGRESS) },
                    modifier = Modifier.weight(1f).testTag("bot-tab-in-progress"),
                )
                LedgerTabButton(
                    label = stringResource(R.string.bots_ledger_tab_done),
                    count = split.done.size,
                    selected = state.activeTab == BotItemTab.DONE,
                    badgeUrgent = false,
                    onClick = { onSelectTab(BotItemTab.DONE) },
                    modifier = Modifier.weight(1f).testTag("bot-tab-done"),
                )
            }
            HorizontalDivider(color = tokens.border)

            // Body
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    state.loading -> {
                        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.app_loading), fontSize = 14.sp, color = MaterialTheme.hapi.hint)
                        }
                    }
                    state.loadFailed && state.items.isEmpty() && state.needsYou.isEmpty() -> {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = state.loadError ?: stringResource(R.string.bots_ledger_load_failed),
                                fontSize = 13.sp,
                                color = if (tokens.isDark) HapiPalette.red400 else HapiPalette.red600,
                            )
                            Spacer(Modifier.height(10.dp))
                            HapiButton(
                                label = stringResource(R.string.bots_ledger_retry),
                                onClick = onRetry,
                                size = HapiButtonSize.Small,
                                variant = HapiButtonVariant.Secondary,
                            )
                        }
                    }
                    else -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            state.actionError?.let { err ->
                                val msg = err.text ?: stringResource(R.string.bots_ledger_item_action_failed)
                                val displayMsg = if (err.number != null && err.title != null) {
                                    stringResource(R.string.bots_ledger_action_error_item, err.number, err.title, msg)
                                } else {
                                    msg
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(if (tokens.isDark) HapiPalette.red900.copy(alpha = 0.25f) else HapiPalette.red50)
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                        .testTag("bot-ledger-action-error"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = displayMsg,
                                        fontSize = 12.sp,
                                        color = if (tokens.isDark) HapiPalette.red400 else HapiPalette.red600,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "×",
                                        fontSize = 15.sp,
                                        color = if (tokens.isDark) HapiPalette.red400 else HapiPalette.red600,
                                        modifier = Modifier.clickable(onClick = onDismissActionError).padding(horizontal = 6.dp),
                                    )
                                }
                            }

                            when (state.activeTab) {
                                BotItemTab.NEEDS_YOU -> NeedsYouTab(
                                    entries = state.needsYou,
                                    items = state.items,
                                    botName = bot?.name ?: "",
                                    drafts = state.drafts,
                                    pendingComments = state.pendingComments,
                                    busyItems = state.busyItems,
                                    sessionLabel = ::sessionLabel,
                                    onOpenSession = onOpenSession,
                                    onSetDraft = onSetDraft,
                                    onComment = onCommentItem,
                                    onPatchItem = onPatchItem,
                                    modifier = Modifier.weight(1f),
                                )
                                BotItemTab.IN_PROGRESS -> ItemsTab(
                                    items = split.inProgress,
                                    done = false,
                                    adding = state.addingItem,
                                    creatingItem = state.creatingItem,
                                    drafts = state.drafts,
                                    eventsByItem = state.eventsByItem,
                                    pendingComments = state.pendingComments,
                                    busyItems = state.busyItems,
                                    sessionLabel = ::sessionLabel,
                                    onOpenSession = onOpenSession,
                                    onAddingChange = onSetAddingItem,
                                    onSetDraft = onSetDraft,
                                    onCreateItem = onCreateItem,
                                    onPatchItem = onPatchItem,
                                    onCommentItem = onCommentItem,
                                    onExpandItem = onExpandItem,
                                    modifier = Modifier.weight(1f),
                                )
                                BotItemTab.DONE -> ItemsTab(
                                    items = split.done,
                                    done = true,
                                    adding = false,
                                    creatingItem = false,
                                    drafts = state.drafts,
                                    eventsByItem = state.eventsByItem,
                                    pendingComments = state.pendingComments,
                                    busyItems = state.busyItems,
                                    sessionLabel = ::sessionLabel,
                                    onOpenSession = onOpenSession,
                                    onAddingChange = {},
                                    onSetDraft = onSetDraft,
                                    onCreateItem = onCreateItem,
                                    onPatchItem = onPatchItem,
                                    onCommentItem = onCommentItem,
                                    onExpandItem = onExpandItem,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }

            BotWorkersFooter(
                workers = state.workers,
                sessionLabel = ::sessionLabel,
                onOpenSession = onOpenSession,
            )
        }
    }

    if (archiveConfirmOpen && bot != null) {
        val failText = stringResource(R.string.bots_ledger_archive_failed)
        HapiAlertDialog(
            onDismissRequest = { if (!state.archiveBusy) archiveConfirmOpen = false },
            title = { Text(stringResource(R.string.bots_row_archive_title, bot.name)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.bots_ledger_archive_desc))
                    archiveError?.let { msg ->
                        Text(msg, fontSize = 12.sp, color = if (tokens.isDark) HapiPalette.red400 else HapiPalette.red600)
                    }
                }
            },
            confirmButton = {
                HapiDialogConfirmButton(
                    label = stringResource(R.string.bots_ledger_archive_confirm),
                    variant = HapiButtonVariant.Destructive,
                    enabled = !state.archiveBusy,
                    onClick = {
                        archiveError = null
                        scope.launch {
                            try {
                                onArchiveBot()
                                archiveConfirmOpen = false
                            } catch (c: CancellationException) {
                                throw c
                            } catch (e: Exception) {
                                archiveError = e.message?.takeIf { it.isNotBlank() } ?: failText
                            }
                        }
                    },
                )
            },
            dismissButton = {
                HapiDialogDismissButton(
                    label = stringResource(R.string.home_cancel),
                    enabled = !state.archiveBusy,
                    onClick = { archiveConfirmOpen = false },
                )
            },
        )
    }
}

@Composable
private fun LedgerTabButton(
    label: String,
    count: Int,
    selected: Boolean,
    badgeUrgent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.hapiTokens
    Column(
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(top = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) tokens.link else MaterialTheme.hapi.hint,
                maxLines = 1,
            )
            if (count > 0) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (badgeUrgent) HapiPalette.red600 else tokens.border)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = count.toString(),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (badgeUrgent) Color.White else tokens.fg,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(if (selected) tokens.link else Color.Transparent),
        )
    }
}

@Composable
private fun NeedsYouTab(
    entries: List<NeedsYouEntry>,
    items: List<BotItem>,
    botName: String,
    drafts: Map<String, String>,
    pendingComments: Set<String>,
    busyItems: Set<String>,
    sessionLabel: (String) -> String,
    onOpenSession: (String) -> Unit,
    onSetDraft: (String, String) -> Unit,
    onComment: suspend (String, String) -> String?,
    onPatchItem: suspend (String, UpdateBotItemRequest) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val requests = remember(entries) { entries.filter { it.kind == "request" } }
    val questions = remember(entries) { entries.filter { it.kind == "question" } }
    val itemsById = remember(items) { items.associateBy { it.id } }

    if (entries.isEmpty()) {
        Box(modifier = modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.bots_ledger_needs_you_empty), fontSize = 14.sp, color = MaterialTheme.hapi.hint)
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (requests.isNotEmpty()) {
            item(key = "requests-header") {
                Text(
                    text = stringResource(R.string.bots_ledger_requests).uppercase(),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.hapi.hint,
                )
            }
            items(requests, key = { "req-${it.sessionId}-${it.requestId}" }) { req ->
                RequestEntryCard(
                    entry = req,
                    sessionLabel = sessionLabel(req.sessionId.orEmpty()),
                    onOpenSession = { req.sessionId?.let(onOpenSession) },
                )
            }
        }
        if (questions.isNotEmpty()) {
            item(key = "questions-header") {
                Text(
                    text = stringResource(R.string.bots_ledger_questions, botName).uppercase(),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.hapi.hint,
                )
            }
            items(questions, key = { "q-${it.itemId}" }) { q ->
                val itemId = q.itemId ?: return@items
                val backedItem = itemsById[itemId]
                QuestionCard(
                    entry = q,
                    item = backedItem,
                    draftText = drafts[itemId] ?: "",
                    commentPending = itemId in pendingComments,
                    itemBusy = itemId in busyItems,
                    sessionLabel = sessionLabel,
                    onOpenSession = onOpenSession,
                    onDraftChange = { onSetDraft(itemId, it) },
                    onComment = { text -> onComment(itemId, text) },
                    onPatch = { req -> onPatchItem(itemId, req) },
                )
            }
        }
    }
}

@Composable
private fun RequestEntryCard(
    entry: NeedsYouEntry,
    sessionLabel: String,
    onOpenSession: () -> Unit,
) {
    val tokens = MaterialTheme.hapiTokens
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (tokens.isDark) HapiPalette.red900.copy(alpha = 0.2f) else HapiPalette.red50,
        border = BorderStroke(1.dp, if (tokens.isDark) HapiPalette.red400.copy(alpha = 0.4f) else HapiPalette.red600.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth().testTag("bot-request-card"),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(sessionLabel, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = tokens.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = entry.tool.orEmpty(),
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.hapi.hint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            HapiButton(
                label = stringResource(R.string.bots_ledger_go_answer),
                onClick = onOpenSession,
                size = HapiButtonSize.Small,
                variant = HapiButtonVariant.Destructive,
            )
        }
    }
}

@Composable
private fun QuestionCard(
    entry: NeedsYouEntry,
    item: BotItem?,
    draftText: String,
    commentPending: Boolean,
    itemBusy: Boolean,
    sessionLabel: (String) -> String,
    onOpenSession: (String) -> Unit,
    onDraftChange: (String) -> Unit,
    onComment: suspend (String) -> String?,
    onPatch: suspend (UpdateBotItemRequest) -> Boolean,
) {
    val tokens = MaterialTheme.hapiTokens
    val scope = rememberCoroutineScope()
    val ask = entry.ask ?: return
    val options = ask.options.orEmpty()
    val recommended = ask.recommended
    var showBackground by remember { mutableStateOf(false) }
    var commentError by remember { mutableStateOf<String?>(null) }
    val commentFailFallback = stringResource(R.string.bots_ledger_comment_failed)

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = tokens.secondaryBg,
        border = BorderStroke(1.dp, tokens.border),
        modifier = Modifier.fillMaxWidth().testTag("bot-question-card"),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("#${entry.number ?: 0}", fontSize = 11.sp, color = MaterialTheme.hapi.hint)
                Text(
                    text = entry.title.orEmpty(),
                    fontSize = 12.sp,
                    color = tokens.fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                entry.workerSessionId?.let { wid ->
                    Text(
                        text = stringResource(R.string.bots_ledger_item_worker, sessionLabel(wid)),
                        fontSize = 11.sp,
                        color = tokens.link,
                        modifier = Modifier.clickable { onOpenSession(wid) },
                    )
                }
            }
            Text(text = ask.question, fontSize = 14.sp, color = tokens.fg)
            if (!item?.detail.isNullOrBlank()) {
                Text(
                    text = stringResource(if (showBackground) R.string.bots_ledger_question_background_hide else R.string.bots_ledger_question_background),
                    fontSize = 12.sp,
                    color = tokens.link,
                    modifier = Modifier.clickable { showBackground = !showBackground },
                )
                if (showBackground) {
                    Text(item?.detail.orEmpty(), fontSize = 12.sp, color = MaterialTheme.hapi.hint)
                }
            }
            if (options.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    options.forEachIndexed { idx, opt ->
                        val isRec = recommended == idx
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = tokens.bg,
                            border = BorderStroke(1.dp, if (isRec) tokens.link else tokens.border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = !commentPending) {
                                    scope.launch {
                                        commentError = onComment(opt.label)?.let { it.ifEmpty { commentFailFallback } }
                                    }
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(opt.label, fontSize = 13.sp, color = tokens.fg, modifier = Modifier.weight(1f))
                                if (isRec) {
                                    Text(
                                        text = stringResource(R.string.bots_ledger_recommended),
                                        fontSize = 11.sp,
                                        color = tokens.link,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            BotCommentBox(
                draft = draftText,
                pending = commentPending,
                error = commentError,
                onDraftChange = {
                    commentError = null
                    onDraftChange(it)
                },
                onSubmit = { text ->
                    scope.launch {
                        commentError = onComment(text)?.let { it.ifEmpty { commentFailFallback } }
                    }
                },
            )
            if (item != null) {
                BotItemActionsRow(item = item, busy = itemBusy, onPatch = onPatch)
            }
        }
    }
}

@Composable
private fun ItemsTab(
    items: List<BotItem>,
    done: Boolean,
    adding: Boolean,
    creatingItem: Boolean,
    drafts: Map<String, String>,
    eventsByItem: Map<String, BotItemEventsUi>,
    pendingComments: Set<String>,
    busyItems: Set<String>,
    sessionLabel: (String) -> String,
    onOpenSession: (String) -> Unit,
    onAddingChange: (Boolean) -> Unit,
    onSetDraft: (String, String) -> Unit,
    onCreateItem: suspend (String, String?) -> Unit,
    onPatchItem: suspend (String, UpdateBotItemRequest) -> Boolean,
    onCommentItem: suspend (String, String) -> String?,
    onExpandItem: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!done) {
            item(key = "new-item-header") {
                if (adding) {
                    NewBotItemForm(
                        title = drafts[BotLedgerViewModel.NEW_ITEM_TITLE_DRAFT_ID] ?: "",
                        detail = drafts[BotLedgerViewModel.NEW_ITEM_DETAIL_DRAFT_ID] ?: "",
                        creating = creatingItem,
                        onTitleChange = { onSetDraft(BotLedgerViewModel.NEW_ITEM_TITLE_DRAFT_ID, it) },
                        onDetailChange = { onSetDraft(BotLedgerViewModel.NEW_ITEM_DETAIL_DRAFT_ID, it) },
                        onSubmit = onCreateItem,
                        onCancel = { onAddingChange(false) },
                    )
                } else {
                    HapiButton(
                        label = stringResource(R.string.bots_ledger_new_item),
                        onClick = { onAddingChange(true) },
                        size = HapiButtonSize.Small,
                        variant = HapiButtonVariant.Outline,
                        modifier = Modifier.testTag("bot-new-item-button"),
                    )
                }
            }
        }
        if (items.isEmpty()) {
            item(key = "empty-items") {
                Text(
                    text = stringResource(if (done) R.string.bots_ledger_items_empty_done else R.string.bots_ledger_items_empty_in_progress),
                    fontSize = 13.sp,
                    color = MaterialTheme.hapi.hint,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            }
        } else {
            items(items, key = { it.id }) { item ->
                BotItemCardView(
                    item = item,
                    eventsUi = eventsByItem[item.id],
                    draftText = drafts[item.id] ?: "",
                    commentPending = item.id in pendingComments,
                    itemBusy = item.id in busyItems,
                    sessionLabel = sessionLabel,
                    onOpenSession = onOpenSession,
                    onExpand = { onExpandItem(item.id) },
                    onDraftChange = { onSetDraft(item.id, it) },
                    onComment = { text -> onCommentItem(item.id, text) },
                    onPatch = { req -> onPatchItem(item.id, req) },
                )
            }
        }
    }
}

@Composable
private fun NewBotItemForm(
    title: String,
    detail: String,
    creating: Boolean,
    onTitleChange: (String) -> Unit,
    onDetailChange: (String) -> Unit,
    onSubmit: suspend (String, String?) -> Unit,
    onCancel: () -> Unit,
) {
    val tokens = MaterialTheme.hapiTokens
    val scope = rememberCoroutineScope()
    var errorRes by remember { mutableStateOf<BotItemDraftError?>(null) }
    var apiError by remember { mutableStateOf<String?>(null) }
    val failFallback = stringResource(R.string.bots_ledger_item_action_failed)

    val resolvedError = apiError ?: when (errorRes) {
        BotItemDraftError.TITLE_REQUIRED -> stringResource(R.string.bots_ledger_error_title_required)
        BotItemDraftError.TITLE_TOO_LONG -> pluralStringResource(R.plurals.bots_ledger_error_title_too_long, BOT_ITEM_TITLE_MAX_LENGTH, BOT_ITEM_TITLE_MAX_LENGTH)
        BotItemDraftError.DETAIL_TOO_LONG -> pluralStringResource(R.plurals.bots_ledger_error_detail_too_long, BOT_ITEM_DETAIL_MAX_LENGTH, BOT_ITEM_DETAIL_MAX_LENGTH)
        else -> null
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = tokens.bg,
        border = BorderStroke(1.dp, tokens.border),
        modifier = Modifier.fillMaxWidth().testTag("bot-new-item-form"),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HapiTextField(
                value = title,
                onValueChange = {
                    errorRes = null
                    apiError = null
                    onTitleChange(it)
                },
                placeholder = stringResource(R.string.bots_ledger_item_title_placeholder),
                label = stringResource(R.string.bots_ledger_item_title),
                onDone = {},
                onEscape = onCancel,
                enabled = !creating,
                tag = "bot-new-item-title",
            )
            HapiTextField(
                value = detail,
                onValueChange = {
                    errorRes = null
                    apiError = null
                    onDetailChange(it)
                },
                placeholder = stringResource(R.string.bots_ledger_item_detail),
                label = stringResource(R.string.bots_ledger_item_detail),
                onDone = {},
                onEscape = onCancel,
                enabled = !creating,
                tag = "bot-new-item-detail",
            )
            resolvedError?.let { msg ->
                Text(msg, fontSize = 12.sp, color = if (tokens.isDark) HapiPalette.red400 else HapiPalette.red600)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HapiButton(
                    label = stringResource(R.string.bots_ledger_item_add),
                    enabled = !creating,
                    size = HapiButtonSize.Small,
                    modifier = Modifier.testTag("bot-new-item-submit"),
                    onClick = {
                        val problem = validateBotItemTitle(title) ?: validateBotItemDetail(detail)
                        if (problem != null) {
                            errorRes = problem
                            return@HapiButton
                        }
                        scope.launch {
                            try {
                                onSubmit(title.trim(), detail.trim().takeIf { it.isNotEmpty() })
                                onCancel()
                            } catch (c: CancellationException) {
                                throw c
                            } catch (e: Exception) {
                                apiError = e.message?.takeIf { it.isNotBlank() } ?: failFallback
                            }
                        }
                    },
                )
                HapiButton(
                    label = stringResource(R.string.home_cancel),
                    enabled = !creating,
                    size = HapiButtonSize.Small,
                    variant = HapiButtonVariant.Secondary,
                    onClick = onCancel,
                )
            }
        }
    }
}

@Composable
private fun BotItemCardView(
    item: BotItem,
    eventsUi: BotItemEventsUi?,
    draftText: String,
    commentPending: Boolean,
    itemBusy: Boolean,
    sessionLabel: (String) -> String,
    onOpenSession: (String) -> Unit,
    onExpand: () -> Unit,
    onDraftChange: (String) -> Unit,
    onComment: suspend (String) -> String?,
    onPatch: suspend (UpdateBotItemRequest) -> Boolean,
) {
    val tokens = MaterialTheme.hapiTokens
    val scope = rememberCoroutineScope()
    var expanded by remember(item.id) { mutableStateOf(false) }
    var commentError by remember { mutableStateOf<String?>(null) }
    val commentFailFallback = stringResource(R.string.bots_ledger_comment_failed)
    val closed = item.status == "done" || item.status == "canceled"
    val snoozed = isBotItemSnoozed(item)

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = tokens.secondaryBg,
        border = BorderStroke(1.dp, tokens.border),
        modifier = Modifier.fillMaxWidth().testTag("bot-item-card-${item.number}"),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        val next = !expanded
                        expanded = next
                        if (next && eventsUi == null) onExpand()
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("#${item.number}", fontSize = 11.sp, color = MaterialTheme.hapi.hint)
                Text(item.title, fontSize = 14.sp, color = tokens.fg, modifier = Modifier.weight(1f))
                StatusPill(status = item.status)
            }
            val until = item.snoozedUntil
            if (snoozed && until != null) {
                Text(
                    text = stringResource(R.string.bots_ledger_item_snoozed_until, formatLedgerTime(until)),
                    fontSize = 12.sp,
                    color = MaterialTheme.hapi.hint,
                    modifier = Modifier.padding(start = 34.dp, end = 12.dp, bottom = 8.dp),
                )
            }
            if (expanded) {
                HorizontalDivider(color = tokens.border)
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (item.detail.isNotBlank()) {
                        Text(item.detail, fontSize = 12.sp, color = MaterialTheme.hapi.hint)
                    }
                    item.workerSessionId?.let { wid ->
                        Text(
                            text = stringResource(R.string.bots_ledger_item_worker, sessionLabel(wid)),
                            fontSize = 12.sp,
                            color = tokens.link,
                            modifier = Modifier.clickable { onOpenSession(wid) },
                        )
                    }
                    BotItemActionsRow(item = item, busy = itemBusy, onPatch = onPatch)
                    Text(
                        text = stringResource(R.string.bots_ledger_item_activity).uppercase(),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.hapi.hint,
                    )
                    when {
                        eventsUi == null || eventsUi.loading -> Text(stringResource(R.string.app_loading), fontSize = 12.sp, color = MaterialTheme.hapi.hint)
                        eventsUi.failed -> Text(eventsUi.error ?: stringResource(R.string.bots_ledger_load_failed), fontSize = 12.sp, color = if (tokens.isDark) HapiPalette.red400 else HapiPalette.red600)
                        eventsUi.events.isEmpty() -> Text(stringResource(R.string.bots_ledger_events_empty), fontSize = 12.sp, color = MaterialTheme.hapi.hint)
                        else -> eventsUi.events.sortedBy { it.seq }.forEach { ev ->
                            BotEventLine(ev)
                        }
                    }
                    if (closed) {
                        Text(stringResource(R.string.bots_ledger_item_closed_read_only), fontSize = 11.sp, color = MaterialTheme.hapi.hint)
                    } else {
                        BotCommentBox(
                            draft = draftText,
                            pending = commentPending,
                            error = commentError,
                            onDraftChange = {
                                commentError = null
                                onDraftChange(it)
                            },
                            onSubmit = { text ->
                                scope.launch {
                                    commentError = onComment(text)?.let { it.ifEmpty { commentFailFallback } }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BotItemActionsRow(
    item: BotItem,
    busy: Boolean,
    onPatch: suspend (UpdateBotItemRequest) -> Boolean,
) {
    if (item.status == "done" || item.status == "canceled") return
    val scope = rememberCoroutineScope()
    val snoozed = isBotItemSnoozed(item)
    var armedDone by remember(item.id) { mutableStateOf(false) }
    var armedCancel by remember(item.id) { mutableStateOf(false) }
    var snoozeOpen by remember(item.id) { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            HapiButton(
                label = stringResource(if (armedDone) R.string.bots_ledger_item_confirm_done else R.string.bots_ledger_item_mark_done),
                enabled = !busy,
                size = HapiButtonSize.Small,
                variant = if (armedDone) HapiButtonVariant.Destructive else HapiButtonVariant.Outline,
                modifier = Modifier.testTag("bot-item-done-${item.id}"),
                onClick = {
                    if (armedDone) {
                        armedDone = false
                        scope.launch { onPatch(UpdateBotItemRequest(status = "done")) }
                    } else {
                        armedDone = true
                        armedCancel = false
                    }
                },
            )
            HapiButton(
                label = stringResource(if (armedCancel) R.string.bots_ledger_item_confirm_cancel else R.string.bots_ledger_item_cancel),
                enabled = !busy,
                size = HapiButtonSize.Small,
                variant = if (armedCancel) HapiButtonVariant.Destructive else HapiButtonVariant.Outline,
                modifier = Modifier.testTag("bot-item-cancel-${item.id}"),
                onClick = {
                    if (armedCancel) {
                        armedCancel = false
                        scope.launch { onPatch(UpdateBotItemRequest(status = "canceled")) }
                    } else {
                        armedCancel = true
                        armedDone = false
                    }
                },
            )
            if (snoozed) {
                HapiButton(
                    label = stringResource(R.string.bots_ledger_item_unsnooze),
                    enabled = !busy,
                    size = HapiButtonSize.Small,
                    variant = HapiButtonVariant.Outline,
                    modifier = Modifier.testTag("bot-item-unsnooze-${item.id}"),
                    onClick = { scope.launch { onPatch(UpdateBotItemRequest(snoozedUntil = OptionalField.Present(null))) } },
                )
            } else {
                HapiButton(
                    label = stringResource(R.string.bots_ledger_item_snooze),
                    enabled = !busy,
                    size = HapiButtonSize.Small,
                    variant = HapiButtonVariant.Outline,
                    modifier = Modifier.testTag("bot-item-snooze-${item.id}"),
                    onClick = { snoozeOpen = !snoozeOpen },
                )
            }
        }
        if (snoozeOpen && !snoozed) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HapiButton(
                    label = stringResource(R.string.bots_ledger_item_snooze_hour),
                    enabled = !busy,
                    size = HapiButtonSize.Small,
                    variant = HapiButtonVariant.Secondary,
                    onClick = {
                        snoozeOpen = false
                        scope.launch { onPatch(UpdateBotItemRequest(snoozedUntil = OptionalField.Present(snoozeOneHourFrom()))) }
                    },
                )
                HapiButton(
                    label = stringResource(R.string.bots_ledger_item_snooze_morning),
                    enabled = !busy,
                    size = HapiButtonSize.Small,
                    variant = HapiButtonVariant.Secondary,
                    onClick = {
                        snoozeOpen = false
                        scope.launch { onPatch(UpdateBotItemRequest(snoozedUntil = OptionalField.Present(tomorrowNineAm()))) }
                    },
                )
            }
        }
    }
}

@Composable
private fun BotCommentBox(
    draft: String,
    pending: Boolean,
    error: String?,
    onDraftChange: (String) -> Unit,
    onSubmit: (String) -> Unit,
) {
    val tokens = MaterialTheme.hapiTokens
    var localError by remember { mutableStateOf<BotItemDraftError?>(null) }
    val resolvedError = error ?: when (localError) {
        BotItemDraftError.COMMENT_REQUIRED -> stringResource(R.string.bots_ledger_error_comment_required)
        BotItemDraftError.COMMENT_TOO_LONG -> pluralStringResource(R.plurals.bots_ledger_error_comment_too_long, BOT_ITEM_COMMENT_MAX_LENGTH, BOT_ITEM_COMMENT_MAX_LENGTH)
        else -> null
    }

    fun trySend() {
        val problem = validateBotItemComment(draft)
        if (problem != null) {
            localError = problem
            return
        }
        localError = null
        onSubmit(draft.trim())
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(modifier = Modifier.weight(1f)) {
                HapiTextField(
                    value = draft,
                    onValueChange = {
                        localError = null
                        onDraftChange(it)
                    },
                    placeholder = stringResource(R.string.bots_ledger_comment_placeholder),
                    label = stringResource(R.string.bots_ledger_comment_label),
                    onDone = { trySend() },
                    onEscape = {},
                    enabled = !pending,
                    tag = "bot-comment-field",
                )
            }
            HapiButton(
                label = stringResource(R.string.bots_ledger_send_comment),
                enabled = !pending,
                size = HapiButtonSize.Small,
                onClick = { trySend() },
                modifier = Modifier.testTag("bot-comment-send"),
            )
        }
        resolvedError?.let { msg ->
            Text(msg, fontSize = 12.sp, color = if (tokens.isDark) HapiPalette.red400 else HapiPalette.red600)
        }
    }
}

@Composable
private fun BotWorkersFooter(
    workers: List<BotWorker>,
    sessionLabel: (String) -> String,
    onOpenSession: (String) -> Unit,
) {
    val tokens = MaterialTheme.hapiTokens
    var open by remember { mutableStateOf(false) }
    val waiting = remember(workers) { workers.count { it.pendingRequests > 0 } }
    val workersLabel = stringResource(R.string.bots_ledger_workers)
    val summary = if (waiting > 0) {
        pluralStringResource(R.plurals.bots_ledger_workers_summary_waiting, workers.size, workers.size, waiting)
    } else {
        pluralStringResource(R.plurals.bots_ledger_workers_summary, workers.size, workers.size)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = workersLabel }
            .testTag("bot-workers-footer"),
    ) {
        HorizontalDivider(color = tokens.border)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { open = !open }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = if (open) HapiIcons.ChevronDown else HapiIcons.Chevron,
                contentDescription = null,
                tint = MaterialTheme.hapi.hint,
                modifier = Modifier.size(12.dp),
            )
            Text(summary, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.hapi.hint, modifier = Modifier.weight(1f))
            if (waiting > 0) {
                Box(
                    modifier = Modifier.clip(CircleShape).background(HapiPalette.red600).padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(waiting.toString(), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                }
            }
        }
        if (open) {
            if (workers.isEmpty()) {
                Text(
                    text = stringResource(R.string.bots_ledger_workers_empty),
                    fontSize = 12.sp,
                    color = MaterialTheme.hapi.hint,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                )
            } else {
                Column(modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
                    workers.forEach { w ->
                        val activity = botWorkerActivity(w)
                        val dotColor = when (activity) {
                            BotWorkerActivity.BUSY -> tokens.link
                            BotWorkerActivity.IDLE -> MaterialTheme.hapi.hint
                            BotWorkerActivity.STOPPED -> tokens.border
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onOpenSession(w.sessionId) }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
                            Text(sessionLabel(w.sessionId), fontSize = 12.sp, color = tokens.fg, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            w.itemNumber?.let { num ->
                                Text(stringResource(R.string.bots_ledger_worker_item, num), fontSize = 11.sp, color = MaterialTheme.hapi.hint)
                            }
                            Text(
                                text = stringResource(
                                    when (activity) {
                                        BotWorkerActivity.BUSY -> R.string.bots_ledger_worker_busy
                                        BotWorkerActivity.IDLE -> R.string.bots_ledger_worker_idle
                                        BotWorkerActivity.STOPPED -> R.string.bots_ledger_worker_stopped
                                    },
                                ),
                                fontSize = 11.sp,
                                color = MaterialTheme.hapi.hint,
                            )
                            if (w.pendingRequests > 0) {
                                val pendingDesc = pluralStringResource(
                                    R.plurals.bots_ledger_worker_pending_requests,
                                    w.pendingRequests,
                                    w.pendingRequests,
                                )
                                Box(
                                    Modifier
                                        .clip(CircleShape)
                                        .background(HapiPalette.red600)
                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                        .semantics { contentDescription = pendingDesc },
                                ) {
                                    Text(w.pendingRequests.toString(), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPill(status: String) {
    val tokens = MaterialTheme.hapiTokens
    val (bg, fg, labelRes) = when (status) {
        "working" -> Triple(tokens.subtleBg, tokens.link, R.string.bots_ledger_item_status_working)
        "waiting" -> Triple(tokens.badgeWarningBg, tokens.badgeWarningText, R.string.bots_ledger_item_status_waiting)
        "needs_you" -> Triple(
            if (tokens.isDark) HapiPalette.red900.copy(alpha = 0.25f) else HapiPalette.red50,
            if (tokens.isDark) HapiPalette.red400 else HapiPalette.red600,
            R.string.bots_ledger_item_status_needs_you,
        )
        "done" -> Triple(tokens.badgeSuccessBg, tokens.badgeSuccessText, R.string.bots_ledger_item_status_done)
        "canceled" -> Triple(tokens.subtleBg, MaterialTheme.hapi.hint, R.string.bots_ledger_item_status_canceled)
        else -> Triple(tokens.subtleBg, MaterialTheme.hapi.hint, R.string.bots_ledger_item_status_planned)
    }
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, tokens.border, CircleShape)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            text = stringResource(labelRes),
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            textDecoration = if (status == "canceled") TextDecoration.LineThrough else null,
            color = fg,
        )
    }
}

@Composable
private fun BotEventLine(event: BotItemEvent) {
    val actor = stringResource(
        when (event.actor) {
            "bot" -> R.string.bots_ledger_actor_bot
            "user" -> R.string.bots_ledger_actor_user
            else -> R.string.bots_ledger_actor_system
        },
    )
    val verb = stringResource(
        when (event.kind) {
            "created" -> R.string.bots_ledger_event_created
            "status" -> R.string.bots_ledger_event_status
            "comment" -> R.string.bots_ledger_event_comment
            "ask" -> R.string.bots_ledger_event_ask
            "answered" -> R.string.bots_ledger_event_answered
            "linked" -> R.string.bots_ledger_event_linked
            "unlinked" -> R.string.bots_ledger_event_unlinked
            else -> R.string.bots_ledger_event_updated
        },
    )
    Column {
        Text(stringResource(R.string.bots_ledger_event_head, actor, verb), fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.hapiTokens.fg)
        if (event.text.isNotBlank()) {
            Text(event.text, fontSize = 12.sp, color = MaterialTheme.hapi.hint)
        }
    }
}

private fun ledgerStatusLabelRes(status: BotDisplayStatus): Int = when (status.key) {
    BotStatusKey.CREATING -> R.string.bots_status_creating
    BotStatusKey.RUNNING -> R.string.bots_status_running
    BotStatusKey.PAUSED -> R.string.bots_status_paused
    BotStatusKey.FAILED -> R.string.bots_status_failed
    BotStatusKey.MACHINE_OFFLINE -> R.string.bots_status_machine_offline
}

private fun formatLedgerTime(epochMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(epochMs))
