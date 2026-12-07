package com.lulabs.consolu.ui.workspace

/**
 * Consolu 1.2.27 C62-B (fix90 item 1d): the workspace title (the host name) after the 1.2.26 Disconnect button took 48 dp
 * of the bar. 1.2.26 cut a long name at its end (17 sp, one line): at 360 dp / 1.3x 「raspberrypi-4b」 showed 9 of 14
 * characters. Now, before any character goes, the title shrinks — at most to [MIN_SCALE] (1.2.27: 15 sp of 17 sp, still the
 * title's weight and above the 12.5 sp sub-line); if it still doesn't fit it is cut in the MIDDLE (「raspb…pi-4b」), so the
 * end of the name — where host names usually differ (-4b, -primary / -replica, web-01 / web-02) — stays visible. TalkBack
 * keeps the whole name (the title's contentDescription). The sub-line keeps its own rules (fitSubLine: the timing drops
 * first). Pure Kotlin (JVM-tested by tools/fix90_test.sh / tools/fix91_test.sh; widths measured by tools/fix90_barfit.py /
 * tools/fix91_barfit.py).
 * 1.2.28 C63-B (scope 4): the floor [MIN_SCALE] is 14 sp of 17 sp (was 15 sp) — still the title's weight and above the
 * 12.5 sp sub-line. At 360 dp × 1.3x 「homeassistant」 (13) and 「raspberrypi-4b」 (14) now fit whole (1.2.27: 10 / 11
 * shown); tools/fix91_barfit.py: 64/64 cells ≥ 1.2.27, cut titles 18 → 14.
 */
object BarTitleFit {
    const val MIN_SCALE = 14f / 17f

    /** Shrinks aim 2 % under the room: text measured at a scaled size isn't exactly linear (hinting, rounding). */
    const val FIT_MARGIN = 0.98f

    /** Text scale for a title [width] px wide (at the base size) in [room] px: 1 when it fits, else room/width less [FIT_MARGIN], ≥ MIN_SCALE. */
    fun scale(width: Float, room: Float): Float = when {
        room <= 0f || width <= 0f || width <= room -> 1f
        else -> maxOf(MIN_SCALE, room / width * FIT_MARGIN)
    }

    /** Whether the title, [scaledWidth] px at the chosen scale, still needs a (middle) cut in [room] px. */
    fun cut(scaledWidth: Float, room: Float): Boolean = room > 0f && scaledWidth > room
}
