package app.hapi.companion.feature.files

import app.hapi.protocol.git.DiffFile
import app.hapi.protocol.git.UnifiedDiffParser
import app.hapi.protocol.wire.FileReadResponse
import java.util.Base64
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ------------------------------------------------------------- UI models --

enum class ViewerMode { DIFF, FILE }

/**
 * Fallback strings the viewer ViewModel needs (B-M5a Strings seam): defaults
 * are the pre-i18n English (JVM tests construct without arguments); production
 * passes resource-resolved values from the Navigation holder.
 */
class FileViewerStrings(
    val loadDiffFailed: String = "Failed to load diff",
    val readFileFailed: String = "Failed to read file",
    val downloadFailedDefault: String = "Failed to download file.",
)

sealed interface DiffUiState {
    data object Loading : DiffUiState

    /** Diff succeeded but printed nothing (no changes on this side). */
    data object Empty : DiffUiState
    data class Failed(val message: String) : DiffUiState
    data class Ready(val files: List<DiffFile>) : DiffUiState
}

sealed interface FileContentUiState {
    data object Loading : FileContentUiState
    data class Failed(val message: String) : FileContentUiState
    data object Empty : FileContentUiState

    /** Undecodable or heuristically binary (web `isBinaryContent`). */
    data object Binary : FileContentUiState

    data class Text(
        val text: String,
        /** Lowercased extension, fed to the `CodeBlock` highlighter. */
        val language: String?,
        val isMarkdown: Boolean,
        val isHtml: Boolean = false,
    ) : FileContentUiState

    /** Raw image bytes for the Coil pipeline (identity equality is fine here). */
    class Image(val bytes: ByteArray, val mimeType: String) : FileContentUiState
}

data class FileViewerUiState(
    val path: String,
    val fileName: String,
    val mode: ViewerMode,
    /** Which diff side is showing (the staged/unstaged toggle). */
    val staged: Boolean,
    val diff: DiffUiState = DiffUiState.Loading,
    val content: FileContentUiState = FileContentUiState.Loading,
    /** Markdown files: render preview instead of source (web default: preview). */
    val markdownPreview: Boolean = true,
    /** HTML files: render sandboxed preview instead of source (web default: preview). */
    val htmlPreview: Boolean = true,
    val sizeBytes: Long? = null,
    val modifiedAt: Long? = null,
    /** Requested line from a chat citation; shown as a hint chip (no per-line highlight — see screen note). */
    val focusLine: Int? = null,
)

/** Viewer download pipeline (web `file.tsx` download button). */
data class ViewerDownloadUiState(
    val fetching: Boolean = false,
    /** Completed fetch waiting for the SAF picker; consumed by the UI. */
    val ready: FileDownload? = null,
    /** Populated when the fetch failed. */
    val error: String? = null,
)

/**
 * One file, two modes (web `file.tsx`): **diff** — `git-diff-file` stdout
 * through `UnifiedDiffParser` into `DiffView`, with a staged/unstaged toggle —
 * and **full** — `file` read, base64-decoded into highlighted text, markdown
 * preview, or an image. Both loads run in parallel; like the web page, the
 * viewer auto-falls to full mode when the diff is empty/failed or the file is
 * an image, until the user picks a mode explicitly.
 */
class FileViewerViewModel(
    private val sessionId: String,
    private val path: String,
    initialStaged: Boolean?,
    initialMode: ViewerMode?,
    focusLine: Int?,
    private val gateway: FilesGateway,
    private val scope: CoroutineScope,
    private val strings: FileViewerStrings = FileViewerStrings(),
    /** Persisted preview/source choice (web localStorage `hapi.filePreview.markdownMode.v1`); applied until the user toggles. */
    private val markdownPreviewSource: Flow<Boolean> = emptyFlow(),
    /** Persistence hook invoked on user-driven preview/source toggles. */
    private val onMarkdownPreviewChanged: suspend (Boolean) -> Unit = {},
    /** CPU-bound parsing/decoding dispatcher (`UnifiedDiffParser`, Base64, UTF-8, binary scan). */
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val stateFlow = MutableStateFlow(
        FileViewerUiState(
            path = path,
            fileName = path.substringAfterLast('/').ifEmpty { path },
            mode = initialMode ?: ViewerMode.DIFF,
            staged = initialStaged ?: false,
            focusLine = focusLine,
        ),
    )
    val state: StateFlow<FileViewerUiState> = stateFlow.asStateFlow()

    private val downloadState = MutableStateFlow(ViewerDownloadUiState())
    val download: StateFlow<ViewerDownloadUiState> = downloadState.asStateFlow()

    /** Explicit mode choice (initial `mode` arg or a chip tap) disables auto-fallback. */
    private var modeChosen = initialMode != null
    /** Explicit preview/source tap stops the persisted choice from re-applying (sort-source twin). */
    private var markdownPreviewOverridden = false
    private var started = false
    private var contentRequested = false
    private var diffJob: Job? = null
    private var contentJob: Job? = null

    fun start() {
        if (started) return
        started = true
        loadDiff()
        // In DIFF mode, defer full-file fetch until the diff is empty/failed or
        // the user switches to the FILE tab (images open directly in FILE mode).
        if (stateFlow.value.mode == ViewerMode.FILE || (!modeChosen && imageMimeType(path) != null)) {
            ensureContentLoaded()
        }
        scope.launch {
            markdownPreviewSource.collect { preview ->
                if (!markdownPreviewOverridden && preview != stateFlow.value.markdownPreview) {
                    stateFlow.update { it.copy(markdownPreview = preview) }
                }
            }
        }
    }

    fun refresh() {
        loadDiff()
        if (stateFlow.value.mode == ViewerMode.FILE || contentRequested) {
            loadContent()
        }
    }

    private fun ensureContentLoaded() {
        if (contentRequested) return
        loadContent()
    }

    // ------------------------------------------------------------- download --

    /**
     * Whether the download action is offered (web `canDownload`: the file read
     * succeeded and carries content — binary files still download).
     */
    fun isDownloadable(): Boolean = when (stateFlow.value.content) {
        is FileContentUiState.Image, is FileContentUiState.Text, FileContentUiState.Binary -> true
        FileContentUiState.Loading, is FileContentUiState.Failed, FileContentUiState.Empty -> false
    }

    /**
     * Re-fetches the file's bytes for saving. The bytes are deliberately NOT
     * taken from [FileContentUiState]: the Text state holds a UTF-8-decoded
     * string (re-encoding corrupts non-UTF-8 files) and the Binary state drops
     * the bytes entirely — the fresh read is the only lossless source (and the
     * web's: the same `readSessionFile` payload).
     */
    fun requestDownload() {
        if (downloadState.value.fetching || downloadState.value.ready != null) return
        downloadState.value = ViewerDownloadUiState(fetching = true)
        scope.launch {
            val state = try {
                val response = gateway.readFile(sessionId, path)
                when {
                    !response.success || response.content == null -> ViewerDownloadUiState(
                        error = response.error?.takeIf { it.isNotBlank() } ?: strings.downloadFailedDefault,
                    )
                    else -> {
                        val bytes = withContext(computeDispatcher) {
                            try {
                                Base64.getMimeDecoder().decode(response.content)
                            } catch (_: IllegalArgumentException) {
                                null
                            }
                        }
                        if (bytes == null) {
                            ViewerDownloadUiState(error = strings.downloadFailedDefault)
                        } else {
                            ViewerDownloadUiState(
                                ready = FileDownload(
                                    fileName = stateFlow.value.fileName,
                                    mimeType = FileDownloads.downloadMimeType(path),
                                    bytes = bytes,
                                ),
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ViewerDownloadUiState(error = e.message?.takeIf { it.isNotBlank() } ?: strings.downloadFailedDefault)
            }
            downloadState.value = state
        }
    }

    /** Clears a consumed payload after the SAF picker resolved (or was cancelled). */
    fun consumeReadyDownload() {
        if (downloadState.value.ready != null) {
            downloadState.update { ViewerDownloadUiState() }
        }
    }

    fun clearDownloadError() {
        downloadState.update { it.copy(error = null) }
    }

    fun setMode(mode: ViewerMode) {
        modeChosen = true
        stateFlow.update { it.copy(mode = mode) }
        if (mode == ViewerMode.FILE) {
            ensureContentLoaded()
        }
    }

    /** Staged/unstaged toggle: reloads the diff for the other side. */
    fun setStaged(staged: Boolean) {
        if (stateFlow.value.staged == staged) return
        stateFlow.update { it.copy(staged = staged) }
        loadDiff()
    }

    /** Preview/source toggle: applies and persists (web `setMarkdownPreviewMode`). */
    fun setMarkdownPreview(preview: Boolean) {
        markdownPreviewOverridden = true
        if (stateFlow.value.markdownPreview == preview) return
        stateFlow.update { it.copy(markdownPreview = preview) }
        scope.launch { onMarkdownPreviewChanged(preview) }
    }

    /** HTML preview/source toggle (web `HtmlFilePreview`). */
    fun setHtmlPreview(preview: Boolean) {
        if (stateFlow.value.htmlPreview == preview) return
        stateFlow.update { it.copy(htmlPreview = preview) }
    }

    // ---------------------------------------------------------------- diff --

    private fun loadDiff() {
        diffJob?.cancel()
        stateFlow.update { it.copy(diff = DiffUiState.Loading) }
        diffJob = scope.launch {
            val staged = stateFlow.value.staged
            val diff = try {
                val response = gateway.gitDiffFile(sessionId, path, staged)
                when {
                    !response.success ->
                        DiffUiState.Failed(response.error ?: response.stderr ?: strings.loadDiffFailed)
                    response.stdout.isNullOrEmpty() -> DiffUiState.Empty
                    else -> {
                        val files = withContext(computeDispatcher) {
                            UnifiedDiffParser.parse(response.stdout.orEmpty())
                        }
                        if (files.isEmpty()) DiffUiState.Empty else DiffUiState.Ready(files)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiffUiState.Failed(e.message ?: strings.loadDiffFailed)
            }
            stateFlow.update { it.copy(diff = diff) }
            autoSelectMode()
        }
    }

    // ------------------------------------------------------------- content --

    private fun loadContent() {
        contentRequested = true
        contentJob?.cancel()
        stateFlow.update { it.copy(content = FileContentUiState.Loading) }
        contentJob = scope.launch {
            val content = try {
                val response = gateway.readFile(sessionId, path)
                withContext(computeDispatcher) { decodeContent(response) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                stateFlow.update { it.copy(content = FileContentUiState.Failed(e.message ?: strings.readFileFailed)) }
                return@launch
            }
            stateFlow.update {
                it.copy(
                    content = content.state,
                    sizeBytes = content.size,
                    modifiedAt = content.modified,
                )
            }
            autoSelectMode()
        }
    }

    private class DecodedContent(val state: FileContentUiState, val size: Long?, val modified: Long?)

    private fun decodeContent(response: FileReadResponse): DecodedContent {
        if (!response.success) {
            return DecodedContent(
                FileContentUiState.Failed(response.error ?: strings.readFileFailed),
                response.size,
                response.modified,
            )
        }
        val base64 = response.content
        if (base64.isNullOrEmpty()) {
            return DecodedContent(FileContentUiState.Empty, response.size, response.modified)
        }

        val bytes = try {
            Base64.getMimeDecoder().decode(base64)
        } catch (_: IllegalArgumentException) {
            // Undecodable payload — treat like the web's failed decode: binary.
            return DecodedContent(FileContentUiState.Binary, response.size, response.modified)
        }

        val mime = imageMimeType(path)
        if (mime != null) {
            return DecodedContent(FileContentUiState.Image(bytes, mime), response.size, response.modified)
        }

        if (bytes.isEmpty()) {
            return DecodedContent(FileContentUiState.Empty, response.size, response.modified)
        }
        if (isBinaryBytes(bytes)) {
            return DecodedContent(FileContentUiState.Binary, response.size, response.modified)
        }

        val text = String(bytes, Charsets.UTF_8)
        if (text.isEmpty()) {
            return DecodedContent(FileContentUiState.Empty, response.size, response.modified)
        }
        return DecodedContent(
            FileContentUiState.Text(
                text = text,
                language = fileExtension(path),
                isMarkdown = isMarkdownFile(path),
                isHtml = isHtmlFile(path),
            ),
            response.size,
            response.modified,
        )
    }

    // ---------------------------------------------------------------- mode --

    /**
     * Web `file.tsx` effect: images always open full; an empty or failed diff
     * falls back to full (and triggers lazy full-file loading). Skipped once
     * the user (or the route) chose a mode.
     */
    private fun autoSelectMode() {
        val current = stateFlow.value
        val diffUnavailable = current.diff is DiffUiState.Empty || current.diff is DiffUiState.Failed
        if (diffUnavailable) {
            ensureContentLoaded()
        }
        if (modeChosen) {
            // Images have no text diff worth showing even when explicitly
            // requested via mode=diff from a stale link.
            return
        }
        val shouldShowFile = current.content is FileContentUiState.Image || diffUnavailable
        if (shouldShowFile && current.mode == ViewerMode.DIFF) {
            stateFlow.update { it.copy(mode = ViewerMode.FILE) }
        }
    }

    companion object {
        /** Binary detection samples only the leading 8 KiB — avoids allocating/scanning megabytes for binary blobs. */
        const val BINARY_SAMPLE_BYTES = 8_192

        /** Web `IMAGE_MIME_BY_EXTENSION` (`file.tsx`). */
        private val IMAGE_MIME_BY_EXTENSION = mapOf(
            "apng" to "image/apng",
            "avif" to "image/avif",
            "bmp" to "image/bmp",
            "gif" to "image/gif",
            "ico" to "image/x-icon",
            "jpeg" to "image/jpeg",
            "jpg" to "image/jpeg",
            "png" to "image/png",
            "svg" to "image/svg+xml",
            "tif" to "image/tiff",
            "tiff" to "image/tiff",
            "webp" to "image/webp",
        )

        fun fileExtension(path: String): String? {
            val parts = path.split(".")
            if (parts.size <= 1) return null
            return parts.last().lowercase().ifEmpty { null }
        }

        fun imageMimeType(path: String): String? =
            fileExtension(path)?.let { IMAGE_MIME_BY_EXTENSION[it] }

        /** Web `isMarkdownFile` (`file-markdown-preview.ts`): md / mdx only. */
        fun isMarkdownFile(path: String): Boolean {
            val ext = fileExtension(path)
            return ext == "md" || ext == "mdx"
        }

        /** Web `isHtmlFile`: html / htm only. */
        fun isHtmlFile(path: String): Boolean {
            val ext = fileExtension(path)
            return ext == "html" || ext == "htm"
        }

        /** Raw-byte binary heuristic over at most [BINARY_SAMPLE_BYTES]: NUL or > 10% control bytes (excluding \t \n \r). */
        fun isBinaryBytes(bytes: ByteArray): Boolean {
            val sampleLen = minOf(bytes.size, BINARY_SAMPLE_BYTES)
            if (sampleLen == 0) return false
            var nonPrintable = 0
            for (i in 0 until sampleLen) {
                val b = bytes[i].toInt() and 0xFF
                if (b == 0) return true
                if (b < 32 && b != 9 && b != 10 && b != 13) {
                    nonPrintable += 1
                }
            }
            return nonPrintable.toDouble() / sampleLen > 0.1
        }

        /** Web `isBinaryContent` (sampled up to [BINARY_SAMPLE_BYTES] chars): NUL, or > 10% control chars (excluding \t \n \r). */
        fun isBinaryContent(content: String): Boolean {
            val sampleLen = minOf(content.length, BINARY_SAMPLE_BYTES)
            if (sampleLen == 0) return false
            var nonPrintable = 0
            for (i in 0 until sampleLen) {
                val code = content[i].code
                if (code == 0) return true
                if (code < 32 && code != 9 && code != 10 && code != 13) {
                    nonPrintable += 1
                }
            }
            return nonPrintable.toDouble() / sampleLen > 0.1
        }
    }
}
