package com.bitzlink

object AppConfig {
    const val VERSION_LABEL = "0.5.3-beta1"
    // Public room (0.5.3): there is exactly one group, and it is
    // public — no QR, no invite. Everyone shares this group name,
    // the same onion address and the same passphrase-derived key.
    // The onion + passphrase live ONLY in PublicRoomSecrets.kt
    // (gitignored, ships inside the zip) — never in source
    // anywhere else, never on GitHub.
    const val PUBLIC_GROUP = "meshchat"
    const val DEFAULT_PORT = 8888
    const val SOCKS_PORT = 9050
    // Direct video (not over Tor): the host's VideoStreamer listens
    // here for viewers. Viewers connect straight to the host's local
    // IP on this port, so it only works when the phones can reach
    // each other directly — same WiFi, or one phone's hotspot.
    const val VIDEO_PORT = 8890

    // Key rotation: a rotated-out key stays usable as a grace key
    // for a day, so members who were briefly offline can reconnect
    // and pick up the new key. After that the old key is dead, so
    // a removed member cannot get back in with it.
    const val REKEY_GRACE_MS = 86_400_000L
    // How long a joining client waits for the server's HELLO
    // challenge before falling back to a legacy (no-challenge) proof.
    // 3s was too tight for Tor: on a fresh or slow circuit the
    // challenge can take longer than that to arrive, so the client
    // sent a nonce-less proof, the 0.4.5 server rejected it, and
    // the client retried over and over until one attempt got the
    // challenge in time. 15s gives a slow circuit room to deliver it.
    const val CHALLENGE_TIMEOUT_MS = 15000L

    // No test / fallback passphrase: a group without a passphrase
    // used to silently fall back to a hardcoded key known to anyone
    // with the source. Removed — a passphrase is now required.
    const val PBKDF2_ITERATIONS = 200000
    const val GROUP_SALT_PREFIX = "bitzlink-group-v2:"

    const val TTL_OFF = 0L
    const val TTL_30S = 30_000L
    const val TTL_5M = 300_000L
    const val TTL_1H = 3_600_000L
    const val TTL_1D = 86_400_000L

    @JvmStatic
    fun ttlLabel(ttlMs: Long): String = when {
        ttlMs <= 0L -> "Off"
        ttlMs == TTL_30S -> "30 seconds"
        ttlMs == TTL_5M -> "5 minutes"
        ttlMs == TTL_1H -> "1 hour"
        ttlMs == TTL_1D -> "1 day"
        else -> "$ttlMs ms"
    }
}