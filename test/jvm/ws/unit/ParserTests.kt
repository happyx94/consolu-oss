package com.lulabs.consolu.wstest.unit

import com.lulabs.consolu.core.ws.ContainersState
import com.lulabs.consolu.core.ws.CpuTicks
import com.lulabs.consolu.core.ws.FindCommands
import com.lulabs.consolu.core.ws.FindParser
import com.lulabs.consolu.core.ws.FindQuery
import com.lulabs.consolu.core.ws.FindResult
import com.lulabs.consolu.core.ws.GitArea
import com.lulabs.consolu.core.ws.GitCommands
import com.lulabs.consolu.core.ws.GitParser
import com.lulabs.consolu.core.ws.GitProbe
import com.lulabs.consolu.core.ws.GitRelTime
import com.lulabs.consolu.core.ws.GlanceParser
import com.lulabs.consolu.core.ws.GlanceText
import com.lulabs.consolu.core.ws.LogCommands
import com.lulabs.consolu.core.ws.LogFilter
import com.lulabs.consolu.core.ws.LogLevel
import com.lulabs.consolu.core.ws.LogLevels
import com.lulabs.consolu.core.ws.LogLineSplitter
import com.lulabs.consolu.core.ws.LogMarker
import com.lulabs.consolu.core.ws.LogRing
import com.lulabs.consolu.core.ws.UnitsState
import com.lulabs.consolu.core.ws.WsArgError
import com.lulabs.consolu.core.ws.WsQuote
import com.lulabs.consolu.wstest.Metrics
import com.lulabs.consolu.wstest.WsEnv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Captured outputs under test/fixtures/ws/<variant>/<case>.{out,err,rc,cmd} (written by test/jvm/ws/capture/WsCapture.kt from the
 * REAL builders): "gnu" = a GNU/Linux dev VM (GNU grep/coreutils, git 2.43, rg 14.1), "bed" = the 0.5 test bed (busybox/Alpine, rg 15),
 * "hop" = the bed's hop container (busybox grep, no rg). Strings written inline in a test and marked HAND-WRITTEN were not
 * captured from a real server.
 */
object Fx {
    fun dir(v: String) = File(WsEnv.fixtures, v)
    fun has(v: String, c: String) = File(dir(v), "$c.out").isFile
    fun out(v: String, c: String): ByteArray = File(dir(v), "$c.out").readBytes()
    fun text(v: String, c: String): String = String(out(v, c), Charsets.UTF_8)
    fun err(v: String, c: String): String = File(dir(v), "$c.err").let { if (it.isFile) it.readText() else "" }
    /** null = the capture tool killed it (a follow) or it timed out. */
    fun rc(v: String, c: String): Int? = File(dir(v), "$c.rc").let { if (it.isFile) it.readText().trim().toIntOrNull() else null }
    fun meta(v: String): Map<String, String> = File(dir(v), "meta.txt").let { f ->
        if (!f.isFile) emptyMap() else f.readLines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    }
    fun need(v: String, c: String) = assumeTrue("fixture $v/$c not captured yet", has(v, c))
    fun variants(): List<String> = listOf("gnu", "bed", "hop").filter { File(dir(it), "meta.txt").isFile }
}

class GlanceParserTest {
    @Test fun gnuCapture() {
        Fx.need("gnu", "glance-1")
        val s = GlanceParser.parse(Fx.text("gnu", "glance-1"), Fx.rc("gnu", "glance-1"), 1_000L)
        assertEquals(1532L, s.uptimeSec)
        assertEquals(1.28, s.load1!!, 1e-9); assertEquals(4.99, s.load5!!, 1e-9); assertEquals(5.20, s.load15!!, 1e-9)
        assertEquals(4, s.cores)
        // cpu  246843 1201 90538 228623 27802 0 6202 8520 0 0 → total 609,729, idle+iowait 256,425
        assertEquals(CpuTicks(busy = 353_304, total = 609_729), s.cpuTicks)
        assertEquals(8_124_900L, s.memTotalKiB); assertEquals(1_945_388L, s.memAvailKiB)
        assertEquals(1_048_572L, s.swapTotalKiB); assertEquals(649_360L, s.swapFreeKiB)
        // "/" (overlay, kept because it's root) + /home/user; tmpfs, /run/*, /sys, /dev, overlay /opt/* dropped (neutral layout)
        assertEquals(listOf("/", "/home/user"), s.disks.map { it.mount })
        assertEquals(31, s.disks[1].usePct); assertEquals(157_268_972L, s.disks[1].sizeKiB)
        assertEquals("Ubuntu 24.04.5 LTS", s.os); assertEquals("Linux 7.0.0-44-generic", s.kernel)
        assertEquals(UnitsState.Failed(emptyList(), 0), s.failedUnits)
        assertEquals(ContainersState.NotInstalled, s.containers)
        val line = GlanceText.cardLine(s)
        assertEquals(76, line.memPct); assertEquals(31, line.worstDiskPct); assertEquals(0, line.failed)
        Metrics.num("glance_gnu_bytes", Fx.out("gnu", "glance-1").size)
    }

    @Test fun bedCaptures() {
        for (v in listOf("bed", "hop")) {
            if (!Fx.has(v, "glance-1")) continue
            val s = GlanceParser.parse(Fx.text(v, "glance-1"), Fx.rc(v, "glance-1"), 0)
            assertNotNull("$v uptime", s.uptimeSec); assertNotNull("$v load", s.load1); assertNotNull("$v cores", s.cores)
            assertNotNull("$v mem", s.memTotalKiB); assertTrue("$v disks", s.disks.isNotEmpty() && s.disks[0].mount == "/")
            val keys = s.disks.map { listOf(it.fs, it.sizeKiB, it.usedKiB, it.availKiB) }
            assertEquals("$v: no bind-mount repeats", keys.size, keys.toSet().size)
            assertNotNull("$v os", s.os)
            Metrics.num("glance_${v}_parsed", "os=${s.os} units=${s.failedUnits.javaClass.simpleName} docker=${s.containers.javaClass.simpleName}")
        }
    }

    @Test fun cpuPct() {
        assertNull(GlanceParser.cpuPct(null, CpuTicks(1, 2)))
        assertEquals(50, GlanceParser.cpuPct(CpuTicks(100, 200), CpuTicks(150, 300)))
        assertNull("no time passed", GlanceParser.cpuPct(CpuTicks(100, 200), CpuTicks(100, 200)))
        assertNull("counter reset", GlanceParser.cpuPct(CpuTicks(100, 200), CpuTicks(10, 50)))
        assertEquals(100, GlanceParser.cpuPct(CpuTicks(0, 0), CpuTicks(10, 10)))
    }

    /** HAND-WRITTEN: busybox df layout, Alpine os-release, a kernel without MemAvailable, no systemd, docker states. */
    @Test fun handWrittenVariants() {
        val busy = "@@uptime\n86400.12 1.00\n@@load\n0.00 0.01 0.05 1/90 77\n@@stat\ncpu  10 0 10 80 0 0 0 0 0 0\n@@nproc\n@@na\n" +
            "@@mem\nMemTotal:        1000 kB\nMemFree:          100 kB\nBuffers:           50 kB\nCached:           150 kB\n" +
            "@@disk\nFilesystem           1024-blocks    Used Available Capacity Mounted on\n" +
            "/dev/vda1              20511312  15000000   4446736  78% /\n/dev/vdb1  1000 900 100 90% /data with space\n" +
            "shm                      65536         0     65536   0% /dev/shm\n@@rc 0\n" +
            "@@os\nNAME=\"Alpine Linux\"\nVERSION_ID=3.24.4\n@@kernel\nLinux 6.8.0\n" +
            "@@failed\n@@na\n@@docker\npermission denied while trying to connect to the Docker daemon socket at unix:///var/run/docker.sock: Get \"http://%2Fvar%2Frun%2Fdocker.sock/v1.47/containers/json\": dial unix /var/run/docker.sock: connect: permission denied\n@@rc 1\n@@end\n"
        val s = GlanceParser.parse(busy, 0, 0)
        assertEquals(86400L, s.uptimeSec); assertNull(s.cores)
        assertEquals("MemFree + Buffers + Cached", 300L, s.memAvailKiB)
        assertEquals(listOf("/", "/data with space"), s.disks.map { it.mount })
        assertEquals("Alpine Linux 3.24.4", s.os)
        assertEquals(UnitsState.NotSystemd, s.failedUnits)
        assertEquals(ContainersState.NoPermission, s.containers)

        fun dock(body: String) = GlanceParser.parse("@@docker\n$body@@end\n", 0, 0).containers
        assertEquals(ContainersState.DaemonDown, dock("Cannot connect to the Docker daemon at unix:///var/run/docker.sock. Is the docker daemon running?\n@@rc 1\n"))
        val listed = dock("web\tnginx:1.27\trunning\tUp 3 hours\ndb\tpostgres:16\texited\tExited (0) 2 days ago\nold\tx\t\tCreated\n@@rc 0\n") as ContainersState.Listed
        assertEquals(listOf("web", "db", "old"), listed.items.map { it.name })
        assertEquals(listOf("running", "exited", "created"), listed.items.map { it.state })
        val many = dock((1..60).joinToString("") { "c$it\timg\trunning\tUp\n" } + "@@rc 0\n") as ContainersState.Listed
        assertEquals(50, many.items.size); assertEquals(10, many.more)
        assertTrue(dock("timed out\n@@rc 124\n") is ContainersState.Error)

        fun units(body: String) = GlanceParser.parse("@@failed\n$body@@end\n", 0, 0).failedUnits
        assertEquals(UnitsState.Failed(listOf("nginx.service", "foo.mount"), 0),
            units("● nginx.service loaded failed failed A high performance web server\nfoo.mount loaded failed failed Foo\n@@rc 0\n"))
        assertEquals(UnitsState.NotSystemd, units("System has not been booted with systemd as init system (PID 1). Can't operate.\nFailed to connect to bus: Host is down\n@@rc 1\n"))
        val u = units((1..25).joinToString("") { "u$it.service loaded failed failed x\n" } + "@@rc 0\n") as UnitsState.Failed
        assertEquals(20, u.units.size); assertEquals(5, u.more)
        // a cut answer (no @@end, half a section): whatever arrived, the rest null, never a throw
        val cut = GlanceParser.parse("@@uptime\n12.5 1\n@@load\n0.1", null, 0)
        assertEquals(12L, cut.uptimeSec); assertNull(cut.memTotalKiB); assertTrue(cut.failedUnits is UnitsState.Error)
        // garbage never throws
        GlanceParser.parse("\u0000\u0001@@mem\nMemTotal: x kB\n@@disk\n/ 1 2\n", 0, 0)
    }

    /** HAND-WRITTEN (shape of the bed's real `df -P -k`: a container's bind mounts repeat the root disk's numbers). */
    @Test fun bindMountsCollapse() {
        val df = "@@disk\nFilesystem           1024-blocks    Used Available Capacity Mounted on\n" +
            "overlay               46212176  39764628   6431164  86% /\n" +
            "/dev/sda1             46212176  39764628   6431164  86% /etc/hosts\n" +
            "/dev/sda1             46212176  39764628   6431164  86% /run/secrets/x.pass\n" +
            "/dev/sdb1               1000000    500000    500000  50% /srv/data/sub\n" +
            "/dev/sdb1               1000000    500000    500000  50% /srv/data\n" +
            "/dev/sdc1               1000000    500000    500000  50% /backup\n@@rc 0\n@@end\n"
        val d = GlanceParser.parse(df, 0, 0).disks
        assertEquals("root's binds dropped; sdb1 once (shortest mount); same numbers on another device kept",
            listOf("/", "/backup", "/srv/data"), d.map { it.mount })
        assertEquals("/dev/sdb1", d[2].fs)
    }
}

class FindParserTest {
    private fun root(v: String) = (Fx.meta(v)["fx"] ?: "/fx") + "/find"
    private fun q(v: String, pattern: String = "needle", regex: Boolean = false, case: Boolean? = null, word: Boolean = false,
                  glob: String? = null, hidden: Boolean = false, sub: String = "") =
        FindQuery(root(v) + sub, pattern, regex, case, word, glob, hidden)
    private fun parse(v: String, c: String, q: FindQuery): FindResult = FindParser.parse(Fx.out(v, c), Fx.err(v, c), Fx.rc(v, c), q)

    @Test fun gnuLiteralBothEngines() {
        for (e in listOf("rg", "grep")) {
            val c = "find-$e-literal"; Fx.need("gnu", c)
            val r = parse("gnu", c, q("gnu"))
            val R = root("gnu")
            assertEquals(e, r.engine)
            val by = r.files.associateBy { it.path }
            assertEquals("$e: many.txt per-file cap", 200, by["$R/many.txt"]?.matches?.size)
            val sp = by["$R/sub dir/with space.txt"]!!.matches.single()
            assertEquals(1, sp.line); assertEquals("needle in a space dir", sp.preview); assertEquals(0, sp.matchStart); assertEquals(6, sp.matchEnd)
            val colon = by["$R/a:b/c:1:d.txt"]!!.matches.single()
            assertEquals("needle:colon:line 12:34:", colon.preview)
            val zh = by["$R/中文目錄/檔案.txt"]!!.matches
            assertEquals(listOf(1, 2), zh.map { it.line })
            assertEquals("needle", zh[0].preview.substring(zh[0].matchStart, zh[0].matchEnd))
            val long = by["$R/long.txt"]!!.matches.single()
            assertTrue("$e: preview ≤ 240", long.preview.length <= FindCommands.MAX_PREVIEW)
            if (e == "grep") assertEquals("needle", long.preview.substring(long.matchStart, long.matchEnd))
            else {
                // rg cut the 6,009-char line at 1,000 columns; the match (column 3,002) is past it: no highlight, tail stripped
                assertEquals(0, long.matchStart); assertEquals(0, long.matchEnd); assertFalse(long.preview.contains("[..."))
            }
            assertEquals("$e: bad UTF-8 name skipped", 1, r.skippedPaths)
            assertTrue("$e: no hidden paths", r.files.none { it.path.removePrefix(R).contains("/.") })
            assertFalse(r.capped); assertNull(r.error)
            // smart case: "needle" also finds "Needle upper"
            assertTrue(by["$R/plain.txt"]!!.matches.any { it.line == 3 })
            Metrics.num("find_gnu_${e}_literal", "files=${r.files.size} total=${r.total} skipped=${r.skippedPaths} bytes=${Fx.out("gnu", c).size}")
        }
        val rg = parse("gnu", "find-rg-literal", q("gnu"))
        val emoji = rg.files.single { it.path.endsWith("/emoji.txt") }.matches.single()
        assertEquals("rg byte column 12 → char 9", 9, emoji.matchStart)
    }

    @Test fun gnuFlags() {
        for (e in listOf("rg", "grep")) {
            Fx.need("gnu", "find-$e-case")
            val R = root("gnu")
            val cs = parse("gnu", "find-$e-case", q("gnu", "Needle"))
            assertEquals("$e smart case upper", listOf("$R/plain.txt" to 3), cs.files.flatMap { f -> f.matches.map { f.path to it.line } })
            val hid = parse("gnu", "find-$e-hidden", q("gnu", hidden = true))
            assertTrue("$e hidden on finds .hidden", hid.files.any { it.path == "$R/.hidden/sub/x.txt" })
            assertTrue("$e never .git", hid.files.none { it.path.contains("/.git/") })
            val rw = parse("gnu", "find-$e-regex-word", q("gnu", "need(le)?", regex = true, word = true))
            assertTrue("$e whole word: words.txt has none", rw.files.none { it.path.endsWith("/words.txt") })
            assertTrue(rw.total > 0)
            val gl = parse("gnu", "find-$e-glob", q("gnu", glob = "*.txt", case = true))
            assertTrue("$e glob *.txt", gl.files.all { it.path.endsWith(".txt") })
            assertTrue("$e case-sensitive: no 'Needle upper'", gl.files.none { f -> f.path.endsWith("/plain.txt") && f.matches.any { it.line == 3 } })
            val hr = parse("gnu", "find-$e-hiddenroot", q("gnu", sub = "/.hidden/sub"))
            assertEquals("$e hidden ROOT searched", listOf("$R/.hidden/sub/x.txt"), hr.files.map { it.path })
            val none = parse("gnu", "find-$e-none", q("gnu", "zzz-no-such-text"))
            assertEquals(1, Fx.rc("gnu", "find-$e-none")); assertTrue(none.files.isEmpty()); assertNull(none.error); assertFalse(none.capped)
            val bad = parse("gnu", "find-$e-badroot", q("gnu", sub = "/no-such-dir"))
            assertEquals(2, Fx.rc("gnu", "find-$e-badroot")); assertNotNull(bad.error)
            assertTrue("$e bad root error: ${bad.error}", bad.error!!.contains("No such file") || bad.error!!.contains("can't cd"))
        }
    }

    @Test fun bedCaptures() {
        // replays tools/ws_it.sh's real bed (rg 15.1) and hop (busybox 1.37 grep, no -Z → grep-noz) captures with the IT's queries
        for (v in listOf("bed", "hop")) {
            if (!Fx.has(v, "find-literal")) continue
            val root = (Fx.meta(v)["fx"] ?: "/fx") + "/findme"
            val cases = listOf(
                "find-literal" to FindQuery(root, "NEEDLE", false, true, false, null, false),
                "find-smart" to FindQuery(root, "needle", false, null, false, null, false),
                "find-hidden" to FindQuery(root, "NEEDLE", false, true, false, null, true),
                "find-glob" to FindQuery(root, "NEEDLE", false, true, false, "*.md", false),
                "find-regex-word" to FindQuery(root, "NEED(LE)?", true, true, true, null, false),
                "find-none" to FindQuery(root, "zzz-no-such-text-ws05", false, null, false, null, false),
                "find-badroot" to FindQuery("$root/no-such-dir", "NEEDLE", false, null, false, null, false))
            for ((c, q) in cases) {
                val r = parse(v, c, q)
                assertEquals("$v/$c engine", if (v == "bed") "rg" else "grep", r.engine)
                assertTrue("$v/$c caps", r.total <= FindCommands.MAX_TOTAL && r.files.all { it.matches.size <= 200 })
                for (f in r.files) assertTrue("$v/$c under root: ${f.path}", f.path.startsWith("$root/"))
                for (f in r.files) for (m in f.matches) assertTrue("$v/$c preview ≤ 240", m.preview.length <= 240)
                when (c) {
                    "find-none" -> { assertEquals("$v none", 0, r.total); assertNull("$v none error", r.error) }
                    "find-badroot" -> assertNotNull("$v bad root error", r.error)
                    else -> {
                        assertTrue("$v/$c parsed matches", r.total > 0); assertNull("$v/$c error", r.error)
                        val hiddenSeen = r.files.any { f -> f.path.removePrefix(root).split('/').any { it.startsWith(".") } }
                        if (c == "find-hidden") assertTrue("$v hidden on", r.files.any { it.path.contains("/.hidden/") })
                        else assertTrue("$v/$c no hidden/.git paths", !hiddenSeen)
                        assertTrue("$v/$c never .git", r.files.none { it.path.contains("/.git/") })
                        if (c == "find-glob") assertTrue("$v glob *.md", r.files.all { it.path.endsWith(".md") })
                    }
                }
                Metrics.num("find_${v}_${c}_replay", "engine=${r.engine} files=${r.files.size} total=${r.total} capped=${r.capped} skipped=${r.skippedPaths}")
            }
        }
    }

    /** HAND-WRITTEN: busybox grep without -Z ("grep-noz"), relative "./" paths, a cut stream, the 30 s stop, the 2,000 cap. */
    @Test fun handWritten() {
        val q = FindQuery("/srv/p", "needle", false, null, false, null, false)
        val noz = FindParser.parse("@@engine grep-noz\n./sub/a.txt:3:a needle here\nb.txt:10:needle\n".toByteArray(), "", 0, q)
        assertEquals("grep", noz.engine)
        assertEquals(listOf("/srv/p/sub/a.txt" to 3, "/srv/p/b.txt" to 10), noz.files.flatMap { f -> f.matches.map { f.path to it.line } })
        // HAND-WRITTEN busybox (grep-noz) filters done by the parser: .git always, hidden unless asked, the glob
        val nozOut = ("@@engine grep-noz\n./a.md:1:needle\n./.git/HEAD:1:needle\n./.hidden/h.md:2:needle\n./src/.env:3:needle\n" +
            "./src/b.txt:4:needle\n./.x/.git/c.md:5:needle\n").toByteArray()
        fun nozPaths(glob: String?, hidden: Boolean) = FindParser.parse(nozOut, "", 0,
            FindQuery("/srv/p", "needle", false, null, false, glob, hidden)).files.map { it.path }
        assertEquals(listOf("/srv/p/a.md", "/srv/p/src/b.txt"), nozPaths(null, false))
        assertEquals(listOf("/srv/p/a.md", "/srv/p/.hidden/h.md", "/srv/p/src/.env", "/srv/p/src/b.txt"), nozPaths(null, true))
        assertEquals(listOf("/srv/p/a.md"), nozPaths("*.md", false))
        assertEquals(listOf("/srv/p/a.md", "/srv/p/.hidden/h.md"), nozPaths("*.md", true))
        assertEquals(listOf("/srv/p/src/b.txt"), nozPaths("src/*.txt", false))
        assertEquals(listOf("/srv/p/src/b.txt"), nozPaths("[ab].t?t", false))
        assertEquals(listOf("/srv/p/a.md"), nozPaths("[!b]*", false))
        // the GNU (-Z) output is NOT re-filtered: grep already applied the same excludes server-side
        assertEquals(2, FindParser.parse("@@engine grep\n./.hidden/h\u00001:needle\n./a\u00001:needle\n".toByteArray(), "", 0, q).files.size)
        val z = FindParser.parse("@@engine grep\n./x y.txt\u00001:needle\n".toByteArray(), "", 0, q)
        assertEquals("/srv/p/x y.txt", z.files.single().path)
        val cut = FindParser.parse("@@engine grep\n./a\u00001:needle\n./b\u00002:nee".toByteArray(), "", null, q)
        assertEquals(1, cut.total); assertTrue(cut.capped)
        val stop = FindParser.parse("@@engine rg\n/srv/p/a\u00001:1:needle\n".toByteArray(), "", 124, q)
        assertTrue(stop.capped); assertEquals("Stopped after 30 s", stop.error)
        val sb = StringBuilder("@@engine grep\n")
        for (f in 0 until 15) for (l in 1..150) sb.append("./f$f.txt\u0000$l:needle\n")
        val big = FindParser.parse(sb.toString().toByteArray(), "", 0, q)
        assertEquals(FindCommands.MAX_TOTAL, big.total); assertTrue(big.capped)
        val warn = FindParser.parse("@@engine rg\nrg: ./x: Permission denied (os error 13)\n/srv/p/a\u00001:1:needle\n".toByteArray(),
            "rg: /srv/p/x: Permission denied (os error 13)\n", 2, q)
        assertEquals(1, warn.total); assertTrue(warn.error!!.contains("Permission denied"))
        // whole-word / regex highlight against the line itself
        val ww = FindParser.parse("@@engine grep\n./w\u00001:needles and needle_x and needle!\n".toByteArray(), "", 0,
            FindQuery("/srv/p", "needle", false, null, true, null, false)).files.single().matches.single()
        assertEquals("needles and needle_x and ".length, ww.matchStart)
        FindParser.parse(ByteArray(300) { (it % 7).toByte() }, "", 0, q) // garbage never throws
    }
}

class GitParserTest {
    private fun fx() = Fx.meta("gnu")["fx"] ?: "/fx"

    /**
     * rev 3 §9 R2 name rules, run for real: the status / diff scripts under every sh-like shell on this host, with a stub `git`
     * first on PATH (prints FAKE_KEYS for `config`, "/srv/r" for `rev-parse`, its argv for `status` / `diff`). Asserts: one
     * blanking set per distinct driver (repeats across config scopes collapse), the `@@filters N` count, the name class
     * `^[A-Za-z0-9._-]{1,64}$`, the 16-driver cap, and that a refusal prints UNSAFE_FILTER, exits 3 and never reaches git status.
     */
    @Test fun filterNameRules() {
        val tmp = java.nio.file.Files.createTempDirectory("ws05-fakegit").toFile()
        try {
            val stub = File(tmp, "git")
            stub.writeText("#!/bin/sh\nfor a in \"\$@\"; do case \"\$a\" in\n" +
                "config) printf '%s' \"\$FAKE_KEYS\"; exit 0;;\nrev-parse) printf '/srv/r\\n'; exit 0;;\nlog) exit 0;;\n" +
                "status|diff) for b in \"\$@\"; do printf '[%s]' \"\$b\"; done; printf '\\n'; exit 0;;\nesac; done\nexit 0\n")
            assertTrue(stub.setExecutable(true))
            val shells = listOf("sh", "dash", "bash", "busybox", "ksh", "mksh")
                .mapNotNull { s -> listOf("/bin/$s", "/usr/bin/$s").firstOrNull { File(it).canExecute() } }.distinctBy { File(it).canonicalPath }
            assumeTrue("no sh-like shell", shells.isNotEmpty())
            class R(val rc: Int, val out: String)
            fun run(shell: String, cmd: String, keys: List<String>): R {
                // the builder's `sh -c '<script>'` with its `sh` swapped for the shell under test, parsed by /bin/sh as sshd would
                assertTrue(cmd.startsWith("sh -c "))
                val inner = (if (shell.endsWith("busybox")) "$shell sh" else shell) + cmd.removePrefix("sh")
                val pb = ProcessBuilder("/bin/sh", "-c", inner).redirectErrorStream(true)
                pb.environment()["PATH"] = "${tmp.path}:/usr/bin:/bin"
                pb.environment()["FAKE_KEYS"] = keys.joinToString("") { "$it\n" }
                val p = pb.start(); p.outputStream.close()
                val o = String(p.inputStream.readBytes(), Charsets.UTF_8)
                return R(p.waitFor(), o)
            }
            fun cCount(out: String) = out.substringAfter("@@status\n").split("[-c]").size - 1
            val lfs = listOf("filter.lfs.clean", "filter.lfs.smudge", "filter.lfs.process", "filter.lfs.required")
            val n64 = "a".repeat(64); val n65 = "a".repeat(65)
            val ok = listOf(
                emptyList<String>() to 0,
                lfs to 1,
                (lfs + lfs + listOf("filter.lfs.clean")) to 1,                    // system + global + local repeats
                listOf("filter.my.dotted-name_1.clean", "filter.X9.process") to 2,
                listOf("filter.$n64.clean") to 1,
                (1..16).map { "filter.d$it.clean" } to 16,
                (1..16).flatMap { listOf("filter.d$it.clean", "filter.d$it.smudge") } to 16,
            )
            val bad = listOf(
                listOf("filter.a=b.clean"), listOf("filter.中文.clean"), listOf("filter.a b.clean"), listOf("filter.$n65.clean"),
                listOf("filter..clean"), listOf("filter.a*.clean"), listOf("filter.a?.clean"), listOf("filter.a\$x.clean"),
                listOf("filter.a'b.clean"), listOf("filter.a/b.clean"), lfs + listOf("filter.bad;x.smudge"),
                (1..17).map { "filter.d$it.clean" },
            )
            var cases = 0
            for (sh in shells) {
                val base = cCount(run(sh, GitCommands.status("/srv/r", true).command, emptyList()).out)
                assertTrue("${File(sh).name} W-4 prefix -c count $base", base >= 8)
                for ((keys, n) in ok) for (staged in listOf(false, true)) {
                    val st = run(sh, GitCommands.status("/srv/r", true).command, keys)
                    assertEquals("${File(sh).name} status rc keys=$keys (${st.out.take(200)})", 0, st.rc)
                    assertTrue("${File(sh).name} @@filters $n for $keys: ${st.out.take(200)}", st.out.contains("@@filters $n\n"))
                    val gitLine = st.out.substringAfter("@@status\n")
                    for (d in keys.map { it.substringBeforeLast('.') }.distinct()) for (k in listOf("clean=", "smudge=", "process=", "required=false"))
                        assertEquals("${File(sh).name} '$d.$k' once", 1, gitLine.split("[$d.$k]").size - 1)
                    assertEquals("${File(sh).name} -c count for $n drivers", base + 4 * n, cCount(st.out))
                    // D9: the loop must never touch `d` — git still runs in the asked repo after any number of drivers
                    assertTrue("${File(sh).name} status -C /srv/r after $n drivers: ${gitLine.take(160)}", gitLine.contains("[-C][/srv/r]"))
                    val df = run(sh, GitCommands.diff("/srv/r", "a.txt", staged).command, keys)
                    assertEquals("${File(sh).name} diff rc", 0, df.rc); assertFalse(df.out.contains("@@filters"))
                    assertTrue("${File(sh).name} diff -C /srv/r after $n drivers", df.out.contains("[-C][/srv/r]"))
                    val sp = GitParser.status(st.out.toByteArray(), 0)
                    assertEquals("filtersOff for $keys", n > 0, sp.filtersOff)
                    cases += 2
                }
                for (keys in bad) for (c in listOf(GitCommands.status("/srv/r", true), GitCommands.diff("/srv/r", "a.txt", false))) {
                    val r = run(sh, c.command, keys)
                    assertEquals("${File(sh).name} refuses $keys (${r.out.take(200)})", 3, r.rc)
                    assertTrue("${File(sh).name} says why", r.out.contains(GitCommands.UNSAFE_FILTER))
                    assertFalse("${File(sh).name} never reaches git ${c.display} for $keys", r.out.contains("[status]") || r.out.contains("[diff]"))
                    cases++
                }
            }
            // D9, static: every git script assigns `d` exactly once per dir (setDir) and no other `d=` (word-start) exists
            val dAssign = Regex("(?<![A-Za-z0-9_.{#%-])d=")
            for ((name, c) in listOf("probe" to GitCommands.probe("/srv/r"), "status" to GitCommands.status("/srv/r", true),
                    "status-uno" to GitCommands.status("/srv/r", false), "diff" to GitCommands.diff("/srv/r", "a.txt", false),
                    "diff-staged" to GitCommands.diff("/srv/r", "a.txt", true), "untracked" to GitCommands.untrackedFile("/srv/r", "a.txt"),
                    "log" to GitCommands.log("/srv/r", 20), "show" to GitCommands.show("/srv/r", "abcdef0")))
                assertEquals("D9 one d= in git $name: ${c.command.take(120)}", 1, dAssign.findAll(c.command).count())
            assertEquals("D9 probeMany: one d= per dir", 3, dAssign.findAll(GitCommands.probeMany(listOf("/a", "/b", "/c")).command).count())
            Metrics.num("filter_name_rules", "$cases script runs × ${shells.map { File(it).name }} (ok ${ok.size} key sets, refused ${bad.size})")
        } finally { tmp.deleteRecursively() }
    }

    /** Replays tools/ws_it.sh's real bed (git 2.54.1, Alpine) and hop captures through the parsers, same checks as the IT. */
    @Test fun bedCaptures() {
        if (Fx.has("bed", "git-probe-proj-clean")) {
            val f = Fx.meta("bed")["fx"] ?: "/fx"
            val g = "$f/git"
            val dirs = listOf("$g/proj-clean", "$g/proj-dirty", "$g/proj-ahead", "$g/proj-detached", "$f/not-a-repo", "/srv/ws-other/proj-other")
            val got = dirs.associateWith { d ->
                val c = "git-probe-${d.substringAfterLast('/')}"
                GitParser.probe(Fx.text("bed", c), Fx.err("bed", c), Fx.rc("bed", c), d)
            }
            assertEquals("$g/proj-clean", (got[dirs[0]] as GitProbe.Repo).repo.top)
            val ahead = (got[dirs[2]] as GitProbe.Repo).repo
            assertNotNull(ahead.upstream); assertTrue((ahead.ahead ?: 0) > 0)
            val det = (got[dirs[3]] as GitProbe.Repo).repo
            assertNull(det.branch); assertTrue(det.detachedAt!!.length >= 7)
            assertEquals(GitProbe.NotARepo, got[dirs[4]])
            assertEquals(GitProbe.DubiousOwnership("/srv/ws-other/proj-other", "git config --global --add safe.directory '/srv/ws-other/proj-other'"), got[dirs[5]])
            assertEquals("probeMany = the single probes", got, GitParser.probeMany(Fx.text("bed", "git-probe-many"), dirs))
            val st = GitParser.status(Fx.out("bed", "git-status-dirty"), Fx.rc("bed", "git-status-dirty"))
            val uno = GitParser.status(Fx.out("bed", "git-status-dirty-uno"), Fx.rc("bed", "git-status-dirty-uno"))
            assertEquals("$g/proj-dirty", st.repo?.top)
            assertTrue(st.total > 0 && st.entries.any { it.area == GitArea.UNTRACKED } && uno.entries.none { it.area == GitArea.UNTRACKED })
            assertTrue("a leading-dash path survives", st.entries.any { it.path.startsWith("-") })
            val log = GitParser.log(Fx.text("bed", "git-log"))
            assertEquals("bc6153d53efc79c624e668d6272a386c57b2f588", log.first().hash) // testbed05 manifest HEAD
            assertEquals(log.first().hash, GitParser.show(Fx.text("bed", "git-show")).commit?.hash)
            Metrics.num("git_bed_replay", "status entries=${st.total} (uno ${uno.total}) " +
                GitArea.values().joinToString(" ") { a -> "${a.name.lowercase()}=${st.entries.count { it.area == a }}" } + "; log ${log.size}")
        }
        if (Fx.has("hop", "git-status-dirty")) {
            val st = GitParser.status(Fx.out("hop", "git-status-dirty"), Fx.rc("hop", "git-status-dirty"))
            assertTrue("hop status", st.total > 0)
            assertTrue("hop log", GitParser.log(Fx.text("hop", "git-log")).isNotEmpty())
            Metrics.num("git_hop_replay", "status entries=${st.total}")
        }
    }

    @Test fun gnuProbes() {
        Fx.need("gnu", "git-probe-dirty")
        val dirty = GitParser.probe(Fx.text("gnu", "git-probe-dirty"), "", 0, "${fx()}/repo-dirty") as GitProbe.Repo
        assertTrue(dirty.repo.top.endsWith("/fx/repo-dirty"))
        assertEquals("main", dirty.repo.branch); assertNull(dirty.repo.detachedAt)
        assertEquals("feature", dirty.repo.upstream); assertEquals(1, dirty.repo.ahead); assertEquals(1, dirty.repo.behind)
        assertEquals("main change", dirty.repo.lastSubject)
        assertNotNull(GitParser.relTime(dirty.repo.lastRelTime!!))
        val det = GitParser.probe(Fx.text("gnu", "git-probe-detached"), "", 0, "x") as GitProbe.Repo
        assertNull(det.repo.branch); assertEquals("79f55d5", det.repo.detachedAt); assertNull(det.repo.upstream)
        val unborn = GitParser.probe(Fx.text("gnu", "git-probe-unborn"), "", 0, "x") as GitProbe.Repo
        assertEquals("main", unborn.repo.branch); assertNull(unborn.repo.lastSubject)
        assertEquals(GitProbe.NotARepo, GitParser.probe(Fx.text("gnu", "git-probe-notrepo"), "", 0, "x"))
        val missing = GitParser.probe(Fx.text("gnu", "git-probe-missing"), "", 0, "x")
        assertTrue("missing dir: $missing", missing is GitProbe.Error && missing.text.contains("cannot change to"))
        assertEquals(GitProbe.NoGit, GitParser.probe(Fx.text("gnu", "git-probe-nogit"), "", 0, "x"))
        val dirs = listOf("repo-dirty", "repo-detached", "logs", "repo-unborn", "repo-conflict").map { "${fx()}/$it" }
        val many = GitParser.probeMany(Fx.text("gnu", "git-probe-many"), dirs)
        assertEquals(5, many.size)
        assertEquals(listOf("Repo", "Repo", "NotARepo", "Repo", "Repo"), dirs.map { many[it]!!.javaClass.simpleName })
        assertNull("conflict repo has no upstream (for-each-ref printed a bare TAB)", (many[dirs[4]] as GitProbe.Repo).repo.upstream)
    }

    @Test fun gnuStatus() {
        Fx.need("gnu", "git-status-dirty")
        val s = GitParser.status(Fx.out("gnu", "git-status-dirty"), 0)
        assertNull(GitParser.failure(Fx.out("gnu", "git-status-dirty"), "", 0, "x"))
        val got = s.entries.map { "${it.area}:${it.code}:${it.path}" + (it.origPath?.let { o -> "<$o" } ?: "") }
        assertEquals(listOf("CHANGED:M:a.txt", "CHANGED:D:gone.txt", "STAGED:M:keep.txt", "STAGED:A:keep2.txt", "CHANGED:M:keep2.txt",
            "STAGED:R:new-name.txt<old-name.txt", "CHANGED:M:中文/檔.txt", "UNTRACKED:?:dir with space/u t.txt", "UNTRACKED:?:untracked.txt",
            "UNTRACKED:?:中文/新檔.txt"), got)
        assertEquals(10, s.total)
        val repo = s.repo!!
        assertTrue(repo.top.endsWith("/fx/repo-dirty")); assertEquals("main", repo.branch); assertEquals("feature", repo.upstream)
        assertEquals(1, repo.ahead); assertEquals(1, repo.behind); assertEquals("main change", repo.lastSubject)
        val uno = GitParser.status(Fx.out("gnu", "git-status-dirty-uno"), 0)
        assertEquals(7, uno.total); assertTrue(uno.entries.none { it.area == GitArea.UNTRACKED })
        val cf = GitParser.status(Fx.out("gnu", "git-status-conflict"), 0)
        assertEquals(listOf("CONFLICT:UU:c.txt"), cf.entries.map { "${it.area}:${it.code}:${it.path}" })
        assertEquals(GitProbe.NotARepo, GitParser.failure(Fx.out("gnu", "git-status-notrepo"), "", Fx.rc("gnu", "git-status-notrepo"), "x"))
        Metrics.num("git_gnu_status_bytes", Fx.out("gnu", "git-status-dirty").size)
    }

    @Test fun gnuLogShowDiff() {
        Fx.need("gnu", "git-log")
        val log = GitParser.log(Fx.text("gnu", "git-log"))
        assertEquals(2, log.size)
        assertEquals("d6e2933e011c24b5af6a70a34ffa84e79e4b86fd", log[0].hash); assertEquals("d6e2933", log[0].short)
        assertEquals("Lu Labs Test", log[0].author); assertEquals("main change", log[0].subject); assertEquals("first commit", log[1].subject)
        val show = GitParser.show(Fx.text("gnu", "git-show"))
        assertEquals("main change", show.commit?.subject)
        assertTrue("stat: ${show.stat}", show.stat.trim().startsWith("a.txt | 1 +"))
        assertEquals(listOf("a.txt"), show.files.map { it.path })
        assertTrue(show.files[0].patch.lines().contains("+main"))
        assertTrue(Fx.text("gnu", "git-diff-unstaged").lines().containsAll(listOf("-two", "+TWO")))
        assertTrue(Fx.text("gnu", "git-diff-staged").lines().contains("+staged"))
        assertTrue("core.quotePath=false keeps 中文 readable", Fx.text("gnu", "git-diff-subdir").startsWith("diff --git a/中文/檔.txt b/中文/檔.txt"))
        assertFalse(GitParser.isBinary(Fx.out("gnu", "git-untracked")))
        assertEquals("新\n", Fx.text("gnu", "git-untracked")) // 中文/新檔.txt's content, read with head -c under the repo top
    }

    /** HAND-WRITTEN: dubious ownership, caps, a cut stream, rename+modify, odd log subjects, relative times. */
    @Test fun handWritten() {
        val dub = GitParser.probe("@@err\nfatal: detected dubious ownership in repository at '/srv/ws-other'\nTo add an exception for this directory, call:\n\n\tgit config --global --add safe.directory /srv/ws-other\n@@done\n", "", 0, "/srv/ws-other/sub")
        assertEquals(GitProbe.DubiousOwnership("/srv/ws-other", "git config --global --add safe.directory '/srv/ws-other'"), dub)
        val dubQuote = GitParser.probe("@@err\nfatal: detected dubious ownership in repository at '/srv/it''s'\n@@done\n", "", 0, "/srv/a b")
        assertTrue(dubQuote is GitProbe.DubiousOwnership)
        val sb = StringBuilder("/r\n@@last\n\n@@status\n# branch.oid (initial)\u0000# branch.head main\u0000")
        for (i in 0 until 5_100) sb.append("? f$i\u0000")
        val big = GitParser.status(sb.toString().toByteArray(), 0)
        assertEquals(GitCommands.STATUS_CAP, big.entries.size); assertEquals(5_100, big.total)
        val cut = GitParser.status("/r\n@@last\n\n@@status\n# branch.head main\u0000? a\u0000? b".toByteArray(), null)
        assertEquals(listOf("a"), cut.entries.map { it.path })
        val rm = GitParser.status(("/r\n@@last\n\n@@status\n2 RM N... 100644 100644 100644 aaaa bbbb R90 new name.txt\u0000old name.txt\u0000").toByteArray(), 0)
        assertEquals(listOf("STAGED:R:new name.txt<old name.txt", "CHANGED:M:new name.txt"),
            rm.entries.map { "${it.area}:${it.code}:${it.path}" + (it.origPath?.let { o -> "<$o" } ?: "") })
        val det = GitParser.status("/r\n@@last\nx\u001f1 day ago\n@@status\n# branch.oid 0123456789abcdef0123\u0000# branch.head (detached)\u0000".toByteArray(), 0)
        assertNull(det.repo!!.branch); assertEquals("0123456789ab", det.repo!!.detachedAt)
        val us = GitCommands.US; val rs = GitCommands.RS
        val log = GitParser.log("abcdef0123${us}abcdef0${us}A${us}2 days ago${us}subject with $us inside$rs\nzzz${us}bad$rs")
        assertEquals(1, log.size); assertEquals("subject with $us inside", log[0].subject)
        assertEquals(GitRelTime(9, GitRelTime.Unit.HOUR), GitParser.relTime("9 hours ago"))
        assertEquals(GitRelTime(1, GitRelTime.Unit.SECOND), GitParser.relTime("1 second ago"))
        assertEquals(GitRelTime(2, GitRelTime.Unit.YEAR, 3, GitRelTime.Unit.MONTH), GitParser.relTime("2 years, 3 months ago"))
        assertEquals(GitRelTime(0, GitRelTime.Unit.FUTURE), GitParser.relTime("in the future"))
        assertNull(GitParser.relTime("vor 3 Stunden"))
        assertTrue(GitParser.isBinary(byteArrayOf(1, 2, 0, 3))); assertFalse(GitParser.isBinary(ByteArray(0)))
        assertEquals("gone.txt", GitParser.show("abcdef0${us}abcdef0${us}A${us}now${us}s$rs\n---\n 1 file\n\ndiff --git a/gone.txt b/gone.txt\ndeleted file mode 100644\n--- a/gone.txt\n+++ /dev/null\n@@ -1 +0,0 @@\n-x\n").files.single().path)
        assertTrue(GitParser.failure("@@nogit\n".toByteArray(), "", 0, "x") == GitProbe.NoGit)
        assertTrue(GitParser.failure(ByteArray(0), "", null, "x") is GitProbe.Error)
        // hand-written: git status failing AFTER the marker (the rev-3 `d` bug's shape; also a corrupt index) is an Error, not "clean"
        val after = "/srv/r\n@@filters 1\n@@last\ns${GitCommands.US}now\n@@status\n".toByteArray()
        val f1 = GitParser.failure(after, "fatal: cannot change to 'canary2': No such file or directory\n", 128, "/srv/r")
        assertTrue("status failed after marker → Error: $f1", f1 is GitProbe.Error && f1.text.contains("cannot change to"))
        assertTrue(GitParser.failure(after, "", null, "/srv/r") is GitProbe.Error)
        assertNull(GitParser.failure(after + "# branch.oid abc\u0000# branch.head main\u0000".toByteArray(), "", 141, "/srv/r")) // cut stream
        assertNull(GitParser.failure(after, "", 0, "/srv/r"))
    }
}

class LogsTest {
    private fun split(b: ByteArray, chunk: Int = Int.MAX_VALUE, max: Int = 8192): List<String> {
        val sp = LogLineSplitter(max); val out = ArrayList<String>()
        var i = 0
        while (i < b.size) { val n = minOf(chunk, b.size - i); sp.feed(b, i, n) { out.add(it) }; i += n }
        sp.flush { out.add(it) }
        return out
    }

    /** Replays tools/ws_it.sh's real bed captures: markers + their exit codes, docker/journal/sudo text through the splitter. */
    @Test fun bedCaptures() {
        if (!Fx.has("bed", "log-file-app")) return
        for ((c, mk, rc) in listOf(Triple("log-file-missing", LogMarker.MISSING, 3), Triple("log-file-noread", LogMarker.NO_READ, 4),
                Triple("log-file-isdir", LogMarker.IS_DIR, 5))) {
            assertEquals(c, mk, LogCommands.marker(split(Fx.out("bed", c)).firstOrNull() ?: ""))
            Fx.rc("bed", c)?.let { assertEquals("$c exit", rc, it) }
        }
        assertEquals(LogMarker.NO_SUCH_CONTAINER, split(Fx.out("bed", "log-docker-nosuch")).firstNotNullOfOrNull { LogCommands.errorOf(it) })
        var n = 0
        for (c in listOf("log-file-app", "log-file-sudo", "log-journal-unit", "log-docker-web", "log-docker-exited")) {
            val lines = split(Fx.out("bed", c), chunk = 7)
            assertEquals("$c: same lines in 7-byte chunks", split(Fx.out("bed", c)), lines)
            assertTrue("$c lines", lines.isNotEmpty())
            for (l in lines) assertTrue("$c: no ESC / CR left", l.none { it == '\u001b' || it == '\r' } && l.length <= 8192)
            assertNull("$c: no marker inside log text", lines.firstNotNullOfOrNull { LogCommands.marker(it) })
            n += lines.size
        }
        Metrics.num("log_bed_replay", "$n lines over 5 real follows")
    }

    @Test fun gnuCaptures() {
        Fx.need("gnu", "log-file-app")
        val app = split(Fx.out("gnu", "log-file-app"))
        assertEquals(listOf("2026-11-14 12:00:01 [error] 12#0: upstream timed out", "2026-11-14 12:00:02 [warn] slow", "INFO started", "plain line"), app)
        assertEquals(listOf(LogLevel.ERROR, LogLevel.WARN, LogLevel.INFO, LogLevel.NONE), app.map { LogLevels.of(it) })
        assertEquals(listOf("crlf one", "crlf two", "lone cr", "next"), split(Fx.out("gnu", "log-file-crlf")))
        assertEquals(listOf("red text after", "OK"), split(Fx.out("gnu", "log-file-ansi")))
        assertEquals(listOf("bad \uFFFD\uFFFD utf8 \uFFFD"), split(Fx.out("gnu", "log-file-badutf8")))
        val long = split(Fx.out("gnu", "log-file-longline"))
        assertEquals(2, long.size); assertEquals(8192 + 1, long[0].length); assertTrue(long[0].endsWith("L…")); assertEquals("short", long[1])
        assertEquals(LogMarker.MISSING, LogCommands.marker(split(Fx.out("gnu", "log-file-missing"))[0])); assertEquals(3, Fx.rc("gnu", "log-file-missing"))
        assertEquals(LogMarker.IS_DIR, LogCommands.marker(split(Fx.out("gnu", "log-file-isdir"))[0])); assertEquals(5, Fx.rc("gnu", "log-file-isdir"))
        assertEquals(LogMarker.NO_DOCKER, LogCommands.marker(split(Fx.out("gnu", "log-docker"))[0]))
        assertEquals("Resume (backlog 0) prints nothing old", 0, Fx.out("gnu", "log-file-n0").size)
        assertEquals(4, split(Fx.out("gnu", "log-journal")).size)
        for (c in listOf("app", "crlf", "ansi", "badutf8", "longline")) assertNull("follow killed by the capture tool", Fx.rc("gnu", "log-file-$c"))
    }

    @Test fun chunkBoundaries() {
        val all = "a1\r\nb2 \u001b[1;31mred\u001b[0m 中文 😀\rc3\n\u001b]0;t\u0007d4\nlast".toByteArray()
        val whole = split(all)
        assertEquals(listOf("a1", "b2 red 中文 😀", "c3", "d4", "last"), whole)
        for (n in 1..7) assertEquals("chunk $n", whole, split(all, n))
        // CRLF split across feeds is one break
        val sp = LogLineSplitter(); val out = ArrayList<String>()
        sp.feed("x\r".toByteArray(), 0, 2) { out.add(it) }; sp.feed("\ny\n".toByteArray(), 0, 3) { out.add(it) }
        assertEquals(listOf("x", "y"), out)
        // an escape that never ends is dropped to the line break; C0 controls dropped, TAB kept
        assertEquals(listOf("ok", "t\tx"), split("ok\u001b[${"1;".repeat(80)}\nt\t\u0001x\n".toByteArray()))
        // a cut never splits a surrogate pair
        val cut = split(("ab😀😀").toByteArray(), max = 3)
        assertEquals(listOf("ab…"), cut)
        // overlong / surrogate encodings → U+FFFD
        assertEquals(listOf("\uFFFD\uFFFDx"), split(byteArrayOf(0xC0.toByte(), 0xAF.toByte(), 'x'.code.toByte())))
        assertEquals(listOf("\uFFFD\uFFFD\uFFFDy"), split(byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte(), 'y'.code.toByte())))
    }

    /** sec-0.5 N-3: bidi controls never reach the screen (a server line can't reorder itself); other text, ZWJ emoji intact. */
    @Test fun bidiControlsDropped() {
        val bidi = listOf(0x202A, 0x202B, 0x202C, 0x202D, 0x202E, 0x2066, 0x2067, 0x2068, 0x2069, 0x200E, 0x200F, 0x061C)
        for (cp in bidi) {
            val line = "GET /safe" + String(Character.toChars(cp)) + "txt.exe [warn]\n"
            for (n in listOf(1, 2, 3, 64)) assertEquals("U+%04X chunk $n".format(cp), listOf("GET /safetxt.exe [warn]"), split(line.toByteArray(), n))
        }
        val keep = "\u4e2d\u6587 \u200cx \ud83d\udc68\u200d\ud83d\udc69\u200d\ud83d\udc67 e\u0301\n" // ZWNJ, ZWJ family emoji, combining accent stay
        assertEquals(listOf(keep.trimEnd('\n')), split(keep.toByteArray(), 1))
        Metrics.num("log_bidi_dropped", "${bidi.size} code points × 4 chunk sizes")
    }

    @Test fun markersAndErrors() {
        assertEquals(LogMarker.NO_READ, LogCommands.marker("@@ws noread"))
        assertEquals(LogMarker.NO_JOURNAL, LogCommands.marker("@@ws nojournal\r"))
        assertNull(LogCommands.marker("@@ws missing but more"))
        assertEquals(LogMarker.DOCKER_NO_PERMISSION, LogCommands.errorOf("permission denied while trying to connect to the Docker daemon socket at unix:///var/run/docker.sock"))
        assertEquals(LogMarker.DOCKER_DOWN, LogCommands.errorOf("Cannot connect to the Docker daemon at unix:///var/run/docker.sock. Is the docker daemon running?"))
        assertEquals(LogMarker.NO_SUCH_CONTAINER, LogCommands.errorOf("Error response from daemon: No such container: web"))
        assertEquals(LogMarker.SUDO_NEEDS_PASSWORD, LogCommands.errorOf("sudo: a password is required"))
        assertNull(LogCommands.errorOf("GET /permission denied 403"))
    }

    @Test fun ringCaps() {
        val r = LogRing(maxLines = 3, maxBytes = 1 shl 20)
        for (i in 1..5) r.add("l$i")
        assertEquals(listOf("l3", "l4", "l5"), r.snapshot()); assertEquals(2L, r.dropped); assertEquals(5L, r.added)
        val b = LogRing(maxLines = 100, maxBytes = 10)
        b.add("12345"); b.add("中文") // 6 + 7 bytes > 10 → the oldest goes
        assertEquals(listOf("中文"), b.snapshot()); assertEquals(7L, b.bytesUsed)
        b.add("x".repeat(100)) // one line bigger than the cap is still kept (alone)
        assertEquals(1, b.size)
        b.clear(); assertEquals(0, b.size); assertEquals(0L, b.bytesUsed)
        val d = LogRing()
        val t0 = System.nanoTime()
        for (i in 0 until 50_000) d.add("line $i ".repeat(10))
        assertEquals(10_000, d.size); assertTrue(d.bytesUsed <= 4 shl 20)
        Metrics.num("ring_50k_adds_ms", (System.nanoTime() - t0) / 1_000_000)
    }

    @Test fun levelsAndFilter() {
        assertEquals(LogLevel.ERROR, LogLevels.of("2026-11-14T12:00:00Z ERROR db down"))
        assertEquals(LogLevel.WARN, LogLevels.of("[WARNING] disk"))
        assertEquals(LogLevel.INFO, LogLevels.of("notice: x"))
        assertEquals(LogLevel.DEBUG, LogLevels.of("dbg: y"))
        assertEquals(LogLevel.ERROR, LogLevels.of("Nov 14 nginx[12]: crit something"))
        assertEquals(LogLevel.NONE, LogLevels.of("errors: 0, stderr closed, information_schema ok"))
        assertEquals(LogLevel.NONE, LogLevels.of("x".repeat(200) + " error"))
        assertEquals("first keyword wins", LogLevel.INFO, LogLevels.of("INFO retry after error"))
        assertTrue(LogFilter.matches("Hello World", "world", false, emptySet()))
        assertFalse(LogFilter.matches("Hello World", "world", true, emptySet()))
        assertTrue(LogFilter.matches("a.b*c", ".b*", true, emptySet()))
        assertFalse(LogFilter.matches("INFO ok", "", false, setOf(LogLevel.ERROR)))
        assertTrue(LogFilter.matches("ERROR ok", "ok", false, setOf(LogLevel.ERROR, LogLevel.WARN)))
    }
}

class QuoteTest {
    @Test fun quoting() {
        assertEquals("''", WsQuote.q(""))
        assertEquals("'a'\\''b'", WsQuote.q("a'b"))
        assertEquals("'a'\\\\'b'", WsQuote.q("a\\b"))
        assertEquals("'a'\\!'b'", WsQuote.q("a!b"))
        assertEquals("'中文 😀'", WsQuote.q("中文 😀"))
        for (bad in listOf("a\u0000b", "a\nb", "a\rb")) try { WsQuote.wrap("printf %s $bad"); fail("wrap took a control char") } catch (e: WsArgError) {}
        for (u in WsCorpus.REFUSED) try { WsQuote.checkArg(u, "x"); fail("checkArg took ${u.map { it.code }.take(6)}") } catch (e: WsArgError) {}
        assertEquals("x".repeat(4096), WsQuote.checkArg("x".repeat(4096), "x"))
        assertEquals("sh -c 'echo hi'", WsQuote.wrap("echo hi"))
        assertEquals("sudo -n sh -c 'echo hi'", WsQuote.wrap("echo hi", sudo = true))
    }

    /** The corpus through every shell on this host: `<shell> -c "<wrap(printf …)>"`, i.e. the login shell parses the wrapped
     *  command, then sh runs the script, exactly as sshd does it. Byte-exact arrival is asserted. */
    @Test fun realShellRoundTrip() {
        val shells = listOf("sh", "dash", "bash", "zsh", "busybox", "fish", "ksh", "mksh")
            .mapNotNull { s -> listOf("/bin/$s", "/usr/bin/$s").firstOrNull { File(it).canExecute() } }
        assumeTrue("no shell found", shells.isNotEmpty())
        val items = WsCorpus.ACCEPTED
        val script = "printf '%s\\n' " + items.joinToString(" ") { WsQuote.q(it) }
        val cmd = WsQuote.wrap(script)
        val seen = ArrayList<String>()
        for (sh in shells) {
            val argv = if (sh.endsWith("busybox")) listOf(sh, "sh", "-c", cmd) else listOf(sh, "-c", cmd)
            val p = ProcessBuilder(argv).redirectErrorStream(false).start()
            p.outputStream.close()
            val out = p.inputStream.readBytes(); val err = String(p.errorStream.readBytes())
            val rc = p.waitFor()
            assertEquals("$sh rc (stderr: ${err.take(200)})", 0, rc)
            val got = String(out, Charsets.UTF_8).split('\n').dropLast(1)
            assertEquals("$sh item count", items.size, got.size)
            for (i in items.indices) assertEquals("$sh item $i", items[i], got[i])
            seen.add(File(sh).name)
        }
        Metrics.num("shell_roundtrip", "${items.size} items × ${seen.joinToString("/")} byte-exact (command ${cmd.toByteArray().size} B)")
    }
}
