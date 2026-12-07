package com.lulabs.consolu.ui.hosts

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.service.HostGoneGuard
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.common.LastResults
import com.lulabs.consolu.ui.kit.Motion
import com.lulabs.consolu.ui.port.Backend
import java.lang.ref.WeakReference
import com.lulabs.consolu.ui.common.Fmt

/**
 * rc3-fix (UX review S8): one delete pattern for hosts. The host leaves the store at once; a "Deleted" snack offers
 * Undo, and the host's saved password + last results are erased only when that snack ends unused. The Hosts list shows
 * the snack itself; the edit screen hands the deleted host over ([handOff]) and finishes, and the screen it returns to
 * shows the snack on resume ([showPending], from BaseActivity.onResume).
 *
 * 1.0 fix42 (review-sec-vc40 SEC40-1 + review-ux-vc40 UX40-1):
 *  - Each delete opens an Undo WINDOW for the host. While it is open the host is held in [HostGoneGuard] (its live sessions
 *    may keep reconnecting, so Undo restores them cleanly); once it closes unused, [finalize] ends every session of the
 *    host, releases the hold (the registry and ConnectFlow then refuse the deleted address) and erases its secrets.
 *  - The window closes by the snack ending unused (as before) AND, never depending on that animation callback alone, by
 *    its own main-thread timer (the snack's accessibility-adjusted time + its animations + [GRACE_MS]; [HANDOFF_GRACE_MS]
 *    while a hand-off waits for a screen to show it) and when the screen showing the snack is destroyed (the snack and its
 *    Undo go with it). [finalize] is idempotent; Undo after it is a no-op.
 *  - When the host has open sessions the snack says they close unless you undo (p10x_host_deleted_live), same 10 s + Undo.
 */
object HostUndo {
    /** A hand-off nobody showed yet ([showPending] runs on the next resumed screen, normally at once). */
    const val HANDOFF_GRACE_MS = 30_000L
    /** Slack after the snack's own end (its hide animation, a busy main thread). */
    const val GRACE_MS = 1_000L

    private class Window(val host: Host, val app: Context) {
        var owner: WeakReference<Activity>? = null
        val timer = Runnable { finalize(host.id) }
    }

    private val main = Handler(Looper.getMainLooper())
    private val windows = HashMap<String, Window>() // main thread only
    private var pending: Host? = null
    /** 1.1 fix47 (UX43-7): the edit screen's "keeps the old settings" note and when it was left (uptime ms); main thread only. */
    private var note: Pair<String, Long>? = null
    /** 1.1 fix47: the note stays up as long as UX42-1's Save & connect snack (6 s). */
    const val NOTE_MS = 6000L

    /** 1.1 fix47 (UX43-7): [text] shows as a snack on the next resumed screen ([showPending]); a newer note replaces it. */
    fun noteOnReturn(text: String) { note = text to android.os.SystemClock.uptimeMillis() }
    private var hooked = false

    /** fix42 (SEC40-1): [hostId] is deleted but its Undo window is still open (it may still connect). */
    fun isPending(hostId: String): Boolean = HostGoneGuard.isHeld(hostId)

    /** Host already removed from the store by the caller (edit screen); the next resumed screen shows the snack. */
    fun handOff(act: BaseActivity, h: Host) {
        pending?.let { finalize(it.id) } // an earlier hand-off nobody showed: no Undo left for it
        open(act, h, HANDOFF_GRACE_MS)
        pending = h
        endSessions(act, h.id, undoOver = false)
    }

    fun showPending(act: BaseActivity) {
        // 1.1 fix47 (review-ux-vc43 UX43-7): a plain Save of a host with a live session leaves a note for the screen it
        // returns to (Workspace or Hosts) — the session keeps the old settings until it reconnects. Shown once, fresh only.
        note?.let { (text, at) ->
            note = null
            if (android.os.SystemClock.uptimeMillis() - at <= HANDOFF_GRACE_MS) act.stage.snack(text, durationMs = NOTE_MS)
        }
        val h = pending ?: return
        pending = null
        if (!windows.containsKey(h.id)) return // its window already ended (timer): nothing left to undo
        snack(act, h)
    }

    /** List delete: remove + snack on this screen. False when the host was already gone. */
    fun delete(act: BaseActivity, h: Host): Boolean {
        // 1.0 fix44 (review-sec-vc42 SEC42-4): hold BEFORE remove (never neither for a connect attempt in the gap); a failed
        // remove puts the hold back as it was. [open] then holds again (idempotent) and starts the window's timer.
        if (!HostGoneGuard.holdThenRemove(h.id) { Backend.stores(act).hosts.remove(h.id) }) return false
        open(act, h, HANDOFF_GRACE_MS)
        endSessions(act, h.id, undoOver = false)
        snack(act, h)
        return true
    }

    /**
     * 1.0 fix41 (dev-emu-vc39b A1-18, MUST): a deleted host's sessions go with it — its failed / ended cards at once (a tap
     * on one silently reconnected to the deleted host's address), its live ones once the Undo window ends unused
     * ([SessionCardRules.toEnd]). Undo restores the host; a new connect is one tap.
     */
    private fun endSessions(ctx: Context, hostId: String, undoOver: Boolean) {
        val sm = Backend.sessions(ctx)
        val cards = sm.sessions().map { com.lulabs.consolu.ui.sessions.SessionCardRules.Card(it.id, it.host.id, it.isLive) }
        for (id in com.lulabs.consolu.ui.sessions.SessionCardRules.toEnd(cards, hostId, undoOver)) sm.close(id)
    }

    /**
     * 0.4 (lane ui04-hosts, P-5): deleting a host that other hosts jump through breaks their route — say which ones and
     * ask first ([then] runs on "Delete anyway"; Undo still restores everything). A host nobody jumps through: [then] now.
     */
    fun confirmIfHop(act: BaseActivity, h: Host, onCancel: () -> Unit = {}, then: () -> Unit) {
        val users = Backend.stores(act).hosts.usingAsHop(h.id)
        if (users.isEmpty()) { then(); return }
        val names = users.joinToString(act.getString(R.string.p4h_list_sep)) { it.displayName }
        var acted = false
        val d = com.lulabs.consolu.ui.kit.CDialog(act.stage)
            .title(act.getString(R.string.p4h_delete_hop_title, h.displayName))
            .message(Fmt.plural(act, R.plurals.p4h_delete_hop_body, users.size, users.size, names))
        d.action(act.getString(R.string.cl_cancel))
        // acted is set before dismiss() so onDismiss (which may run inside it) never reads a delete as a cancel.
        d.action(act.getString(R.string.p4h_delete_hop_cta), primary = true, destructive = true, dismissOnTap = false) {
            acted = true; d.dismiss(); then()
        }
        d.onDismiss = { if (!acted) onCancel() }
        d.show()
    }

    /** fix42: opens (or restarts) [h]'s Undo window: held in [HostGoneGuard], ends by itself after [ms]. */
    private fun open(act: Activity, h: Host, ms: Long) {
        hook(act.application)
        windows.remove(h.id)?.let { main.removeCallbacks(it.timer) }
        val w = Window(h, act.applicationContext)
        windows[h.id] = w
        HostGoneGuard.hold(h.id)
        main.postDelayed(w.timer, ms)
    }

    /** fix42: the screen showing a snack is destroyed → its snack (and Undo) is gone: end those windows now. */
    private fun hook(app: Application) {
        if (hooked) return
        hooked = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityDestroyed(activity: Activity) {
                val ended = windows.values.filter { it.owner?.get() === activity }.map { it.host.id }
                for (id in ended) finalize(id)
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        })
    }

    private fun snack(act: BaseActivity, h: Host) {
        val stores = Backend.stores(act)
        windows[h.id]?.let { w ->
            w.owner = WeakReference(act)
            main.removeCallbacks(w.timer)
            main.postDelayed(w.timer, windowMs(act))
        }
        // fix42 (UX40-1): open sessions of the host close when the window ends unused — the snack says so.
        val live = Backend.sessions(act).sessions().count { it.host.id == h.id && it.isLive }
        val text = if (live > 0) Fmt.plural(act, R.plurals.p10x_host_deleted_live, live, h.displayName, live)
            else act.getString(R.string.cl_host_deleted, h.displayName)
        // RC3-12: via HostSnacks — 10 s for the Undo, and the Hosts tab's "New host" FAB hides under it (a late tap on
        // 復原 used to land on the FAB once the 6 s snack had gone).
        HostSnacks.show(act, text, act.getString(R.string.cl_undo),
            onAction = { if (windows.containsKey(h.id)) { stores.hosts.upsert(h); close(h.id) } },
            onGone = { undone -> if (!undone && stores.hosts.get(h.id) == null) finalize(h.id) })
    }

    /** The snack's own time (Stage.Snack: the accessibility-recommended timeout for [HostSnacks.ACTION_MS]) + slack. */
    private fun windowMs(ctx: Context): Long {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        val t = am.getRecommendedTimeoutMillis(HostSnacks.ACTION_MS.toInt(),
            android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT or
                android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS).toLong()
        return maxOf(t, HostSnacks.ACTION_MS) + Motion.STD + Motion.FAST + GRACE_MS
    }

    /** Undo used: the host is back; drop the window and the hold (nothing is erased). */
    private fun close(id: String) {
        windows.remove(id)?.let { main.removeCallbacks(it.timer) }
        if (pending?.id == id) pending = null
        HostGoneGuard.release(id)
    }

    /** The window ended unused (snack gone, its timer, or its screen destroyed). Idempotent. */
    private fun finalize(id: String) {
        val w = windows.remove(id) ?: return
        main.removeCallbacks(w.timer)
        if (pending?.id == id) pending = null
        val h = w.host
        val act = w.app // the application context: the screen that deleted it may be gone
        if (Backend.stores(act).hosts.get(h.id) != null) { HostGoneGuard.release(h.id); return } // restored meanwhile
        endSessions(act, h.id, undoOver = true) // fix41 A1-18: the live ones too, now that Undo is gone
        HostGoneGuard.release(h.id) // after the sessions end: from here on the registry refuses this address
        (h.auth as? HostAuth.Password)?.let { Backend.stores(act).vault.delete(it.secretRef) }
        LastResults.forget(act, h.id)
        // drafts03 (review-r3 NIT-3): the host's kept editor drafts go with it (a process killed in the Undo window
        // leaves them to the 7-day sweep)
        com.lulabs.consolu.ui.edit.drafts.Drafts.forgetHost(act, h.id)
        // 1.0 fix46b (O43c-2): and its Recent files (host ids + paths in "consolu_edit"), now that Undo is over (Undo keeps
        // them: [close] erases nothing). A process killed in the window leaves them to RecentStore's prune on load.
        try { com.lulabs.consolu.ui.edit.recent.RecentStore(act).clear(h.id) } catch (_: Throwable) { }
        // 1.2.17 fix78e: and its Files settings (show hidden files, sort, view, last folder, pins) — Undo keeps them
        try { com.lulabs.consolu.ui.files.FilesHub.forgetPrefs(act, h.id) } catch (_: Throwable) { }
    }
}
