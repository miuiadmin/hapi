package app.hapi.companion.feature.sessions

import app.hapi.data.api.ApiError
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

/**
 * How a dialog classifies a refusal from the hub (web `apiErrorMessage`,
 * `DeleteSessionDialog`, `deleteSessionError.ts`), and [runOnScope]'s
 * isolation from a dialog leaving composition mid-flight.
 */
class DialogFailuresTest {

    @Test
    fun `apiErrorMessage unwraps hub JSON error, falls back to code then fallback`() {
        val withJson = ApiError(500, code = "internal", body = """{"error":"Directory is busy"}""")
        assertEquals("Directory is busy", apiErrorMessage(withJson, "fallback"))

        val withCodeOnly = ApiError(409, code = "session_busy", body = "not json")
        assertEquals("session_busy", apiErrorMessage(withCodeOnly, "fallback"))

        val withUnparseableBody = ApiError(400, code = null, body = "not json")
        assertEquals("fallback", apiErrorMessage(withUnparseableBody, "fallback"))

        assertEquals("boom", apiErrorMessage(IllegalStateException("boom"), "fallback"))
        assertEquals("fallback", apiErrorMessage(IllegalStateException(), "fallback"))
    }

    @Test
    fun `dialogRefusal separates an unreachable hub from a hub or client sentence`() {
        assertEquals(DialogRefusal.HubUnreachable, dialogRefusal(IOException("reset")))
        assertEquals(
            DialogRefusal.Said("Session is busy"),
            dialogRefusal(ApiError(409, body = """{"error":"Session is busy"}""")),
        )
        assertEquals(DialogRefusal.Said(""), dialogRefusal(ApiError(500, body = "plain text")))
    }

    @Test
    fun `deleteRefusal tells live attached jobs, generic job conflicts and active sessions apart`() {
        val liveJob = ApiError(
            status = 409,
            code = "attached_job_running",
            body = """{"code":"attached_job_running","job":{"label":"Nightly import"},"error":"Cannot delete a session while an attached job is running."}""",
        )
        assertEquals(DialogRefusal.LiveJob("Nightly import"), deleteRefusal(liveJob))

        val unnamedJob = ApiError(
            status = 409,
            code = "attached_job_running",
            body = """{"code":"attached_job_running","error":"Cannot delete a session while an attached job is running."}""",
        )
        assertEquals(DialogRefusal.AttachedJobConflict, deleteRefusal(unnamedJob))

        val uncodedJobConflict = ApiError(
            status = 409,
            body = """{"error":"Cannot delete a session while an attached job is running"}""",
        )
        assertEquals(DialogRefusal.AttachedJobConflict, deleteRefusal(uncodedJobConflict))

        val stillActive = ApiError(
            status = 409,
            code = "session_active",
            body = """{"code":"session_active","error":"Cannot delete active session. Archive it first."}""",
        )
        assertEquals(DialogRefusal.SessionActive, deleteRefusal(stillActive))

        assertEquals(DialogRefusal.HubUnreachable, deleteRefusal(IOException("offline")))
        assertEquals(
            DialogRefusal.Said("Disk full"),
            deleteRefusal(ApiError(500, body = """{"error":"Disk full"}""")),
        )
    }

    @Test
    fun `runOnScope finishes its work and does not leak exceptions when the caller leaves`() = runTest {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val gate = CompletableDeferred<Unit>()
            var settled = false
            val waiter = launch(start = CoroutineStart.UNDISPATCHED) {
                runOnScope(owner) {
                    gate.await()
                    settled = true
                    throw IllegalStateException("late failure")
                }
            }
            // The dialog leaves before the hub answers.
            waiter.cancel()
            assertFalse(settled)

            // The hub answers after the dialog has gone: the store settles and the owner stays alive.
            gate.complete(Unit)
            assertTrue(settled)

            // Synchronous failures still propagate to an awaiting caller without hurting the owner.
            val thrown = runCatching {
                runOnScope(owner) { throw ApiError(500, body = """{"error":"nope"}""") }
            }.exceptionOrNull()
            assertIs<ApiError>(thrown)

            // If the owner closes while awaited, awaiting cancels rather than hanging.
            val stuck = CompletableDeferred<Unit>()
            val pending = launch {
                val caught = runCatching { runOnScope(owner) { stuck.await() } }.exceptionOrNull()
                assertIs<CancellationException>(caught)
            }
            owner.cancel()
            pending.join()
        } finally {
            owner.cancel()
        }
    }
}
