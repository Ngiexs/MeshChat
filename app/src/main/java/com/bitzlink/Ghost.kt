package com.bitzlink

/** Ghost numbers (0.5.3): no real names anywhere.
 *
 *  Identity is exactly 2 digits, 00–99 — 100 numbers in total.
 *  "100" is not a number here (3 digits). The stored
 *  SessionStore name IS the digits ("73"). Nothing in the UI ever
 *  shows a real name: [display] turns a ghost number into "#73"
 *  and any other / legacy name into "#??", so an old name like
 *  "dkb" can never leak onto the screen. */
object Ghost {

    /** True only for exactly 2 digits, e.g. "73". */
    fun isGhostNumber(name: String?): Boolean {
        if (name == null) return false
        if (name.length != 2) return false
        return name.all { it.isDigit() }
    }

    /** Keep digits only; 1-2 digits, padded to 2 ("7" -> "07").
     *  Null for anything else (empty, letters only, 3+ digits). */
    fun normalizeNumber(raw: String?): String? {
        if (raw == null) return null
        val digits = raw.filter { it.isDigit() }
        if (digits.isEmpty() || digits.length > 2) return null
        return if (digits.length == 1) "0$digits" else digits
    }

    /** What the UI shows for a name: "#73" for a ghost number,
     *  "#??" for anything else — never a real name. */
    fun display(name: String?): String =
        if (isGhostNumber(name)) "#$name" else "#??"
}
