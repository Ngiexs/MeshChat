package com.bitzlink

import java.io.InputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Wire framing + encryption for the direct video stream.
 *
 *  The video itself never goes over Tor — it goes straight from the
 *  broadcaster to each viewer over a direct TCP socket. But it is
 *  still encrypted, so only group members can watch it: every unit
 *  is AES-GCM encrypted with the group key, with a fresh random IV
 *  per unit.
 *
 *  One unit on the wire:
 *      [4-byte big-endian length N][N bytes payload]
 *  Payload:
 *      [1-byte type][12-byte IV][ciphertext + 16-byte GCM tag]
 *  Type 0 = codec config (SPS/PPS, so a viewer can set up its
 *  decoder), type 1 = one encoded video frame. */
object VideoWire {
    const val TYPE_CONFIG: Byte = 0
    const val TYPE_FRAME: Byte = 1

    private const val IV_LEN = 12
    private const val GCM_TAG_BITS = 128

    /** Encrypt one unit and frame it for the wire. Returns the full
     *  framed bytes (length prefix + payload). */
    fun encode(plain: ByteArray, type: Byte, key: SecretKey): ByteArray {
        val iv = ByteArray(IV_LEN)
        SecureRandom().nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val cipherText = cipher.doFinal(plain)
        val payload = ByteArray(1 + IV_LEN + cipherText.size)
        payload[0] = type
        System.arraycopy(iv, 0, payload, 1, IV_LEN)
        System.arraycopy(cipherText, 0, payload, 1 + IV_LEN, cipherText.size)
        val out = ByteArray(4 + payload.size)
        val n = payload.size
        out[0] = (n ushr 24).toByte()
        out[1] = (n ushr 16).toByte()
        out[2] = (n ushr 8).toByte()
        out[3] = n.toByte()
        System.arraycopy(payload, 0, out, 4, payload.size)
        return out
    }

    /** Read one framed unit's payload from a stream. Returns the
     *  payload bytes (type + IV + ciphertext), or null on EOF /
     *  error / an absurd length. */
    fun readUnit(input: InputStream): ByteArray? {
        val lenBytes = ByteArray(4)
        if (!readFully(input, lenBytes)) return null
        val n = ((lenBytes[0].toInt() and 0xFF) shl 24) or
            ((lenBytes[1].toInt() and 0xFF) shl 16) or
            ((lenBytes[2].toInt() and 0xFF) shl 8) or
            (lenBytes[3].toInt() and 0xFF)
        if (n <= 0 || n > 4 * 1024 * 1024) return null
        val payload = ByteArray(n)
        if (!readFully(input, payload)) return null
        return payload
    }

    /** Decrypt one payload. Returns (type, plaintext), or null when
     *  the payload is malformed or the key does not open it. */
    fun decode(payload: ByteArray, key: SecretKey): Pair<Byte, ByteArray>? {
        if (payload.size <= 1 + IV_LEN) return null
        return try {
            val type = payload[0]
            val iv = payload.copyOfRange(1, 1 + IV_LEN)
            val cipherText = payload.copyOfRange(1 + IV_LEN, payload.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            val plain = cipher.doFinal(cipherText)
            Pair(type, plain)
        } catch (_: Exception) {
            null
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val r = try { input.read(buf, off, buf.size - off) } catch (_: Exception) { -1 }
            if (r <= 0) return false
            off += r
        }
        return true
    }
}
