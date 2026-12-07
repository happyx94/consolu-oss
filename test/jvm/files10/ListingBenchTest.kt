package com.lulabs.consolu.files10test

import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.core.sftp.SftpLongname
import com.lulabs.consolu.sftptest.Metrics
import com.lulabs.consolu.sftptest.client
import com.lulabs.consolu.sftptest.freshDir
import com.lulabs.consolu.ui.files.model.FileKinds
import com.lulabs.consolu.ui.files.model.Fmt
import com.lulabs.consolu.ui.files.model.Listing
import com.lulabs.consolu.ui.files.model.ListingBuffer
import com.lulabs.consolu.ui.files.model.Names
import com.lulabs.consolu.ui.files.model.Perms
import com.lulabs.consolu.ui.files.model.SortKey
import com.lulabs.consolu.ui.files.model.SortSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId

/*
 * files10 (Consolu 1.0 P-3, M1 "Files: a 2,000-entry folder lists and scrolls, render ≤ 1 s after the listing arrives").
 * A JVM/headless benchmark of the listing pipeline, printed as a table (ms per stage, bytes allocated on this thread):
 *   A  SFTP READDIR + parse: SftpClient.list over the host's own OpenSSH sftp-server (process pipes, no network), the
 *      longname owner/group parse alone (vc38 regex split vs SftpLongname);
 *   B  model: Listing.view (filter + sort) per sort key, vc38 code (Ref) vs now;
 *   C  progressive render: every READDIR batch (100 entries) re-sorting the snapshot (the worst case: batches spaced
 *      > ListingBuffer's 120 ms gap), vc38 vs now;
 *   D  row bind, pure part: what FileRowView.bind computes per row (kind, sub line parts, a11y parts) for one screen
 *      (15 rows) and for every row (a full fling);
 *   E  the main-thread work once the whole listing has arrived: final view + counts + one screen of binds.
 * "cold" = the first run in this JVM (interpreter + JIT warming, closest to a phone's first open); "warm" = median of 5
 * after 3 warm-ups. Android views (drawables, text layout) are not in a JVM: they are covered by the bind-path fixes
 * in FilesActivity / FilesUi (read, not measured here; device timing = Files' own "listing n= load= render=" log line).
 */
class ListingBenchTest {
    private val zone = ZoneId.of("UTC")
    private val now = 1_731_700_000_000L
    private val rows = ArrayList<String>()

    private val tmx: Any? = try { java.lang.management.ManagementFactory.getThreadMXBean() } catch (_: Throwable) { null }
    private val allocM = try { Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType) } catch (_: Throwable) { null }
    private fun allocated(): Long = try { (allocM?.invoke(tmx, Thread.currentThread().id) as? Long) ?: -1L } catch (_: Throwable) { -1L }

    private class M(val coldMs: Double, val warmMs: Double, val bytes: Long)

    private fun <T> measure(block: () -> T): M {
        val a0 = allocated(); val t0 = System.nanoTime()
        block()
        val cold = (System.nanoTime() - t0) / 1e6
        val bytes = if (a0 >= 0) allocated() - a0 else -1
        repeat(3) { block() }
        val ws = (1..5).map { val t = System.nanoTime(); block(); (System.nanoTime() - t) / 1e6 }.sorted()
        return M(cold, ws[2], bytes)
    }

    private fun row(stage: String, n: Int, what: String, m: M) {
        val l = String.format("| %-2s | %6d | %-44s | %9.2f | %9.2f | %12s |", stage, n, what, m.coldMs, m.warmMs,
            if (m.bytes >= 0) String.format("%,d", m.bytes) else "n/a")
        rows.add(l)
        val key = "files10.bench.${stage}.n$n." + what.replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').lowercase()
        Metrics.num("${key}_warm_ms", String.format("%.2f", m.warmMs))
    }

    private fun printTable() {
        println("== files10 listing benchmark (JVM/headless) on ${java.net.InetAddress.getLocalHost().hostName} " +
            "${System.getProperty("os.arch")} java ${System.getProperty("java.version")}")
        println("| st | n      | stage                                        | cold ms   | warm ms   | bytes (cold) |")
        println("|----|--------|----------------------------------------------|-----------|-----------|--------------|")
        rows.forEach { println(it) }
    }

    /** One FileRowView.bind's pure work (FilesActivity.FileRowView.bind + FilesUi.subLine + rowA11y parts). */
    private fun bindPure(e: RemoteEntry, sb: StringBuilder): Int {
        val kind = FileKinds.classify(e)                       // once per bind since files10 (was twice)
        val date = Fmt.shortDate(e.mtimeSec, now, zone, Fmt.Lang.EN)
        val mode = Perms.rwx(e.permissions)
        val owner = Fmt.owner(e.ownerName, e.uid)
        sb.setLength(0)
        sb.append(Names.visible(e.name))
        if (e.type == EntryType.FILE) sb.append(Fmt.size(e.size)).append(" · ")
        sb.append(date).append(" · ").append(mode).append(' ').append(owner)
        sb.append(Perms.octal(e.permissions))
        return kind.ordinal + sb.length
    }

    private fun longnames(list: List<RemoteEntry>) = list.map {
        val t = when (it.type) { EntryType.DIRECTORY -> 'd'; EntryType.SYMLINK -> 'l'; else -> '-' }
        "${t}rw-r--r--    1 ${it.ownerName ?: "root"}     ${it.groupName ?: "adm"}  ${String.format("%10d", it.size)} Nov  9 14:05 ${it.name}"
    }

    private fun makeDir(n: Int): File {
        val d = freshDir("files10-bench-$n")
        val sub = File(d, "big").apply { mkdirs() }
        for (e in Synth.listing(n)) {
            val f = File(sub, e.name)
            when (e.type) {
                EntryType.DIRECTORY -> f.mkdir()
                EntryType.SYMLINK -> Files.createSymbolicLink(f.toPath(), File(sub, if (e.linkTargetType == null) "missing-${e.name}" else "..").toPath())
                else -> f.createNewFile()
            }
        }
        return sub
    }

    @Test fun pipelineTable() {
        for (n in listOf(2_000, 10_000)) {
            val list = Synth.listing(n)
            assertEquals(n, list.size)

            // A — SFTP READDIR + parse over a local sftp-server
            val dir = makeDir(n)
            val fs = client(dir.parentFile)
            try {
                var got = 0; var firstMs = -1.0
                val a = measure {
                    val t = System.nanoTime(); var first = -1L
                    got = fs.list(dir.absolutePath, null) { if (first < 0) first = System.nanoTime() - t }.size
                    if (firstMs < 0) firstMs = first / 1e6
                }
                assertEquals(n, got)
                row("A", n, "sftp list (local sftp-server, pipes)", a)
                rows.add(String.format("| A  | %6d | %-44s | %9.2f | %9s | %12s |", n, "  first batch arrived (cold run)", firstMs, "", ""))
            } finally { fs.close() }
            val lns = longnames(list)
            row("A", n, "longname parse, vc38 regex split", measure { var c = 0; for (l in lns) if (Ref.ownerGroup(l) != null) c++; c })
            row("A", n, "longname parse, SftpLongname", measure { var c = 0; for (l in lns) if (SftpLongname.ownerGroup(l) != null) c++; c })

            // B — model
            for (s in listOf(SortSpec(), SortSpec(SortKey.SIZE, true), SortSpec(SortKey.MODIFIED, true), SortSpec(SortKey.TYPE))) {
                val tag = "${s.key.name.lowercase()}${if (s.descending) " desc" else ""}"
                row("B", n, "view $tag, vc38", measure { Ref.sort(Listing.filter(list, "", false), s) })
                row("B", n, "view $tag, now", measure { Listing.view(list, s, "", false) })
            }
            row("B", n, "view name + filter \"conf\"", measure { Listing.view(list, SortSpec(), "conf", false) })
            row("B", n, "view name + glob \"*.log*\"", measure { Listing.view(list, SortSpec(), "*.log*", false) })

            // C — progressive: re-sort the snapshot on every 100-entry batch (worst case)
            fun progressive(sorter: (List<RemoteEntry>) -> List<RemoteEntry>): Int {
                val buf = ListingBuffer(0); var t = 0L; var renders = 0
                for (i in list.indices step 100) { if (buf.add(list.subList(i, minOf(list.size, i + 100)), t)) { sorter(Listing.filter(buf.snapshot(), "", false)); renders++ }; t += 200 }
                return renders
            }
            row("C", n, "progressive re-sorts (${n / 100} batches), vc38", measure { progressive { Ref.sort(it, SortSpec()) } })
            row("C", n, "progressive re-sorts (${n / 100} batches), now", measure { progressive { Listing.sort(it, SortSpec()) } })

            // D — row bind (pure part)
            val shown = Listing.view(list, SortSpec(), "", false)
            val sb = StringBuilder()
            row("D", n, "bind 15 rows (one screen)", measure { var x = 0; for (i in 0 until 15) x += bindPure(shown[i], sb); x })
            row("D", n, "bind every row (a full fling)", measure { var x = 0; for (e in shown) x += bindPure(e, sb); x })

            // E — main thread once the whole listing arrived (FilesActivity.reload → renderList + renderMeta + binds)
            val e = measure {
                val v = Listing.view(list, SortSpec(), "", false)
                Listing.counts(list, v)
                var x = 0; for (i in 0 until 15) x += bindPure(v[i], sb); x
            }
            row("E", n, "after arrival: view + counts + 15 binds", e)
            if (n == 2_000) {
                Metrics.num("files10.budget.n2000_after_arrival_cold_ms", String.format("%.2f", e.coldMs))
                Metrics.num("files10.budget.n2000_after_arrival_warm_ms", String.format("%.2f", e.warmMs))
                // 1 s on a mid-range phone; the JVM bound leaves ≥ 10× headroom for ART + a slower CPU
                assertTrue("2,000 entries after arrival warm ${e.warmMs} ms > 100 ms", e.warmMs <= 100.0)
            }
        }
        printTable()
    }
}
