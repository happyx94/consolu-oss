// Lu Labs — Consolu 1.2.20 vc67, lane C54-B: fix83 `rules` + `shape`.
//   Compiled against the pure files the script passes (tree, or the vc66 copies for the CONTROL). Every 1.2.20 API is
//   reached by REFLECTION, so the CONTROL compiles and its misses are counted fails, not compile errors.
//   commentrules-rev  : EVERY case of rev-vc66c §1 (";" / "#" / none lists, upper case, backslashes), path only
//   commentrules-nit1 : rev-vc66c NIT-1 (dpkg / ucf / rpm leftovers, xn-- / digit-year / .zip tails, .md/.rs host names)
//   commentrules-nit2 : rev-vc66c NIT-2 (nearest php folder, Asterisk names under any asterisk folder) + content sniffing
//   sniff             : ConfSniff never flips a known-correct verdict (well-known names, sudoers, JSON, .ini, mixed text)
//   checktext         : every TEMPLATED js-yaml reason in the shipped bundle has a template; the 6 type literals
//   opengen / save    : FilesOpenGen back-off + root answer + reasonSource; SaveTapRule.look / alpha
//   shape             : the app code uses them (FilesHub, EditorActivity, FilesActivity, SaveFlow, SessionRegistry, strings)
package com.lulabs.consolu.fix83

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

private val tok2 = CommentRules::class.java.methods.firstOrNull { it.name == "token" && it.parameterTypes.size == 2 && it.parameterTypes[1] == String::class.java }
/** token(path, content) when the build has it; else the 1-arg path rule (the CONTROL: text is ignored). */
private fun tok(path: String, content: String? = null): String? =
    if (tok2 != null) tok2.invoke(CommentRules, path, content) as String? else CommentRules.token(path)

private fun fails(want: String?, paths: List<String>, content: String? = null) =
    paths.filter { tok(it, content) != want }.map { it to tok(it, content) }

private fun obj(cls: String): Pair<Class<*>, Any?>? = try {
    val c = Class.forName(cls); c to (try { c.getField("INSTANCE").get(null) } catch (_: Throwable) { null })
} catch (_: Throwable) { null }

private fun call(cls: String, name: String, vararg args: Any?): Any? {
    try {
        val (c, inst) = obj(cls) ?: return "<no class>"
        val m = c.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size } ?: return "<no method>"
        return m.invoke(inst, *args)
    } catch (t: Throwable) { return "<threw ${t.javaClass.simpleName}>" }
}

// --- sample files (what the owner actually opens)
private val NGINX = """
# php handler
upstream php { server 127.0.0.1:9000; }
server {
    listen 80;
    server_name example.com;
    location ~ \.php$ {
        fastcgi_pass php;
        include fastcgi_params;
    }
}
""".trimIndent()
private val APACHE = """
# Apache vhost
<VirtualHost *:80>
    ServerName example.com
    DocumentRoot /var/www/html
    <Directory /var/www/html>
        AllowOverride All
    </Directory>
</VirtualHost>
""".trimIndent()
private val FPM_POOL = """
; Start a new pool named 'www'.
[www]
user = www-data
group = www-data
listen = /run/php/php8.2-fpm.sock
listen.owner = www-data
pm = dynamic
pm.max_children = 5
php_admin_value[error_log] = /var/log/fpm-php.www.log
""".trimIndent()
private val FPM_GLOBAL = """
[global]
pid = /run/php/php8.2-fpm.pid
error_log = /var/log/php8.2-fpm.log
include=/etc/php/8.2/fpm/pool.d/*.conf
""".trimIndent()
private val FPM_NO_COMMENTS = "[www]\nuser = app\npm = ondemand\npm.max_children = 8\n"
private val AST_SIP = """
[general]
context=default
bindport=5060

[6001]
type=friend
host=dynamic
secret=x
""".trimIndent()
private val AST_EXT = "[internal]\nexten => 100,1,Answer()\nsame => n,Hangup()\n#include extensions_custom.conf\n"
private val SYSTEMD = "[Unit]\nDescription=App\n\n[Service]\nUser=app\nExecStart=/usr/bin/app\n# restart on crash\nRestart=always\n"
private val TOML = "# app config\n[server]\nhost = \"0.0.0.0\"\n[[upstream]]\nname = \"a\"\n"
private val SUPERVISOR = "; supervisor program\n[program:php-fpm]\ncommand=/usr/sbin/php-fpm8.2 -F\nautorestart=true\n"
private val SUPERVISOR_HASH = "# supervisor program\n[program:php-fpm]\ncommand=/usr/sbin/php-fpm8.2 -F\n"
private val MIXED = "[a]\nx = 1\n; one\n# two\n"
private val CADDY = "example.com {\n    reverse_proxy localhost:8080\n}\n"
private val PLAIN = "some notes\nnothing here\n"

fun main() {
    val src = System.getProperty("fix83.src") ?: "app/src/main/java"
    val res = System.getProperty("fix83.res") ?: "app/src/main/res"
    val bundle = System.getProperty("fix83.bundle") ?: "app/src/main/assets/editor/editor.html"

    // ------------------------------------------------------------ commentrules-rev (rev-vc66c §1, every case, path only)
    var g = "commentrules-rev"
    val revSemi = listOf("/etc/php-fpm.conf", "/etc/php/8.2/fpm/php-fpm.conf", "/etc/php-fpm.d/www.conf", "/etc/php/8.2/fpm/pool.d/www.conf",
        "/etc/opt/remi/php83/php-fpm.conf", "/etc/opt/remi/php83/php-fpm.d/www.conf", "/etc/php82/php-fpm.d/www.conf",
        "/usr/local/etc/php-fpm.d/zz-docker.conf", "/opt/bitnami/php/etc/php-fpm.d/www.conf", "php.ini", "/etc/php/8.2/fpm/php.ini",
        "/etc/php/8.2/fpm/conf.d/10-opcache.ini", "/etc/asterisk/sip.conf", "/etc/asterisk/pjsip.d/x.conf", "/etc/asterisk/custom/sub/x.conf",
        "/srv/asterisk/x.conf", "C:\\php\\fpm\\x.conf", "/etc/supervisor/conf.d/php-fpm.conf")
    fails(";", revSemi).let { check(g, "\";\" for the ${revSemi.size} rev-vc66c §1 \";\" paths", it.isEmpty(), "$it") }
    val revHash = listOf("/etc/nginx/conf.d/php-fpm.conf", "/etc/httpd/conf.d/php-fpm.conf", "/etc/apache2/conf-available/php-fpm.conf",
        "/etc/apache2/conf-available/php8.2-fpm.conf", "/etc/nginx/default.d/php.conf", "/etc/lighttpd/conf.d/15-fastcgi-php.conf",
        "/etc/nginx/sites-available/default", "/etc/nginx/sites-enabled/example.com", "/etc/nginx/sites-enabled/EXAMPLE.COM",
        "/etc/apache2/sites-available/000-default.conf", "/etc/nginx/nginx.conf", "/etc/ssh/sshd_config", "/srv/app/docker-compose.yml",
        "/srv/app/compose.yaml", "/etc/systemd/system/x.service", "/etc/caddy/Caddyfile", "C:\\nginx\\conf.d\\php-fpm.conf", "D:\\srv\\Caddyfile")
    fails("#", revHash).let { check(g, "\"#\" for the ${revHash.size} rev-vc66c §1 \"#\" paths", it.isEmpty(), "$it") }
    val revNone = listOf("/etc/sudoers", "/etc/sudoers.d/90-cloud-init-users", "C:\\etc\\sudoers", "/srv/app/config.json",
        "/etc/nginx/sites-available/site.json", "/etc/nginx/sites-available/handler.lua", "/etc/nginx/sites-available/notes.txt",
        "/etc/nginx/sites-enabled/dump.sql", "/etc/nginx/sites-available/index.php", "/etc/nginx/sites-available/site.j2", "/etc/nginx/sites-available/x.123")
    fails(null, revNone).let { check(g, "no item for the ${revNone.size} rev-vc66c §1 none paths", it.isEmpty(), "$it") }
    check(g, "upper case: /ETC/NGINX/CONF.D/PHP-FPM.CONF → \"#\"", tok("/ETC/NGINX/CONF.D/PHP-FPM.CONF") == "#", "${tok("/ETC/NGINX/CONF.D/PHP-FPM.CONF")}")
    check(g, "upper case: /ETC/PHP/8.2/FPM/POOL.D/WWW.CONF → \";\"", tok("/ETC/PHP/8.2/FPM/POOL.D/WWW.CONF") == ";", "${tok("/ETC/PHP/8.2/FPM/POOL.D/WWW.CONF")}")

    // ------------------------------------------------------------ commentrules-nit1
    g = "commentrules-nit1"
    val pkg = listOf("/etc/nginx/sites-available/default.dpkg-dist", "/etc/nginx/sites-available/default.dpkg-old",
        "/etc/nginx/sites-available/default.ucf-dist", "/etc/nginx/nginx.conf.dpkg-dist", "/etc/ssh/sshd_config.ucf-old",
        "/etc/nginx/nginx.conf.rpmnew", "/etc/httpd/conf/httpd.conf.rpmsave")
    fails("#", pkg).let { check(g, "dpkg / ucf / rpm leftovers keep their base's \"#\" (${pkg.size})", it.isEmpty(), "$it") }
    val pkgSemi = listOf("/etc/php/8.2/fpm/php.ini.dpkg-dist", "/etc/php-fpm.d/www.conf.rpmnew", "/etc/asterisk/sip.conf.rpmsave", "/etc/php/8.2/fpm/pool.d/www.conf.dpkg-old")
    fails(";", pkgSemi).let { check(g, "… and their base's \";\" (${pkgSemi.size})", it.isEmpty(), "$it") }
    check(g, "sudoers.dpkg-dist stays none", tok("/etc/sudoers.dpkg-dist") == null && tok("/etc/sudoers.d/admins.rpmnew") == null)
    val tails = listOf("/etc/nginx/sites-available/example.xn--p1ai", "/etc/nginx/sites-enabled/site.2024", "/etc/nginx/sites-available/example.zip",
        "/etc/nginx/sites-enabled/shop-2.example.co", "/etc/nginx/sites-available/my.example.app")
    fails("#", tails).let { check(g, "site names with xn-- / year / .zip / digit-dash tails → \"#\" (${tails.size})", it.isEmpty(), "$it") }
    check(g, "a non-year digit tail (x.123) and a dash-edged tail stay none",
        tok("/etc/nginx/sites-available/x.123") == null && tok("/etc/nginx/sites-available/x.-ab") == null && tok("/etc/nginx/sites-available/x.12345") == null)
    check(g, "example.md / example.rs in sites-* with nginx text → \"#\"",
        tok("/etc/nginx/sites-available/example.md", NGINX) == "#" && tok("/etc/nginx/sites-enabled/example.rs", NGINX) == "#",
        "${tok("/etc/nginx/sites-available/example.md", NGINX)} ${tok("/etc/nginx/sites-enabled/example.rs", NGINX)}")
    check(g, "… with Apache text → \"#\"", tok("/etc/apache2/sites-available/example.md", APACHE) == "#")
    check(g, "… with no text or plain text → none (a README.md stays none)",
        tok("/etc/nginx/sites-available/example.md") == null && tok("/etc/nginx/sites-available/README.md", PLAIN) == null)
    check(g, "a .md / .rs outside sites-* stays none even with nginx text", tok("/srv/docs/example.md", NGINX) == null && tok("/srv/src/main.rs", NGINX) == null)
    check(g, "site.json in sites-* stays none even with nginx-like text", tok("/etc/nginx/sites-available/site.json", NGINX) == null)

    // ------------------------------------------------------------ commentrules-nit2 (path + content)
    g = "commentrules-nit2"
    check(g, "/srv/nginx/php/php-fpm.conf → \";\" (path: nearest folder is php)", tok("/srv/nginx/php/php-fpm.conf") == ";", "${tok("/srv/nginx/php/php-fpm.conf")}")
    check(g, "/srv/nginx/php-fpm/php-fpm.conf → \";\"", tok("/srv/nginx/php-fpm/php-fpm.conf") == ";", "${tok("/srv/nginx/php-fpm/php-fpm.conf")}")
    check(g, "/srv/php/nginx/php-fpm.conf → \"#\" (nearest folder is nginx)", tok("/srv/php/nginx/php-fpm.conf") == "#", "${tok("/srv/php/nginx/php-fpm.conf")}")
    check(g, "/home/u/asterisk/config/sip.conf → \";\" (Asterisk name under an asterisk folder)", tok("/home/u/asterisk/config/sip.conf") == ";",
        "${tok("/home/u/asterisk/config/sip.conf")}")
    val astNames = listOf("/opt/asterisk/etc/extensions.conf", "/home/u/asterisk/config/pjsip.conf", "/home/u/asterisk/config/pjsip_trunks.conf",
        "/srv/docker/asterisk/conf/voicemail.conf")
    fails(";", astNames).let { check(g, "Asterisk file names under an asterisk folder (${astNames.size})", it.isEmpty(), "$it") }
    val notAst = listOf("/srv/asterisk/docker/nginx.conf", "/home/u/asterisk/web/site.conf", "/home/u/asterisk/config/app.conf")
    fails("#", notAst).let { check(g, "other names there keep \"#\" (${notAst.size}; rev-vc66b NIT-1 pins)", it.isEmpty(), "$it") }
    // content decides for .conf files
    check(g, "content: nginx text in /etc/php/8.2/fpm/x.conf → \"#\"", tok("/etc/php/8.2/fpm/pool.d/nginx-snippet.conf", NGINX) == "#")
    check(g, "content: php-fpm pool text in /srv/nginx/conf/www.conf → \";\"", tok("/srv/nginx/conf/www.conf", FPM_POOL) == ";", "${tok("/srv/nginx/conf/www.conf", FPM_POOL)}")
    check(g, "content: [global] php-fpm text in /srv/web/nginx/fpm-main.conf → \";\"", tok("/srv/web/nginx/fpm-main.conf", FPM_GLOBAL) == ";")
    check(g, "content: pool without any comment → \";\"", tok("/srv/nginx/www.conf", FPM_NO_COMMENTS) == ";")
    check(g, "content: Asterisk peer text in /home/u/pbx/cfg/peers.conf → \";\"", tok("/home/u/pbx/cfg/peers.conf", AST_SIP) == ";")
    check(g, "content: dialplan text (#include kept) → \";\"", tok("/home/u/pbx/cfg/dial.conf", AST_EXT) == ";")
    check(g, "content: supervisor ; text → \";\" (supervisord reads ;)", tok("/etc/supervisor/conf.d/php-fpm.conf", SUPERVISOR) == ";")
    check(g, "content: Apache text in conf-available → \"#\"", tok("/etc/apache2/conf-available/php8.2-fpm.conf", APACHE) == "#")

    // ------------------------------------------------------------ sniff (never flips a known-correct verdict wrongly)
    g = "sniff"
    check(g, "well-known names ignore the text (nginx.conf with INI text stays \"#\")", tok("/etc/nginx/nginx.conf", FPM_POOL) == "#")
    check(g, "sudoers ignores the text (none)", tok("/etc/sudoers", FPM_POOL) == null && tok("/etc/sudoers.d/x.conf", AST_SIP) == null)
    check(g, "JSON ignores the text (none)", tok("/srv/app/config.json", FPM_POOL) == null)
    check(g, "php.ini / .ini ignore the text (\";\")", tok("/etc/php/8.2/fpm/php.ini", NGINX) == ";" && tok("/srv/a.ini", NGINX) == ";")
    check(g, "systemd-style text ([Unit], # comment) → path verdict (\"#\")", tok("/etc/app/app.conf", SYSTEMD) == "#")
    check(g, "TOML-style text → path verdict (\"#\")", tok("/etc/app/app.conf", TOML) == "#" && tok("/etc/php-fpm.d/odd.conf", TOML) == ";")
    check(g, "supervisor text with # comments → path verdict (\"#\")", tok("/etc/supervisor/conf.d/app.conf", SUPERVISOR_HASH) == "#")
    check(g, "mixed ; and # comments, no fpm/asterisk keys → path verdict", tok("/etc/app/app.conf", MIXED) == "#" && tok("/etc/asterisk/x.conf", MIXED) == ";")
    check(g, "Caddy-like braces without ; → path verdict", tok("/etc/app/site.conf", CADDY) == "#" && tok("/etc/php-fpm.d/site.conf", CADDY) == ";")
    check(g, "plain text / empty text → path verdict", tok("/etc/php-fpm.d/www.conf", PLAIN) == ";" && tok("/etc/nginx/conf.d/x.conf", "") == "#")
    check(g, "rev-vc66c §1 \";\" paths keep \";\" with their own php-fpm text",
        fails(";", revSemi.filter { it.endsWith(".conf") && "asterisk" !in it }, FPM_POOL).isEmpty(), "${fails(";", revSemi.filter { it.endsWith(".conf") && "asterisk" !in it }, FPM_POOL)}")
    check(g, "rev-vc66c §1 nginx-folder php-fpm.conf keep \"#\" with nginx text",
        fails("#", listOf("/etc/nginx/conf.d/php-fpm.conf", "/etc/nginx/default.d/php.conf", "C:\\nginx\\conf.d\\php-fpm.conf"), NGINX).isEmpty())
    check(g, "a 70 KB file: only the first 64 KB are read (no crash, verdict from them)",
        tok("/srv/nginx/www.conf", FPM_POOL + "\n" + "x".repeat(70_000)) == ";")

    // ------------------------------------------------------------ checktext (scope f)
    g = "checktext"
    val b = File(bundle).let { if (it.isFile) it.readText() else "" }
    // js-yaml throwError with a template literal: NAME(arg,`…${…}…`)
    val name = Regex("([A-Za-z_$][\\w$]*)\\(([A-Za-z_$][\\w$]*),\"bad indentation of a mapping entry\"\\)").find(b)?.groupValues?.get(1)
    val warn = Regex("([A-Za-z_$][\\w$]*)\\(([A-Za-z_$][\\w$]*),`unknown scalar tag !<").find(b)?.groupValues?.get(1)
    val tpls = LinkedHashSet<String>()
    for (n in listOfNotNull(name, warn).distinct()) {
        Regex(Regex.escape(n) + "\\([A-Za-z_$][\\w$]*,`([^`]*)`\\)").findAll(b).forEach { tpls.add(it.groupValues[1]) }
    }
    // a sample per template: ${…} → a value that looks like what js-yaml quotes
    fun sample(t: String): String = t.replace(Regex("\\$\\{[^}]*(max[A-Za-z]*)[^}]*\\}"), "100").replace(Regex("\\$\\{[^}]*\\}"), "x!y")
    val samples = tpls.map { sample(it) }
    val missing = samples.filter { CheckText.zh(it) == null }
    check(g, "bundle: js-yaml's templated reasons found (${tpls.size}, names=$name/$warn)", tpls.size >= 10, "$tpls")
    check(g, "every templated js-yaml reason in the shipped bundle has a zh-TW template", tpls.isNotEmpty() && missing.isEmpty(), "missing=$missing")
    check(g, "template keeps the quoted part", CheckText.zh("unknown mapping tag !<tag:example.com,2024:foo>") == "不認得的對應標籤 !<tag:example.com,2024:foo>",
        "${CheckText.zh("unknown mapping tag !<tag:example.com,2024:foo>")}")
    check(g, "two quoted parts land in order", CheckText.zh("recursive alias \"a\" is not supported for tag tag:yaml.org,2002:set because it uses finalize()") ==
        "標籤 tag:yaml.org,2002:set 不支援遞迴別名「a」（它使用 finalize()）")
    check(g, "a cut message (…) stays English", CheckText.zh("unknown mapping tag !<tag:example.com,2024:fo…") == null)
    val lits = listOf("cannot resolve an ordered map item", "duplicate key in ordered map", "cannot resolve a pairs item",
        "object-based map does not support complex keys", "cannot resolve a set item", "nested arrays are not supported inside keys")
    val litBad = lits.filter { CheckText.zh(it) == null }
    check(g, "the 6 js-yaml type texts have zh-TW", litBad.isEmpty(), "missing=$litBad")
    check(g, "…and they are really in the shipped bundle", lits.all { b.contains("\"$it\"") }, "${lits.filter { !b.contains("\"$it\"") }}")
    check(g, "EN screen keeps the original", CheckText.show("unidentified alias \"a\"", false) == "unidentified alias \"a\"" &&
        CheckText.show("unidentified alias \"a\"", true) == "找不到別名「a」")
    check(g, "unknown text stays English (null)", CheckText.zh("something new from a future js-yaml") == null)

    // ------------------------------------------------------------ opengen / save (reflection)
    g = "opengen"
    val og = "com.lulabs.consolu.ui.files.FilesOpenGen"
    check(g, "triesAfterClose: short open keeps the count", call(og, "triesAfterClose", 2, 500L) == 2, "${call(og, "triesAfterClose", 2, 500L)}")
    check(g, "triesAfterClose: ≥ STABLE_MS (30 s) clears it", call(og, "triesAfterClose", 2, 30_000L) == 0 && call(og, "triesAfterClose", 2, 29_999L) == 2)
    check(g, "triesAfterClose: a clock oddity (negative) counts as stable", call(og, "triesAfterClose", 2, -5L) == 0)
    check(g, "quietReopenAllowed: 0 and 1 yes, 2 no", call(og, "quietReopenAllowed", 0) == true && call(og, "quietReopenAllowed", 1) == true && call(og, "quietReopenAllowed", 2) == false)
    check(g, "rootAnswer(null / ROOT_SUPERSEDED / \"\" / text)", run {
        val sup = try { Class.forName(og).getField("ROOT_SUPERSEDED").get(null) as String } catch (_: Throwable) { null }
        sup != null && "${call(og, "rootAnswer", null)}" == "OK" && "${call(og, "rootAnswer", sup)}" == "SUPERSEDED" &&
            "${call(og, "rootAnswer", "")}" == "FAILED" && "${call(og, "rootAnswer", "sudo: a password is required")}" == "FAILED"
    })
    val isFailed: (Any?) -> Boolean = { it == "F" }
    check(g, "reasonSource: live wins; kept only when the registry has none", run {
        call(og, "reasonSource", "F", "K", isFailed) == "F" && call(og, "reasonSource", null, "F", isFailed) == "F" &&
            call(og, "reasonSource", "L", "F", isFailed) == null && call(og, "reasonSource", null, null, isFailed) == null
    })
    g = "save"
    val st = "com.lulabs.consolu.ui.edit.save.SaveTapRule"
    check(g, "look: blocked → BLOCKED, checking → SAVE_AND_CHECK, else SAVE",
        "${call(st, "look", true, true)}" == "BLOCKED" && "${call(st, "look", true, false)}" == "SAVE_AND_CHECK" && "${call(st, "look", false, false)}" == "SAVE")
    check(g, "alpha is 1 for every look (no dimmed Save that still opens a sheet)", run {
        val looks = try { Class.forName("$st\$Look").enumConstants.toList() } catch (_: Throwable) { emptyList() }
        looks.size == 3 && looks.all { call(st, "alpha", it) == 1f }
    })

    // ------------------------------------------------------------ shape
    g = "shape"
    fun rd(rel: String) = File(src, rel).let { if (it.isFile) it.readText() else "" }
    val hub = rd("com/lulabs/consolu/ui/files/FilesHub.kt")
    val cc = fnBody(hub, "fun clientClosed(")
    val of = fnBody(hub, "fun openFs(")
    check(g, "FilesHub.clientClosed uses triesAfterClose + quietReopenAllowed and goes FAILED with keepsClosingText()",
        // 1.2.21 C55-B (BUG-1): the verdict moved into closeSettled (FilesOpenGen.closeVerdict calls quietReopenAllowed)
        (cc + fnBody(hub, "fun closeSettled(")).let { b -> b.contains("FilesOpenGen.triesAfterClose(") &&
            (b.contains("FilesOpenGen.quietReopenAllowed(") || b.contains("FilesOpenGen.closeVerdict(")) && b.contains("c.failure = keepsClosingText()") })
    check(g, "FilesHub.openFs no longer resets reopenTries; records openedAtMs", !of.contains("reopenTries = 0") && of.contains("c.openedAtMs = SystemClock.elapsedRealtime()"))
    check(g, "FilesHub.retry still resets reopenTries", fnBody(hub, "fun retry(").contains("c.reopenTries = 0"))
    check(g, "FilesHub.openRoot's stale path answers ROOT_SUPERSEDED", fnBody(hub, "fun openRoot(").contains("done(FilesOpenGen.ROOT_SUPERSEDED)"))
    check(g, "FilesHub keeps endedInfo in onEnded", fnBody(hub, "fun ensure(").contains("c.endedInfo = info ?: sm.session(c.sessionId)"))
    val ea = rd("com/lulabs/consolu/ui/edit/EditorActivity.kt")
    check(g, "EditorActivity passes the opened text to CommentRules", ea.contains("CommentRules.token(session.opened.realPath, it.text)"))
    check(g, "EditorActivity startOpen + beginEdit read rootAnswer (SUPERSEDED is quiet)",
        Regex("RootAnswer\\.SUPERSEDED").findAll(ea).count() >= 2 && ea.contains("FilesOpenGen.RootAnswer.FAILED -> { ui.openError = getString(R.string.ed_root_failed"))
    check(g, "EditorActivity reconnectReason falls back to the Conn's endedInfo", fnBody(ea, "fun reconnectReason(").contains("st.conn?.endedInfo"))
    check(g, "EditorActivity menu: Duplicate lines sends duplicateLines", ea.contains("getString(R.string.ed_dup_lines)") && ea.contains("bridge.cmd(\"duplicateLines\")"))
    val fa = rd("com/lulabs/consolu/ui/files/FilesActivity.kt")
    check(g, "FilesActivity reload + enterRoot read rootAnswer", Regex("FilesOpenGen\\.rootAnswer\\(err\\)").findAll(fa).count() >= 2)
    val sf = rd("com/lulabs/consolu/ui/edit/save/SaveFlow.kt")
    val rb = fnBody(sf, "fun refreshSaveBtn(")
    check(g, "SaveFlow.refreshSaveBtn: no 0.5 alpha; danger colours + alert icon + a11y text when blocked",
        !rb.contains("0.5f") && rb.contains("R.color.cl_err_soft") && rb.contains("R.drawable.ic_cl_alert") && rb.contains("R.string.ed_sv_save_blocked_a11y"))
    val sr = rd("com/lulabs/consolu/service/SessionRegistry.kt")
    check(g, "SessionRegistry.endLeases hands the at-end info when the session is gone", fnBody(sr, "fun endLeases(").contains("session(sid) ?: atEnd.takeIf { it.state == SessionState.FAILED }"))
    val en = File(res, "values/fx83_strings.xml").let { if (it.isFile) it.readText() else "" }
    val zh = File(res, "values-zh-rTW/fx83_strings.xml").let { if (it.isFile) it.readText() else "" }
    val keys = listOf("fl_sftp_keeps_closing", "ed_sv_save_blocked", "ed_sv_save_blocked_a11y", "ed_dup_lines")
    check(g, "fx83 strings: ${keys.size} keys in EN and zh-TW", keys.all { en.contains("name=\"$it\"") && zh.contains("name=\"$it\"") })

    for ((k, v) in groups) println("  $k: ${v[0]} pass, ${v[1]} fail")
    println("FIX83 RULES+SHAPE: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
