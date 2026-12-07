package com.lulabs.consolu.ui.edit

/**
 * 1.2.19 C53-B (scope e, phone 1.2.18): what the editor banner says after the user tapped Reconnect on an ended session.
 * Before, a sign-in that failed (wrong password, refused key) ended the NEW session within a second or so, and the banner
 * went back to the very same "The session to … ended" text — no sign the tap did anything, no reason. Now, from the tap:
 * "Reconnecting to …" at once (busy) until the new connection opens; if it ends instead, "Couldn't reconnect to …: <the
 * reason>" with Reconnect + Copy all again. Opening (or the next tap) clears it. Pure (no android.*); pinned by fix81.
 */
object ReconnectFeedback {
    enum class Show { NONE, BUSY, FAILED }

    /**
     * [asked] = this tab's Reconnect was tapped and its new session is the tab's session now; [open] = the tab's files
     * connection is OPEN; [conn] = EditorBannerRules' view of the connection. A FAILED files connection keeps its own banner
     * (its server text + Try again), so this says nothing then.
     */
    fun show(asked: Boolean, open: Boolean, conn: EditorBannerRules.Conn): Show = when {
        !asked || open -> Show.NONE
        conn == EditorBannerRules.Conn.ENDED || conn == EditorBannerRules.Conn.NONE -> Show.FAILED
        conn == EditorBannerRules.Conn.FAILED -> Show.NONE
        else -> Show.BUSY // LOST (connecting / reconnecting) or OTHER (the files channel opening)
    }

    /** The feedback replaces only the connection banners (never a drift / draft / lossy / write-block one). */
    fun replaces(pick: EditorBannerRules.Pick): Boolean = pick == EditorBannerRules.Pick.NONE || pick == EditorBannerRules.Pick.LOST ||
        pick == EditorBannerRules.Pick.ENDED || pick == EditorBannerRules.Pick.ENDED_NOT_READY

    /** Once open, the ask is done (a later drop shows the normal banners again). */
    fun keepAsked(asked: Boolean, open: Boolean): Boolean = asked && !open
}
