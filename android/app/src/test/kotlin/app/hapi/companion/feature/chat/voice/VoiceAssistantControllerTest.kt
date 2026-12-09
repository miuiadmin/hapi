package app.hapi.companion.feature.chat.voice

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.hapi.companion.feature.chat.composer.DictationPrefs
import app.hapi.companion.feature.settings.InMemoryVoicePrefs
import app.hapi.companion.feature.settings.VoicePersonalityPreset
import app.hapi.companion.feature.settings.VoiceSettings
import app.hapi.companion.ui.theme.HapiTheme
import app.hapi.data.api.VoiceApi
import app.hapi.protocol.voice.DEFAULT_VOICE_CHARACTER
import app.hapi.protocol.voice.VoiceBackendKind
import app.hapi.protocol.voice.VoicePersonalityPresetId
import app.hapi.protocol.voice.buildResolvedVoiceSystemPrompt
import app.hapi.protocol.voice.getPresetDeliverySnippet
import app.hapi.protocol.voice.truncatePromptForProxy
import app.hapi.protocol.voice.utf8ByteLength
import app.hapi.protocol.wire.GeminiTokenResponse
import app.hapi.protocol.wire.HapiJson
import app.hapi.protocol.wire.QwenTokenResponse
import app.hapi.protocol.wire.TranscriptionCredentialStatus
import app.hapi.protocol.wire.TranscriptionCredentialsUpdate
import app.hapi.protocol.wire.VoiceBackendResponse
import app.hapi.protocol.wire.VoiceTokenResponse
import app.hapi.protocol.wire.VoicesResponse
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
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
            credentialProvider = { "credential-123" },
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
    fun `gemini url carries the composed system prompt and the affective dialog switch`(): Unit = runTest(UnconfinedTestDispatcher()) {
        val sockets = FakeVaSocketFactory()
        val settings = VoiceSettings(
            geminiVoiceId = "Aoede",
            preset = VoicePersonalityPreset.WARM,
            identity = "# Identity\n\nYou are Ada.",
        )
        val controller = VoiceAssistantController(
            voiceApi = FakeVaVoiceApi(),
            voicePrefs = InMemoryVoicePrefs(settings),
            dictationPrefs = FakeVaDictationPrefs(),
            baseUrlProvider = { "https://hub.example.test" },
            credentialProvider = { "credential-123" },
            socketFactory = sockets,
            captureFactory = { FakeVaCapture() },
            playbackFactory = { FakeVaPlayback() },
            onSendAgentMessage = { true },
            onResolvePermission = { _, _ -> },
            scope = backgroundScope,
        )

        controller.start("Fix tests", null)
        val url = URI(sockets.connectedUrl!!)
        assertEquals("/api/voice/gemini-ws", url.path)
        val query = parseQuery(url.query)
        // The web's `buildResolvedVoiceSystemPrompt` for the same layers, language and backend.
        val expected = buildResolvedVoiceSystemPrompt(settings.toPersonalityPreferences(), "en-US", VoiceBackendKind.GEMINI_LIVE)
        assertTrue(expected.contains("You are Ada."))
        // An empty character takes the default character with the warm preset's delivery text under it.
        assertTrue(expected.contains(DEFAULT_VOICE_CHARACTER))
        assertTrue(expected.contains(getPresetDeliverySnippet(VoicePersonalityPresetId.WARM)))
        val encoded = query.getValue("systemPrompt")
        assertFalse(encoded.any { it == '+' || it == '/' || it == '=' }, "base64url without padding, as the hub decodes it")
        assertEquals(expected, String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8))
        assertEquals("1", query["affectiveDialog"])
        assertEquals("Aoede", query["voice"])
        assertEquals("en-US", query["language"])
        assertEquals("credential-123", query["token"])
        Unit
    }

    @Test
    fun `affective dialog off leaves the switch out of the gemini url`(): Unit = runTest(UnconfinedTestDispatcher()) {
        val sockets = FakeVaSocketFactory()
        val controller = VoiceAssistantController(
            voiceApi = FakeVaVoiceApi(),
            voicePrefs = InMemoryVoicePrefs(VoiceSettings(geminiAffectiveDialog = false)),
            dictationPrefs = FakeVaDictationPrefs(),
            baseUrlProvider = { "https://hub.example.test" },
            credentialProvider = { null },
            socketFactory = sockets,
            captureFactory = { FakeVaCapture() },
            playbackFactory = { FakeVaPlayback() },
            onSendAgentMessage = { true },
            onResolvePermission = { _, _ -> },
            scope = backgroundScope,
        )
        controller.start("Fix tests", null)
        assertFalse(sockets.connectedUrl!!.contains("affectiveDialog"))
        assertFalse(sockets.connectedUrl!!.contains("to" + "ken="))
        Unit
    }

    @Test
    fun `qwen session joins the context onto the composed instructions instead of replacing them`(): Unit = runTest(UnconfinedTestDispatcher()) {
        val sockets = FakeVaSocketFactory()
        val settings = VoiceSettings(qwenVoiceId = "Cherry", preset = VoicePersonalityPreset.CALM, character = "Terse.")
        val controller = VoiceAssistantController(
            voiceApi = FakeVaVoiceApi(backendRes = VoiceBackendResponse(backend = "qwen-realtime", backends = listOf("qwen-realtime"))),
            voicePrefs = InMemoryVoicePrefs(settings),
            dictationPrefs = FakeVaDictationPrefs(),
            baseUrlProvider = { "https://hub.example.test" },
            credentialProvider = { "credential-123" },
            socketFactory = sockets,
            captureFactory = { FakeVaCapture() },
            playbackFactory = { FakeVaPlayback() },
            onSendAgentMessage = { true },
            onResolvePermission = { _, _ -> },
            scope = backgroundScope,
        )

        controller.start("Fix tests", "Working on unit tests")
        val query = parseQuery(URI(sockets.connectedUrl!!).query)
        val base = buildResolvedVoiceSystemPrompt(settings.toPersonalityPreferences(), "en-US", VoiceBackendKind.QWEN_REALTIME)
        assertTrue(base.contains("Terse."))
        assertFalse(base.contains("Speak slowly and deliberately."), "an explicit character keeps the preset's delivery text out")
        assertEquals(base, String(Base64.getUrlDecoder().decode(query.getValue("systemPrompt")), StandardCharsets.UTF_8))
        assertEquals("Cherry", query["voice"])
        assertFalse(query.containsKey("affectiveDialog"))

        // Before the hub's ack nothing is sent; the context follows session.updated, as on the web.
        assertTrue(sessionUpdateInstructions(sockets.sent).isEmpty())
        sockets.callbacks!!.onMessage("""{"type":"session.updated"}""")
        assertTrue(controller.state.value is VoiceAssistantState.Connected)

        val first = sessionUpdateInstructions(sockets.sent)
        assertEquals(1, first.size)
        assertTrue(first[0].startsWith(base), "the composed base is kept, not replaced by the bare context")
        assertEquals("$base\n\n[System Context Update] Active coding session: Fix tests\nWorking on unit tests", first[0])

        controller.sendQwenContextualUpdate("Agent finished: tests pass")
        val second = sessionUpdateInstructions(sockets.sent)
        assertEquals(2, second.size)
        assertEquals("${first[0]}\n\n[System Context Update] Agent finished: tests pass", second[1])

        controller.sendQwenContextualUpdate("Permission requested: bash")
        val third = sessionUpdateInstructions(sockets.sent)
        assertEquals(3, third.size)
        assertEquals("${second[1]}\n\n[System Context Update] Permission requested: bash", third[2])

        // Instruction-only session.update frames are the ones the hub's filter forwards to DashScope.
        for (frame in sockets.sent) {
            val obj = HapiJson.parseToJsonElement(frame).jsonObject
            if (obj["type"]?.jsonPrimitive?.contentOrNull == "session.update") {
                assertEquals(listOf("instructions"), obj["session"]!!.jsonObject.keys.toList())
            }
        }
        // The context never asks for a response: only the opener does, once.
        assertEquals(1, sockets.sent.count { it.contains("\"type\":\"response.create\"") })
        assertTrue(sockets.sent.any { it.contains("[Greet the user") })
        Unit
    }

    @Test
    fun `a long persona is trimmed to the proxy budget before encoding`(): Unit = runTest(UnconfinedTestDispatcher()) {
        val sockets = FakeVaSocketFactory()
        val controller = VoiceAssistantController(
            voiceApi = FakeVaVoiceApi(),
            voicePrefs = InMemoryVoicePrefs(VoiceSettings(identity = "é".repeat(9_000))),
            dictationPrefs = FakeVaDictationPrefs(),
            baseUrlProvider = { "https://hub.example.test" },
            credentialProvider = { "credential-123" },
            socketFactory = sockets,
            captureFactory = { FakeVaCapture() },
            playbackFactory = { FakeVaPlayback() },
            onSendAgentMessage = { true },
            onResolvePermission = { _, _ -> },
            scope = backgroundScope,
        )
        controller.start("Fix tests", null)
        val decoded = String(Base64.getUrlDecoder().decode(parseQuery(URI(sockets.connectedUrl!!).query).getValue("systemPrompt")), StandardCharsets.UTF_8)
        val expected = buildResolvedVoiceSystemPrompt(VoiceSettings(identity = "é".repeat(9_000)).toPersonalityPreferences(), "en-US", VoiceBackendKind.GEMINI_LIVE)
        assertTrue(utf8ByteLength(expected) > 9_000)
        assertEquals(truncatePromptForProxy(expected), decoded)
        // At most the replacement character of a cut sequence over the 9 000-byte budget.
        assertTrue(utf8ByteLength(decoded) <= 9_004)
        assertTrue(decoded.startsWith("# CRITICAL RULE - Tool Usage"))
        Unit
    }

    private fun parseQuery(query: String): Map<String, String> =
        query.split('&').filter { it.isNotEmpty() }.associate { pair ->
            val index = pair.indexOf('=')
            URLDecoder.decode(pair.substring(0, index), StandardCharsets.UTF_8.name()) to
                URLDecoder.decode(pair.substring(index + 1), StandardCharsets.UTF_8.name())
        }

    /** The `session.instructions` of every session.update frame the socket was handed, in order. */
    private fun sessionUpdateInstructions(sent: List<String>): List<String> = sent.mapNotNull { frame ->
        val obj = runCatching { HapiJson.parseToJsonElement(frame).jsonObject }.getOrNull() ?: return@mapNotNull null
        if (obj["type"]?.jsonPrimitive?.contentOrNull != "session.update") return@mapNotNull null
        obj["session"]!!.jsonObject["instructions"]!!.jsonPrimitive.content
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
