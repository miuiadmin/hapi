package app.hapi.companion.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import app.hapi.companion.ui.components.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.hapi.companion.R
import app.hapi.companion.ui.theme.hapi
import app.hapi.companion.ui.theme.hapiTokens

/** What the stopped session's notice says (web `session.inactive.*`). */
internal enum class InactiveSessionBanner(val label: Int) {
    /** Archived; a message (or Reopen) opens it again. */
    AUTO_RESUME(R.string.chat_inactive_auto_resume),

    /** Archived for good. */
    CANNOT_RESUME(R.string.chat_inactive_cannot_resume),

    /** Disconnected; the first message reconnects the agent. */
    DISCONNECTED_RESUME(R.string.chat_inactive_disconnected_resume),

    /** Disconnected, and nothing here can bring it back. */
    DISCONNECTED(R.string.chat_inactive_disconnected),
}

/**
 * Web `inactiveSessionBannerKey`: nothing for a live session; for a stopped
 * one the archived copy or the disconnected copy, each by whether it can be
 * resumed. (The web's `checking` case is a session refetch still in flight.)
 */
internal fun inactiveSessionBanner(active: Boolean, archived: Boolean, canResume: Boolean): InactiveSessionBanner? = when {
    active -> null
    archived -> if (canResume) InactiveSessionBanner.AUTO_RESUME else InactiveSessionBanner.CANNOT_RESUME
    canResume -> InactiveSessionBanner.DISCONNECTED_RESUME
    else -> InactiveSessionBanner.DISCONNECTED
}

/**
 * The notice between the header's other notices and the thread (web
 * `SessionChat.tsx`): a full-width `subtle-bg` strip, 12px of padding around
 * one centered 14/20 line in the hint color. No button: Reopen is a row of
 * the header's menu, as on the web.
 */
@Composable
internal fun InactiveSessionBanner(kind: InactiveSessionBanner, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.hapiTokens.subtleBg)
            .testTag("chat-inactive-banner")
            .padding(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(kind.label),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.hapi.hint,
            textAlign = TextAlign.Center,
        )
    }
}
