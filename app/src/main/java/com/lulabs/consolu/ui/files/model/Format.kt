package com.lulabs.consolu.ui.files.model

import com.lulabs.consolu.core.sftp.TransferState
import com.lulabs.consolu.core.sftp.TransferStatus
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/*
 * Consolu 0.2 Files (lane files-ui): sizes, dates, transfer speed / ETA. Pure Kotlin (java.time, no android.*).
 * Unit words that need translating (items, ETA) are formatted by the UI from fl_* strings; these return numbers/parts.
 */
object Fmt {
    private val UNITS = arrayOf("B", "KB", "MB", "GB", "TB", "PB")

    /** 1024-based, as ls -lh / CX: "0 B", "812 B", "2.1 KB", "14.6 MB", "143 MB", "1.2 GB". */
    fun size(bytes: Long): String {
        if (bytes < 0) return "—"
        if (bytes < 1024) return "$bytes B"
        var v = bytes.toDouble()
        var u = 0
        while (v >= 1024 && u < UNITS.size - 1) { v /= 1024; u++ }
        // 1023.96 KB would print as "1024.0 KB": carry to the next unit instead
        if (v >= 999.95 && u < UNITS.size - 1) { v /= 1024; u++ }
        val s = if (v < 100) String.format(java.util.Locale.ROOT, "%.1f", v).removeSuffix(".0") else String.format(java.util.Locale.ROOT, "%.0f", v)
        return "$s ${UNITS[u]}"
    }

    /** Exact byte count with thin grouping for Properties: "1,234,567 bytes" style digits ("1,234,567"). */
    fun grouped(bytes: Long): String = String.format(java.util.Locale.ROOT, "%,d", bytes)

    enum class Lang { EN, ZH }

    private val MON = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /**
     * Row date (mock 04: "Nov 9"): today -> "14:05"; this year -> "Nov 9" / "11月9日"; older -> "Nov 9, 2025" /
     * "2025年11月9日". 24-hour clock (server context). [mtimeSec] ≤ 0 -> "".
     */
    fun shortDate(mtimeSec: Long, nowMs: Long, zone: ZoneId, lang: Lang): String {
        if (mtimeSec <= 0) return ""
        val t = ZonedDateTime.ofInstant(Instant.ofEpochSecond(mtimeSec), zone)
        val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
        if (t.toLocalDate() == now.toLocalDate()) return String.format(java.util.Locale.ROOT, "%02d:%02d", t.hour, t.minute)
        return if (t.year == now.year) {
            if (lang == Lang.ZH) "${t.monthValue}月${t.dayOfMonth}日" else "${MON[t.monthValue - 1]} ${t.dayOfMonth}"
        } else {
            if (lang == Lang.ZH) "${t.year}年${t.monthValue}月${t.dayOfMonth}日" else "${MON[t.monthValue - 1]} ${t.dayOfMonth}, ${t.year}"
        }
    }

    /** Properties: "2026-11-09 14:05:33" (ISO-like, unambiguous in both languages, mono). */
    fun fullDate(mtimeSec: Long, zone: ZoneId): String {
        if (mtimeSec <= 0) return "—"
        val t = ZonedDateTime.ofInstant(Instant.ofEpochSecond(mtimeSec), zone)
        return String.format(java.util.Locale.ROOT, "%04d-%02d-%02d %02d:%02d:%02d", t.year, t.monthValue, t.dayOfMonth, t.hour, t.minute, t.second)
    }

    /** "root" or "1000" when the server sent no name; "root:www-data" pair for Properties. */
    fun owner(name: String?, id: Int): String = name?.takeIf { it.isNotEmpty() } ?: if (id >= 0) id.toString() else "?"

    /** ETA split for the UI's localized "1 h 5 min" / "3 min" / "12 s". */
    data class Eta(val hours: Long, val minutes: Long, val seconds: Long)

    fun eta(sec: Long): Eta {
        val s = sec.coerceAtLeast(0)
        if (s >= 3600) { val m = (s + 59) / 60; return Eta(m / 60, m % 60, 0) }
        if (s >= 60) return Eta(0, (s + 30) / 60, 0)
        return Eta(0, 0, s)
    }
}

/**
 * Per-transfer speed: exponential moving average over samples (doneBytes at a time), so the Transfers sheet shows
 * a calm "4.2 MB/s · 12 s left" instead of a jumping figure. One meter per transfer id, fed from queue updates.
 */
class SpeedMeter(private val halfLifeMs: Long = 1500) {
    private var lastMs = -1L
    private var lastBytes = 0L
    private var rate = 0.0 // bytes per ms
    private var have = false

    fun sample(nowMs: Long, doneBytes: Long) {
        if (lastMs < 0) { lastMs = nowMs; lastBytes = doneBytes; return }
        val dt = nowMs - lastMs
        if (dt <= 0) return
        val db = (doneBytes - lastBytes).coerceAtLeast(0)
        val inst = db.toDouble() / dt
        if (!have) { rate = inst; have = true } else {
            val a = 1.0 - Math.pow(0.5, dt.toDouble() / halfLifeMs)
            rate += a * (inst - rate)
        }
        lastMs = nowMs; lastBytes = doneBytes
    }

    /** Bytes per second, or null before the second sample. */
    fun bytesPerSec(): Long? = if (have) (rate * 1000).toLong() else null

    /** Seconds left, or null when unknown (no rate yet, rate 0, total unknown). */
    fun etaSec(total: Long, done: Long): Long? {
        val r = bytesPerSec() ?: return null
        if (r <= 0 || total <= 0 || done > total) return null
        return (total - done + r - 1) / r
    }
}

/** Toolbar badge + Transfers sheet header summary. */
data class TransferSummary(val active: Int, val failed: Int, val done: Int, val doneBytes: Long, val totalBytes: Long) {
    /** 0..1 over active transfers with a known total; null when unknown (indeterminate ring). */
    val fraction: Float? get() = if (totalBytes > 0) (doneBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f) else null

    companion object {
        fun of(states: List<TransferState>, sessionId: String? = null): TransferSummary {
            val s = if (sessionId == null) states else states.filter { it.sessionId == sessionId }
            val active = s.filter { it.isActive }
            val known = active.filter { it.totalBytes > 0 }
            return TransferSummary(active.size, s.count { it.status == TransferStatus.FAILED },
                s.count { it.status == TransferStatus.DONE }, known.sumOf { it.doneBytes.coerceAtMost(it.totalBytes) },
                known.sumOf { it.totalBytes })
        }
    }
}
