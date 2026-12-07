package com.lulabs.consolu.ui.files.model

import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.TransferKind
import com.lulabs.consolu.core.sftp.TransferState
import com.lulabs.consolu.core.sftp.TransferStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class NamesTest {
    @Test fun keepBothPatterns() {
        assertEquals("nginx (1).conf", Names.keepBoth("nginx.conf", setOf("nginx.conf")))
        assertEquals("nginx (2).conf", Names.keepBoth("nginx.conf", setOf("nginx.conf", "nginx (1).conf")))
        assertEquals("nginx.conf", Names.keepBoth("nginx.conf", setOf("other")))
        assertEquals(".bashrc (1)", Names.keepBoth(".bashrc", setOf(".bashrc")))
        assertEquals(".env (1).local", Names.keepBoth(".env.local", setOf(".env.local")))
        assertEquals("backup (1).tar.gz", Names.keepBoth("backup.tar.gz", setOf("backup.tar.gz")))
        assertEquals("Makefile (1)", Names.keepBoth("Makefile", setOf("Makefile")))
        // an existing counter counts up instead of stacking "(1) (1)"
        assertEquals("a (4).txt", Names.keepBoth("a (3).txt", setOf("a (3).txt")))
        assertEquals("New folder (1)", Names.keepBoth("New folder", setOf("New folder")))
        assertEquals("x. (1)", Names.keepBoth("x.", setOf("x.")))
    }

    @Test fun splitStemAndExtension() {
        assertEquals("nginx" to ".conf", Names.split("nginx.conf"))
        assertEquals(".bashrc" to "", Names.split(".bashrc"))
        assertEquals("a" to ".tar.gz", Names.split("a.tar.gz"))
        assertEquals("Makefile" to "", Names.split("Makefile"))
        assertEquals(".bashrc" to ".bak", Names.split(".bashrc.bak"))
        assertEquals("file." to "", Names.split("file."))
        assertEquals(0 until 5, Names.stemSelection("nginx.conf", false))
        assertEquals(0 until 7, Names.stemSelection(".bashrc", false))
        assertEquals(0 until 10, Names.stemSelection("sites.conf", true))
    }

    @Test fun validation() {
        assertEquals(Names.Problem.EMPTY, Names.validate(""))
        assertEquals(Names.Problem.SLASH, Names.validate("a/b"))
        assertEquals(Names.Problem.DOT, Names.validate(".."))
        assertEquals(Names.Problem.DOT, Names.validate("."))
        assertEquals(Names.Problem.NUL, Names.validate("a\u0000"))
        assertEquals(Names.Problem.TOO_LONG, Names.validate("檔".repeat(86))) // 258 bytes
        assertNull(Names.validate("檔".repeat(85))) // 255 bytes
        assertEquals(Names.Problem.EXISTS, Names.validate("hosts", setOf("hosts")))
        assertNull(Names.validate("hosts", setOf("hosts"), current = "hosts")) // rename to itself
        assertNull(Names.validate("Hosts", setOf("hosts"))) // POSIX is case-sensitive
        assertEquals(listOf(Names.Problem.TRAILING_SPACE), Names.hints("a.conf "))
        assertEquals(listOf(Names.Problem.LEADING_SPACE), Names.hints(" a"))
    }

    // fix10 NIT-2-01: bidi / zero-width / C1 characters are shown, never acted out.
    @Test fun hiddenCharsAreShownAndCleaned() {
        val spoof = "invoice\u202Efdp.exe"
        assertTrue(Names.hasHidden(spoof))
        assertEquals("invoice\uFFFDfdp.exe", Names.visible(spoof))
        for (c in listOf('\u200B', '\u200E', '\u200F', '\u2066', '\u2069', '\uFEFF', '\u2028', '\u0085', '\u009B', '\u0007', '\u007F'))
            assertTrue("U+%04X".format(c.code), Names.hasHidden("a${c}b"))
        // ZWJ / ZWNJ are real text (emoji sequences, Persian): kept
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67.png"
        assertFalse(Names.hasHidden(family)); assertEquals(family, Names.visible(family))
        assertEquals("nginx.conf", Names.visible("nginx.conf"))
        assertEquals("設定檔.conf", Names.visible("設定檔.conf"))
        assertEquals("invoice_fdp.exe", Names.localFileName(spoof))
        assertEquals("a_b_c", Names.localFileName("a/b\\c"))
        assertEquals("file", Names.localFileName(" .. "))
        assertEquals("_", Names.localFileName("\u202E"))
        assertEquals("x_.txt", Names.localFileName("x\uD800.txt")) // a lone surrogate never reaches the phone's FS
    }

    // fix10 NIT-2-02: ≤ 200 UTF-8 bytes, cut on code points, extension kept.
    @Test fun localFileNameCapsBytesOnCodePoints() {
        val cjk = "設".repeat(120) + ".conf" // 365 bytes
        val c = Names.localFileName(cjk)
        assertTrue(c.toByteArray(Charsets.UTF_8).size <= 200)
        assertTrue(c.endsWith(".conf")); assertTrue(c.contains("…"))
        val emoji = "\uD83D\uDE00".repeat(80) + ".png" // 324 bytes, 4-byte code points
        val e = Names.localFileName(emoji)
        assertTrue(e.toByteArray(Charsets.UTF_8).size <= 200)
        assertTrue(e.endsWith(".png"))
        for (k in e.indices) if (Character.isHighSurrogate(e[k])) assertTrue("no split pair", k + 1 < e.length && Character.isLowSurrogate(e[k + 1]))
        assertFalse(e.contains('\uFFFD'))
        val short = "a".repeat(200)
        assertEquals(short, Names.localFileName(short))
        val long = Names.localFileName("b".repeat(300))
        assertEquals(200, long.toByteArray(Charsets.UTF_8).size); assertTrue(long.startsWith("bbb")); assertTrue(long.endsWith("bbb"))
    }

    // fix10 S7: the conflict dialog names the first five clashes, then "and N more".
    @Test fun clashSummaryFirstFive() {
        val (shown, more) = Names.clashSummary(listOf("a", "b", "c", "d", "e", "f", "g\u202Eh"))
        assertEquals(listOf("a", "b", "c", "d", "e"), shown); assertEquals(2, more)
        val (s2, m2) = Names.clashSummary(listOf("nginx.conf", "x\u202Ey"))
        assertEquals(listOf("nginx.conf", "x\uFFFDy"), s2); assertEquals(0, m2)
    }

    // fix10 SHOULD-2-04: the Share cache stream stops at the cap, wherever the size came from.
    @Test fun cappedStreamStopsAtTheCap() {
        val sink = java.io.ByteArrayOutputStream()
        val cap = CappedOutputStream(sink, 10)
        cap.write(ByteArray(6)); cap.write(1); cap.write(ByteArray(3))
        assertEquals(10L, cap.written); assertFalse(cap.exceeded)
        var threw = false
        try { cap.write(2) } catch (x: CapExceededException) { threw = true; assertEquals(10L, x.limit) }
        assertTrue(threw); assertTrue(cap.exceeded); assertEquals(10, sink.size()) // nothing past the cap
        val resumed = CappedOutputStream(java.io.ByteArrayOutputStream(), 10, already = 8)
        resumed.write(ByteArray(2))
        threw = false
        try { resumed.write(ByteArray(5), 0, 1) } catch (x: java.io.IOException) { threw = true }
        assertTrue("a resumed copy counts the bytes it already has", threw)
        CappedOutputStream(java.io.ByteArrayOutputStream(), 0).write(ByteArray(0)) // empty writes are fine
    }
}

class KindTest {
    private fun k(n: String, p: String = "/srv/$n") = FileKinds.classifyName(n, p)

    @Test fun configFirst() {
        for (n in listOf("nginx.conf", "app.yml", "compose.yaml", "Caddyfile", "sshd_config", ".env", ".env.production",
            "settings.json", "php.ini", "app.service", ".bashrc", "Dockerfile", "nginx.conf.default", "app.yml.example"))
            assertEquals(n, FileKind.CONFIG, k(n))
        assertEquals(FileKind.CONFIG, k("hostname", "/etc/hostname"))
        assertEquals(FileKind.CONFIG, k("90-cloud", "/etc/sudoers.d/90-cloud"))
        assertEquals(FileKind.TEXT, k("notes", "/home/u/notes"))
    }

    @Test fun otherKinds() {
        assertEquals(FileKind.CODE, k("deploy.sh"))
        assertEquals(FileKind.CODE, k("Makefile"))
        assertEquals(FileKind.TEXT, k("README.md"))
        assertEquals(FileKind.TEXT, k("LICENSE"))
        assertEquals(FileKind.LOG, k("error.log"))
        assertEquals(FileKind.LOG, k("access.log.2.gz"))
        for (n in listOf("nginx.conf.bak", "nginx.conf.bak.20261109", "x.old", "default~", "sshd_config.dpkg-dist",
            "my.cnf.orig", "a.swp", "hosts.save")) assertEquals(n, FileKind.BACKUP, k(n))
        assertEquals(FileKind.ARCHIVE, k("site.tar.gz"))
        assertEquals(FileKind.ARCHIVE, k("pkg.deb"))
        assertEquals(FileKind.IMAGE, k("logo.PNG"))
        assertEquals(FileKind.KEY, k("id_ed25519"))
        assertEquals(FileKind.KEY, k("fullchain.pem"))
        assertEquals(FileKind.BINARY, k("libssl.so"))
        assertEquals(FileKind.FOLDER, FileKinds.classify(d("conf.d")))
        assertEquals(FileKind.FOLDER_LINK, FileKinds.classify(l("current", EntryType.DIRECTORY)))
        assertEquals(FileKind.LINK_BROKEN, FileKinds.classify(l("dangling", null)))
        assertEquals(FileKind.CONFIG, FileKinds.classify(l("default.conf", EntryType.FILE)))
    }

    @Test fun tones() {
        assertEquals(Tone.ACCENT, FileKinds.tone(FileKind.FOLDER))
        assertEquals(Tone.INFO, FileKinds.tone(FileKind.CONFIG))
        assertEquals(Tone.INFO, FileKinds.tone(FileKind.CODE))
        assertEquals(Tone.NEUTRAL, FileKinds.tone(FileKind.TEXT))
        assertEquals(Tone.DIM, FileKinds.tone(FileKind.BACKUP))
    }

    @Test fun viewerRules() {
        assertTrue(FileKinds.canView(f("nginx.conf", size = 2_100)))
        assertTrue(FileKinds.canView(f("big.log", size = FileKinds.VIEW_LIMIT)))
        assertFalse(FileKinds.canView(f("big.log", size = FileKinds.VIEW_LIMIT + 1)))
        assertFalse(FileKinds.canView(f("site.tar.gz")))
        assertFalse(FileKinds.canView(f("logo.png")))
        assertFalse(FileKinds.canView(d("dir")))
        assertTrue(FileKinds.canView(l("default.conf", EntryType.FILE)))
        assertFalse(FileKinds.canView(l("x", null)))
        assertTrue(FileKinds.canView(f("fullchain.pem")))
    }

    @Test fun binarySniffAndDecode() {
        assertFalse(FileKinds.looksBinary("server {\n\tlisten 80;\r\n}\n".toByteArray()))
        assertFalse(FileKinds.looksBinary("中文設定 = 是\n".toByteArray()))
        assertTrue(FileKinds.looksBinary(byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0, 1)))
        assertTrue(FileKinds.looksBinary(ByteArray(100) { if (it % 5 == 0) 1 else 65 }))
        assertFalse(FileKinds.looksBinary(ByteArray(0)))
        assertFalse(FileKinds.looksBinary("\u001b[31mred\u001b[0m log line\n".toByteArray()))
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "a=1".toByteArray()
        assertEquals("a=1", FileKinds.decode(bom))
        assertEquals(listOf("a", "b", "c", ""), FileKinds.lines("a\r\nb\rc\n\n"))
        assertEquals(listOf("one"), FileKinds.lines("one\n"))
        assertEquals(listOf(""), FileKinds.lines(""))
    }
}

class SelectionAndDeleteTest {
    @Test fun selectionLifecycle() {
        val s = Selection()
        assertFalse(s.active)
        s.start("/a"); assertTrue(s.active); assertEquals(1, s.count)
        s.toggle("/b"); assertEquals(listOf("/a", "/b"), s.paths())
        s.toggle("/a"); s.toggle("/b")
        assertFalse("deselecting the last ends selection mode", s.active)
        s.selectAll(listOf("/a", "/b", "/c")); assertEquals(3, s.count)
        assertTrue(s.allSelected(listOf("/a", "/b", "/c")))
        s.toggleAll(listOf("/a", "/b", "/c")); assertEquals(0, s.count); assertTrue(s.active)
        s.toggleAll(listOf("/a", "/b")); assertEquals(2, s.count)
        s.retain(listOf("/b", "/z")); assertEquals(listOf("/b"), s.paths())
        s.retain(emptyList()); assertFalse(s.active)
        s.start("/x"); s.clear(); assertFalse(s.active); assertEquals(0, s.count)
        val list = listOf(f("1"), f("2"), f("3"))
        s.start("/srv/3"); s.toggle("/srv/1")
        assertEquals(listOf("1", "3"), s.pick(list).map { it.name }) // visible order, not tap order
    }

    @Test fun typedNameRule() {
        val plainFile = DeleteRule.plan(listOf(f("old.txt", dir = "/home/u")), asRoot = false)
        assertFalse(plainFile.typed); assertTrue(DeleteRule.matches(plainFile, ""))
        val etc = DeleteRule.plan(listOf(f("default", dir = "/etc/nginx/sites-enabled")), asRoot = false)
        assertTrue(etc.typed); assertTrue(etc.underEtc); assertEquals("default", etc.typedTarget)
        assertFalse(DeleteRule.matches(etc, "Default"))
        assertTrue(DeleteRule.matches(etc, " default "))
        val folder = DeleteRule.plan(listOf(d("logs", dir = "/home/u")), asRoot = false)
        assertTrue(folder.typed); assertTrue(folder.recursive)
        // a symlink to a folder only removes the link: not recursive
        val link = DeleteRule.plan(listOf(l("current", EntryType.DIRECTORY, dir = "/srv")), asRoot = false)
        assertFalse(link.recursive); assertFalse(link.typed)
        val many = DeleteRule.plan(listOf(f("a", dir = "/etc"), f("b", dir = "/etc"), f("c", dir = "/etc")), asRoot = true)
        assertTrue(many.typed); assertEquals("3", many.typedTarget); assertTrue(many.asRoot)
        assertTrue(DeleteRule.matches(many, "3")); assertFalse(DeleteRule.matches(many, "c"))
        val root = DeleteRule.plan(listOf(RemoteEntryFixtures.root()), asRoot = true)
        assertTrue(root.blocked); assertFalse(DeleteRule.matches(root, "/"))
    }

    @Test fun copyMoveTargets() {
        assertEquals(TransferPlan.Problem.INTO_ITSELF, TransferPlan.check(listOf("/srv/app"), "/srv/app/sub", move = true))
        assertEquals(TransferPlan.Problem.INTO_ITSELF, TransferPlan.check(listOf("/srv/app"), "/srv/app", move = false))
        assertEquals(TransferPlan.Problem.SAME_FOLDER, TransferPlan.check(listOf("/srv/a", "/srv/b"), "/srv", move = true))
        assertNull(TransferPlan.check(listOf("/srv/a"), "/srv", move = false)) // copy here = duplicate
        assertNull(TransferPlan.check(listOf("/srv/a"), "/srv/apps", move = true)) // /srv/apps isn't inside /srv/a
        assertEquals(TransferPlan.Problem.NOTHING, TransferPlan.check(emptyList(), "/srv", move = true))
        assertEquals("/srv/a (1).conf", TransferPlan.destination("/srv/a.conf", "/srv", setOf("a.conf"), copyHere = true))
        assertEquals("/tmp/a.conf", TransferPlan.destination("/srv/a.conf", "/tmp/", emptySet(), copyHere = false))
    }

    // fix10 RC9-E05: the picker button follows the finished listing of the open folder.
    @Test fun pickButtonFollowsTheFinishedListing() {
        val items = listOf("/home/u/a.conf")
        assertEquals(TransferPlan.Problem.NOTHING, TransferPlan.pickProblem(items, "/home/u/dirA", move = false, listed = false))
        assertNull("listing done: Copy here is enabled", TransferPlan.pickProblem(items, "/home/u/dirA", move = false, listed = true))
        assertNull(TransferPlan.pickProblem(listOf("/home/u/a.conf", "/home/u/b.txt"), "/home/u/dirB", move = true, listed = true))
        assertEquals(TransferPlan.Problem.NOTHING, TransferPlan.pickProblem(items, "", move = true, listed = true))
        assertEquals(TransferPlan.Problem.SAME_FOLDER, TransferPlan.pickProblem(items, "/home/u", move = true, listed = true))
        assertEquals(TransferPlan.Problem.INTO_ITSELF, TransferPlan.pickProblem(listOf("/home/u/dirA"), "/home/u/dirA/x", move = true, listed = true))
    }

    // fix10 SHOULD-2-05: Move + Replace onto an existing real folder is never offered.
    @Test fun moveNeverReplacesARealFolder() {
        assertTrue(TransferPlan.replaceRefused(move = true, clashTargets = listOf(d("app"))))
        assertTrue(TransferPlan.replaceRefused(move = true, clashTargets = listOf(f("a.conf"), d("app"))))
        assertFalse("file onto file: Replace is fine", TransferPlan.replaceRefused(move = true, clashTargets = listOf(f("a.conf"))))
        assertFalse("a link to a folder: only the link is replaced", TransferPlan.replaceRefused(true, listOf(l("current", EntryType.DIRECTORY))))
        assertFalse("Copy merges folders", TransferPlan.replaceRefused(move = false, clashTargets = listOf(d("app"))))
        assertFalse(TransferPlan.replaceRefused(move = true, clashTargets = emptyList()))
    }

    // fix10 NIT-2-01: a name with invisible characters can't be typed back, so the typed confirm asks for "1".
    @Test fun hiddenCharNameAsksForTheCount() {
        val p = DeleteRule.plan(listOf(d("logs\u200B", dir = "/home/u")), asRoot = false)
        assertTrue(p.typed); assertEquals("1", p.typedTarget)
        assertTrue(DeleteRule.matches(p, "1")); assertFalse(DeleteRule.matches(p, "logs"))
        assertEquals("logs", DeleteRule.plan(listOf(d("logs", dir = "/home/u")), asRoot = false).typedTarget)
    }

    @Test fun navStackKeepsScrollAnchors() {
        val n = NavStack()
        n.push("/home/u")
        n.updateAnchor("/home/u/apps", -12)
        n.push("/home/u/apps", NavStack.Frame("/home/u", "/home/u/apps", -30))
        n.push("/home/u/apps") // same folder: no frame
        assertEquals(2, n.depth)
        val back = n.pop()!!
        assertEquals("/home/u", back.path)
        assertEquals("/home/u/apps", back.anchorPath); assertEquals(-30, back.anchorOffset)
        assertNull(n.pop())
        n.push("/etc"); n.push("/etc/nginx\twith tab")
        val m = NavStack(); m.restore(n.encode())
        assertEquals("/etc/nginx\twith tab", m.current()!!.path)
        assertEquals("/etc", m.pop()!!.path)
        val cap = NavStack(3); for (i in 1..5) cap.push("/$i")
        assertEquals(3, cap.depth)
    }
}

object RemoteEntryFixtures {
    fun root() = com.lulabs.consolu.core.sftp.RemoteEntry("/", "/", EntryType.DIRECTORY, 4096, 1, 0x4000 or 0x1ED, 0, 0)
}

class DockerAndPrefsTest {
    @Test fun dockerPick() {
        assertEquals(DockerPick.Pick.Volumes("/var/lib/docker/volumes"), DockerPick.pick(true, listOf("/home/u/app")))
        assertEquals(DockerPick.Pick.One("/home/u/app"), DockerPick.pick(false, listOf("/home/u/app")))
        assertEquals(DockerPick.Pick.None, DockerPick.pick(false, emptyList()))
        val out = "/home/u/stack10/compose.yml\n/home/u/stack2/docker-compose.yml\n/home/u/stack2/compose.yaml\n" +
            "find: '/home/u/private': Permission denied\n\n  /home/u/media/docker-compose.yaml  \nrelative/compose.yml\n"
        val dirs = DockerPick.composeDirs(out)
        assertEquals(listOf("/home/u/media", "/home/u/stack2", "/home/u/stack10"), dirs)
        assertEquals(DockerPick.Pick.Many(dirs), DockerPick.pick(false, dirs))
        assertTrue(DockerPick.COMPOSE_FIND.contains("-maxdepth 3"))
        assertTrue(DockerPick.COMPOSE_FIND.contains("\"\$HOME\""))
        assertTrue(DockerPick.COMPOSE_FIND.endsWith("head -n 40"))
    }

    // fix10 S3 + RC9-E02: Home, then pins, then /etc and /var/log (unless pinned), then Docker.
    @Test fun quickChipsPinsAfterHomeAndNoDuplicates() {
        val none = QuickChips.plan(emptyList())
        assertEquals(listOf(QuickChips.Chip.Home, QuickChips.Chip.Fixed("/etc"), QuickChips.Chip.Fixed("/var/log"), QuickChips.Chip.Docker), none)
        val p = QuickChips.plan(listOf("/etc/nginx", "/home/u/apps"))
        assertEquals(listOf(QuickChips.Chip.Home, QuickChips.Chip.Pin("/etc/nginx"), QuickChips.Chip.Pin("/home/u/apps"),
            QuickChips.Chip.Fixed("/etc"), QuickChips.Chip.Fixed("/var/log"), QuickChips.Chip.Docker), p)
        val dup = QuickChips.plan(listOf("/etc", "/var/log/"))
        assertEquals(listOf(QuickChips.Chip.Home, QuickChips.Chip.Pin("/etc"), QuickChips.Chip.Pin("/var/log"), QuickChips.Chip.Docker), dup)
    }

    @Test fun rootProbe() {
        assertTrue(RootProbe.ok(0, "consolu-root-ok\n"))
        assertFalse(RootProbe.ok(1, ""))
        assertFalse(RootProbe.ok(0, "")) // a shell that ate the echo
        assertTrue(RootProbe.COMMAND.startsWith("sudo -n "))
    }

    @Test fun prefsRoundTripAndLenience() {
        val p = HostPrefs(listOf("/etc/nginx", "/srv/app=1\nx"), true, SortSpec(SortKey.MODIFIED, true, false), true, "/var/log")
        assertEquals(p, HostPrefs.decode(p.encode()))
        assertEquals(HostPrefs(), HostPrefs.decode(null))
        assertEquals(HostPrefs(), HostPrefs.decode("garbage\n=\nsort=NOPE,sideways"))
        val q = HostPrefs.decode("v9\nhidden=1\npin=relative\npin=/a//b/\npin=/a/b\nlast=/x/../y\nfuture=1")
        assertTrue(q.showHidden); assertEquals(listOf("/a/b"), q.pinned); assertEquals("/y", q.lastPath)
    }

    @Test fun pins() {
        var p = HostPrefs()
        p = p.togglePin("/etc/nginx/"); assertTrue(p.isPinned("/etc/nginx"))
        p = p.togglePin("/etc/nginx"); assertFalse(p.isPinned("/etc/nginx"))
        for (i in 1..14) p = p.togglePin("/p$i")
        assertEquals(HostPrefs.MAX_PINS, p.pinned.size)
        assertEquals("/p3", p.pinned.first()); assertEquals("/p14", p.pinned.last())
    }
}

class FormatTest {
    private val utc = ZoneId.of("UTC")

    @Test fun sizes() {
        assertEquals("0 B", Fmt.size(0))
        assertEquals("812 B", Fmt.size(812))
        assertEquals("1023 B", Fmt.size(1023))
        assertEquals("1 KB", Fmt.size(1024))
        assertEquals("2.1 KB", Fmt.size(2150))
        assertEquals("14.6 MB", Fmt.size((14.6 * 1024 * 1024).toLong()))
        assertEquals("143 MB", Fmt.size(143L * 1024 * 1024))
        assertEquals("1 MB", Fmt.size(1024L * 1024 - 1)) // no "1024 KB"
        assertEquals("1.2 GB", Fmt.size((1.2 * 1024 * 1024 * 1024).toLong()))
        assertEquals("—", Fmt.size(-1))
        assertEquals("1,234,567", Fmt.grouped(1_234_567))
    }

    @Test fun dates() {
        val now = java.time.ZonedDateTime.of(2026, 11, 11, 22, 0, 0, 0, utc).toInstant().toEpochMilli()
        val today = java.time.ZonedDateTime.of(2026, 11, 11, 9, 5, 0, 0, utc).toEpochSecond()
        val nov9 = java.time.ZonedDateTime.of(2026, 11, 9, 12, 0, 0, 0, utc).toEpochSecond()
        val old = java.time.ZonedDateTime.of(2025, 3, 2, 12, 0, 0, 0, utc).toEpochSecond()
        assertEquals("09:05", Fmt.shortDate(today, now, utc, Fmt.Lang.EN))
        assertEquals("Nov 9", Fmt.shortDate(nov9, now, utc, Fmt.Lang.EN))
        assertEquals("11月9日", Fmt.shortDate(nov9, now, utc, Fmt.Lang.ZH))
        assertEquals("Mar 2, 2025", Fmt.shortDate(old, now, utc, Fmt.Lang.EN))
        assertEquals("2025年3月2日", Fmt.shortDate(old, now, utc, Fmt.Lang.ZH))
        assertEquals("", Fmt.shortDate(0, now, utc, Fmt.Lang.EN))
        assertEquals("2026-11-09 12:00:00", Fmt.fullDate(nov9, utc))
        assertEquals("root", Fmt.owner("root", 0)); assertEquals("1000", Fmt.owner(null, 1000)); assertEquals("1000", Fmt.owner("", 1000))
    }

    @Test fun etaParts() {
        assertEquals(Fmt.Eta(0, 0, 12), Fmt.eta(12))
        assertEquals(Fmt.Eta(0, 3, 0), Fmt.eta(170))
        assertEquals(Fmt.Eta(1, 2, 0), Fmt.eta(3661))
        assertEquals(Fmt.Eta(2, 0, 0), Fmt.eta(7199))
        assertEquals(Fmt.Eta(0, 0, 0), Fmt.eta(-5))
    }

    @Test fun speedMeter() {
        val m = SpeedMeter(1000)
        assertNull(m.bytesPerSec())
        m.sample(0, 0)
        assertNull(m.bytesPerSec())
        m.sample(1000, 4_000_000)
        assertEquals(4_000_000L, m.bytesPerSec())
        assertEquals(4L, m.etaSec(20_000_000, 4_000_000))
        m.sample(2000, 6_000_000) // 2 MB/s for one half-life: halfway from 4 to 2
        assertEquals(3_000_000L, m.bytesPerSec())
        assertNull(m.etaSec(0, 10))
        val z = SpeedMeter(); z.sample(0, 0); z.sample(1000, 0)
        assertNull("stalled = unknown ETA", z.etaSec(100, 0))
    }

    @Test fun transferSummary() {
        fun st(id: String, s: TransferStatus, done: Long, total: Long, sid: String = "s1") =
            TransferState(id, TransferKind.DOWNLOAD, sid, id, "/x/$id", s, done, total)
        val list = listOf(st("a", TransferStatus.RUNNING, 50, 100), st("b", TransferStatus.QUEUED, 0, 300),
            st("c", TransferStatus.DONE, 10, 10), st("d", TransferStatus.FAILED, 1, 5), st("e", TransferStatus.RUNNING, 5, -1),
            st("f", TransferStatus.RUNNING, 1, 2, sid = "s2"))
        val s = TransferSummary.of(list, "s1")
        assertEquals(3, s.active); assertEquals(1, s.failed); assertEquals(1, s.done)
        assertEquals(400L, s.totalBytes); assertEquals(50L, s.doneBytes)
        assertEquals(0.125f, s.fraction!!, 0.0001f)
        assertEquals(4, TransferSummary.of(list).active)
        assertNull(TransferSummary.of(emptyList()).fraction)
    }

    @Test fun escRoundTrip() {
        for (s in listOf("", "plain", "a=b", "tab\there", "nl\nx", "back\\slash", "\\n literal", "混合=中文\t"))
            assertEquals(s, Esc.dec(Esc.enc(s)))
        assertFalse(Esc.enc("a\nb=c").contains('\n')); assertFalse(Esc.enc("a=b").contains('='))
    }

    // ---- fix10b (lane fix10b-files): ScreenRules.kt
    @Test fun fix10bMenuNotesBadgeOrSubtitle() { // RC9-E10
        assertTrue(MenuNotes.isBadge("On")); assertTrue(MenuNotes.isBadge("Off")); assertTrue(MenuNotes.isBadge("Soon"))
        assertTrue(MenuNotes.isBadge("已開啟")); assertTrue(MenuNotes.isBadge("未開啟")); assertTrue(MenuNotes.isBadge("即將推出"))
        assertFalse(MenuNotes.isBadge("Uses sudo on the server. No password is sent."))
        assertFalse(MenuNotes.isBadge("在伺服器上使用 sudo，不會傳送任何密碼。"))
        assertFalse(MenuNotes.isBadge("Pick one or more files")); assertFalse(MenuNotes.isBadge("可選擇一或多個檔案"))
        assertFalse(MenuNotes.isBadge(null)); assertFalse(MenuNotes.isBadge("  "))
        assertEquals(6, MenuNotes.width("已開啟")); assertEquals(4, MenuNotes.width("sudo"))
        assertEquals(12, MenuNotes.width("123456789012")); assertTrue(MenuNotes.isBadge("123456789012"))
        assertFalse(MenuNotes.isBadge("1234567890123"))
    }

    @Test fun fix10bScreenChromeDeadSessions() { // RC9-E19 + RC9-E23
        for (p in listOf(ScreenChrome.Phase.ENDED, ScreenChrome.Phase.FAILED)) {
            val v = ScreenChrome.vis(p, hasRows = true, widthDp = 393)
            assertTrue(ScreenChrome.dead(p))
            assertFalse("$p: no stale list", v.list); assertFalse(v.pathBar); assertFalse(v.fab); assertFalse(v.search)
            assertFalse(v.viewToggleInBar); assertFalse(v.viewToggleInMenu); assertFalse(v.more)
        }
        for (p in listOf(ScreenChrome.Phase.OPEN, ScreenChrome.Phase.LOST, ScreenChrome.Phase.OPENING, null)) {
            val v = ScreenChrome.vis(p, hasRows = true, widthDp = 393)
            assertFalse(ScreenChrome.dead(p))
            assertTrue("$p keeps its list", v.list); assertTrue(v.pathBar); assertTrue(v.fab); assertTrue(v.more)
            assertTrue(v.viewToggleInBar); assertFalse(v.viewToggleInMenu)
        }
        assertFalse(ScreenChrome.vis(ScreenChrome.Phase.OPEN, hasRows = false, widthDp = 393).list)
        // RC9-E23 evidence: 360 dp emulator with the transfers button = 104 dp chip slot (208 px at 2x) → toggle to ⋮.
        assertEquals(104, ScreenChrome.chipSlotDp(360, transfersShown = true))
        assertEquals(185, ScreenChrome.chipSlotDp(393, transfersShown = false)) // = the 185 dp in FilesActivity's note
        assertEquals(137, ScreenChrome.chipSlotDp(393, transfersShown = true))
        val narrow = ScreenChrome.vis(ScreenChrome.Phase.OPEN, hasRows = true, widthDp = 360, transfersShown = true)
        assertFalse("360 dp + transfers: toggle leaves the bar", narrow.viewToggleInBar); assertTrue(narrow.viewToggleInMenu)
        assertTrue(ScreenChrome.vis(ScreenChrome.Phase.OPEN, true, 360).viewToggleInBar) // 152 dp slot
        assertFalse(ScreenChrome.vis(ScreenChrome.Phase.OPEN, true, 393, transfersShown = true).viewToggleInBar)
        val edge = ScreenChrome.MIN_CHIP_SLOT_DP + ScreenChrome.BAR_FIXED_DP + 4 * ScreenChrome.ICON_DP
        assertTrue(ScreenChrome.vis(ScreenChrome.Phase.OPEN, true, edge).viewToggleInBar)
        assertFalse(ScreenChrome.vis(ScreenChrome.Phase.OPEN, true, edge - 1).viewToggleInBar)
        assertFalse("dead: neither place", ScreenChrome.vis(ScreenChrome.Phase.ENDED, true, 360, true).viewToggleInMenu)
    }

    @Test fun fix10bDoneLine() { // RC9-E24
        fun st(kind: TransferKind, done: Long, total: Long, start: Long?, end: Long?) =
            TransferState("t", kind, "s1", "x", "/x", TransferStatus.DONE, done, total, startedAtMs = start, finishedAtMs = end)
        val mb100 = 100L * 1024 * 1024
        val p = DoneLine.parts(st(TransferKind.DOWNLOAD, mb100, mb100, 1_000, 38_000))
        assertEquals("100 MB", p.size); assertEquals(37L, p.tookSec); assertEquals(mb100 * 1000 / 37_000, p.avgBytesPerSec)
        assertEquals("2.7 MB", Fmt.size(p.avgBytesPerSec!!))
        val tiny = DoneLine.parts(st(TransferKind.UPLOAD, 4, 4, 1_000, 1_300))
        assertEquals("4 B", tiny.size); assertNull("under 1 s: no time", tiny.tookSec); assertNull(tiny.avgBytesPerSec)
        val unknownTotal = DoneLine.parts(st(TransferKind.COPY, 2048, -1, null, 5_000))
        assertEquals("2 KB", unknownTotal.size); assertNull(unknownTotal.tookSec)
        assertEquals(DoneLine.Parts(null, null, null), DoneLine.parts(st(TransferKind.DELETE, 0, -1, 0, 9_000)))
        val clockBack = DoneLine.parts(st(TransferKind.DOWNLOAD, 10, 10, 9_000, 1_000))
        assertNull("finish before start = no time", clockBack.tookSec)
        assertEquals(DoneLine.Took(0, 0, 37), DoneLine.took(37))
        assertEquals(DoneLine.Took(0, 2, 5), DoneLine.took(125))
        assertEquals(DoneLine.Took(1, 4, 0), DoneLine.took(3_850))
        assertEquals(DoneLine.Took(0, 0, 0), DoneLine.took(-3))
    }
    @Test fun fix12DoneLine() { // RC10-E02: no 「0 B」 for a Move, no average for tiny transfers
        fun st(kind: TransferKind, done: Long, total: Long, start: Long?, end: Long?) =
            TransferState("t", kind, "s1", "x", "/x", TransferStatus.DONE, done, total, startedAtMs = start, finishedAtMs = end)
        val moved = DoneLine.Parts(null, null, null, moved = true)
        assertEquals("folder Move (server-side rename, 0 B)", moved, DoneLine.parts(st(TransferKind.MOVE, 0, 0, 1_000, 1_050)))
        assertEquals("slow Move: still no size / time / speed", moved, DoneLine.parts(st(TransferKind.MOVE, 0, -1, 0, 9_000)))
        assertEquals("Move with no times", moved, DoneLine.parts(st(TransferKind.MOVE, 0, 0, null, null)))
        assertFalse(DoneLine.parts(st(TransferKind.DELETE, 0, -1, 0, 9_000)).moved)
        // The emulator's 16 B copy (1.1 s): 「16 B · 1 s」, no 「avg 14 B/s」.
        val c16 = DoneLine.parts(st(TransferKind.COPY, 16, 16, 1_000, 2_100))
        assertEquals("16 B", c16.size); assertEquals(1L, c16.tookSec); assertNull(c16.avgBytesPerSec); assertFalse(c16.moved)
        // The 64 KiB floor, at 2 s.
        val under = DoneLine.parts(st(TransferKind.UPLOAD, DoneLine.AVG_MIN_BYTES - 1, DoneLine.AVG_MIN_BYTES - 1, 0, 2_000))
        assertEquals("64 KB", under.size); assertEquals(2L, under.tookSec); assertNull(under.avgBytesPerSec)
        val at = DoneLine.parts(st(TransferKind.UPLOAD, DoneLine.AVG_MIN_BYTES, DoneLine.AVG_MIN_BYTES, 0, 2_000))
        assertEquals(32_768L, at.avgBytesPerSec); assertEquals("32 KB", Fmt.size(at.avgBytesPerSec!!))
        // Big but under 1 s: size only.
        val mb10 = 10L * 1024 * 1024
        val fast = DoneLine.parts(st(TransferKind.DOWNLOAD, mb10, mb10, 0, 999))
        assertEquals("10 MB", fast.size); assertNull(fast.tookSec); assertNull(fast.avgBytesPerSec)
        // Row 5f (10 MB in ~4.8 s) keeps its average: 「10 MB · 5 s · avg 2.1 MB/s」.
        val f5 = DoneLine.parts(st(TransferKind.DOWNLOAD, mb10, mb10, 0, 4_800))
        assertEquals(5L, f5.tookSec); assertEquals("2.1 MB", Fmt.size(f5.avgBytesPerSec!!))
        // An empty file copied: its real 0 B stays, no average.
        val empty = DoneLine.parts(st(TransferKind.COPY, 0, 0, 0, 1_500))
        assertEquals("0 B", empty.size); assertNull(empty.avgBytesPerSec); assertFalse(empty.moved)
        // Upload / download / copy are never "moved".
        for (k in listOf(TransferKind.UPLOAD, TransferKind.DOWNLOAD, TransferKind.COPY)) assertFalse(DoneLine.parts(st(k, 5, 5, 0, 10)).moved)
    }
    @Test fun fix11SavedOpen() { // UX N11: Open on finished single-file downloads
        fun st(kind: TransferKind, status: TransferStatus) = TransferState("t", kind, "s1", "x", "/x", status, 0, 0)
        assertTrue(SavedOpen.canOpen(st(TransferKind.DOWNLOAD, TransferStatus.DONE), registered = true))
        assertFalse("folder download (tree) is never registered", SavedOpen.canOpen(st(TransferKind.DOWNLOAD, TransferStatus.DONE), false))
        assertFalse(SavedOpen.canOpen(st(TransferKind.DOWNLOAD, TransferStatus.RUNNING), true))
        assertFalse(SavedOpen.canOpen(st(TransferKind.DOWNLOAD, TransferStatus.FAILED), true))
        assertFalse(SavedOpen.canOpen(st(TransferKind.DOWNLOAD, TransferStatus.CANCELLED), true))
        assertFalse(SavedOpen.canOpen(st(TransferKind.UPLOAD, TransferStatus.DONE), true))
        assertFalse(SavedOpen.canOpen(st(TransferKind.COPY, TransferStatus.DONE), true))
        assertEquals("image/png", SavedOpen.viewMime("a.png", "image/png"))
        assertEquals("text/plain", SavedOpen.viewMime("nginx.conf", null))
        assertEquals("text/plain", SavedOpen.viewMime("Dockerfile", null))
        assertEquals("text/plain", SavedOpen.viewMime("app.log.1", "application/octet-stream"))
        assertEquals("text/plain", SavedOpen.viewMime("sshd_config.bak", null))
        assertEquals("text/plain", SavedOpen.viewMime("README", null))
        assertEquals("text/markdown", SavedOpen.viewMime("notes.md", "TEXT/Markdown "))
        assertEquals("*/*", SavedOpen.viewMime("blob.xyz", null))
        assertEquals("*/*", SavedOpen.viewMime("backup.zst", ""))
        assertEquals("*/*", SavedOpen.viewMime("libfoo.so", "bogus"))
    }
    @Test fun fix11ViewerHangAndTabs() { // UX N18b/d
        assertEquals(0, HangIndent.leadingCols("default_type application/octet-stream;"))
        assertEquals(4, HangIndent.leadingCols("    default_type application/octet-stream;"))
        assertEquals(4, HangIndent.leadingCols("\tlisten 80;"))
        assertEquals(8, HangIndent.leadingCols("\t\tserver_name x;"))
        assertEquals(4, HangIndent.leadingCols("  \tx"))
        assertEquals("whitespace-only line: no hang", 0, HangIndent.leadingCols("      "))
        assertEquals(0, HangIndent.leadingCols(""))
        // C06 0.3: +2 columns like the editor page (editor-src/src/hang.js), tab lines round up to a tab stop
        assertEquals(6, HangIndent.hangCols("    default_type x;", rowCols = 40))
        assertEquals("unindented line still hangs +2", 2, HangIndent.hangCols("default_type application/octet-stream;", rowCols = 40))
        assertEquals("tab line: 4+2 rounds up to the stop at 8", 8, HangIndent.hangCols("\tlisten 80;", rowCols = 40))
        assertEquals("two tabs: 8+2 → 12", 12, HangIndent.hangCols("\t\tserver_name x;", rowCols = 40))
        assertEquals("capped at 40% of the row", 16, HangIndent.hangCols(" ".repeat(30) + "deep", rowCols = 40))
        assertEquals("cap 0.4×38=15 → tab line rounds the cap down to 12", 12, HangIndent.hangCols("\t\t\t\tdeep", rowCols = 38))
        assertEquals("whitespace-only line: no hang", 0, HangIndent.hangCols("      ", rowCols = 40))
        assertEquals("empty line: no hang", 0, HangIndent.hangCols("", rowCols = 40))
        assertEquals("width unknown: no hang", 0, HangIndent.hangCols("    x", rowCols = 0))
        assertEquals("no tab: no stops", 0, HangIndent.tabStops("    no tabs here"))
        assertEquals(2, HangIndent.tabStops("\tab")) // tab to col 4, "ab" to col 6 → stops at 4, 8
        assertEquals(3, HangIndent.tabStops("a\tb\tc")) // a→1, tab→4, b→5, tab→8, c→9
        assertEquals(256, HangIndent.tabStops("\t".repeat(1000)))
        // N18b subtitle = the parent folder, tilde-relative
        assertEquals("/etc/nginx", FsPath.tilde(FsPath.parent("/etc/nginx/nginx.conf"), "/home/consolu"))
        assertEquals("~/samples", FsPath.tilde(FsPath.parent("/home/consolu/samples/a.conf"), "/home/consolu"))
        assertEquals("/", FsPath.tilde(FsPath.parent("/x.conf"), "/home/consolu"))
    }

    @Test fun fix11ModeMix() { // UX N8
        val same = listOf(ModeMix.Item(0x81A4, false), ModeMix.Item(0x41A4, false)) // 100644, 040644: same bits
        assertEquals(1, ModeMix.distinct(same)); assertFalse(ModeMix.mixed(same)); assertEquals(0x1A4, ModeMix.seed(same))
        val three = listOf(ModeMix.Item(0x1A4, false), ModeMix.Item(0x1ED, false), ModeMix.Item(0x180, false), ModeMix.Item(0x1ED, false))
        assertEquals(3, ModeMix.distinct(three)); assertTrue(ModeMix.mixed(three)); assertEquals("644", Perms.octal(ModeMix.seed(three)))
        val withLink = listOf(ModeMix.Item(0x1FF, true), ModeMix.Item(0x1A4, false))
        assertEquals("a link (skipped by chmod) never seeds the grid", "644", Perms.octal(ModeMix.seed(withLink)))
        assertEquals("nor counts as a mode", 1, ModeMix.distinct(withLink))
        val links = listOf(ModeMix.Item(0x1FF, true), ModeMix.Item(0x1ED, true))
        assertEquals("links only: their own modes", 2, ModeMix.distinct(links)); assertEquals("777", Perms.octal(ModeMix.seed(links)))
        assertEquals(2, ModeMix.distinct(listOf(ModeMix.Item(0x9ED, false), ModeMix.Item(0x1ED, false)))) // 4755 vs 755
        assertEquals(0, ModeMix.distinct(emptyList()))
    }
}
