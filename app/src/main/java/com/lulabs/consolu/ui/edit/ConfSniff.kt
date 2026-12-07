package com.lulabs.consolu.ui.edit

/**
 * 1.2.20 C54-B (rev-vc66c NIT-2): what a ".conf" file's own text says about its comment marker, for CommentRules. The folder
 * guess is wrong for a php-fpm.conf inside a compose project's nginx folder or an Asterisk sip.conf bind-mounted elsewhere;
 * the text isn't. Only UNMISTAKABLE shapes count, so the text can only overrule the folder where the folder can be wrong:
 *  - WEB  (→ "#"): nginx blocks (a line ending in "{", a line starting with "}", a directive ending in ";") or Apache
 *    sections (<Directory …> … </Directory>), or (1.2.21) ≥ 2 ";"-ended lines with no "=" / "=>" (a brace-less nginx
 *    snippet), and no "[section]" line at all;
 *  - SEMI (→ ";"): an INI-style file ("[section]" lines, no line ending in "{", no TOML "[[…]]" table) that also has
 *    php-fpm keys (pm = dynamic, pm.max_children, php_admin_value[…], listen.owner …, or [global] with include= / two of
 *    pid / error_log / daemonize …), or Asterisk lines (exten =>, same =>, type = friend / endpoint / aor …, #include),
 *    or ";" comment lines and not one "#" comment line (wherever ";" comments already parse, ";" is right);
 *  - UNSURE otherwise (no text, a short or mixed file) → the path rules decide, as in 1.2.19.
 * Reads at most the first [MAX_LINES] lines / [MAX_CHARS] chars. Case-sensitive keys (php-fpm and Asterisk keys are lower
 * case; systemd's are not). Pure (no android.*); pinned by tools/fix83_test.sh.
 */
object ConfSniff {
    enum class Kind { WEB, SEMI, UNSURE }

    const val MAX_LINES = 2000
    const val MAX_CHARS = 65536

    private val SECTION = Regex("^\\[[^\\[\\]]+\\]$")
    private val TOML_TABLE = Regex("^\\[\\[[^\\]]+\\]\\]$")
    private val FPM_KEY = Regex(
        "^(pm\\s*=\\s*(static|dynamic|ondemand)\\b|pm\\.[a-z_]+\\s*=|php_(admin_)?(value|flag)\\[[^\\]]+\\]\\s*=|" +
            "listen\\.(owner|group|mode|backlog|allowed_clients|acl_users|acl_groups)\\s*=|request_(terminate_timeout|slowlog_timeout)\\s*=|" +
            "catch_workers_output\\s*=|clear_env\\s*=|security\\.limit_extensions\\s*=|process\\.(max|priority|dumpable)\\s*=)"
    )
    private val FPM_GLOBAL_KEY = Regex("^(pid|error_log|daemonize|log_level|emergency_restart_threshold|emergency_restart_interval|process_control_timeout|events\\.mechanism)\\s*=\\s*[^\"'\\s]")
    private val FPM_INCLUDE = Regex("^include\\s*=\\s*[^\"'\\s]")
    private val AST_KEY = Regex(
        "^((exten|same|include|switch|ignorepat)\\s*=>|type\\s*=\\s*(friend|peer|user|endpoint|aor|auth|transport|registration|identify)\\b|" +
            "#(include|tryinclude|exec)\\s)"
    )
    private val APACHE_OPEN = Regex("^<[A-Za-z][A-Za-z0-9_]*(\\s[^>]*)?>$")
    private val APACHE_CLOSE = Regex("^</[A-Za-z][A-Za-z0-9_]*>$")

    fun of(content: String?): Kind {
        if (content.isNullOrEmpty()) return Kind.UNSURE
        val text = if (content.length > MAX_CHARS) content.substring(0, MAX_CHARS) else content
        var sections = 0; var toml = 0; var braceOpen = 0; var braceClose = 0; var semiEnd = 0; var semiNoEq = 0
        var apacheOpen = 0; var apacheClose = 0; var fpm = 0; var fpmGlobalKeys = 0; var fpmInclude = 0; var globalSection = false
        var ast = 0; var semiComments = 0; var hashComments = 0
        var lines = 0
        for (raw in text.lineSequence()) {
            if (++lines > MAX_LINES) break
            val l = raw.trim()
            if (l.isEmpty()) continue
            if (l.startsWith(";")) { semiComments++; continue }
            if (l.startsWith("#")) {
                if (AST_KEY.containsMatchIn(l)) ast++ else hashComments++
                continue
            }
            when {
                TOML_TABLE.matches(l) -> toml++
                SECTION.matches(l) -> { sections++; if (l == "[global]") globalSection = true }
            }
            if (l.endsWith("{")) braceOpen++
            if (l.startsWith("}")) braceClose++
            if (l.endsWith(";")) { semiEnd++; if ('=' !in l) semiNoEq++ } // C55-B: "=" covers "=>" too
            if (APACHE_OPEN.matches(l)) apacheOpen++
            if (APACHE_CLOSE.matches(l)) apacheClose++
            if (FPM_KEY.containsMatchIn(l)) fpm++
            if (FPM_GLOBAL_KEY.containsMatchIn(l)) fpmGlobalKeys++
            if (FPM_INCLUDE.containsMatchIn(l)) fpmInclude++
            if (AST_KEY.containsMatchIn(l)) ast++
        }
        if (sections == 0 && toml == 0) {
            if (braceOpen >= 1 && braceClose >= 1 && semiEnd >= 1) return Kind.WEB
            if (braceOpen == 0 && apacheOpen >= 1 && apacheClose >= 1) return Kind.WEB
            // 1.2.21 C55-B (rev-vc67 NIT-1): a brace-less nginx snippet (fastcgi_pass …; include fastcgi_params;) — two or
            // more ";"-ended directive lines with no "=" / "=>" (INI / php-fpm / Asterisk lines all have one)
            if (braceOpen == 0 && semiNoEq >= 2) return Kind.WEB
            return Kind.UNSURE
        }
        if (braceOpen > 0 || toml > 0) return Kind.UNSURE
        val fpmFile = fpm >= 1 || (globalSection && (fpmInclude >= 1 || fpmGlobalKeys >= 2))
        if (fpmFile || ast >= 1) return Kind.SEMI
        if (semiComments >= 1 && hashComments == 0) return Kind.SEMI
        return Kind.UNSURE
    }
}
