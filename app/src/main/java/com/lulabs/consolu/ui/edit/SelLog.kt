package com.lulabs.consolu.ui.edit

/**
 * Lu Labs (Consolu 1.2.37, lane C72-B; phone report 1.2.36 row 12): the editor page's selection events (`selLog`) as
 * logcat lines under ConsoluEditor, for device QA of double tap / long-press / keyboard selection. Pure Kotlin (no
 * android.*) so tools/fix99_test.sh runs it on the JVM.
 *
 * Only offsets, the page's gesture word and flags are written, never file text. At most [PER_SEC] lines per rolling
 * second; lines over that are counted and the next written line says how many were skipped (`skipped=N`). [via] is one
 * of [VIAS] (anything else reads "other"); offsets are clamped to 0..[MAX_OFF].
 */
class SelLog(private val perSec: Int = PER_SEC) {
    private val times = ArrayDeque<Long>()
    var skipped = 0
        private set

    /** The line to write for this event at [nowMs] (monotonic), or null when the rate cap drops it (counted). */
    fun line(from: Int, to: Int, via: String?, ro: Boolean, none: Boolean, n: Int, tab: Int?, nowMs: Long): String? {
        while (times.isNotEmpty() && nowMs - times.first() >= 1000L) times.removeFirst()
        if (times.size >= perSec) { skipped++; return null }
        times.addLast(nowMs)
        val sb = StringBuilder("sel: ")
        if (none) sb.append("none") else sb.append("from=").append(off(from)).append(" to=").append(off(to))
        sb.append(" via=").append(if (via != null && via in VIAS) via else "other").append(" ro=").append(ro)
        if (n > 1) sb.append(" n=").append(n.coerceAtMost(MAX_OFF))
        if (tab != null) sb.append(" tab=").append(tab)
        if (skipped > 0) { sb.append(" skipped=").append(skipped); skipped = 0 }
        return sb.toString()
    }

    companion object {
        const val PER_SEC = 5
        const val MAX_OFF = 999_999_999
        val VIAS = setOf("dbl", "long", "key", "ptr", "other")
        private fun off(v: Int) = v.coerceIn(0, MAX_OFF)
    }
}
