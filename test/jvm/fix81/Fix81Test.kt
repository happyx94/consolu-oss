// Lu Labs — Consolu 1.2.19 vc66, lane C53-B: fix81 `rules` + `shape`.
//   rules (pure files from the CURRENT tree): CheckText (d), ReconnectFeedback (e), SaveTapRule (f), CommentRules (h),
//   FilesOpenGen (a).
//   shape (reads -Dfix81.src = a java root, -Dfix81.res = a res root, -Dfix81.checkjs = editor-src/src/check.js): the
//   wiring in EditorActivity / SaveFlow / SaveSheet / FilesHub / RecentStore + the EN = zh-TW strings. Tree: all pass.
//   CONTROL (fix81.src / fix81.res = the vc65 copies): every shape check fails as a count (the rules group stays green:
//   it compiles the current pure files, so a control there would not compile — the behavioural controls are `hub`,
//   `recent`, fix80 nit2 and the editor page section `comment`).
package com.lulabs.consolu.fix81

import com.lulabs.consolu.ui.edit.CheckText
import com.lulabs.consolu.ui.edit.CommentRules
import com.lulabs.consolu.ui.edit.EditorBannerRules.Conn as C
import com.lulabs.consolu.ui.edit.EditorBannerRules.Pick as P
import com.lulabs.consolu.ui.edit.ReconnectFeedback
import com.lulabs.consolu.ui.edit.save.SaveTapRule
import com.lulabs.consolu.ui.files.FilesOpenGen
import java.io.File

private var pass = 0
private var fail = 0
private val groups = LinkedHashMap<String, IntArray>()
private fun check(g: String, name: String, ok: Boolean, detail: String = "") {
    val a = groups.getOrPut(g) { IntArray(2) }
    if (ok) { pass++; a[0]++ } else { fail++; a[1]++; println("FAIL [$g] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun read(root: String, rel: String): String = File(root, rel).let { if (it.isFile) it.readText() else "" }

/** The body of the first function whose header contains [header] (brace counting, strings ignored roughly). */
private fun fnBody(src: String, header: String): String {
    val i = src.indexOf(header); if (i < 0) return ""
    var j = src.indexOf('{', i); if (j < 0) return ""
    var d = 0; val st = j
    while (j < src.length) { when (src[j]) { '{' -> d++; '}' -> { d--; if (d == 0) return src.substring(st, j + 1) } }; j++ }
    return ""
}

private fun strings(resDir: File): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    val re = Regex("<string name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
    resDir.listFiles { f -> f.name.endsWith(".xml") }?.sortedBy { it.name }?.forEach { f -> re.findAll(f.readText()).forEach { out[it.groupValues[1]] = it.groupValues[2] } }
    return out
}

/** A JS string literal's value for the escapes check.js uses (\\ and \"): the char after a backslash, as it is. */
private fun unjs(raw: String): String {
    val b = StringBuilder(); var i = 0
    while (i < raw.length) { val c = raw[i]; if (c == '\\' && i + 1 < raw.length) { b.append(raw[i + 1]); i += 2 } else { b.append(c); i++ } }
    return b.toString()
}

private fun args(s: String): List<String> = Regex("%(\\d+)\\$([sd])").findAll(s).map { it.value }.sorted().toList()

fun main() {
    val src = System.getProperty("fix81.src") ?: "app/src/main/java"
    val res = System.getProperty("fix81.res") ?: "app/src/main/res"
    val checkJs = System.getProperty("fix81.checkjs") ?: "editor-src/src/check.js"
    val app = "com/lulabs/consolu"

    // ---------------------------------------------------------------- rules: (d) CheckText
    var g = "checktext"
    val js = File(checkJs).readText()
    // every message literal our JSON scanner / TOML wrapper can return: err("…"), ternaries inside err(…), bad/ok messages
    val lits = LinkedHashSet<String>()
    val litRe = Regex("\"((?:\\\\.|[^\"\\\\])*)\"")
    for (line in js.lines()) {
        if (!(line.contains("err(") || line.contains("message: \"") || line.contains("msg = \"") || line.contains("|| \"Invalid"))) continue
        for (m in litRe.findAll(line)) {
            val v = unjs(m.groupValues[1])
            if (Regex("^[A-Z][a-z ].{4,}").containsMatchIn(v) || v == "custom tags not checked") lits.add(v)
        }
    }
    val missing = lits.filter { CheckText.zh(it) == null }
    check(g, "check.js: every message literal (${lits.size}) has a zh-TW line", lits.size >= 27 && missing.isEmpty(), "n=${lits.size} missing=$missing")
    check(g, "a known js-yaml reason", CheckText.zh("bad indentation of a mapping entry") == "對應項目的縮排不正確")
    check(g, "a known smol-toml message", CheckText.zh("unfinished string") == "字串沒有結束")
    check(g, "prefix: js-yaml 'expected the node content, but found ' keeps the quoted part",
        CheckText.zh("expected the node content, but found ','") == "這裡應該有內容，卻遇到 ','")
    // C54-B 1.2.20 (scope f): templated js-yaml texts now have zh-TW (pinned in fix83); this pin keeps "unknown stays English".
    check(g, "unknown message stays English (null)", CheckText.zh("some brand-new parser text \"!x!\"") == null && CheckText.zh("") == null && CheckText.zh(null) == null)
    check(g, "show(): English UI keeps the parser text", CheckText.show("Invalid number", false) == "Invalid number")
    check(g, "show(): zh-TW UI gets the line", CheckText.show("Invalid number", true) == "數字格式不正確")
    check(g, "show(): zh-TW UI, unknown → original", CheckText.show("something new", true) == "something new")
    check(g, "no zh line is empty or still ASCII-only", CheckText.EXACT.values.all { v -> v.isNotBlank() && v.any { it.code > 0x2E7F } },
        CheckText.EXACT.filterValues { v -> v.none { it.code > 0x2E7F } }.keys.toString())
    check(g, "table size (JSON 26 + YAML 46 + TOML 33 incl. ours)", CheckText.EXACT.size >= 100, "${CheckText.EXACT.size}")

    // ---------------------------------------------------------------- rules: (e) ReconnectFeedback
    g = "reconnect"
    check(g, "no tap → nothing", ReconnectFeedback.show(false, false, C.ENDED) == ReconnectFeedback.Show.NONE)
    check(g, "tap, new session connecting (LOST) → busy at once", ReconnectFeedback.show(true, false, C.LOST) == ReconnectFeedback.Show.BUSY)
    check(g, "tap, files channel opening (OTHER) → busy", ReconnectFeedback.show(true, false, C.OTHER) == ReconnectFeedback.Show.BUSY)
    check(g, "tap, the new session ended (sign-in refused) → FAILED with reason", ReconnectFeedback.show(true, false, C.ENDED) == ReconnectFeedback.Show.FAILED)
    check(g, "tap, no connection object → FAILED", ReconnectFeedback.show(true, false, C.NONE) == ReconnectFeedback.Show.FAILED)
    check(g, "files FAILED keeps its own banner (server text + Try again)", ReconnectFeedback.show(true, false, C.FAILED) == ReconnectFeedback.Show.NONE)
    check(g, "open → nothing", ReconnectFeedback.show(true, true, C.OTHER) == ReconnectFeedback.Show.NONE)
    check(g, "open clears the ask; a later drop shows the normal banner", !ReconnectFeedback.keepAsked(true, true) && ReconnectFeedback.keepAsked(true, false))
    check(g, "replaces only connection banners", ReconnectFeedback.replaces(P.ENDED) && ReconnectFeedback.replaces(P.ENDED_NOT_READY) &&
        ReconnectFeedback.replaces(P.LOST) && ReconnectFeedback.replaces(P.NONE) && !ReconnectFeedback.replaces(P.DRIFT) &&
        !ReconnectFeedback.replaces(P.DRAFT) && !ReconnectFeedback.replaces(P.WRITE_BLOCK) && !ReconnectFeedback.replaces(P.FAILED) &&
        !ReconnectFeedback.replaces(P.LOSSY) && !ReconnectFeedback.replaces(P.FAILED_NO_BUTTON))

    // ---------------------------------------------------------------- rules: (f) SaveTapRule
    g = "savetap"
    check(g, "local check failed + checks on → the blocked sheet (no save)", SaveTapRule.onSaveTap(true, true) == SaveTapRule.Tap.SHOW_LOCAL_BLOCKED)
    check(g, "checks off → save runs", SaveTapRule.onSaveTap(false, true) == SaveTapRule.Tap.RUN)
    check(g, "local OK → save runs", SaveTapRule.onSaveTap(true, false) == SaveTapRule.Tap.RUN)

    // ---------------------------------------------------------------- rules: (h) CommentRules
    g = "commentrules"
    val hash = listOf("nginx.conf", "/etc/nginx/sites-available/default.conf", "sshd_config", "/etc/ssh/ssh_config", "app.service",
        "backup.timer", "compose.yml", "docker-compose.yaml", "pyproject.toml", "Caddyfile", "/etc/caddy/Caddyfile", "run.sh",
        ".env", "Dockerfile", "/etc/hosts", "/etc/fstab", "my.cnf", "nginx.conf.bak", "sshd_config.orig", "app.yml.example")
    val bad = hash.filter { CommentRules.token(it) != "#" }
    check(g, "# for ${hash.size} config names", bad.isEmpty(), "$bad")
    check(g, "; for .ini (and its backup copy)", CommentRules.token("php.ini") == ";" && CommentRules.token("/etc/php/8.3/php.ini.bak") == ";")
    val none = listOf("package.json", "tsconfig.jsonc", "README.md", "index.html", "Main.kt", "notes.txt", "", "/", "data.bin", "settings.json.bak")
    val noneBad = none.filter { CommentRules.token(it) != null }
    check(g, "no token for JSON / unknown types (${none.size})", noneBad.isEmpty(), "${noneBad.map { it to CommentRules.token(it) }}")
    check(g, "case-insensitive names", CommentRules.token("CADDYFILE") == "#" && CommentRules.token("Compose.YML") == "#")

    // ---------------------------------------------------------------- rules: (a) FilesOpenGen
    g = "opengen"
    check(g, "same generation → current", !FilesOpenGen.stale(3, 3))
    check(g, "moved on → stale", FilesOpenGen.stale(3, 4) && FilesOpenGen.stale(0, 1))

    // ---------------------------------------------------------------- shape (control-sensitive)
    g = "shape"
    val hub = read(src, "$app/ui/files/FilesHub.kt")
    val openFs = fnBody(hub, "fun openFs(c: Conn)")
    check(g, "FilesHub.openFs remembers its generation", openFs.contains("val gen = c.openGen"))
    check(g, "FilesHub.openFs: a stale raw answer closes its channel and returns", openFs.contains("if (FilesOpenGen.stale(gen, c.openGen)) { try { raw?.close() }"))
    check(g, "FilesHub.openFs: a stale client start closes the client + channel and returns",
        openFs.contains("r.getOrNull()?.first?.let { try { it.close() }") && openFs.indexOf("FilesOpenGen.stale") != openFs.lastIndexOf("FilesOpenGen.stale"))
    for (f in listOf("fun lost(c: Conn)", "fun reopen(c: Conn)", "fun end(c: Conn)"))
        check(g, "FilesHub.${f.substringAfter("fun ").substringBefore("(")} bumps the generation", fnBody(hub, f).contains("c.openGen++; c.opening = false"))
    check(g, "FilesHub.probeRoot: a stale probe sets nothing", fnBody(hub, "fun probeRoot(").contains("!FilesOpenGen.stale(gen, c.openGen)) c.rootProbe = ok"))
    check(g, "FilesHub.openRoot: a stale root client is closed", fnBody(hub, "fun openRoot(").contains("if (FilesOpenGen.stale(gen, c.openGen)) {"))
    val rs = read(src, "$app/ui/edit/recent/RecentStore.kt")
    check(g, "RecentStore.load passes setAside + cleanRead", fnBody(rs, "private fun load(): RecentFiles")
        .contains("RecentRules.prune(r, knownHostIds(app), setAside, cleanRead, HostGoneGuard::isHeld)"))
    check(g, "RecentStore.hostsReadState uses FilesPrefsRules.hasSetAside", fnBody(rs, "fun hostsReadState(").contains("FilesPrefsRules.hasSetAside("))
    val ea = read(src, "$app/ui/edit/EditorActivity.kt")
    check(g, "EditorActivity: Check syntax + Review go through checkMsg (zh-TW parser text)",
        Regex("checkMsg\\(").findAll(ea).count() >= 5 && ea.contains("CheckText.show(m ?: \"\", com.lulabs.consolu.ui.common.Fmt.isZh(this))"))
    check(g, "EditorActivity.reconnect marks the tabs it moves", fnBody(ea, "private fun reconnect()").contains("x.ui.reconnectAsked = true"))
    val rc = fnBody(ea, "private fun renderChrome()").ifEmpty { ea }
    check(g, "EditorActivity banner: Reconnect feedback before the connection banners",
        rc.contains("ReconnectFeedback.show(ui.reconnectAsked, connOpen, conn)") && rc.contains("R.string.ed_reconnect_failed"))
    check(g, "EditorActivity menu: Comment / uncomment sends toggleComment with CommentRules' token",
        ea.contains("CommentRules.token(session.opened.realPath") /* 1.2.20 C54-B: (path) or (path, text) */ && ea.contains("bridge.cmd(\"toggleComment\", org.json.JSONObject().put(\"token\", commentTok))"))
    val sf = read(src, "$app/ui/edit/save/SaveFlow.kt")
    check(g, "SaveFlow.onSaveTap: local failure → the blocked sheet", fnBody(sf, "private fun onSaveTap()").contains("showLocalBlocked(lc)"))
    val ss = read(src, "$app/ui/edit/save/SaveSheet.kt")
    check(g, "SaveSheet.showLocalBlocked = PRE_CHECK_FAILED from the local step + show()",
        fnBody(ss, "fun showLocalBlocked(local: Step)").let { it.contains("Block.PRE_CHECK_FAILED") && it.contains("listOf(local)") && it.contains("sheet.show()") })
    val en = strings(File(res, "values")); val zh = strings(File(res, "values-zh-rTW"))
    for (k in listOf("ed_reconnect_failed", "ed_reconnect_failed_plain", "ed_comment_toggle")) {
        check(g, "string $k: EN + zh-TW, same format args", en[k] != null && zh[k] != null && args(en[k]!!) == args(zh[k]!!), "en=${en[k]} zh=${zh[k]}")
    }

    for ((k, v) in groups) println("  $k: ${v[0]} pass, ${v[1]} fail")
    println("FIX81 RULES+SHAPE: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
