// Lu Labs — Consolu 1.2.19 vc66, lane C53-B2: fix82 `rules` + `shape` (rev-vc66 SHOULD-1, NIT-1, NIT-3, NIT-4).
//   Compiled against the pure files the script passes (tree, or the pre-B2 vc66 copies for the CONTROL):
//   CommentRules (SHOULD-1 php-fpm / PHP INI → ";", sudoers never, NIT-4 nginx site files → "#"), CheckText (NIT-3: every
//   fixed js-yaml reason in the SHIPPED editor bundle has a zh-TW line), FilesOpenGen.quietReopenDue (NIT-1, by reflection:
//   absent before B2 → a counted fail, not a compile error).
//   shape (-Dfix82.src = a java root): FilesHub.clientClosed's delayed open goes through quietReopenDue.
//   Tree: all pass. CONTROL: commentrules / checktext / opengen / shape fail as counts.
package com.lulabs.consolu.fix82

import com.lulabs.consolu.ui.edit.CheckText
import com.lulabs.consolu.ui.edit.CommentRules
import java.io.File

private var pass = 0
private var fail = 0
private val groups = LinkedHashMap<String, IntArray>()
private fun check(g: String, name: String, ok: Boolean, detail: String = "") {
    val a = groups.getOrPut(g) { IntArray(2) }
    if (ok) { pass++; a[0]++ } else { fail++; a[1]++; println("FAIL [$g] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun fnBody(src: String, header: String): String {
    val i = src.indexOf(header); if (i < 0) return ""
    var j = src.indexOf('{', i); if (j < 0) return ""
    var d = 0; val st = j
    while (j < src.length) { when (src[j]) { '{' -> d++; '}' -> { d--; if (d == 0) return src.substring(st, j + 1) } }; j++ }
    return ""
}

private fun unjs(raw: String): String {
    val b = StringBuilder(); var i = 0
    while (i < raw.length) { val c = raw[i]; if (c == '\\' && i + 1 < raw.length) { b.append(raw[i + 1]); i += 2 } else { b.append(c); i++ } }
    return b.toString()
}

fun main() {
    val src = System.getProperty("fix82.src") ?: "app/src/main/java"
    val bundle = System.getProperty("fix82.bundle") ?: "app/src/main/assets/editor/editor.html"

    // ------------------------------------------------------------ commentrules (SHOULD-1 + NIT-4 + sudoers)
    var g = "commentrules"
    val semi = listOf("/etc/php/8.3/fpm/pool.d/www.conf", "/etc/php/8.3/fpm/php-fpm.conf", "/etc/php/7.4/fpm/pool.d/www.conf.default",
        "/etc/php-fpm.conf", "/etc/php-fpm.d/www.conf", "/usr/local/etc/php-fpm.d/zz-docker.conf", "/usr/local/etc/php-fpm.conf",
        "/etc/php82/php-fpm.d/www.conf", "/etc/opt/remi/php81/php-fpm.d/www.conf", "php-fpm.conf", "/etc/php/8.3/fpm/php-fpm.conf.bak",
        "/etc/php/8.3/fpm/custom.conf", "/usr/local/etc/php/php.ini-production", "/etc/asterisk/sip.conf")
    val semiBad = semi.filter { CommentRules.token(it) != ";" }
    check(g, "\";\" for ${semi.size} php-fpm / PHP INI / Asterisk paths", semiBad.isEmpty(), "${semiBad.map { it to CommentRules.token(it) }}")
    check(g, "\";\" for php.ini + conf.d ini (unchanged)", CommentRules.token("/etc/php/8.3/cli/php.ini") == ";" && CommentRules.token("/etc/php/8.3/fpm/conf.d/10-opcache.ini") == ";")
    val hash = listOf("/etc/nginx/nginx.conf", "/etc/nginx/conf.d/default.conf", "/etc/apache2/sites-available/000-default.conf",
        "/etc/systemd/system/app.service", "/etc/mysql/my.cnf", "/etc/sysctl.conf", "/etc/supervisor/conf.d/app.conf", "/etc/ssh/sshd_config",
        "/etc/phpmyadmin/apache.conf", "/etc/sudo.conf", "/srv/php/app/docker-compose.yml", "/etc/fail2ban/jail.local.conf")
    val hashBad = hash.filter { CommentRules.token(it) != "#" }
    check(g, "\"#\" kept for ${hash.size} other config paths (incl. a phpmyadmin folder, sudo.conf)", hashBad.isEmpty(), "${hashBad.map { it to CommentRules.token(it) }}")
    val site = listOf("/etc/nginx/sites-available/default", "/etc/nginx/sites-enabled/example.com", "/etc/nginx/sites-available/default.bak")
    val siteBad = site.filter { CommentRules.token(it) != "#" }
    check(g, "NIT-4: \"#\" for nginx site files in sites-available / sites-enabled (${site.size})", siteBad.isEmpty(), "${siteBad.map { it to CommentRules.token(it) }}")
    val none = listOf("/etc/sudoers", "/etc/sudoers.d/90-cloud-init-users", "/etc/sudoers.d/admins.conf", "/etc/sudoers.dist", "sudoers.bak",
        "/etc/nginx/default", "/etc/nginx/sites-available/site.json", "/etc/conf.d/notes", "package.json", "")
    val noneBad = none.filter { CommentRules.token(it) != null }
    check(g, "no item for sudoers (any form), unknown extensionless files, JSON (${none.size})", noneBad.isEmpty(), "${noneBad.map { it to CommentRules.token(it) }}")

    // ------------------------------------------------------------ commentrules-b3 (rev-vc66b SHOULD-1 + NIT-1, lane C53-B3)
    g = "commentrules-b3"
    fun tokFails(want: String?, paths: List<String>) = paths.filter { CommentRules.token(it) != want }.map { it to CommentRules.token(it) }
    // SHOULD-1: a web server's php-fpm.conf is that server's syntax
    val webPhp = listOf("/etc/nginx/conf.d/php-fpm.conf", "/etc/httpd/conf.d/php-fpm.conf", "/etc/apache2/conf-available/php-fpm.conf",
        "/etc/nginx/default.d/php-fpm.conf.bak", "C:\\nginx\\conf.d\\php-fpm.conf")
    tokFails("#", webPhp).let { check(g, "SHOULD-1: \"#\" for php-fpm.conf in nginx / httpd / apache2 folders (${webPhp.size})", it.isEmpty(), "$it") }
    val fpmKeep = listOf("/etc/php-fpm.conf", "/etc/php/8.2/fpm/php-fpm.conf", "/etc/php-fpm.d/www.conf", "/etc/php/8.2/fpm/pool.d/www.conf",
        "/etc/opt/remi/php83/php-fpm.conf", "/usr/local/etc/php-fpm.conf", "php-fpm.conf", "/etc/php7-fpm.conf", "/etc/php/7.4/fpm/pool.d/www.conf.default")
    tokFails(";", fpmKeep).let { check(g, "SHOULD-1: \";\" kept for php-fpm's own files (${fpmKeep.size})", it.isEmpty(), "$it") }
    // NIT-1 (a): pool.d / php-fpm.d only as the file's own folder
    val parentOnly = listOf("/srv/pool.d/app/nginx.conf", "/home/u/php-fpm.d/backup/site/app.conf", "/opt/pool.d/x/y/z.conf")
    tokFails("#", parentOnly).let { check(g, "NIT-1: pool.d / php-fpm.d higher up no longer give \";\" (${parentOnly.size})", it.isEmpty(), "$it") }
    // NIT-1 (b): Asterisk = its own folder or below etc/asterisk
    val ast = listOf("/etc/asterisk/sip.conf", "/usr/local/etc/asterisk/pjsip.conf", "/etc/asterisk/pjsip.d/trunk.conf", "/srv/asterisk/extensions.conf")
    tokFails(";", ast).let { check(g, "NIT-1: \";\" for Asterisk config (own folder or under etc/asterisk) (${ast.size})", it.isEmpty(), "$it") }
    val notAst = listOf("/srv/asterisk/docker/nginx.conf", "/home/u/asterisk/web/site.conf")
    tokFails("#", notAst).let { check(g, "NIT-1: another ancestor named asterisk doesn't give \";\" (${notAst.size})", it.isEmpty(), "$it") }
    // NIT-1 (c): backslashes in the file name too
    check(g, "NIT-1: \"\\\" paths: D:\\srv\\Caddyfile → \"#\"", CommentRules.token("D:\\srv\\Caddyfile") == "#", "${CommentRules.token("D:\\srv\\Caddyfile")}")
    check(g, "NIT-1: \"\\\" paths: C:\\php\\php-fpm.conf → \";\"", CommentRules.token("C:\\php\\php-fpm.conf") == ";", "${CommentRules.token("C:\\php\\php-fpm.conf")}")
    check(g, "NIT-1: \"\\\" paths: C:\\etc\\sudoers → none", CommentRules.token("C:\\etc\\sudoers") == null)
    // NIT-1 (d): sites-* rule only for extensionless / host-name-like files; other types keep their own token or none
    val siteHash = listOf("/etc/nginx/sites-available/default", "/etc/nginx/sites-enabled/example.com", "/etc/nginx/sites-available/default.bak",
        "/etc/nginx/sites-enabled/shop.example.co.uk", "/etc/apache2/sites-available/000-default.conf")
    tokFails("#", siteHash).let { check(g, "NIT-1: \"#\" kept for site files (${siteHash.size})", it.isEmpty(), "$it") }
    val siteNone = listOf("/etc/nginx/sites-available/site.json", "/etc/nginx/sites-available/handler.lua", "/etc/nginx/sites-available/notes.txt",
        "/etc/nginx/sites-enabled/dump.sql", "/etc/nginx/sites-available/index.php", "/etc/nginx/sites-available/site.j2", "/etc/nginx/sites-available/x.123")
    tokFails(null, siteNone).let { check(g, "NIT-1: no item for non-nginx types in sites-* (${siteNone.size})", it.isEmpty(), "$it") }
    check(g, "NIT-1: .yaml / .yml / .toml / .ini in sites-* keep their own type's token", CommentRules.token("/etc/nginx/sites-available/a.yaml") == "#" &&
        CommentRules.token("/etc/nginx/sites-available/a.yml") == "#" && CommentRules.token("/etc/nginx/sites-available/a.toml") == "#" &&
        CommentRules.token("/etc/nginx/sites-available/a.ini") == ";")
    check(g, "NIT-1: sites-* only as the file's own folder", CommentRules.token("/etc/nginx/sites-available/old/default") == null)

    // ------------------------------------------------------------ checktext (NIT-3)
    g = "checktext"
    val b = File(bundle).let { if (it.isFile) it.readText() else "" }
    // js-yaml's throwError(state, "<fixed reason>") minified as NAME(arg,"…"): find NAME from a known reason, then every literal
    val name = Regex("([A-Za-z_$][\\w$]*)\\(([A-Za-z_$][\\w$]*),\"bad indentation of a mapping entry\"\\)").find(b)?.groupValues?.get(1)
    val reasons = LinkedHashSet<String>()
    if (name != null) {
        val q = Regex.escape(name)
        Regex(q + "\\([A-Za-z_$][\\w$]*,\"((?:\\\\.|[^\"\\\\])*)\"\\)").findAll(b).forEach { reasons.add(unjs(it.groupValues[1])) }
        Regex(q + "\\([A-Za-z_$][\\w$]*,'((?:\\\\.|[^'\\\\])*)'\\)").findAll(b).forEach { reasons.add(unjs(it.groupValues[1])) }
    }
    val missing = reasons.filter { CheckText.zh(it) == null }
    check(g, "bundle: js-yaml's fixed reasons found (${reasons.size}, NAME=$name)", reasons.size >= 40 && "expected ':' after a mapping key" in reasons, "n=${reasons.size}")
    check(g, "every fixed js-yaml reason in the shipped bundle has a zh-TW line", reasons.isNotEmpty() && missing.isEmpty(), "missing=$missing")
    check(g, "NIT-3 line", CheckText.zh("expected ':' after a mapping key") == "對應的鍵後面應該有 :")
    check(g, "zh-TW screen shows it, EN screen keeps the original",
        CheckText.show("expected ':' after a mapping key", true) == "對應的鍵後面應該有 :" && CheckText.show("expected ':' after a mapping key", false) == "expected ':' after a mapping key")

    // ------------------------------------------------------------ opengen (NIT-1 rule, reflection)
    g = "opengen"
    val m = try { Class.forName("com.lulabs.consolu.ui.files.FilesOpenGen").methods.firstOrNull { it.name == "quietReopenDue" } } catch (_: Throwable) { null }
    val inst = try { Class.forName("com.lulabs.consolu.ui.files.FilesOpenGen").getField("INSTANCE").get(null) } catch (_: Throwable) { null }
    fun due(s: Int, n: Int, open: Boolean): Boolean? = try { m?.invoke(inst, s, n, open) as Boolean? } catch (_: Throwable) { null }
    check(g, "quietReopenDue exists", m != null)
    check(g, "same generation, no client → due", due(2, 2, false) == true)
    check(g, "generation moved (reconnect / drop / end) → not due", due(2, 3, false) == false)
    check(g, "a client is already open (re-attach opened one) → not due", due(2, 2, true) == false)

    // ------------------------------------------------------------ shape
    g = "shape"
    val hub = File(src, "com/lulabs/consolu/ui/files/FilesHub.kt").let { if (it.isFile) it.readText() else "" }
    val cc = fnBody(hub, "fun clientClosed(")
    check(g, "FilesHub.clientClosed remembers the generation for the delayed open", cc.contains("val gen = c.openGen"))
    // 1.2.21 C55-B (BUG-1): the close is judged in closeSettled after FilesOpenGen.CLOSE_SETTLE_MS (= 400) with the same
    // two guards (generation still current, no client held) — either shape passes
    val cs = fnBody(hub, "fun closeSettled(")
    check(g, "FilesHub.clientClosed: the delayed open runs only when quietReopenDue",
        cc.contains("main.postDelayed({ if (FilesOpenGen.quietReopenDue(gen, c.openGen, c.fs?.isOpen == true)) openFs(c) }, 400)") ||
        (cc.contains("main.postDelayed({ closeSettled(c, gen, ep, livedMs) }, FilesOpenGen.CLOSE_SETTLE_MS)") &&
            cs.contains("stale = FilesOpenGen.stale(gen, c.openGen)") && cs.contains("clientHeld = c.fs?.isOpen == true")))
    check(g, "FilesHub.clientClosed: no unguarded delayed openFs left", !cc.contains("main.postDelayed({ openFs(c) }"))
    val ea = File(src, "com/lulabs/consolu/ui/edit/EditorActivity.kt").let { if (it.isFile) it.readText() else "" }
    check(g, "EditorActivity passes the full path to CommentRules", ea.contains("CommentRules.token(session.opened.realPath") /* 1.2.20 C54-B: (path) or (path, text) */)

    for ((k, v) in groups) println("  $k: ${v[0]} pass, ${v[1]} fail")
    println("FIX82 RULES+SHAPE: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
