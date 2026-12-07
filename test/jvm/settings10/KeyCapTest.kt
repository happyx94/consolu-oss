package com.lulabs.consolu.ui.settings

// Lane settings10r2 (Consolu 1.0 "Polish", review ux-1.0a UX10-8): pure-JVM checks of the Settings › Key bar caps.
// KeyBarEditor sizes its cap labels with term10's TermRes.cappedSpPx(sp, TermTextScale.KEY_LABEL_MAX) (= dp of
// TermTextScale.cappedDp), uses SettingsText.KEYCAP_* metrics, shrinks preview labels to fit like TermKeyBar
// (TermTextScale.fit, >= 70 %) and ellipsizes the rest. These checks run the same pure-Java math (TermTextScale,
// KeyBarModel; compiled read-only from term/) on the real labels in res/ (EN + zh-TW).
// Text widths are an ESTIMATE (no fonts on the JVM): JetBrains Mono advance 0.60 em (its real 600/1000 units); sans
// weight 600 with a conservative 0.62 em per Latin lowercase / digit, 0.72 em per capital, 1.0 em per CJK character
// (Roboto Medium's real lowercase average is ~0.55 em). Line height 1.32 em (JetBrains Mono's ascent + descent; the
// framework sans is ~1.17 em). Run by tools/settings10_test.sh from SettingsTextTest's main.

import com.lulabs.consolu.term.KeyBarModel
import com.lulabs.consolu.term.TermTextScale
import java.io.File

private var kcPassed = 0
private var kcFailed = 0

private fun kc(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { kcPassed++; println("[PASS] $name") } else { kcFailed++; println("[FAIL] $name ${detail()}") }
}

private const val LINE_EM = 1.32f
private const val MONO_EM = 0.60f
private val LITERALS = setOf("|", "/", "~", "-")

/** Same rule as KeyBarEditor.isLiteral. */
private fun isLiteral(id: String) = id in LITERALS || (id.length == 1 && !id[0].isLetterOrDigit())

/** Estimated advance of [label] in em (see the file header). */
private fun ems(label: String, mono: Boolean): Float {
    if (mono) return label.codePointCount(0, label.length) * MONO_EM
    var e = 0f
    var i = 0
    while (i < label.length) {
        val cp = label.codePointAt(i)
        e += when {
            cp >= 0x2E80 -> 1.0f
            Character.isUpperCase(cp) -> 0.72f
            else -> 0.62f
        }
        i += Character.charCount(cp)
    }
    return e
}

private fun near(a: Float, b: Float) = Math.abs(a - b) < 1e-4f

/** vs_cap_<id> / cn_key_snip values from every values file of [dir] (regex, no XML library needed). */
private fun capStrings(dir: File): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    val re = Regex("<string name=\"(vs_cap_[a-z]+|cn_key_snip)\">([^<]*)</string>")
    dir.listFiles { f -> f.name.endsWith(".xml") }?.sortedBy { it.name }?.forEach { f ->
        for (m in re.findAll(f.readText(Charsets.UTF_8))) out[m.groupValues[1]] = m.groupValues[2]
    }
    return out
}

/** The cap label KeyBarEditor.capLabel shows for [id] (null = the key is drawn as an icon). */
private fun capLabel(id: String, caps: Map<String, String>): String? = when (id) {
    "arrows", "kbd", KeyBarModel.SNIP -> null
    in LITERALS -> id
    else -> caps["vs_cap_$id"] ?: if (id.length >= 2 && id[0] == 'f' && id.substring(1).all { it.isDigit() }) id.uppercase() else id
}

/** Width of the preview box for a screen [w] dp wide: the sheet is full width up to 600 dp, else 560 dp; 12 dp margins. */
private fun previewBoxDp(w: Float) = (if (w > 600f) 560f else w) - 24f

internal fun keyCapChecks(root: File?) {
    val max = TermTextScale.KEY_LABEL_MAX
    kc("keycap_cap_is_term_key_label_max_1_3", near(max, 1.3f)) { "KEY_LABEL_MAX=$max" }
    kc("keycap_preview_sizes_match_termkeybar_13_15", SettingsText.KEYCAP_PREVIEW_SANS_SP == 13f && SettingsText.KEYCAP_MONO_SP == 15f)
    kc("keycap_min_height_36_row_max_width_96", SettingsText.KEYCAP_MIN_H_DP == 36 && SettingsText.KEYCAP_ROW_MAX_W_DP == 96)

    // Follows Text size (and a smaller system scale) up to the 1.3x cap, like the terminal's key bar.
    val sps = floatArrayOf(SettingsText.KEYCAP_PREVIEW_SANS_SP, SettingsText.KEYCAP_MONO_SP, SettingsText.KEYCAP_ROW_SANS_SP)
    for (sp in sps) {
        kc("keycap_${sp}sp_follow_1_0", near(TermTextScale.cappedDp(sp, 1.0f, max), sp))
        kc("keycap_${sp}sp_system_0_85_kept", near(TermTextScale.cappedDp(sp, 0.85f, max), sp * 0.85f))
        kc("keycap_${sp}sp_system_1_15_followed", near(TermTextScale.cappedDp(sp, 1.15f, max), sp * 1.15f))
        kc("keycap_${sp}sp_large_1_3", near(TermTextScale.cappedDp(sp, 1.3f, max), sp * 1.3f))
        kc("keycap_${sp}sp_largest_2_0_capped_1_3", near(TermTextScale.cappedDp(sp, 2.0f, max), sp * 1.3f))
        kc("keycap_${sp}sp_bad_scale_is_1_0", near(TermTextScale.cappedDp(sp, Float.NaN, max), sp))
    }
    // The tallest capped label still fits the 36 dp minimum cell (preview: no vertical padding; rows: 2 + 2 dp).
    val tallest = TermTextScale.cappedDp(SettingsText.KEYCAP_MONO_SP, 2.0f, max) * LINE_EM
    kc("keycap_largest_line_fits_min_cell (est ${"%.1f".format(tallest)} dp <= ${SettingsText.KEYCAP_MIN_H_DP - 4})",
        tallest <= SettingsText.KEYCAP_MIN_H_DP - 4)
    // Shrink-to-fit floor, exactly as TermKeyBar applies it.
    val b = 19.5f
    kc("keycap_fit_unchanged_when_it_fits", TermTextScale.fit(b, 30f, 40f, b * TermTextScale.FIT_MIN_FRACTION) == b)
    val fitted = TermTextScale.fit(b, 60f, 50f, b * TermTextScale.FIT_MIN_FRACTION)
    kc("keycap_fit_shrinks_into_room", fitted < b && 60f * fitted / b <= 50f) { "fitted=$fitted" }
    kc("keycap_fit_never_below_70pct", TermTextScale.fit(b, 200f, 20f, b * TermTextScale.FIT_MIN_FRACTION) >= b * 0.7f - 1e-4f)

    if (root == null || !root.isDirectory) { kc("keycap_res_present (root arg)", false) { "no project root given" }; finish(); return }
    val res = File(root, "app/src/main/res")
    val en = capStrings(File(res, "values"))
    val zh = capStrings(File(res, "values-zh-rTW"))
    kc("keycap_cap_strings_found_en_zh (${en.size}/${zh.size})", en.size >= 11 && en.keys == zh.keys) { "en=${en.keys} zh=${zh.keys}" }
    val universe = (tokens(KeyBarModel.LAYOUT_WIDE) + listOf("del", "ins", KeyBarModel.SNIP)).distinct()

    for ((lang, caps) in listOf("en" to en, "zh" to zh)) {
        // Rows ("On the bar" / "More keys"): every text cap fits KEYCAP_ROW_MAX_W_DP at the cap -> never an ellipsis.
        var widest = 0f; var widestId = ""
        for (id in universe) {
            val label = capLabel(id, caps) ?: continue
            val mono = isLiteral(id)
            val size = TermTextScale.cappedDp(if (mono) SettingsText.KEYCAP_MONO_SP else SettingsText.KEYCAP_ROW_SANS_SP, 2.0f, max)
            val wdp = ems(label, mono) * size + 12f
            if (wdp > widest) { widest = wdp; widestId = id }
        }
        kc("keycap_rows_${lang}_widest_fits_row_max (est ${"%.1f".format(widest)} dp '$widestId' <= ${SettingsText.KEYCAP_ROW_MAX_W_DP})",
            widest <= SettingsText.KEYCAP_ROW_MAX_W_DP)

        // Preview: the Automatic bars at Text size Largest. Each text cap shrinks to fit (>= 70 %) and none ellipsizes.
        for (w in floatArrayOf(360f, 393f, 412f, 600f, 800f)) {
            for (compact in booleanArrayOf(false, true)) {
                val ids = tokens(KeyBarModel.autoSpec(w, false, compact))
                val plan = KeyBarModel.plan(ids, w, compact)
                val scale = previewBoxDp(w) / plan.widthDp
                var text = 0; var shrunk = 0; var cut = 0; var minRatio = 1f
                for (cell in plan.cells) {
                    if (cell.kind != KeyBarModel.K_KEY) continue
                    val label = capLabel(cell.id, caps) ?: continue
                    text++
                    val mono = isLiteral(cell.id)
                    val base = TermTextScale.cappedDp(if (mono) SettingsText.KEYCAP_MONO_SP else SettingsText.KEYCAP_PREVIEW_SANS_SP, 2.0f, max)
                    val room = cell.w * scale - 4f
                    val measured = ems(label, mono) * base
                    val s = TermTextScale.fit(base, measured, room, base * TermTextScale.FIT_MIN_FRACTION)
                    if (s < base) shrunk++
                    if (measured * s / base > room + 0.01f) cut++
                    minRatio = Math.min(minRatio, s / base)
                }
                val tag = "keycap_preview_${lang}_${w.toInt()}dp_${if (compact) "compact" else "auto"}"
                kc("$tag: $text text caps, $shrunk shrunk (min ${"%.0f".format(minRatio * 100)} %), $cut ellipsized", text > 0 && cut == 0)
            }
        }
    }
    // Information only (no pass/fail): every key the editor offers switched on, at 360 dp (the most crowded custom bar).
    run {
        val plan = KeyBarModel.plan(universe, 360f, false)
        var cut = 0; var text = 0
        for (cell in plan.cells) {
            if (cell.kind != KeyBarModel.K_KEY) continue
            val label = capLabel(cell.id, en) ?: continue
            text++
            val mono = isLiteral(cell.id)
            val base = TermTextScale.cappedDp(if (mono) SettingsText.KEYCAP_MONO_SP else SettingsText.KEYCAP_PREVIEW_SANS_SP, 2.0f, max)
            val room = cell.w * previewBoxDp(360f) / plan.widthDp - 4f
            val m = ems(label, mono) * base
            if (m * TermTextScale.fit(base, m, room, base * TermTextScale.FIT_MIN_FRACTION) / base > room + 0.01f) cut++
        }
        println("[INFO] keycap_preview_all_${universe.size}_keys_360dp_en: rows=${plan.cells.maxOf { it.row } + 1} text caps=$text ellipsized=$cut (full name stays in the description)")
    }
    finish()
}

private fun tokens(spec: String): List<String> = spec.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

private fun finish() {
    println("SETTINGS10R2 KeyCap: $kcPassed/${kcPassed + kcFailed} passed")
    if (kcFailed > 0) keyCapFailed = true
}

/** Read by SettingsTextTest's main for its exit code. */
internal var keyCapFailed = false
