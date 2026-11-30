package app.hapi.companion.feature.chat.blocks

import app.hapi.protocol.chat.ChatToolCall
import app.hapi.protocol.chat.ToolState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The tool card's elapsed time, as the web works it out (`ToolCard.tsx`, `toolDuration.ts`, `formatDuration`). */
class ToolTimingTest {
    private fun tool(
        state: String,
        createdAt: Long = 1_000,
        startedAt: Double? = null,
        completedAt: Double? = null,
        execStartedAt: Double? = null,
        execCompletedAt: Double? = null,
    ) = ChatToolCall(
        id = "t", name = "Bash", state = state, input = null, createdAt = createdAt,
        startedAt = startedAt, completedAt = completedAt, execStartedAt = execStartedAt, execCompletedAt = execCompletedAt,
        description = null,
    )

    @Test
    fun `a finished tool is its start to its end`() {
        assertEquals(18_400L, toolDurationMs(tool(ToolState.COMPLETED, startedAt = 1_000.0, completedAt = 19_400.0), nowMs = 99))
        // No start recorded: the creation time stands in, as on the web.
        assertEquals(9_000L, toolDurationMs(tool(ToolState.COMPLETED, completedAt = 10_000.0), nowMs = 99))
    }

    @Test
    fun `both ends of the exec pair win over the outer times`() {
        assertEquals(
            5_000L,
            toolDurationMs(
                tool(ToolState.COMPLETED, startedAt = 1_000.0, completedAt = 19_400.0, execStartedAt = 6_000.0, execCompletedAt = 11_000.0),
                nowMs = 99,
            ),
        )
        // Only one end of the pair known: the outer times are used.
        assertEquals(
            18_400L,
            toolDurationMs(tool(ToolState.COMPLETED, startedAt = 1_000.0, completedAt = 19_400.0, execStartedAt = 6_000.0), nowMs = 99),
        )
    }

    @Test
    fun `a running tool counts from its start to now`() {
        assertEquals(7_500L, toolDurationMs(tool(ToolState.RUNNING, createdAt = 1_000, startedAt = 2_500.0), nowMs = 10_000))
        assertEquals(9_000L, toolDurationMs(tool(ToolState.RUNNING, createdAt = 1_000), nowMs = 10_000))
        // Never negative.
        assertEquals(0L, toolDurationMs(tool(ToolState.RUNNING, startedAt = 20_000.0), nowMs = 10_000))
    }

    @Test
    fun `a pending tool has no duration, an end before its start none either`() {
        assertNull(toolDurationMs(tool(ToolState.PENDING, startedAt = 1_000.0), nowMs = 10_000))
        assertNull(toolDurationMs(tool(ToolState.ERROR, startedAt = 19_400.0, completedAt = 1_000.0), nowMs = 10_000))
    }

    @Test
    fun `under a minute a tenth of a second, then the parts there are`() {
        assertEquals("18.4s", formatToolDuration(18_400))
        assertEquals("0.0s", formatToolDuration(0))
        assertEquals("59.9s", formatToolDuration(59_940))
        // 59.95s is 59.9500…002 as a double: up, as JavaScript's `toFixed` rounds it too.
        assertEquals("60.0s", formatToolDuration(59_950))
        assertEquals("1m", formatToolDuration(60_000))
        // A whole second is rounded to first.
        assertEquals("1m 1s", formatToolDuration(60_500))
        assertEquals("1h 2m 3s", formatToolDuration(((1 * 3_600) + (2 * 60) + 3) * 1_000L))
        assertEquals("2h 5s", formatToolDuration(((2 * 3_600) + 5) * 1_000L))
    }
}
