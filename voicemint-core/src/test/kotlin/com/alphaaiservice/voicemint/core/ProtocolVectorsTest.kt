package com.alphaaiservice.voicemint.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolVectorsTest {
    @Test
    fun serverMessages() {
        val cases = Vectors.load("server-messages.json")["cases"]!!.jsonArray
        assertTrue(cases.size > 10)
        for (c in cases.map { it.jsonObject }) {
            val name = c["name"]!!.str
            val expect = c["expect"]!!.jsonObject
            val got = Protocol.parseServerMessage(c["frame"]!!.str!!)
            when (expect["type"]!!.str) {
                "ready" -> {
                    got as ServerMessage.Ready
                    assertEquals(name, expect["session_id"]!!.str, got.sessionId)
                    assertEquals(name, expect["sample_rate_in"]!!.jsonPrimitive.int, got.sampleRateIn)
                    assertEquals(name, expect["sample_rate_out"]!!.jsonPrimitive.int, got.sampleRateOut)
                }
                "interrupted" -> assertEquals(name, ServerMessage.Interrupted, got)
                "transcript" -> {
                    got as ServerMessage.Transcript
                    assertEquals(name, expect["role"]!!.str, got.role)
                    assertEquals(name, expect["speaker"]!!.str, got.speaker.wire)
                    assertEquals(name, expect["text"]!!.str, got.text)
                    assertEquals(name, expect["is_final"]!!.jsonPrimitive.boolean, got.isFinal)
                    assertEquals(name, expect["at_seconds"]!!.jsonPrimitive.double, got.atSeconds, 1e-9)
                }
                "error" -> assertEquals(name, ServerMessage.Error(expect["message"]!!.str!!), got)
                "unknown" -> assertEquals(name, ServerMessage.Unknown, got)
                else -> error("unexpected type in $name")
            }
        }
    }

    @Test
    fun clientMessages() {
        val v = Vectors.load("client-messages.json")
        assertEquals(v["stop"], Json.parseToJsonElement(Protocol.STOP_FRAME))
        for (c in v["text"]!!.jsonArray.map { it.jsonObject }) {
            val frame = Protocol.textFrame(c["input"]!!.str!!)
            if (c["expect"]!!.isNullJson) assertNull(frame) else assertEquals(c["expect"], Json.parseToJsonElement(frame!!))
        }
    }

    @Test
    fun closeCodes() {
        for (c in Vectors.load("close-codes.json")["cases"]!!.jsonArray.map { it.jsonObject }) {
            val got = Protocol.errorKindForClose(
                c["code"]!!.jsonPrimitive.int,
                c["was_live"]!!.jsonPrimitive.boolean,
                c["server_message"]!!.str,
            )
            assertEquals(c.toString(), c["expect"]!!.str, got?.wire)
        }
    }

    @Test
    fun urls() {
        val v = Vectors.load("urls.json")
        for (c in v["cases"]!!.jsonArray.map { it.jsonObject }) {
            assertEquals(c.toString(), c["expect"]!!.str, LiveUrls.forAgent(c["base_url"]!!.str!!, c["agent_id"]!!.str!!))
        }
        for (c in v["ws_urls"]!!.jsonArray.map { it.jsonObject }) {
            assertEquals(c.toString(), c["valid"]!!.jsonPrimitive.boolean, LiveUrls.isValidWsUrl(c["ws_url"]!!.str!!))
        }
    }

    @Test
    fun tokens() {
        assertTrue(Protocol.isLiveToken("vm_lst_abc"))
        assertEquals(false, Protocol.isLiveToken("vm_sk_live_abc"))
        assertEquals(false, Protocol.isLiveToken("vm_lst_"))
        assertEquals(listOf("voicemint.live", "vm_lst_abc"), Protocol.subprotocols("vm_lst_abc"))
    }

    @Test
    fun pcm() {
        val v = Vectors.load("pcm.json")
        for (pair in v["float_to_pcm16"]!!.jsonObject["cases"]!!.jsonArray) {
            val (x, y) = pair.jsonArray.map { (it as JsonPrimitive).double }
            assertEquals("$x", y.toInt().toShort(), Pcm.floatToPcm16(x))
        }
        val le = v["pcm16_le"]!!.jsonObject
        val samples = le["samples"]!!.jsonArray.map { it.jsonPrimitive.int.toShort() }.toShortArray()
        assertEquals(le["hex"]!!.str, Vectors.hex(Pcm.toBytes(samples)))
        assertArrayEquals(samples, Pcm.toSamples(Vectors.hex(le["hex"]!!.str!!)))
        for (c in v["rms_level"]!!.jsonObject["cases"]!!.jsonArray.map { it.jsonObject }) {
            assertEquals(c.toString(), c["level"]!!.jsonPrimitive.double, Pcm.rmsLevel(Vectors.hex(c["hex"]!!.str!!)), 1e-9)
        }
        val ds = v["downsampler"]!!.jsonObject
        for (c in ds["cases"]!!.jsonArray.map { it.jsonObject }) {
            val d = Downsampler(c.int("in_rate"), c.int("out_rate"), c.int("frame_samples"))
            val frames = c["pushes"]!!.jsonArray.flatMap { push ->
                d.push(push.jsonArray.map { it.jsonPrimitive.double }.toDoubleArray())
            }
            val expected = c["frames"]!!.jsonArray.map { f -> f.jsonArray.map { it.jsonPrimitive.int } }
            assertEquals(c["name"]!!.str, expected, frames.map { f -> f.map { it.toInt() } })
            assertEquals(c["name"]!!.str, c.int("pending"), d.pending)
        }
        val count = ds["count"]!!.jsonObject
        val d = Downsampler(count.int("in_rate"), count.int("out_rate"), count.int("frame_samples"))
        var frames = 0
        repeat(count.int("pushes")) { frames += d.push(DoubleArray(count.int("push_size"))).size }
        assertEquals(count.int("frames"), frames)
        assertEquals(count.int("pending"), d.pending)
    }

    private fun JsonObject.int(key: String) = this[key]!!.jsonPrimitive.int

    @Suppress("unused")
    private fun JsonArray.ints() = map { it.jsonPrimitive.int }
}
