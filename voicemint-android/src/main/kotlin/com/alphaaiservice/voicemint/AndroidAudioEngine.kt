package com.alphaaiservice.voicemint

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Process
import android.util.Log
import com.alphaaiservice.voicemint.core.AudioCallbacks
import com.alphaaiservice.voicemint.core.AudioEngine
import com.alphaaiservice.voicemint.core.Downsampler
import com.alphaaiservice.voicemint.core.Pcm
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Microphone + speaker for a live session (protocol/MOBILE-PROTOCOL.md section 4):
 *
 * - capture: `AudioRecord` on `VOICE_COMMUNICATION` (the platform's echo
 *   canceller / noise suppressor / AGC path) at the protocol rate, with
 *   `AcousticEchoCanceler`, `NoiseSuppressor`, `AutomaticGainControl` attached
 *   when the device has them; devices that refuse 16 kHz record at 48/44.1 kHz
 *   and go through the shared [Downsampler];
 * - playback: `AudioTrack` (`USAGE_VOICE_COMMUNICATION`, stream mode) fed by a
 *   writer thread; [flush] drops the queue and the track's buffer (barge-in);
 * - `MODE_IN_COMMUNICATION` + transient audio focus while the session runs;
 *   losing focus (a phone call, another app) reports an interruption;
 * - speakerphone unless a headset (wired, USB, Bluetooth) is connected.
 *
 * [stop] never blocks: the threads release their own device objects.
 */
internal class AndroidAudioEngine(
    context: Context,
    private val speakerphone: Boolean,
) : AudioEngine {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val generation = AtomicInteger(0)
    private val lock = Any()

    @Volatile private var running = false
    private var recorder: AudioRecord? = null
    private var track: AudioTrack? = null
    private val effects = mutableListOf<AudioEffect>()
    private var captureThread: Thread? = null
    private var playThread: Thread? = null
    private val queue = LinkedBlockingQueue<ByteArray>()
    private var focusRequest: AudioFocusRequest? = null
    private var previousMode = AudioManager.MODE_NORMAL
    private var previousSpeaker = false
    private var callbacks: AudioCallbacks? = null

    @Suppress("DEPRECATION")
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> callbacks?.onInterrupted()
            else -> Unit // ducking is fine for a voice call
        }
    }

    override fun hasPermission(): Boolean =
        appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission") // checked by hasPermission() before the session connects
    override fun start(rateIn: Int, rateOut: Int, callbacks: AudioCallbacks) {
        synchronized(lock) {
            check(!running) { "audio already started" }
            this.callbacks = callbacks
            enterCommunicationMode()
            try {
                val rec = openRecorder(rateIn)
                val out = openTrack(rateOut)
                recorder = rec.first
                track = out
                running = true
                startCapture(rec.first, rec.second, rateIn, callbacks)
                startPlayback(out, callbacks)
            } catch (e: Exception) {
                releaseNow()
                throw e
            }
        }
    }

    override fun play(pcm: ByteArray, rate: Int) {
        if (running) queue.offer(pcm)
    }

    override fun flush() {
        synchronized(lock) {
            generation.incrementAndGet()
            queue.clear()
            val t = track ?: return
            try {
                t.pause()
                t.flush()
                t.play()
            } catch (e: IllegalStateException) {
                Log.w(TAG, "flush failed", e)
            }
        }
    }

    override fun stop() {
        synchronized(lock) {
            if (!running && recorder == null && track == null) {
                leaveCommunicationMode()
                return
            }
            running = false
            generation.incrementAndGet()
            queue.clear()
            try {
                recorder?.stop() // makes the capture thread's read() return
            } catch (_: IllegalStateException) {
            }
            captureThread?.interrupt()
            playThread?.interrupt()
            captureThread = null
            playThread = null
            // The threads release their recorder/track on the way out.
            recorder = null
            track = null
            effects.forEach { runCatching { it.release() } }
            effects.clear()
            callbacks = null
            leaveCommunicationMode()
        }
    }

    // ── capture ─────────────────────────────────────────────────────────────

    /** The recorder and the rate it really runs at (the protocol rate, or 48/44.1 kHz to downsample). */
    @SuppressLint("MissingPermission")
    private fun openRecorder(rateIn: Int): Pair<AudioRecord, Int> {
        for (rate in listOf(rateIn, 48_000, 44_100).distinct()) {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(min, rate / 5 * 2), // >= 200 ms
            )
            if (rec.state == AudioRecord.STATE_INITIALIZED) {
                attachEffects(rec.audioSessionId)
                return rec to rate
            }
            rec.release()
        }
        throw IllegalStateException("The microphone could not be opened.")
    }

    private fun attachEffects(sessionId: Int) {
        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(sessionId)?.let { it.enabled = true; effects += it }
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(sessionId)?.let { it.enabled = true; effects += it }
        if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(sessionId)?.let { it.enabled = true; effects += it }
    }

    private fun startCapture(rec: AudioRecord, deviceRate: Int, rateIn: Int, cb: AudioCallbacks) {
        val frameSamples = rateIn / 10 // 100 ms frames
        val downsampler = if (deviceRate != rateIn) Downsampler(deviceRate, rateIn, frameSamples) else null
        val readSamples = if (downsampler != null) deviceRate / 10 else frameSamples
        rec.startRecording()
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            throw IllegalStateException("The microphone is in use by another app.")
        }
        captureThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val buf = ShortArray(readSamples)
            try {
                while (running) {
                    val n = rec.read(buf, 0, buf.size)
                    if (!running) break
                    if (n < 0) {
                        cb.onAudioFailure(IllegalStateException("AudioRecord.read failed: $n"))
                        break
                    }
                    if (n == 0) continue
                    if (downsampler == null) {
                        cb.onMicFrame(Pcm.toBytes(if (n == buf.size) buf.copyOf() else buf.copyOf(n)))
                    } else {
                        for (frame in downsampler.push(buf, n)) cb.onMicFrame(Pcm.toBytes(frame))
                    }
                }
            } finally {
                runCatching { rec.stop() }
                rec.release()
            }
        }, "voicemint-capture").apply { start() }
    }

    // ── playback ────────────────────────────────────────────────────────────

    private fun openTrack(rateOut: Int): AudioTrack {
        val min = AudioTrack.getMinBufferSize(rateOut, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        require(min > 0) { "The device cannot play $rateOut Hz." }
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rateOut)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min * 2, rateOut / 5 * 2))
            .build()
        if (t.state != AudioTrack.STATE_INITIALIZED) {
            t.release()
            throw IllegalStateException("The speaker could not be opened.")
        }
        t.play()
        return t
    }

    private fun startPlayback(t: AudioTrack, cb: AudioCallbacks) {
        playThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            var written = 0L // frames since the last flush
            var lastGen = generation.get()
            var pendingIdle = false
            try {
                while (running) {
                    val chunk = try {
                        queue.poll(40, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        break
                    }
                    val gen = generation.get()
                    if (gen != lastGen) {
                        lastGen = gen
                        written = 0
                        pendingIdle = false
                    }
                    if (chunk == null) {
                        // Drained: tell the session once the device has played it all.
                        if (pendingIdle && t.playbackHeadPosition.toLong() and 0xffffffffL >= written) {
                            pendingIdle = false
                            cb.onPlaybackIdle()
                        }
                        continue
                    }
                    // Write in ~20 ms slices so a flush (barge-in) cuts in quickly.
                    val slice = maxOf(2, t.sampleRate / 50 * 2)
                    var off = 0
                    while (off < chunk.size && running && generation.get() == gen) {
                        val n = t.write(chunk, off, minOf(slice, chunk.size - off))
                        if (n < 0) break
                        off += n
                        written += n / 2
                    }
                    if (generation.get() == gen) pendingIdle = true
                }
            } finally {
                runCatching { t.pause(); t.flush(); t.stop() }
                t.release()
            }
        }, "voicemint-playback").apply { start() }
    }

    // ── routing and focus ───────────────────────────────────────────────────

    @Suppress("DEPRECATION")
    private fun enterCommunicationMode() {
        previousMode = audioManager.mode
        previousSpeaker = audioManager.isSpeakerphoneOn
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(focusListener)
                .build()
            focusRequest = req
            audioManager.requestAudioFocus(req)
        } else {
            audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_VOICE_CALL, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        }
        if (speakerphone) routeToSpeakerUnlessHeadset()
    }

    @Suppress("DEPRECATION")
    private fun routeToSpeakerUnlessHeadset() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val devices = audioManager.availableCommunicationDevices
            val headset = devices.firstOrNull { it.type in HEADSET_TYPES }
            val target = headset ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (target != null) audioManager.setCommunicationDevice(target)
        } else {
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            audioManager.isSpeakerphoneOn = outputs.none { it.type in HEADSET_TYPES }
        }
    }

    @Suppress("DEPRECATION")
    private fun leaveCommunicationMode() {
        if (focusRequest == null && audioManager.mode != AudioManager.MODE_IN_COMMUNICATION) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            audioManager.abandonAudioFocus(focusListener)
        }
        focusRequest = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
        } else {
            audioManager.isSpeakerphoneOn = previousSpeaker
        }
        audioManager.mode = previousMode
    }

    private fun releaseNow() {
        running = false
        recorder?.let { runCatching { it.stop() }; it.release() }
        track?.let { runCatching { it.stop() }; it.release() }
        recorder = null
        track = null
        effects.forEach { runCatching { it.release() } }
        effects.clear()
        leaveCommunicationMode()
    }

    private companion object {
        const val TAG = "VoiceMint"
        val HEADSET_TYPES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            26, // AudioDeviceInfo.TYPE_BLE_HEADSET (API 31)
        )
    }
}
