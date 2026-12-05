package com.alphaaiservice.voicemint.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.abs

/** Replays every scenario of protocol/test-vectors/scenarios.json against [SessionCore]. */
class ScenarioVectorsTest {
    private class Harness(token: String, wsUrl: String, permission: Boolean, audioFails: Boolean) {
        val log = mutableListOf<JsonObject>()
        val transport = object : LiveTransport {
            override fun connect(url: String, protocols: List<String>, listener: TransportListener) {
                log += buildJsonObject {
                    put("effect", "connect"); put("url", url)
                    put("protocols", JsonArray(protocols.map(::JsonPrimitive)))
                }
            }
            override fun sendText(text: String) {
                log += buildJsonObject { put("effect", "send_text"); put("json", Json.parseToJsonElement(text)) }
            }
            override fun sendBinary(bytes: ByteArray) {
                log += buildJsonObject { put("effect", "send_binary"); put("hex", Vectors.hex(bytes)) }
            }
            override fun close(code: Int) {
                log += buildJsonObject { put("effect", "close"); put("code", code) }
            }
        }
        val audio = object : AudioEngine {
            override fun hasPermission() = permission
            override fun start(rateIn: Int, rateOut: Int, callbacks: AudioCallbacks) {
                log += buildJsonObject { put("effect", "audio_start"); put("rate_in", rateIn); put("rate_out", rateOut) }
                if (audioFails) throw IllegalStateException("no audio device")
            }
            override fun play(pcm: ByteArray, rate: Int) {
                log += buildJsonObject { put("effect", "play"); put("hex", Vectors.hex(pcm)); put("rate", rate) }
            }
            override fun flush() {
                log += buildJsonObject { put("effect", "flush") }
            }
            override fun stop() {
                log += buildJsonObject { put("effect", "audio_stop") }
            }
        }
        val core = SessionCore(token, wsUrl, transport, audio) { e -> log += eventJson(e) }
    }

    @Test
    fun scenarios() {
        val v = Vectors.load("scenarios.json")
        val defaults = v["defaults"]!!.jsonObject
        val scenarios = v["scenarios"]!!.jsonArray.map { it.jsonObject }
        assertTrue(scenarios.size >= 15)
        for (s in scenarios) {
            fun opt(key: String) = s[key] ?: defaults[key]!!
            val h = Harness(
                opt("token").str!!,
                opt("ws_url").str!!,
                opt("permission").jsonPrimitive.boolean,
                opt("audio_start_fails").jsonPrimitive.boolean,
            )
            for ((i, step) in s["steps"]!!.jsonArray.map { it.jsonObject }.withIndex()) {
                h.log.clear()
                val where = "${s["name"]!!.str} / step $i ${step["do"]!!.str}"
                when (step["do"]!!.str) {
                    "start" -> h.core.start()
                    "stop" -> h.core.stop()
                    "mute" -> h.core.mute(step["value"]!!.jsonPrimitive.boolean)
                    "send_text" -> assertEquals(where, step["returns"]!!.jsonPrimitive.boolean, h.core.sendText(step["text"]!!.str!!))
                    "socket_open" -> h.core.onOpen()
                    "server_text" -> h.core.onText(step["frame"]!!.str!!)
                    "server_binary" -> h.core.onBinary(Vectors.hex(step["hex"]!!.str!!))
                    "socket_closed" -> h.core.onClosed(step["code"]!!.jsonPrimitive.int)
                    "transport_failure" -> h.core.onFailure(null)
                    "mic_frame" -> h.core.onMicFrame(Vectors.hex(step["hex"]!!.str!!))
                    "playback_idle" -> h.core.onPlaybackIdle()
                    "audio_interrupted" -> h.core.onInterrupted()
                    else -> fail("unknown step in $where")
                }
                assertLog(where, step["expect"]!!.jsonArray, h.log)
            }
        }
    }

    private fun assertLog(where: String, expected: JsonArray, actual: List<JsonObject>) {
        if (expected.size != actual.size) fail("$where\nexpected $expected\n  actual $actual")
        for ((e, a) in expected.map { it.jsonObject }.zip(actual)) {
            for ((key, value) in e) {
                val got = a[key] ?: JsonNull
                val ok = if (key == "level") abs(value.jsonPrimitive.double - got.jsonPrimitive.double) < 1e-6 else value == got
                if (!ok) fail("$where: $key\nexpected $e\n  actual $a")
            }
            if (e["event"] == null || e["event"]!!.str != "error") {
                assertEquals("$where: extra keys", e.keys, a.keys)
            }
        }
    }

    companion object {
        fun eventJson(e: VoiceMintEvent): JsonObject = when (e) {
            is VoiceMintEvent.State -> buildJsonObject { put("event", "state"); put("state", e.state.wire) }
            is VoiceMintEvent.Transcript -> buildJsonObject {
                put("event", "transcript"); put("role", e.role.wire); put("text", e.text); put("final", e.isFinal)
            }
            is VoiceMintEvent.AgentAudioLevel -> buildJsonObject { put("event", "level"); put("level", e.level) }
            is VoiceMintEvent.Error -> buildJsonObject {
                put("event", "error"); put("kind", e.error.kind.wire)
                put("message", e.error.message?.let(::JsonPrimitive) ?: JsonNull)
                put("close_code", e.error.closeCode?.let(::JsonPrimitive) ?: JsonNull)
            }
            is VoiceMintEvent.End -> buildJsonObject { put("event", "end"); put("reason", e.reason.wire) }
        }

        @Suppress("unused")
        private fun JsonElement.asInt() = jsonPrimitive.int
    }
}
