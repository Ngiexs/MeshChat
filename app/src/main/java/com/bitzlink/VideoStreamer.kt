package com.bitzlink

import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.SecretKey

/** The broadcaster side of direct video.
 *
 *  Captures the camera, encodes it to H.264, and serves the encoded
 *  stream over a direct TCP socket — NOT over Tor. Viewers connect
 *  straight to this phone's local IP on AppConfig.VIDEO_PORT, so it
 *  works when the phones can reach each other directly (same WiFi,
 *  or one phone's hotspot). It will not work over mobile data: the
 *  carrier NAT blocks inbound connections.
 *
 *  Every frame is AES-GCM encrypted with the group key (see
 *  VideoWire), so only group members can watch, even though the
 *  bytes travel direct. The signalling — who is live, and on what
 *  address/port — still goes over the Tor mesh (VIDEO_START), so a
 *  random scanner cannot find the stream. */
class VideoStreamer(
    private val ctx: Context,
    private val groupKey: SecretKey,
    private val previewSurface: Surface
) {
    interface Listener {
        fun onError(reason: String)
    }

    var listener: Listener? = null

    private val running = AtomicBoolean(false)
    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var encoder: MediaCodec? = null
    private var encoderInput: Surface? = null
    private var encodeThread: Thread? = null
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    // Viewers currently connected, by socket. The value is the
    // socket's output stream, used to push each encoded unit.
    private val viewers = ConcurrentHashMap<Socket, java.io.OutputStream>()

    // Latest codec config (SPS/PPS) from the encoder. Sent to every
    // viewer when it connects, so a late joiner can set up its
    // decoder before the first frame arrives.
    @Volatile private var configUnit: ByteArray? = null

    /** The local addresses to advertise in VIDEO_START, most
     *  useful first (WiFi / LAN addresses before anything else). */
    val addresses: List<String>
        get() = VideoNet.localAddresses()

    fun isRunning(): Boolean = running.get()

    fun start() {
        if (running.getAndSet(true)) return
        try {
            startServer()
            startEncoder()
            openCamera()
        } catch (e: Exception) {
            Log.w(TAG, "VideoStreamer start failed: ${e.message}")
            stop()
            listener?.onError("Could not start video: ${e.message}")
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        try { captureSession?.close() } catch (_: Exception) {}
        try { cameraDevice?.close() } catch (_: Exception) {}
        try { encoder?.stop() } catch (_: Exception) {}
        try { encoder?.release() } catch (_: Exception) {}
        try { encoderInput?.release() } catch (_: Exception) {}
        try { serverSocket?.close() } catch (_: Exception) {}
        for ((s, _) in viewers) { try { s.close() } catch (_: Exception) {} }
        viewers.clear()
        cameraThread?.quitSafely()
        cameraDevice = null
        captureSession = null
        encoder = null
        encoderInput = null
        serverSocket = null
        configUnit = null
    }

    // ── Direct TCP server ──────────────────────────────────────────

    private fun startServer() {
        val ss = ServerSocket(AppConfig.VIDEO_PORT)
        serverSocket = ss
        acceptThread = Thread({
            while (running.get()) {
                val s: Socket = try { ss.accept() } catch (_: Exception) { break }
                try { s.tcpNoDelay = true } catch (_: Exception) {}
                val out = try { s.getOutputStream() } catch (_: Exception) {
                    try { s.close() } catch (_: Exception) {}
                    continue
                }
                viewers[s] = out
                // A late joiner needs the codec config before it can
                // decode anything, so send it first.
                configUnit?.let { cfg ->
                    try {
                        synchronized(out) { out.write(cfg); out.flush() }
                    } catch (_: Exception) { dropViewer(s) }
                }
                Log.i(TAG, "VideoStreamer: viewer connected (${viewers.size})")
            }
        }, "video-accept").also { it.isDaemon = true; it.start() }
    }

    private fun dropViewer(s: Socket) {
        viewers.remove(s)
        try { s.close() } catch (_: Exception) {}
    }

    /** Push one framed+encrypted unit to every connected viewer. */
    private fun broadcast(unit: ByteArray) {
        for ((s, out) in viewers) {
            try {
                synchronized(out) { out.write(unit); out.flush() }
            } catch (_: Exception) {
                dropViewer(s)
            }
        }
    }

    // ── H.264 encoder ──────────────────────────────────────────────

    private fun startEncoder() {
        val format = MediaFormat.createVideoFormat(
            MediaFormat.MIMETYPE_VIDEO_AVC, VIDEO_WIDTH, VIDEO_HEIGHT)
        format.setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BITRATE)
        format.setInteger(MediaFormat.KEY_FRAME_RATE, VIDEO_FPS)
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, VIDEO_KEYFRAME_SEC)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoderInput = enc.createInputSurface()
        enc.start()
        encoder = enc

        encodeThread = Thread({
            val info = MediaCodec.BufferInfo()
            while (running.get()) {
                val idx = try {
                    enc.dequeueOutputBuffer(info, 10_000)
                } catch (_: Exception) { break }
                if (idx >= 0) {
                    val buf = try { enc.getOutputBuffer(idx) } catch (_: Exception) { null }
                    if (buf != null && info.size > 0) {
                        val bytes = ByteArray(info.size)
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        buf.get(bytes)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            // SPS/PPS: remember it and send it to
                            // viewers so they can set up a decoder.
                            val unit = VideoWire.encode(
                                bytes, VideoWire.TYPE_CONFIG, groupKey)
                            configUnit = unit
                            broadcast(unit)
                        } else if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) == 0) {
                            val unit = VideoWire.encode(
                                bytes, VideoWire.TYPE_FRAME, groupKey)
                            broadcast(unit)
                        }
                    }
                    try { enc.releaseOutputBuffer(idx, false) } catch (_: Exception) {}
                } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // Format is known; nothing to do — the config
                    // buffer carries SPS/PPS when it arrives.
                }
            }
        }, "video-encode").also { it.isDaemon = true; it.start() }
    }

    // ── Camera ─────────────────────────────────────────────────────

    private fun openCamera() {
        val mgr = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = chooseCamera(mgr) ?: throw IOException("No camera found")
        val thread = HandlerThread("video-camera").also { it.start() }
        cameraThread = thread
        cameraHandler = Handler(thread.looper)
        try {
            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (!running.get()) { try { device.close() } catch (_: Exception) {}; return }
                    cameraDevice = device
                    startCaptureSession(device)
                }
                override fun onDisconnected(device: CameraDevice) {
                    try { device.close() } catch (_: Exception) {}
                }
                override fun onError(device: CameraDevice, error: Int) {
                    try { device.close() } catch (_: Exception) {}
                    listener?.onError("Camera error ($error)")
                }
            }, cameraHandler)
        } catch (e: SecurityException) {
            throw IOException("Camera permission not granted")
        }
    }

    /** Front camera first (a live stream is usually you talking to
     *  the group); fall back to any back camera. */
    private fun chooseCamera(mgr: CameraManager): String? {
        var back: String? = null
        for (id in mgr.cameraIdList) {
            val facing = try {
                mgr.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING)
            } catch (_: Exception) { null }
            if (facing == CameraCharacteristics.LENS_FACING_FRONT) return id
            if (facing == CameraCharacteristics.LENS_FACING_BACK && back == null) back = id
        }
        return back ?: mgr.cameraIdList.firstOrNull()
    }

    private fun startCaptureSession(device: CameraDevice) {
        val encSurface = encoderInput ?: return
        val targets = listOf(previewSurface, encSurface)
        try {
            device.createCaptureSession(targets,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (!running.get()) return
                        captureSession = session
                        val req = device.createCaptureRequest(
                            CameraDevice.TEMPLATE_RECORD)
                        req.addTarget(previewSurface)
                        req.addTarget(encSurface)
                        try {
                            session.setRepeatingRequest(
                                req.build(), null, cameraHandler)
                        } catch (e: Exception) {
                            listener?.onError("Could not start camera: ${e.message}")
                        }
                    }
                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        listener?.onError("Could not start camera")
                    }
                }, cameraHandler)
        } catch (e: Exception) {
            listener?.onError("Could not start camera: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "VideoStreamer"
        const val VIDEO_WIDTH = 640
        const val VIDEO_HEIGHT = 480
        const val VIDEO_FPS = 15
        const val VIDEO_BITRATE = 600_000
        const val VIDEO_KEYFRAME_SEC = 2
    }
}

/** This phone's direct (non-Tor) addresses, for the VIDEO_START
 *  announcement. WiFi / LAN addresses first, since those are the
 *  ones another phone on the same network can actually reach. */
object VideoNet {
    fun localAddresses(): List<String> {
        val found = ArrayList<String>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return found
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        found.add(addr.hostAddress ?: continue)
                    }
                }
            }
        } catch (_: Exception) {}
        // Prefer private LAN addresses (same-WiFi), which are the
        // ones a viewer can actually connect to.
        found.sortWith(compareBy(
            { !(it.startsWith("192.168.") || it.startsWith("10.") || it.startsWith("172.")) },
            { it }))
        return found
    }
}
