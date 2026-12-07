package com.lulabs.consolu.ui.kit

import android.text.TextUtils
import android.widget.TextView

/**
 * Lu Labs (Consolu 1.0, lane fix46b — F43b-1): keeps a name inside a wrapping text whole or middle-ellipsized, never
 * broken inside a token ([NameLine]). Used by Sheet.header's sub-line (the editor's Backups sheet: 「%1$s · newest first」
 * broke the file name mid-word at Text size Largest, zh). Re-decided only when the view's width changes; the text the
 * view shows is replaced (post) only when the choice differs; TalkBack reads the full text (contentDescription).
 */
object NameFit {
    /** [tv] shows [full], which contains [name]; from now on the name is shown whole or middle-ellipsized (see [choose]). */
    fun keep(tv: TextView, full: String, name: String) {
        val at = if (name.isEmpty()) -1 else full.indexOf(name)
        if (at < 0) return
        tv.contentDescription = full
        var seen = -1
        tv.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
            val w = r - l - tv.compoundPaddingLeft - tv.compoundPaddingRight
            if (w > 0 && w != seen) {
                seen = w
                val pick = choose(tv, full, name, at, w)
                if (tv.text?.toString() != pick) tv.post { tv.text = pick }
            }
        }
    }

    /**
     * The text to show at [w] px: [full] when its layout passes [NameLine.ok]; else the name middle-ellipsized
     * (TextUtils.ellipsize, MIDDLE) to each of [NameLine.BUDGETS] × [w] in turn, the first that passes (the last as the
     * fallback).
     */
    fun choose(tv: TextView, full: String, name: String, at: Int, w: Int): String {
        if (NameLine.ok(full, at, at + name.length, TextLines.ends(tv, full, w))) return full
        var last = full
        for (b in NameLine.BUDGETS) {
            val shown = TextUtils.ellipsize(name, tv.paint, w * b, TextUtils.TruncateAt.MIDDLE).toString()
            if (shown.isEmpty()) continue
            val cand = NameLine.replaceName(full, at, name.length, shown)
            last = cand
            if (NameLine.ok(cand, at, at + shown.length, TextLines.ends(tv, cand, w))) return cand
        }
        return last
    }
}
