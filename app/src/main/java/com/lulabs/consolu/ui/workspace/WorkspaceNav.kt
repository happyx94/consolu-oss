package com.lulabs.consolu.ui.workspace

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.util.Log
import com.lulabs.consolu.R
import com.lulabs.consolu.ui.MainActivity
import com.lulabs.consolu.ui.common.BaseActivity
import com.lulabs.consolu.ui.edit.EditorActivity
import com.lulabs.consolu.ui.edit.UnsavedNames
import com.lulabs.consolu.ui.edit.recent.RecentSheet
import com.lulabs.consolu.ui.files.FilesActivity
import com.lulabs.consolu.ui.kit.CDialog
import java.lang.ref.WeakReference

/**
 * Consolu 0.3 (lane nav03, NEXT_0.3 E05): how the host workspace's screens — Terminal (WorkspaceActivity), Files
 * (FilesActivity) and the Editor (EditorActivity) — move between each other inside the one task.
 *
 * - Every switch (bar tab, "Show in Files", "Terminal here", opening a file) brings the existing screen to the front with
 *   FLAG_ACTIVITY_REORDER_TO_FRONT (+ SINGLE_TOP → onNewIntent), never CLEAR_TOP, so each keeps its state: the terminal
 *   its scrollback (TermSessions), Files its folder, history and scroll, the editor its buffer. With no such screen in
 *   the task a new one starts on top.
 * - One editor per task, holding up to 8 files as tabs (tabs05, 0.5 W-10): opening a file shows its tab when it is open
 *   (same host + path), else it opens in a new tab of the task's editor (EditorActivity.onNewIntent); no file is closed
 *   to open another (the editor's own rules close the least recently used saved tab at 8, or ask when all 8 are unsaved).
 * - Back from Terminal or Files = Hosts: every workspace screen closes (sessions keep running: SessionManager /
 *   TermSessions / FilesHub hold them, not the screens), so Back can never land on a stale screen for another host.
 *   In Files, system Back first walks the folder history (NavStack, up to 64 folders) and comes here from the first
 *   folder; the top bar's back arrow comes here at once.
 *   An editor with unsaved changes asks first (Keep editing = back to the editor).
 * - No screen dials: Files and the editor attach to the session's one SSH connection through FilesHub
 *   (SessionManager.acquireLease → an SFTP channel on the existing connection; null when the session isn't live).
 *
 * The live screens are tracked here with activity lifecycle callbacks (installed from each screen's onCreate; the
 * calling screen is tracked at once, so a screen created before the callbacks were registered is never missed).
 * Main thread only.
 */
object WorkspaceNav {
    const val LOG_TAG = "ConsoluNav"
    private var installed = false
    private val live = ArrayList<WeakReference<Activity>>()

    fun install(act: Activity) {
        track(act)
        if (installed) return
        installed = true
        act.application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, b: Bundle?) = track(a)
            override fun onActivityStarted(a: Activity) = track(a)
            override fun onActivityResumed(a: Activity) = track(a)
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) = untrack(a)
        })
    }

    private fun ours(a: Activity) = a is WorkspaceActivity || a is FilesActivity || a is EditorActivity ||
        // 0.5 seam (C10, WORKSPACE_CONTRACT W-12): Glance (a bar screen) and the Find / Git / Logs sub-screens close with the rest.
        a is com.lulabs.consolu.ui.glance.GlanceActivity || a is com.lulabs.consolu.ui.find.FindActivity ||
        a is com.lulabs.consolu.ui.git.GitActivity || a is com.lulabs.consolu.ui.logs.LogActivity

    private fun track(a: Activity) {
        if (!ours(a)) return
        live.removeAll { it.get() == null }
        if (live.none { it.get() === a }) live.add(WeakReference(a))
    }

    private fun untrack(a: Activity) { live.removeAll { it.get() == null || it.get() === a } }

    /** Screens of this task still open (not finishing), oldest first. */
    private fun open(taskId: Int): List<Activity> =
        live.mapNotNull { it.get() }.filter { !it.isFinishing && !it.isDestroyed && it.taskId == taskId }

    private fun editors(from: Activity): List<EditorActivity> = open(from.taskId).filterIsInstance<EditorActivity>()

    /** A Files screen of this task is showing [sessionId] (a Files tab then keeps its folder instead of jumping). */
    fun filesShowing(from: Activity, sessionId: String): Boolean =
        open(from.taskId).any { it is FilesActivity && it.navSessionId == sessionId }

    // ------------------------------------------------------------------------------------------------ tabs
    /** Terminal tab (from Files): the workspace for [sessionId] comes to the front and selects it; scrollback kept. */
    fun terminalTab(from: Activity, sessionId: String) {
        val i = WorkspaceActivity.intent(from, sessionId)
        i.removeFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        Log.i(LOG_TAG, "tab terminal from=${from.javaClass.simpleName}")
        from.startActivity(i)
    }

    /**
     * Editor tab: the open editor for [hostId] comes back as it was; else this host's Recent files ([onBrowse] = the
     * empty state's "Browse files"; a pick opens it in the editor, see [openEditor]). fix20-host RC18-E05 (routed via
     * C08, lane ui04-power): a Recent entry opens in the mode it was saved in (RecentSheet.pick's root flag), so
     * [asRoot] no longer decides here; it stays in the signature for the callers.
     */
    @Suppress("UNUSED_PARAMETER")
    fun editorTab(from: BaseActivity, sessionId: String, hostId: String, asRoot: Boolean, onBrowse: () -> Unit) {
        val ed = editors(from).lastOrNull { it.navHasHost(hostId) }
        Log.i(LOG_TAG, "tab editor from=${from.javaClass.simpleName} open=${ed != null}")
        if (ed != null) { bringToFront(from, ed, frontHost = hostId); return } // tabs05: shows this host's last tab
        // ed10 (1.0, dev-emu-vc36 O1): the tabs Back to Hosts kept for this host come back (its last tab in front, each on
        // its last line) instead of the Recent sheet; the editor takes the rest of the set (EditorActivity.restoreTabSet)
        // fix40 (SEC39-2): only when it was kept for the server this session is on (TabSetStore.endpoint); else it's dropped
        com.lulabs.consolu.ui.edit.TabSetStore.peek(from, hostId, sessionId).firstOrNull { it.active }?.let { a ->
            Log.i(LOG_TAG, "tab editor: kept tab set")
            com.lulabs.consolu.ui.edit.EditorLauncher.open(from, sessionId, hostId, a.path, a.asRoot, a.line, a.col, restore = true) // 1.2.45 C80-B (F2): no Recent stamp
            return
        }
        RecentSheet.pick(from.stage, from, hostId, onBrowse = onBrowse) { p, root ->
            com.lulabs.consolu.ui.edit.EditorLauncher.open(from, sessionId, hostId, p, root)
        }
    }

    private fun bringToFront(from: Activity, ed: EditorActivity, frontHost: String? = null, file: Intent? = null) {
        val i = Intent(from, EditorActivity::class.java)
        if (file != null) i.putExtras(file) // tabs05: the editor opens this file in a tab (or shows its tab)
        else {
            ed.intent?.extras?.let { i.putExtras(it) } // if it closed meanwhile, the same file opens again
            // tabs05: no file to open — the editor comes back as it was (or on [frontHost]'s most recent tab)
            i.putExtra(EditorActivity.EXTRA_FRONT_HOST, frontHost ?: ed.navHostId ?: "")
        }
        i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        from.startActivity(i)
    }

    /**
     * EditorLauncher.open from a screen other than the editor: one editor per task, its files in tabs (tabs05, W-10).
     * An editor in this task → it comes to the front and opens [file]'s extras in a tab (or shows that file's tab; its
     * own rules decide room for a 9th file). No editor → [start] opens one. Nothing is closed or discarded here.
     */
    fun openEditor(from: Activity, hostId: String, path: String, asRoot: Boolean, file: Intent? = null, start: () -> Unit) {
        val eds = editors(from)
        val ed = eds.lastOrNull()
        if (ed == null) { start(); return }
        if (file != null) { Log.i(LOG_TAG, "editor open in tab: to front"); bringToFront(from, ed, file = file); return }
        // no intent to hand over (not a current caller): the same file comes back, else a new editor as before tabs
        val same = eds.lastOrNull { it.navHostId == hostId && it.navPath == path && it.navAsRoot == asRoot }
        if (same != null) { bringToFront(from, same); return }
        start()
    }

    // ------------------------------------------------------------------------------------------------ back
    /**
     * Runs [then] once no editor of this task has unsaved changes: none → at once (clean editors close); else the user
     * is asked on [from] (Discard → the editors close, then [then]; Keep editing → back to the editor).
     */
    fun afterEditorCheck(from: BaseActivity, then: () -> Unit) {
        val eds = editors(from)
        val dirty = eds.lastOrNull { it.hasUnsavedChanges() }
        // ed10 (1.0, O1): each closing editor keeps its tab set per host first (that host's next editor re-opens it)
        if (dirty == null) { eds.forEach { it.rememberTabsForNav(); it.finishForNav() }; then(); return } // 1.2.31 C66-B2 (fix94): finishForNav drops a pending leave target
        // tabs05: one file → nav_leave_body as in 0.3; more tabs with unsaved changes → their count + first names
        CDialog(from.stage).title(from.getString(R.string.cl_discard_title))
            .message(dirty.navLeaveMessage() ?: from.getString(R.string.nav_leave_body, baseName(dirty.navPath ?: ""))).apply {
                action(from.getString(R.string.cl_keep_editing)) { bringToFront(from, dirty) }
                action(from.getString(R.string.cl_discard), primary = true, destructive = true) {
                    editors(from).forEach { it.rememberTabsForNav(dropDirty = true); it.discardForNav() } // fix90 item 2
                    then()
                }
                show()
            }
    }

    /**
     * Back from Terminal or Files: Hosts. Every workspace screen of the task closes (after [afterEditorCheck]); the
     * sessions keep running. When one of the closing screens is the task's root (no Hosts below), Hosts is started —
     * except when [from] is that root workspace, whose own finish (WorkspaceActivity.finishNow) already does it.
     */
    fun leaveToHome(from: BaseActivity) {
        afterEditorCheck(from) {
            if (from.isFinishing || from.isDestroyed) return@afterEditorCheck
            val others = open(from.taskId).filter { it !== from }
            val rootOther = others.any { it.isTaskRoot }
            val needHome = rootOther || (from.isTaskRoot && from !is WorkspaceActivity)
            Log.i(LOG_TAG, "back to Hosts from=${from.javaClass.simpleName} closing=${others.size} startHosts=$needHome")
            if (needHome) from.startActivity(Intent(from, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
            for (o in others) if (o is WorkspaceActivity) o.finishForNav(homeStarted = needHome) else o.finish()
            if (from is WorkspaceActivity) from.finishFromNav(homeStarted = needHome) else from.finish()
        }
    }

    /**
     * 0.4 ui04-power (NIT) → 1.2.26 C61-B (fix89 item 1): every file with unsaved changes on [hostId] (the session's host)
     * in this task's editors (newest editor first, each editor's tabs by last use; distinct paths), as base names — the
     * workspace's Disconnect confirm counts and names them. Disconnecting doesn't close the editor (it keeps its text), so
     * this is a heads-up, not a guard. (Replaces dirtyEditorFor, which named only the first file.)
     * 1.2.26 C61-B2 (rev-vc73 NIT-2): one label per distinct path, so the confirm's count and its names agree.
     * 1.2.27 C62-B (fix90 item 1c): the labels come from UnsavedNames (the editor's 「Discard changes?」 uses the same one),
     * cleaned for display (Names.visible), which the 1.2.26 line skipped.
     */
    fun dirtyEditorNames(from: Activity, hostId: String): List<String> = UnsavedNames.shown(UnsavedNames.distinct(
        editors(from).asReversed().flatMap { it.navDirtyPaths(hostId) }.map { UnsavedNames.File(hostId, it) }))

    /**
     * 1.2.27 C62-B (fix90 item 1a): the last session was closed from [from] (Disconnect, asked or not) — the workspace of
     * this task closes and Hosts shows, as Back does, but with no second question: every other screen closes (Files,
     * Glance, Find, Git, Logs and any other terminal screen); an editor keeps its tab set and its unsaved text as drafts
     * (offered again when the file is opened; the Disconnect confirm already named those files) — never discarded here.
     * In 1.2.26 only the terminal finished, so a Files screen below it showed 「The session to … ended」.
     */
    fun leaveAfterLastSession(from: WorkspaceActivity) {
        if (from.isFinishing || from.isDestroyed) return
        val others = open(from.taskId).filter { it !== from }
        val needHome = others.any { it.isTaskRoot }
        Log.i(LOG_TAG, "last session closed: closing=${others.size} startHosts=$needHome")
        if (needHome) from.startActivity(Intent(from, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        for (o in others) when (o) {
            is WorkspaceActivity -> o.finishForNav(homeStarted = needHome)
            is EditorActivity -> o.closeForLastSession()
            else -> o.finish()
        }
        from.finishFromNav(homeStarted = needHome)
    }

    private fun baseName(p: String): String = p.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }
}
