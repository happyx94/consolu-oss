// Lu Labs — Consolu 1.2.21 vc68, lane C55-B: fix84 `rules` + `shape`.
//   Compiled against the pure files the script passes (tree, or the vc67 copies for the CONTROL). Every 1.2.21 API is
//   reached by REFLECTION, so the CONTROL compiles and its misses are counted fails, not compile errors.
//   verdict : FilesOpenGen.closeVerdict / sameConnection (BUG-1: only a close on the same, still-CONNECTED connection counts)
//   retry   : OpenRetry 1.2.21 (every connection failure waits; the wait is renewed while down; RETRY_NOW ≤ MAX_FAST;
//             connectionFailure: "Not connected" with no client = a connection failure, a real error stays an error)
//   dot     : FilesOpenGen.hostDot (NIT-B: Files FAILED on a CONNECTED session → no red x)
//   root    : FilesOpenGen.rootEnter / afterProbe (rev-vc67 NIT-2)
//   nit1    : rev-vc67 NIT-1 (brace-less nginx text in a php folder under nginx; Asterisk names nearer an nginx folder)
//   keep    : comment-mark neighbours that must not move (php-fpm, Asterisk, sectionless key=value;, sudoers …)
//   strings : NIT-A / NIT-3 wording, EN = zh-TW keys
//   shape   : the app code uses them (FilesHub, EditorActivity, FilesActivity, SaveFlow)
//   corpus  : prints CORPUS lines (token per path + text) so a tree run can be diffed against the CONTROL's
package com.lulabs.consolu.fix84

import com.lulabs.consolu.ui.edit.CommentRules
import com.lulabs.consolu.ui.edit.OpenRetry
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
private fun tok(path: String, content: String? = null): String? =
    if (tok2 != null) tok2.invoke(CommentRules, path, content) as String? else CommentRules.token(path)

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
private fun callName(cls: String, name: String, vararg args: Any?): String = call(cls, name, *args).let { (it as? Enum<*>)?.name ?: "$it" }

private const val OG = "com.lulabs.consolu.ui.files.FilesOpenGen"

private val NGINX_SNIPPET = """
fastcgi_pass unix:/run/php/php8.3-fpm.sock;
fastcgi_index index.php;
include fastcgi_params;
fastcgi_param SCRIPT_FILENAME ${'$'}document_root${'$'}fastcgi_script_name;
""".trimIndent()
private val NGINX_TWO = "proxy_pass http://127.0.0.1:8080;\nproxy_set_header Host ${'$'}host;\n"
private val NGINX_BLOCK = "server {\n    listen 80;\n    location / { try_files ${'$'}uri =404; }\n}\n"
private val FPM_POOL = "[www]\nuser = www-data\nlisten = /run/php/php8.3-fpm.sock\npm = dynamic\npm.max_children = 5\n"
private val AST_SIP = "[general]\ncontext=default\n[6001]\ntype=friend\nhost=dynamic\n"
private val AST_EXT = "[default]\nexten => 100,1,Answer()\nsame => n,Hangup()\n"
private val ONE_SEMI = "listen 80;\n"
private val KV_SEMI = "a = 1;\nb = 2;\nc = 3;\n"
private val SYSTEMD = "[Unit]\nDescription=x\n[Service]\nExecStart=/usr/bin/x\n"

fun main() {
    val src = System.getProperty("fix84.src") ?: "app/src/main/java"
    val res = System.getProperty("fix84.res") ?: "app/src/main/res"

    // ------------------------------------------------------------------ verdict
    var g = "verdict"
    fun v(stale: Boolean, ended: Boolean, held: Boolean, conn: Boolean, same: Boolean, tries: Int) =
        callName(OG, "closeVerdict", stale, ended, held, conn, same, tries)
    check(g, "a drop came meanwhile (stale) → IGNORE (never counted)", v(true, false, false, true, true, 9) == "IGNORE", v(true, false, false, true, true, 9))
    check(g, "ended → IGNORE", v(false, true, false, true, true, 0) == "IGNORE")
    check(g, "a client / open already holds the channel → IGNORE", v(false, false, true, true, true, 0) == "IGNORE")
    check(g, "session not CONNECTED → LOST (uncounted)", v(false, false, false, false, true, 5) == "LOST")
    check(g, "CONNECTED on another epoch → REOPEN_UNCOUNTED", v(false, false, false, true, false, 5) == "REOPEN_UNCOUNTED")
    check(g, "same connection, tries 0 / 1 → REOPEN", v(false, false, false, true, true, 0) == "REOPEN" && v(false, false, false, true, true, 1) == "REOPEN")
    check(g, "same connection, tries 2 (cap) → FAILED", v(false, false, false, true, true, 2) == "FAILED")
    check(g, "sameConnection(3, 3) / (3, 4) / (3, null) / (-1, -1)",
        call(OG, "sameConnection", 3, 3) == true && call(OG, "sameConnection", 3, 4) == false && call(OG, "sameConnection", 3, null) == false &&
            call(OG, "sameConnection", -1, -1) == false)
    check(g, "CLOSE_SETTLE_MS = 400 (the old quiet re-open delay)", try { Class.forName(OG).getField("CLOSE_SETTLE_MS").getLong(null) == 400L } catch (_: Throwable) { false })

    // ------------------------------------------------------------------ retry
    g = "retry"
    val exp2 = OpenRetry::class.java.methods.firstOrNull { it.name == "expired" && it.parameterTypes.size == 2 }
    fun expired(r: OpenRetry, now: Long, down: Boolean): Boolean? = exp2?.invoke(r, now, down) as Boolean?
    run {
        val r = OpenRetry()
        val s1 = r.onFailure(true, false, 0).name
        val s2 = r.onFailure(true, false, 100).name
        val s3 = r.onFailure(true, false, 200).name
        check(g, "3 connection failures in a row → WAIT each time (vc67: the 2nd = ERROR)", s1 == "WAIT" && s2 == "WAIT" && s3 == "WAIT", "$s1 $s2 $s3")
        check(g, "deadline while the hub is down → renewed, still waiting", expired(r, 15_200, true) == false && r.waiting && r.remainingMs(15_200) == 15_000L,
            "exp=${expired(r, 15_200, true)} rem=${r.remainingMs(15_200)}")
        check(g, "the hub back on a new client → open again", r.onHub(true, reconnected = true) && !r.waiting)
    }
    run {
        val r = OpenRetry()
        r.onFailure(true, true, 0) // hub OPEN on the same client: nothing will wake the wait
        check(g, "hub OPEN on the same client the whole window → expires (the error)", expired(r, 15_000, false) == true && !r.waiting)
    }
    run {
        val r = OpenRetry()
        val a = (1..4).map { r.onFailure(true, true, it * 10L, reconnected = true).name }
        check(g, "RETRY_NOW at most 3 in a row, then WAIT", a == listOf("RETRY_NOW", "RETRY_NOW", "RETRY_NOW", "WAIT"), "$a")
        r.onHub(false); r.onHub(true, reconnected = true)
        check(g, "the hub going down resets the run", r.onFailure(true, true, 100, reconnected = true).name == "RETRY_NOW")
        check(g, "a real error is still an error", r.onFailure(false, true, 200).name == "ERROR")
    }
    val comp = try { OpenRetry::class.java.getField("Companion").get(null) } catch (_: Throwable) { null }
    val cf = comp?.javaClass?.methods?.firstOrNull { it.name == "connectionFailure" }
    fun cfx(fsLost: Boolean, isFs: Boolean, isIo: Boolean, noClient: Boolean, moved: Boolean): Boolean? =
        cf?.invoke(comp, fsLost, isFs, isIo, noClient, moved) as Boolean?
    check(g, "connectionFailure: CONNECTION_LOST → yes", cfx(true, true, true, false, false) == true)
    check(g, "connectionFailure: \"Not connected\" (I/O, no client) → yes (the test phone's \"Not connected yet\")", cfx(false, false, true, true, false) == true)
    check(g, "connectionFailure: other I/O while the hub moved to another client → yes", cfx(false, false, true, false, true) == true)
    check(g, "connectionFailure: other I/O on a live, unchanged client → no", cfx(false, false, true, false, false) == false)
    check(g, "connectionFailure: an FsException like NO_SUCH_FILE / PERMISSION_DENIED → no (even with no client)", cfx(false, true, true, true, true) == false)
    check(g, "connectionFailure: a non-I/O exception → no", cfx(false, false, false, true, true) == false)

    // ------------------------------------------------------------------ dot
    g = "dot"
    check(g, "FAILED + session CONNECTED → OK (no red x)", callName(OG, "hostDot", "FAILED", true) == "OK", callName(OG, "hostDot", "FAILED", true))
    check(g, "FAILED + session not CONNECTED → ERR", callName(OG, "hostDot", "FAILED", false) == "ERR")
    check(g, "ENDED → ERR either way", callName(OG, "hostDot", "ENDED", true) == "ERR" && callName(OG, "hostDot", "ENDED", false) == "ERR")
    check(g, "OPEN → OK; OPENING / LOST / null → BUSY",
        callName(OG, "hostDot", "OPEN", false) == "OK" && listOf("OPENING", "LOST", null).all { callName(OG, "hostDot", it, true) == "BUSY" })

    // ------------------------------------------------------------------ root
    g = "root"
    check(g, "not OPEN → WAIT_OPEN (remembered)", callName(OG, "rootEnter", false, true) == "WAIT_OPEN" && callName(OG, "rootEnter", false, null) == "WAIT_OPEN")
    check(g, "OPEN + probe running (null) → PROBE, never UNAVAILABLE", callName(OG, "rootEnter", true, null) == "PROBE")
    check(g, "OPEN + probe yes → GO; probe no → UNAVAILABLE", callName(OG, "rootEnter", true, true) == "GO" && callName(OG, "rootEnter", true, false) == "UNAVAILABLE")
    check(g, "probe answer ok → GO", callName(OG, "afterProbe", true, true) == "GO")
    check(g, "probe answer no on this connection → UNAVAILABLE", callName(OG, "afterProbe", false, false) == "UNAVAILABLE")
    check(g, "probe answer that didn't count (dropped / stale: rootProbe still null) → WAIT_OPEN, not UNAVAILABLE", callName(OG, "afterProbe", false, null) == "WAIT_OPEN")

    // ------------------------------------------------------------------ nit1
    g = "nit1"
    check(g, "/etc/nginx/php/php-fpm.conf, brace-less nginx snippet → #", tok("/etc/nginx/php/php-fpm.conf", NGINX_SNIPPET) == "#", "${tok("/etc/nginx/php/php-fpm.conf", NGINX_SNIPPET)}")
    check(g, "/etc/nginx/php/php-fpm.conf, two proxy lines → #", tok("/etc/nginx/php/php-fpm.conf", NGINX_TWO) == "#")
    for (n in listOf("http.conf", "modules.conf", "logger.conf", "manager.conf", "features.conf"))
        check(g, "/srv/asterisk/docker/nginx/$n (no text) → #", tok("/srv/asterisk/docker/nginx/$n") == "#", "${tok("/srv/asterisk/docker/nginx/$n")}")
    check(g, "/srv/asterisk/docker/nginx/http.conf, brace-less snippet → #", tok("/srv/asterisk/docker/nginx/http.conf", NGINX_SNIPPET) == "#")
    check(g, "/home/u/asterisk/apache2/conf/modules.conf → #", tok("/home/u/asterisk/apache2/conf/modules.conf") == "#", "${tok("/home/u/asterisk/apache2/conf/modules.conf")}")
    check(g, "block text still # (/etc/nginx/php/php-fpm.conf, server { … })", tok("/etc/nginx/php/php-fpm.conf", NGINX_BLOCK) == "#")

    // ------------------------------------------------------------------ keep
    g = "keep"
    check(g, "/etc/php/8.3/fpm/php-fpm.conf (no text) → ;", tok("/etc/php/8.3/fpm/php-fpm.conf") == ";")
    check(g, "/etc/nginx/php/php-fpm.conf with a php-fpm pool → ;", tok("/etc/nginx/php/php-fpm.conf", FPM_POOL) == ";")
    check(g, "/etc/nginx/php/php-fpm.conf (no text) → ; (nearest php folder, as 1.2.20)", tok("/etc/nginx/php/php-fpm.conf") == ";")
    check(g, "/etc/asterisk/http.conf → ;", tok("/etc/asterisk/http.conf") == ";")
    check(g, "/srv/asterisk/config/http.conf → ; (asterisk nearest)", tok("/srv/asterisk/config/http.conf") == ";")
    check(g, "/srv/nginx/asterisk/sip.conf → ; (asterisk nearer than nginx)", tok("/srv/nginx/asterisk/sip.conf") == ";")
    check(g, "/srv/asterisk/docker/nginx/http.conf with Asterisk text → ;", tok("/srv/asterisk/docker/nginx/http.conf", AST_SIP) == ";")
    check(g, "sip.conf / extensions.conf texts anywhere → ;", tok("/opt/x/sip.conf", AST_SIP) == ";" && tok("/opt/x/extensions.conf", AST_EXT) == ";")
    check(g, "one ;-ended line (no section) stays UNSURE: /opt/x/app.conf → # by extension", tok("/opt/x/app.conf", ONE_SEMI) == "#")
    check(g, "key = value; lines are not nginx: /etc/php/8.3/fpm/pool.d/a.conf → ;", tok("/etc/php/8.3/fpm/pool.d/a.conf", KV_SEMI) == ";")
    check(g, "systemd text in a .conf → # (unchanged)", tok("/etc/systemd/system/x.service.d/override.conf", SYSTEMD) == "#")
    check(g, "sudoers stays none; php.ini stays ;; nginx.conf stays #",
        tok("/etc/sudoers.d/90-x", NGINX_SNIPPET) == null && tok("/etc/php/8.3/cli/php.ini", NGINX_SNIPPET) == ";" && tok("/etc/nginx/nginx.conf", NGINX_SNIPPET) == "#")
    check(g, "a sites-available example.md with a brace-less snippet → # (web text); without text → none",
        tok("/etc/nginx/sites-available/example.md", NGINX_SNIPPET) == "#" && tok("/etc/nginx/sites-available/example.md") == null)

    // ------------------------------------------------------------------ rev67 (rev-vc67 §1: its path list, re-run; NIT-1's 3 fixed)
    g = "rev67"
    val T = mapOf(
        "fpm" to FPM_POOL, "phpini" to "[PHP]\nmemory_limit = 128M\n; comment\n", "sip" to AST_SIP, "ext" to AST_EXT,
        "pjfrag" to "type=endpoint\ncontext=from-trunk\n", "block" to NGINX_BLOCK, "snippet" to NGINX_SNIPPET,
        "upstream" to "upstream php-fpm {\n    server unix:/run/php-fpm/www.sock;\n}\n",
        "apache" to "<IfModule proxy_fcgi_module>\n<FilesMatch \\.php${'$'}>\n    SetHandler \"proxy:unix:/run/php-fpm/www.sock|fcgi://localhost\"\n</FilesMatch>\n</IfModule>\n",
        "sshd" to "PermitRootLogin no\nPasswordAuthentication no\n", "compose" to "services:\n  web:\n    image: nginx\n",
        "unit" to "[Unit]\nDescription=x\n[Service]\nExecStart=/usr/bin/x\n", "dropin" to "[Service]\nExecStart=\nExecStart=/usr/bin/x\n",
        "dropin-hash" to "[Service]\n# why\nEnvironment=A=1\n", "dropin-semi" to "[Service]\n; why\nEnvironment=A=1\n",
        "journald" to "[Journal]\n#Storage=auto\n", "caddy" to "example.com {\n    reverse_proxy localhost:8080\n}\n",
        "supervisor" to "[program:x]\ncommand=/usr/bin/x\n; restart\n", "smb" to "[global]\n; shares\ninclude = /etc/samba/x.conf\n",
        "nm" to "[main]\nplugins=keyfile\n", "dnsmasq" to "port=53\ndomain-needed\n", "logrotate" to "/var/log/nginx/*.log {\n    daily\n}\n",
        "rclone" to "[s3]\ntype = s3\nprovider = AWS\n", "krb5" to "[libdefaults]\n default_realm = X\n[realms]\n X = {\n  kdc = k\n }\n",
        "unbound" to "server:\n    verbosity: 1\n", "resolv" to "; generated\nnameserver 1.1.1.1\n", "md" to "# Title\n\nSome text.\n",
        "json" to "{\"a\": 1}\n")
    val R67 = listOf(
        // ";" holds
        ";" to "/etc/php-fpm.conf|", ";" to "/etc/php-fpm.conf|fpm", ";" to "/etc/php/8.2/fpm/php-fpm.conf|", ";" to "/etc/php/8.2/fpm/php-fpm.conf|fpm",
        ";" to "/etc/php/8.2/fpm/pool.d/www.conf|", ";" to "/etc/php/8.2/fpm/pool.d/www.conf|fpm", ";" to "/etc/php-fpm.d/www.conf|", ";" to "/etc/php-fpm.d/www.conf|fpm",
        ";" to "/etc/opt/remi/php83/php-fpm.conf|", ";" to "/etc/opt/remi/php83/php-fpm.d/www.conf|fpm", ";" to "/etc/php82/php-fpm.d/www.conf|",
        ";" to "/usr/local/etc/php-fpm.d/zz-docker.conf|fpm", ";" to "/usr/local/etc/php-fpm.conf|", ";" to "/opt/bitnami/php/etc/php-fpm.conf|",
        ";" to "/srv/nginx/php/php-fpm.conf|", ";" to "/srv/nginx/php/php-fpm.conf|fpm", ";" to "/srv/app/nginx/php-fpm.conf|fpm",
        ";" to "/etc/php/8.2/cli/php.ini|", ";" to "/etc/php/8.2/fpm/php.ini|phpini", ";" to "/etc/php/8.2/fpm/conf.d/10-opcache.ini|", ";" to "/etc/php/8.2/fpm/php.ini.dpkg-dist|",
        ";" to "C:\\php\\fpm\\x.conf|", ";" to "/etc/asterisk/sip.conf|", ";" to "/etc/asterisk/sip.conf|sip", ";" to "/etc/asterisk/extensions.conf|ext",
        ";" to "/etc/asterisk/pjsip.d/x.conf|", ";" to "/etc/asterisk/pjsip.d/x.conf|pjfrag", ";" to "/etc/asterisk/custom/sub/x.conf|", ";" to "/srv/asterisk/x.conf|",
        ";" to "/home/u/asterisk/config/sip.conf|", ";" to "/home/u/asterisk/config/sip.conf|sip", ";" to "/home/u/asterisk/config/extensions.conf|",
        ";" to "/etc/asterisk/pjsip_custom.conf|", ";" to "/ETC/PHP/8.2/FPM/POOL.D/WWW.CONF|",
        // NIT-1 (vc67 ";", now "#")
        "#" to "/etc/nginx/php/php-fpm.conf|snippet", "#" to "/srv/asterisk/docker/nginx/http.conf|", "#" to "/srv/asterisk/docker/nginx/modules.conf|",
        "#" to "/srv/asterisk/docker/nginx/http.conf|snippet",
        // "#" holds
        "#" to "/etc/nginx/conf.d/php-fpm.conf|", "#" to "/etc/nginx/conf.d/php-fpm.conf|upstream", "#" to "/etc/httpd/conf.d/php-fpm.conf|apache",
        "#" to "/etc/apache2/conf-available/php-fpm.conf|", "#" to "/etc/apache2/conf-available/php8.2-fpm.conf|apache", "#" to "/etc/nginx/default.d/php.conf|",
        "#" to "/etc/lighttpd/conf-available/15-fastcgi-php.conf|", "#" to "/etc/nginx/snippets/fastcgi-php.conf|", "#" to "/srv/app/nginx/php-fpm.conf|block",
        "#" to "/srv/asterisk/docker/nginx.conf|", "#" to "/etc/nginx/nginx.conf|", "#" to "/etc/nginx/nginx.conf.rpmnew|", "#" to "/etc/nginx/sites-available/default|",
        "#" to "/etc/nginx/sites-available/default.dpkg-dist|", "#" to "/etc/nginx/sites-available/default.dpkg-old|", "#" to "/etc/nginx/sites-available/example.com|",
        "#" to "/etc/nginx/sites-available/EXAMPLE.COM|", "#" to "/etc/nginx/sites-enabled/000-default.conf|block", "#" to "/etc/apache2/sites-available/000-default.conf|apache",
        "#" to "/etc/nginx/sites-available/example.xn--p1ai|", "#" to "/etc/nginx/sites-available/site.2024|", "#" to "/etc/nginx/sites-available/example.zip|",
        "#" to "/etc/nginx/sites-available/shop.example.co.uk|", "#" to "/etc/nginx/sites-available/example.md|block", "#" to "/etc/ssh/sshd_config|",
        "#" to "/etc/ssh/sshd_config.d/50-cloud-init.conf|sshd", "#" to "/etc/ssh/sshd_config.d/60-x.conf|", "#" to "/srv/app/compose.yaml|compose",
        "#" to "/srv/app/docker-compose.yml|", "#" to "/etc/systemd/system/x.service|unit", "#" to "/etc/systemd/system/x.service.d/override.conf|dropin",
        "#" to "/etc/systemd/system/x.service.d/override.conf|dropin-hash", "#" to "/etc/systemd/journald.conf|journald", "#" to "/etc/caddy/Caddyfile|caddy",
        "#" to "/etc/caddy/conf.d/site.conf|caddy", "#" to "D:\\srv\\Caddyfile|", "#" to "/etc/NetworkManager/NetworkManager.conf|nm", "#" to "/etc/dnsmasq.conf|dnsmasq",
        "#" to "/etc/logrotate.d/nginx.conf|logrotate", "#" to "/home/u/.config/rclone/rclone.conf|rclone", "#" to "/etc/krb5.conf|krb5", "#" to "/etc/unbound/unbound.conf|unbound",
        "#" to "/ETC/NGINX/CONF.D/PHP-FPM.CONF|", "#" to "C:\\nginx\\conf.d\\php-fpm.conf|", "#" to "/etc/resolv.conf|resolv",
        // no item
        "none" to "/etc/sudoers|", "none" to "/etc/sudoers.d/90-cloud-init-users|", "none" to "C:\\etc\\sudoers|", "none" to "/etc/sudoers.dpkg-dist|",
        "none" to "/srv/app/config.json|json", "none" to "/etc/nginx/sites-available/site.json|json", "none" to "/etc/nginx/sites-available/x.lua|",
        "none" to "/etc/nginx/sites-available/x.txt|", "none" to "/etc/nginx/sites-available/x.sql|", "none" to "/etc/nginx/sites-available/x.php|",
        "none" to "/etc/nginx/sites-available/x.j2|", "none" to "/etc/nginx/sites-available/x.123|", "none" to "/etc/nginx/sites-available/example.rs|",
        "none" to "/etc/nginx/sites-available/example.md|md", "none" to "/etc/nginx/sites-available/old/default|",
        // ";" from the sniff on non-PHP INI files
        ";" to "/etc/systemd/system/x.service.d/override.conf|dropin-semi", ";" to "/etc/supervisor/conf.d/x.conf|supervisor", ";" to "/etc/samba/smb.conf|smb")
    var bad67 = 0
    for ((want, pc) in R67) {
        val (p0, k) = pc.split("|", limit = 2)
        val got = tok(p0, if (k.isEmpty()) null else T[k] ?: error("no text $k")) ?: "none"
        if (got != want) { bad67++; check(g, "$p0 [$k] → $want", false, "got $got") }
        println("REV67 $p0|$k => $got (want $want)")
    }
    check(g, "rev-vc67 §1 list: ${R67.size} cases, every one as the review (+ NIT-1's 4 now #)", bad67 == 0, "$bad67 off")

    // ------------------------------------------------------------------ strings
    g = "strings"
    fun strs(path: String): Map<String, String> {
        val f = File(res, path); if (!f.isFile) return emptyMap()
        return Regex("""<string name="([a-z0-9_]+)">(.*?)</string>""").findAll(f.readText()).associate { it.groupValues[1] to it.groupValues[2] }
    }
    val en84 = strs("values/fx84_strings.xml"); val zh84 = strs("values-zh-rTW/fx84_strings.xml")
    val zh83 = strs("values-zh-rTW/fx83_strings.xml")
    check(g, "fx84: same keys EN = zh-TW (2)", en84.keys == zh84.keys && en84.size == 2, "${en84.keys} / ${zh84.keys}")
    val eo = en84["ed_open_not_connected"].orEmpty(); val zo = zh84["ed_open_not_connected"].orEmpty()
    check(g, "NIT-A: the open text never says Save (EN) / 儲存 (zh)", eo.isNotEmpty() && zo.isNotEmpty() && !eo.contains("Save", true) && !zo.contains("儲存"), "$eo / $zo")
    check(g, "NIT-A: it names Try again / 再試一次 (the panel's button)", eo.contains("Try again") && zo.contains("再試一次"))
    check(g, "NIT-3: click label 'show why' / 「查看原因」", en84["ed_sv_save_blocked_click"] == "show why" && zh84["ed_sv_save_blocked_click"] == "查看原因")
    check(g, "NIT-3: zh a11y text says 「前往該行」, not 「跳到該行」", zh83["ed_sv_save_blocked_a11y"]?.let { it.contains("前往該行") && !it.contains("跳到該行") } == true, "${zh83["ed_sv_save_blocked_a11y"]}")
    check(g, "NIT-3 (optional): zh keeps-closing = 「…每次啟動後馬上就關閉。」", zh83["fl_sftp_keeps_closing"] == "伺服器的檔案服務（sftp-server）每次啟動後馬上就關閉。", "${zh83["fl_sftp_keeps_closing"]}")

    // ------------------------------------------------------------------ shape
    g = "shape"
    fun rd(rel: String) = File(src, rel).let { if (it.isFile) it.readText() else "" }
    val hub = rd("com/lulabs/consolu/ui/files/FilesHub.kt")
    val cc = fnBody(hub, "fun clientClosed("); val cs = fnBody(hub, "fun closeSettled("); val of = fnBody(hub, "fun openFs(")
    check(g, "FilesHub.clientClosed defers the verdict (CLOSE_SETTLE_MS) and doesn't count at close time",
        cc.contains("main.postDelayed({ closeSettled(c, gen, ep, livedMs) }, FilesOpenGen.CLOSE_SETTLE_MS)") && !cc.contains("reopenTries"))
    check(g, "FilesHub.closeSettled: closeVerdict with stale / clientHeld / CONNECTED / same epoch",
        cs.contains("FilesOpenGen.closeVerdict(") && cs.contains("sameConnection(ep, c.lease?.epoch)") && cs.contains("SessionState.CONNECTED"))
    check(g, "FilesHub.openFs remembers the epoch, never announces a dead client, drop-time failures → lost",
        of.contains("c.openedEpoch = ep") && of.contains("if (!cl.isOpen) return@run") && Regex("droppedSince\\(c, ep\\)").findAll(of).count() == 2)
    check(g, "FilesHub logs reopens / verdicts / keeps-closing / reconnect (ConsoluConn)",
        listOf("files reopen s=", "files close s=", "files keeps-closing s=", "files reconnect s=").all { hub.contains(it) } && hub.contains("SessionManager.CONN_LOG_TAG"))
    val ea = rd("com/lulabs/consolu/ui/edit/EditorActivity.kt")
    val so = fnBody(ea, "private fun startOpen()"); val tk = fnBody(ea, "private fun onOpenRetryTick()")
    check(g, "EditorActivity.startOpen: no usable client → CONNECTION_LOST before the engine", so.contains("if (c.client(viaRoot) == null) throw com.lulabs.consolu.core.sftp.FsException(com.lulabs.consolu.core.sftp.FsError.CONNECTION_LOST"))
    check(g, "EditorActivity.startOpen: OpenRetry.connectionFailure decides lost; openErrText for the error", so.contains("OpenRetry.connectionFailure(") && so.contains("ui.openError = openErrText(t)"))
    check(g, "EditorActivity.onOpenRetryTick: new-client retry + expired(now, down)", tk.contains("ui.openRetry.onHub(true, reconnected = true)") && tk.contains("ui.openRetry.expired(SystemClock.uptimeMillis(), down)"))
    check(g, "EditorActivity logs editor reopens (ConsoluConn, session id + counter)", Regex("connLog\\(\"editor reopen s=\\$\\{session.sessionId\\} n=").findAll(ea).count() >= 3)
    check(g, "EditorActivity.openErrText maps ed_not_connected → ed_open_not_connected", fnBody(ea, "private fun openErrText(").contains("R.string.ed_open_not_connected"))
    val fa = rd("com/lulabs/consolu/ui/files/FilesActivity.kt")
    check(g, "FilesActivity.renderChrome: the chip dot from FilesOpenGen.hostDot", fnBody(fa, "internal fun renderChrome()").contains("FilesOpenGen.hostDot(c?.phase?.name, s?.state == SessionState.CONNECTED)"))
    val er = fnBody(fa, "internal fun enterRoot()")
    check(g, "FilesActivity.enterRoot: rootEnter / probeRoot callback / pendingRoot on SUPERSEDED",
        er.contains("FilesOpenGen.rootEnter(") && er.contains("FilesHub.probeRoot(c) { ok ->") && er.contains("FilesOpenGen.afterProbe(") && er.contains("else pendingRoot = true"))
    check(g, "FilesActivity.onConn: a remembered root request goes on OPEN", fnBody(fa, "override fun onConn(").contains("if (pendingRoot && !asRoot)"))
    val sf = rd("com/lulabs/consolu/ui/edit/save/SaveFlow.kt")
    check(g, "SaveFlow.refreshSaveBtn: TalkBack click label = ed_sv_save_blocked_click", fnBody(sf, "fun refreshSaveBtn(").contains("click = ctx.getString(R.string.ed_sv_save_blocked_click)"))

    // ------------------------------------------------------------------ corpus (diffed tree vs CONTROL by the script)
    val texts = linkedMapOf<String, String?>("none" to null, "snippet" to NGINX_SNIPPET, "two" to NGINX_TWO, "block" to NGINX_BLOCK,
        "fpm" to FPM_POOL, "sip" to AST_SIP, "ext" to AST_EXT, "one" to ONE_SEMI, "kv" to KV_SEMI, "systemd" to SYSTEMD)
    val paths = listOf("/etc/nginx/php/php-fpm.conf", "/etc/nginx/conf.d/php-fpm.conf", "/etc/php/8.3/fpm/php-fpm.conf", "/etc/php/8.3/fpm/pool.d/www.conf",
        "/etc/php82/php-fpm.d/www.conf", "/srv/nginx/php/php-fpm.conf", "/etc/asterisk/sip.conf", "/etc/asterisk/http.conf", "/etc/asterisk/pjsip.d/trunk.conf",
        "/srv/asterisk/sip.conf", "/srv/asterisk/docker/nginx.conf", "/srv/asterisk/docker/nginx/http.conf", "/srv/asterisk/docker/nginx/modules.conf",
        "/home/u/asterisk/config/sip.conf", "/home/u/asterisk/apache2/conf/modules.conf", "/srv/nginx/asterisk/sip.conf", "/etc/nginx/nginx.conf",
        "/etc/nginx/sites-available/default", "/etc/nginx/sites-available/example.com", "/etc/nginx/sites-available/example.md", "/etc/httpd/conf.d/php-fpm.conf",
        "/etc/apache2/mods-available/http.conf", "/opt/app/app.conf", "/etc/systemd/system/x.service.d/override.conf", "/etc/sudoers.d/90-x", "/etc/php/8.3/cli/php.ini",
        "/etc/mysql/my.cnf", "/opt/app/config.ini", "/opt/app/settings.json", "/etc/ssh/sshd_config")
    var n = 0
    for (p in paths) for ((k, t) in texts) { println("CORPUS $p|$k => ${tok(p, t) ?: "none"}"); n++ }
    println("corpus: $n cases")

    for ((k, v2) in groups) println("  $k: ${v2[0]} pass, ${v2[1]} fail")
    println("FIX84 RULES+SHAPE: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
