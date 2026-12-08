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

    private fun wrapSecret(v: String, stored: String?): String {
        if (v.isEmpty()) return ""
        // If wrapping fails (KeyStore unavailable), keep whatever
        // was stored before rather than writing the secret in plain
        // text. Callers pass the current stored value.
        return keyStore.encrypt(v) ?: (stored ?: "")
    }

    private fun unwrapSecret(stored: String?): String =
        if (stored.isNullOrEmpty()) "" else keyStore.decrypt(stored)

    fun hasSession(): Boolean =
        getGroupName().isNotEmpty() && getName().isNotEmpty()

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

    fun getGroupName(): String = prefs.getString(KEY_GROUP_NAME, "") ?: ""
    fun setGroupName(v: String) = prefs.edit().putString(KEY_GROUP_NAME, v).apply()

    fun getGroupPassphrase(): String =
        unwrapSecret(prefs.getString(KEY_PASSPHRASE, ""))
    fun setGroupPassphrase(v: String) =
        prefs.edit().putString(KEY_PASSPHRASE,
            wrapSecret(v, prefs.getString(KEY_PASSPHRASE, ""))).apply()

    fun getGroupKey(): String = unwrapSecret(prefs.getString(KEY_GROUP_KEY, ""))
    fun setGroupKey(v: String) =
        prefs.edit().putString(KEY_GROUP_KEY,
            wrapSecret(v, prefs.getString(KEY_GROUP_KEY, ""))).apply()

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
        prefs.edit().putStringSet(KEY_DELETED_SIGS, set).apply()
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

    fun setBackupsFull(full: Boolean) =
        prefs.edit().putBoolean(KEY_BACKUPS_FULL, full).apply()

    fun areBackupsFull(): Boolean =
        prefs.getBoolean(KEY_BACKUPS_FULL, false)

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
        private const val KEY_GROUP_NAME = "group_name"
        private const val KEY_PASSPHRASE = "passphrase"
        private const val KEY_GROUP_KEY = "group_key"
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
        private const val KEY_BACKUPS_FULL = "backups_full"
        private const val KEY_CHECKLIST_SEEN = "checklist_seen"
    }
}