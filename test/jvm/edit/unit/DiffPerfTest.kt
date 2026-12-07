package com.lulabs.consolu.edittest.unit

import com.lulabs.consolu.core.edit.Decoded
import com.lulabs.consolu.core.edit.LineDiff
import com.lulabs.consolu.core.edit.TextCodec
import com.lulabs.consolu.edittest.Metrics
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * D-6 perf: 1 MiB vs 1 MiB with 1 % of the lines edited at scattered places (the brief's case), plus 5 % / 10 % and an
 * insert/delete mix. Reports JVM medians as NUM lines (1 aarch64 Neoverse-N1 core); target < 300 ms
 * phone-equivalent. Every result is checked: applying the hunks reproduces the new text.
 */
class DiffPerfTest {
    private fun configText(r: Random, bytes: Int): MutableList<String> {
        val keys = listOf("server_name", "proxy_pass", "listen", "root", "location", "add_header", "ssl_certificate", "include", "log_format", "keepalive_timeout")
        val out = ArrayList<String>(); var n = 0
        while (n < bytes) {
            val indent = " ".repeat(4 * r.nextInt(3))
            val l = "$indent${keys[r.nextInt(keys.size)]} value-${r.nextInt(1_000_000)} /srv/app/${r.nextInt(5000)};"
            out.add(l); n += l.length + 1
        }
        return out
    }

    private fun timeMedian(runs: Int, f: () -> Unit): Long {
        val t = LongArray(runs)
        for (i in 0 until runs) { val t0 = System.nanoTime(); f(); t[i] = (System.nanoTime() - t0) / 1_000_000 }
        t.sort(); return t[runs / 2]
    }

    private fun case(label: String, pct: Double, mix: Boolean) {
        val r = Random(label.hashCode().toLong())
        val oldL = configText(r, 1 shl 20)
        val newL = ArrayList(oldL)
        val edits = (oldL.size * pct / 100).toInt()
        val idx = (0 until edits).map { r.nextInt(newL.size) }.toSortedSet().reversed()
        var ins = 0; var del = 0
        for (i in idx) {
            when (if (mix) r.nextInt(3) else 0) {
                0 -> newL[i] = newL[i].replace(";", " # edited;")
                1 -> { newL.add(i, "    added_line value-${r.nextInt(1000)};"); ins++ }
                else -> { newL.removeAt(i); del++ }
            }
        }
        val old = oldL.joinToString("\n", postfix = "\n"); val new = newL.joinToString("\n", postfix = "\n")
        repeat(3) { LineDiff.diff(old, new) } // warm-up (JIT)
        val ms = timeMedian(5) { LineDiff.diff(old, new) }
        val d = LineDiff.diff(old, new)
        assertEquals(linesOf(new), applyHunks(old, d))
        Metrics.num("edit.diff.$label.old_bytes", old.length); Metrics.num("edit.diff.$label.lines", oldL.size)
        Metrics.num("edit.diff.$label.edited_lines", idx.size); Metrics.num("edit.diff.$label.hunks", d.hunks.size)
        Metrics.num("edit.diff.$label.stats", "${d.stats.changed}c/${d.stats.added}a/${d.stats.removed}r")
        Metrics.num("edit.diff.$label.approximate", d.approximate)
        Metrics.num("edit.diff.$label.median_ms", ms)
        if (!mix) assertEquals(idx.size, d.stats.changed)
        else assertEquals(newL.size - oldL.size, d.stats.added - d.stats.removed) // net line count; validity proven above
        Metrics.num("edit.diff.$label.ins_del", "$ins/$del")
    }

    @Test fun oneMiBOnePercent() = case("1mib_1pct", 1.0, false)
    @Test fun oneMiBFivePercent() = case("1mib_5pct", 5.0, false)
    @Test fun oneMiBTenPercentMixed() = case("1mib_10pct_mix", 10.0, true)

    @Test fun encodeOneMiB() {
        val r = Random(9)
        val lines = configText(r, 1 shl 20)
        // mixed endings: every 7th line CRLF, so encode has to align
        val raw = StringBuilder(); for ((i, l) in lines.withIndex()) raw.append(l).append(if (i % 7 == 0) "\r\n" else "\n")
        val bytes = raw.toString().toByteArray()
        val dec = TextCodec.decode(bytes, 2 shl 20) as Decoded.Text
        val edited = dec.text.split('\n').toMutableList()
        for (k in 0 until edited.size / 100) { val i = r.nextInt(edited.size - 1); edited[i] = edited[i] + " x" }
        val newText = edited.joinToString("\n")
        repeat(3) { TextCodec.encode(newText, dec) }
        val ms = timeMedian(5) { TextCodec.encode(newText, dec) }
        val decodeMs = timeMedian(5) { TextCodec.decode(bytes, 2 shl 20) }
        assertArrayEquals(bytes, TextCodec.encode(dec.text, dec))
        assertTrue(dec.meta.mixed)
        Metrics.num("edit.codec.encode_1mib_1pct_median_ms", ms)
        Metrics.num("edit.codec.decode_1mib_median_ms", decodeMs)
    }
}
