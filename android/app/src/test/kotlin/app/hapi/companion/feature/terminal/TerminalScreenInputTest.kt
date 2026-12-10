package app.hapi.companion.feature.terminal

import android.app.Application
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import app.hapi.companion.ui.theme.HapiTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rUS-w412dp-h900dp", application = Application::class)
class TerminalScreenInputTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `Direct sends committed IME text and hardware keys without command submission`() {
        val snapshot = TerminalEmulator().snapshot()
        val state = mutableStateOf(TerminalUiState(
            status = TerminalStatus.Connected,
            session = TerminalSessionUi(loaded = true, active = true),
            snapshot = snapshot,
            fontSizeSp = 13,
        ))
        val writes = mutableListOf<String>()
        lateinit var root: View
        lateinit var oldInput: InputConnection
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                val view = LocalView.current
                SideEffect { root = view }
                TerminalInputArea(state.value, onWrite = { writes += it })
            }
        }
        compose.onNodeWithTag("terminal-direct-input").assertDoesNotExist()
        compose.onNodeWithText("Direct").performClick()
        compose.onNodeWithTag("terminal-direct-input").assertExists()
        compose.onNodeWithText("Ctrl").performClick()
        compose.runOnIdle {
            checkNotNull(root.terminalKeyboard()).requestFocus()
        }
        compose.waitForIdle()
        compose.runOnIdle {
            val field = checkNotNull(root.terminalKeyboard())
            oldInput = checkNotNull(field.onCreateInputConnection(EditorInfo()))
            assertTrue(oldInput.commitText("c", 1))
            assertTrue(oldInput.commitText("c", 1))
            assertTrue(oldInput.setComposingText("n", 1))
            assertTrue(oldInput.setComposingText("ni", 1))
            assertEquals(listOf("\u0003", "c"), writes)
            assertTrue(oldInput.commitText("你", 1))
            assertTrue(oldInput.finishComposingText())
            assertTrue(oldInput.deleteSurroundingText(1, 0))
            assertTrue(field.onKeyDown(KeyEvent.KEYCODE_DPAD_UP, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
            assertTrue(oldInput.performEditorAction(EditorInfo.IME_ACTION_NONE))
            assertEquals(listOf("\u0003", "c", "你", "\u007f", "\u001b[A", "\r"), writes)
            assertTrue(oldInput.setComposingText("pending", 1))
            state.value = state.value.copy(status = TerminalStatus.Idle)
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertFalse(oldInput.commitText("pending", 1))
            assertEquals(6, writes.size)
            state.value = state.value.copy(status = TerminalStatus.Connected)
        }
        compose.onNodeWithText("Command").performClick()
        compose.onNodeWithTag("terminal-direct-input").assertDoesNotExist()
        compose.runOnIdle {
            assertFalse(oldInput.commitText("stale", 1))
            assertEquals(6, writes.size)
        }
    }

    @Test
    fun `buffer action preserves wrap spaces, trims padding and fences embedded backticks`() {
        val lines = listOf(line("first "), line("phrase  ", wrapped = true), line("````  "), line("   "))
        val snapshot = TerminalEmulator().snapshot().copy(lines = lines)
        val writes = mutableListOf<String>()
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                TerminalDraftActions(snapshot, supported = true) { writes += it }
            }
        }
        compose.onNodeWithTag("terminal-quote-buffer").performClick()
        compose.runOnIdle {
            assertEquals(listOf("### Terminal output\n\n`````text\nfirst phrase\n````\n`````"), writes)
        }
    }

    @Test
    fun `selection quotes only the range from the frozen terminal frame`() {
        val snapshot = mutableStateOf(TerminalEmulator().snapshot().copy(lines = listOf(line("left middle right"))))
        val quotes = mutableListOf<String>()
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                TerminalDraftActions(snapshot.value, supported = true) { quotes += it }
            }
        }
        compose.onNodeWithTag("terminal-quote-select").performClick()
        compose.onNodeWithTag("terminal-quote-confirm").assertIsNotEnabled()
        compose.runOnIdle { snapshot.value = snapshot.value.copy(lines = listOf(line("different output arriving"))) }
        compose.onNodeWithTag("terminal-quote-selection").performSemanticsAction(SemanticsActions.SetSelection) {
            assertTrue(it(5, 12, false))
        }
        compose.onNodeWithTag("terminal-quote-confirm").performClick()
        compose.runOnIdle { assertEquals(listOf("### Terminal selection\n\n```text\nmiddle\n```"), quotes) }
    }

    @Test
    fun `manual paste dialog sends the typed text verbatim and holds a blank draft`() {
        // Web `terminal.paste.fallback*`: the clipboard read failed, so the user
        // supplies the text; blank input cannot be sent.
        val pasted = mutableListOf<String>()
        var dismissed = 0
        compose.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                TerminalManualPasteDialog(
                    onDismiss = { dismissed += 1 },
                    onPaste = { pasted += it },
                )
            }
        }
        compose.onNodeWithTag("terminal-paste-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("terminal-paste-input").performTextInput("printf 'hi'")
        compose.onNodeWithTag("terminal-paste-confirm").assertIsEnabled().performClick()
        compose.runOnIdle {
            // No carriage return is added: a paste is input, not a submission.
            assertEquals(listOf("printf 'hi'"), pasted)
            assertEquals(0, dismissed)
        }
    }

    private fun line(text: String, wrapped: Boolean = false) =
        TerminalSnapshotLine(listOf(TerminalRun(text, TerminalStyle())), wrapped)

    private fun View.terminalKeyboard(): TerminalKeyboardField? {
        if (this is TerminalKeyboardField) return this
        if (this is ViewGroup) {
            for (i in 0 until childCount) getChildAt(i).terminalKeyboard()?.let { return it }
        }
        return null
    }
}
