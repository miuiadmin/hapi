package app.hapi.companion.feature.files

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hapi.companion.R
import app.hapi.companion.ui.components.DownloadGlyph
import app.hapi.companion.ui.components.HapiToastWords
import app.hapi.companion.ui.components.LocalHapiToasts
import app.hapi.companion.ui.components.Text
import app.hapi.companion.ui.components.VirtualizedDiffList
import app.hapi.companion.ui.components.ZoomableImage
import app.hapi.companion.ui.components.ZoomableImageContent
import app.hapi.companion.ui.components.ZoomableImageViewerDialog
import app.hapi.companion.ui.markdown.CodeBlock
import app.hapi.companion.ui.markdown.Markdown
import app.hapi.companion.ui.theme.hapi
import coil.Coil
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Line chunk size for virtualizing long source files in [FileViewerScreen]'s [LazyColumn]. */
private const val FILE_CHUNK_LINES = 80

/**
 * Single-file viewer (`chat/{sessionId}/file`), the Android take on web
 * `file.tsx`: diff mode (parsed unified diff in virtualized [VirtualizedDiffList],
 * staged/unstaged toggle) ⇄ full mode (chunked virtualized [CodeBlock];
 * markdown gets a Source/Preview toggle over the shared [Markdown] renderer;
 * images reuse the shared Coil [ImageLoader] and open the zoomable viewer on
 * tap). Top bar shows the file name with the middle-ellipsized path, a
 * copy-path action, and — once the read carries content — a download action.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileViewerScreen(
    viewModel: FileViewerViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    imageLoader: ImageLoader? = null,
) {
    DisposableEffect(viewModel) {
        viewModel.start()
        onDispose { }
    }

    val state by viewModel.state.collectAsState()
    val download by viewModel.download.collectAsState()
    val colors = MaterialTheme.hapi

    val context = LocalContext.current
    val resolvedImageLoader = imageLoader ?: remember(context) { Coil.imageLoader(context) }
    val scope = rememberCoroutineScope()
    // Said into the app's toasts, as the web's download failure is (web `DirectoryTree`'s `addToast`).
    val toasts = LocalHapiToasts.current
    val downloadFailedTitle = stringResource(R.string.files_download_failed)
    val downloadFailedDefault = stringResource(R.string.files_download_failed_default)
    val downloadPicker = rememberLauncherForActivityResult(CreateDocumentNamed()) { uri ->
        val pending = viewModel.download.value.ready
        if (uri != null && pending != null) {
            scope.launch {
                if (!FileDownloads.writeTo(context, uri, pending.bytes)) {
                    toasts.show(HapiToastWords(title = downloadFailedTitle, body = downloadFailedDefault))
                }
            }
        }
        viewModel.consumeReadyDownload()
    }
    LaunchedEffect(download.ready) {
        val pending = download.ready ?: return@LaunchedEffect
        downloadPicker.launch(pending.mimeType to pending.fileName)
    }
    LaunchedEffect(download.error) {
        download.error?.let { detail ->
            toasts.show(HapiToastWords(title = downloadFailedTitle, body = detail))
            viewModel.clearDownloadError()
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.files_back))
                    }
                },
                title = {
                    Column {
                        Text(
                            text = state.fileName,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = formatFileMetadata(state.sizeBytes, state.modifiedAt) ?: state.path,
                            fontSize = 11.sp,
                            color = colors.hint,
                            maxLines = 1,
                            overflow = TextOverflow.MiddleEllipsis,
                        )
                    }
                },
                actions = {
                    // Web `file.tsx`: offered once the read carries content.
                    if (viewModel.isDownloadable()) {
                        if (download.fetching) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .padding(horizontal = 16.dp)
                                    .size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            IconButton(
                                onClick = viewModel::requestDownload,
                                enabled = download.ready == null,
                            ) {
                                Icon(
                                    DownloadGlyph,
                                    contentDescription = stringResource(R.string.files_download),
                                )
                            }
                        }
                    }
                    IconButton(onClick = viewModel::refresh) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.files_refresh))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            PathRow(path = state.path)
            ModeToggleRow(state, viewModel)

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                when (state.mode) {
                    ViewerMode.DIFF -> DiffContent(state)
                    ViewerMode.FILE -> FileContent(state, resolvedImageLoader)
                }
            }
        }
    }
}

@Composable
private fun PathRow(path: String) {
    val colors = MaterialTheme.hapi
    // Sync clipboard API is the deliberate choice, matching CodeBlock's copy.
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1600)
            copied = false
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = path,
            fontSize = 12.sp,
            color = colors.hint,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = stringResource(if (copied) R.string.files_viewer_copied else R.string.files_viewer_copy_path),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = if (copied) MaterialTheme.colorScheme.primary else colors.hint,
            modifier = Modifier
                .clickable {
                    clipboard.setText(AnnotatedString(path))
                    copied = true
                }
                .padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun ModeToggleRow(state: FileViewerUiState, viewModel: FileViewerViewModel) {
    val hasDiff = state.diff is DiffUiState.Ready
    val isMarkdownFile = (state.content as? FileContentUiState.Text)?.isMarkdown == true
    val isHtmlFile = (state.content as? FileContentUiState.Text)?.isHtml == true
    if (!hasDiff && !isMarkdownFile && !isHtmlFile && state.focusLine == null) return

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (hasDiff) {
            ModeChip(stringResource(R.string.files_viewer_diff), state.mode == ViewerMode.DIFF) { viewModel.setMode(ViewerMode.DIFF) }
            ModeChip(stringResource(R.string.files_viewer_file), state.mode == ViewerMode.FILE) { viewModel.setMode(ViewerMode.FILE) }
        }
        if (hasDiff && state.mode == ViewerMode.DIFF) {
            Text("·", color = MaterialTheme.hapi.hint)
            ModeChip(stringResource(R.string.files_viewer_unstaged), !state.staged) { viewModel.setStaged(false) }
            ModeChip(stringResource(R.string.files_viewer_staged), state.staged) { viewModel.setStaged(true) }
        }
        if (isMarkdownFile && state.mode == ViewerMode.FILE) {
            if (hasDiff) Text("·", color = MaterialTheme.hapi.hint)
            ModeChip(stringResource(R.string.files_viewer_source), !state.markdownPreview) { viewModel.setMarkdownPreview(false) }
            ModeChip(stringResource(R.string.files_viewer_preview), state.markdownPreview) { viewModel.setMarkdownPreview(true) }
        }
        if (isHtmlFile && state.mode == ViewerMode.FILE) {
            if (hasDiff) Text("·", color = MaterialTheme.hapi.hint)
            ModeChip(stringResource(R.string.files_viewer_source), !state.htmlPreview) { viewModel.setHtmlPreview(false) }
            ModeChip(stringResource(R.string.files_viewer_preview), state.htmlPreview) { viewModel.setHtmlPreview(true) }
        }
        state.focusLine?.let { line ->
            Text(
                text = stringResource(R.string.files_viewer_line, line),
                fontSize = 11.sp,
                color = MaterialTheme.hapi.hint,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

@Composable
private fun ModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.hapi
    Text(
        text = label,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = if (selected) MaterialTheme.colorScheme.onPrimary else colors.hint,
        modifier = Modifier
            .background(
                color = if (selected) MaterialTheme.colorScheme.primary else colors.codeHeaderBackground,
                shape = RoundedCornerShape(50),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

// ---------------------------------------------------------------- content --

@Composable
private fun DiffContent(state: FileViewerUiState) {
    when (val diff = state.diff) {
        DiffUiState.Loading -> LoadingBlock()
        DiffUiState.Empty -> HintBlock(stringResource(R.string.files_viewer_no_changes))
        is DiffUiState.Failed -> HintBlock(diff.message)
        is DiffUiState.Ready -> VirtualizedDiffList(files = diff.files, modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun FileContent(state: FileViewerUiState, imageLoader: ImageLoader) {
    when (val content = state.content) {
        FileContentUiState.Loading -> LoadingBlock()
        is FileContentUiState.Failed -> HintBlock(content.message)
        FileContentUiState.Empty -> HintBlock(stringResource(R.string.files_viewer_empty))
        FileContentUiState.Binary -> HintBlock(stringResource(R.string.files_viewer_binary))
        is FileContentUiState.Image -> LazyColumn(modifier = Modifier.fillMaxSize()) {
            item(key = "image") {
                ImageContent(content, state.fileName, imageLoader)
            }
        }
        is FileContentUiState.Text ->
            if (content.isMarkdown && state.markdownPreview) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    item(key = "markdown") {
                        Markdown(text = content.text, modifier = Modifier.fillMaxWidth())
                    }
                }
            } else if (content.isHtml && state.htmlPreview) {
                HtmlPreviewWebView(
                    html = content.text,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                val chunks = remember(content.text) { splitSourceChunks(content.text, FILE_CHUNK_LINES) }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    itemsIndexed(chunks, key = { _, chunk -> chunk.startLine }) { index, chunk ->
                        CodeBlock(
                            code = chunk.text,
                            language = content.language,
                            title = if (chunks.size > 1) {
                                "${content.language ?: state.fileName} (${chunk.startLine}–${chunk.endLine})"
                            } else {
                                null
                            },
                            showActions = index == 0,
                            startLine = chunk.startLine,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun HtmlPreviewWebView(
    html: String,
    modifier: Modifier = Modifier,
) {
    val webViewHolder = remember { arrayOfNulls<WebView>(1) }
    DisposableEffect(Unit) {
        onDispose {
            webViewHolder[0]?.destroy()
            webViewHolder[0] = null
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(android.graphics.Color.WHITE)
                settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    domStorageEnabled = false
                    databaseEnabled = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    setSupportZoom(true)
                    builtInZoomControls = true
                    displayZoomControls = false
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse? {
                        val scheme = request?.url?.scheme?.lowercase()
                        return if (scheme == "data" || scheme == "about") null
                        else WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
                }
                webViewHolder[0] = this
            }
        },
        update = { webView ->
            webView.loadDataWithBaseURL("https://hapi-preview.invalid/", html, "text/html", "utf-8", null)
        },
    )
}

internal data class SourceChunk(val startLine: Int, val endLine: Int, val text: String)

internal fun splitSourceChunks(text: String, linesPerChunk: Int = FILE_CHUNK_LINES): List<SourceChunk> {
    if (text.isEmpty()) return listOf(SourceChunk(1, 1, ""))
    val trimmed = text.removeSuffix("\n")
    val lines = trimmed.split('\n')
    if (lines.size <= linesPerChunk) {
        return listOf(SourceChunk(1, lines.size, text))
    }
    val chunks = ArrayList<SourceChunk>((lines.size + linesPerChunk - 1) / linesPerChunk)
    var index = 0
    while (index < lines.size) {
        val endExclusive = minOf(index + linesPerChunk, lines.size)
        chunks += SourceChunk(
            startLine = index + 1,
            endLine = endExclusive,
            text = lines.subList(index, endExclusive).joinToString("\n"),
        )
        index = endExclusive
    }
    return chunks
}

@Composable
private fun ImageContent(
    content: FileContentUiState.Image,
    fileName: String,
    imageLoader: ImageLoader,
) {
    var viewerOpen by remember(content) { mutableStateOf(false) }
    var failed by remember(content) { mutableStateOf(false) }
    val zoomHint = stringResource(R.string.files_image_zoom_hint)
    if (!failed) {
        AsyncImage(
            model = content.bytes,
            imageLoader = imageLoader,
            contentDescription = fileName,
            onState = { state -> failed = state is AsyncImagePainter.State.Error },
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = zoomHint) { viewerOpen = true },
        )
    } else {
        HintBlock(stringResource(R.string.files_viewer_image_unsupported))
    }
    if (viewerOpen) {
        ZoomableImageViewerDialog(
            images = listOf(ZoomableImage(ZoomableImageContent.Loaded(content.bytes, imageLoader), fileName)),
            onDismiss = { viewerOpen = false },
        )
    }
}

@Composable
private fun LoadingBlock() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator()
    }
}

@Composable
private fun HintBlock(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        color = MaterialTheme.hapi.hint,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp),
    )
}
