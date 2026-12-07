package com.lulabs.consolu.ui.hosts

/**
 * Lu Labs (Consolu 1.0, lane fix46b — dev-emu F43b-2): the Hosts quick-connect row's title 「Connect to %s」 at large text.
 * Pure (no android.*), JVM-tested in test/jvm/fix46.
 *
 * fix46 (UX43-3) moved 「Save as host」 under the text when 「Connect to」 alone wouldn't fit beside it. With exactly that much
 * room the one-line title still showed 「Connect …」 (the END ellipsis takes the last characters; EN Largest 393 dp at typical
 * Roboto widths; zh 393 dp: 「連線到 19…」): the target wasn't visible. The fixed part that must fit beside the button is now
 * the title as shown with the first [PEEK] characters of the target and an ellipsis (「Connect to 192.…」), so the row stacks
 * unless some of the target shows; stacked, the title has the full text column.
 */
object QuickRowRules {
    /** Target characters that must show beside 「Save as host」. */
    const val PEEK = 4

    /** [target] cut to its first [n] characters + '…' (whole when it's no longer); a surrogate pair is never split. */
    fun peek(target: String, n: Int = PEEK): String {
        if (n <= 0) return "\u2026"
        if (target.length <= n) return target
        val end = if (Character.isHighSurrogate(target[n - 1])) n + 1 else n
        return if (end >= target.length) target else target.substring(0, end) + "\u2026"
    }
}
