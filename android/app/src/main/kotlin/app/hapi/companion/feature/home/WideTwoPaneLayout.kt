package app.hapi.companion.feature.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hapi.companion.R
import app.hapi.companion.Routes
import app.hapi.companion.feature.directorybrowser.RemoteDirectoryPath
import app.hapi.companion.ui.components.HapiButton
import app.hapi.companion.ui.components.HapiButtonVariant
import app.hapi.companion.ui.components.HapiIcons
import app.hapi.companion.ui.components.Text
import app.hapi.companion.ui.theme.hapi
import app.hapi.companion.ui.theme.hapiTokens
import app.hapi.protocol.wire.Machine

const val WIDE_WORKSPACE_MIN_WIDTH_DP = 840
const val WIDE_FILES_PANEL_MIN_WIDTH_DP = 1200

fun isWideWorkspace(screenWidthDp: Int): Boolean = screenWidthDp >= WIDE_WORKSPACE_MIN_WIDTH_DP

fun isWideFilesPanelAvailable(screenWidthDp: Int): Boolean = screenWidthDp >= WIDE_FILES_PANEL_MIN_WIDTH_DP

fun wideSidebarWidth(screenWidthDp: Int): Dp = if (screenWidthDp >= 1200) 360.dp else 320.dp

fun wideFilesPanelWidth(screenWidthDp: Int): Dp = if (screenWidthDp >= 1440) 420.dp else 360.dp

// ------------------------------------------------------- pane resizing --

/**
 * The rails' draggable range: the web's own numbers (`useSidebarResize.ts`
 * `SESSION_SIDEBAR_OPTIONS` 280–600, `SessionFilesPanel.tsx`
 * `SESSION_FILES_PANEL_RESIZE` 320–900). The two fixed pairs above stay the
 * default — a width the finger never touched is still the breakpoint's pair.
 */
const val WIDE_SIDEBAR_RESIZE_MIN_DP = 280
const val WIDE_SIDEBAR_RESIZE_MAX_DP = 600
const val WIDE_FILES_PANEL_RESIZE_MIN_DP = 320
const val WIDE_FILES_PANEL_RESIZE_MAX_DP = 900

/**
 * What the routed page keeps when both rails are wide: the rails give way
 * before the page does (web keeps the middle pane `min-w-0` and caps the rails
 * against the viewport in `index.css`). The rails' own minimums are hard — at
 * the 840dp breakpoint they still win, and the page takes what is left.
 */
const val WIDE_PANE_CONTENT_MIN_DP = 360

/** The hairline between two panes — drawn, not laid out: the finger gets [WIDE_PANE_RESIZER_WIDTH]. */
val WIDE_PANE_DIVIDER_WIDTH = 1.dp

/**
 * The strip that takes the finger between two panes. It is wider than the
 * hairline it draws so a 1dp line can still be caught, and it takes its width
 * out of the row — 11dp per divider the layout did not spend before.
 */
val WIDE_PANE_RESIZER_WIDTH = 12.dp

/** Which rail a resize handle moves. */
enum class WidePaneSide { SIDEBAR, FILES_PANEL }

/**
 * One nudge of the handle's custom action, in dp — the web's keyboard step on
 * its separator (`useSidebarResize.ts` `SIDEBAR_RESIZE_KEYBOARD_STEP` = 16px),
 * which is how an assistive technology resizes the column without dragging.
 */
const val WIDE_PANE_RESIZE_STEP_DP = 16

/** The rail's width inside its own range (web `clamp` in `useSidebarResize`). */
fun clampWidePaneWidth(side: WidePaneSide, widthDp: Int): Int = when (side) {
    WidePaneSide.SIDEBAR -> widthDp.coerceIn(WIDE_SIDEBAR_RESIZE_MIN_DP, WIDE_SIDEBAR_RESIZE_MAX_DP)
    WidePaneSide.FILES_PANEL -> widthDp.coerceIn(WIDE_FILES_PANEL_RESIZE_MIN_DP, WIDE_FILES_PANEL_RESIZE_MAX_DP)
}

/** The width a rail has when nobody has dragged it: the breakpoint pair above. */
fun defaultWidePaneWidth(side: WidePaneSide, screenWidthDp: Int): Int = when (side) {
    WidePaneSide.SIDEBAR -> wideSidebarWidth(screenWidthDp).value.toInt()
    WidePaneSide.FILES_PANEL -> wideFilesPanelWidth(screenWidthDp).value.toInt()
}

/** The two rails as they are drawn at the current width. */
data class WidePaneWidths(val sidebarDp: Int, val filesPanelDp: Int)

/**
 * The widths to draw at [screenWidthDp]: each rail inside its range, then —
 * when the row cannot hold both rails and [WIDE_PANE_CONTENT_MIN_DP] of page —
 * the trailing rail shrinks first and the rail before the page second. Run on
 * every composition, so crossing the 840dp breakpoint (or any window resize)
 * re-clamps a stored width instead of pushing the page off the row.
 */
fun reclampWidePaneWidths(
    screenWidthDp: Int,
    sidebarDp: Int,
    filesPanelDp: Int,
    panelShown: Boolean,
): WidePaneWidths {
    var sidebar = clampWidePaneWidth(WidePaneSide.SIDEBAR, sidebarDp)
    var panel = if (panelShown) clampWidePaneWidth(WidePaneSide.FILES_PANEL, filesPanelDp) else 0
    // Two handles when the third column is there, one when it is not.
    val handles = if (panelShown) 2 else 1
    val budget = screenWidthDp - WIDE_PANE_CONTENT_MIN_DP - handles * WIDE_PANE_RESIZER_WIDTH.value.toInt()
    if (sidebar + panel > budget) {
        panel = (budget - sidebar).coerceAtLeast(if (panelShown) WIDE_FILES_PANEL_RESIZE_MIN_DP else 0)
        if (sidebar + panel > budget) {
            sidebar = (budget - panel).coerceAtLeast(WIDE_SIDEBAR_RESIZE_MIN_DP)
        }
    }
    return WidePaneWidths(sidebarDp = sidebar, filesPanelDp = panel)
}

/**
 * The rails' widths as the finger left them, hoisted out of the layout so the
 * choice outlives a window resize. `null` is "never dragged" — the breakpoint
 * default then — and [WidePaneSide] says which rail moved.
 *
 * [onPersist] is called once per gesture (web writes localStorage when the drag
 * ends, not on every pointer move).
 */
@Stable
class WidePaneWidthsState(
    sidebarWidthDp: Int? = null,
    filesPanelWidthDp: Int? = null,
    private val onPersist: ((WidePaneSide, Int) -> Unit)? = null,
) {
    var sidebarWidthDp by mutableStateOf(sidebarWidthDp)
        private set

    var filesPanelWidthDp by mutableStateOf(filesPanelWidthDp)
        private set

    /** A width kept from an earlier session (DataStore, web localStorage): no write. */
    fun restore(side: WidePaneSide, widthDp: Int) = onDrag(side, widthDp)

    /** The handle moving: the rail follows the finger, nothing is written yet. */
    fun onDrag(side: WidePaneSide, widthDp: Int) {
        val next = clampWidePaneWidth(side, widthDp)
        when (side) {
            WidePaneSide.SIDEBAR -> sidebarWidthDp = next
            WidePaneSide.FILES_PANEL -> filesPanelWidthDp = next
        }
    }

    /** The finger lifted: where it stopped is kept. */
    fun onDragEnd(side: WidePaneSide, widthDp: Int) {
        onDrag(side, widthDp)
        onPersist?.invoke(side, clampWidePaneWidth(side, widthDp))
    }
}

/**
 * Routes whose page keeps the session sidebar in the wide workspace: the
 * session list itself (which *is* the rail there) and every hub page under
 * it. Web `router.tsx` keeps the rail (`SessionsPage`'s `<aside>`) for
 * `/sessions` and for every `/sessions/$sessionId/…` child once the `split`
 * breakpoint is reached; only pairing, share intake, browsing and settings
 * replace it. `SCRATCHLIST` is the drafts workbench.
 */
internal val wideWorkspaceSidebarRoutes: Set<String> = setOf(
    Routes.HOME,
    Routes.CHAT,
    Routes.TERMINAL,
    Routes.FILES,
    Routes.FILE_VIEWER,
    Routes.SCRATCHLIST,
    Routes.NEW_SESSION,
)

/** True when this page is drawn beside the session sidebar (>=840dp, hub-scoped page). */
fun keepsWideWorkspaceSidebar(screenWidthDp: Int, route: String?): Boolean =
    isWideWorkspace(screenWidthDp) && route != null && route in wideWorkspaceSidebarRoutes

const val WIDE_SIDEBAR_TAG = "wide-session-sidebar"
const val WIDE_FILES_PANEL_TAG = "wide-files-panel"
const val WIDE_FILES_PANEL_VIEWER_TAG = "wide-files-panel-viewer"
const val WIDE_SIDEBAR_RESIZER_TAG = "wide-sidebar-resizer"
const val WIDE_FILES_PANEL_RESIZER_TAG = "wide-files-panel-resizer"

/** The file open in the wide workspace's third column (`null` shows the browser). */
data class WideFilesPanelPreview(val sessionId: String, val path: String, val staged: Boolean?)

/**
 * The column's open file across a process recreation. The web has no such state
 * to save — there the file *is* the route (`files` ⇄ `file`, one `<aside>`) — so
 * here the (hub-independent) triple is written plainly: the session, the path,
 * and which side of the diff was open, if any. `staged` is tri-state, hence the
 * third string. No file saves as nothing at all (a `listSaver` keeps an empty
 * list as "not saved"), which is the same column the state starts in: the
 * browser, with nothing open.
 */
val WideFilesPanelPreviewSaver: Saver<WideFilesPanelPreview?, Any> = listSaver(
    save = { preview ->
        if (preview == null) {
            emptyList()
        } else {
            listOf(preview.sessionId, preview.path, preview.staged?.toString() ?: "none")
        }
    },
    restore = { saved ->
        if (saved.size < 3) {
            null
        } else {
            WideFilesPanelPreview(
                sessionId = saved[0],
                path = saved[1],
                staged = saved[2].toBooleanStrictOrNull(),
            )
        }
    },
)

/**
 * True when this hub has something to browse: a machine that announced a
 * workspace root. Web `HomePage`/`SessionsIndexPage` offer "Browse directories"
 * under exactly that condition; the phone list, the wide sidebar, the empty
 * wide pane and the sheet's shortcut all ask it here, so the entry can never
 * appear in one place and not another.
 */
fun canBrowseDirectories(machines: List<Machine>): Boolean =
    machines.any { RemoteDirectoryPath.workspaceRoots(it).isNotEmpty() }

/** What a back press in the wide third column does. */
enum class WidePanelBack {
    /** Back to the column's own browser (the file was picked there). */
    BROWSER,

    /** Out of the column entirely, to the chat that cited the file. */
    CLOSE_PANEL,
}

/**
 * Where back goes from the file standing in the third column.
 *
 * A file picked in the column's own browser backs out to that browser, as web
 * `SessionDetailRoute`'s `file` ⇄ `files` pair does. A file the *chat* opened
 * has no browser step behind it: the reader went chat → file, so back returns
 * to the chat (and the column closes), never to a browser they never visited.
 */
fun widePanelBackFrom(fromChatReference: Boolean): WidePanelBack =
    if (fromChatReference) WidePanelBack.CLOSE_PANEL else WidePanelBack.BROWSER

/**
 * What one back press does while the wide third column is up — null when there
 * is no column, which is the press the page under it owns.
 *
 * The column is up from the moment its browser draws, not only once a file is
 * open in it (P6x): a press with nothing open in the column used to reach the
 * host, which popped the conversation the column hangs off — the reader lost
 * the session to close a panel. A press with a file open keeps the older rule
 * ([widePanelBackFrom]): back to the browser a browsed file came from, or out
 * of the column for the file the chat cited. One press, one answer — the
 * browser and the file can never both consume it.
 */
fun widePanelBackAction(
    panelSessionId: String?,
    hasPreview: Boolean,
    fromChatReference: Boolean,
): WidePanelBack? = when {
    panelSessionId == null -> null
    hasPreview -> widePanelBackFrom(fromChatReference)
    // The browser itself: nothing behind it in this column, so the press
    // closes the column and leaves the conversation where it is.
    else -> WidePanelBack.CLOSE_PANEL
}

/**
 * The third column's claim on the system back press (P6x), as one composable so
 * the rule above, the enabling condition and the two outcomes are decided in
 * one place: the handler is live exactly while the column is, and each press
 * does exactly one thing.
 */
@Composable
fun WidePanelBackHandler(
    panelSessionId: String?,
    preview: WideFilesPanelPreview?,
    fromChatReference: Boolean,
    onBackFromFile: () -> Unit,
    onClosePanel: () -> Unit,
) {
    val action = widePanelBackAction(panelSessionId, preview != null, fromChatReference)
    BackHandler(enabled = action != null) {
        // Re-read rather than trusting the composition's copy: a press that
        // arrives between a file opening and the recomposition still lands in
        // the state the screen is in.
        when (widePanelBackAction(panelSessionId, preview != null, fromChatReference)) {
            WidePanelBack.BROWSER -> onBackFromFile()
            WidePanelBack.CLOSE_PANEL -> onClosePanel()
            null -> Unit
        }
    }
}

/** A chat citation opening into the wide third column instead of a full-pane route. */
data class WideChatFileOpen(val sessionId: String, val preview: WideFilesPanelPreview)

/**
 * The `onOpenFile` decision of the chat (web `router.tsx:633-672`): with the
 * wide workspace's third column available, a citation opens *in that column*
 * — the chat stays where it is, no full-screen route is pushed — and otherwise
 * it keeps its own page. Null means "push the file route".
 */
fun wideChatFileOpen(wideFilesPanel: Boolean, sessionId: String, path: String): WideChatFileOpen? =
    if (!wideFilesPanel) null else WideChatFileOpen(sessionId, WideFilesPanelPreview(sessionId, path, null))

/**
 * The wide workspace: session sidebar, the routed page, and — when a session's
 * files are open — the files panel as a third column.
 *
 * `content` is the callers' `movableContentOf` NavHost slot: the same content
 * is called from here and from the phone stack, so switching between the two
 * arrangements moves the host instead of rebuilding it.
 *
 * [widths] carries the rails' dragged widths (web `useSidebarResize`'s state):
 * each handle moves its own rail — the sidebar's widens to the right, the files
 * panel's widens to the left — and every drawn width is re-clamped against the
 * current screen, so a stored 900dp panel never pushes the page off an 840dp row.
 */
@Composable
fun WideWorkspaceScaffold(
    screenWidthDp: Int,
    sidebar: @Composable () -> Unit,
    panel: (@Composable () -> Unit)? = null,
    content: @Composable (Modifier) -> Unit,
    widths: WidePaneWidthsState = remember { WidePaneWidthsState() },
) {
    val resolved = reclampWidePaneWidths(
        screenWidthDp = screenWidthDp,
        sidebarDp = widths.sidebarWidthDp ?: defaultWidePaneWidth(WidePaneSide.SIDEBAR, screenWidthDp),
        filesPanelDp = widths.filesPanelWidthDp ?: defaultWidePaneWidth(WidePaneSide.FILES_PANEL, screenWidthDp),
        panelShown = panel != null,
    )
    // The web names each column for a reader: `<nav aria-label="Sessions">`
    // (`a11y.nav.sessions`) and the files panel `<aside>` beside it.
    val sessionsPaneTitle = stringResource(R.string.sessions_section_sessions)
    val filesPaneTitle = stringResource(R.string.files_title)
    Row(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .width(resolved.sidebarDp.dp)
                .fillMaxHeight()
                .testTag(WIDE_SIDEBAR_TAG)
                .semantics { paneTitle = sessionsPaneTitle },
        ) {
            sidebar()
        }
        WidePaneResizer(
            side = WidePaneSide.SIDEBAR,
            widthDp = resolved.sidebarDp,
            widths = widths,
            tag = WIDE_SIDEBAR_RESIZER_TAG,
        )
        content(Modifier.weight(1f).fillMaxHeight())
        if (panel != null) {
            WidePaneResizer(
                side = WidePaneSide.FILES_PANEL,
                widthDp = resolved.filesPanelDp,
                widths = widths,
                tag = WIDE_FILES_PANEL_RESIZER_TAG,
            )
            Box(
                Modifier
                    .width(resolved.filesPanelDp.dp)
                    .fillMaxHeight()
                    .testTag(WIDE_FILES_PANEL_TAG)
                    .semantics { paneTitle = filesPaneTitle },
            ) {
                panel()
            }
        }
    }
}

/**
 * One resize handle: the hairline the panes are already divided by, plus the
 * strip that takes the finger (web `useSidebarResize`'s separator, which is a
 * 4px div with a global pointermove listener).
 *
 * The drag is horizontal-only, which is the whole of the touch arbitration: a
 * vertical gesture on the handle's edge falls through to the list beside it and
 * scrolls, because a horizontal `draggable` claims nothing until the finger
 * travels sideways past the touch slop. The rail a handle grows is the one it is
 * moved away from — the sidebar sits to its left, the files panel to its right.
 *
 * For a reader, the web's separator is an ARIA window splitter
 * (`role="separator"`, `aria-orientation="vertical"`, `aria-valuenow/min/max`
 * and its own label). Compose has no separator role, so the same surface is a
 * named control that reports where the rail stands in its range
 * ([progressBarRangeInfo] + [stateDescription]) and can be moved without a
 * drag: the widen/narrow custom actions do what the web's arrow keys do,
 * [WIDE_PANE_RESIZE_STEP_DP] at a time. The actions are semantics only — the
 * horizontal `draggable` below keeps every touch.
 */
@Composable
private fun WidePaneResizer(
    side: WidePaneSide,
    widthDp: Int,
    widths: WidePaneWidthsState,
    tag: String,
) {
    val divider = MaterialTheme.hapiTokens.divider
    val density = LocalDensity.current
    val current by rememberUpdatedState(widthDp)
    // The gesture's numbers, in the handle's own frame: the width it started
    // from and how far the finger has travelled since (web seeds `startWidthRef`
    // from the rendered width, so there is no dead zone before it responds).
    var startedDp by remember { mutableStateOf(0f) }
    var travelledPx by remember { mutableStateOf(0f) }

    fun draggedWidth(): Int {
        val travelled = with(density) { travelledPx.toDp().value }
        val grown = if (side == WidePaneSide.FILES_PANEL) startedDp - travelled else startedDp + travelled
        return grown.toInt()
    }

    val range = when (side) {
        WidePaneSide.SIDEBAR -> WIDE_SIDEBAR_RESIZE_MIN_DP..WIDE_SIDEBAR_RESIZE_MAX_DP
        WidePaneSide.FILES_PANEL -> WIDE_FILES_PANEL_RESIZE_MIN_DP..WIDE_FILES_PANEL_RESIZE_MAX_DP
    }
    val label = stringResource(
        when (side) {
            WidePaneSide.SIDEBAR -> R.string.wide_sidebar_resize_label
            WidePaneSide.FILES_PANEL -> R.string.wide_files_resize_label
        },
    )
    val widthState = stringResource(R.string.wide_pane_width_dp, widthDp)
    val widenLabel = stringResource(R.string.wide_pane_widen)
    val narrowLabel = stringResource(R.string.wide_pane_narrow)

    Box(
        Modifier
            .testTag(tag)
            .width(WIDE_PANE_RESIZER_WIDTH)
            .fillMaxHeight()
            .semantics {
                contentDescription = label
                stateDescription = widthState
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = widthDp.toFloat(),
                    range = range.first.toFloat()..range.last.toFloat(),
                )
                customActions = listOf(
                    CustomAccessibilityAction(widenLabel) {
                        widths.onDragEnd(side, widthDp + WIDE_PANE_RESIZE_STEP_DP)
                        true
                    },
                    CustomAccessibilityAction(narrowLabel) {
                        widths.onDragEnd(side, widthDp - WIDE_PANE_RESIZE_STEP_DP)
                        true
                    },
                )
            }
            .draggable(
                state = rememberDraggableState { delta ->
                    travelledPx += delta
                    widths.onDrag(side, draggedWidth())
                },
                orientation = Orientation.Horizontal,
                startDragImmediately = false,
                onDragStarted = {
                    travelledPx = 0f
                    startedDp = current.toFloat()
                },
                onDragStopped = { widths.onDragEnd(side, draggedWidth()) },
            )
            .drawBehind {
                drawRect(
                    color = divider,
                    topLeft = Offset((size.width - WIDE_PANE_DIVIDER_WIDTH.toPx()) / 2f, 0f),
                    size = Size(WIDE_PANE_DIVIDER_WIDTH.toPx(), size.height),
                )
            },
    )
}

/**
 * The third column's body: the session's file browser, or the file opened from
 * it. Web `SessionDetailRoute` renders `files` and `file` in the same panel
 * `<aside>`, so opening a file never leaves the three-pane arrangement.
 */
@Composable
fun WideFilesPanelBody(
    preview: WideFilesPanelPreview?,
    browser: @Composable () -> Unit,
    viewer: @Composable (WideFilesPanelPreview) -> Unit,
) {
    if (preview == null) {
        Box(Modifier.fillMaxSize()) { browser() }
    } else {
        Box(
            Modifier
                .fillMaxSize()
                .testTag(WIDE_FILES_PANEL_VIEWER_TAG),
        ) {
            viewer(preview)
        }
    }
}

/**
 * The empty right-hand pane of the wide workspace on `/sessions` (web
 * `SessionsIndexPage`, `router.tsx:505-532`): rather than leaving half the
 * screen blank beside the rail, say what the pane is for and offer the two ways
 * out of it — a new session, and the directory browser when this hub has a
 * machine to browse.
 *
 * [onBrowse] is the same gate the phone list and the wide sidebar use
 * ([canBrowseDirectories]) handed in already resolved: null draws no button,
 * exactly as the web's `/browse` link only exists on that page.
 */
@Composable
fun WideEmptySessionPane(
    onNewSession: () -> Unit,
    modifier: Modifier = Modifier,
    onBrowse: (() -> Unit)? = null,
) {
    val tokens = MaterialTheme.hapiTokens
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.bg)
            .padding(24.dp)
            .testTag("wide-empty-session-pane"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 360.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(tokens.subtleBg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HapiIcons.PlusCircle,
                    contentDescription = null,
                    tint = MaterialTheme.hapi.hint,
                    modifier = Modifier.size(24.dp),
                )
            }
            Text(
                text = stringResource(R.string.sessions_wide_empty_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = tokens.fg,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.sessions_wide_empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.hapi.hint,
                textAlign = TextAlign.Center,
            )
            // Web: the two buttons share one row, `gap-2`.
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HapiButton(
                    label = stringResource(R.string.sessions_wide_new_session),
                    onClick = onNewSession,
                    variant = HapiButtonVariant.Filled,
                )
                if (onBrowse != null) {
                    HapiButton(
                        label = stringResource(R.string.sessions_wide_browse),
                        onClick = onBrowse,
                        variant = HapiButtonVariant.Outline,
                    )
                }
            }
        }
    }
}
