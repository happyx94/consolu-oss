package com.lulabs.consolu.core.edit

/*
 * Consolu core/edit — config checkers (D-8, D-9). Pure JVM.
 *
 * pick(): the D-9 table, LOCAL (in-editor JSON/YAML/TOML parse) first, then at most one server check.
 * render(): {file} {temp} {dir} → quoted with [quote]; nothing else of the template changes.
 * wrap(): `sh -c '<script>'` or `sudo -n sh -c '<script>'` so the login shell (bash, zsh, fish, …) only has to parse
 * one quoted word.
 *
 * Quoting ([quote]) must mean the same in POSIX sh AND fish (sshd hands the command to the login shell's `-c`):
 *   - POSIX single quotes keep everything literal, but fish treats \\ and \' as escapes inside single quotes;
 *   - so ' and \ are written OUTSIDE the quotes, backslash-escaped: ' → '\''  and  \ → '\\'  — identical meaning in
 *     sh/bash/dash/zsh/ksh/fish. `$`, backticks, `"`, spaces, newlines and 中文 stay inside the single quotes.
 *   - csh/tcsh reject a newline inside quotes: commands built here never contain one (scripts are one line; a path
 *     with a newline is refused by [render] with IllegalArgumentException).
 *   - csh/tcsh expand `!` history events even inside single quotes, so `!` is also written outside them: ! → '\!'
 *     (`\!` is a literal ! in sh/bash/dash/zsh/ksh/fish too; sec-0.3 NIT-1, measured by the reviewer on 8 shells ×
 *     2 locales: 2,704 runs, 0 injections; emoji under tcsh+UTF-8 still fails closed, a tcsh limitation).
 * Paths are absolute, so they never start with "-"; a relative one that does is prefixed with "./".
 */

enum class CheckMode { LOCAL, PRE_SAVE_TEMP, POST_SAVE }

enum class LocalFormat { JSON, YAML, TOML }

class ReloadSpec(val id: String, val label: String, val command: String /* template, may use {file} {dir} */) {
    override fun toString() = "ReloadSpec($id)"
}

class ValidatorSpec(
    val id: String,
    val label: String,
    val mode: CheckMode,
    val local: LocalFormat?,
    val probe: String?,
    val command: String, /* template: {file} {temp} {dir} */
    val reload: ReloadSpec?,
) {
    /** Added: the tool name for "No <tool> on this server — saved without a check" (e.g. "nginx", "sshd"). */
    val tool: String get() = when (id) {
        "sshd-dropin" -> "sshd"; "compose" -> "docker compose"; "systemd" -> "systemd-analyze"
        "json", "yaml", "toml" -> id.uppercase(); else -> id
    }
    /**
     * Added: the tool reads root-only files even for a user-owned config (sshd -t loads the host keys; nginx -t opens its
     * logs, pid and certs), so the check runs with `sudo -n` whenever sudo works — measured on the test bed: without sudo
     * `sshd -t -f` exits 1 ("no hostkeys available") and `nginx -t` exits 1 (permission denied) on VALID configs.
     */
    val prefersSudo: Boolean get() = id == "nginx" || id == "sshd" || id == "sshd-dropin"
    override fun toString() = "ValidatorSpec($id, $mode)"
}

object Validators {
    const val DEFAULT_TIMEOUT_MS = 20_000L
    /** D-8: captured output per stream. */
    const val OUTPUT_CAP = 64 * 1024

    /** Exit status of the combined probe+check script when the probe fails (tool missing). */
    const val EXIT_NOT_AVAILABLE = 120
    const val MARK_NOT_AVAILABLE = "consolu-check: not-available"

    /** Prepended to every check/reload script: sbin dirs that non-root PATHs often lack (nginx, sshd live there). */
    const val PATH_PREFIX = "PATH=\"\$PATH:/usr/local/sbin:/usr/sbin:/sbin\"; export PATH; "

    private val SYSTEMCTL_RELOAD_SSH = ReloadSpec("sshd", "Reload sshd", "systemctl reload ssh || systemctl reload sshd")

    val NGINX = ValidatorSpec("nginx", "nginx -t", CheckMode.POST_SAVE, null, "command -v nginx", "nginx -t",
        ReloadSpec("nginx", "Reload nginx", "if command -v systemctl >/dev/null 2>&1; then systemctl reload nginx; else nginx -s reload; fi"))
    val SSHD = ValidatorSpec("sshd", "sshd -t", CheckMode.PRE_SAVE_TEMP, null, "command -v sshd || test -x /usr/sbin/sshd",
        "sshd -t -f {temp}", SYSTEMCTL_RELOAD_SSH)
    val SSHD_DROPIN = ValidatorSpec("sshd-dropin", "sshd -t", CheckMode.POST_SAVE, null, "command -v sshd || test -x /usr/sbin/sshd",
        "sshd -t", SYSTEMCTL_RELOAD_SSH)
    val CADDY = ValidatorSpec("caddy", "caddy validate", CheckMode.PRE_SAVE_TEMP, null, "command -v caddy",
        "caddy validate --config {temp} --adapter caddyfile", ReloadSpec("caddy", "Reload Caddy", "systemctl reload caddy"))
    val COMPOSE = ValidatorSpec("compose", "docker compose config", CheckMode.PRE_SAVE_TEMP, null,
        "docker compose version || docker-compose version",
        "docker compose -f {temp} --project-directory {dir} config -q", ReloadSpec("compose", "Apply", "docker compose -f {file} up -d"))
    val SYSTEMD = ValidatorSpec("systemd", "systemd-analyze verify", CheckMode.POST_SAVE, null, "command -v systemd-analyze",
        "systemd-analyze verify {file}", ReloadSpec("systemd", "Reload systemd", "systemctl daemon-reload"))
    val JSON = ValidatorSpec("json", "JSON", CheckMode.LOCAL, LocalFormat.JSON, null, "", null)
    val YAML = ValidatorSpec("yaml", "YAML", CheckMode.LOCAL, LocalFormat.YAML, null, "", null)
    val TOML = ValidatorSpec("toml", "TOML", CheckMode.LOCAL, LocalFormat.TOML, null, "", null)

    /** Every spec by id (added). */
    val ALL: List<ValidatorSpec> = listOf(NGINX, SSHD, SSHD_DROPIN, CADDY, COMPOSE, SYSTEMD, JSON, YAML, TOML)
    fun byId(id: String): ValidatorSpec? = ALL.firstOrNull { it.id == id }

    private val COMPOSE_NAME = Regex("(docker-)?compose(\\.[\\w-]+)?\\.ya?ml")
    private val SYSTEMD_EXT = setOf("service", "socket", "timer", "mount", "path", "target")
    private val OPT_NGINX = Regex("^/opt/[^/]+/nginx/.*")

    /** LOCAL first, then the server check (at most one). [head] (first ≤ 4 KiB of text) is not needed by the D-9 table. */
    fun pick(path: String, head: String): List<ValidatorSpec> {
        val name = path.substringAfterLast('/')
        val ext = name.substringAfterLast('.', "").lowercase()
        val out = ArrayList<ValidatorSpec>(2)
        // LOCAL
        when {
            ext == "json" -> out.add(JSON)
            ext == "yml" || ext == "yaml" -> out.add(YAML)
            ext == "toml" -> out.add(TOML)
        }
        // server check (first match wins, table order with the more specific sshd rows first)
        val server = when {
            name == "sshd_config" -> SSHD
            path.startsWith("/etc/ssh/sshd_config.d/") -> SSHD_DROPIN
            path.startsWith("/etc/nginx/") || path.startsWith("/usr/local/etc/nginx/") || OPT_NGINX.matches(path) || name == "nginx.conf" -> NGINX
            name == "Caddyfile" || name.endsWith(".caddyfile") -> CADDY
            COMPOSE_NAME.matches(name) -> COMPOSE
            ext in SYSTEMD_EXT && isUnderSystemdDir(path) -> SYSTEMD
            else -> null
        }
        if (server != null) out.add(server)
        return out
    }

    /** pick() over the opened path and its real path (a link into /etc/nginx counts), real path first (added). */
    fun pickFor(opened: Opened): List<ValidatorSpec> {
        val head = (opened.text ?: "").let { if (it.length > 4096) it.substring(0, 4096) else it }
        val a = pick(opened.realPath, head)
        if (!opened.isLink) return a
        val b = pick(opened.path, head)
        val out = ArrayList<ValidatorSpec>(a)
        for (s in b) if (out.none { it.id == s.id } && (s.mode == CheckMode.LOCAL || out.none { it.mode != CheckMode.LOCAL })) out.add(s)
        return out.sortedBy { if (it.mode == CheckMode.LOCAL) 0 else 1 }
    }

    private fun isUnderSystemdDir(path: String): Boolean {
        val parts = path.split('/')
        return parts.dropLast(1).any { it == "systemd" }
    }

    /** D-9 needsRoot: the save goes through the root channel, or the file's owner isn't the login user. */
    fun needsRoot(opened: Opened): Boolean = opened.viaRoot || !opened.ownerIsLoginUser

    /**
     * Added: SaveOptions.sudoForChecks for these [checks] — needsRoot, or a picked server check [ValidatorSpec.prefersSudo].
     * When sudo then needs a password, SaveEngine reports the check as NOT_AVAILABLE with a plain sentence (never a block).
     */
    fun checksNeedSudo(opened: Opened, checks: List<ValidatorSpec>): Boolean =
        needsRoot(opened) || checks.any { it.mode != CheckMode.LOCAL && it.prefersSudo }

    /** POSIX- and fish-safe single word (see the file header). */
    fun quote(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('\'')
        for (c in s) when (c) {
            '\'' -> sb.append("'\\''")
            '\\' -> sb.append("'\\\\'")
            '!' -> sb.append("'\\!'") // secfix03 (sec-0.3 NIT-1): csh/tcsh history expansion works inside single quotes
            else -> sb.append(c)
        }
        sb.append('\'')
        return sb.toString()
    }

    /** POSIX-quoted substitution of {file} {temp} {dir} ([temp] null ⇒ {temp} must not appear). */
    fun render(template: String, file: String, temp: String?, dir: String): String {
        fun q(p: String): String {
            require(p.indexOf('\n') < 0 && p.indexOf('\r') < 0) { "path has a line break" }
            require(p.indexOf('\u0000') < 0) { "path has a NUL" }
            require(p.none { it in '\uDC80'..'\uDCFF' }) { "path has bytes that aren't UTF-8" }
            return quote(if (p.startsWith("-")) "./$p" else p)
        }
        val sb = StringBuilder(template.length + 64)
        var i = 0
        while (i < template.length) {
            if (template[i] == '{') {
                when {
                    template.startsWith("{file}", i) -> { sb.append(q(file)); i += 6; continue }
                    template.startsWith("{dir}", i) -> { sb.append(q(dir)); i += 5; continue }
                    template.startsWith("{temp}", i) -> { requireNotNull(temp) { "{temp} without a temp file" }; sb.append(q(temp)); i += 6; continue }
                }
            }
            sb.append(template[i]); i++
        }
        return sb.toString()
    }

    /** D-8: `sh -c '<script>'` / `sudo -n sh -c '<script>'`. */
    fun wrap(script: String, sudo: Boolean): String {
        require(script.indexOf('\n') < 0 && script.indexOf('\r') < 0) { "scripts are one line (csh can't take a quoted newline)" }
        return (if (sudo) "sudo -n sh -c " else "sh -c ") + quote(script)
    }

    /**
     * The one script SaveEngine runs for a check (added): PATH with sbin, the probe (exit [EXIT_NOT_AVAILABLE] +
     * [MARK_NOT_AVAILABLE] on stderr when it fails), then the rendered command. Returns the unwrapped script.
     */
    fun checkScript(spec: ValidatorSpec, command: String, file: String, temp: String?, dir: String): String {
        val cmd = render(command, file, temp, dir)
        val probe = spec.probe
        val p = if (probe.isNullOrBlank()) "" else
            "if ! { $probe; } >/dev/null 2>&1; then echo '$MARK_NOT_AVAILABLE' >&2; exit $EXIT_NOT_AVAILABLE; fi; "
        return PATH_PREFIX + p + cmd
    }

    /** The reload script (added): PATH with sbin + the rendered command. */
    fun reloadScript(spec: ReloadSpec, file: String, dir: String): String = PATH_PREFIX + render(spec.command, file, null, dir)

    /**
     * secfix03 (RC14-E04): the command(s) Review shows for a check / reload template — plain, true, and runnable as
     * shown, never the shell plumbing. `if command -v X >/dev/null 2>&1; then A; else B; fi` and `A || B` show as
     * [A, B] (B is the fallback; the UI words it "or …"); one simple command shows as itself. "sudo " goes in front of
     * each shown command when [sudo]. Anything else compound (a user-edited template with `;`, `&&`, `|`, a redirect,
     * `$(…)` …) runs whole under `sh -c`, so with sudo it shows as exactly that: `sudo sh -c '<template>'`. [fill] puts
     * the file / folder / temp label into each part. Display only: what runs is still [checkScript] / [reloadScript]
     * through [wrap], unchanged.
     */
    fun displayCommands(template: String, sudo: Boolean, fill: (String) -> String = { it }): List<String> {
        val t = template.trim()
        val parts = (IF_HAS.matchEntire(t)?.let { listOf(it.groupValues[2], it.groupValues[3]) } ?: splitOr(t)).map { it.trim() }
        if (parts.isNotEmpty() && parts.all { it.isNotEmpty() && isSimple(it) }) {
            return parts.map { val c = fill(it); if (sudo) "sudo $c" else c }
        }
        val whole = fill(t)
        return listOf(if (sudo) "sudo sh -c " + quote(whole) else whole)
    }

    private val IF_HAS = Regex("""if\s+command\s+-v\s+(\S+)\s*>\s*/dev/null\s+2>&1\s*;\s*then\s+(.+?)\s*;\s*else\s+(.+?)\s*;\s*fi""")
    private val COMPOUND_WORDS = setOf("if", "then", "else", "elif", "fi", "for", "while", "until", "do", "done", "case", "esac", "{", "}", "!", "function")

    /** Splits [s] on `||` outside quotes (one part when there is none). */
    private fun splitOr(s: String): List<String> {
        val out = ArrayList<String>()
        var sq = false; var dq = false; var start = 0; var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' && !sq -> i++
                c == '\'' && !dq -> sq = !sq
                c == '"' && !sq -> dq = !dq
                !sq && !dq && c == '|' && i + 1 < s.length && s[i + 1] == '|' -> { out += s.substring(start, i); i++; start = i + 1 }
            }
            i++
        }
        out += s.substring(start)
        return out
    }

    /** One plain command: no unquoted `; & | < > ( ) `` ` or `$(`, no line break, and not a shell keyword first. */
    private fun isSimple(s: String): Boolean {
        if (s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) return false
        val first = s.trim().split(Regex("\\s+")).firstOrNull() ?: return false
        if (first in COMPOUND_WORDS || first.startsWith("(")) return false
        var sq = false; var dq = false; var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' && !sq -> i++
                c == '\'' && !dq -> sq = !sq
                c == '"' && !sq -> dq = !dq
                sq -> {}
                c == '`' || (c == '$' && i + 1 < s.length && s[i + 1] == '(') -> return false
                dq -> {}
                c in ";&|<>()" -> return false
            }
            i++
        }
        return !sq && !dq
    }
}
