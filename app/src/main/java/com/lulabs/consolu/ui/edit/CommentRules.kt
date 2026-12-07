package com.lulabs.consolu.ui.edit

/**
 * 1.2.19 C53-B (scope h, NEXT_POST_1.0 config editing): the line-comment token for "Comment / uncomment lines" (editor
 * menu, edit mode). Commenting a directive out (and back in) is the most common config edit, and the hardest to type on a
 * phone keyboard line by line. "#" for nginx / sshd / systemd units / compose + YAML / TOML / Caddyfile / shell / .conf …,
 * ";" for .ini, none (no menu entry) for JSON and anything unknown — a wrong marker would break the file, so unknown
 * types get nothing. The edit itself runs in the editor bundle (editor-src/src/comment.js: one undo step, refused while
 * read-only). Pure (no android.*); pinned by tools/fix81_test.sh.
 *
 * 1.2.19 C53-B2 (rev-vc66 SHOULD-1 / NIT-4): the token now looks at the whole path, not only the name. PHP's INI parser
 * (php.ini and php-fpm's php-fpm.conf + pool files, e.g. /etc/php/8.3/fpm/pool.d/www.conf) has not accepted "#" comments
 * since PHP 7.0, so those get ";" (Asterisk's *.conf too — "#" starts its #include / #exec directives there). sudoers
 * files never get an item ("#include" / "#includedir" are directives and a broken sudoers locks sudo). Site files in a
 * sites-available / sites-enabled folder (nginx's default, example.com …; JSON etc. still excluded first) get "#". Pinned by tools/fix82_test.sh.
 *
 * 1.2.19 C53-B3 (rev-vc66b SHOULD-1 / NIT-1): the php-fpm*.conf name rule skips files under an nginx / httpd / apache2 /
 * apache / lighttpd folder (Fedora/RHEL nginx's conf.d/php-fpm.conf is nginx syntax → "#"); pool.d, php-fpm.d and the
 * sites-* folders count only as the file's own folder; Asterisk only in an "asterisk" folder or below etc/asterisk; the
 * file name is read after "\" → "/" too; the sites-* rule takes only extensionless / host-name-like files. Pinned by fix82
 * group commentrules-b3.
 *
 * 1.2.20 C54-B (rev-vc66c NIT-1 / NIT-2): (1) Debian / RPM package leftovers (default.dpkg-dist, nginx.conf.rpmnew …) are
 * backup copies of their base name; site-file names may end in a-z / 0-9 / "-" (xn--… punycode, digit tails), ".zip" is a
 * TLD there, and a ".md" / ".rs" host name in sites-* gets "#" when its text reads as nginx / Apache. (2) The php-fpm*.conf
 * name rule asks the NEAREST telling folder (a php / fpm folder below an nginx one wins: /srv/nginx/php/php-fpm.conf → ";"),
 * and Asterisk's own file names (sip.conf, extensions.conf …) count under any "asterisk" folder (bind mounts). (3) For a
 * .conf the file's own TEXT, when it is unmistakable, decides before the folder guess: nginx / Apache blocks → "#";
 * an INI-style file ([section], no braces) with php-fpm keys, Asterisk dialplan / peer lines, or ";" comments and no "#"
 * comments → ";". Unclear text (or none) leaves the path verdict. Text never changes sudoers, JSON, .ini, php.ini or the
 * well-known names (nginx.conf …). Pure (no android.*); pinned by tools/fix83_test.sh.
 */
object CommentRules {
    private val HASH_EXT = setOf(
        "conf", "cnf", "cfg", "yml", "yaml", "toml", "sh", "bash", "zsh", "py", "rb", "pl", "service", "socket", "timer",
        "mount", "automount", "target", "path", "slice", "network", "netdev", "link", "env", "properties", "tf", "hcl",
        "rules", "list", "caddy", "dockerfile", "gitignore", "dockerignore", "htaccess", "nft",
    )
    private val HASH_NAME = setOf(
        "caddyfile", "dockerfile", "makefile", "sshd_config", "ssh_config", "config", "hosts", "fstab", "crontab", "exports",
        "authorized_keys", "environment", "nginx.conf", "resolv.conf", "sources.list", ".bashrc", ".profile", ".bash_profile",
        ".zshrc", ".env", ".gitignore", ".dockerignore", ".htaccess", "procfile", "vagrantfile", "gemfile",
    )
    private val SEMI_EXT = setOf("ini")
    private val NONE_EXT = setOf("json", "jsonc", "json5", "js", "ts", "css", "html", "xml", "md", "kt", "java", "c", "h", "go", "rs")

    /**
     * The token for [path] (a full remote path or just a file name), or null when the type has no safe line comment here.
     * [content] = the file's text as opened (optional; C54-B: read only for .conf files and sites-* host names, see KDoc).
     */
    fun token(path: String, content: String? = null): String? {
        val n = path.replace('\\', '/').substringAfterLast('/').trim().lowercase() // C53-B3 (NIT-1): "\" too, like dirs
        if (n.isEmpty()) return null
        val ext = if (n.startsWith(".") && n.indexOf('.', 1) < 0) "" else n.substringAfterLast('.', "")
        // a backup / sample copy (nginx.conf.bak, sshd_config.orig, app.ini.example, default.dpkg-dist) keeps its real type's token
        val base = if (ext in BACKUP_EXT) n.substringBeforeLast('.') else n
        val e = if (base == n) ext else (if (base.startsWith(".") && base.indexOf('.', 1) < 0) "" else base.substringAfterLast('.', ""))
        val dirs = path.trim().lowercase().replace('\\', '/').split('/').dropLast(1).filter { it.isNotEmpty() }
        if (isSudoers(base, dirs)) return null // C53-B2: never (directives start with "#")
        // C54-B (NIT-1): example.md / example.rs in sites-* are host names when the text is a web server's
        if (e in NONE_EXT) return if (e in SITE_TLD_LIKE && inSitesDir(dirs) && ConfSniff.of(content) == ConfSniff.Kind.WEB) "#" else null
        if (e in SEMI_EXT) return ";"
        if (base == "php.ini" || base.startsWith("php.ini-")) return ";"
        // C54-B (NIT-2): a .conf whose text is unmistakable decides first (never for the well-known names)
        if (e == "conf" && base !in HASH_NAME) when (ConfSniff.of(content)) {
            ConfSniff.Kind.WEB -> return "#"
            ConfSniff.Kind.SEMI -> return ";"
            ConfSniff.Kind.UNSURE -> {}
        }
        return when {
            isPhpIni(base, e, dirs) -> ";" // C53-B2 (SHOULD-1): PHP's INI parser rejects "#"
            e == "conf" && isAsterisk(base, dirs) -> ";" // C53-B2: "#" is Asterisk's #include / #exec
            base in HASH_NAME || e in HASH_EXT -> "#"
            isSiteFile(e, dirs) -> "#" // C53-B2 (NIT-4): nginx / Apache site files (default, example.com …)
            else -> null
        }
    }

    /** sudoers, sudoers.dist, anything in a sudoers.d folder. */
    private fun isSudoers(base: String, dirs: List<String>): Boolean =
        base == "sudoers" || base.startsWith("sudoers.") || "sudoers.d" in dirs

    /**
     * php.ini (and php.ini-production / -development), php-fpm.conf (php-fpm7.4.conf …), and every .conf in a php-fpm.d
     * or pool.d folder or under a …/php…/…/fpm/ path (Debian /etc/php/8.3/fpm/…, Alpine /etc/php82/php-fpm.d/…).
     */
    private fun isPhpIni(base: String, e: String, dirs: List<String>): Boolean {
        if (base == "php.ini" || base.startsWith("php.ini-")) return true
        if (e != "conf") return false
        // C53-B3 (rev-vc66b SHOULD-1): the name rule never fires inside a web server's folder — Fedora/RHEL nginx ships
        // /etc/nginx/conf.d/php-fpm.conf (an nginx `upstream php-fpm { … }` block, "#" comments), httpd ships conf.d/php-fpm.conf.
        // C54-B (rev-vc66c NIT-2): the NEAREST telling folder decides — a php / fpm folder below a web server's folder is
        // php-fpm's (a compose project's /srv/nginx/php/php-fpm.conf), a web server's folder nearer than any php one isn't.
        if ((base.startsWith("php-fpm") || base.startsWith("php5-fpm") || base.startsWith("php7-fpm")) &&
            nearestIsPhp(dirs)) return true
        // C53-B3 (NIT-1): pool.d / php-fpm.d only as the file's own folder (where php-fpm's include= globs read them)
        if (dirs.lastOrNull().let { it == "php-fpm.d" || it == "pool.d" }) return true
        val php = dirs.indexOfFirst { it == "php" || it.startsWith("php") && it.drop(3).all { ch -> ch.isDigit() || ch == '.' } }
        return php >= 0 && dirs.drop(php + 1).any { it == "fpm" || it == "php-fpm" }
    }

    /**
     * C53-B3 (NIT-1): Asterisk config = a .conf whose own folder is "asterisk" (/etc/asterisk/sip.conf, a container's
     * /srv/asterisk/sip.conf), or anything below an Asterisk config root, i.e. an "asterisk" folder directly under an "etc"
     * folder (/etc/asterisk/…, /usr/local/etc/asterisk/…): real installs nest #include'd files in subfolders there
     * (/etc/asterisk/pjsip.d/trunk.conf, FreePBX-style custom folders), and those are Asterisk syntax too. Any other ancestor
     * named asterisk (/srv/asterisk/docker/nginx.conf) no longer counts.
     */
    private fun isAsterisk(base: String, dirs: List<String>): Boolean =
        dirs.lastOrNull() == "asterisk" || dirs.indices.any { i -> dirs[i] == "asterisk" && i > 0 && dirs[i - 1] == "etc" } ||
            // C54-B (rev-vc66c NIT-2): Asterisk's own file names anywhere under an "asterisk" folder (a bind-mounted
            // /home/u/asterisk/config/sip.conf); other names there keep their own type (…/asterisk/docker/nginx.conf → "#")
            // 1.2.21 C55-B (rev-vc67 NIT-1): …but not when a web server's folder is nearer than the asterisk one
            // (/srv/asterisk/docker/nginx/http.conf is nginx's http.conf)
            ("asterisk" in dirs && isAsteriskName(base) && !webNearerThanAsterisk(dirs))

    /** C55-B: walking up from the file's folder, a web-server folder comes before any "asterisk" folder. */
    private fun webNearerThanAsterisk(dirs: List<String>): Boolean {
        for (d in dirs.asReversed()) {
            if (d in WEB_SERVER_DIRS) return true
            if (d == "asterisk") return false
        }
        return false
    }

    private fun isAsteriskName(base: String): Boolean {
        val b = base.removeSuffix(".conf")
        return b in ASTERISK_NAMES || ASTERISK_PREFIX.any { b.startsWith(it) }
    }

    /** C54-B: walking up from the file's folder, a php-ish folder comes before any web-server folder (or there is neither). */
    private fun nearestIsPhp(dirs: List<String>): Boolean {
        for (d in dirs.asReversed()) {
            if (d in WEB_SERVER_DIRS) return false
            if (d == "fpm" || d == "php-fpm" || d == "php-fpm.d" || d == "pool.d" || isPhpDir(d)) return true
        }
        return true
    }

    private fun isPhpDir(d: String): Boolean = d == "php" || d.startsWith("php") && d.drop(3).all { ch -> ch.isDigit() || ch == '.' }

    private fun inSitesDir(dirs: List<String>): Boolean = dirs.lastOrNull().let { it == "sites-available" || it == "sites-enabled" }

    /**
     * C53-B3 (NIT-1): a site file in its own sites-available / sites-enabled folder with no extension (default) or a host-name
     * tail (example.com, default.bak → base default) — never a type that is excluded or obviously not nginx (JSON & co. are
     * excluded earlier; .yaml/.yml/.toml/.ini and SITE_NOT_EXT never reach "#" through this rule).
     */
    private fun isSiteFile(e: String, dirs: List<String>): Boolean {
        if (!inSitesDir(dirs)) return false
        if (e.isEmpty()) return true
        if (e in NONE_EXT || e in SITE_NOT_EXT) return false
        // C54-B (rev-vc66c NIT-1): a DNS label tail — a-z, 0-9 and inner "-" (example.xn--p1ai, shop-2.example.co); an
        // all-digit tail only as a 4-digit year (site.2024) so the rev-vc66c pin "x.123 → none" holds
        if (e.all { it in '0'..'9' }) return e.length == 4
        return e.length in 2..63 && e.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } && !e.startsWith("-") && !e.endsWith("-")
    }

    private val WEB_SERVER_DIRS = setOf("nginx", "httpd", "apache2", "apache", "lighttpd")
    private val SITE_NOT_EXT = setOf(
        "yaml", "yml", "toml", "ini", "lua", "sql", "txt", "log", "csv", "php", "pem", "crt", "key", "csr", "tmpl", "tpl", "j2",
        "erb", "sock", "pid", "swp", "jsonl", "lock", "gz", "tar", "png", "jpg", "svg", "ico", // C54-B: "zip" is a TLD
    )

    private val BACKUP_EXT = setOf("bak", "orig", "old", "example", "sample", "dist", "default", "save", "disabled",
        // C54-B (rev-vc66c NIT-1): what dpkg / ucf / rpm leave next to a changed conffile
        "dpkg-dist", "dpkg-old", "dpkg-new", "dpkg-bak", "ucf-dist", "ucf-old", "ucf-new", "rpmnew", "rpmsave", "rpmorig")
    /** C54-B: NONE_EXT names that are also TLDs (only for sites-* files whose text is a web server's). */
    private val SITE_TLD_LIKE = setOf("md", "rs")
    private val ASTERISK_NAMES = setOf("asterisk", "sip", "pjsip", "extensions", "iax", "voicemail", "manager", "modules", "rtp",
        "features", "queues", "musiconhold", "confbridge", "logger", "cdr", "cel", "indications", "sip_notify", "ari", "http",
        "meetme", "agents", "chan_dahdi", "dahdi-channels", "res_odbc", "cdr_custom", "followme", "ccss", "udptl", "stasis")
    private val ASTERISK_PREFIX = listOf("pjsip_", "pjsip.", "sip_", "extensions_", "iax_", "voicemail_")
}
