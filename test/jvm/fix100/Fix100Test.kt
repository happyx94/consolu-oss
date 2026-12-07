package com.lulabs.consolu.ui.files

import com.lulabs.consolu.core.edit.RecentFiles
import com.lulabs.consolu.ui.edit.recent.RecentRules
import com.lulabs.consolu.ui.files.model.ViewerFail
import com.lulabs.consolu.ui.files.model.ViewerFail.Action
import com.lulabs.consolu.ui.files.model.ViewerFail.Kind
import com.lulabs.consolu.ui.files.model.ViewerFail.Note
import java.io.File

/*
 * Consolu 1.2.38 lane C73-B — fix100. No JUnit; tools/fix100_test.sh.
 *  A. item 1 (phone report 1.2.37 B2): ViewerFail — the Files viewer's failure screen offers the editor's set: permission
 *     denied → [Open as root when the sudo probe said yes] + Try again + Back to Files; another error → Try again + Back to
 *     Files; too big / binary → Download + Back to Files. The probe runs only for a denied read as the login user. Every
 *     combination of (kind × asRoot × probe) checked against an independent table.
 *  B. item 1 source rows (-Dfix100.viewer=FileViewer.kt): the failure branch uses ViewerFail.actions, sets a polite live
 *     region, hides the Files content while it shows and restores it on every close path.
 *  C. item 5 (phone report 1.2.37, Recent for an already-open file): RecentRules.noteSwitch puts a re-opened tab's file on
 *     top with its root mode; a tab still opening changes nothing. Source row (-Dfix100.editor): openFile's existing-tab
 *     branch calls RecentStore.touch after activate(t).
 *  D. item 4 (P2 pull with the filter keyboard up): PullRules.declined names why a pull-shaped drag didn't pull, null for
 *     a drag that isn't pull-shaped or that starts; it agrees with PullRules.starts on a 4-flag × drag grid. Source row
 *     (-Dfix100.filesui): PullRefresh logs `pull: declined why=` / `pull: start` / `pull: refresh` / `pull: settle`.
 */

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private fun groupA() {
    check("A.kind_order", ViewerFail.kind(true, true, true) == Kind.TOO_BIG && ViewerFail.kind(false, true, true) == Kind.BINARY
        && ViewerFail.kind(false, false, true) == Kind.DENIED && ViewerFail.kind(false, false, false) == Kind.OTHER)
    var bad = 0; var n = 0
    for (k in Kind.values()) for (asRoot in listOf(false, true)) for (probe in listOf<Boolean?>(null, false, true)) {
        n++
        val wantProbe = k == Kind.DENIED && !asRoot
        val wantOffer = wantProbe && probe == true
        val want = when (k) {
            Kind.TOO_BIG, Kind.BINARY -> listOf(Action.DOWNLOAD, Action.BACK_TO_FILES)
            Kind.DENIED -> if (wantOffer) listOf(Action.OPEN_AS_ROOT, Action.RETRY, Action.BACK_TO_FILES) else listOf(Action.RETRY, Action.BACK_TO_FILES)
            Kind.OTHER -> listOf(Action.RETRY, Action.BACK_TO_FILES)
        }
        val offer = ViewerFail.rootOffer(k, asRoot, probe)
        val got = ViewerFail.actions(k, offer)
        if (ViewerFail.wantsProbe(k, asRoot) != wantProbe || offer != wantOffer || got != want) {
            bad++; println("   mismatch $k asRoot=$asRoot probe=$probe got=$got want=$want")
        }
    }
    check("A.actions_table_${n}_combos", bad == 0 && n == 24) { "bad=$bad n=$n" }
    check("A.every_screen_has_back_to_files_last", Kind.values().all { k -> listOf(false, true).all { ViewerFail.actions(k, it).last() == Action.BACK_TO_FILES } })
    check("A.never_open_as_root_unless_denied", Kind.values().filter { it != Kind.DENIED }.all { !ViewerFail.actions(it, true).contains(Action.OPEN_AS_ROOT) })
    check("A.note", ViewerFail.note(Kind.DENIED, false, true, true) == Note.NONE
        && ViewerFail.note(Kind.DENIED, false, false, false) == Note.NO_SUDO
        && ViewerFail.note(Kind.DENIED, false, false, null) == Note.NO_ANSWER
        && ViewerFail.note(Kind.DENIED, true, false, false) == Note.NONE
        && ViewerFail.note(Kind.OTHER, false, false, false) == Note.NONE)
}

private fun body(src: String, start: String, maxChars: Int): String {
    val i = src.indexOf(start)
    return if (i < 0) "" else src.substring(i, minOf(src.length, i + maxChars))
}

private fun groupB() {
    val f = File(System.getProperty("fix100.viewer")).readText()
    val fail = body(f, "private fun failed(", 2600)
    check("B.failed_uses_ViewerFail_actions", fail.contains("ViewerFail.actions(kind, rootOffer)")
        && fail.contains("R.string.ed_open_as_root") && fail.contains("R.string.cl_retry") && fail.contains("R.string.ed_back_to_files")) { "failed() ${fail.length} chars" }
    check("B.failed_live_region_polite", fail.contains("accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE"))
    check("B.failed_covers_files", fail.contains("coverFiles(true)"))
    check("B.uncover_on_dismiss_and_holdClose", Regex("""fsv\.onDismiss = \{[^\n]*coverFiles\(false\)""").containsMatchIn(f)
        && Regex("""fsv\.holdClose = \{ coverFiles\(false\)""").containsMatchIn(f))
    val close = body(f, "private fun close()", 400)
    check("B.close_uncovers", close.contains("coverFiles(false)")) { close.take(200) }
    check("B.load_failure_branch_kinds", f.contains("ViewerFail.kind(x is TooBig, x is Binary,") && f.contains("ViewerFail.wantsProbe(kind, asRoot)"))
    check("B.probe_posts_guarded_by_loadGen", f.contains("gen != loadGen"))
}

private fun groupC() {
    val r = RecentFiles()
    r.add("h", "/a", 100, false); r.add("h", "/b", 200, false); r.add("h", "/c", 300, false)
    val before = r.entries("h").map { it.path }
    val ch1 = RecentRules.noteSwitch(r, "h", "/a", 400, true, false)
    val after = r.entries("h").map { it.path }
    check("C.switch_to_open_tab_moves_it_top", before == listOf("/c", "/b", "/a") && ch1 && after == listOf("/a", "/c", "/b")) { "$before -> $after" }
    val ch2 = RecentRules.noteSwitch(r, "h", "/b", 500, false, false)
    check("C.still_opening_changes_nothing", !ch2 && r.entries("h").map { it.path } == listOf("/a", "/c", "/b"))
    RecentRules.noteSwitch(r, "h", "/root.conf", 600, true, true)
    check("C.root_mode_kept", r.entries("h").first().let { it.path == "/root.conf" && it.asRoot } && r.isRoot("h", "/root.conf"))
    RecentRules.noteSwitch(r, "other", "/a", 700, true, false)
    check("C.other_host_separate", r.entries("h").map { it.path } == listOf("/root.conf", "/a", "/c", "/b") && r.entries("other").size == 1)
    val ed = File(System.getProperty("fix100.editor")).readText()
    val i = ed.indexOf("RecentStore(this).touch(ts.hostId, ts.path, tsOpened, tsOpened && ts.opened.viaRoot)")
    val act = if (i < 0) -1 else ed.lastIndexOf("activate(t)", i)
    check("C.openFile_existing_tab_touches_recent_after_activate", i > 0 && act > 0 && i - act < 600) { "touch@$i activate@$act" }
}

private fun groupD() {
    val slop = 24
    var bad = 0; var n = 0
    val drags = listOf(Pair(0f, 0f), Pair(10f, 0f), Pair(30f, 0f), Pair(200f, 0f), Pair(200f, 150f), Pair(200f, 100f), Pair(-200f, 0f))
    for (atTop in listOf(false, true)) for (en in listOf(false, true)) for (rf in listOf(false, true)) for (p in 1..2) for ((dy, dx) in drags) {
        n++
        val s = PullRules.starts(dy, dx, slop, atTop, en, rf, p)
        val d = PullRules.declined(dy, dx, slop, atTop, en, rf, p)
        val shaped = dy > slop && dy > Math.abs(dx) * PullRules.VERTICAL_BIAS
        val want: String? = if (!shaped) null else when { !en -> "disabled"; rf -> "refreshing"; p != 1 -> "pointers"; !atTop -> "notTop"; else -> null }
        if (d != want || (s && d != null) || (shaped && !s && d == null)) { bad++; if (bad < 5) println("   mismatch dy=$dy dx=$dx top=$atTop en=$en rf=$rf p=$p s=$s d=$d want=$want") }
    }
    check("D.declined_agrees_with_starts_${n}_cases", bad == 0 && n == 112) { "bad=$bad n=$n" }
    val ui = File(System.getProperty("fix100.filesui")).readText()
    check("D.pullrefresh_logs", ui.contains("\"pull: declined why=\$why on=\$which\"") && ui.contains("\"pull: start on=\$which\"")
        && ui.contains("\"pull: refresh on=\$which\"") && ui.contains("\"pull: settle on=\$which\"")
        && ui.contains("if (!enabledPull || refreshing) { noteOff(e); return false }"))
}

fun main() {
    groupA(); groupB(); groupC(); groupD()
    println("SUMMARY fix100 $passed/${passed + failed} passed")
    if (failed > 0) System.exit(1)
}
