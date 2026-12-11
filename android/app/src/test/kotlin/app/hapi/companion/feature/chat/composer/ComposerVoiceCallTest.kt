package app.hapi.companion.feature.chat.composer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.hapi.companion.feature.chat.ComposerUiState
import app.hapi.companion.ui.theme.HapiTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The primary block's voice-call faces (P7a), against the web's
 * `UnifiedButton` (`ComposerButtons.tsx`): a connecting call is the spinner,
 * a connected one the Stop, and either tap runs the one call toggle
 * (`handleClick`'s `isVoiceActive → onVoiceToggle`). The send key keeps its
 * priority — a draft is still Send while a call is up — and the toolbar's mic
 * speaks the same words for the same states.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class ComposerVoiceCallTest {
    @get:Rule val compose = createComposeRule()

    private var callToggles = 0
    private var dictationToggles = 0
    private var sends = 0

    private var composerState by mutableStateOf(ComposerUiState(text = "", isSending = false, canSteer = false))
    private var callState by mutableStateOf<ComposerVoiceCall?>(null)
    private var dictationState by mutableStateOf<DictationState?>(DictationState.Idle)
    private var mounted = false

    /** The controller's own answer for the same state — what `ChatScreen` hands the composer. */
    private val callFace = { call: ComposerVoiceCall? ->
        when (call) {
            ComposerVoiceCall.Connecting -> "Connecting…"
            ComposerVoiceCall.Connected -> "End Voice Assistant"
            null -> null
        }
    }

    private fun mount(
        state: ComposerUiState,
        call: ComposerVoiceCall?,
        dictation: DictationState? = DictationState.Idle,
    ) {
        callToggles = 0
        dictationToggles = 0
        sends = 0
        if (!mounted) {
            mounted = true
            compose.setContent {
                HapiTheme {
                    ChatComposer(
                        state = composerState,
                        onTextChange = {},
                        onSend = { sends += 1 },
                        onSendSteer = {},
                        onAbort = {},
                        dictation = dictationState,
                        onDictationToggle = { dictationToggles += 1 },
                        voiceCall = callState,
                        onVoiceCallToggle = { callToggles += 1 },
                    )
                }
            }
        }
        composerState = state
        callState = call
        dictationState = dictation
        compose.waitForIdle()
    }

    private fun primary() = compose.onNodeWithTag("composer-primary", useUnmergedTree = true)

    /**
     * The toolbar mic's slot says [label]: the busy spinner puts the words on
     * the tagged node itself, a glyph button on the circle inside it.
     */
    private fun assertMicSays(label: String) {
        val words = hasContentDescription(label) and
            (hasTestTag("composer-dictate") or hasAnyAncestor(hasTestTag("composer-dictate")))
        compose.onAllNodes(words, useUnmergedTree = true).onFirst().assertIsDisplayed()
    }

    private fun mic() = compose.onNodeWithTag("composer-dictate", useUnmergedTree = true)

    private fun labelIs(label: String) = SemanticsMatcher("contentDescription is '$label'") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(label)
    }

    private fun idle() = ComposerUiState(text = "", isSending = false, canSteer = false)

    // ------------------------------------------------------------ the faces --

    @Test
    fun `no call leaves the microphone as the primary`() {
        mount(idle(), call = null)

        primary().assertIsEnabled().assert(labelIs("Start dictation"))
        primary().performClick()

        assertEquals(1, dictationToggles)
        assertEquals(0, callToggles)
    }

    @Test
    fun `a connecting call spins and its tap gives the call up`() {
        mount(idle(), call = ComposerVoiceCall.Connecting)

        primary().assertIsDisplayed().assertIsEnabled().assert(labelIs("Connecting…"))
        primary().performClick()

        assertEquals(1, callToggles)
        assertEquals(0, dictationToggles)
        assertEquals(0, sends)
    }

    @Test
    fun `a connected call is the Stop and its tap ends it`() {
        mount(idle(), call = ComposerVoiceCall.Connected)

        primary().assertIsDisplayed().assertIsEnabled().assert(labelIs("End Voice Assistant"))
        primary().performClick()

        assertEquals(1, callToggles)
        assertEquals(0, dictationToggles)
        assertEquals(0, sends)
    }

    // ------------------------------------------------- the send key's priority --

    @Test
    fun `a draft keeps Send while a call is up`() {
        for (call in listOf(ComposerVoiceCall.Connecting, ComposerVoiceCall.Connected)) {
            mount(ComposerUiState(text = "typed during the call", isSending = false, canSteer = false), call)

            primary().assertIsEnabled().assert(labelIs("Send"))
            primary().performClick()

            assertEquals(1, sends, "$call")
            assertEquals(0, callToggles, "$call")
            assertEquals(0, dictationToggles, "$call")
        }
    }

    @Test
    fun `a send leaving outranks the call faces`() {
        mount(ComposerUiState(text = "", isSending = true, canSteer = false), ComposerVoiceCall.Connected)

        primary().assert(labelIs("Send"))
    }

    // --------------------------------------------- one toggle, one wording --

    @Test
    fun `the toolbar mic speaks the call's words in every state`() {
        mount(idle(), call = ComposerVoiceCall.Connecting)
        assertMicSays(callFace(ComposerVoiceCall.Connecting)!!)

        mount(idle(), call = ComposerVoiceCall.Connected)
        assertMicSays(callFace(ComposerVoiceCall.Connected)!!)

        // No call: the mic keeps its dictation wording.
        mount(idle(), call = null)
        assertMicSays("Start dictation")
        // The primary and the mic agree, state for state.
        primary().assert(labelIs(callFace(null) ?: "Start dictation"))
    }

    @Test
    fun `the mic's tap still runs the composer's one toggle`() {
        mount(idle(), call = ComposerVoiceCall.Connected)

        mic().performClick()

        assertEquals(1, dictationToggles)
        assertEquals(0, callToggles)
    }

    // ------------------------------------------------------------- the faces --

    @Test
    fun `composerPrimaryFace holds the call below the send faces`() {
        val state = ComposerUiState(text = "", isSending = false, canSteer = false)
        fun face(state: ComposerUiState, call: ComposerVoiceCall?) =
            composerPrimaryFace(state, composerSendGate(state, emptyList()), DictationState.Idle, call)

        // Empty draft: the call's face is the primary one.
        assertEquals(ComposerPrimaryFace.VoiceConnecting, face(state, ComposerVoiceCall.Connecting))
        assertEquals(ComposerPrimaryFace.VoiceConnected, face(state, ComposerVoiceCall.Connected))
        // A draft keeps Send; the call is still there to end from the status bar.
        assertEquals(ComposerPrimaryFace.Send, face(state.copy(text = "draft"), ComposerVoiceCall.Connected))
        assertEquals(
            ComposerPrimaryFace.ScratchlistSend,
            face(state.copy(text = "draft", routesToScratchlist = true), ComposerVoiceCall.Connected),
        )
        // A send in flight, and a take that is not done, both outrank the call.
        assertEquals(ComposerPrimaryFace.Sending, face(state.copy(isSending = true), ComposerVoiceCall.Connected))
        assertEquals(
            ComposerPrimaryFace.DictationBusy,
            composerPrimaryFace(
                state,
                composerSendGate(state, emptyList()),
                DictationState.Starting,
                ComposerVoiceCall.Connected,
            ),
        )
        // No call: unchanged.
        assertEquals(ComposerPrimaryFace.Microphone, face(state, null))
    }

    @Test
    fun `the call face is drawn without the call's own mic beside it needing dictation`() {
        // No dictation controller, but a live call: the toolbar still shows the
        // call's toggle (its own label), so the two affordances agree.
        mount(idle(), call = ComposerVoiceCall.Connected, dictation = null)
        primary().assert(labelIs("End Voice Assistant"))
        assertMicSays("End Voice Assistant")
    }

    @Test
    fun `a call with no dictation state keeps the primary enabled`() {
        mount(idle(), call = ComposerVoiceCall.Connecting, dictation = null)

        primary().assertIsEnabled().assert(labelIs("Connecting…"))
        primary().performClick()
        assertEquals(1, callToggles)
        // The mic's slot needs no dictation either: the call owns the toggle.
        assertMicSays("Connecting…")
        mic().assertIsEnabled()
    }
}
