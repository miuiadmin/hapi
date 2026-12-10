package app.hapi.companion.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hapi.companion.R
import app.hapi.companion.ui.markdown.CodeWrapState
import app.hapi.companion.ui.markdown.LocalCodeWrap
import app.hapi.companion.ui.theme.HapiExtendedColors
import app.hapi.companion.ui.theme.HapiTypography
import app.hapi.companion.ui.theme.hapi
import app.hapi.protocol.git.DiffChangeKind
import app.hapi.protocol.git.DiffFile
import app.hapi.protocol.git.DiffLineKind

/** Row count above which an embedded [DiffView] virtualizes its rows inside a bounded [LazyColumn]. */
private const val DIFF_LAZY_ROW_THRESHOLD = 60

/** Max viewport height for a virtualized embedded [DiffView] (inside Chat's outer `LazyColumn`). */
private val DIFF_EMBEDDED_MAX_HEIGHT = 560.dp

/** Horizontal padding inside each diff row (10dp start + 10dp end + small rounding buffer). */
private val DIFF_ROW_HORIZONTAL_PADDING = 28.dp

/**
 * Renders one parsed [DiffFile] (`app.hapi.protocol.git.UnifiedDiffParser`):
 * header with path + add/remove badges + the global wrap toggle, hunk
 * headers, +/- tinted rows with dual line-number gutters. Starts compact
 * ([compact]) and expands in place beyond [compactLineLimit] rows.
 *
 * Like web `DiffView.tsx`, the body follows the global code-wrap switch
 * ([LocalCodeWrap]): off — horizontal scroll with one `Text` per row whose
 * shared content width is pre-computed from monospace glyph advance (avoiding
 * `IntrinsicSize.Max`'s double full-pass measurement); on — each row splits
 * into a fixed gutter cell plus a soft-wrapping code cell. Large expanded diffs
 * virtualize via [LazyColumn].
 */
@Composable
fun DiffView(
    file: DiffFile,
    modifier: Modifier = Modifier,
    compact: Boolean = true,
    compactLineLimit: Int = 12,
) {
    val colors = MaterialTheme.hapi
    val codeWrap = LocalCodeWrap.current
    var expanded by rememberSaveable(file.displayPath, file.hunks.size) { mutableStateOf(!compact) }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(colors.codeBackground),
    ) {
        DiffHeader(file, colors, codeWrap)

        if (file.isBinary) {
            Text(
                text = stringResource(R.string.diff_binary_file),
                fontSize = 14.sp,
                color = colors.hint,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            )
            return@Column
        }
        if (file.hunks.isEmpty()) return@Column

        val rows = remember(file, colors) { buildDiffRows(file, colors) }
        val visible = if (expanded) rows else rows.take(compactLineLimit)
        val hidden = rows.size - visible.size

        if (codeWrap.wrap) {
            if (visible.size > DIFF_LAZY_ROW_THRESHOLD) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = DIFF_EMBEDDED_MAX_HEIGHT),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    itemsIndexed(visible, key = { index, _ -> index }) { _, row ->
                        WrappedDiffRow(row)
                    }
                }
            } else {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    for (row in visible) {
                        WrappedDiffRow(row)
                    }
                }
            }
        } else {
            val charWidthDp = rememberMonoCharWidthDp()
            val maxChars = remember(visible) { visible.maxOfOrNull { it.combinedLength } ?: 0 }
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val contentWidth = maxOf(maxWidth, charWidthDp * maxChars + DIFF_ROW_HORIZONTAL_PADDING)
                val hScroll = rememberScrollState()
                if (visible.size > DIFF_LAZY_ROW_THRESHOLD) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = DIFF_EMBEDDED_MAX_HEIGHT)
                            .horizontalScroll(hScroll),
                    ) {
                        LazyColumn(
                            modifier = Modifier
                                .width(contentWidth)
                                .heightIn(max = DIFF_EMBEDDED_MAX_HEIGHT),
                            contentPadding = PaddingValues(vertical = 4.dp),
                        ) {
                            itemsIndexed(visible, key = { index, _ -> index }) { _, row ->
                                UnwrappedDiffRow(row)
                            }
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(hScroll),
                    ) {
                        Column(
                            modifier = Modifier
                                .width(contentWidth)
                                .padding(vertical = 4.dp),
                        ) {
                            for (row in visible) {
                                UnwrappedDiffRow(row)
                            }
                        }
                    }
                }
            }
        }

        if (hidden > 0 || (expanded && rows.size > compactLineLimit)) {
            Text(
                text = if (hidden > 0) {
                    stringResource(R.string.diff_show_more, hidden)
                } else {
                    stringResource(R.string.diff_collapse)
                },
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

/**
 * Full-screen virtualized diff viewer for [app.hapi.companion.feature.files.FileViewerScreen].
 * Renders all [files] inside a single viewport-sized [LazyColumn] with zero
 * `IntrinsicSize.Max` measurement passes.
 *
 * [listState] is the caller's own (web `file.tsx` restores the page's scroller
 * from `sessionStorage` once the diff has parsed): the diff body is a list like
 * the source view's, so it keeps a place of its own. Null keeps the list
 * stateless, for a diff drawn as a specimen.
 */
@Composable
internal fun VirtualizedDiffList(
    files: List<DiffFile>,
    modifier: Modifier = Modifier,
    listState: LazyListState? = null,
) {
    val colors = MaterialTheme.hapi
    val codeWrap = LocalCodeWrap.current
    // Both branches below are one list: the state is called unconditionally so
    // the wrap switch moves the rows, not the reader's place.
    val fallbackListState = rememberLazyListState()
    val state = listState ?: fallbackListState
    val items = remember(files, colors) {
        buildList<DiffListEntry> {
            for ((fileIndex, file) in files.withIndex()) {
                add(DiffListEntry.Header(fileIndex, file))
                if (file.isBinary) {
                    add(DiffListEntry.BinaryNotice(fileIndex))
                } else if (file.hunks.isNotEmpty()) {
                    for ((rowIndex, row) in buildDiffRows(file, colors).withIndex()) {
                        add(DiffListEntry.Line(fileIndex, rowIndex, row))
                    }
                }
            }
        }
    }

    if (codeWrap.wrap) {
        LazyColumn(
            state = state,
            modifier = modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.codeBackground),
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            itemsIndexed(items, key = { _, entry -> entry.key }) { _, entry ->
                when (entry) {
                    is DiffListEntry.Header -> DiffHeader(entry.file, colors, codeWrap)
                    is DiffListEntry.BinaryNotice -> Text(
                        text = stringResource(R.string.diff_binary_file),
                        fontSize = 14.sp,
                        color = colors.hint,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                    is DiffListEntry.Line -> WrappedDiffRow(entry.row)
                }
            }
        }
    } else {
        val charWidthDp = rememberMonoCharWidthDp()
        val maxChars = remember(items) {
            items.maxOfOrNull { entry ->
                (entry as? DiffListEntry.Line)?.row?.combinedLength ?: 0
            } ?: 0
        }
        val hScroll = rememberScrollState()
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.codeBackground),
        ) {
            val contentWidth = maxOf(maxWidth, charWidthDp * maxChars + DIFF_ROW_HORIZONTAL_PADDING)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .horizontalScroll(hScroll),
            ) {
                LazyColumn(
                    state = state,
                    modifier = Modifier
                        .width(contentWidth)
                        .fillMaxHeight(),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    itemsIndexed(items, key = { _, entry -> entry.key }) { _, entry ->
                        when (entry) {
                            is DiffListEntry.Header -> DiffHeader(entry.file, colors, codeWrap)
                            is DiffListEntry.BinaryNotice -> Text(
                                text = stringResource(R.string.diff_binary_file),
                                fontSize = 14.sp,
                                color = colors.hint,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                            is DiffListEntry.Line -> UnwrappedDiffRow(entry.row)
                        }
                    }
                }
            }
        }
    }
}

private sealed interface DiffListEntry {
    val key: String

    data class Header(val fileIndex: Int, val file: DiffFile) : DiffListEntry {
        override val key: String = "h:$fileIndex"
    }

    data class BinaryNotice(val fileIndex: Int) : DiffListEntry {
        override val key: String = "b:$fileIndex"
    }

    data class Line(val fileIndex: Int, val rowIndex: Int, val row: DiffRow) : DiffListEntry {
        override val key: String = "r:$fileIndex:$rowIndex"
    }
}

@Composable
private fun WrappedDiffRow(row: DiffRow) {
    if (row.isHunkHeader) {
        Text(
            text = row.body,
            fontFamily = FontFamily.Monospace,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            softWrap = true,
            modifier = Modifier
                .fillMaxWidth()
                .background(row.background)
                .padding(horizontal = 10.dp),
        )
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(row.background)
                .padding(horizontal = 10.dp),
        ) {
            Text(
                text = row.gutter,
                fontFamily = FontFamily.Monospace,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                softWrap = false,
                maxLines = 1,
            )
            Text(
                text = row.body,
                fontFamily = FontFamily.Monospace,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                softWrap = true,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun UnwrappedDiffRow(row: DiffRow) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(row.background),
    ) {
        Text(
            text = row.combined,
            fontFamily = HapiTypography.monoFamily,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            softWrap = false,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp),
        )
    }
}

/** Single-call monospace glyph advance measurement to size horizontal scroll containers without `IntrinsicSize.Max`. */
@Composable
private fun rememberMonoCharWidthDp(): Dp {
    val density = LocalDensity.current
    val fonts = LocalFontFamilyResolver.current
    val measurer = rememberTextMeasurer()
    return remember(density, fonts, measurer) {
        val style = TextStyle(fontFamily = HapiTypography.monoFamily, fontSize = 14.sp, lineHeight = 20.sp)
        val widthPx = measurer.measure(
            text = AnnotatedString("0".repeat(10)),
            style = style,
            softWrap = false,
            density = density,
            fontFamilyResolver = fonts,
        ).size.width
        with(density) { (widthPx / 10f).toDp() }
    }
}

@Composable
private fun DiffHeader(file: DiffFile, colors: HapiExtendedColors, codeWrap: CodeWrapState) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.codeHeaderBackground)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val title = when {
            file.changeKind == DiffChangeKind.RENAME || file.changeKind == DiffChangeKind.COPY ->
                "${file.oldPath ?: "?"} → ${file.newPath ?: "?"}"
            else -> file.displayPath
        }
        Text(
            text = title,
            fontFamily = HapiTypography.monoFamily,
            fontSize = 11.sp,
            letterSpacing = 0.5.sp,
            color = colors.codeHeaderForeground,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
            modifier = Modifier.weight(1f),
        )
        val kindLabel = when (file.changeKind) {
            DiffChangeKind.ADD -> "new"
            DiffChangeKind.DELETE -> "deleted"
            DiffChangeKind.RENAME -> "renamed"
            DiffChangeKind.COPY -> "copied"
            DiffChangeKind.MODIFY -> null
        }
        if (kindLabel != null) {
            Text(
                text = kindLabel,
                fontSize = 10.sp,
                color = colors.hint,
            )
        }
        DiffStatBadge(added = true, value = file.additions, colors = colors)
        DiffStatBadge(added = false, value = file.deletions, colors = colors)
        // Web `DiffWrapToggle` twin: same global switch as the CodeBlock
        // header, offered wherever a diff renders.
        IconButton(
            onClick = { codeWrap.onToggle(!codeWrap.wrap) },
            modifier = Modifier.size(48.dp),
        ) {
            // web `WrapIcon`, 18px.
            Icon(
                imageVector = HapiIcons.Wrap,
                contentDescription = stringResource(if (codeWrap.wrap) R.string.code_wrap_disable else R.string.code_wrap_enable),
                Modifier.size(18.dp),
                // Active state reads as on-surface; idle matches the label.
                tint = if (codeWrap.wrap) MaterialTheme.colorScheme.onSurface else colors.codeHeaderForeground,
            )
        }
    }
}

@Composable
private fun DiffStatBadge(added: Boolean, value: Int, colors: HapiExtendedColors) {
    Text(
        text = (if (added) "+" else "-") + value,
        fontSize = 10.sp,
        fontWeight = FontWeight.Medium,
        color = if (added) colors.diffAddText else colors.diffRemoveText,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (added) colors.diffAddBackground else colors.diffRemoveBackground)
            .padding(horizontal = 7.dp, vertical = 1.dp),
    )
}

internal class DiffRow(
    val gutter: AnnotatedString,
    val body: AnnotatedString,
    val combined: AnnotatedString,
    val combinedLength: Int,
    val isHunkHeader: Boolean,
    val background: Color,
)

private fun buildDiffRows(file: DiffFile, colors: HapiExtendedColors): List<DiffRow> {
    val gutterStyle = SpanStyle(color = colors.hint.copy(alpha = 0.8f))

    val rows = mutableListOf<DiffRow>()
    for (text in DiffRowSplitter.rows(file)) {
        if (text.isHunkHeader) {
            val body = buildAnnotatedString {
                withStyle(SpanStyle(color = colors.hint)) { append(text.body) }
            }
            rows += DiffRow(
                gutter = AnnotatedString(""),
                body = body,
                combined = body,
                combinedLength = text.body.length,
                isHunkHeader = true,
                background = colors.diffHunkBackground,
            )
        } else {
            val (background, textColor) = when (text.kind) {
                DiffLineKind.ADD -> colors.diffAddBackground to colors.diffAddText
                DiffLineKind.REMOVE -> colors.diffRemoveBackground to colors.diffRemoveText
                DiffLineKind.CONTEXT, null -> Color.Transparent to colors.inlineCodeForeground
            }
            val gutter = buildAnnotatedString { withStyle(gutterStyle) { append(text.gutter) } }
            val body = buildAnnotatedString {
                withStyle(SpanStyle(color = textColor)) { append(text.body) }
            }
            rows += DiffRow(
                gutter = gutter,
                body = body,
                combined = gutter + body,
                combinedLength = text.gutter.length + text.body.length,
                isHunkHeader = false,
                background = background,
            )
        }
    }
    return rows
}
