package app.hapi.companion.feature.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.hapi.protocol.chat.AgentTextBlock
import app.hapi.protocol.chat.ChatToolCall
import app.hapi.protocol.chat.ToolCallBlock
import app.hapi.protocol.chat.ToolState
import app.hapi.protocol.wire.ForceStopOutcome
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the notice of a stop says at each stage (web `StopNotice.tsx` and the
 * rules of `useStopSession.ts`), with the words as the web has them in
 * English.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StopFlowTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** Counted by what was asked: 1 force, 10 retry, 100 send. */
    private var asked = 0
    private val actions
        get() = StopNoticeActions(force = { asked += 1 }, retry = { asked += 10 }, send = { asked += 100 })

    private fun view(phase: StopPhase, parked: Int = 0, tasks: Int = 0) =
        stopNoticeFor(StopNoticeFacts(phase, parked, tasks), actions, context)

    private fun StopNoticeView.says(title: String, body: String, action: String?, durationMs: Long?) {
        assertEquals(title, this.title)
        assertEquals(body, this.body)
        assertEquals(action, this.action?.label)
        assertEquals(durationMs, this.durationMs)
    }

    @Test
    fun `each stage of a stop is said as the web says it`() {
        view(StopPhase.STOPPING).says(
            "Stopping",
            "It usually stops within a second. If it has not stopped in 5 seconds, it is stopped for good.",
            action = "Force stop",
            durationMs = null,
        )
        view(StopPhase.FORCING).says("Stopping for good", "", action = null, durationMs = null)
        view(StopPhase.STOPPED).says("Stopped", "", action = null, durationMs = 2_000)
        view(StopPhase.FORCED).says(
            "Stopped for good",
            "The session process has been ended. Your next message picks the conversation back up.",
            action = null,
            durationMs = 8_000,
        )
        view(StopPhase.DETACHED).says(
            "Marked as stopped here",
            "The agent's machine cannot be reached right now. It will be stopped again once it is back.",
            action = null,
            durationMs = 8_000,
        )
        view(StopPhase.FAILED).says("Could not stop", "", action = "Retry", durationMs = null)
    }

    @Test
    fun `tasks a forced stop paused are counted`() {
        assertEquals(
            "The session process has been ended. Your next message picks the conversation back up. " +
                "2 scheduled tasks were paused; they can be resumed under Tasks.",
            view(StopPhase.FORCED, tasks = 2).body,
        )
    }

    @Test
    fun `what is parked is counted after what became of the stop, with Send to press, and the notice stays`() {
        val sentence = "3 in the queue not sent yet."
        view(StopPhase.STOPPED, parked = 3).says("Stopped", sentence, action = "Send", durationMs = null)
        view(StopPhase.FORCED, parked = 3).says(
            "Stopped for good",
            "The session process has been ended. Your next message picks the conversation back up. $sentence",
            action = "Send",
            durationMs = null,
        )
        view(StopPhase.DETACHED, parked = 3).says(
            "Marked as stopped here",
            "The agent's machine cannot be reached right now. It will be stopped again once it is back. $sentence",
            action = "Send",
            durationMs = null,
        )
        // Nothing else counts rows: a stop under way or failed is about the stop.
        val underWay = view(StopPhase.STOPPING, parked = 3)
        assertFalse(underWay.body.contains(sentence))
        assertEquals("Force stop", underWay.action?.label)
        assertEquals("Retry", view(StopPhase.FAILED, parked = 3).action?.label)
    }

    @Test
    fun `each word on the notice reaches the one who can act on it`() {
        view(StopPhase.STOPPING).action!!.onClick()
        assertEquals(1, asked)
        view(StopPhase.FAILED).action!!.onClick()
        assertEquals(11, asked)
        view(StopPhase.STOPPED, parked = 1).action!!.onClick()
        assertEquals(111, asked)
    }

    @Test
    fun `a notice that asks nothing stays two or eight seconds, and one that counts rows stays`() {
        assertNull(stopNoticeLingerMs(StopNoticeFacts(StopPhase.STOPPING, 0, 0)))
        assertNull(stopNoticeLingerMs(StopNoticeFacts(StopPhase.FORCING, 0, 0)))
        assertNull(stopNoticeLingerMs(StopNoticeFacts(StopPhase.FAILED, 0, 0)))
        assertEquals(2_000, stopNoticeLingerMs(StopNoticeFacts(StopPhase.STOPPED, 0, 0)))
        assertEquals(8_000, stopNoticeLingerMs(StopNoticeFacts(StopPhase.FORCED, 0, 1)))
        assertEquals(8_000, stopNoticeLingerMs(StopNoticeFacts(StopPhase.DETACHED, 0, 0)))
        assertNull(stopNoticeLingerMs(StopNoticeFacts(StopPhase.STOPPED, 2, 0)))
        assertNull(stopNoticeLingerMs(StopNoticeFacts(StopPhase.FORCED, 2, 0)))
        assertNull(stopNoticeLingerMs(StopNoticeFacts(StopPhase.DETACHED, 2, 0)))
    }

    @Test
    fun `a closed notice stays closed for the rest of that stop, unless the stop fails`() {
        val closed = StopProgress(phase = StopPhase.STOPPED, dismissed = true)
        assertNull(closed.notice(parkedCount = 0))
        assertNull(closed.notice(parkedCount = 3))
        assertEquals(StopNoticeFacts(StopPhase.FAILED, 0, 0), StopProgress(phase = StopPhase.FAILED, dismissed = true).notice(0))
        assertNull(StopProgress().notice(3))
        assertEquals(StopNoticeFacts(StopPhase.FORCING, 0, 0), StopProgress(phase = StopPhase.FORCING).notice(0))
        assertEquals(StopNoticeFacts(StopPhase.FORCED, 2, 1), StopProgress(phase = StopPhase.FORCED, pausedTasks = 1).notice(2))
    }

    @Test
    fun `which stages are a stop under way, and which left rows waiting`() {
        for (phase in listOf(StopPhase.STOPPING, StopPhase.FORCING)) {
            assertTrue(stopIsUnderWay(phase))
            assertFalse(stopLeftRowsWaiting(phase))
        }
        for (phase in listOf(StopPhase.STOPPED, StopPhase.FORCED, StopPhase.DETACHED)) {
            assertFalse(stopIsUnderWay(phase))
            assertTrue(stopLeftRowsWaiting(phase))
        }
        assertFalse(stopIsUnderWay(StopPhase.FAILED))
        assertFalse(stopLeftRowsWaiting(StopPhase.FAILED))
        assertFalse(stopIsUnderWay(null))
        assertFalse(stopLeftRowsWaiting(null))

        assertTrue(StopProgress(phase = StopPhase.STOPPING).busy)
        assertFalse(StopProgress(phase = StopPhase.STOPPED).busy)
        assertTrue(StopProgress(phase = StopPhase.DETACHED).parkedAtOnce)
        // A stop that could only be marked here is over for the rows once the turn is back.
        assertFalse(StopProgress(phase = StopPhase.DETACHED, over = true).parkedAtOnce)
        assertFalse(StopProgress(phase = StopPhase.FAILED).parkedAtOnce)
        assertFalse(StopProgress().parkedAtOnce)
    }

    @Test
    fun `each word the hub has for a forced stop has its stage`() {
        assertEquals(
            ForceStopOutcome.entries.associateWith { PHASE_OF_OUTCOME.getValue(it) },
            mapOf(
                ForceStopOutcome.ALREADY_IDLE to StopPhase.STOPPED,
                ForceStopOutcome.ABORTED to StopPhase.STOPPED,
                ForceStopOutcome.KILLED to StopPhase.FORCED,
                ForceStopOutcome.DETACHED to StopPhase.DETACHED,
            ),
        )
    }

    private fun tool(name: String, state: String, children: List<app.hapi.protocol.chat.ChatBlock> = emptyList()) = ToolCallBlock(
        id = "t-$name-$state-${children.size}", localId = null, createdAt = 0, invokedAt = null,
        tool = ChatToolCall(
            id = "t", name = name, state = state, input = null, createdAt = 0,
            description = null,
        ),
        children = children,
        meta = null,
    )

    private fun words(text: String) = AgentTextBlock(
        id = "a-$text", localId = null, createdAt = 0, invokedAt = null, text = text, meta = null,
    )

    @Test
    fun `a child agent at work keeps the turn on`() {
        assertFalse(hasAbortableAgentRun(emptyList()))
        assertFalse(hasAbortableAgentRun(listOf(words("done"))))
        assertFalse(hasAbortableAgentRun(listOf(tool("Bash", ToolState.RUNNING))))
        assertFalse(hasAbortableAgentRun(listOf(tool("CodexAgent", ToolState.COMPLETED))))
        assertFalse(hasAbortableAgentRun(listOf(tool("CodexAgent", ToolState.ERROR))))
        assertTrue(hasAbortableAgentRun(listOf(words("…"), tool("CodexAgent", ToolState.RUNNING))))
        assertTrue(hasAbortableAgentRun(listOf(tool("CodexAgent", ToolState.PENDING))))
        // Also inside another tool call's children.
        assertTrue(hasAbortableAgentRun(listOf(tool("Task", ToolState.RUNNING, listOf(tool("CodexAgent", ToolState.PENDING))))))
        assertFalse(hasAbortableAgentRun(listOf(tool("Task", ToolState.RUNNING, listOf(tool("CodexAgent", ToolState.COMPLETED))))))
    }
}
