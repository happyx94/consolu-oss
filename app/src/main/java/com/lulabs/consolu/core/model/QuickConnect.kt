package com.lulabs.consolu.core.model

import java.net.IDN

/** Why a quick-connect string / host field was rejected. [message] gives the user-facing sentence (EN or zh-TW). */
enum class ParseErrorCode(val en: String, val zhTW: String) {
    EMPTY("Type a host, like user@server or user@server:2222", "請輸入主機，例如 user@server 或 user@server:2222"),
    MISSING_HOST("Add a host name or IP address", "請加上主機名稱或 IP 位址"),
    MISSING_USER("Add a user name before @", "請在 @ 前面加上使用者名稱"),
    BAD_USER("User names can't contain spaces or control characters", "使用者名稱不能包含空格或控制字元"),
    /**
     * 1.2.9 fix64 (C42-B, SHIP_REPORT_1.2.8 NIT-2): a bidi control (LRM / RLM, embeddings, overrides, isolates —
     * [QuickConnect.isBidiControl]) in a user name. Refused the same way everywhere a user name is checked (Quick Connect,
     * the ask-for-user sheet, the host editor via Host.validate, ssh config import): such a mark can reorder how
     * "user@host" reads. detail = the 0-based index of the first mark. The host editor adds a one-tap fix (fx64 strings).
     */
    // 1.2.9 fix65 (rev-vc56 NIT-4): one zh term with the editor's button (「隱藏標記」); "delete the name" (the mark can't
    // be seen, so it can't be picked out). The host editor shows its own line naming its one-tap fix (fx65 strings).
    USER_HIDDEN_MARK("This user name has a hidden mark that changes text direction, so it may not read as typed. Delete the name and type it again.",
        "這個使用者名稱含有改變文字方向的隱藏標記，看起來可能和輸入的不同。請刪除名稱後重新輸入。"),
    USER_TOO_LONG("That user name is too long (256 characters max)", "使用者名稱太長（最多 256 個字元）"),
    PASSWORD_IN_URI("Passwords can't be put in a link; Consolu asks for it when connecting", "連結中不能放密碼；連線時 Consolu 會詢問"),
    MISSING_PORT("Add a port number after :", "請在 : 後面加上通訊埠號碼"),
    PORT_NOT_NUMBER("The port must be a number", "通訊埠必須是數字"),
    PORT_RANGE("The port must be between 1 and 65535", "通訊埠必須介於 1 到 65535"),
    UNCLOSED_BRACKET("An IPv6 address needs a closing ]", "IPv6 位址缺少右括號 ]"),
    BAD_IPV6("That isn't a valid IPv6 address", "這不是有效的 IPv6 位址"),
    BAD_IPV4("That isn't a valid IPv4 address (four numbers 0–255)", "這不是有效的 IPv4 位址（四組 0–255 的數字）"),
    WHITESPACE_IN_HOST("Host names can't contain spaces", "主機名稱不能包含空格"),
    BAD_HOSTNAME_CHAR("Host names can only use letters, digits, - and .", "主機名稱只能使用字母、數字、- 和 ."),
    EMPTY_LABEL("A host name can't have empty parts (like ..)", "主機名稱中不能有空白段落（例如 ..）"),
    LABEL_HYPHEN("A part of a host name can't start or end with -", "主機名稱的段落不能以 - 開頭或結尾"),
    LABEL_TOO_LONG("A part of the host name is longer than 63 characters", "主機名稱中有段落超過 63 個字元"),
    HOST_TOO_LONG("The host name is longer than 253 characters", "主機名稱超過 253 個字元"),
    BAD_IDN("That international host name can't be converted", "無法轉換這個國際化主機名稱"),
    /**
     * 1.2 fix52 (sec-vc47 MUST-1): the name has a character older (IDNA2003) and current (IDNA2008 / UTS-46) rules convert
     * differently (ß, final ς, zero-width joiners) or that would be silently dropped — it could reach a different host.
     * Inline EN + zh-TW like every code here (Fmt.parseError → message()).
     */
    IDN_AMBIGUOUS("This host name has a character (like ß, ς or an invisible joiner) that can lead to a different server. Remove invisible characters; otherwise type the name exactly as your DNS or domain settings show it, in its xn-- form.",
        "這個主機名稱含有可能連到其他伺服器的字元（例如 ß、ς 或看不見的連接字元）。看不見的字元請直接刪除；其他情況請依 DNS 或網域設定中顯示的名稱，輸入它的 xn-- 寫法。"),
    BAD_SCHEME("Only ssh:// links are supported", "只支援 ssh:// 連結"),
    URI_HAS_PATH("An ssh:// link can't contain a path", "ssh:// 連結不能包含路徑"),
    URI_HAS_QUERY("An ssh:// link can't contain ? or #", "ssh:// 連結不能包含 ? 或 #"),
    BAD_PERCENT("The link has a broken %-escape", "連結中的 % 編碼有誤"),
    UNSUPPORTED_OPTION("Only -p (port) and -l (user) are supported here", "這裡只支援 -p（通訊埠）和 -l（使用者）"),
    MISSING_OPTION_VALUE("That option needs a value", "這個選項需要一個值"),
    EXTRA_ARGS("Use one host; put the port as host:port or -p PORT", "請只輸入一個主機；通訊埠請用 host:port 或 -p PORT"),
    ACCESS_NEEDS_NAME("Cloudflare Access needs a host name, not an IP address", "Cloudflare Access 需要主機名稱，不能用 IP 位址"),
    KEEPALIVE_RANGE("Keep-alive must be 0–3600 seconds", "保持連線間隔必須是 0–3600 秒"),

    // 0.4 Power (lane data04): Route.Jump + port forwards (POWER_CONTRACT §2). detail = the offending id / port.
    JUMP_NO_HOPS("Pick at least one jump host", "請至少選擇一台跳板主機"),
    JUMP_TOO_MANY("A route can go through at most 3 jump hosts", "路線最多只能經由 3 台跳板主機"),
    JUMP_SELF("A host can't be its own jump host", "主機不能當自己的跳板主機"),
    JUMP_DUPLICATE("Each jump host can be used only once in a route", "每台跳板主機在路線中只能出現一次"),
    JUMP_UNKNOWN_HOP("That jump host isn't in Hosts anymore", "這台跳板主機已不在主機清單中"),
    JUMP_HOP_IS_JUMP("A jump host can't itself use a jump chain — put its hops in this chain instead",
        "跳板主機本身不能再經由跳板主機連線，請改將它的跳板主機加入這條路線"),
    FORWARD_PORT_RANGE("The local port must be between 1024 and 65535", "本機通訊埠必須介於 1024 到 65535"),
    FORWARD_DUP_PORT("Another forward on this host already uses that local port", "這台主機的另一個轉送已使用這個本機通訊埠"),
    FORWARD_TOO_MANY("A host can have at most 16 port forwards", "每台主機最多只能有 16 個通訊埠轉送");
}

data class ParseError(val code: ParseErrorCode, val detail: String = "") {
    fun message(zhTW: Boolean = false): String = if (zhTW) code.zhTW else code.en
    override fun toString() = "${code.name}${if (detail.isEmpty()) "" else " ($detail)"}"
}

enum class HostKind { NAME, IPV4, IPV6 }

/** A parsed quick-connect destination. */
data class QuickTarget(
    /** null = not given (UI asks or uses the last/default user). */
    val username: String?,
    /** Host as the user means it: lowercase; Unicode kept for IDN names; IPv6 without brackets (zone kept). */
    val hostname: String,
    /** DNS form: punycode for IDN names; same as [hostname] otherwise. */
    val asciiHostname: String,
    val port: Int,
    val portExplicit: Boolean,
    val kind: HostKind,
) {
    val isIp: Boolean get() = kind != HostKind.NAME

    /** A new Direct host for this target (name blank = shows user@host). */
    fun toHost(id: String, nowMs: Long, defaultUser: String = ""): Host = Host(
        id = id, name = "", hostname = hostname, port = port, username = username ?: defaultUser,
        createdAt = nowMs, updatedAt = nowMs,
    )

    override fun toString() = QuickConnect.format(username, hostname, port)
}

/**
 * Quick-connect parser for the Hosts search bar: `host`, `user@host`, `user@host:port`, `ssh://user@host:port`,
 * `[v6]:port`, `user@[fe80::1%wlan0]:22`, bare IPv6 (`2001:db8::1`), IDN names (`例子.台灣` -> punycode for DNS),
 * and pasted commands `ssh -p 2222 user@host` / `ssh -l user host` (only -p / -l; explicit flags win over the
 * destination's user/port). The user is split at the LAST '@' (like OpenSSH), so `me@corp@host` = user `me@corp`.
 * Pure Kotlin; java.net.IDN is IDNA2003 (both JVM and Android).
 */
object QuickConnect {
    const val DEFAULT_PORT = 22
    const val MAX_USER = 256

    sealed class Result {
        data class Ok(val target: QuickTarget) : Result()
        data class Err(val error: ParseError) : Result()
    }

    private fun err(code: ParseErrorCode, detail: String = "") = Result.Err(ParseError(code, detail))

    /**
     * 1.1 fix48b (review-ux-vc45 UX45-5): a zh-TW keyboard's full-width ASCII (U+FF01..U+FF5E: ＠ ： ． ／ －, full-width
     * letters and digits) → plain ASCII, and the ideographic space U+3000 → a space; everything else (CJK in a host name or
     * label) is kept. So 「root＠192．168．1．20：2222」 parses without forcing an English keyboard.
     */
    fun foldFullWidth(s: String): String {
        var i = 0
        while (i < s.length && !isFullWidth(s[i])) i++
        if (i == s.length) return s
        val b = StringBuilder(s.length)
        b.append(s, 0, i)
        while (i < s.length) {
            val ch = s[i]
            b.append(when {
                ch in '\uFF01'..'\uFF5E' -> (ch.code - 0xFEE0).toChar()
                ch == '\u3000' -> ' '
                else -> ch
            })
            i++
        }
        return b.toString()
    }

    private fun isFullWidth(ch: Char) = ch in '\uFF01'..'\uFF5E' || ch == '\u3000'

    /**
     * 1.1 fix49 (review-ux-vc45b UX45B-2): the Hosts search's "quick connect kicks in" rule (was HostsTab.connectable on the
     * raw text): the query, full-width folded, parses AND looks like a destination (@ . : or `ssh `) AND isn't a saved
     * host's display name ([isSavedName], case-insensitive in the caller). 「root＠192．168．1．20」 lights the pill like
     * `root@192.168.1.20`.
     */
    fun looksConnectable(q: String, isSavedName: (String) -> Boolean): Boolean {
        val f = foldFullWidth(q).trim()
        if (f.isEmpty()) return false
        if (parse(f) !is Result.Ok) return false
        val looks = f.contains('@') || f.contains('.') || f.contains(':') || f.startsWith("ssh ")
        return looks && !isSavedName(f)
    }

    fun parse(input: String): Result {
        val s = foldFullWidth(input).trim() // fix48b (UX45-5)
        if (s.isEmpty()) return err(ParseErrorCode.EMPTY)
        if (s.any { it.isWhitespace() }) return parseCommand(s)
        return parseDestination(s, null, null)
    }

    /** `ssh [-p PORT] [-l USER] dest` (the leading `ssh` is optional). */
    private fun parseCommand(s: String): Result {
        val toks = s.split(Regex("\\s+")).toMutableList()
        if (toks.firstOrNull() == "ssh") toks.removeAt(0)
        var port: Int? = null
        var user: String? = null
        var dest: String? = null
        var i = 0
        while (i < toks.size) {
            val t = toks[i]
            when {
                t == "-p" || t == "-l" -> {
                    if (i + 1 >= toks.size) return err(ParseErrorCode.MISSING_OPTION_VALUE, t)
                    val v = toks[i + 1]
                    if (t == "-p") port = when (val p = parsePort(v)) { is PortResult.Ok -> p.port; is PortResult.Bad -> return Result.Err(p.error) }
                    else user = v
                    i += 2
                    continue
                }
                t.startsWith("-p") && t.length > 2 -> port = when (val p = parsePort(t.substring(2))) { is PortResult.Ok -> p.port; is PortResult.Bad -> return Result.Err(p.error) }
                t.startsWith("-l") && t.length > 2 -> user = t.substring(2)
                t.startsWith("-") -> return err(ParseErrorCode.UNSUPPORTED_OPTION, t)
                dest == null -> dest = t
                else -> return err(ParseErrorCode.EXTRA_ARGS, t)
            }
            i++
        }
        if (dest == null) return err(ParseErrorCode.MISSING_HOST)
        if (user != null) validateUsername(user, required = true)?.let { return Result.Err(it) }
        return parseDestination(dest, user, port)
    }

    private fun parseDestination(d: String, userOverride: String?, portOverride: Int?): Result {
        var rest = d
        var uri = false
        val schemeIdx = rest.indexOf("://")
        if (schemeIdx >= 0) {
            val scheme = rest.substring(0, schemeIdx)
            if (!scheme.equals("ssh", ignoreCase = true)) return err(ParseErrorCode.BAD_SCHEME, scheme)
            uri = true
            rest = rest.substring(schemeIdx + 3)
            if (rest.contains('?') || rest.contains('#')) return err(ParseErrorCode.URI_HAS_QUERY)
            val slash = rest.indexOf('/')
            if (slash >= 0) {
                if (rest.substring(slash) != "/") return err(ParseErrorCode.URI_HAS_PATH, rest.substring(slash))
                rest = rest.substring(0, slash)
            }
        }
        var user: String? = null
        val at = rest.lastIndexOf('@')
        if (at >= 0) {
            var u = rest.substring(0, at)
            rest = rest.substring(at + 1)
            if (uri) {
                // RFC draft "ssh://user;fingerprint=SHA256-...@host": connection parameters are ignored.
                val semi = u.indexOf(';')
                if (semi >= 0) u = u.substring(0, semi)
                if (u.contains(':')) return err(ParseErrorCode.PASSWORD_IN_URI)
                u = percentDecode(u) ?: return err(ParseErrorCode.BAD_PERCENT)
            }
            if (u.isEmpty()) return err(ParseErrorCode.MISSING_USER)
            validateUsername(u, required = true)?.let { return Result.Err(it) }
            user = u
        }
        if (uri) rest = percentDecode(rest) ?: return err(ParseErrorCode.BAD_PERCENT)
        if (rest.isEmpty()) return err(ParseErrorCode.MISSING_HOST)

        var hostPart: String
        var port: Int? = null
        if (rest.startsWith("[")) {
            val close = rest.indexOf(']')
            if (close < 0) return err(ParseErrorCode.UNCLOSED_BRACKET)
            hostPart = rest.substring(1, close)
            if (hostPart.isEmpty()) return err(ParseErrorCode.MISSING_HOST)
            if (!hostPart.contains(':')) return err(ParseErrorCode.BAD_IPV6, hostPart)
            val after = rest.substring(close + 1)
            if (after.isNotEmpty()) {
                if (!after.startsWith(":")) return err(ParseErrorCode.BAD_IPV6, after)
                port = when (val p = parsePort(after.substring(1))) { is PortResult.Ok -> p.port; is PortResult.Bad -> return Result.Err(p.error) }
            }
        } else {
            val colons = rest.count { it == ':' }
            when {
                colons == 0 -> hostPart = rest
                colons == 1 -> {
                    val c = rest.indexOf(':')
                    hostPart = rest.substring(0, c)
                    if (hostPart.isEmpty()) return err(ParseErrorCode.MISSING_HOST)
                    port = when (val p = parsePort(rest.substring(c + 1))) { is PortResult.Ok -> p.port; is PortResult.Bad -> return Result.Err(p.error) }
                }
                else -> hostPart = rest // bare IPv6, no port
            }
        }
        val hv = validateHostname(hostPart)
        if (hv is Result.Err) return hv
        val t = (hv as Result.Ok).target
        val finalPort = portOverride ?: port ?: DEFAULT_PORT
        return Result.Ok(
            t.copy(
                username = userOverride ?: user,
                port = finalPort,
                portExplicit = portOverride != null || port != null,
            )
        )
    }

    private sealed class PortResult {
        data class Ok(val port: Int) : PortResult()
        data class Bad(val error: ParseError) : PortResult()
    }

    private fun parsePort(p: String): PortResult {
        if (p.isEmpty()) return PortResult.Bad(ParseError(ParseErrorCode.MISSING_PORT))
        if (!p.all { it in '0'..'9' }) return PortResult.Bad(ParseError(ParseErrorCode.PORT_NOT_NUMBER, p))
        val v = p.trimStart('0').let { if (it.length > 6) Int.MAX_VALUE else it.ifEmpty { "0" }.toInt() }
        if (v !in 1..65535) return PortResult.Bad(ParseError(ParseErrorCode.PORT_RANGE, p))
        return PortResult.Ok(v)
    }

    /** null = valid. */
    fun validateUsername(u: String, required: Boolean): ParseError? {
        if (u.isEmpty()) return if (required) ParseError(ParseErrorCode.MISSING_USER) else null
        if (u.length > MAX_USER) return ParseError(ParseErrorCode.USER_TOO_LONG, u.length.toString())
        if (u.any { it.isWhitespace() || it.isISOControl() || it == '\u0000' }) return ParseError(ParseErrorCode.BAD_USER, u)
        // 1.2.9 fix64: bidi marks are format characters (not ISO controls), so they passed the check above.
        val mark = u.indexOfFirst { isBidiControl(it) }
        if (mark >= 0) return ParseError(ParseErrorCode.USER_HIDDEN_MARK, mark.toString())
        return null
    }

    /**
     * 1.2.9 fix64 (was HostIdn.isBidiControl, fix62): a bidi control a name field refuses — LRM / RLM U+200E/F,
     * embeddings / overrides U+202A..U+202E, isolates U+2066..U+2069; fix65 (rev-vc56 SHOULD-1): ARABIC LETTER MARK U+061C,
     * so the list is Unicode's whole Bidi_Control set. HostIdn delegates here (one list).
     */
    fun isBidiControl(c: Char): Boolean =
        c == '\u061C' || c == '\u200E' || c == '\u200F' || c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'

    /** Validates a bare host (name / IPv4 / IPv6 without brackets, zone allowed). Ok target has port 22, no user. */
    fun validateHostname(raw: String): Result {
        // 1.2 fix53 (rev-vc47b NIT-1): the ideographic / fullwidth / halfwidth full stops count as '.' (as in browsers),
        // before the IPv4 / trailing-dot / empty-label checks and the label count below.
        val h = mapIdnDots(raw.trim())
        if (h.isEmpty()) return err(ParseErrorCode.MISSING_HOST)
        if (h.any { it.isWhitespace() }) return err(ParseErrorCode.WHITESPACE_IN_HOST, h)
        if (h.startsWith("[") && h.endsWith("]") && h.length > 2) return validateHostname(h.substring(1, h.length - 1))
        if (h.contains(':')) {
            val norm = normalizeIpv6(h) ?: return err(ParseErrorCode.BAD_IPV6, h)
            return Result.Ok(QuickTarget(null, norm, norm, DEFAULT_PORT, false, HostKind.IPV6))
        }
        if (h.all { it in '0'..'9' || it == '.' }) {
            val v4 = normalizeIpv4(h) ?: return err(ParseErrorCode.BAD_IPV4, h)
            return Result.Ok(QuickTarget(null, v4, v4, DEFAULT_PORT, false, HostKind.IPV4))
        }
        var name = h
        if (name.endsWith(".")) name = name.dropLast(1)
        if (name.isEmpty() || name.startsWith(".")) return err(ParseErrorCode.EMPTY_LABEL, h)
        if (name.contains("..")) return err(ParseErrorCode.EMPTY_LABEL, h)
        // 1.2 fix52 (MUST-1): never map a deviation / silently-dropped character (see idnAmbiguous): refuse the name.
        if (idnAmbiguous(name)) return err(ParseErrorCode.IDN_AMBIGUOUS, h)
        // 1.2 fix53 (NIT-1): a compatibility character that NFKC-maps to a string with '.' (⒈ ․ ㏂ …) would re-cut labels.
        if (idnCutsLabels(name)) return err(ParseErrorCode.IDN_AMBIGUOUS, h)
        val ascii: String = if (name.all { it.code < 128 }) name else {
            try {
                IDN.toASCII(name, 0) // 1.2 fix53 (SHOULD-1): flags 0 — a code point unassigned in Unicode 3.2 is refused
            } catch (e: IllegalArgumentException) {
                // Unassigned in 3.2 only (it would convert with ALLOW_UNASSIGNED): browsers map it differently → ambiguous.
                val unassigned = try { IDN.toASCII(name, IDN.ALLOW_UNASSIGNED); true } catch (_: IllegalArgumentException) { false }
                return err(if (unassigned) ParseErrorCode.IDN_AMBIGUOUS else ParseErrorCode.BAD_IDN, h)
            }
        }
        val lowerAscii = ascii.lowercase()
        // fix53 (NIT-1) backstop: the conversion never adds, drops or moves a label separator.
        if (lowerAscii.count { it == '.' } != name.count { it == '.' }) return err(ParseErrorCode.IDN_AMBIGUOUS, h)
        if (lowerAscii.length > 253) return err(ParseErrorCode.HOST_TOO_LONG, lowerAscii.length.toString())
        for (label in lowerAscii.split('.')) {
            if (label.isEmpty()) return err(ParseErrorCode.EMPTY_LABEL, h)
            if (label.length > 63) return err(ParseErrorCode.LABEL_TOO_LONG, label)
            // '_' is tolerated (internal DNS / mDNS names use it); RFC 1123 letters-digits-hyphen otherwise.
            if (!label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }) return err(ParseErrorCode.BAD_HOSTNAME_CHAR, label)
            if (label.startsWith("-") || label.endsWith("-")) return err(ParseErrorCode.LABEL_HYPHEN, label)
        }
        val display = if (name.all { it.code < 128 }) lowerAscii else name.lowercase()
        return Result.Ok(QuickTarget(null, display, lowerAscii, DEFAULT_PORT, false, HostKind.NAME))
    }

    /** DNS form of a host (punycode for IDN, IPv6 normalized), or null when invalid. */
    fun toAsciiHost(host: String): String? = (validateHostname(host) as? Result.Ok)?.target?.asciiHostname

    /**
     * 1.2 fix52 (sec-vc47 MUST-1): a code point java.net.IDN (IDNA2003) converts differently from IDNA2008 / UTS-46 — the
     * four deviation characters ß U+00DF, ς U+03C2, ZWNJ U+200C, ZWJ U+200D — or deletes silently (IDNA2003 "mapped to
     * nothing" / default ignorables U+00AD, U+034F, U+1806, U+180B–U+180D, U+180F, U+200B, U+2060–U+2064, U+FE00–U+FE0F,
     * U+FEFF, U+1BCA0–U+1BCA3, U+E0100–U+E01EF). Same set as core/cf AccessHost.ambiguousCodePoint (kept apart: core/cf
     * compiles without core/model in several suites; test/jvm/fix52 pins that the two agree on every code point).
     * 1.2 fix53 (rev-vc47b MUST-A): plus the CJK Compatibility Ideographs blocks U+F900–U+FAFF and U+2F800–U+2FA1F
     * (JDK IDNA2003 maps U+2F868 / 2F874 / 2F91F / 2F95F / 2F9BF to a different valid ideograph; the 12 unified ideographs
     * in U+FA0E–U+FA29 go too — rare, fail-closed). IDN_AMBIGUOUS also covers code points unassigned in Unicode 3.2 and
     * label-cutting compatibility characters (fix53 SHOULD-1 / NIT-1).
     */
    fun idnAmbiguous(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (idnAmbiguousCodePoint(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    fun idnAmbiguousCodePoint(cp: Int): Boolean = when (cp) {
        0x00DF, 0x03C2, 0x200C, 0x200D -> true
        0x00AD, 0x034F, 0x1806, 0x180F, 0x200B, 0xFEFF -> true
        in 0x180B..0x180D, in 0x2060..0x2064, in 0xFE00..0xFE0F, in 0x1BCA0..0x1BCA3, in 0xE0100..0xE01EF -> true
        in 0xF900..0xFAFF, in 0x2F800..0x2FA1F -> true // 1.2 fix53 (rev-vc47b MUST-A): CJK compatibility ideographs
        else -> false
    }

    /** 1.2 fix53 (NIT-1): U+3002, U+FF0E and U+FF61 → '.' (browsers / UTS-46 do the same). Mirrors AccessHost.mapDots. */
    fun mapIdnDots(s: String): String = s.replace('\u3002', '.').replace('\uFF0E', '.').replace('\uFF61', '.')

    /** 1.2 fix53 (NIT-1): any code point [idnLabelCutCodePoint] refuses. Mirrors AccessHost.cutsLabels. */
    fun idnCutsLabels(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (idnLabelCutCodePoint(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    /**
     * 1.2 fix53 (NIT-1): a non-ASCII code point (other than the three full stops [mapIdnDots] accepts) whose NFKC holds a
     * '.' — ․ U+2024, ‥ U+2025, … U+2026, ⒈–⒛ U+2488–U+249B, ㏂ U+33C2, ㏇ U+33C7, ㏘ U+33D8, ︙ U+FE19, ︰ U+FE30, ﹒ U+FE52,
     * 🄀 U+1F100 (30 on JDK 17). Same rule as AccessHost.labelCutCodePoint (test/jvm/fix53 pins every code point).
     */
    fun idnLabelCutCodePoint(cp: Int): Boolean {
        if (cp < 0x80 || cp == 0x3002 || cp == 0xFF0E || cp == 0xFF61) return false
        if (cp in 0xD800..0xDFFF || cp > 0x10FFFF) return false
        return java.text.Normalizer.normalize(String(Character.toChars(cp)), java.text.Normalizer.Form.NFKC).indexOf('.') >= 0
    }

    /** `user@host[:port]`, brackets around IPv6, port omitted when 22. */
    fun format(user: String?, host: String, port: Int): String {
        val h = if (host.contains(':')) "[$host]" else host
        val p = if (port == DEFAULT_PORT) "" else ":$port"
        return if (user.isNullOrEmpty()) "$h$p" else "$user@$h$p"
    }

    internal fun normalizeIpv4(s: String): String? {
        val parts = s.split('.')
        if (parts.size != 4) return null
        val out = ArrayList<Int>(4)
        for (p in parts) {
            if (p.isEmpty() || p.length > 3 || !p.all { it in '0'..'9' }) return null
            val v = p.toInt()
            if (v > 255) return null
            out.add(v)
        }
        return out.joinToString(".")
    }

    /** Lowercased IPv6 (zone id kept as typed), or null when invalid. Accepts an embedded IPv4 tail. */
    internal fun normalizeIpv6(s: String): String? {
        var addr = s
        var zone = ""
        val pct = s.indexOf('%')
        if (pct >= 0) {
            addr = s.substring(0, pct)
            zone = s.substring(pct + 1)
            if (zone.isEmpty() || !zone.all { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }) return null
        }
        if (addr.isEmpty()) return null
        val dbl = addr.indexOf("::")
        if (dbl >= 0 && addr.indexOf("::", dbl + 1) >= 0) return null
        if (addr.contains(":::")) return null
        fun groups(part: String): List<String>? = if (part.isEmpty()) emptyList() else part.split(':')
        val head: List<String>
        val tail: List<String>
        if (dbl >= 0) {
            head = groups(addr.substring(0, dbl)) ?: return null
            tail = groups(addr.substring(dbl + 2)) ?: return null
        } else {
            head = groups(addr) ?: return null
            tail = emptyList()
        }
        val all = head + tail
        var count = 0
        for ((idx, g) in all.withIndex()) {
            val last = idx == all.size - 1
            if (last && g.contains('.')) {
                normalizeIpv4(g) ?: return null
                count += 2
            } else {
                if (g.isEmpty() || g.length > 4 || !g.all { Character.digit(it, 16) >= 0 }) return null
                count += 1
            }
        }
        if (dbl >= 0) { if (count > 7) return null } else if (count != 8) return null
        val norm = addr.lowercase()
        return if (zone.isEmpty()) norm else "$norm%$zone"
    }

    /** RFC 3986 percent-decoding (UTF-8); null on a broken escape or invalid UTF-8. */
    internal fun percentDecode(s: String): String? {
        if (!s.contains('%')) return s
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%') {
                if (i + 2 >= s.length) return null
                val hi = Character.digit(s[i + 1], 16)
                val lo = Character.digit(s[i + 2], 16)
                if (hi < 0 || lo < 0) return null
                out.write(hi * 16 + lo)
                i += 3
            } else {
                val b = c.toString().toByteArray(Charsets.UTF_8)
                out.write(b, 0, b.size)
                i++
            }
        }
        val bytes = out.toByteArray()
        val dec = Charsets.UTF_8.newDecoder()
        return try {
            dec.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (e: java.nio.charset.CharacterCodingException) {
            null
        }
    }
}
