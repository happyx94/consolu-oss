package com.lulabs.consolu.ui.git.model

import com.lulabs.consolu.core.edit.DiffKind
import com.lulabs.consolu.core.edit.DiffLine
import com.lulabs.consolu.core.edit.DiffResult
import com.lulabs.consolu.core.edit.DiffStats
import com.lulabs.consolu.core.edit.Hunk
import com.lulabs.consolu.core.edit.LineDiff

/*
 * Consolu 0.5 "Workspace" — Git view (W-9), lane tools05: `git diff` / one `git show` file patch (unified diff text, as
 * GitCommands prints it: --no-color --no-ext-diff --no-textconv) → core/edit DiffResult for the 0.3 DiffView (read-only),
 * plus the file-level facts the page states in words (new / deleted / renamed / mode change / binary). Pure Kotlin, no
 * android.* (tests: test/jvm/tools05/GitModelTest.kt). Never throws on any input.
 */
data class ParsedDiff(
    val diff: DiffResult,
    val binary: Boolean,
    val newFile: Boolean,
    val deleted: Boolean,
    val renameFrom: String?,
    val renameTo: String?,
    /** Only the file mode changed ("old mode 100644" / "new mode 100755", no hunks). */
    val modeOnly: Boolean,
    val oldMode: String?,
    val newMode: String?,
    /** The text was cut by the output cap: the last hunk may be incomplete. */
    val cut: Boolean,
    val added: Int,
    val removed: Int,
    /**
     * M9 (1.0, tools10): a combined diff (`diff --cc`, `@@@ … @@@` hunks) — what `git diff` prints for an unmerged (conflict)
     * path. Each line is shown as one row: added when any parent column says `+`, removed when any says `-`, else context.
     */
    val combined: Boolean = false,
    /** M9: result lines that open a conflict (`<<<<<<<`), counted in the diff's added/context lines. */
    val conflictMarkers: Int = 0,
    /** M9: the result (work-tree) line number of the first `<<<<<<<` line, or 0 when there is none. */
    val firstConflictLine: Int = 0,
)

object UnifiedDiff {
    /** Longest line (chars) that gets intraline marks; longer pairs are shown as whole-line changes. */
    const val MARK_MAX = 400
    /** At most this many −/+ pairs per change block get intraline marks (keeps a huge rewrite cheap). */
    const val MARK_PAIRS = 200

    private val HUNK = Regex("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@")
    /** M9: a combined hunk, `@@@ -a,b -c,d +e,f @@@` (one `-` range per parent; N parents = N + 1 `@`). */
    private val HUNK_CC = Regex("^(@{3,}) ((?:-\\d+(?:,\\d+)? )+)\\+(\\d+)(?:,(\\d+))? @{3,}")
    private val RANGE = Regex("-(\\d+)(?:,(\\d+))?")
    /** git's conflict-marker size is 7 by default (`conflict-marker-size` can change it; then they aren't counted). */
    const val CONFLICT_OPEN = "<<<<<<<"

    fun parse(text: String, cut: Boolean = false): ParsedDiff {
        var lines = text.split('\n')
        if (lines.isNotEmpty() && lines.last().isEmpty()) lines = lines.dropLast(1)
        if (cut && lines.isNotEmpty() && !text.endsWith("\n")) lines = lines.dropLast(1) // a cut last line
        var binary = false; var newFile = false; var deleted = false
        var renameFrom: String? = null; var renameTo: String? = null
        var oldMode: String? = null; var newMode: String? = null
        var oldNl = true; var newNl = true
        val hunks = ArrayList<Hunk>()
        var cur: MutableList<DiffLine>? = null
        var hOld = 0; var hOldN = 0; var hNew = 0; var hNewN = 0
        var oNo = 0; var nNo = 0
        var lastKind: DiffKind? = null
        var files = 0
        // M9: combined-diff state — parents in this hunk (0 = an ordinary diff), per-parent old line counters
        var combined = false
        var parents = 0
        var pNo = IntArray(0)
        var markers = 0; var firstMarker = 0

        fun close() {
            val c = cur ?: return
            hunks.add(Hunk(hOld, hOldN, hNew, hNewN, if (parents > 0) c else mark(c)))
            cur = null
        }

        for (raw in lines) {
            val l = raw.removeSuffix("\r")
            if (l.startsWith("diff --git ") || l.startsWith("diff --cc ") || l.startsWith("diff --combined ")) {
                close(); files++
                if (files > 1) break // one file per parse (git diff -- <one path>; show passes one chunk)
                if (!l.startsWith("diff --git ")) combined = true
                continue
            }
            val m = if (l.startsWith("@@")) HUNK.find(l) else null
            if (m != null) {
                close()
                parents = 0
                hOld = m.groupValues[1].toIntOrNull() ?: 0
                hOldN = m.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 1
                hNew = m.groupValues[3].toIntOrNull() ?: 0
                hNewN = m.groupValues[4].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 1
                oNo = hOld; nNo = hNew
                cur = ArrayList()
                lastKind = null
                continue
            }
            val mc = if (l.startsWith("@@@")) HUNK_CC.find(l) else null
            if (mc != null) {
                val ranges = RANGE.findAll(mc.groupValues[2]).toList()
                val n = mc.groupValues[1].length - 1
                if (n >= 2 && ranges.size == n) {
                    close()
                    combined = true; parents = n
                    pNo = IntArray(n) { k -> ranges[k].groupValues[1].toIntOrNull() ?: 0 }
                    hOld = pNo[0]
                    hOldN = ranges[0].groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 1
                    hNew = mc.groupValues[3].toIntOrNull() ?: 0
                    hNewN = mc.groupValues[4].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 1
                    nNo = hNew
                    cur = ArrayList()
                    lastKind = null
                    continue
                }
            }
            val c = cur
            if (c == null) {
                when {
                    l.startsWith("new file mode") -> { newFile = true; newMode = l.substringAfter("new file mode").trim() }
                    l.startsWith("deleted file mode") -> { deleted = true; oldMode = l.substringAfter("deleted file mode").trim() }
                    l.startsWith("old mode ") -> oldMode = l.substring(9).trim()
                    l.startsWith("new mode ") -> newMode = l.substring(9).trim()
                    l.startsWith("rename from ") -> renameFrom = l.substring(12)
                    l.startsWith("rename to ") -> renameTo = l.substring(10)
                    l.startsWith("Binary files ") || l == "GIT binary patch" -> binary = true
                }
                continue
            }
            if (parents > 0) {
                // M9: N prefix columns, one per parent: any '-' = only in a parent (removed), any '+' = in the result but not
                // in that parent (added), all spaces = context. A line that doesn't fit ends the hunk.
                if (l.startsWith("\\")) {
                    when (lastKind) { DiffKind.DEL -> oldNl = false; DiffKind.ADD -> newNl = false; DiffKind.SAME -> { oldNl = false; newNl = false }; null -> {} }
                    continue
                }
                val cols = if (l.length >= parents) l.substring(0, parents) else if (l.isEmpty()) " ".repeat(parents) else null
                if (cols == null || cols.any { it != ' ' && it != '+' && it != '-' } || ('+' in cols && '-' in cols)) { close(); continue }
                val body = if (l.length >= parents) l.substring(parents) else ""
                val minus = '-' in cols
                val plus = '+' in cols
                // the old number shown = the first parent that holds the line
                var shownOld = 0
                for (k in 0 until parents) {
                    val inP = cols[k] == '-' || (cols[k] == ' ' && !minus)
                    if (inP) { if (shownOld == 0) shownOld = pNo[k]; pNo[k]++ }
                }
                when {
                    minus -> { c.add(DiffLine(DiffKind.DEL, shownOld, 0, body, emptyList())); lastKind = DiffKind.DEL }
                    plus -> {
                        c.add(DiffLine(DiffKind.ADD, 0, nNo, body, emptyList()))
                        if (body.startsWith(CONFLICT_OPEN) && (body.length == 7 || body[7] == ' ')) { markers++; if (firstMarker == 0) firstMarker = nNo }
                        nNo++; lastKind = DiffKind.ADD
                    }
                    else -> {
                        c.add(DiffLine(DiffKind.SAME, shownOld, nNo, body, emptyList()))
                        if (body.startsWith(CONFLICT_OPEN) && (body.length == 7 || body[7] == ' ')) { markers++; if (firstMarker == 0) firstMarker = nNo }
                        nNo++; lastKind = DiffKind.SAME
                    }
                }
                continue
            }
            when {
                l.startsWith("\\") -> { // "\ No newline at end of file" belongs to the line above it
                    when (lastKind) { DiffKind.DEL -> oldNl = false; DiffKind.ADD -> newNl = false; DiffKind.SAME -> { oldNl = false; newNl = false }; null -> {} }
                }
                l.startsWith("+") -> { c.add(DiffLine(DiffKind.ADD, 0, nNo, l.substring(1), emptyList())); nNo++; lastKind = DiffKind.ADD }
                l.startsWith("-") -> { c.add(DiffLine(DiffKind.DEL, oNo, 0, l.substring(1), emptyList())); oNo++; lastKind = DiffKind.DEL }
                l.startsWith(" ") || l.isEmpty() -> {
                    c.add(DiffLine(DiffKind.SAME, oNo, nNo, if (l.isEmpty()) "" else l.substring(1), emptyList())); oNo++; nNo++
                    lastKind = DiffKind.SAME
                }
                else -> { close() } // anything else ends the hunk (a following header)
            }
        }
        close()
        var added = 0; var removed = 0; var changed = 0
        for (h in hunks) {
            var i = 0
            val ls = h.lines
            while (i < ls.size) {
                if (ls[i].kind == DiffKind.SAME) { i++; continue }
                var d = 0; var a = 0
                while (i < ls.size && ls[i].kind == DiffKind.DEL) { d++; i++ }
                while (i < ls.size && ls[i].kind == DiffKind.ADD) { a++; i++ }
                val p = minOf(d, a)
                changed += p; removed += d - p; added += a - p
                if (d == 0 && a == 0) i++
            }
        }
        val modeOnly = hunks.isEmpty() && !binary && oldMode != null && newMode != null && oldMode != newMode && !newFile && !deleted
        val res = DiffResult(hunks, DiffStats(changed, added, removed), hunks.isEmpty(), false, oldNl, newNl, cut)
        return ParsedDiff(res, binary, newFile, deleted, renameFrom, renameTo, modeOnly, oldMode, newMode, cut,
            hunks.sumOf { h -> h.lines.count { it.kind == DiffKind.ADD } }, hunks.sumOf { h -> h.lines.count { it.kind == DiffKind.DEL } },
            combined, markers, firstMarker)
    }

    /** Intraline marks for each −run followed by a +run (pairs i-th − with i-th +), as the 0.3 Review does. */
    private fun mark(ls: List<DiffLine>): List<DiffLine> {
        val out = ArrayList<DiffLine>(ls.size)
        var i = 0
        while (i < ls.size) {
            if (ls[i].kind != DiffKind.DEL) { out.add(ls[i]); i++; continue }
            val ds = i
            while (i < ls.size && ls[i].kind == DiffKind.DEL) i++
            val as0 = i
            while (i < ls.size && ls[i].kind == DiffKind.ADD) i++
            val dels = ls.subList(ds, as0); val adds = ls.subList(as0, i)
            val pairs = minOf(dels.size, adds.size, MARK_PAIRS)
            val dm = arrayOfNulls<List<IntRange>>(dels.size); val am = arrayOfNulls<List<IntRange>>(adds.size)
            for (k in 0 until pairs) {
                val s = dels[k].text; val t = adds[k].text
                if (s.length > MARK_MAX || t.length > MARK_MAX || s == t) continue
                val r = try { LineDiff.intraline(s, t) } catch (e: Throwable) { null } ?: continue
                dm[k] = r.first; am[k] = r.second
            }
            dels.forEachIndexed { k, l -> out.add(if (dm[k] != null) DiffLine(l.kind, l.oldNo, l.newNo, l.text, dm[k]!!) else l) }
            adds.forEachIndexed { k, l -> out.add(if (am[k] != null) DiffLine(l.kind, l.oldNo, l.newNo, l.text, am[k]!!) else l) }
        }
        return out
    }

    /**
     * An untracked file's text (≤ 256 KiB, UTF-8) as an all-added diff (W-9). Empty text → no hunks ("Empty file").
     */
    fun allAdded(text: String): DiffResult {
        if (text.isEmpty()) return DiffResult(emptyList(), DiffStats(0, 0, 0), true, false, false, false)
        var ls = text.split('\n')
        val endsNl = text.endsWith("\n")
        if (endsNl) ls = ls.dropLast(1)
        val lines = ls.mapIndexed { i, s -> DiffLine(DiffKind.ADD, 0, i + 1, s.removeSuffix("\r"), emptyList()) }
        return DiffResult(listOf(Hunk(0, 0, 1, lines.size, lines)), DiffStats(0, lines.size, 0), false, false, false, endsNl)
    }
}
