package app.hapi.companion.specimens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import app.hapi.companion.feature.chat.ChatInteractions
import app.hapi.companion.feature.chat.ComposerSendError
import app.hapi.companion.feature.chat.ComposerSendErrorLine
import app.hapi.companion.feature.chat.ResumeFailure
import app.hapi.companion.feature.chat.SendErrorWords
import app.hapi.companion.ui.theme.HapiTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.math.abs
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The composer's line about a send it could not make (web `HappyComposer.tsx`,
 * `data-testid="composer-send-error"`), paired with the web's shots in
 * `web-ref-usage/zh-CN-light/resume-*.png`, and its box measured as the web's
 * was (412 wide): the line 12 from either side, 388 wide; `px-3 py-2` round one
 * 14/20 line — 36 tall; 8 above the composer's card (`mb-2`), which then has a
 * 1px `red-500` ring.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w412dp-h915dp-xxhdpi")
class ComposerSendErrorSpecimenTest {
    @get:Rule val compose = createComposeRule()

    private val unavailable = ResumeFailure.Unavailable
    private val inactive = ResumeFailure.SessionInactive

    @Test fun lineLight() = show("composer-send-error-line", SpecimenTheme.Light, ComposerSendError(SendErrorWords.Resume(unavailable), reopen = false))
    @Test fun lineDark() = show("composer-send-error-line", SpecimenTheme.Dark, ComposerSendError(SendErrorWords.Resume(unavailable), reopen = false))
    @Test fun lineWithReopenLight() = show("composer-send-error-reopen", SpecimenTheme.Light, ComposerSendError(SendErrorWords.Resume(inactive), reopen = true))

    private fun show(name: String, theme: SpecimenTheme, error: ComposerSendError) {
        compose.setContent {
            Specimen(theme, margins = 0.dp) {
                // The composer strip as the web's is (`px-3 pt-2 pb-3`): the line 12 from either side, 8 under the strip's top.
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).testTag("strip")) {
                    ComposerSendErrorLine(
                        error = error,
                        onReopen = if (error.reopen) ({}) else null,
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.captureSpecimen(name, theme)
    }

    /** The web's box (`resume-nomachine.styles.json`, 412 wide): the line at [12, 771, 388, 36]. */
    @Test
    fun `the line is the web's box`() {
        mount(SpecimenTheme.Light, ComposerSendError(SendErrorWords.Resume(unavailable), reopen = false))
        compose.waitForIdle()
        val line = tag("composer-send-error")
        assertClose(12.dp, line.left, "12 from the left: the strip's px-3")
        assertClose(388.dp, line.right - line.left, "388 wide")
        assertClose(36.dp, line.height(), "8 + a 14/20 line + 8")
        val words = compose.onNodeWithText("这个会话现在无法恢复，消息还没发出。稍后再试。", useUnmergedTree = true).fetchSemanticsNode().rect()
        assertClose(24.dp, words.left, "the words 12 in (px-3)")
        assertClose(364.dp, words.right - words.left, "as wide as the line's content")
        assertClose(8.dp, words.top - line.top, "8 under the line's top")
        assertClose(20.dp, words.height(), "one whole 20px line")
    }

    /** Web `sendError ? 'ring-1 ring-red-500'`: the action on the line is `px-2 py-1 text-xs font-medium` in `red-700` on a `red-300` border (`resume-session-inactive`'s box: 66 × 26). */
    @Test
    fun `the line's Reopen is the web's small outlined word`() {
        mount(SpecimenTheme.Light, ComposerSendError(SendErrorWords.Resume(inactive), reopen = true))
        compose.waitForIdle()
        val line = tag("composer-send-error")
        // With an action the line is taller: the web's [12, 765, 388, 42] (`resume-unavailable.png` shot on the older web build — the session-inactive case).
        assertClose(42.dp, line.height(), "a 26px action in an 8 + 26 + 8 line")
        val action = tag("composer-send-error-action")
        assertClose(26.dp, action.height(), "4 + a 16px line + 4")
        // Its right edge at the end of the line's content (the web's: 322 + 66 = 388 on a 412 screen); its width is its word's.
        assertClose(388.dp, action.right, "at the end of the line's content")
        assertTrue(action.right - action.left in 50.dp..80.dp, "about as wide as its word: ${action.right - action.left}")
        compose.onNodeWithText("重新打开", useUnmergedTree = true).assertIsDisplayed()
    }

    private fun mount(theme: SpecimenTheme, error: ComposerSendError) {
        compose.setContent {
            Specimen(theme, margins = 0.dp) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    ComposerSendErrorLine(error = error, onReopen = if (error.reopen) ({}) else null)
                }
            }
        }
    }

    private fun tag(tag: String): DpRect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().rect()

    private fun assertClose(expected: Dp, actual: Dp, message: String) {
        assertTrue(abs(expected.value - actual.value) <= 0.8f, "$message: expected $expected, was $actual")
    }

    private fun DpRect.height() = bottom - top

    private fun androidx.compose.ui.semantics.SemanticsNode.rect(): DpRect {
        val px = compose.density.density
        fun dp(v: Float) = Dp(v / px)
        val origin = positionInRoot
        return DpRect(dp(origin.x), dp(origin.y), dp(origin.x + size.width), dp(origin.y + size.height))
    }
}
