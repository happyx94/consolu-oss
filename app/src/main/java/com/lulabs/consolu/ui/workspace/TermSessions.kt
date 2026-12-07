package com.lulabs.consolu.ui.workspace

import android.content.Context
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionListener
import com.lulabs.consolu.service.SessionManager
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.term.CommandHistory
import com.lulabs.consolu.term.TerminalTransport
import com.lulabs.consolu.term.TermSessions as TermStore
import com.lulabs.consolu.ui.port.Backend
import com.lulabs.consolu.ui.settings.AppText
import com.termux.terminal.TerminalSession

/**
 * Process-wide terminal sessions (lane ui): one Termux [TerminalSession] per SessionManager session, obtained from
 * term's store ([TermStore], one reader per transport; shared with term's UiBinding port) on every `onShellReady`
 * (first connect and each reconnect bring a new transport). They outlive the workspace activity,
 * so leaving and coming back shows the same screen + scrollback while the foreground service keeps the SSH
 * connection. Command history is shared per host (in memory only in 0.1; nothing is written to disk).
 */
object TermSessions : SessionListener {
    class Entry(val sessionId: String, val transport: TerminalTransport, val session: TerminalSession)

    private val entries = LinkedHashMap<String, Entry>()
    private val histories = HashMap<String, CommandHistory>()
    private val listeners = ArrayList<(String) -> Unit>()
    private var sm: SessionManager? = null

    /** Idempotent; main thread. Picks up shells that were already open (e.g. after the activity was recreated). */
    fun install(ctx: Context) {
        // fix12 (RC10-E01): the divider a replaced shell's carried-over text ends with (term looks strings up by name).
        // 1.2.8 fix61 copied it on every workspace create; 1.2.11 fix67 (C44-B): term now ASKS for it each time it writes
        // one, in the app's current language (AppText: per-app language / in-app choice, from the application context),
        // so a reconnect after a Settings language switch is right even when no workspace was created since (the session
        // dropped while Hosts / Settings was in front). Set before the once-per-process early return (idempotent).
        val app = ctx.applicationContext ?: ctx
        TermStore.setReconnectDividerSource { AppText.byName(app, "term_reconnected_divider", "") }
        if (sm != null) return
        val m = Backend.sessions(ctx)
        sm = m
        m.addListener(this)
        for (s in m.sessions()) if (s.state == SessionState.CONNECTED) m.transport(s.id)?.let { create(s.id, it) }
    }

    fun get(sessionId: String): Entry? = entries[sessionId]

    fun history(hostId: String): CommandHistory = histories.getOrPut(hostId) { CommandHistory() }

    /** [l] gets the session id whose terminal session was created, replaced or dropped. */
    fun addListener(l: (String) -> Unit) { listeners.add(l) }
    fun removeListener(l: (String) -> Unit) { listeners.remove(l) }

    override fun onShellReady(sessionId: String, transport: TerminalTransport) {
        if (create(sessionId, transport)) fire(sessionId)
    }

    override fun onSessionsChanged(sessions: List<SessionInfo>) {
        val ids = HashSet<String>(); for (s in sessions) ids.add(s.id)
        val gone = entries.keys.filter { it !in ids }
        for (id in gone) { entries.remove(id); TermStore.forget(id); fire(id) }
        // Hosts with no session left forget their in-memory history.
        val hostIds = HashSet<String>(); for (s in sessions) hostIds.add(s.host.id)
        histories.keys.retainAll(hostIds)
    }

    private fun create(id: String, t: TerminalTransport): Boolean {
        val old = entries[id]
        if (old != null && old.transport === t) return false
        // Same transport → same session; a new transport finishes the old one first (term's rule).
        entries[id] = Entry(id, t, TermStore.obtain(id, t))
        return true
    }

    private fun fire(id: String) { for (l in ArrayList(listeners)) l(id) }
}
