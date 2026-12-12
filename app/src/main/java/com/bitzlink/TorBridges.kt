package com.bitzlink

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Tor bridges: hide the fact that this phone is using Tor from
 * the local network (ISP / Wi-Fi operator). Without bridges the
 * first hop is a public Tor relay, which anyone watching the
 * connection can recognise as Tor. A bridge is an unlisted
 * entry relay; obfs4 / Snowflake also disguise what the traffic
 * looks like (Snowflake makes it look like a WebRTC video call
 * to a volunteer proxy).
 *
 * Honest limits: bridges hide Tor use from the local network.
 * They do not hide the phone's IP address from the bridge
 * itself, they do not make the public room private, and they
 * do not stop timing correlation by a big observer. Bridge
 * lines go stale and get blocked over time — get fresh ones
 * from bridges.torproject.org or the Telegram bot
 * (@GetBridgesBot). No real bridge addresses are hardcoded
 * here: they rotate, and a stale hardcoded list is useless.
 *
 * Transport binaries are NOT bundled. Tor runs the transport
 * as a separate executable (ClientTransportPlugin ... exec),
 * so the binary must sit in the app's native library dir with
 * a lib*.so name, exactly like libtor.so, so Android extracts
 * it executable at install time. Expected files, in
 * app/src/main/jniLibs/arm64-v8a/ before building:
 *
 *   libLyrebird.so   — ONE binary implementing obfs4,
 *                      Snowflake, WebTunnel and meek_lite.
 *                      This is what current Tor Browser for
 *                      Android ships (lib/arm64-v8a/ inside
 *                      its APK). Preferred: covers both modes.
 *   libObfs4proxy.so — older Tor Browser naming, obfs4 only
 *                      (also accepted: libobfs4proxy.so).
 *   libSnowflake.so  — older Tor Browser naming, Snowflake
 *                      only (also accepted: libsnowflake.so).
 *
 * Orbot does NOT contain a usable transport executable: its
 * IPtProxy runs in-process as a gomobile JNI library
 * (libgojni.so), which cannot be exec'd by Tor. Pull
 * libLyrebird.so from the Tor Browser for Android (arm64) APK
 * instead, the same way libtor.so was pulled from Orbot.
 *
 * Fail-closed: if bridges are switched on but the transport
 * binary is missing, the lines are malformed, or no usable
 * line is saved, Tor does NOT start at all. It never silently
 * falls back to a direct Tor connection while the user
 * believes Tor use is hidden. The status line says why.
 *
 * Settings are app-wide (bridges are about this phone's
 * network, not about a room), in their own prefs file. The
 * pasted lines are KeyStore-wrapped like other secrets: a
 * bridge line is not a password, but it does reveal which
 * bridge this phone uses, so it never sits in plaintext.
 * Bridge lines are never written to logcat.
 */
object TorBridges {

    private const val TAG = "MeshTrace"
    private const val PREFS = "bitzlink_bridges"
    private const val KEY_MODE = "mode"
    private const val KEY_LINES = "lines_enc"
    private const val KEY_MIGRATED = "migrated_legacy"

    private const val MAX_LINES = 20
    private const val MAX_LINE_CHARS = 2048

    enum class Mode { OFF, OBFS4, SNOWFLAKE, CUSTOM }

    data class Settings(val mode: Mode, val linesText: String)

    /** What TorManager should do. [error] non-null means
     *  bridges are on but cannot be used: do not start Tor. */
    data class Plan(
        val torrcLines: List<String>,
        val label: String?,
        val bridgeCount: Int,
        val error: String?
    )

    private data class ParsedLine(
        val transport: String?,   // null = plain bridge
        val torrc: String,        // normalised "Bridge ..." line
        val args: Map<String, String>
    )

    // ── Storage ─────────────────────────────────────────────

    private fun prefs(ctx: Context) =
        ctx.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(ctx: Context): Settings {
        val p = prefs(ctx)
        migrateLegacy(ctx)
        val mode = try {
            Mode.valueOf(p.getString(KEY_MODE, Mode.OFF.name)
                ?: Mode.OFF.name)
        } catch (_: Exception) { Mode.OFF }
        val stored = p.getString(KEY_LINES, "") ?: ""
        val lines = if (stored.isEmpty()) ""
            else KeyStoreHelper(ctx.applicationContext)
                .decrypt(stored)
        return Settings(mode, lines)
    }

    /** Mode only, without decrypting the lines: for status
     *  text, which is built often. */
    fun mode(ctx: Context): Mode = try {
        Mode.valueOf(prefs(ctx).getString(KEY_MODE, Mode.OFF.name)
            ?: Mode.OFF.name)
    } catch (_: Exception) { Mode.OFF }

    /** Save settings. Returns false when the lines could not
     *  be wrapped — they are then NOT stored at all, never
     *  plaintext. The mode is still saved. */
    fun save(ctx: Context, mode: Mode, linesText: String): Boolean {
        val trimmed = linesText.trim()
        val wrapped = if (trimmed.isEmpty()) ""
            else KeyStoreHelper(ctx.applicationContext)
                .encrypt(trimmed)
        val e = prefs(ctx).edit()
            .putString(KEY_MODE, mode.name)
            .putBoolean(KEY_MIGRATED, true)
        if (wrapped == null) {
            e.apply()
            Log.w(TAG, "TorBridges: line wrap failed, not stored")
            return false
        }
        e.putString(KEY_LINES, wrapped).apply()
        return true
    }

    /** Panic wipe: forget mode + lines. The prefs-file wipe
     *  and master-key deletion in PanicWipe would destroy
     *  them anyway; this also clears the in-memory prefs so
     *  nothing can re-save them during teardown. */
    fun clearAll(ctx: Context) {
        try { prefs(ctx).edit().clear().commit() }
        catch (_: Exception) {}
    }

    /** Older builds honoured plain "Bridge ..." lines stored
     *  (in plaintext, per-room) in SessionStore, with no UI.
     *  Carry them over once, as Custom mode, wrapped — then
     *  clear the plaintext copy. Only the active room's copy
     *  is reachable here; any other room's legacy value is
     *  inert (TorManager no longer reads it) and dies with
     *  the panic prefs wipe. */
    private fun migrateLegacy(ctx: Context) {
        val p = prefs(ctx)
        if (p.getBoolean(KEY_MIGRATED, false)) return
        try {
            val legacy = SessionStore(ctx).getTorBridges().trim()
            if (legacy.isNotEmpty() &&
                (p.getString(KEY_LINES, "") ?: "").isEmpty()) {
                val wrapped = KeyStoreHelper(
                    ctx.applicationContext).encrypt(legacy)
                if (wrapped != null) {
                    p.edit()
                        .putString(KEY_MODE, Mode.CUSTOM.name)
                        .putString(KEY_LINES, wrapped)
                        .apply()
                    SessionStore(ctx).clearTorBridges()
                    Log.i(TAG, "TorBridges: migrated legacy " +
                        "bridge lines to wrapped storage")
                }
            }
        } catch (_: Exception) {}
        p.edit().putBoolean(KEY_MIGRATED, true).apply()
    }

    // ── Labels / status ─────────────────────────────────────

    fun modeLabel(mode: Mode): String = when (mode) {
        Mode.OFF -> "Off"
        Mode.OBFS4 -> "obfs4"
        Mode.SNOWFLAKE -> "Snowflake"
        Mode.CUSTOM -> "Custom"
    }

    /** " via obfs4 bridge" style suffix for the status line,
     *  empty when bridges are off. Mode only — no addresses. */
    fun statusSuffix(ctx: Context): String = when (mode(ctx)) {
        Mode.OFF -> ""
        Mode.OBFS4 -> " via obfs4 bridge"
        Mode.SNOWFLAKE -> " via Snowflake bridge"
        Mode.CUSTOM -> " via bridge"
    }

    private fun planLabel(mode: Mode): String? = when (mode) {
        Mode.OFF -> null
        Mode.OBFS4 -> "obfs4"
        Mode.SNOWFLAKE -> "Snowflake"
        Mode.CUSTOM -> "custom"
    }

    // ── Transport binaries ──────────────────────────────────

    /** Candidate filenames per transport, best first. One
     *  libLyrebird.so covers every transport; the others are
     *  the older single-transport Tor Browser names. */
    private fun candidates(transport: String): List<String> =
        when (transport) {
            "snowflake" -> listOf(
                "libLyrebird.so", "libSnowflake.so",
                "libsnowflake.so")
            else -> listOf(
                "libLyrebird.so", "libObfs4proxy.so",
                "libobfs4proxy.so")
        }

    private fun findBinary(ctx: Context,
                           transport: String): File? {
        val dir = ctx.applicationInfo.nativeLibraryDir
            ?: return null
        for (name in candidates(transport)) {
            val f = File(dir, name)
            if (f.exists() && f.length() > 0) return f
        }
        return null
    }

    /** The file Dylon needs to add for [transport], named in
     *  UI text and error messages. */
    fun wantedBinaryName(transport: String): String =
        candidates(transport).first()

    /** Plain-words binary status for the drawer. */
    fun binaryStatusText(ctx: Context): String {
        val obfs = findBinary(ctx, "obfs4")
        val snow = findBinary(ctx, "snowflake")
        return when {
            obfs != null && snow != null && obfs == snow ->
                "Transport file: ${obfs.name} found — " +
                    "obfs4 and Snowflake ready."
            obfs != null && snow != null ->
                "Transport files found: ${obfs.name}, " +
                    "${snow.name}."
            obfs != null ->
                "Transport file: ${obfs.name} found. " +
                    "Snowflake still needs libLyrebird.so " +
                    "(or libSnowflake.so)."
            snow != null ->
                "Transport file: ${snow.name} found. " +
                    "obfs4 still needs libLyrebird.so " +
                    "(or libObfs4proxy.so)."
            else ->
                "No transport file yet. Add libLyrebird.so " +
                    "to app/src/main/jniLibs/arm64-v8a/ " +
                    "(from the Tor Browser for Android arm64 " +
                    "APK, lib/arm64-v8a/) and rebuild. " +
                    "Orbot does not contain a usable one."
        }
    }

    // ── Validation ──────────────────────────────────────────

    /** Plain-words problem with these settings, or null when
     *  they are usable. Does not check for the binary — see
     *  [missingBinaryName]. Off is always fine (saved lines
     *  are kept as a draft and ignored). */
    fun validate(mode: Mode, linesText: String): String? {
        if (mode == Mode.OFF) return null
        val (parsed, error) = parseLines(linesText)
        if (error != null) return error
        return when (mode) {
            Mode.OFF -> null
            Mode.OBFS4 -> when {
                parsed.isEmpty() ->
                    "obfs4 needs at least one bridge line. " +
                        "Get fresh lines from " +
                        "bridges.torproject.org or the " +
                        "Telegram bot @GetBridgesBot, then " +
                        "paste them here."
                parsed.any { it.transport != "obfs4" } ->
                    "obfs4 mode takes obfs4 lines only. " +
                        "Use Custom mode for mixed lines."
                else -> null
            }
            Mode.SNOWFLAKE ->
                if (parsed.any { it.transport != "snowflake" })
                    "Snowflake mode takes Snowflake lines " +
                        "only (or none at all). Use Custom " +
                        "mode for mixed lines."
                else null
            Mode.CUSTOM ->
                if (parsed.isEmpty())
                    "Custom mode needs at least one bridge " +
                        "line. Paste lines from " +
                        "bridges.torproject.org, or switch " +
                        "bridges off."
                else null
        }
    }

    /** Name of the missing transport file for these
     *  settings, or null when everything needed is present
     *  (or bridges are off / plain-only). */
    fun missingBinaryName(ctx: Context, mode: Mode,
                          linesText: String): String? {
        if (mode == Mode.OFF) return null
        val needed = neededTransports(mode, linesText)
        for (t in needed) {
            if (findBinary(ctx, t) == null)
                return wantedBinaryName(t)
        }
        return null
    }

    private fun neededTransports(mode: Mode,
                                 linesText: String): List<String> {
        val (parsed, _) = parseLines(linesText)
        return when (mode) {
            Mode.OFF -> emptyList()
            Mode.OBFS4 -> listOf("obfs4")
            Mode.SNOWFLAKE -> listOf("snowflake")
            Mode.CUSTOM -> parsed.mapNotNull { it.transport }
                .distinct()
        }
    }

    // ── torrc plan ──────────────────────────────────────────

    // Snowflake rendezvous (broker) config, used only when
    // Snowflake mode has no pasted line of its own. This is
    // the public broker endpoint every Snowflake client uses
    // to find a volunteer proxy — it is not a bridge address
    // and identifies nobody. It can still go stale when the
    // Tor Project rotates fronts; pasting a current Snowflake
    // line (Custom mode, or Snowflake mode with a line) then
    // overrides it completely.
    private const val SNOWFLAKE_BROKER_ARGS =
        "-url https://1098762253.rsc.cdn77.org/ " +
        "-front www.phpmyadmin.net " +
        "-ice stun:stun.l.google.com:19302," +
        "stun:stun.antisip.com:3478," +
        "stun:stun.bluesip.net:3478," +
        "stun:stun.dus.net:3478," +
        "stun:stun.epygi.com:3478," +
        "stun:stun.sonetel.com:3478," +
        "stun:stun.uls.co.za:3478," +
        "stun:stun.voipgate.com:3478," +
        "stun:stun.voys.nl:3478"

    /** Resolve saved settings into torrc lines. Off returns
     *  no lines and no error, so torrc is exactly as before
     *  bridges existed. On-but-unusable returns an error and
     *  TorManager must not start Tor at all (fail closed). */
    fun plan(ctx: Context): Plan {
        val settings = load(ctx)
        val mode = settings.mode
        if (mode == Mode.OFF)
            return Plan(emptyList(), null, 0, null)

        validate(mode, settings.linesText)?.let {
            return Plan(emptyList(), planLabel(mode), 0,
                "Bridges on (${modeLabel(mode)}) but not " +
                    "usable: $it Tor is not connecting " +
                    "direct while bridges are on.")
        }
        val (parsed, _) = parseLines(settings.linesText)

        // Which transports need a plugin binary, and which
        // file serves each. One libLyrebird.so can serve all.
        val needed = neededTransports(mode, settings.linesText)
        val byBinary = LinkedHashMap<File, MutableList<String>>()
        for (t in needed) {
            val bin = findBinary(ctx, t)
                ?: return Plan(emptyList(), planLabel(mode), 0,
                    "Bridge file missing: " +
                        "${wantedBinaryName(t)} is not in " +
                        "the app, so ${modeLabel(mode)} " +
                        "cannot run. Tor is not connecting " +
                        "direct while bridges are on — add " +
                        "the file or turn bridges off in " +
                        "the drawer.")
            byBinary.getOrPut(bin) { ArrayList() }.add(t)
        }

        // Snowflake with no pasted line of its own (or a line
        // with no broker url=) needs the broker config passed
        // to the transport executable.
        val snowLines = parsed.filter {
            it.transport == "snowflake"
        }
        val snowNeedsBrokerArgs = "snowflake" in needed &&
            (snowLines.isEmpty() ||
                snowLines.any { it.args["url"].isNullOrEmpty() })

        val out = ArrayList<String>()
        out.add("UseBridges 1")
        for ((bin, transports) in byBinary) {
            try {
                if (!bin.canExecute())
                    bin.setExecutable(true, false)
            } catch (_: Exception) {}
            val sb = StringBuilder("ClientTransportPlugin ")
                .append(transports.joinToString(","))
                .append(" exec ").append(bin.absolutePath)
            if (snowNeedsBrokerArgs &&
                "snowflake" in transports) {
                sb.append(' ').append(SNOWFLAKE_BROKER_ARGS)
            }
            out.add(sb.toString())
        }
        var count = 0
        for (line in parsed) {
            out.add(line.torrc)
            count++
        }
        if (mode == Mode.SNOWFLAKE && snowLines.isEmpty()) {
            // Placeholder address: Snowflake ignores it and
            // finds a real proxy through the broker.
            out.add("Bridge snowflake 192.0.2.3:1")
            count++
        }
        // Count and mode only in the log — never the lines.
        Log.i(TAG, "TorBridges: ${modeLabel(mode)} mode, " +
            "$count bridge line(s)")
        return Plan(out, planLabel(mode), count, null)
    }

    // ── Bridge line parsing ─────────────────────────────────
    // Strict on purpose: these lines land in torrc, so a
    // pasted line must be a bridge line and nothing else —
    // no extra torrc directives smuggled in after a newline
    // (each line is parsed and rebuilt, never passed through
    // raw), no quotes/backslashes/control characters.

    private val TRANSPORTS = setOf(
        "obfs4", "snowflake", "webtunnel", "meek_lite", "meek")
    private val HOST_RE = Regex(
        "^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$")
    private val FINGERPRINT_RE = Regex("^[0-9A-Fa-f]{40}$")
    private val ARG_KEY_RE = Regex("^[A-Za-z0-9_-]+$")
    private val CERT_RE = Regex("^[A-Za-z0-9+/=_-]+$")

    private fun parseLines(
        text: String
    ): Pair<List<ParsedLine>, String?> {
        val out = ArrayList<ParsedLine>()
        val seen = HashSet<String>()
        var lineNo = 0
        for (raw in text.lines()) {
            lineNo++
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (line.length > MAX_LINE_CHARS)
                return Pair(out, "Line $lineNo is too long " +
                    "to be a bridge line.")
            if (out.size >= MAX_LINES)
                return Pair(out, "Too many bridge lines — " +
                    "$MAX_LINES is the most MeshChat will use.")
            val (parsed, error) = parseLine(line, lineNo)
            if (error != null) return Pair(out, error)
            if (parsed != null && seen.add(parsed.torrc))
                out.add(parsed)
        }
        return Pair(out, null)
    }

    private fun parseLine(
        line: String, lineNo: Int
    ): Pair<ParsedLine?, String?> {
        fun bad(why: String): Pair<ParsedLine?, String?> =
            Pair(null, "Line $lineNo $why")

        if (line.any { it == '"' || it == '\\' ||
                it.code < 0x20 || it.code == 0x7f })
            return bad("has characters a bridge line " +
                "never has. Paste the line exactly as " +
                "the bridge source gave it.")

        var tokens = line.split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
        if (tokens.isNotEmpty() &&
            tokens[0].equals("Bridge", ignoreCase = true))
            tokens = tokens.drop(1)
        if (tokens.isEmpty())
            return bad("is empty.")

        val first = tokens[0]
        val isAddress = first.contains(':') ||
            first.startsWith("[")
        val transport: String?
        val rest: List<String>
        if (isAddress) {
            transport = null
            rest = tokens
        } else {
            val t = first.lowercase()
            if (t !in TRANSPORTS)
                return bad("starts with \"$first\", which " +
                    "is not a bridge transport MeshChat " +
                    "knows (obfs4, snowflake, webtunnel, " +
                    "meek_lite) or an address.")
            transport = if (t == "meek") "meek_lite" else t
            rest = tokens.drop(1)
        }
        if (rest.isEmpty())
            return bad("has no bridge address.")

        val address = rest[0]
        if (!validAddress(address))
            return bad("has an address that does not " +
                "look like IP:port or host:port.")

        val args = LinkedHashMap<String, String>()
        var fingerprint: String? = null
        for (tok in rest.drop(1)) {
            val eq = tok.indexOf('=')
            if (eq > 0) {
                val key = tok.substring(0, eq)
                val value = tok.substring(eq + 1)
                if (!ARG_KEY_RE.matches(key) || value.isEmpty())
                    return bad("has a setting that is not " +
                        "key=value.")
                args[key.lowercase()] = value
            } else if (fingerprint == null &&
                FINGERPRINT_RE.matches(tok)) {
                fingerprint = tok.uppercase()
            } else {
                return bad("has an extra part MeshChat " +
                    "does not understand. Paste the line " +
                    "exactly as given.")
            }
        }

        when (transport) {
            "obfs4" -> {
                val cert = args["cert"]
                if (cert.isNullOrEmpty() ||
                    cert.length < 40 || !CERT_RE.matches(cert))
                    return bad("is an obfs4 line without a " +
                        "valid cert= part. Copy the whole " +
                        "line from the bridge source.")
                val iat = args["iat-mode"]
                if (iat != null && iat !in setOf("0", "1", "2"))
                    return bad("has an iat-mode that is " +
                        "not 0, 1 or 2.")
            }
            "webtunnel" -> {
                val url = args["url"]
                if (url.isNullOrEmpty() ||
                    !url.startsWith("https://"))
                    return bad("is a webtunnel line " +
                        "without a valid url=https:// part.")
            }
            "meek_lite" -> {
                if (args["url"].isNullOrEmpty())
                    return bad("is a meek line without a " +
                        "url= part.")
            }
            null -> {
                if (args.isNotEmpty())
                    return bad("is a plain bridge line " +
                        "with settings only a transport " +
                        "line should have.")
            }
        }

        // Rebuild the torrc line from the parsed parts, so
        // nothing unexamined reaches torrc.
        val sb = StringBuilder("Bridge ")
        if (transport != null) sb.append(transport).append(' ')
        sb.append(address)
        if (fingerprint != null)
            sb.append(' ').append(fingerprint)
        for ((k, v) in args) sb.append(' ').append(k)
            .append('=').append(v)
        return Pair(
            ParsedLine(transport, sb.toString(), args), null)
    }

    private fun validAddress(address: String): Boolean {
        val host: String
        val portStr: String
        if (address.startsWith("[")) {
            val close = address.indexOf(']')
            if (close < 0 || close + 1 >= address.length ||
                address[close + 1] != ':') return false
            host = address.substring(1, close)
            portStr = address.substring(close + 2)
            // Loose IPv6 check: hex digits, colons, dots.
            if (host.isEmpty() || !host.all {
                    it.isDigit() || it in 'a'..'f' ||
                        it in 'A'..'F' || it == ':' || it == '.'
                }) return false
        } else {
            val colon = address.lastIndexOf(':')
            if (colon <= 0) return false
            host = address.substring(0, colon)
            portStr = address.substring(colon + 1)
            if (!HOST_RE.matches(host)) return false
        }
        val port = portStr.toIntOrNull() ?: return false
        return port in 1..65535
    }
}
