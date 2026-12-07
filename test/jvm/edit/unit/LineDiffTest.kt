package com.lulabs.consolu.edittest.unit

import com.lulabs.consolu.core.edit.DiffKind
import com.lulabs.consolu.core.edit.DiffResult
import com.lulabs.consolu.core.edit.LineDiff
import com.lulabs.consolu.edittest.Metrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Applies a diff's hunks to [old] and checks the result equals [new] (proves the hunks are a valid edit script). */
fun applyHunks(old: String, d: DiffResult): List<String> {
    val oldLines = if (old.isEmpty()) emptyList() else old.removeSuffix("\n").split("\n").map { it.removeSuffix("\r") }
    val out = ArrayList<String>()
    var i = 0 // next old line (0-based)
    for (h in d.hunks) {
        val start = if (h.oldCount == 0) h.oldStart else h.oldStart - 1
        while (i < start) out.add(oldLines[i++])
        for (l in h.lines) when (l.kind) {
            DiffKind.SAME -> { assertEquals(oldLines[i], l.text); out.add(l.text); i++ }
            DiffKind.DEL -> { assertEquals(oldLines[i], l.text); i++ }
            DiffKind.ADD -> out.add(l.text)
        }
    }
    while (i < oldLines.size) out.add(oldLines[i++])
    return out
}

fun linesOf(s: String): List<String> = if (s.isEmpty()) emptyList() else s.removeSuffix("\n").split("\n").map { it.removeSuffix("\r") }

class LineDiffTest {
    @Test fun identical() {
        val d = LineDiff.diff("a\nb\n", "a\nb\n")
        assertTrue(d.identical); assertEquals(0, d.hunks.size); assertEquals(0, d.stats.total); assertFalse(d.eolOnlyChange)
    }

    @Test fun mockReviewExample() {
        // mock 07: "1 changed, 1 added"
        val old = "server {\n    listen 80;\n    server_name api.example.com;\n\n    location / {\n        proxy_pass http://127.0.0.1:8080;\n    }\n}\n"
        val new = "server {\n    listen 80;\n    server_name api.example.com;\n\n    location / {\n        proxy_pass http://127.0.0.1:9090;\n        proxy_read_timeout 60s;\n    }\n}\n"
        val d = LineDiff.diff(old, new)
        assertEquals(1, d.stats.changed); assertEquals(1, d.stats.added); assertEquals(0, d.stats.removed)
        assertEquals(1, d.hunks.size)
        val h = d.hunks[0]
        // old has 8 lines; the change is old line 6 → context 3..8 (6 lines) / new 3..9 (7 lines)
        assertEquals(3, h.oldStart); assertEquals(6, h.oldCount); assertEquals(3, h.newStart); assertEquals(7, h.newCount)
        assertEquals("@@ -3,6 +3,7 @@", h.header)
        val del = h.lines.single { it.kind == DiffKind.DEL }
        val add = h.lines.first { it.kind == DiffKind.ADD }
        assertEquals(6, del.oldNo); assertEquals(0, del.newNo); assertEquals(6, add.newNo)
        // intraline: only "8080" vs "9090" differ → marks inside the port
        assertTrue(del.marks.isNotEmpty() && add.marks.isNotEmpty())
        val ds = del.marks.joinToString("") { del.text.substring(it.first, it.last + 1) }
        val ad = add.marks.joinToString("") { add.text.substring(it.first, it.last + 1) }
        assertEquals("808", ds); assertEquals("909", ad)
        assertEquals(6, d.firstNewLine); assertEquals(7, d.lastNewLine)
        assertEquals(linesOf(new), applyHunks(old, d))
    }

    @Test fun contextAndMerging() {
        val old = (1..40).joinToString("\n", postfix = "\n") { "line $it" }
        val newL = (1..40).map { "line $it" }.toMutableList()
        newL[4] = "line five"; newL[10] = "line eleven"; newL[30] = "line 31!"
        val new = newL.joinToString("\n", postfix = "\n")
        val d = LineDiff.diff(old, new)
        // 5 and 11 are 6 apart → one hunk (gap 5 ≤ 2*3); 31 separate
        assertEquals(2, d.hunks.size)
        assertEquals(3, d.stats.changed)
        assertEquals(2, d.hunks[0].oldStart); assertEquals(14 - 2 + 1, d.hunks[0].oldCount)
        assertEquals(linesOf(new), applyHunks(old, d))
        val d0 = LineDiff.diff(old, new, context = 0)
        assertEquals(3, d0.hunks.size)
        assertTrue(d0.hunks.all { h -> h.lines.none { it.kind == DiffKind.SAME } })
    }

    @Test fun insertAtStartAndDeleteAll() {
        val d = LineDiff.diff("b\n", "a\nb\n")
        assertEquals(1, d.stats.added)
        assertEquals("@@ -1,1 +1,2 @@", d.hunks[0].header)
        assertEquals(listOf("a", "b"), applyHunks("b\n", d))
        val e = LineDiff.diff("x\ny\n", "")
        assertEquals(2, e.stats.removed); assertEquals(1, e.hunks.size); assertEquals(0, e.hunks[0].newCount); assertEquals(0, e.hunks[0].newStart)
        val f = LineDiff.diff("", "x\n")
        assertEquals(1, f.stats.added); assertEquals(0, f.hunks[0].oldStart); assertEquals(0, f.hunks[0].oldCount)
    }

    @Test fun finalNewlineAndEol() {
        val d = LineDiff.diff("a\nb\n", "a\nb")
        assertFalse(d.identical); assertTrue(d.finalNewlineChanged); assertTrue(d.oldEndsWithNewline); assertFalse(d.newEndsWithNewline)
        assertEquals(1, d.stats.changed)
        val last = d.hunks.last().lines.filter { it.kind != DiffKind.SAME }
        assertEquals(listOf("b", "b"), last.map { it.text }); assertTrue(last.all { it.marks.isEmpty() })
        val e = LineDiff.diff("a\r\nb\r\n", "a\nb\n")
        assertTrue(e.eolOnlyChange); assertEquals(2, e.stats.changed)
        assertTrue(e.hunks.flatMap { it.lines }.none { it.text.contains('\r') })
        assertFalse(LineDiff.diff("a\n", "b\n").eolOnlyChange)
    }

    @Test fun intralineDetails() {
        val (s, t) = LineDiff.intraline("listen 80;", "listen 8080;")
        assertTrue(s.isEmpty()); assertEquals(1, t.size)
        val ins = "listen 8080;".substring(t[0].first, t[0].last + 1)
        assertEquals(2, ins.length)
        // emoji never split
        val (a, b2) = LineDiff.intraline("x 😀 y", "x 😃 y")
        for (r in a + b2) assertTrue(r.last - r.first + 1 >= 2)
        // unrelated lines → no marks
        val (u1, u2) = LineDiff.intraline("completely different", "1234567890abcdefgh")
        assertTrue(u1.isEmpty() && u2.isEmpty())
        // 中文
        val (c1, c2) = LineDiff.intraline("名稱 = 測試", "名稱 = 正式")
        assertEquals("測試", c1.joinToString("") { "名稱 = 測試".substring(it.first, it.last + 1) })
        assertEquals("正式", c2.joinToString("") { "名稱 = 正式".substring(it.first, it.last + 1) })
    }

    @Test fun statsPairing() {
        val d = LineDiff.diff("a\nb\nc\n", "A\nB\nC\nD\nE\n")
        assertEquals(3, d.stats.changed); assertEquals(2, d.stats.added); assertEquals(0, d.stats.removed)
        val e = LineDiff.diff("a\nb\nc\nd\n", "a\nX\nd\n")
        assertEquals(1, e.stats.changed); assertEquals(1, e.stats.removed); assertEquals(0, e.stats.added)
        // DELs before ADDs inside each hunk's change block
        val kinds = e.hunks[0].lines.map { it.kind }
        assertEquals(listOf(DiffKind.SAME, DiffKind.DEL, DiffKind.DEL, DiffKind.ADD, DiffKind.SAME), kinds)
    }

    /** Property: hunks always re-create the new text; minimal (Myers) for small random edits. */
    @Test fun randomProperty() {
        val r = Random(42)
        var n = 0
        repeat(2000) {
            val old = (0 until r.nextInt(30)).map { "l" + r.nextInt(8) }
            val new = ArrayList<String>()
            for (l in old) when (r.nextInt(5)) { 0 -> {}; 1 -> { new.add("n" + r.nextInt(5)); new.add(l) }; 2 -> new.add(l + "x"); else -> new.add(l) }
            if (r.nextBoolean()) new.add("tail" + r.nextInt(3))
            val os = old.joinToString("\n", postfix = if (old.isEmpty()) "" else "\n")
            val ns = new.joinToString("\n", postfix = if (new.isEmpty()) "" else "\n")
            val d = LineDiff.diff(os, ns, r.nextInt(4))
            assertEquals(new, applyHunks(os, d))
            // stats consistent with line counts
            val dels = d.hunks.sumOf { h -> h.lines.count { it.kind == DiffKind.DEL } }
            val adds = d.hunks.sumOf { h -> h.lines.count { it.kind == DiffKind.ADD } }
            assertEquals(dels, d.stats.changed + d.stats.removed); assertEquals(adds, d.stats.changed + d.stats.added)
            // minimal edit distance check vs a DP LCS for small inputs
            if (old.size <= 30 && new.size <= 40) assertEquals(old.size + new.size - 2 * lcs(old, new), dels + adds)
            n++
        }
        Metrics.num("edit.diff.property_cases", n)
    }

    private fun lcs(a: List<String>, b: List<String>): Int {
        val dp = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        return dp[0][0]
    }

    @Test fun hugeRewriteFallsBackValidly() {
        val r = Random(3)
        val old = (0 until 6000).joinToString("\n", postfix = "\n") { if (it % 3 == 0) "keep-$it" else "old-${r.nextInt(1_000_000)}" }
        val new = (0 until 6000).joinToString("\n", postfix = "\n") { if (it % 3 == 0) "keep-$it" else "new-${r.nextInt(1_000_000)}" }
        val t0 = System.nanoTime()
        val d = LineDiff.diff(old, new)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(linesOf(new), applyHunks(old, d))
        assertTrue(d.approximate)
        assertEquals(4000, d.stats.changed)
        Metrics.num("edit.diff.rewrite_6000_lines_ms", ms)
    }
}
