package com.lulabs.consolu.ui.hosts

import com.lulabs.consolu.core.model.QuickConnect

/**
 * 1.2 host12 (IDN gap): an international host name is kept as typed (Unicode) in the host, but DNS and the SSH layer get
 * its ASCII (punycode) form (NetSshConnector.sshHostOf → [QuickConnect.toAsciiHost]). The host editor shows that form under
 * the Address field ("Connects as xn--…") so what's dialled is never a surprise. Pure Kotlin (test/jvm/host12).
 */
object HostIdn {
    /**
     * 1.2.8 fix61 (DC-13/17), narrowed in fix62 (rev-vc55 MUST-1 / SHOULD-1 / NIT-5): the invisible characters that every
     * IDNA version (IDNA2003 java.net.IDN, IDNA2008 / UTS-46 browsers and DNS consoles) either deletes or refuses, never
     * keeps, so no registered name can contain one and removing them can never change which server a name means: ZWSP
     * U+200B, the word joiner + invisible operators U+2060..U+2064, the BOM / ZWNBSP U+FEFF, the soft hyphen U+00AD and the
     * Mongolian vowel separator U+180E. (1.2.8 fix63, rev-vc55b NIT-5: not "deleted the same way" — IDNA2003 nameprep maps
     * U+200B, U+2060, U+FEFF and U+00AD to nothing but prohibits U+2061..U+2063 and U+180E, table C.2.2, and U+2064 is
     * unassigned in its Unicode 3.2, so refused.) See [HostText].
     *
     * DELIBERATELY NOT in this set — do not "complete" it:
     * - ZWNJ U+200C / ZWJ U+200D: IDNA2003 deletes them but IDNA2008 keeps them (Persian / Indic names), so the two forms
     *   can be different registered domains. They must reach QuickConnect.validateHostname and be refused there as
     *   IDN_AMBIGUOUS (fix52, sec-vc47 MUST-1); Fix61Test pins that this set and idnAmbiguousCodePoint never both claim them.
     * - Bidi controls (LRM / RLM U+200E/F, embeddings / overrides U+202A..U+202E, isolates U+2066..U+2069): they can make
     *   the shown name differ from the dialled one, so they are refused (host names: BAD_IDN / IDN_AMBIGUOUS from
     *   java.net.IDN; user names: the editor's BAD_USER), never silently removed.
     * - U+034F, U+180B..U+180D, U+FE00..U+FE0F, U+3164, U+115F, U+2028/2029 and the rest of fix52 / bidi03's invisible
     *   list: they stay refused by IDN_AMBIGUOUS / the validators.
     */
    fun isInvisible(c: Char): Boolean = c == '\u200B' || c in '\u2060'..'\u2064' || c == '\uFEFF' || c == '\u180E' ||
        c == '\u00AD'

    /** 1.2.8 fix62 (rev-vc55 SHOULD-1): a bidi control a name field refuses (LRM / RLM, embeddings, overrides, isolates). */
    fun isBidiControl(c: Char): Boolean = com.lulabs.consolu.core.model.QuickConnect.isBidiControl(c) // 1.2.9 fix64: one list, in core

    /** [s] without [isInvisible] characters ("" for null). */
    fun stripInvisible(s: String?): String {
        if (s.isNullOrEmpty()) return ""
        if (s.none { isInvisible(it) }) return s
        val b = StringBuilder(s.length)
        for (c in s) if (!isInvisible(c)) b.append(c)
        return b.toString()
    }

    /**
     * The ASCII form the connection uses for [typed], or null when there's nothing to say: blank, plain ASCII (the wire
     * form is just the lowercase of it), an IP, or not a valid host name (the field's own validation speaks then).
     */
    fun connectsAs(typed: String?): String? {
        val t = stripInvisible(typed).trim() // 1.2.8 fix61 (DC-13/17): as saved and dialled ([HostText]); fix62: harmless set only
        if (t.isEmpty() || t.all { it.code < 128 }) return null
        val ascii = QuickConnect.toAsciiHost(t) ?: return null
        return if (ascii == t.lowercase()) null else ascii
    }

    /**
     * 1.2 int12 (host12 R-2): the caption for [host] on the connect sheets (user name, password): Direct and Jump hosts
     * get their own address's form, as in the editor (host12 A-5).
     * 1.2 fix52 (sec-vc47 MUST-1): Cloudflare Access hosts get their Access hostname's form — since int12 R-1 that is
     * what this phone sends the sign-in and the token to (core/cf AccessHost), so it's shown the same way.
     */
    fun connectsAsFor(host: com.lulabs.consolu.core.model.Host): String? = when (val r = host.route) {
        is com.lulabs.consolu.core.model.Route.CloudflareAccess -> connectsAs(r.accessHostname)
        else -> connectsAs(host.hostname)
    }
}
