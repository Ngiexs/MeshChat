package com.bitzlink

import android.content.Context
import android.util.Base64
import android.util.Log
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Per-phone identity keys for private DMs (0.5.3+).
 *
 *  Before this, a DM was encrypted with the sender's epoch key —
 *  and the host holds every sender's epoch key, so the host could
 *  read every DM. Now each phone has its own long-term EC P-256
 *  identity keypair. A DM is encrypted with a key derived from
 *  an ECDH shared secret between the sender's private key and
 *  the recipient's public key, so ONLY the two people in the DM
 *  can read it — not the host, not any other member.
 *
 *  The public key travels with the SENDER_KEY announcement (5th
 *  field), so no new protocol round-trip is needed. If the
 *  recipient's public key is not known yet, the DM is HELD in
 *  memory and sent sealed once the key arrives — it is never
 *  sent with the host-readable epoch key instead. Call audio
 *  is the one exception: it uses the epoch key only while the
 *  peer's public key is genuinely unknown.
 *
 *  Peer public keys are PINNED on first sight (persisted in
 *  SessionStore). A different key later for the same ghost
 *  number is accepted — a reinstall legitimately makes a new
 *  keypair — but it is logged and flagged in the UI, never
 *  silently swapped, because a silent swap is exactly what an
 *  impersonator needs.
 *
 *  The private key never leaves the phone: it is stored wrapped
 *  in SessionStore (AndroidKeyStore), like the group key. */
object IdentityKeys {
    private const val TAG = "IdentityKeys"

    @Volatile private var myPrivate: PrivateKey? = null
    @Volatile private var myPublic: PublicKey? = null
    private val peerPublics = ConcurrentHashMap<String, PublicKey>()

    // Pinned peer public keys (Base64), loaded from SessionStore
    // in init() and updated whenever a key is first seen or a
    // changed key is flagged. See the header comment.
    private val pinnedPubs = ConcurrentHashMap<String, String>()
    @Volatile private var appCtx: Context? = null

    // Which room the loaded identity + peer pins belong to.
    // Identity keypairs are per-room (separate SessionStore
    // files), so switching rooms must reload mine and drop every
    // peer key/pin from the old room.
    @Volatile private var loadedGroup: String = ""

    // Ghost numbers whose identity key changed since last
    // checked; ChatActivity polls consumeKeyChangeWarnings()
    // and toasts each one once.
    private val keyChangeWarnings =
        java.util.Collections.synchronizedList(ArrayList<String>())

    /** Load my identity keypair, or generate one and store it. */
    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        val group = GroupRegistry(ctx.applicationContext)
            .getActiveGroup()
        if (group.isNotEmpty() && loadedGroup.isNotEmpty() &&
            group != loadedGroup) {
            myPrivate = null
            myPublic = null
            peerPublics.clear()
            sharedKeyCache.clear()
            pinnedPubs.clear()
            synchronized(keyChangeWarnings) {
                keyChangeWarnings.clear()
            }
        }
        if (group.isNotEmpty()) loadedGroup = group
        if (pinnedPubs.isEmpty()) {
            try {
                pinnedPubs.putAll(
                    SessionStore(ctx.applicationContext)
                        .getPinnedIdentityKeys())
            } catch (_: Exception) {}
        }
        if (myPrivate != null && myPublic != null) return
        try {
            val session = SessionStore(ctx.applicationContext)
            val privB64 = session.getIdentityPrivate()
            val pubB64 = session.getIdentityPublic()
            if (privB64.isNotEmpty() && pubB64.isNotEmpty()) {
                try {
                    val kf = KeyFactory.getInstance("EC")
                    myPrivate = kf.generatePrivate(
                        PKCS8EncodedKeySpec(
                            Base64.decode(privB64, Base64.NO_WRAP)))
                    myPublic = kf.generatePublic(
                        X509EncodedKeySpec(
                            Base64.decode(pubB64, Base64.NO_WRAP)))
                    return
                } catch (_: Exception) {}
            }
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"))
            val pair = kpg.generateKeyPair()
            myPrivate = pair.private
            myPublic = pair.public
            session.setIdentityPrivate(Base64.encodeToString(
                pair.private.encoded, Base64.NO_WRAP))
            session.setIdentityPublic(Base64.encodeToString(
                pair.public.encoded, Base64.NO_WRAP))
            Log.i(TAG, "IdentityKeys: generated new identity keypair")
        } catch (e: Exception) {
            Log.w(TAG, "IdentityKeys init failed: ${e.message}")
        }
    }

    fun myPublicB64(): String? = myPublic?.let {
        Base64.encodeToString(it.encoded, Base64.NO_WRAP)
    }

    /** Record a peer's public key. Returns true when it parsed.
     *  First key seen for a ghost number is pinned; a DIFFERENT
     *  key later is accepted but logged and queued as a UI
     *  warning, and the cached ECDH shared key for that peer is
     *  dropped so the new key actually takes effect. */
    fun recordPeer(sender: String, pubB64: String?): Boolean {
        if (sender.isEmpty() || pubB64.isNullOrEmpty()) return false
        return try {
            val kf = KeyFactory.getInstance("EC")
            val pub = kf.generatePublic(X509EncodedKeySpec(
                Base64.decode(pubB64, Base64.NO_WRAP)))
            val encoded = Base64.encodeToString(
                pub.encoded, Base64.NO_WRAP)
            val existing = peerPublics[sender]
            val existingB64 = existing?.let {
                Base64.encodeToString(it.encoded, Base64.NO_WRAP)
            }
            if (existingB64 != null && existingB64 != encoded) {
                // Key changed mid-session: without dropping the
                // cached shared key, DMs/calls would keep using
                // the OLD peer key and silently fail (or worse,
                // keep talking to whoever held the old key).
                sharedKeyCache.remove(sender)
            }
            peerPublics[sender] = pub
            val pinned = pinnedPubs[sender]
            if (pinned == null) {
                pinnedPubs[sender] = encoded
                persistPin(sender, encoded)
            } else if (pinned != encoded) {
                Log.w(TAG, "identity key CHANGED for a peer")
                if (!keyChangeWarnings.contains(sender))
                    keyChangeWarnings.add(sender)
                pinnedPubs[sender] = encoded
                persistPin(sender, encoded)
                sharedKeyCache.remove(sender)
            }
            true
        } catch (_: Exception) { false }
    }

    private fun persistPin(sender: String, pubB64: String) {
        val ctx = appCtx ?: return
        try {
            SessionStore(ctx).setPinnedIdentityKey(sender, pubB64)
        } catch (_: Exception) {}
    }

    /** Ghost numbers whose identity key changed since the last
     *  call. ChatActivity toasts these so a key swap is never
     *  silent. */
    fun consumeKeyChangeWarnings(): List<String> {
        synchronized(keyChangeWarnings) {
            if (keyChangeWarnings.isEmpty()) return emptyList()
            val out = ArrayList(keyChangeWarnings)
            keyChangeWarnings.clear()
            return out
        }
    }

    /** HKDF-SHA256 (RFC 5869), extract + expand, no new dependency. */
    private fun hkdf(secret: ByteArray, info: ByteArray): SecretKey {
        val salt = ByteArray(32) // all-zero salt
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = mac.doFinal(secret)
        val mac2 = javax.crypto.Mac.getInstance("HmacSHA256")
        mac2.init(SecretKeySpec(prk, "HmacSHA256"))
        mac2.update(info)
        mac2.update(byteArrayOf(1))
        val okm = mac2.doFinal()
        return SecretKeySpec(okm.copyOfRange(0, 32), "AES")
    }

    /** Shared AES key between me and `peerPublic`. Null when I
     *  have no private key or the peer key is unusable. */
    private fun sharedKey(peerPublic: PublicKey): SecretKey? {
        val priv = myPrivate ?: return null
        return try {
            val ka = KeyAgreement.getInstance("ECDH")
            ka.init(priv)
            ka.doPhase(peerPublic, true)
            val secret = ka.generateSecret()
            // Bind the key to both public keys, in a fixed order,
            // so the same pair always derives the same key. The
            // order is lexicographic by encoded bytes — NOT
            // contentHashCode(), whose collisions (or a tie)
            // could make the two phones order the pair
            // differently and derive different keys forever.
            val mine = myPublic?.encoded ?: ByteArray(0)
            val theirs = peerPublic.encoded
            val info = if (compareBytes(mine, theirs) <= 0)
                mine + theirs else theirs + mine
            hkdf(secret, info)
        } catch (_: Exception) { null }
    }

    /** Unsigned lexicographic byte comparison. */
    private fun compareBytes(a: ByteArray, b: ByteArray): Int {
        val n = minOf(a.size, b.size)
        for (i in 0 until n) {
            val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return a.size - b.size
    }

    /** True when I know `peer`'s identity public key (it
     *  arrived in the 5th field of their SENDER_KEY). The call
     *  code uses this to decide whether the ECDH call key is
     *  even possible — the epoch fallback is only for when it
     *  is not known. */
    fun hasPeerPublic(peer: String): Boolean =
        peerPublics.containsKey(peer)

    /** Encrypt call-audio bytes for `peer` with our ECDH shared
     *  key — the exact derivation as DM text (ECDH + HKDF-SHA256,
     *  fresh IV per frame, AES-GCM). Returns Base64(IV +
     *  ciphertext), or null when the peer's public key is
     *  unknown; the caller then falls back to the sender epoch
     *  key. The host holds neither private key, so it cannot
     *  decrypt these frames — it only routes opaque bytes. */
    fun encryptCallAudio(peer: String, bytes: ByteArray): String? {
        val pub = peerPublics[peer] ?: return null
        val key = sharedKey(pub) ?: return null
        return try {
            val iv = ByteArray(12).also {
                java.security.SecureRandom().nextBytes(it)
            }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            val ct = c.doFinal(bytes)
            Base64.encodeToString(iv + ct, Base64.NO_WRAP)
        } catch (_: Exception) { null }
    }

    /** Decrypt a call-audio frame from `peer` with our ECDH
     *  shared key. Null when the peer's public key is unknown
     *  or the frame does not open. */
    fun decryptCallAudio(peer: String, b64: String): ByteArray? {
        val pub = peerPublics[peer] ?: return null
        val key = sharedKey(pub) ?: return null
        return try {
            val all = Base64.decode(b64, Base64.NO_WRAP)
            if (all.size < 12 + 16) return null
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key,
                GCMParameterSpec(128, all.copyOfRange(0, 12)))
            c.doFinal(all.copyOfRange(12, all.size))
        } catch (_: Exception) { null }
    }

    /** Decrypt a DM that was encrypted for me by `sender`.
     *  Null when the sender's public key is unknown or the
     *  ciphertext does not open. */
    fun decryptDm(cipherB64: String, sender: String): String? {
        val peer = peerPublics[sender] ?: return null
        val key = sharedKey(peer) ?: return null
        return try {
            val all = Base64.decode(cipherB64, Base64.NO_WRAP)
            if (all.size < 12 + 16) return null
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key,
                GCMParameterSpec(128, all.copyOfRange(0, 12)))
            String(c.doFinal(all.copyOfRange(12, all.size)),
                Charsets.UTF_8)
        } catch (_: Exception) { null }
    }

    // ── Sealed envelopes (Feature 2: hide who talks to who
    //    from the host) ──────────────────────────────────────
    // A sealed envelope carries no sender and no target on the
    // wire: just a hint, a nonce, and a ciphertext. The hint is
    // the first 8 bytes of HMAC-SHA256 over the shared ECDH key
    // of the two parties and a per-message nonce, so:
    // - Only the intended recipient can match the hint: the
    //   host holds neither private key, so it cannot compute
    //   any hint and cannot tell who a blob is for.
    // - The hint is different for every message (fresh nonce),
    //   so two blobs between the same pair cannot be linked.
    // - Checking a hint is one cheap HMAC per known peer, so a
    //   phone can scan every sealed blob in the room without
    //   doing an ECDH per peer per blob.
    // The shared key is cached per peer (ECDH is ~1 ms; HMAC is
    // ~1 µs), so scanning a room of 100 peers costs ~100 HMACs,
    // not 100 key agreements.

    private val sharedKeyCache =
        ConcurrentHashMap<String, SecretKey>()

    /** ECDH shared key with `peer`, cached. Null when the
     *  peer's public key is unknown. */
    fun sharedKeyFor(peer: String): SecretKey? {
        sharedKeyCache[peer]?.let { return it }
        val pub = peerPublics[peer] ?: return null
        val key = sharedKey(pub) ?: return null
        sharedKeyCache[peer] = key
        return key
    }

    private fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append("%02x".format(b.toInt() and 0xFF))
        return sb.toString()
    }

    /** 16 random hex chars (8 random bytes): one fresh nonce
     *  per sealed blob, so hints never repeat. */
    fun randomNonce(): String {
        val raw = ByteArray(8).also {
            java.security.SecureRandom().nextBytes(it)
        }
        return hex(raw)
    }

    /** The hint for a sealed blob to `peer` with this `nonce`:
     *  first 8 bytes of HMAC-SHA256(shared key, "sealed-v1:"
     *  + nonce), as 16 hex chars. Null when the peer's public
     *  key is unknown. */
    fun sealedHint(peer: String, nonce: String): String? {
        val key = sharedKeyFor(peer) ?: return null
        return try {
            val mac = javax.crypto.Mac.getInstance("HmacSHA256")
            mac.init(key)
            mac.update("sealed-v1:".toByteArray(Charsets.UTF_8))
            mac.update(nonce.toByteArray(Charsets.UTF_8))
            hex(mac.doFinal()).take(16)
        } catch (_: Exception) { null }
    }

    /** Which known peer is this sealed blob for? Tries every
     *  known peer's hint for this `nonce` and returns the one
     *  that matches, or null when no peer matches (not for me
     *  — drop it silently). The host cannot run this check:
     *  it has no private key, so no hint ever matches for it. */
    fun findSealedPeer(hint: String, nonce: String): String? {
        for (peer in peerPublics.keys) {
            if (sealedHint(peer, nonce) == hint) return peer
        }
        return null
    }

    /** Seal a plaintext for `peer` with this `nonce`: returns
     *  (hint, cipherB64), AES-GCM with a fresh IV. The caller
     *  supplies the nonce and puts it on the wire next to the
     *  hint, so the recipient can verify the hint: DMs use
     *  the message id (already random and already on the
     *  line), calls use a fresh random nonce. The [context]
     *  ("DM" or "CALL") and the nonce are bound into the
     *  ciphertext as GCM AAD, so a blob cannot be replayed
     *  into a different verb or under a different nonce. The
     *  two parties are bound implicitly: only their shared
     *  key opens it. Null when the peer's public key is
     *  unknown — the caller must not send unsealed instead. */
    fun encryptSealed(peer: String, nonce: String, plain: String,
                      context: String)
            : Pair<String, String>? {
        val key = sharedKeyFor(peer) ?: return null
        val hint = sealedHint(peer, nonce) ?: return null
        return try {
            val iv = ByteArray(12).also {
                java.security.SecureRandom().nextBytes(it)
            }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            c.updateAAD(aad(context, nonce))
            val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
            Pair(hint,
                Base64.encodeToString(iv + ct, Base64.NO_WRAP))
        } catch (_: Exception) { null }
    }

    private fun aad(context: String, nonce: String): ByteArray =
        "sealed-v2:$context:$nonce".toByteArray(Charsets.UTF_8)

    /** Open a sealed blob from `peer`. Tries the AAD-bound form
     *  first, then the legacy no-AAD form so sealed DMs stored
     *  in the replica by an older build still open in history.
     *  Null when it does not open (wrong peer, corrupt, or
     *  tampered). */
    fun decryptSealed(peer: String, nonce: String,
                      cipherB64: String, context: String): String? {
        val key = sharedKeyFor(peer) ?: return null
        val all: ByteArray = try {
            Base64.decode(cipherB64, Base64.NO_WRAP)
        } catch (_: Exception) { return null }
        if (all.size < 12 + 16) return null
        val iv = all.copyOfRange(0, 12)
        val ct = all.copyOfRange(12, all.size)
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            c.updateAAD(aad(context, nonce))
            return String(c.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {}
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(c.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) { null }
    }

    /** Panic wipe: forget every identity key in memory. The
     *  persisted copies are deleted by PanicWipe; this makes
     *  sure the running process cannot keep using them if the
     *  user cancels the uninstall step. */
    fun clear() {
        loadedGroup = ""
        myPrivate = null
        myPublic = null
        peerPublics.clear()
        sharedKeyCache.clear()
        pinnedPubs.clear()
        synchronized(keyChangeWarnings) { keyChangeWarnings.clear() }
    }
}
