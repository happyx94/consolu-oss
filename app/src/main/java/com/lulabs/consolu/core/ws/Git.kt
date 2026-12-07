package com.lulabs.consolu.core.ws

import com.lulabs.consolu.core.sftp.SftpPaths

/*
 * Consolu 0.5 — Git view (W-4, W-9, §3.2). Read-only git calls with the W-4 hardening prefix. Pure JVM. Lane ws-core05.
 *
 * Every git call: [GitCommands.PREFIX] = `env GIT_OPTIONAL_LOCKS=0 GIT_TERMINAL_PROMPT=0 GIT_ASKPASS= GIT_NO_LAZY_FETCH=1
 * GIT_ALLOW_PROTOCOL=none GIT_PAGER=cat PAGER=cat LC_ALL=C git --no-pager -c core.fsmonitor=<FSMONITOR> -c core.hooksPath=/dev/null
 * -c core.untrackedCache=false -c diff.external= -c color.ui=never -c log.showSignature=false -c core.quotePath=false
 * -c diff.autoRefreshIndex=false -c protocol.allow=never -c protocol.<ext|file|ssh|git|http|https>.allow=never (sec-0.5 G-1)
 * -c credential.helper= -c core.askPass= -c fetch.bundleURI= (sec-0.5c D22) -C "$d"` (contract rev 5: GIT_ASKPASS= after
 * GIT_TERMINAL_PROMPT=0, sec-0.5d NIT 1); every diff/show adds --no-color --no-ext-diff --no-textconv --submodule=short, status + diff add
 * --ignore-submodules=dirty (sec-0.5 G-2). Paths go in as `:(top,literal)<path>` pathspecs after `--` (porcelain paths are relative to the repo top;
 * literal = a `*` or `[` in a name never globs onto other files).
 */

object GitCommands {
    /** W-9 limits. */
    const val TIMEOUT_MS = 15_000L
    const val STATUS_CAP = 5_000
    const val MAX_STATUS_OUTPUT = 4 shl 20
    const val MAX_DIFF = 1 shl 20
    const val MAX_UNTRACKED = 256 * 1024
    const val MAX_SHOW = 1 shl 20
    const val MAX_PROBE_DIRS = 12
    const val MAX_LOG = 1_000

    /**
     * core.fsmonitor value. Empty = "no fsmonitor" on every git version: git < 2.36 reads the key as a hook path and treats an
     * empty one as unset; git ≥ 2.36 reads it as a bool and an empty value is false. `false` would also disable it on new git
     * but RUN /bin/false as the hook on git 2.16–2.35.
     */
    const val FSMONITOR = ""

    /** Field separators of the fixed log/show formats (US, RS). */
    const val US = '\u001f'
    const val RS = '\u001e'
    internal const val LOG_FORMAT = "%H%x1f%h%x1f%an%x1f%cr%x1f%s%x1e"

    /**
     * sec-0.5 G-1 (partial-clone lazy fetch). In a repo with `extensions.partialClone` / `remote.<r>.promisor=true`, reading a
     * missing object makes git spawn `git fetch` from the promisor remote, which honours the repo's own `remote.<r>.url`
     * (`ext::<command>`), `core.sshCommand`, `remote.<r>.uploadpack`, `core.gitProxy`, `credential.helper=!…` — any of them can run
     * a program — and a benign `--filter=blob:none` clone would download + WRITE packs into .git/objects (W-2: nothing in 0.5
     * changes a server by itself). Three layers, in the env list + these keys:
     * 1. `GIT_NO_LAZY_FETCH=1`: no lazy fetch at all, inherited by every child git (bed + hop git 2.54.1 and Ubuntu's patched
     *    2.43.0 honour it; older unpatched gits don't know it).
     * 2. `GIT_ALLOW_PROTOCOL=none` (sec-0.5b, git ≥ 2.3.10 / 2.6.1, 2015): every transport behaves as `protocol.allow=never`,
     *    overriding any repo configuration — this is the layer that also covers what a key list can't enumerate: git's own
     *    ftp/ftps helpers (credential helper runs; measured by review-sec-0.5b on 2.43.0 with keys alone), `fd::` (hangs to the
     *    exec cap) and any installed `<name>::` remote helper.
     * 3. The keys below (defence in depth; a specific `protocol.<name>.allow` wins over `protocol.allow`): ext (runs its URL),
     *    file (uploadpack), ssh (sshCommand), git (gitProxy), http/https (credential helper, askPass) — plus (sec-0.5c, D22)
     *    `credential.helper=` `core.askPass=` `fetch.bundleURI=`: a lazy fetch downloads `fetch.bundleURI` BEFORE any transport
     *    check (bundle-uri.c starts git-remote-https itself, and remote-curl fills credentials for a `user@` URL before curl's
     *    empty protocol list refuses), and a file-path bundle would unbundle INTO the repo. Command-line config is read last; an
     *    empty helper resets the helper list; an empty askPass skips the repo's core.askPass and SSH_ASKPASS (a GIT_ASKPASS in
     *    the user's own login env still wins: the user's program, and never asked for while the bundle URI is blank); an empty
     *    bundle URI fetches nothing (measured on Ubuntu 2.43.0 without layer 1: no helper, no objects/bundles/, objects
     *    unchanged; a ~2.40 git without the empty-URI check may still create an empty objects/bundles/ — no program, no objects).
     *    `fetch.bundleURI=` is the load-bearing blank (sec-0.5d: with a live URI each try leaves a 0-byte temp file).
     * Residual: a helper program found by name — a remote helper literally named `none` (`remote.<r>.vcs=none`), or
     * `git-remote-https` on a git built without it — that is either installed on the server (= exec already) or committed in the
     * repo AND reachable through an empty/`.` entry in the login PATH (any command typed in that folder shares that exposure).
     * Asserted on the bed + hop (run ids: contract D21/D22 MEASURED lines) by WsLiveIT t10 (transport canaries: layer 1 alone
     * and layer 2 alone block ext/file/ftp; the protocol keys alone miss ftp) and WsBundleIT t12 (bundle-URI canaries: layer 1
     * alone and keys + D22 + layer 2 block both; keys + layer 2 without the D22 blanks miss both — the credential row asserted
     * when git-remote-https exists on the host, recorded otherwise).
     */
    private const val NO_FETCH = "-c protocol.allow=never -c protocol.ext.allow=never -c protocol.file.allow=never " +
        "-c protocol.ssh.allow=never -c protocol.git.allow=never -c protocol.http.allow=never -c protocol.https.allow=never " +
        "-c credential.helper= -c core.askPass= -c fetch.bundleURI= "

    /**
     * The W-4 prefix. The folder is NOT inlined: every script first assigns it once (`d='<dir>'`, [setDir]) and the prefix
     * reads `-C "$d"`, so a 4 KiB path costs 4 KiB once, not once per git call (probeMany = 12 dirs × 6 calls would pass
     * Linux's 128 KiB single-argument limit, MAX_ARG_STRLEN, when sshd execs `$SHELL -c <command>`).
     * `GIT_ASKPASS=` (contract rev 5, sec-0.5d NIT 1, tools10): an empty GIT_ASKPASS is checked first by git's prompt code, so a
     * GIT_ASKPASS from the user's own login env, core.askPass and SSH_ASKPASS are all skipped and, with GIT_TERMINAL_PROMPT=0, a
     * credential prompt fails instead of running a program (defence in depth: under D22 + layer 1 no prompt is ever reached).
     */
    internal const val PREFIX: String =
        "env GIT_OPTIONAL_LOCKS=0 GIT_TERMINAL_PROMPT=0 GIT_ASKPASS= GIT_NO_LAZY_FETCH=1 GIT_ALLOW_PROTOCOL=none GIT_PAGER=cat PAGER=cat LC_ALL=C git --no-pager " +
            "-c core.fsmonitor=$FSMONITOR -c core.hooksPath=/dev/null -c core.untrackedCache=false -c diff.external= " +
            "-c color.ui=never -c log.showSignature=false -c core.quotePath=false -c diff.autoRefreshIndex=false " +
            NO_FETCH + "-C \"\$d\""

    /**
     * sec-0.5 G-2 (submodules). `status` and a worktree `diff` spawn `git status --porcelain=2` inside each populated submodule
     * to look for "modified content"; that child reads the SUBMODULE's own config + info/attributes, whose filter drivers
     * [FILTERS] never saw (it only lists the superproject's). `--ignore-submodules=dirty` compares only the recorded commit, so
     * no child runs (and, given on the command line, it overrides `.gitmodules` / `submodule.<n>.ignore` / `diff.ignoreSubmodules`).
     * `--submodule=short` on diff/show overrides a repo's `diff.submodule=diff|log`: `diff` would spawn `git diff` inside the
     * submodule WITHOUT our --no-textconv / --no-ext-diff (its own textconv drivers would run), `log` reads its objects.
     * Cost: changes inside a submodule's own files don't show in the parent's git view (open the submodule folder itself).
     */
    internal const val SUBMODULES = "--ignore-submodules=dirty"
    internal const val SUBMODULE_FORMAT = "--submodule=short"

    /** `d='<dir>'; ` for [dir] (validated). */
    private fun setDir(dir: String): String = "d=" + WsQuote.q(WsArgs.path(dir, "folder")) + "; "

    /** A repo-relative path (from porcelain status) as a top-anchored literal pathspec. */
    private fun pathspec(path: String): String {
        WsArgs.path(path)
        return WsQuote.q(":(top,literal)$path")
    }

    private const val NOGIT = "command -v git >/dev/null 2>&1 || { printf '@@nogit\\n'; exit 0; }; "

    /**
     * Filter-driver blanking (testbed05 F2, measured on git 2.54.1 + 2.43.0; REQUEST R2 in the design notes): `status`
     * and a worktree `diff` hash stat-dirty files through the repo's clean / long-running process filter, which a repo config
     * can point at any program — even when the attribute comes only from .git/info/attributes or core.attributesFile, which
     * GIT_ATTR_SOURCE doesn't cover. Reading the driver names runs nothing (`git config --name-only --get-regexp`); each one is
     * then blanked with `-c filter.<d>.clean= -c …smudge= -c …process= -c …required=false` passed as `"$@"` (required=false, or
     * a required driver fails the call with "clean filter … failed", rc 128). Names are split on LF only (`set -f`, IFS=LF:
     * spaces in a driver name can't dodge it). rev 3 §9 R2 name rules: the driver name (between "filter." and the last ".")
     * must match `^[A-Za-z0-9._-]{1,64}$` and at most [MAX_FILTER_DRIVERS] distinct drivers — otherwise the call stops with
     * [UNSAFE_FILTER] (exit 3) and nothing is blanked partially (a name holding '=' can't be blanked with -c anyway: git splits
     * -c at the first '='). The class check is `[ -n "${v##*[!A-Za-z0-9._-]*}" ]` (empty when v holds any other byte, or is
     * empty); distinct drivers are counted with a LF-framed seen list and a one-char-per-driver counter string (no arithmetic).
     * The loop's variables (nl fd k n v s cs) never reuse `d`, the repo dir [PREFIX] reads as `-C "$d"` (D9: `d=` is set once;
     * a first rev-3 draft reused `d` here and sent git to the last driver's name — caught by the IT's positive control).
     * Cost: a stat-dirty LFS / git-crypt file may show as changed ([GitStatus.filtersOff] tells the UI). Leaves the positional
     * parameters set; the scripts use no others.
     */
    private const val FILTERS = "nl=\$(printf '\\n_'); nl=\${nl%_}; " +
        "fd=\$($PREFIX config --name-only --get-regexp '^filter\\..*\\.(clean|smudge|process|required)\$' 2>/dev/null); " +
        "set --; set -f; IFS=\$nl; s=\$nl; cs=; for k in \$fd; do n=\${k%.*}; v=\${n#filter.}; " +
        "[ -n \"\${v##*[!A-Za-z0-9._-]*}\" ] && [ \"\${#v}\" -le 64 ] || { printf 'fatal: unsafe filter driver name\\n'; exit 3; }; " +
        "[ \"\${s#*\$nl\$v\$nl}\" = \"\$s\" ] && { s=\$s\$v\$nl; cs=x\$cs; " +
        "set -- \"\$@\" -c \"\$n.clean=\" -c \"\$n.smudge=\" -c \"\$n.process=\" -c \"\$n.required=false\"; }; done; unset IFS; set +f; " +
        "[ \"\${#cs}\" -le 16 ] || { printf 'fatal: unsafe filter driver name\\n'; exit 3; }; "

    /** rev 3 R2: more distinct filter drivers than this → refuse (mirrors the `-le 16` in [FILTERS]). */
    const val MAX_FILTER_DRIVERS = 16
    /** What [FILTERS] prints when it refuses (ui/git/model/GitModel.MARK maps it to plain words). */
    const val UNSAFE_FILTER = "fatal: unsafe filter driver name"

    /** [PREFIX] plus the blanked filter drivers (after [FILTERS]). */
    private const val PREFIX_F = "$PREFIX \"\$@\""

    /** One probe body (after [setDir]); prints @@top/@@err, @@head, @@oid, @@track, @@last, @@done. */
    private fun probeBody(): String {
        val p = PREFIX
        return "if t=\$($p rev-parse --show-toplevel 2>&1); then printf '@@top\\n%s\\n' \"\$t\"; " +
            "printf '@@head\\n'; $p symbolic-ref -q --short HEAD 2>/dev/null; " +
            "printf '@@oid\\n'; $p rev-parse -q --verify --short HEAD 2>/dev/null; " +
            "printf '@@track\\n'; if r=\$($p symbolic-ref -q HEAD 2>/dev/null); then $p for-each-ref " +
            "'--format=%(upstream:short)%09%(upstream:track)' \"\$r\" 2>/dev/null; fi; " +
            "printf '@@last\\n'; $p log -1 --no-color --no-show-signature '--format=%s%x1f%cr' 2>/dev/null; " +
            "else printf '@@err\\n%s\\n' \"\$t\"; fi; printf '@@done\\n'"
    }

    /** top-level, branch, upstream, ahead/behind, last commit. */
    fun probe(dir: String): WsCommand =
        WsCommand(WsQuote.wrap(NOGIT + setDir(dir) + probeBody()), TIMEOUT_MS, 64 * 1024, "git probe")

    /** Projects card: one exec for ≤ 12 dirs. */
    fun probeMany(dirs: List<String>): WsCommand {
        if (dirs.isEmpty()) throw WsArgError("folders", "no folders")
        if (dirs.size > MAX_PROBE_DIRS) throw WsArgError("folders", "at most $MAX_PROBE_DIRS folders")
        val sb = StringBuilder(NOGIT)
        dirs.forEachIndexed { i, d -> sb.append("printf '@@dir $i\\n'; ").append(setDir(d)).append(probeBody()).append("; ") }
        sb.append("printf '@@end\\n'")
        return WsCommand(WsQuote.wrap(sb.toString()), TIMEOUT_MS, 256 * 1024, "git probe ×${dirs.size}")
    }

    fun status(dir: String, untracked: Boolean): WsCommand {
        val p = PREFIX
        val script = NOGIT + setDir(dir) + "$p rev-parse --show-toplevel 2>&1 || exit \$?; " + FILTERS +
            "printf '@@filters %s\\n' \"\${#cs}\"; " +
            "printf '@@last\\n'; $p log -1 --no-color --no-show-signature '--format=%s%x1f%cr' 2>/dev/null; " +
            "printf '@@status\\n'; exec $PREFIX_F status --porcelain=v2 -z --branch $SUBMODULES --untracked-files=" + (if (untracked) "normal" else "no")
        return WsCommand(WsQuote.wrap(script), TIMEOUT_MS, MAX_STATUS_OUTPUT, "git status")
    }

    fun diff(dir: String, path: String, staged: Boolean): WsCommand {
        val script = NOGIT + setDir(dir) + FILTERS + "exec $PREFIX_F diff " + (if (staged) "--cached " else "") +
            "--no-color --no-ext-diff --no-textconv $SUBMODULES $SUBMODULE_FORMAT -- " + pathspec(path)
        return WsCommand(WsQuote.wrap(script), TIMEOUT_MS, MAX_DIFF, "git diff")
    }

    /**
     * cat with cap, shown as all-added: `head -c` of the file under the repo top (the path is relative to it).
     * sec-0.5 N-1 (contract rev 5, tools10): an untracked SYMLINK is never followed — `[ -L … ]` first; a link prints
     * [LINK_MARK] + its target (`readlink --`, no -f: the link's own text, nothing is resolved or opened) and exits
     * [LINK_EXIT] (head never exits 9), so a regular file whose text starts with the marker can't pass for a link.
     */
    fun untrackedFile(dir: String, path: String): WsCommand {
        val sd = setDir(dir)
        WsArgs.path(path)
        val rel = path.trimStart('/')
        if (rel.isEmpty()) throw WsArgError("path", "not a file path")
        val f = "\"\$t\"/" + WsQuote.q(rel)
        val script = NOGIT + sd + "t=\$($PREFIX rev-parse --show-toplevel) || exit \$?; " +
            "if [ -L $f ]; then printf '$LINK_MARK\\n'; readlink -- $f; exit $LINK_EXIT; fi; " +
            "exec head -c ${MAX_UNTRACKED + 1} -- $f"
        return WsCommand(WsQuote.wrap(script), TIMEOUT_MS, MAX_UNTRACKED + 1, "git untracked file")
    }

    /** N-1: first stdout line of [untrackedFile] for a symbolic link (then the link's target, as readlink prints it). */
    const val LINK_MARK = "@@symlink"
    /** N-1: [untrackedFile]'s exit status for a symbolic link. */
    const val LINK_EXIT = 9

    fun log(dir: String, n: Int = 50): WsCommand {
        val sd = setDir(dir)
        WsArgs.count(n, 1, MAX_LOG, "count")
        val script = NOGIT + sd + "exec $PREFIX log -n $n --no-color --no-show-signature '--format=$LOG_FORMAT'"
        return WsCommand(WsQuote.wrap(script), TIMEOUT_MS, 1 shl 20, "git log")
    }

    fun show(dir: String, commit: String): WsCommand {
        val sd = setDir(dir)
        val c = WsArgs.commit(commit)
        val script = NOGIT + sd + "exec $PREFIX show --no-color --no-ext-diff --no-textconv --no-show-signature $SUBMODULE_FORMAT --stat --patch " +
            "'--format=$LOG_FORMAT' " + WsQuote.q(c) + " --"
        return WsCommand(WsQuote.wrap(script), TIMEOUT_MS, MAX_SHOW, "git show")
    }
}

data class GitRepo(val top: String, val branch: String?, val detachedAt: String?, val upstream: String?, val ahead: Int?, val behind: Int?,
                   val lastSubject: String?, val lastRelTime: String?)

sealed class GitProbe {
    data class Repo(val repo: GitRepo) : GitProbe()
    object NotARepo : GitProbe()
    object NoGit : GitProbe()
    data class DubiousOwnership(val dir: String, val fixCommand: String) : GitProbe()
    /**
     * [text] = git's own words, or (1.2.44 C79-B, rev-vc90 NIT-4) Consolu's fallback text when git gave none — then [own]
     * says which fallback it is and [exit] carries git's exit code (null = none / a timeout). The screens decide by [own],
     * never by comparing [text]: git printing exactly "git failed" is git's text ([own] null).
     */
    data class Error(val text: String, val own: GitOwn? = null, val exit: Int? = null) : GitProbe()
}

/** 1.2.44 C79-B (rev-vc90 NIT-4): which of Consolu's own fallbacks a [GitProbe.Error] is (git gave no words). */
enum class GitOwn { NO_ANSWER, FAILED, TIMEOUT }

enum class GitArea { CONFLICT, STAGED, CHANGED, UNTRACKED }

data class GitEntry(val area: GitArea, val path: String, val origPath: String?, val code: String /* e.g. "M", "A", "D", "R", "UU" */)

/**
 * [filtersOff] (additive, rev 3 R2 / tools05 REQUEST 2): the status call blanked ≥ 1 repo filter driver (`@@filters N`, N > 0),
 * so the header can say "Filters such as Git LFS are off here, so their files may show as changed". False when the marker is
 * absent (older captures) or N = 0.
 */
data class GitStatus(val repo: GitRepo?, val entries: List<GitEntry>, val shownCap: Int, val total: Int, val filtersOff: Boolean = false)

data class GitCommit(val hash: String, val short: String, val author: String, val relTime: String, val subject: String)

/** Additive (ws-core05): `git show` split for the per-file collapsible view (W-9). */
data class GitShow(val commit: GitCommit?, val body: String, val stat: String, val files: List<GitFilePatch>)
data class GitFilePatch(val path: String, val patch: String)

/** Additive (ws-core05): git's English relative time ("3 hours ago") as parts the UI localises. */
data class GitRelTime(val amount: Int, val unit: Unit, val amount2: Int = 0, val unit2: Unit? = null) {
    enum class Unit { SECOND, MINUTE, HOUR, DAY, WEEK, MONTH, YEAR, FUTURE }
}

object GitParser {
    /**
     * 1.2.43 C78-B (phone report 1.2.42 finding 1): a memory bound only. git's message is kept up to this many UTF-16 units;
     * what the screen SHOWS is cut once, by GitErrorText (≤ 16 lines / ≤ 1,200 chars, ending 「…」). Was 400, which cut a
     * long error mid-word before that rule could run, so the 「…」 never showed.
     */
    const val MAX_TEXT = 8192

    /** Consolu's own words when git gave none (not git's text; the screen shows them as a localized body). */
    const val NO_ANSWER = "No answer from git"
    const val FAILED = "git failed"
    const val TIMEOUT = "git didn't answer in time"

    /** [s] kept to ≤ [MAX_TEXT] UTF-16 units, never splitting a surrogate pair. */
    fun kept(s: String): String {
        if (s.length <= MAX_TEXT) return s
        var cut = MAX_TEXT
        if (Character.isHighSurrogate(s[cut - 1])) cut--
        return s.substring(0, cut)
    }

    /**
     * 1.2.44 C79-C (rev-vc91 SHOULD-1): the escape strip scans at most this many UTF-16 units of git's raw text (a memory /
     * time bound; 8× [MAX_TEXT], so colour-heavy output still leaves a full 8 KB of words).
     */
    const val STRIP_SCAN = 65536

    /**
     * rev-vc90 NIT-1: ECMA-48 CSI (7-bit ESC [ and C1 U+009B) with any parameter / intermediate bytes, and OSC strings.
     * 1.2.45 C80-C (rev-vc92 SHOULD-1): FIRST, a lone ESC followed by another ESC or U+009B is dropped on its own (a terminal
     * cancels it), so `ESC ESC[0m[1] item` keeps `[1] item` instead of forming a new `ESC[1]`.
     * 1.2.46 C81-B (rev-vc92b NIT-2): a CSI cut short by another ESC / U+009B (`ESC[` or U+009B + params / intermediates, no
     * final byte yet) is dropped on its own too (a terminal cancels it), so `ESC[ ESC[0m1m tail` keeps `1m tail` and
     * `a U+009B ESC[0m b` keeps ` b` instead of the pieces forming a new sequence that eats text.
     */
    private val ESCAPES = Regex("\u001B(?=[\u001B\u009B])|\u001B\\[[0-?]*[ -/]*(?=[\u001B\u009B])|\u009B[0-?]*[ -/]*(?=[\u001B\u009B])|\u001B\\[[0-?]*[ -/]*[@-~]|\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)|\u009B[0-?]*[ -/]*[@-~]")

    /**
     * A sequence cut short at the end of the scanned prefix: ESC alone, ESC [ + params, U+009B + params (no final byte), or
     * (1.2.45 C80-B, rev-vc91b NIT-1) an OSC string `ESC ] …` with no BEL / ST yet (its ST's ESC may be the last unit).
     */
    private val PARTIAL_TAIL = Regex("(?:\u001B(?:\\[[0-?]*[ -/]*)?|\u009B[0-?]*[ -/]*|\u001B\\][^\u0007\u001B]*\u001B?)\$")

    /**
     * 1.2.45 C80-B (rev-vc91b NIT-3): the strip repeats until nothing changes (a backstop since C80-C's lone-ESC rule and
     * C81-B's cut-CSI rule; a nested OSC can still need many passes), so the parser's text and the card's second strip always agree. Bounded: at most this many passes, then
     * any ESC / U+009B still left is dropped on its own (only a deliberately nested input gets that far).
     */
    const val STRIP_PASSES = 16

    /**
     * 1.2.44 C79-C (rev-vc91 SHOULD-1): git's raw text with every ANSI escape sequence dropped — the first [STRIP_SCAN]
     * units only (surrogate-safe; a CSI cut short at that bound is dropped too), so a huge output can't blow memory.
     * Text without ESC / U+009B is returned unchanged (`[` in paths and git's own `?[31m` stay).
     */
    fun stripEscapes(s: String): String {
        var p = s
        if (p.length > STRIP_SCAN) {
            var cut = STRIP_SCAN
            if (Character.isHighSurrogate(p[cut - 1])) cut--
            p = PARTIAL_TAIL.replace(p.substring(0, cut), "")
        }
        var pass = 0
        while (pass < STRIP_PASSES) {
            val q = ESCAPES.replace(p, "")
            if (q.length == p.length) return q
            p = q
            pass++
        }
        return if (ESCAPES.containsMatchIn(p)) p.filter { it != '\u001B' && it != '\u009B' } else p
    }

    /**
     * 1.2.44 C79-C (rev-vc91 SHOULD-1): git's words as every card keeps them — escapes stripped FIRST, then the 8 KB memory
     * cut ([kept]), so a sequence straddling 8,192 never leaves "ESC[31" behind or eats the words after it.
     */
    fun gitText(s: String): String = kept(stripEscapes(s))

    /**
     * 1.2.44 C79-B (rev-vc90 NIT-4): one of Consolu's own fallbacks, typed. [GitProbe.Error.text] keeps the same words as
     * before ("No answer from git", "git failed (exit 128)", "git didn't answer in time": logs, copy), but the screens read
     * [GitProbe.Error.own] / [GitProbe.Error.exit]. A timeout never carries an exit code.
     */
    fun ownError(kind: GitOwn, exit: Int?): GitProbe.Error {
        val words = when (kind) { GitOwn.NO_ANSWER -> NO_ANSWER; GitOwn.FAILED -> FAILED; GitOwn.TIMEOUT -> TIMEOUT }
        val code = if (kind == GitOwn.TIMEOUT) null else exit
        return GitProbe.Error(if (code == null) words else "$words (exit $code)", kind, code)
    }

    /** One probe's sections (shared by [probe] and [probeMany]). */
    private fun probeOf(sec: Map<String, List<String>>, dir: String): GitProbe {
        sec["err"]?.let { return errorOf(it.joinToString("\n").trim(), dir) }
        val top = sec["top"]?.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return ownError(GitOwn.NO_ANSWER, null)
        val branch = sec["head"]?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        val oid = sec["oid"]?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        var upstream: String? = null; var ahead: Int? = null; var behind: Int? = null
        sec["track"]?.firstOrNull()?.let { l ->
            val tab = l.indexOf('\t')
            val up = (if (tab >= 0) l.substring(0, tab) else l).trim()
            if (up.isNotEmpty()) {
                upstream = up
                val tr = if (tab >= 0) l.substring(tab + 1).trim() else ""
                if (tr == "[gone]") { ahead = null; behind = null } else {
                    ahead = Regex("ahead (\\d+)").find(tr)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    behind = Regex("behind (\\d+)").find(tr)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                }
            }
        }
        val last = sec["last"]?.firstOrNull()
        val subject = last?.substringBefore(GitCommands.US)?.takeIf { last.isNotEmpty() }
        val rel = last?.takeIf { it.contains(GitCommands.US) }?.substringAfter(GitCommands.US)?.trim()?.takeIf { it.isNotEmpty() }
        return GitProbe.Repo(GitRepo(top, branch, if (branch == null) oid else null, upstream, ahead, behind, subject, rel))
    }

    internal fun errorOf(text: String, dir: String): GitProbe {
        val low = text.lowercase()
        return when {
            "dubious ownership" in low -> {
                // greedy to the line's last quote: git prints the path raw inside '…', so a path may itself hold a '
                val reported = Regex("dubious ownership in repository at '(.*)'\\s*$", RegexOption.MULTILINE).find(text)?.groupValues?.get(1)
                    ?.takeIf { it.startsWith("/") }
                val at = if (reported != null) realPath(reported, dir) else dir
                val fix = at?.let { WsTyped.gitSafeDirectory(it) }
                if (at != null && fix != null) GitProbe.DubiousOwnership(at, fix) else GitProbe.Error(gitText(text))
            }
            "not a git repository" in low -> GitProbe.NotARepo
            "must be run in a work tree" in low -> GitProbe.NotARepo
            else -> if (text.isEmpty()) ownError(GitOwn.FAILED, null) else GitProbe.Error(gitText(text))
        }
    }

    /**
     * git's message printer (usage.c vreportf) replaces every control byte except TAB and LF with '?', so a path holding one
     * arrives altered (measured on the bed, git 2.54.1: VT → '?'). One char for one char, so lengths match.
     */
    internal fun gitSanitized(s: String): String = buildString(s.length) {
        for (c in s) append(if ((c < ' ' && c != '\t' && c != '\n') || c == '\u007f') '?' else c)
    }

    /**
     * The real path behind git's [reported] one: itself when it holds no '?'; else the matching prefix of the folder we asked
     * about ([dir] = the repo top or a folder inside it) when that prefix sanitizes to [reported]; else null (unknown → no
     * typed fix, never a guessed safe.directory line).
     */
    internal fun realPath(reported: String, dir: String): String? {
        if ('?' !in reported) return reported
        if (dir.length >= reported.length && (dir.length == reported.length || dir[reported.length] == '/')) {
            val p = dir.substring(0, reported.length)
            if (gitSanitized(p) == reported) return p
        }
        return null
    }

    /** Lines between "@@name" markers (markers = "@@" + lower-case letters). */
    private fun sections(lines: List<String>): Map<String, List<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        var cur: MutableList<String>? = null
        for (l in lines) {
            if (l.length > 2 && l.startsWith("@@") && l.substring(2).all { it in 'a'..'z' }) {
                cur = ArrayList<String>().also { out[l.substring(2)] = it }; continue
            }
            cur?.add(l)
        }
        return out
    }

    fun probe(out: String, err: String, exit: Int?, dir: String): GitProbe {
        val lines = out.split('\n').map { it.trimEnd('\r') }
        if (lines.any { it == "@@nogit" }) return GitProbe.NoGit
        if (lines.none { it == "@@done" } && lines.none { it == "@@top" || it == "@@err" }) {
            val t = (out + "\n" + err).trim()
            return if (t.isEmpty()) (if (exit == null) ownError(GitOwn.TIMEOUT, null) else ownError(GitOwn.NO_ANSWER, exit))
            else errorOf(t, dir)
        }
        return probeOf(sections(lines), dir)
    }

    fun probeMany(out: String, dirs: List<String>): Map<String, GitProbe> {
        val lines = out.split('\n').map { it.trimEnd('\r') }
        val res = LinkedHashMap<String, GitProbe>()
        if (lines.any { it == "@@nogit" }) { dirs.forEach { res[it] = GitProbe.NoGit }; return res }
        var idx = -1
        var buf = ArrayList<String>()
        fun flush() {
            if (idx in dirs.indices) res[dirs[idx]] = if (buf.any { it == "@@done" }) probeOf(sections(buf), dirs[idx]) else ownError(GitOwn.NO_ANSWER, null)
        }
        for (l in lines) {
            if (l.startsWith("@@dir ")) { flush(); idx = l.substring(6).trim().toIntOrNull() ?: -1; buf = ArrayList(); continue }
            if (l == "@@end") { flush(); idx = -1; buf = ArrayList(); continue }
            buf.add(l)
        }
        flush()
        for (d in dirs) if (d !in res) res[d] = ownError(GitOwn.NO_ANSWER, null)
        return res
    }

    /**
     * [GitCommands.status] output: "<top>\n@@last\n<subject US rel>\n@@status\n" then porcelain v2 -z records. Paths are
     * decoded with SftpPaths (bytes that aren't UTF-8 stay as escapes; SftpPaths.display shows them). [GitStatus.total] =
     * every entry parsed; [GitStatus.entries] ≤ [GitCommands.STATUS_CAP]. A cut (exec cap) stream keeps the whole records.
     */
    fun status(out: ByteArray, exit: Int?): GitStatus {
        val mark = "@@status\n".toByteArray()
        val at = indexOf(out, mark)
        val headText = if (at >= 0) String(out, 0, at, Charsets.UTF_8) else ""
        val headLines = headText.split('\n')
        val top = headLines.firstOrNull()?.takeIf { it.isNotEmpty() && !it.startsWith("@@") }
        val lastIdx = headLines.indexOf("@@last")
        val last = if (lastIdx >= 0) headLines.getOrNull(lastIdx + 1) else null
        val subject = last?.substringBefore(GitCommands.US)?.takeIf { last.isNotEmpty() }
        val rel = last?.takeIf { it.contains(GitCommands.US) }?.substringAfter(GitCommands.US)?.trim()?.takeIf { it.isNotEmpty() }
        // the marker sits before @@last (a commit subject after it could read "@@filters 3")
        val filtersOff = headLines.take(if (lastIdx >= 0) lastIdx else headLines.size)
            .any { it.startsWith("@@filters ") && (it.substring(10).trim().toIntOrNull() ?: 0) > 0 }

        val entries = ArrayList<GitEntry>()
        var total = 0
        var oid: String? = null; var head: String? = null; var upstream: String? = null; var ahead: Int? = null; var behind: Int? = null
        if (at >= 0) {
            var p = at + mark.size
            fun next(): ByteArray? {
                if (p >= out.size) return null
                var e = p
                while (e < out.size && out[e] != 0.toByte()) e++
                if (e >= out.size) { p = out.size; return null } // cut record (no NUL): dropped
                val r = out.copyOfRange(p, e); p = e + 1; return r
            }
            fun add(e: GitEntry) { total++; if (entries.size < GitCommands.STATUS_CAP) entries.add(e) }
            while (true) {
                val rec = next() ?: break
                if (rec.isEmpty()) continue
                val t = rec[0].toInt().toChar()
                when (t) {
                    '#' -> {
                        val s = String(rec, Charsets.UTF_8)
                        when {
                            s.startsWith("# branch.oid ") -> oid = s.substring(13).trim()
                            s.startsWith("# branch.head ") -> head = s.substring(14).trim()
                            s.startsWith("# branch.upstream ") -> upstream = s.substring(18).trim()
                            s.startsWith("# branch.ab ") -> {
                                val m = Regex("\\+(\\d+) -(\\d+)").find(s)
                                ahead = m?.groupValues?.get(1)?.toIntOrNull(); behind = m?.groupValues?.get(2)?.toIntOrNull()
                            }
                        }
                    }
                    '1', '2' -> {
                        val fields = if (t == '1') 8 else 9
                        val (meta, path) = splitFields(rec, fields) ?: continue
                        val xy = meta.getOrNull(1) ?: continue
                        if (xy.length != 2) continue
                        var orig: String? = null
                        if (t == '2') orig = next()?.let { SftpPaths.decode(it) }
                        val x = xy[0]; val y = xy[1]
                        if (x != '.') add(GitEntry(GitArea.STAGED, path, orig, x.toString()))
                        if (y != '.') add(GitEntry(GitArea.CHANGED, path, if (x == '.') orig else null, y.toString()))
                    }
                    'u' -> {
                        val (meta, path) = splitFields(rec, 10) ?: continue
                        add(GitEntry(GitArea.CONFLICT, path, null, meta.getOrNull(1) ?: "UU"))
                    }
                    '?' -> if (rec.size > 2) add(GitEntry(GitArea.UNTRACKED, SftpPaths.decode(rec, 2, rec.size - 2), null, "?"))
                    else -> {} // '!' ignored entries (never asked for) and anything unknown
                }
            }
        }
        val repo = if (at < 0 || (top == null && head == null)) null else GitRepo(
            top = top ?: "", branch = head?.takeIf { it != "(detached)" },
            detachedAt = if (head == "(detached)") oid?.take(12) else null,
            upstream = upstream, ahead = if (upstream != null) ahead else null, behind = if (upstream != null) behind else null,
            lastSubject = subject, lastRelTime = rel,
        )
        @Suppress("UNUSED_VARIABLE") val ex = exit
        return GitStatus(repo, entries, GitCommands.STATUS_CAP, total, filtersOff)
    }

    /**
     * Additive: why a [GitCommands.status] / diff / log / show run produced no result — null when it worked (exit 0, or the
     * status marker arrived followed by git's "# branch." header). Same classes as [probe]: NoGit, NotARepo,
     * DubiousOwnership (with the typed fix), Error. Call it before [status]: a status whose git step failed after the marker
     * (exit ≠ 0, no header) is an Error here, never an empty "clean" repo.
     */
    fun failure(out: ByteArray, err: String, exit: Int?, dir: String): GitProbe? {
        val text = String(out, 0, minOf(out.size, 4096), Charsets.UTF_8)
        if (text.startsWith("@@nogit")) return GitProbe.NoGit
        val st = indexOf(out, "@@status\n".toByteArray())
        if (st >= 0) {
            // the marker came, but git status itself may still have failed (corrupt index, unreadable tree, …): with --branch
            // a working status always starts "# branch."; without it and with exit ≠ 0 (or no answer) it's git's error on stderr.
            // A capped / cut stream keeps its "# branch." header, so it still counts as a result.
            if (exit == 0) return null
            val from = st + 9
            if (out.size - from >= 9 && String(out, from, 9, Charsets.ISO_8859_1) == "# branch.") return null
            val e = err.trim()
            if (e.isEmpty()) return if (exit == null) ownError(GitOwn.TIMEOUT, null) else ownError(GitOwn.FAILED, exit)
            return errorOf(e, dir)
        }
        if (exit == 0) return null
        val t = (text.substringBefore("@@filters ").substringBefore("@@last") + "\n" + err).trim()
        if (t.isEmpty()) return if (exit == null) ownError(GitOwn.TIMEOUT, null) else ownError(GitOwn.FAILED, exit)
        return errorOf(t, dir)
    }

    /** Splits a porcelain record into [n] space-separated meta fields + the path (the rest, which may hold spaces). */
    private fun splitFields(rec: ByteArray, n: Int): Pair<List<String>, String>? {
        var p = 0; var count = 0
        val meta = ArrayList<String>(n)
        while (count < n) {
            var e = p
            while (e < rec.size && rec[e] != ' '.code.toByte()) e++
            if (e >= rec.size) return null
            meta.add(String(rec, p, e - p, Charsets.UTF_8)); p = e + 1; count++
        }
        if (p > rec.size) return null
        return meta to SftpPaths.decode(rec, p, rec.size - p)
    }

    private fun indexOf(b: ByteArray, pat: ByteArray): Int {
        outer@ for (i in 0..b.size - pat.size) {
            for (j in pat.indices) if (b[i + j] != pat[j]) continue@outer
            return i
        }
        return -1
    }

    fun log(out: String): List<GitCommit> {
        val res = ArrayList<GitCommit>()
        for (raw in out.split(GitCommands.RS)) {
            val r = raw.trimStart('\n', '\r')
            if (r.isEmpty()) continue
            val f = r.split(GitCommands.US, limit = 5)
            if (f.size < 5) continue
            if (!f[0].matches(Regex("^[0-9a-f]{7,64}$"))) continue
            res.add(GitCommit(f[0], f[1], f[2], f[3], f[4].trimEnd('\n')))
        }
        return res
    }

    /** Additive: splits [GitCommands.show] output into the header commit, the stat block and one patch per file. */
    fun show(out: String): GitShow {
        val rs = out.indexOf(GitCommands.RS)
        val commit = if (rs >= 0) log(out.substring(0, rs + 1)).firstOrNull() else null
        val rest = if (rs >= 0) out.substring(rs + 1).trimStart('\n') else out
        val firstDiff = Regex("(?m)^diff --(git|cc|combined) ").find(rest)?.range?.first ?: rest.length
        val stat = rest.substring(0, firstDiff).trimEnd().removePrefix("---").trim('\n')
        val files = ArrayList<GitFilePatch>()
        val starts = Regex("(?m)^diff --(git|cc|combined) ").findAll(rest).map { it.range.first }.toList()
        for ((i, s) in starts.withIndex()) {
            val e = if (i + 1 < starts.size) starts[i + 1] else rest.length
            val chunk = rest.substring(s, e)
            files.add(GitFilePatch(patchPath(chunk), chunk.trimEnd('\n')))
        }
        return GitShow(commit, "", stat, files)
    }

    /** The new-side path of one file patch ("+++ b/x", else the "diff --git a/x b/x" line, else "diff --cc x"). */
    internal fun patchPath(chunk: String): String {
        for (l in chunk.lineSequence().take(12)) {
            if (l.startsWith("+++ ") && l != "+++ /dev/null") return l.substring(4).removePrefix("b/").trim('"')
        }
        for (l in chunk.lineSequence().take(12)) if (l.startsWith("--- ") && l != "--- /dev/null") return l.substring(4).removePrefix("a/").trim('"')
        val first = chunk.lineSequence().first()
        return when {
            first.startsWith("diff --git ") -> first.substring(11).substringAfter(" b/", first.substring(11)).trim('"')
            first.startsWith("diff --cc ") -> first.substring(10).trim()
            first.startsWith("diff --combined ") -> first.substring(16).trim()
            else -> first
        }
    }

    /** Additive: "3 hours ago" / "2 years, 3 months ago" / "in the future" (git, LC_ALL=C) → parts; null if unknown. */
    fun relTime(s: String): GitRelTime? {
        val t = s.trim()
        if (t == "in the future") return GitRelTime(0, GitRelTime.Unit.FUTURE)
        val m = Regex("^(\\d+) (second|minute|hour|day|week|month|year)s?(?:, (\\d+) (month)s?)? ago$").matchEntire(t) ?: return null
        fun u(x: String) = GitRelTime.Unit.valueOf(x.uppercase())
        val a2 = m.groupValues[3].toIntOrNull() ?: 0
        return GitRelTime(m.groupValues[1].toInt(), u(m.groupValues[2]), a2, if (m.groupValues[4].isNotEmpty()) GitRelTime.Unit.MONTH else null)
    }

    /** Additive: true when [b] (an untracked file's first bytes) looks binary (a NUL in the first 8 KiB, as git decides). */
    fun isBinary(b: ByteArray): Boolean {
        val n = minOf(b.size, 8000)
        for (i in 0 until n) if (b[i] == 0.toByte()) return true
        return false
    }

    /**
     * N-1 (rev 5): [GitCommands.untrackedFile]'s answer for a symbolic link — exit [GitCommands.LINK_EXIT] AND the first line
     * [GitCommands.LINK_MARK] — as the link's target text (readlink's one trailing LF removed; "" when the server has no
     * readlink or it failed); null for anything else (a regular file's bytes, an error). The target is the server's raw text:
     * the screen shows it through its own display cleaning, never as a path to open.
     */
    fun untrackedLink(stdout: ByteArray, exit: Int?): String? {
        if (exit != GitCommands.LINK_EXIT) return null
        val mark = (GitCommands.LINK_MARK + "\n").toByteArray(Charsets.UTF_8)
        if (stdout.size < mark.size) return null
        for (i in mark.indices) if (stdout[i] != mark[i]) return null
        val t = String(stdout, mark.size, stdout.size - mark.size, Charsets.UTF_8)
        return if (t.endsWith("\n")) t.substring(0, t.length - 1) else t
    }
}
