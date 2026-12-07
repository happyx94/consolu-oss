package com.lulabs.consolu.ui.edit.drafts

// drafts03: two small editor decisions from review-r3, pure so they are JVM-tested (test/jvm/editux03/DraftFlowTest.kt).
// They sit with the drafts (lane-owned folder); EditorActivity calls them.

object EditorChecks {
    // ------------------------------------------------------------------------------------------------ NIT-5
    /**
     * roguard03's page-generated read-only messages (editor-src/src/main.js; the same pattern as tools/editor_test.py
     * RO_MSG, count bounded). Only an exact match is logged; anything else from the page logs its code only, so a page
     * change can't put file content into logcat through this line.
     */
    private val RO_MSG = Regex("^(edit dropped: read-only \\(\\d{1,9} dropped\\)|insert ignored: read-only|replace ignored: read-only)$")

    /** The message to log for a page error, or null = log the code only. */
    fun roLogMessage(code: String, message: String): String? =
        if (code == "read_only" && message.length <= 64 && RO_MSG.matches(message)) message else null

    // ------------------------------------------------------------------------------------------------ NIT-6
    /**
     * Where a host's connection lands. [machine]: "direct:<hostname lower-case>:<port>", or "access:<access hostname
     * lower-case>" for Cloudflare Access (the tunnel picks the server; the hostname and port are informational).
     * [user] "" = asked at connect time.
     */
    data class Target(val machine: String, val user: String)

    fun direct(hostname: String, port: Int, user: String) = Target("direct:${hostname.trim().lowercase().trimEnd('.')}:$port", user.trim())
    fun access(accessHostname: String, user: String) = Target("access:${accessHostname.trim().lowercase().trimEnd('.')}", user.trim())

    /** Same server (and the same login when both name one). */
    fun sameTarget(a: Target, b: Target): Boolean =
        a.machine == b.machine && (a.user.isEmpty() || b.user.isEmpty() || a.user == b.user)

    enum class Reconnect {
        /** Open a session with the saved host (its latest settings). */
        STORED,
        /** Open a session with the ended session's copy of the host (the saved one has no user name, or is gone). */
        SESSION_COPY,
        /** Can't reconnect from the editor: no usable host (ed_reconnect_hosts). */
        REFUSE,
        /** The saved host now points to another server than the one the text came from (ed_reconnect_moved). */
        MOVED,
    }

    /**
     * UX S11 Reconnect with an open file: the session it lands on must reach the server the editor's text came from
     * ([origin], recorded when the file was opened; else the ended session's copy). Refused (MOVED) when the saved host
     * now points elsewhere, whichever copy is used: SessionRegistry.open() reuses any live session of the host's id, and
     * each connect attempt re-reads the SAVED host (runAttemptInner), so a session copy would land there too.
     * [fileOpen] false = the pre-drafts03 choice (saved host with a user name, else the session copy).
     */
    fun reconnectChoice(fileOpen: Boolean, stored: Target?, sessionCopy: Target?, origin: Target?): Reconnect {
        fun usable(t: Target?) = t != null && t.user.isNotEmpty()
        if (!fileOpen) return when {
            usable(stored) -> Reconnect.STORED
            usable(sessionCopy) -> Reconnect.SESSION_COPY
            else -> Reconnect.REFUSE
        }
        val ref = origin ?: sessionCopy ?: return Reconnect.REFUSE
        if (stored != null && !sameTarget(stored, ref)) return Reconnect.MOVED
        if (usable(stored)) return Reconnect.STORED
        if (sessionCopy != null && usable(sessionCopy) && sameTarget(sessionCopy, ref)) return Reconnect.SESSION_COPY
        return Reconnect.REFUSE
    }

    // ------------------------------------------------------------------------------------------------ 1.0 fix44 SEC42-3
    /**
     * review-sec-vc42 SEC42-3: an open tab's text came from [origin] (its TabSet endpoint, UiState.originEp); its session
     * now runs on [live] (TabSetStore.liveEndpoint — the registry's reconnect re-reads the saved host, which may have been
     * re-pointed). Moved = both known and different: the editor then neither re-attaches nor saves (ed_reconnect_moved).
     * Unknown on either side is not "moved" (nothing to compare; the save-time conflict check still runs).
     */
    fun endpointMoved(origin: String?, live: String?): Boolean = origin != null && live != null && origin != live
}
