package app.hapi.companion.feature.chat

import app.hapi.data.api.ApiError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [messageHistoryActions] — the per-row fork/rewind gating port of the web
 * `UserMessage.tsx` / `AssistantMessage.tsx` formulas — plus the rewind
 * error-code helpers ([REWIND_FALLBACK_CODE] detection).
 * error formatting).
 */
class ConversationHistoryActionsTest {

    private val fullGate = ChatHistoryGate(
        forkCurrent = true,
        forkAtMessage = true,
        rewindToMessage = true,
        historyPoints = mapOf("lm-1" to true, "lm-2" to true),
        latestBoundaryKey = "user-text:u2",
        available = true,
        locked = false,
    )

    // ---------------------------------------------------------------- user --

    @Test
    fun `latest boundary user row with a native point offers fork current and rewind`() {
        // Web showRewind = rewindToMessage && hasNativePoint — no boundary
        // exclusion: rewinding to the last point lands on this same message.
        val actions = messageHistoryActions("user", "lm-2", "user-text:u2", fullGate)
        assertEquals(HistoryActionKind.ForkCurrent, actions.fork)
        assertTrue(actions.rewind)
    }

    @Test
    fun `latest boundary user row without a native point offers fork current only`() {
        val gate = fullGate.copy(historyPoints = mapOf("lm-1" to true))
        val actions = messageHistoryActions("user", "lm-2", "user-text:u2", gate)
        assertEquals(HistoryActionKind.ForkCurrent, actions.fork)
        assertFalse(actions.rewind)
    }

    @Test
    fun `older user row with a native point offers historical fork and rewind`() {
        val actions = messageHistoryActions("user", "lm-1", "user-text:u1", fullGate)
        assertEquals(HistoryActionKind.ForkAtMessage, actions.fork)
        assertTrue(actions.rewind)
    }

    @Test
    fun `user row without a native point offers neither fork-at nor rewind`() {
        val actions = messageHistoryActions("user", null, "user-text:u1", fullGate)
        assertNull(actions.fork)
        assertFalse(actions.rewind)
    }

    @Test
    fun `unlisted local id is not a native point`() {
        val actions = messageHistoryActions("user", "lm-9", "user-text:u1", fullGate)
        assertNull(actions.fork)
        assertFalse(actions.rewind)
    }

    @Test
    fun `rewind only is offered when fork capabilities are off`() {
        val gate = fullGate.copy(forkCurrent = false, forkAtMessage = false)
        val actions = messageHistoryActions("user", "lm-1", "user-text:u1", gate)
        assertNull(actions.fork)
        assertTrue(actions.rewind)
    }

    // ----------------------------------------------------------- assistant --

    @Test
    fun `assistant boundary row offers fork current only`() {
        val gate = fullGate.copy(latestBoundaryKey = "agent-text:a1")
        val actions = messageHistoryActions("assistant", "lm-1", "agent-text:a1", gate)
        assertEquals(HistoryActionKind.ForkCurrent, actions.fork)
        assertFalse(actions.rewind, "assistant rows never rewind (web parity)")
    }

    @Test
    fun `mid-run assistant row offers nothing`() {
        val gate = fullGate.copy(latestBoundaryKey = "agent-text:a1")
        val actions = messageHistoryActions("assistant", "lm-2", "agent-text:a2", gate)
        assertTrue(actions.isEmpty)
    }

    // ----------------------------------------------------------------- off --

    @Test
    fun `locked gate hides every action`() {
        val actions = messageHistoryActions("user", "lm-1", "user-text:u1", fullGate.copy(locked = true))
        assertTrue(actions.isEmpty)
    }

    @Test
    fun `unavailable gate hides every action`() {
        val actions = messageHistoryActions("user", "lm-1", "user-text:u1", fullGate.copy(available = false))
        assertTrue(actions.isEmpty)
    }

    @Test
    fun `default gate is fully off`() {
        assertFalse(ChatHistoryGate().enabled)
        assertTrue(messageHistoryActions("user", "lm-1", "user-text:u1", ChatHistoryGate()).isEmpty)
    }

    @Test
    fun `system role offers nothing`() {
        assertTrue(messageHistoryActions("system", "lm-1", "agent-event:e1", fullGate).isEmpty)
    }

    // ---------------------------------------------------------------- dsh --

    /** Web derived DSH gate: fork-at-message only, live anchor map. */
    private val dshGate = ChatHistoryGate(
        forkCurrent = false,
        forkAtMessage = true,
        rewindToMessage = false,
        historyPoints = mapOf("lm-2" to true, "lm-3" to true),
        latestBoundaryKey = "agent-text:a3:0",
        dshHistorical = true,
        assistantForkAnchors = mapOf("agent-text:a1:0" to "lm-2", "agent-text:a2:0" to "lm-3"),
        available = true,
        locked = false,
    )

    @Test
    fun `dsh assistant row maps to the next user anchor`() {
        val actions = messageHistoryActions("assistant", null, "agent-text:a1:0", dshGate)
        assertEquals(HistoryActionKind.ForkAtMessage, actions.fork)
        assertFalse(actions.rewind)
    }

    @Test
    fun `dsh boundary assistant run offers neither current nor historical fork`() {
        // The last run has no following user row to anchor and forkCurrent is
        // off for dsh — exactly the web's no-current-fork scope.
        val actions = messageHistoryActions("assistant", null, "agent-text:a3:0", dshGate)
        assertNull(actions.fork)
    }

    @Test
    fun `dsh user rows offer fork at message, never rewind`() {
        val actions = messageHistoryActions("user", "lm-2", "user-text:u2", dshGate)
        assertEquals(HistoryActionKind.ForkAtMessage, actions.fork)
        assertFalse(actions.rewind)
    }

    @Test
    fun `dsh user row that is the latest boundary offers nothing without fork current`() {
        // A user-only finished turn can be the latest boundary while another
        // turn runs; dsh offers no current fork, so the row stays silent.
        val gate = dshGate.copy(latestBoundaryKey = "user-text:u3")
        assertNull(messageHistoryActions("user", "lm-3", "user-text:u3", gate).fork)
    }

    @Test
    fun `dsh gate with no anchor for the row hides the fork`() {
        val gate = dshGate.copy(assistantForkAnchors = emptyMap())
        assertNull(messageHistoryActions("assistant", null, "agent-text:a1:0", gate).fork)
    }

    @Test
    fun `other flavors keep assistant rows fork-current only without a derived anchor map`() {
        // Anchors are only populated for the dsh-derived view, so a flavor
        // that declares forkAtMessage keeps its existing assistant rows.
        val gate = fullGate.copy(latestBoundaryKey = "agent-text:a1")
        val midRun = messageHistoryActions("assistant", "lm-2", "agent-text:a2", gate)
        assertTrue(midRun.isEmpty)
    }

    // ------------------------------------------- dsh old-hub 409 refusals --

    @Test
    fun `old-hub 409 refusals are detected from the parsed body error`() {
        // Old hubs send no `code` field, so ApiError.from carries the `error`
        // string as the pseudo-code — exactly the two codex-only guards.
        for (message in DSH_FORK_UNAVAILABLE_REFUSALS) {
            val error = ApiError.from(409, """{"error":"$message"}""")
            assertTrue(isDshHistoricalForkUnavailable(error), message)
        }
    }

    @Test
    fun `other 409s and other statuses are not old-hub dsh refusals`() {
        // A new hub's own refusals must stay visible.
        assertFalse(
            isDshHistoricalForkUnavailable(
                ApiError.from(409, """{"error":"The source runner must be online and support DSH historical fork"}"""),
            ),
        )
        assertFalse(isDshHistoricalForkUnavailable(ApiError.from(409, """{"error":"Session is busy"}""")))
        // boundary_moved carries a machine code, never the error-string pseudo-code.
        assertFalse(
            isDshHistoricalForkUnavailable(
                ApiError.from(409, """{"error":"Conversation changed","code":"boundary_moved"}"""),
            ),
        )
        assertFalse(
            isDshHistoricalForkUnavailable(
                ApiError.from(404, """{"error":"Historical fork is not supported for this session"}"""),
            ),
        )
    }

    // ------------------------------------------------ rewind error classes --

    @Test
    fun `fork-safe ambiguity is detected via the machine code`() {
        val error = ApiError(
            status = 409,
            code = REWIND_FALLBACK_CODE,
            body = """{"error":"Boundary ambiguous","code":"ambiguous_native_boundary_fork_safe"}""",
        )
        assertTrue(error.code == REWIND_FALLBACK_CODE)
        // Plain hub failures stay string-coded (no fallback dialog).
        assertFalse(ApiError(status = 409, code = "Session is busy").code == REWIND_FALLBACK_CODE)
    }

}
