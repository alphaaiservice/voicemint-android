package com.alphaaiservice.voicemint.core

import kotlin.math.floor
import kotlin.math.sqrt

/** PCM16 little-endian mono helpers (protocol/MOBILE-PROTOCOL.md section 4, vectors in pcm.json). */
object Pcm {
    /** Clamp to [-1, 1]; negative x 32768, positive x 32767; nearest, ties away from zero. */
    fun floatToPcm16(sample: Double): Short {
        val s = if (sample < -1.0) -1.0 else if (sample > 1.0) 1.0 else if (sample.isNaN()) 0.0 else sample
        val q = if (s < 0) s * 32768.0 else s * 32767.0
        val r = if (q < 0) -floor(-q + 0.5) else floor(q + 0.5)
        return r.toInt().toShort()
    }

    fun toBytes(samples: ShortArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = samples[i].toInt()
            out[2 * i] = (v and 0xff).toByte()
            out[2 * i + 1] = ((v shr 8) and 0xff).toByte()
        }
        return out
    }

    /** Whole samples only: a trailing odd byte is ignored. */
    fun toSamples(bytes: ByteArray, length: Int = bytes.size): ShortArray {
        val n = length / 2
        val out = ShortArray(n)
        for (i in 0 until n) {
            out[i] = ((bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)).toShort()
        }
        return out
    }

    /** RMS of the chunk / 32768, 0..1 (0 for an empty chunk). */
    fun rmsLevel(bytes: ByteArray): Double {
        val n = bytes.size / 2
        if (n == 0) return 0.0
        var sum = 0.0
        for (i in 0 until n) {
            val v = ((bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)).toShort().toDouble()
            sum += v * v
        }
        return (sqrt(sum / n) / 32768.0).coerceIn(0.0, 1.0)
    }
}

/**
 * Device-rate audio -> PCM16 frames at [outRate]: each output sample is the
 * mean of the input samples since the previous one (a box filter: cheap
 * anti-aliasing) and the fractional position carries across calls, so
 * 44.1 kHz in gives exactly 16 000 samples a second. Same algorithm as the
 * browser widget's `Downsampler`.
 */
class Downsampler(inRate: Int, outRate: Int, private val frameSamples: Int) {
    private val ratio = maxOf(1.0, inRate.toDouble() / outRate.toDouble())
    private var frame = ShortArray(frameSamples)
    private var fill = 0
    private var pos = 0.0
    private var next = ratio
    private var sum = 0.0
    private var count = 0

    /** Samples of the frame being filled. */
    val pending: Int get() = fill

    fun push(input: DoubleArray): List<ShortArray> {
        val done = ArrayList<ShortArray>(1)
        for (x in input) step(x, done)
        return done
    }

    fun push(input: FloatArray): List<ShortArray> {
        val done = ArrayList<ShortArray>(1)
        for (x in input) step(x.toDouble(), done)
        return done
    }

    /** PCM16 input (e.g. AudioRecord at 48 kHz) of [length] samples. */
    fun push(input: ShortArray, length: Int = input.size): List<ShortArray> {
        val done = ArrayList<ShortArray>(1)
        for (i in 0 until length) {
            val v = input[i].toDouble()
            step(if (v < 0) v / 32768.0 else v / 32767.0, done)
        }
        return done
    }

    private fun step(x: Double, done: MutableList<ShortArray>) {
        sum += x
        count++
        pos += 1.0
        if (pos >= next) {
            next += ratio
            val s = sum / count
            sum = 0.0
            count = 0
            frame[fill++] = Pcm.floatToPcm16(s)
            if (fill == frameSamples) {
                done.add(frame)
                frame = ShortArray(frameSamples)
                fill = 0
            }
        }
        if (pos > 1e7) {
            // Keep the counters small so float precision never drifts.
            pos -= 1e7
            next -= 1e7
        }
    }
}
