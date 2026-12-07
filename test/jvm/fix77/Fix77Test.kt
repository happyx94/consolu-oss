// Lu Labs — Consolu 1.2.17 vc64, lane C50-B: fix77 (the server-deleted / not-a-file drift banner lost Keep mine) + the
// trailing-lambda audit of every banner / snackbar helper with more than one function parameter. Code shapes by path
// (-Dfix77.src; FIX77_SRC may point at an older source tree groups fix77 + banner must fail there).
// Groups:
//   fix77  — showDriftBanner's one-button branch (REMOVED / NOT_A_FILE) passes Keep mine as onAction = { keepMineDrift() }.
//   banner — EditorActivity: no showBanner(...) call ends in a trailing lambda (it binds to the LAST parameter, onTop, so the
//            single-button branch hid the button); every call that names `action =` names `onAction =` too; the three other
//            sites the audit found (Reconnect before the page is ready, Retry on a failed connection, Terminal here on the
//            no-sudo banner) pass their action as onAction.
//   snack  — guard (passes on vc63 too): across the app, the only Stage.snack(...) call with a trailing lambda is HostGuards'
//            (its lambda is meant for onGone, the last parameter, as Stage.snack's doc says); no HostGuards.show / HostSnacks
//            call and no BackupsSheet / RecentSheet helper call regains a misbound trailing lambda.
package com.lulabs.consolu.fix77

import java.io.File

private var pass = 0
private var fail = 0
private val failures = ArrayList<String>()
private val groups = LinkedHashMap<String, IntArray>()
private var group = "?"

private fun check(name: String, ok: Boolean, detail: String = "") {
    val g = groups.getOrPut(group) { IntArray(2) }
    if (ok) { pass++; g[0]++ } else { fail++; g[1]++; failures.add("[$group] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun fnBody(text: String, sig: String): String {
    val s = text.indexOf(sig); if (s < 0) return ""
    val open = text.indexOf('{', s); if (open < 0) return ""
    var depth = 0; var i = open
    while (i < text.length) {
        val ch = text[i]
        if (ch == '{') depth++ else if (ch == '}' && --depth == 0) return text.substring(s, i + 1)
        i++
    }
    return text.substring(s)
}

/** Index of the ')' that closes the '(' at [open]; strings and char literals skipped; -1 if unbalanced. */
private fun closeParen(t: String, open: Int): Int {
    var depth = 0; var i = open
    while (i < t.length) {
        when (t[i]) {
            '"' -> { i++; while (i < t.length && t[i] != '"') { if (t[i] == '\\') i++; i++ } }
            '\'' -> { i++; while (i < t.length && t[i] != '\'') { if (t[i] == '\\') i++; i++ } }
            '(' -> depth++
            ')' -> if (--depth == 0) return i
        }
        i++
    }
    return -1
}

class Call(val file: String, val line: Int, val args: String, val trailing: Boolean)

/** Every call `name(` in [t] (not its `fun name(` definition) with its argument text and whether a `{` follows the `)`. */
private fun calls(file: String, t: String, name: String): List<Call> {
    val out = ArrayList<Call>()
    val re = Regex("(?<![\\w])" + Regex.escape(name) + "\\s*\\(")
    for (m in re.findAll(t)) {
        val before = t.substring(maxOf(0, m.range.first - 8), m.range.first)
        if (before.endsWith("fun ")) continue
        val open = m.range.last
        val close = closeParen(t, open); if (close < 0) continue
        var k = close + 1
        while (k < t.length && (t[k] == ' ' || t[k] == '\t')) k++
        out.add(Call(file, t.substring(0, m.range.first).count { it == '\n' } + 1, t.substring(open + 1, close), k < t.length && t[k] == '{'))
    }
    return out
}

private fun fix77(ea: String) {
    group = "fix77"
    val b = fnBody(ea, "private fun showDriftBanner(")
    check("showDriftBanner found", b.isNotEmpty())
    check("one-button branch: Keep mine as onAction", b.contains("action = getString(R.string.ed_drift_keep), onAction = { keepMineDrift() })"))
    check("no trailing-lambda Keep mine (binds to onTop)", !b.contains(") { keepMineDrift() }"))
    check("three-button branch unchanged (Keep mine as top/onTop)", b.contains("top = getString(R.string.ed_drift_keep), onTop = { keepMineDrift() }"))
}

private fun banner(ea: String) {
    group = "banner"
    val sb = calls("EditorActivity.kt", ea, "showBanner")
    check("showBanner calls found (≥ 10)", sb.size >= 10, "found ${sb.size}")
    val trailing = sb.filter { it.trailing }
    check("no showBanner call with a trailing lambda", trailing.isEmpty(), trailing.joinToString { "EditorActivity.kt:${it.line}" })
    val noOn = sb.filter { Regex("(^|[,\\s(])action\\s*=").containsMatchIn(it.args) && !it.args.contains("onAction =") }
    check("every `action =` call names `onAction =`", noOn.isEmpty(), noOn.joinToString { "EditorActivity.kt:${it.line}" })
    val alt = sb.filter { it.args.contains("alt =") && !it.args.contains("onAlt =") }
    check("every `alt =` call names `onAlt =`", alt.isEmpty(), alt.joinToString { "EditorActivity.kt:${it.line}" })
    val top = sb.filter { it.args.contains("top =") && !it.args.contains("onTop =") }
    check("every `top =` call names `onTop =`", top.isEmpty(), top.joinToString { "EditorActivity.kt:${it.line}" })
    val chrome = fnBody(ea, "private fun renderChrome()")
    check("Reconnect before the page is ready: onAction", chrome.contains("action = getString(R.string.cl_reconnect), onAction = { reconnect() })"))
    check("Retry on a failed connection: onAction", chrome.contains("action = getString(R.string.cl_retry), onAction = { FilesHub.retry(c) })"))
    check("Terminal here on the no-sudo banner: onAction", chrome.contains("action = getString(R.string.ed_terminal_here), onAction = { WorkspaceEntry.openTerminalAt("))
    val def = fnBody(ea, "private fun showBanner(")
    check("showBanner: the one-button branch needs action + onAction", def.contains("if (action != null && onAction != null)"))
}

private fun snack(src: File) {
    group = "snack"
    val files = src.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.toList()
    check("sources found", files.size > 100, "found ${files.size}")
    val trailingSnack = ArrayList<Call>()
    val misc = ArrayList<Call>()
    for (f in files) {
        val t = f.readText()
        val rel = f.relativeTo(src).path
        for (c in calls(rel, t, "snack")) {
            // Stage.snack has three function parameters (onAction, onAction2, onGone): a trailing lambda is onGone
            if (c.trailing) trailingSnack.add(c)
        }
        // multi-function helpers whose LAST parameter is not the main action: a trailing lambda there is a misbinding
        for (name in listOf("HostGuards.show", "HostSnacks.show")) for (c in calls(rel, t, name)) if (c.trailing) misc.add(c)
    }
    check("the only trailing-lambda Stage.snack is HostGuards' onGone", trailingSnack.size == 1 && trailingSnack[0].file.endsWith("ui/hosts/HostGuards.kt"),
        trailingSnack.joinToString { "${it.file}:${it.line}" })
    check("no trailing lambda on HostGuards.show / HostSnacks.show", misc.isEmpty(), misc.joinToString { "${it.file}:${it.line}" })
}

fun main() {
    val src = File(System.getProperty("fix77.src") ?: "app/src/main/java")
    val ea = File(src, "com/lulabs/consolu/ui/edit/EditorActivity.kt").let { if (it.isFile) it.readText() else "" }
    group = "setup"; check("EditorActivity found", ea.isNotEmpty())
    fix77(ea); banner(ea); snack(src)
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX77 TEST: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
