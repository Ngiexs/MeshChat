package com.bitzlink

import android.util.Base64
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/** Per-sender epoch keys (0.5.3+).
 *
 *  Before this, every message was encrypted with one shared group
 *  key that never changed: anyone who ever had it could read all
 *  past and future messages, and pretend to be any ghost number.
 *
 *  Now each ghost has its OWN key, per day (one epoch = 24 hours):
 *  - My key is a fresh random 256-bit key per epoch. It is
 *    announced to the group as SENDER_KEY, encrypted under the
 *    shared group key, so only current members can read it.
 *  - My messages are encrypted with MY key, not the group key.
 *    No sender tag travels on the wire (sealed routing), so the
 *    receiver trial-decrypts and learns WHICH key opened the
 *    line (decryptAuth).
 *  - Old epoch keys are deleted: only the current epoch and the
 *    previous one are kept, per sender. A phone seized later, or
 *    a member who left yesterday, cannot read messages from an
 *    epoch whose key is gone — that is forward secrecy for past
 *    epochs. A member who leaves does not get the next epoch's
 *    key, so they cannot read future messages either.
 *  - A line that only opens with the shared group key is
 *    UNAUTHENTICATED — anyone with the app has that key — so
 *    parsers drop it instead of trusting its claimed sender.
 *    Sender keys are announced on connect and re-announced to
 *    late joiners before replay, so current-build chat is
 *    unaffected; old group-key-only builds stop being rendered.
 *
 *  HONEST LIMIT: the sender key is distributed encrypted under
 *  the shared group key, and in this public room the group key
 *  lives in the APK — so anyone with the app who captures a
 *  SENDER_KEY announcement at the time can still get that epoch's
 *  key. This does NOT make the public room private. What it does
 *  give is epoch-limited exposure and deletion: a leak is limited
 *  to one day, old keys are gone, and impersonation needs that
 *  epoch's sender key, not just the group key. Real per-peer
 *  protection
 *  needs per-phone identity keys (X25519) and a Signal-style
 *  Sender Keys / libsignal step — that is the next step, not
 *  this one. */
object SenderKeys {
    private const val TAG = "SenderKeys"

    /** One epoch = 24 hours. */
    const val EPOCH_MS = 24L * 60L * 60L * 1000L

    @Volatile var myName: String = ""
    @Volatile var myEpoch: Int = 0
    @Volatile private var myKey: SecretKey? = null
    @Volatile var epochStartMs: Long = 0L

    // sender -> (epoch -> key). Only current + previous epoch
    // are kept per sender; older ones are deleted on record.
    private val peerKeys =
        ConcurrentHashMap<String, ConcurrentHashMap<Int, SecretKey>>()

    // sender -> identity public key (Base64) from their
    // SENDER_KEY. Kept so the host can re-announce it to late
    // joiners: without it a late joiner never learns an existing
    // peer's identity key, so DMs/calls to that peer stay held
    // (or unringable) until the peer reconnects.
    private val peerIdentityPubs = ConcurrentHashMap<String, String>()

    /** Called right after an epoch rotation so the new epoch,
     *  key and start time are persisted immediately. Without
     *  this, a process death between rotation and the next
     *  persist resurrects the OLD epoch key, and messages sent
     *  under the rotated key become unreadable after restart.
     *  Set by MeshService.initSenderKeys. */
    @Volatile var persistCallback: (() -> Unit)? = null

    // Which room the peer-key cache belongs to. Sender keys are
    // per-room: carrying a peer key from the public room into a
    // private room (or back) would let it authenticate messages
    // in a room it was never announced in.
    @Volatile private var loadedGroup: String = ""

    /** Load my persisted epoch key (from SessionStore, via
     *  MeshService), or start a fresh epoch 1 if there is none. */
    fun init(name: String, epoch: Int, keyB64: String?, startMs: Long,
             groupId: String = "") {
        if (groupId.isNotEmpty() && loadedGroup.isNotEmpty() &&
            groupId != loadedGroup) {
            peerKeys.clear()
            peerIdentityPubs.clear()
        }
        if (groupId.isNotEmpty()) loadedGroup = groupId
        myName = name
        if (epoch > 0 && !keyB64.isNullOrEmpty()) {
            try {
                val raw = Base64.decode(keyB64, Base64.NO_WRAP)
                if (raw.size == 32) {
                    myEpoch = epoch
                    myKey = SecretKeySpec(raw, "AES")
                    epochStartMs = if (startMs > 0) startMs
                        else System.currentTimeMillis()
                    return
                }
            } catch (_: Exception) {}
        }
        myEpoch = 1
        myKey = GroupKeyHolder.generate()
        epochStartMs = System.currentTimeMillis()
    }

    /** Rotate to a new epoch if 24 hours have passed. Returns
     *  true when a new epoch started (caller should re-announce). */
    fun rotateIfDue(): Boolean {
        if (myKey == null) {
            myEpoch = if (myEpoch > 0) myEpoch else 1
            myKey = GroupKeyHolder.generate()
            epochStartMs = System.currentTimeMillis()
            persistNow()
            return true
        }
        if (System.currentTimeMillis() - epochStartMs < EPOCH_MS) return false
        myEpoch += 1
        myKey = GroupKeyHolder.generate()
        epochStartMs = System.currentTimeMillis()
        Log.i(TAG, "SenderKeys: rotated to epoch $myEpoch")
        persistNow()
        return true
    }

    private fun persistNow() {
        try { persistCallback?.invoke() } catch (e: Exception) {
            Log.w(TAG, "epoch persist failed: ${e.message}")
        }
    }

    fun myKeyB64(): String? = myKey?.let {
        Base64.encodeToString(it.encoded, Base64.NO_WRAP)
    }

    /** My SENDER_KEY announcement line, encrypted under the
     *  group key. Null when I have no key or no group key. The
     *  5th field is my EC identity public key (for private DMs);
     *  old builds ignore it. */
    fun announceLine(groupKey: SecretKey?): String? {
        val gk = groupKey ?: return null
        rotateIfDue()
        val kb = myKeyB64() ?: return null
        if (myName.isEmpty() || myEpoch <= 0) return null
        return try {
            val payload = CryptoUtils.encrypt(kb, gk)
            val pub = IdentityKeys.myPublicB64() ?: ""
            Protocol.pack(Protocol.SENDER_KEY, myName,
                myEpoch.toString(), payload, pub)
        } catch (_: Exception) { null }
    }

    /** Record a peer's sender key from a SENDER_KEY payload.
     *  Tries each group key in turn. Returns true when stored. */
    fun recordPeer(sender: String, epoch: Int, payload: String,
                   groupKeys: List<SecretKey>): Boolean {
        if (sender.isEmpty() || epoch <= 0) return false
        if (sender == myName) return false
        for (gk in groupKeys) {
            try {
                val kb = CryptoUtils.decrypt(payload, gk)
                val raw = Base64.decode(kb, Base64.NO_WRAP)
                if (raw.size != 32) continue
                val perEpoch = peerKeys.getOrPut(sender) {
                    ConcurrentHashMap()
                }
                // Epoch-poisoning guard: epochs are per-phone
                // counters, so they cannot be compared with MY
                // epoch — but for one sender they only advance
                // one step per rotation. A jump far ahead would
                // prune the sender's real current/previous keys
                // below, silencing them. Reject jumps of more
                // than one past the highest epoch already known
                // for this sender; the first announcement from a
                // sender is accepted as-is.
                val highest = perEpoch.keys.maxOrNull()
                if (highest != null && epoch > highest + 1) {
                    Log.w(TAG, "rejecting far-future sender epoch")
                    return false
                }
                perEpoch[epoch] = SecretKeySpec(raw, "AES")
                // Delete epochs older than previous: forward
                // secrecy depends on old keys actually going away.
                val it = perEpoch.keys.iterator()
                while (it.hasNext()) {
                    if (it.next() < epoch - 1) it.remove()
                }
                Log.i(TAG, "SenderKeys: recorded peer epoch $epoch")
                return true
            } catch (_: Exception) {}
        }
        return false
    }

    /** Remember a peer's identity public key from their
     *  SENDER_KEY so host re-announcements can carry it. */
    fun recordIdentityPub(sender: String?, pubB64: String?) {
        if (sender.isNullOrEmpty() || pubB64.isNullOrEmpty()) return
        peerIdentityPubs[sender] = pubB64
    }

    fun getPeerKey(sender: String, epoch: Int): SecretKey? =
        peerKeys[sender]?.get(epoch)

    /** Announcement lines for my key plus every peer key I
     *  know, so a late joiner can decrypt the replayed history.
     *  Each key is re-encrypted under the group key. */
    fun allAnnounceLines(groupKey: SecretKey): List<String> {
        val lines = ArrayList<String>()
        announceLine(groupKey)?.let { lines.add(it) }
        for ((sender, epochs) in peerKeys) {
            for ((epoch, key) in epochs) {
                try {
                    val kb = Base64.encodeToString(
                        key.encoded, Base64.NO_WRAP)
                    val payload = CryptoUtils.encrypt(kb, groupKey)
                    // Carry the peer's identity public key when
                    // known, so a late joiner can DM/call
                    // existing peers straight away instead of
                    // waiting for them to reconnect.
                    lines.add(Protocol.pack(Protocol.SENDER_KEY,
                        sender, epoch.toString(), payload,
                        peerIdentityPubs[sender] ?: ""))
                } catch (_: Exception) {}
            }
        }
        return lines
    }

    /** Panic wipe: forget my epoch key and every peer key in
     *  memory. The persisted copies are deleted by PanicWipe;
     *  this makes sure the running process cannot keep using
     *  them if the user cancels the uninstall step. */
    fun clear() {
        persistCallback = null
        loadedGroup = ""
        myKey = null
        myEpoch = 0
        myName = ""
        epochStartMs = 0L
        peerKeys.clear()
        peerIdentityPubs.clear()
    }

    /** Pad a plaintext to a multiple of 256 bytes, so the
     *  ciphertext length does not leak the message length (a
     *  short "yes" and a long paragraph look the same on the
     *  wire). Padding is sized by UTF-8 BYTE length, not char
     *  count, or multi-byte text would leak its real length.
     *  The padding is a trailing PAD field that decryptAuth
     *  strips before any parser sees it — a
     *  plain chat message is "\u0001-separated fields, so an
     *  unstripped PAD marker adds two extra fields and the
     *  parser reads "PAD" as the message text (and a random
     *  string as the TTL, so disappearing messages never
     *  expire). Short messages get the most padding; nothing
     *  is padded past 4 KB, so a photo is not bloated. */
    fun padPlain(plain: String): String {
        val byteLen = plain.toByteArray(Charsets.UTF_8).size
        if (byteLen >= 4096) return plain
        val target = ((byteLen / 256) + 1) * 256
        val need = target - byteLen - 5
        if (need <= 0) return plain
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
        val sb = StringBuilder(plain.length + need + 5)
        sb.append(plain)
        sb.append("PAD")
        val rng = java.security.SecureRandom()
        for (i in 0 until need) sb.append(alphabet[rng.nextInt(alphabet.length)])
        return sb.toString()
    }

    /** Strip the trailing PAD field padPlain added, if any.
     *  The marker is \u0001PAD\u0001, which never appears in
     *  an unpadded plaintext (fields are \u0001-separated and
     *  message text cannot contain \u0001), so truncating at
     *  the first marker is safe. Idempotent: calling it on
     *  an already-stripped plaintext changes nothing. */
    fun unpadPlain(plain: String): String {
        val i = plain.indexOf("\u0001PAD\u0001")
        return if (i >= 0) plain.substring(0, i) else plain
    }

    /** Encrypt a plaintext for sending: with MY sender key when
     *  I have one, else the group key. Returns (cipher, tag),
     *  where tag is "sender:epoch" or "" for group-key fallback. */
    fun encryptPlain(plain: String, groupKey: SecretKey)
            : Pair<String, String> {
        rotateIfDue()
        val padded = padPlain(plain)
        val mk = myKey
        if (mk != null && myName.isNotEmpty() && myEpoch > 0) {
            try {
                val cipher = CryptoUtils.encrypt(padded, mk)
                return Pair(cipher, "$myName:$myEpoch")
            } catch (_: Exception) {}
        }
        val cipher = CryptoUtils.encrypt(padded, groupKey)
        return Pair(cipher, "")
    }

    /** Encrypt voice bytes (ADPCM) with MY sender key. Returns
     *  Base64(IV + AES-GCM ciphertext), or null when I have no
     *  sender key yet. One fresh IV per frame. */
    fun encryptVoice(bytes: ByteArray): String? {
        rotateIfDue()
        val mk = myKey ?: return null
        return try {
            val iv = ByteArray(12).also {
                java.security.SecureRandom().nextBytes(it)
            }
            val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            c.init(javax.crypto.Cipher.ENCRYPT_MODE, mk,
                javax.crypto.spec.GCMParameterSpec(128, iv))
            val ct = c.doFinal(bytes)
            android.util.Base64.encodeToString(iv + ct,
                android.util.Base64.NO_WRAP)
        } catch (_: Exception) { null }
    }

    /** Decrypt a call-audio frame from `speaker` with their
     *  epoch key. Tries that speaker's known epoch keys, then my
     *  own key. Null when nothing opens it. Callers only use
     *  this when the peer's identity key is genuinely unknown;
     *  a frame that fails under a known identity key is
     *  dropped, never played. */
    fun decryptVoice(speaker: String, b64: String): ByteArray? {
        val all: ByteArray = try {
            android.util.Base64.decode(b64, android.util.Base64.NO_WRAP)
        } catch (_: Exception) { return null }
        if (all.size < 12 + 16) return null
        val iv = all.copyOfRange(0, 12)
        val ct = all.copyOfRange(12, all.size)
        val keys = ArrayList<javax.crypto.SecretKey>()
        peerKeys[speaker]?.values?.let { keys.addAll(it) }
        myKey?.let { keys.add(it) }
        for (k in keys) {
            try {
                val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                c.init(javax.crypto.Cipher.DECRYPT_MODE, k,
                    javax.crypto.spec.GCMParameterSpec(128, iv))
                return c.doFinal(ct)
            } catch (_: Exception) {}
        }
        return null
    }

    /** Result of decryptAuth: the plaintext plus WHOSE key
     *  opened it. [sender] is the ghost number owning the sender
     *  key that decrypted the line, or null when only the shared
     *  group key opened it (unauthenticated — anyone with the
     *  app could have written it). Parsers must require [sender]
     *  to equal the plaintext's claimed sender (Protocol
     *  .claimedSender) before rendering, storing or forwarding. */
    class Decrypted(val plain: String, val sender: String?)

    /** Decrypt a received ciphertext and report which key
     *  opened it. Tries, in order: the sender key named by the
     *  tag, every known peer key, my own key (echoes/replay of
     *  my own messages), then the group keys last. Oversized
     *  ciphertexts are rejected before any trial decryption so
     *  a peer cannot burn CPU with giant garbage lines. Null
     *  when nothing opens it. */
    fun decryptAuth(cipher: String, tag: String?,
                    groupKeys: List<SecretKey>): Decrypted? {
        if (cipher.length > Protocol.MAX_LINE_CHARS) return null
        if (!tag.isNullOrEmpty()) {
            val parts = tag.split(":")
            if (parts.size == 2) {
                val sender = parts[0]
                val epoch = parts[1].toIntOrNull()
                if (epoch != null) {
                    val k = if (sender == myName) myKey
                        else getPeerKey(sender, epoch)
                    if (k != null) {
                        try {
                            return Decrypted(
                                unpadPlain(CryptoUtils.decrypt(cipher, k)),
                                sender)
                        } catch (_: Exception) {}
                    }
                }
            }
        }
        for ((owner, m) in peerKeys) {
            for (k in m.values) {
                try {
                    return Decrypted(
                        unpadPlain(CryptoUtils.decrypt(cipher, k)), owner)
                } catch (_: Exception) {}
            }
        }
        val mk = myKey
        if (mk != null && myName.isNotEmpty()) {
            try {
                return Decrypted(
                    unpadPlain(CryptoUtils.decrypt(cipher, mk)), myName)
            } catch (_: Exception) {}
        }
        for (gk in groupKeys) {
            try {
                return Decrypted(
                    unpadPlain(CryptoUtils.decrypt(cipher, gk)), null)
            } catch (_: Exception) {}
        }
        return null
    }
}
