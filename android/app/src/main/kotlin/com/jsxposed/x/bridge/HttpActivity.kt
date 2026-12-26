package com.jsxposed.x.bridge

import java.util.UUID

/** Activity only, not authorization. Never retain tokens or request bodies. */
class HttpActivity(
    private val clock: () -> Long,
    private val changed: (Int) -> Unit,
) {
    private companion object { const val TTL_MS = 120_000L }
    private data class Entry(val peer: String, val time: Long)
    private val entries = LinkedHashMap<String, Entry>()
    private var closed = false
    private var reported = 0

    @Synchronized
    fun touch(initialize: Boolean, sessionId: String?, peer: String): String? {
        if (closed) return null
        val now = clock()
        prune(now)
        // Independent sessions can share an FRP address. Anonymous requests
        // approximate activity by renewing the latest matching peer.
        val fallback = "peer:$peer"
        val key = when {
            initialize -> {
                entries.remove(fallback)
                UUID.randomUUID().toString()
            }
            !sessionId.isNullOrBlank() && sessionId.length <= 128 -> sessionId
            else -> entries.entries.lastOrNull { it.value.peer == peer }?.key ?: fallback
        }
        entries.remove(key)
        entries[key] = Entry(peer, now)
        if (entries.size > 256) entries.remove(entries.keys.first())
        publish()
        return if (initialize) key else null
    }

    @Synchronized
    fun end(id: String) {
        entries.remove(id)
        publish()
    }

    // Renewals only move deadlines later; an earlier callback can safely recheck.
    @Synchronized
    fun nextDelay(): Long? {
        val oldest = entries.values.firstOrNull() ?: return null
        return (TTL_MS - (clock() - oldest.time)).coerceAtLeast(1L)
    }

    @Synchronized
    fun expire() {
        prune(clock())
        publish()
    }

    @Synchronized
    fun close() {
        closed = true
        entries.clear()
        publish()
    }

    private fun prune(now: Long) {
        val iterator = entries.values.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().time < TTL_MS) break
            iterator.remove()
        }
    }

    private fun publish() {
        if (reported == entries.size) return
        reported = entries.size
        changed(reported)
    }
}
