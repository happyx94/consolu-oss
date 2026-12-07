package com.lulabs.consolu.ui.git.model

import com.lulabs.consolu.core.edit.DiffKind
import com.lulabs.consolu.core.ws.GitArea
import com.lulabs.consolu.core.ws.GitEntry
import com.lulabs.consolu.core.ws.GitParser
import com.lulabs.consolu.core.ws.GitRelTime
import com.lulabs.consolu.core.ws.GitStatus

// Lane tools05: pure-JVM test of ui/git/model (UnifiedDiff, GitModel) over ws-core05's GitParser. No JUnit: run by
// tools/tools05_test.sh (main → "TOOLS05 GIT: N/N passed", exit 1 on fail).

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private const val DIFF = """diff --git a/src/a.txt b/src/a.txt
index 1111111..2222222 100644
--- a/src/a.txt
+++ b/src/a.txt
@@ -1,4 +1,5 @@
 one
-two
+TWO
+two and a half
 three
 four
@@ -10,2 +11,2 @@ fn x()
 ten
-eleven
\ No newline at end of file
+eleven!
\ No newline at end of file
"""

fun main() {
    // ---- unified diff → DiffResult
    val p = UnifiedDiff.parse(DIFF)
    val d = p.diff
    check("hunks_2", d.hunks.size == 2) { "${d.hunks.size}" }
    val h1 = d.hunks[0]
    check("hunk1_header", h1.oldStart == 1 && h1.oldCount == 4 && h1.newStart == 1 && h1.newCount == 5)
    check("hunk1_kinds", h1.lines.map { it.kind } == listOf(DiffKind.SAME, DiffKind.DEL, DiffKind.ADD, DiffKind.ADD, DiffKind.SAME, DiffKind.SAME)) {
        "${h1.lines.map { it.kind }}" }
    check("hunk1_numbers", h1.lines.map { it.oldNo to it.newNo } == listOf(1 to 1, 2 to 0, 0 to 2, 0 to 3, 3 to 4, 4 to 5)) {
        "${h1.lines.map { it.oldNo to it.newNo }}" }
    check("hunk1_text", h1.lines[2].text == "TWO" && h1.lines[0].text == "one")
    // "two" → "TWO" share no chars: LineDiff.intraline shows that as a whole-line change (no marks), like the 0.3 Review
    check("intraline_too_different_no_marks", h1.lines[1].marks.isEmpty() && h1.lines[2].marks.isEmpty()) {
        "${h1.lines[1].marks} ${h1.lines[2].marks}" }
    run {
        val near = UnifiedDiff.parse("diff --git a/c.conf b/c.conf\n--- a/c.conf\n+++ b/c.conf\n@@ -1,2 +1,2 @@\n" +
            " server {\n-    listen 8080;\n+    listen 8081;\n").diff.hunks[0].lines
        check("intraline_marks", near[1].marks.isNotEmpty() && near[2].marks.isNotEmpty() &&
            near[1].marks.all { it.first >= 11 } && near[2].marks.all { it.first >= 11 }) { "${near[1].marks} ${near[2].marks}" }
        check("intraline_unpaired_add_unmarked", h1.lines[3].marks.isEmpty())
    }
    check("hunk2_start", d.hunks[1].newStart == 11 && d.hunks[1].lines.first().newNo == 11)
    check("first_changed_line", d.firstNewLine == 2) { "${d.firstNewLine}" }
    check("no_newline_both", !d.oldEndsWithNewline && !d.newEndsWithNewline)
    check("stats", d.stats.changed == 2 && d.stats.added == 1 && d.stats.removed == 0) { "${d.stats}" }
    check("counts", p.added == 3 && p.removed == 2 && !p.binary && !p.newFile && !p.deleted && !p.cut)
    check("open_line", GitOpen.line(d) == 2 && GitOpen.line(null) == 1)

    val nf = UnifiedDiff.parse("diff --git a/n.txt b/n.txt\nnew file mode 100644\nindex 0000000..e69de29\n--- /dev/null\n+++ b/n.txt\n@@ -0,0 +1,2 @@\n+a\n+b\n")
    check("new_file", nf.newFile && nf.added == 2 && nf.diff.hunks.single().lines.map { it.newNo } == listOf(1, 2) && nf.diff.firstNewLine == 1)
    val del = UnifiedDiff.parse("diff --git a/g.txt b/g.txt\ndeleted file mode 100644\n--- a/g.txt\n+++ /dev/null\n@@ -1 +0,0 @@\n-gone\n")
    check("deleted_file", del.deleted && del.removed == 1 && del.diff.hunks.single().lines.single().oldNo == 1)
    val bin = UnifiedDiff.parse("diff --git a/x.png b/x.png\nindex 1..2 100644\nBinary files a/x.png and b/x.png differ\n")
    check("binary", bin.binary && bin.diff.hunks.isEmpty() && bin.diff.identical)
    val ren = UnifiedDiff.parse("diff --git a/old.txt b/new.txt\nsimilarity index 100%\nrename from old.txt\nrename to new.txt\n")
    check("rename_only", ren.renameFrom == "old.txt" && ren.renameTo == "new.txt" && ren.diff.hunks.isEmpty())
    val mode = UnifiedDiff.parse("diff --git a/run.sh b/run.sh\nold mode 100644\nnew mode 100755\n")
    check("mode_only", mode.modeOnly && mode.oldMode == "100644" && mode.newMode == "100755")
    val cutText = DIFF.substring(0, DIFF.indexOf("+two and") + 6) // cut inside "+two and a half"
    val cut = UnifiedDiff.parse(cutText, cut = true)
    check("cut_drops_partial_line", cut.cut && cut.diff.approximate && cut.diff.hunks.single().lines.last().text == "TWO") {
        "${cut.diff.hunks.map { h -> h.lines.map { it.text } }}" }
    var threw = false
    try {
        for (g in listOf("", "garbage\n@@ nonsense\n+x", "@@ -a,b +c,d @@\n+x\n", "\\ No newline\n", "@@ -1 +1 @@\n" + "\u0000".repeat(10))) {
            UnifiedDiff.parse(g); UnifiedDiff.parse(g, cut = true)
        }
    } catch (e: Throwable) { threw = true }
    check("garbage_never_throws", !threw)
    val crlf = UnifiedDiff.parse("@@ -1 +1 @@\r\n-a\r\n+b\r\n")
    check("crlf_lines", crlf.diff.hunks.single().lines.map { it.text } == listOf("a", "b"))
    val two = UnifiedDiff.parse(DIFF + "diff --git a/z b/z\n@@ -1 +1 @@\n-q\n+r\n")
    check("one_file_per_parse", two.diff.hunks.size == 2)

    // big rewrite: marks are capped (no slow path), numbers still right
    val big = StringBuilder("@@ -1,3000 +1,3000 @@\n")
    for (i in 1..3000) big.append("-old line $i with some text\n")
    for (i in 1..3000) big.append("+new line $i with some text\n")
    val t0 = System.nanoTime()
    val bp = UnifiedDiff.parse(big.toString())
    val ms = (System.nanoTime() - t0) / 1e6
    check("big_rewrite_parse", bp.diff.stats.changed == 3000 && bp.diff.hunks.single().lines.size == 6000 &&
        bp.diff.hunks.single().lines[3000 + UnifiedDiff.MARK_PAIRS].marks.isEmpty()) { "${bp.diff.stats}" }
    println("PERF git_big_rewrite_6000_lines_parse_ms=${"%.1f".format(ms)}")

    // ---- untracked as all-added
    val ua = UnifiedDiff.allAdded("a\nb\n")
    check("untracked_all_added", ua.hunks.single().lines.map { it.kind to it.newNo } == listOf(DiffKind.ADD to 1, DiffKind.ADD to 2) &&
        ua.newEndsWithNewline && ua.stats.added == 2 && ua.firstNewLine == 1)
    check("untracked_no_final_nl", !UnifiedDiff.allAdded("x").newEndsWithNewline && UnifiedDiff.allAdded("x").hunks.single().lines.size == 1)
    check("untracked_empty", UnifiedDiff.allAdded("").identical)

    // ---- status → sections
    val st = ("/srv/proj\n@@last\nFix bug\u001f3 hours ago\n@@status\n" +
        "# branch.oid 0123456789abcdef0123456789abcdef01234567\u0000# branch.head main\u0000# branch.upstream origin/main\u0000# branch.ab +2 -1\u0000" +
        "1 .M N... 100644 100644 100644 h1 h2 src/a.txt\u0000" +
        "1 M. N... 100644 100644 100644 h1 h2 b.txt\u0000" +
        "1 MM N... 100644 100644 100644 h1 h2 c d.txt\u0000" +
        "u UU N... 100644 100644 100644 100644 h1 h2 h3 conf.txt\u0000" +
        "? new.txt\u0000" +
        "2 R. N... 100644 100644 100644 h1 h2 R100 renamed.txt\u0000orig.txt\u0000").toByteArray()
    val gs = GitParser.status(st, 0)
    check("status_entries_7", gs.entries.size == 7 && gs.total == 7) { "${gs.entries}" }
    val rows = GitSections.rows(gs)
    val heads = rows.filterIsInstance<GitSections.Row.Head>()
    check("section_order_counts", heads.map { it.area to it.count } ==
        listOf(GitArea.CONFLICT to 1, GitArea.STAGED to 3, GitArea.CHANGED to 2, GitArea.UNTRACKED to 1)) { "$heads" }
    check("rows_11", rows.size == 11) { "${rows.size}" }
    val files = rows.filterIsInstance<GitSections.Row.File>()
    check("badges_text", files.map { GitBadges.letter(it.badge) } == listOf("!", "M", "M", "R", "M", "M", "?")) {
        "${files.map { it.badge }}" }
    check("rename_orig", files.first { it.badge == GitBadge.RENAMED }.entry.origPath == "orig.txt")
    check("name_dir_split", files.first { it.entry.path == "src/a.txt" }.let { it.name == "a.txt" && it.dir == "src" })
    check("conflict_kind", GitBadges.conflict("UU") == ConflictKind.BOTH_MODIFIED && GitBadges.conflict("DU") == ConflictKind.DELETED_BY_US &&
        GitBadges.conflict("XX") == ConflictKind.OTHER)
    val colR = GitSections.rows(gs, setOf(GitArea.STAGED))
    check("collapse_staged", colR.size == 8 && (colR[2] as GitSections.Row.Head).collapsed) { "${colR.size}" }
    check("not_clean", !GitSections.clean(gs))
    val capped = GitStatus(gs.repo, gs.entries, 5000, 6000)
    check("status_cap_note", (GitSections.rows(capped).last() as? GitSections.Row.Capped)?.let { it.shown == 7 && it.total == 6000 } == true)
    val clean = GitParser.status("/srv/proj\n@@last\n\n@@status\n# branch.oid (initial)\u0000# branch.head main\u0000".toByteArray(), 0)
    check("clean_repo", GitSections.clean(clean) && GitSections.rows(clean).isEmpty())

    // ---- header
    val hd = GitHeaderModel.of(gs.repo!!)
    check("header_name_branch", hd.name == "proj" && hd.branch == "main" && hd.detachedAt == null)
    check("header_ahead_behind", hd.ahead == 2 && hd.behind == 1 && hd.upstream == "origin/main" && !hd.upstreamGone && !GitHeaderModel.inSync(hd))
    check("header_last_commit", hd.subject == "Fix bug" && hd.rel == GitRelTime(3, GitRelTime.Unit.HOUR)) { "${hd.rel}" }
    val det = GitParser.status("/srv/x\n@@last\n\n@@status\n# branch.oid abcdef0123456789\u0000# branch.head (detached)\u0000".toByteArray(), 0)
    val hdd = GitHeaderModel.of(det.repo!!)
    check("header_detached", hdd.branch == null && hdd.detachedAt == "abcdef012345" && hdd.upstream == null && hdd.name == "x") { "$hdd" }
    val rootTop = GitHeaderModel.of(det.repo!!.copy(top = "/"))
    check("header_root_top", rootTop.name == "/")

    // ---- open in editor
    check("open_abs", GitOpen.abs("/srv/proj", "src/a.txt") == "/srv/proj/src/a.txt" && GitOpen.abs("/srv/proj/", "x") == "/srv/proj/x")
    check("open_not_deleted", !GitOpen.canOpen(GitEntry(GitArea.CHANGED, "a", null, "D")) && GitOpen.canOpen(GitEntry(GitArea.CHANGED, "a", null, "M")) &&
        !GitOpen.canOpen(GitEntry(GitArea.CONFLICT, "a", null, "DD")) && GitOpen.canOpen(GitEntry(GitArea.UNTRACKED, "a", null, "?")))
    check("diff_source", GitOpen.source(GitEntry(GitArea.STAGED, "a", null, "M")) == GitOpen.Source.STAGED &&
        GitOpen.source(GitEntry(GitArea.CONFLICT, "a", null, "UU")) == GitOpen.Source.WORKTREE &&
        GitOpen.source(GitEntry(GitArea.UNTRACKED, "a", null, "?")) == GitOpen.Source.UNTRACKED)

    // ---- show → stat + per-file patches
    val show = "0123456789abcdef0123456789abcdef01234567\u001f0123456\u001fLu\u001f2 days ago\u001fAdd things\u001e\n" +
        " a.txt | 2 +-\n b.txt | 1 +\n 2 files changed, 2 insertions(+), 1 deletion(-)\n\n" +
        "diff --git a/a.txt b/a.txt\nindex 1..2 100644\n--- a/a.txt\n+++ b/a.txt\n@@ -1 +1 @@\n-x\n+y\n" +
        "diff --git a/b.txt b/b.txt\nnew file mode 100644\n--- /dev/null\n+++ b/b.txt\n@@ -0,0 +1 @@\n+z\n"
    val sp = GitShowModel.of(show, false)
    check("show_commit", sp.commit?.subject == "Add things" && sp.commit?.short == "0123456") { "${sp.commit}" }
    check("show_stat_3", sp.stat.size == 3) { "${sp.stat}" }
    check("show_files", sp.files.map { it.path } == listOf("a.txt", "b.txt") && sp.files[0].parsed.diff.stats.changed == 1 && sp.files[1].parsed.newFile) {
        "${sp.files.map { it.path }}" }
    val spCut = GitShowModel.of(show.substring(0, show.length - 2), true)
    check("show_cut_last_file", spCut.cut && spCut.files.last().parsed.cut && !spCut.files.first().parsed.cut)
    check("show_garbage", GitShowModel.of("nonsense", false).files.isEmpty())

    // ---- history
    val log = GitParser.log("0123456789abcdef0123456789abcdef01234567\u001f0123456\u001fLu\u001f5 minutes ago\u001fFirst\u001e\n" +
        "89abcdef0123456789abcdef0123456789abcdef\u001f89abcde\u001fLu\u001f2 years, 3 months ago\u001fOld\u001e\n")
    check("history_rows", log.size == 2 && GitHistory.rel(log[0]) == GitRelTime(5, GitRelTime.Unit.MINUTE) &&
        GitHistory.rel(log[1]) == GitRelTime(2, GitRelTime.Unit.YEAR, 3, GitRelTime.Unit.MONTH)) { "$log" }

    // ---- rev 3 R2: the builders' refusal of an unsafe filter driver name → plain words (exit 3)
    run {
        val f = GitParser.failure("fatal: unsafe filter driver name\n".toByteArray(), "", 3, "/srv/repo")
        check("filter_refusal_is_error", f is com.lulabs.consolu.core.ws.GitProbe.Error) { "$f" }
        check("filter_refusal_detected", f is com.lulabs.consolu.core.ws.GitProbe.Error && GitFilterGuard.refused(f.text)) { "$f" }
        check("filter_other_error_not_refusal", !GitFilterGuard.refused("fatal: not a git repository") && !GitFilterGuard.refused(null))
    }

    // ---- C15 F1 (emulator vc32): a capped diff/show is "too large", never git's "error" from the cut pipe
    run {
        val cap = 1 shl 20
        val sb = StringBuilder("diff --git a/big/big-diff.log b/big/big-diff.log\nindex f839784..ef1395d 100644\n--- a/big/big-diff.log\n+++ b/big/big-diff.log\n@@ -1,10240 +1,10240 @@\n")
        var i = 1
        while (sb.length < cap) { sb.append("-%06d alpha 0000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000\n".format(i)); i++ }
        val big = sb.toString().toByteArray().copyOf(cap)
        val f = GitParser.failure(big, "", 141, "/srv/repo")   // SIGPIPE-style exit once the reader stopped at the cap
        check("cap_old_order_bug_reproduced", f is com.lulabs.consolu.core.ws.GitProbe.Error) { "$f" }
        check("cap_wins_over_failure", GitCap.outcome(truncated = true, size = big.size, cap = cap, failed = f != null) == GitCap.Outcome.TOO_LARGE)
        check("cap_size_only", GitCap.outcome(false, cap, cap, true) == GitCap.Outcome.TOO_LARGE && GitCap.capped(cap, cap))
        check("cap_under_failure", GitCap.outcome(false, 120, cap, true) == GitCap.Outcome.FAILURE && !GitCap.capped(cap - 1, cap))
        // review-sec-vc33 NIT 1: truncated is set when EITHER stream passes the cap; a short stdout = stderr overflow.
        check("cap_stderr_overflow_is_error", GitCap.outcome(true, 120, cap, true) == GitCap.Outcome.CUT_ERROR &&
            GitCap.stderrCut(true, 120, cap) && !GitCap.capped(120, cap))
        check("cap_full_stdout_not_stderr_cut", !GitCap.stderrCut(true, cap, cap) && !GitCap.stderrCut(false, 120, cap) &&
            GitCap.outcome(true, cap - 1, cap, false) == GitCap.Outcome.CUT_ERROR)
        check("cap_under_parse", GitCap.outcome(false, cap - 1, cap, false) == GitCap.Outcome.PARSE)
        val refusal = GitParser.failure("fatal: unsafe filter driver name\n".toByteArray(), "", 3, "/srv/repo")
        check("cap_refusal_still_failure", refusal != null && GitCap.outcome(false, 33, cap, refusal != null) == GitCap.Outcome.FAILURE)
    }

    println("TOOLS05 GIT: $passed/${passed + failed} passed")
    if (failed > 0) System.exit(1)
}
