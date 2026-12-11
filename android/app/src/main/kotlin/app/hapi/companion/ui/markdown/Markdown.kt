package app.hapi.companion.ui.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import app.hapi.companion.R
import app.hapi.companion.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.hapi.companion.feature.chat.ChatMedia
import app.hapi.companion.ui.components.ZoomableImageViewerDialog
import app.hapi.companion.feature.chat.LocalChatMedia
import app.hapi.companion.ui.components.HapiSquareCheckGlyph
import app.hapi.companion.ui.components.HapiSquareGlyph
import app.hapi.companion.ui.theme.HapiExtendedColors
import app.hapi.companion.ui.theme.LocalHapiTypeStyles
import app.hapi.companion.ui.theme.hapi
import coil.imageLoader
import app.hapi.protocol.markdown.HrefDecision
import app.hapi.protocol.markdown.HrefPolicy
import app.hapi.protocol.markdown.MarkdownTransforms
import app.hapi.protocol.markdown.MathBlockNode
import app.hapi.protocol.markdown.MathInlineNode
import app.hapi.protocol.markdown.SessionPathLinks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text as MdText
import org.commonmark.node.ThematicBreak
import androidx.compose.runtime.key
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import app.hapi.companion.feature.chat.blocks.LocalSearchMatch
import app.hapi.companion.feature.chat.blocks.LocalSearchWordAnchor
import app.hapi.companion.feature.chat.blocks.highlightSearchMatches
import app.hapi.companion.ui.theme.hapiTokens

// ── Link handling ────────────────────────────────────────────────────────────

/**
 * Receives clicks on markdown links. The chat screen provides a confirm-aware
 * URL opener (`rememberChatLinkHandler`); file taps route to the session file
 * viewer once it exists (M4).
 */
interface MarkdownLinkHandler {
    /** A workspace file citation (`src/a.ts`, `hub/src/x.ts:345`, ...). */
    fun onFilePath(path: String, line: Int?)

    /**
     * A session citation (`/sessions/<id>` in text or a link target) — open
     * that session's chat (web `SessionPathAnchor` parity).
     */
    fun onSessionReference(sessionId: String)

    /**
     * A URL whose [HrefPolicy] decision is [HrefDecision.Allowed] or
     * [HrefDecision.ConfirmFirst]; blocked destinations never reach here --
     * they render as inert text.
     */
    fun onUrl(url: String, decision: HrefDecision)

    /**
     * A known in-app page (web SPA path, [HrefDecision.Navigate]): [target] is
     * this app's own route (`Routes`, `Navigation.kt`), so the host navigates
     * there instead of opening a browser. Blocked destinations never reach
     * here.
     */
    fun onSpaRoute(target: String)
}

private object NoOpMarkdownLinkHandler : MarkdownLinkHandler {
    override fun onFilePath(path: String, line: Int?) = Unit
    override fun onSessionReference(sessionId: String) = Unit
    override fun onUrl(url: String, decision: HrefDecision) = Unit
    override fun onSpaRoute(target: String) = Unit
}

val LocalMarkdownLinkHandler = staticCompositionLocalOf<MarkdownLinkHandler> { NoOpMarkdownLinkHandler }

// ── Entry point ──────────────────────────────────────────────────────────────

/**
 * Renders chat markdown with the shared HAPI pipeline: source transforms and
 * parser configuration come from `:core:protocol` ([MarkdownTransforms.parse]:
 * table repair, GFM tables/strikethrough/autolink, indented code disabled,
 * `$$`/`\[...\]`/`\(...\)` math extraction), then this walker maps the AST to
 * Compose. Display math renders through the offline KaTeX WebView
 * ([KaTeXMathBlock]); inline math is a declared v1 degradation (monospace TeX
 * via the code-span style) because an AnnotatedString cannot host a WebView
 * inline. `mermaid` fences render through the offline mermaid WebView
 * ([MermaidDiagramView], web-parity dispatch); other unknown fences degrade to
 * plain [CodeBlock]s; html blocks fall back to monospace text.
 */
@Composable
fun Markdown(text: String, modifier: Modifier = Modifier) {
    val cache = LocalMarkdownRenderCache.current
    val parsed = if (cache == null) {
        remember(text) { prepareDocument(text) }
    } else {
        // Ready hits have no placeholder frame when a LazyColumn cell returns.
        // A miss retains the previous revision until background parsing settles.
        val prepared by produceState(cache.cached(text), text, cache) {
            value = withContext(Dispatchers.Default) { cache.document(text) }
        }
        cache.cached(text) ?: prepared
    }
    // The reading style is the theme's body token (the web's chat text,
    // 15/28), scaled by the display setting like every other reading surface.
    val baseStyle = LocalHapiTypeStyles.current.body
    // This segment's image gallery (web `galleryId="chat-markdown-images"`,
    // `markdown-image.tsx:153`): collected from the parsed document in document
    // order, so a streamed append can only add to the tail and every block of
    // the segment pages through one list. The open entry is remembered by id,
    // not position, and the state itself outlives the document so an open
    // viewer is not dismissed by the text growing under it.
    val media = LocalChatMedia.current
    val gallery = remember { MarkdownImageGalleryState() }
    val galleryEntries = remember(parsed, media) {
        parsed?.let {
            markdownImageEntries(
                document = it.document,
                hubMediaUrl = media.hubMediaUrl,
                hasAuthedLoader = media.imageLoader != null,
                hasWorkspaceReader = media.readWorkspaceImageContent != null,
            )
        }.orEmpty()
    }
    // Workspace-src pictures of this segment, read once for the viewer when it
    // opens: the placeholders already painted these bytes, and the viewer pages
    // the same ones. Nothing is read while no viewer is up — a transcript with
    // ten workspace pictures costs nothing until one of them is tapped — and a
    // picture whose read fails here is not pageable (it renders as its link).
    val workspaceImageData by produceState(
        initialValue = emptyMap<String, String>(),
        galleryEntries,
        media.readWorkspaceImageContent,
        gallery.openId,
    ) {
        val read = media.readWorkspaceImageContent ?: return@produceState
        if (gallery.openId == null) return@produceState
        value = galleryEntries
            .mapNotNull { entry -> entry.workspacePath?.let { path -> entry.id to path } }
            .mapNotNull { (id, path) -> markdownWorkspaceImageDataUrl(path, read)?.let { id to it } }
            .toMap()
    }
    val visibleEntries = remember(galleryEntries, workspaceImageData) {
        markdownGalleryEntries(galleryEntries, workspaceImageData)
    }
    val fallbackImageLoader = LocalContext.current.imageLoader
    val galleryImages = remember(visibleEntries, media, fallbackImageLoader, workspaceImageData) {
        markdownGalleryImages(visibleEntries, media, fallbackImageLoader, workspaceImageData)
    }
    val openImage = markdownImageIndex(visibleEntries, gallery.openId)
    if (openImage >= 0 && galleryImages.isNotEmpty()) {
        ZoomableImageViewerDialog(
            images = galleryImages,
            initialIndex = openImage,
            onDismiss = { gallery.close() },
        )
    }
    CompositionLocalProvider(
        LocalTextStyle provides baseStyle,
        LocalMarkdownImageGallery provides gallery,
    ) {
        // The web drops a last paragraph's bottom margin (`last:mb-0`), not a
        // list's, a quote's or a table's: what remains is room under the text.
        val trailing = parsed?.document?.lastChild?.let { blockMargins(it, last = true).bottom } ?: 0.dp
        Column(modifier = modifier.padding(bottom = trailing)) {
            if (parsed != null) MarkdownBlockChildren(parsed.document, parsed, inListItem = false)
            else Text(text)
        }
    }
}

/**
 * Parsed AST plus the task-list markers stripped out of it (identity-keyed),
 * and the document-order ordinal of every image node.
 *
 * The ordinal is assigned here, once per parse, rather than by each text run's
 * own counter: a placeholder id is the handle an image gallery taps through
 * ([MarkdownImageEntry]), and two paragraphs both counting from zero would give
 * two different pictures the same handle. [ParsedMarkdown.imageOrdinals] makes
 * the id unique across the whole segment and equal to the gallery's position.
 */
internal class ParsedMarkdown(
    val document: Node,
    val taskMarkers: Map<Node, Boolean>,
    val imageOrdinals: Map<Node, Int> = emptyMap(),
)

private val TASK_MARKER = Regex("""^\[([ xX])\]\s+""")

/**
 * Parse + normalize GFM task-list items (`- [x] done`): the textual marker is
 * removed from the first text node and remembered per list item, so the walker
 * can draw a checkbox prefix (the task extension jar is not needed for this).
 */
internal fun prepareDocument(text: String): ParsedMarkdown {
    val document = MarkdownTransforms.parse(text)
    val markers = HashMap<Node, Boolean>()
    var node: Node? = document
    val stack = ArrayDeque<Node>()
    while (node != null) {
        if (node is ListItem) {
            val firstText = (node.firstChild as? Paragraph)?.firstChild as? MdText
            val literal = firstText?.literal
            val match = literal?.let { TASK_MARKER.find(it) }
            if (firstText != null && match != null) {
                markers[node] = match.groupValues[1] != " "
                firstText.literal = literal.removeRange(match.range)
            }
        }
        var child = node.firstChild
        while (child != null) {
            stack.addLast(child)
            child = child.next
        }
        node = stack.removeLastOrNull()
    }
    return ParsedMarkdown(document, markers, imageOrdinals(document))
}

/** Document-order ordinals for every [Image] node (the walker's own traversal). */
internal fun imageOrdinals(document: Node): Map<Node, Int> {
    val ordinals = HashMap<Node, Int>()
    var ordinal = 0
    fun walk(root: Node) {
        var child = root.firstChild
        while (child != null) {
            if (child is Image) ordinals[child] = ordinal++
            walk(child)
            child = child.next
        }
    }
    walk(document)
    return ordinals
}

// ── Block rendering ──────────────────────────────────────────────────────────

/**
 * The blocks of [parent], as far apart as the web's margins leave them
 * (`markdown-text.tsx`): each block's own margins, the larger of two
 * neighbours' touching margins, none above the first. A list item's own text
 * is bare markup there, so a paragraph that is an item's only block has no
 * margins of its own.
 */
@Composable
private fun MarkdownBlockChildren(parent: Node, parsed: ParsedMarkdown, inListItem: Boolean) {
    // "Loose" items — more than one paragraph — wrap each in a `<p>` on the web too.
    val looseItem = inListItem && parent.children().count { it is Paragraph } > 1
    val children = parent.children().toList()
    children.forEachIndexed { index, node ->
        val first = index == 0
        val last = index == children.lastIndex
        val own = blockMargins(node, looseItem, first, last)
        val gap = if (first) {
            own.top
        } else {
            val above = children[index - 1]
            val below = blockMargins(above, looseItem, first = false, last = false).bottom
            // `.aui-md :where(p + ul, p + ol, p + blockquote, p + .aui-md-table-wrapper)`.
            if (!inListItem && above is Paragraph &&
                (node is BulletList || node is OrderedList || node is BlockQuote || node is TableBlock)
            ) {
                13.6.dp
            } else {
                maxOf(below, own.top)
            }
        }
        key(node) {
            Box(Modifier.padding(top = gap)) { MarkdownBlock(node, parsed, inListItem) }
        }
    }
}

private fun Node.children(): Sequence<Node> = generateSequence(firstChild) { it.next }

/** A block's CSS margins on the web, top and bottom. */
private class BlockMargins(val top: Dp, val bottom: Dp)

/** `my-2.5`, `mt-4`, `my-3`… of the web's markdown elements; the first and last children lose the paragraph's. */
private fun blockMargins(node: Node, inLooseItem: Boolean = false, first: Boolean = false, last: Boolean = false): BlockMargins = when (node) {
    // A tight item's text is not wrapped in a `<p>` there, so it has no margins.
    is Paragraph -> if (!inLooseItem && node.parent is ListItem) {
        BlockMargins(0.dp, 0.dp)
    } else {
        BlockMargins(if (first) 0.dp else 10.dp, if (last) 0.dp else 10.dp)
    }
    is Heading -> BlockMargins(if (first) 0.dp else when (node.level) { 1, 2 -> 16.dp; 3, 4 -> 12.dp; else -> 10.dp }, 0.dp)
    is BulletList, is OrderedList -> BlockMargins(10.dp, 10.dp)
    is BlockQuote, is TableBlock -> BlockMargins(12.dp, 12.dp)
    is ThematicBreak -> BlockMargins(16.dp, 16.dp)
    is MathBlockNode -> BlockMargins(14.4.dp, 14.4.dp)
    // Code blocks and raw HTML have no margins of their own (`aui-md-pre-wrapper`).
    else -> BlockMargins(0.dp, 0.dp)
}

@Composable
private fun MarkdownBlock(node: Node, parsed: ParsedMarkdown, inListItem: Boolean) {
    when (node) {
        is Paragraph -> MarkdownInlineText(node, parsed)
        // Web `markdown-text.tsx` renders h1–h6 as real `<h1>`–`<h6>` elements,
        // so a reader is told a section starts here. Only the role is added:
        // the type stays the one `headingStyle` already picked, and the block
        // stays its own node — nothing is merged into the paragraphs around it.
        is Heading -> MarkdownInlineText(
            node,
            parsed,
            style = headingStyle(node.level),
            modifier = Modifier.semantics { heading() },
        )
        is BlockQuote -> MarkdownBlockQuote(node, parsed)
        is BulletList -> MarkdownList(node, ordered = false, parsed = parsed)
        is OrderedList -> MarkdownList(node, ordered = true, parsed = parsed)
        is FencedCodeBlock -> {
            val code = node.literal.orEmpty().trimEnd('\n')
            val language = node.info?.trim()?.takeWhile { !it.isWhitespace() }?.ifEmpty { null }
            if (isMermaidFence(language)) {
                // Same dispatch as the web (`MARKDOWN_COMPONENTS_BY_LANGUAGE`
                // exact `mermaid` key): the fence renders as a diagram with
                // the code header and raw-source fallback kept around it.
                MermaidDiagramView(code = code)
            } else {
                // Markdown's block (web `SyntaxHighlighter` + `CodeHeader`): 14/20, labelled
                // with the language or "text", the code 16px from the right edge.
                CodeBlock(
                    code = code,
                    language = language?.takeIf { it != "unknown" },
                    compact = false,
                    codeEndPadding = 16.dp,
                    fallbackLabel = stringResource(R.string.code_plain_fallback),
                )
            }
        }
        is IndentedCodeBlock -> CodeBlock(
            code = node.literal.orEmpty().trimEnd('\n'),
            language = null,
            compact = false,
            codeEndPadding = 16.dp,
            fallbackLabel = stringResource(R.string.code_plain_fallback),
        )
        is TableBlock -> MarkdownTable(node, parsed)
        is ThematicBreak -> HorizontalDivider(color = MaterialTheme.hapi.divider)
        is HtmlBlock -> HtmlBlockFallback(node.literal.orEmpty())
        is MathBlockNode -> KaTeXMathBlock(latex = node.latex)
        else -> if (node.firstChild != null) MarkdownBlockChildren(node, parsed, inListItem)
    }
}

@Composable
private fun headingStyle(level: Int): TextStyle {
    // Web: h1 `text-[1.05rem]`, h2 `text-base` (which brings its own 24px line),
    // h3 0.95rem, h4 0.92rem, h5 0.9rem, h6 0.88rem — all semibold on the body's
    // 28px line otherwise, h1 and h2 tracked -0.01em.
    val base = LocalTextStyle.current
    val rem = 16.sp
    return base.copy(
        fontSize = when (level) {
            1 -> rem * 1.05f
            2 -> rem
            3 -> rem * 0.95f
            4 -> rem * 0.92f
            5 -> rem * 0.9f
            else -> rem * 0.88f
        },
        lineHeight = if (level == 2) rem * 1.5f else base.lineHeight,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = if (level <= 2) (-0.01).em else base.letterSpacing,
    )
}

@Composable
private fun MarkdownBlockQuote(node: BlockQuote, parsed: ParsedMarkdown) {
    val colors = MaterialTheme.hapi
    Row(
        modifier = Modifier
            .height(IntrinsicSize.Min)
            // web: `rounded-r-2xl` behind a 3px bar, `px-4 py-3`; `my-3` is the caller's.
            .clip(RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp))
            .background(colors.blockquoteBackground),
    ) {
        Box(
            Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(colors.blockquoteBar),
        )
        CompositionLocalProvider(LocalContentColor provides colors.blockquoteForeground) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                MarkdownBlockChildren(node, parsed, inListItem = false)
            }
        }
    }
}

@Composable
private fun MarkdownList(list: Node, ordered: Boolean, parsed: ParsedMarkdown) {
    // web: `[&>li]:mt-1.5` — 6px between two items, none above the first.
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        var index = (list as? OrderedList)?.markerStartNumber ?: 1
        var item = list.firstChild
        while (item != null) {
            if (item is ListItem) {
                val task = parsed.taskMarkers[item]
                val marker = when {
                    task != null -> null // task rows draw a glyph marker instead
                    ordered -> "$index."
                    else -> null // bullet rows draw a disc
                }
                MarkdownListItem(item, marker, parsed, task = task)
                index += 1
            }
            item = item.next
        }
    }
}

@Composable
private fun MarkdownListItem(item: ListItem, marker: String?, parsed: ParsedMarkdown, task: Boolean? = null) {
    Row {
        // web: `pl-6` puts the text 24px in; the outside marker (hint
        // colored) ends 12px short of it. Both kinds of marker keep the
        // text on that line, measured on the web's reference page.
        if (task != null) {
            // OEM emoji fonts colorize U+2610/U+2611, so task checkboxes draw
            // as stroke glyphs instead of text markers.
            Icon(
                imageVector = if (task) HapiSquareCheckGlyph else HapiSquareGlyph,
                contentDescription = null,
                modifier = Modifier
                    .width(ListIndent)
                    .padding(end = 6.dp)
                    .size(14.dp),
                tint = MaterialTheme.hapi.hint,
            )
        } else if (marker != null) {
            // A wide marker ("10.") grows leftward, as an outside one does,
            // instead of wrapping inside the slot.
            Box(Modifier.width(ListIndent)) {
                Text(
                    text = marker,
                    style = LocalTextStyle.current,
                    color = MaterialTheme.hapi.hint,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .wrapContentWidth(unbounded = true, align = Alignment.Start)
                        .padding(end = NumberGap),
                )
            }
        } else {
            // web `list-disc`: a disc a third of an em across, its center a
            // third of an em above the baseline. Drawn on an invisible glyph
            // of the text's own style: the device font's bullet is smaller,
            // and this way the disc follows whatever baseline the text gets.
            val hint = MaterialTheme.hapi.hint
            val style = LocalTextStyle.current
            var line by remember(style) { mutableStateOf<DiscLine?>(null) }
            Text(
                text = "0",
                style = style,
                color = Color.Transparent,
                maxLines = 1,
                softWrap = false,
                onTextLayout = { result ->
                    line = DiscLine(
                        baseline = result.firstBaseline,
                        em = with(result.layoutInput.density) { if (style.fontSize.isSp) style.fontSize.toPx() else 15f },
                    )
                },
                modifier = Modifier
                    .width(ListIndent)
                    .drawBehind {
                        val (baseline, em) = line ?: return@drawBehind
                        drawCircle(
                            color = hint,
                            radius = em * 0.165f,
                            center = Offset(MarkerGap.toPx() - DiscEmRadius * em, baseline - DiscEmLift * em),
                        )
                    },
            )
        }
        Column {
            MarkdownBlockChildren(item, parsed, inListItem = true)
        }
    }
}

/** Web `pl-6` on `ul` / `ol`: where a list item's text starts, at every level. */
private val ListIndent = 24.dp

/** Web: a bullet's right edge sits this far from the item's text. */
private val MarkerGap = 12.dp

/** Web: a number's right edge sits this far from the item's text (measured: "1." ends at 35, the text starts at 40). */
private val NumberGap = 5.dp

/** The first line of an invisible text, as laid out: where its baseline is, in px, and its em. */
private data class DiscLine(val baseline: Float, val em: Float)

/** Web `list-disc`, measured on the 15px face: a 5px disc… */
private const val DiscEmRadius = 0.165f

/** …whose center is 4.9px above the baseline. */
private const val DiscEmLift = 0.327f

@Composable
private fun HtmlBlockFallback(literal: String) {
    Text(
        text = literal.trimEnd('\n'),
        style = LocalTextStyle.current.copy(
            fontFamily = FontFamily.Monospace,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        ),
        color = MaterialTheme.hapi.hint,
    )
}

// ── Table rendering ──────────────────────────────────────────────────────────

private class TableRowModel(val isHeader: Boolean, val cells: List<TableCell>)

@Composable
private fun MarkdownTable(table: TableBlock, parsed: ParsedMarkdown) {
    val colors = MaterialTheme.hapi
    val rows = remember(table) { collectTableRows(table) }
    if (rows.isEmpty()) return
    val columnCount = rows.maxOf { it.cells.size }

    // web: `my-3 rounded-xl bg-[var(--app-md-table-bg)]`, filling the message width.
    // The container's width is read outside the scroller, whose constraints are unbounded.
    // `my-3` is the caller's (the margins around blocks).
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val fillWidth = maxWidth
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(colors.tableBackground)
                .horizontalScroll(rememberScrollState()),
        ) {
            TableGrid(rows, columnCount, colors, parsed, fillWidth = fillWidth)
        }
    }
}

private fun collectTableRows(table: TableBlock): List<TableRowModel> {
    val rows = mutableListOf<TableRowModel>()
    var section = table.firstChild
    while (section != null) {
        val isHeader = section is TableHead
        var row = section.firstChild
        while (row != null) {
            if (row is TableRow) {
                val cells = mutableListOf<TableCell>()
                var cell = row.firstChild
                while (cell != null) {
                    if (cell is TableCell) cells.add(cell)
                    cell = cell.next
                }
                rows.add(TableRowModel(isHeader, cells))
            }
            row = row.next
        }
        section = section.next
    }
    return rows
}

/**
 * Content-sized grid: column widths come from the widest cell (capped so long
 * prose wraps), row backgrounds/dividers are dedicated measurables sized after
 * the cells, placed behind them. The whole grid lives in a horizontal scroller.
 */
@Composable
private fun TableGrid(
    rows: List<TableRowModel>,
    columnCount: Int,
    colors: HapiExtendedColors,
    parsed: ParsedMarkdown,
    fillWidth: Dp,
) {
    // web cells: `px-3 py-2 text-sm` (the header row semibold).
    val cellStyle = LocalTextStyle.current.copy(fontSize = 14.sp, lineHeight = 20.sp)
    Layout(
        content = {
            rows.forEachIndexed { r, row ->
                Box(
                    Modifier
                        .layoutId("bg:$r")
                        .background(if (row.isHeader) colors.tableHeaderBackground else colors.tableBackground),
                )
                row.cells.forEachIndexed { c, cell ->
                    val alignment = cell.alignment
                    Box(
                        modifier = Modifier
                            .layoutId("cell:$r:$c")
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        contentAlignment = when (alignment) {
                            TableCell.Alignment.CENTER -> Alignment.TopCenter
                            TableCell.Alignment.RIGHT -> Alignment.TopEnd
                            else -> Alignment.TopStart
                        },
                    ) {
                        MarkdownInlineText(
                            cell,
                            parsed,
                            style = if (row.isHeader) cellStyle.copy(fontWeight = FontWeight.SemiBold) else cellStyle,
                            textAlign = when (alignment) {
                                TableCell.Alignment.CENTER -> TextAlign.Center
                                TableCell.Alignment.RIGHT -> TextAlign.End
                                else -> TextAlign.Start
                            },
                        )
                    }
                }
            }
        },
    ) { measurables, _ ->
        val cellCap = 320.dp.roundToPx()
        val cells = Array(rows.size) { arrayOfNulls<Measurable>(columnCount) }
        val backgrounds = arrayOfNulls<Measurable>(rows.size)
        for (measurable in measurables) {
            val id = measurable.layoutId as String
            val parts = id.split(':')
            when (parts[0]) {
                "bg" -> backgrounds[parts[1].toInt()] = measurable
                "cell" -> cells[parts[1].toInt()][parts[2].toInt()] = measurable
            }
        }

        val columnWidths = IntArray(columnCount)
        for (r in rows.indices) {
            for (c in 0 until columnCount) {
                val cell = cells[r][c] ?: continue
                val intrinsic = cell.maxIntrinsicWidth(Constraints.Infinity)
                columnWidths[c] = maxOf(columnWidths[c], minOf(intrinsic, cellCap))
            }
        }
        var tableWidth = columnWidths.sum()
        // A table narrower than its container stretches to fill it, as a web
        // table does: every column keeps its share of the width.
        val fillWidthPx = fillWidth.roundToPx()
        if (tableWidth in 1 until fillWidthPx) {
            val scale = fillWidthPx.toFloat() / tableWidth
            for (c in 0 until columnCount) columnWidths[c] = (columnWidths[c] * scale).toInt()
            tableWidth = fillWidthPx
        }

        val placeables = Array(rows.size) { arrayOfNulls<Placeable>(columnCount) }
        val rowHeights = IntArray(rows.size)
        for (r in rows.indices) {
            for (c in 0 until columnCount) {
                val cell = cells[r][c] ?: continue
                val placeable = cell.measure(
                    Constraints(minWidth = columnWidths[c], maxWidth = columnWidths[c]),
                )
                placeables[r][c] = placeable
                rowHeights[r] = maxOf(rowHeights[r], placeable.height)
            }
        }
        val backgroundPlaceables = Array(rows.size) { r ->
            backgrounds[r]?.measure(Constraints.fixed(tableWidth, rowHeights[r]))
        }

        val tableHeight = rowHeights.sum()
        layout(tableWidth, tableHeight) {
            var y = 0
            for (r in rows.indices) {
                backgroundPlaceables[r]?.place(0, y)
                var x = 0
                for (c in 0 until columnCount) {
                    placeables[r][c]?.place(x, y)
                    x += columnWidths[c]
                }
                y += rowHeights[r]
            }
        }
    }
}

// ── Inline rendering ─────────────────────────────────────────────────────────

/**
 * A paragraph, heading or cell as one text. Code runs carry the web's box
 * (`.aui-md-code`): 0.38em of padding on either side of the text — two
 * placeholders wide exactly that — and, once the lines are laid out, a
 * rounded fill drawn behind the run, per line.
 */
@Composable
private fun MarkdownInlineText(
    parent: Node,
    parsed: ParsedMarkdown,
    style: TextStyle = LocalTextStyle.current,
    textAlign: TextAlign? = null,
    modifier: Modifier = Modifier,
) {
    val handler = LocalMarkdownLinkHandler.current
    val colors = MaterialTheme.hapi
    val media = LocalChatMedia.current
    val resolvedStyle = if (textAlign != null) style.copy(textAlign = textAlign) else style
    val (annotated, ctx) = remember(parent, colors, handler, media) {
        val context = InlineContext(colors, handler, media, parsed.imageOrdinals)
        buildAnnotatedString { appendInlineChildren(parent, context, insideLink = false) } to context
    }
    // A search jump's word (web `HappyThread`'s match highlight): painted onto
    // the text this node draws, never onto a run the code renderer owns —
    // those are the runs in [InlineContext.codeRuns], whose spans this string
    // cannot carry. A message whose only hit is inside code therefore paints
    // nothing here, and the located card's own outline stands for it.
    val searchTarget = LocalSearchMatch.current
    val searchColors = MaterialTheme.hapiTokens
    val highlighted = remember(annotated, searchTarget, ctx.codeRuns, searchColors) {
        searchTarget?.takeIf { it.active }?.let { target ->
            highlightSearchMatches(
                source = annotated,
                query = target.query,
                excluded = ctx.codeRuns,
                background = searchColors.searchMatchBg,
                foreground = searchColors.searchMatchFg,
            )
        }
    }
    val shown = highlighted?.text ?: annotated
    val anchor = LocalSearchWordAnchor.current
    var textCoordinates by remember(annotated) { mutableStateOf<LayoutCoordinates?>(null) }
    val density = LocalDensity.current
    val fontSize = resolvedStyle.fontSize
    val codePads = remember(ctx, fontSize, density) { codePadContent(ctx, fontSize, density) }
    var codeBoxes by remember(annotated) { mutableStateOf(emptyList<CodeBox>()) }
    val boxes = codeBoxes
    val emPx = with(density) { if (fontSize.isSp) fontSize.toPx() else 15.dp.toPx() }
    val drawCodeBoxes = Modifier.drawBehind {
        boxes.forEach { box ->
            drawRoundRect(
                color = colors.inlineCodeBackground,
                topLeft = Offset(box.left, box.top),
                size = Size(box.width, box.height),
                cornerRadius = CornerRadius(CodeRadius.toPx()),
            )
        }
    }
    val laidOut: (TextLayoutResult) -> Unit = { result ->
        codeBoxes = ctx.codeRuns.flatMap { run -> codeBoxes(result, run, emPx) }
        // Where the painted word sits, in root coordinates: what the transcript
        // scrolls into view (`LocalSearchWordAnchor`).
        val first = highlighted?.first
        val coordinates = textCoordinates
        if (anchor != null && first != null && coordinates != null && coordinates.isAttached) {
            anchor(coordinates.positionInRoot().y + result.getBoundingBox(first.first).top)
        }
    }
    // The caller's modifier carries what the block is (a heading), the drawn boxes its look.
    val textModifier = modifier
        .then(drawCodeBoxes)
        .then(if (anchor == null) Modifier else Modifier.onGloballyPositioned { textCoordinates = it })
    if (ctx.images.isEmpty()) {
        Text(
            text = shown,
            style = resolvedStyle,
            inlineContent = codePads,
            onTextLayout = laidOut,
            modifier = textModifier,
        )
        return
    }
    // Inline image placeholders adapt to the measured column width (web
    // `max-w-full`); the subcompose only exists for image-bearing spans. The
    // shapes are read once, when the placeholders are built: a picture this
    // process already decoded reserves its own aspect, everything else the 3:4
    // default, and the boxes never move under the reader afterwards.
    val imageAspects = LocalMarkdownImageAspects.current
    BoxWithConstraints {
        val imageContent = remember(ctx.images, maxWidth, density, media) {
            markdownImageInlineContent(ctx.images, maxWidth, density, media, imageAspects)
        }
        Text(
            text = shown,
            style = resolvedStyle,
            inlineContent = codePads + imageContent,
            onTextLayout = laidOut,
            modifier = textModifier,
        )
    }
}

/** Web `px-[0.38em]` around a code run's text: a placeholder of that width on either side. */
private fun codePadContent(ctx: InlineContext, fontSize: TextUnit, density: Density): Map<String, InlineTextContent> {
    if (ctx.codeRuns.isEmpty()) return emptyMap()
    val width = with(density) { (if (fontSize.isSp) fontSize.toPx() else 15.dp.toPx()) * CODE_PAD_EM }.let { px ->
        with(density) { px.toSp() }
    }
    // Nothing to compose inside it: the placeholder is only the room the padding takes.
    val pad = InlineTextContent(
        Placeholder(width = width, height = 0.sp, placeholderVerticalAlign = PlaceholderVerticalAlign.TextTop),
    ) { }
    return mapOf(CODE_PAD_ID to pad)
}

/** A code run's box on one line of text, in the text's own coordinates. */
private data class CodeBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/** Measured on the web at the 15px chat size: the box runs 14.8px above its line's baseline and 5.9px under it. */
private const val CODE_BOX_ABOVE = 0.987f
private const val CODE_BOX_BELOW = 0.393f

/** `px-[0.38em]`. */
private const val CODE_PAD_EM = 0.38f

/** `rounded-md`. */
private val CodeRadius = 6.dp

private const val CODE_PAD_ID = "hapi-md-code-pad"
private const val CODE_PAD_TEXT = "\uFFFC"

private fun codeBoxes(result: TextLayoutResult, run: IntRange, emPx: Float): List<CodeBox> {
    val first = result.getLineForOffset(run.first)
    val last = result.getLineForOffset(maxOf(run.last - 1, run.first))
    return (first..last).map { line ->
        val baseline = result.getLineBaseline(line)
        val left = if (line == first) result.getBoundingBox(run.first).left else result.getLineLeft(line)
        val right = if (line == last) result.getBoundingBox(run.last - 1).right else result.getLineRight(line)
        CodeBox(left, baseline - emPx * CODE_BOX_ABOVE, right, baseline + emPx * CODE_BOX_BELOW)
    }
}

/** The web's code box: the run between its two pads, recorded to be drawn once laid out. */
private fun AnnotatedString.Builder.appendCodeRun(ctx: InlineContext, content: AnnotatedString.Builder.() -> Unit) {
    val start = length
    appendInlineContent(CODE_PAD_ID, CODE_PAD_TEXT)
    content()
    appendInlineContent(CODE_PAD_ID, CODE_PAD_TEXT)
    ctx.codeRuns += start until length
}

private class InlineContext(
    val colors: HapiExtendedColors,
    val handler: MarkdownLinkHandler,
    val media: ChatMedia,
    /** Document-order ordinal per image node ([ParsedMarkdown.imageOrdinals]). */
    val imageOrdinals: Map<Node, Int> = emptyMap(),
) {
    /** Inline image specs in document order (ordinal = placeholder key suffix). */
    val images: MutableList<MarkdownInlineImageSpec> = mutableListOf()

    /** Counts every Image node seen here, whether it renders or degrades (stable fallback ids). */
    var imageOrdinal: Int = 0
        private set

    fun nextImageOrdinal(): Int = imageOrdinal++

    /** The image's handle: the document-wide ordinal, else this run's own count. */
    fun ordinalOf(node: Node): Int = imageOrdinals[node] ?: nextImageOrdinal()

    val linkStyles = TextLinkStyles(
        style = SpanStyle(
            color = colors.link,
            fontWeight = FontWeight.Medium,
            textDecoration = TextDecoration.Underline,
        ),
    )
    // Web `.aui-md-code`: monospace at 0.88em in the code foreground; its
    // background is the box drawn around the run ([appendCodeRun]).
    val codeSpanStyle = SpanStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 0.88.em,
        color = colors.inlineCodeForeground,
    )

    /** The runs drawn as code boxes: [start, end) in the built string, their two pads included. */
    val codeRuns = mutableListOf<IntRange>()
}

private fun AnnotatedString.Builder.appendInlineChildren(
    parent: Node,
    ctx: InlineContext,
    insideLink: Boolean,
) {
    var node = parent.firstChild
    while (node != null) {
        appendInlineNode(node, ctx, insideLink)
        node = node.next
    }
}

private fun AnnotatedString.Builder.appendInlineNode(node: Node, ctx: InlineContext, insideLink: Boolean) {
    when (node) {
        is MdText -> {
            val literal = node.literal.orEmpty()
            if (insideLink) append(literal) else appendTextWithFilePaths(literal, ctx)
        }
        // Soft breaks collapse to spaces on the assistant surface (web parity;
        // user prompts get a breaks-preserving variant later).
        is SoftLineBreak -> append(' ')
        is HardLineBreak -> append('\n')
        is Emphasis -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
            appendInlineChildren(node, ctx, insideLink)
        }
        is StrongEmphasis -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
            appendInlineChildren(node, ctx, insideLink)
        }
        is Strikethrough -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
            appendInlineChildren(node, ctx, insideLink)
        }
        is Code -> appendInlineCode(node.literal.orEmpty(), ctx, insideLink)
        is Link -> if (insideLink) appendInlineChildren(node, ctx, true) else appendLink(node, ctx)
        is Image -> appendImage(node, ctx)
        is HtmlInline -> append(node.literal.orEmpty())
        is MathInlineNode -> appendMathLiteral(node.latex, ctx)
        is MathBlockNode -> appendMathLiteral(node.latex, ctx)
        else -> appendInlineChildren(node, ctx, insideLink)
    }
}

/**
 * Inline math, declared v1 degradation: an [AnnotatedString] cannot host the
 * KaTeX WebView inline, so `\(...\)` and mid-paragraph `$$...$$` render as the
 * raw TeX in the code-span style (readable, copyable, clearly math). Block
 * math gets the full KaTeX treatment via [KaTeXMathBlock]; this branch only
 * fires for inline occurrences and for display nodes that could not be hoisted
 * out of their paragraph.
 */
private fun AnnotatedString.Builder.appendMathLiteral(latex: String, ctx: InlineContext) {
    appendCodeRun(ctx) { withStyle(ctx.codeSpanStyle) { append(latex) } }
}

/**
 * Plain prose: autolink workspace file citations and bare session citations
 * (web plugin order: session links before file links — both detectors are
 * disjoint by construction, session ids exclude dots while file paths require
 * a dotted allowlisted extension).
 */
private fun AnnotatedString.Builder.appendTextWithFilePaths(literal: String, ctx: InlineContext) {
    val fileLinks = MarkdownTransforms.detectFilePathLinks(literal)
    val citations = SessionPathLinks.detectBareSessionCitations(literal)
    if (fileLinks.isEmpty() && citations.isEmpty()) {
        append(literal)
        return
    }
    var fileIdx = 0
    var citationIdx = 0
    var cursor = 0
    while (fileIdx < fileLinks.size || citationIdx < citations.size) {
        val nextFile = fileLinks.getOrNull(fileIdx)
        val nextCitation = citations.getOrNull(citationIdx)
        // Merge by start index; a defensive overlap keeps every character
        // (only the in-between text is skipped).
        val useFile = nextCitation == null || (nextFile != null && nextFile.range.first < nextCitation.range.first)
        if (useFile && nextFile != null) {
            fileIdx += 1
            if (nextFile.range.first > cursor) append(literal.substring(cursor, nextFile.range.first))
            appendFilePathLink(nextFile.display, nextFile.path, nextFile.line, ctx, monospace = false)
            cursor = nextFile.range.last + 1
        } else if (nextCitation != null) {
            citationIdx += 1
            if (nextCitation.range.first > cursor) append(literal.substring(cursor, nextCitation.range.first))
            appendSessionLink(nextCitation.sessionId, nextCitation.display, ctx)
            cursor = nextCitation.range.last + 1
        } else {
            break
        }
    }
    if (cursor < literal.length) append(literal.substring(cursor))
}

private fun AnnotatedString.Builder.appendFilePathLink(
    display: String,
    path: String,
    line: Int?,
    ctx: InlineContext,
    monospace: Boolean,
) {
    val listener = LinkInteractionListener { ctx.handler.onFilePath(path, line) }
    if (monospace) {
        // A path in backticks keeps the web's code box around the linked text.
        appendCodeRun(ctx) {
            withLink(LinkAnnotation.Clickable("hapi-file:$path", ctx.linkStyles, listener)) {
                withStyle(ctx.codeSpanStyle.copy(color = ctx.colors.link)) { append(display) }
            }
        }
    } else {
        withLink(LinkAnnotation.Clickable("hapi-file:$path", ctx.linkStyles, listener)) { append(display) }
    }
}

/** A `/sessions/<id>` citation: ordinary link text opening that session's chat. */
private fun AnnotatedString.Builder.appendSessionLink(sessionId: String, display: String, ctx: InlineContext) {
    val listener = LinkInteractionListener { ctx.handler.onSessionReference(sessionId) }
    withLink(LinkAnnotation.Clickable("hapi-session:$sessionId", ctx.linkStyles, listener)) {
        append(display)
    }
}

/** Inline code: whole-value file paths become links, everything else is a code span. */
private fun AnnotatedString.Builder.appendInlineCode(literal: String, ctx: InlineContext, insideLink: Boolean) {
    val whole = if (insideLink) null else MarkdownTransforms.matchWholeFilePath(literal)
    if (whole != null) {
        appendFilePathLink(whole.display, whole.path, whole.line, ctx, monospace = true)
    } else {
        appendCodeRun(ctx) { withStyle(ctx.codeSpanStyle) { append(literal) } }
    }
}

private fun AnnotatedString.Builder.appendLink(node: Link, ctx: InlineContext) {
    val destination = node.destination.orEmpty()

    // Autolinked URLs (text == destination) may have swallowed trailing CJK
    // punctuation; split it back out as plain text (web parity).
    val onlyChild = node.firstChild
    val isAutolink = onlyChild is MdText && onlyChild.next == null && onlyChild.literal == destination
    if (isAutolink) {
        val split = MarkdownTransforms.stripCjkAutolinkArtifacts(destination)
        appendClassifiedLink(split.url, ctx) { append(split.url) }
        if (split.trailing.isNotEmpty()) append(split.trailing)
        return
    }

    // Explicit [label](relative/file.ext) → session file viewer.
    val filePath = MarkdownTransforms.rewriteExplicitLinkTarget(destination)
    if (filePath != null) {
        val listener = LinkInteractionListener { ctx.handler.onFilePath(filePath, null) }
        withLink(LinkAnnotation.Clickable("hapi-file:$filePath", ctx.linkStyles, listener)) {
            appendInlineChildren(node, ctx, insideLink = true)
        }
        return
    }

    // Explicit [title](/sessions/<id>) → the cited session's chat (web A()
    // order: file first, session second).
    val citedSession = SessionPathLinks.parseSessionPathHref(destination)
    if (citedSession != null) {
        val listener = LinkInteractionListener { ctx.handler.onSessionReference(citedSession) }
        withLink(LinkAnnotation.Clickable("hapi-session:$citedSession", ctx.linkStyles, listener)) {
            appendInlineChildren(node, ctx, insideLink = true)
        }
        return
    }

    appendClassifiedLink(destination, ctx) { appendInlineChildren(node, ctx, insideLink = true) }
}

/**
 * Apply [HrefPolicy]: blocked → inert hint text; a known in-app page → a link
 * that asks the host to navigate there; otherwise clickable via the handler.
 */
private fun AnnotatedString.Builder.appendClassifiedLink(
    url: String,
    ctx: InlineContext,
    content: AnnotatedString.Builder.() -> Unit,
) {
    when (val decision = HrefPolicy.classify(url)) {
        is HrefDecision.Blocked -> withStyle(SpanStyle(color = ctx.colors.hint)) { content() }
        is HrefDecision.Navigate -> {
            // Web `A()`: the router's own path — here the app's route, which the
            // host pushes exactly as a session citation pushes its chat.
            val listener = LinkInteractionListener { ctx.handler.onSpaRoute(decision.target) }
            withLink(LinkAnnotation.Clickable("hapi-spa:${decision.target}", ctx.linkStyles, listener)) { content() }
        }
        else -> {
            val listener = LinkInteractionListener { ctx.handler.onUrl(url, decision) }
            withLink(LinkAnnotation.Clickable("url:$url", ctx.linkStyles, listener)) { content() }
        }
    }
}

/**
 * Inline image: real render via AnnotatedString inlineContent when the src is
 * loadable ([markdownInlineImageSpec]); otherwise the classified-link fallback
 * below. Placeholder ids are unique per span (document order ordinal) and
 * stable across recompositions (same parse + media → same ids).
 *
 * With the chat's workspace reader wired, a relative src naming a workspace
 * image becomes a workspace spec: the placeholder reads that file itself, so a
 * markdown `![](shots/bug.png)` renders even though the hub has no route for
 * the bare path (web `ChatMarkdownImage`).
 */
private fun AnnotatedString.Builder.appendImage(node: Image, ctx: InlineContext) {
    val ordinal = ctx.ordinalOf(node)
    val spec = markdownInlineImageSpec(
        destination = node.destination.orEmpty(),
        alt = imageAltText(node),
        ordinal = ordinal,
        hubMediaUrl = ctx.media.hubMediaUrl,
        hasAuthedLoader = ctx.media.imageLoader != null,
        hasWorkspaceReader = ctx.media.readWorkspaceImageContent != null,
    )
    if (spec == null) {
        appendImageFallback(node, ctx)
        return
    }
    ctx.images += spec
    appendInlineContent(spec.id, spec.alt.ifBlank { INLINE_IMAGE_ALT_FALLBACK })
}

/**
 * Degradation path: destination as a classified link with the alt text as the
 * label. Reached for denied srcs (web strips `data:` etc.), unrenderable
 * schemes, and relative srcs without the authed hub loader (previews, tests).
 */
private fun AnnotatedString.Builder.appendImageFallback(node: Image, ctx: InlineContext) {
    val destination = node.destination.orEmpty()
    appendClassifiedLink(destination, ctx) {
        if (node.firstChild != null) appendInlineChildren(node, ctx, insideLink = true) else append(destination)
    }
}
