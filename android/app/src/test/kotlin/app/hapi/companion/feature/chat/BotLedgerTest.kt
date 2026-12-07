package app.hapi.companion.feature.chat

import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.protocol.wire.BotCounts
import app.hapi.protocol.wire.BotItem
import app.hapi.protocol.wire.BotItemAsk
import app.hapi.protocol.wire.BotItemAskOption
import app.hapi.protocol.wire.BotItemEvent
import app.hapi.protocol.wire.BotItemTab
import app.hapi.protocol.wire.BotSummary
import app.hapi.protocol.wire.BotWorker
import app.hapi.protocol.wire.CreateBotItemRequest
import app.hapi.protocol.wire.NeedsYouEntry
import app.hapi.protocol.wire.UpdateBotItemRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private class FakeLedgerGateway(
    var bot: BotSummary,
    var items: MutableList<BotItem> = mutableListOf(),
    var needsYou: MutableList<NeedsYouEntry> = mutableListOf(),
    var workers: List<BotWorker> = emptyList(),
) : BotLedgerGateway {
    val created = mutableListOf<CreateBotItemRequest>()
    val comments = mutableListOf<Pair<String, String>>()
    val patches = mutableListOf<Pair<String, UpdateBotItemRequest>>()
    var pausedCalls = mutableListOf<Boolean>()

    override suspend fun getBot(botId: String): BotSummary = bot
    override suspend fun updatePaused(botId: String, paused: Boolean): BotSummary {
        pausedCalls += paused
        bot = bot.copy(state = if (paused) "paused" else "active")
        return bot
    }
    override suspend fun archiveBot(botId: String) = Unit
    override suspend fun listItems(botId: String): List<BotItem> = items.toList()
    override suspend fun createItem(botId: String, request: CreateBotItemRequest) {
        created += request
        items += BotItem(id = "i-new", botId = botId, sessionId = "s-home", number = items.size + 10, title = request.title, status = "planned", detail = request.detail ?: "")
    }
    override suspend fun updateItem(botId: String, itemId: String, request: UpdateBotItemRequest) {
        patches += itemId to request
    }
    override suspend fun commentItem(botId: String, itemId: String, text: String) {
        comments += itemId to text
    }
    override suspend fun listItemEvents(botId: String, itemId: String): List<BotItemEvent> =
        listOf(BotItemEvent(id = 1L, itemId = itemId, seq = 1, kind = "created", actor = "bot"))
    override suspend fun getNeedsYou(botId: String): List<NeedsYouEntry> = needsYou.toList()
    override suspend fun listWorkers(botId: String): List<BotWorker> = workers
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class BotLedgerTest {
    @get:Rule val compose = createComposeRule()

    private fun sampleBot() = BotSummary(
        id = "b1",
        name = "Release Ops",
        machineId = "m1",
        homeDir = "~/.hapi/bots/release-ops",
        agent = "claude",
        homeChatSessionId = "s-home",
        state = "active",
        machineOnline = true,
        counts = BotCounts(needsYou = 2, working = 1, workers = 1),
    )

    @Test
    fun `BotLedgerBar renders badge and toggles`() {
        var clicks = 0
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                BotLedgerBar(bot = sampleBot(), active = false, onToggle = { clicks++ })
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Ledger").assertIsDisplayed()
        compose.onNodeWithTag("bot-ledger-bar-badge", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("bot-ledger-bar").performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun `BotLedgerSheet renders tabs answers question creates item and pauses bot`(): Unit = runBlocking {
        val qItem = BotItem(id = "i1", botId = "b1", sessionId = "s-home", number = 1, title = "Pick env", status = "needs_you", detail = "Staging or prod")
        val workItem = BotItem(id = "i2", botId = "b1", sessionId = "s-home", number = 2, title = "Run tests", status = "working")
        val gw = FakeLedgerGateway(
            bot = sampleBot(),
            items = mutableListOf(qItem, workItem),
            needsYou = mutableListOf(
                NeedsYouEntry(
                    kind = "question",
                    itemId = "i1",
                    number = 1,
                    title = "Pick env",
                    ask = BotItemAsk(
                        question = "Deploy where?",
                        options = listOf(BotItemAskOption("Staging"), BotItemAskOption("Production")),
                        recommended = 0,
                    ),
                ),
            ),
            workers = listOf(BotWorker(sessionId = "w1", name = "Worker A", active = true, thinking = true, itemNumber = 2)),
        )
        val vm = BotLedgerViewModel("b1", gw, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), initialBot = gw.bot)
        vm.refreshNow()

        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                val state = vm.state.collectAsState().value
                BotLedgerSheetContent(
                    state = state,
                    onDismiss = {},
                    onOpenSession = {},
                    onRetry = {},
                    onSelectTab = vm::setTab,
                    onTogglePaused = vm::togglePaused,
                    onArchiveBot = {},
                    onSetAddingItem = vm::setAddingItem,
                    onSetDraft = vm::setDraft,
                    onCreateItem = vm::createItem,
                    onPatchItem = vm::patchItem,
                    onCommentItem = vm::commentItem,
                    onExpandItem = vm::loadItemEvents,
                    onDismissActionError = vm::dismissActionError,
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Release Ops").assertIsDisplayed()
        compose.onNodeWithText("Deploy where?").assertIsDisplayed()
        compose.onNodeWithText("Recommended").assertIsDisplayed()

        // Tap recommended option to answer.
        compose.onNodeWithText("Staging").performClick()
        compose.waitForIdle()
        assertEquals(listOf("i1" to "Staging"), gw.comments)

        // Pause bot.
        compose.onNodeWithTag("bot-ledger-pause-button").performClick()
        compose.waitForIdle()
        assertEquals(listOf(true), gw.pausedCalls)

        // Switch to In progress and add new item via ViewModel + verify state.
        vm.setTab(BotItemTab.IN_PROGRESS)
        vm.createItem("Tag release", "Publish v29.163")
        assertTrue(gw.created.any { it.title == "Tag release" })

        // Workers footer expands.
        compose.onNodeWithTag("bot-workers-footer").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Worker A").assertIsDisplayed()
        Unit
    }
}
