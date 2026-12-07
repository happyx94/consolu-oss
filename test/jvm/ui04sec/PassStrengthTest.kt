package com.lulabs.consolu.ui.settings

// Lane ui04-sec (0.4 "Power", POWER_CONTRACT P-8): pure-JVM test of the backup passphrase strength hint.
// No JUnit: run by tools/ui04sec_test.sh (main → "UI04SEC PassStrength: N/N passed", exit 1 on any failure).
// Synthetic strings only — none of these is a real passphrase.

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private fun lv(s: String) = PassStrength.level(s)
private fun b(s: String) = String.format(java.util.Locale.US, "%.1f", PassStrength.bits(s))

fun main() {
    check("empty_weak_0bits", lv("") == PassStrength.Level.WEAK && PassStrength.bits("") == 0.0)
    check("min_len_is_12", PassStrength.MIN_LEN == 12)
    check("11_chars_weak_even_if_random", lv("Tq7mZr2xKp9") == PassStrength.Level.WEAK)
    check("12_lowercase_fair (${b("kqzjwmxrtpvb")})", lv("kqzjwmxrtpvb") == PassStrength.Level.FAIR) { lv("kqzjwmxrtpvb").name }
    check("12_mixed_good (${b("Tq7mZr2xKp9w")})", lv("Tq7mZr2xKp9w") == PassStrength.Level.GOOD) { lv("Tq7mZr2xKp9w").name }
    check("four_words_strong (${b("correct horse battery staple")})", lv("correct horse battery staple") == PassStrength.Level.STRONG)
    check("password1234_weak (${b("password1234")})", lv("password1234") == PassStrength.Level.WEAK) { lv("password1234").name }
    check("Password1234_case_insensitive_weak", lv("PassWord1234") == PassStrength.Level.WEAK)
    check("repeats_weak", lv("aaaaaaaaaaaaaaaa") == PassStrength.Level.WEAK)
    check("sequence_weak (${b("abcdefghijklmnop")})", lv("abcdefghijklmnop") == PassStrength.Level.WEAK)
    check("digits_sequence_weak", lv("1234567890123") == PassStrength.Level.WEAK)
    check("four_distinct_weak", lv("abababababababcdcdcd") == PassStrength.Level.WEAK)
    check("distinct_count", PassStrength.distinct("aabbc") == 3 && PassStrength.distinct("") == 0)
    val cjk = "\u6211\u7684\u4f3a\u670d\u5668\u5099\u4efd\u5bc6\u78bc\u5f88\u5b89\u5168\u5594" // 13 CJK chars
    check("cjk_13_strong (${b(cjk)})", lv(cjk) == PassStrength.Level.STRONG) { lv(cjk).name }
    // CharSequence input (the Editable case): a StringBuilder is read in place
    val sb = StringBuilder("Tq7mZr2xKp9w")
    check("charsequence_input", PassStrength.level(sb) == PassStrength.Level.GOOD)
    check("bits_monotone_with_length", PassStrength.bits("Tq7mZr2xKp9wLs") > PassStrength.bits("Tq7mZr2xKp9w"))
    // Code points, like BackupCodec: 6 emoji (12 UTF-16 chars) + 5 letters = 11 characters → still too short.
    val emoji = "\uD83D\uDE00\uD83C\uDF35\uD83D\uDC1F\uD83C\uDF19\uD83D\uDD11\uD83E\uDDED" + "kqzjw"
    check("length_counts_code_points", PassStrength.length(emoji) == 11 && emoji.length == 17) { "len=${PassStrength.length(emoji)}" }
    check("emoji_11_codepoints_weak", lv(emoji) == PassStrength.Level.WEAK)
    check("length_null_and_ascii", PassStrength.length(null) == 0 && PassStrength.length("Tq7mZr2xKp9w") == 12)

    // secfix04 B-4: the reviewer's examples — one word + number + symbol is capped at fair (bits printed for the record).
    for (w in listOf("Football2026!", "Baseball1234!", "Rivertown00000!", "Summer2026!!", "Password2026!", "2026Football!")) {
        println("secfix04 B-4: $w bits=${"%.1f".format(PassStrength.bits(w))} level=${lv(w)}")
        check("word_plus_suffix_fair: $w", lv(w) == PassStrength.Level.FAIR) { lv(w).name }
    }
    check("shape_detect", PassStrength.wordPlusSuffix("Football2026!") && PassStrength.wordPlusSuffix("kqzjwmxrtpvb") &&
        !PassStrength.wordPlusSuffix("Tq7mZr2xKp9w") && !PassStrength.wordPlusSuffix("correct horse battery staple") &&
        !PassStrength.wordPlusSuffix("Foot2026ball!") && !PassStrength.wordPlusSuffix("839201746352") && !PassStrength.wordPlusSuffix(cjk))
    // Not capped: two words joined by a symbol, interleaved classes, CJK.
    check("two_words_not_capped", lv("Granite-Pelican-4417") != PassStrength.Level.WEAK && !PassStrength.wordPlusSuffix("Granite-Pelican-4417"))
    check("mixed_still_good", lv("Tq7mZr2xKp9w") == PassStrength.Level.GOOD)

    val total = passed + failed
    println("UI04SEC PassStrength: $passed/$total passed")
    if (failed > 0) System.exit(1)
}
