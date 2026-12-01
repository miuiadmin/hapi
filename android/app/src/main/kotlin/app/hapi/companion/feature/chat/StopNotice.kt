package app.hapi.companion.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.hapi.companion.ui.components.Text
import app.hapi.companion.ui.components.softShadow
import app.hapi.companion.ui.theme.HapiTypography
import app.hapi.companion.ui.theme.hapiTokens

/** Web `max-w-sm`: the notice is at most this wide. */
private val StopNoticeMaxWidth = 384.dp
private val StopNoticeShape = RoundedCornerShape(8.dp)

/**
 * The notice of a stop, over the top of the conversation (web `Toast` in
 * `ToastContainer.tsx`): a card as wide as the screen less its 12px margins
 * and at most 384px, with a 1px border, its title in 14px semibold, what is
 * to be said of it underneath in the hint's colour, a word to press at the
 * top right and an "x" to close it after that. A touch anywhere else on it
 * closes it too, as on the web.
 *
 * The caller places it: under the status bar's inset and 16px, centred, over
 * everything else. Its words are the web's, made by [stopNoticeFor].
 *
 * The word to press is 24 high as on the web, but takes a finger over the
 * notice's whole height beside what it says — the web's is 24 high for a
 * mouse. Pressed, it is the subtle background, as the web's is when hovered.
 *
 * The shadow is the web's `shadow-lg` (`0 10px 15px -3px` black at a tenth),
 * drawn as one blurred copy of the card ([softShadow]): Material's elevation
 * is lit from above the screen and reads as a smudge under a hairline-bordered
 * surface.
 */
@Composable
internal fun StopNotice(
    view: StopNoticeView,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.hapiTokens
    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = modifier
            .widthIn(max = StopNoticeMaxWidth)
            .fillMaxWidth()
            .drawWithCache { softShadow(tokens.bg, 8.dp, Color.Black.copy(alpha = 0.10f), blur = 15.dp, offsetY = 10.dp) }
            .clip(StopNoticeShape)
            .background(tokens.bg)
            .border(1.dp, tokens.border, StopNoticeShape)
            // The card itself only closes the notice: no ripple of its own.
            .clickable(interactionSource = null, indication = null, onClick = onDismiss)
            .testTag("stop-notice")
            // Web: the notices sit in an `aria-live="polite"` strip with `role="status"`.
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        // The 1px border is inside the card, so each part's padding is 13 from the card's
        // edge (the web's 12) — each part's own, so that the word to press reaches the
        // notice's whole height.
        Row(
            modifier = Modifier.padding(horizontal = 13.dp).height(IntrinsicSize.Max).testTag("stop-notice-inner"),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f).padding(vertical = 13.dp).testTag("stop-notice-words")) {
                Text(
                    text = view.title,
                    style = HapiTypography.wholeLines(MaterialTheme.typography.bodyMedium).copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.fg,
                    modifier = Modifier.testTag("stop-notice-title"),
                )
                // The web's body is a block with 4 above it, there when empty too: a notice
                // with a title alone is 24 tall within the padding, as on the web.
                Spacer(Modifier.height(4.dp))
                if (view.body.isNotEmpty()) {
                    Text(
                        text = view.body,
                        style = HapiTypography.wholeLines(HapiTypography.caption),
                        color = tokens.hint,
                        modifier = Modifier.testTag("stop-notice-body"),
                    )
                }
            }
            view.action?.let { action -> NoticeWord(action, tokens.link, tokens.subtleBg) }
            // Web: the close button is the letter "x" itself, in the hint's colour.
            Text(
                text = "x",
                style = HapiTypography.wholeLines(HapiTypography.caption),
                color = tokens.hint,
                modifier = Modifier.padding(vertical = 13.dp).testTag("stop-notice-close"),
            )
        }
    }
}

/**
 * The notice's word to press (web `rounded-md px-2 py-1 text-xs font-semibold
 * text-[var(--app-link)] hover:bg-[var(--app-subtle-bg)]`): the word's own
 * box is 24 high and 8 from the word on either side, as on the web.
 */
@Composable
private fun NoticeWord(action: StopNoticeAction, ink: Color, pressedBg: Color) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier
            .fillMaxHeight()
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = action.onClick)
            .testTag("stop-notice-action")
            .padding(vertical = 13.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .height(24.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(if (pressed) pressedBg else Color.Transparent)
                .testTag("stop-notice-word")
                .padding(horizontal = 8.dp),
        ) {
            Text(
                text = action.label,
                style = HapiTypography.wholeLines(HapiTypography.caption).copy(fontWeight = FontWeight.SemiBold),
                color = ink,
                maxLines = 1,
            )
        }
    }
}
