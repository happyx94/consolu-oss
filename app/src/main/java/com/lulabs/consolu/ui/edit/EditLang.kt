package com.lulabs.consolu.ui.edit

/*
 * Consolu 0.3 "Edit" (lane editor-host): which highlighter the editor page uses (bridge `init.lang`, EDITOR_CONTRACT §2)
 * and the language chip's label. Pure Kotlin, from the path and the first ≤ 4 KiB of text (shebang / nginx blocks).
 * Picking wrong only changes colours, never what is saved.
 */
object EditLang {
    /** [id] = one of the bridge's languages; [label] = the chip ("" = say "Plain text" in the UI's language). */
    class Lang(val id: String, val label: String) {
        override fun toString() = id
    }

    val NGINX = Lang("nginx", "nginx")
    val YAML = Lang("yaml", "YAML")
    val JSON = Lang("json", "JSON")
    val TOML = Lang("toml", "TOML")
    val SHELL = Lang("shell", "Shell")
    val DOCKERFILE = Lang("dockerfile", "Dockerfile")
    val INI = Lang("ini", "INI")
    val CADDY = Lang("caddy", "Caddyfile")
    val ENV = Lang("env", ".env")
    val XML = Lang("xml", "XML")
    val PYTHON = Lang("python", "Python")
    val JS = Lang("js", "JavaScript")
    val MARKDOWN = Lang("markdown", "Markdown")
    val PLAIN = Lang("plain", "")

    /** Every id the bridge accepts (§2). */
    val IDS = listOf("nginx", "yaml", "json", "toml", "shell", "dockerfile", "ini", "caddy", "env", "xml", "python", "js", "markdown", "plain")

    private val NGINX_DIR = Regex("^(/etc/nginx/|/usr/local/etc/nginx/|/opt/[^/]+/nginx/|/usr/local/nginx/conf/).*")
    private val YAML_EXT = setOf("yml", "yaml")
    private val JSON_EXT = setOf("json", "json5", "jsonc", "webmanifest", "har", "geojson", "tfstate")
    private val TOML_EXT = setOf("toml")
    private val SHELL_EXT = setOf("sh", "bash", "zsh", "ksh", "ash", "dash", "bats", "command")
    private val SHELL_NAMES = setOf(".bashrc", ".bash_profile", ".bash_login", ".bash_logout", ".bash_aliases", ".profile", ".zshrc",
        ".zprofile", ".zshenv", ".zlogin", ".zlogout", ".kshrc", ".mkshrc", "profile", "bashrc", "zshrc", "crontab", "rc.local",
        "pkgbuild", "apkbuild", ".xinitrc", ".xprofile")
    private val INI_EXT = setOf("ini", "cfg", "cnf", "conf", "service", "socket", "timer", "mount", "automount", "path", "target",
        "slice", "scope", "network", "netdev", "link", "desktop", "properties", "repo", "editorconfig", "gitconfig", "inf", "nmconnection",
        "container", "volume", "pod", "kube", "swap")
    private val INI_NAMES = setOf("sshd_config", "ssh_config", ".gitconfig", ".editorconfig", "my.cnf", "php.ini", "jail.local", "jail.conf",
        "smb.conf", "pip.conf", ".npmrc", ".pypirc", "setup.cfg", "tox.ini", "pytest.ini", "mypy.ini", ".flake8", ".pylintrc",
        "config", "logind.conf", "journald.conf", "resolved.conf", "timesyncd.conf", "sysctl.conf")
    private val XML_EXT = setOf("xml", "plist", "svg", "xsd", "xsl", "xslt", "html", "htm", "xhtml", "pom", "csproj", "props", "targets", "xaml", "rss", "atom", "wsdl")
    private val PY_EXT = setOf("py", "pyw", "pyi", "wsgi", "gyp")
    private val JS_EXT = setOf("js", "mjs", "cjs", "jsx", "ts", "mts", "cts", "tsx")
    private val MD_EXT = setOf("md", "markdown", "mdown", "mkd", "mdx")
    private val TEMPLATE_EXT = setOf("example", "sample", "default", "dist", "template", "tpl", "j2", "jinja", "in", "tmpl", "orig", "bak", "old", "new", "save", "disabled")

    // ---------------------------------------------------------------- 1.2.15 fix72 (C48-B): nginx site files by domain
    // Debian/Ubuntu name a site after its domain: /etc/nginx/sites-available/example.com, api.example.org, …; until 1.2.14
    // only conf / no extension / default / types / params / locations counted under the nginx dirs, so those (the files
    // edited most) got Plain text. Now any extension under the nginx dirs is nginx unless a file-name or extension rule
    // already picks a language (Dockerfile.*, .env.*, Caddyfile.*, .babelrc, json, yaml, js, … — 1.2.15 C48-B2: this rule
    // runs after them) or it is a known non-config file (keys, certs, lua, logs, htpasswd, css, php, …).
    private val NGINX_OLD_EXT = setOf("conf", "", "default", "types", "params", "locations")
    private val NOT_NGINX_EXT = setOf("lua", "txt", "log", "pem", "crt", "cer", "key", "csr", "der", "p12", "pfx", "csv", "list",
        "pid", "lock", "sock", "htpasswd", "htdigest", "gz", "zip", "tar", "tgz", "png", "jpg", "jpeg", "gif", "ico", "webp", "woff", "woff2",
        "ttf", "otf", "so", "hcl", "tf", "tfvars", "nomad",
        // 1.2.15 (C48-B2, rev-vc62 NIT-4): web content, scripts and data that sit under nginx dirs but aren't nginx config
        "css", "scss", "sass", "less", "php", "phtml", "njs", "htaccess", "dat", "mmdb", "db", "sqlite", "bin", "go", "rs", "rb",
        "pl", "pm",
        // 1.2.16 fix73 (rev-vc62b NIT-1): ignore lists stay Plain text under nginx dirs, as in 1.2.14
        "gitignore", "dockerignore")
    private val OTHER_LANG_EXT: Set<String> by lazy {
        YAML_EXT + JSON_EXT + TOML_EXT + SHELL_EXT + XML_EXT + PY_EXT + JS_EXT + MD_EXT + setOf("caddyfile", "caddy", "dockerfile", "env")
    }
    private val KNOWN_EXT: Set<String> by lazy { OTHER_LANG_EXT + (INI_EXT - "conf") + NOT_NGINX_EXT }
    /** 1.2.16 fix73: extensionless names with their own language, exempt from the no-extension nginx rule. */
    private val OWN_LANG_NAMES = setOf("dockerfile", "containerfile", "caddyfile")
    private val NGINX_ISH_DIR = Regex("/(nginx|sites-available|sites-enabled|conf\\.d|vhosts?\\.d|http\\.d)/")

    /** Under the nginx dirs: is a file with this extension nginx config? (see the block comment above) */
    internal fun nginxDirExt(ext: String): Boolean =
        ext in NGINX_OLD_EXT || (ext !in OTHER_LANG_EXT && ext !in NOT_NGINX_EXT && ext !in INI_EXT)

    fun of(path: String, head: String = ""): Lang {
        val name = path.substringAfterLast('/')
        val lower = name.lowercase()
        // "nginx.conf.default", "app.yml.example", "docker-compose.yml.bak": judge by the stem
        val last = lower.substringAfterLast('.', "")
        if (last in TEMPLATE_EXT && lower.length > last.length + 1 && lower.substring(0, lower.length - last.length - 1).let { it.contains('.') || it in SHELL_NAMES || it in INI_NAMES || it == "caddyfile" || it == "dockerfile" }) {
            val stem = path.substring(0, path.length - last.length - 1)
            return of(stem, head)
        }
        val ext = last
        // 1.2.15 (C48-B2, rev-vc62 SHOULD-2): only the 1.2.14 list runs before the name/extension rules here; the broader
        // nginx-dir rule (domain-named site files, .inc, .dpkg-dist …) runs below, once no name or extension rule matched,
        // so Dockerfile.prod / .env.production / Caddyfile.local / .babelrc under an nginx dir keep their own language.
        val nginxDir = NGINX_DIR.matches(path)
        // 1.2.16 fix73 (rev-vc62b NIT-2): an extensionless Dockerfile / Containerfile / Caddyfile under an nginx dir keeps its
        // own language (the name rules below), not the old no-extension nginx rule.
        if (lower == "nginx.conf" || ext == "nginx" || (nginxDir && ext in NGINX_OLD_EXT && lower !in OWN_LANG_NAMES))
            return NGINX
        if (lower == "caddyfile" || lower.startsWith("caddyfile.") || ext == "caddyfile" || ext == "caddy") return CADDY
        if (lower == "dockerfile" || lower == "containerfile" || lower.startsWith("dockerfile.") || lower.startsWith("containerfile.") || ext == "dockerfile")
            return DOCKERFILE
        if (lower == ".env" || lower.startsWith(".env.") || ext == "env" || lower == "environment" || lower.endsWith(".env.local")) return ENV
        if (ext in YAML_EXT) return YAML
        if (ext in JSON_EXT || lower == ".babelrc" || lower == ".eslintrc" || lower == "composer.lock" || lower == ".prettierrc") return JSON
        if (ext in TOML_EXT || lower == "cargo.lock" || lower == "pipfile" || lower == "poetry.lock" || lower == "uv.lock") return TOML
        if (ext in MD_EXT || lower == "readme") return MARKDOWN
        if (ext in PY_EXT) return PYTHON
        if (ext in JS_EXT) return JS
        if (ext in XML_EXT) return XML
        if (ext in SHELL_EXT || lower in SHELL_NAMES) return SHELL
        shebang(head)?.let { return it }
        // 1.2.16 fix73 (rev-vc62b NIT-1): .npmrc, .pypirc, .flake8, .pylintrc, jail.local … (INI_NAMES) stay INI there
        if (nginxDir && nginxDirExt(ext) && lower !in INI_NAMES) return NGINX
        if (ext == "conf" && looksNginx(head)) return NGINX
        // 1.2.15 fix72: a site file named after its domain outside the standard dirs (a Docker bind mount such as
        // ./nginx/sites-enabled/app.example.com) — only in an nginx-ish dir and only when the text has nginx blocks.
        if (ext !in KNOWN_EXT && lower !in INI_NAMES && NGINX_ISH_DIR.containsMatchIn(path) && looksNginx(head)) return NGINX
        if (lower in INI_NAMES || ext in INI_EXT) return INI
        if (path.startsWith("/etc/systemd/") || path.contains("/systemd/system/") || path.contains("/systemd/user/")) return INI
        if (path.startsWith("/etc/profile.d/") || path.startsWith("/etc/cron.")) return SHELL
        return PLAIN
    }

    private fun shebang(head: String): Lang? {
        if (!head.startsWith("#!")) return null
        val line = head.substringBefore('\n').lowercase()
        return when {
            line.contains("python") -> PYTHON
            line.contains("node") || line.contains("deno") || line.contains("bun") -> JS
            line.contains("sh") -> SHELL // sh bash zsh dash ksh ash
            else -> null
        }
    }

    private val NGINX_HINT = Regex("(^|\\n)\\s*(server|http|events|upstream|location\\s+[^\\n]*)\\s*\\{")
    private fun looksNginx(head: String): Boolean = NGINX_HINT.containsMatchIn(head)
}

/** The file's indent unit for the Tab key (bridge `init.tabSize` / `insertSpaces`). Pure; looks at ≤ 2000 lines. */
object EditIndent {
    class Indent(val tabSize: Int, val insertSpaces: Boolean) {
        val text: String get() = if (insertSpaces) " ".repeat(tabSize) else "\t"
    }

    fun detect(text: String, lang: EditLang.Lang, name: String): Indent {
        val lower = name.lowercase()
        if (lower == "makefile" || lower == "gnumakefile" || lower.endsWith(".mk")) return Indent(4, false)
        var tabs = 0; var spaces = 0
        val widths = IntArray(9)
        var prev = 0
        var lines = 0
        var i = 0
        while (i < text.length && lines < 2000) {
            val end = text.indexOf('\n', i).let { if (it < 0) text.length else it }
            if (end > i) {
                val c = text[i]
                if (c == '\t') tabs++
                else if (c == ' ') {
                    var n = 0
                    while (i + n < end && text[i + n] == ' ') n++
                    if (i + n < end) { // not a blank line
                        spaces++
                        val d = Math.abs(n - prev)
                        if (d in 2..8) widths[d]++
                        prev = n
                    }
                } else prev = 0
            }
            lines++
            i = end + 1
        }
        val yamlish = lang === EditLang.YAML || lang === EditLang.JSON || lang === EditLang.TOML || lang === EditLang.MARKDOWN
        if (tabs > spaces && !yamlish) return Indent(4, false)
        val best = (2..8).maxByOrNull { widths[it] }?.takeIf { widths[it] > 0 }
        val size = best ?: if (yamlish || lang === EditLang.XML) 2 else 4
        return Indent(size, true)
    }
}
