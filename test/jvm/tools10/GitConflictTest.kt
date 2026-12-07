package com.lulabs.consolu.ui.git.model

import com.lulabs.consolu.core.edit.DiffKind
import com.lulabs.consolu.core.ws.GitArea
import com.lulabs.consolu.core.ws.GitEntry
import kotlin.system.exitProcess

// Lane tools10 (Consolu 1.0): pure-JVM tests of the Git view's 1.0 logic — M9 (a conflict file's combined diff is shown, never
// "No text changes"), N-1 (an untracked symlink's target is display-cleaned and never opened). No JUnit: run by
// tools/tools10_test.sh (main → "TOOLS10 GIT: N/N passed", exit 1 on fail). The diff texts are git 2.43.0's real output for
// a merge with a both-modified, a both-added and a deleted-by-them path (made in /tmp by the lane, 15 Nov 2026).

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private val UU = """diff --cc conflict.txt
index e86f786,60b2c59..0000000
--- a/conflict.txt
+++ b/conflict.txt
@@@ -1,5 -1,5 +1,9 @@@
  line 1
  line 2
++<<<<<<< HEAD
 +line 3 main side
++=======
+ line 3 feature side
++>>>>>>> feature
  line 4
  line 5
"""

private val AA = """diff --cc both.txt
index ba2906d,c774709..0000000
--- a/both.txt
+++ b/both.txt
@@@ -1,1 -1,1 +1,5 @@@
++<<<<<<< HEAD
 +main
++=======
+ feat
++>>>>>>> feature
"""

private const val UD = "* Unmerged path gone.txt\n"

/** A 3-parent (octopus) combined hunk with a line removed from one parent and two conflicts. */
private val OCTO = """diff --cc a.txt
@@@@ -1,3 -1,3 -1,3 +1,9 @@@@
   one
-  two
+++<<<<<<< ours
++ three-a
+++=======
+  three-b
+++>>>>>>> theirs
+++<<<<<<< ours
+++>>>>>>> theirs
"""

fun main() {
    // ---- M9: both modified (UU)
    val p = UnifiedDiff.parse(UU)
    val ls = p.diff.hunks.flatMap { it.lines }
    check("uu_combined_has_hunk", p.combined && p.diff.hunks.size == 1 && ls.size == 9) { "combined=${p.combined} hunks=${p.diff.hunks.size} lines=${ls.size}" }
    check("uu_not_identical", !p.diff.identical)
    check("uu_kinds", ls.map { it.kind } == listOf(DiffKind.SAME, DiffKind.SAME, DiffKind.ADD, DiffKind.ADD, DiffKind.ADD, DiffKind.ADD, DiffKind.ADD,
        DiffKind.SAME, DiffKind.SAME)) { ls.map { it.kind }.toString() }
    check("uu_text_without_columns", ls[2].text == "<<<<<<< HEAD" && ls[3].text == "line 3 main side" && ls[5].text == "line 3 feature side" &&
        ls[0].text == "line 1") { ls.map { it.text }.toString() }
    check("uu_new_numbers", ls.map { it.newNo } == (1..9).toList()) { ls.map { it.newNo }.toString() }
    // old numbers = the first parent's (HEAD holds "line 3 main side" at 3, so "line 4" is its line 4)
    check("uu_old_numbers_context", ls[0].oldNo == 1 && ls[1].oldNo == 2 && ls[7].oldNo == 4 && ls[8].oldNo == 5) {
        ls.map { it.oldNo }.toString() }
    check("uu_counts", p.added == 5 && p.removed == 0) { "added=${p.added} removed=${p.removed}" }
    check("uu_markers", p.conflictMarkers == 1 && p.firstConflictLine == 3) { "markers=${p.conflictMarkers} first=${p.firstConflictLine}" }
    check("uu_open_at_conflict", GitOpen.line(p) == 3)
    val uuEntry = GitEntry(GitArea.CONFLICT, "conflict.txt", null, "UU")
    check("uu_never_no_diff", !GitOpen.unmergedNoDiff(uuEntry, p))

    // ---- both added (AA)
    val a = UnifiedDiff.parse(AA)
    check("aa_hunk", a.combined && a.diff.hunks.size == 1 && a.added == 5 && a.conflictMarkers == 1 && a.firstConflictLine == 1) {
        "combined=${a.combined} added=${a.added} markers=${a.conflictMarkers} first=${a.firstConflictLine}" }

    // ---- deleted by them (UD): git prints only "* Unmerged path" — the page says it's unmerged, not "No text changes"
    val d = UnifiedDiff.parse(UD)
    check("ud_no_hunks_says_unmerged", d.diff.hunks.isEmpty() && GitOpen.unmergedNoDiff(GitEntry(GitArea.CONFLICT, "gone.txt", null, "UD"), d))
    check("ud_open_line_1", GitOpen.line(d) == 1)
    check("not_conflict_keeps_no_diff", !GitOpen.unmergedNoDiff(GitEntry(GitArea.CHANGED, "x", null, "M"), d))

    // ---- octopus (3 parents): '-' in a column = removed, '+' anywhere = added, spaces = context
    val o = UnifiedDiff.parse(OCTO)
    val ol = o.diff.hunks.flatMap { it.lines }
    check("octo_kinds", o.combined && ol.size == 9 && ol[0].kind == DiffKind.SAME && ol[1].kind == DiffKind.DEL && ol[2].kind == DiffKind.ADD &&
        o.removed == 1 && o.added == 7 && o.diff.stats.changed == 1 && o.conflictMarkers == 2 && o.firstConflictLine == 2) {
        "n=${ol.size} kinds=${ol.map { it.kind }} removed=${o.removed} changed=${o.diff.stats.changed} markers=${o.conflictMarkers} first=${o.firstConflictLine}" }
    check("octo_del_old_number", ol[1].oldNo == 2 && ol[1].newNo == 0 && ol[1].text == "two") { "${ol[1]} '${ol[1].text}'" }

    // ---- an ordinary diff is unchanged by the combined parser
    val plain = UnifiedDiff.parse("diff --git a/x b/x\n--- a/x\n+++ b/x\n@@ -1,2 +1,2 @@\n a\n-b\n+c\n")
    check("plain_unchanged", !plain.combined && plain.diff.hunks.size == 1 && plain.diff.stats.changed == 1 && plain.conflictMarkers == 0 &&
        plain.firstConflictLine == 0 && GitOpen.line(plain) == 2) { "changed=${plain.diff.stats.changed} line=${GitOpen.line(plain)}" }
    // a marker in an ordinary diff (a file with leftover markers, not unmerged) is not counted: only combined hunks count
    val left = UnifiedDiff.parse("diff --git a/x b/x\n--- a/x\n+++ b/x\n@@ -1 +1,2 @@\n a\n+<<<<<<< HEAD\n")
    check("plain_markers_not_counted", left.conflictMarkers == 0)
    // a malformed combined header (parents ≠ ranges) is not taken as a hunk
    val bad = UnifiedDiff.parse("diff --cc x\n@@@ -1,1 +1,1 @@@\n  a\n")
    check("cc_bad_header_ignored", bad.diff.hunks.isEmpty())
    // a cut combined diff drops the cut last line
    val cut = UnifiedDiff.parse(UU.dropLast(4), cut = true)
    check("cc_cut_last_line", cut.cut && cut.diff.hunks.flatMap { it.lines }.size == 8) { "${cut.diff.hunks.flatMap { it.lines }.size}" }

    // ---- N-1: an untracked symlink's target as shown (display cleaning only; never opened)
    check("link_plain", GitLink.shown("../shared/config.yml") == "../shared/config.yml")
    check("link_controls_replaced", GitLink.shown("a\u001b[31mb\u0007c") == "a\uFFFD[31mb\uFFFDc") { GitLink.shown("a\u001b[31mb\u0007c") }
    check("link_bidi_replaced", GitLink.shown("evil\u202Etxt.exe") == "evil\uFFFDtxt.exe")
    check("link_invisible_replaced", GitLink.shown("a\u2028b\u200Bc\uFEFF") == "a\uFFFDb\uFFFDc\uFFFD")
    check("link_cjk_kept", GitLink.shown("/srv/設定/目標") == "/srv/設定/目標")
    val long = "x".repeat(GitLink.MAX + 10)
    check("link_capped", GitLink.shown(long).length == GitLink.MAX + 1 && GitLink.shown(long).endsWith("…"))
    check("link_never_opened", !GitLink.canOpen())
    check("stderr_keeps_lines", GitLink.shownMultiline("fatal: x\r\n\tline\u001b") == "fatal: x\n\tline\uFFFD") {
        GitLink.shownMultiline("fatal: x\r\n\tline\u001b") }

    println("TOOLS10 GIT: $passed/${passed + failed} passed")
    if (failed > 0) exitProcess(1)
}
