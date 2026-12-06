package app.hapi.companion.feature.chat

import app.hapi.data.api.ApiError
import app.hapi.protocol.wire.AgentState
import app.hapi.protocol.wire.ConversationHistoryCapabilities
import app.hapi.protocol.wire.DecryptedMessage
import app.hapi.protocol.wire.ForkConversationResponse
import app.hapi.protocol.wire.MessagesResponse
import app.hapi.protocol.wire.OptionalField
import app.hapi.protocol.wire.RewindConversationResponse
import app.hapi.protocol.wire.Session
import app.hapi.protocol.wire.SessionCapabilities
import app.hapi.protocol.wire.SessionMetadata
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Conversation-history actions end to end at the ViewModel seam (batch 18 A):
 * the [ChatHistoryGate] projection through the real pipeline, the
 * confirm-dialog state machine, exact fork/rewind RPC payloads
 * (null-vs-localId), fork navigation via [ChatEvent.SessionSuperseded], the
 * rewind authoritative reload, and the rewind fallback / diverged error
 * classes. Reuses the [Harness] from [ChatViewModelTest] with a scripted
 * fork/rewind API.
 *
 * Timing convention (same as ChatViewModelInteractionTest): VM `scope.launch`
 * work only progresses while the test coroutine is suspended — assertions on
 * side effects wait via `first { }` / [withTimeout], never `runCurrent()`.
 */

private class HistoryApi : FakeMessagesApi() {
    val previewCalls = MutableStateFlow<List<Pair<String, String?>>>(emptyList())
    val forkCalls = MutableStateFlow<List<Pair<String, String?>>>(emptyList())
    val forkBoundaries = MutableStateFlow<List<app.hapi.protocol.wire.ForkBoundary?>>(emptyList())
    val forkLatestCompletedFlags = MutableStateFlow<List<Boolean?>>(emptyList())
    val rewindCalls = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val rewindBoundaries = MutableStateFlow<List<app.hapi.protocol.wire.ForkBoundary?>>(emptyList())
    var previewResponses: ArrayDeque<Result<app.hapi.protocol.wire.ForkPreviewResponse>> = ArrayDeque()
    var previewGate: CompletableDeferred<Unit>? = null
    var forkResult: ForkConversationResponse = ForkConversationResponse(sessionId = "sess-fork")
    var forkFailure: Exception? = null
    var forkGate: CompletableDeferred<Unit>? = null
    var rewindFailure: Exception? = null

    override suspend fun forkPreview(
        sessionId: String,
        intent: String,
        messageLocalId: String?,
    ): app.hapi.protocol.wire.ForkPreviewResponse {
        previewCalls.value = previewCalls.value + (intent to messageLocalId)
        previewGate?.await()
        if (previewResponses.isNotEmpty()) {
            return previewResponses.removeFirst().getOrThrow()
        }
        throw ApiError(404)
    }

    override suspend fun forkConversation(
        sessionId: String,
        messageLocalId: String?,
        latestCompleted: Boolean?,
        boundary: app.hapi.protocol.wire.ForkBoundary?,
    ): ForkConversationResponse {
        forkCalls.value = forkCalls.value + (sessionId to messageLocalId)
        forkBoundaries.value = forkBoundaries.value + boundary
        forkLatestCompletedFlags.value = forkLatestCompletedFlags.value + latestCompleted
        forkGate?.await()
        forkFailure?.let { throw it }
        return forkResult
    }

    override suspend fun rewindConversation(
        sessionId: String,
        messageLocalId: String,
        boundary: app.hapi.protocol.wire.ForkBoundary?,
    ): RewindConversationResponse {
        rewindCalls.value = rewindCalls.value + (sessionId to messageLocalId)
        rewindBoundaries.value = rewindBoundaries.value + boundary
        rewindFailure?.let { throw it }
        return RewindConversationResponse(success = true)
    }
}

/** Invoked user row (`id != localId`, explicit `invokedAt`). */
private fun userRow(id: String, localId: String, at: Long): DecryptedMessage = DecryptedMessage(
    id = id,
    seq = at / 1_000,
    localId = localId,
    createdAt = at,
    invokedAt = OptionalField.Present(at),
    content = buildJsonObject {
        put("role", "user")
        putJsonObject("content") {
            put("type", "text")
            put("text", "prompt $id")
        }
    },
)

private fun historyDetail(
    thinking: Boolean = false,
    active: Boolean = true,
    capabilities: ConversationHistoryCapabilities? = ConversationHistoryCapabilities(
        forkCurrent = true,
        forkAtMessage = true,
        rewindToMessage = true,
    ),
    points: Map<String, Boolean>? = mapOf("u-local-1" to true, "u-local-2" to true),
    diverged: Boolean? = null,
    agentState: AgentState? = null,
    activeTurnStartedAt: Long? = null,
): Session = Session(
    id = SESSION_ID,
    namespace = "default",
    seq = 3,
    createdAt = 1,
    updatedAt = 2,
    active = active,
    metadata = SessionMetadata(
        path = "/repo/app",
        host = "devbox",
        flavor = "codex",
        capabilities = SessionCapabilities(conversationHistory = capabilities),
        conversationHistoryPoints = points,
        conversationHistoryDiverged = diverged,
    ),
    metadataVersion = 1,
    agentState = agentState,
    agentStateVersion = 1,
    thinking = thinking,
    thinkingAt = 0,
    activeTurnStartedAt = activeTurnStartedAt,
)

private fun historyHarness(testScope: TestScope, api: HistoryApi, detail: Session): Harness {
    val harness = Harness(testScope, ScriptedTransport(listOf("ok")), api)
    harness.sessionStore.detailToLoad = detail
    return harness
}

private fun tailWithOneTurn(): MessagesResponse = MessagesResponse(
    listOf(userRow("u1", "u-local-1", 1_000), agentMessage("a1", 2, 2_000, "done")),
    page("latest", hasMore = false),
)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ChatViewModelConversationHistoryTest {

    /** Starts the harness and waits until the scripted turn is rendered. */
    private suspend fun Harness.startWithTurn() {
        api.tailResponses += tailWithOneTurn()
        viewModel.start()
        viewModel.uiState.first { it.blocks.isNotEmpty() }
    }

    /** Collects VM events into [events] while the caller suspends. */
    private fun Harness.recordEvents(events: MutableList<ChatEvent>) {
        scope.launch { viewModel.events.collect { events += it } }
    }

    // ---------------------------------------------------------------- gate --

    @Test
    fun `history gate surfaces capabilities points and the latest boundary`() = runTest {
        val api = HistoryApi()
        val h = historyHarness(this, api, historyDetail())
        h.startWithTurn()

        val state = h.viewModel.uiState.first { it.historyGate.available }
        val gate = state.historyGate
        assertFalse(gate.locked)
        assertTrue(gate.forkCurrent)
        assertTrue(gate.forkAtMessage)
        assertTrue(gate.rewindToMessage)
        assertEquals(mapOf("u-local-1" to true, "u-local-2" to true), gate.historyPoints)
        assertEquals("agent-text:a1:0", gate.latestBoundaryKey)
        h.viewModel.stop()
    }

    @Test
    fun `flavors without conversation history capabilities render no gate`() = runTest {
        val api = HistoryApi()
        val h = historyHarness(this, api, historyDetail(capabilities = null))
        h.startWithTurn()

        val state = h.viewModel.uiState.first { it.blocks.isNotEmpty() }
        assertEquals(ChatHistoryGate(), state.historyGate)
        h.viewModel.stop()
    }

    @Test
    fun `thinking locks the gate and refuses new dialogs`() = runTest {
        val api = HistoryApi()
        val h = historyHarness(this, api, historyDetail(thinking = true))
        h.startWithTurn()

        assertTrue(h.viewModel.uiState.first { it.blocks.isNotEmpty() }.historyGate.locked)
        h.viewModel.requestForkCurrent()
        h.viewModel.requestRewind("u-local-1")
        runCurrent()
        assertNull(h.viewModel.conversationHistory.value.dialog)
        h.viewModel.stop()
    }

    @Test
    fun `inactive or terminal-controlled sessions render no gate`() = runTest {
        val api = HistoryApi()
        val h = historyHarness(
            this,
            api,
            historyDetail(agentState = AgentState(controlledByUser = true)),
        )
        h.startWithTurn()

        assertFalse(h.viewModel.uiState.first { it.blocks.isNotEmpty() }.historyGate.available)
        h.viewModel.stop()
    }

    // ---------------------------------------------------------------- fork --

    @Test
    fun `fork current confirms dismisses and navigates to the child session`() = runTest {
        val api = HistoryApi()
        val h = historyHarness(this, api, historyDetail())
        h.startWithTurn()
        val events = mutableListOf<ChatEvent>()
        h.recordEvents(events)

        h.viewModel.requestForkCurrent()
        assertEquals(
            PendingHistoryAction.ForkCurrent,
            h.viewModel.conversationHistory.first { it.dialog != null }.dialog,
        )

        // Idle dismiss clears the dialog without calling the API.
        h.viewModel.dismissHistoryDialog()
        assertNull(h.viewModel.conversationHistory.first { it.dialog == null }.dialog)
        assertTrue(api.forkCalls.value.isEmpty())

        h.viewModel.requestForkCurrent()
        h.viewModel.conversationHistory.first { it.dialog != null }
        h.viewModel.confirmHistoryAction()
        withTimeout(1_000) { api.forkCalls.first { it.isNotEmpty() } }

        // Current-head fork omits the field entirely (web `{}`).
        assertEquals(listOf(SESSION_ID to null), api.forkCalls.value)
        val settled = h.viewModel.conversationHistory.first { !it.opPending && it.dialog == null }
        assertNull(settled.dialog)
        assertFalse(settled.opPending)
        val supersede = events.filterIsInstance<ChatEvent.SessionSuperseded>().singleOrNull()
        assertEquals("sess-fork", supersede?.sessionId)
        h.viewModel.stop()
    }

    @Test
    fun `fork at message carries the boundary local id`() = runTest {
        val api = HistoryApi()
        val h = historyHarness(this, api, historyDetail())
        h.startWithTurn()

        h.viewModel.requestForkAtMessage("u-local-1")
        assertEquals(
            PendingHistoryAction.ForkAtMessage("u-local-1"),
            h.viewModel.conversationHistory.first { it.dialog != null }.dialog,
        )
        h.viewModel.confirmHistoryAction()
        withTimeout(1_000) { api.forkCalls.first { it.isNotEmpty() } }
        assertEquals(listOf(SESSION_ID to "u-local-1"), api.forkCalls.value)
        h.viewModel.conversationHistory.first { it.dialog == null && !it.opPending }
        h.viewModel.stop()
    }

    @Test
    fun `fork failure keeps the dialog open with the hub error and releases pending`() = runTest {
        val api = HistoryApi()
        api.forkFailure = ApiError(
            status = 409,
            code = "Session is busy",
            body = """{"error":"Session is busy"}""",
        )
        val h = historyHarness(this, api, historyDetail())
        h.startWithTurn()
        val events = mutableListOf<ChatEvent>()
        h.recordEvents(events)

        h.viewModel.requestForkCurrent()
        h.viewModel.conversationHistory.first { it.dialog != null }
        h.viewModel.confirmHistoryAction()
        val settled = h.viewModel.conversationHistory.first { it.refusal != null && !it.opPending }

        assertEquals(PendingHistoryAction.ForkCurrent, settled.dialog)
        assertEquals(app.hapi.companion.feature.sessions.DialogRefusal.Said("Session is busy"), settled.refusal)
        withTimeout(1_000) { api.forkCalls.first { it.isNotEmpty() } }
        assertTrue(events.filterIsInstance<ChatEvent.Notice>().isEmpty(), "a fork refusal stays in the dialog, never a toast")

        // Pending released — dismissing closes and clears the refusal, and a fresh request opens cleanly.
        h.viewModel.dismissHistoryDialog()
        val closed = h.viewModel.conversationHistory.first { it.dialog == null }
        assertNull(closed.refusal)
        h.viewModel.requestForkCurrent()
        val reopened = h.viewModel.conversationHistory.first { it.dialog != null }
        assertEquals(PendingHistoryAction.ForkCurrent, reopened.dialog)
        assertNull(reopened.refusal)
        h.viewModel.stop()
    }

    @Test
    fun `dismiss is refused while the fork RPC is in flight`() = runTest {
        val api = HistoryApi()
        api.forkGate = CompletableDeferred()
        val h = historyHarness(this, api, historyDetail())
        h.startWithTurn()

        h.viewModel.requestForkCurrent()
        h.viewModel.conversationHistory.first { it.dialog != null }
        h.viewModel.confirmHistoryAction()
        val inFlight = h.viewModel.conversationHistory.first { it.opPending }
        assertEquals(PendingHistoryAction.ForkCurrent, inFlight.dialog)

        // Refused: pending RPC keeps the dialog (no re-emission can occur —
        // the test body holds the scheduler while it runs).
        h.viewModel.dismissHistoryDialog()
        assertEquals(PendingHistoryAction.ForkCurrent, h.viewModel.conversationHistory.value.dialog)

        api.forkGate?.complete(Unit)
        withTimeout(1_000) { api.forkCalls.first { it.isNotEmpty() } }
        h.viewModel.conversationHistory.first { it.dialog == null && !it.opPending }
        h.viewModel.stop()
    }

    // -------------------------------------------------------------- rewind --

    @Test
    fun `rewind posts the boundary id resyncs the tail and jumps to latest`() = runTest {
        val api = HistoryApi()
        val h = historyHarness(this, api, historyDetail())
        h.startWithTurn()
        val jumpBefore = h.viewModel.jumpToken.value

        h.viewModel.requestRewind("u-local-1")
        assertEquals(
            PendingHistoryAction.Rewind("u-local-1"),
            h.viewModel.conversationHistory.first { it.dialog != null }.dialog,
        )
        api.tailResponses += tailWithOneTurn()
        val queriesBefore = api.queries.value.size
        h.viewModel.confirmHistoryAction()
        withTimeout(1_000) { api.rewindCalls.first { it.isNotEmpty() } }
        assertEquals(listOf(SESSION_ID to "u-local-1"), api.rewindCalls.value)
        h.viewModel.conversationHistory.first { it.dialog == null && !it.opPending }
        // Authoritative reload: the forced resync fetches fresh truth (an
        // After-increment against the current cursor, self-healing to a full
        // replace if the hub reports a reset), then the view jumps to the tail.
        withTimeout(1_000) { api.queries.first { it.size > queriesBefore } }
        withTimeout(1_000) { h.viewModel.jumpToken.first { it > jumpBefore } }
        h.viewModel.stop()
    }

    @Test
    fun `fork-safe rewind refusal opens the fork here fallback`() = runTest {
        val api = HistoryApi()
        api.rewindFailure = ApiError(
            status = 409,
            code = REWIND_FALLBACK_CODE,
            body = """{"error":"Boundary ambiguous","code":"ambiguous_native_boundary_fork_safe"}""",
        )
        val h = historyHarness(this, api, historyDetail())
        h.startWithTurn()
        val events = mutableListOf<ChatEvent>()
        h.recordEvents(events)

        h.viewModel.requestRewind("u-local-1")
        h.viewModel.conversationHistory.first { it.dialog != null }
        h.viewModel.confirmHistoryAction()
        val fallback = h.viewModel.conversationHistory.first { it.rewindFallbackLocalId != null }
        assertNull(fallback.dialog)
        assertEquals("u-local-1", fallback.rewindFallbackLocalId)

        // Confirming the fallback forks at the same boundary (and closes the
        // fallback dialog on settle either way).
        h.viewModel.confirmRewindFallback()
        withTimeout(1_000) { api.forkCalls.first { it.isNotEmpty() } }
        assertEquals(listOf(SESSION_ID to "u-local-1"), api.forkCalls.value)
        h.viewModel.conversationHistory.first { it.rewindFallbackLocalId == null && !it.opPending }
        assertEquals(
            "sess-fork",
            events.filterIsInstance<ChatEvent.SessionSuperseded>().singleOrNull()?.sessionId,
        )

        // Dismissing the fallback closes it without forking.
        api.forkCalls.value = emptyList()
        h.viewModel.requestRewind("u-local-1")
        h.viewModel.conversationHistory.first { it.dialog != null }
        h.viewModel.confirmHistoryAction()
        h.viewModel.conversationHistory.first { it.rewindFallbackLocalId != null }
        h.viewModel.dismissRewindFallback()
        assertNull(h.viewModel.conversationHistory.first { it.rewindFallbackLocalId == null }.rewindFallbackLocalId)
        assertTrue(api.forkCalls.value.isEmpty())
        h.viewModel.stop()
    }

    @Test
    fun `a rewind after which the hub could not reconcile the history is said in the dialog like any other refusal`() = runTest {
        val api = HistoryApi()
        api.rewindFailure = ApiError(
            status = 500,
            body = """{"error":"Rewind outcome is unknown","hydrateFailed":true}""",
        )
        val h = historyHarness(this, api, historyDetail())
        h.startWithTurn()
        val events = mutableListOf<ChatEvent>()
        h.recordEvents(events)

        h.viewModel.requestRewind("u-local-1")
        h.viewModel.conversationHistory.first { it.dialog != null }
        h.viewModel.confirmHistoryAction()
        val settled = h.viewModel.conversationHistory.first { it.refusal != null && !it.opPending }

        // The web never reads `hydrateFailed`: the dialog stays and says the hub's sentence (its own flag then
        // hides the fork / rewind actions).
        assertEquals(PendingHistoryAction.Rewind("u-local-1"), settled.dialog)
        assertEquals(app.hapi.companion.feature.sessions.DialogRefusal.Said("Rewind outcome is unknown"), settled.refusal)
        assertTrue(events.filterIsInstance<ChatEvent.Notice>().isEmpty(), "never a toast")
        h.viewModel.stop()
    }

    @Test
    fun `plain rewind failure keeps the dialog open with the hub error text`() = runTest {
        val api = HistoryApi()
        api.rewindFailure = ApiError(
            status = 409,
            code = "History boundary message not found or not yet invoked",
            body = """{"error":"History boundary message not found or not yet invoked"}""",
        )
        val h = historyHarness(this, api, historyDetail())
        h.startWithTurn()
        val events = mutableListOf<ChatEvent>()
        h.recordEvents(events)

        h.viewModel.requestRewind("u-local-1")
        h.viewModel.conversationHistory.first { it.dialog != null }
        h.viewModel.confirmHistoryAction()
        val settled = h.viewModel.conversationHistory.first { it.refusal != null && !it.opPending }

        assertEquals(PendingHistoryAction.Rewind("u-local-1"), settled.dialog)
        assertEquals(
            app.hapi.companion.feature.sessions.DialogRefusal.Said("History boundary message not found or not yet invoked"),
            settled.refusal,
        )
        assertTrue(events.filterIsInstance<ChatEvent.Notice>().isEmpty(), "a rewind refusal stays in the dialog, never a toast")

        // Retrying clears the refusal and succeeds.
        api.rewindFailure = null
        api.tailResponses += tailWithOneTurn()
        h.viewModel.confirmHistoryAction()
        val done = h.viewModel.conversationHistory.first { it.dialog == null && !it.opPending }
        assertNull(done.refusal)
        h.viewModel.stop()
    }

    @Test
    fun `rewind fallback fork failure keeps the fallback dialog open with its refusal`() = runTest {
        val api = HistoryApi()
        api.rewindFailure = ApiError(status = 409, code = REWIND_FALLBACK_CODE, body = """{"code":"$REWIND_FALLBACK_CODE"}""")
        api.forkFailure = ApiError(status = 500, body = """{"error":"runner unreachable"}""")
        val h = historyHarness(this, api, historyDetail())
        h.startWithTurn()
        val events = mutableListOf<ChatEvent>()
        h.recordEvents(events)

        h.viewModel.requestRewind("u-local-1")
        h.viewModel.conversationHistory.first { it.dialog != null }
        h.viewModel.confirmHistoryAction()
        h.viewModel.conversationHistory.first { it.rewindFallbackLocalId == "u-local-1" && !it.opPending }

        h.viewModel.confirmRewindFallback()
        val settled = h.viewModel.conversationHistory.first { it.refusal != null && !it.opPending }
        assertEquals("u-local-1", settled.rewindFallbackLocalId)
        assertEquals(app.hapi.companion.feature.sessions.DialogRefusal.Said("runner unreachable"), settled.refusal)
        assertTrue(events.filterIsInstance<ChatEvent.Notice>().isEmpty())
        h.viewModel.stop()
    }

    // --------------------------------------------------------- fork preview --

    @Test
    fun `fork preview opens preview dialog and echoes boundary and latestCompleted on confirm`() = runTest {
        val api = HistoryApi()
        val boundary = app.hapi.protocol.wire.ForkBoundary(
            mode = "latestCompleted",
            epoch = 4,
            tailSeq = 2,
            nativeTurnId = "turn-1",
            sourceActive = true,
        )
        api.previewResponses.addLast(
            Result.success(
                app.hapi.protocol.wire.ForkPreviewResponse(
                    mode = "latestCompleted",
                    boundary = boundary,
                    keptTail = listOf(userRow("u1", "u-local-1", 1_000), agentMessage("a1", 2, 2_000, "done")),
                    excluded = listOf(userRow("u2", "u-local-2", 3_000)),
                    counts = app.hapi.protocol.wire.ForkPreviewCounts(kept = 2, excluded = 1),
                ),
            ),
        )
        val h = historyHarness(this, api, historyDetail())
        h.startWithTurn()
        val events = mutableListOf<ChatEvent>()
        h.recordEvents(events)

        h.viewModel.requestForkCurrent()
        val opened = h.viewModel.conversationHistory.first { it.preview != null }
        assertEquals("latestCompleted", opened.preview?.view?.kind)
        assertNull(opened.dialog)

        h.viewModel.confirmHistoryAction()
        withTimeout(1_000) { api.forkCalls.first { it.isNotEmpty() } }
        assertEquals(listOf(SESSION_ID to null), api.forkCalls.value)
        assertEquals(listOf(true), api.forkLatestCompletedFlags.value)
        assertEquals(listOf<app.hapi.protocol.wire.ForkBoundary?>(boundary), api.forkBoundaries.value)
        h.viewModel.conversationHistory.first { it.preview == null && !it.opPending }
        assertEquals("sess-fork", events.filterIsInstance<ChatEvent.SessionSuperseded>().singleOrNull()?.sessionId)
        h.viewModel.stop()
    }

    @Test
    fun `boundary_moved refreshes preview in place and marks stale instead of closing`() = runTest {
        val api = HistoryApi()
        val firstBoundary = app.hapi.protocol.wire.ForkBoundary(mode = "message", messageLocalId = "u-local-1", epoch = 1, tailSeq = 1)
        val freshBoundary = app.hapi.protocol.wire.ForkBoundary(mode = "message", messageLocalId = "u-local-1", epoch = 2, tailSeq = 2)
        api.previewResponses.addLast(
            Result.success(
                app.hapi.protocol.wire.ForkPreviewResponse(
                    mode = "message",
                    boundary = firstBoundary,
                    keptTail = emptyList(),
                    excluded = listOf(userRow("u1", "u-local-1", 1_000)),
                    counts = app.hapi.protocol.wire.ForkPreviewCounts(kept = 0, excluded = 1),
                ),
            ),
        )
        api.previewResponses.addLast(
            Result.success(
                app.hapi.protocol.wire.ForkPreviewResponse(
                    mode = "message",
                    boundary = freshBoundary,
                    keptTail = listOf(userRow("u0", "u-local-0", 500)),
                    excluded = listOf(userRow("u1", "u-local-1", 1_000)),
                    counts = app.hapi.protocol.wire.ForkPreviewCounts(kept = 1, excluded = 1),
                ),
            ),
        )
        api.forkFailure = ApiError(
            status = 409,
            code = app.hapi.protocol.wire.BOUNDARY_MOVED_CODE,
            body = """{"error":"Conversation changed","code":"boundary_moved"}""",
        )
        val h = historyHarness(this, api, historyDetail())
        h.startWithTurn()

        h.viewModel.requestForkAtMessage("u-local-1")
        h.viewModel.conversationHistory.first { it.preview?.response?.boundary == firstBoundary }

        h.viewModel.confirmHistoryAction()
        val refreshed = h.viewModel.conversationHistory.first {
            it.previewStale && it.preview?.response?.boundary == freshBoundary && !it.opPending && !it.previewLoading
        }
        assertTrue(refreshed.previewStale)
        assertEquals(freshBoundary, refreshed.preview?.response?.boundary)

        // Second confirm succeeds with the refreshed boundary.
        api.forkFailure = null
        h.viewModel.confirmHistoryAction()
        h.viewModel.conversationHistory.first { it.preview == null && !it.opPending }
        assertEquals(freshBoundary, api.forkBoundaries.value.last())
        h.viewModel.stop()
    }

    @Test
    fun `thinking edge refreshes an open preview in place`() = runTest {
        val api = HistoryApi()
        val b1 = app.hapi.protocol.wire.ForkBoundary(mode = "current", epoch = 1, tailSeq = 2)
        val b2 = app.hapi.protocol.wire.ForkBoundary(mode = "latestCompleted", epoch = 1, tailSeq = 2)
        api.previewResponses.addLast(
            Result.success(
                app.hapi.protocol.wire.ForkPreviewResponse(
                    mode = "current",
                    boundary = b1,
                    counts = app.hapi.protocol.wire.ForkPreviewCounts(kept = 2, excluded = 0),
                ),
            ),
        )
        api.previewResponses.addLast(
            Result.success(
                app.hapi.protocol.wire.ForkPreviewResponse(
                    mode = "latestCompleted",
                    boundary = b2,
                    counts = app.hapi.protocol.wire.ForkPreviewCounts(kept = 2, excluded = 1),
                ),
            ),
        )
        val h = historyHarness(this, api, historyDetail(thinking = false))
        h.startWithTurn()

        h.viewModel.requestForkCurrent()
        h.viewModel.conversationHistory.first { it.preview?.response?.boundary == b1 }

        h.sessionStore.setDetail(historyDetail(thinking = true))
        val updated = h.viewModel.conversationHistory.first { it.preview?.response?.boundary == b2 }
        assertEquals("latestCompleted", updated.preview?.view?.kind)
        assertEquals(2, api.previewCalls.value.size)
        h.viewModel.stop()
    }

    @Test
    fun `non-404 preview failure shows retry on network failure and dismiss on hub error`() = runTest {
        val api = HistoryApi()
        api.previewResponses.addLast(Result.failure(java.io.IOException("network down")))
        api.previewResponses.addLast(
            Result.success(
                app.hapi.protocol.wire.ForkPreviewResponse(
                    mode = "current",
                    boundary = app.hapi.protocol.wire.ForkBoundary(mode = "current", epoch = 1, tailSeq = 2),
                    counts = app.hapi.protocol.wire.ForkPreviewCounts(kept = 2, excluded = 0),
                ),
            ),
        )
        val h = historyHarness(this, api, historyDetail())
        h.startWithTurn()

        h.viewModel.requestForkCurrent()
        val err = h.viewModel.conversationHistory.first { it.previewError != null }
        assertTrue(err.previewError?.canRetry == true)

        h.viewModel.retryForkPreview()
        h.viewModel.conversationHistory.first { it.preview != null && it.previewError == null }
        h.viewModel.dismissHistoryDialog()
        h.viewModel.conversationHistory.first { !it.flowOpen }

        api.previewResponses.addLast(Result.failure(ApiError(status = 409, body = """{"error":"Cannot preview"}""")))
        h.viewModel.requestForkCurrent()
        val rejected = h.viewModel.conversationHistory.first { it.previewError != null }
        assertFalse(rejected.previewError?.canRetry == true)
        assertEquals(app.hapi.companion.feature.sessions.DialogRefusal.Said("Cannot preview"), rejected.previewError?.refusal)
        h.viewModel.stop()
    }
}
