package com.lulabs.consolu.sftptest

import com.lulabs.consolu.core.sftp.ConflictPolicy
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.FsCancel
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.SftpClient
import com.lulabs.consolu.core.sftp.SftpOptions
import com.lulabs.consolu.core.sftp.SftpPaths
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Every RemoteFs method against a real OpenSSH sftp-server over process pipes. */
class SftpClientTest {
    private lateinit var dir: File
    private lateinit var fs: SftpClient
    private val d get() = dir.absolutePath

    @Before fun setUp() {
        dir = freshDir("c-" + System.nanoTime())
        fs = client(dir)
    }

    @After fun tearDown() {
        fs.close()
        sh("chmod -R u+rwx '$d' 2>/dev/null; rm -rf '$d'")
    }

    private fun expect(err: FsError, block: () -> Unit): FsException {
        try { block() } catch (e: FsException) {
            assertEquals("error for: ${e.message}", err, e.error)
            return e
        }
        fail("expected FsException($err)"); throw IllegalStateException()
    }

    private fun write(rel: String, text: String) = File(dir, rel).apply { parentFile.mkdirs(); writeText(text) }
    private fun leftovers(path: String = d) = sh("find '$path' -name '*.consolu-*' | wc -l").trim().toInt()

    @Test fun handshakeAndExtensions() {
        assertEquals(3, fs.serverVersion)
        for (x in listOf("posix-rename@openssh.com", "statvfs@openssh.com", "fsync@openssh.com", "limits@openssh.com", "copy-data"))
            assertTrue("ext $x in ${fs.extensions}", x in fs.extensions)
        assertTrue("maxRead ${fs.maxRead}", fs.maxRead >= 32768)
        assertTrue(fs.isOpen)
        assertFalse(fs.isRoot)
        Metrics.num("unit.ext_count", fs.extensions.size)
        Metrics.num("unit.limits_max_read", fs.maxRead)
        Metrics.num("unit.limits_max_write", fs.maxWrite)
        Metrics.num("unit.limits_max_handles", fs.maxOpenHandles)
    }

    @Test fun homeAndRealpath() {
        assertEquals(dir.canonicalPath, fs.home())
        assertEquals(dir.canonicalPath, fs.realpath("."))
        File(dir, "a/b").mkdirs()
        assertEquals("${dir.canonicalPath}/a", fs.realpath("$d/a/b/.."))
    }

    @Test fun statLstatTypes() {
        write("f.txt", "hello")
        File(dir, "sub").mkdirs()
        sh("cd '$d' && ln -s f.txt lf && ln -s sub ld && ln -s nowhere dangling")
        val f = fs.stat("$d/f.txt")
        assertEquals(EntryType.FILE, f.type); assertEquals(5L, f.size); assertEquals("f.txt", f.name); assertEquals("$d/f.txt", f.path)
        assertTrue(f.mtimeSec > 1_600_000_000)
        assertEquals(EntryType.DIRECTORY, fs.stat("$d/sub").type)
        assertEquals(EntryType.FILE, fs.stat("$d/lf").type) // stat follows
        val l = fs.lstat("$d/lf")
        assertEquals(EntryType.SYMLINK, l.type); assertEquals("f.txt", l.linkTarget); assertEquals(EntryType.FILE, l.linkTargetType)
        val ld = fs.lstat("$d/ld")
        assertEquals(EntryType.DIRECTORY, ld.linkTargetType); assertTrue(ld.isDirectoryLike)
        val dg = fs.lstat("$d/dangling")
        assertEquals("nowhere", dg.linkTarget); assertNull(dg.linkTargetType)
        assertEquals("nowhere", fs.readlink("$d/dangling"))
        expect(FsError.NO_SUCH_FILE) { fs.stat("$d/missing") }
        expect(FsError.NO_SUCH_FILE) { fs.stat("$d/dangling") }
    }

    @Test fun listBasicsAndLongname() {
        write("a.conf", "x"); write(".hidden", "y"); File(dir, "dir1").mkdirs()
        sh("cd '$d' && ln -s a.conf link && ln -s dir1 dlink && ln -s missing dead && ln -s loop1 loop2 && ln -s loop2 loop1")
        val batches = ArrayList<Int>()
        val l = fs.list(d, null) { batches.add(it.size) }
        val names = l.map { it.name }.sorted()
        assertEquals(listOf(".hidden", "a.conf", "dead", "dir1", "dlink", "link", "loop1", "loop2"), names)
        assertEquals(l.size, batches.sum())
        val me = sh("id -un").trim()
        val a = l.first { it.name == "a.conf" }
        assertEquals(me, a.ownerName); assertNotNull(a.groupName)
        assertEquals(oct("100000"), a.mode and oct("170000"))
        assertTrue(l.first { it.name == ".hidden" }.isHidden)
        val dl = l.first { it.name == "dlink" }
        assertEquals(EntryType.SYMLINK, dl.type); assertEquals(EntryType.DIRECTORY, dl.linkTargetType); assertTrue(dl.isDirectoryLike)
        assertNull(l.first { it.name == "dead" }.linkTargetType)
        assertNull("loop", l.first { it.name == "loop1" }.linkTargetType)
        assertEquals("loop2", l.first { it.name == "loop1" }.linkTarget)
        assertEquals(EntryType.FILE, l.first { it.name == "link" }.linkTargetType)
        // the root dir lists without error and builds "/x" paths
        val root = fs.list("/")
        assertTrue(root.any { it.path == "/etc" && it.type == EntryType.DIRECTORY })
    }

    @Test fun listErrors() {
        write("file", "x")
        expect(FsError.NO_SUCH_FILE) { fs.list("$d/nope") }
        expect(FsError.NOT_A_DIRECTORY) { fs.list("$d/file") }
        File(dir, "locked").mkdirs(); sh("chmod 000 '$d/locked'")
        expect(FsError.PERMISSION_DENIED) { fs.list("$d/locked") }
        sh("chmod 755 '$d/locked'")
    }

    @Test fun mkdirAndErrors() {
        fs.mkdir("$d/new", oct("750"))
        assertEquals(EntryType.DIRECTORY, fs.stat("$d/new").type)
        assertEquals(oct("750") and sh("umask").trim().toInt(8).inv(), modeOf(File(dir, "new")) and oct("777")) // setgid parents add 2000
        expect(FsError.ALREADY_EXISTS) { fs.mkdir("$d/new") }
        write("plain", "x")
        expect(FsError.ALREADY_EXISTS) { fs.mkdir("$d/plain") }
        expect(FsError.NO_SUCH_FILE) { fs.mkdir("$d/no/parent") }
    }

    @Test fun renameMoveAndConflicts() {
        write("a", "A"); write("b", "B"); File(dir, "d1").mkdirs()
        fs.rename("$d/a", "$d/a2")
        assertEquals("A", File(dir, "a2").readText())
        expect(FsError.ALREADY_EXISTS) { fs.rename("$d/a2", "$d/b") }
        assertEquals("B", File(dir, "b").readText())
        fs.rename("$d/a2", "$d/b", overwrite = true)
        assertEquals("A", File(dir, "b").readText()); assertFalse(File(dir, "a2").exists())
        fs.rename("$d/b", "$d/d1/b") // move into a folder
        assertTrue(File(dir, "d1/b").exists())
        fs.rename("$d/d1", "$d/d2") // folder rename
        assertTrue(File(dir, "d2/b").exists())
        expect(FsError.NO_SUCH_FILE) { fs.rename("$d/none", "$d/x") }
    }

    @Test fun renameOverwriteWithoutPosixRename() {
        val fs2 = client(dir, SftpOptions(disabledExtensions = setOf("posix-rename@openssh.com")))
        try {
            write("a", "A"); write("b", "B")
            fs2.rename("$d/a", "$d/b", overwrite = true)
            assertEquals("A", File(dir, "b").readText())
            assertEquals(0, leftovers())
            assertEquals(listOf("b"), dir.list()!!.sorted())
        } finally { fs2.close() }
    }

    @Test fun removeRmdirAndErrors() {
        write("f", "x"); File(dir, "e").mkdirs(); write("ne/x", "y")
        sh("cd '$d' && ln -s ne linkToDir")
        fs.remove("$d/f"); assertFalse(File(dir, "f").exists())
        expect(FsError.NO_SUCH_FILE) { fs.remove("$d/f") }
        expect(FsError.IS_A_DIRECTORY) { fs.remove("$d/e") }
        fs.remove("$d/linkToDir") // removes the link, never the target
        assertTrue(File(dir, "ne/x").exists())
        expect(FsError.NOT_EMPTY) { fs.rmdir("$d/ne") }
        write("plain", "p")
        expect(FsError.NOT_A_DIRECTORY) { fs.rmdir("$d/plain") }
        fs.rmdir("$d/e"); assertFalse(File(dir, "e").exists())
    }

    @Test fun removeTreeNeverFollowsLinks() {
        val outside = freshDir("outside-" + System.nanoTime())
        try {
            File(outside, "keep.txt").writeText("keep")
            sh("mkdir -p '$d/t/a/b/c' '$d/t/x' && touch '$d/t/1' '$d/t/a/2' '$d/t/a/b/3' '$d/t/a/b/c/4' && " +
                "ln -s '${outside.absolutePath}' '$d/t/a/out' && ln -s '${outside.absolutePath}/keep.txt' '$d/t/x/f' && ln -s gone '$d/t/dead'")
            val ticks = ArrayList<Long>()
            fs.removeTree("$d/t", { done, _ -> ticks.add(done) })
            assertFalse(File(dir, "t").exists())
            assertEquals("keep", File(outside, "keep.txt").readText())
            // 4 files + 3 links + 5 dirs (t, a, b, c, x)
            assertEquals(12L, ticks.last())
            // single file + single symlink
            write("solo", "s"); fs.removeTree("$d/solo"); assertFalse(File(dir, "solo").exists())
            expect(FsError.NO_SUCH_FILE) { fs.removeTree("$d/none") }
        } finally { sh("rm -rf '${outside.absolutePath}'") }
    }

    @Test fun removeTreeCancelAndPermission() {
        sh("mkdir -p '$d/big' && cd '$d/big' && for i in \$(seq 1 300); do mkdir d\$i; touch d\$i/f; done")
        val c = FsCancel()
        expect(FsError.CANCELLED) { fs.removeTree("$d/big", { done, _ -> if (done >= 50) c.cancel() }, c) }
        val left = sh("find '$d/big' | wc -l").trim().toInt()
        assertTrue("partial delete left $left", left in 2..600)
        sh("mkdir -p '$d/ro/sub' && touch '$d/ro/sub/f' && chmod 555 '$d/ro/sub'")
        expect(FsError.PERMISSION_DENIED) { fs.removeTree("$d/ro") }
        sh("chmod 755 '$d/ro/sub'")
    }

    @Test fun chmodChown() {
        write("f", "x")
        fs.setPermissions("$d/f", oct("640"))
        assertEquals(oct("640"), modeOf(File(dir, "f")))
        assertEquals(oct("640"), fs.stat("$d/f").permissions)
        val st = fs.stat("$d/f")
        fs.setOwner("$d/f", st.uid, -1) // no-op chown to self works
        expect(FsError.PERMISSION_DENIED) { fs.setOwner("$d/f", 0, 0) }
        expect(FsError.NO_SUCH_FILE) { fs.setPermissions("$d/none", oct("600")) }
    }

    @Test fun oddNames() {
        val names = listOf("with space.conf", "中文.conf", "-rf", "quote'd\"name", "tab\tname", "emoji 🚀.txt", "back\\slash")
        for (n in names) fs.upload(ByteArrayInputStream(n.toByteArray()), -1, SftpPaths.join(d, n), ConflictPolicy.FAIL)
        val listed = fs.list(d).map { it.name }.toSet()
        for (n in names) {
            assertTrue("listed $n", n in listed)
            assertEquals(n, File(dir, n).readText())
        }
        // an invalid-UTF-8 byte name (0xFF) round-trips through RemoteEntry.path
        val odd = SftpPaths.join(d, "bad\uDCFFname")
        fs.upload(ByteArrayInputStream("odd".toByteArray()), 3, odd, ConflictPolicy.FAIL)
        assertTrue(sh("ls -b '$d'").contains("bad\\377name"))
        val e = fs.list(d).first { it.rawName != null }
        assertEquals("bad\uFFFDname", e.name)
        assertArrayEquals(byteArrayOf('b'.code.toByte(), 'a'.code.toByte(), 'd'.code.toByte(), 0xFF.toByte(), 'n'.code.toByte(),
            'a'.code.toByte(), 'm'.code.toByte(), 'e'.code.toByte()), e.rawName)
        assertEquals(3L, fs.stat(e.path).size)
        val out = ByteArrayOutputStream(); fs.download(e.path, out); assertEquals("odd", out.toString("UTF-8"))
        fs.remove(e.path)
        assertFalse(sh("ls -b '$d'").contains("\\377"))
        // ".." inside paths is the server's business (realpath), and a dir named ".x" is fine
        File(dir, "p/q").mkdirs()
        assertEquals(1, fs.list("$d/p/q/../").size)
        assertFalse(SftpPaths.isSafeEntryName("a/b")); assertFalse(SftpPaths.isSafeEntryName("..")); assertTrue(SftpPaths.isSafeEntryName("..a"))
    }

    @Test fun uploadNewAndPolicies() {
        val r = fs.upload(ByteArrayInputStream("one".toByteArray()), 3, "$d/n.conf", ConflictPolicy.FAIL)
        assertEquals("$d/n.conf", r.finalPath); assertEquals(3L, r.bytes); assertFalse(r.skipped)
        assertEquals("one", File(dir, "n.conf").readText())
        val umask = sh("umask").trim().toInt(8)
        assertEquals(oct("644") and umask.inv(), modeOf(File(dir, "n.conf")))
        expect(FsError.ALREADY_EXISTS) { fs.upload(ByteArrayInputStream("two".toByteArray()), 3, "$d/n.conf", ConflictPolicy.FAIL) }
        val s = fs.upload(ByteArrayInputStream("two".toByteArray()), 3, "$d/n.conf", ConflictPolicy.SKIP)
        assertTrue(s.skipped); assertNull(s.finalPath); assertEquals("one", File(dir, "n.conf").readText())
        val k1 = fs.upload(ByteArrayInputStream("k1".toByteArray()), 2, "$d/n.conf", ConflictPolicy.KEEP_BOTH)
        assertEquals("$d/n (1).conf", k1.finalPath)
        val k2 = fs.upload(ByteArrayInputStream("k2".toByteArray()), 2, "$d/n.conf", ConflictPolicy.KEEP_BOTH)
        assertEquals("$d/n (2).conf", k2.finalPath)
        assertEquals("k2", File(dir, "n (2).conf").readText())
        val dotenv = fs.upload(ByteArrayInputStream("e".toByteArray()), 1, "$d/.env", ConflictPolicy.FAIL)
        val dk = fs.upload(ByteArrayInputStream("e2".toByteArray()), 2, "$d/.env", ConflictPolicy.KEEP_BOTH)
        assertEquals("$d/.env", dotenv.finalPath); assertEquals("$d/.env (1)", dk.finalPath)
        assertEquals(0, leftovers())
    }

    @Test fun uploadReplaceKeepsModeAndOwner() {
        write("app.conf", "old")
        sh("chmod 640 '$d/app.conf'")
        val before = fs.stat("$d/app.conf")
        val r = fs.upload(ByteArrayInputStream("new contents".toByteArray()), 12, "$d/app.conf", ConflictPolicy.REPLACE)
        assertEquals("$d/app.conf", r.finalPath)
        assertEquals("new contents", File(dir, "app.conf").readText())
        assertEquals(oct("640"), modeOf(File(dir, "app.conf")))
        val after = fs.stat("$d/app.conf")
        assertEquals(before.uid, after.uid); assertEquals(before.gid, after.gid)
        // a 600 secret stays 600 (the temp is created 600 too)
        write(".env", "A=1"); sh("chmod 600 '$d/.env'")
        fs.upload(ByteArrayInputStream("A=2".toByteArray()), 3, "$d/.env", ConflictPolicy.REPLACE)
        assertEquals(oct("600"), modeOf(File(dir, ".env"))); assertEquals("A=2", File(dir, ".env").readText())
        // replacing a folder with a file is refused
        File(dir, "adir").mkdirs()
        expect(FsError.IS_A_DIRECTORY) { fs.upload(ByteArrayInputStream("x".toByteArray()), 1, "$d/adir", ConflictPolicy.REPLACE) }
        assertEquals(0, leftovers())
    }

    @Test fun uploadThroughSymlinkKeepsLink() {
        File(dir, "sites-available").mkdirs(); File(dir, "sites-enabled").mkdirs()
        write("sites-available/app", "v1"); sh("chmod 644 '$d/sites-available/app'")
        sh("ln -s ../sites-available/app '$d/sites-enabled/app'")
        val r = fs.upload(ByteArrayInputStream("v2".toByteArray()), 2, "$d/sites-enabled/app", ConflictPolicy.REPLACE)
        assertEquals("${dir.canonicalPath}/sites-available/app", r.finalPath)
        assertEquals("../sites-available/app", fs.readlink("$d/sites-enabled/app"))
        assertEquals("v2", File(dir, "sites-available/app").readText())
        assertEquals(0, leftovers())
    }

    @Test fun uploadWithoutPosixRenameFallback() {
        val fs2 = client(dir, SftpOptions(disabledExtensions = setOf("posix-rename@openssh.com", "fsync@openssh.com")))
        try {
            write("c.conf", "old"); sh("chmod 604 '$d/c.conf'")
            fs2.upload(ByteArrayInputStream("new".toByteArray()), 3, "$d/c.conf", ConflictPolicy.REPLACE)
            assertEquals("new", File(dir, "c.conf").readText()); assertEquals(oct("604"), modeOf(File(dir, "c.conf")))
            assertEquals(listOf("c.conf"), dir.list()!!.toList())
        } finally { fs2.close() }
    }

    @Test fun uploadCancelLeavesNoTemp() {
        write("big.bin", "original")
        val c = FsCancel()
        expect(FsError.CANCELLED) {
            fs.upload(PrngStream(64L shl 20), 64L shl 20, "$d/big.bin", ConflictPolicy.REPLACE, { done, _ -> if (done > (4L shl 20)) c.cancel() }, c)
        }
        assertEquals("original", File(dir, "big.bin").readText())
        Thread.sleep(200)
        assertEquals(0, leftovers())
        // and for a new file
        val c2 = FsCancel()
        expect(FsError.CANCELLED) {
            fs.upload(PrngStream(64L shl 20), -1, "$d/new.bin", ConflictPolicy.FAIL, { done, _ -> if (done > (2L shl 20)) c2.cancel() }, c2)
        }
        assertFalse(File(dir, "new.bin").exists())
        assertEquals(0, leftovers())
        assertTrue(fs.isOpen) // the client stays usable
        assertEquals(1, fs.list(d).size)
    }

    @Test fun uploadPermissionDenied() {
        File(dir, "ro").mkdirs(); sh("chmod 555 '$d/ro'")
        expect(FsError.PERMISSION_DENIED) { fs.upload(ByteArrayInputStream("x".toByteArray()), 1, "$d/ro/f", ConflictPolicy.FAIL) }
        assertEquals(0, leftovers())
        sh("chmod 755 '$d/ro'")
    }

    @Test fun downloadOffsetsOpenReadAndCancel() {
        val f = File(dir, "data.bin")
        PrngStream(3_000_001).use { s -> f.outputStream().use { s.copyTo(it) } }
        val want = sha256(f)
        val all = HashSink()
        val ticks = ArrayList<Long>()
        assertEquals(3_000_001L, fs.download("$d/data.bin", all, 0, { d0, t -> ticks.add(d0); assertEquals(3_000_001L, t) }))
        assertEquals(want, all.hex())
        assertEquals(3_000_001L, ticks.last())
        // resume: bytes 0..1_234_567 from a local file, rest via download(offset)
        val part = ByteArrayOutputStream()
        f.inputStream().use { s -> val b = ByteArray(1_234_567); var n = 0; while (n < b.size) n += s.read(b, n, b.size - n); part.write(b) }
        assertEquals(3_000_001L - 1_234_567, fs.download("$d/data.bin", part, 1_234_567))
        assertEquals(want, sha256(ByteArrayInputStream(part.toByteArray())))
        // openRead with small reads + an offset
        fs.openRead("$d/data.bin", 2_999_990).use { s ->
            val b = ByteArray(11); var n = 0
            while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }
            assertEquals(11, n)
            assertEquals(-1, s.read()); assertEquals(-1, s.read(b, 0, 4)); assertEquals(0, s.read(b, 0, 0))
            val raw = f.readBytes(); for (i in 0 until 11) assertEquals(raw[2_999_990 + i], b[i])
        }
        fs.openRead("$d/data.bin").use { assertEquals(want, sha256(it)) }
        // empty file, directory, missing
        write("empty", "")
        val e = HashSink(); assertEquals(0L, fs.download("$d/empty", e)); assertEquals(0L, e.count)
        expect(FsError.IS_A_DIRECTORY) { fs.download(d, HashSink()) }
        expect(FsError.NO_SUCH_FILE) { fs.download("$d/none", HashSink()) }
        write("secret", "s"); sh("chmod 000 '$d/secret'")
        expect(FsError.PERMISSION_DENIED) { fs.download("$d/secret", HashSink()) }
        // cancel
        val c = FsCancel()
        expect(FsError.CANCELLED) { fs.download("$d/data.bin", HashSink(), 0, { d0, _ -> if (d0 > 500_000) c.cancel() }, c) }
        assertTrue(fs.isOpen)
        assertEquals(want, HashSink().also { fs.download("$d/data.bin", it) }.hex())
    }

    @Test fun shortReadsKeepOrder() {
        // ask for 512 KiB per READ while OpenSSH caps replies at ~255 KiB: every READ comes back short
        val fs2 = client(dir, SftpOptions(readChunk = 512 * 1024, readDepth = 8, respectServerLimits = false))
        try {
            val f = File(dir, "s.bin"); PrngStream(5_000_000, 7).use { s -> f.outputStream().use { s.copyTo(it) } }
            val h = HashSink()
            val before = fs2.requestsSent
            fs2.download("$d/s.bin", h)
            assertEquals(sha256(f), h.hex())
            val reqs = fs2.requestsSent - before
            Metrics.num("unit.shortread_requests_5MB_512K", reqs)
            assertTrue("short reads re-requested ($reqs requests for 10 chunks)", reqs > 12)
        } finally { fs2.close() }
    }

    @Test fun copyFilesDirsAndPolicies() {
        write("src/a.conf", "A"); write("src/sub/b", "B"); sh("chmod 640 '$d/src/a.conf' && ln -s a.conf '$d/src/link'")
        val r = fs.copy("$d/src/a.conf", "$d/a-copy.conf", ConflictPolicy.FAIL)
        assertEquals("$d/a-copy.conf", r.finalPath); assertEquals(1L, r.bytes)
        assertEquals("A", File(dir, "a-copy.conf").readText()); assertEquals(oct("640") and sh("umask").trim().toInt(8).inv(), modeOf(File(dir, "a-copy.conf")))
        expect(FsError.ALREADY_EXISTS) { fs.copy("$d/src/a.conf", "$d/a-copy.conf", ConflictPolicy.FAIL) }
        assertEquals("$d/a-copy (1).conf", fs.copy("$d/src/a.conf", "$d/a-copy.conf", ConflictPolicy.KEEP_BOTH).finalPath)
        assertTrue(fs.copy("$d/src/a.conf", "$d/a-copy.conf", ConflictPolicy.SKIP).skipped)
        val d2 = fs.copy("$d/src", "$d/dst", ConflictPolicy.FAIL)
        assertEquals("$d/dst", d2.finalPath)
        assertEquals("B", File(dir, "dst/sub/b").readText())
        assertEquals("a.conf", fs.readlink("$d/dst/link"))
        expect(FsError.FAILURE) { fs.copy("$d/src", "$d/src/inner", ConflictPolicy.FAIL) }
        assertEquals("$d/dst (1)", fs.copy("$d/src", "$d/dst", ConflictPolicy.KEEP_BOTH).finalPath)
        // streamed fallback (no copy-data) gives the same bytes
        val fs2 = client(dir, SftpOptions(disabledExtensions = setOf("copy-data")))
        try {
            PrngStream(2_000_000, 3).use { s -> File(dir, "big").outputStream().use { s.copyTo(it) } }
            fs2.copy("$d/big", "$d/big2", ConflictPolicy.FAIL)
            assertEquals(sha256(File(dir, "big")), sha256(File(dir, "big2")))
        } finally { fs2.close() }
        assertEquals(0, leftovers())
    }

    /**
     * fix10-core, security-0.2 SHOULD-2-03: a merged copy (Replace onto an existing folder) replaces links it finds in
     * the destination, never writes through them. Only a top-level Replace of one file follows a link.
     */
    @Test fun mergedCopyNeverWritesThroughDestinationLinks() {
        val outside = freshDir("outside-" + System.nanoTime())
        try {
            File(outside, "secret.txt").writeText("keep"); File(outside, "sub").mkdirs()
            val o = outside.absolutePath
            sh("mkdir -p '$d/src/app/sub' '$d/dst/app' && echo -n new > '$d/src/app/config' && echo -n x > '$d/src/app/sub/x' && " +
                "echo -n dd > '$d/src/app/dangling' && chmod 640 '$d/src/app/dangling' && echo -n t > '$d/src/top.conf' && " +
                "ln -s '$o/secret.txt' '$d/dst/app/config' && ln -s '$o/sub' '$d/dst/app/sub' && ln -s gone '$d/dst/app/dangling' && " +
                "echo -n real > '$d/dst/real.conf' && ln -s real.conf '$d/dst/link-top'")
            val r = fs.copy("$d/src/app", "$d/dst/app", ConflictPolicy.REPLACE)
            assertEquals("$d/dst/app", r.finalPath)
            // nothing outside the destination tree changed
            assertEquals("keep", File(outside, "secret.txt").readText())
            assertEquals(0, File(outside, "sub").list()!!.size)
            // the links were replaced by what was copied
            assertEquals(EntryType.FILE, fs.lstat("$d/dst/app/config").type); assertEquals("new", File(dir, "dst/app/config").readText())
            assertEquals(EntryType.DIRECTORY, fs.lstat("$d/dst/app/sub").type); assertEquals("x", File(dir, "dst/app/sub/x").readText())
            assertEquals(EntryType.FILE, fs.lstat("$d/dst/app/dangling").type); assertEquals("dd", File(dir, "dst/app/dangling").readText())
            // a replaced (dangling) link never lends its 0777 mode to the new file
            assertEquals(oct("640") and sh("umask").trim().toInt(8).inv(), modeOf(File(dir, "dst/app/dangling")))
            // top-level Replace of a single file still follows the link and keeps it (like an editor save)
            fs.copy("$d/src/top.conf", "$d/dst/link-top", ConflictPolicy.REPLACE)
            assertEquals("real.conf", fs.readlink("$d/dst/link-top")); assertEquals("t", File(dir, "dst/real.conf").readText())
            // a top-level folder copy onto a link to a folder still refuses (unchanged)
            sh("ln -s '$o' '$d/dst/linkdir'")
            expect(FsError.NOT_A_DIRECTORY) { fs.copy("$d/src/app", "$d/dst/linkdir", ConflictPolicy.REPLACE) }
            assertEquals(0, leftovers()); assertEquals(0, leftovers(o))
            Metrics.num("unit.merge_links_replaced", 3)
        } finally { sh("rm -rf '${outside.absolutePath}'") }
    }

    /** fix10-core, security-0.2 SHOULD-2-05: rename(overwrite) without posix-rename never deletes an existing folder. */
    @Test fun renameOverwriteNeverReplacesAFolder() {
        val outside = freshDir("outside-" + System.nanoTime())
        val fs2 = client(dir, SftpOptions(disabledExtensions = setOf("posix-rename@openssh.com")))
        try {
            File(outside, "keep.txt").writeText("keep")
            write("a", "A"); write("dst/inner/f", "F"); write("sdir/s", "S")
            val e1 = expect(FsError.ALREADY_EXISTS) { fs2.rename("$d/a", "$d/dst", overwrite = true) }
            assertTrue(e1.message!!, e1.message!!.contains("folder"))
            expect(FsError.ALREADY_EXISTS) { fs2.rename("$d/sdir", "$d/dst", overwrite = true) }
            assertEquals("F", File(dir, "dst/inner/f").readText()); assertEquals("A", File(dir, "a").readText())
            assertEquals("S", File(dir, "sdir/s").readText())
            // a link target is replaced as a link (REMOVE of the aside), its target untouched
            sh("ln -s '${outside.absolutePath}/keep.txt' '$d/lnk'")
            fs2.rename("$d/a", "$d/lnk", overwrite = true)
            assertEquals(EntryType.FILE, fs2.lstat("$d/lnk").type); assertEquals("A", File(dir, "lnk").readText())
            assertEquals("keep", File(outside, "keep.txt").readText())
            assertEquals(0, leftovers()); assertEquals(listOf("dst", "lnk", "sdir"), dir.list()!!.sorted())
            // with posix-rename, rename(2) itself refuses a non-empty folder
            write("b", "B")
            try { fs.rename("$d/b", "$d/dst", overwrite = true); fail("posix-rename replaced a folder") } catch (e: FsException) { }
            assertEquals("F", File(dir, "dst/inner/f").readText())
        } finally { fs2.close(); sh("rm -rf '${outside.absolutePath}'") }
    }

    /** NIT-2-04: a folder swapped for a link between READDIR and its OPENDIR is removed as a link, never descended. */
    @Test fun removeTreeRechecksBeforeDescending() {
        val outside = freshDir("outside-" + System.nanoTime())
        val parked = freshDir("parked-" + System.nanoTime())
        try {
            File(outside, "keep.txt").writeText("keep")
            sh("mkdir -p '$d/t/a/deep' && touch '$d/t/1' '$d/t/a/2' '$d/t/a/deep/3'")
            var swapped = false
            fs.removeTree("$d/t", { _, _ ->
                if (!swapped) { // first tick = t/1 removed; t/a is listed as a folder but not opened yet
                    swapped = true
                    sh("mv '$d/t/a' '${parked.absolutePath}/a' && ln -s '${outside.absolutePath}' '$d/t/a'")
                }
            })
            assertTrue(swapped)
            assertFalse(File(dir, "t").exists())
            assertEquals("keep", File(outside, "keep.txt").readText())
            assertTrue(File(parked, "a/deep/3").exists())
        } finally { sh("rm -rf '${outside.absolutePath}' '${parked.absolutePath}'") }
    }

    /** NIT-2-03: temp names stay ≤ 255 bytes, so a 240-byte name can still be uploaded and replaced. */
    @Test fun longNamesUploadAndReplace() {
        val n240 = "n".repeat(236) + ".cfg"
        val cjk = "設".repeat(80) + ".txt" // 244 bytes
        for (name in listOf(n240, cjk)) {
            val r1 = fs.upload(ByteArrayInputStream("1".toByteArray()), 1, "$d/$name", ConflictPolicy.FAIL)
            assertEquals("$d/$name", r1.finalPath)
            fs.upload(ByteArrayInputStream("22".toByteArray()), 2, "$d/$name", ConflictPolicy.REPLACE)
            assertEquals("22", File(dir, name).readText())
            fs.copy("$d/$name", "$d/$name", ConflictPolicy.KEEP_BOTH).let { assertNotNull(it.finalPath) }
        }
        val fs2 = client(dir, SftpOptions(disabledExtensions = setOf("posix-rename@openssh.com")))
        try {
            fs2.upload(ByteArrayInputStream("333".toByteArray()), 3, "$d/$n240", ConflictPolicy.REPLACE) // aside name too
            assertEquals("333", File(dir, n240).readText())
        } finally { fs2.close() }
        assertEquals(0, leftovers())
    }

    @Test fun freeSpaceAndIdNames() {
        val fsz = fs.freeSpace(d)
        assertNotNull(fsz)
        assertTrue(fsz!!.first > 0 && fsz.second >= fsz.first)
        Metrics.num("unit.statvfs_free_gib", fsz.first shr 30)
        val st = fs.stat(d)
        val names = fs.idNames(listOf(st.uid), listOf(st.gid))
        if (names != null) assertEquals(sh("id -un").trim(), names.first[0])
    }

    @Test fun closeFailsPendingAndFiresListener() {
        val got = AtomicReference<Any?>("unset")
        fs.setOnClosed { got.set(it) }
        fs.close()
        assertNull(got.get())
        assertFalse(fs.isOpen)
        expect(FsError.CONNECTION_LOST) { fs.stat(d) }
        fs.close() // idempotent
    }

    @Test fun serverExitIsConnectionLost() {
        val ch = serverChannel(dir)
        val c = SftpClient.start(ch)
        val got = AtomicReference<Any?>("unset")
        c.setOnClosed { got.set(it) }
        ch.proc.destroy()
        val end = System.currentTimeMillis() + 5000
        while (c.isOpen && System.currentTimeMillis() < end) Thread.sleep(10)
        assertFalse(c.isOpen)
        assertEquals(FsError.CONNECTION_LOST, got.get())
        expect(FsError.CONNECTION_LOST) { c.list(d) }
    }

    @Test fun notSftpGivesProtocolError() {
        val ch = ProcessRawChannel(listOf("sh", "-c", "echo 'Welcome to the box!'; cat >/dev/null"))
        val e = expect(FsError.PROTOCOL) { SftpClient.start(ch, options = SftpOptions(handshakeTimeoutMs = 5000)) }
        assertTrue(e.message!!, e.message!!.contains("didn't answer with SFTP"))
        val ch2 = ProcessRawChannel(listOf("sh", "-c", "echo boom >&2; exit 3"))
        val e2 = expect(FsError.CONNECTION_LOST) { SftpClient.start(ch2) }
        assertTrue(e2.message!!, e2.message!!.contains("boom"))
        val ch3 = ProcessRawChannel(listOf("sh", "-c", "sleep 30"))
        val t0 = System.currentTimeMillis()
        expect(FsError.PROTOCOL) { SftpClient.start(ch3, options = SftpOptions(handshakeTimeoutMs = 800)) }
        assertTrue(System.currentTimeMillis() - t0 < 5000)
    }

    // ------------------------------------------------------------------ secfix03 (sec-0.3 MUST-1 / SHOULD-2)

    @Test fun createExclusiveRefusesEveryExistingName() {
        val outside = freshDir("outside-" + System.nanoTime())
        try {
            File(outside, "decoy.txt").writeText("DECOY")
            val e = fs.createExclusive("$d/new.tmp", "hello".toByteArray(), 0x180)
            assertEquals(5L, e.size); assertEquals(EntryType.FILE, e.type); assertEquals(0x180, e.permissions and 0xFFF)
            assertEquals("hello", File(dir, "new.tmp").readText()); assertEquals(oct("600"), modeOf(File(dir, "new.tmp")))
            assertEquals(e.mtimeSec, fs.lstat("$d/new.tmp").mtimeSec); assertEquals(e.uid, fs.lstat("$d/new.tmp").uid)
            sh("ln -s '${outside.absolutePath}/decoy.txt' '$d/l1' && ln -s gone-nowhere '$d/l2' && ln -s /dev/null '$d/l3' && mkdir '$d/sub'")
            var refused = 0
            for (n in listOf("new.tmp", "l1", "l2", "l3", "sub")) { expect(FsError.ALREADY_EXISTS) { fs.createExclusive("$d/$n", "X".toByteArray()) }; refused++ }
            assertEquals("DECOY", File(outside, "decoy.txt").readText()); assertFalse(File(dir, "gone-nowhere").exists())
            assertEquals("hello", File(dir, "new.tmp").readText())
            assertEquals("links untouched", "gone-nowhere", sh("readlink '$d/l2'").trim())
            expect(FsError.NO_SUCH_FILE) { fs.createExclusive("$d/nodir/x", "X".toByteArray()) }
            // the mode is set on the handle (umask-proof), and a bigger payload goes through the same handle
            fs.createExclusive("$d/w.tmp", ByteArray(0), 0x1A4); assertEquals(oct("644"), modeOf(File(dir, "w.tmp")))
            val big = ByteArray(300_000) { (it % 251).toByte() }
            val be = fs.createExclusive("$d/big.tmp", big)
            assertArrayEquals(big, File(dir, "big.tmp").readBytes()); assertEquals(300_000L, be.size); assertEquals(oct("600"), modeOf(File(dir, "big.tmp")))
            assertEquals(0, leftovers())
            Metrics.num("unit.create_exclusive_refused", refused)
        } finally { sh("rm -rf '${outside.absolutePath}'") }
    }

    @Test fun uploadNoFollowRefusesLinksNeverWritesThrough() {
        val outside = freshDir("outside-" + System.nanoTime())
        try {
            File(outside, "decoy.txt").writeText("DECOY")
            write("plain.conf", "old"); sh("chmod 640 '$d/plain.conf'")
            val r = fs.uploadNoFollow(ByteArrayInputStream("new!".toByteArray()), 4, "$d/plain.conf", ConflictPolicy.REPLACE)
            assertEquals("$d/plain.conf", r.finalPath); assertEquals("new!", File(dir, "plain.conf").readText()); assertEquals(oct("640"), modeOf(File(dir, "plain.conf")))
            fs.uploadNoFollow(ByteArrayInputStream("fresh".toByteArray()), 5, "$d/fresh.conf", ConflictPolicy.REPLACE)
            assertEquals("fresh", File(dir, "fresh.conf").readText())
            sh("ln -s '${outside.absolutePath}/decoy.txt' '$d/link.conf' && ln -s /dev/null '$d/null.conf'")
            for (n in listOf("link.conf", "null.conf")) {
                val x = expect(FsError.FAILURE) { fs.uploadNoFollow(ByteArrayInputStream("EVIL".toByteArray()), 4, "$d/$n", ConflictPolicy.REPLACE) }
                assertTrue(x.message, x.message!!.contains("symbolic link"))
                assertEquals("still a link", "l", sh("stat -c %A '$d/$n'").trim().take(1))
            }
            assertEquals("DECOY", File(outside, "decoy.txt").readText())
            // the plain upload keeps the old "REPLACE through a link writes the target, keeps the link" behaviour (sites-enabled)
            fs.upload(ByteArrayInputStream("via".toByteArray()), 3, "$d/link.conf", ConflictPolicy.REPLACE)
            assertEquals("via", File(outside, "decoy.txt").readText()); assertEquals("l", sh("stat -c %A '$d/link.conf'").trim().take(1))
            assertEquals(0, leftovers()); assertEquals(0, leftovers(outside.absolutePath))
        } finally { sh("rm -rf '${outside.absolutePath}'") }
    }
}
