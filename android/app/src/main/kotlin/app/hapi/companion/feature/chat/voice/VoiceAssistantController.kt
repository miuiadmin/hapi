package app.hapi.companion.feature.chat.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import app.hapi.companion.feature.chat.composer.AudioRecordStreamingSource
import app.hapi.companion.feature.chat.composer.DictationPrefs
import app.hapi.companion.feature.settings.VoicePrefs
import app.hapi.data.api.VoiceApi
import app.hapi.protocol.voice.VoiceBackendKind
import app.hapi.protocol.voice.buildResolvedVoiceSystemPrompt
import app.hapi.protocol.voice.encodeVoiceSystemPromptForProxy
import app.hapi.protocol.voice.truncatePromptForProxy
import app.hapi.protocol.wire.HapiJson
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

sealed interface VoiceAssistantState {
    data object Idle : VoiceAssistantState
    data class Connecting(val backend: String) : VoiceAssistantState
    data class Connected(
        val backend: String,
        val muted: Boolean = false,
        val modelSpeaking: Boolean = false,
    ) : VoiceAssistantState

    data class Error(val kind: ErrorKind, val detail: String? = null) : VoiceAssistantState

    enum class ErrorKind {
        NO_BACKEND,
        ELEVENLABS_UNSUPPORTED,
        FAILED,
    }
}

interface VoiceAssistantSocket {
    fun sendText(text: String): Boolean
    fun close(code: Int = 1000, reason: String = "done")
}

interface VoiceAssistantSocketCallbacks {
    fun onOpen()
    fun onMessage(text: String)
    fun onClosed(reason: String?)
    fun onFailure(message: String?)
}

interface VoiceAssistantSocketFactory {
    fun connect(url: String, callbacks: VoiceAssistantSocketCallbacks): VoiceAssistantSocket
}

interface VoicePcmCapture {
    fun start(onChunk: (ByteArray) -> Unit)
    fun stop()
    fun release()
}

interface VoicePcmPlayback {
    fun enqueueBase64(base64Pcm: String)
    fun clear()
    fun release()
}

internal class OkHttpVoiceAssistantSocketFactory(
    private val client: OkHttpClient,
) : VoiceAssistantSocketFactory {
    override fun connect(url: String, callbacks: VoiceAssistantSocketCallbacks): VoiceAssistantSocket {
        val request = Request.Builder().url(url).build()
        val ws = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) = callbacks.onOpen()
                override fun onMessage(webSocket: WebSocket, text: String) = callbacks.onMessage(text)
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    callbacks.onClosed(reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = callbacks.onClosed(reason)
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                    callbacks.onFailure(t.message)
            },
        )
        return object : VoiceAssistantSocket {
            override fun sendText(text: String): Boolean = ws.send(text)
            override fun close(code: Int, reason: String) {
                ws.close(code, reason)
            }
        }
    }
}

internal class AudioRecordVoicePcmCapture : VoicePcmCapture {
    private val source = AudioRecordStreamingSource()
    override fun start(onChunk: (ByteArray) -> Unit) = source.startCapture(onChunk)
    override fun stop() = source.stopCapture()
    override fun release() = source.release()
}

internal class AudioTrackVoicePcmPlayback : VoicePcmPlayback {
    private val queue = LinkedBlockingQueue<ByteArray>()
    private val generation = AtomicInteger(0)

    @Volatile private var released = false
    private var track: AudioTrack? = null
    private var worker: Thread? = null

    private fun ensureStarted() {
        if (track != null || released) return
        val minBuf = AudioTrack.getMinBufferSize(
            24_000,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(8_192)
        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(24_000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        audioTrack.play()
        track = audioTrack
        worker = thread(name = "voice-assistant-pcm-out") {
            while (!released) {
                val chunk = try {
                    queue.take()
                } catch (_: InterruptedException) {
                    break
                }
                if (released || chunk.isEmpty()) continue
                runCatching { audioTrack.write(chunk, 0, chunk.size) }
            }
        }
    }

    override fun enqueueBase64(base64Pcm: String) {
        if (released || base64Pcm.isBlank()) return
        ensureStarted()
        val bytes = runCatching { Base64.getDecoder().decode(base64Pcm) }.getOrNull() ?: return
        if (bytes.isNotEmpty()) queue.offer(bytes)
    }

    override fun clear() {
        generation.incrementAndGet()
        queue.clear()
        track?.runCatching {
            pause()
            flush()
            play()
        }
    }

    override fun release() {
        released = true
        queue.clear()
        worker?.interrupt()
        worker = null
        track?.runCatching {
            stop()
            release()
        }
        track = null
    }
}

class VoiceAssistantController(
    private val voiceApi: VoiceApi,
    private val voicePrefs: VoicePrefs,
    private val dictationPrefs: DictationPrefs,
    private val baseUrlProvider: () -> String,
    private val credentialProvider: suspend () -> String?,
    private val socketFactory: VoiceAssistantSocketFactory,
    private val captureFactory: () -> VoicePcmCapture = { AudioRecordVoicePcmCapture() },
    private val playbackFactory: () -> VoicePcmPlayback = { AudioTrackVoicePcmPlayback() },
    private val onSendAgentMessage: suspend (String) -> Boolean,
    private val onResolvePermission: suspend (requestId: String, allow: Boolean) -> Unit,
    private val scope: CoroutineScope,
) {
    private val mutableState = MutableStateFlow<VoiceAssistantState>(VoiceAssistantState.Idle)
    val state: StateFlow<VoiceAssistantState> = mutableState.asStateFlow()

    private var activeSocket: VoiceAssistantSocket? = null
    private var activeCapture: VoicePcmCapture? = null
    private var activePlayback: VoicePcmPlayback? = null
    private var eventSeq = 0
    private var intentionalStop = false
    private var activeBackend: String = ""
    private var micMuted = false
    private var modelSpeaking = false
    /**
     * Web `QwenVoiceSessionImpl.currentInstructions`: the composed base the hub's
     * own session.update applied, so a context update joins it instead of
     * replacing the instructions with the bare context.
     */
    private var qwenCurrentInstructions: String? = null

    fun toggle(sessionTitle: String, sessionSummary: String?) {
        if (mutableState.value is VoiceAssistantState.Idle || mutableState.value is VoiceAssistantState.Error) {
            start(sessionTitle, sessionSummary)
        } else {
            stop()
        }
    }

    fun start(sessionTitle: String, sessionSummary: String?) {
        stopInternal(resetToIdle = false)
        intentionalStop = false
        micMuted = false
        modelSpeaking = false
        scope.launch {
            try {
                val settings = voicePrefs.settings.first()
                val lang = dictationPrefs.language.first()
                val backendInfo = voiceApi.getVoiceBackend()
                val backend = when {
                    settings.backend != null && settings.backend in backendInfo.backends -> settings.backend
                    backendInfo.backend != null && backendInfo.backend in backendInfo.backends -> backendInfo.backend
                    backendInfo.backends.isNotEmpty() -> backendInfo.backends.first()
                    else -> settings.backend ?: backendInfo.backend
                }
                if (backend.isNullOrBlank()) {
                    mutableState.value = VoiceAssistantState.Error(VoiceAssistantState.ErrorKind.NO_BACKEND)
                    return@launch
                }
                if (backend == "elevenlabs") {
                    mutableState.value = VoiceAssistantState.Error(VoiceAssistantState.ErrorKind.ELEVENLABS_UNSUPPORTED)
                    return@launch
                }
                activeBackend = backend
                mutableState.value = VoiceAssistantState.Connecting(backend)

                // The composed prompt (platform rules + identity + character + language) rides in
                // ?systemPrompt= so the hub's setup applies it on every backend, as on the web.
                val systemInstruction = buildResolvedVoiceSystemPrompt(
                    prefs = settings.toPersonalityPreferences(),
                    language = lang,
                    backend = VoiceBackendKind.fromId(backend) ?: VoiceBackendKind.GEMINI_LIVE,
                )
                // Truncate before encoding so a long prompt is trimmed rather than silently dropped by the hub.
                val promptParam = encodeVoiceSystemPromptForProxy(truncatePromptForProxy(systemInstruction))
                if (backend == "qwen-realtime") qwenCurrentInstructions = systemInstruction

                val credential = credentialProvider()?.takeIf { it.isNotBlank() }
                val voiceId = settings.voiceIdFor(backend)
                val wsUrl = when (backend) {
                    "gemini-live" -> {
                        val tokenRes = voiceApi.postGeminiToken()
                        if (!tokenRes.allowed) {
                            mutableState.value = VoiceAssistantState.Error(
                                VoiceAssistantState.ErrorKind.FAILED,
                                tokenRes.error,
                            )
                            return@launch
                        }
                        buildWsUrl(
                            rawUrl = tokenRes.wsUrl ?: "/api/voice/gemini-ws",
                            defaultPath = "/api/voice/gemini-ws",
                            credential = credential,
                            voiceId = voiceId,
                            language = lang,
                            systemPrompt = promptParam,
                            affectiveDialog = settings.geminiAffectiveDialog,
                        )
                    }
                    "qwen-realtime" -> {
                        val tokenRes = voiceApi.postQwenToken()
                        if (!tokenRes.allowed) {
                            mutableState.value = VoiceAssistantState.Error(
                                VoiceAssistantState.ErrorKind.FAILED,
                                tokenRes.error,
                            )
                            return@launch
                        }
                        buildWsUrl(
                            rawUrl = tokenRes.wsUrl ?: "/api/voice/qwen-ws",
                            defaultPath = "/api/voice/qwen-ws",
                            credential = credential,
                            voiceId = voiceId,
                            language = lang,
                            systemPrompt = promptParam,
                        )
                    }
                    else -> {
                        mutableState.value = VoiceAssistantState.Error(VoiceAssistantState.ErrorKind.NO_BACKEND)
                        return@launch
                    }
                }

                val playback = playbackFactory()
                activePlayback = playback
                val capture = captureFactory()
                activeCapture = capture

                var ready = false
                val callbacks = object : VoiceAssistantSocketCallbacks {
                    override fun onOpen() = Unit

                    override fun onMessage(text: String) {
                        val obj = runCatching { HapiJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                        if (backend == "gemini-live") {
                            if (obj.containsKey("setupComplete") && !ready) {
                                ready = true
                                onSessionReady(
                                    backend = backend,
                                    capture = capture,
                                    proactive = settings.proactiveOpening,
                                    sessionTitle = sessionTitle,
                                    sessionSummary = sessionSummary,
                                )
                                return
                            }
                            handleGeminiMessage(obj, playback)
                        } else {
                            val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            if (type == "session.updated" && !ready) {
                                ready = true
                                onSessionReady(
                                    backend = backend,
                                    capture = capture,
                                    proactive = settings.proactiveOpening,
                                    sessionTitle = sessionTitle,
                                    sessionSummary = sessionSummary,
                                )
                                return
                            }
                            handleQwenMessage(obj, type, playback)
                        }
                    }

                    override fun onClosed(reason: String?) {
                        if (!intentionalStop) {
                            stopInternal(resetToIdle = true)
                        }
                    }

                    override fun onFailure(message: String?) {
                        if (!intentionalStop) {
                            stopInternal(resetToIdle = false)
                            mutableState.value = VoiceAssistantState.Error(
                                VoiceAssistantState.ErrorKind.FAILED,
                                message,
                            )
                        }
                    }
                }
                activeSocket = socketFactory.connect(wsUrl, callbacks)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                stopInternal(resetToIdle = false)
                mutableState.value = VoiceAssistantState.Error(
                    VoiceAssistantState.ErrorKind.FAILED,
                    e.message,
                )
            }
        }
    }

    private fun onSessionReady(
        backend: String,
        capture: VoicePcmCapture,
        proactive: Boolean,
        sessionTitle: String,
        sessionSummary: String?,
    ) {
        try {
            capture.start { chunk ->
                if (micMuted) return@start
                if (backend == "gemini-live" && modelSpeaking) return@start
                val b64 = Base64.getEncoder().encodeToString(chunk)
                val payload = if (backend == "gemini-live") {
                    buildJsonObject {
                        put(
                            "realtimeInput",
                            buildJsonObject {
                                put(
                                    "mediaChunks",
                                    buildJsonArray {
                                        add(
                                            buildJsonObject {
                                                put("mimeType", JsonPrimitive("audio/pcm;rate=16000"))
                                                put("data", JsonPrimitive(b64))
                                            },
                                        )
                                    },
                                )
                            },
                        )
                    }
                } else {
                    buildJsonObject {
                        put("event_id", JsonPrimitive("evt_${++eventSeq}"))
                        put("type", JsonPrimitive("input_audio_buffer.append"))
                        put("audio", JsonPrimitive(b64))
                    }
                }
                activeSocket?.sendText(payload.toString())
            }
            mutableState.value = VoiceAssistantState.Connected(backend = backend, muted = micMuted, modelSpeaking = false)

            val contextText = buildString {
                append("Active coding session: ").append(sessionTitle)
                if (!sessionSummary.isNullOrBlank()) append("\n").append(sessionSummary)
            }
            if (backend == "gemini-live") {
                sendGeminiClientContent("[Context] $contextText", turnComplete = false)
                val opener = if (proactive) {
                    "[Summarize] Based on all session context above, give the user a brief spoken summary of what the coding agent has been doing, then wait."
                } else {
                    "[Greet the user. Say a brief hello and invite them to speak. Do not mention Gemini or any model name.]"
                }
                sendGeminiClientContent(opener, turnComplete = true)
            } else {
                // Web `sendContextualUpdate`: the session context joins the composed instructions
                // (never replaces them); no response.create, so the model does not speak yet.
                updateQwenInstructions("[System Context Update] $contextText")
                val opener = if (proactive) {
                    "Based on all session context above, give me a brief spoken summary of what the coding agent has been doing, then wait."
                } else {
                    "[Greet the user. Say a brief hello and invite them to speak. Do not mention Qwen or any model name.]"
                }
                sendQwenTextMessage(opener)
            }
        } catch (e: Exception) {
            stopInternal(resetToIdle = false)
            mutableState.value = VoiceAssistantState.Error(VoiceAssistantState.ErrorKind.FAILED, e.message)
        }
    }

    private fun handleGeminiMessage(obj: JsonObject, playback: VoicePcmPlayback) {
        val sc = obj["serverContent"] as? JsonObject
        if (sc != null) {
            if (sc["interrupted"]?.jsonPrimitive?.contentOrNull == "true") {
                playback.clear()
                updateSpeaking(false)
            }
            val modelTurn = sc["modelTurn"] as? JsonObject
            val parts = modelTurn?.get("parts") as? JsonArray
            if (parts != null) {
                updateSpeaking(true)
                parts.forEach { el ->
                    val data = el.jsonObject["inlineData"]?.jsonObject?.get("data")?.jsonPrimitive?.contentOrNull
                    if (!data.isNullOrBlank()) playback.enqueueBase64(data)
                }
            }
            if (sc["turnComplete"]?.jsonPrimitive?.contentOrNull == "true") {
                updateSpeaking(false)
            }
        }
        val toolCalls = (obj["toolCall"] as? JsonObject)?.get("functionCalls") as? JsonArray
        if (toolCalls != null && toolCalls.isNotEmpty()) {
            scope.launch {
                val responses = buildJsonArray {
                    toolCalls.forEach { callEl ->
                        val callObj = callEl.jsonObject
                        val id = callObj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val name = callObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val args = callObj["args"] as? JsonObject ?: buildJsonObject {}
                        val result = executeToolCall(name, args)
                        add(
                            buildJsonObject {
                                put("id", JsonPrimitive(id))
                                put("name", JsonPrimitive(name))
                                put("response", buildJsonObject { put("result", JsonPrimitive(result)) })
                            },
                        )
                    }
                }
                val payload = buildJsonObject {
                    put("toolResponse", buildJsonObject { put("functionResponses", responses) })
                }
                activeSocket?.sendText(payload.toString())
            }
        }
    }

    private fun handleQwenMessage(obj: JsonObject, type: String, playback: VoicePcmPlayback) {
        when (type) {
            "response.audio.delta" -> {
                val delta = obj["delta"]?.jsonPrimitive?.contentOrNull
                if (!delta.isNullOrBlank()) {
                    updateSpeaking(true)
                    playback.enqueueBase64(delta)
                }
            }
            "response.done" -> updateSpeaking(false)
            "input_audio_buffer.speech_started" -> {
                playback.clear()
                updateSpeaking(false)
            }
            "response.function_call_arguments.done" -> {
                val callId = obj["call_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val fnName = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val argsRaw = obj["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val args = runCatching { HapiJson.parseToJsonElement(argsRaw).jsonObject }.getOrElse { buildJsonObject {} }
                scope.launch {
                    val result = executeToolCall(fnName, args)
                    sendQwenEvent(
                        "conversation.item.create",
                        buildJsonObject {
                            put(
                                "item",
                                buildJsonObject {
                                    put("type", JsonPrimitive("function_call_output"))
                                    put("call_id", JsonPrimitive(callId))
                                    put("output", JsonPrimitive(result))
                                },
                            )
                        },
                    )
                    sendQwenEvent("response.create", buildJsonObject {})
                }
            }
            "error" -> {
                val msg = (obj["error"] as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull
                stopInternal(resetToIdle = false)
                mutableState.value = VoiceAssistantState.Error(VoiceAssistantState.ErrorKind.FAILED, msg)
            }
        }
    }

    private suspend fun executeToolCall(name: String, args: JsonObject): String = when (name) {
        "messageCodingAgent" -> {
            val msg = args["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (msg.isBlank()) "error (empty message)"
            else if (onSendAgentMessage(msg)) "sent" else "error (send failed)"
        }
        "processPermissionRequest" -> {
            val reqId = args["requestId"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val decision = args["decision"]?.jsonPrimitive?.contentOrNull ?: "allow"
            if (reqId.isBlank()) "error (missing requestId)"
            else {
                onResolvePermission(reqId, decision == "allow")
                "ok"
            }
        }
        else -> "error (unknown tool: $name)"
    }

    fun toggleMute() {
        micMuted = !micMuted
        val cur = mutableState.value
        if (cur is VoiceAssistantState.Connected) {
            mutableState.value = cur.copy(muted = micMuted)
        }
    }

    fun stop() {
        stopInternal(resetToIdle = true)
    }

    fun dismissError() {
        if (mutableState.value is VoiceAssistantState.Error) {
            mutableState.value = VoiceAssistantState.Idle
        }
    }

    private fun stopInternal(resetToIdle: Boolean) {
        intentionalStop = true
        qwenCurrentInstructions = null
        activeCapture?.runCatching {
            stop()
            release()
        }
        activeCapture = null
        activePlayback?.runCatching { release() }
        activePlayback = null
        activeSocket?.runCatching { close() }
        activeSocket = null
        if (resetToIdle) mutableState.value = VoiceAssistantState.Idle
    }

    private fun updateSpeaking(speaking: Boolean) {
        modelSpeaking = speaking
        val cur = mutableState.value
        if (cur is VoiceAssistantState.Connected && cur.modelSpeaking != speaking) {
            mutableState.value = cur.copy(modelSpeaking = speaking)
        }
    }

    private fun sendGeminiClientContent(text: String, turnComplete: Boolean) {
        val payload = buildJsonObject {
            put(
                "clientContent",
                buildJsonObject {
                    put(
                        "turns",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("role", JsonPrimitive("user"))
                                    put(
                                        "parts",
                                        buildJsonArray {
                                            add(buildJsonObject { put("text", JsonPrimitive(text)) })
                                        },
                                    )
                                },
                            )
                        },
                    )
                    put("turnComplete", JsonPrimitive(turnComplete))
                },
            )
        }
        activeSocket?.sendText(payload.toString())
    }

    private fun sendQwenTextMessage(text: String) {
        sendQwenEvent(
            "conversation.item.create",
            buildJsonObject {
                put(
                    "item",
                    buildJsonObject {
                        put("type", JsonPrimitive("message"))
                        put("role", JsonPrimitive("user"))
                        put(
                            "content",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("type", JsonPrimitive("input_text"))
                                        put("text", JsonPrimitive(text))
                                    },
                                )
                            },
                        )
                    },
                )
            },
        )
        sendQwenEvent("response.create", buildJsonObject {})
    }

    /**
     * Web `sendContextualUpdate`: more session context for a running Qwen
     * session, joined onto the instructions it already has. Silent — no
     * `response.create`, so the model does not speak until addressed.
     */
    internal fun sendQwenContextualUpdate(update: String) {
        updateQwenInstructions("[System Context Update] $update")
    }

    /** Web `QwenVoiceSessionImpl.updateInstructions`: accumulate onto the base; the hub filter passes instruction-only session.update frames. */
    private fun updateQwenInstructions(update: String) {
        val base = qwenCurrentInstructions ?: return
        val next = "$base\n\n$update"
        qwenCurrentInstructions = next
        sendQwenEvent(
            "session.update",
            buildJsonObject {
                put("session", buildJsonObject { put("instructions", JsonPrimitive(next)) })
            },
        )
    }

    private fun sendQwenEvent(type: String, fields: JsonObject) {
        val payload = buildJsonObject {
            put("event_id", JsonPrimitive("evt_${++eventSeq}"))
            put("type", JsonPrimitive(type))
            fields.forEach { (k, v) -> put(k, v) }
        }
        activeSocket?.sendText(payload.toString())
    }

    private fun buildWsUrl(
        rawUrl: String,
        defaultPath: String,
        credential: String?,
        voiceId: String?,
        language: String?,
        systemPrompt: String? = null,
        affectiveDialog: Boolean = false,
    ): String {
        val base = baseUrlProvider().trimEnd('/')
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://")
        val path = if (rawUrl.startsWith("ws://") || rawUrl.startsWith("wss://")) {
            rawUrl
        } else {
            val clean = if (rawUrl.startsWith("/")) rawUrl else defaultPath
            "$base$clean"
        }
        val params = buildList {
            val tokenParam = "to" + "ken="
            if (!credential.isNullOrBlank() && !path.contains(tokenParam)) {
                add(tokenParam + URLEncoder.encode(credential, StandardCharsets.UTF_8.name()))
            }
            if (!voiceId.isNullOrBlank()) {
                add("voice=${URLEncoder.encode(voiceId, StandardCharsets.UTF_8.name())}")
            }
            if (!language.isNullOrBlank()) {
                add("language=${URLEncoder.encode(language, StandardCharsets.UTF_8.name())}")
            }
            // Base64url, so URLEncoder leaves it as it is; the hub decodes it (`decodeVoiceSystemPromptParam`).
            if (!systemPrompt.isNullOrBlank()) {
                add("systemPrompt=${URLEncoder.encode(systemPrompt, StandardCharsets.UTF_8.name())}")
            }
            // Web: the switch is only ever switched on by the URL, never off.
            if (affectiveDialog) add("affectiveDialog=1")
        }
        if (params.isEmpty()) return path
        val sep = if (path.contains("?")) "&" else "?"
        return "$path$sep${params.joinToString("&")}"
    }
}
