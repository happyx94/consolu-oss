package com.lulabs.consolu.core.edit

/*
 * Consolu core/edit — line diff for Review (mock 07) and the conflict sheet (D-12). Pure JVM.
 *
 * Myers' O(ND) greedy algorithm on interned line ids, after trimming the common prefix/suffix. When a sub-problem
 * needs more than [MAX_D] edits (huge rewrites), it is split at patience anchors (lines that occur exactly once on
 * each side, longest increasing run) and each gap is diffed again; with no anchors the gap becomes one replace block.
 * The script is always a valid edit script; it is minimal whenever D ≤ MAX_D. Memory ≤ (MAX_D+1)² ints of trace.
 *
 * Lines split on "\n" only; a trailing "\r" stays part of the line for matching (so a CRLF → LF change is visible and
 * flagged as eolOnlyChange) but is stripped from DiffLine.text. The last line's "no newline at end" state is part of
 * its identity (git's "\ No newline at end of file"): DiffResult.oldEndsWithNewline / newEndsWithNewline.
 *
 * Within each change block, the k-th removed line is paired with the k-th added line: the pair counts once as
 * "changed" in DiffStats, and both get intraline marks (char ranges, inclusive) from a char-level Myers on the
 * middle part (common prefix/suffix trimmed), coalescing gaps ≤ 2 chars; pairs that share < 25 % are left unmarked.
 */

enum class DiffKind { SAME, DEL, ADD }

class DiffLine(val kind: DiffKind, val oldNo: Int /* 0 = n/a */, val newNo: Int, val text: String, val marks: List<IntRange> /* intraline changed chars */) {
    override fun toString() = "DiffLine($kind $oldNo/$newNo marks=$marks)"
}

class Hunk(val oldStart: Int, val oldCount: Int, val newStart: Int, val newCount: Int, val lines: List<DiffLine>) {
    /** "@@ -a,b +c,d @@" (unified-diff header, no content). */
    val header: String get() = "@@ -$oldStart,$oldCount +$newStart,$newCount @@"
}

class DiffStats(val changed: Int, val added: Int, val removed: Int) {   // a DEL paired with an ADD counts once as "changed"
    val total: Int get() = changed + added + removed
    override fun toString() = "DiffStats(changed=$changed, added=$added, removed=$removed)"
}

class DiffResult(
    val hunks: List<Hunk>,
    val stats: DiffStats,
    val identical: Boolean,
    val eolOnlyChange: Boolean,
    /** Added: whether each side ends with "\n" (false for an empty side). */
    val oldEndsWithNewline: Boolean = true,
    val newEndsWithNewline: Boolean = true,
    /** Added: the edit script needed more than LineDiff.MAX_D edits somewhere (patience split / replace fallback). */
    val approximate: Boolean = false,
) {
    val finalNewlineChanged: Boolean get() = oldEndsWithNewline != newEndsWithNewline
    /**
     * ed10 (1.0, dev-phone-vc38): separate places that changed — each run of consecutive DEL/ADD lines counts once, so
     * one line split (1 changed + 1 added line) is 1, matching the editor page's `changes` field. What "N changes" /
     * 「N 處變更」 counts; [stats] still breaks the lines down.
     */
    val changeBlocks: Int get() {
        var n = 0
        for (h in hunks) { var inRun = false; for (l in h.lines) { val ch = l.kind != DiffKind.SAME; if (ch && !inRun) n++; inRun = ch } }
        return n
    }
    /** First / last changed line in the NEW numbering (0 when none) — the save bar's "line a–b". */
    val firstNewLine: Int get() = hunks.firstOrNull()?.lines?.firstOrNull { it.kind != DiffKind.SAME }?.let { if (it.newNo > 0) it.newNo else nearestNew(it) } ?: 0
    val lastNewLine: Int get() = hunks.lastOrNull()?.lines?.lastOrNull { it.kind != DiffKind.SAME }?.let { if (it.newNo > 0) it.newNo else nearestNew(it) } ?: 0
    private fun nearestNew(l: DiffLine): Int {
        // A removed line sits where the next new-side line is (the paired ADD, or the line now at that spot);
        // at the very end of the hunk fall back to the line before it.
        for (h in hunks) { val i = h.lines.indexOf(l); if (i >= 0) {
            for (k in i until h.lines.size) if (h.lines[k].newNo > 0) return h.lines[k].newNo
            for (k in i downTo 0) if (h.lines[k].newNo > 0) return h.lines[k].newNo
            return maxOf(1, h.newStart)
        } }
        return 0
    }
    override fun toString() = "DiffResult(hunks=${hunks.size}, $stats, identical=$identical, eolOnly=$eolOnlyChange, finalNL=$oldEndsWithNewline/$newEndsWithNewline, approx=$approximate)"
}

object LineDiff {
    internal const val OP_SAME: Byte = 0
    internal const val OP_DEL: Byte = 1
    internal const val OP_ADD: Byte = 2

    /** Largest D the greedy pass will explore per sub-problem (trace ≈ (MAX_D+1)² ints = 9 MB at 1500). */
    const val MAX_D = 1500
    private const val MAX_PATIENCE_DEPTH = 12
    private const val CHAR_MIDDLE_MAX = 400
    private const val CHAR_MAX_D = 80
    private const val MERGE_GAP = 2

    fun diff(old: String, new: String, context: Int = 3): DiffResult {
        require(context >= 0)
        if (old == new) {
            val ends = old.endsWith("\n")
            return DiffResult(emptyList(), DiffStats(0, 0, 0), identical = true, eolOnlyChange = false,
                oldEndsWithNewline = ends, newEndsWithNewline = ends)
        }
        val (oa, oEnds) = splitRaw(old)
        val (na, nEnds) = splitRaw(new)
        // Intern lines; the last line without "\n" gets its own id space (part of its identity).
        val ids = HashMap<String, Int>(maxOf(16, (oa.size + na.size) * 2))
        fun idsOf(lines: List<String>, ends: Boolean): IntArray = IntArray(lines.size) { i ->
            val key = if (i == lines.size - 1 && !ends) NONL + lines[i] else lines[i]
            ids.getOrPut(key) { ids.size }
        }
        val a = idsOf(oa, oEnds)
        val b = idsOf(na, nEnds)
        val ctx = Ctx(ids.size)
        val ops = ctx.script(a, b)
        val eolOnly = TextCodec.normalizeEol(old) == TextCodec.normalizeEol(new)
        return build(ops, oa, na, context, eolOnly, oEnds, nEnds, ctx.approximate)
    }

    /** Edit script (OP_*) aligning [a] to [b] (used by TextCodec.encode). */
    internal fun align(a: List<String>, b: List<String>): ByteArray {
        val ids = HashMap<String, Int>(maxOf(16, (a.size + b.size) * 2))
        val ia = IntArray(a.size) { ids.getOrPut(a[it]) { ids.size } }
        val ib = IntArray(b.size) { ids.getOrPut(b[it]) { ids.size } }
        return Ctx(ids.size).script(ia, ib)
    }

    private const val NONL = "\u0000\u0001consolu-no-newline\u0001\u0000"

    /** Lines split on "\n" (CR kept); returns (lines, endsWithNewline). "" → ([], false). */
    private fun splitRaw(t: String): Pair<List<String>, Boolean> {
        if (t.isEmpty()) return Pair(emptyList(), false)
        val out = ArrayList<String>(maxOf(16, t.length / 32))
        var s = 0
        while (true) {
            val j = t.indexOf('\n', s)
            if (j < 0) { out.add(t.substring(s)); return Pair(out, false) }
            out.add(t.substring(s, j))
            s = j + 1
            if (s == t.length) return Pair(out, true)
        }
    }

    private class OpOut(cap: Int) {
        var a = ByteArray(maxOf(16, cap)); var n = 0
        fun add(op: Byte, count: Int = 1) {
            if (n + count > a.size) a = a.copyOf(maxOf(a.size * 2, n + count))
            for (i in 0 until count) a[n++] = op
        }
        fun addAll(o: ByteArray) { if (n + o.size > a.size) a = a.copyOf(maxOf(a.size * 2, n + o.size)); System.arraycopy(o, 0, a, n, o.size); n += o.size }
        fun toArray() = a.copyOf(n)
    }

    private class Ctx(val idCount: Int) {
        var approximate = false

        fun script(a: IntArray, b: IntArray): ByteArray {
            val out = OpOut(a.size + b.size)
            sub(a, 0, a.size, b, 0, b.size, out, 0)
            return out.toArray()
        }

        fun sub(a: IntArray, aLo0: Int, aHi0: Int, b: IntArray, bLo0: Int, bHi0: Int, out: OpOut, depth: Int) {
            var aLo = aLo0; var aHi = aHi0; var bLo = bLo0; var bHi = bHi0
            var pre = 0
            while (aLo < aHi && bLo < bHi && a[aLo] == b[bLo]) { aLo++; bLo++; pre++ }
            var suf = 0
            while (aLo < aHi && bLo < bHi && a[aHi - 1] == b[bHi - 1]) { aHi--; bHi--; suf++ }
            out.add(OP_SAME, pre)
            when {
                aLo == aHi -> out.add(OP_ADD, bHi - bLo)
                bLo == bHi -> out.add(OP_DEL, aHi - aLo)
                else -> {
                    val m = myers(a, aLo, aHi, b, bLo, bHi, MAX_D)
                    if (m != null) out.addAll(m)
                    else {
                        approximate = true
                        if (depth >= MAX_PATIENCE_DEPTH || !patience(a, aLo, aHi, b, bLo, bHi, out, depth)) {
                            out.add(OP_DEL, aHi - aLo); out.add(OP_ADD, bHi - bLo)
                        }
                    }
                }
            }
            out.add(OP_SAME, suf)
        }

        /** Splits at lines unique on both sides (LIS of their positions). false = no anchors. */
        private fun patience(a: IntArray, aLo: Int, aHi: Int, b: IntArray, bLo: Int, bHi: Int, out: OpOut, depth: Int): Boolean {
            val ca = HashMap<Int, Int>(); val cb = HashMap<Int, Int>(); val posB = HashMap<Int, Int>()
            for (i in aLo until aHi) ca[a[i]] = (ca[a[i]] ?: 0) + 1
            for (j in bLo until bHi) { cb[b[j]] = (cb[b[j]] ?: 0) + 1; posB[b[j]] = j }
            val candA = ArrayList<Int>(); val candB = ArrayList<Int>()
            for (i in aLo until aHi) { val v = a[i]; if (ca[v] == 1 && cb[v] == 1) { candA.add(i); candB.add(posB[v]!!) } }
            if (candA.isEmpty()) return false
            // LIS on candB (patience sorting with back pointers)
            val n = candB.size
            val tails = IntArray(n); var len = 0
            val prev = IntArray(n)
            for (k in 0 until n) {
                val v = candB[k]
                var lo = 0; var hi = len
                while (lo < hi) { val mid = (lo + hi) ushr 1; if (candB[tails[mid]] < v) lo = mid + 1 else hi = mid }
                prev[k] = if (lo > 0) tails[lo - 1] else -1
                tails[lo] = k
                if (lo == len) len++
            }
            val chain = IntArray(len); var k = tails[len - 1]
            for (p in len - 1 downTo 0) { chain[p] = k; k = prev[k] }
            var pa = aLo; var pb = bLo
            for (c in chain) {
                val ia = candA[c]; val ib = candB[c]
                sub(a, pa, ia, b, pb, ib, out, depth + 1)
                out.add(OP_SAME)
                pa = ia + 1; pb = ib + 1
            }
            sub(a, pa, aHi, b, pb, bHi, out, depth + 1)
            return true
        }
    }

    /**
     * Greedy Myers on a[aLo,aHi) vs b[bLo,bHi) (both non-empty, ends already trimmed). Returns the ops, or null when
     * D would exceed [maxD].
     */
    internal fun myers(a: IntArray, aLo: Int, aHi: Int, b: IntArray, bLo: Int, bHi: Int, maxD: Int): ByteArray? {
        val n = aHi - aLo; val m = bHi - bLo
        val dLimit = minOf(maxD, n + m)
        val off = dLimit + 1
        val v = IntArray(2 * dLimit + 3)
        val trace = ArrayList<IntArray>()
        var found = -1
        outer@ for (d in 0..dLimit) {
            var k = -d
            while (k <= d) {
                var x = if (k == -d || (k != d && v[off + k - 1] < v[off + k + 1])) v[off + k + 1] else v[off + k - 1] + 1
                var y = x - k
                while (x < n && y < m && a[aLo + x] == b[bLo + y]) { x++; y++ }
                v[off + k] = x
                if (x >= n && y >= m) { trace.add(v.copyOfRange(off - d, off + d + 1)); found = d; break@outer }
                k += 2
            }
            trace.add(v.copyOfRange(off - d, off + d + 1))
        }
        if (found < 0) return null
        // Backtrack: ops in reverse.
        val rev = OpOut(n + m)
        var x = n; var y = m
        for (d in found downTo 1) {
            val vp = trace[d - 1] // indices -(d-1)..(d-1) at [k + d - 1]
            val k = x - y
            val prevK = if (k == -d || (k != d && vp[k - 1 + d - 1] < vp[k + 1 + d - 1])) k + 1 else k - 1
            val prevX = vp[prevK + d - 1]
            val prevY = prevX - prevK
            while (x > prevX && y > prevY) { rev.add(OP_SAME); x--; y-- }
            if (prevK == k + 1) { rev.add(OP_ADD); y-- } else { rev.add(OP_DEL); x-- }
            x = prevX; y = prevY
        }
        while (x > 0 && y > 0) { rev.add(OP_SAME); x--; y-- }
        val r = rev.toArray(); r.reverse()
        return r
    }

    // ------------------------------------------------------------------------------------------------ hunks
    private fun build(ops: ByteArray, oa: List<String>, na: List<String>, context: Int, eolOnly: Boolean,
                      oEnds: Boolean, nEnds: Boolean, approximate: Boolean): DiffResult {
        // Normalise: in every change block, DELs first, then ADDs.
        val total = ops.size
        val kinds = ByteArray(total); val oldNo = IntArray(total); val newNo = IntArray(total)
        val blockOf = IntArray(total) { -1 }
        var i = 0; var j = 0; var p = 0; var k = 0
        var changed = 0; var added = 0; var removed = 0
        val pairs = ArrayList<IntArray>() // [delPos, addPos]
        var block = 0
        while (k < total) {
            if (ops[k] == OP_SAME) { kinds[p] = OP_SAME; oldNo[p] = ++i; newNo[p] = ++j; p++; k++; continue }
            var dels = 0; var adds = 0
            while (k < total && ops[k] != OP_SAME) { if (ops[k] == OP_DEL) dels++ else adds++; k++ }
            val delPos = p
            for (d in 0 until dels) { kinds[p] = OP_DEL; oldNo[p] = ++i; newNo[p] = 0; blockOf[p] = block; p++ }
            val addPos = p
            for (a in 0 until adds) { kinds[p] = OP_ADD; oldNo[p] = 0; newNo[p] = ++j; blockOf[p] = block; p++ }
            val c = minOf(dels, adds)
            for (q in 0 until c) pairs.add(intArrayOf(delPos + q, addPos + q))
            changed += c; added += adds - c; removed += dels - c
            block++
        }
        // Intraline marks for paired lines.
        val marks = arrayOfNulls<List<IntRange>>(total)
        for (pr in pairs) {
            val s = stripCr(oa[oldNo[pr[0]] - 1]); val t = stripCr(na[newNo[pr[1]] - 1])
            val (ms, mt) = intraline(s, t)
            marks[pr[0]] = ms; marks[pr[1]] = mt
        }
        // Hunk ranges with context.
        val hunks = ArrayList<Hunk>()
        var q = 0
        while (q < total) {
            if (kinds[q] == OP_SAME) { q++; continue }
            var start = maxOf(0, q - context)
            var end = q // last change index in this hunk
            var r = q
            while (r < total) {
                if (kinds[r] != OP_SAME) { end = r; r++; continue }
                // a SAME run: continue the hunk if the next change is within 2*context
                var s = r
                while (s < total && kinds[s] == OP_SAME) s++
                if (s < total && s - r <= 2 * context) { r = s; continue }
                break
            }
            val stop = minOf(total, end + context + 1)
            // old/new counts before start
            var oldBefore = 0; var newBefore = 0
            // (computed from the numbers of the first line or its neighbours)
            run {
                var z = start - 1
                while (z >= 0 && oldNo[z] == 0) z--
                oldBefore = if (z >= 0) oldNo[z] else 0
                z = start - 1
                while (z >= 0 && newNo[z] == 0) z--
                newBefore = if (z >= 0) newNo[z] else 0
            }
            val lines = ArrayList<DiffLine>(stop - start)
            var oc = 0; var nc = 0
            for (z in start until stop) {
                val kind = when (kinds[z]) { OP_SAME -> DiffKind.SAME; OP_DEL -> DiffKind.DEL; else -> DiffKind.ADD }
                val text = if (kinds[z] == OP_ADD) na[newNo[z] - 1] else oa[oldNo[z] - 1]
                if (kinds[z] != OP_ADD) oc++
                if (kinds[z] != OP_DEL) nc++
                lines.add(DiffLine(kind, oldNo[z], newNo[z], stripCr(text), marks[z] ?: emptyList()))
            }
            hunks.add(Hunk(if (oc > 0) oldBefore + 1 else oldBefore, oc, if (nc > 0) newBefore + 1 else newBefore, nc, lines))
            q = stop
            start = stop
        }
        return DiffResult(hunks, DiffStats(changed, added, removed), identical = false, eolOnlyChange = eolOnly,
            oldEndsWithNewline = oEnds, newEndsWithNewline = nEnds, approximate = approximate)
    }

    private fun stripCr(s: String) = if (s.endsWith("\r")) s.substring(0, s.length - 1) else s

    /** Intraline changed ranges (inclusive) for a removed line [s] and its added partner [t]. */
    internal fun intraline(s: String, t: String): Pair<List<IntRange>, List<IntRange>> {
        if (s == t) return Pair(emptyList(), emptyList())
        var pre = 0
        val lim = minOf(s.length, t.length)
        while (pre < lim && s[pre] == t[pre]) pre++
        var suf = 0
        while (suf < lim - pre && s[s.length - 1 - suf] == t[t.length - 1 - suf]) suf++
        val sm0 = pre; val sm1 = s.length - suf // middle [sm0, sm1)
        val tm0 = pre; val tm1 = t.length - suf
        val longer = maxOf(s.length, t.length)
        var rs: List<IntRange>; var rt: List<IntRange>
        var shared = pre + suf
        val sLen = sm1 - sm0; val tLen = tm1 - tm0
        if (sLen in 1..CHAR_MIDDLE_MAX && tLen in 1..CHAR_MIDDLE_MAX) {
            val ca = IntArray(sLen) { s[sm0 + it].code }
            val cb = IntArray(tLen) { t[tm0 + it].code }
            val ops = myers(ca, 0, sLen, cb, 0, tLen, CHAR_MAX_D)
            if (ops != null) {
                val ls = ArrayList<IntRange>(); val lt = ArrayList<IntRange>()
                var x = 0; var y = 0
                for (op in ops) when (op) {
                    OP_SAME -> { x++; y++; shared++ }
                    OP_DEL -> { addChar(ls, sm0 + x); x++ }
                    else -> { addChar(lt, tm0 + y); y++ }
                }
                rs = ls; rt = lt
            } else {
                rs = listOf(sm0 until sm1); rt = listOf(tm0 until tm1)
            }
        } else {
            rs = if (sLen > 0) listOf(sm0 until sm1) else emptyList()
            rt = if (tLen > 0) listOf(tm0 until tm1) else emptyList()
        }
        if (longer > 0 && shared * 4 < longer) return Pair(emptyList(), emptyList()) // too different: whole-line change
        return Pair(coalesce(rs, s), coalesce(rt, t))
    }

    private fun addChar(l: ArrayList<IntRange>, idx: Int) {
        val last = l.lastOrNull()
        if (last != null && last.last + 1 == idx) l[l.size - 1] = last.first..idx else l.add(idx..idx)
    }

    /** Merges ranges separated by ≤ MERGE_GAP chars and widens them to whole surrogate pairs. */
    private fun coalesce(r: List<IntRange>, s: String): List<IntRange> {
        if (r.isEmpty()) return r
        val out = ArrayList<IntRange>()
        for (x in r) {
            var a = x.first; var b = x.last
            if (a > 0 && Character.isLowSurrogate(s[a]) && Character.isHighSurrogate(s[a - 1])) a--
            if (b + 1 < s.length && Character.isHighSurrogate(s[b]) && Character.isLowSurrogate(s[b + 1])) b++
            val last = out.lastOrNull()
            if (last != null && a - last.last - 1 <= MERGE_GAP) out[out.size - 1] = last.first..maxOf(b, last.last) else out.add(a..b)
        }
        return out
    }
}
