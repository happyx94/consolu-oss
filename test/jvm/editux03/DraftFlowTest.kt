package com.lulabs.consolu.ui.edit.drafts.flow

// drafts03 (review-r3 SHOULD-1/2/3, NIT-5/6): pure-JVM tests of the editor's draft lifetime (DraftFlow), the root
// upgrade decision, the read-only log filter and the Reconnect host choice (EditorChecks). No JUnit; run by
// tools/editux03_test.sh: main → "DRAFTS03 FLOW JVM: N/N passed", exit 1 on any failure.
// (Own package: every test file of the editux03 run has a top-level main.)

import com.lulabs.consolu.ui.edit.drafts.Draft
import com.lulabs.consolu.ui.edit.drafts.DraftBanner
import com.lulabs.consolu.ui.edit.drafts.DraftFlow
import com.lulabs.consolu.ui.edit.drafts.DraftKept
import com.lulabs.consolu.ui.edit.drafts.DraftLoad
import com.lulabs.consolu.ui.edit.drafts.DraftNote
import com.lulabs.consolu.ui.edit.drafts.EditorChecks
import com.lulabs.consolu.ui.edit.drafts.EditorChecks.Reconnect
import com.lulabs.consolu.ui.edit.drafts.RootUpgrade

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private const val A = "aaaa000000000000000000000000000000000000000000000000000000000000"
private const val B = "bbbb000000000000000000000000000000000000000000000000000000000000"
private val D = Draft(1_763_000_000_000L, A, "worker_processes 4;\n")

/** A flow that found an earlier visit's draft of the file as it is now (sha A). */
private fun offered(d: Draft = D): DraftFlow = DraftFlow().apply { startLoad(); loaded(DraftLoad.Found(d)) }

private fun lifecycle() {
    val f = DraftFlow()
    check("f_start_unchecked", f.kept == DraftKept.UNCHECKED && !f.canWrite && f.banner(false, A) == DraftBanner.HIDDEN)
    check("f_unchecked_clean_keeps", !f.clean())
    check("f_start_load", f.startLoad() && f.kept == DraftKept.LOADING)
    check("f_load_once", !f.startLoad())
    check("f_loading_no_write", !f.canWrite)
    check("f_loading_clean_keeps", !f.clean() && f.kept == DraftKept.LOADING)
    check("f_none_note", f.loaded(DraftLoad.None) == DraftNote.NONE && f.kept == DraftKept.NONE)
    check("f_none_can_write", f.canWrite)
    check("f_late_answer_ignored", f.loaded(DraftLoad.Found(D)) == DraftNote.NONE && f.kept == DraftKept.NONE && f.offer == null)
    f.wrote()
    check("f_wrote_live", f.kept == DraftKept.LIVE && f.canWrite)
    check("f_live_clean_deletes", f.clean() && f.kept == DraftKept.NONE)
    check("f_none_clean_deletes", f.clean()) // nothing kept by anyone: removing is harmless
    val b = DraftFlow().apply { startLoad() }
    check("f_bad_removed_note", b.loaded(DraftLoad.Bad) == DraftNote.REMOVED && b.kept == DraftKept.NONE && b.canWrite)
    check("f_bad_no_banner", b.banner(false, A) == DraftBanner.HIDDEN)
}

/** SHOULD-2: the earlier visit's draft survives every "clean" path; only its own Discard (or Restore) ends the offer. */
private fun offerSurvives() {
    val f = offered()
    check("o_found", f.kept == DraftKept.OFFER && f.offer === D)
    check("o_no_write", !f.canWrite)
    f.wrote()
    check("o_wrote_ignored", f.kept == DraftKept.OFFER)
    // undo back to clean, onBaseline (save / backup restore / reload), this-visit Discard, Recent's leaveFor, discardForNav
    var kept = true
    repeat(5) { kept = kept && !f.clean() }
    check("o_clean_paths_keep_file", kept)
    check("o_clean_paths_keep_offer", f.kept == DraftKept.OFFER && f.offer === D)
    check("o_banner_after_clean", f.banner(false, A) == DraftBanner.RESTORE)
    // a save of other edits changed the file: the offer stays, now as the stale (Copy all) variant
    check("o_after_unrelated_save_stale", f.banner(false, B) == DraftBanner.STALE)
    check("o_discard_deletes", f.discardOffer() && f.kept == DraftKept.NONE && f.offer == null)
    check("o_discard_twice_no", !f.discardOffer())
    check("o_after_discard_can_write", f.canWrite && f.banner(false, A) == DraftBanner.HIDDEN)
}

/** SHOULD-1: Restore never replaces unsaved edits; with edits on screen the banner offers Copy all / Discard. */
private fun restoreRules() {
    val f = offered()
    check("r_banner_dirty_waiting", f.banner(true, A) == DraftBanner.WAITING)
    check("r_banner_dirty_stale_waiting", f.banner(true, B) == DraftBanner.WAITING)
    check("r_restore_dirty_refused", f.restore(true, A) == null && f.kept == DraftKept.OFFER && f.offer === D)
    check("r_restore_other_sha_refused", f.restore(false, B) == null && f.kept == DraftKept.OFFER)
    val d = f.restore(false, A)
    check("r_restore_clean_same", d === D && f.kept == DraftKept.LIVE && f.offer == null)
    check("r_restored_can_write", f.canWrite)
    check("r_restored_no_banner", f.banner(false, A) == DraftBanner.HIDDEN && f.banner(true, A) == DraftBanner.HIDDEN)
    check("r_restore_twice_null", f.restore(false, A) == null)
    check("r_restored_discard_no", !f.discardOffer() && f.kept == DraftKept.LIVE)
    // saved from the restored text (or undone back / discarded): it's this visit's now, so it goes
    check("r_restored_saved_deletes", f.clean() && f.kept == DraftKept.NONE)
}

/** NIT-1: couldn't be read right now → kept, never overwritten, Try again / Discard. */
private fun unavailable() {
    val f = DraftFlow().apply { startLoad() }
    check("u_note", f.loaded(DraftLoad.Unavailable) == DraftNote.UNAVAILABLE && f.kept == DraftKept.UNKNOWN)
    check("u_no_write", !f.canWrite)
    check("u_banner_clean", f.banner(false, A) == DraftBanner.UNAVAILABLE)
    check("u_banner_dirty", f.banner(true, A) == DraftBanner.UNAVAILABLE)
    check("u_clean_keeps", !f.clean() && f.kept == DraftKept.UNKNOWN)
    check("u_restore_null", f.restore(false, A) == null)
    check("u_retry", f.startLoad() && f.kept == DraftKept.LOADING)
    check("u_retry_found", f.loaded(DraftLoad.Found(D)) == DraftNote.FOUND && f.kept == DraftKept.OFFER)
    val g = DraftFlow().apply { startLoad(); loaded(DraftLoad.Unavailable) }
    check("u_discard_deletes", g.discardOffer() && g.kept == DraftKept.NONE && g.canWrite)
    val h = DraftFlow().apply { startLoad(); loaded(DraftLoad.Unavailable) }
    h.wrote()
    check("u_wrote_ignored", h.kept == DraftKept.UNKNOWN)
}

/** SHOULD-3: Edit's switch to sudo re-read the file. */
private fun rootUpgrade() {
    check("ru_same_clean", DraftFlow.rootUpgrade(A, A, false) == RootUpgrade.SAME)
    check("ru_same_unsaved", DraftFlow.rootUpgrade(A, A, true) == RootUpgrade.SAME)
    check("ru_changed_clean_reload", DraftFlow.rootUpgrade(A, B, false) == RootUpgrade.RELOAD)
    check("ru_changed_unsaved_keep", DraftFlow.rootUpgrade(A, B, true) == RootUpgrade.KEEP_TEXT)
}

/** NIT-5: only roguard03's exact messages are logged. */
private fun roLog() {
    fun ok(m: String) = EditorChecks.roLogMessage("read_only", m) == m
    fun no(m: String, code: String = "read_only") = EditorChecks.roLogMessage(code, m) == null
    check("ro_dropped_1", ok("edit dropped: read-only (1 dropped)"))
    check("ro_dropped_9_digits", ok("edit dropped: read-only (123456789 dropped)"))
    check("ro_insert", ok("insert ignored: read-only"))
    check("ro_replace", ok("replace ignored: read-only"))
    check("ro_10_digits_no", no("edit dropped: read-only (1234567890 dropped)"))
    check("ro_no_count_no", no("edit dropped: read-only ( dropped)"))
    check("ro_suffix_no", no("insert ignored: read-only password=hunter2"))
    check("ro_prefix_no", no("server { insert ignored: read-only"))
    check("ro_newline_no", no("insert ignored: read-only\n"))
    check("ro_case_no", no("Insert ignored: read-only"))
    check("ro_empty_no", no(""))
    check("ro_other_code_no", no("insert ignored: read-only", code = "init_failed"))
}

/** NIT-6: Reconnect lands only on the server the text came from. */
private fun reconnect() {
    val home = EditorChecks.direct("Box3.Example.org", 22, "admin")
    check("t_case_dot_same", EditorChecks.sameTarget(home, EditorChecks.direct("box3.example.org.", 22, "admin")))
    check("t_port_differs", !EditorChecks.sameTarget(home, EditorChecks.direct("box3.example.org", 2222, "admin")))
    check("t_host_differs", !EditorChecks.sameTarget(home, EditorChecks.direct("box4.example.org", 22, "admin")))
    check("t_user_differs", !EditorChecks.sameTarget(home, EditorChecks.direct("box3.example.org", 22, "root")))
    check("t_user_blank_same", EditorChecks.sameTarget(home, EditorChecks.direct("box3.example.org", 22, "")))
    val acc = EditorChecks.access("SSH.Example.org", "admin")
    check("t_access_same", EditorChecks.sameTarget(acc, EditorChecks.access("ssh.example.org", "admin")))
    check("t_access_vs_direct", !EditorChecks.sameTarget(acc, EditorChecks.direct("ssh.example.org", 22, "admin")))
    check("t_access_other", !EditorChecks.sameTarget(acc, EditorChecks.access("ssh2.example.org", "admin")))

    val moved = EditorChecks.direct("other.example.org", 22, "admin")
    val blank = EditorChecks.direct("box3.example.org", 22, "")
    fun c(stored: EditorChecks.Target?, copy: EditorChecks.Target?, origin: EditorChecks.Target?, open: Boolean = true) =
        EditorChecks.reconnectChoice(open, stored, copy, origin)
    check("rc_stored_same", c(home, home, home) == Reconnect.STORED)
    check("rc_stored_moved", c(moved, home, home) == Reconnect.MOVED)
    check("rc_stored_port_moved", c(EditorChecks.direct("box3.example.org", 2222, "admin"), home, home) == Reconnect.MOVED)
    check("rc_stored_route_moved", c(EditorChecks.access("ssh.example.org", "admin"), home, home) == Reconnect.MOVED)
    check("rc_stored_user_moved", c(EditorChecks.direct("box3.example.org", 22, "root"), home, home) == Reconnect.MOVED)
    check("rc_host_deleted_copy", c(null, home, home) == Reconnect.SESSION_COPY)
    check("rc_host_deleted_copy_other_refuse", c(null, moved, home) == Reconnect.REFUSE)
    check("rc_stored_blank_user_copy", c(blank, home, home) == Reconnect.SESSION_COPY)
    check("rc_stored_blank_copy_blank_refuse", c(blank, blank, home) == Reconnect.REFUSE)
    check("rc_no_origin_copy_ref_same", c(home, home, null) == Reconnect.STORED)
    check("rc_no_origin_copy_ref_moved", c(moved, home, null) == Reconnect.MOVED)
    check("rc_no_origin_no_copy_refuse", c(home, null, null) == Reconnect.REFUSE)
    check("rc_access_informational_change", c(EditorChecks.access("ssh.example.org", "admin"), acc, acc) == Reconnect.STORED)
    // no file open (pre-drafts03 rules)
    check("rc_closed_stored", c(moved, home, home, open = false) == Reconnect.STORED)
    check("rc_closed_copy", c(blank, home, null, open = false) == Reconnect.SESSION_COPY)
    check("rc_closed_refuse", c(null, null, null, open = false) == Reconnect.REFUSE)
}

fun main() {
    lifecycle()
    offerSurvives()
    restoreRules()
    unavailable()
    rootUpgrade()
    roLog()
    reconnect()
    val total = passed + failed
    println("DRAFTS03 FLOW JVM: $passed/$total passed")
    if (failed > 0) System.exit(1)
}
