@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.hapi.companion.feature.sessions

import app.hapi.data.store.LastSeenStore
import app.hapi.data.store.MachineListStore
import app.hapi.data.store.SessionListStore
import app.hapi.protocol.wire.Machine
import app.hapi.protocol.wire.SessionListOrder
import app.hapi.protocol.wire.SessionSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * The two persisted view filters (web `hapi-session-list-status` /
 * `hapi-session-list-unread-only`): a store that reports them seeds the
 * ViewModel, local writes persist, and a fresh ViewModel restores them —
 * the web's cross-tab `useSyncExternalStore` twin, minus the tabs.
 */
class SessionListFilterPersistenceTest {

    private class RecordingOrderStore : SessionListOrderStore {
        override val order = MutableStateFlow(SessionListOrder.Default)
        override suspend fun setSort(sort: app.hapi.protocol.wire.SessionListSort) = Unit
        override suspend fun setActiveFirst(enabled: Boolean) = Unit

        val statusFlow = MutableStateFlow<SessionListStatus?>(null)
        val unreadFlow = MutableStateFlow<Boolean?>(null)
        val statusWrites = mutableListOf<SessionListStatus?>()
        val unreadWrites = mutableListOf<Boolean>()

        override val status get() = statusFlow
        override val unreadOnly get() = unreadFlow
        override suspend fun setStatus(status: SessionListStatus?) {
            statusWrites += status
            statusFlow.value = status
        }

        override suspend fun setUnreadOnly(enabled: Boolean) {
            unreadWrites += enabled
            unreadFlow.value = enabled
        }
    }

    private class BareSessionStore : SessionListStore {
        override val sessions = MutableStateFlow<List<SessionSummary>>(emptyList())
        override suspend fun refresh() = Unit
        override fun scheduleRefresh() = Unit
        override suspend fun fullResync() = Unit
        override fun applySessionEvent(scope: app.hapi.data.sse.SseSubscriptionKey, event: app.hapi.protocol.wire.SyncEvent) = Unit
        override suspend fun setPinMode(sessionId: String, mode: String) = Unit
        override suspend fun archiveSession(sessionId: String) = Unit
        override suspend fun renameSession(sessionId: String, name: String) = Unit
        override suspend fun updateSessionSummary(sessionId: String, text: String) = Unit
        override suspend fun suggestSessionTitle(sessionId: String): String = ""
        override suspend fun titleSuggestionAvailable(): Boolean = false
        override suspend fun deleteSession(sessionId: String, clearAttachedJobs: Boolean) = Unit
        override suspend fun reopenSession(sessionId: String): app.hapi.protocol.wire.ReopenSessionResponse =
            app.hapi.protocol.wire.ReopenSessionResponse(sessionId = sessionId, resumed = true)
    }

    private class BareMachineStore : MachineListStore {
        override val machines = MutableStateFlow<List<Machine>>(emptyList())
        override suspend fun refresh() = Unit
        override fun scheduleRefresh() = Unit
        override fun applyMachineEvent(event: app.hapi.protocol.wire.SyncEvent.MachineUpdated) = Unit
    }

    private fun TestScope.buildViewModel(orderStore: SessionListOrderStore): SessionListViewModel =
        SessionListViewModel(
            sessionStore = BareSessionStore(),
            machineStore = BareMachineStore(),
            lastSeenStore = LastSeenStore(backgroundScope),
            scope = backgroundScope,
            hubKey = "hub-test",
            orderStore = orderStore,
        )

    @Test
    fun `stored filters seed the view model`() = runTest {
        val store = RecordingOrderStore().apply {
            statusFlow.value = SessionListStatus.Archived
            unreadFlow.value = true
        }
        val viewModel = buildViewModel(store)
        runCurrent()

        assertEquals(SessionListStatus.Archived, viewModel.uiState.value.statusFilter)
        assertEquals(true, viewModel.uiState.value.unreadOnly)
    }

    @Test
    fun `local filter writes persist through the store`() = runTest {
        val store = RecordingOrderStore()
        val viewModel = buildViewModel(store)
        runCurrent()

        viewModel.setStatusFilter(SessionListStatus.Active)
        viewModel.setUnreadOnly(true)
        runCurrent()

        assertEquals(listOf<SessionListStatus?>(SessionListStatus.Active), store.statusWrites)
        assertEquals(listOf(true), store.unreadWrites)
        assertEquals(SessionListStatus.Active, viewModel.uiState.value.statusFilter)
        assertEquals(true, viewModel.uiState.value.unreadOnly)
    }

    @Test
    fun `reset to default persists the reset`() = runTest {
        val store = RecordingOrderStore().apply {
            statusFlow.value = SessionListStatus.Archived
            unreadFlow.value = true
        }
        val viewModel = buildViewModel(store)
        runCurrent()
        assertEquals(SessionListStatus.Archived, viewModel.uiState.value.statusFilter)

        viewModel.resetView()
        runCurrent()

        assertEquals(listOf<SessionListStatus?>(null), store.statusWrites)
        assertEquals(listOf(false), store.unreadWrites)
        assertEquals(SessionListStatus.All, viewModel.uiState.value.statusFilter)
        assertEquals(false, viewModel.uiState.value.unreadOnly)
        // Absent status key again; the unread-only default is written as false
        // (the real prefs store maps that to an absent key).
        assertNull(store.statusFlow.value)
        assertEquals(false, store.unreadFlow.value)
    }

    @Test
    fun `replacement with default filters updates an already open view model`() = runTest {
        val store = RecordingOrderStore().apply {
            statusFlow.value = SessionListStatus.Archived
            unreadFlow.value = true
        }
        val viewModel = buildViewModel(store)
        runCurrent()
        assertEquals(SessionListStatus.Archived, viewModel.uiState.value.statusFilter)
        assertEquals(true, viewModel.uiState.value.unreadOnly)

        // Real DataStore emits these values when a backup removes the stored keys.
        store.statusFlow.value = SessionListStatus.All
        store.unreadFlow.value = false
        runCurrent()
        assertEquals(SessionListStatus.All, viewModel.uiState.value.statusFilter)
        assertEquals(false, viewModel.uiState.value.unreadOnly)
    }

    @Test
    fun `an in-memory order store keeps filters available without DataStore`() = runTest {
        val viewModel = buildViewModel(InMemorySessionListOrderStore())
        runCurrent()

        // In-memory default; no persistent writes.
        assertEquals(SessionListStatus.All, viewModel.uiState.value.statusFilter)
        assertEquals(false, viewModel.uiState.value.unreadOnly)

        viewModel.setStatusFilter(SessionListStatus.Archived)
        runCurrent()
        assertEquals(SessionListStatus.Archived, viewModel.uiState.value.statusFilter)
    }

    @Test
    fun `a fresh view model restores what the previous one persisted`() = runTest {
        val store = RecordingOrderStore()
        val first = buildViewModel(store)
        runCurrent()
        first.setStatusFilter(SessionListStatus.Archived)
        first.setUnreadOnly(true)
        runCurrent()

        // A new ViewModel (process death / fresh holder) reads the store.
        val second = buildViewModel(store)
        runCurrent()
        assertEquals(SessionListStatus.Archived, second.uiState.value.statusFilter)
        assertEquals(true, second.uiState.value.unreadOnly)
        assertTrue(store.statusWrites.isNotEmpty())
    }
}
