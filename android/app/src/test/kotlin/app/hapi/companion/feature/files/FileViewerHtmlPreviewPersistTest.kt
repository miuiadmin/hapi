@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.hapi.companion.feature.files

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.hapi.protocol.wire.FileReadResponse
import app.hapi.protocol.wire.FileSearchResponse
import app.hapi.protocol.wire.GitCommandResponse
import app.hapi.protocol.wire.ListDirectoryResponse
import java.io.File
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/**
 * The HTML source/preview choice is persisted through the same
 * `hapi.filePreview.markdownMode.v1` twin the markdown chip writes: web's
 * `file.tsx` gates both `markdownFile` and `htmlFile` on one `markdownMode`, so
 * Android stores one global Source flag and both viewers restore it.
 */
class FileViewerHtmlPreviewPersistTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class Gateway(private val text: String) : FilesGateway {
        override suspend fun gitStatus(sessionId: String) = GitCommandResponse(success = false)
        override suspend fun gitDiffNumstat(sessionId: String, staged: Boolean) = GitCommandResponse(success = false)
        override suspend fun gitDiffFile(sessionId: String, path: String, staged: Boolean?) =
            GitCommandResponse(success = false)
        override suspend fun searchFiles(sessionId: String, query: String, limit: Int) = FileSearchResponse(success = false)
        override suspend fun listDirectory(sessionId: String, path: String?) = ListDirectoryResponse(success = false)

        override suspend fun readFile(sessionId: String, path: String) = FileReadResponse(
            success = true,
            content = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8)),
            size = text.length.toLong(),
            modified = 1L,
        )
    }

    private fun TestScope.viewer(path: String, choice: FilePreviewChoice?): FileViewerViewModel {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return FileViewerViewModel(
            sessionId = "s1",
            path = path,
            initialStaged = null,
            initialMode = ViewerMode.FILE,
            focusLine = null,
            gateway = Gateway(HTML),
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            previewChoice = choice,
            computeDispatcher = dispatcher,
        )
    }

    @Test
    fun `stored source choice is restored by a new viewer of the same file`() = runTest {
        val choice = RecordingPreviewChoice()
        val first = viewer("index.html", choice)
        first.start()
        advanceUntilIdle()
        // Web default: preview, so the inlined document is what opens.
        assertTrue(first.state.value.htmlPreview)
        assertTrue(assertIs<FileViewerViewModel.HtmlPreviewUiState.Ready>(first.htmlDocument.value)
            .document.contains("<h1>Hello</h1>"))

        first.setHtmlPreview(false)
        advanceUntilIdle()
        assertEquals(listOf(true), choice.writes)
        assertFalse(first.state.value.htmlPreview)
        assertIs<FileViewerViewModel.HtmlPreviewUiState.Inactive>(first.htmlDocument.value)

        // Re-entering the same file (a fresh viewer, as the route does) reads
        // the stored Source choice before the user touches a chip.
        val second = viewer("index.html", choice)
        second.start()
        advanceUntilIdle()
        assertFalse(second.state.value.htmlPreview)
        assertIs<FileViewerViewModel.HtmlPreviewUiState.Inactive>(second.htmlDocument.value)
    }

    @Test
    fun `an absent stored choice keeps the preview default`() = runTest {
        // No choice bound at all (widget previews, JVM callers): unchanged.
        val unbound = viewer("index.html", null)
        unbound.start()
        advanceUntilIdle()
        assertTrue(unbound.state.value.htmlPreview)
        unbound.setHtmlPreview(false)
        advanceUntilIdle()
        assertFalse(unbound.state.value.htmlPreview)

        // An empty prefs store reads as Preview and leaves the HTML document
        // armed — absence is the default, not a third state.
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val viewModel = viewer("index.html", MarkdownPreviewPrefs(dataStore(scope, "absent")))
            viewModel.start()
            advanceUntilIdle()
            assertTrue(viewModel.state.value.htmlPreview)
            assertIs<FileViewerViewModel.HtmlPreviewUiState.Ready>(viewModel.htmlDocument.value)
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test
    fun `the html chip writes the shared DataStore entry and a later viewer restores it`() {
        // Real dispatchers here: the DataStore write and its data flow live on
        // their own threads, so the assertions wait on the state (with a
        // timeout) instead of assuming a virtual scheduler drains them.
        runBlocking {
            val file = File(tmp.root, "html.preferences_pb")
            val firstScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            try {
                val prefs = MarkdownPreviewPrefs(PreferenceDataStoreFactory.create(scope = firstScope) { file })
                val first = liveViewer("page.html", prefs, firstScope)
                first.start()
                withTimeout(WAIT_MS) { first.state.first { it.htmlPreview } }

                first.setHtmlPreview(false)
                withTimeout(WAIT_MS) { first.state.first { !it.htmlPreview } }
                // The write lands in the shared entry…
                assertTrue(withTimeout(WAIT_MS) { prefs.source.first { it } })

                // …so a second viewer of either format restores the same
                // choice (web's single `markdownMode`).
                val reopenedInSession = liveViewer("other.html", prefs, firstScope)
                reopenedInSession.start()
                withTimeout(WAIT_MS) { reopenedInSession.state.first { !it.htmlPreview } }
            } finally {
                firstScope.coroutineContext[Job]?.cancelAndJoin()
            }

            // Cold start: the DataStore is closed above, so a fresh instance
            // (and a fresh viewer) over the same file is the "app restarted"
            // path.
            val secondScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            try {
                val prefs = MarkdownPreviewPrefs(PreferenceDataStoreFactory.create(scope = secondScope) { file })
                assertTrue(withTimeout(WAIT_MS) { prefs.source.first() })

                val coldStartViewer = liveViewer("page.html", prefs, secondScope)
                coldStartViewer.start()
                withTimeout(WAIT_MS) { coldStartViewer.state.first { !it.htmlPreview } }

                // Returning to Preview removes the entry (web "normalize by
                // absence"), which reopens files on the preview default.
                coldStartViewer.setHtmlPreview(true)
                withTimeout(WAIT_MS) { coldStartViewer.state.first { it.htmlPreview } }
                withTimeout(WAIT_MS) { prefs.source.first { !it } }
            } finally {
                secondScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }
    }

    @Test
    fun `a stored source choice leaves image viewers on their own path`() = runTest {
        // The choice only feeds the markdown/HTML chips: an image still opens
        // in content mode with the decoded bytes and no preview document.
        val choice = RecordingPreviewChoice(storedSource = true)
        val image = viewer("logo.png", choice)
        image.start()
        advanceUntilIdle()

        assertEquals(ViewerMode.FILE, image.state.value.mode)
        assertIs<FileContentUiState.Image>(image.state.value.content)
        assertIs<FileViewerViewModel.HtmlPreviewUiState.Inactive>(image.htmlDocument.value)
    }

    private fun dataStore(scope: CoroutineScope, name: String) =
        PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "$name.preferences_pb") }

    /** Real-dispatcher viewer for the DataStore round-trip (no virtual clock). */
    private fun liveViewer(path: String, choice: FilePreviewChoice, scope: CoroutineScope) =
        FileViewerViewModel(
            sessionId = "s1",
            path = path,
            initialStaged = null,
            initialMode = ViewerMode.FILE,
            focusLine = null,
            gateway = Gateway(HTML),
            scope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job])),
            previewChoice = choice,
            computeDispatcher = Dispatchers.Default,
        )

    private companion object {
        const val WAIT_MS = 30_000L
        const val HTML = "<html><body><h1>Hello</h1></body></html>"
    }
}