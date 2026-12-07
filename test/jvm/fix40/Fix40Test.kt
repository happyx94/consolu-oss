// Lu Labs — Consolu 1.0, round-2 lane fix40 (coordinator C21): JVM tests for ux-vc39 UX39-1/-2/-3/-5/-6/-7/-8.
// Pure JVM (no android.*; tools/fix40_test.sh gates that). Reads the tree's sources and resources by path:
//   -Dfix40.src=app/src/main/java   -Dfix40.res=app/src/main/res   -Dfix40.fixture=test/jvm/fix40/fixture
//  1. "spoken-sep": a source scan of every .kt/.java under app/src/main/java for the visible separator `cl_sep`
//     (" · " / 「・」) inside a SPOKEN expression — `contentDescription =`, `stateDescription =`,
//     `announceForAccessibility(`, `setContentDescription(`, `setStateDescription(`, `announce…(` — directly, through a
//     same-file val/var alias (`val sep = getString(R.string.cl_sep)`, nearest definition before the statement wins) or
//     through a cl_sep function (`FilesUi.sep(ctx)`). BUILD_BRIEF P-2: spoken joins use cl_a11y_join (「，」). The one
//     allowed form converts a visible separator: `.replace(<cl_sep>, join)` (VaultUi, SaveUi.spoken). Tree count must be 0;
//     the fixtures prove the scanner fires (SpokenSepBad.kt.txt: 7) and stays quiet on look-alikes (SpokenSepGood.kt.txt: 0).
//  2. source checks of the UX39-1/-2/-3/-5 code shapes; 3. the three zh strings (UX39-6/-7/-8) + their EN twins.
//  4. "sec39-3" (C21 addendum A1 item 10, review-sec-vc39 SEC39-3): Names.visible on a U+202E link target + owner (compiled
//     with ui/files/model/Names.kt) + the display / raw sites in FilesUi, PropsSheet, FileSheet.
//  5. "sec39-2" (A1 item 11, SEC39-2): the kept tab set bound to its endpoint (compiled with core/edit/TabSet.kt): same
//     endpoint → kept; changed address / port / user / route / jump hop → empty; an old ts1 set → empty; + call-site shapes.
package com.lulabs.consolu.fix40

import com.lulabs.consolu.core.edit.TabSet
import com.lulabs.consolu.ui.files.model.Names
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

private var pass = 0
private var fail = 0
private val failures = ArrayList<String>()

private fun check(name: String, ok: Boolean, detail: String = "") {
    if (ok) pass++ else { fail++; failures.add("$name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun eq(name: String, got: Any?, want: Any?) = check(name, got == want, "got <$got> want <$want>")

// ------------------------------------------------------------------------------------------------ the scanner
/**
 * [src] with comments removed and string/char literal CONTENTS blanked (same length, newlines kept, so offsets and line
 * numbers still map). `${…}` templates inside strings stay code. Kotlin block comments nest.
 */
internal fun sanitize(src: String): String {
    val out = StringBuilder(src.length)
    // mode stack: 'C' code (with brace depth for a template), 'S' "string", 'R' """raw"""
    val modes = ArrayList<Char>(); modes.add('C')
    val braces = ArrayList<Int>(); braces.add(0)
    var i = 0
    fun blank(c: Char) { out.append(if (c == '\n') '\n' else ' ') }
    while (i < src.length) {
        val c = src[i]
        when (modes.last()) {
            'C' -> {
                if (c == '/' && i + 1 < src.length && src[i + 1] == '/') {
                    while (i < src.length && src[i] != '\n') { blank(src[i]); i++ }
                    continue
                }
                if (c == '/' && i + 1 < src.length && src[i + 1] == '*') {
                    var depth = 0
                    while (i < src.length) {
                        if (src.startsWith("/*", i)) { depth++; blank(src[i]); blank(src[i + 1]); i += 2; continue }
                        if (src.startsWith("*/", i)) { depth--; blank(src[i]); blank(src[i + 1]); i += 2; if (depth == 0) break; continue }
                        blank(src[i]); i++
                    }
                    continue
                }
                if (src.startsWith("\"\"\"", i)) { out.append("\"\"\""); i += 3; modes.add('R'); continue }
                if (c == '"') { out.append('"'); i++; modes.add('S'); continue }
                if (c == '\'') { // char literal: 'x', '\n', '\u1234', '"'
                    var j = i + 1
                    if (j < src.length && src[j] == '\\') j += 2 else j += 1
                    while (j < src.length && src[j] != '\'' && src[j] != '\n' && j - i < 10) j++
                    if (j < src.length && src[j] == '\'') {
                        out.append('\''); for (k in i + 1 until j) blank(src[k]); out.append('\''); i = j + 1; continue
                    }
                    out.append(c); i++; continue
                }
                if (c == '{') braces[braces.size - 1]++
                if (c == '}') {
                    if (braces.last() == 0 && modes.size > 1) { // end of a ${…} template: back to the string
                        out.append(c); i++; modes.removeAt(modes.size - 1); braces.removeAt(braces.size - 1); continue
                    }
                    braces[braces.size - 1]--
                }
                out.append(c); i++
            }
            'S' -> {
                if (c == '\\' && i + 1 < src.length) { blank(c); blank(src[i + 1]); i += 2; continue }
                if (c == '"') { out.append('"'); i++; modes.removeAt(modes.size - 1); continue }
                if (c == '$' && i + 1 < src.length && src[i + 1] == '{') { out.append("\${"); i += 2; modes.add('C'); braces.add(0); continue }
                if (c == '\n') { out.append('\n'); i++; modes.removeAt(modes.size - 1); continue } // unterminated: recover
                blank(c); i++
            }
            else -> { // raw string
                if (src.startsWith("\"\"\"", i)) {
                    var j = i + 3; while (j < src.length && src[j] == '"') j++ // """" at the end: the last 3 close it
                    for (k in i until j - 3) blank(src[k]); out.append("\"\"\""); i = j; modes.removeAt(modes.size - 1); continue
                }
                if (c == '$' && i + 1 < src.length && src[i + 1] == '{') { out.append("\${"); i += 2; modes.add('C'); braces.add(0); continue }
                blank(c); i++
            }
        }
    }
    return out.toString()
}

internal class Hit(val file: String, val line: Int, val stmt: String)

private val A11Y_START = Regex("""(?<!fun )\b(?:contentDescription|stateDescription)\s*=(?!=)|(?<!fun )\b(?:announceForAccessibility|setContentDescription|setStateDescription|announce\w*)\s*\(""")
private val SEP_RES = "R.string.cl_sep"
private val DEF = Regex("""\b(?:val|var)\s+(\w+)\b(?:\s*:\s*[\w.<>?]+)?\s*=(?!=)([^\n;]*)""")
private val GETTER_DEF = Regex("""\b(?:val|var)\s+(\w+)\s*:\s*[\w.<>?]+\s+get\(\)\s*=\s*([^\n;]*)""")
private val PARAM_DEF = Regex("""[(,]\s*(\w+)\s*:\s*(?:String|CharSequence)\??\s*[,)=]""")
private val FUN_DEF = Regex("""\bfun\s+(\w+)\s*\([^)\n]*\)\s*(?::\s*[\w.<>?]+)?\s*=\s*([^\n]*)""")
private val OBJECT = Regex("""\bobject\s+(\w+)""")
/** `.replace(<first argument>,` — the converting form's first argument is dropped before the check. */
private val REPLACE_ARG = Regex("""\.replace\(\s*(?:[^,()]|\((?:[^()]|\([^()]*\))*\))*,""")

/** cl_sep functions defined in [clean] (single-expression `fun x(…) = …R.string.cl_sep…`): "Obj.x(" and the bare name. */
internal fun sepFunctions(clean: String): Pair<Set<String>, Set<String>> {
    val qualified = HashSet<String>(); val bare = HashSet<String>()
    for (m in FUN_DEF.findAll(clean)) {
        if (!m.groupValues[2].contains(SEP_RES)) continue
        val obj = OBJECT.findAll(clean.substring(0, m.range.first)).lastOrNull()?.groupValues?.get(1)
        bare.add(m.groupValues[1]); if (obj != null) qualified.add("$obj.${m.groupValues[1]}(")
    }
    return qualified to bare
}

/** The spoken expression starting at [start]: to a top-level `;`, the close of an enclosing block, or its last continuation line. */
private fun statement(clean: String, start: Int): String {
    val sb = StringBuilder(); var depth = 0; var i = start; var lines = 0
    while (i < clean.length) {
        val c = clean[i]
        if (c == '(' || c == '[' || c == '{') depth++
        if (c == ')' || c == ']' || c == '}') { depth--; if (depth < 0) break }
        if (c == ';' && depth == 0) break
        if (c == '\n') {
            val soFar = sb.toString().trimEnd()
            val next = clean.substring(i + 1, clean.indexOf('\n', i + 1).let { if (it < 0) clean.length else it }).trimStart()
            val cont = depth > 0 || listOf("+", "(", ",", ".", "?:", "&&", "||", "=", "{", "->", "-").any { soFar.endsWith(it) } ||
                listOf(".", "?.", "+", "?:", "&&", "||").any { next.startsWith(it) }
            if (!cont || ++lines > 15) break
        }
        sb.append(c); i++
    }
    return sb.toString()
}

internal fun scan(name: String, src: String, globalSepCalls: Set<String>): Pair<List<Hit>, Int> {
    val clean = sanitize(src)
    val (_, bareFuns) = sepFunctions(clean)
    // definitions of names: offset -> isSep (nearest one before a statement wins)
    val defs = HashMap<String, ArrayList<Pair<Int, Boolean>>>()
    fun isSepExpr(rhs: String) = rhs.contains(SEP_RES) || globalSepCalls.any { rhs.contains(it) } ||
        bareFuns.any { Regex("""(?<![\w.])${Regex.escape(it)}\s*\(""").containsMatchIn(rhs) }
    for (m in DEF.findAll(clean)) defs.getOrPut(m.groupValues[1]) { ArrayList() }.add(m.range.first to isSepExpr(m.groupValues[2]))
    for (m in GETTER_DEF.findAll(clean)) defs.getOrPut(m.groupValues[1]) { ArrayList() }.add(m.range.first to isSepExpr(m.groupValues[2]))
    for (m in PARAM_DEF.findAll(clean)) defs.getOrPut(m.groupValues[1]) { ArrayList() }.add(m.range.first to false)
    val hits = ArrayList<Hit>(); var statements = 0
    for (m in A11Y_START.findAll(clean)) {
        statements++
        val stmt = REPLACE_ARG.replace(statement(clean, m.range.first), ".replace(")
        var bad = stmt.contains(SEP_RES) || globalSepCalls.any { stmt.contains(it) } ||
            bareFuns.any { Regex("""(?<![\w.])${Regex.escape(it)}\s*\(""").containsMatchIn(stmt) }
        if (!bad) for ((alias, list) in defs) {
            val nearest = list.filter { it.first < m.range.first }.maxByOrNull { it.first } ?: continue
            if (nearest.second && Regex("""(?<![\w.])${Regex.escape(alias)}\b(?!\s*\()""").containsMatchIn(stmt)) { bad = true; break }
        }
        if (bad) {
            val line = clean.substring(0, m.range.first).count { it == '\n' } + 1
            hits.add(Hit(name, line, stmt.replace(Regex("\\s+"), " ").trim().take(160)))
        }
    }
    return hits to statements
}

/** Every .kt/.java under [root]: the cl_sep functions first (tree-wide), then each file. */
internal fun scanTree(root: File): Pair<List<Hit>, Int> {
    val files = root.walkTopDown().filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) }.sortedBy { it.path }.toList()
    val texts = files.associateWith { it.readText() }
    val global = HashSet<String>()
    for ((_, t) in texts) global.addAll(sepFunctions(sanitize(t)).first)
    val hits = ArrayList<Hit>(); var n = 0
    for ((f, t) in texts) { val (h, s) = scan(f.relativeTo(root).path, t, global); hits.addAll(h); n += s }
    return hits to n
}

private fun spokenSepCases(src: File, fixtures: File) {
    // the fixtures first: the scanner fires on the 7 known-bad shapes and on nothing else
    val bad = File(fixtures, "SpokenSepBad.kt.txt").readText()
    val (bh, _) = scan("SpokenSepBad", bad, sepFunctions(sanitize(bad)).first)
    eq("fixture: 7 bad spoken cl_sep sites found", bh.size, 7)
    val wantLines = bad.split('\n').withIndex().filter { Regex("""// BAD \d""").containsMatchIn(it.value) }.map { it.index + 1 }
    eq("fixture: hits on the 7 marked statements (first line)", bh.map { it.line }, wantLines)
    val good = File(fixtures, "SpokenSepGood.kt.txt").readText()
    val (gh, gs) = scan("SpokenSepGood", good, sepFunctions(sanitize(good)).first)
    check("fixture: 0 false positives on look-alikes", gh.isEmpty(), gh.joinToString("; ") { "${it.line}: ${it.stmt}" })
    check("fixture: the look-alike statements were scanned (≥ 6)", gs >= 6, "scanned $gs")
    // sanitize keeps offsets
    eq("sanitize keeps the length", sanitize(good).length, good.length)
    eq("sanitize keeps the lines", sanitize(good).count { it == '\n' }, good.count { it == '\n' })
    // the tree
    val (hits, n) = scanTree(src)
    println("  spoken-sep: $n spoken statements scanned in ${src.walkTopDown().count { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) }} files; hits ${hits.size}")
    for (h in hits) println("    HIT ${h.file}:${h.line}: ${h.stmt}")
    eq("tree: spoken cl_sep joins (UX39-1, P-2)", hits.size, 0)
    check("tree: the scanner saw the app's spoken statements (> 150)", n > 150, "scanned $n")
}

// ------------------------------------------------------------------------------------------------ source shapes
private fun read(src: File, rel: String): String = File(src, "com/lulabs/consolu/$rel").readText()

private fun sourceCases(src: File) {
    // UX39-1
    val ws = read(src, "ui/workspace/WorkspaceActivity.kt")
    check("UX39-1 WorkspaceActivity sub-line label = A11y.joinAll", ws.contains("bar.subV.contentDescription = if (land) null else com.lulabs.consolu.ui.common.A11y.joinAll(this, listOfNotNull(user) + spoken)"))
    check("UX39-1 WorkspaceActivity visible sub-line still uses cl_sep", ws.contains("val sep = getString(R.string.cl_sep)") && ws.contains("fitSubLine(user, rest, restNoTiming, sep)"))
    val su = read(src, "ui/edit/save/SaveUi.kt")
    check("UX39-1 SaveUi.spoken joins with A11y + converts a visible cl_sep", su.contains("fun spoken(ctx: Context, vararg parts: CharSequence?): String") &&
        su.contains("A11y.joinAll(ctx, parts.map { p -> p?.toString()?.replace(dot, join) })"))
    check("UX39-1 SaveUi note + StepRow use spoken", su.contains("c.contentDescription = spoken(ctx, title, body)") &&
        su.contains("contentDescription = SaveUi.spoken(c, labelV.text, valueV.text?.takeIf { valueV.visibility == View.VISIBLE }, state)"))
    val dv = read(src, "ui/edit/save/DiffView.kt")
    check("UX39-1 DiffView bidi note uses SaveUi.spoken", dv.contains("v.contentDescription = SaveUi.spoken(ctx, title,"))
    // UX39-2
    val fa = read(src, "ui/files/FilesActivity.kt")
    val band = Regex("""const val FAB_BAND_DP = (\d+)""").find(fa)?.groupValues?.get(1)?.toInt()
    eq("UX39-2 FAB_BAND_DP", band, 96)
    val fabSize = Regex("""root\.addView\(fab, Ui\.flp\(dp\(this, (\d+)\), dp\(this, \d+\)""").find(fa)?.groupValues?.get(1)?.toInt()
    val fabMargin = Regex("""val fb = dp\(this, (\d+)\) \+""").find(fa)?.groupValues?.get(1)?.toInt()
    check("UX39-2 band clears the FAB (size + margin + ≥ 8 dp gap ≤ band)", fabSize != null && fabMargin != null && band != null &&
        fabSize + fabMargin + 8 <= band, "fab $fabSize + margin $fabMargin vs band $band")
    check("UX39-2 non-selectable footer spacer", fa.contains("addFooterView(android.widget.Space(this@FilesActivity).apply {") &&
        fa.contains("minimumHeight = dp(this@FilesActivity, FAB_BAND_DP)") && fa.contains("}, null, false)"))
    check("UX39-2 footer added before the adapter", fa.indexOf("addFooterView(android.widget.Space(") in 1 until fa.indexOf("adapter = this@FilesActivity.adapter"))
    check("UX39-2 footer is not a TalkBack stop", fa.contains("importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO\n            }, null, false)"))
    check("UX39-2 list padding no longer carries the 96 dp band", !fa.contains("dp(this@FilesActivity, 8), dp(this@FilesActivity, 96))") &&
        fa.contains("val listBottom = if (on) 0 else navInset") && !fa.contains("+ dp(this, 96)"))
    check("UX39-2 revealRow keeps the row above the band", fa.contains("val bottom = list.height - list.paddingBottom - dp(this@FilesActivity, FAB_BAND_DP)"))
    check("UX39-2 row guard counts our rows, not the footer", fa.contains("val rows = this@FilesActivity.adapter.count") && !fa.contains("list.adapter?.count"))
    check("UX39-2 no header view / no adapter cast / no position-based item click", !fa.contains("addHeaderView(") &&
        !Regex("""list\.adapter\s+as\b""").containsMatchIn(fa) && !fa.contains("setOnItemClickListener") && !fa.contains("setOnItemLongClickListener"))
    // UX39-3
    val bs = read(src, "ui/edit/save/BackupsSheet.kt")
    check("UX39-3 stack rule = Fields.addPair's (huge text, < 600 dp)", bs.contains("val stackTrail = Ui.hugeText(ctx) && Ui.widthDp(ctx) in 1 until 600"))
    check("UX39-3 trail under the texts when stacked, else the row's trail",
        bs.contains("if (stackTrail) row.texts.addView(trail, lp(WRAP, WRAP).m(ctx, 0, 4, 0, 0)) else row.trail(trail)"))
    check("UX39-3 row.onClick after the trail is placed", bs.indexOf("if (stackTrail) row.texts.addView(trail") in 1 until bs.indexOf("if (canView) row.onClick { view(b) }"))
    check("UX39-3 Restore keeps its full a11y label", bs.contains("btn.contentDescription = ctx.getString(R.string.ed_sv_backups_restore_a11y, absolute(ctx, b.savedAtMillis))"))
    check("UX39-3 the title keeps ellipsize + 2 lines at Large", bs.contains("row.title.maxLines = if (large) 2 else 1") && bs.contains("row.title.ellipsize = android.text.TextUtils.TruncateAt.END"))
    // UX39-5
    val ef = read(src, "ui/edit/EditorFind.kt")
    check("UX39-5 no fixed 44 dp box height", !ef.contains("dp(ctx, 44)"))
    check("UX39-5 the 3 boxes are WRAP", ef.contains("row1.addView(box(query), lp(0, WRAP, 1f))") && ef.contains("row3.addView(box(replace), lp(MATCH, WRAP))") &&
        ef.contains("row3.addView(box(replace), lp(0, WRAP, 1f))"))
    check("UX39-5 box() has a 44 dp minimum", Regex("""private fun box\(e: EditText\): LinearLayout = Ui\.hbox\(context\)\.apply \{[^}]*minimumHeight = dp\(context, 44\)""").containsMatchIn(ef))
}

// ------------------------------------------------------------------------------------------------ SEC39-3 (A1 item 10)
private fun sec393Cases(src: File) {
    // what the row / sheets now show: Names.visible on the server's link target and owner / group text
    val target = "\u202Egpj.exe"
    eq("SEC39-3 U+202E link target shown as U+FFFD", Names.visible(target), "\uFFFDgpj.exe")
    eq("SEC39-3 U+202E owner shown as U+FFFD", Names.visible("ro\u202Eot"), "ro\uFFFDot")
    val sub = "→ " + Names.visible(target) + " · Nov 2"
    check("SEC39-3 the link sub-line carries no hidden character", !Names.hasHidden(sub) && !sub.contains('\u202E'), sub)
    eq("SEC39-3 isolates / zero-width / ALM in a target", Names.visible("a\u2066b\u200Bc\u061Cd"), "a\uFFFDb\uFFFDc\uFFFDd")
    eq("SEC39-3 plain owner unchanged", Names.visible("www-data"), "www-data")
    eq("SEC39-3 ZWJ (emoji) kept", Names.visible("a\u200Db"), "a\u200Db")
    // the code shapes: every display site wraps, the opening / comparing sites stay raw
    val fu = read(src, "ui/files/FilesUi.kt")
    check("SEC39-3 FilesUi.subLine owner through Names.visible", fu.contains("val owner = com.lulabs.consolu.ui.files.model.Names.visible(FFmt.owner(e.ownerName, e.uid))"))
    check("SEC39-3 FilesUi.subLine link target through Names.visible", fu.contains("val t = e.linkTarget?.let { com.lulabs.consolu.ui.files.model.Names.visible(it) }") &&
        fu.contains("ctx.getString(R.string.fl_link_arrow, t)"))
    val ps = read(src, "ui/files/PropsSheet.kt")
    check("SEC39-3 PropsSheet link fact through Names.visible", ps.contains("one.linkTarget?.let { fact(R.string.fl_props_link, com.lulabs.consolu.ui.files.model.Names.visible(it), mono = true) }"))
    check("SEC39-3 PropsSheet owner + group start values through Names.visible",
        ps.contains("owner.setValue(com.lulabs.consolu.ui.files.model.Names.visible(FFmt.owner(first.ownerName, first.uid)))") &&
        ps.contains("group.setValue(com.lulabs.consolu.ui.files.model.Names.visible(FFmt.owner(first.groupName, first.gid)))"))
    check("SEC39-3 PropsSheet resolve() still compares the RAW names", ps.contains("if (!group && e.ownerName == s) return e.uid") &&
        ps.contains("if (group && e.groupName == s) return e.gid"))
    val fs = read(src, "ui/files/FileSheet.kt")
    check("SEC39-3 FileSheet broken-link note through Names.visible", fs.contains("a.getString(R.string.fl_link_broken_note, e.linkTarget?.let { Names.visible(it) } ?: \"?\")"))
    check("SEC39-3 FileSheet owner trail through Names.visible", fs.contains("val owner = Names.visible(FFmt.owner(e.ownerName, e.uid))"))
    check("SEC39-3 FileSheet opens the RAW link target", fs.contains("val t = FsPath.normalize(e.linkTarget, FsPath.parent(e.path))"))
    // tree-wide: no owner text reaches the UI raw through Fmt.owner
    var total = 0; var wrapped = 0
    src.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.forEach { f ->
        val t = f.readText()
        total += Regex("""\bF?Fmt\.owner\(""").findAll(t).count { !t.substring(maxOf(0, it.range.first - 4), it.range.first).endsWith("fun ") }
        wrapped += Regex("""Names\.visible\(F?Fmt\.owner\(""").findAll(t).count()
    }
    check("SEC39-3 every Fmt.owner(...) call in the app is wrapped in Names.visible", total in 1..wrapped, "calls $total wrapped $wrapped")
}

// ------------------------------------------------------------------------------------------------ SEC39-2 (A1 item 11)
private fun sec392Cases(src: File) {
    val now = 1_763_000_000_000L
    val set = listOf(TabSet.Entry("/etc/nginx/nginx.conf", true, 3, 1, true), TabSet.Entry("/home/demo/a.txt", false, 10, 2, false))
    val ep = TabSet.endpoint("demo", "box.example", 22)
    val kept = TabSet.encodeFor(ep, set, now - 1000)
    val back = TabSet.decodeFor(kept, now, ep)
    eq("SEC39-2 same endpoint: the set comes back", back, TabSet.normalize(set))
    check("SEC39-2 same endpoint: the root tab stays root", back.firstOrNull()?.asRoot == true)
    eq("SEC39-2 changed address: nothing", TabSet.decodeFor(kept, now, TabSet.endpoint("demo", "other.example", 22)).size, 0)
    eq("SEC39-2 changed port: nothing", TabSet.decodeFor(kept, now, TabSet.endpoint("demo", "box.example", 2222)).size, 0)
    eq("SEC39-2 changed user: nothing", TabSet.decodeFor(kept, now, TabSet.endpoint("root", "box.example", 22)).size, 0)
    eq("SEC39-2 changed route (now via Access): nothing", TabSet.decodeFor(kept, now, TabSet.endpoint("demo", "box.example", 22, listOf("cf", "ssh.example"))).size, 0)
    val viaA = TabSet.endpoint("demo", "10.0.0.5", 22, listOf("via", "hop1", "u", "bastion.example", "22"))
    val viaB = TabSet.endpoint("demo", "10.0.0.5", 22, listOf("via", "hop1", "u", "other-bastion.example", "22"))
    eq("SEC39-2 a jump hop re-pointed: nothing", TabSet.decodeFor(TabSet.encodeFor(viaA, set, now), now, viaB).size, 0)
    eq("SEC39-2 same jump chain: kept", TabSet.decodeFor(TabSet.encodeFor(viaA, set, now), now, viaA).size, 2)
    eq("SEC39-2 letter case counts (fail closed)", TabSet.decodeFor(kept, now, TabSet.endpoint("demo", "Box.example", 22)).size, 0)
    check("SEC39-2 fields can't run together", TabSet.endpoint("ab", "c", 22) != TabSet.endpoint("a", "bc", 22) &&
        TabSet.endpoint("u", "h", 22) != TabSet.endpoint("u", "h", 2222))
    // an old (vc39) set has no endpoint: dropped, while TabSet.decode (ed10's API) still reads it as before
    val old = TabSet.encode(set, now - 1000)
    eq("SEC39-2 old ts1 set = mismatch (dropped once)", TabSet.decodeFor(old, now, ep).size, 0)
    eq("SEC39-2 TabSet.decode still reads ts1 (ed10 unchanged)", TabSet.decode(old, now).size, 2)
    eq("SEC39-2 no endpoint known: nothing", TabSet.decodeFor(kept, now, null).size + TabSet.decodeFor(kept, now, "").size, 0)
    eq("SEC39-2 too old with the same endpoint: nothing", TabSet.decodeFor(TabSet.encodeFor(ep, set, now - TabSet.MAX_AGE_MS - 1), now, ep).size, 0)
    eq("SEC39-2 damaged heads: nothing", listOf("ep1\t$ep", "ep2\t$ep\n" + old, "ep1\n" + old, "ep1\t$ep\\q\n" + old, "")
        .sumOf { TabSet.decodeFor(it, now, ep).size }, 0)
    val odd = TabSet.endpoint("a\tb", "h\\x\ny", 22, listOf("cf", "t\tz"))
    eq("SEC39-2 tab / newline / backslash in an endpoint round-trip", TabSet.decodeFor(TabSet.encodeFor(odd, set, now), now, odd).size, 2)
    check("SEC39-2 the wire holds paths + endpoint only (no text)", kept.startsWith("ep1\t") && kept.lines().size == 1 + 1 + 2)
    // the code shapes
    val st = read(src, "ui/edit/TabSetStore.kt")
    check("SEC39-2 TabSetStore saves bound + reads bound only", st.contains("TabSet.encodeFor(ep, n, System.currentTimeMillis())") &&
        st.contains("TabSet.decodeFor(s, System.currentTimeMillis(), endpoint(ctx, hostId, sessionId))") &&
        !st.contains("TabSet.decode(") && !st.contains("TabSet.encode("))
    check("SEC39-2 TabSetStore forgets a mismatched / damaged set", st.contains("if (set.isEmpty()) p.edit().remove(PREFIX + hostId).apply()"))
    check("SEC39-2 the key is unchanged (Drafts.forgetHost still finds it)", st.contains("private const val PREFIX = \"set.v1.\"") &&
        read(src, "ui/edit/drafts/Drafts.kt").contains("TabSetStore.forget(ctx, hostId)"))
    check("SEC39-2 endpoint = the live session's host, else the saved one; Access hostname, never its auth",
        st.contains("Backend.sessions(ctx).session(sessionId)?.host?.takeIf { it.id == hostId }") &&
        st.contains("is Route.CloudflareAccess -> listOf(\"cf\", r.accessHostname)") && !st.contains(".auth"))
    val ea = read(src, "ui/edit/EditorActivity.kt")
    check("SEC39-2 restoreTabSet takes for the tab's session", ea.contains("val set = TabSetStore.take(this, hostId, launched.st.sessionId)"))
    check("SEC39-2 rememberTabsForNav saves for the tabs' session", ea.contains("}, list.first().st.sessionId) // fix40 (SEC39-2)"))
    check("SEC39-2 WorkspaceNav peeks for its session", read(src, "ui/workspace/WorkspaceNav.kt").contains("TabSetStore.peek(from, hostId, sessionId)"))
    var unbound = 0
    src.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.forEach { f ->
        unbound += Regex("""TabSetStore\.(?:take|peek)\(\s*[\w.]+\s*,\s*[\w.]+\s*\)""").findAll(f.readText()).count()
    }
    eq("SEC39-2 no take/peek call without a session id in the tree", unbound, 0)
}

// ------------------------------------------------------------------------------------------------ strings
private fun strings(f: File): Map<String, String> {
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
    val nl = doc.getElementsByTagName("string"); val m = LinkedHashMap<String, String>()
    for (i in 0 until nl.length) { val e = nl.item(i) as org.w3c.dom.Element; m[e.getAttribute("name")] = e.textContent }
    return m
}

private fun stringCases(res: File) {
    val zhF = strings(File(res, "values-zh-rTW/files_strings.xml")); val enF = strings(File(res, "values/files_strings.xml"))
    eq("UX39-6 zh fl_new_in", zhF["fl_new_in"], "位於：%1\$s"); eq("UX39-6 EN fl_new_in unchanged", enF["fl_new_in"], "In %1\$s")
    val zhS = strings(File(res, "values-zh-rTW/p10s_strings.xml")); val enS = strings(File(res, "values/p10s_strings.xml"))
    eq("UX39-7 zh p10s_textsize_note", zhS["p10s_textsize_note"], "終端機文字的大小另外在下方的「終端機」區段設定。")
    eq("UX39-7 EN p10s_textsize_note unchanged", enS["p10s_textsize_note"], "The terminal keeps its own text size, under Terminal.")
    val zhK = strings(File(res, "values-zh-rTW/p10k_strings.xml")); val enK = strings(File(res, "values/p10k_strings.xml"))
    eq("UX39-8 zh p10k_rel_future", zhK["p10k_rel_future"], "時間在未來"); eq("UX39-8 EN p10k_rel_future unchanged", enK["p10k_rel_future"], "in the future")
    // the joins the fixes rely on
    eq("cl_a11y_join EN", strings(File(res, "values/strings.xml"))["cl_a11y_join"]?.replace("\"", ""), ", ")
    eq("cl_a11y_join zh", strings(File(res, "values-zh-rTW/strings.xml"))["cl_a11y_join"]?.replace("\"", ""), "，")
    eq("cl_sep zh (visible)", strings(File(res, "values-zh-rTW/strings.xml"))["cl_sep"], "・")
    // no stray ASCII space / half-width colon in the new zh texts
    for (v in listOf(zhF["fl_new_in"], zhS["p10s_textsize_note"], zhK["p10k_rel_future"]))
        check("zh full-width punctuation: $v", v != null && !v.contains(": ") && !v.contains(" ") && !v.contains(","))
}

fun main() {
    val src = File(System.getProperty("fix40.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix40.res") ?: "app/src/main/res")
    val fixtures = File(System.getProperty("fix40.fixture") ?: "test/jvm/fix40/fixture")
    val groups = listOf<Pair<String, () -> Unit>>("spoken-sep" to { spokenSepCases(src, fixtures) }, "source" to { sourceCases(src) },
        "strings" to { stringCases(res) }, "sec39-3" to { sec393Cases(src) }, "sec39-2" to { sec392Cases(src) })
    for ((name, f) in groups) {
        val p0 = pass; val f0 = fail
        try { f() } catch (t: Throwable) { fail++; failures.add("$name threw ${t.javaClass.simpleName}: ${t.message}") }
        println("  $name: ${pass - p0} pass, ${fail - f0} fail")
    }
    for (x in failures) println("FAIL $x")
    println("Fix40Test: ${pass + fail} checks, $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
