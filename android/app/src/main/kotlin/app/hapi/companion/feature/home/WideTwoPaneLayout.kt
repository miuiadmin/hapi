package app.hapi.companion.feature.home

import androidx.compose.foundation.background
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hapi.companion.R
import app.hapi.companion.Routes
import app.hapi.companion.ui.components.HapiButton
import app.hapi.companion.ui.components.HapiButtonVariant
import app.hapi.companion.ui.components.HapiIcons
import app.hapi.companion.ui.components.Text
import app.hapi.companion.ui.theme.hapi
import app.hapi.companion.ui.theme.hapiTokens

const val WIDE_WORKSPACE_MIN_WIDTH_DP = 840
const val WIDE_FILES_PANEL_MIN_WIDTH_DP = 1200

fun isWideWorkspace(screenWidthDp: Int): Boolean = screenWidthDp >= WIDE_WORKSPACE_MIN_WIDTH_DP

fun isWideFilesPanelAvailable(screenWidthDp: Int): Boolean = screenWidthDp >= WIDE_FILES_PANEL_MIN_WIDTH_DP

fun wideSidebarWidth(screenWidthDp: Int): Dp = if (screenWidthDp >= 1200) 360.dp else 320.dp

fun wideFilesPanelWidth(screenWidthDp: Int): Dp = if (screenWidthDp >= 1440) 420.dp else 360.dp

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

/** The file open in the wide workspace's third column (`null` shows the browser). */
data class WideFilesPanelPreview(val sessionId: String, val path: String, val staged: Boolean?)

/**
 * The wide workspace: session sidebar, the routed page, and — when a session's
 * files are open — the files panel as a third column.
 *
 * `content` is the callers' `movableContentOf` NavHost slot: the same content
 * is called from here and from the phone stack, so switching between the two
 * arrangements moves the host instead of rebuilding it.
 */
@Composable
fun WideWorkspaceScaffold(
    screenWidthDp: Int,
    sidebar: @Composable () -> Unit,
    panel: (@Composable () -> Unit)? = null,
    content: @Composable (Modifier) -> Unit,
) {
    Row(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .width(wideSidebarWidth(screenWidthDp))
                .fillMaxHeight()
                .testTag(WIDE_SIDEBAR_TAG),
        ) {
            sidebar()
        }
        WidePaneDivider()
        content(Modifier.weight(1f).fillMaxHeight())
        if (panel != null) {
            WidePaneDivider()
            Box(
                Modifier
                    .width(wideFilesPanelWidth(screenWidthDp))
                    .fillMaxHeight()
                    .testTag(WIDE_FILES_PANEL_TAG),
            ) {
                panel()
            }
        }
    }
}

@Composable
private fun WidePaneDivider() {
    Box(
        Modifier
            .width(1.dp)
            .fillMaxHeight()
            .background(MaterialTheme.hapiTokens.divider),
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

@Composable
fun WideEmptySessionPane(
    onNewSession: () -> Unit,
    modifier: Modifier = Modifier,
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
            HapiButton(
                label = stringResource(R.string.sessions_wide_new_session),
                onClick = onNewSession,
                variant = HapiButtonVariant.Filled,
            )
        }
    }
}
