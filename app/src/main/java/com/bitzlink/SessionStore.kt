package com.bitzlink

import android.content.Context
import android.content.SharedPreferences
import java.util.Calendar

class SessionStore {
    private val prefs: SharedPreferences
    // Secrets at rest: the group passphrase and group key were stored
    // in plain SharedPreferences. Wrap them with the AndroidKeyStore
    // key via KeyStoreHelper (values are stored as "enc:<b64>").
    // Legacy plain values are still readable: KeyStoreHelper.decrypt()
    // returns a non-"enc:" value unchanged, and they are re-wrapped
    // on the next set().
    private val keyStore: KeyStoreHelper

    constructor(ctx: Context) {
        val group = GroupRegistry(ctx.applicationContext).getActiveGroup()
        val name = if (group.isEmpty()) PREFS_NAME
                   else PREFS_NAME + "_" + GroupRegistry.sanitize(group)
        prefs = ctx.applicationContext
            .getSharedPreferences(name, Context.MODE_PRIVATE)
        keyStore = KeyStoreHelper(ctx.applicationContext)
    }

    constructor(ctx: Context, groupName: String) {
        val name = if (groupName.isEmpty()) PREFS_NAME
                   else PREFS_NAME + "_" + GroupRegistry.sanitize(groupName)
        prefs = ctx.applicationContext
            .getSharedPreferences(name, Context.MODE_PRIVATE)
        keyStore = KeyStoreHelper(ctx.applicationContext)
    }

    /** Wrap a secret for storage. Returns the stored form, or
     *  null when wrapping FAILED (KeyStore unavailable). The
     *  secret setters below then keep the previously stored
     *  value — never plaintext — and return false, so the
     *  failure is surfaced to the caller instead of silently
     *  keeping a stale secret while the app believes the new
     *  one was saved. */
    private fun wrapSecret(v: String): String? {
        if (v.isEmpty()) return ""
        val wrapped = keyStore.encrypt(v)
        if (wrapped == null)
            android.util.Log.w("SessionStore",
                "secret wrap failed; keeping previous stored value")
        return wrapped
    }

    private fun setSecret(key: String, v: String): Boolean {
        val wrapped = wrapSecret(v) ?: return false
        prefs.edit().putString(key, wrapped).apply()
        return true
    }

    private fun unwrapSecret(stored: String?): String =
        if (stored.isNullOrEmpty()) "" else keyStore.decrypt(stored)

    fun hasSession(): Boolean =
        getGroupName().isNotEmpty() && getName().isNotEmpty()

    /** Panic wipe (Feature 5): clear this session's stored
     *  values synchronously, so nothing is re-saved after
     *  the wipe. The panic wipe also deletes every prefs
     *  file outright. */
    fun clearSession() {
        prefs.edit().clear().commit()
    }

    fun shouldAutoConnect(): Boolean = prefs.getBoolean(KEY_AUTO_CONNECT, false)
    fun setAutoConnect(v: Boolean) =
        prefs.edit().putBoolean(KEY_AUTO_CONNECT, v).apply()

    fun getName(): String = prefs.getString(KEY_NAME, "") ?: ""
    fun setName(v: String) = prefs.edit().putString(KEY_NAME, v).apply()

    fun getPeer(): String = prefs.getString(KEY_PEER, "") ?: ""
    fun setPeer(v: String) = prefs.edit().putString(KEY_PEER, v).apply()

    fun isHost(): Boolean = prefs.getBoolean(KEY_IS_HOST, false)
    fun setHost(v: Boolean) = prefs.edit().putBoolean(KEY_IS_HOST, v).apply()

    fun isBackup(): Boolean = prefs.getBoolean(KEY_IS_BACKUP, false)
    fun setBackup(v: Boolean) = prefs.edit().putBoolean(KEY_IS_BACKUP, v).apply()

    // User's backup switch (menu): whether this phone WANTS to be
    // a backup. Default true. This is separate from isBackup(),
    // which is the service's own record that this phone CAN be a
    // backup (it holds the group's hidden-service identity). The
    // effective backup flag is (capable && enabled).
    fun isBackupEnabled(): Boolean =
        prefs.getBoolean(KEY_BACKUP_ENABLED, true)
    fun setBackupEnabled(v: Boolean) =
        prefs.edit().putBoolean(KEY_BACKUP_ENABLED, v).apply()

    // City labels: host + backups only, "City, Country" only.
    // Default ON so the Relay Map shows host/backup cities;
    // turning it off stops sharing your city entirely.
    fun isCitySharingEnabled(): Boolean =
        prefs.getBoolean(KEY_CITY_SHARING, true)
    fun setCitySharingEnabled(v: Boolean) =
        prefs.edit().putBoolean(KEY_CITY_SHARING, v).apply()

    fun getGroupName(): String = prefs.getString(KEY_GROUP_NAME, "") ?: ""
    fun setGroupName(v: String) = prefs.edit().putString(KEY_GROUP_NAME, v).apply()

    fun getGroupPassphrase(): String =
        unwrapSecret(prefs.getString(KEY_PASSPHRASE, ""))
    fun setGroupPassphrase(v: String): Boolean =
        setSecret(KEY_PASSPHRASE, v)

    fun getGroupKey(): String = unwrapSecret(prefs.getString(KEY_GROUP_KEY, ""))
    fun setGroupKey(v: String): Boolean = setSecret(KEY_GROUP_KEY, v)

    // Per-sender epoch key (SenderKeys): my own key for this
    // epoch, stored wrapped like the group key — never in plain
    // text. The epoch number and start time are not secrets.
    fun getSenderEpoch(): Int = prefs.getInt(KEY_SENDER_EPOCH, 0)
    fun setSenderEpoch(v: Int) =
        prefs.edit().putInt(KEY_SENDER_EPOCH, v).apply()
    fun getSenderKey(): String =
        unwrapSecret(prefs.getString(KEY_SENDER_KEY, ""))
    fun setSenderKey(v: String): Boolean =
        setSecret(KEY_SENDER_KEY, v)
    fun getSenderEpochStart(): Long =
        prefs.getLong(KEY_SENDER_EPOCH_START, 0L)
    fun setSenderEpochStart(v: Long) =
        prefs.edit().putLong(KEY_SENDER_EPOCH_START, v).apply()

    // KDF version of the stored group key (1 = PBKDF2 200k,
    // 2 = 600k). A stored key from an older version is discarded
    // and re-derived, because the iteration count changes the key.
    fun getKdfVersion(): Int = prefs.getInt(KEY_KDF_VERSION, 1)
    fun setKdfVersion(v: Int) =
        prefs.edit().putInt(KEY_KDF_VERSION, v).apply()

    // Per-phone identity key (EC P-256) for private DMs. The
    // private key is wrapped like the group key; the public key
    // is not a secret and is shared with the group.
    fun getIdentityPrivate(): String =
        unwrapSecret(prefs.getString(KEY_IDENTITY_PRIVATE, ""))
    fun setIdentityPrivate(v: String): Boolean =
        setSecret(KEY_IDENTITY_PRIVATE, v)
    fun getIdentityPublic(): String =
        prefs.getString(KEY_IDENTITY_PUBLIC, "") ?: ""
    fun setIdentityPublic(v: String) =
        prefs.edit().putString(KEY_IDENTITY_PUBLIC, v).apply()

    // Legacy Tor bridges (pre-drawer-UI): plain "Bridge ..."
    // lines used to be stored here, per-room and in plaintext,
    // with no way to set them. TorBridges migrates them once
    // into its own app-wide wrapped store (Custom mode) and
    // clears this copy. TorManager no longer reads this.
    fun getTorBridges(): String = prefs.getString(KEY_TOR_BRIDGES, "") ?: ""
    fun clearTorBridges() =
        prefs.edit().remove(KEY_TOR_BRIDGES).apply()

    // Cover traffic (Feature 6): dummy PAD frames at a
    // constant rate so real messages are indistinguishable
    // in size and timing from silence. Default ON.
    fun isCoverTrafficEnabled(): Boolean =
        prefs.getBoolean(KEY_COVER_TRAFFIC, true)
    fun setCoverTrafficEnabled(v: Boolean) =
        prefs.edit().putBoolean(KEY_COVER_TRAFFIC, v).apply()

    // Screenshot block: when on, FLAG_SECURE is applied so the
    // app cannot be screenshotted or recorded. Default OFF —
    // Dylon asked for screenshots on so he can send them to Muse.
    // Turn it on in the menu when privacy matters more.
    fun isScreenshotBlockEnabled(): Boolean =
        prefs.getBoolean(KEY_SCREENSHOT_BLOCK, false)
    fun setScreenshotBlockEnabled(v: Boolean) =
        prefs.edit().putBoolean(KEY_SCREENSHOT_BLOCK, v).apply()

    // Signing-certificate SHA-256 recorded on first run, for the
    // TamperCheck trust-on-first-use comparison. Not a secret.
    fun getSignatureSha(): String = prefs.getString(KEY_SIGNATURE_SHA, "") ?: ""
    fun setSignatureSha(v: String) =
        prefs.edit().putString(KEY_SIGNATURE_SHA, v).apply()

    // The PBKDF2 salt for this group. Not a secret (a salt never is),
    // so it is stored in plain text. New groups get a random salt;
    // older groups have none stored and fall back to the legacy
    // group-name salt — see CryptoUtils.effectiveSaltB64.
    fun getGroupSalt(): String = prefs.getString(KEY_GROUP_SALT, "") ?: ""
    fun setGroupSalt(v: String) =
        prefs.edit().putString(KEY_GROUP_SALT, v).apply()

    fun isGroupEstablished(): Boolean =
        prefs.getBoolean(KEY_GROUP_ESTABLISHED, false)
    fun setGroupEstablished(v: Boolean) =
        prefs.edit().putBoolean(KEY_GROUP_ESTABLISHED, v).apply()

    fun getMessageTtlMs(): Long =
        prefs.getLong(KEY_MESSAGE_TTL, AppConfig.TTL_OFF)
    fun setMessageTtlMs(v: Long) =
        prefs.edit().putLong(KEY_MESSAGE_TTL, v).apply()

    fun getLastReadTs(): Long = prefs.getLong(KEY_LAST_READ_TS, 0L)
    fun setLastReadTs(v: Long) = prefs.edit().putLong(KEY_LAST_READ_TS, v).apply()

    fun getDeletedSigs(): MutableSet<String> {
        val raw = prefs.getStringSet(KEY_DELETED_SIGS, emptySet()) ?: emptySet()
        return HashSet(raw)
    }

    fun addDeletedSig(sig: String) {
        val set = getDeletedSigs()
        set.add(sig)
        // Cap the set: it only suppresses re-rendering deleted
        // messages from replay, and replay itself is bounded,
        // so keeping the newest few hundred is plenty. A
        // StringSet has no order, so excess entries are dropped
        // arbitrarily once over the cap.
        while (set.size > MAX_DELETED_SIGS) {
            val it = set.iterator()
            if (!it.hasNext()) break
            it.next(); it.remove()
        }
        prefs.edit().putStringSet(KEY_DELETED_SIGS, set).apply()
    }

    // Pinned peer identity public keys (trust on first use):
    // "ghost|pubB64" entries. A changed key for the same ghost
    // is flagged in the UI by IdentityKeys, never silent.
    fun getPinnedIdentityKeys(): Map<String, String> {
        val raw = prefs.getStringSet(KEY_PINNED_IDENTITY, emptySet())
            ?: emptySet()
        val out = HashMap<String, String>()
        for (entry in raw) {
            val i = entry.indexOf('|')
            if (i > 0) out[entry.substring(0, i)] =
                entry.substring(i + 1)
        }
        return out
    }

    fun setPinnedIdentityKey(peer: String, pubB64: String) {
        val map = HashMap(getPinnedIdentityKeys())
        map[peer] = pubB64
        // The room holds at most 100 numbers; cap defensively.
        while (map.size > 100) map.remove(map.keys.first())
        val set = HashSet<String>()
        for ((k, v) in map) set.add("$k|$v")
        prefs.edit().putStringSet(KEY_PINNED_IDENTITY, set).apply()
    }

    fun isSoundEnabled(): Boolean = prefs.getBoolean(KEY_SOUND, true)
    fun setSoundEnabled(v: Boolean) =
        prefs.edit().putBoolean(KEY_SOUND, v).apply()

    fun isMuted(): Boolean = System.currentTimeMillis() < getMutedUntil()
    fun getMutedUntil(): Long = prefs.getLong(KEY_MUTED_UNTIL, 0L)
    fun setMutedUntil(v: Long) =
        prefs.edit().putLong(KEY_MUTED_UNTIL, v).apply()

    fun isQuietEnabled(): Boolean =
        prefs.getBoolean(KEY_QUIET_ENABLED, false)
    fun setQuietEnabled(v: Boolean) =
        prefs.edit().putBoolean(KEY_QUIET_ENABLED, v).apply()

    fun getQuietStart(): Int = prefs.getInt(KEY_QUIET_START, 22 * 60)
    fun setQuietStart(v: Int) = prefs.edit().putInt(KEY_QUIET_START, v).apply()

    fun getQuietEnd(): Int = prefs.getInt(KEY_QUIET_END, 7 * 60)
    fun setQuietEnd(v: Int) = prefs.edit().putInt(KEY_QUIET_END, v).apply()

    fun isQuietNow(): Boolean {
        if (!isQuietEnabled()) return false
        val c = Calendar.getInstance()
        val nowMins = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        val start = getQuietStart()
        val end = getQuietEnd()
        return if (start <= end) nowMins in start..end
               else nowMins >= start || nowMins <= end
    }

    fun hasSeenChecklist(): Boolean =
        prefs.getBoolean(KEY_CHECKLIST_SEEN, false)
    fun setChecklistSeen(v: Boolean) =
        prefs.edit().putBoolean(KEY_CHECKLIST_SEEN, v).apply()

    fun save(name: String, peer: String, isHost: Boolean, isBackup: Boolean) {
        prefs.edit()
            .putString(KEY_NAME, name)
            .putString(KEY_PEER, peer)
            .putBoolean(KEY_IS_HOST, isHost)
            .putBoolean(KEY_IS_BACKUP, isBackup)
            .apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val PREFS_NAME = "bitzlink_session"
        private const val KEY_AUTO_CONNECT = "auto_connect"
        private const val KEY_NAME = "name"
        private const val KEY_PEER = "peer"
        private const val KEY_IS_HOST = "is_host"
        private const val KEY_IS_BACKUP = "is_backup"
        private const val KEY_BACKUP_ENABLED = "backup_enabled"
        private const val KEY_CITY_SHARING = "city_sharing"
        private const val KEY_GROUP_NAME = "group_name"
        private const val KEY_PASSPHRASE = "passphrase"
        private const val KEY_GROUP_KEY = "group_key"
        private const val KEY_SENDER_EPOCH = "sender_epoch"
        private const val KEY_SENDER_KEY = "sender_key"
        private const val KEY_SENDER_EPOCH_START = "sender_epoch_start"
        private const val KEY_KDF_VERSION = "kdf_version"
        private const val KEY_IDENTITY_PRIVATE = "identity_private"
        private const val KEY_IDENTITY_PUBLIC = "identity_public"
        private const val KEY_TOR_BRIDGES = "tor_bridges"
        private const val KEY_COVER_TRAFFIC = "cover_traffic"
        private const val KEY_SCREENSHOT_BLOCK = "screenshot_block"
        private const val KEY_SIGNATURE_SHA = "signature_sha"
        private const val KEY_GROUP_SALT = "group_salt"
        private const val KEY_GROUP_ESTABLISHED = "group_established"
        private const val KEY_MESSAGE_TTL = "message_ttl"
        private const val KEY_LAST_READ_TS = "last_read_ts"
        private const val KEY_DELETED_SIGS = "deleted_sigs"
        private const val KEY_SOUND = "sound_enabled"
        private const val KEY_MUTED_UNTIL = "muted_until"
        private const val KEY_QUIET_ENABLED = "quiet_enabled"
        private const val KEY_QUIET_START = "quiet_start"
        private const val KEY_QUIET_END = "quiet_end"
        private const val KEY_PINNED_IDENTITY = "pinned_identity_keys"
        private const val MAX_DELETED_SIGS = 500
        private const val KEY_CHECKLIST_SEEN = "checklist_seen"
    }
}