package com.alphaaiservice.voicemint

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.alphaaiservice.voicemint.core.AudioEngine
import com.alphaaiservice.voicemint.core.EndReason
import com.alphaaiservice.voicemint.core.LiveTransport
import com.alphaaiservice.voicemint.core.LiveUrls
import com.alphaaiservice.voicemint.core.SessionCore
import com.alphaaiservice.voicemint.core.SessionState
import com.alphaaiservice.voicemint.core.Speaker
import com.alphaaiservice.voicemint.core.VoiceMintError
import com.alphaaiservice.voicemint.core.VoiceMintEvent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient

/** Callbacks, all on the main thread. Override what you need. */
interface VoiceMintListener {
    fun onState(state: SessionState) {}
    fun onTranscript(role: Speaker, text: String, isFinal: Boolean) {}
    /** RMS of the agent's voice, 0..1, per received chunk; 0 when it stops. */
    fun onAgentAudioLevel(level: Float) {}
    fun onError(error: VoiceMintError) {}
    fun onEnd(reason: EndReason) {}
}

/**
 * One voice conversation with a VoiceMint agent.
 *
 * ```
 * val session = VoiceMintSession(context, token = liveToken, agentId = "…")
 * session.listener = object : VoiceMintListener { … }   // or collect session.events
 * session.start()
 * …
 * session.stop()
 * ```
 *
 * [token] is a single-use `vm_lst_…` live-session token your backend minted
 * (`POST /api/v1/agents/{agent_id}/live-sessions`) less than 60 s ago. Never
 * put a `vm_sk_…` secret key in an app: the session refuses it.
 *
 * Ask for `RECORD_AUDIO` first ([VoiceMintPermissions]); without it the
 * session ends at once with `mic-denied`. A session is used once: after it
 * ends, create a new one with a new token. Foreground only (v1): stop it in
 * `onStop`.
 */
class VoiceMintSession internal constructor(
    token: String,
    wsUrl: String,
    transport: LiveTransport,
    audio: AudioEngine,
) {
    /**
     * @param baseUrl the VoiceMint API (`https://…`); the socket is
     *   `wss://…/api/v1/agents/{agentId}/live`.
     * @param speakerphone play through the loudspeaker unless a headset is connected (default) or the earpiece.
     * @param httpClient reuse your app's OkHttp client (its interceptors do not apply to the WebSocket upgrade's body).
     */
    @JvmOverloads
    constructor(
        context: Context,
        token: String,
        agentId: String,
        baseUrl: String = LiveUrls.DEFAULT_BASE_URL,
        speakerphone: Boolean = true,
        httpClient: OkHttpClient? = null,
    ) : this(
        token,
        requireNotNull(LiveUrls.forAgent(baseUrl, agentId)) {
            "Invalid baseUrl/agentId: use https:// (http:// only for localhost or 10.0.2.2) and a non-empty agent id."
        },
        OkHttpTransport(httpClient),
        AndroidAudioEngine(context, speakerphone),
    )

    private val main = Handler(Looper.getMainLooper())
    private val _events = MutableSharedFlow<VoiceMintEvent>(extraBufferCapacity = 1024, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val _state = MutableStateFlow<SessionState?>(null)

    /** Every event, in order (hot; collect before [start]). */
    val events: SharedFlow<VoiceMintEvent> = _events.asSharedFlow()

    /** The current state; null until [start]. */
    val state: StateFlow<SessionState?> = _state.asStateFlow()

    /** Callbacks on the main thread (set before [start]). */
    @Volatile
    var listener: VoiceMintListener? = null

    private val core = SessionCore(token, wsUrl, transport, audio) { event ->
        // Under the session lock: hand off, never call the app from here.
        if (event is VoiceMintEvent.State) _state.value = event.state
        _events.tryEmit(event)
        main.post { deliver(event) }
    }

    val sessionId: String? get() = core.sessionId
    val isMuted: Boolean get() = core.isMuted

    /** Connect and start talking. Returns at once; follow [events] / [listener]. Only the first call counts. */
    fun start() = core.start()

    /** Hang up (sends `{"type":"stop"}`); safe to call any time, any number of times. */
    fun stop() = core.stop()

    /** Stop sending the microphone (the agent hears silence); the session stays open. */
    fun mute(muted: Boolean) = core.mute(muted)

    /** Typed input while the session is live; false when not sent (not live yet, or blank). */
    fun sendText(text: String): Boolean = core.sendText(text)

    private fun deliver(event: VoiceMintEvent) {
        val l = listener ?: return
        when (event) {
            is VoiceMintEvent.State -> l.onState(event.state)
            is VoiceMintEvent.Transcript -> l.onTranscript(event.role, event.text, event.isFinal)
            is VoiceMintEvent.AgentAudioLevel -> l.onAgentAudioLevel(event.level.toFloat())
            is VoiceMintEvent.Error -> l.onError(event.error)
            is VoiceMintEvent.End -> l.onEnd(event.reason)
        }
    }

    companion object {
        const val VERSION: String = BuildConfig.SDK_VERSION

        /** From your backend's mint response: `ws_url` + `token`. */
        @JvmStatic
        @JvmOverloads
        fun fromLiveSession(
            context: Context,
            token: String,
            wsUrl: String,
            speakerphone: Boolean = true,
            httpClient: OkHttpClient? = null,
        ): VoiceMintSession {
            require(LiveUrls.isValidWsUrl(wsUrl)) { "ws_url must be wss:// (ws:// only for localhost or 10.0.2.2)." }
            return VoiceMintSession(token, wsUrl, OkHttpTransport(httpClient), AndroidAudioEngine(context, speakerphone))
        }
    }
}
