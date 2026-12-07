// Lu Labs — Consolu 1.2.17 vc64, lane C50-B: fix79 — Review's YAML check says plainly (EN + zh-TW) when it failed on a line
// indented with a tab, instead of the parser's English "tab characters must not be used in indentation".
// Compiled with core/edit (+ deps) like fix75; YamlTabs is reached by reflection so FIX79_CORE=<vc63 copy> still compiles
// and its groups fail as counts. Shapes / strings by path (-Dfix79.src / -Dfix79.res; vc63 copies → fail).
// Groups:
//   tabs    — YamlTabs.tabIndented: tab in the leading whitespace of line N (tab first, after spaces, CRLF files) → true;
//             tab after the first other character, spaces only, blank / missing lines, line 0 → false.
//   explains— only a FAILED YAML check (not JSON / TOML, not ok) on a tab-indented line gets the plain message.
//   shape   — EditorActivity.review(): the YamlTabs branch sits before the generic failure text and uses
//             ed_check_yaml_tab with r.line; the step stays FAILED (still blocks, as before); nothing else changes the text.
//   strings — ed_check_yaml_tab in EN and zh-TW, one %1$d each, no other format args.
package com.lulabs.consolu.fix79

import com.lulabs.consolu.core.edit.LocalFormat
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

private fun str(res: File, dir: String, name: String): String? {
    val f = File(res, "$dir/ed_editor_strings.xml"); if (!f.isFile) return null
    val m = Regex("<string name=\"" + Regex.escape(name) + "\">([^<]*)</string>").find(f.readText()) ?: return null
    return m.groupValues[1]
}

fun main() {
    val src = File(System.getProperty("fix79.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix79.res") ?: "app/src/main/res")
    val cls = try { Class.forName("com.lulabs.consolu.core.edit.YamlTabs") } catch (_: ClassNotFoundException) { null }
    val inst = cls?.getField("INSTANCE")?.get(null)
    val tab = cls?.let { try { it.getMethod("tabIndented", String::class.java, Integer.TYPE) } catch (_: NoSuchMethodException) { null } }
    val exp = cls?.let { try { it.getMethod("explains", LocalFormat::class.java, java.lang.Boolean.TYPE, Integer.TYPE, String::class.java) } catch (_: NoSuchMethodException) { null } }
    fun t(text: String, line: Int): Boolean? = tab?.invoke(inst, text, line) as Boolean?
    fun x(f: LocalFormat?, ok: Boolean, line: Int, text: String): Boolean? = exp?.invoke(inst, f, ok, line, text) as Boolean?

    group = "tabs"
    check("YamlTabs.tabIndented exists", tab != null)
    val compose = "services:\n  web:\n  \timage: nginx\n    ports:\n      - \"80:80\"\n"
    check("tab after spaces (line 3) → true", t(compose, 3) == true)
    check("spaces only (line 2) → false", t(compose, 2) == false)
    check("no indent (line 1) → false", t(compose, 1) == false)
    check("tab first → true", t("a:\n\tb: 1\n", 2) == true)
    check("CRLF file, tab line → true", t("a:\r\n\tb: 1\r\n", 2) == true)
    check("tab after the key (k: v<TAB># c) → false", t("k: v\t# c\n", 1) == false)
    check("blank line → false", t("a:\n\nb:\n", 2) == false)
    check("line past the end → false", t("a: 1\n", 5) == false)
    check("line 0 → false", t("\tb\n", 0) == false)
    check("last line without a newline → true", t("a:\n\t b", 2) == true)

    group = "explains"
    check("YamlTabs.explains exists", exp != null)
    check("YAML failed on a tab line → explains", x(LocalFormat.YAML, false, 3, compose) == true)
    check("YAML ok → no", x(LocalFormat.YAML, true, 3, compose) == false)
    check("YAML failed elsewhere (spaces line) → no", x(LocalFormat.YAML, false, 2, compose) == false)
    check("JSON failed on a tab line → no (JSON allows tabs)", x(LocalFormat.JSON, false, 2, "{\n\t\"a\": x\n}") == false)
    check("TOML → no", x(LocalFormat.TOML, false, 2, "a=1\n\tb=\n") == false)
    check("no format → no", x(null, false, 3, compose) == false)
    check("unknown line (0) → no", x(LocalFormat.YAML, false, 0, compose) == false)

    group = "shape"
    val ea = File(src, "com/lulabs/consolu/ui/edit/EditorActivity.kt").let { if (it.isFile) it.readText() else "" }
    val rv = fnBody(ea, "private fun review()")
    val iY = rv.indexOf("YamlTabs.explains(fmt, r.ok, r.line, text) ->")
    // 1.2.19 C53-B: the generic text now goes through checkMsg (zh-TW parser line, CheckText); same position
    val iE = rv.indexOf("getString(R.string.ed_check_at, r.line, maxOf(1, r.col), checkMsg(r.message))")
    check("review(): the YamlTabs branch", iY > 0)
    check("… before the generic failure text", iY in 1 until iE, "yaml@$iY generic@$iE")
    check("… uses ed_check_yaml_tab with the line", iY > 0 && rv.indexOf("getString(R.string.ed_check_yaml_tab, r.line)", iY) in iY until iE)
    check("… the step stays FAILED (still blocks the save)", iY > 0 && rv.indexOf("Step(StepId.LOCAL_CHECK, StepStatus.FAILED, ms, null, r.message,", iY) in iY until iE)
    check("… and after the ok branch", rv.indexOf("r.ok -> Step(StepId.LOCAL_CHECK, StepStatus.OK") in 0 until maxOf(iY, 0))
    check("YamlTabs imported", ea.contains("import com.lulabs.consolu.core.edit.YamlTabs"))

    group = "strings"
    val en = str(res, "values", "ed_check_yaml_tab"); val zh = str(res, "values-zh-rTW", "ed_check_yaml_tab")
    check("EN present", en != null)
    check("zh-TW present", zh != null)
    for ((n, v) in listOf("EN" to en, "zh-TW" to zh)) {
        val args = v?.let { Regex("%(\\d+\\$)?[a-zA-Z]").findAll(it).map { m -> m.value }.toList() } ?: emptyList()
        check("$n: exactly one %1\$d", args == listOf("%1\$d"), "got $args")
    }
    check("EN names tab + spaces", en != null && en.contains("tab") && en.contains("spaces"))
    check("zh-TW names Tab + 空格", zh != null && zh.contains("Tab") && zh.contains("空格"))

    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX79 TEST: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
