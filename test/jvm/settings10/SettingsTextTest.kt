package com.lulabs.consolu.ui.settings

// Lane settings10 (Consolu 1.0 "Polish"): pure-JVM test of ui/settings/SettingsText.kt — the Text size row's order and
// index, the Backup counts filter, the TalkBack join helper (EN ", " and zh 「，」) and the Licenses-screen kind names.
// No JUnit: run by tools/settings10_test.sh (main → "SETTINGS10 SettingsText: N/N passed", exit 1 on any failure).
// args[0] = the project root (the licence-kind checks read the real licence files the APK bundles).

import java.io.File

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private const val EN = ", "
private const val ZH = "\uff0c" // 「，」 = values-zh-rTW cl_a11y_join

fun main(args: Array<String>) {
    // ---- Text size order / index (row + sheet) ----
    check("order_is_follow_large_largest", SettingsText.TEXT_SIZE_ORDER == listOf("FOLLOW", "LARGE", "LARGEST"))
    check("index_follow_0", SettingsText.textSizeIndex("FOLLOW") == 0)
    check("index_large_1", SettingsText.textSizeIndex("LARGE") == 1)
    check("index_largest_2", SettingsText.textSizeIndex("LARGEST") == 2)
    check("index_null_is_follow", SettingsText.textSizeIndex(null) == 0)
    check("index_unknown_is_follow", SettingsText.textSizeIndex("HUGE") == 0)
    check("index_case_sensitive_like_enum_valueOf", SettingsText.textSizeIndex("largest") == 0)

    // ---- Backup counts line ----
    val parts = listOf("hosts" to 4, "keys" to 0, "snippets" to 5, "known" to -1, "projects" to 2)
    val shown = SettingsText.shownCounts(parts)
    check("counts_drop_zero_and_negative", shown.map { it.first } == listOf("hosts", "snippets", "projects")) { shown.toString() }
    check("counts_keep_order_and_values", shown.map { it.second } == listOf(4, 5, 2))
    check("counts_all_zero_empty", SettingsText.shownCounts(listOf("a" to 0, "b" to 0)).isEmpty())
    check("counts_empty_input", SettingsText.shownCounts(emptyList<Pair<String, Int>>()).isEmpty())

    // ---- TalkBack join ----
    check("a11y_en_join", SettingsText.a11y(EN, listOf("Hide passwords", "On")) == "Hide passwords, On")
    check("a11y_zh_join", SettingsText.a11y(ZH, listOf("隱藏密碼", "開啟")) == "隱藏密碼，開啟")
    check("a11y_drops_null_blank", SettingsText.a11y(EN, listOf("A", null, "", "  ", "B")) == "A, B")
    check("a11y_trims_en_dot", SettingsText.a11y(EN, listOf("Locks when you leave.", "On")) == "Locks when you leave, On")
    check("a11y_trims_zh_dot", SettingsText.a11y(ZH, listOf("離開時鎖定。", "開啟")) == "離開時鎖定，開啟")
    check("a11y_zh_never_ascii_join", !SettingsText.a11y(ZH, listOf("一。", "二.", "三")).contains(", ") &&
        !SettingsText.a11y(ZH, listOf("一。", "二.", "三")).contains(". "))
    check("a11y_single_part", SettingsText.a11y(EN, listOf("Only")) == "Only")
    check("a11y_all_blank_empty", SettingsText.a11y(EN, listOf(null, " ")) == "")
    check("a11y_charsequence_parts", SettingsText.a11y(EN, listOf(StringBuilder("x"), "y")) == "x, y")
    check("a11y_keeps_inner_dots", SettingsText.a11y(EN, listOf("v1.0.0 (40)", "Lu Labs")) == "v1.0.0 (40), Lu Labs")

    // ---- Licenses titles: kind from the text ----
    check("kind_file_word_wins", SettingsText.licenceKind("Apache 2.0", "whatever") == "Apache 2.0")
    check("kind_notice_kept", SettingsText.licenceKind("NOTICE", "Apache License Version 2.0") == "NOTICE")
    check("kind_unknown_text_keeps_word", SettingsText.licenceKind("LICENSE", "Some custom terms.") == "LICENSE")
    check("kind_mit_inline", SettingsText.licenceKind("LICENSE", "MIT License\n\nCopyright (c) x") == "MIT")
    check("kind_bsd_wrapped", SettingsText.licenceKind("LICENSE",
        "Redistribution and use in source and binary\nforms, with or without modification") == "BSD")
    check("kind_isc_comment_gutter", SettingsText.licenceKind("LICENSE",
        "/*\n * Permission to use, copy, modify, and distribute this software for any\n * purpose with or without fee is hereby granted") == "ISC")
    check("kind_ofl_version", SettingsText.licenceKind("OFL", "licensed under the SIL Open Font License, Version 1.1.") == "OFL 1.1")
    check("kind_ofl_no_version", SettingsText.licenceKind("OFL", "SIL OFL") == "OFL")

    val root = args.firstOrNull()?.let { File(it) }
    if (root == null || !root.isDirectory) {
        check("licence_files_present (root arg)", false) { "no project root given" }
    } else {
        // The real files the APK bundles (assets/licenses + libs/licenses, merged by tools/build_apk.sh).
        val expect = linkedMapOf(
            "app/src/main/assets/licenses/JetBrainsMono-OFL.txt" to ("OFL" to "OFL 1.1"),
            "app/src/main/assets/licenses/Termux-terminal-Apache-2.0.txt" to ("Apache 2.0" to "Apache 2.0"),
            "libs/licenses/BouncyCastle-LICENSE.md" to ("LICENSE" to "MIT"),
            "libs/licenses/JSch-LICENSE.txt" to ("LICENSE" to "BSD"),
            "libs/licenses/JSch-JZlib-LICENSE.txt" to ("LICENSE" to "BSD"),
            "libs/licenses/JSch-jBCrypt-LICENSE.txt" to ("LICENSE" to "ISC"),
        )
        for ((rel, kv) in expect) {
            val f = File(root, rel)
            if (!f.isFile) { check("real_${f.name}", false) { "missing $rel" }; continue }
            val got = SettingsText.licenceKind(kv.first, f.readText(Charsets.UTF_8).replace("\r\n", "\n"))
            check("real_${f.name} -> ${kv.second}", got == kv.second) { "got $got" }
        }
    }

    // ---- 1.0 settings10r2 (ux-1.0a UX10-8): Settings › Key bar caps follow Text size like TermKeyBar ----
    keyCapChecks(root)

    val total = passed + failed
    println("SETTINGS10 SettingsText: $passed/$total passed")
    if (failed > 0 || keyCapFailed) System.exit(1)
}
