package com.bitzlink

object Protocol {
    const val HELLO = "HELLO"
    const val MSG = "MSG"
    const val DM = "DM"
    const val ACK = "ACK"
    const val READ = "READ"
    const val GROUPKEY = "GROUPKEY"
    const val ROSTER = "ROSTER"
    const val NAMES = "NAMES"
    const val CANDIDATE = "CANDIDATE"
    const val BACKUP_JOIN = "BACKUP_JOIN"
    const val BACKUP_RANK = "BACKUP_RANK"
    const val BACKUP_FULL = "BACKUP_FULL"
    const val LEADER_GONE = "LEADER_GONE"
    const val PING = "PING"
    const val PONG = "PONG"
    const val TYPING = "TYPING"
    const val REPLAY_BEGIN = "REPLAY_BEGIN"
    const val REPLAY_END = "REPLAY_END"
    const val FULL = "FULL"
    const val CLAIM = "CLAIM"
    const val CHALLENGE = "CHALLENGE"
    const val REKEY = "REKEY"
    // Ghost numbers (0.5.3): the host rejects a HELLO whose number
    // is already live on another connection.
    const val NAME_TAKEN = "NAME_TAKEN"
    // City labels (Relay Map): coarse "City, Country" only, host +
    // backups only. Payload is CITY<name><"City, Country"> — never
    // lat/lon, never a street/suburb. Old builds ignore it.
    const val CITY = "CITY"
    // Per-sender epoch keys (0.5.3+): each ghost has its own key
    // per day, announced as SENDER_KEY<sender><epoch>
    // <keyB64 encrypted under the group key>. Old builds ignore it
    // and keep using the group key; new builds use the sender key
    // for that sender's messages. See SenderKeys.kt.
    const val SENDER_KEY = "SENDER_KEY"
    // Private calls (0.5.3+): 1-to-1 voice calls in a DM, over
    // Tor. These inner verbs (CALL_RING / CALL_ACCEPT /
    // CALL_DECLINE / CALL_END / CALL_AUDIO) now travel inside
    // the sealed CALL_SEAL envelope below, broadcast as opaque
    // blobs only the target can open. The plaintext forms are
    // still understood on receive for old builds; the host
    // rebuilds them with the authenticated HELLO name before
    // routing. Call audio is ECDH identity-key AES-GCM; the
    // sender epoch key is used only when the peer's public key
    // is genuinely unknown.
    const val CALL_RING = "CALL_RING"
    const val CALL_ACCEPT = "CALL_ACCEPT"
    const val CALL_DECLINE = "CALL_DECLINE"
    const val CALL_END = "CALL_END"
    const val CALL_AUDIO = "CALL_AUDIO"
    // Sealed call envelope (0.5.3+, Feature 2): CALL_SEAL
    // <hint><nonce><cipher>. The inner plaintext is one of the
    // CALL_* lines above, encrypted with the ECDH shared key of
    // the two callers, with the verb+nonce bound as GCM AAD.
    // The host broadcasts the sealed blob to the whole room;
    // only the intended peer can open it (see
    // IdentityKeys.findSealedPeer), so the host never sees who
    // is calling whom. A seen-nonce cache drops replays. Old
    // builds ignore CALL_SEAL entirely.
    const val CALL_SEAL = "CALL_SEAL"
    // Cover traffic (0.5.3+, Feature 6): PAD<msgId><payloadB64>.
    // A dummy frame the same size as a real short message
    // (~420 chars on the wire), sent at a constant rate so real
    // messages are indistinguishable in size and timing from
    // nothing happening. Receivers drop it silently — never
    // stored, replayed, acked, or shown. Old builds ignore it
    // (unknown verbs are dropped by both parsers).
    const val PAD = "PAD"

    const val T_TEXT = "MSG"
    const val T_PHOTO = "PHOTO"
    const val T_REACT = "REACT"
    const val T_POST = "POST"
    const val T_COMMENT = "COMMENT"
    const val T_UNREACT = "UNREACT"
    // Polls (0.5.3+): sent as a 2-part plaintext — the type plus
    // one \u0002-joined payload — so old builds (which drop any
    // plaintext with fewer than 3 parts) never render a poll as a
    // stray chat message. T_POLL payload:
    // author\u0002postId\u0002ts\u0002question\u0002opt1\u0002opt2.
    // T_VOTE payload: postId\u0002voter\u0002optionIndex.
    const val T_POLL = "POLL"
    const val T_VOTE = "VOTE"

    // HELLO proof plaintext: "HELLO-PROOF\u0001<name>", encrypted with
    // the group key. A client must prove it knows the group key before
    // the server hands out the group key / history.

    private const val SEP = "\u0001"

    /** Hard cap on one wire line, in chars. The largest
     *  legitimate line is a photo: a 400 KB JPEG is ~546 KB of
     *  Base64, ~728 KB after encryption + Base64 again, plus the
     *  verb and message id. 2,000,000 is ~2.7x that — generous
     *  headroom that still stops a peer streaming an endless
     *  line into memory (remote OOM). */
    const val MAX_LINE_CHARS = 2_000_000

    /** The sender a decrypted group plaintext CLAIMS to be.
     *  This is only a claim: callers must require it to equal
     *  the sender whose key actually opened the ciphertext
     *  (SenderKeys.decryptAuth), or anyone with the group key
     *  could impersonate any ghost number. Null when the
     *  plaintext has no sender field. */
    @JvmStatic
    fun claimedSender(plain: String): String? {
        val parts = plain.split(SEP)
        if (parts.size < 2) return null
        return when (parts[0]) {
            T_POLL -> parts[1].split("\u0002").getOrNull(0)
            T_VOTE -> parts[1].split("\u0002").getOrNull(1)
            else -> parts[1].ifEmpty { null }
        }
    }

    @JvmStatic
    fun pack(type: String, vararg parts: String): String {
        // Never let a field contain the separator: an unescaped
        // "\u0001" in a name / message would split into extra fields
        // and corrupt the parse on the other end.
        val sb = StringBuilder(type)
        for (p in parts) sb.append(SEP).append(p.replace(SEP, " "))
        return sb.toString()
    }

    @JvmStatic
    fun unpack(line: String): List<String> = line.split(SEP)

    /** True when `s` looks like a sealed-envelope hint: 16
     *  lowercase hex chars (8 bytes of HMAC). A ghost number is
     *  2 digits, so a hint can never be mistaken for one — that
     *  is how the DM parser tells a sealed DM ("DM<msgId>
     *  <hint><cipher>") from a legacy one ("DM<msgId><target>
     *  <cipher>[<tag>]"). */
    @JvmStatic
    fun isSealedHint(s: String): Boolean {
        if (s.length != 16) return false
        for (c in s) {
            if (c !in '0'..'9' && c !in 'a'..'f') return false
        }
        return true
    }

    /** One cover-traffic PAD line: a random message id plus
     *  285 random bytes as Base64 (~380 chars), so the whole
     *  line is ~420 chars — the same size on the wire as a
     *  real short message ("MSG<uuid><cipher>"). Random bytes
     *  and real ciphertext are both uniform noise, so an
     *  observer cannot tell a PAD frame from a real one by
     *  size or by content. */
    @JvmStatic
    fun padLine(): String {
        val rng = java.security.SecureRandom()
        val raw = ByteArray(285).also { rng.nextBytes(it) }
        val b64 = android.util.Base64.encodeToString(
            raw, android.util.Base64.NO_WRAP)
        return pack(PAD, java.util.UUID.randomUUID().toString(), b64)
    }
}
/** Line reader with a hard length cap. BufferedReader.readLine()
 *  has no maximum: a peer that never sends '\n' grows the line
 *  until the process runs out of memory. This reader throws
 *  IOException once a line passes [maxChars], so the caller
 *  drops the connection instead. Behaves like readLine()
 *  otherwise: null at EOF with nothing read, a final partial
 *  line is returned, and a trailing '\r' is stripped. */
class BoundedLineReader(
    private val reader: java.io.Reader,
    private val maxChars: Int = Protocol.MAX_LINE_CHARS
) {
    private val buf = CharArray(8192)
    private var pos = 0
    private var end = 0

    fun readLine(): String? {
        val sb = StringBuilder()
        while (true) {
            if (pos >= end) {
                end = reader.read(buf)
                pos = 0
                if (end < 0) {
                    if (sb.isEmpty()) return null
                    break
                }
            }
            var i = pos
            while (i < end && buf[i] != '\n') i++
            sb.append(buf, pos, i - pos)
            if (sb.length > maxChars)
                throw java.io.IOException("line too long")
            if (i < end) { pos = i + 1; break }
            pos = end
        }
        if (sb.isNotEmpty() && sb[sb.length - 1] == '\r')
            sb.setLength(sb.length - 1)
        return sb.toString()
    }
}
