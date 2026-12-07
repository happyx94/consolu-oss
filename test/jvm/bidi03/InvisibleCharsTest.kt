package com.lulabs.consolu.ui.edit.save

// Lane bidi03 (sec-0.3 SHOULD-3): pure-JVM test of InvisibleChars (the Review diff's ⟨U+202B⟩ token mapping).
// No JUnit: run by tools/bidi03_test.sh (main → "BIDI03 JVM: N/N passed", exit 1 on any failure).

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private fun s(vararg cps: Int): String = buildString { for (c in cps) appendCodePoint(c) }

fun main() {
    // the sec-0.3 list + CodeMirror's defaults: every one becomes a token
    val listed = intArrayOf(0x202A, 0x202B, 0x202C, 0x202D, 0x202E, 0x2066, 0x2067, 0x2068, 0x2069, 0x200E, 0x200F,
        0x061C, 0x200B, 0x200C, 0x200D, 0x2060, 0x2061, 0x2062, 0x2063, 0x2064, 0x3164, 0xFFA0, 0x115F, 0x034F, 0x180E,
        0xE0001, 0xE0041, 0xE007A, 0xE007F, 0xFEFF, 0x00AD, 0x0000, 0x001B, 0x000B, 0x007F, 0x0085, 0x2028, 0x2029, 0xFFF9,
        0x1BCA0, 0x1D173)
    val missed = listed.filter { !InvisibleChars.isInvisible(it) }.map { InvisibleChars.codeLabel(it) }
    check("listed_all_invisible (${listed.size})", missed.isEmpty()) { "missed=$missed" }

    // visible on purpose: TAB, letters, CJK, the space-like set (draws as a space), variation selectors, emoji, FFFC
    val visible = intArrayOf(0x09, 0x20, 'a'.code, 0xE9, 0x4E2D, 0x00A0, 0x2002, 0x202F, 0x205F, 0x3000, 0xFE0F, 0xFE00,
        0xE0100, 0xE01EF, 0x1F600, 0x2764, 0xFFFC, 0xFFFD, 0x05D0, 0x0627)
    val wrong = visible.filter { InvisibleChars.isInvisible(it) }.map { InvisibleChars.codeLabel(it) }
    check("visible_left_alone (${visible.size})", wrong.isEmpty()) { "wrong=$wrong" }

    // every C0/C1 control except TAB is in the set (Character.getType = CONTROL)
    val ctlMiss = (0..0x10FFFF).filter { Character.getType(it) == Character.CONTROL.toInt() && it != 0x09 && !InvisibleChars.isInvisible(it) }
    check("all_controls_except_tab", ctlMiss.isEmpty()) { "missed=${ctlMiss.map { InvisibleChars.codeLabel(it) }}" }

    // set size (RANGES, surrogates excluded) = editor_test n0's native_cps
    var n = 0
    for (c in 0..0x10FFFF) if (c !in 0xD800..0xDFFF && InvisibleChars.isInvisible(c)) n++
    check("set_size_3987", n == 3987) { "n=$n" }
    // informational: Cf (format) characters NOT in the set (visible prepended marks, hieroglyph controls …)
    val cfOut = (0..0x10FFFF).filter { Character.getType(it) == Character.FORMAT.toInt() && !InvisibleChars.isInvisible(it) }
    println("info: ${cfOut.size} Cf chars outside the set (JDK Unicode): ${cfOut.take(24).map { InvisibleChars.codeLabel(it) }}")

    // mapping: BMP char
    val m1 = InvisibleChars.map("a\u202Bb")
    check("map_bmp_text", m1.text == "a⟨U+202B⟩b") { m1.text }
    check("map_bmp_tokens", m1.tokens.toList() == listOf(1, 9) && m1.count == 1 && m1.first == 0x202B) { "${m1.tokens.toList()} ${m1.count} ${m1.first}" }
    check("map_bmp_index", listOf(0, 1, 2, 3).map { m1.at(it) } == listOf(0, 1, 9, 10)) { listOf(0, 1, 2, 3).map { m1.at(it) }.toString() }

    // mapping: astral TAG char (surrogate pair): the low unit maps to the token end
    val m2 = InvisibleChars.map("x" + s(0xE0041) + "y")
    check("map_astral_text", m2.text == "x⟨U+E0041⟩y") { m2.text }
    check("map_astral_index", listOf(0, 1, 2, 3, 4).map { m2.at(it) } == listOf(0, 1, 10, 10, 11) && m2.tokens.toList() == listOf(1, 10)) {
        "${listOf(0, 1, 2, 3, 4).map { m2.at(it) }} ${m2.tokens.toList()}" }

    // mapping: a visible emoji keeps both units; ZWJ after it becomes a token (trade-off: the family splits)
    val m3 = InvisibleChars.map("a" + s(0x1F468, 0x200D, 0x1F469) + "b")
    check("map_emoji_zwj", m3.text == "a" + s(0x1F468) + "⟨U+200D⟩" + s(0x1F469) + "b" && m3.at(1) == 1 && m3.at(2) == 2 && m3.at(3) == 3
        && m3.at(4) == 11 && m3.count == 1) { m3.text + " " + (0..7).map { m3.at(it) } }

    // identity fast path: no copy, identity index, no tokens
    val raw = "server { listen 443 ssl; }\t# 設定"
    val m4 = InvisibleChars.map(raw)
    check("map_identity", m4.text === raw && m4.count == 0 && m4.tokens.isEmpty() && m4.first == -1
        && (0..raw.length).all { m4.at(it) == it } && m4.at(raw.length + 5) == raw.length)

    // Trojan sample: the drawn text has no bidi/invisible code point left (nothing can reorder)
    val trojan = "allow 10.0.0.0/8; #\u202B deny all \u202C"
    val m5 = InvisibleChars.map(trojan)
    check("trojan_neutralised", !InvisibleChars.contains(m5.text) && m5.count == 2 && m5.text == "allow 10.0.0.0/8; #⟨U+202B⟩ deny all ⟨U+202C⟩") { m5.text }

    // every code point in the set: its token holds no invisible char and round-trips to the right label
    var bad = 0; var tried = 0
    for (c in 0..0x10FFFF) {
        if (c in 0xD800..0xDFFF || !InvisibleChars.isInvisible(c)) continue
        tried++
        val m = InvisibleChars.map("<" + s(c) + ">")
        val want = "<⟨U+" + Integer.toHexString(c).uppercase().padStart(4, '0') + "⟩>"
        if (m.text != want || InvisibleChars.contains(m.text) || m.count != 1 || m.at(0) != 0 || m.at(1) != 1
            || m.at(1 + Character.charCount(c)) != want.length - 1) bad++
    }
    check("every_set_char_tokenised ($tried)", bad == 0 && tried == 3987) { "bad=$bad tried=$tried" }

    // intraline mark remap: raw [2, 4) = RLE + 'c' covers the whole token + 'c'
    val m6 = InvisibleChars.map("ab\u202Bcd")
    check("mark_remap", m6.at(2) == 2 && m6.at(4) == 11 && m6.text.substring(m6.at(2), m6.at(4)) == "⟨U+202B⟩c") { m6.text }

    // cut never splits a surrogate pair; unpaired surrogates become tokens
    check("cut_index", InvisibleChars.cutIndex("a" + s(0x1F600), 2) == 1 && InvisibleChars.cutIndex("ab" + s(0x1F600), 2) == 2
        && InvisibleChars.cutIndex("abc", 5) == 3 && InvisibleChars.cutIndex("abc", 2) == 2
        && InvisibleChars.cutIndex("a" + s(0xE0041) + "b", 2) == 1)
    val m7 = InvisibleChars.map("a\uD83D")
    check("unpaired_surrogate_token", m7.text == "a⟨U+D83D⟩" && m7.count == 1) { m7.text }

    // custom token (TalkBack text) uses the same mapping
    val m8 = InvisibleChars.map("x\u200By") { " invisible character " + InvisibleChars.codeLabel(it) + " " }
    check("a11y_token", m8.text == "x invisible character U+200B y") { m8.text }

    check("first_in", InvisibleChars.firstIn("plain") == -1 && InvisibleChars.firstIn("a" + s(0xE0001) + "\u202E") == 0xE0001)
    check("labels", InvisibleChars.codeLabel(0x1B) == "U+001B" && InvisibleChars.codeLabel(0xE007F) == "U+E007F"
        && InvisibleChars.token(0x202B) == "⟨U+202B⟩")

    // cost: 2000 rows of 2000 ASCII chars (the usual row: fast path) + 2000 rows with 50 tokens each
    val plain = "x".repeat(2000)
    val dirty = (1..50).joinToString("") { "abcdefghijklmnopqrstuvwxyz0123456789ABC\u200B" }
    var t0 = System.nanoTime()
    var sink = 0
    repeat(2000) { sink += InvisibleChars.map(plain).text.length }
    val plainMs = (System.nanoTime() - t0) / 1_000_000
    t0 = System.nanoTime()
    repeat(2000) { sink += InvisibleChars.map(dirty).count }
    val dirtyMs = (System.nanoTime() - t0) / 1_000_000
    println("info: 2000×2000-char plain rows ${plainMs} ms, 2000 rows × 50 tokens ${dirtyMs} ms (sink $sink)")
    check("cost_reasonable", plainMs < 3000 && dirtyMs < 3000) { "plain=$plainMs dirty=$dirtyMs" }

    println("BIDI03 JVM: $passed/${passed + failed} passed")
    if (failed > 0) kotlin.system.exitProcess(1)
}
