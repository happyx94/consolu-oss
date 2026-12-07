package com.lulabs.consolu.ui.forwards

import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.Host

/**
 * Lu Labs (Consolu 1.1, lane fwd11 — UX10-12 remainder): the pure rules of Settings › Port forwards, the one screen that lists
 * every saved forward of every host, grouped by host. No android.* (tests/jvm/fwd11 runs it on the JVM); the screen
 * ([ForwardListActivity]) maps SessionManager / ForwardControl / HostGoneGuard state into the plain inputs below.
 *
 * Server safety (WORKSPACE_CONTRACT W-2..W-5): these rules only DECIDE what a row may offer. Nothing here starts a forward or
 * a connection: [Control.SWITCH] means the user may flip the switch (ForwardControl.start/stop, the ForwardsSheet paths),
 * [Control.CONNECT] means the host header shows 「Connect」 (the normal ConnectFlow). A held host (deleted, Undo window open)
 * or a forward no longer saved never offers a start ([Control.STOP_ONLY] while it runs, else [Control.NONE]).
 */
object ForwardListRules {
    /** The host's session as the list sees it. */
    enum class Link { LIVE, CONNECTING, RECONNECTING, NONE }

    /** One forward's live state (ForwardState mapped). */
    enum class State { ON, STARTING, OFF, FAILED }

    /** What a row (or a host header) offers the user. */
    enum class Control {
        /** Switch, on or off (session CONNECTED, host saved, not held). */
        SWITCH,
        /** No switch; the header's Connect starts the normal connect flow (no live session, host saved, not held). */
        CONNECT,
        /** No switch while the session connects / reconnects. */
        WAIT,
        /** A running forward that can't be started again here (held host, not saved): a switch that only turns off. */
        STOP_ONLY,
        NONE,
    }

    /** How a group's host stands. */
    enum class Kind { SAVED, HELD, UNSAVED }

    /** Why a FAILED forward failed (ForwardErrors codes, mapped to the screen's existing p4p_fwd_err_* strings). */
    enum class Err { IN_USE, DENIED, ENDED, OPEN, BAD_SPEC, STOPPED, OTHER }

    /** Live status of one forward on a session (from ForwardControl.list). */
    data class Live(val specId: String, val spec: ForwardSpec, val state: State, val errorCode: String?, val lastError: String? = null)

    /** A session of a host (from SessionManager.sessions): [host] is the session's own copy. */
    data class Sess(val id: String, val host: Host, val link: Link)

    data class Row(
        val spec: ForwardSpec,
        val state: State,
        val control: Control,
        val err: Err?,
        /** The raw redacted phrase for [Err.OTHER] (never a host or server text; ForwardStatus.lastError). */
        val lastError: String?,
        /** Saved on the host (a running spec removed from the host = false). */
        val saved: Boolean,
    )

    data class Group(
        val hostId: String,
        /** Saved host, or the session's copy for HELD / UNSAVED groups. */
        val host: Host,
        val kind: Kind,
        val link: Link,
        val sessionId: String?,
        val rows: List<Row>,
        /** HostGoneGuard holds the host (deleted, Undo window open). */
        val held: Boolean = false,
    ) {
        val onCount: Int get() = rows.count { it.state == State.ON }
        val failedCount: Int get() = rows.count { it.state == State.FAILED }
        /** The header shows 「Connect」. */
        val canConnect: Boolean get() = kind == Kind.SAVED && !held && link == Link.NONE && rows.isNotEmpty()
    }

    /** Which empty state the screen shows (null = the list). */
    enum class Empty { NO_HOSTS, NO_FORWARDS }

    fun stateOf(forwardState: String?): State = when (forwardState) {
        "LISTENING" -> State.ON
        "STARTING" -> State.STARTING
        "FAILED" -> State.FAILED
        else -> State.OFF
    }

    fun linkOf(sessionState: String?): Link = when (sessionState) {
        "CONNECTED" -> Link.LIVE
        "CONNECTING" -> Link.CONNECTING
        "RECONNECTING" -> Link.RECONNECTING
        else -> Link.NONE
    }

    fun errOf(code: String?): Err? = when (code) {
        null -> null
        "PORT_IN_USE" -> Err.IN_USE
        "BIND_DENIED" -> Err.DENIED
        "SESSION_ENDED" -> Err.ENDED
        "OPEN_FAILED" -> Err.OPEN
        "BAD_SPEC" -> Err.BAD_SPEC
        "FAILED" -> Err.STOPPED
        else -> Err.OTHER
    }

    /** The control for a row: [saved] = on the saved host, [held] = HostGoneGuard holds the host. */
    fun control(kind: Kind, link: Link, state: State, saved: Boolean, held: Boolean): Control {
        val running = state == State.ON || state == State.STARTING
        if (kind != Kind.SAVED || held || !saved) return if (running && link != Link.NONE) Control.STOP_ONLY else Control.NONE
        return when (link) {
            Link.LIVE -> Control.SWITCH
            Link.CONNECTING, Link.RECONNECTING -> Control.WAIT
            Link.NONE -> Control.CONNECT
        }
    }

    /** At tap time: may the switch start [specId]? (re-checked against fresh state, never trusted from the last render). */
    fun mayStart(savedHost: Host?, held: Boolean, link: Link, specId: String): Boolean =
        savedHost != null && !held && link == Link.LIVE && savedHost.forwards.any { it.id == specId }

    /** At tap time: may the header's Connect go ahead? */
    fun mayConnect(savedHost: Host?, held: Boolean, link: Link): Boolean = savedHost != null && !held && link == Link.NONE

    /**
     * The best session per host id: CONNECTED over RECONNECTING over CONNECTING (ended sessions never reach here —
     * the caller passes live ones only), first seen wins a tie.
     */
    fun pickSessions(sessions: List<Sess>): Map<String, Sess> {
        val out = LinkedHashMap<String, Sess>()
        for (s in sessions) {
            if (s.link == Link.NONE) continue
            val cur = out[s.host.id]
            if (cur == null || rank(s.link) > rank(cur.link)) out[s.host.id] = s
        }
        return out
    }

    private fun rank(l: Link) = when (l) { Link.LIVE -> 3; Link.RECONNECTING -> 2; Link.CONNECTING -> 1; Link.NONE -> 0 }

    /**
     * The groups, in [hosts] order (HostStore.sorted()), then held / unsaved hosts whose live session still runs forwards.
     * [lives] = ForwardControl.list per session id. [isHeld] = HostGoneGuard.isHeld.
     * Hosts without forwards are left out; within a group, saved forwards in their saved order, then running forwards no
     * longer saved (stop-only).
     */
    fun groups(hosts: List<Host>, sessions: List<Sess>, lives: Map<String, List<Live>>, isHeld: (String) -> Boolean): List<Group> {
        val bySession = pickSessions(sessions)
        val out = ArrayList<Group>()
        val savedIds = HashSet<String>()
        for (h in hosts) {
            if (!savedIds.add(h.id)) continue
            val s = bySession[h.id]
            val link = s?.link ?: Link.NONE
            val held = isHeld(h.id)
            val live = s?.let { lives[it.id] }.orEmpty().associateBy { it.specId }
            val rows = ArrayList<Row>()
            val seen = HashSet<String>()
            for (spec in h.forwards) {
                if (!seen.add(spec.id)) continue
                val l = live[spec.id]
                val st = if (link == Link.NONE) State.OFF else l?.state ?: State.OFF
                rows.add(row(spec, st, l, Kind.SAVED, link, true, held))
            }
            for (l in s?.let { lives[it.id] }.orEmpty()) {
                if (l.specId in seen || !(l.state == State.ON || l.state == State.STARTING)) continue
                seen.add(l.specId)
                rows.add(row(l.spec, l.state, l, Kind.SAVED, link, false, held))
            }
            if (rows.isEmpty()) continue
            out.add(Group(h.id, h, Kind.SAVED, link, s?.id, rows, held))
        }
        // Held (deleted, Undo open) or never-saved hosts: only while their session still runs a forward.
        for ((hostId, s) in bySession) {
            if (hostId in savedIds) continue
            val running = lives[s.id].orEmpty().filter { it.state == State.ON || it.state == State.STARTING }
            if (running.isEmpty()) continue
            val kind = if (isHeld(hostId)) Kind.HELD else Kind.UNSAVED
            val rows = running.distinctBy { it.specId }.map { l -> row(l.spec, l.state, l, kind, s.link, false, kind == Kind.HELD) }
            out.add(Group(hostId, s.host, kind, s.link, s.id, rows, kind == Kind.HELD))
        }
        return out
    }

    private fun row(spec: ForwardSpec, st: State, l: Live?, kind: Kind, link: Link, saved: Boolean, held: Boolean): Row {
        val err = if (st == State.FAILED) errOf(l?.errorCode) ?: Err.OTHER else null
        return Row(spec, st, control(kind, link, st, saved, held), err, if (err == Err.OTHER) l?.lastError else null, saved)
    }

    fun empty(hostCount: Int, groups: List<Group>): Empty? = when {
        groups.isNotEmpty() -> null
        hostCount == 0 -> Empty.NO_HOSTS
        else -> Empty.NO_FORWARDS
    }

    /** Settings row summary: (saved forwards across saved hosts, forwards on now across all groups). */
    fun summary(hosts: List<Host>, groups: List<Group>): Pair<Int, Int> =
        hosts.sumOf { h -> h.forwards.distinctBy { it.id }.size } to groups.sumOf { it.onCount }

    /** "db:5432" as the server sees it; an IPv6 destination in brackets (= ForwardForm.dest). [visible] = Names.visible. */
    fun dest(spec: ForwardSpec, visible: (String) -> String = { it }): String {
        val h = visible(spec.destHost)
        return (if (h.contains(':')) "[$h]" else h) + ":" + spec.destPort
    }

    /** The phone side, always IPv4 loopback (P-3): "127.0.0.1:8080". */
    fun bind(spec: ForwardSpec): String = "127.0.0.1:${spec.bindPort}"

    /** The second half of the readable line: "→ db:5432" for Local, null for SOCKS. */
    fun target(spec: ForwardSpec, visible: (String) -> String = { it }): String? =
        if (spec.kind == ForwardKind.LOCAL) "→ " + dest(spec, visible) else null

    /**
     * 1.1 fix48b (review-ux-vc45 UX45-4): the host editor's spoken form of a forward (HostForwards: p4h_fwd_a11y_local with
     * phone port, destination host, destination port; p4h_fwd_a11y_socks with the phone port), so the list, its switch and
     * its edit action say "Local forward, phone port 8080 to db port 5432", never "right arrow" or "SOCKS, SOCKS".
     * [local] picks the string; [args] are its format arguments ([visible] = Names.visible on the server's host text).
     */
    data class Spoken(val local: Boolean, val args: List<Any>)

    fun spoken(spec: ForwardSpec, visible: (String) -> String = { it }): Spoken =
        if (spec.kind == ForwardKind.LOCAL) Spoken(true, listOf(spec.bindPort, visible(spec.destHost), spec.destPort))
        else Spoken(false, listOf(spec.bindPort))

    /** fix48b (UX45-4): the row's address item, both kinds: "127.0.0.1:1080" (the SOCKS badge in front already says SOCKS). */
    fun bindItem(spec: ForwardSpec): String = bind(spec)

    /** fix48b (UX45-12c): the empty state's one action. */
    enum class EmptyAction { GO_HOSTS, EDIT_HOST }

    /** No forwards and exactly one saved host → that host's editor (Port forwards section); otherwise Hosts. */
    fun emptyAction(empty: Empty, savedHosts: Int): EmptyAction =
        if (empty == Empty.NO_FORWARDS && savedHosts == 1) EmptyAction.EDIT_HOST else EmptyAction.GO_HOSTS

    /**
     * fix48b (UX45-12a): Settings' 「3 saved · 1 on」 / 「已儲存 3 個・已開啟 1 個」 as TalkBack should say it: the visual
     * separators (" · ", 「・」) become the app's cl_a11y_join ([join]: ", " / 「，」), so the dot isn't read out.
     */
    fun spokenSub(display: String, join: String): String = display.replace(" · ", join).replace("・", join)

    // ---------------------------------------------------------------------------------- fix48b (UX45-2): TalkBack focus
    /** View tag of a host's header card. */
    fun headTag(hostId: String): String = "fwd/$hostId"

    /** View tag of a forward's row. */
    fun rowTag(hostId: String, specId: String): String = "fwd/$hostId/$specId"

    /** View tag of a forward's switch. */
    fun switchTag(hostId: String, specId: String): String = rowTag(hostId, specId) + SW

    private const val SW = "/sw"

    /**
     * fix48b (UX45-2): after a rebuild, where TalkBack focus goes back to: the same view ([prev]) if it still exists, else its
     * row (a switch that went away, e.g. the forward's host disconnected), else its host's header, else nowhere (null =
     * leave focus to the system). [present] = the tags the rebuilt list has.
     */
    fun refocus(prev: String?, present: Set<String>): String? {
        if (prev == null) return null
        if (prev in present) return prev
        val row = prev.removeSuffix(SW)
        if (row != prev && row in present) return row
        val parts = prev.split('/')
        if (parts.size >= 2) { val head = parts[0] + "/" + parts[1]; if (head in present) return head }
        return null
    }

    /**
     * What decides whether the screen re-renders: hosts, links, states, controls, errors and the session behind each group.
     * Connection counts and bytes are left out (the 1 s tick updates those texts in place, so TalkBack focus isn't lost).
     */
    fun signature(groups: List<Group>, empty: Empty?): String = buildString {
        append(empty?.name ?: "-")
        for (g in groups) {
            append('|').append(g.hostId).append(':').append(g.kind).append(':').append(g.link).append(':').append(g.sessionId)
                .append(':').append(g.held).append(':').append(g.host.displayName).append(':').append(g.host.color)
            for (r in g.rows) {
                append(';').append(r.spec.hashCode()).append(',').append(r.state).append(',').append(r.control).append(',')
                    .append(r.err).append(',').append(r.lastError).append(',').append(r.saved)
            }
        }
    }
}
