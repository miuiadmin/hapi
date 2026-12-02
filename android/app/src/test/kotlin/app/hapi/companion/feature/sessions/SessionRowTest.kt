package app.hapi.companion.feature.sessions

import androidx.compose.ui.text.font.FontWeight
import app.hapi.protocol.wire.AttachedJob
import app.hapi.protocol.wire.LastModelError
import app.hapi.protocol.wire.SessionSummary
import app.hapi.protocol.wire.SessionSummaryMetadata
import app.hapi.protocol.wire.TodoProgress
import app.hapi.protocol.wire.WorktreeMetadata
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The web's session row (`components/SessionRowSummary.tsx`): its presence
 * marks, what it shows besides the title, the name of a worktree, and its
 * job line (`formatAttachedJobProgress`, `lib/attachedJob.ts`).
 */
class SessionRowTest {
    private val minute = 60_000L
    private val job = AttachedJob(key = "k", label = "Import", heartbeatAt = 0, startedAt = 0, updatedAt = 0)

    private fun row(
        summary: SessionSummary = SessionSummary(id = "s", active = true),
        unread: Boolean = false,
    ) = SessionRowUi(
        summary = summary,
        title = summary.id,
        projectLabel = "repo/app",
        worktreeLabel = null,
        flavor = "claude",
        unread = unread,
    )

    private fun summary(
        active: Boolean = true,
        thinking: Boolean = false,
        pending: Int = 0,
        kinds: List<String> = if (pending > 0) listOf("permission") else emptyList(),
        backgroundTasks: Int = 0,
        todos: TodoProgress? = null,
        scheduled: Int = 0,
        tasks: Int = 0,
        error: LastModelError? = null,
    ) = SessionSummary(
        id = "s",
        active = active,
        thinking = thinking,
        pendingRequestsCount = pending,
        pendingRequestKinds = kinds,
        backgroundTaskCount = backgroundTasks,
        todoProgress = todos,
        futureScheduledMessageCount = scheduled,
        activeTaskCount = tasks,
        metadata = SessionSummaryMetadata(path = "/repo/app", flavor = "claude", lastModelError = error),
    )

    // ---------------------------------------------------------- presence --

    @Test
    fun `every state has its own mark and a job is not presence`() {
        val idle = SessionSummary(id = "s", active = true)
        assertEquals(SessionPresence.Waiting, SessionPresence.of(idle))
        assertEquals(SessionPresence.Background, SessionPresence.of(idle.copy(backgroundTaskCount = 2)))
        assertEquals(SessionPresence.Working, SessionPresence.of(idle.copy(backgroundTaskCount = 2, thinking = true)), "A turn outranks background tasks")
        assertEquals(SessionPresence.Working, SessionPresence.of(idle.copy(derivedToolWork = true)), "A tool call the hub sees in the tail is work")
        assertEquals(SessionPresence.Stopped, SessionPresence.of(idle.copy(active = false, thinking = true)), "Stale thinking is not work")
        assertEquals(SessionPresence.Stopped, SessionPresence.of(idle.copy(active = false, backgroundTaskCount = 1)))
        assertEquals(SessionPresence.Stopped, SessionPresence.of(idle.copy(active = false, derivedToolWork = true)))

        // A job outlives the agent that started it: it has its own line and moves no mark.
        assertEquals(SessionPresence.Stopped, SessionPresence.of(idle.copy(active = false, attachedJob = job)))
        assertEquals(SessionPresence.Waiting, SessionPresence.of(idle.copy(attachedJob = job)))
        assertEquals(SessionPresence.Background, SessionPresence.of(idle.copy(backgroundTaskCount = 1, attachedJob = job)))
        assertEquals(listOf(true, true, false, false), SessionPresence.entries.map { it.pulses }, "Both working marks breathe")
    }

    // ------------------------------------------------------ what it shows --

    @Test
    fun `at rest unread is a dot under a bold title`() {
        val marks = sessionRowMarks(row(unread = true), detailedStatus = false, inRunningSection = false)
        assertTrue(marks.emphasizeUnread)
        assertTrue(marks.unreadDot)
        assertFalse(marks.running)
        assertNull(marks.requestKind)
    }

    @Test
    fun `while work runs the spinner carries unread and nothing is bold`() {
        val marks = sessionRowMarks(row(summary(thinking = true), unread = true), detailedStatus = false, inRunningSection = false)
        assertTrue(marks.running)
        assertFalse(marks.emphasizeUnread, "The spinner's color carries unread")
        assertFalse(marks.unreadDot)
    }

    @Test
    fun `a request mark takes the dot's place`() {
        val marks = sessionRowMarks(row(summary(pending = 1), unread = true), detailedStatus = false, inRunningSection = false)
        assertEquals(RequestKind.Permission, marks.requestKind)
        assertTrue(marks.emphasizeUnread)
        assertFalse(marks.unreadDot)
    }

    @Test
    fun `standard status names a request with the pending word and a count`() {
        val marks = sessionRowMarks(row(summary(pending = 2)), detailedStatus = false, inRunningSection = false)
        assertEquals(RequestKind.Permission, marks.requestKind)
        assertTrue(marks.pendingWord)
        assertEquals(2, marks.pendingCount)
        // Inside the in-progress section the bucket already says it: the word goes, the count stays.
        val inSection = sessionRowMarks(row(summary(pending = 2)), detailedStatus = false, inRunningSection = true)
        assertFalse(inSection.pendingWord)
        assertEquals(2, inSection.pendingCount)
    }

    @Test
    fun `a question is the other request mark and permission outranks it`() {
        assertEquals(RequestKind.Input, sessionRowMarks(row(summary(pending = 1, kinds = listOf("input"))), false, false).requestKind)
        assertEquals(
            RequestKind.Permission,
            sessionRowMarks(row(summary(pending = 2, kinds = listOf("permission", "input"))), false, false).requestKind,
        )
    }

    @Test
    fun `detailed status explains the mark so no word or count repeats it`() {
        val marks = sessionRowMarks(row(summary(pending = 2)), detailedStatus = true, inRunningSection = false)
        assertEquals(RequestKind.Permission, marks.requestKind)
        assertFalse(marks.pendingWord)
        assertEquals(0, marks.pendingCount)
    }

    @Test
    fun `detailed status alone shows scheduled messages and tasks`() {
        val detailed = sessionRowMarks(row(summary(scheduled = 2, tasks = 1)), detailedStatus = true, inRunningSection = false)
        assertEquals(2, detailed.scheduledCount)
        assertEquals(1, detailed.tasks)
        val standard = sessionRowMarks(row(summary(scheduled = 2, tasks = 1)), detailedStatus = false, inRunningSection = false)
        assertEquals(0, standard.scheduledCount)
        assertEquals(0, standard.tasks)
    }

    @Test
    fun `todos count while any is left`() {
        assertEquals(TodoProgress(2, 5), sessionRowMarks(row(summary(todos = TodoProgress(2, 5))), false, false).todos)
        assertNull(sessionRowMarks(row(summary(todos = TodoProgress(5, 5))), false, false).todos, "All done shows nothing")
        assertNull(sessionRowMarks(row(summary(todos = TodoProgress(0, 0))), false, false).todos)
    }

    @Test
    fun `a model error is urgent until it is recovered from or acknowledged`() {
        val errored = LastModelError(eventId = "e1", kind = "rate_limit", transient = true, rawSnippet = "429", atTs = 1, priorAssistantClaimsDone = false)
        fun urgent(error: LastModelError?) = sessionRowMarks(row(summary(error = error)), false, false).modelError
        assertTrue(urgent(errored), "Unrecovered")
        assertFalse(urgent(errored.copy(acknowledgedAt = 2)), "Acknowledged")
        assertFalse(urgent(errored.copy(bridgedForEventId = "e1")), "Recovered: a bridge answered this very error")
        assertTrue(urgent(errored.copy(bridgedForEventId = "e0", retriedAndFailed = true)), "A bridge that failed")
    }

    @Test
    fun `a request on an unconnected session is not shown`() {
        val marks = sessionRowMarks(row(summary(active = false, pending = 1), unread = true), detailedStatus = true, inRunningSection = false)
        assertNull(marks.requestKind)
        assertEquals(0, marks.pendingCount)
        assertTrue(marks.unreadDot, "Nothing takes the dot's place any more")
    }

    // ---------------------------------------------------------- job line --

    @Test
    fun `job line says progress and elapsed and admits staleness`() {
        fun status(job: AttachedJob, now: Long) = attachedJobStatus(
            job,
            now,
            left = { "left" },
            running = { "running" },
            noHeartbeat = { "no heartbeat" },
            stale = { "stale" },
        )
        val counted = job.copy(done = 12.0, total = 30.0, unit = "files", heartbeatAt = 184 * minute)
        // First what the web draws semibold (nothing, for a live job), then the rest.
        assertEquals("" to "· 40% · 12/30 files · 3h 5m", status(counted, 185 * minute))
        assertEquals("" to "· 18 files left · 5m", status(counted.copy(remaining = 18.0, heartbeatAt = 5 * minute), 5 * minute), "Remaining wins, as on web")
        assertEquals("" to "· running · 0s", status(job, 0), "Nothing to count: it says it runs")
        // A frozen job is not passed off as live: the stale mark, then how long it has run, the missing heartbeat and for how long.
        assertEquals("· stale" to " · 20m · no heartbeat · 20m", status(job, 20 * minute))
        // … the heartbeat's age being since the last heartbeat — 16 minutes here, not the job's whole running time.
        assertEquals("· stale" to " · 40% · 12/30 files · 3h 20m · no heartbeat · 16m", status(counted, 200 * minute))
        assertEquals(
            "· stale" to " · 18 files left · 5m · no heartbeat · 21m",
            status(job.copy(remaining = 18.0, unit = "files", startedAt = 16 * minute, heartbeatAt = 0), 21 * minute),
        )
    }

    // ---------------------------------------------------------- worktrees --

    @Test
    fun `a worktree is named by its name or the tail of its path`() {
        fun worktree(path: String, name: String) = SessionSummary(
            id = "s",
            active = true,
            metadata = SessionSummaryMetadata(path = path, worktree = WorktreeMetadata(basePath = "/repo/app", branch = "main", name = name, worktreePath = path)),
        )
        assertEquals("feat/rows", SessionListViewModel.worktreeLabel(worktree("/w/rows", "feat/rows")))
        assertEquals("nameless", SessionListViewModel.worktreeLabel(worktree("/w/nameless", " ")), "A blank name falls back to the path's tail")
        assertNull(SessionListViewModel.worktreeLabel(SessionSummary(id = "s", active = true)), "Not in a worktree")
    }

    // --------------------------------------------------------- title look --

    @Test
    fun `title strength steps sharply from unread bold to normal read to offline`() {
        val unreadOnline = sessionTitleLook(active = true, emphasizeUnread = true)
        val readOnline = sessionTitleLook(active = true, emphasizeUnread = false)
        val unreadOffline = sessionTitleLook(active = false, emphasizeUnread = true)
        val readOffline = sessionTitleLook(active = false, emphasizeUnread = false)

        assertEquals(FontWeight.Bold, unreadOnline.fontWeight)
        assertEquals(1f, unreadOnline.alpha)

        assertEquals(FontWeight.Normal, readOnline.fontWeight)
        assertEquals(RESTING_ALPHA, readOnline.alpha)

        assertEquals(FontWeight.Bold, unreadOffline.fontWeight)
        assertEquals(RESTING_ALPHA, unreadOffline.alpha)

        assertEquals(FontWeight.Normal, readOffline.fontWeight)
        assertEquals(OFFLINE_ALPHA, readOffline.alpha)

        assertTrue(unreadOnline.alpha > readOnline.alpha, "Unread must stand out sharply over read")
        assertTrue(readOnline.alpha > readOffline.alpha, "Offline must sit visibly lighter than read")
    }
}
