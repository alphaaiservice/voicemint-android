package com.alphaaiservice.voicemint.core

/** The socket, as the session needs it (OkHttp on Android, a fake in tests). */
interface LiveTransport {
    /** Open the socket; report through [listener] (any thread). */
    fun connect(url: String, protocols: List<String>, listener: TransportListener)
    fun sendText(text: String)
    fun sendBinary(bytes: ByteArray)
    fun close(code: Int)
}

interface TransportListener {
    fun onOpen()
    fun onText(text: String)
    fun onBinary(bytes: ByteArray)
    /** The server closed the socket with [code]. */
    fun onClosed(code: Int)
    /** The network failed (no close code: treated as 1006). */
    fun onFailure(error: Throwable?)
}

/** Microphone + speaker (AudioRecord/AudioTrack on Android, a fake in tests). */
interface AudioEngine {
    fun hasPermission(): Boolean
    /** Start capture at [rateIn] and playback at [rateOut]; throw when the device refuses. */
    fun start(rateIn: Int, rateOut: Int, callbacks: AudioCallbacks)
    fun play(pcm: ByteArray, rate: Int)
    /** Drop all queued and buffered playback now (barge-in). */
    fun flush()
    /** Release everything; safe to call any number of times, also before [start]. Must not block. */
    fun stop()
}

interface AudioCallbacks {
    /** One PCM16 LE frame at the start's rateIn. */
    fun onMicFrame(pcm: ByteArray)
    /** The playback queue drained. */
    fun onPlaybackIdle()
    /** The OS took the audio (incoming call, focus lost). */
    fun onInterrupted()
    /** The audio engine died mid-session. */
    fun onAudioFailure(error: Throwable?)
}

fun interface EventSink {
    /** Called with the session's lock held: hand the event off, never block or call back into the session. */
    fun emit(event: VoiceMintEvent)
}

/**
 * The session state machine (protocol/MOBILE-PROTOCOL.md rule C4), platform-free:
 * the socket and the audio are injected, events go to [sink]. Every entry
 * point is synchronized, so the socket thread, the audio threads and the
 * app may all call in. Scenario vectors: protocol/test-vectors/scenarios.json.
 */
class SessionCore(
    private val token: String,
    private val wsUrl: String,
    private val transport: LiveTransport,
    private val audio: AudioEngine,
    private val sink: EventSink,
) : TransportListener, AudioCallbacks {
    private var started = false
    private var done = false
    private var live = false
    private var muted = false
    private var socketCreated = false
    private var socketOpen = false
    private var remoteClosed = false
    private var serverMessage: String? = null
    private var rateOut = Protocol.DEFAULT_RATE_OUT

    var state: SessionState? = null
        private set
    var sessionId: String? = null
        private set

    val isMuted: Boolean @Synchronized get() = muted

    @Synchronized
    fun start() {
        if (started || done) return
        started = true
        setState(SessionState.CONNECTING)
        if (!Protocol.isLiveToken(token)) return fail(VoiceMintError(ErrorKind.INVALID_TOKEN, null, null), local = true)
        val permitted = try {
            audio.hasPermission()
        } catch (_: Exception) {
            false
        }
        if (!permitted) return fail(VoiceMintError(ErrorKind.MIC_DENIED, null, null), local = true)
        socketCreated = true
        try {
            transport.connect(wsUrl, Protocol.subprotocols(token), this)
        } catch (e: Exception) {
            remoteClosed = true
            fail(VoiceMintError(ErrorKind.CONNECT_FAILED, e.message, null), local = true)
        }
    }

    @Synchronized
    fun stop() = endLocally(EndReason.USER)

    @Synchronized
    fun mute(value: Boolean) {
        muted = value
    }

    /** Typed input; true when it was sent. */
    @Synchronized
    fun sendText(text: String): Boolean {
        if (!live || done || !socketOpen) return false
        val frame = Protocol.textFrame(text) ?: return false
        transport.sendText(frame)
        return true
    }

    // ── socket ──────────────────────────────────────────────────────────────

    @Synchronized
    override fun onOpen() {
        if (done) return
        socketOpen = true
    }

    @Synchronized
    override fun onText(text: String) {
        if (done) return
        when (val msg = Protocol.parseServerMessage(text)) {
            is ServerMessage.Ready -> {
                if (live) return
                rateOut = msg.sampleRateOut
                sessionId = msg.sessionId
                try {
                    audio.start(msg.sampleRateIn, msg.sampleRateOut, this)
                } catch (e: Exception) {
                    return fail(VoiceMintError(ErrorKind.AUDIO, e.message, null), local = true)
                }
                live = true
                setState(SessionState.LISTENING)
            }
            is ServerMessage.Interrupted -> {
                audio.flush()
                quiet()
            }
            is ServerMessage.Transcript -> {
                if (msg.text.isBlank()) return
                sink.emit(VoiceMintEvent.Transcript(msg.speaker, msg.text, msg.isFinal))
            }
            is ServerMessage.Error -> serverMessage = msg.message.ifEmpty { null }
            ServerMessage.Unknown -> Unit
        }
    }

    @Synchronized
    override fun onBinary(bytes: ByteArray) {
        if (done || !live || bytes.isEmpty()) return
        audio.play(bytes, rateOut)
        if (state == SessionState.LISTENING) setState(SessionState.SPEAKING)
        sink.emit(VoiceMintEvent.AgentAudioLevel(Pcm.rmsLevel(bytes)))
    }

    @Synchronized
    override fun onClosed(code: Int) = endRemotely(code)

    @Synchronized
    override fun onFailure(error: Throwable?) = endRemotely(Protocol.CLOSE_ABNORMAL)

    // ── audio ───────────────────────────────────────────────────────────────

    @Synchronized
    override fun onMicFrame(pcm: ByteArray) {
        if (done || !live || muted || !socketOpen || pcm.isEmpty()) return
        transport.sendBinary(pcm)
    }

    @Synchronized
    override fun onPlaybackIdle() {
        if (done) return
        quiet()
    }

    @Synchronized
    override fun onInterrupted() = endLocally(EndReason.AUDIO_INTERRUPTED)

    @Synchronized
    override fun onAudioFailure(error: Throwable?) {
        if (done) return
        fail(VoiceMintError(ErrorKind.AUDIO, error?.message, null), local = true)
    }

    // ── internals ───────────────────────────────────────────────────────────

    /** speaking -> listening, with level 0. */
    private fun quiet() {
        if (state != SessionState.SPEAKING) return
        setState(SessionState.LISTENING)
        sink.emit(VoiceMintEvent.AgentAudioLevel(0.0))
    }

    private fun endLocally(reason: EndReason) {
        if (done) return
        teardown(local = true)
        setState(SessionState.ENDED)
        sink.emit(VoiceMintEvent.End(reason))
    }

    private fun endRemotely(code: Int) {
        if (done || !socketCreated) return
        remoteClosed = true
        socketOpen = false
        val kind = Protocol.errorKindForClose(code, live, serverMessage)
        if (kind != null) return fail(VoiceMintError(kind, serverMessage, code), local = false)
        teardown(local = false)
        setState(SessionState.ENDED)
        sink.emit(VoiceMintEvent.End(EndReason.SERVER))
    }

    private fun fail(error: VoiceMintError, local: Boolean) {
        if (done) return
        teardown(local)
        sink.emit(VoiceMintEvent.Error(error))
        setState(SessionState.ERROR)
        sink.emit(VoiceMintEvent.End(EndReason.ERROR))
    }

    /** Local: say stop if the socket is open. Always stop audio; close unless the server already did. */
    private fun teardown(local: Boolean) {
        done = true
        live = false
        if (local && socketOpen && !remoteClosed) {
            try {
                transport.sendText(Protocol.STOP_FRAME)
            } catch (_: Exception) {
                // closing anyway
            }
        }
        try {
            audio.stop()
        } catch (_: Exception) {
            // nothing left to release
        }
        if (socketCreated && !remoteClosed) {
            try {
                transport.close(Protocol.CLOSE_NORMAL)
            } catch (_: Exception) {
                // already gone
            }
        }
        socketOpen = false
    }

    private fun setState(next: SessionState) {
        if (state == next) return
        state = next
        sink.emit(VoiceMintEvent.State(next))
    }
}
