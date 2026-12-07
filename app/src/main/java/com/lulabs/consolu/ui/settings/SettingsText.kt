package com.lulabs.consolu.ui.settings

/**
 * Lu Labs (Consolu 1.0, lane settings10): pure-Kotlin rules behind Settings rows (no android.*; JVM-tested by
 * tools/settings10_test.sh, test/jvm/settings10/SettingsTextTest.kt).
 */
object SettingsText {
    /**
     * Text size choices in row / sheet order = kit10's TextSizePrefs.Size names (FOLLOW 1.0×, LARGE 1.3×, LARGEST 2.0×) and
     * data/BackupIo.TEXT_SIZES. The test pins all three lists to the same names.
     */
    val TEXT_SIZE_ORDER = listOf("FOLLOW", "LARGE", "LARGEST")

    /** Row / sheet index of a saved Text size name; unknown or null → 0 (Follow system). */
    fun textSizeIndex(name: String?): Int = TEXT_SIZE_ORDER.indexOf(name).coerceAtLeast(0)

    // 1.0 settings10r2 (review ux-1.0a UX10-8): Settings › Key bar caps. Their labels follow Text size the way the terminal's
    // own key bar does (TermRes.cappedSpPx(…, TermTextScale.KEY_LABEL_MAX): the font scale, capped at 1.3×), ellipsize at
    // the end, and sit in cells with a MINIMUM height; the key's full name is the cell's description. JVM-tested.
    /** Preview cap labels in sp before the cap = TermKeyBar's paints: 13 sp sans, 15 sp mono (literal keys). */
    const val KEYCAP_PREVIEW_SANS_SP = 13f
    const val KEYCAP_MONO_SP = 15f
    /** "On the bar" / "More keys" row caps (sans; literal keys use [KEYCAP_MONO_SP]). */
    const val KEYCAP_ROW_SANS_SP = 12.5f
    /** Minimum (no longer fixed) cap height in dp, preview cells and row caps alike. */
    const val KEYCAP_MIN_H_DP = 36
    /** Widest a row cap gets before its label ellipsizes, so the key's name and its switch keep their room at 2.0× on 360 dp. */
    const val KEYCAP_ROW_MAX_W_DP = 96

    /**
     * The count parts a counts line shows: [parts] in their given order with zero (or negative) counts left out —
     * "4 hosts · 3 keys · 5 snippets", never "0 keys". Empty = the caller's "nothing yet" text.
     */
    fun <K> shownCounts(parts: List<Pair<K, Int>>): List<Pair<K, Int>> = parts.filter { it.second > 0 }

    /**
     * One TalkBack label from several parts: blank / null parts dropped, the rest joined with [sep] (cl_a11y_join:
     * ", " / 「，」). Each part is trimmed of trailing sentence dots and spaces first, so a "Title." part never reads
     * ". ," and zh never gets an ASCII ". " join.
     */
    fun a11y(sep: String, parts: List<CharSequence?>): String =
        parts.mapNotNull { p -> p?.toString()?.trim()?.trimEnd('.', '。', ' ')?.takeIf { it.isNotEmpty() } }.joinToString(sep)

    /**
     * Licenses screen titles (1.0 About / Licenses polish): a file named "<Component>-LICENSE.*" says nothing about WHICH
     * licence, so the kind is read from the text's own wording — MIT / Apache 2.0 / BSD / ISC; "OFL" gains its version
     * ("OFL 1.1"). Anything unrecognised keeps the file name's word, so a new file can never get a wrong name.
     */
    fun licenceKind(fileKind: String, text: String): String {
        val t = text.replace(Regex("\\s*\\n\\s*\\*?\\s*"), " ") // join wrapped lines (incl. " * " comment gutters)
        return when {
            fileKind.equals("OFL", ignoreCase = true) ->
                if (t.contains("Open Font License, Version 1.1", ignoreCase = true)) "OFL 1.1" else fileKind
            !fileKind.equals("LICENSE", ignoreCase = true) -> fileKind
            t.contains("MIT License", ignoreCase = true) -> "MIT"
            t.contains("Apache License", ignoreCase = true) && t.contains("Version 2.0", ignoreCase = true) -> "Apache 2.0"
            t.contains("Redistribution and use in source and binary forms", ignoreCase = true) -> "BSD"
            t.contains("Permission to use, copy, modify, and distribute this software for any purpose with or without fee",
                ignoreCase = true) -> "ISC"
            else -> fileKind
        }
    }
}
