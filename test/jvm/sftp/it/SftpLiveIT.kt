package com.lulabs.consolu.sftptest.it

import com.lulabs.consolu.core.sftp.ConflictPolicy
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.RemoteFs
import com.lulabs.consolu.core.sftp.SftpClient
import com.lulabs.consolu.core.sftp.SftpRoot
import com.lulabs.consolu.core.sftp.TransferJob
import com.lulabs.consolu.core.sftp.TransferKind
import com.lulabs.consolu.core.sftp.TransferStatus
import com.lulabs.consolu.core.sftp.Transfers
import com.lulabs.consolu.core.ssh.AuthMethod
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.core.ssh.SshSession
import com.lulabs.consolu.sftptest.FileSink
import com.lulabs.consolu.sftptest.HashSink
import com.lulabs.consolu.sftptest.Metrics
import com.lulabs.consolu.sftptest.PrngStream
import com.lulabs.consolu.sftptest.freshDir
import com.lulabs.consolu.sftptest.mbps
import com.lulabs.consolu.sftptest.oct
import com.lulabs.consolu.sftptest.sha256
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/** Live test bed, Direct + Access, through Bed.rawMode's RawChannel. */
class SftpLiveIT {
    companion object {
        private val sessions = ArrayList<SshSession>()

        @JvmStatic @BeforeClass fun setUp() {
            Metrics.num("it.raw_mode", Bed.rawMode)
            val s = connect(Route.DIRECT)
            try {
                val r = s.exec("rm -rf '$MINE'; mkdir -p '$MINE' && test -f '$BIG' && test -d '$BASE/5k' && echo ok")
                assertEquals("samples present (run tools/sftp_spike_samples.sh)", "ok", String(r.stdout).trim())
            } finally { s.close() }
        }

        @JvmStatic @AfterClass fun tearDown() {
            synchronized(sessions) { sessions.forEach { try { it.close() } catch (_: Exception) { } } }
            val s = connect(Route.DIRECT)
            try {
                val r = s.exec("rm -rf '$MINE'; sudo -n rm -rf '$MINE_ROOT'; ls -d '$MINE' '$MINE_ROOT' 2>/dev/null | wc -l; ls -a '$BASE' | grep -c consolu- || true")
                Metrics.num("it.cleanup_left_paths", String(r.stdout).trim().replace('\n', '/'))
            } finally { s.close() }
        }

        fun session(route: Route, user: String = "consolu", auth: List<AuthMethod>? = null): SshSession =
            connect(route, user, auth).also { synchronized(sessions) { sessions.add(it) } }

        fun sftp(s: SshSession): SftpClient = SftpClient.start(s.raw(RawChannelRequest.Subsystem("sftp")))
    }

    private fun tag(r: Route) = r.name.lowercase()
    private fun median(xs: List<Long>) = xs.sorted()[xs.size / 2]

    // Lane fix10b-core (RC10): RC9-E15/E11 channel close from the main thread, RC9-E16 refused channel (ChannelCloseIT.kt).
    @Test fun e15CloseFromMainDeliversChannelClose() = ChannelCloseIT.closeFromMainDeliversChannelClose()
    @Test fun e15OldClosePathLeaksOnMain() = ChannelCloseIT.oldClosePathLeaksOnMain()
    @Test fun e16RefusedChannelPlainMessage() = ChannelCloseIT.refusedChannelPlainMessage()

    @Test fun handshakeLimitsAndOpenCost() {
        for (r in Bed.routes) {
            val s = session(r)
            val times = (1..3).map {
                val t = System.nanoTime(); val c = sftp(s)
                val ms = (System.nanoTime() - t) / 1_000_000
                assertEquals(3, c.serverVersion); assertTrue(c.maxRead >= 32768)
                if (it == 1) {
                    Metrics.num("it.${tag(r)}.limits_read_write", "${c.maxRead}/${c.maxWrite}")
                    Metrics.num("it.${tag(r)}.home", c.home())
                    assertEquals("/home/consolu", c.home())
                }
                c.close(); ms
            }
            Metrics.num("it.${tag(r)}.open_sftp_ms_median", median(times))
            s.close()
        }
    }

    @Test fun list5kAndOddNames() {
        for (r in Bed.routes) {
            val s = session(r); val c = sftp(s)
            try {
                val totals = ArrayList<Long>(); val firsts = ArrayList<Long>()
                var l: List<com.lulabs.consolu.core.sftp.RemoteEntry> = emptyList(); var batches = 0
                repeat(6) { i ->
                    val t = System.nanoTime(); var first = -1L; var b = 0
                    l = c.list("$BASE/5k", null) { if (first < 0) first = System.nanoTime() - t; b++ }
                    if (i > 0) { totals.add((System.nanoTime() - t) / 1_000_000); firsts.add(first / 1_000_000) } // first = warm-up
                    batches = b
                }
                assertEquals(5000, l.size)
                assertEquals(4500, l.count { it.type == EntryType.FILE })
                assertEquals(400, l.count { it.type == EntryType.DIRECTORY })
                val links = l.filter { it.type == EntryType.SYMLINK }
                assertEquals(100, links.size)
                assertEquals(5, links.count { it.linkTargetType == null })
                assertEquals(EntryType.DIRECTORY, links.first { it.name == "link-to-dir" }.linkTargetType)
                assertEquals(94, links.count { it.linkTargetType == EntryType.FILE })
                assertTrue(l.all { it.ownerName == "consolu" })
                Metrics.num("it.${tag(r)}.list5k_ms_median5", median(totals)); Metrics.num("it.${tag(r)}.list5k_ms_runs", totals.joinToString("/"))
                Metrics.num("it.${tag(r)}.list5k_first_batch_ms_median5", median(firsts)); Metrics.num("it.${tag(r)}.list5k_batches", batches)

                val odd = c.list("$BASE/odd")
                assertEquals(15, odd.size)
                val bad = odd.single { it.name.startsWith("odd-") && it.name.endsWith("-byte.txt") }
                assertTrue(bad.name.contains('\uFFFD') || bad.name.any { it in '\uDC80'..'\uDCFF' })
                // every entry (incl. the 0xFF one) can be stat'ed and read back by its path
                for (e in odd) {
                    val a = c.lstat(e.path)
                    assertEquals(e.name, e.type, a.type)
                    if (e.type == EntryType.FILE) { val h = HashSink(); assertEquals(e.size, c.download(e.path, h)) }
                }
                Metrics.num("it.${tag(r)}.odd_entries_roundtrip", odd.size)
                // readonly dir → PERMISSION_DENIED on create; loop link stays a link
                try { c.mkdir("$BASE/readonly/x", oct("755")); fail() } catch (e: FsException) { assertEquals(FsError.PERMISSION_DENIED, e.error) }
                val nested = c.list("$BASE/nested/a/b")
                assertEquals(EntryType.DIRECTORY, nested.single { it.name == "loop" }.linkTargetType)
            } finally { c.close(); s.close() }
        }
    }

    @Test fun download100MiB() {
        // Both transfer profiles (SftpOptions): terminal on the connection (8 × 32 KiB) and not (32 × 64 KiB).
        for (r in Bed.routes) {
            val s = session(r); val c = sftp(s)
            try {
                for (shared in listOf(true, false)) {
                    c.terminalShared = shared
                    val p = if (shared) "shared" else "bulk"
                    val rates = ArrayList<Long>()
                    repeat(if (r == Route.DIRECT) 3 else 1) {
                        val h = HashSink(); val t = System.nanoTime()
                        assertEquals(BIG_SIZE, c.download(BIG, h))
                        val ms = (System.nanoTime() - t) / 1_000_000
                        assertEquals(BIG_SHA, h.hex())
                        rates.add(ms)
                    }
                    Metrics.num("it.${tag(r)}.down100_${p}_mbit_runs", rates.joinToString("/") { mbps(BIG_SIZE, it) })
                    Metrics.num("it.${tag(r)}.down100_${p}_mbit_median", mbps(BIG_SIZE, median(rates)))
                }
            } finally { c.close(); s.close() }
        }
    }

    @Test fun upload100MiBAtomic() {
        // One 100 MiB upload per route, deleted right after the check: the test bed's 64 MiB memcg OOM-killed an sshd-session on
        // the 3rd back-to-back 100 MiB upload (lane sftp-spike caveat 7). fsync@openssh.com runs before the rename.
        val want = PrngStream(BIG_SIZE, 77).use { sha256(it) }
        for (r in Bed.routes) {
            val s = session(r); val c = sftp(s)
            val target = "$MINE/up-${tag(r)}.bin"
            try {
                val t = System.nanoTime()
                val res = c.upload(PrngStream(BIG_SIZE, 77), BIG_SIZE, target, ConflictPolicy.REPLACE)
                val ms = (System.nanoTime() - t) / 1_000_000
                assertEquals(BIG_SIZE, res.bytes); assertEquals(target, res.finalPath)
                val sum = String(s.exec("sha256sum '$target' | cut -d' ' -f1; ls -a '$MINE' | grep -c consolu- || true").stdout).trim().lines()
                assertEquals(want, sum[0]); assertEquals("no temp left", "0", sum[1])
                Metrics.num("it.${tag(r)}.up100_shared_mbit", mbps(BIG_SIZE, ms))
            } finally {
                try { c.remove(target) } catch (_: FsException) { }
                c.close(); s.close()
            }
            Thread.sleep(3_000)
        }
    }

    @Test fun uploadProfilesDirect32MiB() {
        // Upload profile comparison on Direct only, 32 MiB per run, deleted after each (64 MiB memcg; see upload100MiBAtomic).
        if (Route.DIRECT !in Bed.routes) return
        val size = 32L shl 20
        val want = PrngStream(size, 78).use { sha256(it) }
        val s = session(Route.DIRECT); val c = sftp(s)
        val target = "$MINE/up32.bin"
        try {
            for (shared in listOf(true, false, true, false)) {
                c.terminalShared = shared
                val t = System.nanoTime()
                c.upload(PrngStream(size, 78), size, target, ConflictPolicy.REPLACE)
                val ms = (System.nanoTime() - t) / 1_000_000
                assertEquals(want, String(s.exec("sha256sum '$target' | cut -d' ' -f1").stdout).trim())
                c.remove(target)
                Metrics.num("it.direct.up32_${if (shared) "shared" else "bulk"}_mbit", mbps(size, ms))
                Thread.sleep(2_000)
            }
        } finally {
            try { c.remove(target) } catch (_: FsException) { }
            c.close(); s.close()
        }
    }

    @Test fun replaceKeepsModeOwnerAndLinks() {
        for (r in Bed.routes) {
            val s = session(r); val c = sftp(s)
            try {
                val d = "$MINE/atomic-${tag(r)}"
                s.exec("mkdir -p '$d' && printf 'old\\n' > '$d/app.conf' && chmod 640 '$d/app.conf' && ln -s app.conf '$d/link.conf'")
                val body = "listen 8080;\n".toByteArray()
                c.upload(body.inputStream(), body.size.toLong(), "$d/app.conf", ConflictPolicy.REPLACE)
                assertEquals("640 consolu", String(s.exec("stat -c '%a %U' '$d/app.conf'").stdout).trim())
                c.upload("via link\n".byteInputStream(), 9, "$d/link.conf", ConflictPolicy.REPLACE)
                assertEquals(EntryType.SYMLINK, c.lstat("$d/link.conf").type)
                assertEquals("via link", String(s.exec("cat '$d/app.conf'").stdout).trim())
                val k = c.upload("k\n".byteInputStream(), 2, "$d/app.conf", ConflictPolicy.KEEP_BOTH)
                assertEquals("$d/app (1).conf", k.finalPath)
                try { c.upload("x".byteInputStream(), 1, "$d/app.conf", ConflictPolicy.FAIL); fail() } catch (e: FsException) { assertEquals(FsError.ALREADY_EXISTS, e.error) }
                assertEquals("0", String(s.exec("ls -a '$d' | grep -c consolu- || true").stdout).trim())
                Metrics.num("it.${tag(r)}.replace_mode_owner_link", "ok")
            } finally { c.close(); s.close() }
        }
    }

    @Test fun resumeAfterDropDirect() = resumeAfterDrop(Route.DIRECT)
    @Test fun resumeAfterDropAccessViaTransfers() = resumeViaTransfers(Route.ACCESS)

    private fun resumeAfterDrop(r: Route) {
        if (r !in Bed.routes) return
        val dir = freshDir("it-resume-" + System.nanoTime())
        val part = File(dir, "part.bin")
        val s = session(r); val c = sftp(s)
        val closed = AtomicReference<FsError?>()
        c.setOnClosed { closed.set(it) }
        try {
            FileOutputStream(part).use { out ->
                c.download(BIG, out, 0, { done, _ -> if (done >= (30L shl 20)) s.killTransport() })
            }
            fail("expected a lost connection")
        } catch (e: FsException) {
            assertEquals(e.message, FsError.CONNECTION_LOST, e.error)
        }
        val end = System.currentTimeMillis() + 10_000
        while (closed.get() == null && System.currentTimeMillis() < end) Thread.sleep(20)
        assertEquals(FsError.CONNECTION_LOST, closed.get())
        assertFalse(c.isOpen)
        val have = part.length()
        assertTrue("partial $have", have in (1L shl 20) until BIG_SIZE)
        val s2 = session(r); val c2 = sftp(s2)
        val t = System.nanoTime()
        try { FileOutputStream(part, true).use { out -> assertEquals(BIG_SIZE - have, c2.download(BIG, out, have)) } } finally { c2.close(); s2.close() }
        val ms = (System.nanoTime() - t) / 1_000_000
        assertEquals(BIG_SHA, sha256(part))
        Metrics.num("it.${tag(r)}.resume_from_bytes", have); Metrics.num("it.${tag(r)}.resume_rest_ms", ms)
        part.delete(); dir.delete()
    }

    private fun resumeViaTransfers(r: Route) {
        if (r !in Bed.routes) return
        val dir = freshDir("it-q-" + System.nanoTime())
        val clients = ConcurrentHashMap<String, RemoteFs>()
        val q = Transfers({ clients[it] })
        val s = session(r)
        clients["bed"] = sftp(s)
        val sink = FileSink(File(dir, "100mb.bin"))
        val id = q.enqueue(TransferJob(TransferKind.DOWNLOAD, "bed", "100mb.bin", BIG, sink = sink))
        try {
            var end = System.currentTimeMillis() + 120_000
            while (q.jobs().first().doneBytes < (20L shl 20) && System.currentTimeMillis() < end) Thread.sleep(20)
            s.killTransport()
            end = System.currentTimeMillis() + 30_000
            while (q.jobs().first().status != TransferStatus.WAITING_FOR_CONNECTION && System.currentTimeMillis() < end) Thread.sleep(20)
            assertEquals(TransferStatus.WAITING_FOR_CONNECTION, q.jobs().first().status)
            val have = sink.existingBytes()
            assertTrue(have > 0)
            val t = System.nanoTime()
            val s2 = session(r); clients["bed"] = sftp(s2)          // the app's reconnect
            val reconnectMs = (System.nanoTime() - t) / 1_000_000
            q.connectionAvailable("bed")
            end = System.currentTimeMillis() + 180_000
            while (q.jobs().first().status !in setOf(TransferStatus.DONE, TransferStatus.FAILED) && System.currentTimeMillis() < end) Thread.sleep(50)
            val st = q.jobs().first { it.id == id }
            assertEquals(st.toString(), TransferStatus.DONE, st.status)
            assertEquals(BIG_SHA, sha256(sink.f))
            assertEquals(true to have, sink.opens.last())
            Metrics.num("it.${tag(r)}.queue_resume_from_bytes", have); Metrics.num("it.${tag(r)}.queue_reconnect_ms", reconnectMs)
        } finally {
            q.shutdown(); clients.values.forEach { it.close() }
            sink.f.delete(); dir.delete()
        }
    }

    @Test fun terminalStaysResponsiveDuringTransfer() {
        // exec round trip on the same connection while a 100 MiB download runs, per transfer profile
        for (r in Bed.routes) {
            val s = session(r); val c = sftp(s)
            try {
                val idle = (1..5).map { val t = System.nanoTime(); s.exec("true"); (System.nanoTime() - t) / 1_000_000 }
                Metrics.num("it.${tag(r)}.exec_ms_idle_median", median(idle))
                for (shared in listOf(true, false)) {
                    c.terminalShared = shared
                    val err = AtomicReference<Throwable?>()
                    val dl = Thread { try { val h = HashSink(); c.download(BIG, h); assertEquals(BIG_SHA, h.hex()) } catch (t: Throwable) { err.set(t) } }
                    dl.start(); Thread.sleep(700)
                    val busy = (1..5).map { val t = System.nanoTime(); s.exec("true"); (System.nanoTime() - t) / 1_000_000 }
                    dl.join(300_000); err.get()?.let { throw it }
                    Metrics.num("it.${tag(r)}.exec_ms_during_download_${if (shared) "shared" else "bulk"}", busy.joinToString("/"))
                    assertTrue("exec during download $busy", median(busy) < 5_000)
                }
            } finally { c.close(); s.close() }
        }
    }

    @Test fun rootViaSudo() {
        for (r in Bed.routes) {
            val s = session(r)
            try {
                assertEquals(0, s.exec(SftpRoot.PROBE_COMMAND).exitCode)
                s.exec("sudo -n sh -c \"rm -rf '$MINE_ROOT'; mkdir -m 700 '$MINE_ROOT' && printf 'old\\n' > '$MINE_ROOT/r.conf' && chmod 600 '$MINE_ROOT/r.conf'\"")
                val t = System.nanoTime()
                val root = SftpRoot.start(s.raw(SftpRoot.request()))
                val openMs = (System.nanoTime() - t) / 1_000_000
                try {
                    assertTrue(root.isRoot)
                    assertEquals("/root", root.home())
                    val rl = root.list("/root")
                    assertTrue(root.stat("/etc/shadow").type == EntryType.FILE)
                    val h = HashSink(); assertTrue(root.download("/etc/shadow", h) > 0) // readable as root (content never printed)
                    root.upload("new\n".byteInputStream(), 4, "$MINE_ROOT/r.conf", ConflictPolicy.REPLACE)
                    assertEquals("600 root new", String(s.exec("sudo -n sh -c \"stat -c '%a %U' '$MINE_ROOT/r.conf' | tr '\\n' ' '; cat '$MINE_ROOT/r.conf'\"").stdout).trim())
                    assertEquals("0", String(s.exec("sudo -n ls -a '$MINE_ROOT' | grep -c consolu- || true").stdout).trim())
                    Metrics.num("it.${tag(r)}.root_open_ms", openMs); Metrics.num("it.${tag(r)}.root_list_root_entries", rl.size)
                } finally { root.close() }
                s.exec("sudo -n rm -rf '$MINE_ROOT'")
                // a normal client can't touch it
                val c = sftp(s)
                try { expectNoAccess(c) } finally { c.close() }
            } finally { s.close() }
        }
        // consolupw has no sudo: the probe fails and SftpRoot says why
        val pw = session(Bed.routes.first(), "consolupw", listOf(AuthMethod.Password(Bed.password)))
        try {
            assertNotEquals(0, pw.exec(SftpRoot.PROBE_COMMAND).exitCode)
            try { SftpRoot.start(pw.raw(SftpRoot.request())).close(); fail() } catch (e: FsException) {
                assertEquals(FsError.ROOT_UNAVAILABLE, e.error); assertTrue(e.message!!, e.message!!.contains("passwordless sudo"))
                assertTrue(e.message!!, e.message!!.contains("a password is required")) // sudo's own words surface (spike item 6)
                Metrics.num("it.root_unavailable_message", e.message!!)
            }
            Metrics.num("it.root_unavailable_for_consolupw", "ok")
        } finally { pw.close() }
    }

    private fun expectNoAccess(c: SftpClient) {
        try { c.list("/root"); fail("consolu listed /root") } catch (e: FsException) { assertEquals(FsError.PERMISSION_DENIED, e.error) }
    }
}
