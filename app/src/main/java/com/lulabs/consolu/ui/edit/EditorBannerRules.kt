package com.lulabs.consolu.ui.edit

/**
 * 1.2.18 C52-B: the editor banner's choice (EditorActivity.renderChrome), lifted out of the screen so the exact branch
 * order — and the three buttons fix77 brought back that the test server can't reproduce (Reconnect while the page isn't
 * ready, Try again on a FAILED connection, Terminal here on a no-sudo write block) — is pinned on the JVM (Fix80Test
 * `banner`). Pure JVM (no android.*). The screen maps its state in ([conn] from FilesHub.Phase) and each [Pick] back to
 * one showBanner call with a NAMED onAction (fix77).
 *
 * rev-vc64 NIT-3: a FAILED connection while the opened file shows its open error (failState, which has its own Try again)
 * gave two Try again buttons. The banner then keeps the reason but drops its button ([Pick.FAILED_NO_BUTTON]), and the
 * failure page's Try again also retries the connection when it has FAILED (EditorActivity.failState).
 */
object EditorBannerRules {
    /** The tab's connection as the banner sees it (null connection = [NONE]). */
    enum class Conn { NONE, LOST, ENDED, FAILED, OTHER }

    enum class Pick(val buttons: List<Btn>) {
        NONE(emptyList()),
        LOST(emptyList()),
        /** Ended, page ready: Reconnect (primary) + Copy all. */
        ENDED(listOf(Btn.RECONNECT, Btn.COPY_ALL)),
        /** Ended before the page was ready (no text to copy yet): Reconnect alone (fix77: was hidden by a trailing lambda). */
        ENDED_NOT_READY(listOf(Btn.RECONNECT)),
        /** Connection FAILED: the reason + Try again (FilesHub.retry; fix77: was hidden). */
        FAILED(listOf(Btn.RETRY)),
        /** NIT-3: FAILED while the failure page (with its own Try again) is up: the reason only. */
        FAILED_NO_BUTTON(emptyList()),
        DRIFT(listOf(Btn.DRIFT)),
        DRAFT(listOf(Btn.DRAFT)),
        LOSSY(emptyList()),
        /** Can't write and no passwordless sudo: Terminal here (fix77: was hidden). */
        WRITE_BLOCK(listOf(Btn.TERMINAL_HERE)),
    }

    /** DRIFT / DRAFT buttons depend on their own sub-state (ServerDrift.actions, DraftBanner) and stay in the screen. */
    enum class Btn { RECONNECT, COPY_ALL, RETRY, TERMINAL_HERE, DRIFT, DRAFT }

    class In(
        val opened: Boolean,
        val conn: Conn,
        val inited: Boolean,
        val editable: Boolean,
        val editing: Boolean,
        val drift: Boolean,
        val draft: Boolean,
        val lossy: Boolean,
        val writeBlock: Boolean,
        val openError: Boolean,
    )

    /** Same order as before 1.2.18: connection first, then drift, kept draft, lossy text, the D-11 write block. */
    fun pick(i: In): Pick = when {
        i.opened && i.conn == Conn.LOST -> Pick.LOST
        i.opened && (i.conn == Conn.ENDED || i.conn == Conn.NONE) -> if (i.inited) Pick.ENDED else Pick.ENDED_NOT_READY
        i.opened && i.conn == Conn.FAILED -> if (i.openError) Pick.FAILED_NO_BUTTON else Pick.FAILED
        i.opened && i.editable && i.inited && i.drift -> Pick.DRIFT
        i.opened && i.editable && i.inited && i.draft -> Pick.DRAFT
        i.opened && i.lossy -> Pick.LOSSY
        i.opened && i.editable && !i.editing && i.writeBlock -> Pick.WRITE_BLOCK
        else -> Pick.NONE
    }
}
