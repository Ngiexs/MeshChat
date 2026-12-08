package com.bitzlink

import java.util.Collections
import java.util.LinkedHashSet
import java.util.LinkedList

class Replica {
    private val messages = Collections.synchronizedList(LinkedList<String>())
    private val seenIds  = Collections.synchronizedSet(LinkedHashSet<String>())

    fun append(line: String) {
        if (line.isEmpty()) return
        synchronized(messages) {
            messages.add(line)
            while (messages.size > MAX_LINES) messages.removeFirst()
        }
    }

    @Deprecated("Use append", ReplaceWith("append(line)"))
    fun add(line: String) = append(line)

    fun contains(line: String): Boolean =
        synchronized(messages) { messages.contains(line) }

    fun seen(msgId: String?): Boolean {
        if (msgId.isNullOrEmpty()) return false
        synchronized(seenIds) {
            if (seenIds.contains(msgId)) return true
            markSeenLocked(msgId)
            return false
        }
    }

    /** Peek without marking: use this before decrypt, so a message
     *  that fails to decrypt is not permanently marked seen. */
    fun hasSeen(msgId: String?): Boolean {
        if (msgId.isNullOrEmpty()) return false
        synchronized(seenIds) { return seenIds.contains(msgId) }
    }

    /** Mark seen only after the message was successfully handled. */
    fun markSeen(msgId: String?) {
        if (msgId.isNullOrEmpty()) return
        synchronized(seenIds) { markSeenLocked(msgId) }
    }

    private fun markSeenLocked(msgId: String) {
        seenIds.add(msgId)
        while (seenIds.size > MAX_SEEN) {
            val it = seenIds.iterator()
            if (it.hasNext()) { it.next(); it.remove() }
        }
    }

    fun snapshot(): List<String> = synchronized(messages) { ArrayList(messages) }

    fun removeById(msgId: String) {
        // Match the packed ID field exactly: the old substring match
        // deleted any line containing the id (e.g. id "12" also
        // removed lines with "12" in another id, a timestamp or text).
        synchronized(messages) {
            val it = messages.iterator()
            while (it.hasNext()) {
                val line = it.next()
                val p = try { Protocol.unpack(line) } catch (_: Exception) { null }
                val id = when {
                    p == null -> null
                    p.size >= 3 && (p[0] == Protocol.MSG || p[0] == Protocol.DM) -> p[1]
                    else -> null
                }
                if (id != null && id == msgId) it.remove()
            }
        }
    }

    fun clear() {
        synchronized(messages) { messages.clear() }
        synchronized(seenIds) { seenIds.clear() }
    }

    companion object {
        private const val MAX_LINES = 2000
        private const val MAX_SEEN = 4000
    }
}