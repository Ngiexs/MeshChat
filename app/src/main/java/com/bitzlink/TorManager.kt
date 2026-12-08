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
import java.security.MessageDigest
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

    private val pendingListeners = ArrayList<Listener>()
    private val generation = AtomicLong(0)

    fun getSocksPort(): Int = socksPort

    fun getCurrentGroup(): String = currentGroup

    fun setActiveGroup(groupName: String?) {
        currentGroup = GroupRegistry.sanitize(groupName)
    }

    private fun getHsDir(safeGroup: String?): File {
        val filesDir = ctx.filesDir
        return if (safeGroup.isNullOrEmpty()) File(filesDir, "tor_hs")
        else File(filesDir, "tor_hs${File.separator}$safeGroup")
    }

    /** First 12 hex chars of SHA-256 — a fingerprint, not the key
     *  itself. Safe to log. Lets us tell, from one log line,
     *  which secret the running APK actually carries, vs the
     *  fresh verified one (secret file 53f61f0e6b18,
     *  seed cbd93cee7bf0, public file 13bea614bab3). The old
     *  checks (sizes + embedded pubkey) cannot tell them apart:
     *  a corrupted seed still has the right sizes, the right
     *  onion and a matching embedded pubkey, yet Tor — which
     *  derives the pubkey from the seed — refuses it. */
    private fun shaPrefix(bytes: ByteArray): String = try {
        val d = MessageDigest.getInstance("SHA-256").digest(bytes)
        d.joinToString("") { "%02x".format(it) }.take(12)
    } catch (_: Exception) { "?" }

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
                } else if (listener != null) {
                    pendingListeners.add(listener)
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
                if (listener != null) pendingListeners.add(listener)
                pendingStart = Triple(safeGroup, publishHiddenService, myGen)
            }
        }

        stopped?.let { finishStop(it) }
        pendingStart?.let { (group, hostMode, gen) ->
            val t = Thread({
                runTor(group, hostMode, gen)
            }, "tor-manager")
            t.isDaemon = true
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
        finishStop(stopped)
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

    /** Public room (0.5.3): install the one shared hidden-service
     *  identity for the public group, from PublicRoomSecrets.kt
     *  (a plain gitignored file that ships inside the zip — never
     *  a literal anywhere else in source, never on GitHub).
     *  Every phone installs the SAME identity, so every phone
     *  publishes the SAME onion address and any phone can take
     *  over as host. Overwrites any random identity an old build
     *  left behind for this group — if it didn't, phones would
     *  publish different onions and never find each other.
     *  Idempotent: if the files on disk already match, nothing is
     *  written. Returns true when the public identity is on disk. */
    fun installPublicHsIdentity(): Boolean {
        val group = AppConfig.PUBLIC_GROUP
        val onion = PublicRoomSecrets.PUBLIC_ONION
        val secretB64 = PublicRoomSecrets.PUBLIC_HS_SECRET_B64
        val publicB64 = PublicRoomSecrets.PUBLIC_HS_PUBLIC_B64
        if (onion.isEmpty() || secretB64.isEmpty() ||
            publicB64.isEmpty()) return false
        return try {
            val secretBytes = Base64.decode(secretB64,
                Base64.NO_WRAP or Base64.URL_SAFE)
            val publicBytes = Base64.decode(publicB64,
                Base64.NO_WRAP or Base64.URL_SAFE)
            if (secretBytes.isEmpty() || publicBytes.isEmpty()) return false
            if (!onion.endsWith(".onion")) return false

            // Log what THIS APK's constants decode to, before any
            // disk comparison: if an incremental rebuild kept the
            // old corrupted secret inlined (const vals are inlined
            // at compile time), this fingerprint will NOT be
            // 53f61f0e6b18 even though the source file on the phone
            // is the fresh one — and that is the whole diagnosis.
            Log.i(TRACE, "TorManager: public-room source identity: " +
                "secretSha=${shaPrefix(secretBytes)} " +
                "seedSha=${shaPrefix(secretBytes.copyOfRange(32, 64))} " +
                "publicSha=${shaPrefix(publicBytes)}")

            val safe = GroupRegistry.sanitize(group)
            val hsDir = getHsDir(safe)
            if (!hsDir.exists() && !hsDir.mkdirs()) return false

            val hostnameFile = File(hsDir, "hostname")
            val secretFile = File(hsDir, "hs_ed25519_secret_key")
            val publicFile = File(hsDir, "hs_ed25519_public_key")

            // Already installed? Skip the write — and, importantly,
            // skip it while Tor may be running with these files.
            val curHost = try { readTextFile(hostnameFile).trim() }
                catch (_: Exception) { "" }
            val curSec = try { readBytesFile(secretFile) }
                catch (_: Exception) { ByteArray(0) }
            val curPub = try { readBytesFile(publicFile) }
                catch (_: Exception) { ByteArray(0) }
            // Verify what's on disk every time, not just after a write:
            // the skip path used to be silent, so a bad identity was
            // accepted forever with nothing in the log. The check is
            // byte-for-byte equality with the known-good constants.
            // Do NOT check the pubkey embedded in the secret file:
            // Tor stores an EXPANDED key (clamped scalar + prefix),
            // not seed||pubkey, so the embedded bytes never equal the
            // public key file for real Tor-generated keys. The old
            // pubkeyMatch check rejected the good identity on every
            // call, so the files were re-written forever and the
            // install always reported "bad identity".
            val curOk = curHost == onion &&
                curSec.contentEquals(secretBytes) &&
                curPub.contentEquals(publicBytes)
            Log.i(TRACE, "TorManager: public-room identity on disk: " +
                "host=$curHost secret=${curSec.size} public=${curPub.size} " +
                "identityOk=$curOk " +
                "diskSecretSha=${shaPrefix(curSec)}")
            if (curOk) {
                if (safe == currentGroup) onionAddress = onion
                return true
            }

            // Same temp-file-then-rename path as importHsBundle, so
            // a failure mid-write never leaves a half-written identity.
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

            // Verify what actually landed on disk: Tor only reports a
            // key mismatch later, so check the bytes here. Byte-for-byte
            // against the known-good constants — do NOT check the
            // embedded pubkey (see above: Tor's expanded-key format
            // fails that check by design).
            val secLen = secretFile.length()
            val pubLen = publicFile.length()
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
            Log.i(TRACE, "TorManager: public-room identity on disk: " +
                "host=$hostNow secret=$secLen public=$pubLen identityOk=$writtenOk")
            if (!writtenOk) {
                // Don't publish a wrong identity: leave the files in
                // place (Tor will refuse them) and let the next start
                // retry the install. Deleting them would let Tor invent
                // a fresh random onion, which splits the public room.
                Log.w(TRACE, "TorManager: bad public-room identity " +
                    "written, NOT publishing it — check PublicRoomSecrets")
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
            Log.i(TRACE, "TorManager: installed public-room HS identity " +
                "for group '$safe' " + shortOnion(onion))
            true
        } catch (e: Exception) {
            Log.w(TRACE, "installPublicHsIdentity failed: ${e.message}")
            false
        }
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

            val line = BufferedReader(InputStreamReader(s.getInputStream())).readLine()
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

    @JvmOverloads
    fun exportHsBundle(groupName: String = currentGroup): String? = try {
        val hsDir = getHsDir(GroupRegistry.sanitize(groupName))
        val hostnameFile = File(hsDir, "hostname")
        val secretFile = File(hsDir, "hs_ed25519_secret_key")
        val publicFile = File(hsDir, "hs_ed25519_public_key")

        if (!hostnameFile.exists() || !secretFile.exists() || !publicFile.exists()) {
            null
        } else {
            val onion = readTextFile(hostnameFile).trim()
            val secret = Base64.encodeToString(readBytesFile(secretFile),
                Base64.NO_WRAP or Base64.URL_SAFE)
            val pub = Base64.encodeToString(readBytesFile(publicFile),
                Base64.NO_WRAP or Base64.URL_SAFE)
            if (onion.isEmpty()) null else "$onion|$secret|$pub"
        }
    } catch (e: Exception) {
        Log.w(TRACE, "exportHsBundle failed: ${e.message}")
        null
    }

    @JvmOverloads
    fun importHsBundle(groupName: String = currentGroup,
                       onion: String?, secretB64: String?,
                       publicB64: String?): Boolean {
        if (onion.isNullOrEmpty() || secretB64.isNullOrEmpty() ||
            publicB64.isNullOrEmpty()) return false
        return try {
            // Decode and validate EVERYTHING before touching the
            // existing identity: the old code deleted the old keys
            // first, then decoded — a bad field left the group with
            // a new hostname and no keys, unrecoverable.
            val secretBytes = Base64.decode(secretB64,
                Base64.NO_WRAP or Base64.URL_SAFE)
            val publicBytes = Base64.decode(publicB64,
                Base64.NO_WRAP or Base64.URL_SAFE)
            if (secretBytes.isEmpty() || publicBytes.isEmpty()) return false
            if (!onion.endsWith(".onion")) return false

            val safe = GroupRegistry.sanitize(groupName)
            val hsDir = getHsDir(safe)
            if (!hsDir.exists() && !hsDir.mkdirs()) return false

            val hostnameFile = File(hsDir, "hostname")
            val secretFile = File(hsDir, "hs_ed25519_secret_key")
            val publicFile = File(hsDir, "hs_ed25519_public_key")

            // Write temp files first, then rename into place, so a
            // failure mid-write never leaves a half-written identity.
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

            secretFile.setReadable(true, true)
            secretFile.setWritable(true, true)
            secretFile.setExecutable(false, false)
            publicFile.setReadable(true, true)
            publicFile.setWritable(true, true)
            hostnameFile.setReadable(true, true)
            hostnameFile.setWritable(true, true)

            if (safe == currentGroup) onionAddress = onion
            Log.i(TRACE, "TorManager: imported HS bundle for group '$safe' " +
                shortOnion(onion))
            true
        } catch (e: Exception) {
            Log.w(TRACE, "importHsBundle failed: ${e.message}")
            false
        }
    }

    private fun shortOnion(o: String?): String {
        if (o == null) return "?"
        if (o.length <= 16) return o
        return o.substring(0, 8) + "..." + o.substring(o.length - 4)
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

    @Deprecated("Use beginStopLocked + finishStop", ReplaceWith("beginStopLocked()"))
    private fun stopLocked() = beginStopLocked()

    private fun runTor(safeGroup: String, publishHiddenService: Boolean,
                       myGen: Long) {
        var unexpectedExit = false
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
                // Public room: make sure the shared identity is on disk
                // before Tor reads it. This also runs when the app was
                // relaunched straight into an active session (the launch
                // screen skips the join screen, so the install there
                // never runs) — the identity can't be skipped just
                // because the join screen never opened. The old Tor has
                // already stopped by this point, so nothing is running
                // with these files.
                if (safeGroup ==
                    GroupRegistry.sanitize(AppConfig.PUBLIC_GROUP)) {
                    installPublicHsIdentity()
                }
            }

            val myPort = pickFreePort()
            synchronized(lock) {
                if (generation.get() != myGen || !running) return
                socksPort = myPort
            }
            Log.i(TRACE, "TorManager: picked SOCKS port $myPort for group '$safeGroup'")

            val torrcFile = File(filesDir, "torrc")
            FileWriter(torrcFile).use { w ->
                w.write("DataDirectory ${torDataDir.absolutePath}\n")
                w.write("SocksPort 127.0.0.1:$myPort\n")
                w.write("Log notice stdout\n")
                w.write("RunAsDaemon 0\n")
                w.write("ClientUseIPv4 1\n")
                w.write("ClientUseIPv6 0\n")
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

            val proc = pb.start()

            synchronized(lock) {
                if (generation.get() != myGen || !running) {
                    proc.destroyForcibly()
                    return
                }
                torProcess = proc
            }

            Log.i(TRACE, "TorManager: tor process started pid-alive=${proc.isAlive}")

            BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                var announced = false
                var lastPct = -1
                var line = reader.readLine()
                while (line != null) {
                    Log.i(TRACE, "tor: $line")

                    if (!announced && line.contains("Bootstrapped ")) {
                        val idx = line.indexOf("Bootstrapped ")
                        if (idx >= 0) {
                            val end = line.indexOf('%', idx)
                            if (end > idx) {
                                val pctStr = line.substring(idx + 13, end).trim()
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
            synchronized(lock) {
                if (generation.get() == myGen) {
                    running = false
                    ready = false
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
        synchronized(lock) {
            if (generation.get() != myGen) return
            running = false
            ready = false
            toNotify = ArrayList(pendingListeners)
            pendingListeners.clear()
        }
        for (l in toNotify) {
            try { l.onError(err) } catch (_: Exception) {}
        }
    }

    companion object {
        private const val TRACE = "MeshTrace"
        const val DEFAULT_SOCKS_PORT = 9050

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