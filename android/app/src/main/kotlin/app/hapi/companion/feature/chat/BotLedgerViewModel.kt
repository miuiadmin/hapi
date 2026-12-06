package app.hapi.companion.feature.chat

import app.hapi.data.store.BotApi
import app.hapi.data.store.BotStore
import app.hapi.data.store.isBotNotFound
import app.hapi.protocol.wire.BotItem
import app.hapi.protocol.wire.BotItemCommentRequest
import app.hapi.protocol.wire.BotItemEvent
import app.hapi.protocol.wire.BotItemTab
import app.hapi.protocol.wire.BotSummary
import app.hapi.protocol.wire.BotWorker
import app.hapi.protocol.wire.CreateBotItemRequest
import app.hapi.protocol.wire.NeedsYouEntry
import app.hapi.protocol.wire.OptionalField
import app.hapi.protocol.wire.UpdateBotItemRequest
import app.hapi.protocol.wire.UpdateBotRequest
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Gateway for a single bot's ledger operations (`BotApi` + `BotStore`). */
interface BotLedgerGateway {
    suspend fun getBot(botId: String): BotSummary
    suspend fun updatePaused(botId: String, paused: Boolean): BotSummary
    suspend fun archiveBot(botId: String)
    suspend fun listItems(botId: String): List<BotItem>
    suspend fun createItem(botId: String, request: CreateBotItemRequest)
    suspend fun updateItem(botId: String, itemId: String, request: UpdateBotItemRequest)
    suspend fun commentItem(botId: String, itemId: String, text: String)
    suspend fun listItemEvents(botId: String, itemId: String): List<BotItemEvent>
    suspend fun getNeedsYou(botId: String): List<NeedsYouEntry>
    suspend fun listWorkers(botId: String): List<BotWorker>
}

class HubBotLedgerGateway(
    private val api: BotApi,
    private val botStore: BotStore? = null,
) : BotLedgerGateway {
    override suspend fun getBot(botId: String): BotSummary = api.getBot(botId).bot

    override suspend fun updatePaused(botId: String, paused: Boolean): BotSummary =
        if (botStore != null) {
            botStore.updateBot(botId, UpdateBotRequest(paused = paused))
        } else {
            api.updateBot(botId, UpdateBotRequest(paused = paused)).bot
        }

    override suspend fun archiveBot(botId: String) {
        if (botStore != null) botStore.archiveBot(botId) else api.archiveBot(botId)
    }

    override suspend fun listItems(botId: String): List<BotItem> = api.listBotItems(botId).items

    override suspend fun createItem(botId: String, request: CreateBotItemRequest) {
        api.createBotItem(botId, request)
        botStore?.scheduleRefresh()
    }

    override suspend fun updateItem(botId: String, itemId: String, request: UpdateBotItemRequest) {
        api.updateBotItem(botId, itemId, request)
        botStore?.scheduleRefresh()
    }

    override suspend fun commentItem(botId: String, itemId: String, text: String) {
        api.commentBotItem(botId, itemId, BotItemCommentRequest(text = text))
        botStore?.scheduleRefresh()
    }

    override suspend fun listItemEvents(botId: String, itemId: String): List<BotItemEvent> =
        api.listBotItemEvents(botId, itemId).events

    override suspend fun getNeedsYou(botId: String): List<NeedsYouEntry> =
        api.getBotNeedsYou(botId).entries

    override suspend fun listWorkers(botId: String): List<BotWorker> =
        api.listBotWorkers(botId).workers
}

data class LedgerActionErrorUi(
    val text: String?,
    val itemId: String? = null,
    val number: Int? = null,
    val title: String? = null,
)

data class BotItemEventsUi(
    val events: List<BotItemEvent> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val failed: Boolean = false,
)

data class BotLedgerUiState(
    val bot: BotSummary? = null,
    val needsYou: List<NeedsYouEntry> = emptyList(),
    val items: List<BotItem> = emptyList(),
    val workers: List<BotWorker> = emptyList(),
    val eventsByItem: Map<String, BotItemEventsUi> = emptyMap(),
    val loading: Boolean = true,
    val loadFailed: Boolean = false,
    val loadError: String? = null,
    val notFound: Boolean = false,
    val activeTab: BotItemTab = BotItemTab.NEEDS_YOU,
    val addingItem: Boolean = false,
    val creatingItem: Boolean = false,
    val drafts: Map<String, String> = emptyMap(),
    val pendingComments: Set<String> = emptySet(),
    val busyItems: Set<String> = emptySet(),
    val pauseBusy: Boolean = false,
    val pauseError: String? = null,
    val archiveBusy: Boolean = false,
    val actionError: LedgerActionErrorUi? = null,
)

class BotLedgerViewModel(
    val botId: String,
    private val gateway: BotLedgerGateway,
    private val scope: CoroutineScope,
    initialBot: BotSummary? = null,
) {
    private val mutableState = MutableStateFlow(BotLedgerUiState(bot = initialBot))
    val state: StateFlow<BotLedgerUiState> = mutableState.asStateFlow()

    fun seedBot(summary: BotSummary?) {
        if (summary == null || summary.id != botId) return
        mutableState.update { cur -> cur.copy(bot = cur.bot ?: summary) }
    }

    fun setTab(tab: BotItemTab) {
        mutableState.update { it.copy(activeTab = tab, actionError = null) }
    }

    fun setAddingItem(adding: Boolean) {
        mutableState.update { it.copy(addingItem = adding) }
    }

    fun setDraft(key: String, text: String) {
        mutableState.update { cur ->
            val next = cur.drafts.toMutableMap()
            if (text.isEmpty()) next.remove(key) else next[key] = text
            cur.copy(drafts = next)
        }
    }

    fun dismissActionError() {
        mutableState.update { it.copy(actionError = null) }
    }

    fun refresh(showLoading: Boolean = false) {
        scope.launch { refreshNow(showLoading = showLoading) }
    }

    suspend fun refreshNow(showLoading: Boolean = false) {
        if (showLoading) {
            mutableState.update { it.copy(loading = true, loadFailed = false, loadError = null) }
        }
        try {
            val (bot, needsYou, items, workers) = coroutineScope {
                val b = async { gateway.getBot(botId) }
                val n = async { gateway.getNeedsYou(botId) }
                val i = async { gateway.listItems(botId) }
                val w = async { gateway.listWorkers(botId) }
                Quad(b.await(), n.await(), i.await(), w.await())
            }
            mutableState.update { cur ->
                cur.copy(
                    bot = bot,
                    needsYou = needsYou,
                    items = items,
                    workers = workers,
                    loading = false,
                    loadFailed = false,
                    loadError = null,
                )
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            if (isBotNotFound(e)) {
                mutableState.update { it.copy(loading = false, notFound = true) }
            } else {
                mutableState.update {
                    it.copy(
                        loading = false,
                        loadFailed = true,
                        loadError = e.message?.takeIf { m -> m.isNotBlank() },
                    )
                }
            }
        }
    }

    fun loadItemEvents(itemId: String) {
        mutableState.update { cur ->
            val prev = cur.eventsByItem[itemId] ?: BotItemEventsUi()
            cur.copy(eventsByItem = cur.eventsByItem + (itemId to prev.copy(loading = true, failed = false, error = null)))
        }
        scope.launch {
            try {
                val events = gateway.listItemEvents(botId, itemId)
                mutableState.update { cur ->
                    cur.copy(eventsByItem = cur.eventsByItem + (itemId to BotItemEventsUi(events = events, loading = false)))
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                mutableState.update { cur ->
                    val prev = cur.eventsByItem[itemId] ?: BotItemEventsUi()
                    cur.copy(
                        eventsByItem = cur.eventsByItem + (
                            itemId to prev.copy(
                                loading = false,
                                failed = true,
                                error = e.message?.takeIf { m -> m.isNotBlank() },
                            )
                        ),
                    )
                }
            }
        }
    }

    fun togglePaused() {
        val current = mutableState.value.bot ?: return
        if (mutableState.value.pauseBusy) return
        val nextPaused = current.state != "paused"
        mutableState.update { it.copy(pauseBusy = true, pauseError = null) }
        scope.launch {
            try {
                val updated = gateway.updatePaused(botId, nextPaused)
                mutableState.update { it.copy(bot = updated, pauseBusy = false) }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                mutableState.update {
                    it.copy(
                        pauseBusy = false,
                        pauseError = e.message?.takeIf { m -> m.isNotBlank() } ?: "",
                    )
                }
            }
        }
    }

    suspend fun archiveBot() {
        mutableState.update { it.copy(archiveBusy = true) }
        try {
            gateway.archiveBot(botId)
        } finally {
            mutableState.update { it.copy(archiveBusy = false) }
        }
    }

    suspend fun createItem(title: String, detail: String?) {
        mutableState.update { it.copy(creatingItem = true) }
        try {
            gateway.createItem(
                botId,
                CreateBotItemRequest(
                    title = title.trim(),
                    detail = detail?.trim()?.takeIf { it.isNotEmpty() },
                ),
            )
            setDraft(NEW_ITEM_TITLE_DRAFT_ID, "")
            setDraft(NEW_ITEM_DETAIL_DRAFT_ID, "")
            refreshNow(showLoading = false)
        } finally {
            mutableState.update { it.copy(creatingItem = false) }
        }
    }

    suspend fun patchItem(itemId: String, request: UpdateBotItemRequest): Boolean {
        val snapshot = mutableState.value.items
        val targetItem = snapshot.firstOrNull { it.id == itemId }
        mutableState.update { cur ->
            val optimistic = cur.items.map { item ->
                if (item.id != itemId) {
                    item
                } else {
                    item.copy(
                        status = request.status ?: item.status,
                        snoozedUntil = when (val s = request.snoozedUntil) {
                            OptionalField.Absent -> item.snoozedUntil
                            is OptionalField.Present -> s.value
                        },
                    )
                }
            }
            cur.copy(items = optimistic, busyItems = cur.busyItems + itemId, actionError = null)
        }
        return try {
            gateway.updateItem(botId, itemId, request)
            refreshNow(showLoading = false)
            true
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            mutableState.update { cur ->
                cur.copy(
                    items = snapshot,
                    actionError = LedgerActionErrorUi(
                        text = e.message?.takeIf { m -> m.isNotBlank() },
                        itemId = itemId,
                        number = targetItem?.number,
                        title = targetItem?.title,
                    ),
                )
            }
            false
        } finally {
            mutableState.update { it.copy(busyItems = it.busyItems - itemId) }
        }
    }

    suspend fun commentItem(itemId: String, text: String): String? {
        if (itemId in mutableState.value.pendingComments) return null
        mutableState.update { it.copy(pendingComments = it.pendingComments + itemId) }
        return try {
            gateway.commentItem(botId, itemId, text.trim())
            setDraft(itemId, "")
            refreshNow(showLoading = false)
            if (itemId in mutableState.value.eventsByItem) loadItemEvents(itemId)
            null
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            e.message?.takeIf { m -> m.isNotBlank() } ?: ""
        } finally {
            mutableState.update { it.copy(pendingComments = it.pendingComments - itemId) }
        }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    companion object {
        const val NEW_ITEM_TITLE_DRAFT_ID = "new-item:title"
        const val NEW_ITEM_DETAIL_DRAFT_ID = "new-item:detail"
    }
}
