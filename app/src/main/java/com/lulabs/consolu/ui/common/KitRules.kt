package com.lulabs.consolu.ui.common

/**
 * Lu Labs (Consolu 1.0, lane kit10): the pure rules behind the shared kit's P-1 / P-2 / N3 / N16 behaviour, kept free of
 * android.* so test/jvm/kit10 (tools/kit10_test.sh) runs them on any JVM. The Android-facing code (TextSizePrefs,
 * A11y, Fmt, ui/kit Stage + Nav) calls these; nothing here reads a Context.
 */
object KitRules {
    // ------------------------------------------------------------------------------------------ P-1 text size

    /** A system font scale that isn't a positive finite number (0 = undefined in a Configuration, NaN, ∞) counts as 1.0. */
    fun sane(systemScale: Float): Float = if (systemScale > 0f && systemScale.isFinite()) systemScale else 1.0f

    /** "No minimum" (TextSizePrefs FOLLOW): the effective scale is the system's own, also below 1.0. */
    const val NO_FLOOR = 0f

    /** `max(sane(systemScale), minScale)` — the in-app choice only ever raises the system's scale. */
    fun effectiveScale(systemScale: Float, minScale: Float): Float {
        val sys = sane(systemScale)
        return if (minScale.isFinite() && minScale > sys) minScale else sys
    }

    /** The fontScale for BaseActivity's override, or null when the system scale already meets [minScale]. */
    fun overrideScale(systemScale: Float, minScale: Float): Float? {
        val e = effectiveScale(systemScale, minScale)
        return if (e > sane(systemScale)) e else null
    }

    /** Ui.largeText / hugeText thresholds (a hair under 1.3 / 1.5 so float noise can't flip them). */
    const val LARGE_TEXT = 1.29f
    const val HUGE_TEXT = 1.49f

    fun isLarge(fontScale: Float): Boolean = sane(fontScale) >= LARGE_TEXT
    fun isHuge(fontScale: Float): Boolean = sane(fontScale) >= HUGE_TEXT

    // ------------------------------------------------------------------------------------------ P-2 TalkBack joins

    /** Separator characters a part may already carry at its ends (ASCII / full-width comma, ideographic comma, spaces). */
    private const val EDGE = ",，、 \u00A0\u3000"

    /** [parts] without null / blank entries, each trimmed of [EDGE] characters and whitespace at both ends, joined with [sep]. */
    fun join(sep: String, parts: List<CharSequence?>): String {
        val sb = StringBuilder()
        for (p in parts) {
            if (p == null) continue
            val t = p.toString().trim { it in EDGE || it.isWhitespace() }
            if (t.isEmpty()) continue
            if (sb.isNotEmpty()) sb.append(sep)
            sb.append(t)
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------------------------------ dialog action row

    /** Stack a dialog's 2+ action buttons when they overflow [avail] side by side or one of them was cut. */
    fun stackActions(avail: Int, used: Int, anyCut: Boolean, count: Int): Boolean = count > 1 && (anyCut || used > avail)

    // ------------------------------------------------------------------------------------------ N16 empty state

    /** review-ux-0.5 N16: up to this many body lines stay centred; more read left-aligned (start). */
    const val CENTRED_MAX_LINES = 3

    fun emptyBodyStart(lineCount: Int): Boolean = lineCount > CENTRED_MAX_LINES

    // ------------------------------------------------------------------------------------------ snackbar lift
    /**
     * 1.2.31 C66-B2 (fix94, rev-vc78 NIT-2): room (dp) a snack's main action needs between the lifted snack's bottom and the
     * stage top: the 48 dp action + the bar's 4 dp padding + its 12 dp bottom margin + 8 dp to spare.
     */
    const val SNACK_ACTION_ROOM_DP = 72

    /**
     * Stage.Snack's lift above the bottom inset: [lift] (≥ 0), but never so high that the action (Undo) leaves the screen —
     * at most [stageH] − [insetTop] − [insetBottom] − [roomPx] (≥ 0). Landscape + keyboard + large text can leave almost no
     * stage; the snack then drops back toward the bottom (over the bars) instead of pushing Undo off the top.
     * [stageH] ≤ 0 (not laid out yet) = no clamp.
     */
    fun snackLift(lift: Int, stageH: Int, insetTop: Int, insetBottom: Int, roomPx: Int): Int {
        val l = lift.coerceAtLeast(0)
        if (stageH <= 0) return l
        val max = (stageH - insetTop.coerceAtLeast(0) - insetBottom.coerceAtLeast(0) - roomPx.coerceAtLeast(0)).coerceAtLeast(0)
        return if (l > max) max else l
    }

    // ------------------------------------------------------------------------------------------ N3 relative times

    /** Units of a relative time (same names as core/ws GitRelTime.Unit, so `RelUnit.valueOf(u.name)` maps them). */
    enum class RelUnit { SECOND, MINUTE, HOUR, DAY, WEEK, MONTH, YEAR, FUTURE }

    /** One bucket of a relative time: [amount] [unit] (FUTURE / "now" carry amount 0). */
    data class Rel(val amount: Int, val unit: RelUnit)

    /**
     * The bucket Fmt.ago shows for an event [ageMs] ago (same thresholds: < 1 min = now (null), < 60 min minutes,
     * < 24 h hours, < 14 d days, else weeks). null = "now". A negative age (clock skew) counts as now, like Fmt.ago.
     */
    fun agoBucket(ageMs: Long): Rel? {
        val m = (ageMs / 60_000L).coerceAtLeast(0)
        return when {
            m < 1 -> null
            m < 60 -> Rel(m.toInt(), RelUnit.MINUTE)
            m < 60 * 24 -> Rel((m / 60).toInt(), RelUnit.HOUR)
            m < 60 * 24 * 14 -> Rel((m / (60 * 24)).toInt(), RelUnit.DAY)
            else -> Rel((m / (60 * 24 * 7)).toInt(), RelUnit.WEEK)
        }
    }

    /** The bucket Fmt.span shows for [ms] (< 1 min seconds, < 60 min minutes, < 48 h hours (≥ 1), else days). */
    fun spanBucket(ms: Long): Rel {
        val m = (ms / 60_000L).coerceAtLeast(0)
        return when {
            m < 1 -> Rel((ms / 1000).coerceAtLeast(0).toInt(), RelUnit.SECOND)
            m < 60 -> Rel(m.toInt(), RelUnit.MINUTE)
            m < 48 * 60 -> Rel((m / 60).toInt().coerceAtLeast(1), RelUnit.HOUR)
            else -> Rel((m / (60 * 24)).toInt(), RelUnit.DAY)
        }
    }
}
