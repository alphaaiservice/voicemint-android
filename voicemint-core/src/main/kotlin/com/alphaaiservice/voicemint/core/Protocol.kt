package com.alphaaiservice.voicemint.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.put

/**
 * The live voice wire format (protocol/MOBILE-PROTOCOL.md, rules C1, C3, C5).
 * Pure functions, tested against protocol/test-vectors.
 */
/** The mobile protocol version this SDK implements (protocol/test-vectors/manifest.json). */
const val PROTOCOL_VERSION = 1

object Protocol {
    const val SUBPROTOCOL = "voicemint.live"
    const val TOKEN_PREFIX = "vm_lst_"
    const val DEFAULT_RATE_IN = 16_000
    const val DEFAULT_RATE_OUT = 24_000

    const val CLOSE_NORMAL = 1000
    const val CLOSE_ABNORMAL = 1006
    const val CLOSE_TRY_LATER = 1013
    const val CLOSE_UNAUTHORIZED = 4401
    const val CLOSE_NO_CREDITS = 4402
    const val CLOSE_FORBIDDEN = 4403
    const val CLOSE_NOT_FOUND = 4404
    const val CLOSE_BUSY = 4429

    private val CREDITS = Regex("credit|insufficient|balance|payment required", RegexOption.IGNORE_CASE)

    /** C1: only a live-session token may be used on a device (never a vm_sk_ secret key). */
    fun isLiveToken(token: String): Boolean = token.startsWith(TOKEN_PREFIX) && token.length > TOKEN_PREFIX.length

    /** The subprotocol list that carries the token on the handshake. */
    fun subprotocols(token: String): List<String> = listOf(SUBPROTOCOL, token)

    /** C3: one server text frame. Anything malformed is [ServerMessage.Unknown]. */
    fun parseServerMessage(frame: String): ServerMessage {
        val obj = try {
            Json.parseToJsonElement(frame) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return ServerMessage.Unknown
        val type = obj.string("type") ?: return ServerMessage.Unknown
        return when (type) {
            "ready" -> ServerMessage.Ready(
                sessionId = obj.string("session_id"),
                sampleRateIn = obj.positiveInt("sample_rate_in") ?: DEFAULT_RATE_IN,
                sampleRateOut = obj.positiveInt("sample_rate_out") ?: DEFAULT_RATE_OUT,
            )
            "interrupted" -> ServerMessage.Interrupted
            "transcript" -> {
                val role = obj.string("role") ?: "persona"
                ServerMessage.Transcript(
                    role = role,
                    speaker = speakerOf(role),
                    text = obj.string("text") ?: "",
                    isFinal = (obj["is_final"] as? JsonPrimitive)?.let { !it.isString && it.booleanOrNull == true } ?: false,
                    atSeconds = obj.number("at_seconds") ?: 0.0,
                )
            }
            "error" -> ServerMessage.Error(obj.string("message") ?: "")
            else -> ServerMessage.Unknown
        }
    }

    /** `user`/`host` are the person; every other role is the agent. */
    fun speakerOf(role: String): Speaker = if (role == "user" || role == "host") Speaker.USER else Speaker.AGENT

    /** `{"type":"text","text":…}` for typed input, or null when the trimmed text is empty. */
    fun textFrame(text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return null
        return buildJsonObject {
            put("type", "text")
            put("text", t)
        }.toString()
    }

    val STOP_FRAME: String = buildJsonObject { put("type", "stop") }.toString()

    /** C5: what a close means; null for a normal end. */
    fun errorKindForClose(code: Int, wasLive: Boolean, serverMessage: String?): ErrorKind? {
        val message = serverMessage?.takeIf { it.isNotEmpty() }
        if (message != null && CREDITS.containsMatchIn(message)) return ErrorKind.NO_CREDITS
        when (code) {
            CLOSE_UNAUTHORIZED -> return ErrorKind.UNAUTHENTICATED
            CLOSE_NO_CREDITS -> return ErrorKind.NO_CREDITS
            CLOSE_FORBIDDEN -> return ErrorKind.FORBIDDEN
            CLOSE_NOT_FOUND -> return ErrorKind.NOT_FOUND
            CLOSE_BUSY, CLOSE_TRY_LATER -> return ErrorKind.BUSY
        }
        if (message != null) return if (wasLive) null else ErrorKind.SERVER
        if (code == CLOSE_NORMAL) return null
        return if (wasLive) ErrorKind.CONNECTION_LOST else ErrorKind.CONNECT_FAILED
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.number(key: String): Double? {
        val p = this[key] as? JsonPrimitive ?: return null
        if (p.isString) return null
        return p.doubleOrNull
    }

    private fun JsonObject.positiveInt(key: String): Int? {
        val d = number(key) ?: return null
        return if (d > 0 && d <= Int.MAX_VALUE) d.toInt() else null
    }
}

sealed class ServerMessage {
    data class Ready(val sessionId: String?, val sampleRateIn: Int, val sampleRateOut: Int) : ServerMessage()
    object Interrupted : ServerMessage()
    data class Transcript(
        val role: String,
        val speaker: Speaker,
        val text: String,
        val isFinal: Boolean,
        val atSeconds: Double,
    ) : ServerMessage()
    data class Error(val message: String) : ServerMessage()
    object Unknown : ServerMessage()
}

enum class Speaker(val wire: String) { USER("user"), AGENT("agent") }

enum class SessionState(val wire: String) {
    CONNECTING("connecting"),
    LISTENING("listening"),
    SPEAKING("speaking"),
    ENDED("ended"),
    ERROR("error"),
}

enum class ErrorKind(val wire: String) {
    INVALID_TOKEN("invalid-token"),
    MIC_DENIED("mic-denied"),
    AUDIO("audio"),
    UNAUTHENTICATED("unauthenticated"),
    NO_CREDITS("no-credits"),
    FORBIDDEN("forbidden"),
    NOT_FOUND("not-found"),
    BUSY("busy"),
    CONNECTION_LOST("connection-lost"),
    CONNECT_FAILED("connect-failed"),
    SERVER("server"),
}

enum class EndReason(val wire: String) {
    USER("user"),
    SERVER("server"),
    ERROR("error"),
    AUDIO_INTERRUPTED("audio-interrupted"),
}

/** What went wrong: [message] is the server's own explanation when it sent one. */
data class VoiceMintError(val kind: ErrorKind, val message: String?, val closeCode: Int?)

/** Everything a session reports to the app, in order. */
sealed class VoiceMintEvent {
    data class State(val state: SessionState) : VoiceMintEvent()
    data class Transcript(val role: Speaker, val text: String, val isFinal: Boolean) : VoiceMintEvent()
    /** RMS of the agent audio being played, 0..1; 0 when the agent stops. */
    data class AgentAudioLevel(val level: Double) : VoiceMintEvent()
    data class Error(val error: VoiceMintError) : VoiceMintEvent()
    data class End(val reason: EndReason) : VoiceMintEvent()
}
