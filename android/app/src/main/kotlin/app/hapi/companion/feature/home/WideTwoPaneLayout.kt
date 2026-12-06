package app.hapi.companion.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
