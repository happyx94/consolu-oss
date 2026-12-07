package com.lulabs.consolu.ui.kit

/**
 * Lu Labs (Consolu 1.1, lane fix47): pure rules (no android.*) behind fix47's kit changes, JVM-tested by
 * test/jvm/fix47 (tools/fix47_test.sh).
 */

/** N44-2: when an ASCII-only field asks the keyboard for an en-US layout ([AsciiIme.pin]). */
object AsciiImeRule {
    /** Any app language other than English (zh-TW today; also a system language Consolu falls back to English for). */
    fun wants(language: String?): Boolean = !language.isNullOrEmpty() && !language.equals("en", ignoreCase = true)
}

/**
 * N44-1 (dev-emu-vc44: the Self-test footer stayed side by side at EN Largest 360 with 「Test / again」 and 「Copy / report」
 * each on 2 lines): a [PairRow] stacks when, side by side, any pill would break inside a word or be cut (fix46b) OR needs
 * more than one line. Each pill then gets the full row and, at every size checked, one line.
 */
object PairRules {
    /** [whole] = each visible pill's side-by-side label breaks only between words and isn't cut; [lines] = its line count. */
    fun stack(whole: List<Boolean>, lines: List<Int>): Boolean = whole.any { !it } || lines.any { it > 1 }
}

/**
 * UX44-2 (review-ux-vc44): a [StackRow] whose owner asks for it ([StackRow.stackAtHuge], the Files root banner) stacks at
 * Text size ≥ 1.5× (KitRules.isHuge) even when every word fits beside the action; otherwise the word rule decides
 * ([HeaderRules.stackWords]).
 */
object StackRules {
    fun stack(byWords: Boolean, actionShown: Boolean, stackAtHuge: Boolean, huge: Boolean): Boolean =
        byWords || (actionShown && stackAtHuge && huge)
}
