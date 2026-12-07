package com.lulabs.consolu.ui.common

import android.content.Context
import com.lulabs.consolu.R

/**
 * Lu Labs (Consolu 1.0, P-2, lane kit10): TalkBack label helpers.
 *
 * [join] builds one spoken label from parts with the locale's own separator — `cl_a11y_join` (EN ", ", zh-TW 「，」) — so
 * no screen hand-writes an ASCII ", " or 「、」 join. Null or blank parts are skipped, so optional pieces (a count, a
 * note, a state) need no `if`. Each part is trimmed of separators a caller left at its ends, so a part that already ends
 * in "," / 「，」 doesn't double the pause. (Rule: KitRules.join, JVM-tested in test/jvm/kit10.)
 *
 *     row.contentDescription = A11y.join(ctx, label, note)          // "Delete, Can't be undone" / 「刪除，無法復原」
 *     chip.contentDescription = A11y.join(ctx, label, count?.toString())
 *     A11y.joinAll(ctx, listOf(name, state, ago))
 */
object A11y {
    /** `cl_a11y_join` for [ctx]'s locale. */
    fun sep(ctx: Context): String = ctx.getString(R.string.cl_a11y_join)

    /** The parts that aren't null / blank, joined with [sep]; "" when none is left. */
    fun join(ctx: Context, vararg parts: CharSequence?): String = KitRules.join(sep(ctx), parts.asList())

    /** List form of [join]. */
    fun joinAll(ctx: Context, parts: List<CharSequence?>): String = KitRules.join(sep(ctx), parts)
}
