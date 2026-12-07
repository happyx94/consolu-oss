// Lu Labs — Consolu 1.2.15, lane fix72 (C48-B): config-file editing over SFTP.
// Pure sources compiled with the test (no android.*; tools/fix72_test.sh gates that): ui/edit/EditLang.kt (FIX72_LANG may
// point at the vc61 copy for the control) and ui/edit/EditorBack.kt (always the new one); plus code shapes by path
// (-Dfix72.src).
// Groups:
//   site    — nginx site files named after their domain get nginx colours + the nginx chip (Debian/Ubuntu
//             /etc/nginx/sites-available/example.com …; 1.2.14 gave them Plain text). FAILS on the vc61 EditLang (control).
//   keep    — what EditLang picked before keeps its pick (json/yaml/js/lua/pem/htpasswd under /etc/nginx, apache's
//             sites-available, systemd, sshd_config, compose, Caddyfile, .env, templates, shebangs …). Passes on both.
//   undo    — EditorBack.replaceUndoOk: the "Replaced N" snackbar's Undo only while the replace is the newest change on the
//             same tab in edit mode.
//   shape   — EditorActivity wires it: the snackbar carries ed_undo → bridge.cmd("undo") behind replaceUndoOk, counts the
//             tab's `changed` reports, takes the snackbar down when it can't apply (2nd change, tab switch).
package com.lulabs.consolu.fix72

import com.lulabs.consolu.ui.edit.EditLang
import com.lulabs.consolu.ui.edit.EditorBack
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

private fun eq(name: String, got: Any?, want: Any?) = check(name, got == want, "got <$got> want <$want>")

private fun read(src: File, rel: String): String = File(src, "com/lulabs/consolu/$rel").let { if (it.isFile) it.readText() else "" }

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

private const val SITE = "server {\n    listen 80;\n    server_name example.com;\n    location / {\n        proxy_pass http://127.0.0.1:8080;\n    }\n}\n"
private const val APACHE = "<VirtualHost *:80>\n    ServerName example.com\n    DocumentRoot /var/www/html\n</VirtualHost>\n"

private fun lang(path: String, head: String = "") = EditLang.of(path, head).id

private fun siteCases() {
    group = "site"
    for (p in listOf("/etc/nginx/sites-available/example.com", "/etc/nginx/sites-enabled/example.com", "/etc/nginx/sites-available/api.example.org",
            "/etc/nginx/sites-available/my-app.io", "/etc/nginx/sites-available/blog.dev", "/etc/nginx/sites-enabled/home.lab",
            "/etc/nginx/sites-available/example.in", "/etc/nginx/sites-available/shop.example.co.uk", "/etc/nginx/snippets/ssl-params.inc",
            "/etc/nginx/sites-available/default.dpkg-dist", "/usr/local/etc/nginx/servers/app.test", "/opt/homebrew-like/nginx/sites/app.local",
            "/etc/nginx/sites-available/example.com.bak")) {
        eq("nginx: $p (empty head)", lang(p), "nginx")
        eq("nginx: $p (site text)", lang(p, SITE), "nginx")
    }
    // A Docker bind mount outside the standard dirs: only in an nginx-ish dir AND only with nginx blocks.
    eq("bind mount ./nginx/sites-enabled/app.example.com + server block", lang("/srv/stack/nginx/sites-enabled/app.example.com", SITE), "nginx")
    eq("bind mount …/conf.d/app.example.com + server block", lang("/home/u/proxy/conf.d/app.example.com", SITE), "nginx")
    eq("bind mount …/sites-enabled/app (no extension) + server block", lang("/home/u/proxy/sites-enabled/app", SITE), "nginx")
}

private fun keepCases() {
    group = "keep"
    val cases = listOf(
        Triple("/etc/nginx/nginx.conf", "", "nginx"), Triple("/etc/nginx/conf.d/api.conf", "", "nginx"),
        Triple("/etc/nginx/sites-enabled/default", "", "nginx"), Triple("/etc/nginx/mime.types", "", "nginx"),
        Triple("/etc/nginx/fastcgi_params", "", "nginx"), Triple("/etc/nginx/nginx.conf.default", "", "nginx"),
        Triple("/etc/nginx/njs/auth.js", "", "js"), Triple("/etc/nginx/app.json", "", "json"), Triple("/etc/nginx/sites.yml", "", "yaml"),
        Triple("/etc/nginx/lua/auth.lua", "", "plain"), Triple("/etc/nginx/ssl/dhparam.pem", "", "plain"),
        Triple("/etc/nginx/ssl/example.com.key", "", "plain"), Triple("/etc/nginx/ssl/example.com.crt", "", "plain"),
        Triple("/etc/nginx/.htpasswd", "", "plain"), Triple("/etc/nginx/README.md", "", "markdown"), Triple("/etc/nginx/reload.sh", "", "shell"),
        Triple("/etc/nginx/allow.txt", "", "plain"),
        Triple("/etc/apache2/sites-available/000-default.conf", APACHE, "ini"), Triple("/etc/apache2/sites-available/example.com", APACHE, "plain"),
        Triple("/etc/ssh/sshd_config", "", "ini"), Triple("/etc/ssh/sshd_config.d/10-hardening.conf", "", "ini"),
        Triple("/etc/systemd/system/app.service", "", "ini"), Triple("/srv/app/docker-compose.yml", "", "yaml"),
        Triple("/etc/caddy/Caddyfile", "", "caddy"), Triple("/srv/app/.env", "", "env"), Triple("/srv/app/Dockerfile", "", "dockerfile"),
        Triple("/srv/app/config.toml", "", "toml"), Triple("/etc/mysql/my.cnf", "", "ini"), Triple("/etc/crontab", "", "shell"),
        Triple("/etc/cron.d/backup", "", "shell"), Triple("/usr/local/bin/deploy", "#!/bin/bash\necho hi\n", "shell"),
        Triple("/usr/local/bin/tool", "#!/usr/bin/env python3\n", "python"), Triple("/etc/hosts", "", "plain"), Triple("/etc/fstab", "", "plain"),
        Triple("/home/u/site/server.conf", SITE, "nginx"), Triple("/home/u/notes/example.com", SITE, "plain"),
        Triple("/home/u/proxy/conf.d/app.example.com", "", "plain"), Triple("/home/u/proxy/conf.d/app.hcl", SITE, "plain"),
        Triple("/srv/conf.d/settings.json", SITE, "json"), Triple("/etc/nomad.d/server.hcl", "server {\n  enabled = true\n}\n", "plain"),
        // 1.2.15 C48-B2 (rev-vc62 SHOULD-2): a file-name / extension rule wins over the broad nginx-dir rule
        Triple("/opt/app/nginx/Dockerfile.prod", "", "dockerfile"), Triple("/opt/app/nginx/.env.production", "", "env"),
        Triple("/opt/app/nginx/Caddyfile.local", "", "caddy"), Triple("/opt/app/nginx/.babelrc", "", "json"),
        Triple("/opt/app/nginx/.eslintrc", "", "json"), Triple("/opt/app/nginx/.prettierrc", "", "json"),
        Triple("/etc/nginx/Dockerfile.dev", SITE, "dockerfile"), Triple("/etc/nginx/sites-available/.env.local", "", "env"),
        // (rev-vc62 NIT-4): web content / scripts / data under nginx dirs stay what they were (plain), not nginx
        Triple("/opt/bitnami/nginx/html/style.css", "", "plain"), Triple("/opt/bitnami/nginx/html/index.php", "", "plain"),
        Triple("/etc/nginx/.htaccess", "", "plain"), Triple("/etc/nginx/geoip/GeoIP.dat", "", "plain"),
        Triple("/etc/nginx/njs/a.njs", "", "plain"), Triple("/etc/nginx/html/theme.scss", "", "plain"),
        Triple("/srv/stack/nginx/sites-enabled/index.php", SITE, "plain"),
    )
    for ((p, h, want) in cases) eq("keep: $p", lang(p, h), want)
    // the same files' Tab indent unit: JSON dotfiles keep the JSON guess (2 spaces when nothing to learn from)
    eq("indent: /opt/app/nginx/.babelrc → 2 spaces", EditIndentProbe.unit("/opt/app/nginx/.babelrc", "{\n}\n"), "2s")
}

private object EditIndentProbe {
    fun unit(path: String, text: String): String {
        val i = com.lulabs.consolu.ui.edit.EditIndent.detect(text, EditLang.of(path, text), path.substringAfterLast('/'))
        return if (i.insertSpaces) "${i.tabSize}s" else "tab"
    }
}

private fun undoStaleCases() {
    group = "undo"
    // 1.2.15 C48-B2 (rev-vc62 NIT-2): leaving edit mode takes the Undo down, as a tab switch does
    check("no Undo offered → nothing to drop", !EditorBack.replaceUndoStale(null, 3, true) && !EditorBack.replaceUndoStale(null, 3, false))
    check("same tab, still editing → keep the Undo", !EditorBack.replaceUndoStale(3, 3, true))
    check("same tab, left edit mode → drop", EditorBack.replaceUndoStale(3, 3, false))
    check("other tab shown → drop (editing or not)", EditorBack.replaceUndoStale(3, 4, true) && EditorBack.replaceUndoStale(3, 4, false))
}

private fun b2ShapeCases(src: File) {
    group = "shape"
    val ea = read(src, "ui/edit/EditorActivity.kt")
    check("render() drops a stale Undo (left edit mode / other tab) before drawing",
        fnBody(ea, "private fun render()").contains("if (EditorBack.replaceUndoStale(replaceArm?.tab, active.id, ui.editing)) dropReplaceUndo()"))
    val fmt = read(src, "ui/common/Fmt.kt")
    val at = fmt.indexOf("fun textContext(ctx: Context): Context")
    val doc = if (at > 0) fmt.substring(fmt.lastIndexOf("/**", at).coerceAtLeast(0), at) else ""
    check("Fmt.textContext doc: may be an application-context copy, strings and plurals only (rev-vc62 NIT-7)",
        doc.contains("application-context copy") && doc.contains("strings and plurals only"))
}

private fun undoCases() {
    group = "undo"
    check("same tab, the replace's own change, editing → Undo applies", EditorBack.replaceUndoOk(true, 1, true))
    check("no change reported yet (page replaced nothing) → nothing to undo", !EditorBack.replaceUndoOk(true, 0, true))
    check("the user changed the text again → Undo would take THEIR edit → no", !EditorBack.replaceUndoOk(true, 2, true))
    check("…and many changes → no", !EditorBack.replaceUndoOk(true, 9, true))
    check("another tab shown → no", !EditorBack.replaceUndoOk(false, 1, true))
    check("left edit mode → no", !EditorBack.replaceUndoOk(true, 1, false))
    check("Replace all's own gate unchanged (§8b)", EditorBack.replaceAllEnabled(false, false) && !EditorBack.replaceAllEnabled(true, false) && !EditorBack.replaceAllEnabled(false, true))
}

private fun shapeCases(src: File) {
    group = "shape"
    val ea = read(src, "ui/edit/EditorActivity.kt")
    check("EditorActivity.kt read", ea.isNotEmpty())
    val of = fnBody(ea, "override fun onFind(op: String, q: EditorFind.Query)")
    check("Replaced N snackbar now carries ed_undo", of.contains("R.plurals.ed_replaced, before, before), getString(R.string.ed_undo)"))
    check("Undo → bridge.cmd(\"undo\") only behind replaceUndoOk on the armed tab",
        of.contains("if (replaceArm === arm && EditorBack.replaceUndoOk(active.id == arm.tab, arm.changes, ui.editing)) bridge.cmd(\"undo\")"))
    check("armed per Replace all on the shown tab", of.contains("val arm = ReplaceArm(active.id)") && of.contains("replaceArm = arm"))
    check("onGone clears only its own arm (a newer Replace all keeps its Undo)", of.contains("onGone = { if (replaceArm === arm) replaceArm = null }"))
    check("still only when the count was > 0, still the read-only + §8b gates", of.contains("if (op == \"replaceAll\" && before > 0)") &&
        of.contains("R.string.ed_readonly_replace") && of.contains("!find.replaceAllOk"))
    val oc = fnBody(ea, "override fun onChanged(c: EditorBridge.Changed)")
    check("onChanged counts the armed tab's changes; a 2nd one drops the Undo", oc.contains("a.changes++; if (a.changes > 1) dropReplaceUndo()") &&
        oc.contains("cur === active && active.id == a.tab"))
    check("tab switch / close drops an Undo that belongs to the other tab", fnBody(ea, "private fun showActive()").contains("dropReplaceUndo()"))
    // 1.2.16 fix74 (C49-B): still takes its snackbar down, but only the one this Undo showed (identity), never a newer one
    check("dropReplaceUndo hides the snackbar", fnBody(ea, "private fun dropReplaceUndo()").let {
        it.contains("stage.hideSnack()") || (it.contains("EditorBack.undoSnackToHide(arm.snack, stage.currentSnack)") && it.contains("stage.hideSnack(it)")) })
    // the language chip/highlighter still comes from EditLang.of(path, head) at open
    check("EditLang.of(o.path, head) at open", ea.contains("st.lang = EditLang.of(o.path, head)"))
    val v = read(src, "core/edit/Validators.kt")
    check("Validators still picks nginx -t by the /etc/nginx/ path (any file name)", v.contains("/etc/nginx/"))
}

fun main() {
    val src = File(System.getProperty("fix72.src") ?: "app/src/main/java")
    siteCases(); keepCases(); undoCases(); undoStaleCases(); shapeCases(src); b2ShapeCases(src)
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX72 TESTS: ${pass + fail} run, $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
