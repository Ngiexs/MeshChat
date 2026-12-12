package com.bitzlink

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom

/**
 * Private invite-only rooms, alongside the built-in public room.
 *
 * A private room is deliberately modelled as another internal
 * "group" (priv-<random id>) so it reuses the existing per-group
 * SessionStore file, Tor hidden-service directory, host election,
 * sealed routing, sender/identity keys, replica and Relay Map.
 * The display name is only a label; it is never the storage key.
 *
 * The whole saved-room list is one JSON document wrapped with
 * the AndroidKeyStore master key. Passphrases and hidden-service
 * secret keys therefore never sit in plaintext preferences.
 *
 * Invite trade-off, stated in the UI as well: an invite carries
 * the room passphrase AND the hidden-service identity. That is
 * what lets every member be a backup and lets failover publish
 * the same onion, exactly like the public room. It also means
 * anyone with the invite is a full member who can take over
 * hosting. Anyone without it does not know the onion or the
 * passphrase and cannot join or read the room.
 */
data class PrivateRoom(
    val id: String,
    val displayName: String,
    val onion: String,
    val passphrase: String,
    val saltB64: String,
    val hsSecretB64: String,
    val hsPublicB64: String,
    val createdByMe: Boolean,
    val createdAtMs: Long
) {
    val groupId: String get() = PrivateRooms.GROUP_PREFIX + id
}

object PrivateRooms {
    const val GROUP_PREFIX = "priv-"
    const val INVITE_MARKER = "MESHCHAT-PRIVATE-ROOM-V1"

    private val rng = SecureRandom()
    private val onionRegex = Regex("^[a-z2-7]{56}\\.onion$")
    private val idRegex = Regex("^[0-9a-f]{16,64}$")

    fun isPrivateGroup(groupId: String?): Boolean =
        !groupId.isNullOrEmpty() && groupId.startsWith(GROUP_PREFIX)

    fun roomIdFromGroup(groupId: String?): String? =
        if (isPrivateGroup(groupId)) {
            groupId!!.substring(GROUP_PREFIX.length)
                .takeIf { idRegex.matches(it) }
        } else null

    fun newRoomId(): String = randomHex(16)

    fun newPassphrase(): String {
        val raw = ByteArray(32).also { rng.nextBytes(it) }
        return Base64.encodeToString(
            raw, Base64.NO_WRAP or Base64.URL_SAFE).trimEnd('=')
    }

    private fun randomHex(bytes: Int): String {
        val raw = ByteArray(bytes).also { rng.nextBytes(it) }
        return raw.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** Clean a user-typed room name, or null when it cannot be
     *  shown safely. The name is a label only; storage uses the
     *  random room id, so punctuation is otherwise harmless. */
    fun cleanDisplayName(raw: String?): String? {
        val name = raw?.trim().orEmpty()
        if (name.isEmpty() || name.length > 40) return null
        if (name.any { it.isISOControl() }) return null
        return name
    }

    fun validate(room: PrivateRoom): String? {
        if (!idRegex.matches(room.id)) return "bad room id"
        if (cleanDisplayName(room.displayName) == null)
            return "bad room name"
        if (!onionRegex.matches(room.onion)) return "bad onion address"
        if (room.passphrase.length < 32) return "passphrase too short"
        val salt = decodeBase64(room.saltB64)
            ?: return "bad room salt"
        if (salt.size !in 16..64) return "bad room salt"
        val secret = decodeBase64(room.hsSecretB64)
            ?: return "bad hidden-service secret key"
        if (secret.size != 96) return "bad hidden-service secret key"
        val public = decodeBase64(room.hsPublicB64)
            ?: return "bad hidden-service public key"
        if (public.size != 64) return "bad hidden-service public key"
        return null
    }

    private fun decodeBase64(value: String): ByteArray? {
        if (value.isEmpty() || value.length > 4096) return null
        return try {
            Base64.decode(value, Base64.NO_WRAP or Base64.URL_SAFE)
        } catch (_: Exception) {
            try {
                Base64.decode(value, Base64.NO_WRAP)
            } catch (_: Exception) { null }
        }
    }

    /** Versioned, paste-robust invite: a marker line plus one
     *  base64url JSON block, wrapped for messaging apps. The JSON
     *  is compact; with a short room name the whole invite is
     *  roughly 600 characters, inside one QR code at error
     *  correction level M. Nothing is truncated: if QR encoding
     *  ever fails, the dialog still shows the full copyable text. */
    fun encodeInvite(room: PrivateRoom): String {
        val json = JSONObject()
            .put("v", 1)
            .put("i", room.id)
            .put("n", room.displayName)
            .put("o", room.onion)
            .put("p", room.passphrase)
            .put("s", room.saltB64)
            .put("k", room.hsSecretB64)
            .put("u", room.hsPublicB64)
            .toString()
        val token = Base64.encodeToString(
            json.toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP or Base64.URL_SAFE).trimEnd('=')
        return INVITE_MARKER + "\n" + token.chunked(64).joinToString("\n")
    }

    sealed class InviteResult {
        data class Ok(val room: PrivateRoom) : InviteResult()
        data class Bad(val message: String) : InviteResult()
    }

    fun decodeInvite(raw: String?): InviteResult {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty())
            return InviteResult.Bad("Paste an invite first.")
        val markerAt = text.indexOf(INVITE_MARKER)
        if (markerAt < 0) return InviteResult.Bad(
            "That is not a MeshChat private-room invite. " +
                "It should start with $INVITE_MARKER.")
        val after = text.substring(markerAt + INVITE_MARKER.length)
        val token = StringBuilder()
        for (c in after) {
            when {
                c.isWhitespace() -> Unit
                c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' ||
                    c == '-' || c == '_' || c == '=' -> token.append(c)
                else -> break
            }
        }
        if (token.isEmpty())
            return InviteResult.Bad("The invite is incomplete.")
        val jsonText = try {
            val bytes = Base64.decode(
                token.toString(), Base64.NO_WRAP or Base64.URL_SAFE)
            String(bytes, Charsets.UTF_8)
        } catch (_: Exception) {
            return InviteResult.Bad(
                "The invite looks damaged. Copy the whole invite " +
                    "and try again.")
        }
        return try {
            val json = JSONObject(jsonText)
            if (json.optInt("v", -1) != 1) {
                return InviteResult.Bad(
                    "This invite is from a newer MeshChat. " +
                        "Update the app, then try again.")
            }
            val room = PrivateRoom(
                id = json.optString("i").trim().lowercase(),
                displayName = cleanDisplayName(json.optString("n"))
                    ?: return InviteResult.Bad("The invite has no room name."),
                onion = json.optString("o").trim().lowercase(),
                passphrase = json.optString("p").trim(),
                saltB64 = json.optString("s").trim(),
                hsSecretB64 = json.optString("k").trim(),
                hsPublicB64 = json.optString("u").trim(),
                createdByMe = false,
                createdAtMs = System.currentTimeMillis()
            )
            val problem = validate(room)
            if (problem != null) InviteResult.Bad(
                "The invite is incomplete or damaged ($problem).")
            else InviteResult.Ok(room)
        } catch (_: Exception) {
            InviteResult.Bad(
                "The invite looks damaged. Copy the whole invite " +
                    "and try again.")
        }
    }

    fun qrBitmap(invite: String, sizePx: Int = 900): Bitmap? {
        return try {
            val hints = mapOf(
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to 1,
                EncodeHintType.CHARACTER_SET to "UTF-8"
            )
            val matrix = MultiFormatWriter().encode(
                invite, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val bmp = Bitmap.createBitmap(
                matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
            for (y in 0 until matrix.height) {
                for (x in 0 until matrix.width) {
                    bmp.setPixel(x, y,
                        if (matrix[x, y]) Color.BLACK else Color.WHITE)
                }
            }
            bmp
        } catch (_: Exception) { null }
    }

    /** Invite dialog shared by the join screen and the drawer.
     *  The warning is deliberately blunt: the invite is the key
     *  to the room, including hosting it. */
    fun showInviteDialog(
        activity: Activity,
        room: PrivateRoom,
        connectLabel: String? = null,
        onConnect: (() -> Unit)? = null
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val invite = encodeInvite(room)
        val pad = (20 * activity.resources.displayMetrics.density).toInt()
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        box.addView(TextView(activity).apply {
            text = "Anyone with this invite can join \"${room.displayName}\", " +
                "read its messages, and take over hosting if the host " +
                "goes offline. Only send it to people you trust. " +
                "Anyone without it cannot find or read the room."
            textSize = 14f
        })
        val qr = qrBitmap(invite)
        if (qr != null) {
            box.addView(ImageView(activity).apply {
                setImageBitmap(qr)
                adjustViewBounds = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT)
            })
        } else {
            box.addView(TextView(activity).apply {
                text = "This invite is too large for one QR code. " +
                    "Copy the text below instead."
                textSize = 14f
            })
        }
        box.addView(Button(activity).apply {
            text = "Copy invite"
            setOnClickListener {
                try {
                    val cm = activity.getSystemService(
                        Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(
                        ClipData.newPlainText("MeshChat private room invite", invite))
                    Toast.makeText(activity, "Invite copied",
                        Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(activity, "Could not copy invite",
                        Toast.LENGTH_SHORT).show()
                }
            }
        })
        box.addView(TextView(activity).apply {
            text = invite
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(0, pad / 2, 0, pad / 2)
        })
        val scroll = ScrollView(activity).apply { addView(box) }
        val builder = AlertDialog.Builder(activity)
            .setTitle("Invite to ${room.displayName}")
            .setView(scroll)
            .setNegativeButton("Close", null)
        if (onConnect != null) {
            builder.setPositiveButton(connectLabel ?: "Connect") { _, _ ->
                onConnect()
            }
        } else {
            builder.setPositiveButton("Done", null)
        }
        builder.show()
    }

    fun displayNameForGroup(ctx: Context, groupId: String?): String {
        if (groupId.isNullOrEmpty() || groupId == AppConfig.PUBLIC_GROUP)
            return "Public room"
        val room = PrivateRoomStore(ctx).getByGroupId(groupId)
        return room?.displayName ?: "Private room"
    }

    fun currentRoom(ctx: Context): PrivateRoom? {
        val group = GroupRegistry(ctx).getActiveGroup()
        return PrivateRoomStore(ctx).getByGroupId(group)
    }

    /**
     * Make [room] the active room and prepare its per-room
     * session. Returns null when the hidden-service identity
     * cannot be installed — connecting then would publish the
     * wrong onion and split the room, so the caller must stop.
     *
     * [hostPreferred] is only for a first connect (creator hosts,
     * invite joiner joins as client). Pass null for a saved room
     * so its previous host/backup role is kept.
     */
    fun prepareSession(
        ctx: Context,
        room: PrivateRoom,
        ghostNumber: String,
        hostPreferred: Boolean?
    ): SessionStore? {
        val appCtx = ctx.applicationContext
        if (validate(room) != null) return null
        val installed = TorManager.get(appCtx).installHsIdentity(
            room.groupId, room.onion, room.hsSecretB64,
            room.hsPublicB64, "private-room")
        if (!installed) return null

        val registry = GroupRegistry(appCtx)
        registry.addGroup(room.groupId)
        registry.setActiveGroup(room.groupId)

        val session = SessionStore(appCtx, room.groupId)
        val firstUse = session.getGroupName() != room.groupId
        if (firstUse) copySettingsFromPublic(appCtx, session)
        val secretChanged =
            session.getGroupPassphrase() != room.passphrase ||
                session.getGroupSalt() != room.saltB64
        session.setGroupName(room.groupId)
        if (!session.setGroupPassphrase(room.passphrase)) return null
        session.setGroupSalt(room.saltB64)
        if (secretChanged) {
            session.setGroupKey("")
            session.setKdfVersion(AppConfig.KDF_VERSION)
        }
        val ghost = Ghost.normalizeNumber(ghostNumber)
            ?: session.getName()
        val host = if (firstUse || hostPreferred != null) {
            hostPreferred ?: false
        } else session.isHost()
        val backup = !host &&
            TorManager.get(appCtx).hasExistingHsIdentity(room.groupId)
        session.setGroupEstablished(true)
        session.setAutoConnect(true)
        session.save(ghost, if (host) "" else room.onion, host, backup)
        return session
    }

    /** First use of a private room inherits the phone-wide-feeling
     *  settings from the public room, so screenshot blocking and
     *  cover traffic do not silently reset when switching. After
     *  that, settings are per-room like the rest of the session. */
    private fun copySettingsFromPublic(ctx: Context, into: SessionStore) {
        try {
            val pub = SessionStore(ctx, AppConfig.PUBLIC_GROUP)
            into.setScreenshotBlockEnabled(pub.isScreenshotBlockEnabled())
            into.setCoverTrafficEnabled(pub.isCoverTrafficEnabled())
            into.setCitySharingEnabled(pub.isCitySharingEnabled())
            into.setBackupEnabled(pub.isBackupEnabled())
            into.setSoundEnabled(pub.isSoundEnabled())
            into.setQuietEnabled(pub.isQuietEnabled())
            into.setQuietStart(pub.getQuietStart())
            into.setQuietEnd(pub.getQuietEnd())
            into.setMessageTtlMs(pub.getMessageTtlMs())
        } catch (_: Exception) {}
    }

    /** Delete this phone's copy of a room: saved record, per-room
     *  session (keys, sender/identity state, settings) and the
     *  hidden-service identity on disk. Other members keep the
     *  room; this does not delete it for them. */
    fun deleteRoom(ctx: Context, room: PrivateRoom): Boolean {
        val appCtx = ctx.applicationContext
        try {
            if (GroupRegistry(appCtx).getActiveGroup() == room.groupId) {
                MeshService.instance?.stopAll(cancelAlarms = true)
                appCtx.stopService(Intent(appCtx, MeshService::class.java))
                TorManager.get(appCtx).stop()
            }
        } catch (_: Exception) {}
        var ok = PrivateRoomStore(appCtx).delete(room.id)
        try {
            SessionStore(appCtx, room.groupId).clearSession()
            val prefsDir = File(appCtx.applicationInfo.dataDir, "shared_prefs")
            val base = "bitzlink_session_" +
                GroupRegistry.sanitize(room.groupId)
            File(prefsDir, "$base.xml").delete()
            File(prefsDir, "$base.xml.bak").delete()
        } catch (_: Exception) { ok = false }
        try {
            if (!TorManager.get(appCtx).deleteHsIdentity(room.groupId))
                ok = false
        } catch (_: Exception) { ok = false }
        try {
            val registry = GroupRegistry(appCtx)
            registry.removeGroup(room.groupId)
            if (registry.getActiveGroup() == room.groupId) {
                registry.addGroup(AppConfig.PUBLIC_GROUP)
                registry.setActiveGroup(AppConfig.PUBLIC_GROUP)
            }
        } catch (_: Exception) { ok = false }
        return ok
    }
}

class PrivateRoomStore(ctx: Context) {
    private val appCtx = ctx.applicationContext
    private val prefs = appCtx.getSharedPreferences(
        PREFS, Context.MODE_PRIVATE)
    private val keyStore = KeyStoreHelper(appCtx)

    fun list(): List<PrivateRoom> {
        val stored = prefs.getString(KEY_ROOMS, "") ?: ""
        if (stored.isEmpty()) return emptyList()
        val plain = keyStore.decrypt(stored)
        if (plain.isEmpty()) return emptyList()
        return try {
            val arr = JSONArray(plain)
            val out = ArrayList<PrivateRoom>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val room = PrivateRoom(
                    id = o.optString("id"),
                    displayName = o.optString("name"),
                    onion = o.optString("onion"),
                    passphrase = o.optString("passphrase"),
                    saltB64 = o.optString("salt"),
                    hsSecretB64 = o.optString("hsSecret"),
                    hsPublicB64 = o.optString("hsPublic"),
                    createdByMe = o.optBoolean("createdByMe"),
                    createdAtMs = o.optLong("createdAtMs")
                )
                if (PrivateRooms.validate(room) == null) out.add(room)
            }
            out.sortedBy { it.displayName.lowercase() }
        } catch (_: Exception) { emptyList() }
    }

    fun getById(id: String?): PrivateRoom? =
        if (id.isNullOrEmpty()) null else list().firstOrNull { it.id == id }

    fun getByGroupId(groupId: String?): PrivateRoom? =
        getById(PrivateRooms.roomIdFromGroup(groupId))

    fun upsert(room: PrivateRoom): Boolean {
        if (PrivateRooms.validate(room) != null) return false
        val rooms = list().filter {
            it.id != room.id && it.onion != room.onion
        }.toMutableList()
        rooms.add(room)
        return saveAll(rooms)
    }

    fun delete(id: String): Boolean =
        saveAll(list().filter { it.id != id })

    fun clearAll() {
        prefs.edit().clear().commit()
    }

    private fun saveAll(rooms: List<PrivateRoom>): Boolean {
        if (rooms.isEmpty()) {
            return prefs.edit().remove(KEY_ROOMS).commit()
        }
        val arr = JSONArray()
        for (room in rooms) {
            arr.put(JSONObject()
                .put("id", room.id)
                .put("name", room.displayName)
                .put("onion", room.onion)
                .put("passphrase", room.passphrase)
                .put("salt", room.saltB64)
                .put("hsSecret", room.hsSecretB64)
                .put("hsPublic", room.hsPublicB64)
                .put("createdByMe", room.createdByMe)
                .put("createdAtMs", room.createdAtMs))
        }
        val wrapped = keyStore.encrypt(arr.toString()) ?: return false
        return prefs.edit().putString(KEY_ROOMS, wrapped).commit()
    }

    companion object {
        private const val PREFS = "bitzlink_private_rooms"
        private const val KEY_ROOMS = "rooms_enc"
    }
}
