package app.hapi.protocol.wire

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The session tasks on the wire (`shared/src/sessionTasks.ts`): a task as the
 * hub writes it, the change the app sends, the answers, and the SSE event that
 * says the tasks changed.
 */
class SessionTasksDecodingTest {

    @Test
    fun `a task as the hub writes it decodes with every key`() {
        val task = HapiJson.decodeFromString<SessionTask>(
            """{"id":"t-queue","sessionId":"s1","kind":"queue","state":"active","items":[{"text":"first"},{"text":"second"}],
                "intervalMs":600000,"maxRuns":null,"runCount":1,"totalRuns":2,"nextRunAt":null,"pending":true,
                "startAt":1796000000000,"lastRunAt":1796000000001,"lastError":null,"createdAt":1795999000000,"updatedAt":1796000000002}""",
        )
        assertEquals("t-queue", task.id)
        assertTrue(task.isQueue)
        assertFalse(task.isRepeat)
        assertFalse(task.isPaused)
        assertEquals(listOf("first", "second"), task.items.map { it.text })
        assertEquals(600_000L, task.intervalMs)
        assertNull(task.maxRuns)
        assertEquals(1, task.runCount)
        assertEquals(2, task.totalRuns)
        assertNull(task.nextRunAt)
        assertTrue(task.pending)
        assertEquals(1_796_000_000_002L, task.updatedAt)
        assertNull(task.lastError)
    }

    @Test
    fun `a paused repeat task held up by a machine that is offline`() {
        val task = HapiJson.decodeFromString<SessionTask>(
            """{"id":"t-repeat","sessionId":"s1","kind":"repeat","state":"paused","items":[{"text":"look"}],"intervalMs":86400000,
                "maxRuns":5,"runCount":2,"totalRuns":null,"nextRunAt":null,"pending":false,"startAt":1,"lastRunAt":2,
                "lastError":"machine_offline","createdAt":3,"updatedAt":4}""",
        )
        assertTrue(task.isRepeat)
        assertTrue(task.isPaused)
        assertEquals(5, task.maxRuns)
        assertEquals(SessionTaskError.MACHINE_OFFLINE, task.lastError)
    }

    @Test
    fun `the list the hub answers`() {
        val answer = HapiJson.decodeFromString<SessionTaskListResponse>("""{"tasks":[{"id":"t1","sessionId":"s1","kind":"repeat","state":"active","items":[{"text":"a"}],"intervalMs":60000,"maxRuns":null,"runCount":0,"totalRuns":null,"nextRunAt":9,"pending":false,"startAt":1,"lastRunAt":null,"lastError":null,"createdAt":1,"updatedAt":1}]}""")
        assertEquals(1, answer.tasks.size)
        assertEquals("a", answer.tasks.single().items.single().text)
        assertEquals(0, HapiJson.decodeFromString<SessionTaskListResponse>("""{"tasks":[]}""").tasks.size)
    }

    @Test
    fun `a change carries only what changes`() {
        assertEquals("""{"paused":true}""", HapiJson.encodeToString(UpdateSessionTaskRequest.serializer(), UpdateSessionTaskRequest(paused = true)))
        assertEquals("""{"paused":false}""", HapiJson.encodeToString(UpdateSessionTaskRequest.serializer(), UpdateSessionTaskRequest(paused = false)))
        // Nothing to change is not sent as a null: the key is left out (the hub wants at least one field).
        assertEquals("""{}""", HapiJson.encodeToString(UpdateSessionTaskRequest.serializer(), UpdateSessionTaskRequest()))
    }

    @Test
    fun `the answers to a change and a delete`() {
        val changed = HapiJson.decodeFromString<SessionTaskResponse>("""{"task":{"id":"t1","sessionId":"s1","kind":"repeat","state":"paused","items":[{"text":"a"}],"intervalMs":60000,"maxRuns":null,"runCount":0,"totalRuns":null,"nextRunAt":null,"pending":false,"startAt":1,"lastRunAt":null,"lastError":null,"createdAt":1,"updatedAt":1}}""")
        assertTrue(changed.task.isPaused)

        val deleted = HapiJson.decodeFromString<SessionTaskDeleteResponse>("""{"ok":true,"prompt":"cancelled"}""")
        assertTrue(deleted.ok)
        assertEquals(SessionTaskDeleteResponse.PROMPT_CANCELLED, deleted.prompt)
        assertEquals(SessionTaskDeleteResponse.PROMPT_NONE, HapiJson.decodeFromString<SessionTaskDeleteResponse>("""{"ok":true}""").prompt)
    }

    @Test
    fun `session-tasks-changed names the session only`() {
        val event = assertIs<SyncEvent.SessionTasksChanged>(SyncEvents.parse("""{"type":"session-tasks-changed","sessionId":"s1"}"""))
        assertEquals("s1", event.sessionId)
        assertNull(event.namespace)

        val named = assertIs<SyncEvent.SessionTasksChanged>(SyncEvents.parse("""{"type":"session-tasks-changed","namespace":"default","sessionId":"s2"}"""))
        assertEquals("default", named.namespace)
        assertEquals("s2", named.sessionId)
    }

    @Test
    fun `a frame of that type without its session is not an event`() {
        assertIs<SyncEvent.Unknown>(SyncEvents.parse("""{"type":"session-tasks-changed"}"""))
        assertIs<SyncEvent.Unknown>(SyncEvents.parse("""{"type":"session-tasks-changed","sessionId":42}"""))
    }
}
