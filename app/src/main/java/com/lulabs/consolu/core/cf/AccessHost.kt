package com.lulabs.consolu.core.cf

import java.net.IDN

/**
 * 1.2 int12 (host12 R-1): the Cloudflare Access hostname as it goes on the wire. A host keeps what the user typed (an
 * international name stays Unicode, like the SSH address); the WebSocket URI (`wss://<host>/`, Host header), the sign-in
 * HEAD / GET requests, the login URL and the edge token check use the IDN ASCII (punycode) form — the same java.net.IDN
 * conversion the SSH layer uses (core/model QuickConnect.toAsciiHost; test/jvm/int12 + fix52 pin that both agree):
 * `例子.台灣` → `xn--fsqu00a.xn--kpry57d`.
 *
 * 1.2 fix52 (sec-vc47 MUST-1 / SHOULD-1): java.net.IDN is IDNA2003. Where IDNA2003 and today's IDNA2008 / UTS-46 differ
 * (ß → ss, final ς → σ, ZWJ / ZWNJ dropped) or where IDNA2003 silently deletes a character (soft hyphen, variation
 * selectors, zero-width space …) the converted name can be a DIFFERENT host than a browser / Cloudflare means — the
 * sign-in and the service token would go there. Such names are refused ([asciiOrNull] = null), never mapped; and the
 * result must be a strict DNS host name ([A-Za-z0-9.-], labels 1–63, ≤ 253, no edge hyphen), so fullwidth ＠／：＃？
 * (NFKC-mapped to @ / : # ?) can't smuggle a different authority into `wss://<host>/`. There is no raw-Unicode
 * fallback any more: the connect path uses accessWireHost (AccessHostWire.kt: throws AccessHostRejected, a ConnectError,
 * so the connect flow shows its card); [ascii] throws IllegalArgumentException for the same names.
 *
 * 1.2 fix53 (rev-vc47b MUST-A / SHOULD-1 / NIT-1):
 * - the CJK Compatibility Ideographs blocks U+F900–U+FAFF and U+2F800–U+2FA1F are refused whole: JDK IDNA2003 maps five
 *   Corrigendum #4 characters (U+2F868, U+2F874, U+2F91F, U+2F95F, U+2F9BF) to a DIFFERENT valid ideograph than the
 *   glyph / current NFKC (UTS-46 disallows them). This also refuses the 12 unified ideographs that sit in U+FA0E–U+FA29
 *   (rare; the xn-- form still works) — fail-closed on purpose.
 * - flags 0 (no ALLOW_UNASSIGNED): a code point unassigned in Unicode 3.2 (ẞ U+1E9E, Ⱥ U+023A, ᴬ U+1D2C …) would be
 *   encoded raw where browsers map it, so it is refused (null) like the deviation characters.
 * - label separators: the ideographic / fullwidth / halfwidth full stops U+3002, U+FF0E, U+FF61 are accepted as '.'
 *   (browsers and UTS-46 do the same) and mapped BEFORE the trailing-dot trim and the label count. Any other non-ASCII
 *   code point whose NFKC holds a '.' (․ U+2024, ﹒ U+FE52, ⒈ U+2488 …, ㏂ U+33C2 …) re-cuts the labels, so it is
 *   refused; and as a backstop the converted name must have exactly as many labels as the typed one.
 *
 * Kept self-contained on purpose (no core/model import): several suites compile core/cf with core/net + core/ssh only
 * (edit_test, saveux03, sftp_it, ws_it, net_unit …); [ambiguous] / [cutsLabels] mirror QuickConnect.idnAmbiguous /
 * idnCutsLabels (fix52 + fix53 pin that both reject the same code points). Plain ASCII input is normalised exactly as
 * before (trim, trailing dots dropped, lower-cased). Pure Kotlin, no android.* (java.text.Normalizer is on Android too).
 */
object AccessHost {
    /** The wire form; IllegalArgumentException for a name that can't be converted safely (see the class comment). */
    fun ascii(hostname: String): String =
        asciiOrNull(hostname) ?: throw IllegalArgumentException("Access host name can't be converted safely")

    /** The wire form (lower-case ASCII / punycode, trailing dots dropped), or null: empty, ambiguous or not a host name. */
    fun asciiOrNull(hostname: String): String? {
        val h = mapDots(hostname.trim()).trimEnd('.')
        if (h.isEmpty() || ambiguous(h) || cutsLabels(h)) return null
        val a = if (h.all { it.code < 128 }) h.lowercase() else {
            try {
                IDN.toASCII(h, 0).lowercase() // fix53 SHOULD-1: flags 0 — unassigned in Unicode 3.2 → refused
            } catch (e: IllegalArgumentException) {
                return null
            }
        }
        if (labelCount(a) != labelCount(h)) return null // fix53 NIT-1 backstop: the mapping never re-cuts labels
        return if (strict(a)) a else null
    }

    /** fix53 (NIT-1): U+3002, U+FF0E and U+FF61 → '.', as browsers do; everything else unchanged. */
    fun mapDots(s: String): String = s.replace('\u3002', '.').replace('\uFF0E', '.').replace('\uFF61', '.')

    /** fix53 (NIT-1): the number of '.'-separated labels (after [mapDots]). */
    fun labelCount(s: String): Int = s.count { it == '.' } + 1

    /** fix53 (NIT-1): true when a code point would add or move a label separator under IDNA2003's NFKC mapping. */
    fun cutsLabels(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (labelCutCodePoint(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    /** fix53 (NIT-1): a non-ASCII code point (other than the three accepted full stops) whose NFKC contains '.'. */
    fun labelCutCodePoint(cp: Int): Boolean {
        if (cp < 0x80 || cp == 0x3002 || cp == 0xFF0E || cp == 0xFF61) return false
        if (cp in 0xD800..0xDFFF || cp > 0x10FFFF) return false
        return java.text.Normalizer.normalize(String(Character.toChars(cp)), java.text.Normalizer.Form.NFKC).indexOf('.') >= 0
    }

    /** fix52: [a-z0-9-] labels of 1–63 characters, no edge hyphen, ≤ 253 in all (the name is already lower-cased). */
    fun strict(a: String): Boolean {
        if (a.isEmpty() || a.length > 253) return false
        for (label in a.split('.')) {
            if (label.isEmpty() || label.length > 63) return false
            if (!label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }) return false
            if (label.startsWith("-") || label.endsWith("-")) return false
        }
        return true
    }

    /**
     * fix52 (MUST-1): a code point IDNA2003 converts differently from IDNA2008 / UTS-46 (the four deviation characters
     * ß U+00DF, ς U+03C2, ZWNJ U+200C, ZWJ U+200D) or deletes silently (IDNA2003 "mapped to nothing" / default
     * ignorables: U+00AD, U+034F, U+1806, U+180B–U+180D, U+180F, U+200B, U+2060–U+2064, U+FE00–U+FE0F, U+FEFF,
     * U+1BCA0–U+1BCA3, U+E0100–U+E01EF). fix53 (MUST-A): plus the CJK Compatibility Ideographs blocks U+F900–U+FAFF
     * and U+2F800–U+2FA1F (see the class comment).
     */
    fun ambiguous(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (ambiguousCodePoint(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    fun ambiguousCodePoint(cp: Int): Boolean = when (cp) {
        0x00DF, 0x03C2, 0x200C, 0x200D -> true
        0x00AD, 0x034F, 0x1806, 0x180F, 0x200B, 0xFEFF -> true
        in 0x180B..0x180D, in 0x2060..0x2064, in 0xFE00..0xFE0F, in 0x1BCA0..0x1BCA3, in 0xE0100..0xE01EF -> true
        in 0xF900..0xFAFF, in 0x2F800..0x2FA1F -> true // fix53 (MUST-A): CJK compatibility ideographs
        else -> false
    }
}
