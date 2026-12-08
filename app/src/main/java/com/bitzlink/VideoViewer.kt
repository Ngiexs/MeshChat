package com.bitzlink

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.SecretKey

/** The viewer side of direct video.
 *
 *  Connects straight to the broadcaster's local IP (from the
 *  VIDEO_START announcement) — NOT over Tor — reads the encrypted
 *  H.264 units, decrypts them with the group key, and decodes them
 *  to the given Surface (the chat's video view). If none of the
 *  advertised addresses connects, the phones cannot reach each
 *  other directly (usually: not on the same WiFi, and mobile data
 *  blocks inbound connections) and the listener is told. */
class VideoViewer(
    private val addrs: List<String>,
    private val port: Int,
    private val groupKey: SecretKey,
    private val outputSurface: Surface
) {
    interface Listener {
        fun onUnreachable()
        fun onEnded()
        fun onError(reason: String)
    }

    var listener: Listener? = null

    private val running = AtomicBoolean(false)
    private var socket: Socket? = null
    private var decoder: MediaCodec? = null
    private var decodeThread: Thread? = null
    private var decoderConfigured = false

    fun isRunning(): Boolean = running.get()

    fun start() {
        if (running.getAndSet(true)) return
        decodeThread = Thread({ run() }, "video-view").also {
            it.isDaemon = true; it.start()
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        try { socket?.close() } catch (_: Exception) {}
        releaseDecoder()
    }

    private fun run() {
        val s = connect() ?: run {
            listener?.onUnreachable()
            running.set(false)
            return
        }
        socket = s
        val input: InputStream = try { s.getInputStream() } catch (_: Exception) {
            listener?.onError("Could not read video")
            running.set(false)
            return
        }
        var ptsUs = 0L
        while (running.get()) {
            val payload = VideoWire.readUnit(input) ?: break
            val decoded = VideoWire.decode(payload, groupKey) ?: continue
            val (type, plain) = decoded
            if (type == VideoWire.TYPE_CONFIG) {
                if (!configureDecoder(plain)) {
                    listener?.onError("Could not set up video decoder")
                    break
                }
                continue
            }
            val dec = decoder
            if (dec == null || !decoderConfigured) continue
            if (!feedFrame(dec, plain, ptsUs)) break
            ptsUs += 1_000_000L / VideoStreamer.VIDEO_FPS
            drainOutput(dec)
        }
        releaseDecoder()
        try { s.close() } catch (_: Exception) {}
        if (running.getAndSet(false)) listener?.onEnded()
    }

    /** Try each advertised address until one connects. Returns the
     *  connected socket, or null when none is reachable directly. */
    private fun connect(): Socket? {
        for (addr in addrs) {
            if (!running.get()) return null
            try {
                val s = Socket()
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(addr, port), CONNECT_TIMEOUT_MS)
                Log.i(TAG, "VideoViewer: connected directly to $addr:$port")
                return s
            } catch (e: Exception) {
                Log.i(TAG, "VideoViewer: $addr:$port unreachable (${e.message})")
            }
        }
        return null
    }

    // ── H.264 decoder ──────────────────────────────────────────────

    /** Set up the decoder from the codec config (SPS/PPS). Returns
     *  false when the config cannot be parsed. */
    private fun configureDecoder(config: ByteArray): Boolean {
        val (sps, pps) = parseSpsPps(config) ?: return false
        releaseDecoder()
        return try {
            val format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                VideoStreamer.VIDEO_WIDTH, VideoStreamer.VIDEO_HEIGHT)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(sps))
            format.setByteBuffer("csd-1", ByteBuffer.wrap(pps))
            val dec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            dec.configure(format, outputSurface, null, 0)
            dec.start()
            decoder = dec
            decoderConfigured = true
            true
        } catch (e: Exception) {
            Log.w(TAG, "VideoViewer decoder setup failed: ${e.message}")
            false
        }
    }

    private fun feedFrame(dec: MediaCodec, frame: ByteArray, ptsUs: Long): Boolean {
        return try {
            val idx = dec.dequeueInputBuffer(10_000)
            if (idx < 0) return true
            val buf = dec.getInputBuffer(idx) ?: return true
            buf.clear()
            val n = minOf(frame.size, buf.remaining())
            buf.put(frame, 0, n)
            dec.queueInputBuffer(idx, 0, n, ptsUs, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun drainOutput(dec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        try {
            var idx = dec.dequeueOutputBuffer(info, 0)
            while (idx >= 0) {
                dec.releaseOutputBuffer(idx, true)
                idx = dec.dequeueOutputBuffer(info, 0)
            }
        } catch (_: Exception) {}
    }

    private fun releaseDecoder() {
        decoderConfigured = false
        try { decoder?.stop() } catch (_: Exception) {}
        try { decoder?.release() } catch (_: Exception) {}
        decoder = null
    }

    /** Split a codec-config buffer (SPS + PPS NAL units, each with a
     *  start code) into the raw SPS and PPS bytes the decoder wants
     *  as csd-0 / csd-1 (no start code). Null when either is missing. */
    private fun parseSpsPps(config: ByteArray): Pair<ByteArray, ByteArray>? {
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        var i = 0
        while (i < config.size - 3) {
            // Find a start code: 00 00 00 01 or 00 00 01.
            val scLen = when {
                config[i] == 0.toByte() && config[i + 1] == 0.toByte() &&
                    config[i + 2] == 0.toByte() && config[i + 3] == 1.toByte() -> 4
                config[i] == 0.toByte() && config[i + 1] == 0.toByte() &&
                    config[i + 2] == 1.toByte() -> 3
                else -> { i++; continue }
            }
            val nalStart = i + scLen
            var j = nalStart
            while (j < config.size - 2) {
                if (config[j] == 0.toByte() && config[j + 1] == 0.toByte() &&
                    (config[j + 2] == 1.toByte() ||
                        (j + 3 < config.size && config[j + 2] == 0.toByte() &&
                            config[j + 3] == 1.toByte()))) break
                j++
            }
            val nal = config.copyOfRange(nalStart, j)
            if (nal.isNotEmpty()) {
                when (nal[0].toInt() and 0x1F) {
                    7 -> if (sps == null) sps = nal
                    8 -> if (pps == null) pps = nal
                }
            }
            i = j
        }
        val s = sps ?: return null
        val p = pps ?: return null
        return Pair(s, p)
    }

    companion object {
        private const val TAG = "VideoViewer"
        private const val CONNECT_TIMEOUT_MS = 3000
    }
}
