package com.lulabs.consolu.sftptest

import com.lulabs.consolu.core.sftp.ByteSink
import com.lulabs.consolu.core.sftp.ByteSource
import com.lulabs.consolu.core.sftp.ConflictPolicy
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.RemoteFs
import com.lulabs.consolu.core.sftp.SftpClient
import com.lulabs.consolu.core.sftp.SftpOptions
import com.lulabs.consolu.core.sftp.FsCancel
import com.lulabs.consolu.core.sftp.FsProgress
import com.lulabs.consolu.core.sftp.WriteResult
import com.lulabs.consolu.core.sftp.TransferJob
import com.lulabs.consolu.core.sftp.TransferKind
import com.lulabs.consolu.core.sftp.TransferState
import com.lulabs.consolu.core.sftp.TransferStatus
import com.lulabs.consolu.core.sftp.Transfers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class TransfersTest {
    private lateinit var dir: File
    private val d get() = dir.absolutePath
    private val clients = ConcurrentHashMap<String, RemoteFs>()
    private val opened = CopyOnWriteArrayList<RemoteFs>()
    private lateinit var q: Transfers
    private val log = CopyOnWriteArrayList<List<TransferState>>()

    @Before fun setUp() {
        dir = freshDir("q-" + System.nanoTime())
        File(dir, "local").mkdirs()
        q = Transfers({ clients[it] })
        q.addListener { log.add(it) }
    }

    @After fun tearDown() {
        q.shutdown()
        opened.forEach { it.close() }
        sh("chmod -R u+rwx '$d' 2>/dev/null; rm -rf '$d'")
    }

    private fun open(sid: String, c: SftpClient = client(dir)): SftpClient { clients[sid] = c; opened.add(c); return c }
    private fun state(id: String) = q.jobs().first { it.id == id }
    private fun waitFor(id: String, vararg st: TransferStatus, ms: Long = 60_000): TransferState {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { val s = state(id); if (s.status in st) return s; Thread.sleep(10) }
        throw AssertionError("job $id still ${state(id).status} (wanted ${st.toList()}): ${state(id)}")
    }
    private fun mkfile(name: String, size: Long, seed: Long = 1): File =
        File(dir, name).also { f -> f.parentFile.mkdirs(); PrngStream(size, seed).use { s -> FileOutputStream(f).use { s.copyTo(it) } } }
    private fun leftovers() = sh("find '$d' -name '*.consolu-*' | wc -l").trim().toInt()

    @Test fun downloadAndUploadDone() {
        open("s1")
        val src = mkfile("remote.bin", 3_000_000)
        val sink = FileSink(File(dir, "local/remote.bin"))
        val id = q.enqueue(TransferJob(TransferKind.DOWNLOAD, "s1", "remote.bin", src.absolutePath, sink = sink))
        val s = waitFor(id, TransferStatus.DONE)
        assertEquals(3_000_000L, s.doneBytes); assertEquals(3_000_000L, s.totalBytes)
        assertEquals(sha256(src), sha256(sink.f))
        assertTrue(s.startedAtMs != null && s.finishedAtMs != null)
        val up = q.enqueue(TransferJob(TransferKind.UPLOAD, "s1", "up.bin", "$d/up.bin", source = FileSource(sink.f)))
        val u = waitFor(up, TransferStatus.DONE)
        assertEquals("$d/up.bin", u.finalPath); assertEquals(sha256(src), sha256(File(dir, "up.bin")))
        assertTrue(log.any { l -> l.any { it.id == id && it.status == TransferStatus.RUNNING } })
        assertEquals(0, leftovers())
    }

    @Test fun progressThrottledTo10PerSecond() {
        open("s1")
        val src = mkfile("p.bin", 60L shl 20, 3)
        val sink = FileSink(File(dir, "local/p.bin"))
        val t0 = System.currentTimeMillis()
        val id = q.enqueue(TransferJob(TransferKind.DOWNLOAD, "s1", "p.bin", src.absolutePath, sink = sink))
        waitFor(id, TransferStatus.DONE, ms = 120_000)
        val ms = System.currentTimeMillis() - t0
        val running = log.count { l -> l.any { it.id == id && it.status == TransferStatus.RUNNING } }
        val allowed = ms / 100 + 3
        Metrics.num("unit.queue_progress_emits_60MiB", running); Metrics.num("unit.queue_progress_ms_60MiB", ms)
        assertTrue("emits $running in $ms ms (allowed $allowed)", running <= allowed)
        // a frozen clock: only the first progress event of the job gets through
        val frozen = Transfers({ clients[it] }, clock = { 1_000L })
        val l2 = CopyOnWriteArrayList<List<TransferState>>()
        frozen.addListener { l2.add(it) }
        val id2 = frozen.enqueue(TransferJob(TransferKind.DOWNLOAD, "s1", "p.bin", src.absolutePath, sink = FileSink(File(dir, "local/p2.bin"))))
        val end = System.currentTimeMillis() + 120_000
        while (frozen.jobs().first().status != TransferStatus.DONE && System.currentTimeMillis() < end) Thread.sleep(20)
        assertEquals(TransferStatus.DONE, frozen.jobs().first { it.id == id2 }.status)
        val progressEmits = l2.count { l -> l.any { it.id == id2 && it.status == TransferStatus.RUNNING } }
        assertTrue("frozen clock emits $progressEmits", progressEmits <= 3) // RUNNING start + first progress
        frozen.shutdown()
    }

    @Test fun perSessionConcurrencyAndOrder() {
        open("s1")
        val files = (1..6).map { i -> mkfile("c$i.bin", 24L shl 20, i.toLong()) } // all made first, then queued at once
        val ids = q.enqueueAll(files.mapIndexed { k, f -> TransferJob(TransferKind.DOWNLOAD, "s1", "c${k + 1}", f.absolutePath, sink = FileSink(File(dir, "local/c${k + 1}.bin"))) })
        ids.forEach { waitFor(it, TransferStatus.DONE, ms = 120_000) }
        files.forEachIndexed { k, f -> assertEquals(sha256(f), sha256(File(dir, "local/c${k + 1}.bin"))) }
        val maxRunning = log.maxOf { l -> l.count { it.status == TransferStatus.RUNNING } }
        assertEquals("max running", 2, maxRunning)
        val starts = ids.map { state(it).startedAtMs!! }
        assertEquals(starts.sorted(), starts) // FIFO start order
        Metrics.num("unit.queue_max_running", maxRunning)
    }

    @Test fun cancelQueuedAndRunningThenRetryResumes() {
        open("s1")
        val big = mkfile("big.bin", 80L shl 20, 4)
        val sink = FileSink(File(dir, "local/big.bin"))
        val a = q.enqueue(TransferJob(TransferKind.DOWNLOAD, "s1", "big", big.absolutePath, sink = sink))
        val b = q.enqueue(TransferJob(TransferKind.DOWNLOAD, "s1", "big-b", big.absolutePath, sink = FileSink(File(dir, "local/b.bin"))))
        val c = q.enqueue(TransferJob(TransferKind.DOWNLOAD, "s1", "big-c", big.absolutePath, sink = FileSink(File(dir, "local/c.bin"))))
        q.cancel(c) // still queued (2 slots taken)
        assertEquals(TransferStatus.CANCELLED, state(c).status)
        val end = System.currentTimeMillis() + 30_000
        while (state(a).doneBytes < (5L shl 20) && System.currentTimeMillis() < end) Thread.sleep(5)
        q.cancel(a)
        waitFor(a, TransferStatus.CANCELLED)
        q.cancel(b); waitFor(b, TransferStatus.CANCELLED, TransferStatus.DONE)
        assertFalse(File(dir, "local/c.bin").exists())
        val partial = sink.f.length()
        assertTrue("partial $partial", partial in 1 until (80L shl 20))
        q.retry(a)
        waitFor(a, TransferStatus.DONE, ms = 120_000)
        assertEquals(sha256(big), sha256(sink.f))
        assertEquals(listOf(false to 0L, true to partial), sink.opens.toList())
        Metrics.num("unit.queue_resume_from_bytes", partial)
    }

    @Test fun waitsForConnectionThenRuns() {
        val src = mkfile("w.bin", 1_000_000)
        val sink = FileSink(File(dir, "local/w.bin"))
        val id = q.enqueue(TransferJob(TransferKind.DOWNLOAD, "s9", "w", src.absolutePath, sink = sink))
        assertEquals(TransferStatus.WAITING_FOR_CONNECTION, state(id).status)
        // another session isn't held up
        open("s2")
        val other = q.enqueue(TransferJob(TransferKind.DOWNLOAD, "s2", "w2", src.absolutePath, sink = FileSink(File(dir, "local/w2.bin"))))
        waitFor(other, TransferStatus.DONE)
        assertEquals(TransferStatus.WAITING_FOR_CONNECTION, state(id).status)
        open("s9")
        q.connectionAvailable("s9")
        waitFor(id, TransferStatus.DONE)
        assertEquals(sha256(src), sha256(sink.f))
        // sessionClosed fails what's still waiting
        clients.remove("s9")
        val w2 = q.enqueue(TransferJob(TransferKind.DOWNLOAD, "s9", "w3", src.absolutePath, sink = FileSink(File(dir, "local/w3.bin"))))
        assertEquals(TransferStatus.WAITING_FOR_CONNECTION, state(w2).status)
        q.sessionClosed("s9")
        assertEquals(TransferStatus.FAILED, state(w2).status); assertEquals(FsError.CONNECTION_LOST, state(w2).error)
    }

    @Test fun dropMidDownloadWaitsThenResumes() {
        val src = mkfile("d.bin", 40L shl 20, 8)
        val ch = DroppingChannel(serverChannel(dir), Long.MAX_VALUE)
        val c = open("s1", SftpClient.start(ch))
        ch.dropAfter = ch.seen.get() + (12L shl 20)
        val sink = FileSink(File(dir, "local/d.bin"))
        val id = q.enqueue(TransferJob(TransferKind.DOWNLOAD, "s1", "d", src.absolutePath, sink = sink))
        waitFor(id, TransferStatus.WAITING_FOR_CONNECTION)
        assertFalse(c.isOpen)
        val have = sink.f.length()
        assertTrue(have > 0)
        open("s1") // "reconnected"
        q.connectionAvailable("s1")
        waitFor(id, TransferStatus.DONE, ms = 120_000)
        assertEquals(sha256(src), sha256(sink.f))
        assertEquals(true to have, sink.opens.last())
        Metrics.num("unit.queue_drop_resume_from", have)
    }

    @Test fun dropMidUploadRestartsFreshAndLeavesNoTemp() {
        val src = mkfile("local/u.bin", 30L shl 20, 12)
        val ch = DroppingChannel(serverChannel(dir), Long.MAX_VALUE)
        open("s1", SftpClient.start(ch))
        // replies to WRITEs are ~28 bytes each: drop after ~200 acks
        ch.dropAfter = ch.seen.get() + 200L * 28
        val id = q.enqueue(TransferJob(TransferKind.UPLOAD, "s1", "u", "$d/u.bin", source = FileSource(src)))
        waitFor(id, TransferStatus.WAITING_FOR_CONNECTION)
        assertTrue("a temp file from the dropped attempt exists", leftovers() >= 1)
        assertFalse(File(dir, "u.bin").exists())
        open("s1")
        q.connectionAvailable("s1")
        val s = waitFor(id, TransferStatus.DONE, ms = 120_000)
        assertEquals("$d/u.bin", s.finalPath)
        assertEquals(sha256(src), sha256(File(dir, "u.bin")))
        assertEquals("the retry removed the earlier temp", 0, leftovers())
    }

    @Test fun deleteCopyMoveJobs() {
        open("s1")
        sh("mkdir -p '$d/tree/a/b' && touch '$d/tree/1' '$d/tree/a/2' '$d/tree/a/b/3' && echo x > '$d/x.conf' && echo y > '$d/y.conf'")
        val del = q.enqueue(TransferJob(TransferKind.DELETE, "s1", "tree", "$d/tree"))
        val ds = waitFor(del, TransferStatus.DONE)
        assertFalse(File(dir, "tree").exists()); assertEquals(6L, ds.doneBytes)
        val cp = q.enqueue(TransferJob(TransferKind.COPY, "s1", "x", "$d/x-copy.conf", remoteFrom = "$d/x.conf"))
        assertEquals("$d/x-copy.conf", waitFor(cp, TransferStatus.DONE).finalPath)
        val mvFail = q.enqueue(TransferJob(TransferKind.MOVE, "s1", "x", "$d/y.conf", remoteFrom = "$d/x.conf", policy = ConflictPolicy.FAIL))
        val f = waitFor(mvFail, TransferStatus.FAILED); assertEquals(FsError.ALREADY_EXISTS, f.error)
        val mvSkip = q.enqueue(TransferJob(TransferKind.MOVE, "s1", "x", "$d/y.conf", remoteFrom = "$d/x.conf", policy = ConflictPolicy.SKIP))
        waitFor(mvSkip, TransferStatus.SKIPPED)
        val mvKeep = q.enqueue(TransferJob(TransferKind.MOVE, "s1", "x", "$d/y.conf", remoteFrom = "$d/x.conf", policy = ConflictPolicy.KEEP_BOTH))
        assertEquals("$d/y (1).conf", waitFor(mvKeep, TransferStatus.DONE).finalPath)
        val mvRep = q.enqueue(TransferJob(TransferKind.MOVE, "s1", "x", "$d/y.conf", remoteFrom = "$d/x-copy.conf", policy = ConflictPolicy.REPLACE))
        waitFor(mvRep, TransferStatus.DONE)
        assertEquals("x\n", File(dir, "y.conf").readText()); assertFalse(File(dir, "x-copy.conf").exists())
        // retry a failed job after the cause is gone
        File(dir, "y.conf").delete()
        q.retry(mvFail)
        // x.conf was moved away by mvKeep: the retry now fails with NO_SUCH_FILE (truthful), not a stale ALREADY_EXISTS
        assertEquals(FsError.NO_SUCH_FILE, waitFor(mvFail, TransferStatus.FAILED).error)
        q.clearFinished()
        assertTrue(q.jobs().isEmpty())
        assertNull(q.jobs().firstOrNull())
    }

    /** fix11 N10: "Clear finished" in one session's Transfers sheet leaves other sessions' finished jobs alone. */
    @Test fun clearFinishedPerSession() {
        for (sid in listOf("s1", "s1#root", "s2", "s10")) open(sid)
        sh("mkdir -p '$d/c/a' '$d/c/b' '$d/c/r' '$d/c/s10' && touch '$d/c/a/1' '$d/c/b/1' '$d/c/r/1' '$d/c/s10/1'")
        val a = q.enqueue(TransferJob(TransferKind.DELETE, "s1", "a", "$d/c/a"))
        val r = q.enqueue(TransferJob(TransferKind.DELETE, "s1#root", "r", "$d/c/r"))
        val f = q.enqueue(TransferJob(TransferKind.DELETE, "s1", "gone", "$d/c/missing"))
        val b = q.enqueue(TransferJob(TransferKind.DELETE, "s2", "b", "$d/c/b"))
        val t = q.enqueue(TransferJob(TransferKind.DELETE, "s10", "s10", "$d/c/s10"))
        for (id in listOf(a, r, b, t)) waitFor(id, TransferStatus.DONE)
        waitFor(f, TransferStatus.DONE, TransferStatus.FAILED)
        // an active job of s1 (its sub-queue has no client → WAITING_FOR_CONNECTION) must survive the clear
        val w = q.enqueue(TransferJob(TransferKind.DELETE, "s1#nc", "w", "$d/c/w"))
        waitFor(w, TransferStatus.WAITING_FOR_CONNECTION)
        val events = log.size
        assertEquals("s1's 3 finished jobs (own queue + root queue), not s2's or s10's", 3, q.clearFinished("s1"))
        assertTrue("one update for the removal", log.size > events)
        assertEquals(setOf(b, t, w), q.jobs().map { it.id }.toSet())
        assertEquals(0, q.clearFinished("s1"))
        assertEquals(1, q.clearFinished("s2"))
        assertEquals(setOf(t, w), q.jobs().map { it.id }.toSet())
        q.cancel(w)
        assertEquals(1, q.clearFinished("s1"))
        assertEquals(listOf(t), q.jobs().map { it.id })
    }

    /** fix10-core, security-0.2 SHOULD-2-05: Move → Replace onto an existing folder fails; the folder is never deleted. */
    @Test fun moveReplaceOntoAFolderFails() {
        val c1 = open("s1")
        open("s2", client(dir, SftpOptions(disabledExtensions = setOf("posix-rename@openssh.com"))))
        sh("mkdir -p '$d/dst/inner' '$d/srcdir' && echo f > '$d/dst/inner/f' && echo a > '$d/a.conf' && echo s > '$d/srcdir/s' && " +
            "mkdir -p '$d/to' && ln -s ../dst '$d/to/lnk' && echo b > '$d/b.conf'")
        for (sid in listOf("s1", "s2")) {
            for (from in listOf("$d/a.conf", "$d/srcdir")) {
                val id = q.enqueue(TransferJob(TransferKind.MOVE, sid, "x", "$d/dst", remoteFrom = from, policy = ConflictPolicy.REPLACE))
                val st = waitFor(id, TransferStatus.FAILED)
                assertEquals(FsError.ALREADY_EXISTS, st.error)
                assertTrue(st.message ?: "", (st.message ?: "").contains("folder"))
            }
        }
        assertEquals("f\n", File(dir, "dst/inner/f").readText()); assertEquals("a\n", File(dir, "a.conf").readText())
        assertEquals("s\n", File(dir, "srcdir/s").readText())
        // a LINK to a folder is just a link: Replace swaps the link, the folder it pointed at stays
        val ln = q.enqueue(TransferJob(TransferKind.MOVE, "s2", "b", "$d/to/lnk", remoteFrom = "$d/b.conf", policy = ConflictPolicy.REPLACE))
        waitFor(ln, TransferStatus.DONE)
        assertEquals("b\n", File(dir, "to/lnk").readText()); assertEquals("f\n", File(dir, "dst/inner/f").readText())
        assertTrue(c1.isOpen)
    }

    /** NIT-2-07: an Error thrown by a job (StackOverflowError on a very deep tree) ends it FAILED; the queue keeps going. */
    @Test fun anErrorInAJobFailsItInsteadOfCrashing() {
        val real = open("s1")
        clients["s1"] = object : RemoteFs by real {
            override fun copy(from: String, to: String, policy: ConflictPolicy, progress: FsProgress?, cancel: FsCancel?): WriteResult =
                throw StackOverflowError()
        }
        val src = mkfile("e.bin", 1000)
        val bad = q.enqueue(TransferJob(TransferKind.COPY, "s1", "e", "$d/e2.bin", remoteFrom = src.absolutePath))
        val st = waitFor(bad, TransferStatus.FAILED)
        assertEquals(FsError.FAILURE, st.error); assertTrue(st.message ?: "", (st.message ?: "").contains("StackOverflowError"))
        val ok = q.enqueue(TransferJob(TransferKind.DELETE, "s1", "e", src.absolutePath))
        waitFor(ok, TransferStatus.DONE)
        assertFalse(src.exists())
    }

    /** NIT-2-09: a small download that dropped restarts from 0 (size + mtime can't catch a same-second rewrite). */
    @Test fun smallDownloadRestartsInsteadOfResuming() {
        val src = mkfile("s.bin", 3L shl 20, 21)
        val ch = DroppingChannel(serverChannel(dir), Long.MAX_VALUE)
        val c = open("s1", SftpClient.start(ch))
        ch.dropAfter = ch.seen.get() + (1L shl 20)
        val sink = FileSink(File(dir, "local/s.bin"))
        val id = q.enqueue(TransferJob(TransferKind.DOWNLOAD, "s1", "s", src.absolutePath, sink = sink))
        waitFor(id, TransferStatus.WAITING_FOR_CONNECTION)
        assertFalse(c.isOpen)
        assertTrue(sink.f.length() > 0)
        open("s1"); q.connectionAvailable("s1")
        waitFor(id, TransferStatus.DONE, ms = 60_000)
        assertEquals(sha256(src), sha256(sink.f))
        assertEquals(false, sink.opens.last().first) // rewritten from 0, not appended
    }

    @Test fun enqueueAllKeepsOrderAndIds() {
        open("s1")
        val fs = (1..5).map { mkfile("e$it", 1000, it.toLong()) }
        val ids = q.enqueueAll(fs.map { TransferJob(TransferKind.DELETE, "s1", it.name, it.absolutePath) })
        assertEquals(5, ids.toSet().size)
        ids.forEach { waitFor(it, TransferStatus.DONE) }
        assertTrue(fs.none { it.exists() })
    }

    @Test fun listenersNeverConcurrent() {
        open("s1")
        val inside = AtomicInteger(); val maxInside = AtomicInteger(); val calls = AtomicLong()
        q.addListener { val n = inside.incrementAndGet(); maxInside.accumulateAndGet(n) { a, b -> maxOf(a, b) }; calls.incrementAndGet(); Thread.sleep(1); inside.decrementAndGet() }
        val ids = (1..4).map { i -> val f = mkfile("l$i", 4L shl 20, i.toLong()); q.enqueue(TransferJob(TransferKind.DOWNLOAD, "s1", "l$i", f.absolutePath, sink = FileSink(File(dir, "local/l$i")))) }
        ids.forEach { waitFor(it, TransferStatus.DONE) }
        assertEquals(1, maxInside.get())
        assertTrue(calls.get() > 4)
    }
}
