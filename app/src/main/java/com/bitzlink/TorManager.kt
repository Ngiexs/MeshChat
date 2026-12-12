package com.bitzlink

import android.content.Context
import android.util.Base64
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FileReader
import java.io.FileWriter
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class TorManager private constructor(private val ctx: Context) {

    interface Listener {
        fun onTorReady(socksPort: Int, onionAddress: String?)
        fun onError(err: String?)
        fun onProgress(percent: Int)
    }

    abstract class SimpleListener : Listener {
        override fun onProgress(percent: Int) {}
    }

    private val lock = Any()

    @Volatile private var running = false
    @Volatile private var runningHostMode = false
    @Volatile private var ready = false
    @Volatile private var torProcess: Process? = null
    @Volatile private var onionAddress: String? = null
    @Volatile private var socksPort = 0
    @Volatile private var currentGroup = ""
    // "obfs4" / "Snowflake" / "custom" while Tor is running
    // through bridges, null when direct. Mode name only —
    // bridge addresses never reach the status line or logcat.
    @Volatile private var activeBridgeLabel: String? = null

    fun bridgeLabel(): String? = activeBridgeLabel

    private val pendingListeners = ArrayList<Listener>()
    // The Tor thread of the current generation, so a mode
    // switch can wait for the old process to actually exit
    // (data-dir lock) without blocking the caller.
    @Volatile private var torThread: Thread? = null

    /** Queue a listener for Tor-ready, bounded and deduped by
     *  identity: repeated start() calls during bootstrap must
     *  not stack duplicate listeners. Caller holds [lock]. */
    private fun addPendingListener(listener: Listener?) {
        if (listener == null) return
        if (pendingListeners.any { it === listener }) return
        while (pendingListeners.size >= MAX_PENDING_LISTENERS)
            pendingListeners.removeAt(0)
        pendingListeners.add(listener)
    }
    private val generation = AtomicLong(0)

    fun getSocksPort(): Int = socksPort

    private fun getHsDir(safeGroup: String?): File {
        val filesDir = ctx.filesDir
        return if (safeGroup.isNullOrEmpty()) File(filesDir, "tor_hs")
        else File(filesDir, "tor_hs${File.separator}$safeGroup")
    }

    private fun pickFreePort(): Int = try {
        ServerSocket(0).use { it.localPort }
    } catch (e: Exception) {
        Log.w(TRACE, "TorManager: pickFreePort failed, using default")
        DEFAULT_SOCKS_PORT
    }

    @JvmOverloads
    fun start(publishHiddenService: Boolean, listener: Listener?,
              groupName: String = "") {
        var notifyNow = false
        var portToSend = 0
        var onionToSend: String? = null
        var stopped: StoppedTor? = null
        // Start the new Tor thread only after the old process has
        // actually exited (finishStop, outside the lock), or the new
        // Tor can fail locking the shared tor_data dir.
        var pendingStart: Triple<String, Boolean, Long>? = null

        val safeGroup = GroupRegistry.sanitize(groupName)

        synchronized(lock) {
            val sameMode = runningHostMode == publishHiddenService
            val sameGroup = safeGroup == currentGroup

            if (running && sameMode && sameGroup) {
                if (ready) {
                    notifyNow = true
                    portToSend = getSocksPort()
                    onionToSend = onionAddress
                } else {
                    addPendingListener(listener)
                }
            } else {
                if (running) {
                    Log.i(TRACE, "TorManager: switching group '$currentGroup' -> " +
                        "'$safeGroup' (host=$publishHiddenService)")
                    stopped = beginStopLocked()
                }
                val myGen = generation.incrementAndGet()
                running = true
                runningHostMode = publishHiddenService
                currentGroup = safeGroup
                ready = false
                onionAddress = null
                addPendingListener(listener)
                pendingStart = Triple(safeGroup, publishHiddenService, myGen)
            }
        }

        // finishStop waits up to ~5 s for the old process: it
        // must never run on the caller's thread (start() is
        // called from the UI). The new Tor thread joins the old
        // one first, so the shared tor_data dir lock is safe
        // without blocking anyone here.
        val prevThread = torThread
        stopped?.let { st ->
            Thread({ finishStop(st) }, "tor-stop")
                .apply { isDaemon = true; start() }
        }
        pendingStart?.let { (group, hostMode, gen) ->
            val t = Thread({
                try { prevThread?.join(6000) }
                catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                runTor(group, hostMode, gen)
            }, "tor-manager")
            t.isDaemon = true
            torThread = t
            t.start()
        }

        if (notifyNow && listener != null) {
            try { listener.onTorReady(portToSend, onionToSend) }
            catch (_: Exception) {}
        }
    }

    fun stop() {
        val stopped: StoppedTor
        synchronized(lock) {
            generation.incrementAndGet()
            stopped = beginStopLocked()
        }
        // Waiting for the process to exit can take ~5 s; never
        // block the caller (leave/panic run on the UI thread).
        Thread({ finishStop(stopped) }, "tor-stop")
            .apply { isDaemon = true; start() }
    }

    fun isRunning(): Boolean = running
    fun isReady(): Boolean = ready
    fun isHostMode(): Boolean = runningHostMode

    fun getOnionAddress(): String? {
        val cached = onionAddress
        if (!cached.isNullOrEmpty()) return cached

        try {
            val hsDir = getHsDir(currentGroup)
            val h = File(hsDir, "hostname")
            if (!h.exists()) return null
            BufferedReader(FileReader(h)).use { r ->
                val line = r.readLine()?.trim()
                if (line != null) {
                    onionAddress = line
                    return line
                }
            }
        } catch (e: Exception) {
            Log.w(TRACE, "TorManager: read hostname failed: ${e.message}")
        }
        return null
    }

    fun hasExistingHsIdentity(groupName: String?): Boolean {
        val hsDir = getHsDir(GroupRegistry.sanitize(groupName))
        val hostnameFile = File(hsDir, "hostname")
        val secretFile = File(hsDir, "hs_ed25519_secret_key")
        return hostnameFile.exists() && secretFile.exists()
    }

    fun readOnionFromDisk(groupName: String?): String? = try {
        val hsDir = getHsDir(GroupRegistry.sanitize(groupName))
        val h = File(hsDir, "hostname")
        if (!h.exists()) null
        else BufferedReader(FileReader(h)).use { it.readLine()?.trim() }
    } catch (_: Exception) { null }

    data class HsIdentity(
        val onion: String,
        val secretB64: String,
        val publicB64: String
    )

    /** Public room (0.5.3): install the one shared hidden-service
     *  identity for the public group, from PublicRoomSecrets.kt.
     *  Every phone installs the SAME identity, so every phone
     *  publishes the SAME onion address and any phone can take
     *  over as host. */
    fun installPublicHsIdentity(): Boolean = installHsIdentity(
        AppConfig.PUBLIC_GROUP,
        PublicRoomSecrets.PUBLIC_ONION,
        PublicRoomSecrets.PUBLIC_HS_SECRET_B64,
        PublicRoomSecrets.PUBLIC_HS_PUBLIC_B64,
        "public-room")

    /** Install a known hidden-service identity for [groupName].
     *  Used for the public room and for private rooms (where the
     *  identity travels inside the invite, so every member can
     *  publish the same onion and failover works).
     *
     *  Idempotent: if the files on disk already match, nothing is
     *  written. If Tor is currently running for this group and the
     *  files do NOT match, refuse to rewrite them under the live
     *  process; the caller must stop/switch first. The check is
     *  byte-for-byte equality. Do NOT check the pubkey embedded
     *  in the secret file: Tor stores an EXPANDED key (clamped
     *  scalar + prefix), not seed||pubkey, so the embedded bytes
     *  never equal the public key file for real Tor-generated
     *  keys. */
    fun installHsIdentity(
        groupName: String,
        onion: String,
        secretB64: String,
        publicB64: String,
        logLabel: String = "hidden-service"
    ): Boolean {
        if (groupName.isEmpty() || onion.isEmpty() ||
            secretB64.isEmpty() || publicB64.isEmpty()) return false
        return try {
            val secretBytes = decodeBase64(secretB64) ?: return false
            val publicBytes = decodeBase64(publicB64) ?: return false
            if (secretBytes.size != 96 || publicBytes.size != 64)
                return false
            if (!onion.endsWith(".onion")) return false

            val safe = GroupRegistry.sanitize(groupName)
            val hsDir = getHsDir(safe)
            if (!hsDir.exists() && !hsDir.mkdirs()) return false

            val hostnameFile = File(hsDir, "hostname")
            val secretFile = File(hsDir, "hs_ed25519_secret_key")
            val publicFile = File(hsDir, "hs_ed25519_public_key")

            val curHost = try { readTextFile(hostnameFile).trim() }
                catch (_: Exception) { "" }
            val curSec = try { readBytesFile(secretFile) }
                catch (_: Exception) { ByteArray(0) }
            val curPub = try { readBytesFile(publicFile) }
                catch (_: Exception) { ByteArray(0) }
            val curOk = curHost == onion &&
                curSec.contentEquals(secretBytes) &&
                curPub.contentEquals(publicBytes)
            // Boolean only in the log: no identity fingerprints,
            // no onion address.
            Log.i(TRACE, "TorManager: $logLabel identity " +
                "identityOk=$curOk")
            if (curOk) {
                if (safe == currentGroup) onionAddress = onion
                return true
            }
            if (running && safe == currentGroup) {
                Log.w(TRACE, "TorManager: $logLabel identity " +
                    "mismatch while Tor is running; not rewriting")
                return false
            }

            // Temp-file-then-rename, so a failure mid-write never
            // leaves a half-written identity.
            val tmpHost = File(hsDir, "hostname.tmp")
            val tmpSecret = File(hsDir, "hs_ed25519_secret_key.tmp")
            val tmpPublic = File(hsDir, "hs_ed25519_public_key.tmp")
            writeTextFile(tmpHost, onion)
            writeBytesFile(tmpSecret, secretBytes)
            writeBytesFile(tmpPublic, publicBytes)
            if (!tmpHost.renameTo(hostnameFile) ||
                !tmpSecret.renameTo(secretFile) ||
                !tmpPublic.renameTo(publicFile)) {
                tmpHost.delete(); tmpSecret.delete(); tmpPublic.delete()
                return false
            }

            val hostNow = try { readTextFile(hostnameFile).trim() }
                catch (_: Exception) { "?" }
            var writtenOk = false
            try {
                val sBytes = readBytesFile(secretFile)
                val pBytes = readBytesFile(publicFile)
                writtenOk = hostNow == onion &&
                    sBytes.contentEquals(secretBytes) &&
                    pBytes.contentEquals(publicBytes)
            } catch (_: Exception) { writtenOk = false }
            Log.i(TRACE, "TorManager: $logLabel identity written " +
                "identityOk=$writtenOk")
            if (!writtenOk) {
                // Don't publish a wrong identity: leave the files
                // in place (Tor will refuse them) and let the next
                // start retry. Deleting them would let Tor invent
                // a fresh random onion, which splits the room.
                Log.w(TRACE, "TorManager: bad $logLabel identity " +
                    "written, NOT publishing it")
                return false
            }

            secretFile.setReadable(true, true)
            secretFile.setWritable(true, true)
            secretFile.setExecutable(false, false)
            publicFile.setReadable(true, true)
            publicFile.setWritable(true, true)
            hostnameFile.setReadable(true, true)
            hostnameFile.setWritable(true, true)

            if (safe == currentGroup) onionAddress = onion
            Log.i(TRACE, "TorManager: installed $logLabel HS identity")
            true
        } catch (e: Exception) {
            Log.w(TRACE, "installHsIdentity failed: ${e.message}")
            false
        }
    }

    private fun decodeBase64(value: String): ByteArray? = try {
        Base64.decode(value, Base64.NO_WRAP or Base64.URL_SAFE)
    } catch (_: Exception) {
        try { Base64.decode(value, Base64.NO_WRAP) }
        catch (_: Exception) { null }
    }

    /** Read a complete Tor-generated identity back from disk.
     *  Null unless hostname + 96-byte secret + 64-byte public
     *  key are all present and well-formed. */
    fun readHsIdentity(groupName: String?): HsIdentity? {
        if (groupName.isNullOrEmpty()) return null
        return try {
            val hsDir = getHsDir(GroupRegistry.sanitize(groupName))
            val onion = readTextFile(File(hsDir, "hostname")).trim()
            val secret = readBytesFile(
                File(hsDir, "hs_ed25519_secret_key"))
            val public = readBytesFile(
                File(hsDir, "hs_ed25519_public_key"))
            if (!onion.endsWith(".onion") || secret.size != 96 ||
                public.size != 64) null
            else HsIdentity(
                onion,
                Base64.encodeToString(secret, Base64.NO_WRAP),
                Base64.encodeToString(public, Base64.NO_WRAP))
        } catch (_: Exception) { null }
    }

    /** Delete one group's hidden-service directory. Refuses
     *  while Tor is running for that group; the caller stops
     *  the service/Tor first. */
    fun deleteHsIdentity(groupName: String?): Boolean {
        if (groupName.isNullOrEmpty()) return false
        val safe = GroupRegistry.sanitize(groupName)
        if (running && safe == currentGroup) return false
        val hsDir = getHsDir(safe)
        if (!hsDir.exists()) return true
        return hsDir.deleteRecursively()
    }

    // The one group Tor is currently allowed to invent a fresh
    // identity for. Every other private group must already have
    // a saved identity; otherwise Tor would publish a random
    // onion and split the room (see runTor).
    @Volatile private var generatingGroup: String? = null

    /**
     * Ask Tor itself to generate a fresh hidden-service identity
     * for a brand-new private room. Never hand-roll ed25519 keys:
     * Tor stores an expanded secret key, and OpenSSL-style
     * seed||pubkey files are rejected by Tor.
     *
     * Starts Tor in publish mode for [groupName], waits for the
     * identity files, reads them back, stops Tor, and reports
     * exactly once. The caller must stop any live room session
     * first: this switches the single Tor process.
     */
    fun generateHsIdentity(
        groupName: String,
        onProgress: (Int) -> Unit,
        onDone: (HsIdentity?, String?) -> Unit
    ) {
        val safe = GroupRegistry.sanitize(groupName)
        readHsIdentity(groupName)?.let {
            onDone(it, null)
            return
        }
        // Clear a partial identity from an interrupted attempt so
        // Tor generates a clean one instead of reusing half a key.
        if (!(running && safe == currentGroup)) {
            try { getHsDir(safe).deleteRecursively() }
            catch (_: Exception) {}
        }
        generatingGroup = safe
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        fun finish(identity: HsIdentity?, error: String?) {
            if (!finished.compareAndSet(false, true)) return
            if (generatingGroup == safe) generatingGroup = null
            try { stop() } catch (_: Exception) {}
            onDone(identity, error)
        }
        start(true, object : SimpleListener() {
            override fun onTorReady(socksPort: Int, onion: String?) {
                Thread({
                    var identity: HsIdentity? = null
                    var waitedMs = 0
                    while (identity == null && waitedMs < 20_000) {
                        identity = readHsIdentity(groupName)
                        if (identity == null) {
                            try { Thread.sleep(250) }
                            catch (_: InterruptedException) {
                                Thread.currentThread().interrupt()
                                break
                            }
                            waitedMs += 250
                        }
                    }
                    if (identity != null) finish(identity, null)
                    else finish(null,
                        "Tor did not create the room identity. Try again.")
                }, "tor-identity-read").apply {
                    isDaemon = true; start()
                }
            }
            override fun onError(err: String?) {
                finish(null, err ?: "Tor failed to start")
            }
            override fun onProgress(percent: Int) {
                try { onProgress(percent) } catch (_: Exception) {}
            }
        }, groupName)
    }

    fun probeExistingHost(onion: String?, port: Int,
                          probeName: String, timeoutMs: Long): Boolean {
        if (onion.isNullOrEmpty()) return false
        if (!running || !ready) {
            Log.i(TRACE, "probe: tor not ready, skipping")
            return false
        }
        val sp = getSocksPort()
        if (sp <= 0) return false

        var s: Socket? = null
        try {
            val proxy = Proxy(Proxy.Type.SOCKS,
                InetSocketAddress("127.0.0.1", sp))
            s = Socket(proxy)
            s.tcpNoDelay = true
            val tMs = timeoutMs.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
            s.soTimeout = tMs
            s.connect(InetSocketAddress.createUnresolved(onion, port), tMs)

            val out = PrintWriter(s.getOutputStream(), true)
            // PING, not HELLO: a HELLO probe would now be rejected
            // (no group-key proof), and a HELLO used to make the
            // server hand out the group key to the prober.
            out.println(Protocol.pack(Protocol.PING, probeName))
            out.flush()

            val line = BoundedLineReader(
                InputStreamReader(s.getInputStream(), Charsets.UTF_8),
                256_000).readLine()
            if (line == null) {
                Log.i(TRACE, "probe: connected but no bytes, dead")
                return false
            }
            val p = Protocol.unpack(line)
            if (p.isNotEmpty()) {
                val t = p[0]
                // A CHALLENGE proves the server is alive too: it is
                // the first line a 0.4.5+ server sends on connect.
                // The PING we sent is dropped by the server's
                // pre-HELLO gate, so no PONG comes back.
                if (t == Protocol.PONG || t == Protocol.CHALLENGE) {
                    Log.w(TRACE, "probe: live host, type=$t")
                    return true
                }
            }
            Log.i(TRACE, "probe: unexpected first line, dead")
            return false
        } catch (e: Exception) {
            Log.i(TRACE, "probe: ${e.message}")
            return false
        } finally {
            try { s?.close() } catch (_: Exception) {}
        }
    }


    @Throws(Exception::class)
    private fun readTextFile(f: File): String =
        BufferedReader(FileReader(f)).use { r ->
            val sb = StringBuilder()
            var line = r.readLine()
            while (line != null) {
                sb.append(line).append('\n')
                line = r.readLine()
            }
            sb.toString()
        }

    @Throws(Exception::class)
    private fun readBytesFile(f: File): ByteArray =
        FileInputStream(f).use { ins ->
            val buf = ByteArray(f.length().toInt())
            var off = 0
            while (off < buf.size) {
                val n = ins.read(buf, off, buf.size - off)
                if (n <= 0) break
                off += n
            }
            if (off == buf.size) buf else buf.copyOf(off)
        }

    @Throws(Exception::class)
    private fun writeTextFile(f: File, s: String) {
        FileWriter(f).use { it.write(s) }
    }

    @Throws(Exception::class)
    private fun writeBytesFile(f: File, b: ByteArray) {
        FileOutputStream(f).use { it.write(b) }
    }

    private data class StoppedTor(val process: Process?,
                                    val listeners: List<Listener>)

    /** Capture the process/listeners under lock; the caller waits
     *  for the process OUTSIDE the lock (finishStop), so stop/start
     *  on the UI thread cannot block every other TorManager call. */
    private fun beginStopLocked(): StoppedTor {
        running = false
        ready = false
        activeBridgeLabel = null
        val p = torProcess
        torProcess = null
        socksPort = 0
        val listeners = pendingListeners.toList()
        pendingListeners.clear()
        return StoppedTor(p, listeners)
    }

    private fun finishStop(stopped: StoppedTor) {
        val p = stopped.process
        if (p != null) {
            Log.i(TRACE, "TorManager: stopping tor process")
            p.destroy()
            try {
                if (!p.waitFor(3, TimeUnit.SECONDS)) {
                    p.destroyForcibly()
                    p.waitFor(2, TimeUnit.SECONDS)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                p.destroyForcibly()
            }
        }
        // Listeners that were waiting for Tor get an error, not
        // silence: otherwise the caller waits forever.
        for (l in stopped.listeners) {
            try { l.onError("stopped") } catch (_: Exception) {}
        }
    }

    private fun runTor(safeGroup: String, publishHiddenService: Boolean,
                       myGen: Long) {
        var unexpectedExit = false
        var proc: Process? = null
        try {
            val filesDir = ctx.filesDir
            val torDataDir = File(filesDir, "tor_data")
            val hsDir = getHsDir(safeGroup)

            if (!torDataDir.exists() && !torDataDir.mkdirs()) {
                fail("could not create tor_data", myGen)
                return
            }

            if (publishHiddenService) {
                if (!hsDir.exists() && !hsDir.mkdirs()) {
                    fail("could not create tor_hs", myGen)
                    return
                }
                // Make sure the room identity is on disk before Tor
                // reads it. This also runs when the app was relaunched
                // straight into an active session (the launch screen
                // skips the join screen, so the install there never
                // runs). The old Tor has already stopped by this
                // point, so nothing is running with these files.
                if (safeGroup ==
                    GroupRegistry.sanitize(AppConfig.PUBLIC_GROUP)) {
                    installPublicHsIdentity()
                } else if (PrivateRooms.isPrivateGroup(safeGroup)) {
                    val room = PrivateRoomStore(ctx)
                        .getByGroupId(safeGroup)
                    if (room != null) {
                        if (!installHsIdentity(
                                room.groupId, room.onion,
                                room.hsSecretB64, room.hsPublicB64,
                                "private-room")) {
                            fail("private room identity could not " +
                                "be installed", myGen)
                            return
                        }
                    } else if (generatingGroup != safeGroup) {
                        // No saved identity and Tor was not asked to
                        // create one: publishing now would invent a
                        // random onion and split the room.
                        fail("private room identity is missing", myGen)
                        return
                    }
                    // generatingGroup == safeGroup: this is the
                    // create-room flow; Tor generates the identity.
                }
            }

            val myPort = pickFreePort()
            synchronized(lock) {
                if (generation.get() != myGen || !running) return
                socksPort = myPort
            }
            Log.i(TRACE, "TorManager: picked SOCKS port $myPort for group '$safeGroup'")

            Log.i(TRACE, "TorManager: bundled Tor ${AppConfig.TOR_VERSION}")
            // Bridges: resolve BEFORE writing torrc or starting
            // anything. Bridges on but unusable (transport file
            // missing, malformed lines, no lines saved) fails
            // closed — Tor does not start at all, and never
            // silently falls back to a direct connection while
            // the user believes Tor use is hidden. Bridges off
            // returns no lines, so torrc is exactly as before.
            val bridgePlan = TorBridges.plan(ctx)
            if (bridgePlan.error != null) {
                Log.w(TRACE, "TorManager: bridges on but " +
                    "unusable, not starting Tor")
                fail(bridgePlan.error, myGen)
                return
            }
            activeBridgeLabel = bridgePlan.label
            val torrcFile = File(filesDir, "torrc")
            FileWriter(torrcFile).use { w ->
                w.write("DataDirectory ${torDataDir.absolutePath}\n")
                w.write("SocksPort 127.0.0.1:$myPort\n")
                w.write("Log notice stdout\n")
                w.write("RunAsDaemon 0\n")
                w.write("ClientUseIPv4 1\n")
                w.write("ClientUseIPv6 0\n")
                for (line in bridgePlan.torrcLines)
                    w.write("$line\n")
                if (publishHiddenService) {
                    w.write("HiddenServiceDir ${hsDir.absolutePath}\n")
                    w.write("HiddenServicePort 8888 127.0.0.1:8888\n")
                }
            }

            val torBinaryPath = ctx.applicationInfo.nativeLibraryDir + "/libtor.so"
            val torBin = File(torBinaryPath)
            Log.i(TRACE, "TorManager: tor binary at $torBinaryPath")

            if (!torBin.exists()) { fail("libtor.so not found", myGen); return }
            if (!torBin.canExecute()) torBin.setExecutable(true, false)

            val pb = ProcessBuilder(torBinaryPath, "-f", torrcFile.absolutePath)
            pb.directory(filesDir)
            pb.redirectErrorStream(true)

            val started = pb.start()
            proc = started

            synchronized(lock) {
                if (generation.get() != myGen || !running) {
                    started.destroyForcibly()
                    return
                }
                torProcess = started
            }

            Log.i(TRACE, "TorManager: tor process started")

            // Bootstrap timeout: a Tor that never reaches 100%
            // (blocked network, dead guards) must error the
            // waiting listeners instead of leaving the app on
            // "Tor bootstrap…" forever. Cold start takes
            // minutes, so the budget is generous.
            Thread({
                try { Thread.sleep(BOOTSTRAP_TIMEOUT_MS) }
                catch (_: InterruptedException) { return@Thread }
                val timedOut = synchronized(lock) {
                    generation.get() == myGen && running && !ready
                }
                if (timedOut) {
                    Log.w(TRACE, "TorManager: bootstrap timed out")
                    try { started.destroyForcibly() }
                    catch (_: Exception) {}
                    fail("Tor bootstrap timed out", myGen)
                }
            }, "tor-bootstrap-watchdog")
                .apply { isDaemon = true; start() }

            // Bounded reader, and Tor's stdout is NOT logged
            // line by line: it fingerprints activity (circuit
            // and connection events) into logcat. Only the
            // bootstrap percentage is surfaced.
            val reader = BoundedLineReader(
                InputStreamReader(started.inputStream, Charsets.UTF_8),
                256_000)
            reader.let {
                var announced = false
                var lastPct = -1
                var line = reader.readLine()
                while (line != null) {

                    if (!announced && line.contains("Bootstrapped ")) {
                        val idx = line.indexOf("Bootstrapped ")
                        if (idx >= 0) {
                            val end = line.indexOf('%', idx)
                            if (end > idx) {
                                val pctStr = line.substring(idx + 12, end).trim()
                                val pct = pctStr.toIntOrNull()
                                if (pct != null && pct != lastPct) {
                                    lastPct = pct
                                    notifyProgress(pct)
                                }
                            }
                        }
                    }

                    if (!announced && line.contains("Bootstrapped 100%")) {
                        announced = true
                        Log.i(TRACE, "TorManager: bootstrapped for group '$safeGroup'")

                        var onion: String? = null
                        if (publishHiddenService) {
                            val hostname = File(hsDir, "hostname")
                            var i = 0
                            while (i < 15 && !hostname.exists()) {
                                try { Thread.sleep(1000) }
                                catch (_: InterruptedException) {
                                    Thread.currentThread().interrupt()
                                    break
                                }
                                i++
                            }
                            if (hostname.exists()) {
                                onion = BufferedReader(FileReader(hostname))
                                    .use { it.readLine() }?.trim()
                            }
                        }
                        notifyReady(onion, myGen)
                    }
                    line = reader.readLine()
                }
            }
            Log.i(TRACE, "TorManager: tor process exited")
            synchronized(lock) {
                if (generation.get() == myGen && running) unexpectedExit = true
            }
        } catch (e: Exception) {
            if (generation.get() == myGen) {
                Log.e(TRACE, "TorManager failed: ${e.message}", e)
                fail(e.message, myGen)
            }
        } finally {
            // Never orphan the Tor process: if this generation
            // was superseded or failed while the process is
            // still alive, kill it. (A process that exited on
            // its own makes this a no-op.)
            try {
                val p = proc
                if (p != null && p.isAlive &&
                    generation.get() != myGen) p.destroyForcibly()
            } catch (_: Exception) {}
            synchronized(lock) {
                if (generation.get() == myGen) {
                    running = false
                    ready = false
                    activeBridgeLabel = null
                    torProcess = null
                }
            }
        }
        if (unexpectedExit) {
            Log.w(TRACE, "TorManager: tor died unexpectedly, notifying listeners")
            fail("Tor process exited unexpectedly", myGen)
        }
    }

    private fun notifyProgress(pct: Int) {
        val toNotify: List<Listener>
        synchronized(lock) {
            if (!running) return
            toNotify = ArrayList(pendingListeners)
        }
        for (l in toNotify) {
            try { l.onProgress(pct) } catch (_: Exception) {}
        }
    }

    private fun notifyReady(onion: String?, myGen: Long) {
        val toNotify: List<Listener>
        val portAtReady: Int
        synchronized(lock) {
            if (generation.get() != myGen) return
            if (!running) return
            onionAddress = onion
            ready = true
            portAtReady = getSocksPort()
            toNotify = ArrayList(pendingListeners)
            pendingListeners.clear()
        }
        for (l in toNotify) {
            try { l.onTorReady(portAtReady, onion) }
            catch (e: Exception) {
                Log.w(TRACE, "TorManager: listener threw: ${e.message}")
            }
        }
    }

    private fun fail(err: String?, myGen: Long) {
        val toNotify: List<Listener>
        val procToKill: Process?
        synchronized(lock) {
            if (generation.get() != myGen) return
            running = false
            ready = false
            activeBridgeLabel = null
            procToKill = torProcess
            torProcess = null
            toNotify = ArrayList(pendingListeners)
            pendingListeners.clear()
        }
        // A failed Tor must not keep running orphaned.
        try { procToKill?.destroyForcibly() } catch (_: Exception) {}
        for (l in toNotify) {
            try { l.onError(err) } catch (_: Exception) {}
        }
    }

    companion object {
        private const val TRACE = "MeshTrace"
        const val DEFAULT_SOCKS_PORT = 9050
        private const val MAX_PENDING_LISTENERS = 8
        private const val BOOTSTRAP_TIMEOUT_MS = 5 * 60 * 1000L

        @Volatile private var sInstance: TorManager? = null

        @JvmStatic
        fun get(ctx: Context): TorManager {
            var inst = sInstance
            if (inst == null) {
                synchronized(TorManager::class.java) {
                    inst = sInstance
                    if (inst == null) {
                        inst = TorManager(ctx.applicationContext)
                        sInstance = inst
                    }
                }
            }
            return inst!!
        }
    }
}