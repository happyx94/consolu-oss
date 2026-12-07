package com.lulabs.consolu.ui.settings

/**
 * Backup passphrase strength hint (0.4 "Power", POWER_CONTRACT P-8; lane ui04-sec). Pure Kotlin (no android.*), JVM-tested
 * in test/jvm/ui04sec. It only shapes the hint under the passphrase field; the hard rule is [MIN_LEN] (≥ 12 chars, P-8).
 *
 * Estimate: each character adds log2(pool) bits, where the pool is the union of the character classes used (a–z 26,
 * A–Z 26, 0–9 10, ASCII symbols + space 33, anything else — CJK, accents — 100). A character that repeats the one before
 * it or continues a run (abc, 321, aaaa) adds 1 bit. Very common password words (password, qwerty, 123456…) take
 * 20 bits off each. Fewer than 5 distinct characters is always weak.
 * Levels: < 50 weak, < 65 fair, < 80 good, else strong. Examples (checked in the test): 12 lowercase letters ≈ 56 → fair;
 * 12 mixed-case letters + digits ≈ 71 → good; four random words with spaces ≈ 150+ → strong; "password1234" → weak.
 * secfix04 B-4: one letter run + digits / symbols ("Football2026!", ≤ 2 class changes) is capped at fair.
 *
 * Reads the field's own CharSequence (no String copy of the passphrase); its one scratch copy is zeroed before return.
 */
object PassStrength {
    enum class Level { WEAK, FAIR, GOOD, STRONG }

    /** P-8: shorter passphrases can't be exported (= BackupCodec.MIN_PASSPHRASE_CHARS; kept here so this stays core-free). */
    const val MIN_LEN = 12

    /**
     * Length the way BackupCodec counts it: Unicode code points, so an emoji (two UTF-16 chars) is one character. Every
     * ≥ [MIN_LEN] check in the UI uses this, never `CharSequence.length`, or the codec would refuse a passphrase the sheet
     * accepted (BackupError PASSPHRASE_TOO_SHORT).
     */
    fun length(s: CharSequence?): Int = if (s == null) 0 else Character.codePointCount(s, 0, s.length)

    private val COMMON = arrayOf("password", "passw0rd", "qwerty", "123456", "654321", "letmein", "welcome", "admin",
        "iloveyou", "consolu", "abc123", "111111", "000000", "monkey", "dragon")

    fun bits(s: CharSequence): Double {
        val n = s.length
        if (n == 0) return 0.0
        var lower = false; var upper = false; var digit = false; var symbol = false; var other = false
        for (i in 0 until n) {
            val c = s[i]
            when {
                c in 'a'..'z' -> lower = true
                c in 'A'..'Z' -> upper = true
                c in '0'..'9' -> digit = true
                c.code in 0x20..0x7E -> symbol = true
                else -> other = true
            }
        }
        var pool = 0
        if (lower) pool += 26
        if (upper) pool += 26
        if (digit) pool += 10
        if (symbol) pool += 33
        if (other) pool += 100
        val per = Math.log(pool.toDouble()) / Math.log(2.0)
        var total = 0.0
        var prevDiff = Int.MIN_VALUE
        for (i in 0 until n) {
            if (i == 0) { total += per; continue }
            val d = s[i].code - s[i - 1].code
            val run = d == 0 || ((d == 1 || d == -1) && (prevDiff == d || i == 1 || prevDiff == Int.MIN_VALUE))
            total += if (run) 1.0 else per
            prevDiff = d
        }
        for (w in COMMON) total -= 20.0 * occurrences(s, w)
        return if (total < 0.0) 0.0 else total
    }

    fun level(s: CharSequence): Level {
        if (length(s) < MIN_LEN || distinct(s) < 5) return Level.WEAK
        val b = bits(s)
        val raw = when {
            b < 50.0 -> Level.WEAK
            b < 65.0 -> Level.FAIR
            b < 80.0 -> Level.GOOD
            else -> Level.STRONG
        }
        // secfix04 B-4: "Football2026!", "Rivertown00000!", "Summer2026!!" — one word + a number / year + symbols is the
        // most common passphrase shape and the first one guessers try, whatever the bit count says.
        return if (raw > Level.FAIR && wordPlusSuffix(s)) Level.FAIR else raw
    }

    /**
     * secfix04 B-4: true when [s] is ONE run of ASCII letters (any case) with digits / symbols before or after it, i.e. at
     * most 2 changes between letter, digit, symbol and other characters ("Word2026!" = letters → digits → symbol).
     */
    fun wordPlusSuffix(s: CharSequence): Boolean {
        var letterRuns = 0
        var transitions = 0
        var prev = -1
        for (i in 0 until s.length) {
            val c = s[i]
            val cls = when {
                c in 'a'..'z' || c in 'A'..'Z' -> 0
                c in '0'..'9' -> 1
                c.code in 0x20..0x7E -> 2
                else -> 3
            }
            if (cls != prev) {
                if (prev != -1) transitions++
                if (cls == 0) letterRuns++
                prev = cls
            }
        }
        return letterRuns == 1 && transitions <= 2
    }

    /** Distinct characters, counted on a sorted scratch copy that is zeroed afterwards. */
    fun distinct(s: CharSequence): Int {
        val n = s.length
        if (n == 0) return 0
        val c = CharArray(n)
        for (i in 0 until n) c[i] = s[i]
        c.sort()
        var u = 1
        for (i in 1 until n) if (c[i] != c[i - 1]) u++
        c.fill('\u0000')
        return u
    }

    /** Case-insensitive, non-overlapping occurrences of the lowercase ASCII word [w] in [s]. */
    private fun occurrences(s: CharSequence, w: String): Int {
        val n = s.length; val m = w.length
        if (m == 0 || n < m) return 0
        var count = 0
        var i = 0
        while (i <= n - m) {
            var ok = true
            for (j in 0 until m) {
                val c = s[i + j]
                val lc = if (c in 'A'..'Z') (c + 32) else c
                if (lc != w[j]) { ok = false; break }
            }
            if (ok) { count++; i += m } else i++
        }
        return count
    }
}
