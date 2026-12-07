package com.lulabs.consolu.ui.files

/**
 * 1.2.19 C53-B (phone F1, 1.2.18): FilesHub's open generation rule, pure (no android.*). An SFTP / root open or root probe
 * that started at generation [started] is stale once the Conn's generation moved on ([now]): a reconnect, a drop or the
 * end came after it started, so its answer belongs to an older connection. Pinned by tools/fix81_test.sh.
 */
object FilesOpenGen {
    fun stale(started: Int, now: Int): Boolean = started != now

    /**
     * 1.2.19 C53-B2 (rev-vc66 NIT-1): the quiet re-open FilesHub.clientClosed schedules 400 ms after the sftp-server ended
     * runs only if nothing newer happened: the generation it was scheduled at is still current and no open client is held
     * (a re-attach's own open may have finished first).
     */
    fun quietReopenDue(scheduled: Int, now: Int, clientOpen: Boolean): Boolean = !stale(scheduled, now) && !clientOpen

    /**
     * 1.2.20 C54-B (rev-vc66b NIT-2): the quiet re-open's back-off cap. Before, every successful open reset the count, so an
     * sftp-server that exits right after each start was re-opened every ~400 ms for as long as SSH stayed up. Now the count
     * clears only when the client that just closed had stayed open at least [STABLE_MS]; after [MAX_QUIET_REOPENS] quiet
     * re-opens of short-lived clients the Conn goes FAILED (Files shows the reason + Try again, which resets the count, as a
     * reconnect does).
     */
    const val STABLE_MS = 30_000L
    const val MAX_QUIET_REOPENS = 2

    /** The count after a client closed that had been open [openForMs] (negative / huge = clock oddities: treated as stable). */
    fun triesAfterClose(tries: Int, openForMs: Long): Int = if (openForMs < 0 || openForMs >= STABLE_MS) 0 else tries

    fun quietReopenAllowed(tries: Int): Boolean = tries < MAX_QUIET_REOPENS

    /**
     * 1.2.21 C55-B (BUG-1): FilesHub.clientClosed waits this long before judging a close (it was the quiet re-open's delay).
     * The registry flips a dropped session to RECONNECTING only after it recorded the drop, so the SFTP channel's end can
     * reach the hub while the session still reads CONNECTED; by now the drop has bumped the generation or moved the state.
     */
    const val CLOSE_SETTLE_MS = 400L

    enum class CloseVerdict { IGNORE, LOST, REOPEN_UNCOUNTED, REOPEN, FAILED }

    /**
     * 1.2.21 C55-B (BUG-1): what a settled SFTP close means. [stale] = a lost / reopen / end came meanwhile (a drop: never
     * counted); [ended]; [clientHeld] = an open client or an open in flight already owns the channel; [connected] = the
     * session is CONNECTED now; [sameEpoch] = still on the connection the closed client was opened on; [triesAfter] = the
     * cap count after this close ([triesAfterClose]). Only a close on the same, still-CONNECTED connection is counted.
     */
    fun closeVerdict(stale: Boolean, ended: Boolean, clientHeld: Boolean, connected: Boolean, sameEpoch: Boolean, triesAfter: Int): CloseVerdict = when {
        stale || ended || clientHeld -> CloseVerdict.IGNORE
        !connected -> CloseVerdict.LOST
        !sameEpoch -> CloseVerdict.REOPEN_UNCOUNTED
        !quietReopenAllowed(triesAfter) -> CloseVerdict.FAILED
        else -> CloseVerdict.REOPEN
    }

    enum class RootEnter { GO, PROBE, WAIT_OPEN, UNAVAILABLE, FAILED }

    /**
     * 1.2.21 C55-B (rev-vc67 NIT-2): Browse as root asked for (or retried after ROOT_SUPERSEDED). [open] = the Conn is
     * OPEN; [probe] = Conn.rootProbe (null = not known on THIS connection yet — a reconnect resets it). WAIT_OPEN =
     * remember the request until the next OPEN; PROBE = run the probe and decide in its callback ([afterProbe]); never
     * "needs passwordless sudo" while the probe hasn't answered.
     */
    fun rootEnter(open: Boolean, probe: Boolean?): RootEnter = when {
        !open -> RootEnter.WAIT_OPEN
        probe == true -> RootEnter.GO
        probe == null -> RootEnter.PROBE
        else -> RootEnter.UNAVAILABLE
    }

    /** The probe's callback: [ok]; [probeNow] = Conn.rootProbe after it (null = the answer didn't count: dropped / stale). */
    fun afterProbe(ok: Boolean, probeNow: Boolean?): RootEnter = when {
        ok && probeNow != false -> RootEnter.GO
        probeNow == false -> RootEnter.UNAVAILABLE
        else -> RootEnter.WAIT_OPEN
    }

    /**
     * 1.2.22 C56-B (rev-vc68 NIT-2): as [afterProbe], plus [execFailedOpen] = the probe's exec itself failed (no answer:
     * refused exec channel, 10 s timeout) while the Conn stayed OPEN on the same generation — then the request is not
     * parked silently until a later reconnect: FAILED = the screen shows the existing "Couldn't browse as root: …" text.
     */
    fun afterProbe(ok: Boolean, probeNow: Boolean?, execFailedOpen: Boolean): RootEnter {
        val r = afterProbe(ok, probeNow)
        return if (r == RootEnter.WAIT_OPEN && execFailedOpen) RootEnter.FAILED else r
    }

    /**
     * 1.2.22 C56-B (rev-vc68 NIT-2): a remembered Browse-as-root request (asked while not OPEN) lives this long; after that
     * (or when the screen is left) it is dropped instead of switching the screen to root by itself minutes later.
     */
    const val ROOT_PENDING_MS = 45_000L

    /** 1.2.24 C59-B (fix87 item 7): how long the "Browse as root was cancelled" snack stays (was Stage's 3.2 s default). */
    const val ROOT_EXPIRED_SNACK_MS = 8_000L

    /**
     * 1.2.24 C59-B (fix87 item 9c, rev-vc70 NIT-1): after an unanswered probe while the Conn still reads OPEN (the drop not
     * seen by the hub yet), enterRoot re-asked at once — every ~400 ms, the banner flashing 「Checking sudo…」 — until the
     * hub saw the drop. Now at most [ROOT_REASK_MAX] immediate re-asks in a row; then the request is kept for the next OPEN
     * (WAIT_OPEN: pendingRoot, which also expires after ROOT_PENDING_MS). Not OPEN → WAIT_OPEN as before.
     */
    const val ROOT_REASK_MAX = 3

    enum class Reask { NOW, WAIT_OPEN }

    fun reask(open: Boolean, reasksSoFar: Int): Reask = if (open && reasksSoFar < ROOT_REASK_MAX) Reask.NOW else Reask.WAIT_OPEN

    /**
     * 1.2.24 C59-B2 (rev-vc71 NIT-8): the queued request's 60 s expiry shows fl_root_expired when the screen is up and
     * either the Conn isn't OPEN (as before) or the re-ask cap parked it while OPEN ([cappedOpen]) — never silent then.
     */
    fun expirySnack(resumed: Boolean, open: Boolean, cappedOpen: Boolean): Boolean = resumed && (!open || cappedOpen)

    /** The request asked at [askedAt] (elapsedRealtime, < 0 = none) still counts at [now]. */
    fun pendingLive(askedAt: Long, now: Long): Boolean = askedAt >= 0 && now >= askedAt && now - askedAt < ROOT_PENDING_MS

    /**
     * 1.2.22 C56-B (NIT-C, test phone row 6i): the Files ⋮ "Browse as root" row. Before, the row was disabled with "Checking sudo…"
     * whenever the probe hadn't answered — also while reconnecting, when no probe can run, so a request could not be made
     * and an open sheet never changed after the reconnect. Now: [pending] (a request is remembered) → QUEUED ("Will open
     * as root when reconnected", tap = ask again / keep); not OPEN → QUEUE (tap = remember it) unless this connection's
     * last answer was a real no; OPEN → READY (probe yes) / CHECKING (probe running; tap = wait for it) / UNAVAILABLE.
     * Only UNAVAILABLE is disabled. The screen re-renders the row of an open sheet on every Conn change and probe answer.
     */
    enum class RootRow { READY, CHECKING, QUEUE, QUEUED, UNAVAILABLE, NO_ANSWER }

    fun rootRow(open: Boolean, probe: Boolean?, pending: Boolean): RootRow = when {
        probe == false -> RootRow.UNAVAILABLE
        pending -> RootRow.QUEUED
        !open -> RootRow.QUEUE
        probe == true -> RootRow.READY
        else -> RootRow.CHECKING
    }

    fun rootRowEnabled(r: RootRow): Boolean = r != RootRow.UNAVAILABLE

    // ---------------------------------------------------------------- 1.2.23 C57-B (fix86)

    /**
     * 1.2.23 C57-B (scope b, phone report 1.2.22 finding 2): what the root probe's exec result says. Only a command
     * that FINISHED is an answer: [exitCode] = its exit status (null = ended by a signal or the timeout hit first),
     * [timedOut] = the 10 s exec timeout, [yes] = RootProbe.ok on its output. null = the server didn't answer (a hung
     * sudo): never stored as "no", which disabled the row and showed "needs passwordless sudo" (1.2.22).
     */
    fun probeAnswer(exitCode: Int?, timedOut: Boolean, yes: Boolean): Boolean? = when {
        timedOut || exitCode == null -> null
        else -> yes
    }

    /**
     * 1.2.23 C57-B2 (rev-vc70 NIT-1 = rev-vc69 NIT-2 iii, rest): the probe's result waits [CLOSE_SETTLE_MS] before the
     * callers see it — an exec that failed outright ([failed], no output), OR one whose channel closed with no exit code
     * and no timeout (JSch closes a dropping session's channels before it reads disconnected). A drop the registry records
     * meanwhile then reads as the drop (the request is kept), not "the server didn't answer". A timeout (10 s, a hung
     * sudo) is answered at once: that is a real "no answer".
     */
    fun probeSettles(failed: Boolean, exitCode: Int?, timedOut: Boolean): Boolean = failed || (exitCode == null && !timedOut)

    /**
     * 1.2.23 C57-B (scope b): the ⋮ root row, as [rootRow] plus [noAnswer] = the last probe on THIS connection got no
     * answer (timeout / signal). Then the row is NO_ANSWER (enabled, "The server didn't answer the sudo check. Tap to try
     * again."): a tap probes again and a second miss shows the probe-failed text — never the passwordless-sudo text.
     */
    fun rootRow(open: Boolean, probe: Boolean?, pending: Boolean, noAnswer: Boolean): RootRow {
        val r = rootRow(open, probe, pending)
        return if (r == RootRow.CHECKING && noAnswer) RootRow.NO_ANSWER else r
    }

    /**
     * 1.2.23 C57-B (scope f, rev-vc69 NIT-2 iii): the probe's exec failed with no answer and the screen should show the
     * root-failed text — only while the Conn is OPEN on the same generation AND the SSH session is CONNECTED once the
     * failure settled (FilesHub delivers an exec failure [CLOSE_SETTLE_MS] late). A failure caused by a drop the registry
     * hadn't recorded yet then reads !connected → the request is kept (WAIT_OPEN) instead of "Couldn't browse as root".
     */
    fun execFailedOpen(ok: Boolean, probeNow: Boolean?, open: Boolean, stale: Boolean, connected: Boolean): Boolean =
        !ok && probeNow == null && open && !stale && connected

    /**
     * 1.2.23 C57-B (scope d, rev-vc69 NIT-1): a Browse-as-root entry (probe or root open) from the screen is in flight
     * since [enteringAt] (elapsedRealtime, < 0 = none). A tap then only shows the "Checking sudo…" banner again
     * (SHOW_CHECKING) — never a second probe + open. The guard lapses after [ROOT_ENTER_GUARD_MS] in case an answer never
     * comes (a 10 s probe + an open fit well inside it).
     */
    enum class RootTap { ENTER, SHOW_CHECKING }

    const val ROOT_ENTER_GUARD_MS = 30_000L

    fun rootTap(enteringAt: Long, now: Long): RootTap =
        if (enteringAt >= 0 && now >= enteringAt && now - enteringAt < ROOT_ENTER_GUARD_MS) RootTap.SHOW_CHECKING else RootTap.ENTER

    /**
     * 1.2.23 C57-B (scope f, rev-vc69 NIT-2 i): a probe / root open answered after the screen was left (onStop): no switch
     * to root and no new request (the request was dropped on leaving).
     */
    fun rootAnswerApplies(stopped: Boolean, destroyed: Boolean, sameConn: Boolean): Boolean = !stopped && !destroyed && sameConn

    /**
     * 1.2.23 C57-B (scope f, rev-vc69 NIT-2 ii): the next OPEN found a remembered request that is no longer live (the
     * handler's expiry timer doesn't run in deep sleep): APPLY it, or EXPIRED = say so (fl_root_expired) instead of
     * dropping it silently; NONE = no request.
     */
    enum class PendingOnOpen { NONE, APPLY, EXPIRED }

    fun pendingOnOpen(pending: Boolean, asRoot: Boolean, askedAt: Long, now: Long): PendingOnOpen = when {
        !pending || asRoot -> PendingOnOpen.NONE
        pendingLive(askedAt, now) -> PendingOnOpen.APPLY
        else -> PendingOnOpen.EXPIRED
    }

    /**
     * 1.2.23 C57-B (scope a, phone report 1.2.22 finding 1): the reconnect banner's line. While a Browse-as-root
     * request is remembered it says so for as long as it waits (ROOT_QUEUED: "Reconnecting to X… Opens as root when it's
     * back."), so the request is visible beyond the snack (which the test phone never caught in 6 taps).
     */
    enum class LostLine { PLAIN, ROOT_QUEUED }

    fun lostLine(pending: Boolean): LostLine = if (pending) LostLine.ROOT_QUEUED else LostLine.PLAIN

    /** 1.2.23 C57-B (scope a): the queued snack's time on screen (fix41's 8 s; the default 3.2 s was missed). */
    const val ROOT_QUEUED_SNACK_MS = 8000L

    /**
     * 1.2.22 C56-B (NIT-3): the word a settled-but-ignored SFTP close logs (ConsoluConn `files close s=<id> verdict=<w>`).
     * ended = the Conn ended; drop = a lost / reconnect came meanwhile and the session is down or on another connection;
     * stale = the generation moved on the same live connection (Try again / a re-attach's open); held = another client or
     * an open in flight already owns the channel. Words only — never host, user or path.
     */
    fun ignoreWord(stale: Boolean, ended: Boolean, clientHeld: Boolean, connected: Boolean, sameEpoch: Boolean): String = when {
        ended -> "ended"
        stale && (!connected || !sameEpoch) -> "drop"
        stale -> "stale"
        clientHeld -> "held"
        else -> "drop"
    }

    enum class HostDot { OK, ERR, BUSY }

    /**
     * 1.2.21 C55-B (NIT-B): the Files screen's server chip dot for the hub [phase] (FilesHub.Phase name, null = not attached).
     * FAILED is the FILE service giving up (keeps closing, refused channel) — while the SSH session is still CONNECTED
     * the server itself is up, so the chip stays OK instead of the red x that means "server down"; the FAILED card says
     * what failed. ENDED, or FAILED with the session gone, = ERR.
     */
    fun hostDot(phase: String?, sessionConnected: Boolean): HostDot = when (phase) {
        "OPEN" -> HostDot.OK
        "FAILED" -> if (sessionConnected) HostDot.OK else HostDot.ERR
        "ENDED" -> HostDot.ERR
        else -> HostDot.BUSY
    }

    /** 1.2.21 C55-B: [openedEpoch] (the lease epoch an SFTP client was opened on) is still the live connection [nowEpoch]. */
    fun sameConnection(openedEpoch: Int, nowEpoch: Int?): Boolean = nowEpoch != null && openedEpoch >= 0 && openedEpoch == nowEpoch

    /**
     * 1.2.20 C54-B (rev-vc66 NIT-2): FilesHub.openRoot's answer when the root open was superseded by a reconnect / drop /
     * end while it started (its client is closed, nothing changed). Not a failure: callers retry quietly once the
     * connection is OPEN again instead of showing "Couldn't open the root channel: sudo -n". Never shown as text.
     */
    const val ROOT_SUPERSEDED = "\u0000consolu:root-superseded"

    enum class RootAnswer { OK, SUPERSEDED, FAILED }

    /** How a caller reads openRoot's [err] (null = open). */
    fun rootAnswer(err: String?): RootAnswer = when (err) {
        null -> RootAnswer.OK
        ROOT_SUPERSEDED -> RootAnswer.SUPERSEDED
        else -> RootAnswer.FAILED
    }

    /**
     * 1.2.20 C54-B (scope g): which session description explains a failed Reconnect — the registry's [live] one while it
     * still has the session, else the one FilesHub kept when the session ended ([kept]); null when neither is a failure.
     */
    fun <T> reasonSource(live: T?, kept: T?, isFailed: (T) -> Boolean): T? = when {
        live != null -> live.takeIf(isFailed)
        kept != null -> kept.takeIf(isFailed)
        else -> null
    }
}
