package com.bitzlink

object AppConfig {
    const val VERSION_LABEL = "0.5.4-beta1"
    // Public room: the built-in room everyone with the app can
    // join — no QR, no invite, same onion + passphrase-derived
    // key on every phone. The onion + passphrase live ONLY in
    // PublicRoomSecrets.kt (gitignored, ships inside the zip) —
    // never in source anywhere else, never on GitHub. Private
    // invite-only rooms sit alongside it (see PrivateRooms.kt);
    // they are internal groups named priv-<random id>.
    const val PUBLIC_GROUP = "meshchat"
    const val DEFAULT_PORT = 8888
    const val SOCKS_PORT = 9050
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
    // PBKDF2 is now 600k iterations (OWASP minimum for SHA-256;
    // it was 200k). Changing the count changes the derived key,
    // so KDF_VERSION tracks it: a phone whose stored key was
    // derived at the old count discards it and re-derives at the
    // new count on next start (see SessionStore / the migration
    // in ChatActivity and MeshService). Every phone on the new
    // build derives the same new key; old builds keep the old key
    // and cannot talk to the new room — same as the onion change.
    const val PBKDF2_ITERATIONS = 600000
    const val KDF_VERSION = 2
    const val GROUP_SALT_PREFIX = "bitzlink-group-v2:"
    // Bundled Tor binary version (libtor.so, supplied with the
    // app, taken from Orbot 17.9.8). The code cannot upgrade the
    // binary itself; this constant is logged so the version in
    // use is visible in logcat. Bridges (drawer BRIDGES section,
    // see TorBridges.kt) hide Tor use from the local network;
    // the transport binary (libLyrebird.so) is not bundled and
    // must be added to jniLibs/arm64-v8a/ before building.
    const val TOR_VERSION = "0.4.9.17"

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