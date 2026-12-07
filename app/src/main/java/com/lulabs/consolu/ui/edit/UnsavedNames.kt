package com.lulabs.consolu.ui.edit

import com.lulabs.consolu.ui.files.model.Names

/**
 * Consolu 1.2.27 C62-B (fix90 item 1c): ONE formatter for the names of files with unsaved changes, used by both questions
 * that list them — the workspace's Disconnect confirm (WorkspaceNav.dirtyEditorNames → WorkspaceActivity.closeSession) and
 * the editor's / Back-to-Hosts 「Discard changes?」 (EditorActivity.leaveMessage). In 1.2.26 the first wrote 「opt/a.conf」
 * and the second the tab chip's 「a.conf · opt」, and the Disconnect list ended in 「· ….」 with 3+ files.
 *
 * The form: a path, not the chip. A label is the file's base name; where base names collide inside the list, each
 * colliding label grows by parent folders until they differ (`/etc/a.conf` + `/opt/a.conf` → `etc/a.conf`, `opt/a.conf`;
 * fully grown = the whole path), and the same path on two hosts is `host:/path` (scp's form). Why this form: it reads
 * as the path it is (what the user typed in the shell and sees in Files), it has no separator inside it, so a list of
 * labels can't be misread (「a.conf · opt · a.conf · etc」 could be 4 files), and two different files never share a label
 * (only two hosts saved under the same name with the same path could), so the count and the names agree. The tab chip keeps its name-first form (a chip is cut at its
 * end, so the name goes first); only the questions use this.
 * The list: the first [MAX_NAMES] labels joined by the language's list separator (", " / 「、」), then "and N more" /
 * 「及另外 N 個」 — the editor's wording since 0.5, so neither list ends in a double stop.
 * Every label is cleaned for display (Names.visible: hidden bidi / control characters shown as U+FFFD, fix42 SEC40-2) —
 * the 1.2.26 Disconnect line didn't do that. Pure Kotlin (JVM-tested by tools/fix90_test.sh).
 * 1.2.27 C62-B2 (rev-vc74 NIT-3, NIT-4): two names read "a.conf and b.conf" / 「a.conf 和 b.conf」 ([list]'s [two]); a name
 * that ends in a stop gets no second one ([oneStop]); clashes are checked on the DISPLAYED names ([shown]).
 */
object UnsavedNames {
    const val MAX_NAMES = 2

    /** One file as the questions see it. [hostId] tells two hosts apart; [hostLabel] is what a same-path label shows. */
    class File(val hostId: String, val path: String, val hostLabel: String = hostId)

    fun normal(p: String): String = p.replace(Regex("/+"), "/").let { if (it.length > 1) it.trimEnd('/') else it }

    /** The same file once (same host + same normalised path), first occurrence kept, order kept. */
    fun distinct(files: List<File>): List<File> = files.distinctBy { it.hostId + "\u0000" + normal(it.path) }

    /** One label per entry of [files] (in order; call [distinct] first), raw — [shown] cleans them for display. */
    fun labels(files: List<File>): List<String> = grow(files) { it }.first

    /**
     * The collision grow behind [labels] / [shown]: labels are compared as [view] shows them. 1.2.27 C62-B2 (rev-vc74
     * NIT-4): [shown] compares the DISPLAYED forms — two names that differ only in a hidden character both display with
     * U+FFFD in its place, so they grow by folder like any other clash. Returns (raw labels, labels as [view] shows them).
     */
    private fun grow(files: List<File>, view: (String) -> String): Pair<List<String>, List<String>> {
        val ps = files.map { normal(it.path) }
        val segs = ps.map { p -> p.split('/').filter { it.isNotEmpty() } }
        val depth = IntArray(files.size) { 1 }
        val withHost = BooleanArray(files.size)
        fun label(i: Int): String {
            if (withHost[i]) return files[i].hostLabel + ":" + ps[i]
            val s = segs[i]
            if (s.isEmpty()) return "/"
            return if (depth[i] > s.size) ps[i] else s.takeLast(depth[i]).joinToString("/")
        }
        while (true) {
            val raw = files.indices.map { label(it) }
            val ls = raw.map(view)
            val clash = files.indices.filter { i -> ls.count { it == ls[i] } > 1 }
            val grow = clash.filter { !withHost[it] && depth[it] <= segs[it].size }
            if (grow.isNotEmpty()) { for (i in grow) depth[i]++; continue }
            val host = clash.filter { i -> !withHost[i] && files.indices.any { j -> j != i && ls[j] == ls[i] && files[j].hostId != files[i].hostId } }
            if (host.isEmpty()) return raw to ls
            for (i in host) withHost[i] = true
        }
    }

    /**
     * [labels] for display (Names.visible on each). The clash check runs on the displayed forms (NIT-4); labels that
     * still display the same when fully grown (same host, same path, the names differ only in hidden characters) spell
     * each hidden character as its code point instead (「/etc/a<U+202E>.conf」, 「/etc/a<U+202D>.conf」), so the names shown always
     * tell the files apart and the count agrees with them.
     */
    fun shown(files: List<File>): List<String> {
        val (raw, ls) = grow(files) { Names.visible(it) }
        return ls.indices.map { i -> if (ls.count { it == ls[i] } > 1) coded(raw[i]) else ls[i] }
    }

    /** Each hidden character (Names.isHiddenChar) as 「<U+XXXX>」, everything else as it is. */
    fun coded(name: String): String = buildString {
        var i = 0
        while (i < name.length) {
            val cp = name.codePointAt(i)
            if (Names.isHiddenChar(cp)) append("<U+").append(Integer.toHexString(cp).uppercase().padStart(4, '0')).append('>') else appendCodePoint(cp)
            i += Character.charCount(cp)
        }
    }

    /**
     * "a" / "a and b" / "a, b and 1 more": [more] formats (the first names, how many more); [two] (1.2.27 C62-B2, rev-vc74
     * NIT-3) joins exactly two names ("a.conf and b.conf" / 「a.conf 和 b.conf」); without it two names use [sep].
     */
    fun list(labels: List<String>, sep: String, more: (String, Int) -> String, two: (String, String) -> String, max: Int = MAX_NAMES): String {
        val rest = labels.size - minOf(labels.size, max)
        if (rest == 0 && labels.size == 2) return two(labels[0], labels[1])
        return list(labels, sep, more, max)
    }

    /** "a" / "a, b" / "a, b and 1 more" — the 1.2.27 C62-B form, kept for callers without a two-name wording. */
    fun list(labels: List<String>, sep: String, more: (String, Int) -> String, max: Int = MAX_NAMES): String {
        val first = labels.take(max).joinToString(sep)
        val rest = labels.size - minOf(labels.size, max)
        return if (rest > 0) more(first, rest) else first
    }

    /** A name that already ends in a stop ("notes.", "a…", 「…。」): the sentence adds none after it (rev-vc74 NIT-3). */
    fun endsInStop(s: String): Boolean = s.endsWith(".") || s.endsWith("…") || s.endsWith("。")

    /**
     * [sentence] holds [list] followed by the sentence's own stop ("…: notes.." / 「…：notes.。」): when [list] already
     * ends in a stop, that one stop right after it is dropped ("…: notes."). Anything else is returned as it is.
     */
    fun oneStop(sentence: String, list: String): String {
        if (list.isEmpty() || !endsInStop(list)) return sentence
        val i = sentence.lastIndexOf(list); if (i < 0) return sentence
        val j = i + list.length
        return if (j < sentence.length && (sentence[j] == '.' || sentence[j] == '。')) sentence.removeRange(j, j + 1) else sentence
    }
}
