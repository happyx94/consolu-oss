package com.lulabs.consolu.wstest.unit

import com.lulabs.consolu.core.ws.FindCommands
import com.lulabs.consolu.core.ws.FindQuery
import com.lulabs.consolu.core.ws.GitCommands
import com.lulabs.consolu.core.ws.GitParser
import com.lulabs.consolu.core.ws.GitProbe
import com.lulabs.consolu.core.ws.GlanceCommands
import com.lulabs.consolu.core.ws.LogCommands
import com.lulabs.consolu.core.ws.LogSource
import com.lulabs.consolu.core.ws.WsArgError
import com.lulabs.consolu.core.ws.WsArgs
import com.lulabs.consolu.core.ws.WsCommand
import com.lulabs.consolu.core.ws.WsTyped
import com.lulabs.consolu.wstest.Metrics
import com.lulabs.consolu.wstest.unit.ShellLex.EXP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * WORKSPACE_CONTRACT §3.0 / W-2 allow-list test (lane ws-core05): every builder × every user part × every corpus string.
 * Asserts: command words only from §3.0 (+ the sh builtins exec/exit/export/cd), per-tool subcommands/options fixed, no
 * write verb, redirects only to /dev/null or between stdout/stderr, no background/subshell operators, the command's token
 * shape identical to the same builder with a benign argument, every token that differs is exactly the user part (or one
 * of its fixed wrappers: `d=`, `:(top,literal)`, `"$t"/`, `--include=`), every executed word carrying it sits after `--` /
 * right after the option that takes it, WsTyped text never inside a WsCommand, the command < 128 KiB (Linux
 * MAX_ARG_STRLEN), and NUL/CR/LF/empty/over-long/non-UTF-8 arguments refused with WsArgError.
 */
class AllowListTest {
    companion object {
        val ALLOWED = setOf("env", "printf", "echo", "command", "test", "[", "cat", "head", "tail", "df", "uname", "nproc", "getconf",
            "systemctl", "journalctl", "docker", "git", "rg", "grep", "timeout", "ls", "sed", "cut", "awk",
            // sec-0.5 N-1 (contract rev 5, tools10): the untracked-file view prints a symlink's own text, never follows it
            "readlink")
        /** sh builtins with no effect outside the script (`cd` = ws-core05 addition for grep's root, REQUEST R4; `read`/`kill`/
         *  `wait` = the follow watcher, R5, `kill` only of the script's own `$p`; `set`/`unset`/`for` = the filter-driver blanking
         *  loop, R2 — each with its exact form checked below). */
        val BUILTINS = setOf("exec", "exit", "export", "cd", "read", "kill", "wait", "set", "unset", "for")
        val WRITE_VERBS = setOf("rm", "mv", "cp", "touch", "tee", "dd", "chmod", "chown", "chgrp", "mkdir", "rmdir", "ln", "kill",
            "pkill", "killall", "reboot", "shutdown", "poweroff", "halt", "truncate", "install", "mkfs", "mount", "umount", "crontab",
            "useradd", "passwd", "apt", "apt-get", "apk", "yum", "dnf", "pip", "npm", "curl", "wget", "nc", "ssh", "scp", "rsync",
            "python", "python3", "perl", "ruby", "node", "bash", "zsh", "fish", "eval", "source", ".", "trap", "xargs", "find", "sh", "sudo")
        val GIT_SUBS = setOf("rev-parse", "status", "diff", "log", "show", "for-each-ref", "symbolic-ref", "config")
        /** The only `git config` form: reads driver names, runs nothing (R2). */
        val GIT_CONFIG_READ = listOf("config", "--name-only", "--get-regexp", "^filter\\..*\\.(clean|smudge|process|required)$")
        val FILTER_SET = listOf("--", "$EXP\$@$EXP", "-c", "$EXP\$n$EXP.clean=", "-c", "$EXP\$n$EXP.smudge=", "-c", "$EXP\$n$EXP.process=",
            "-c", "$EXP\$n$EXP.required=false")
        val GIT_C = listOf("core.fsmonitor=", "core.hooksPath=/dev/null", "core.untrackedCache=false", "diff.external=", "color.ui=never",
            "log.showSignature=false", "core.quotePath=false", "diff.autoRefreshIndex=false",
            // sec-0.5 G-1: no transport may run for a lazy fetch on older gits (each specific key beats a repo's allow=always)
            "protocol.allow=never", "protocol.ext.allow=never", "protocol.file.allow=never", "protocol.ssh.allow=never",
            "protocol.git.allow=never", "protocol.http.allow=never", "protocol.https.allow=never",
            // sec-0.5c (D22): a lazy fetch's fetch.bundleURI download runs before any transport check — no credential helper,
            // no askpass program, no bundle URI (command-line config is read last; an empty helper resets the list)
            "credential.helper=", "core.askPass=", "fetch.bundleURI=")
        /** sec-0.5 G-1: GIT_NO_LAZY_FETCH=1 (newer gits never lazy-fetch; children inherit it); sec-0.5b: GIT_ALLOW_PROTOCOL=none
         *  (every transport refused whatever the repo config says — covers ftp/ftps/fd/remote helpers the key list misses). */
        /** 1.0 (contract rev 5, tools10): GIT_ASKPASS= (empty) — no askpass program from the environment either. */
        val GIT_ENV = listOf("GIT_OPTIONAL_LOCKS=0", "GIT_TERMINAL_PROMPT=0", "GIT_ASKPASS=", "GIT_NO_LAZY_FETCH=1", "GIT_ALLOW_PROTOCOL=none", "GIT_PAGER=cat", "PAGER=cat", "LC_ALL=C")
        val REDIRS_OK = setOf(">" to "/dev/null", "2>" to "/dev/null", "2>&" to "1", ">&" to "2", "<&" to "3", "3<&" to "0")
        val OPS_OK = setOf(";", "&&", "||", "|", "&")
        val TYPED_MARKERS = listOf("systemctl restart", "docker restart", "safe.directory", "config --global", "--add")
        const val MAX_ARG_STRLEN = 131072
        val COMMAND_V_OK = setOf("timeout", "rg", "git", "journalctl", "docker", "systemctl")
        val UNITS_OK = listOf("nginx.service", "user@1000.service", "sys-devices-x\\x2d1.device", "a:b.mount", "foo.service")
        val CONTAINERS_OK = listOf("web", "my_app.1", "a-b", "X9")
        val COMMITS_OK = listOf("abcdef0", "0123456789abcdef0123456789abcdef01234567")
    }

    /** One user part of one builder. [expect] = the decoded word the user part must arrive as. */
    /** [emptyIsNone]: "" means "not set" at this position (FindQuery.includeGlob) — it must build the same command as null. */
    class Pos(val label: String, val build: (String) -> WsCommand, val expect: (String) -> String, val sudo: Boolean = false,
              val maxBytes: Int = 4096, val validator: ((String) -> Boolean)? = null, val emptyIsNone: Boolean = false)

    private fun findPositions(): List<Pos> {
        val out = ArrayList<Pos>()
        for (regex in listOf(false, true)) for (case in listOf<Boolean?>(null, true, false)) for (word in listOf(false, true))
            for (hidden in listOf(false, true)) for (glob in listOf<String?>(null, "*.kt")) {
                val tag = "find[re=$regex,case=$case,w=$word,h=$hidden,g=${glob != null}]"
                out += Pos("$tag.root", { u -> FindCommands.search(FindQuery(u, "needle", regex, case, word, glob, hidden)) }, { it })
                out += Pos("$tag.pattern", { u -> FindCommands.search(FindQuery("/srv/p", u, regex, case, word, glob, hidden)) }, { it }, maxBytes = 1024)
                if (glob != null) out += Pos("$tag.glob", { u -> FindCommands.search(FindQuery("/srv/p", "needle", regex, case, word, u, hidden)) },
                    { it }, maxBytes = 256, emptyIsNone = true)
            }
        return out
    }

    private fun gitPositions(): List<Pos> = listOf(
        Pos("git.probe.dir", { GitCommands.probe(it) }, { "d=$it" }),
        Pos("git.probeMany.dir", { u -> GitCommands.probeMany(List(12) { i -> if (i == 5) u else "/srv/r$i" }) }, { "d=$it" }),
        Pos("git.status.dir", { GitCommands.status(it, true) }, { "d=$it" }),
        Pos("git.status-uno.dir", { GitCommands.status(it, false) }, { "d=$it" }),
        Pos("git.diff.dir", { GitCommands.diff(it, "a.txt", false) }, { "d=$it" }),
        Pos("git.diff.path", { GitCommands.diff("/srv/r", it, false) }, { ":(top,literal)$it" }),
        Pos("git.diffCached.path", { GitCommands.diff("/srv/r", it, true) }, { ":(top,literal)$it" }),
        Pos("git.untracked.dir", { GitCommands.untrackedFile(it, "a.txt") }, { "d=$it" }),
        Pos("git.untracked.path", { GitCommands.untrackedFile("/srv/r", it) }, { "$EXP\$t$EXP/${it.trimStart('/')}" }),
        Pos("git.log.dir", { GitCommands.log(it, 50) }, { "d=$it" }),
        Pos("git.show.dir", { GitCommands.show(it, "abcdef0") }, { "d=$it" }),
        Pos("git.show.commit", { GitCommands.show("/srv/r", it) }, { it }, validator = { WsArgs.isCommit(it) }),
    )

    private fun logPositions(): List<Pos> = listOf(
        Pos("log.file.path", { LogCommands.follow(LogSource.File(it), 500) }, { it }),
        Pos("log.fileSudo.path", { LogCommands.follow(LogSource.File(it, sudo = true), 500) }, { it }, sudo = true),
        Pos("log.journal.unit", { LogCommands.follow(LogSource.Journal(it), 500) }, { it }, validator = { WsArgs.isUnit(it) }),
        Pos("log.docker.name", { LogCommands.follow(LogSource.Docker(it), 500) }, { it }, validator = { WsArgs.isContainer(it) }),
    )

    // ------------------------------------------------------------------------------------------------------------

    /** (text, meta) per token; meta = kind + flags, text = decoded word / op / redirect. */
    private fun shape(l: ShellLex.Lexed, into: MutableList<Pair<String, String>> = ArrayList()): MutableList<Pair<String, String>> {
        for (t in l.toks) when (t) {
            is ShellLex.Tok.Op -> into.add(t.op to "O")
            is ShellLex.Tok.Redir -> into.add("${t.op}${t.target}" to "R")
            is ShellLex.Tok.Word -> {
                into.add(t.text to "W|a=${t.assign}|g=${t.glob}|t=${t.tilde}|e=${t.exp}|s=${t.subs.size}")
                for (s in t.subs) { into.add("(" to "S"); shape(s, into); into.add(")" to "S") }
            }
        }
        return into
    }

    /** The only forms a user word may take inside a command (W-2). */
    private val WRAPPERS: List<(String) -> String> = listOf({ x -> x }, { x -> "d=$x" }, { x -> ":(top,literal)$x" },
        { x -> "$EXP\$t$EXP/$x" }, { x -> "--include=$x" })

    /** Outer `sh -c '<script>'` (or `sudo -n sh -c`): returns the inner script. */
    private fun unwrap(label: String, cmd: WsCommand, sudo: Boolean): String {
        val o = ShellLex.lex(cmd.command)
        assertTrue("$label: outer lex errors ${o.errors}", o.errors.isEmpty())
        assertTrue("$label: outer has operators", o.toks.all { it is ShellLex.Tok.Word })
        val w = o.toks.map { it as ShellLex.Tok.Word }
        assertTrue("$label: outer has expansions", w.none { it.exp || it.glob || it.tilde })
        val head = w.dropLast(1).map { it.text }
        assertEquals("$label: outer wrapper", if (sudo) listOf("sudo", "-n", "sh", "-c") else listOf("sh", "-c"), head)
        return w.last().text
    }

    /** All the structural checks on one built command; returns the inner analysis. */
    private fun check(label: String, cmd: WsCommand, sudo: Boolean): ShellLex.Analysis {
        val bytes = cmd.command.toByteArray(Charsets.UTF_8).size
        assertTrue("$label: command $bytes B ≥ MAX_ARG_STRLEN", bytes < MAX_ARG_STRLEN)
        for (m in TYPED_MARKERS) assertTrue("$label: typed text '$m' inside a WsCommand", !cmd.command.contains(m))
        val script = unwrap(label, cmd, sudo)
        val lexed = ShellLex.lex(script)
        val a = ShellLex.analyse(lexed)
        assertTrue("$label: lex errors ${a.errors}", a.errors.isEmpty())
        for (op in a.ops) assertTrue("$label: operator '$op'", op in OPS_OK)
        for (r in a.redirs) assertTrue("$label: redirect ${r.op}${r.target}", (r.op to r.target) in REDIRS_OK)
        for (w in a.words) {
            assertTrue("$label: unquoted glob in '${w.text.take(60)}'", !w.glob)
            assertTrue("$label: tilde word '${w.text.take(60)}'", !w.tilde)
        }
        val calls = a.calls
        for ((i, c) in calls.withIndex()) {
            val name = c.words.first()
            assertTrue("$label: command word '$name' not allowed", name in ALLOWED || name in BUILTINS)
            if (name != "kill") assertTrue("$label: write verb '$name'", name !in WRITE_VERBS)
            val args = c.words.drop(1)
            when (name) {
                "kill" -> assertTrue("$label: kill only of the script's own pids ($args)", args == listOf("$EXP\$p$EXP") || args == listOf("$EXP\$w$EXP"))
                "wait" -> assertEquals("$label: wait only of the follow's own pid", listOf("$EXP\$p$EXP"), args)
                "exit" -> assertTrue("$label: exit form $args", args.isEmpty() || (args.size == 1 && (args[0].all { it.isDigit() } || args[0] == "$EXP\$r$EXP" || args[0] == "$EXP\$?$EXP")))
                "read" -> assertEquals("$label: read form", listOf("-r", "x"), args)
                "unset" -> assertEquals("$label: unset form", listOf("IFS"), args)
                "set" -> assertTrue("$label: set form $args", args == listOf("--") || args == listOf("-f") || args == listOf("+f") || args == FILTER_SET)
                "for" -> assertEquals("$label: for form", listOf("k", "in", "$EXP\$fd$EXP"), args)
                "env" -> {
                    assertEquals("$label: env assigns", GIT_ENV, args)
                    assertEquals("$label: env must run git", "git", calls.getOrNull(i + 1)?.words?.first())
                }
                "git" -> checkGit(label, c.words, calls.getOrNull(i - 1))
                "docker" -> checkDocker(label, args)
                "systemctl" -> assertEquals("$label: systemctl", listOf("list-units", "--failed", "--no-legend", "--plain", "--no-pager"), args)
                "journalctl" -> {
                    assertEquals("$label: journalctl head", listOf("--no-pager", "-o", "short-iso", "-n"), args.take(4))
                    assertTrue("$label: journalctl -n N", args[4].all { it.isDigit() })
                    assertEquals("$label: journalctl -f", "-f", args[5])
                    assertTrue("$label: journalctl tail ${args.drop(6)}", args.size == 6 || (args.size == 8 && args[6] == "-u"))
                }
                "rg" -> {
                    assertEquals("$label: rg --no-config first", "--no-config", args.first())
                    for (bad in listOf("--pre", "--pre-glob", "-z", "--search-zip", "--hostname-bin"))
                        assertTrue("$label: rg $bad", args.none { it == bad || it.startsWith("$bad=") })
                    assertTrue("$label: rg ends with -- root", args[args.size - 2] == "--")
                }
                "grep" -> {
                    // the -Z probe (`grep -qZ a`), the Glance greps (fixed -E pattern + /proc or /etc file) and the Find grep
                    // (options, then -e PATTERN -- ., run after `cd -- ROOT`)
                    val find = args.contains("-e")
                    if (find) {
                        assertEquals("$label: grep ends -e PATTERN -- .", args.size - 4, args.indexOf("-e"))
                        assertEquals("$label: grep operand", listOf("--", "."), args.takeLast(2))
                        var k = 0
                        while (k < args.size - 4) { val o = args[k]; assertTrue("$label: grep option '$o'", o.startsWith("-")); if (o == "-m") k++; k++ }
                    } else assertTrue("$label: grep form $args", args == listOf("-qZ", "a") ||
                        (args.size == 3 && args[0] == "-E" && (args[2] == "/proc/meminfo" || args[2] == "/etc/os-release")))
                }
                "tail" -> assertTrue("$label: tail args $args", args.size >= 2 && args[0] == "-n" && args[1].all { d -> d.isDigit() })
                "head" -> assertTrue("$label: head args $args", args.size >= 2 && (args[0] == "-n" || args[0] == "-c") && args[1].all { it.isDigit() })
                "cat" -> assertTrue("$label: cat args $args", args.all { it.startsWith("/proc/") })
                "cd" -> assertEquals("$label: cd form", "--", args.firstOrNull())
                // N-1 (rev 5): only `readlink -- "$t"/'<rel>'` (no -f/-e/-m: nothing is resolved), right after `[ -L` on the same path
                "readlink" -> {
                    assertTrue("$label: readlink form $args", args.size == 2 && args[0] == "--" && args[1].startsWith("$EXP\$t$EXP/"))
                    val test = calls.getOrNull(i - 2)
                    assertEquals("$label: readlink only after [ -L on the same path", listOf("[", "-L", args[1], "]"), test?.words)
                }
                "export" -> assertEquals("$label: export", listOf("LC_ALL"), args)
                "exit" -> assertTrue("$label: exit $args", args.size == 1 && (args[0].all { it.isDigit() } || args[0] == "$EXP\$?$EXP"))
                "command" -> assertTrue("$label: command $args", args.size == 2 && args[0] == "-v" && args[1] in COMMAND_V_OK)
                "df" -> assertEquals("$label: df", listOf("-P", "-k"), args)
                "uname" -> assertEquals("$label: uname", listOf("-sr"), args)
                "nproc" -> assertEquals("$label: nproc", emptyList<String>(), args)
                "getconf" -> assertEquals("$label: getconf", listOf("_NPROCESSORS_ONLN"), args)
                "timeout" -> assertTrue("$label: timeout $args", c.viaT || (args.size == 1 && args[0].matches(Regex("[0-9.]+"))))
            }
        }
        return a
    }

    private fun checkGit(label: String, w: List<String>, before: ShellLex.Call?) {
        assertEquals("$label: git must follow env", "env", before?.words?.first())
        assertEquals("$label: git --no-pager", "--no-pager", w[1])
        var i = 2
        val seen = ArrayList<String>()
        while (w[i] == "-c") { seen.add(w[i + 1]); i += 2 }
        assertEquals("$label: git -c set", GIT_C, seen)
        assertEquals("$label: git -C", "-C", w[i])
        assertEquals("$label: git -C \"\$d\"", "$EXP\$d$EXP", w[i + 1])
        var s = i + 2
        // status / diff carry the blanked filter drivers as "$@" (R2), right after -C, before the subcommand
        if (w[s] == "$EXP\$@$EXP") {
            assertTrue("$label: \"\$@\" only on status/diff", w[s + 1] == "status" || w[s + 1] == "diff"); s++
        }
        val sub = w[s]
        assertTrue("$label: git subcommand '$sub'", sub in GIT_SUBS)
        if (sub == "status" || sub == "diff") assertEquals("$label: git $sub without the filter blanking", "$EXP\$@$EXP", w[s - 1])
        if (sub == "config") assertEquals("$label: git config form", GIT_CONFIG_READ, w.drop(s))
        val rest = w.drop(s + 1)
        val beforeDashes = rest.takeWhile { it != "--" }
        assertTrue("$label: git --output", beforeDashes.none { it.startsWith("--output") || it.startsWith("--ext-diff") || it.startsWith("--textconv") })
        if (sub == "diff" || sub == "show") for (f in listOf("--no-color", "--no-ext-diff", "--no-textconv")) assertTrue("$label: git $sub $f", f in rest)
        if (sub == "log" || sub == "show") assertTrue("$label: git $sub --no-show-signature", "--no-show-signature" in rest)
        // sec-0.5 G-2: no child git in a submodule (status / worktree diff), no submodule inline diff or log (diff / show)
        if (sub == "status" || sub == "diff") assertTrue("$label: git $sub --ignore-submodules=dirty", "--ignore-submodules=dirty" in beforeDashes)
        if (sub == "diff" || sub == "show") assertTrue("$label: git $sub --submodule=short", "--submodule=short" in beforeDashes)
        assertTrue("$label: git $sub submodule form", beforeDashes.none { (it.startsWith("--submodule") && it != "--submodule=short") ||
            (it.startsWith("--ignore-submodules") && it != "--ignore-submodules=dirty") || it.startsWith("--recurse-submodules") })
    }

    private fun checkDocker(label: String, a: List<String>) {
        when (a.firstOrNull()) {
            "ps" -> assertEquals("$label: docker ps", listOf("ps", "-a", "--format", "{{.Names}}\t{{.Image}}\t{{.State}}\t{{.Status}}"), a)
            "logs" -> {
                assertEquals("$label: docker logs head", listOf("logs", "--tail"), a.take(2))
                assertEquals("$label: docker logs tail", listOf("-f", "--timestamps", "--"), a.subList(3, 6))
                assertEquals("$label: docker logs size", 7, a.size)
            }
            else -> fail("$label: docker ${a.firstOrNull()}")
        }
    }

    /**
     * W-2 placement: every executed word that differs between the user build [a] and the benign build [b] must sit after `--`,
     * right after an option that takes it (-e PATTERN, -g GLOB, -u UNIT), be the one-word `--include=GLOB` option, or be a
     * validated commit id; assignment words (`d='<dir>'`) are inert. Returns how many executed words carried the user part.
     */
    private fun checkPlacement(label: String, a: ShellLex.Analysis, b: ShellLex.Analysis): Int {
        assertEquals("$label: call count differs from benign", b.calls.size, a.calls.size)
        var n = 0
        for (k in a.calls.indices) {
            val cw = a.calls[k].words; val bw = b.calls[k].words
            assertEquals("$label: call $k word count differs from benign", bw.size, cw.size)
            assertEquals("$label: call $k command word differs from benign", bw.first(), cw.first())
            for (i in 1 until cw.size) {
                if (cw[i] == bw[i]) continue
                n++
                val prev = cw[i - 1]
                val afterDashes = cw.subList(0, i).contains("--")
                val ok = afterDashes || prev in setOf("-e", "-g", "-u") || cw[i].startsWith("--include=") ||
                    (cw.first() == "[" && prev in setOf("-e", "-d", "-r", "-L")) || // test's unary primaries are positional
                    cw[i].matches(Regex("^[0-9a-f]{7,64}$"))
                assertTrue("$label: user word at ${cw.first()}[$i] not after -- / option (prev=$prev)", ok)
            }
        }
        return n
    }

    private fun runPositions(positions: List<Pos>): IntArray {
        var cases = 0; var refused = 0; var accepted = 0; var placed = 0
        for (p in positions) {
            val inputs = WsCorpus.ACCEPTED + when (p.label.substringAfterLast('.')) {
                "unit" -> UNITS_OK; "name" -> CONTAINERS_OK; "commit" -> COMMITS_OK; else -> emptyList()
            }
            for (u in inputs) {
                cases++
                val shouldAccept = u.toByteArray(Charsets.UTF_8).size <= p.maxBytes && (p.validator?.invoke(u) ?: true) &&
                    !(p.label.endsWith("untracked.path") && u.trimStart('/').isEmpty())
                val cmd = try { p.build(u) } catch (e: WsArgError) {
                    assertTrue("${p.label}: refused valid input '${u.take(40)}' (${e.message})", !shouldAccept); refused++; continue
                }
                assertTrue("${p.label}: accepted invalid input '${u.take(40)}'", shouldAccept)
                accepted++
                val label = "${p.label}<${u.take(24)}>"
                val a = check(label, cmd, p.sudo)
                val ben = when (p.label.substringAfterLast('.')) {
                    "unit" -> "zq.service"; "name" -> "zqbenign9"; "commit" -> "abcdef9"; else -> WsCorpus.benignFor(u)
                }
                val b = p.build(ben)
                val ba = check("${p.label}<benign>", b, p.sudo)
                val su = shape(ShellLex.lex(unwrap(label, cmd, p.sudo)))
                val sb = shape(ShellLex.lex(unwrap(label, b, p.sudo)))
                assertEquals("$label: token count differs from benign (shape changed)", sb.size, su.size)
                val eu = p.expect(u); val eb = p.expect(ben)
                var differing = 0
                for (i in su.indices) if (su[i] != sb[i]) {
                    differing++
                    assertEquals("$label: token $i kind/flags differ", sb[i].second, su[i].second)
                    assertTrue("$label: token $i '${su[i].first.take(60)}' vs '${sb[i].first.take(60)}' differs beyond the user word",
                        (su[i].first == eu && sb[i].first == eb) || WRAPPERS.any { f -> su[i].first == f(u) && sb[i].first == f(ben) })
                }
                assertTrue("$label: user word never differed from the benign build", differing > 0)
                val carried = checkPlacement(label, a, ba)
                // dir positions travel as the inert `d=` assignment (no executed word changes); every other one is executed
                if (!eu.startsWith("d=")) assertTrue("$label: no executed word carried the user part", carried > 0)
                placed += carried
            }
            for (u in WsCorpus.REFUSED) {
                cases++
                if (u.isEmpty() && p.emptyIsNone) {
                    // "" = no glob: the command must equal the glob-less build (checked against the "*.kt"-free query)
                    val c = p.build(u).command
                    assertTrue("${p.label}: empty glob still added an include",
                        !c.contains("--include") && Regex("(^| )-g ").findAll(c).count() == 1)
                    refused++; continue
                }
                try { p.build(u); fail("${p.label}: built a command from refused input ${u.map { it.code }.take(8)}") } catch (e: WsArgError) { refused++ }
            }
        }
        return intArrayOf(cases, accepted, refused, placed)
    }

    @Test fun glanceScript() {
        val a = check("glance", GlanceCommands.snapshot(), false)
        Metrics.num("glance_calls", a.calls.size)
        Metrics.num("glance_command_bytes", GlanceCommands.snapshot().command.toByteArray().size)
    }

    @Test fun findBuilders() {
        val t0 = System.currentTimeMillis()
        val r = runPositions(findPositions())
        Metrics.num("allowlist_find_cases", "${r[0]} (accepted ${r[1]}, refused ${r[2]}, user words placed ${r[3]}) in ${System.currentTimeMillis() - t0} ms")
    }

    @Test fun gitBuilders() {
        val r = runPositions(gitPositions())
        Metrics.num("allowlist_git_cases", "${r[0]} (accepted ${r[1]}, refused ${r[2]}, user words placed ${r[3]})")
        for (n in listOf(0, -1, 1001)) try { GitCommands.log("/srv/r", n); fail("log n=$n") } catch (e: WsArgError) {}
        for (n in listOf(1, 1000)) check("git.log.n$n", GitCommands.log("/srv/r", n), false)
        try { GitCommands.probeMany(emptyList()); fail("probeMany empty") } catch (e: WsArgError) {}
        try { GitCommands.probeMany(List(13) { "/srv/r$it" }); fail("probeMany 13") } catch (e: WsArgError) {}
        // the longest legal probeMany (12 folders × 4,096-byte paths) stays under MAX_ARG_STRLEN
        val big = GitCommands.probeMany(List(12) { "/" + "目".repeat(1364) + it })
        Metrics.num("probeMany_12x4KiB_command_bytes", big.command.toByteArray().size)
        check("git.probeMany.max", big, false)
    }

    @Test fun logBuilders() {
        val r = runPositions(logPositions())
        Metrics.num("allowlist_log_cases", "${r[0]} (accepted ${r[1]}, refused ${r[2]}, user words placed ${r[3]})")
        check("journal.all", LogCommands.follow(LogSource.Journal(null), 500), false)
        for (n in listOf(-1, 10_001)) try { LogCommands.follow(LogSource.File("/var/log/x"), n); fail("backlog $n") } catch (e: WsArgError) {}
        for (n in listOf(0, 100, 500, 2000, 10_000)) check("log.n$n", LogCommands.follow(LogSource.File("/var/log/x"), n), false)
        // follow commands have no exec timeout and no output cap (they run until closed)
        val f = LogCommands.follow(LogSource.File("/var/log/x"), 500)
        assertEquals(0L, f.timeoutMs); assertEquals(0, f.maxOutputBytes)
        // every follow runs under the stdin watcher (R5) and every status/diff under the filter blanking (R2)
        for (src in listOf(LogSource.File("/x"), LogSource.File("/x", sudo = true), LogSource.Journal(null), LogSource.Journal("a.service"), LogSource.Docker("web")))
            assertTrue("$src watcher", LogCommands.follow(src, 10).command.let {
                it.contains("{ read -r x <&3; kill \"\$p\"; } >/dev/null 2>&1 & w=\$") &&
                    it.contains("; wait \"\$p\"; r=\$?; kill \"\$w\" 2>/dev/null; exit \$r; } 3<&0") // sec-0.5 N-2: quoted
            })
        for (c in listOf(GitCommands.status("/r", true), GitCommands.diff("/r", "a", false), GitCommands.diff("/r", "a", true)))
            assertTrue("${c.display} filter blanking", c.command.contains("config --name-only --get-regexp"))
    }

    /**
     * 1.0 (contract rev 5, tools10): the exact W-4 git prefix — GIT_ASKPASS= sits right after GIT_TERMINAL_PROMPT=0 — and
     * every git call of every builder carries it byte for byte.
     */
    @Test fun gitPrefixExact() {
        val want = "env GIT_OPTIONAL_LOCKS=0 GIT_TERMINAL_PROMPT=0 GIT_ASKPASS= GIT_NO_LAZY_FETCH=1 GIT_ALLOW_PROTOCOL=none " +
            "GIT_PAGER=cat PAGER=cat LC_ALL=C git --no-pager " +
            "-c core.fsmonitor= -c core.hooksPath=/dev/null -c core.untrackedCache=false -c diff.external= " +
            "-c color.ui=never -c log.showSignature=false -c core.quotePath=false -c diff.autoRefreshIndex=false " +
            "-c protocol.allow=never -c protocol.ext.allow=never -c protocol.file.allow=never " +
            "-c protocol.ssh.allow=never -c protocol.git.allow=never -c protocol.http.allow=never -c protocol.https.allow=never " +
            "-c credential.helper= -c core.askPass= -c fetch.bundleURI= -C \"\$d\""
        assertEquals("W-4 git prefix", want, GitCommands.PREFIX)
        val cmds = listOf(GitCommands.probe("/srv/r"), GitCommands.probeMany(listOf("/srv/a", "/srv/b")), GitCommands.status("/srv/r", true),
            GitCommands.status("/srv/r", false), GitCommands.diff("/srv/r", "a.txt", false), GitCommands.diff("/srv/r", "a.txt", true),
            GitCommands.untrackedFile("/srv/r", "a.txt"), GitCommands.log("/srv/r", 50), GitCommands.show("/srv/r", "abcdef0"))
        var gits = 0
        for (c in cmds) {
            val script = unwrap(c.display, c, false)
            val a = ShellLex.analyse(ShellLex.lex(script))
            for ((k, call) in a.calls.withIndex()) if (call.words.first() == "env") {
                gits++
                assertEquals("${c.display}: env assigns", GIT_ENV, call.words.drop(1))
                assertEquals("${c.display}: env runs git", "git", a.calls.getOrNull(k + 1)?.words?.first())
            }
            // the script text holds the prefix verbatim at every git call (no second, shorter form)
            val n = Regex(Regex.escape(" git --no-pager ")).findAll(script).count()
            assertTrue("${c.display}: no git call", n > 0)
            assertEquals("${c.display}: every git call carries the exact prefix", n, Regex(Regex.escape(want)).findAll(script).count())
        }
        Metrics.num("git_prefix_exact_calls", gits)
    }

    /** N-1 (rev 5): an untracked symlink is answered with its own text and exit 9 — `[ -L` comes before `head`, never `-f`. */
    @Test fun untrackedSymlinkBranch() {
        val c = GitCommands.untrackedFile("/srv/r", "dir/link")
        val script = unwrap("untracked", c, false)
        val a = ShellLex.analyse(ShellLex.lex(script))
        val names = a.calls.map { it.words.first() }
        val iTest = names.indexOf("["); val iRl = names.indexOf("readlink"); val iHead = names.indexOf("head")
        assertTrue("untracked: [ -L, readlink, head in order ($names)", iTest in 0 until iRl && iRl < iHead)
        assertEquals(listOf("[", "-L", "$EXP\$t$EXP/dir/link", "]"), a.calls[iTest].words)
        assertEquals(listOf("readlink", "--", "$EXP\$t$EXP/dir/link"), a.calls[iRl].words)
        assertTrue("untracked: exit 9 for a link", a.calls.any { it.words == listOf("exit", GitCommands.LINK_EXIT.toString()) })
        assertTrue("untracked: printf the mark", script.contains("printf '${GitCommands.LINK_MARK}\\n'"))
        // the parser: exit 9 + the mark = the target; anything else (a file that starts with the mark, exit 0) = not a link
        val mk = (GitCommands.LINK_MARK + "\n").toByteArray()
        assertEquals("../etc/target", GitParser.untrackedLink(mk + "../etc/target\n".toByteArray(), 9))
        assertEquals("", GitParser.untrackedLink(mk, 9))
        assertNull(GitParser.untrackedLink(mk + "x\n".toByteArray(), 0))
        assertNull(GitParser.untrackedLink("hello\n".toByteArray(), 9))
        assertNull(GitParser.untrackedLink(mk + "x".toByteArray(), null))
    }

    /** N-6 (rev 5): every Find engine runs under Logs' stdin watchdog (stderr not merged); no `exec` of the search is left. */
    @Test fun findWatchdog() {
        for (re in listOf(false, true)) for (glob in listOf<String?>(null, "*.kt")) {
            val c = FindCommands.search(FindQuery("/srv/p", "needle", re, null, false, glob, false))
            val script = unwrap("find", c, false)
            val tail = LogCommands.WATCH_TAIL
            assertEquals("find[re=$re]: three watched engines", 3, Regex(Regex.escape(" & p=\$!; $tail")).findAll(script).count())
            assertTrue("find[re=$re]: rg watched", script.contains("{ \$t rg --no-config "))
            assertEquals("find[re=$re]: both greps watched", 2, Regex(Regex.escape("{ \$t grep -rnI")).findAll(script).count())
            assertTrue("find[re=$re]: no exec of the search", !script.contains("exec \$t"))
            assertTrue("find[re=$re]: stderr not merged into the matches", !script.contains("2>&1 & p="))
            val a = ShellLex.analyse(ShellLex.lex(script))
            assertEquals("find: wait only \$p", 3, a.calls.count { it.words == listOf("wait", "$EXP\$p$EXP") })
        }
    }

    @Test fun typedTextNeverRunAndQuoted() {
        assertEquals("sudo systemctl restart -- 'nginx.service'", WsTyped.restartUnit("nginx.service"))
        assertEquals("docker restart -- 'web'", WsTyped.restartContainer("web"))
        assertEquals("git config --global --add safe.directory '/srv/ws-other'", WsTyped.gitSafeDirectory("/srv/ws-other"))
        assertEquals("git config --global --add safe.directory '/srv/it'\\''s'", WsTyped.gitSafeDirectory("/srv/it's"))
        assertNull(WsTyped.gitSafeDirectory("relative/dir"))
        assertNull(WsTyped.restartUnit("-x.service"))
        var n = 0
        for (u in WsCorpus.ACCEPTED) {
            val dir = "/$u"
            val t = if (dir.toByteArray().size <= 4096) WsTyped.gitSafeDirectory(dir) else null
            if (t != null) {
                n++
                val a = ShellLex.analyse(ShellLex.lex(t))
                assertTrue("typed lex errors ${a.errors}", a.errors.isEmpty())
                assertEquals("typed text is one command", 1, a.calls.size)
                assertEquals(listOf("git", "config", "--global", "--add", "safe.directory", dir), a.calls[0].words)
                assertTrue("typed text has no operator/redirect", a.ops.isEmpty() && a.redirs.isEmpty())
            }
            if (WsTyped.restartUnit(u) != null) assertTrue(WsArgs.isUnit(u))
            if (WsTyped.restartContainer(u) != null) assertTrue(WsArgs.isContainer(u))
        }
        for (u in WsCorpus.REFUSED) { assertNull(WsTyped.gitSafeDirectory("/$u")); assertNull(WsTyped.restartUnit(u)); assertNull(WsTyped.restartContainer(u)) }
        // never a blanket trust line: "/" alone, git ≥ 2.46's wildcard forms ("*", ".../*"), relative paths
        for (bad in listOf("/", "//", "*", "/*", "/tmp/*", "/srv/x/*", "srv/x", "-c x")) assertNull(bad, WsTyped.gitSafeDirectory(bad))
        assertEquals("git config --global --add safe.directory '/tmp/*x'", WsTyped.gitSafeDirectory("/tmp/*x"))
        assertTrue(GitParser.errorOf("fatal: detected dubious ownership in repository at '/tmp/*'", "/tmp/*/sub") is GitProbe.Error)
        // git prints control bytes as '?' (bed-measured): the fix line maps back to the folder we asked about, never a guess
        val vt = "/srv/a\u000bb"
        val dVt = GitParser.errorOf("fatal: detected dubious ownership in repository at '/srv/a?b'\nTo add an exception …", "$vt/sub")
        assertEquals(GitProbe.DubiousOwnership(vt, "git config --global --add safe.directory '/srv/a\u000bb'"), dVt)
        assertTrue(GitParser.errorOf("fatal: detected dubious ownership in repository at '/srv/a?b'", "/elsewhere") is GitProbe.Error)
        assertEquals(GitProbe.DubiousOwnership("/srv/a?b", "git config --global --add safe.directory '/srv/a?b'"),
            GitParser.errorOf("fatal: detected dubious ownership in repository at '/srv/a?b'", "/srv/a?b"))
        // a ' inside the reported path (git prints it raw): greedy to the line's last quote
        assertEquals(GitProbe.DubiousOwnership("/srv/it's", "git config --global --add safe.directory '/srv/it'\\''s'"),
            GitParser.errorOf("fatal: detected dubious ownership in repository at '/srv/it's'\nTo add an exception for this directory, call:", "/srv/it's"))
        Metrics.num("typed_safe_directory_cases", n)
    }

    @Test fun lexerSelfCheck() {
        // the lexer must see an injection when quoting is broken (guards against a lexer that accepts everything)
        val broken = ShellLex.analyse(ShellLex.lex("tail -n 5 -- 'a'; rm -rf / #'"))
        assertTrue(broken.calls.any { it.words.first() == "rm" })
        val sub = ShellLex.analyse(ShellLex.lex("printf '%s' \$(touch /tmp/x)"))
        assertTrue(sub.calls.any { it.words.first() == "touch" })
        val ok = ShellLex.analyse(ShellLex.lex("tail -n 5 -- 'a'\\''; rm -rf / #'"))
        assertTrue(ok.errors.isEmpty() && ok.calls.size == 1 && ok.calls[0].words.last() == "a'; rm -rf / #")
        val bang = ShellLex.analyse(ShellLex.lex("printf '%s' 'a'\\!'b' 'c'\\\\'d'"))
        assertEquals(listOf("printf", "%s", "a!b", "c\\d"), bang.calls[0].words)
    }
}
