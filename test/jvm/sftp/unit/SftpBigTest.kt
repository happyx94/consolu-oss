package com.lulabs.consolu.sftptest

import com.lulabs.consolu.core.sftp.ConflictPolicy
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.SftpClient
import com.lulabs.consolu.core.sftp.SftpOptions
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicReference

/** 100 MiB round trip, 5k listing, concurrency on one client, connection loss + resume (local pipes; no network). */
class SftpBigTest {
    companion object {
        lateinit var dir: File
        lateinit var big: String
        var bigSha = ""
        val BIG = 100L shl 20

        @JvmStatic @BeforeClass fun setUp() {
            dir = freshDir("big-" + System.nanoTime())
            big = "${dir.absolutePath}/100mb.bin"
            bigSha = PrngStream(BIG, 42).use { sha256(it) }
            // 5k folder: 4,800 files, 150 dirs, 50 links (5 dangling, 1 to a dir)
            sh("mkdir -p '${dir.absolutePath}/5k' && cd '${dir.absolutePath}/5k' && " +
                "for i in \$(seq 1 4800); do : > f\$i.conf; done && for i in \$(seq 1 150); do mkdir d\$i; done && " +
                "for i in \$(seq 1 44); do ln -s f\$i.conf l\$i; done && for i in \$(seq 1 5); do ln -s gone\$i dead\$i; done && ln -s d1 ldir")
        }

        @JvmStatic @AfterClass fun tearDown() { sh("rm -rf '${dir.absolutePath}'") }
    }

    @Test fun roundTrip100MiB() {
        val fs = client(dir)
        try {
            var t = System.nanoTime()
            val r = fs.upload(PrngStream(BIG, 42), BIG, big, ConflictPolicy.FAIL)
            val upMs = (System.nanoTime() - t) / 1_000_000
            assertEquals(BIG, r.bytes)
            assertEquals(BIG, File(big).length())
            assertEquals(bigSha, sha256(File(big)))
            t = System.nanoTime()
            val h = HashSink()
            assertEquals(BIG, fs.download(big, h))
            val downMs = (System.nanoTime() - t) / 1_000_000
            assertEquals(bigSha, h.hex())
            Metrics.num("unit.pipe_100MiB_upload_ms", upMs); Metrics.num("unit.pipe_100MiB_upload_mbit", mbps(BIG, upMs))
            Metrics.num("unit.pipe_100MiB_download_ms", downMs); Metrics.num("unit.pipe_100MiB_download_mbit", mbps(BIG, downMs))
            Metrics.num("unit.sha256_100MiB", bigSha.take(16))
        } finally { fs.close(); File(big).delete() }
    }

    @Test fun list5k() {
        val fs = client(dir)
        try {
            val times = ArrayList<Long>(); val firsts = ArrayList<Long>(); var batches = 0
            var l: List<com.lulabs.consolu.core.sftp.RemoteEntry> = emptyList()
            repeat(3) {
                val t = System.nanoTime(); var first = -1L; batches = 0
                l = fs.list("${dir.absolutePath}/5k", null) { if (first < 0) first = System.nanoTime() - t; batches++ }
                times.add((System.nanoTime() - t) / 1_000_000); firsts.add(first / 1_000_000)
            }
            assertEquals(5000, l.size)
            assertEquals(4800, l.count { it.type == EntryType.FILE })
            assertEquals(150, l.count { it.type == EntryType.DIRECTORY })
            assertEquals(50, l.count { it.type == EntryType.SYMLINK })
            assertEquals(5, l.count { it.type == EntryType.SYMLINK && it.linkTargetType == null })
            assertEquals(EntryType.DIRECTORY, l.first { it.name == "ldir" }.linkTargetType)
            assertTrue("batches $batches", batches > 1)
            Metrics.num("unit.pipe_list5k_ms_median", times.sorted()[1]); Metrics.num("unit.pipe_list5k_first_batch_ms_median", firsts.sorted()[1])
            Metrics.num("unit.pipe_list5k_batches", batches)
        } finally { fs.close() }
    }

    @Test fun concurrentListAndDownloadOnOneClient() {
        val fs = client(dir)
        try {
            val f = File(dir, "20mb.bin"); PrngStream(20L shl 20, 9).use { s -> FileOutputStream(f).use { s.copyTo(it) } }
            val want = sha256(f)
            val err = AtomicReference<Throwable?>()
            val got = AtomicReference<String>()
            val dl = Thread { try { val h = HashSink(); fs.download(f.absolutePath, h); got.set(h.hex()) } catch (t: Throwable) { err.set(t) } }
            val counts = ArrayList<Int>()
            dl.start()
            repeat(3) { counts.add(fs.list("${dir.absolutePath}/5k").size) }
            val stats = (1..200).map { fs.stat("${dir.absolutePath}/5k/f$it.conf").size }
            dl.join(120_000)
            err.get()?.let { throw it }
            assertEquals(want, got.get())
            assertEquals(listOf(5000, 5000, 5000), counts)
            assertTrue(stats.all { it == 0L })
            // 8 threads hammering stat/list at once
            val ts = (1..8).map { k -> Thread { try { repeat(30) { fs.stat("${dir.absolutePath}/5k/f${k * 10 + it}.conf"); if (it % 10 == 0) fs.list("${dir.absolutePath}/5k/d$k") } } catch (t: Throwable) { err.set(t) } } }
            ts.forEach { it.start() }; ts.forEach { it.join(60_000) }
            err.get()?.let { throw it }
        } finally { fs.close() }
    }

    @Test fun connectionLossFailsPendingThenResume() {
        val f = File(dir, "30mb.bin"); PrngStream(30L shl 20, 11).use { s -> FileOutputStream(f).use { s.copyTo(it) } }
        val want = sha256(f)
        val ch = DroppingChannel(serverChannel(dir), Long.MAX_VALUE)
        val fs = SftpClient.start(ch)
        val closedWith = AtomicReference<Any?>("unset")
        fs.setOnClosed { closedWith.set(it) }
        ch.dropAfter = ch.seen.get() + (10L shl 20)
        val part = File(dir, "part.bin")
        var n0 = 0L
        try {
            FileOutputStream(part).use { out -> fs.download(f.absolutePath, out, 0, { d0, _ -> n0 = d0 }) }
            fail("expected CONNECTION_LOST")
        } catch (e: FsException) {
            assertEquals(FsError.CONNECTION_LOST, e.error)
        }
        assertFalse(fs.isOpen)
        val until = System.currentTimeMillis() + 5_000 // the listener runs after pending calls failed (documented)
        while (closedWith.get() == "unset" && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals(FsError.CONNECTION_LOST, closedWith.get())
        try { fs.list(dir.absolutePath); fail() } catch (e: FsException) { assertEquals(FsError.CONNECTION_LOST, e.error) }
        val have = part.length()
        assertTrue("partial $have", have in 1 until (30L shl 20))
        Metrics.num("unit.drop_partial_bytes", have)
        // resume on a new client from the bytes we have
        val fs2 = client(dir)
        try {
            FileOutputStream(part, true).use { out -> assertEquals((30L shl 20) - have, fs2.download(f.absolutePath, out, have)) }
        } finally { fs2.close() }
        assertEquals(want, sha256(part))
    }

    @Test fun terminalSharedPicksProfileAndSwitchesLive() {
        val f = File(dir, "8mb.bin"); PrngStream(8L shl 20, 21).use { s -> FileOutputStream(f).use { s.copyTo(it) } }
        val want = sha256(f)
        val fs = client(dir)
        try {
            assertTrue(fs.terminalShared)
            var r0 = fs.requestsSent; val h1 = HashSink(); fs.download(f.absolutePath, h1); val shared = fs.requestsSent - r0
            fs.terminalShared = false
            r0 = fs.requestsSent; val h2 = HashSink(); fs.download(f.absolutePath, h2); val bulk = fs.requestsSent - r0
            assertEquals(want, h1.hex()); assertEquals(want, h2.hex())
            // 8 MiB = 256 READs of 32 KiB vs 128 of 64 KiB, + OPEN, FSTAT, CLOSE and one EOF probe
            assertTrue("shared $shared bulk $bulk", shared in 256..262 && bulk in 128..134)
            // flip the profile while a download and an upload run: bytes stay intact
            val h3 = HashSink(); var k = 0
            fs.download(f.absolutePath, h3, 0, { _, _ -> k++; fs.terminalShared = k % 3 == 0 })
            assertEquals(want, h3.hex())
            k = 0
            fs.upload(PrngStream(8L shl 20, 21), 8L shl 20, "${dir.absolutePath}/flip.bin", ConflictPolicy.REPLACE, { _, _ -> k++; fs.terminalShared = k % 2 == 0 }, null)
            assertEquals(want, sha256(File(dir, "flip.bin")))
            Metrics.num("unit.requests_8MiB_shared_vs_bulk", "$shared/$bulk")
        } finally { fs.close() }
    }

    @Test fun pipelineDepthSweepLocal() {
        // Local-pipe sanity of the depth/chunk knobs (network numbers come from the IT): every setting returns the same bytes.
        val f = File(dir, "16mb.bin"); PrngStream(16L shl 20, 5).use { s -> FileOutputStream(f).use { s.copyTo(it) } }
        val want = sha256(f)
        for ((depth, chunk) in listOf(1 to 32768, 8 to 32768, 32 to 32768, 64 to 65536, 16 to 261120)) {
            val fs = client(dir, SftpOptions(readDepth = depth, readChunk = chunk, writeDepth = depth, writeChunk = chunk))
            try {
                val t = System.nanoTime()
                val h = HashSink(); fs.download(f.absolutePath, h)
                val ms = (System.nanoTime() - t) / 1_000_000
                assertEquals(want, h.hex())
                Metrics.num("unit.pipe_16MiB_down_N${depth}_S${chunk / 1024}K_mbit", mbps(16L shl 20, ms))
            } finally { fs.close() }
        }
    }
}
