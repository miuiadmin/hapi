package app.hapi.companion.feature.chat.voice

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.hapi.companion.feature.chat.composer.DictationPrefs
import app.hapi.companion.feature.settings.InMemoryVoicePrefs
import app.hapi.companion.feature.settings.VoiceSettings
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.data.api.VoiceApi
import app.hapi.protocol.wire.GeminiTokenResponse
import app.hapi.protocol.wire.QwenTokenResponse
import app.hapi.protocol.wire.TranscriptionCredentialStatus
import app.hapi.protocol.wire.TranscriptionCredentialsUpdate
import app.hapi.protocol.wire.VoiceBackendResponse
import app.hapi.protocol.wire.VoiceTokenResponse
import app.hapi.protocol.wire.VoicesResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private class FakeVaVoiceApi(
    var backendRes: VoiceBackendResponse = VoiceBackendResponse(backend = "gemini-live", backends = listOf("gemini-live")),
) : VoiceApi {
    override suspend fun getVoiceBackend() = backendRes
    override suspend fun getVoices() = VoicesResponse()
    override suspend fun getTranscriptionCredentials() = TranscriptionCredentialStatus()
    override suspend fun updateTranscriptionCredentials(update: TranscriptionCredentialsUpdate) = TranscriptionCredentialStatus()
    override suspend fun postVoiceToken(agentId: String?) = VoiceTokenResponse(allowed = true, token = "t")
    override suspend fun postQwenToken() = QwenTokenResponse(allowed = true, wsUrl = "/api/voice/qwen-ws")
    override suspend fun postGeminiToken() = GeminiTokenResponse(allowed = true, wsUrl = "/api/voice/gemini-ws")
}

private class FakeVaDictationPrefs : DictationPrefs {
    override val providerId: Flow<String?> = MutableStateFlow(null)
    override val language: Flow<String?> = MutableStateFlow("en-US")
    override suspend fun setProviderId(id: String?) = Unit
    override suspend fun setLanguage(code: String?) = Unit
}

private class FakeVaSocketFactory : VoiceAssistantSocketFactory {
    var connectedUrl: String? = null
    var callbacks: VoiceAssistantSocketCallbacks? = null
    val sent = mutableListOf<String>()
    var closed = false

    override fun connect(url: String, callbacks: VoiceAssistantSocketCallbacks): VoiceAssistantSocket {
        connectedUrl = url
        this.callbacks = callbacks
        callbacks.onOpen()
        return object : VoiceAssistantSocket {
            override fun sendText(text: String): Boolean {
                sent += text
                return true
            }

            override fun close(code: Int, reason: String) {
                closed = true
            }
        }
    }
}

private class FakeVaCapture : VoicePcmCapture {
    var onChunk: ((ByteArray) -> Unit)? = null
    var stopped = false
    override fun start(onChunk: (ByteArray) -> Unit) {
        this.onChunk = onChunk
    }

    override fun stop() {
        stopped = true
    }

    override fun release() {
        stopped = true
    }
}

private class FakeVaPlayback : VoicePcmPlayback {
    val played = mutableListOf<String>()
    var cleared = false
    override fun enqueueBase64(base64Pcm: String) {
        played += base64Pcm
    }

    override fun clear() {
        cleared = true
    }

    override fun release() = Unit
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class VoiceAssistantControllerTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `gemini live session connects streams audio plays reply and handles tool calls`(): Unit = runTest(UnconfinedTestDispatcher()) {
        val sockets = FakeVaSocketFactory()
        val capture = FakeVaCapture()
        val playback = FakeVaPlayback()
        val sentMessages = mutableListOf<String>()
        val controller = VoiceAssistantController(
            voiceApi = FakeVaVoiceApi(),
            voicePrefs = InMemoryVoicePrefs(VoiceSettings(geminiVoiceId = "Aoede", proactiveOpening = true)),
            dictationPrefs = FakeVaDictationPrefs(),
            baseUrlProvider = { "https://hub.example.test" },
            jwtProvider = { "jwt-123" },
            socketFactory = sockets,
            captureFactory = { capture },
            playbackFactory = { playback },
            onSendAgentMessage = { msg -> sentMessages += msg; true },
            onResolvePermission = { _, _ -> },
            scope = backgroundScope,
        )

        controller.start("Fix tests", "Working on unit tests")
        assertTrue(sockets.connectedUrl!!.startsWith("wss://hub.example.test/api/voice/gemini-ws"))
        assertTrue(sockets.connectedUrl!!.contains("voice=Aoede"))

        sockets.callbacks!!.onMessage("""{"setupComplete":{}}""")
        assertTrue(controller.state.value is VoiceAssistantState.Connected)
        assertTrue(sockets.sent.any { it.contains("[Summarize]") })

        capture.onChunk!!.invoke(byteArrayOf(1, 2, 3, 4))
        assertTrue(sockets.sent.any { it.contains("audio/pcm;rate=16000") })

        sockets.callbacks!!.onMessage("""{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm","data":"AAAA"}}]},"turnComplete":true}}""")
        assertEquals(listOf("AAAA"), playback.played)

        sockets.callbacks!!.onMessage("""{"toolCall":{"functionCalls":[{"id":"c1","name":"messageCodingAgent","args":{"message":"run gradle"}}]}}""")
        assertEquals(listOf("run gradle"), sentMessages)
        assertTrue(sockets.sent.any { it.contains("toolResponse") })

        controller.toggleMute()
        assertTrue((controller.state.value as VoiceAssistantState.Connected).muted)

        controller.stop()
        assertEquals(VoiceAssistantState.Idle, controller.state.value)
        assertTrue(sockets.closed)
        assertTrue(capture.stopped)
        Unit
    }

    @Test
    fun `status bar renders active controls and handles mute and end`() {
        var mutedToggled = false
        var ended = false
        composeRule.setContent {
            HapiTheme(darkTheme = false, dynamicColor = false) {
                VoiceStatusBar(
                    state = VoiceAssistantState.Connected(backend = "qwen-realtime", muted = false),
                    onToggleMute = { mutedToggled = true },
                    onStop = { ended = true },
                    onDismissError = {},
                )
            }
        }
        composeRule.onNodeWithTag("voice-status-bar").assertIsDisplayed()
        composeRule.onNodeWithText("Mute").performClick()
        assertTrue(mutedToggled)
        composeRule.onNodeWithText("End").performClick()
        assertTrue(ended)
    }
}
