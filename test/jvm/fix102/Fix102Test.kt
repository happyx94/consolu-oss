package com.lulabs.consolu.ui.git

import java.io.File

/*
 * Consolu 1.2.42 lane C77-B — fix102. No JUnit; tools/fix102_test.sh. GitErrorText is reached by reflection, so the vc88
 * CONTROL (no GitErrorText.kt) compiles and FAILS row by row.
 *  A. GitErrorText.stateDetail: null / blank → null; trimmed; CRLF → LF; ≤ 16 lines then "…"; ≤ 1200 chars ending "…";
 *     a surrogate pair is never split; tabs and inner lines kept.
 *  B. GitActivity (comments stripped): probeState's GitProbe.Error branch calls errorState(p.text) and no longer passes
 *     p.text.take(600) as the card body; errorState = title-only showState + Try again, "What git said:" caption, and git's
 *     words cleaned by GitLink.shownMultiline in a selectable mono box inside a HorizontalScrollView in empty.extra.
 *     Strings p5t_git_error_t / p10t_git_said exist in EN and 繁中.
 */

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private val missing = LinkedHashSet<String>()
private const val RU = "com.lulabs.consolu.ui.git.model.GitErrorText"

private fun obj(cls: String, name: String, vararg args: Any?): Any? {
    return try {
        val c = Class.forName(cls)
        val inst = c.getField("INSTANCE").get(null)
        val m = c.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size }
            ?: throw NoSuchMethodException("$cls.$name/${args.size}")
        m.invoke(inst, *args)
    } catch (t: Throwable) {
        val r = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
        missing.add("${r.javaClass.simpleName}: ${r.message}"); null
    }
}

private fun constInt(cls: String, name: String): Int? = try {
    Class.forName(cls).getField(name).getInt(null)
} catch (t: Throwable) { missing.add("${t.javaClass.simpleName}: $name"); null }

private var absent = false
private fun detail(s: String?): String? {
    absent = false
    return try {
        Class.forName(RU)
        obj(RU, "stateDetail", s) as String?
    } catch (t: Throwable) { missing.add("${t.javaClass.simpleName}: ${t.message}"); absent = true; null }
}

private fun classPresent(): Boolean = try { Class.forName(RU); true } catch (_: Throwable) { false }

// ------------------------------------------------------------------------------------------------ A
private fun groupA() {
    val here = classPresent()
    check("A.class_present", here) { "GitErrorText missing (CONTROL expects this)" }
    check("A.max_lines_16", constInt(RU, "MAX_LINES") == 16)
    check("A.max_chars_1200", constInt(RU, "MAX_CHARS") == 1200)
    check("A.null_is_null", here && detail(null) == null)
    check("A.blank_is_null", here && detail("  \n\t \r\n ") == null)
    check("A.trimmed", detail("\n  fatal: not a git repository\n\n") == "fatal: not a git repository")
    check("A.crlf_to_lf", detail("error: a\r\nhint: b\rhint: c") == "error: a\nhint: b\nhint: c") { "got=${detail("error: a\r\nhint: b\rhint: c")}" }
    val tabs = "fatal: Consolu test bed: forced git failure (shim-state/git-fail)\n\tline two\n  line three"
    check("A.short_multiline_kept", detail(tabs) == tabs)
    val sixteen = (1..16).joinToString("\n") { "l$it" }
    check("A.exactly_16_lines_kept", detail(sixteen) == sixteen)
    val forty = (1..40).joinToString("\n") { "warning: line $it" }
    val d40 = detail(forty)
    val ls = d40?.split('\n') ?: emptyList()
    check("A.40_lines_cut_to_16_plus_ellipsis", ls.size == 17 && ls[0] == "warning: line 1" && ls[15] == "warning: line 16" && ls[16] == "…") {
        "lines=${ls.size} last=${ls.lastOrNull()}" }
    val long = "x".repeat(5000)
    val dl = detail(long)
    check("A.5000_chars_cut_to_1200_with_ellipsis", dl != null && dl.length == 1200 && dl.endsWith("…") && dl.startsWith("xxxx")) { "len=${dl?.length}" }
    val exact = "y".repeat(1200)
    check("A.exactly_1200_kept", detail(exact) == exact)
    // a surrogate pair straddling the cut (index 1198/1199) is dropped whole, never split
    val emoji = "a".repeat(1198) + "\uD83D\uDE00" + "b".repeat(50)
    val de = detail(emoji)
    val okSur = de != null && de.length <= 1200 && de.endsWith("…") && de.none { Character.isSurrogate(it) }
    check("A.surrogate_pair_never_split", okSur) { "len=${de?.length}" }
    // lines and chars together: 16 long lines → line cut first, then the char cap. 1.2.44 C79-B (rev-vc90 NIT-3): the char
    // cut now ends at the line break 195 chars before it (index 1004) → 5 whole lines + "\n…" (1,006 chars), was 1,200 mid-line
    val wide = (1..30).joinToString("\n") { "z".repeat(200) }
    val dw = detail(wide)
    check("A.lines_then_chars", dw != null && dw.length == 1006 && dw.endsWith("\n…") && dw.count { it == '\n' } == 5 &&
        dw.split('\n').dropLast(1).all { it.length == 200 }) {
        "len=${dw?.length} nl=${dw?.count { it == '\n' }}" }
}

// ------------------------------------------------------------------------------------------------ B
private fun src(prop: String): String {
    val p = System.getProperty(prop) ?: return ""
    val f = File(p)
    return if (f.isFile) stripComments(f.readText()) else ""
}

private fun fnBody(s: String, sig: String): String {
    val i = s.indexOf(sig)
    if (i < 0) return ""
    val j = s.indexOf("\n    private fun ", i + sig.length).let { if (it < 0) s.indexOf("\n    fun ", i + sig.length) else it }
    return if (j < 0) s.substring(i) else s.substring(i, j)
}

private fun groupB() {
    val g = src("fix102.git")
    check("B.src_present", g.isNotEmpty()) { "no GitActivity source" }
    val probe = fnBody(g, "private fun probeState(")
    // 1.2.44 C79-B (rev-vc90 NIT-4): the call also passes the parser's typed fallback, so the signature is a prefix match
    check("B.error_branch_calls_errorState", Regex("""else\s+errorState\(p\.text(, GitErrorText\.own\(p\))?\)""").containsMatchIn(probe)) { "probeState len=${probe.length}" }
    check("B.no_raw_stderr_body", g.isNotEmpty() && !g.contains("p.text.take(600)"))
    val es = fnBody(g, "private fun errorState(raw: String")
    check("B.errorState_defined", es.isNotEmpty())
    check("B.title_only_state_with_retry",
        es.contains("showState(R.drawable.ic_cl_alert, getString(R.string.p5t_git_error_t), null, true)"))
    check("B.detail_from_rules", Regex("""val d = GitErrorText\.stateDetail\(raw\) \?: return""").containsMatchIn(es))
    check("B.caption_git_said", es.contains("getString(R.string.p10t_git_said)") && es.contains("empty.extra.addView(Ui.text("))
    check("B.mono_box_cleaned_selectable",
        es.contains("Ui.monoText(this, GitLink.shownMultiline(d)") && es.contains("setTextIsSelectable(true)"))
    check("B.box_scrolls_sideways_in_extra",
        es.contains("HorizontalScrollView(this)") && es.contains("hs.addView(") && es.contains("empty.extra.addView(hs"))
    // showState must clear extra first, so a card never stacks two boxes
    val ss = fnBody(g, "private fun showState(")
    check("B.showState_clears_extra", ss.contains("empty.extra.removeAllViews()"))
    // strings in EN + 繁中
    for ((lang, prop) in listOf("en" to "fix102.en", "zh" to "fix102.zh")) {
        val dir = File(System.getProperty(prop) ?: "")
        val all = dir.listFiles { f -> f.name.endsWith(".xml") }?.joinToString("\n") { it.readText() } ?: ""
        check("B.strings_$lang", all.contains("name=\"p5t_git_error_t\"") && all.contains("name=\"p10t_git_said\""))
    }
}

/** Kotlin source with every comment removed, string aware (copy of fix101's C74-F stripComments). */
internal fun stripComments(s: String): String {
    val out = StringBuilder(s.length)
    var i = 0
    val n = s.length
    fun at(k: Int, t: String) = s.startsWith(t, k)
    lateinit var code: (Int, Boolean) -> Int
    fun str(start: Int, raw: Boolean): Int {
        var k = start + if (raw) 3 else 1
        out.append(s, start, k)
        while (k < n) {
            if (raw && at(k, "\"\"\"")) {
                var e = k; while (e < n && s[e] == '"') e++
                out.append(s, k, e); return e
            }
            val c = s[k]
            if (!raw && c == '\\' && k + 1 < n) { out.append(s, k, k + 2); k += 2; continue }
            if (!raw && c == '"') { out.append(c); return k + 1 }
            if (!raw && c == '\n') { out.append(c); return k + 1 }
            if (c == '$' && k + 1 < n && s[k + 1] == '{') { out.append("\${"); k = code(k + 2, true); continue }
            out.append(c); k++
        }
        return k
    }
    code = { start, inTemplate ->
        var k = start; var depth = 0; var stop = -1
        while (k < n && stop < 0) {
            when {
                at(k, "//") -> { while (k < n && s[k] != '\n') k++; out.append(' ') }
                at(k, "/*") -> {
                    var d = 0
                    while (k < n) {
                        if (at(k, "/*")) { d++; k += 2 } else if (at(k, "*/")) { d--; k += 2; if (d == 0) break }
                        else { if (s[k] == '\n') out.append('\n'); k++ }
                    }
                    out.append(' ')
                }
                at(k, "\"\"\"") -> k = str(k, true)
                s[k] == '"' -> k = str(k, false)
                s[k] == '\'' -> {
                    var e = k + 1
                    while (e < n && s[e] != '\'' && s[e] != '\n') { if (s[e] == '\\') e++; e++ }
                    e = Math.min(n, e + 1); out.append(s, k, e); k = e
                }
                s[k] == '{' -> { depth++; out.append('{'); k++ }
                s[k] == '}' -> {
                    if (inTemplate && depth == 0) { out.append('}'); stop = k + 1 } else { depth--; out.append('}'); k++ }
                }
                else -> { out.append(s[k]); k++ }
            }
        }
        if (stop >= 0) stop else k
    }
    while (i < n) i = code(i, false).let { if (it <= i) i + 1 else it }
    return out.toString()
}

private fun groupS() {
    val out = stripComments("val a = 1 // errorState(p.text)\n/* p.text.take(600) */ val b = \"x // y\"")
    check("S.strip_comments", !out.contains("errorState") && !out.contains("take(600)") && out.contains("\"x // y\""))
}

fun main() {
    groupS(); groupA(); groupB()
    if (missing.isNotEmpty()) println("missing (CONTROL expects these): ${missing.take(6)}")
    println("SUMMARY fix102 $passed/${passed + failed} passed")
    if (failed > 0) System.exit(1)
}
