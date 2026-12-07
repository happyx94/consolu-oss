package com.lulabs.consolu.edittest.unit

import com.lulabs.consolu.core.edit.Block
import com.lulabs.consolu.core.edit.Decoded
import com.lulabs.consolu.core.edit.Refusal
import com.lulabs.consolu.core.edit.SaveEngine
import com.lulabs.consolu.core.edit.SaveOptions
import com.lulabs.consolu.core.edit.SaveResult
import com.lulabs.consolu.core.edit.Step
import com.lulabs.consolu.core.edit.StepId
import com.lulabs.consolu.core.edit.StepStatus
import com.lulabs.consolu.core.edit.TextCodec
import com.lulabs.consolu.core.edit.Validators
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.SftpPaths
import com.lulabs.consolu.edittest.Metrics
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PrintStream


class Bed(tags: (() -> String)? = null) {
    val srv = FakeServer()
    val user = FakeFs(srv, 1000, false, "/home/consolu")
    val root = FakeFs(srv, 0, true, "/root")
    val ex = FakeExec(srv)
    var t = 1_763_000_000_000L
    val eng = SaveEngine(user, ex, "/home/consolu", "consolu", { t }, root, tags)
    var lastTempMode = -1
    var lastTempPath: String? = null

    init {
        srv.dir("/home/consolu", 0x1ED, 1000, 1000)
        srv.dir("/tmp", 0x3FF)
        srv.dir("/root", 0x1C0)
        srv.dir("/etc/ssh"); srv.dir("/etc/nginx"); srv.dir("/etc/systemd/system"); srv.dir("/var/backups")
        srv.rootOnly += listOf("/etc", "/root", "/var")
        ex.tools["sshd"] = { w, _ ->
            val temp = w[3]
            lastTempPath = temp; lastTempMode = srv.nodes[temp]!!.mode
            if (String(srv.bytes(temp)).contains("PermitRootLogn")) FakeExec.out(255, stderr = "$temp: line 2: Bad configuration option: PermitRootLogn\n$temp: terminating, 1 bad configuration options\n")
            else FakeExec.out(0)
        }
        ex.tools["nginx"] = { _, sudo ->
            if (!sudo) FakeExec.out(1, stderr = "nginx: [alert] could not open error log file: open() \"/var/lib/nginx/logs/error.log\" failed (13: Permission denied)\n")
            else if (String(srv.bytes("/etc/nginx/nginx.conf")).contains("proxy_passs"))
                FakeExec.out(1, stderr = "nginx: [emerg] unknown directive \"proxy_passs\" in /etc/nginx/nginx.conf:3\nnginx: configuration file /etc/nginx/nginx.conf test failed\n")
            else FakeExec.out(0, stderr = "nginx: the configuration file /etc/nginx/nginx.conf syntax is ok\nnginx: configuration file /etc/nginx/nginx.conf test is successful\n")
        }
    }

    fun saved(r: SaveResult): SaveResult.Saved { assertTrue("expected Saved, got $r ${r.steps}", r is SaveResult.Saved); return r as SaveResult.Saved }
    fun blocked(r: SaveResult): SaveResult.Blocked { assertTrue("expected Blocked, got $r ${r.steps}", r is SaveResult.Blocked); return r as SaveResult.Blocked }
    fun step(r: SaveResult, id: StepId): Step = r.steps.single { it.id == id }
    fun tempsLeft(): List<String> = srv.nodes.keys.filter { SftpPaths.name(it).contains(".consolu-") && it.endsWith(".tmp") }
}

class SaveEngineTest {
    private val ALL_STEPS = StepId.values().toList()

    @Test fun openSaveKeepsBytesModeAndBacksUp() {
        val e = Bed()
        val p = "/home/consolu/app.conf"
        val orig = b("a = 1\r\nb = 2\r\nc = 3")
        e.srv.file(p, orig, mode = 0x1A0)
        val o = e.eng.open(p, false)
        assertEquals("a = 1\nb = 2\nc = 3", o.text); assertTrue(o.ownerIsLoginUser); assertFalse(o.viaRoot); assertFalse(o.isLink)
        assertEquals(TextCodec.sha256(orig), o.sha256)
        val seen = ArrayList<StepId>()
        val r = e.saved(e.eng.save(o, o.text!!.replace("b = 2", "b = 20"), SaveOptions()) { seen.add(it) })
        assertEquals(ALL_STEPS, r.steps.map { it.id }); assertEquals(ALL_STEPS, seen)
        assertEquals(listOf(StepStatus.OK, StepStatus.SKIPPED, StepStatus.SKIPPED, StepStatus.OK, StepStatus.OK, StepStatus.SKIPPED, StepStatus.OK), r.steps.map { it.status })
        assertArrayEquals(b("a = 1\r\nb = 20\r\nc = 3"), e.srv.bytes(p))
        assertEquals(0x1A0, e.srv.nodes[p]!!.mode)
        val bp = r.backupPath!!
        val sub = "/home/consolu/.consolu/backups/" + SaveEngine.backupKey(p)
        assertEquals("$sub/${SaveEngine.stamp(e.t)}-app.conf.save.bak", bp) // fix20-host (UX S10b): origin tag
        assertArrayEquals(orig, e.srv.bytes(bp)); assertEquals(0x1A0, e.srv.nodes[bp]!!.mode)
        for (d in listOf("/home/consolu/.consolu", "/home/consolu/.consolu/backups", sub)) assertEquals(d, 0x1C0, e.srv.nodes[d]!!.mode)
        assertArrayEquals(b("$p\n"), e.srv.bytes("$sub/path.txt")); assertEquals(0x180, e.srv.nodes["$sub/path.txt"]!!.mode)
        assertEquals(TextCodec.sha256(e.srv.bytes(p)), r.reopened.sha256); assertEquals("a = 1\nb = 20\nc = 3", r.reopened.text)
        assertTrue(e.step(r, StepId.VERIFY).detail!!.startsWith("Mode 640 · owner consolu · "))
        assertNull(r.reload); assertFalse(r.postCheckFailed); assertFalse(r.unchanged)
        assertEquals(listOf(p), e.srv.writes.filter { it == p })
        assertTrue(SaveEngine.backupKey(p).matches(Regex("[0-9a-f]{12}-app\\.conf")))
    }

    @Test fun unchangedTextWritesNothing() {
        val e = Bed(); val p = "/home/consolu/x.txt"
        e.srv.file(p, b("one\ntwo\n"))
        val o = e.eng.open(p, false)
        val r = e.saved(e.eng.save(o, o.text!!, SaveOptions()))
        assertTrue(r.unchanged); assertNull(r.backupPath); assertTrue(e.srv.writes.isEmpty())
        assertEquals(StepStatus.SKIPPED, e.step(r, StepId.WRITE).status)
        assertEquals(ALL_STEPS, r.steps.map { it.id })
    }

    @Test fun conflictBlocksThenForceOverwrites() {
        val e = Bed(); val p = "/home/consolu/c.conf"
        e.srv.file(p, b("mine\n"))
        val o = e.eng.open(p, false)
        e.srv.nodes[p]!!.bytes = b("theirs\n")
        val r = e.blocked(e.eng.save(o, "edited\n", SaveOptions()))
        assertEquals(Block.CONFLICT, r.reason); assertArrayEquals(b("theirs\n"), r.theirs)
        assertEquals("Changed on the server since you opened it.", r.message)
        assertEquals(listOf(StepId.CONFLICT), r.steps.map { it.id }); assertTrue(e.srv.writes.isEmpty())
        val f = e.saved(e.eng.save(o, "edited\n", SaveOptions(force = true)))
        assertTrue(e.step(f, StepId.CONFLICT).detail!!.contains("overwriting"))
        assertArrayEquals(b("edited\n"), e.srv.bytes(p))
        assertArrayEquals(b("theirs\n"), e.srv.bytes(f.backupPath!!)) // the version actually replaced is the one kept
        // file gone
        val o2 = e.eng.open(p, false)
        e.srv.nodes.remove(p)
        val g = e.blocked(e.eng.save(o2, "x\n", SaveOptions()))
        assertEquals(Block.CONFLICT, g.reason); assertNull(g.theirs); assertEquals("The file is no longer on the server.", g.message)
    }

    @Test fun localCheckFailureBlocksBeforeAnyWrite() {
        val e = Bed(); val p = "/home/consolu/c.json"
        val orig = b("{\"a\": 1}\n"); e.srv.file(p, orig)
        val o = e.eng.open(p, false)
        val bad = Step(StepId.LOCAL_CHECK, StepStatus.FAILED, 3, null, "line 1, column 9", "JSON: expected ',' or '}' at line 1, column 9.", "json")
        val r = e.blocked(e.eng.save(o, "{\"a\": 1 \"b\": 2}\n", SaveOptions(checks = Validators.pick(p, ""), localCheck = bad)))
        assertEquals(Block.PRE_CHECK_FAILED, r.reason); assertEquals(listOf(StepId.CONFLICT, StepId.LOCAL_CHECK), r.steps.map { it.id })
        assertEquals(TextCodec.sha256(orig), TextCodec.sha256(e.srv.bytes(p))); assertNull(e.srv.nodes["/home/consolu/.consolu"])
        val ok = Step(StepId.LOCAL_CHECK, StepStatus.OK, 2, null, null, "JSON is valid.", "json")
        val s = e.saved(e.eng.save(o, "{\"a\": 2}\n", SaveOptions(checks = Validators.pick(p, ""), localCheck = ok)))
        assertEquals(StepStatus.OK, e.step(s, StepId.LOCAL_CHECK).status)
    }

    @Test fun sshdPreCheckFailureLeavesFileUntouched() {
        val e = Bed(); val p = "/etc/ssh/sshd_config"
        val orig = b("Port 22\n"); e.srv.file(p, orig, mode = 0x1A4, uid = 0, gid = 0)
        val o = e.eng.open(p, true)
        assertTrue(o.viaRoot); assertFalse(o.ownerIsLoginUser); assertTrue(Validators.needsRoot(o))
        val opts = SaveOptions(checks = Validators.pickFor(o), sudoForChecks = Validators.needsRoot(o))
        assertEquals(listOf("sshd"), opts.checks.map { it.id })
        val r = e.blocked(e.eng.save(o, "Port 22\nPermitRootLogn no\n", opts))
        assertEquals(Block.PRE_CHECK_FAILED, r.reason)
        val pre = e.step(r, StepId.PRE_CHECK)
        assertEquals(StepStatus.FAILED, pre.status); assertEquals(255, pre.exit); assertTrue(pre.output!!.contains("Bad configuration option: PermitRootLogn"))
        assertTrue(pre.command!!.startsWith("sshd -t -f '/etc/ssh/.sshd_config.consolu-"))
        assertEquals(TextCodec.sha256(orig), TextCodec.sha256(e.srv.bytes(p))); assertFalse(e.srv.writes.contains(p))
        assertEquals(0x180, e.lastTempMode); assertTrue(e.lastTempPath!!.startsWith("/etc/ssh/.sshd_config.consolu-"))
        assertEquals(emptyList<String>(), e.tempsLeft())
        assertTrue(e.ex.commands.all { it.startsWith("sudo -n sh -c '") || it.startsWith("sh -c '") })
        // secfix03 (MUST-1): the temp is made over SFTP (open CREAT|EXCL) on the root channel, never by a shell step
        assertEquals(0, e.ex.commands.count { it.contains("umask 077") })
        assertEquals(listOf(0), e.srv.creates.map { it.second }); assertTrue(e.srv.creates[0].first.startsWith("/etc/ssh/.sshd_config.consolu-"))
        Metrics.num("edit.save.precheck_fail_file_sha_unchanged", 1)
    }

    @Test fun sshdPreCheckPassRootKeepsOwnerAndOffersReload() {
        val e = Bed(); val p = "/etc/ssh/sshd_config"
        e.srv.file(p, b("Port 22\n"), mode = 0x1A4, uid = 0, gid = 0)
        val o = e.eng.open(p, true)
        val r = e.saved(e.eng.save(o, "Port 2222\n", SaveOptions(checks = Validators.pickFor(o), sudoForChecks = true)))
        assertEquals(StepStatus.OK, e.step(r, StepId.PRE_CHECK).status); assertEquals("sshd -t passed.", e.step(r, StepId.PRE_CHECK).detail)
        assertEquals(Validators.SSHD.reload, r.reload)
        val n = e.srv.nodes[p]!!; assertEquals(0x1A4, n.mode); assertEquals(0, n.uid); assertEquals(0, n.gid)
        assertTrue(r.backupPath!!.startsWith("/root/.consolu/backups/"))
        val bk = e.srv.nodes[r.backupPath!!]!!; assertEquals(0x1A4, bk.mode); assertEquals(0, bk.uid)
        assertEquals("Mode 644 · owner root · 10 bytes.", e.step(r, StepId.VERIFY).detail)
        assertEquals(emptyList<String>(), e.tempsLeft())
        assertTrue(e.step(r, StepId.WRITE).detail!!.contains("with sudo"))
    }

    @Test fun preCheckTempFallsBackToTmp() {
        val e = Bed()
        e.srv.dir("/home/consolu/ro", 0x1ED, 1000, 1000)
        val p = "/home/consolu/ro/sshd_config"
        e.srv.file(p, b("Port 22\n"))
        e.ex.userUnwritableDirs.add("/home/consolu/ro")
        val o = e.eng.open(p, false)
        e.saved(e.eng.save(o, "Port 23\n", SaveOptions(checks = Validators.pickFor(o))))
        assertTrue(e.lastTempPath!!.startsWith("/tmp/.sshd_config.consolu-")); assertEquals(0x180, e.lastTempMode)
        assertEquals(emptyList<String>(), e.tempsLeft())
        assertEquals(listOf(1000), e.srv.creates.map { it.second }) // made by the login user, over SFTP
    }

    @Test fun nginxPostCheckFailThenRestore() {
        val e = Bed(); val p = "/etc/nginx/nginx.conf"
        val orig = b("events {}\nhttp {\n  server { listen 80; }\n}\n")
        e.srv.file(p, orig, mode = 0x1A4, uid = 0, gid = 0)
        val o = e.eng.open(p, true)
        val opts = SaveOptions(checks = Validators.pickFor(o), sudoForChecks = Validators.needsRoot(o))
        val r = e.saved(e.eng.save(o, "events {}\nhttp {\n  server { proxy_passs x; }\n}\n", opts))
        assertTrue(r.postCheckFailed); assertNull(r.reload)
        val post = e.step(r, StepId.POST_CHECK)
        assertEquals(StepStatus.FAILED, post.status); assertEquals(1, post.exit); assertTrue(post.output!!.contains("unknown directive"))
        assertEquals("nginx -t", post.command)
        assertTrue(String(e.srv.bytes(p)).contains("proxy_passs"))
        assertEquals(1, e.eng.backups(r.reopened).size)
        e.t += 5000
        val back = e.eng.restore(r.reopened, r.backupPath!!)
        assertArrayEquals(orig, e.srv.bytes(p)); assertEquals(TextCodec.sha256(orig), back.sha256)
        val bks = e.eng.backups(back)
        assertEquals(2, bks.size) // the broken version was kept before restoring
        assertTrue(String(e.srv.bytes(bks[0].path)).contains("proxy_passs"))
        assertEquals(0x1A4, e.srv.nodes[p]!!.mode); assertEquals(0, e.srv.nodes[p]!!.uid)
        e.t += 5000
        val good = e.saved(e.eng.save(back, "events {}\nhttp {\n  server { listen 8080; }\n}\n", opts))
        assertEquals(StepStatus.OK, e.step(good, StepId.POST_CHECK).status); assertEquals(Validators.NGINX.reload, good.reload)
        try { e.eng.restore(back, "/etc/passwd"); fail("foreign path restored") } catch (x: IllegalArgumentException) { }
        try { e.eng.restore(back, SftpPaths.parent(bks[0].path) + "/../../x/20250101-000000-a.bak"); fail() } catch (x: IllegalArgumentException) { }
    }

    @Test fun missingToolIsNotAvailable() {
        val e = Bed(); e.ex.tools.remove("nginx")
        val p = "/etc/nginx/nginx.conf"; e.srv.file(p, b("x\n"), uid = 0, gid = 0)
        val o = e.eng.open(p, true)
        val r = e.saved(e.eng.save(o, "y\n", SaveOptions(checks = Validators.pickFor(o), sudoForChecks = true)))
        val s = e.step(r, StepId.POST_CHECK)
        assertEquals(StepStatus.NOT_AVAILABLE, s.status); assertEquals("No nginx on this server — saved without a check.", s.detail)
        assertNull(r.reload); assertFalse(r.postCheckFailed)
        assertNull(s.output)
    }

    @Test fun sudoRefusedIsNotAvailable() {
        val e = Bed(); e.ex.sudoWorks = false
        e.srv.dir("/home/consolu/etc/nginx", 0x1ED, 1000, 1000)
        val p = "/home/consolu/etc/nginx/nginx.conf"; e.srv.file(p, b("x\n"))
        val o = e.eng.open(p, false)
        assertEquals(listOf("nginx"), Validators.pickFor(o).map { it.id })
        val r = e.saved(e.eng.save(o, "y\n", SaveOptions(checks = Validators.pickFor(o), sudoForChecks = true)))
        val s = e.step(r, StepId.POST_CHECK)
        assertEquals(StepStatus.NOT_AVAILABLE, s.status); assertTrue(s.detail!!.contains("sudo needs a password"))
    }

    @Test fun backupFailureBlocksUnlessTurnedOff() {
        val e = Bed(); val p = "/home/consolu/b.conf"
        val orig = b("v1\n"); e.srv.file(p, orig)
        e.srv.file("/home/consolu/.consolu", b("in the way"))
        val o = e.eng.open(p, false)
        val r = e.blocked(e.eng.save(o, "v2\n", SaveOptions()))
        assertEquals(Block.BACKUP_FAILED, r.reason); assertEquals(StepStatus.FAILED, e.step(r, StepId.BACKUP).status)
        assertArrayEquals(orig, e.srv.bytes(p)); assertTrue(r.message.contains("Keep a backup"))
        val s = e.saved(e.eng.save(o, "v2\n", SaveOptions(backup = false)))
        assertEquals("Backup turned off.", e.step(s, StepId.BACKUP).detail); assertNull(s.backupPath)
        assertArrayEquals(b("v2\n"), e.srv.bytes(p))
    }

    @Test fun backupsPrunedToTenNewestFirst() {
        val e = Bed(); val p = "/home/consolu/p.conf"
        e.srv.file(p, b("v0\n"))
        var o = e.eng.open(p, false)
        val stamps = ArrayList<String>()
        for (i in 1..12) {
            e.t += 60_000; stamps.add(SaveEngine.stamp(e.t))
            o = e.saved(e.eng.save(o, "v$i\n", SaveOptions())).reopened
        }
        val sub = "/home/consolu/.consolu/backups/" + SaveEngine.backupKey(p)
        val baks = e.srv.children(sub).filter { it.endsWith(".bak") }.sorted()
        assertEquals(10, baks.size)
        assertEquals(stamps.drop(2).map { "$it-p.conf.save.bak" }, baks) // fix20-host (UX S10b): origin tag
        val list = e.eng.backups(o)
        assertEquals(10, list.size); assertEquals(stamps.last() + "-p.conf.save.bak", SftpPaths.name(list[0].path))
        assertArrayEquals(b("v11\n"), e.srv.bytes(list[0].path)) // newest backup = the version before the last save
        Metrics.num("edit.save.backups_after_12_saves", baks.size)
    }

    @Test fun sameSecondBumpsStamp() {
        val e = Bed(); val p = "/home/consolu/s.conf"
        e.srv.file(p, b("a\n"))
        val o = e.eng.open(p, false)
        val r1 = e.saved(e.eng.save(o, "b\n", SaveOptions()))
        val r2 = e.saved(e.eng.save(r1.reopened, "c\n", SaveOptions()))
        assertTrue(r1.backupPath!!.endsWith("/${SaveEngine.stamp(e.t)}-s.conf.save.bak"))
        assertTrue(r2.backupPath!!.endsWith("/${SaveEngine.stamp(e.t + 1000)}-s.conf.save.bak"))
    }

    @Test fun symlinkEditsTargetKeepsLink() {
        val e = Bed()
        e.srv.dir("/home/consolu/real", 0x1ED, 1000, 1000)
        e.srv.file("/home/consolu/real/target.conf", b("t1\n"), mode = 0x180)
        e.srv.file("/home/consolu/real/other.conf", b("o1\n"))
        e.srv.link("/home/consolu/link.conf", "real/target.conf")
        val o = e.eng.open("/home/consolu/link.conf", false)
        assertTrue(o.isLink); assertEquals("/home/consolu/real/target.conf", o.realPath)
        val r = e.saved(e.eng.save(o, "t2\n", SaveOptions()))
        assertEquals(EntryType.SYMLINK, e.srv.nodes["/home/consolu/link.conf"]!!.type)
        assertEquals("real/target.conf", e.srv.nodes["/home/consolu/link.conf"]!!.link)
        assertArrayEquals(b("t2\n"), e.srv.bytes("/home/consolu/real/target.conf")); assertEquals(0x180, e.srv.nodes["/home/consolu/real/target.conf"]!!.mode)
        assertTrue(r.backupPath!!.contains("/" + SaveEngine.backupKey("/home/consolu/real/target.conf") + "/"))
        assertEquals(StepStatus.OK, e.step(r, StepId.VERIFY).status)
        assertTrue(r.reopened.isLink)
        // the link moved between open and save → conflict
        e.srv.nodes["/home/consolu/link.conf"]!!.link = "real/other.conf"
        val c = e.blocked(e.eng.save(r.reopened, "t3\n", SaveOptions()))
        assertEquals(Block.CONFLICT, c.reason); assertEquals("The link now points somewhere else.", c.message)
    }

    @Test fun writeFailuresMapToBlocks() {
        val e = Bed(); val p = "/home/consolu/w.conf"
        e.srv.file(p, b("w\n"))
        val o = e.eng.open(p, false)
        for ((err, want) in listOf(FsError.PERMISSION_DENIED to Block.PERMISSION_DENIED, FsError.CONNECTION_LOST to Block.CONNECTION_LOST,
                FsError.NO_SPACE to Block.WRITE_FAILED, FsError.FAILURE to Block.WRITE_FAILED)) {
            e.srv.uploadFailure = { if (it == p) err else null }
            e.t += 1000
            val r = e.blocked(e.eng.save(o, "x\n", SaveOptions()))
            assertEquals(err.name, want, r.reason)
            assertEquals(err == FsError.CONNECTION_LOST, r.writeOutcomeUnknown)
            assertEquals(StepId.WRITE, r.steps.last().id); assertArrayEquals(b("w\n"), e.srv.bytes(p))
        }
        e.srv.uploadFailure = null
        e.user.failAll = FsError.CONNECTION_LOST
        assertEquals(Block.CONNECTION_LOST, e.blocked(e.eng.save(o, "x\n", SaveOptions())).reason)
        e.user.failAll = null
        e.ex.fail = IOException("gone")
        val sp = "/home/consolu/sshd_config"; e.srv.file(sp, b("Port 1\n"))
        val so = e.eng.open(sp, false)
        val r = e.blocked(e.eng.save(so, "Port 2\n", SaveOptions(checks = Validators.pickFor(so))))
        assertEquals(Block.CONNECTION_LOST, r.reason); assertArrayEquals(b("Port 1\n"), e.srv.bytes(sp))
    }

    @Test fun verifyReportsOwnerChangeHonestly() {
        val e = Bed(); val p = "/home/consolu/shared.conf"
        e.srv.file(p, b("s\n"), mode = 0x1B4, uid = 2000, gid = 1000)
        val o = e.eng.open(p, false)
        assertFalse(o.ownerIsLoginUser)
        val r = e.saved(e.eng.save(o, "t\n", SaveOptions()))
        val v = e.step(r, StepId.VERIFY)
        assertEquals(StepStatus.FAILED, v.status); assertTrue(v.detail!!.contains("owner changed from 2000:1000 to 1000:1000"))
        assertEquals("uid 2000", e.eng.ownerLabel(o.entry)); assertEquals("consolu", e.eng.ownerLabel(r.reopened.entry))
    }

    @Test fun refusalsAndNonFiles() {
        val e = Bed()
        e.srv.file("/home/consolu/bin", byteArrayOf(1, 2, 0, 3))
        val bin = e.eng.open("/home/consolu/bin", false)
        assertEquals(Refusal.BINARY, (bin.decoded as Decoded.Refused).reason); assertFalse(bin.editable)
        assertEquals(Block.WRITE_FAILED, e.blocked(e.eng.save(bin, "x", SaveOptions())).reason)
        e.srv.file("/home/consolu/big", ByteArray((1 shl 20) + 1) { 'a'.code.toByte() })
        val reads = e.srv.reads
        val big = e.eng.open("/home/consolu/big", false)
        assertEquals(Refusal.TOO_BIG, (big.decoded as Decoded.Refused).reason); assertEquals(0, big.bytes.size); assertEquals("", big.sha256)
        assertEquals(reads, e.srv.reads)
        val exact = ByteArray(1 shl 20) { 'a'.code.toByte() }
        e.srv.file("/home/consolu/exact", exact)
        assertTrue(e.eng.open("/home/consolu/exact", false).editable)
        try { e.eng.open("/home/consolu", false); fail() } catch (x: FsException) { assertEquals(FsError.IS_A_DIRECTORY, x.error) }
        try { e.eng.open("/home/consolu/none", false); fail() } catch (x: FsException) { assertEquals(FsError.NO_SUCH_FILE, x.error) }
        e.srv.file("/home/consolu/latin1", byteArrayOf('c'.code.toByte(), 0xE9.toByte(), '\n'.code.toByte()))
        assertEquals(Refusal.NOT_UTF8, (e.eng.open("/home/consolu/latin1", false).decoded as Decoded.Refused).reason)
    }

    @Test fun neverPrintsFileContent() {
        val marker = "SECRET-CONTENT-MARKER-7f3a"
        val outB = ByteArrayOutputStream(); val errB = ByteArrayOutputStream()
        val so = System.out; val se = System.err
        System.setOut(PrintStream(outB, true, "UTF-8")); System.setErr(PrintStream(errB, true, "UTF-8"))
        val steps = ArrayList<Step>()
        try {
            val e = Bed()
            val p = "/etc/ssh/sshd_config"; e.srv.file(p, b("Port 22 # $marker\n"), uid = 0, gid = 0)
            val o = e.eng.open(p, true)
            steps += e.eng.save(o, "Port 22 # $marker\nPermitRootLogn x\n", SaveOptions(checks = Validators.pickFor(o), sudoForChecks = true)).steps
            steps += e.eng.save(o, "Port 23 # $marker\n", SaveOptions(checks = Validators.pickFor(o), sudoForChecks = true)).steps
            assertTrue(e.ex.commands.none { it.contains(marker) })
        } finally { System.setOut(so); System.setErr(se) }
        assertFalse(outB.toString("UTF-8").contains(marker)); assertFalse(errB.toString("UTF-8").contains(marker))
        assertTrue(steps.none { (it.detail ?: "").contains(marker) || (it.command ?: "").contains(marker) || (it.output ?: "").contains(marker) })
    }

    @Test fun pathThatCantBeQuotedSkipsChecksHonestly() {
        val e = Bed()
        e.srv.dir("/home/consolu/we\nird", 0x1ED, 1000, 1000)
        val p = "/home/consolu/we\nird/sshd_config"; e.srv.file(p, b("Port 1\n"))
        val o = e.eng.open(p, false)
        val r = e.saved(e.eng.save(o, "Port 2\n", SaveOptions(checks = Validators.pickFor(o))))
        assertEquals(StepStatus.NOT_AVAILABLE, e.step(r, StepId.PRE_CHECK).status)
        assertTrue(e.ex.commands.none { it.contains("\n") })
        assertArrayEquals(b("Port 2\n"), e.srv.bytes(p))
    }

    @Test fun commandOverrideAndReload() {
        val e = Bed(); val p = "/etc/nginx/nginx.conf"; e.srv.file(p, b("a\n"), uid = 0, gid = 0)
        val o = e.eng.open(p, true)
        var seen: List<String>? = null
        val orig = e.ex.tools["nginx"]!!
        e.ex.tools["nginx"] = { w, s -> seen = w; orig(w, s) }
        val r = e.saved(e.eng.save(o, "b\n", SaveOptions(checks = Validators.pickFor(o), sudoForChecks = true,
            commandOverrides = mapOf("nginx" to "nginx -t -c {file}"))))
        assertEquals(listOf("nginx", "-t", "-c", p), seen)
        assertEquals("nginx -t -c '/etc/nginx/nginx.conf'", e.step(r, StepId.POST_CHECK).command)
        e.eng.reload(r.reload!!, r.reopened, true)
        val last = e.ex.commands.last()
        assertTrue(last.startsWith("sudo -n sh -c '")); assertTrue(FakeExec.unwrap(last).first.contains("systemctl reload nginx"))
    }

    @Test fun ownerAndGroupNamesFilledAndCached() {
        val e = Bed(); val p = "/etc/systemd/system/x.service"
        e.srv.file(p, b("[Unit]\n"), uid = 0, gid = 0)
        fun stats() = e.ex.commands.count { FakeExec.unwrap(it).first.startsWith("stat -L -c ") }
        val o = e.eng.open(p, true)
        assertEquals("root", o.entry.ownerName); assertEquals("root", o.entry.groupName); assertEquals(1, stats())
        val r = e.saved(e.eng.save(o, "[Unit]\nA=1\n", SaveOptions()))
        assertEquals("root", r.reopened.entry.ownerName); assertEquals("root", r.reopened.entry.groupName)
        assertTrue(e.step(r, StepId.VERIFY).detail!!, e.step(r, StepId.VERIFY).detail!!.contains("owner root"))
        val back = e.eng.restore(r.reopened, r.backupPath!!)
        assertEquals("root:root", "${back.entry.ownerName}:${back.entry.groupName}")
        assertEquals("cached by uid/gid: one stat exec for open + save + restore", 1, stats())
        // unknown uid: owner stays null (UI falls back to ownerLabel), the known group is filled
        e.srv.file("/home/consolu/s.conf", b("s\n"), uid = 2000, gid = 1000)
        val s2 = e.eng.open("/home/consolu/s.conf", false)
        assertNull(s2.entry.ownerName); assertEquals("consolu", s2.entry.groupName); assertEquals("uid 2000", e.eng.ownerLabel(s2.entry))
        // exec gone: open still works, names unknown
        val e2 = Bed(); e2.srv.file("/home/consolu/t.conf", b("t\n")); e2.ex.fail = java.io.IOException("gone")
        val t = e2.eng.open("/home/consolu/t.conf", false)
        assertNull(t.entry.ownerName); assertNull(t.entry.groupName); assertEquals("t\n", t.text)
        Metrics.num("edit.save.names_stat_execs_open_save_restore", 1)
    }

    @Test fun checkStepsCarryValidatorExitTruncated() {
        val e = Bed(); val p = "/etc/nginx/nginx.conf"; e.srv.file(p, b("a\n"), uid = 0, gid = 0)
        val o = e.eng.open(p, true)
        val big = "x".repeat(Validators.OUTPUT_CAP + 10)
        e.ex.tools["nginx"] = { _, _ -> FakeExec.out(1, stderr = big) }
        val r = e.saved(e.eng.save(o, "b\n", SaveOptions(checks = Validators.pickFor(o), sudoForChecks = true)))
        val s = e.step(r, StepId.POST_CHECK)
        assertEquals("nginx", s.validatorId); assertEquals(1, s.exit); assertTrue(s.truncated); assertEquals("nginx -t", s.command)
        assertEquals(Validators.OUTPUT_CAP, s.output!!.length)
        e.ex.tools["nginx"] = { _, _ -> FakeExec.out(0) }
        val ok = e.step(e.saved(e.eng.save(r.reopened, "c\n", SaveOptions(checks = Validators.pickFor(o), sudoForChecks = true))), StepId.POST_CHECK)
        assertEquals("nginx", ok.validatorId); assertEquals(0, ok.exit); assertFalse(ok.truncated)
        e.ex.tools.remove("nginx")
        val na = e.step(e.saved(e.eng.save(e.eng.open(p, true), "d\n", SaveOptions(checks = Validators.pickFor(o), sudoForChecks = true))), StepId.POST_CHECK)
        assertEquals(StepStatus.NOT_AVAILABLE, na.status); assertEquals("nginx", na.validatorId); assertNull("no tool command ran", na.exit); assertFalse(na.truncated)
    }

    @Test fun checksNeedSudoRule() {
        val e = Bed()
        e.srv.file("/home/consolu/sshd_config", b("Port 1\n")); e.srv.file("/home/consolu/Caddyfile", b(":80\n")); e.srv.file("/home/consolu/a.json", b("{}\n"))
        e.srv.file("/etc/systemd/system/x.service", b("[Unit]\n"), uid = 0, gid = 0)
        fun need(p: String, root: Boolean = false): Boolean { val o = e.eng.open(p, root); return Validators.checksNeedSudo(o, Validators.pickFor(o)) }
        assertTrue(need("/home/consolu/sshd_config")); assertFalse(need("/home/consolu/Caddyfile")); assertFalse(need("/home/consolu/a.json"))
        assertTrue(need("/etc/systemd/system/x.service")); assertTrue(need("/home/consolu/Caddyfile", root = true))
    }

    @Test fun loginUidOwnerLabelAndUserCanWrite() {
        val e = Bed()
        assertEquals(1000, e.eng.loginUid())
        e.srv.file("/home/consolu/a", b("a"))
        assertTrue(e.eng.userCanWrite("/home/consolu/a")); assertFalse(e.eng.userCanWrite("/etc/nginx/nginx.conf"))
        val ent = e.user.stat("/home/consolu/a")
        assertEquals("consolu", e.eng.ownerLabel(ent)); assertEquals("root", e.eng.ownerLabel(ent.copy(uid = 0)))
        assertNotNull(e.ex.commands.firstOrNull { it.contains("test -w") })
    }

    // ------------------------------------------------------------------ secfix03 (sec-0.3 MUST-1 / SHOULD-2 / NIT-4 / NIT-5)

    private val tag = "zz9zz9"
    private fun tempIn(dir: String, file: String) = SftpPaths.join(dir, SftpPaths.tempName(file, tag))

    @Test fun preCheckTempRefusesAnyPlantedName() {
        // a link to a decoy, a dangling link and a link to /dev/null at the exact temp name: refused, never written through
        for (target in listOf("decoy.txt", "/home/consolu/gone-target", "/dev/null")) {
            val e = Bed { tag }; val p = "/home/consolu/sshd_config"
            e.srv.file(p, b("Port 22\n")); e.srv.file("/home/consolu/decoy.txt", b("DECOY\n"))
            val planted = tempIn("/home/consolu", "sshd_config")
            e.srv.link(planted, target)
            val o = e.eng.open(p, false)
            val r = e.blocked(e.eng.save(o, "Port 23\n", SaveOptions(checks = Validators.pickFor(o))))
            assertEquals(target, Block.WRITE_FAILED, r.reason) // not PRE_CHECK_FAILED: sshd never ran
            assertTrue(r.message, r.message.contains("already exists at the temp copy's name next to the file"))
            assertEquals(StepStatus.FAILED, e.step(r, StepId.PRE_CHECK).status); assertNull(e.step(r, StepId.PRE_CHECK).exit)
            assertNull("sshd never ran", e.lastTempPath)
            assertArrayEquals(b("DECOY\n"), e.srv.bytes("/home/consolu/decoy.txt")); assertArrayEquals(b("Port 22\n"), e.srv.bytes(p))
            assertNull(e.srv.nodes["/home/consolu/gone-target"]); assertNull(e.srv.nodes["/dev/null"])
            assertEquals("the planted link is left alone (not ours)", EntryType.SYMLINK, e.srv.nodes[planted]!!.type)
            assertTrue("no fallback to /tmp after a planted name", e.srv.creates.isEmpty() && e.srv.children("/tmp").isEmpty())
            assertTrue(e.srv.writes.isEmpty())
        }
        // the /tmp fallback refuses a planted name the same way
        val e = Bed { tag }
        e.srv.dir("/home/consolu/ro", 0x1ED, 1000, 1000)
        val p = "/home/consolu/ro/sshd_config"; e.srv.file(p, b("Port 22\n")); e.srv.file("/home/consolu/decoy.txt", b("DECOY\n"))
        e.ex.userUnwritableDirs.add("/home/consolu/ro")
        e.srv.link(tempIn("/tmp", "sshd_config"), "/home/consolu/decoy.txt")
        val o = e.eng.open(p, false)
        val r = e.blocked(e.eng.save(o, "Port 23\n", SaveOptions(checks = Validators.pickFor(o))))
        assertEquals(Block.WRITE_FAILED, r.reason); assertTrue(r.message, r.message.contains("in /tmp"))
        assertArrayEquals(b("DECOY\n"), e.srv.bytes("/home/consolu/decoy.txt")); assertArrayEquals(b("Port 22\n"), e.srv.bytes(p))
        assertNull(e.lastTempPath)
        Metrics.num("edit.sec.planted_temp_names_refused", 4)
    }

    @Test fun preCheckTempSwappedAfterCreateIsRefused() {
        var refused = 0
        val swaps = listOf<Pair<String, (Bed, String) -> Unit>>(
            "link to decoy" to { e, t -> e.srv.nodes.remove(t); e.srv.link(t, "/home/consolu/decoy.txt") },
            "same-size file, newer mtime" to { e, t -> val n = e.srv.nodes[t]!!; e.srv.now += 7; e.srv.nodes[t] = FakeServer.Node(EntryType.FILE, ByteArray(n.bytes.size) { 'x'.code.toByte() }, 0x180, 1000, 1000, e.srv.now) },
            "chmod 644" to { e, t -> e.srv.nodes[t]!!.mode = 0x1A4 },
            "grown" to { e, t -> e.srv.nodes[t]!!.bytes = e.srv.nodes[t]!!.bytes + b("Include /x\n") },
            "removed" to { e, t -> e.srv.nodes.remove(t) },
        )
        for ((what, swap) in swaps) {
            val e = Bed(); val p = "/home/consolu/sshd_config"
            e.srv.file(p, b("Port 22\n")); e.srv.file("/home/consolu/decoy.txt", b("DECOY\n"))
            e.srv.afterCreate = { t -> swap(e, t) }
            val o = e.eng.open(p, false)
            val r = e.blocked(e.eng.save(o, "Port 23\n", SaveOptions(checks = Validators.pickFor(o))))
            assertEquals(what, Block.WRITE_FAILED, r.reason)
            assertTrue(what + ": " + r.message, r.message.contains("changed or replaced before the check could read it"))
            assertNull("$what: sshd never ran", e.lastTempPath)
            assertArrayEquals(what, b("DECOY\n"), e.srv.bytes("/home/consolu/decoy.txt")); assertArrayEquals(what, b("Port 22\n"), e.srv.bytes(p))
            assertEquals("$what: whatever sits at our temp name is removed, the decoy stays", emptyList<String>(), e.tempsLeft())
            assertTrue(e.srv.writes.isEmpty())
            refused++
        }
        Metrics.num("edit.sec.temp_swaps_refused", refused)
    }

    @Test fun writeBlocksWhenFileChangesAfterConflictStep() {
        var blocked = 0
        val changes = listOf<Triple<String, String, (Bed, String) -> Unit>>(
            Triple("appended", "The file changed on the server while saving.") { e, p -> e.srv.nodes[p]!!.bytes = b("w1\nmore\n") },
            Triple("same size + same mtime", "The file changed on the server while saving.") { e, p -> e.srv.nodes[p]!!.bytes = b("W2\n") },
            Triple("replaced by a link", "The file was replaced by a link while saving.") { e, p -> e.srv.nodes.remove(p); e.srv.link(p, "/home/consolu/decoy.txt") },
            Triple("removed", "The file was removed from the server while saving.") { e, p -> e.srv.nodes.remove(p) },
            Triple("chmod", "The file's owner or permissions changed on the server while saving.") { e, p -> e.srv.nodes[p]!!.mode = 0x1B6 },
        )
        for ((what, why, change) in changes) {
            val e = Bed(); val p = "/home/consolu/app.conf"
            e.srv.file(p, b("w1\n")); e.srv.file("/home/consolu/decoy.txt", b("DECOY\n"))
            val o = e.eng.open(p, false)
            val r = e.blocked(e.eng.save(o, "edited\n", SaveOptions()) { id -> if (id == StepId.WRITE) change(e, p) })
            assertEquals(what, Block.CONFLICT, r.reason); assertEquals(what, why, r.message)
            assertEquals(what, StepId.WRITE, r.steps.last().id); assertEquals(what, StepStatus.FAILED, r.steps.last().status)
            assertEquals(what, StepStatus.OK, e.step(r, StepId.CONFLICT).status)
            assertFalse("$what: not written", e.srv.writes.contains(p) || e.srv.writes.contains("/home/consolu/decoy.txt"))
            assertArrayEquals(what, b("DECOY\n"), e.srv.bytes("/home/consolu/decoy.txt"))
            when (what) {
                "appended" -> assertArrayEquals(b("w1\nmore\n"), r.theirs)
                "same size + same mtime" -> assertArrayEquals(b("W2\n"), r.theirs)
                "chmod" -> assertArrayEquals("bytes unchanged, offered as theirs", b("w1\n"), r.theirs)
                else -> assertNull(what, r.theirs)
            }
            blocked++
        }
        // a plain save writes through uploadNoFollow (WRITE) — and a restore does too
        val e = Bed(); val p = "/home/consolu/app.conf"; e.srv.file(p, b("w1\n"))
        val s = e.saved(e.eng.save(e.eng.open(p, false), "w2\n", SaveOptions()))
        assertEquals(1, e.srv.noFollowUploads)
        e.t += 2000; e.eng.restore(s.reopened, s.backupPath!!); assertEquals(2, e.srv.noFollowUploads); assertArrayEquals(b("w1\n"), e.srv.bytes(p))
        Metrics.num("edit.sec.drift_cases_blocked", blocked)
    }

    @Test fun linkPlantedAtRealPathIsNeverWrittenThrough() {
        val e = Bed(); val p = "/home/consolu/app.conf"
        e.srv.file(p, b("a\n")); e.srv.file("/home/consolu/decoy.txt", b("DECOY\n"))
        val o = e.eng.open(p, false)
        e.srv.nodes.remove(p); e.srv.link(p, "decoy.txt")
        val r = e.blocked(e.eng.save(o, "b\n", SaveOptions()))
        assertEquals(Block.CONFLICT, r.reason); assertNull("theirs is never read through the link", r.theirs)
        assertEquals("The file was replaced by a link since you opened it.", r.message)
        // "Save it again" (force): still refused at WRITE, the decoy is untouched and the link stays
        val f = e.blocked(e.eng.save(o, "b\n", SaveOptions(force = true)))
        assertEquals(Block.WRITE_FAILED, f.reason); assertTrue(f.message, f.message.contains("symbolic link"))
        assertArrayEquals(b("DECOY\n"), e.srv.bytes("/home/consolu/decoy.txt")); assertEquals(EntryType.SYMLINK, e.srv.nodes[p]!!.type)
        assertTrue(e.srv.writes.isEmpty())
        // a restore over the link is refused the same way
        e.srv.nodes.remove(p); e.srv.file(p, b("a\n"))
        val s = e.saved(e.eng.save(e.eng.open(p, false), "c\n", SaveOptions()))
        e.srv.nodes.remove(p); e.srv.link(p, "decoy.txt")
        try { e.eng.restore(s.reopened, s.backupPath!!, false); fail("restored through a link") } catch (x: FsException) { assertEquals(FsError.FAILURE, x.error) }
        assertArrayEquals(b("DECOY\n"), e.srv.bytes("/home/consolu/decoy.txt"))
    }

    @Test fun loneSurrogateBlocksBeforeAnyServerWork() {
        val e = Bed(); val p = "/home/consolu/u.conf"
        e.srv.file(p, b("a\nb\n"))
        val o = e.eng.open(p, false)
        val reads = e.srv.reads; val cmds = e.ex.commands.size
        val r = e.blocked(e.eng.save(o, "a\nb\uD83Dc\n", SaveOptions()))
        assertEquals(Block.WRITE_FAILED, r.reason); assertTrue(r.message, r.message.contains("line 2, column 2"))
        assertTrue(r.steps.isEmpty()); assertEquals(reads, e.srv.reads); assertEquals(cmds, e.ex.commands.size); assertTrue(e.srv.writes.isEmpty())
        assertArrayEquals(b("a\nb\n"), e.srv.bytes(p))
        e.saved(e.eng.save(o, "a\nb\uD83D\uDE00c\n", SaveOptions())) // a real emoji is fine
    }

    @Test fun rootRestoreRefusesPlantedBackupsInUserHome() {
        val e = Bed(); val p = "/etc/nginx/x.conf"
        e.srv.file(p, b("server {}\n"), uid = 0, gid = 0)
        e.srv.dir("/root/secret", 0x1C0); e.srv.file("/root/secret/shadow", b("ROOT-ONLY\n"), mode = 0x180, uid = 0, gid = 0)
        val o = e.eng.open(p, true)
        val key = SaveEngine.backupKey(p)
        val userKey = "/home/consolu/.consolu/backups/$key"
        e.srv.dir("/home/consolu/.consolu", 0x1C0, 1000, 1000); e.srv.dir("/home/consolu/.consolu/backups", 0x1C0, 1000, 1000)
        e.srv.dir(userKey, 0x1C0, 1000, 1000)
        // (1) the .bak is a link to a root-only file
        val bak = "$userKey/20250101-000000-x.conf.bak"
        e.srv.link(bak, "/root/secret/shadow")
        try { e.eng.restore(o, bak, false); fail("root restore read through a planted link") } catch (x: FsException) { assertTrue(x.message!!.contains("link")) }
        assertArrayEquals(b("server {}\n"), e.srv.bytes(p))
        assertTrue("not listed", e.eng.backups(o).none { it.path == bak })
        // (2) a regular .bak owned by another user
        e.srv.nodes.remove(bak); e.srv.file(bak, b("evil\n"), uid = 2000, gid = 2000)
        try { e.eng.restore(o, bak, false); fail("restored another user's file with sudo") } catch (x: FsException) { assertTrue(x.message!!.contains("another user")) }
        assertTrue(e.eng.backups(o).none { it.path == bak })
        // (3) the key folder itself is a link
        e.srv.nodes.keys.filter { it.startsWith("$userKey/") }.forEach { e.srv.nodes.remove(it) }
        e.srv.nodes.remove(userKey); e.srv.link(userKey, "/root/secret")
        try { e.eng.restore(o, bak, false); fail() } catch (x: FsException) { assertTrue(x.message!!.contains("folder on the way")) }
        assertArrayEquals(b("server {}\n"), e.srv.bytes(p))
        // the login user's own backup, owned by them, in plain folders: still listed and restorable with sudo
        e.srv.nodes.remove(userKey); e.srv.dir(userKey, 0x1C0, 1000, 1000)
        e.srv.file(bak, b("server { listen 81; }\n"), uid = 1000, gid = 1000)
        assertTrue(e.eng.backups(o).any { it.path == bak })
        val back = e.eng.restore(o, bak, false)
        assertArrayEquals(b("server { listen 81; }\n"), e.srv.bytes(p)); assertEquals(0, e.srv.nodes[p]!!.uid)
        assertEquals(TextCodec.sha256(b("server { listen 81; }\n")), back.sha256)
        Metrics.num("edit.sec.root_restore_plants_refused", 3)
    }
}
