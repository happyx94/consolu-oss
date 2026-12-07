package com.lulabs.consolu.ui.common

import com.lulabs.consolu.R
import com.lulabs.consolu.service.ExitNote
import com.lulabs.consolu.service.HostGoneGuard
import com.lulabs.consolu.ui.edit.drafts.Drafts
import com.lulabs.consolu.ui.kit.CDialog
import com.lulabs.consolu.ui.port.Backend

/**
 * Consolu 1.2.25 C60-B (fix88 item 1, phone report 1.2.24 row 7): the note on the first unlocked screen after Android
 * ended the process while sessions were open (ExitNote decides; SessionManager keeps it for one screen). The title names
 * the reason only when Android's own exit record says it was the permission change (notifications turned off); any other
 * end gets the plain 「Consolu was closed while sessions were open」. No host name is shown (a count only), so a locked or
 * shared screen shows nothing private. Reconnect opens a new session for each of those hosts that is still saved, may
 * connect and has a user name, then the Workspace; Not now (or Back) drops the note. Unsaved editor text is the drafts'
 * own business (kept and offered when the file is opened again); when the hosts have drafts written while those sessions
 * were live (since the marker's [ExitNote.Note.since]; C60-B2, rev-vc72 N9) the note says how many. The body counts the
 * servers it can reconnect to (「N servers were connected」; C60-B2, rev-vc72 N5: hosts, not sessions).
 */
object ExitNoteUi {
    fun showPending(act: BaseActivity) {
        val sm = Backend.sessions(act)
        val note = sm.takeExitNote() ?: return
        val stores = Backend.stores(act)
        val hosts = ExitNote.reconnectable(note) { id ->
            val h = stores.hosts.get(id)
            h != null && HostGoneGuard.mayConnect(id, saved = true) && h.username.isNotBlank()
        }.mapNotNull { stores.hosts.get(it) }
        if (hosts.isEmpty()) return // nothing left to reconnect (hosts deleted / edited away): no note
        Drafts.countFor(act, note.hostIds, note.since) { drafts ->
            if (act.isFinishing || act.isDestroyed) return@countFor
            val title = act.getString(if (note.kind == ExitNote.Kind.PERMISSION) R.string.fx88_exit_perm_t else R.string.fx88_exit_other_t)
            var body = Fmt.plural(act, R.plurals.fx88_exit_body, hosts.size, hosts.size)
            if (drafts > 0) body += "\n\n" + Fmt.plural(act, R.plurals.fx88_exit_drafts, drafts, drafts)
            val d = CDialog(act.stage).title(title).message(body)
            d.action(act.getString(R.string.cl_not_now))
            d.action(act.getString(R.string.cl_reconnect), primary = true) { reconnect(act, hosts) }
            d.show()
        }
    }

    private fun reconnect(act: BaseActivity, hosts: List<com.lulabs.consolu.core.model.Host>) {
        val sm = Backend.sessions(act)
        var first: String? = null
        for (h in hosts) {
            // the same checks ConnectFlow.connect makes (a deleted host is never dialled; the registry refuses it too)
            if (!HostGoneGuard.mayConnect(h.id, saved = Backend.stores(act).hosts.get(h.id) != null)) continue
            val s = try { sm.open(h) } catch (_: Exception) { null } ?: continue
            if (first == null) first = s.id
        }
        first?.let { act.flow.openWorkspace(it) }
    }
}
