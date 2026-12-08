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
    const val LIVE_START = "LIVE_START"
    const val LIVE_END = "LIVE_END"
    const val LIVE_JOIN = "LIVE_JOIN"
    const val LIVE_VIEWERS = "LIVE_VIEWERS"
    const val VIDEO_START = "VIDEO_START"
    const val VIDEO_END = "VIDEO_END"
    const val VOICE = "VOICE"
    // Ghost numbers (0.5.3): the host rejects a HELLO whose number
    // is already live on another connection.
    const val NAME_TAKEN = "NAME_TAKEN"
    // Live video love + comments (0.5.3): live only, never stored.
    const val VIDEO_LOVE = "VIDEO_LOVE"
    const val VIDEO_COMMENT = "VIDEO_COMMENT"

    const val T_TEXT = "MSG"
    const val T_PHOTO = "PHOTO"
    const val T_REACT = "REACT"
    const val T_POST = "POST"
    const val T_COMMENT = "COMMENT"
    const val T_UNREACT = "UNREACT"

    // HELLO proof plaintext: "HELLO-PROOF\u0001<name>", encrypted with
    // the group key. A client must prove it knows the group key before
    // the server hands out the group key / history.

    private const val SEP = "\u0001"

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
}