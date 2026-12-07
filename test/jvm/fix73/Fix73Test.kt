// Lu Labs — Consolu 1.2.16, lane fix73 (C49-B): language chip / colours under nginx folders (rev-vc62b NIT-1/2).
// Colours only: EditLang never changes what is saved. Pure source compiled with the test: ui/edit/EditLang.kt
// (FIX73_LANG may point at the vc62 / vc61 copy for the controls).
// Groups:
//   ini     — INI_NAMES members under nginx dirs (.npmrc, .pypirc, .flake8, .pylintrc, jail.local) → INI, also when the head
//             has nginx blocks. FAILS on the vc62 EditLang (it said nginx); vc61 said INI.
//   ignore  — .gitignore / .dockerignore under nginx dirs → Plain text (vc61). FAILS on vc62.
//   own     — extensionless Dockerfile / Containerfile / Caddyfile under nginx dirs → Dockerfile / Caddyfile. FAILS on vc62
//             (and on vc61: the old no-extension rule said nginx there too).
//   keep    — picks that must not move (nginx.conf, site files by domain, conf.d, mime.types, Makefile under nginx stays
//             nginx, the same names outside nginx dirs, Dockerfile.prod / .env.* / .babelrc under nginx, systemd, sshd).
package com.lulabs.consolu.fix73

import com.lulabs.consolu.ui.edit.EditLang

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

private const val SITE = "server {\n    listen 80;\n    server_name example.com;\n}\n"
private val DIRS = listOf("/etc/nginx/", "/etc/nginx/conf.d/", "/etc/nginx/sites-available/", "/usr/local/etc/nginx/", "/opt/app/nginx/")

private fun lang(path: String, head: String = "") = EditLang.of(path, head).id

private fun iniCases() {
    group = "ini"
    for (d in DIRS) for (n in listOf(".npmrc", ".pypirc", ".flake8", ".pylintrc", "jail.local")) {
        eq("ini: $d$n", lang(d + n), "ini")
        eq("ini: $d$n (nginx-looking head)", lang(d + n, SITE), "ini")
    }
    eq("chip: INI label for /etc/nginx/.npmrc", EditLang.of("/etc/nginx/.npmrc").label, "INI")
}

private fun ignoreCases() {
    group = "ignore"
    for (d in DIRS) for (n in listOf(".gitignore", ".dockerignore")) {
        eq("plain: $d$n", lang(d + n), "plain")
        eq("plain: $d$n (nginx-looking head)", lang(d + n, SITE), "plain")
    }
    eq("chip: Plain text (empty label) for /etc/nginx/.gitignore", EditLang.of("/etc/nginx/.gitignore").label, "")
}

private fun ownCases() {
    group = "own"
    for (d in DIRS) {
        for (n in listOf("Dockerfile", "dockerfile", "Containerfile")) eq("dockerfile: $d$n", lang(d + n), "dockerfile")
        eq("caddy: ${d}Caddyfile", lang(d + "Caddyfile"), "caddy")
        eq("caddy: ${d}Caddyfile (nginx-looking head)", lang(d + "Caddyfile", SITE), "caddy")
    }
}

private fun keepCases() {
    group = "keep"
    val want = linkedMapOf(
        "/etc/nginx/nginx.conf" to "nginx", "/etc/nginx/sites-available/default" to "nginx", "/etc/nginx/sites-available/example.com" to "nginx",
        "/etc/nginx/sites-enabled/api.example.org" to "nginx", "/etc/nginx/conf.d/app.conf" to "nginx", "/etc/nginx/mime.types" to "nginx",
        "/etc/nginx/fastcgi_params" to "nginx", "/etc/nginx/snippets/ssl-params.inc" to "nginx", "/etc/nginx/Makefile" to "nginx",
        "/etc/nginx/smb.conf" to "nginx", "/etc/nginx/config" to "nginx",
        "/etc/nginx/Dockerfile.prod" to "dockerfile", "/etc/nginx/Caddyfile.local" to "caddy", "/etc/nginx/.env.production" to "env",
        "/etc/nginx/.babelrc" to "json", "/etc/nginx/app.json" to "json", "/etc/nginx/ssl/site.key" to "plain", "/etc/nginx/lua/x.lua" to "plain",
        "/home/u/.npmrc" to "ini", "/home/u/.pypirc" to "ini", "/home/u/proj/.flake8" to "ini", "/home/u/proj/.pylintrc" to "ini",
        "/etc/fail2ban/jail.local" to "ini", "/home/u/proj/.gitignore" to "plain", "/home/u/proj/.dockerignore" to "plain",
        "/srv/app/Dockerfile" to "dockerfile", "/srv/app/Containerfile" to "dockerfile", "/etc/caddy/Caddyfile" to "caddy",
        "/etc/systemd/system/web.service" to "ini", "/etc/ssh/sshd_config" to "ini", "/srv/app/docker-compose.yml" to "yaml",
        "/etc/apache2/sites-available/example.com" to "plain", "/srv/app/nginx/sites-enabled/app.example.com" to "plain")
    for ((p, w) in want) eq("$w: $p", lang(p), w)
    // the bind-mount site file keeps nginx when its text has nginx blocks (fix72)
    eq("nginx: /srv/app/nginx/sites-enabled/app.example.com (site text)", lang("/srv/app/nginx/sites-enabled/app.example.com", SITE), "nginx")
}

fun main() {
    iniCases(); ignoreCases(); ownCases(); keepCases()
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures.take(200)) println("FAIL $f")
    println("FIX73 TESTS: ${pass + fail} run, $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
