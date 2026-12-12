package com.bitzlink

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.util.Base64
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 1-to-1 DM call audio over Tor. (The group voice room was
 * removed; this engine now serves private calls only.)
 *
 * Honest limits, up front: this is telephone-grade voice (16 kHz
 * mono), not a phone call. Audio rides the same Tor hidden-service
 * links as chat, so expect a few hundred milliseconds of delay and
 * the occasional dropout. What makes it workable at all is the
 * codec: IMA-ADPCM squeezes voice to ~8 KB/s (a tenth of raw PCM),
 * each frame carries its own decoder state so a lost frame doesn't
 * corrupt the next one, and playback keeps a ~300 ms jitter buffer
 * to smooth out Tor's wobble.
 *
 * Frames are 100 ms (1,600 samples). Capture uses
 * VOICE_COMMUNICATION so the device's echo canceller / noise
 * suppressor engage; playback goes to the speakerphone.
 */
class VoiceEngine(
    private val ctx: Context,
    private val onFrame: (seq: Long, encoded: ByteArray) -> Unit
) {
    companion object {
        const val SAMPLE_RATE = 16000
        const val FRAME_SAMPLES = 1600 // 100 ms
        private const val TAG = "VoiceEngine"
        private const val MAX_QUEUE_FRAMES = 30

        // IMA-ADPCM tables (standard).
        private val STEP_TABLE = intArrayOf(
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31,
            34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
            130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371,
            408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166,
            1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024,
            3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845,
            8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500,
            20350, 22385, 24623, 27086, 29794, 32767)
        private val INDEX_TABLE = intArrayOf(
            -1, -1, -1, -1, 2, 4, 6, 8,
            -1, -1, -1, -1, 2, 4, 6, 8)

        /** Encode 1,600 PCM samples. Header (4 bytes) + 800 bytes. */
        fun encodeFrame(samples: ShortArray): ByteArray {
            val out = ByteArray(4 + FRAME_SAMPLES / 2)
            var predictor = 0
            var stepIndex = 0
            // Header: predictor (LE int16) + step index, so the
            // decoder needs no state from earlier frames.
            out[0] = (predictor and 0xFF).toByte()
            out[1] = ((predictor shr 8) and 0xFF).toByte()
            out[2] = stepIndex.toByte()
            out[3] = 0
            var outPos = 4
            var i = 0
            while (i < FRAME_SAMPLES) {
                var code = 0
                var sample = samples[i].toInt()
                var diff = sample - predictor
                if (diff < 0) { code = 8; diff = -diff }
                var step = STEP_TABLE[stepIndex]
                var tmpStep = step
                if (diff >= tmpStep) { code = code or 4; diff -= tmpStep }
                tmpStep = tmpStep shr 1
                if (diff >= tmpStep) { code = code or 2; diff -= tmpStep }
                tmpStep = tmpStep shr 1
                if (diff >= tmpStep) { code = code or 1 }
                var delta = STEP_TABLE[stepIndex] shr 3
                if (code and 4 != 0) delta += STEP_TABLE[stepIndex]
                if (code and 2 != 0) delta += STEP_TABLE[stepIndex] shr 1
                if (code and 1 != 0) delta += STEP_TABLE[stepIndex] shr 2
                predictor += if (code and 8 != 0) -delta else delta
                if (predictor > 32767) predictor = 32767
                if (predictor < -32768) predictor = -32768
                stepIndex += INDEX_TABLE[code]
                if (stepIndex < 0) stepIndex = 0
                if (stepIndex > 88) stepIndex = 88
                val lowNibble = code
                i++
                // Second sample goes in the high nibble.
                code = 0
                sample = if (i < FRAME_SAMPLES) samples[i].toInt() else predictor
                diff = sample - predictor
                if (diff < 0) { code = 8; diff = -diff }
                step = STEP_TABLE[stepIndex]
                tmpStep = step
                if (diff >= tmpStep) { code = code or 4; diff -= tmpStep }
                tmpStep = tmpStep shr 1
                if (diff >= tmpStep) { code = code or 2; diff -= tmpStep }
                tmpStep = tmpStep shr 1
                if (diff >= tmpStep) { code = code or 1 }
                delta = STEP_TABLE[stepIndex] shr 3
                if (code and 4 != 0) delta += STEP_TABLE[stepIndex]
                if (code and 2 != 0) delta += STEP_TABLE[stepIndex] shr 1
                if (code and 1 != 0) delta += STEP_TABLE[stepIndex] shr 2
                predictor += if (code and 8 != 0) -delta else delta
                if (predictor > 32767) predictor = 32767
                if (predictor < -32768) predictor = -32768
                stepIndex += INDEX_TABLE[code]
                if (stepIndex < 0) stepIndex = 0
                if (stepIndex > 88) stepIndex = 88
                out[outPos++] = ((code shl 4) or lowNibble).toByte()
                i++
            }
            // The header holds the starting predictor/index (0, 0),
            // which is what the decoder starts from — so every frame
            // is self-contained and a lost frame corrupts nothing.
            return out
        }

        /** Decode one frame produced by [encodeFrame]. */
        fun decodeFrame(data: ByteArray): ShortArray {
            val out = ShortArray(FRAME_SAMPLES)
            if (data.size < 4) return out
            var predictor = (data[0].toInt() and 0xFF) or
                ((data[1].toInt() and 0xFF) shl 8)
            if (predictor > 32767) predictor -= 65536
            var stepIndex = data[2].toInt() and 0xFF
            if (stepIndex > 88) stepIndex = 88
            var outPos = 0
            var inPos = 4
            while (inPos < data.size && outPos < FRAME_SAMPLES) {
                val b = data[inPos++].toInt() and 0xFF
                for (shift in intArrayOf(0, 4)) {
                    if (outPos >= FRAME_SAMPLES) break
                    val code = (b shr shift) and 0x0F
                    val step = STEP_TABLE[stepIndex]
                    var delta = step shr 3
                    if (code and 4 != 0) delta += step
                    if (code and 2 != 0) delta += step shr 1
                    if (code and 1 != 0) delta += step shr 2
                    predictor += if (code and 8 != 0) -delta else delta
                    if (predictor > 32767) predictor = 32767
                    if (predictor < -32768) predictor = -32768
                    out[outPos++] = predictor.toShort()
                    stepIndex += INDEX_TABLE[code]
                    if (stepIndex < 0) stepIndex = 0
                    if (stepIndex > 88) stepIndex = 88
                }
            }
            return out
        }
    }

    private val running = AtomicBoolean(false)
    @Volatile var muted = false

    private var recorder: AudioRecord? = null
    private var player: AudioTrack? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var captureThread: Thread? = null
    private var playThread: Thread? = null
    private var seq = 0L

    private data class PlayItem(val speaker: String, val seq: Long,
                                val pcm: ShortArray)
    private val playQueue = LinkedBlockingQueue<PlayItem>()
    private val lastPlayedSeq = ConcurrentHashMap<String, Long>()

    /** Start capture + playback. Returns false when the mic
     *  or speaker could not be opened, so the caller can hang
     *  up instead of showing an in-call bar for a dead call.
     *  Failures used to be swallowed here, which left zombie
     *  calls with no audio and no error. */
    fun start(): Boolean {
        if (running.getAndSet(true)) return true
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            try {
                am?.mode = AudioManager.MODE_IN_COMMUNICATION
                am?.isSpeakerphoneOn = true
            } catch (_: Exception) {}

            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf * 2, FRAME_SAMPLES * 2 * 4))
            recorder = rec
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                Log.w(TAG, "AudioRecord not initialised (mic busy?)")
                stop()
                return false
            }
            try {
                if (AcousticEchoCanceler.isAvailable()) {
                    echoCanceler = AcousticEchoCanceler.create(rec.audioSessionId)
                    echoCanceler?.enabled = true
                }
            } catch (_: Exception) {}

            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
                .setAudioFormat(AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(
                    AudioTrack.getMinBufferSize(SAMPLE_RATE,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT) * 2)
                .build()
            player = track

            rec.startRecording()
            if (rec.recordingState !=
                AudioRecord.RECORDSTATE_RECORDING) {
                Log.w(TAG, "AudioRecord did not start recording")
                stop()
                return false
            }
            track.play()
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                Log.w(TAG, "AudioTrack did not start playing")
                stop()
                return false
            }
            captureThread = Thread({ captureLoop(rec) }, "voice-capture").also {
                it.isDaemon = true; it.start()
            }
            playThread = Thread({ playLoop(track) }, "voice-play").also {
                it.isDaemon = true; it.start()
            }
            return true
        } catch (e: Exception) {
            Log.w(TAG, "voice start failed: ${e.message}")
            stop()
            return false
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        try { echoCanceler?.release() } catch (_: Exception) {}
        echoCanceler = null
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null
        playQueue.clear()
        lastPlayedSeq.clear()
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.mode = AudioManager.MODE_NORMAL
            am?.isSpeakerphoneOn = false
        } catch (_: Exception) {}
    }

    /** A frame that arrived over the mesh. Base64 ADPCM. */
    fun playFrame(speaker: String, seq: Long, audioB64: String) {
        if (!running.get()) return
        val last = lastPlayedSeq[speaker]
        if (last != null && seq <= last) return // stale / duplicate
        try {
            val raw = Base64.decode(audioB64, Base64.NO_WRAP)
            val pcm = decodeFrame(raw)
            if (playQueue.size > MAX_QUEUE_FRAMES) playQueue.poll()
            playQueue.offer(PlayItem(speaker, seq, pcm))
        } catch (_: Exception) {}
    }

    private fun captureLoop(rec: AudioRecord) {
        val pcm = ShortArray(FRAME_SAMPLES)
        val pending = ShortArray(FRAME_SAMPLES)
        var pendingCount = 0
        while (running.get()) {
            try {
                val read = rec.read(pcm, 0, FRAME_SAMPLES)
                if (read <= 0) continue
                var offset = 0
                while (offset < read) {
                    val take = minOf(FRAME_SAMPLES - pendingCount, read - offset)
                    System.arraycopy(pcm, offset, pending, pendingCount, take)
                    pendingCount += take
                    offset += take
                    if (pendingCount == FRAME_SAMPLES) {
                        pendingCount = 0
                        if (!muted) {
                            val encoded = encodeFrame(pending.copyOf())
                            onFrame(seq++, encoded)
                        }
                    }
                }
            } catch (_: Exception) {
                if (!running.get()) return
            }
        }
    }

    private fun playLoop(track: AudioTrack) {
        var waits = 0
        while (running.get()) {
            try {
                // Jitter buffer: wait until ~3 frames (~300 ms) are
                // queued before draining, so Tor's wobble doesn't
                // make voices stutter. Don't wait forever — if the
                // stream goes quiet, drain what's left after 500 ms.
                if (playQueue.isEmpty()) {
                    waits = 0
                    Thread.sleep(20)
                    continue
                }
                if (playQueue.size < 3 && waits < 25) {
                    waits++
                    Thread.sleep(20)
                    continue
                }
                waits = 0
                val item = playQueue.poll() ?: continue
                val last = lastPlayedSeq[item.speaker]
                if (last != null && item.seq <= last) continue
                lastPlayedSeq[item.speaker] = item.seq
                var written = 0
                while (written < item.pcm.size && running.get()) {
                    val w = track.write(item.pcm, written,
                        item.pcm.size - written)
                    if (w <= 0) break
                    written += w
                }
            } catch (_: Exception) {
                if (!running.get()) return
            }
        }
    }
}
