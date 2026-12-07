package com.lulabs.consolu.ui.edit

/*
 * fix20-host (drops04 F1, approved by C08 21:36 UTC Nov 13): the editor's file open survives a reconnect. Pure Kotlin (no
 * android.*), JVM-tested in test/jvm/editux03/Fix20Test.kt (case e2.open_during_reconnect).
 *
 * Seen (drops04, 18:50:03 UTC): the file was opened the second the route moved; the open failed with 「連線中斷了」
 * (FsError.CONNECTION_LOST) although the session was usable again 2.3 s later. Now a CONNECTION_LOST open failure, the
 * first time, doesn't show the error (1.2.21: every time, see below): the screen keeps the reconnecting state ([WAIT]) and opens again once the hub is
 * OPEN after having been down ([onHub]); a second CONNECTION_LOST, any other error, or [WINDOW_MS] without a reconnect
 * shows the error as before. Reads only (open / stat / read): saves keep SaveLogic's own rules.
 *
 * "Down first" matters: the hub can still say OPEN for a moment after the channel failed (it learns of the drop on its
 * next write), and an open started then would fail again at once and use up the one retry.
 *
 * fix20-host-r: the other order happens too — the hub notices the drop, reconnects (~1.1 s) and is OPEN on a NEW client
 * before the failed open's answer gets back. No further phase change would come, so waiting would only run out the 15 s:
 * [onFailure] with `reconnected` (the caller saw a different client than the one the open started on) = [Step.RETRY_NOW].
 */
internal class OpenRetry(private val windowMs: Long = WINDOW_MS) {
    enum class Step { WAIT, RETRY_NOW, ERROR }

    /*
     * 1.2.21 C55-B (BUG-1, test phone row 6a): on a server that dropped every connection for 60 s, the open gave up inside the drop
     * window (+17…+42 s) with "Not connected yet" and never opened by itself. Now:
     *  - every connection failure waits (no "one retry" any more): the open goes again on each reconnect, however many
     *    drops come — the caller also counts a start with no usable client ("Not connected") as a connection failure;
     *  - the deadline only ends the wait while the hub is OPEN on the SAME client the open failed on (nothing will come to
     *    wake it); while the hub is down / reopening / FAILED the wait is renewed ([expired] with `down`);
     *  - [RETRY_NOW] (hub already OPEN on a new client) at most [MAX_FAST] times in a row without the hub going down
     *    between, so a client that dies right after every start can't spin; after that it waits for the hub.
     */

    /** A connection-failure wait was used at least once in this open attempt (reset by a success or the user's Try again). */
    var used = false
        private set
    /** Connection failures in this attempt (log counter). */
    var lostCount = 0
        private set
    /** uptime ms when the wait ends (null = not waiting). */
    var retryAtMs: Long? = null
        private set
    private var sawDown = false
    private var fastInRow = 0

    val waiting: Boolean get() = retryAtMs != null

    /**
     * An open failed. [connectionLost] = FsException CONNECTION_LOST or no usable client; [hubOpen] = the hub's phase is
     * OPEN right now; [reconnected] = the hub is already on a different client than the one this open started on.
     * WAIT = keep the reconnecting state until [onHub] says go (or the deadline, see [expired]); RETRY_NOW = open again at
     * once; ERROR = a real error: show it now.
     */
    fun onFailure(connectionLost: Boolean, hubOpen: Boolean, nowMs: Long, reconnected: Boolean = false): Step {
        if (!connectionLost) { retryAtMs = null; return Step.ERROR }
        used = true; lostCount++
        if (hubOpen && reconnected && fastInRow < MAX_FAST) { fastInRow++; retryAtMs = null; sawDown = false; return Step.RETRY_NOW }
        retryAtMs = nowMs + windowMs
        sawDown = !hubOpen
        if (!hubOpen) fastInRow = 0
        return Step.WAIT
    }

    /** The hub's phase changed ([open] = OPEN; [reconnected] = it's on a different client than the failed open's).
     *  true = open the file again now (the wait ends). */
    fun onHub(open: Boolean, reconnected: Boolean = false): Boolean {
        if (retryAtMs == null) return false
        if (!open) { sawDown = true; fastInRow = 0; return false }
        if (!sawDown && !reconnected) return false
        retryAtMs = null
        return true
    }

    /**
     * true once at the deadline: stop waiting and show the error. [down] = the hub isn't OPEN on the client the open
     * failed on (LOST / OPENING / FAILED, or a reconnect is under way): then the wait is renewed instead — the pending
     * open must still go once the session is back.
     */
    fun expired(nowMs: Long, down: Boolean = false): Boolean {
        val at = retryAtMs ?: return false
        if (nowMs < at) return false
        if (down || sawDown) { retryAtMs = nowMs + windowMs; return false }
        retryAtMs = null
        return true
    }

    /** ms left in the wait (0 when none / over) — to re-arm the timer on a screen recreate. */
    fun remainingMs(nowMs: Long): Long = retryAtMs?.let { (it - nowMs).coerceAtLeast(0L) } ?: 0L

    /** A successful open or the user's own Try again: a fresh attempt. */
    fun reset() { used = false; lostCount = 0; retryAtMs = null; sawDown = false; fastInRow = 0 }

    companion object {
        /** drops04: a route move costs ~2.5 s; 15 s covers it with room. Since 1.2.21 it is the re-check period while down. */
        const val WINDOW_MS = 15_000L
        /** 1.2.21 C55-B: RETRY_NOW in a row (hub OPEN on a new client each time, never down between) before waiting instead. */
        const val MAX_FAST = 3

        /**
         * 1.2.21 C55-B (BUG-1): an open's failure is a connection failure (wait + open again) — FsException CONNECTION_LOST
         * ([fsLost]), or any other I/O failure while the open had no usable client ([noClient]: EditSession.engine's "Not
         * connected", a client that ended under it) or the hub moved off the client it started on ([hubMoved]).
         */
        fun connectionFailure(fsLost: Boolean, isFsError: Boolean, isIo: Boolean, noClient: Boolean, hubMoved: Boolean): Boolean =
            fsLost || (isIo && !isFsError && (noClient || hubMoved))
    }
}
