package com.lulabs.consolu.ui.edit

/**
 * Consolu 1.2.26 C61-B (fix89 BUG-B, phone report 1.2.25): after Android ended the process, a restored editor tab's
 * session is gone, so its label fell back to the raw host id (「The session to 7317e2f2-… ended」). The label is now the
 * live session's host name, else the saved host's name, else a plain word ("the server" / 「伺服器」) — never an id.
 * Pure Kotlin (no android imports; JVM-tested by tools/fix89_test.sh).
 */
object HostLabels {
    private val UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    /** [s] is an id, not a name: Consolu's own host id, or anything shaped like a UUID. */
    fun looksLikeId(s: String, hostId: String): Boolean {
        val t = s.trim()
        return t == hostId.trim() || UUID.matches(t)
    }

    /** The first of [sessionName] (live session) / [savedName] (Hosts store) that is a real name; else [fallback]. */
    fun pick(sessionName: String?, savedName: String?, hostId: String, fallback: String): String {
        for (n in listOf(sessionName, savedName)) {
            val t = n?.trim()
            if (!t.isNullOrEmpty() && !looksLikeId(t, hostId)) return t
        }
        return fallback
    }

    /**
     * BUG-B part 2: an ended tab (its session gone or ENDED) whose host has a CONNECTED session again moves onto it —
     * once per returned session id ([triedFor] = the last id tried for this tab), the same path its Reconnect takes.
     */
    fun adoptWanted(tabEnded: Boolean, closed: Boolean, tabSessionId: String, liveSessionId: String?, liveConnected: Boolean,
                    triedFor: String?): Boolean =
        tabEnded && !closed && liveSessionId != null && liveConnected && liveSessionId != tabSessionId && liveSessionId != triedFor
}
