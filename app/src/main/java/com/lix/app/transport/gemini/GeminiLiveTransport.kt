package com.lix.app.transport.gemini

import android.util.Log
import com.lix.app.domain.model.TransportEvent
import com.lix.app.domain.model.VoiceSessionConfig
import com.lix.app.domain.port.VoiceSessionTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Bidirectional WebSocket transport for Gemini Live.
 *
 * Outbound audio frames flow through a bounded drop-oldest channel (~640 ms max buffer) so
 * mobile network stalls drop stale frames instead of building up multi-second lag.
 */
class GeminiLiveTransport(
    private val okHttpClient: OkHttpClient = defaultOkHttpClient(),
) : VoiceSessionTransport {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _events = MutableSharedFlow<TransportEvent>(
        replay = 0,
        extraBufferCapacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val events: Flow<TransportEvent> = _events.asSharedFlow()

    private val _framesSent = MutableStateFlow(0L)
    override val framesSent: StateFlow<Long> = _framesSent.asStateFlow()

    private val _framesDropped = MutableStateFlow(0L)
    override val framesDropped: StateFlow<Long> = _framesDropped.asStateFlow()

    private val activeSocket = AtomicReference<WebSocket?>(null)
    private val connectGeneration = AtomicLong(0L)
    private val setupReady = AtomicBoolean(false)

    internal sealed interface OutboundPayload {
        data class AudioFrame(val pcm16kBytes: ByteArray) : OutboundPayload
        data object AudioStreamEnd : OutboundPayload
    }

    private var outboundAudioChannel: Channel<OutboundPayload>? = null
    private var senderJob: Job? = null

    override fun connect(config: VoiceSessionConfig) {
        disconnect()

        _framesSent.value = 0L
        _framesDropped.value = 0L
        setupReady.set(false)
        val generation = connectGeneration.incrementAndGet()
        val closedOrFailed = AtomicBoolean(false)

        val channel = newAudioChannel()
        outboundAudioChannel = channel

        val request = Request.Builder()
            .url(GeminiLiveConfig.buildEndpointUrl(config.apiKey))
            .build()

        val socket = okHttpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (connectGeneration.get() != generation || closedOrFailed.get()) {
                        webSocket.close(NORMAL_CLOSURE_CODE, null)
                        return
                    }
                    activeSocket.set(webSocket)
                    Log.i(TAG, "WebSocket opened (HTTP ${response.code}), sending setup")
                    _events.tryEmit(TransportEvent.Connected)
                    val setupJson = GeminiLiveProtocol.encodeSetup(config)
                    val sent = webSocket.send(setupJson)
                    if (!sent) {
                        _events.tryEmit(TransportEvent.Failure("Failed to send setup handshake"))
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (connectGeneration.get() != generation || closedOrFailed.get()) return
                    handleRawServerPayload(text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (connectGeneration.get() != generation || closedOrFailed.get()) return
                    // Gemini Live frequently sends JSON payloads as binary UTF-8 WebSocket frames.
                    handleRawServerPayload(bytes.utf8())
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(NORMAL_CLOSURE_CODE, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (connectGeneration.get() == generation && closedOrFailed.compareAndSet(false, true)) {
                        activeSocket.compareAndSet(webSocket, null)
                        setupReady.set(false)
                        stopSenderLoop()
                        Log.i(TAG, "WebSocket closed code=$code")
                        _events.tryEmit(TransportEvent.Closed(code, reason))
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (connectGeneration.get() == generation && closedOrFailed.compareAndSet(false, true)) {
                        activeSocket.compareAndSet(webSocket, null)
                        setupReady.set(false)
                        stopSenderLoop()
                        val httpDetail = response?.let { " (HTTP ${it.code} ${it.message})" }.orEmpty()
                        val rawMessage = t.message ?: "WebSocket connection failed"
                        val msg = redactKeyFromMessage(rawMessage) + httpDetail
                        Log.w(TAG, "Gemini Live socket failure http=${response?.code} error=${t.javaClass.simpleName}")
                        _events.tryEmit(TransportEvent.Failure(msg, t))
                    }
                }
            },
        )

        if (connectGeneration.get() == generation && !closedOrFailed.get()) {
            activeSocket.compareAndSet(null, socket)
            startSenderLoop(socket, channel)
        } else {
            socket.cancel()
        }
    }

    internal fun newAudioChannel() = Channel<OutboundPayload>(
        capacity = OUTBOUND_AUDIO_QUEUE_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
        onUndeliveredElement = { dropped ->
            if (dropped is OutboundPayload.AudioFrame) {
                _framesDropped.value += 1L
            }
        },
    )

    override fun sendAudio(pcm16kFrame: ByteArray, length: Int) {
        if (!setupReady.get() || length <= 0) return
        enqueueAudio(outboundAudioChannel ?: return, pcm16kFrame, length)
    }

    internal fun enqueueAudio(channel: Channel<OutboundPayload>, pcm16kFrame: ByteArray, length: Int) {
        // Copy out of the capture ring/reused buffer before crossing thread boundaries.
        val copy = pcm16kFrame.copyOf(length)
        val result = channel.trySend(OutboundPayload.AudioFrame(copy))
        if (!result.isSuccess) {
            _framesDropped.value += 1L
        }
    }

    override fun sendAudioStreamEnd() {
        if (!setupReady.get()) return
        outboundAudioChannel?.trySend(OutboundPayload.AudioStreamEnd)
    }

    override fun sendUserText(text: String) {
        val socket = activeSocket.get() ?: return
        if (!setupReady.get()) return
        val payload = GeminiLiveProtocol.encodeUserTextTurn(text)
        socket.send(payload)
    }

    override fun sendSilentDirectorDirective(directive: String) {
        val socket = activeSocket.get() ?: return
        if (!setupReady.get() || directive.isBlank()) return
        val payload = GeminiLiveProtocol.encodeSilentDirectorDirective(directive)
        val ok = socket.send(payload)
        Log.i(TAG, "Injected silent [DIRECTOR] ok=$ok")
    }

    override fun disconnect() {
        connectGeneration.incrementAndGet()
        setupReady.set(false)
        stopSenderLoop()
        val socket = activeSocket.getAndSet(null)
        if (socket != null) {
            Log.i(TAG, "Disconnecting transport (framesSent=${_framesSent.value}, framesDropped=${_framesDropped.value})")
            socket.close(NORMAL_CLOSURE_CODE, "Client disconnected")
        }
    }

    private var turnAudioBytes = 0L

    private fun handleRawServerPayload(rawJson: String) {
        val decodedEvents = try {
            GeminiLiveProtocol.decodeServerMessage(rawJson)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to decode server payload: ${e.javaClass.simpleName}")
            return
        }
        if (decodedEvents.isEmpty()) {
            if (!GeminiLiveProtocol.isBenignNoOpFrame(rawJson)) {
                Log.d(TAG, "Unhandled server frame chars=${rawJson.length}")
            }
            return
        }
        for (event in decodedEvents) {
            when (event) {
                TransportEvent.SetupComplete -> {
                    setupReady.set(true)
                    turnAudioBytes = 0L
                    Log.i(TAG, "Server setupComplete received")
                }
                is TransportEvent.AudioChunk -> {
                    turnAudioBytes += event.pcm24kBytes.size
                }
                is TransportEvent.VoiceActivity -> {
                    Log.d(TAG, "Server voiceActivity speaking=${event.speaking}")
                }
                is TransportEvent.SessionResumptionUpdated -> {
                    Log.d(TAG, "Session resumption handle updated resumable=${event.resumable}")
                }
                is TransportEvent.GoAway -> {
                    Log.w(TAG, "Server goAway received")
                }
                TransportEvent.Interrupted -> {
                    Log.w(TAG, "Server interrupted (barge-in) after $turnAudioBytes audio bytes")
                    turnAudioBytes = 0L
                }
                TransportEvent.TurnComplete -> {
                    Log.i(TAG, "Server turnComplete ($turnAudioBytes audio bytes received in turn)")
                    turnAudioBytes = 0L
                }
                is TransportEvent.Failure -> {
                    Log.e(TAG, "Server protocol failure")
                }
                else -> Unit
            }
            _events.tryEmit(event)
        }
    }

    private fun startSenderLoop(socket: WebSocket, channel: Channel<OutboundPayload>) {
        senderJob?.cancel()
        senderJob = scope.launch {
            for (payload in channel) {
                if (!isActive || activeSocket.get() !== socket) break
                when (payload) {
                    is OutboundPayload.AudioFrame -> {
                        if (socket.queueSize() > MAX_SOCKET_QUEUE_BYTES) {
                            _framesDropped.value += 1L
                            continue
                        }
                        val jsonFrame = GeminiLiveProtocol.encodeRealtimeAudio(payload.pcm16kBytes)
                        if (socket.send(jsonFrame)) {
                            _framesSent.value += 1L
                        } else {
                            _framesDropped.value += 1L
                        }
                    }

                    OutboundPayload.AudioStreamEnd -> {
                        val ok = socket.send(GeminiLiveProtocol.encodeAudioStreamEnd())
                        Log.d(TAG, "Sent realtimeInput.audioStreamEnd ok=$ok")
                    }
                }
            }
        }
    }

    private fun stopSenderLoop() {
        senderJob?.cancel()
        senderJob = null
        outboundAudioChannel?.close()
        outboundAudioChannel = null
    }

    companion object {
        private const val TAG = "GeminiLiveTransport"
        private const val NORMAL_CLOSURE_CODE = 1000

        /** 32 frames * 20 ms = 640 ms outbound audio queue (headroom for 15-frame pre-roll bursts). */
        private const val OUTBOUND_AUDIO_QUEUE_CAPACITY = 32

        /** Cap OkHttp's internal write queue (~64 KB) to prevent latency snowball on bad links. */
        private const val MAX_SOCKET_QUEUE_BYTES = 64L * 1024L

        private val KEY_QUERY_REGEX = Regex("([?&]key=)[^&\\s\"'<>]+", RegexOption.IGNORE_CASE)

        internal fun redactKeyFromMessage(message: String): String =
            KEY_QUERY_REGEX.replace(message, "$1[REDACTED]")

        fun defaultOkHttpClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .pingInterval(15, TimeUnit.SECONDS)
                .build()
    }
}
