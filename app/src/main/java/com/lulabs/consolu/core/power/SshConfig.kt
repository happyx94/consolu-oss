package com.lulabs.consolu.core.power

import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.HostField
import com.lulabs.consolu.core.model.KeyEntry
import com.lulabs.consolu.core.model.QuickConnect
import com.lulabs.consolu.core.model.Route

/*
 * `~/.ssh/config` import (0.4 lane data04, POWER_CONTRACT §3 + P-7). Pure Kotlin, no I/O: the caller hands in the text
 * (paste) or the text plus an [SshIncludeResolver] (SFTP mode). Private key files are never read: IdentityFile only
 * becomes a hint (KEY_FILE) and, when a Vault key's name equals the file's basename, HostAuth.Key (KEY_MATCHED).
 * Nothing is written anywhere: [SshConfigImport.plan] returns hosts for a preview; the UI saves the ones the user keeps.
 *
 * ssh_config(5) behaviour followed: case-insensitive keywords; `Key Value`, `Key=Value`, `Key = Value`; double/single
 * quotes; `\"` `\'` `\\` escapes (other backslashes literal, so Windows paths survive); `#` comments (whole line, or an
 * unquoted word starting with #); for each option the FIRST obtained value wins across blocks in file order (cumulative:
 * IdentityFile, LocalForward, DynamicForward, RemoteForward); ProxyJump and ProxyCommand compete (first one wins);
 * Host patterns `*` `?` `!negation` (matched case-insensitively — a deliberate superset of OpenSSH); `Host *` and lines
 * before the first Host apply to every alias; Match blocks are skipped (MATCH_SKIPPED); Include inside a Host block is
 * conditional on that block, like OpenSSH.
 *
 * Bounded work (lane secfix04, review-sec-0.4 I-1): a Host line has ≤ 256 patterns and the files ≤ 4,096 wildcard /
 * negated patterns in all (more → that Host line is skipped, BAD_LINE); aliases stop at 500; every pattern is lowercased
 * once and indexed ([SshConfigImport] matcher), and all glob work of one plan shares a step budget — a config that still
 * needs more ends as TOO_COMPLEX instead of freezing the phone. The UI runs parse + plan off the main thread.
 */

/** One `Keyword args…` line. [keyword] is lowercase; [rawKeyword] as written. */
class SshConfigOption(val keyword: String, val rawKeyword: String, val args: List<String>, val line: Int, val source: String) {
    override fun toString() = "$rawKeyword ${args.joinToString(" ")} ($source:$line)"
}

/**
 * A run of options under one condition. TOP = before the first Host line (applies to every alias); HOST = a Host line's
 * [patterns]; MATCH = skipped. [outer] = Host patterns of the blocks the Include(s) leading here sat in (all must match).
 */
class SshConfigBlock(
    val kind: Kind,
    val patterns: List<String>,
    val outer: List<List<String>>,
    val options: List<SshConfigOption>,
    val line: Int,
    val source: String,
) {
    enum class Kind { TOP, HOST, MATCH }

    fun appliesTo(alias: String): Boolean =
        kind != Kind.MATCH && SshPatterns.matchesList(alias, patterns) && outer.all { SshPatterns.matchesList(alias, it) }

    override fun toString() = "$kind ${patterns.joinToString(" ")} (${options.size} options, $source:$line)"
}

class ParsedSshConfig(val blocks: List<SshConfigBlock>, val includes: List<String>, val warnings: List<ImportWarning>)

/** A note for the import preview. [alias] null = about the whole file. [detail] never holds a secret (see ProxyCommand). */
class ImportWarning(val code: String, val alias: String?, val detail: String) {
    companion object {
        const val TOO_BIG = "TOO_BIG"
        const val TOO_MANY_HOSTS = "TOO_MANY_HOSTS"
        const val BAD_LINE = "BAD_LINE"
        const val MATCH_SKIPPED = "MATCH_SKIPPED"
        const val INCLUDE_PASTE = "INCLUDE_PASTE"
        const val INCLUDE_TOO_DEEP = "INCLUDE_TOO_DEEP"
        const val INCLUDE_TOO_MANY = "INCLUDE_TOO_MANY"
        const val INCLUDE_FAILED = "INCLUDE_FAILED"
        const val PROXYCOMMAND_UNSUPPORTED = "PROXYCOMMAND_UNSUPPORTED"
        const val SERVICE_TOKEN_IN_CONFIG = "SERVICE_TOKEN_IN_CONFIG"
        const val KEY_FILE = "KEY_FILE"
        const val KEY_MATCHED = "KEY_MATCHED"
        const val BIND_FORCED_LOOPBACK = "BIND_FORCED_LOOPBACK"
        const val REMOTE_FORWARD_UNSUPPORTED = "REMOTE_FORWARD_UNSUPPORTED"
        const val FORWARD_INVALID = "FORWARD_INVALID"
        const val FORWARD_UNSUPPORTED = "FORWARD_UNSUPPORTED"
        const val JUMP_UNKNOWN_HOP = "JUMP_UNKNOWN_HOP"
        const val JUMP_BAD_HOP = "JUMP_BAD_HOP"
        const val JUMP_TOO_MANY = "JUMP_TOO_MANY"
        const val JUMP_LOOP = "JUMP_LOOP"
        const val JUMP_NESTED = "JUMP_NESTED"
        const val BAD_VALUE = "BAD_VALUE"
        const val BAD_HOSTNAME = "BAD_HOSTNAME"
        const val HOSTNAME_TOKEN = "HOSTNAME_TOKEN"
        const val USER_TOKEN = "USER_TOKEN"
        /** secfix04 I-1: the patterns need more matching work than an import may spend; nothing was planned. */
        const val TOO_COMPLEX = "TOO_COMPLEX"
        /** secfix04 I-2: an included file's text looked like key material (dropped unread by the parser). */
        const val INCLUDE_KEY_SKIPPED = "INCLUDE_KEY_SKIPPED"
        /** secfix04 I-3: `ProxyCommand ssh … -W %h:%p hop` was read as jump hosts. */
        const val PROXYCOMMAND_AS_JUMP = "PROXYCOMMAND_AS_JUMP"
        /** secfix04 I-3: that ssh ProxyCommand's hop isn't in this file or in Hosts (no new host is made from it). */
        const val PROXYCOMMAND_HOP_UNKNOWN = "PROXYCOMMAND_HOP_UNKNOWN"
        /** secfix04 I-4: hidden / control characters were removed from the name. */
        const val NAME_HIDDEN_CHARS = "NAME_HIDDEN_CHARS"

        private val TEXT: Map<String, Pair<String, String>> = mapOf(
            TOO_BIG to ("The file is too big to import (256 KB max)" to "檔案太大，無法匯入（最多 256 KB）"),
            TOO_MANY_HOSTS to ("Only the first 500 hosts are imported" to "只會匯入前 500 台主機"),
            BAD_LINE to ("A line couldn't be read and was skipped" to "有一行無法讀取，已略過"),
            MATCH_SKIPPED to ("Match blocks aren't supported; their settings were skipped" to "不支援 Match 區塊，其中的設定已略過"),
            INCLUDE_PASTE to ("Include lines need the files themselves; import from the server to follow them" to "Include 需要讀取其他檔案；請改從伺服器匯入"),
            INCLUDE_TOO_DEEP to ("Include goes more than 3 files deep; the rest was skipped" to "Include 超過 3 層，其餘已略過"),
            INCLUDE_TOO_MANY to ("More than 16 included files; the rest were skipped" to "引入的檔案超過 16 個，其餘已略過"),
            INCLUDE_FAILED to ("An included file couldn't be read" to "無法讀取引入的檔案"),
            PROXYCOMMAND_UNSUPPORTED to ("This ProxyCommand isn't supported; the host connects directly" to "不支援這個 ProxyCommand；這台主機將直接連線"),
            SERVICE_TOKEN_IN_CONFIG to ("The service token in the config wasn't imported; add it in the host's settings" to "設定檔中的服務權杖未匯入；請在主機設定中加入"),
            KEY_FILE to ("Uses a key file; Consolu never reads key files — import the key into the Vault" to "使用金鑰檔案；Consolu 不會讀取金鑰檔案，請將金鑰匯入保管庫"),
            KEY_MATCHED to ("Uses the Vault key with the same name" to "使用保管庫中同名的金鑰"),
            BIND_FORCED_LOOPBACK to ("Forwards listen on this phone only (127.0.0.1)" to "轉送只在這支手機上監聽（127.0.0.1）"),
            REMOTE_FORWARD_UNSUPPORTED to ("Remote forwards (RemoteForward) aren't supported" to "不支援遠端轉送（RemoteForward）"),
            FORWARD_INVALID to ("A port forward couldn't be used and was skipped" to "有一個通訊埠轉送無法使用，已略過"),
            FORWARD_UNSUPPORTED to ("Socket-file forwards aren't supported" to "不支援通訊端檔案轉送"),
            JUMP_UNKNOWN_HOP to ("A jump host isn't in this file; it's added as a new host" to "有一台跳板主機不在這個檔案中，將新增為主機"),
            JUMP_BAD_HOP to ("A jump host couldn't be read; the host connects directly" to "無法讀取跳板主機；這台主機將直接連線"),
            JUMP_TOO_MANY to ("More than 3 jump hosts; the host connects directly" to "跳板主機超過 3 台；這台主機將直接連線"),
            JUMP_LOOP to ("The jump hosts go in a loop; the host connects directly" to "跳板主機形成迴圈；這台主機將直接連線"),
            JUMP_NESTED to ("A jump host can't itself use a jump chain; the host connects directly — put its hops in this chain instead" to
                "跳板主機本身不能再經由跳板主機連線；這台主機將直接連線，請改將它的跳板主機加入這條路線"),
            BAD_VALUE to ("A value couldn't be used and was skipped" to "有一個值無法使用，已略過"),
            BAD_HOSTNAME to ("The host name isn't valid" to "主機名稱無效"),
            HOSTNAME_TOKEN to ("The host name uses a % token Consolu can't fill in" to "主機名稱使用了 Consolu 無法填入的 % 代碼"),
            USER_TOKEN to ("The user name uses a % token; type the user" to "使用者名稱使用了 % 代碼，請輸入使用者"),
            TOO_COMPLEX to ("This file has too many host patterns to work out; nothing was imported" to "這個檔案的主機樣式太多，無法解析；未匯入任何主機"),
            INCLUDE_KEY_SKIPPED to ("An included file looked like a key and was skipped" to "有一個引入的檔案看起來像金鑰，已略過"),
            PROXYCOMMAND_AS_JUMP to ("Its ssh ProxyCommand was imported as jump hosts" to "它的 ssh ProxyCommand 已匯入為跳板主機"),
            PROXYCOMMAND_HOP_UNKNOWN to ("Its ProxyCommand goes through a host that isn't in this file or in Hosts; the host connects directly" to
                "它的 ProxyCommand 經由的主機不在這個檔案或主機清單中；這台主機將直接連線"),
            NAME_HIDDEN_CHARS to ("Hidden characters were removed from the name" to "已移除名稱中的隱藏字元"),
        )
    }

    /** Short sentence for the preview (EN / zh-TW). Append [detail] in the UI if useful. */
    fun message(zhTW: Boolean = false): String = TEXT[code]?.let { if (zhTW) it.second else it.first } ?: code

    override fun toString() = "$code${alias?.let { "[$it]" } ?: ""}${if (detail.isEmpty()) "" else ": $detail"}"
}

/** SFTP mode: expands one Include argument (glob, `~`, relative = under ~/.ssh) to files and reads them. Blocking. */
fun interface SshIncludeResolver {
    fun resolve(pattern: String, includingSource: String): List<SshIncludedFile>

    /**
     * Warning codes ([ImportWarning]) about the last [resolve] call, cleared by reading — e.g. INCLUDE_TOO_MANY when a
     * glob's folder listing was cut off (secfix04 I-5). Default: none.
     */
    fun takeWarnings(): List<String> = emptyList()
}

class SshIncludedFile(val path: String, val text: String)

/** Matching-work cap shared by one import's globs (secfix04 I-1). [left] counts glob steps still allowed. */
class GlobBudget(steps: Long) {
    var left: Long = steps
        internal set
}

/** Thrown by [SshPatterns.globLower] when its [GlobBudget] runs out; [SshConfigImport.plan] turns it into TOO_COMPLEX. */
class GlobBudgetExceeded : RuntimeException("ssh_config patterns need too much matching work")

/** OpenSSH-style host pattern lists. */
object SshPatterns {
    fun isWildcard(p: String) = p.indexOf('*') >= 0 || p.indexOf('?') >= 0

    /** `*` = any run, `?` = one char; case-insensitive. */
    fun glob(text: String, pattern: String): Boolean = globLower(text.lowercase(), pattern.lowercase(), null)

    /**
     * [glob] for inputs the caller already lowercased (secfix04 I-1: once per pattern, not per call). Each loop step
     * spends one unit of [budget] (null = unbounded) and throws [GlobBudgetExceeded] when none is left.
     */
    fun globLower(t: String, p: String, budget: GlobBudget?): Boolean {
        var ti = 0
        var pi = 0
        var star = -1
        var mark = 0
        while (ti < t.length) {
            if (budget != null && --budget.left < 0) throw GlobBudgetExceeded()
            if (pi < p.length && (p[pi] == '?' || p[pi] == t[ti])) { ti++; pi++ }
            else if (pi < p.length && p[pi] == '*') { star = pi; mark = ti; pi++ }
            else if (star >= 0) { pi = star + 1; mark++; ti = mark }
            else return false
        }
        while (pi < p.length && p[pi] == '*') pi++
        return pi == p.length
    }

    /** True when some positive pattern matches and no negated (`!`) pattern does. */
    fun matchesList(host: String, patterns: List<String>): Boolean {
        var positive = false
        for (raw in patterns) {
            val neg = raw.startsWith("!")
            val pat = if (neg) raw.substring(1) else raw
            if (glob(host, pat)) {
                if (neg) return false
                positive = true
            }
        }
        return positive
    }
}

object SshConfigParser {
    const val MAX_BYTES = 256 * 1024
    const val MAX_INCLUDE_DEPTH = 3
    const val MAX_INCLUDE_FILES = 16
    /** secfix04 I-1: patterns on one Host line; a longer line is skipped (BAD_LINE). */
    const val MAX_PATTERNS_PER_LINE = 256
    /** secfix04 I-1: wildcard (`*` `?`) + negated (`!`) Host patterns across all files; Host lines past it are skipped. */
    const val MAX_GLOB_PATTERNS = 4096
    /** secfix04: Include arguments followed per import (each one costs SFTP round trips); the rest → INCLUDE_TOO_MANY. */
    const val MAX_INCLUDE_ARGS = 64

    fun parse(text: String, source: String = "pasted"): ParsedSshConfig = parse(text, source, null)

    /**
     * secfix04 I-2: true when [text] looks like key material rather than a config — a PEM / OpenSSH / PuTTY private key,
     * an RFC 4716 block, or a public-key line (`ssh-…`, `ecdsa-…`, `sk-…`; authorized_keys / *.pub text). ssh_config has no
     * keyword starting like that. An included file that matches is dropped without being parsed or shown.
     */
    fun looksLikeKeyMaterial(text: String): Boolean {
        if (text.contains("PRIVATE KEY-----") || text.contains("PuTTY-User-Key-File") || text.contains("---- BEGIN SSH2")) return true
        var start = 0
        while (start <= text.length) {
            var end = text.indexOf('\n', start)
            if (end < 0) end = text.length
            var i = start
            while (i < end && (text[i] == ' ' || text[i] == '\t' || text[i] == '\uFEFF')) i++
            if (text.startsWith("ssh-", i) || text.startsWith("ecdsa-", i) || text.startsWith("sk-ssh-", i) ||
                text.startsWith("sk-ecdsa-", i) || text.startsWith("-----BEGIN ", i)) return true
            start = end + 1
        }
        return false
    }

    /** With [resolver] (SFTP mode) Include lines are followed (depth ≤ 3, ≤ 16 files, ≤ 256 KiB in all). */
    fun parse(text: String, source: String, resolver: SshIncludeResolver?): ParsedSshConfig {
        val st = State(resolver)
        val size = utf8Size(text)
        if (size > MAX_BYTES) {
            st.warn(ImportWarning.TOO_BIG, null, "$size")
            return st.result()
        }
        st.bytes = size
        parseFile(text, source, 0, emptyList(), false, st)
        return st.result()
    }

    private class State(val resolver: SshIncludeResolver?) {
        val blocks = ArrayList<SshConfigBlock>()
        val includes = ArrayList<String>()
        val warnings = ArrayList<ImportWarning>()
        var files = 0
        var bytes = 0
        var tooManyWarned = false
        /** secfix04 I-1: wildcard + negated Host patterns kept so far (≤ MAX_GLOB_PATTERNS). */
        var globPatterns = 0
        /** Include arguments followed so far (≤ MAX_INCLUDE_ARGS). */
        var includeArgs = 0
        fun warn(code: String, alias: String?, detail: String) { warnings.add(ImportWarning(code, alias, detail)) }
        fun result() = ParsedSshConfig(blocks.toList(), includes.toList(), warnings.toList())
    }

    private class Builder(
        val kind: SshConfigBlock.Kind, val patterns: List<String>, val outer: List<List<String>>, val line: Int,
        val source: String, val continuation: Boolean,
    ) {
        val options = ArrayList<SshConfigOption>()
        fun keep() = options.isNotEmpty() || (kind != SshConfigBlock.Kind.TOP && !continuation)
        fun build() = SshConfigBlock(kind, patterns, outer, options.toList(), line, source)
    }

    private fun parseFile(text: String, source: String, depth: Int, outer: List<List<String>>, underMatch: Boolean, st: State) {
        val startKind = when {
            underMatch -> SshConfigBlock.Kind.MATCH
            outer.isEmpty() -> SshConfigBlock.Kind.TOP
            else -> SshConfigBlock.Kind.HOST
        }
        var cur = Builder(startKind, listOf("*"), outer, 0, source, continuation = true)
        val body = if (text.startsWith("\uFEFF")) text.substring(1) else text
        var lineNo = 0
        for (raw in body.split('\n')) {
            lineNo++
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val words = tokenize(line)
            if (words == null) { st.warn(ImportWarning.BAD_LINE, null, "$source:$lineNo"); continue }
            if (words.isEmpty()) continue
            val rawKw = words[0]
            val args = words.subList(1, words.size).toList()
            when (val kw = rawKw.lowercase()) {
                "host" -> {
                    if (args.isEmpty()) { st.warn(ImportWarning.BAD_LINE, null, "$source:$lineNo"); continue }
                    if (cur.keep()) st.blocks.add(cur.build())
                    var globs = 0
                    for (a in args) if (a.startsWith("!") || SshPatterns.isWildcard(a)) globs++
                    cur = if (args.size > MAX_PATTERNS_PER_LINE || st.globPatterns + globs > MAX_GLOB_PATTERNS) {
                        // secfix04 I-1: too many patterns — the line is skipped: its block applies to nothing (like Match).
                        st.warn(ImportWarning.BAD_LINE, null, "$source:$lineNo")
                        Builder(SshConfigBlock.Kind.MATCH, emptyList(), outer, lineNo, source, false)
                    } else {
                        st.globPatterns += globs
                        Builder(if (underMatch) SshConfigBlock.Kind.MATCH else SshConfigBlock.Kind.HOST, args, outer, lineNo, source, false)
                    }
                }
                "match" -> {
                    if (cur.keep()) st.blocks.add(cur.build())
                    st.warn(ImportWarning.MATCH_SKIPPED, null, "$source:$lineNo")
                    cur = Builder(SshConfigBlock.Kind.MATCH, args, outer, lineNo, source, false)
                }
                "include" -> {
                    if (args.isEmpty()) { st.warn(ImportWarning.BAD_LINE, null, "$source:$lineNo"); continue }
                    st.includes.addAll(args)
                    val resolver = st.resolver
                    if (resolver == null) {
                        st.warn(ImportWarning.INCLUDE_PASTE, null, args.joinToString(" "))
                        continue
                    }
                    if (depth + 1 > MAX_INCLUDE_DEPTH) {
                        st.warn(ImportWarning.INCLUDE_TOO_DEEP, null, args.joinToString(" "))
                        continue
                    }
                    val ctxOuter = if (cur.kind == SshConfigBlock.Kind.HOST) cur.outer + listOf(cur.patterns) else cur.outer
                    val ctxMatch = cur.kind == SshConfigBlock.Kind.MATCH
                    // The current block is split only when an included file is actually parsed (secfix04: an Include
                    // that reads nothing no longer leaves one extra block per line for the matcher to walk).
                    var split = false
                    for (a in args) {
                        if (st.includeArgs >= MAX_INCLUDE_ARGS) {
                            if (!st.tooManyWarned) { st.warn(ImportWarning.INCLUDE_TOO_MANY, null, a); st.tooManyWarned = true }
                            break
                        }
                        st.includeArgs++
                        val files = try {
                            resolver.resolve(a, source)
                        } catch (e: Exception) {
                            st.warn(ImportWarning.INCLUDE_FAILED, null, a)
                            continue
                        } finally {
                            for (code in resolver.takeWarnings()) {
                                if (code == ImportWarning.INCLUDE_TOO_MANY) {
                                    if (!st.tooManyWarned) { st.warn(code, null, a); st.tooManyWarned = true }
                                } else st.warn(code, null, a)
                            }
                        }
                        for (f in files) {
                            if (st.files >= MAX_INCLUDE_FILES) {
                                if (!st.tooManyWarned) { st.warn(ImportWarning.INCLUDE_TOO_MANY, null, a); st.tooManyWarned = true }
                                break
                            }
                            val sz = utf8Size(f.text)
                            if (st.bytes + sz > MAX_BYTES) { st.warn(ImportWarning.TOO_BIG, null, f.path); break }
                            st.files++
                            st.bytes += sz
                            // secfix04 I-2 backstop (the SFTP resolver already drops these and counts them as key files).
                            if (looksLikeKeyMaterial(f.text)) { st.warn(ImportWarning.INCLUDE_KEY_SKIPPED, null, f.path); continue }
                            if (!split) { if (cur.keep()) st.blocks.add(cur.build()); split = true }
                            parseFile(f.text, f.path, depth + 1, ctxOuter, ctxMatch, st)
                        }
                    }
                    if (split) cur = Builder(cur.kind, cur.patterns, cur.outer, lineNo, source, continuation = true)
                }
                else -> cur.options.add(SshConfigOption(kw, rawKw, args, lineNo, source))
            }
        }
        if (cur.keep()) st.blocks.add(cur.build())
    }

    /**
     * Splits one non-comment line into keyword + arguments the way OpenSSH's readconf does: the keyword ends at
     * whitespace or '='; one '=' (with optional whitespace) may separate it from the arguments; arguments are split on
     * whitespace with "…" / '…' quoting and \" \' \\ (and "\ " outside quotes) escapes; an unquoted word starting with '#'
     * starts a comment. null = an unclosed quote.
     */
    internal fun tokenize(line: String): List<String>? {
        val s = line.trim()
        var i = 0
        while (i < s.length && !s[i].isWhitespace() && s[i] != '=') i++
        val kw = s.substring(0, i)
        if (kw.isEmpty()) return emptyList()
        while (i < s.length && s[i].isWhitespace()) i++
        if (i < s.length && s[i] == '=') {
            i++
            while (i < s.length && s[i].isWhitespace()) i++
        }
        val out = arrayListOf(kw)
        val sb = StringBuilder()
        while (i < s.length) {
            while (i < s.length && s[i].isWhitespace()) i++
            if (i >= s.length) break
            if (s[i] == '#') break
            sb.setLength(0)
            var quote = '\u0000'
            var started = false
            while (i < s.length) {
                val c = s[i]
                if (quote == '\u0000' && c.isWhitespace()) break
                if (c == '\\' && i + 1 < s.length) {
                    val n = s[i + 1]
                    if (n == '"' || n == '\'' || n == '\\' || (quote == '\u0000' && n == ' ')) {
                        sb.append(n); i += 2; started = true; continue
                    }
                }
                if (quote != '\u0000') {
                    if (c == quote) { quote = '\u0000'; i++; continue }
                    sb.append(c); i++; continue
                }
                if (c == '"' || c == '\'') { quote = c; started = true; i++; continue }
                sb.append(c); i++; started = true
            }
            if (quote != '\u0000') return null
            if (started) out.add(sb.toString())
        }
        return out
    }

    internal fun utf8Size(s: String): Int {
        var n = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            n += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { i++; 4 }
                else -> 3
            }
            i++
        }
        return n
    }
}

/** One host the import would add. [alias] = the Host-line name (or the ProxyJump text for a hop not in the file). */
class ImportItem(
    val alias: String,
    val host: Host,
    /** An existing host with the same route target and user: the preview leaves this row unchecked ("Already in Hosts"). */
    val duplicateOf: String?,
    val warnings: List<ImportWarning>,
    /** No User in the config: the preview asks for it inline (host.username is ""). */
    val needsUser: Boolean,
    /** true = created from a ProxyJump `user@host:port` entry that isn't a Host in the file. */
    val fromProxyJump: Boolean = false,
    /** Aliases of other items this one goes through (its Jump hops that are new hosts in this plan). */
    val viaAliases: List<String> = emptyList(),
    /**
     * secfix04 I-3: the config asked for a proxy (ProxyCommand / ProxyJump) Consolu couldn't use, so this host would
     * connect DIRECTLY. The preview leaves the row unchecked and says so on the row.
     */
    val downgraded: Boolean = false,
) {
    /** The host passes Host.validate() (a missing user excepted when [needsUser]). */
    val valid: Boolean
        get() = host.validate().none { !(needsUser && it.field == HostField.USERNAME) }

    override fun toString() = "ImportItem($alias -> ${host.address} ${host.route}${duplicateOf?.let { " dup=$it" } ?: ""}${if (needsUser) " needsUser" else ""}${if (downgraded) " downgraded" else ""} $warnings)"
}

/** What [ImportPlan.resolve] returns: hosts to save (plan order) + aliases added because a selected host goes through them. */
class ImportSelection(val hosts: List<Host>, val autoAdded: List<String>)

/**
 * [ignoredKeywords]: unknown keywords shaped like one (`[A-Za-z][A-Za-z0-9]{0,39}`) → count. [unreadableLines]: lines
 * whose first word isn't keyword-shaped (secfix04 I-2) — counted only, never echoed (could be key or other file text).
 */
class ImportPlan(
    val items: List<ImportItem>,
    val ignoredKeywords: Map<String, Int>,
    val warnings: List<ImportWarning>,
    val unreadableLines: Int = 0,
) {
    fun item(alias: String): ImportItem? = items.firstOrNull { it.alias == alias }

    /**
     * Hosts to save for the rows the user kept ([selected] aliases). [users] fills `needsUser` rows (alias → user).
     * A selected host's jump hops that are new in this plan are added even when unchecked (reported in autoAdded) —
     * otherwise its route would point at a host that doesn't exist.
     */
    fun resolve(selected: Collection<String>, users: Map<String, String> = emptyMap()): ImportSelection {
        val want = LinkedHashSet<String>()
        val auto = ArrayList<String>()
        fun add(alias: String, isAuto: Boolean) {
            if (!want.add(alias)) return
            if (isAuto) auto.add(alias)
            item(alias)?.viaAliases?.forEach { if (it !in selected) add(it, true) else add(it, false) }
        }
        for (a in selected) if (item(a) != null) add(a, false)
        val hosts = items.filter { it.alias in want }.map { item ->
            val u = users[item.alias]?.trim()
            if (!u.isNullOrEmpty()) item.host.copy(username = u) else item.host
        }
        return ImportSelection(hosts, auto)
    }
}

object SshConfigImport {
    const val MAX_HOSTS = 500
    /** secfix04 I-1: glob steps one plan may spend (a real config uses well under 1 %); more → TOO_COMPLEX. */
    const val MAX_GLOB_STEPS = 40_000_000L
    /** secfix04: nested hop drafts built at once (a hop's hop's …); deeper → JUMP_NESTED (bounds the recursion). */
    private const val MAX_BUILD_DEPTH = 8

    private val MAPPED = setOf(
        "hostname", "user", "port", "proxyjump", "proxycommand", "identityfile", "localforward", "dynamicforward",
        "remoteforward", "serveraliveinterval",
    )
    private val CUMULATIVE = setOf("identityfile", "localforward", "dynamicforward", "remoteforward")
    /** secfix04 I-1: IdentityFile / *Forward lines kept per host (OpenSSH: max 100 identity files). */
    const val MAX_PER_KEYWORD = 100

    /** The effective options for one alias: first value per keyword (cumulative ones keep all, in order). */
    private class Effective {
        val single = HashMap<String, SshConfigOption>()
        val multi = HashMap<String, MutableList<SshConfigOption>>()
        /** ProxyJump / ProxyCommand compete: the first one obtained wins. */
        var proxy: SshConfigOption? = null
    }

    private class Draft(val alias: String, val id: String, val fromProxyJump: Boolean) {
        var host: Host? = null
        val warnings = ArrayList<ImportWarning>()
        var needsUser = false
        var duplicateOf: String? = null
        val viaAliases = ArrayList<String>()
        var building = false
        var downgraded = false
    }

    /** secfix04 I-2: `[A-Za-z][A-Za-z0-9]{0,39}` — only such words are listed as "ignored keywords". */
    internal fun keywordShaped(k: String): Boolean {
        if (k.isEmpty() || k.length > 40) return false
        for (i in k.indices) {
            val c = k[i]
            val letter = c in 'a'..'z' || c in 'A'..'Z'
            if (!(letter || (i > 0 && c in '0'..'9'))) return false
        }
        return true
    }

    /**
     * secfix04 I-4: the name without control (Cc), format (Cf: bidi overrides like U+202E, zero-width characters),
     * line / paragraph separator or lone-surrogate characters, so a saved host can't look like another one.
     */
    internal fun cleanName(s: String): String {
        var i = 0
        var hidden = false
        while (i < s.length) { val cp = s.codePointAt(i); if (isHiddenNameChar(cp)) { hidden = true; break }; i += Character.charCount(cp) }
        if (!hidden) return s
        val sb = StringBuilder(s.length)
        i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (!isHiddenNameChar(cp)) sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return sb.toString().trim()
    }

    private fun isHiddenNameChar(cp: Int): Boolean = when (Character.getType(cp)) {
        Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt(),
        Character.SURROGATE.toInt() -> true
        else -> false
    }

    /** One Host pattern list, lowercased once and split by kind (secfix04 I-1). [stamp]/[memo] = per-alias cache. */
    private class Cond(patterns: List<String>) {
        val concrete = HashSet<String>()
        val wild: Array<String>
        val neg: Array<String>
        /** A plain `*` positive: matches every alias without a glob. */
        val any: Boolean
        var stamp = -1
        var memo = false

        init {
            val w = ArrayList<String>()
            val n = ArrayList<String>()
            var star = false
            for (raw in patterns) {
                if (raw.startsWith("!")) { n.add(raw.substring(1).lowercase()); continue }
                val p = raw.lowercase()
                when {
                    p == "*" -> star = true
                    SshPatterns.isWildcard(p) -> w.add(p)
                    else -> concrete.add(p)
                }
            }
            wild = w.toTypedArray()
            neg = n.toTypedArray()
            any = star
        }

        /** Only plain names: can match nothing but [concrete] (lets the matcher index the block by name). */
        val concreteOnly: Boolean get() = !any && wild.isEmpty()

        /** [SshPatterns.matchesList] for a lowercased alias. */
        fun matches(a: String, b: GlobBudget): Boolean {
            var pos = any || a in concrete
            if (!pos) for (p in wild) if (SshPatterns.globLower(a, p, b)) { pos = true; break }
            if (!pos) return false
            return !negMatches(a, b)
        }

        fun negMatches(a: String, b: GlobBudget): Boolean {
            for (p in neg) if (SshPatterns.globLower(a, p, b)) return true
            return false
        }
    }

    private class CBlock(val block: SshConfigBlock, val cond: Cond, val outer: Array<Cond>)

    /**
     * secfix04 I-1: the blocks with their conditions compiled once. Blocks made only of plain names are indexed by
     * name, so finding the blocks for one alias walks its own blocks + the wildcard ones, not the whole file; every
     * distinct pattern list is matched at most once per alias.
     */
    private class Matcher(blocks: List<SshConfigBlock>, val budget: GlobBudget) {
        private val cache = java.util.IdentityHashMap<List<String>, Cond>()
        val compiled: Array<CBlock>
        private val byName = HashMap<String, ArrayList<Int>>()
        private val general: IntArray
        private var stamp = 0

        private fun cond(p: List<String>): Cond = cache.getOrPut(p) { Cond(p) }

        init {
            compiled = Array(blocks.size) { i -> val b = blocks[i]; CBlock(b, cond(b.patterns), Array(b.outer.size) { cond(b.outer[it]) }) }
            val gen = ArrayList<Int>()
            for (i in compiled.indices) {
                val c = compiled[i].cond
                if (c.concreteOnly) {
                    for (name in c.concrete) byName.getOrPut(name) { ArrayList(2) }.add(i)
                } else gen.add(i)
            }
            general = gen.toIntArray()
        }

        private fun check(c: Cond, a: String): Boolean {
            if (c.stamp == stamp) return c.memo
            val v = c.matches(a, budget)
            c.stamp = stamp
            c.memo = v
            return v
        }

        /** Calls [f] for every block that applies to [aliasLower], in file order. */
        fun forEachApplying(aliasLower: String, f: (SshConfigBlock) -> Unit) {
            stamp++
            val named: List<Int> = byName[aliasLower] ?: emptyList()
            var x = 0
            var y = 0
            while (x < named.size || y < general.size) {
                val i = if (y >= general.size || (x < named.size && named[x] < general[y])) named[x++] else general[y++]
                val cb = compiled[i]
                if (applies(cb, aliasLower)) f(cb.block)
            }
        }

        private fun applies(cb: CBlock, a: String): Boolean {
            if (!check(cb.cond, a)) return false
            for (o in cb.outer) if (!check(o, a)) return false
            return true
        }
    }

    fun plan(cfg: ParsedSshConfig, existingHosts: List<Host>, existingKeys: List<KeyEntry>, newId: () -> String): ImportPlan {
        val planWarnings = ArrayList(cfg.warnings)
        val live = cfg.blocks.filter { it.kind != SshConfigBlock.Kind.MATCH }

        val ignored = LinkedHashMap<String, Int>()
        var unreadable = 0
        for (b in live) for (o in b.options) if (o.keyword !in MAPPED) {
            if (keywordShaped(o.rawKeyword)) ignored[o.keyword] = (ignored[o.keyword] ?: 0) + 1 else unreadable++
        }

        val budget = GlobBudget(MAX_GLOB_STEPS)
        try {
            val matcher = Matcher(live, budget)
            // Concrete aliases, in file order, first spelling kept. A plain name always matches itself, so only the
            // line's negated patterns (and the Include context's patterns) are tested; the scan stops at 500.
            val aliases = LinkedHashMap<String, String>() // lower -> as written
            var more = false
            scan@ for (cb in matcher.compiled) {
                if (cb.block.kind != SshConfigBlock.Kind.HOST) continue
                for (p in cb.block.patterns) {
                    if (p.isEmpty() || p.startsWith("!") || SshPatterns.isWildcard(p)) continue
                    val lower = p.lowercase()
                    if (aliases.containsKey(lower)) continue
                    if (cb.cond.negMatches(lower, budget)) continue
                    var outerOk = true
                    for (o in cb.outer) if (!o.matches(lower, budget)) { outerOk = false; break }
                    if (!outerOk) continue
                    if (aliases.size >= MAX_HOSTS) { more = true; break@scan }
                    aliases[lower] = p
                }
            }

            val drafts = LinkedHashMap<String, Draft>() // key = lower alias / "hop:" + lower text
            val ctx = Ctx(matcher, aliases, drafts, existingHosts, existingKeys, newId)
            var overLimit = more
            for ((lower, alias) in aliases) {
                if (drafts.size >= MAX_HOSTS) { overLimit = true; break }
                ctx.draftForAlias(lower, alias)
            }
            if (overLimit || drafts.size > MAX_HOSTS) {
                planWarnings.add(ImportWarning(ImportWarning.TOO_MANY_HOSTS, null, if (more) "${aliases.size}+" else "${aliases.size}"))
            }
            val items = drafts.values.take(MAX_HOSTS).mapNotNull { d ->
                val h = d.host ?: return@mapNotNull null
                ImportItem(d.alias, h, d.duplicateOf, d.warnings.toList(), d.needsUser, d.fromProxyJump, d.viaAliases.toList(), d.downgraded)
            }
            return ImportPlan(items, ignored, planWarnings, unreadable)
        } catch (e: GlobBudgetExceeded) {
            planWarnings.add(ImportWarning(ImportWarning.TOO_COMPLEX, null, ""))
            return ImportPlan(emptyList(), ignored, planWarnings, unreadable)
        }
    }

    private class Ctx(
        val matcher: Matcher,
        val aliases: Map<String, String>,
        val drafts: LinkedHashMap<String, Draft>,
        val existingHosts: List<Host>,
        val existingKeys: List<KeyEntry>,
        val newId: () -> String,
    ) {
        /** Drafts being built right now (a hop's hop …); bounded by MAX_BUILD_DEPTH. */
        var depth = 0

        fun effective(alias: String): Effective {
            val e = Effective()
            matcher.forEachApplying(alias.lowercase()) { b ->
                for (o in b.options) {
                    val k = o.keyword
                    when {
                        k == "proxyjump" || k == "proxycommand" -> if (e.proxy == null) e.proxy = o
                        k in CUMULATIVE -> {
                            // secfix04 I-1: at most 100 per keyword per host (OpenSSH's own identity-file cap) — 4,096
                            // `Host *` blocks × 500 hosts would otherwise mean millions of warnings in memory.
                            val l = e.multi.getOrPut(k) { ArrayList() }
                            if (l.size < MAX_PER_KEYWORD) l.add(o)
                        }
                        k in MAPPED -> e.single.putIfAbsent(k, o)
                    }
                }
            }
            return e
        }

        fun draftForAlias(lower: String, alias: String): Draft {
            drafts[lower]?.let { return it }
            val d = Draft(alias, newId(), fromProxyJump = false)
            drafts[lower] = d
            d.building = true
            depth++
            try {
                build(d, alias)
            } finally {
                depth--
                d.building = false
            }
            return d
        }

        private fun warn(d: Draft, code: String, detail: String = "") = d.warnings.add(ImportWarning(code, d.alias, detail))

        private fun build(d: Draft, alias: String) {
            val e = effective(alias)
            // HostName (%h = alias, %% = %), default = the alias itself.
            var hostname = alias
            val rawHostname = e.single["hostname"]?.args?.firstOrNull()
            if (rawHostname != null) {
                val x = expandTokens(rawHostname, alias, alias)
                if (x == null) warn(d, ImportWarning.HOSTNAME_TOKEN, rawHostname) else hostname = x
            }
            if (QuickConnect.validateHostname(hostname) is QuickConnect.Result.Err) warn(d, ImportWarning.BAD_HOSTNAME, hostname)
            var port = 22
            val rawPort = e.single["port"]?.args?.firstOrNull()
            if (rawPort != null) {
                val v = rawPort.toIntOrNull()
                if (v == null || v !in 1..65535) warn(d, ImportWarning.BAD_VALUE, "Port $rawPort") else port = v
            }
            var user = ""
            val rawUser = e.single["user"]?.args?.firstOrNull()
            if (rawUser != null) {
                if (rawUser.contains('%')) warn(d, ImportWarning.USER_TOKEN, rawUser)
                else if (QuickConnect.validateUsername(rawUser, required = true) != null) warn(d, ImportWarning.BAD_VALUE, "User")
                else user = rawUser
            }
            d.needsUser = user.isEmpty()
            var keepAlive: Int? = null
            val rawAlive = e.single["serveraliveinterval"]?.args?.firstOrNull()
            if (rawAlive != null) {
                val v = rawAlive.toIntOrNull()
                if (v == null || v < 0) warn(d, ImportWarning.BAD_VALUE, "ServerAliveInterval $rawAlive") else keepAlive = v.coerceAtMost(3600)
            }
            val auth = authFor(d, e.multi["identityfile"].orEmpty())
            val forwards = forwardsFor(d, e)
            if (e.multi["remoteforward"].orEmpty().isNotEmpty()) warn(d, ImportWarning.REMOTE_FORWARD_UNSUPPORTED, "${e.multi["remoteforward"]!!.size}")
            // Placeholder so a hop loop that comes back here sees a host (Direct) while the route is worked out.
            val name = cleanName(alias)
            if (name != alias) warn(d, ImportWarning.NAME_HIDDEN_CHARS)
            var host = Host(
                id = d.id, name = name.ifEmpty { hostname }, hostname = hostname, port = port, username = user, auth = auth,
                keepAliveSec = keepAlive, forwards = forwards,
            )
            d.host = host
            val route = routeFor(d, alias, hostname, e.proxy)
            host = host.copy(route = route)
            d.host = host
            d.duplicateOf = existingHosts.firstOrNull { sameServer(host, it) }?.id
        }

        private fun authFor(d: Draft, files: List<SshConfigOption>): HostAuth {
            var auth: HostAuth = HostAuth.AskEveryTime
            for (o in files) {
                val path = o.args.firstOrNull() ?: continue
                if (path.equals("none", ignoreCase = true)) continue
                warn(d, ImportWarning.KEY_FILE, path)
                if (auth != HostAuth.AskEveryTime) continue
                val base = path.substringAfterLast('/').substringAfterLast('\\')
                val stem = base.substringBeforeLast('.', base)
                val k = existingKeys.firstOrNull { it.name.trim().equals(base, ignoreCase = true) }
                    ?: existingKeys.firstOrNull { stem != base && it.name.trim().equals(stem, ignoreCase = true) }
                if (k != null) {
                    auth = HostAuth.Key(k.id)
                    warn(d, ImportWarning.KEY_MATCHED, k.name)
                }
            }
            return auth
        }

        private fun forwardsFor(d: Draft, e: Effective): List<ForwardSpec> {
            val out = ArrayList<ForwardSpec>()
            val ports = HashSet<Int>()
            var forced = false
            fun addSpec(f: ForwardSpec, text: String) {
                if (f.validate().isNotEmpty()) { warn(d, ImportWarning.FORWARD_INVALID, text); return }
                if (!ports.add(f.bindPort)) { warn(d, ImportWarning.FORWARD_INVALID, text); return }
                if (out.size >= ForwardSpec.MAX_PER_HOST) { warn(d, ImportWarning.FORWARD_INVALID, text); return }
                out.add(f)
            }
            for (o in e.multi["localforward"].orEmpty()) {
                val text = o.args.joinToString(" ")
                if (o.args.size < 2) { warn(d, ImportWarning.FORWARD_INVALID, text); continue }
                val listen = Forwards.parseListen(o.args[0])
                if (o.args[0].startsWith("/") || o.args[1].startsWith("/")) { warn(d, ImportWarning.FORWARD_UNSUPPORTED, text); continue }
                val dest = Forwards.parseConnect(o.args[1])
                if (listen == null || dest == null) { warn(d, ImportWarning.FORWARD_INVALID, text); continue }
                if (!Forwards.isLoopbackBind(listen.first)) forced = true
                addSpec(ForwardSpec(newId(), ForwardKind.LOCAL, listen.second, dest.first, dest.second), text)
            }
            for (o in e.multi["dynamicforward"].orEmpty()) {
                val text = o.args.joinToString(" ")
                if (o.args.isEmpty() || o.args[0].startsWith("/")) { warn(d, ImportWarning.FORWARD_INVALID, text); continue }
                val listen = Forwards.parseListen(o.args[0])
                if (listen == null) { warn(d, ImportWarning.FORWARD_INVALID, text); continue }
                if (!Forwards.isLoopbackBind(listen.first)) forced = true
                addSpec(ForwardSpec(newId(), ForwardKind.DYNAMIC, listen.second), text)
            }
            if (forced) warn(d, ImportWarning.BIND_FORCED_LOOPBACK)
            return out
        }

        private fun routeFor(d: Draft, alias: String, hostname: String, proxy: SshConfigOption?): Route {
            if (proxy == null || proxy.args.isEmpty()) return Route.Direct
            if (proxy.args.size == 1 && proxy.args[0].equals("none", ignoreCase = true)) return Route.Direct
            val r = if (proxy.keyword == "proxycommand") commandRoute(d, alias, hostname, proxy.args)
                else jumpRoute(d, alias, proxy.args.joinToString("").split(',').map { it.trim() }.filter { it.isNotEmpty() }, allowNew = true)
            // secfix04 I-3: a proxy was asked for but couldn't be used → this host would dial its address directly.
            if (r == Route.Direct) d.downgraded = true
            return r
        }

        private fun commandRoute(d: Draft, alias: String, hostname: String, args: List<String>): Route {
            // secfix04 I-3: the classic `ssh … -W %h:%p bastion` (optionally with -J) = jump hosts, when every hop is a
            // Host in this file or a saved host — never a new host made up from a command line.
            val sshHops = SshProxyCommand.hops(args)
            if (sshHops != null) {
                val r = jumpRoute(d, alias, sshHops, allowNew = false)
                if (r is Route.Jump) warn(d, ImportWarning.PROXYCOMMAND_AS_JUMP)
                return r
            }
            val cf = Cloudflared.recognize(args)
            if (cf == null) {
                // Only the program's name: a ProxyCommand line can carry passwords / tokens.
                warn(d, ImportWarning.PROXYCOMMAND_UNSUPPORTED, Cloudflared.programName(args.first()))
                return Route.Direct
            }
            if (cf.hasServiceToken) warn(d, ImportWarning.SERVICE_TOKEN_IN_CONFIG)
            val target = cf.hostname?.let { expandTokens(it, hostname, alias) }
            if (target == null) {
                warn(d, ImportWarning.PROXYCOMMAND_UNSUPPORTED, "cloudflared")
                return Route.Direct
            }
            val v = QuickConnect.validateHostname(target)
            if (v !is QuickConnect.Result.Ok || v.target.isIp) {
                warn(d, ImportWarning.BAD_HOSTNAME, target)
                return Route.Direct
            }
            return Route.CloudflareAccess(v.target.hostname, AccessAuth.BrowserSignIn)
        }

        /** [hops] = ProxyJump entries in order. [allowNew] false = a hop must be a Host here or a saved host (ProxyCommand). */
        private fun jumpRoute(d: Draft, alias: String, hops: List<String>, allowNew: Boolean): Route {
            val chain = ArrayList<String>()
            val viaMark = d.viaAliases.size
            fun giveUp(): Route {
                while (d.viaAliases.size > viaMark) d.viaAliases.removeAt(d.viaAliases.size - 1)
                return Route.Direct
            }
            // Each entry is one hop: more than 3 is refused before any of them is looked up (no 500 drafts from one line).
            if (hops.size > Route.Jump.MAX_HOPS) { warn(d, ImportWarning.JUMP_TOO_MANY, "${hops.size}"); return giveUp() }
            for (hopText in hops) {
                val ids = hopChain(d, alias, hopText, allowNew) ?: return giveUp()
                for (id in ids) {
                    if (id == d.id || id in chain) { warn(d, ImportWarning.JUMP_LOOP, hopText); return giveUp() }
                    chain.add(id)
                }
            }
            if (chain.isEmpty()) return giveUp()
            if (chain.size > Route.Jump.MAX_HOPS) { warn(d, ImportWarning.JUMP_TOO_MANY, "${chain.size}"); return giveUp() }
            return Route.Jump(chain)
        }

        /** Host ids for one ProxyJump entry (one hop; a hop that itself uses Jump is refused, P-5), or null = give up. */
        private fun hopChain(d: Draft, alias: String, hopText: String, allowNew: Boolean): List<String>? {
            val parsed = QuickConnect.parse(hopText)
            if (parsed !is QuickConnect.Result.Ok) { warn(d, ImportWarning.JUMP_BAD_HOP, hopText); return null }
            val t = parsed.target
            val hopAlias = aliases[t.hostname.lowercase()] ?: aliases[hopText.substringAfterLast('@').substringBefore(':').lowercase()]
            if (hopAlias != null) {
                if (hopAlias.equals(alias, ignoreCase = true)) { warn(d, ImportWarning.JUMP_LOOP, hopText); return null }
                val known = drafts[hopAlias.lowercase()]
                val hd = when {
                    known != null && known.building -> { warn(d, ImportWarning.JUMP_LOOP, hopText); return null }
                    known != null -> known
                    // A hop's hop's … deeper than 8: refused like a nested chain (bounds the recursion; secfix04).
                    depth >= MAX_BUILD_DEPTH -> { warn(d, ImportWarning.JUMP_NESTED, hopText); return null }
                    drafts.size >= MAX_HOSTS -> { warn(d, ImportWarning.JUMP_BAD_HOP, hopText); return null }
                    else -> draftForAlias(hopAlias.lowercase(), hopAlias)
                }
                val hh = hd.host ?: return null
                val userDiffers = t.username != null && t.username != hh.username
                val portDiffers = t.portExplicit && t.port != hh.port
                if (!userDiffers && !portDiffers) {
                    val dupId = hd.duplicateOf
                    if (dupId != null) {
                        val ex = existingHosts.first { it.id == dupId }
                        return hopRef(d, hopText, ex.id, ex.route)
                    }
                    val ref = hopRef(d, hopText, hd.id, hh.route) ?: return null
                    d.viaAliases.add(hd.alias)
                    return ref
                }
                // `admin@bastion:2200` where bastion is a Host: a variant of it with that user/port.
                val variant = hh.copy(username = t.username ?: hh.username, port = if (t.portExplicit) t.port else hh.port)
                if (variant.route is Route.Jump) { warn(d, ImportWarning.JUMP_NESTED, hopText); return null }
                return newHop(d, hopText, variant, hd.needsUser && t.username == null)
            }
            // Not a Host in this file: an existing saved host with that address, else a new host (ProxyJump only).
            val probe = Host(id = "", name = cleanName(hopText).ifEmpty { t.hostname }, hostname = t.hostname, port = t.port, username = t.username ?: "")
            existingHosts.firstOrNull { sameServer(probe, it) }?.let { return hopRef(d, hopText, it.id, it.route) }
            if (!allowNew) { warn(d, ImportWarning.PROXYCOMMAND_HOP_UNKNOWN, hopText); return null }
            return newHop(d, hopText, probe, t.username == null)
        }

        private fun newHop(d: Draft, hopText: String, template: Host, needsUser: Boolean): List<String>? {
            val key = "hop:" + hopText.lowercase()
            val existingDraft = drafts[key]
            val hd = existingDraft ?: Draft(hopText, newId(), fromProxyJump = true).also { nd ->
                if (drafts.size >= MAX_HOSTS) return null
                val h = template.copy(id = nd.id, name = cleanName(hopText).ifEmpty { template.hostname }, forwards = emptyList())
                nd.host = h
                nd.needsUser = needsUser
                nd.warnings.add(ImportWarning(ImportWarning.JUMP_UNKNOWN_HOP, hopText, hopText))
                nd.duplicateOf = existingHosts.firstOrNull { sameServer(h, it) }?.id
                drafts[key] = nd
            }
            if (existingDraft == null) warn(d, ImportWarning.JUMP_UNKNOWN_HOP, hopText)
            val dupId = hd.duplicateOf
            if (dupId != null) {
                val ex = existingHosts.first { it.id == dupId }
                return hopRef(d, hopText, ex.id, ex.route)
            }
            val ref = hopRef(d, hopText, hd.id, hd.host!!.route) ?: return null
            d.viaAliases.add(hd.alias)
            return ref
        }

        /** The hop as a one-element chain; null (+ JUMP_NESTED) when the hop itself goes through jump hosts (P-5: not allowed). */
        private fun hopRef(d: Draft, hopText: String, id: String, route: Route): List<String>? {
            if (route is Route.Jump) { warn(d, ImportWarning.JUMP_NESTED, hopText); return null }
            return listOf(id)
        }
    }

    /**
     * `%h` → [host], `%n` → [alias], `%%` → `%`; null when another token is used (Consolu can't fill it in).
     */
    internal fun expandTokens(s: String, host: String, alias: String): String? {
        if (s.indexOf('%') < 0) return s
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '%') { sb.append(c); i++; continue }
            if (i + 1 >= s.length) return null
            when (s[i + 1]) {
                'h' -> sb.append(host)
                'n' -> sb.append(alias)
                '%' -> sb.append('%')
                else -> return null
            }
            i += 2
        }
        return sb.toString()
    }

    /** Same server as an existing host: same route kind and target (+ port), and the same user unless [a] has none. */
    fun sameServer(a: Host, b: Host): Boolean {
        fun norm(h: String) = QuickConnect.toAsciiHost(h) ?: h.trim().lowercase()
        val sameTarget = when (val ra = a.route) {
            is Route.CloudflareAccess -> (b.route as? Route.CloudflareAccess)?.let { norm(it.accessHostname) == norm(ra.accessHostname) } == true
            is Route.Direct -> b.route is Route.Direct && b.port == a.port && norm(b.hostname) == norm(a.hostname)
            is Route.Jump -> b.route is Route.Jump && b.port == a.port && norm(b.hostname) == norm(a.hostname)
        }
        return sameTarget && (a.username.isEmpty() || a.username == b.username)
    }
}

/** LocalForward / DynamicForward argument parsing (OpenSSH `[bind:]port`, `host:port`, `[v6]:port`, `host/port`). */
internal object Forwards {
    /** `port`, `bind:port`, `[v6]:port`, `bind/port`, `*:port`, `:port` → (bind or null, port). */
    fun parseListen(s: String): Pair<String?, Int>? {
        if (s.isEmpty()) return null
        if (s.all { it in '0'..'9' }) return port(s)?.let { null to it }
        val (h, p) = splitHostPort(s) ?: return null
        val pn = port(p) ?: return null
        return h to pn
    }

    /** `host:port`, `[v6]:port`, `host/port` → (host, port). */
    fun parseConnect(s: String): Pair<String, Int>? {
        val (h, p) = splitHostPort(s) ?: return null
        if (h.isEmpty()) return null
        val pn = port(p) ?: return null
        return h to pn
    }

    fun isLoopbackBind(bind: String?): Boolean {
        if (bind == null) return true // no address = OpenSSH's default (GatewayPorts no) = loopback
        val b = bind.lowercase()
        return b == "localhost" || b == "::1" || b == "127.0.0.1" || (b.startsWith("127.") && b.count { it == '.' } == 3)
    }

    private fun port(p: String): Int? = if (p.isEmpty() || p.length > 5 || !p.all { it in '0'..'9' }) null else p.toInt().takeIf { it in 0..65535 }

    private fun splitHostPort(s: String): Pair<String, String>? {
        if (s.startsWith("[")) {
            val close = s.indexOf(']')
            if (close < 0 || close + 1 >= s.length || s[close + 1] != ':') return null
            return s.substring(1, close) to s.substring(close + 2)
        }
        val slash = s.lastIndexOf('/')
        if (slash >= 0) return s.substring(0, slash) to s.substring(slash + 1)
        val colons = s.count { it == ':' }
        if (colons != 1) return null
        val i = s.indexOf(':')
        return s.substring(0, i) to s.substring(i + 1)
    }
}

/** Recognises `cloudflared access ssh --hostname X` ProxyCommands (any path, `.exe`, quoted, `--hostname=X`, `-hostname`). */
internal object Cloudflared {
    class Match(val hostname: String?, val hasServiceToken: Boolean)

    fun programName(first: String): String = first.substringAfterLast('/').substringAfterLast('\\').take(40)

    fun recognize(args: List<String>): Match? {
        if (args.isEmpty()) return null
        val prog = programName(args[0]).lowercase().removeSuffix(".exe")
        if (prog != "cloudflared") return null
        val rest = args.drop(1)
        val ia = rest.indexOf("access")
        if (ia < 0 || rest.drop(ia + 1).indexOf("ssh") < 0) return null
        var host: String? = null
        var token = false
        var i = 0
        while (i < rest.size) {
            val a = rest[i]
            val name = a.trimStart('-').substringBefore('=')
            val isFlag = a.startsWith("-")
            val inline = if (isFlag && a.contains('=')) a.substringAfter('=') else null
            if (isFlag && name == "hostname") {
                val v = inline ?: rest.getOrNull(i + 1)
                if (v != null && host == null) host = stripScheme(v)
                if (inline == null) i++
            } else if (isFlag && (name == "service-token-id" || name == "service-token-secret" || name == "id" || name == "secret")) {
                token = true
                if (inline == null) i++
            }
            i++
        }
        return Match(host, token)
    }

    private fun stripScheme(v: String): String {
        val noScheme = v.substringAfter("://", v)
        return noScheme.substringBefore('/').let { if (it.isEmpty()) v else it }
    }
}

/**
 * secfix04 I-3: the pre-ProxyJump form `ssh [options] -W %h:%p [user@]hop` (also with `-J a,b`) → the ProxyJump
 * entries it stands for: the -J hops first, then the destination with -l / -p applied (OpenSSH: -l wins over `user@`).
 * Options may come before or after the destination, as with ssh(1). null = not exactly that shape (a remote command,
 * no -W %h:%p, an option that doesn't connect, a %-token in a hop …): the caller then says it connects directly.
 */
internal object SshProxyCommand {
    /** ssh(1) options without / with an argument (OpenSSH 9.x). */
    private const val NO_ARG = "46AaCfgKkMNnqsTtvXxYy"
    private const val WITH_ARG = "BbcDEeFIiJLlmoPpRSWw"
    // Not a connection through a hop at all: -G (print config), -V (version), -Q (query), -O (control command);
    // -F (another config file: the hop's name could mean a different server there).
    private const val REFUSED = "GVQOF"
    /** `-o` settings that change which server the hop is or how it's reached: ignoring them would connect elsewhere. */
    private val ROUTE_OPTIONS = setOf("proxycommand", "proxyjump", "hostname", "port", "user", "hostkeyalias", "include", "match")

    fun hops(args: List<String>): List<String>? {
        if (args.isEmpty()) return null
        if (Cloudflared.programName(args[0]).lowercase().removeSuffix(".exe") != "ssh") return null
        var forward: String? = null
        var jump: String? = null
        var user: String? = null
        var port: String? = null
        val positional = ArrayList<String>()
        var i = 1
        while (i < args.size) {
            val a = args[i]
            if (a == "--") { for (k in i + 1 until args.size) positional.add(args[k]); break }
            // Options are read until a remote command starts (the second word that isn't an option).
            if (a.length >= 2 && a[0] == '-' && positional.size <= 1) {
                var k = 1
                while (k < a.length) {
                    val f = a[k]
                    if (f in REFUSED) return null
                    if (f in NO_ARG) { k++; continue }
                    if (f !in WITH_ARG) return null
                    val v = if (k + 1 < a.length) a.substring(k + 1) else { i++; args.getOrNull(i) ?: return null }
                    when (f) {
                        'W' -> forward = v
                        'J' -> jump = v
                        'l' -> user = v
                        'p' -> port = v
                        'o' -> {
                            val name = v.trim().split('=', ' ', '\t').first().lowercase()
                            if (name in ROUTE_OPTIONS) return null
                        }
                    }
                    break
                }
                i++
                continue
            }
            positional.add(a)
            i++
        }
        val w = forward ?: return null
        if (w != "%h:%p" && w != "[%h]:%p") return null
        if (positional.size != 1) return null
        var dest = positional[0]
        if (dest.isEmpty() || dest.indexOf('%') >= 0 || dest.startsWith("-")) return null
        val u = user
        val pt = port
        if (dest.startsWith("ssh://", ignoreCase = true)) {
            if (u != null || pt != null) return null
        } else {
            if (u != null) {
                if (u.isEmpty() || u.indexOf('%') >= 0 || u.indexOf('@') >= 0) return null
                dest = "$u@" + dest.substringAfterLast('@')
            }
            if (pt != null) {
                val n = if (pt.length in 1..5 && pt.all { it in '0'..'9' }) pt.toInt() else -1
                if (n !in 1..65535) return null
                val at = dest.lastIndexOf('@')
                val userPart = if (at >= 0) dest.substring(0, at + 1) else ""
                val hostPart = dest.substring(at + 1)
                if (hostPart.startsWith("[")) return null
                dest = userPart + (if (hostPart.indexOf(':') >= 0) "[$hostPart]" else hostPart) + ":$n"
            }
        }
        val out = ArrayList<String>()
        val j = jump
        if (j != null && !j.equals("none", ignoreCase = true)) {
            for (h in j.split(',')) {
                val t = h.trim()
                if (t.isEmpty()) continue
                if (t.indexOf('%') >= 0) return null
                out.add(t)
            }
        }
        out.add(dest)
        return out
    }
}
