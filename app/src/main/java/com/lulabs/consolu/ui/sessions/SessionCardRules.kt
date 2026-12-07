package com.lulabs.consolu.ui.sessions

/**
 * Consolu 1.0 lane fix41 (dev-emu-vc39b A1-18, MUST: a failed session card outlived its deleted host; a tap on it silently
 * reconnected to the deleted host's address, and only a hidden left swipe removed it). Pure rules, no android.* (JVM-tested
 * in test/jvm/fix41):
 *  - [hostGone]: a session's host is gone when it isn't a quick connect (never saved, LastResults' same "quick-" test) and
 *    the hosts store no longer has its id;
 *  - [tap]: a card whose host is gone never connects — a failed one is removed (with a snack saying why), a live one only
 *    opens what is already there (the delete's Undo window ends it, see [toEnd]);
 *  - [buttons]: failed cards get a visible, labelled ✕ next to ↻ (removal is no longer swipe-only);
 *  - [toEnd]: deleting a host ends its failed / ended sessions at once (nothing to restore — Undo brings the host back, and
 *    a new connect is one tap) and its live ones when the Undo window ends unused.
 * 1.0 fix43:
 *  - SEC41-1: [hostGone]'s quick-connect test is the caller's (HostGoneGuard.isQuick: a host made by quick connect, never
 *    saved); a saved host whose id starts with "quick-" is gone like any other once it leaves the store. The default keeps
 *    the old prefix test for callers without the guard;
 *  - UX41-1: [remove] — the ✕ and a swipe on a failed card whose host is gone remove it the same way its tap does
 *    (REMOVE_GONE: the "…was deleted" snack), never with "Closed …".
 */
object SessionCardRules {
    const val QUICK_PREFIX = "quick-"

    fun hostGone(hostId: String, saved: Boolean, quick: Boolean = hostId.startsWith(QUICK_PREFIX)): Boolean = !quick && !saved

    /**
     * 1.1 fix47 (fix43 REQUEST R2): whether LastResults keeps a host's last connect result. Not for a real quick connect
     * ([quick] = HostGoneGuard.isQuick, the fix43 rule: a "quick-" id can be a SAVED host — a Remember password, a restore
     * — and then gets its dot like any host). An unmarked "quick-" id that isn't saved (a quick connect from before a
     * process restart) is still skipped, so the prefs never collect never-saved targets.
     */
    fun recordsResult(hostId: String, quick: Boolean, saved: Boolean): Boolean =
        !quick && (saved || !hostId.startsWith(QUICK_PREFIX))

    enum class Tap { OPEN, RETRY, REMOVE_GONE }

    fun tap(failed: Boolean, gone: Boolean): Tap = when {
        failed && gone -> Tap.REMOVE_GONE
        failed -> Tap.RETRY
        else -> Tap.OPEN
    }

    enum class Remove { REMOVE_GONE, CLOSE }

    /** fix43 (UX41-1): what the card's ✕ / a swipe does. */
    fun remove(failed: Boolean, gone: Boolean): Remove = if (failed && gone) Remove.REMOVE_GONE else Remove.CLOSE

    enum class Btn { RETRY, REMOVE, CLOSE }

    /** Trailing buttons, start to end. */
    fun buttons(failed: Boolean, gone: Boolean): List<Btn> = when {
        failed && gone -> listOf(Btn.REMOVE)
        failed -> listOf(Btn.RETRY, Btn.REMOVE)
        else -> listOf(Btn.CLOSE)
    }

    /** One session as the rule sees it. */
    data class Card(val id: String, val hostId: String, val live: Boolean)

    /** Ids to end for deleted host [hostId]: at the delete ([undoOver] false) the ended ones, when the Undo window ends all. */
    fun toEnd(cards: List<Card>, hostId: String, undoOver: Boolean): List<String> =
        cards.filter { it.hostId == hostId && (undoOver || !it.live) }.map { it.id }

    // ------------------------------------------------------------------------------------------------ 1.0 fix44
    /**
     * fix44 (review-ux-vc42 UX42-3): the Workspace's "…was deleted" notices. [queue] = session ids noted while the screen
     * wasn't resumed, [vanished] = ids that left the registry now (host gone). Resumed → every one of them is up for its
     * notice now (each still once per session: the caller filters by HostGoneGuard.firstNotice) and the queue empties;
     * not resumed → they wait in the queue (no notice used up while nobody can see it). Order kept, no duplicates.
     */
    data class GoneStep(val queue: List<String>, val show: List<String>)

    fun goneStep(queue: List<String>, vanished: List<String>, resumed: Boolean): GoneStep {
        val all = LinkedHashSet<String>(queue).apply { addAll(vanished) }.toList()
        return if (resumed) GoneStep(emptyList(), all) else GoneStep(all, emptyList())
    }

    /** fix44 (UX42-3): one notice names its host; 2+ name the first and count the rest (p10x_sessions_host_gone_more). */
    enum class GoneSnack { NONE, ONE, MORE }

    fun goneSnack(n: Int): GoneSnack = when { n <= 0 -> GoneSnack.NONE; n == 1 -> GoneSnack.ONE; else -> GoneSnack.MORE }

    /**
     * fix44 (review-ux-vc42 UX42-1): the fields a live session was connected with — address, port, user, route (Cloudflare
     * Access hostname + its sign-in, or the jump hop ids) and sign-in. Name, colour, notes, tags, tmux, keep-alive and
     * forwards are not connection fields. [route] / [auth] are the model's data values (compared with ==).
     */
    data class ConnFields(val hostname: String, val port: Int, val username: String, val route: Any?, val auth: Any?)

    fun connectionChanged(before: ConnFields, after: ConnFields): Boolean = before != after

    /**
     * fix44 (UX42-1): host editor "Save & connect" opens the host's existing live session (SessionRegistry.open). Say it
     * still uses the old settings when a connection field changed and that session already got them: CONNECTED (shell
     * running or ended) or CONNECTING. A RECONNECTING one re-reads the saved host at its next attempt: no snack.
     */
    fun oldSettingsHint(changed: Boolean, connected: Boolean, connecting: Boolean): Boolean = changed && (connected || connecting)

    /**
     * 1.2 misc12 (O-1, dev-emu-vc43 observation): [oldSettingsHint] plus the auto-reconnect case. A RECONNECTING session's
     * attempt that already started read the host BEFORE the save (SessionRegistry.runAttemptInner copies the stored host
     * into SessionInfo.host at its start), so it connects with the old fields and the user got no note. Say so when
     * [attemptUsesOld] (the session's SessionInfo.host connection fields ≠ the saved ones) and no retry is waiting on its
     * timer ([retryScheduled] = SessionInfo.nextRetryAtMs != null: that retry re-reads the saved host — no note). Same note
     * + Reconnect as UX42-1 (Reconnect re-reads the saved host). Assumption A5 (misc12.md): a session waiting for the
     * network also has no timer, so it gets the note too; its Reconnect then simply starts the new-settings attempt.
     */
    fun oldSettingsHintFor(changed: Boolean, connected: Boolean, connecting: Boolean, reconnecting: Boolean,
                           attemptUsesOld: Boolean, retryScheduled: Boolean): Boolean =
        oldSettingsHint(changed, connected, connecting) || (changed && reconnecting && attemptUsesOld && !retryScheduled)
}

/**
 * 1.0 fix44 (review-ux-vc42 UX42-2 + review-sec-vc42 SEC42-2): ONE rule for a CONNECTED session whose shell ended (`exit`)
 * while a lease keeps its connection (Files, a transfer, a listening port forward — design 0.2 D6). Used by the Workspace
 * chip / bar / TalkBack, the Sessions card, the Hosts OPEN NOW strip + host row (Fmt.stateLabel) and the notification.
 * Pure (no android.*), JVM-tested in test/jvm/fix44.
 *  - NOT_ENDED: the shell runs, or the session isn't CONNECTED — shown as before;
 *  - ENDED: no forward of the session listens — 「Shell ended」 (1.1 fix47 UX43-4: was 「Session ended」), OFF dot, muted colours;
 *  - FORWARDING: a forward still listens — 「Shell ended」 PLUS the forwards mark / count and a non-OFF dot, so no screen
 *    says nothing is open while a local listener is.
 */
object EndedShell {
    enum class Look { NOT_ENDED, ENDED, FORWARDING }

    fun look(connected: Boolean, shellEnded: Boolean, forwardsListening: Int): Look = when {
        !connected || !shellEnded -> Look.NOT_ENDED
        forwardsListening > 0 -> Look.FORWARDING
        else -> Look.ENDED
    }

    /** The status dot goes OFF only when nothing but the lease is left (no listener). */
    fun dotOff(look: Look): Boolean = look == Look.ENDED

    /** Muted captions / tiles (not CONNECTED's "ok" green) once the shell ended, forwarding or not. */
    fun muted(look: Look): Boolean = look != Look.NOT_ENDED

    /** The forwards mark / count shows whenever [listening] > 0 (an ended shell keeps it: FORWARDING). */
    fun showForwards(look: Look, listening: Int): Boolean = listening > 0 && look != Look.ENDED

    enum class Title { NONE, SESSIONS, CONNECTIONS_ENDED, SESSIONS_SOME_ENDED }

    /**
     * Notification title (review-ux-vc42 / fix43 R4): [live] live sessions, [ended] of them CONNECTED with the shell ended.
     * NONE = term_notif_none; SESSIONS = "N sessions open"; CONNECTIONS_ENDED = every one ended ("N connections open ·
     * shells ended" — still honest that a connection is open); SESSIONS_SOME_ENDED = "N sessions open · M shells ended".
     */
    fun title(live: Int, ended: Int): Title = when {
        live <= 0 -> Title.NONE
        ended <= 0 -> Title.SESSIONS
        ended >= live -> Title.CONNECTIONS_ENDED
        else -> Title.SESSIONS_SOME_ENDED
    }

    /**
     * 1.1 fix47 (review-ux-vc43 UX43-4): the Sessions / Hosts header counts. Of [live] live sessions, [ended] are CONNECTED
     * with the shell ended: the header's "N sessions open" counts only the others (an ended shell isn't an open session),
     * and the ended ones get their own "· M shells ended" part (Sessions only; the notification's wording). Returns
     * (open, ended), both ≥ 0.
     */
    fun headerCounts(live: Int, ended: Int): Pair<Int, Int> {
        val e = ended.coerceIn(0, live.coerceAtLeast(0))
        return (live.coerceAtLeast(0) - e) to e
    }
}
