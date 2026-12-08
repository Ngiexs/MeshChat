package com.bitzlink

import android.util.Base64
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object CryptoUtils {
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private val RNG = SecureRandom()

    @JvmStatic @Throws(Exception::class)
    fun deriveKey(passphrase: String, saltString: String): SecretKey {
        val spec = PBEKeySpec(passphrase.toCharArray(),
            saltString.toByteArray(Charsets.UTF_8),
            AppConfig.PBKDF2_ITERATIONS, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded
        return SecretKeySpec(raw, "AES")
    }

    @JvmStatic @Throws(Exception::class)
    fun deriveKeyB64(passphrase: String, saltB64: String): SecretKey {
        val spec = PBEKeySpec(passphrase.toCharArray(),
            Base64.decode(saltB64, Base64.NO_WRAP),
            AppConfig.PBKDF2_ITERATIONS, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded
        return SecretKeySpec(raw, "AES")
    }

    /** A fresh random salt for a new group (16 bytes, Base64). */
    @JvmStatic
    fun randomSaltB64(): String {
        val raw = ByteArray(16).also { RNG.nextBytes(it) }
        return Base64.encodeToString(raw, Base64.NO_WRAP)
    }

    /** A fresh random token (16 bytes, Base64) — used as the HELLO
     *  challenge nonce. */
    @JvmStatic
    fun randomToken(): String = randomSaltB64()

    /** The salt to derive a group's key with. New groups store a
     *  random salt; groups made before that used the group name
     *  as the salt, so an empty stored salt falls back to the
     *  legacy value (same bytes, Base64) instead of silently
     *  deriving a different key. */
    @JvmStatic
    fun effectiveSaltB64(storedSaltB64: String?, groupName: String): String {
        if (!storedSaltB64.isNullOrEmpty()) return storedSaltB64
        val legacy = (AppConfig.GROUP_SALT_PREFIX + groupName)
            .toByteArray(Charsets.UTF_8)
        return Base64.encodeToString(legacy, Base64.NO_WRAP)
    }

    @JvmStatic @Throws(Exception::class)
    fun encrypt(plaintext: String, key: SecretKey): String {
        val iv = ByteArray(IV_LEN).also { RNG.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        val ct = c.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val out = iv + ct
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    @JvmStatic @Throws(Exception::class)
    fun decrypt(b64: String, key: SecretKey): String {
        // GCM ciphertext must hold at least IV (12) + tag (16) bytes.
        // The old code did copyOfRange(0, 12) on any input, so a
        // short / corrupt / non-Base64 frame crashed with an
        // out-of-range exception instead of a clean decrypt failure
        // that callers already handle.
        val all = try {
            Base64.decode(b64, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("decrypt: not valid Base64", e)
        }
        if (all.size < IV_LEN + TAG_BITS / 8) {
            throw IllegalArgumentException(
                "decrypt: ciphertext too short (${all.size} bytes)")
        }
        val iv = all.copyOfRange(0, IV_LEN)
        val ct = all.copyOfRange(IV_LEN, all.size)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return String(c.doFinal(ct), Charsets.UTF_8)
    }
}