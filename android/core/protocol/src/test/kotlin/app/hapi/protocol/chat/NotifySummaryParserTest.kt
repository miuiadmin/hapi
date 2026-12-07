package app.hapi.protocol.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class NotifySummaryParserTest {

    @Test
    fun `splitNotifySummary extracts trailing summary and cleans visible prose`() {
        val text = "All checks passed.\n\nAGENT_NOTIFY_SUMMARY {\"status\":\"done\",\"summary\":\"Built feature\",\"action\":\"Review PR\"}"
        val split = NotifySummaryParser.splitNotifySummary(text)
        assertNotNull(split)
        assertEquals("All checks passed.", split.visibleText)
        assertEquals("done", split.summary.status)
        assertEquals("Built feature", split.summary.summary)
        assertEquals("Review PR", split.summary.action)
    }

    @Test
    fun `stripNotifySummaryFooter handles glued line, truncated near miss, and preserves prose quotes`() {
        assertEquals(
            "Done.",
            NotifySummaryParser.stripNotifySummaryFooter("Done.AGENT_NOTIFY_SUMMARY {\"summary\":\"ok\"}"),
        )
        assertEquals(
            "Done.",
            NotifySummaryParser.stripNotifySummaryFooter("Done.\nAGENT_NOTIFY_SUMMARY {\"status\":\"done\""),
        )
        val quoted = "Example: AGENT_NOTIFY_SUMMARY {\"summary\":\"docs\"}"
        assertEquals(quoted, NotifySummaryParser.stripNotifySummaryFooter(quoted))
        assertNull(NotifySummaryParser.splitNotifySummary(quoted))
    }
}
