package app.hapi.data.store

import app.hapi.data.api.ApiError
import app.hapi.data.api.SessionTasksApi
import app.hapi.protocol.wire.SessionTask
import app.hapi.protocol.wire.SessionTaskDeleteResponse
import app.hapi.protocol.wire.SessionTaskError
import app.hapi.protocol.wire.SessionTaskItem
import app.hapi.protocol.wire.SessionTaskListResponse
import app.hapi.protocol.wire.SessionTaskResponse
import app.hapi.protocol.wire.UpdateSessionTaskRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/**
 * The store's scope on the test's scheduler, but eager: a read asked for is
 * out at once and its answer lands the moment it comes (`backgroundScope` is
 * only advanced by a suspension of the test itself).
 */
private fun TestScope.eagerScope(): CoroutineScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + Job())

/** A repeat task as the hub writes one, with only its id set it apart. */
private fun plain(id: String, now: Long = 1_797_000_000_000L) = SessionTask(
    id = id, sessionId = "s1", kind = SessionTask.KIND_REPEAT, state = SessionTask.STATE_ACTIVE,
    items = listOf(SessionTaskItem("prompt $id")), intervalMs = 600_000, nextRunAt = now + 60_000, startAt = now, createdAt = now, updatedAt = now,
)

/**
 * The hub as far as these tests see it: the tasks it holds, which its answers
 * change as the hub's would, and a hook per route to hold or refuse an answer.
 */
private class FakeHub(initial: List<SessionTask> = emptyList()) : SessionTasksApi {
    val held = initial.toMutableList()
    val calls = mutableListOf<String>()
    var onList: suspend () -> SessionTaskListResponse = { SessionTaskListResponse(held.toList()) }
    var onUpdate: suspend (String, UpdateSessionTaskRequest) -> SessionTaskResponse = { id, request -> updateLikeTheHub(id, request) }
    var onRun: suspend (String) -> SessionTaskResponse = { id -> runLikeTheHub(id) }
    var onDelete: suspend (String) -> SessionTaskDeleteResponse = { id -> deleteLikeTheHub(id) }

    override suspend fun listSessionTasks(sessionId: String): SessionTaskListResponse {
        calls += "list"
        return onList()
    }

    override suspend fun updateSessionTask(sessionId: String, taskId: String, request: UpdateSessionTaskRequest): SessionTaskResponse {
        calls += "update:$taskId:${request.paused}"
        return onUpdate(taskId, request)
    }

    override suspend fun runSessionTaskNow(sessionId: String, taskId: String): SessionTaskResponse {
        calls += "run:$taskId"
        return onRun(taskId)
    }

    override suspend fun deleteSessionTask(sessionId: String, taskId: String): SessionTaskDeleteResponse {
        calls += "delete:$taskId"
        return onDelete(taskId)
    }

    suspend fun updateLikeTheHub(id: String, request: UpdateSessionTaskRequest): SessionTaskResponse {
        val paused = request.paused == true
        replace(id) { it.copy(state = if (paused) SessionTask.STATE_PAUSED else SessionTask.STATE_ACTIVE, nextRunAt = if (paused) null else it.nextRunAt, lastError = if (paused) it.lastError else null) }
        return SessionTaskResponse(held.first { it.id == id })
    }

    suspend fun runLikeTheHub(id: String): SessionTaskResponse {
        replace(id) { it.copy(state = SessionTask.STATE_ACTIVE, lastError = null, nextRunAt = 0L) }
        return SessionTaskResponse(held.first { it.id == id })
    }

    suspend fun deleteLikeTheHub(id: String): SessionTaskDeleteResponse {
        held.removeAll { it.id == id }
        return SessionTaskDeleteResponse()
    }

    private fun replace(id: String, change: (SessionTask) -> SessionTask) {
        for (i in held.indices) if (held[i].id == id) held[i] = change(held[i])
    }

    val reads: Int get() = calls.count { it == "list" }
}

/**
 * The session tasks as the app keeps them (web `useSessionTasks` +
 * `useSessionTaskMutations`): read, read again when the hub says so, and the
 * changes shown first and put back when the hub refuses them.
 */
class SessionTaskStoreTest {
    private val now = 1_797_000_000_000L

    private fun task(
        id: String,
        state: String = SessionTask.STATE_ACTIVE,
        nextRunAt: Long? = now + 60_000,
        pending: Boolean = false,
        lastError: String? = null,
    ) = plain(id).copy(state = state, nextRunAt = nextRunAt, pending = pending, lastError = lastError)

    private fun two() = listOf(task("a"), task("b"))

    // ---------------------------------------------------------------- reading --

    @Test
    fun `the list is read for whoever asks`() = runTest {
        val hub = FakeHub(two())
        val store = SessionTaskStore(hub, eagerScope())
        assertFalse(store.current("s1").loaded)
        store.refreshNow("s1")
        assertEquals(listOf("a", "b"), store.current("s1").tasks.map { it.id })
        assertTrue(store.current("s1").loaded)
        assertNull(store.current("s1").error)
        assertTrue(store.current("s1").shown)
    }

    @Test
    fun `a hub without the routes is known and nothing of tasks is shown`() = runTest {
        val hub = FakeHub().apply { onList = { throw ApiError(status = 404, body = """{"error":"Not found"}""") } }
        val store = SessionTaskStore(hub, eagerScope())
        store.refreshNow("s1")
        val state = store.current("s1")
        assertTrue(state.loaded)
        assertTrue(state.unsupported)
        assertFalse(state.shown)
        assertFalse(state.needsAttention)
        assertNull(state.error)
    }

    @Test
    fun `a failed read is shown with its retry and stays failed while the list is asked again`() = runTest {
        var fail = true
        val gate = CompletableDeferred<Unit>()
        val hub = FakeHub(two()).apply {
            onList = {
                if (fail) throw ApiError(status = 500, body = """{"error":"EIO"}""") else {
                    gate.await()
                    SessionTaskListResponse(held.toList())
                }
            }
        }
        val store = SessionTaskStore(hub, eagerScope())
        store.refreshNow("s1")
        assertNotNull(store.current("s1").error)
        assertTrue(store.current("s1").shown)
        assertTrue(store.current("s1").needsAttention)

        fail = false
        store.refresh("s1")
        // The read is out and the failure is still what is shown.
        assertNotNull(store.current("s1").error, "the failure blinked out while the list was asked again")
        gate.complete(Unit)
        assertNull(store.current("s1").error)
        assertEquals(listOf("a", "b"), store.current("s1").tasks.map { it.id })
    }

    @Test
    fun `asks for the list that come while one is out are one read after it`() = runTest {
        var reads = 0
        val held = mutableListOf<CompletableDeferred<Unit>>()
        val hub = FakeHub().apply {
            onList = {
                reads += 1
                CompletableDeferred<Unit>().also { held += it }.await()
                SessionTaskListResponse()
            }
        }
        val store = SessionTaskStore(hub, eagerScope())
        // Both SSE pipes name the same change: one read, and one more for the second ask.
        store.refresh("s1")
        store.refresh("s1")
        assertEquals(1, reads)
        held[0].complete(Unit)
        assertEquals(2, reads)
        held[1].complete(Unit)
        assertEquals(2, reads)

        store.refresh("s1")
        store.refresh("s1")
        store.refresh("s1")
        held[2].complete(Unit)
        assertEquals(4, reads)
        held[3].complete(Unit)
        assertEquals(4, reads)
    }

    @Test
    fun `a session that is gone is forgotten`() = runTest {
        val store = SessionTaskStore(FakeHub(two()), eagerScope())
        store.refreshNow("s1")
        assertTrue(store.current("s1").loaded)
        store.remove("s1")
        assertFalse(store.current("s1").loaded)
        assertEquals(0, store.state("s1").value.tasks.size)
    }

    // ---------------------------------------------------------------- changes --

    @Test
    fun `pausing shows at once and the hub's answer replaces the row`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val hub = FakeHub(two()).apply { onUpdate = { id, request -> gate.await(); updateLikeTheHub(id, request) } }
        val store = SessionTaskStore(hub, eagerScope())
        store.refreshNow("s1")
        val change = async { store.setPaused("s1", "a", paused = true) }
        runCurrent()
        // Shown before the hub answers: paused, nothing to run next; its buttons wait, its neighbour's do not.
        val shown = store.current("s1").tasks.first { it.id == "a" }
        assertTrue(shown.isPaused)
        assertNull(shown.nextRunAt)
        assertTrue(store.current("s1").isBusy("a"))
        assertFalse(store.current("s1").isBusy("b"))
        assertFalse(store.current("s1").tasks.first { it.id == "b" }.isPaused)

        gate.complete(Unit)
        assertTrue(change.await().getOrThrow().isPaused)
        assertFalse(store.current("s1").isBusy("a"))
        assertTrue(store.current("s1").tasks.first { it.id == "a" }.isPaused)
        // The list is read again after every change.
        assertEquals(2, hub.reads)
        assertEquals(listOf("update:a:true"), hub.calls.filter { it.startsWith("update") })
    }

    @Test
    fun `a change the hub refuses puts the row back`() = runTest {
        val hub = FakeHub(two()).apply {
            onUpdate = { _, _ -> throw ApiError(status = 500, body = """{"error":"boom"}""") }
            onRun = { throw ApiError(status = 409, code = "prompt_pending", body = """{"error":"waiting","code":"prompt_pending"}""") }
        }
        val store = SessionTaskStore(hub, eagerScope(), now = { now })
        store.refreshNow("s1")
        assertTrue(store.setPaused("s1", "a", paused = true).isFailure)
        assertEquals(two(), store.current("s1").tasks)
        assertFalse(store.current("s1").isBusy("a"))
        // "Run now" of a task with a prompt still waiting: the hub keeps one prompt per task, and the row stays as it was.
        val refused = store.runNow("s1", "a").exceptionOrNull() as ApiError
        assertEquals("prompt_pending", refused.code)
        assertEquals(two(), store.current("s1").tasks)
    }

    @Test
    fun `a task the hub no longer has stays gone whatever was asked of it`() = runTest {
        val hub = FakeHub(two()).apply {
            // A hub that answers 404 for a task no longer lists it either.
            onUpdate = { id, _ -> held.removeAll { it.id == id }; throw ApiError(status = 404, body = """{"error":"Task not found"}""") }
            onRun = { id -> held.removeAll { it.id == id }; throw ApiError(status = 404) }
        }
        val store = SessionTaskStore(hub, eagerScope())
        store.refreshNow("s1")
        assertTrue(store.setPaused("s1", "a", paused = true).isFailure)
        assertEquals(listOf("b"), store.current("s1").tasks.map { it.id })
        assertTrue(store.runNow("s1", "b").isFailure)
        assertEquals(0, store.current("s1").tasks.size)
        // Nothing is left to show, and that is not a hub without the routes.
        assertFalse(store.current("s1").shown)
        assertFalse(store.current("s1").unsupported)
    }

    @Test
    fun `run now makes the task active and due at once with its error cleared`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val hub = FakeHub(
            listOf(
                task("a", nextRunAt = now - 5 * 60_000, lastError = SessionTaskError.MACHINE_OFFLINE),
                task("b", state = SessionTask.STATE_PAUSED, nextRunAt = null),
            ),
        ).apply { onRun = { id -> gate.await(); runLikeTheHub(id) } }
        val store = SessionTaskStore(hub, eagerScope(), now = { now })
        store.refreshNow("s1")
        assertTrue(store.current("s1").needsAttention)

        val first = async { store.runNow("s1", "a") }
        val second = async { store.runNow("s1", "b") }
        runCurrent()
        val (a, b) = store.current("s1").tasks
        assertFalse(a.isPaused)
        assertNull(a.lastError)
        assertEquals(now, a.nextRunAt)
        assertFalse(b.isPaused)
        assertEquals(now, b.nextRunAt)
        assertTrue(store.current("s1").isBusy("a") && store.current("s1").isBusy("b"))

        gate.complete(Unit)
        first.await().getOrThrow()
        second.await().getOrThrow()
        assertFalse(store.current("s1").needsAttention)
        assertFalse(store.current("s1").busy.isNotEmpty())
    }

    @Test
    fun `deleting removes the row and says what became of a prompt the task had out`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val hub = FakeHub(two()).apply { onDelete = { id -> gate.await(); deleteLikeTheHub(id).copy(prompt = SessionTaskDeleteResponse.PROMPT_CANCELLED) } }
        val store = SessionTaskStore(hub, eagerScope())
        store.refreshNow("s1")
        val change = async { store.delete("s1", "a") }
        runCurrent()
        assertEquals(listOf("b"), store.current("s1").tasks.map { it.id })
        assertTrue(store.current("s1").isBusy("a"))

        gate.complete(Unit)
        assertEquals(SessionTaskDeleteResponse.PROMPT_CANCELLED, change.await().getOrThrow().prompt)
        assertEquals(listOf("b"), store.current("s1").tasks.map { it.id })
        assertFalse(store.current("s1").isBusy("a"))
        assertEquals(2, hub.reads)
    }

    @Test
    fun `a delete the hub refuses brings the row back and one for a task that is gone leaves it out`() = runTest {
        var status = 500
        val hub = FakeHub(two()).apply {
            onDelete = { id ->
                if (status == 404) held.removeAll { it.id == id }
                throw ApiError(status = status, body = """{"error":"no"}""")
            }
        }
        val store = SessionTaskStore(hub, eagerScope())
        store.refreshNow("s1")
        assertTrue(store.delete("s1", "a").isFailure)
        assertEquals(listOf("a", "b"), store.current("s1").tasks.map { it.id })

        status = 404
        assertTrue(store.delete("s1", "a").isFailure)
        assertEquals(listOf("b"), store.current("s1").tasks.map { it.id })
    }

    // ------------------------------------------------------------ the list edits --

    @Test
    fun `the list edits as the web makes them`() {
        val a = task("a")
        val b = task("b", state = SessionTask.STATE_PAUSED, nextRunAt = null, lastError = SessionTaskError.SEND_FAILED)
        val tasks = listOf(a, b)

        // Pausing: nothing to run next, the row's error stays; a task already in that state is left as it is.
        val paused = applySessionTaskPaused(tasks, "a", paused = true)
        assertTrue(paused[0].isPaused)
        assertNull(paused[0].nextRunAt)
        assertEquals(paused[1], b)
        assertEquals(paused, applySessionTaskPaused(paused, "a", paused = true))
        // Resuming: the error does not survive. The hub has no next run to show while the task is paused and a
        // resumed one reports it: until it answers, the row keeps what it had.
        assertEquals(a.copy(nextRunAt = null), applySessionTaskPaused(paused, "a", paused = false)[0])
        val back = applySessionTaskPaused(tasks, "b", paused = false)
        assertFalse(back[1].isPaused)
        assertNull(back[1].lastError)
        assertEquals(tasks, applySessionTaskPaused(tasks, "zz", paused = true))

        // Run now: active, due at once, the error cleared.
        val run = applySessionTaskRunNow(listOf(task("a", state = SessionTask.STATE_PAUSED, nextRunAt = null, lastError = SessionTaskError.SEND_FAILED)), "a", now)
        assertEquals(listOf(task("a", nextRunAt = now)), run)
        assertEquals(run, applySessionTaskRunNow(run, "a", now))

        assertEquals(listOf(a), removeSessionTask(tasks, "b"))
        assertEquals(tasks, removeSessionTask(tasks, "zz"))
        val replacement = a.copy(intervalMs = 1)
        assertEquals(listOf(replacement, b), upsertSessionTask(tasks, replacement))
        val added = replacement.copy(id = "c")
        assertEquals(listOf(a, b, added), upsertSessionTask(tasks, added))
    }
}
