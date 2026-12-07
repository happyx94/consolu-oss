package com.lulabs.consolu.ui.files.model

import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * Consolu 0.5 lane files05: JVM tests for the Files workspace entry rules (model/WsEntryRules.kt), project labels
 * (model/ProjectModel.kt) and the HostPrefs label lines incl. 0.4 compatibility in both directions.
 */

private fun file(path: String, type: EntryType = EntryType.FILE, target: EntryType? = null, raw: ByteArray? = null) =
    RemoteEntry(FsPath.name(path).ifEmpty { "/" }, path, type, 10, 1, if (type == EntryType.DIRECTORY) 0x41ED else 0x81A4, 1000, 1000,
        linkTarget = if (type == EntryType.SYMLINK) "target" else null, linkTargetType = target, rawName = raw)

class WsEntryRulesTest {
    @Test fun followUnderVarLogAnyDepth() {
        for (p in listOf("/var/log/syslog", "/var/log/messages", "/var/log/nginx/access.log", "/var/log/nginx/error.log.1",
            "/var/log/apt/history.log", "/var/log/consolu-fixture/root-only.log", "/var/log/應用/輸出", "/var/log/my app/run output",
            "/var/log/dmesg.0", "/var/log/syslog.1"))
            assertTrue(p, WsEntryRules.followable(file(p)))
    }

    @Test fun followByNameAnywhere() {
        for (p in listOf("/home/consolu/ws-fixtures/logs/app.log", "/home/consolu/ws-fixtures/logs/ticker.log", "/srv/nohup.out",
            "/srv/job.err", "/srv/APP.LOG", "/srv/Build.Out", "/srv/app.log.1", "/srv/app.log.12", "/home/u/my logs/app run.log",
            "/home/u/日誌/應用程式.log", "/srv/.hidden.log", "/srv/a=b.log", "/srv/it's.log", "/srv/lastlog-report.log"))
            assertTrue(p, WsEntryRules.followable(file(p)))
    }

    @Test fun followRefusals() {
        for (p in listOf("/srv/app.log.gz", "/var/log/syslog.2.gz", "/var/log/kern.log.xz", "/var/log/a.log.bz2", "/var/log/b.zst",
            "/var/log/c.log.zip", "/var/log/d.7z", "/var/log/e.Z", "/var/log/f.lz4", "/var/log/old.tgz",
            "/var/log/journal/0abc/system.journal", "/var/log/journal/0abc/user-1000.journal~",
            "/var/log/wtmp", "/var/log/btmp.1", "/var/log/lastlog", "/var/log/faillog", "/var/log/btmp-20261101", "/var/log/wtmp.1.gz",
            "/srv/app.log.old", "/srv/.log", "/srv/catalog", "/srv/app.logs", "/srv/readme.txt", "/var/logs/x", "/var/log2/y",
            "/var/logx"))
            assertFalse(p, WsEntryRules.followable(file(p)))
    }

    @Test fun followTypes() {
        assertFalse("dir under /var/log", WsEntryRules.followable(file("/var/log/nginx", EntryType.DIRECTORY)))
        assertFalse("dir named *.log", WsEntryRules.followable(file("/srv/x.log", EntryType.DIRECTORY)))
        assertFalse("/var/log itself", WsEntryRules.followable(file("/var/log", EntryType.DIRECTORY)))
        assertTrue("link to file", WsEntryRules.followable(file("/srv/current.log", EntryType.SYMLINK, EntryType.FILE)))
        assertTrue("link in /var/log", WsEntryRules.followable(file("/var/log/README", EntryType.SYMLINK, EntryType.FILE)))
        assertFalse("broken link", WsEntryRules.followable(file("/srv/gone.log", EntryType.SYMLINK, null)))
        assertFalse("link to dir", WsEntryRules.followable(file("/var/log/app", EntryType.SYMLINK, EntryType.DIRECTORY)))
        assertFalse("fifo", WsEntryRules.followable(file("/srv/pipe.log", EntryType.OTHER)))
        assertFalse("non-UTF-8 name", WsEntryRules.followable(file("/srv/\uFFFD.log", raw = byteArrayOf(0xff.toByte(), 0x2e))))
    }

    @Test fun followArgLimits() {
        assertFalse("LF in name", WsEntryRules.followable(file("/srv/a\nb.log")))
        assertFalse("CR in name", WsEntryRules.followable(file("/srv/a\rb.log")))
        assertFalse("NUL", WsEntryRules.followable(file("/srv/a\u0000b.log")))
        val exact = "/" + "a".repeat(4091) + ".log" // 4,096 UTF-8 bytes
        assertEquals(4096, exact.toByteArray().size)
        assertTrue(WsEntryRules.followable(file(exact)))
        assertFalse(WsEntryRules.followable(file("/" + "a".repeat(4092) + ".log")))
        val wide = "/" + "中".repeat(1364) + ".log" // 1 + 4092 + 4 = 4,097 bytes
        assertFalse(WsEntryRules.followable(file(wide)))
    }

    @Test fun argOk() {
        assertTrue(WsEntryRules.argOk("/"))
        assertTrue(WsEntryRules.argOk("/srv/my app/日誌 😀"))
        assertTrue(WsEntryRules.argOk("/srv/-rf"))           // a leading "-" is core/ws's job (after "--"), not refused here
        assertTrue(WsEntryRules.argOk("/srv/'quoted' \"x\" \$HOME `id` !1"))
        assertFalse(WsEntryRules.argOk("relative/dir"))
        assertFalse(WsEntryRules.argOk(""))
        assertFalse(WsEntryRules.argOk("/a\u0000b"))
        assertFalse(WsEntryRules.argOk("/a\nb"))
        assertFalse(WsEntryRules.argOk("/a\rb"))
        assertFalse(WsEntryRules.argOk("/a\uD83Db"))         // lone high surrogate
        assertFalse(WsEntryRules.argOk("/a\uDE00"))          // lone low surrogate
    }

    @Test fun gitEntryInListing() {
        assertTrue(WsEntryRules.hasGitEntry(listOf(file("/p/src", EntryType.DIRECTORY), file("/p/.git", EntryType.DIRECTORY))))
        assertTrue("worktree gitfile", WsEntryRules.hasGitEntry(listOf(file("/p/.git"))))
        assertTrue("link to dir", WsEntryRules.hasGitEntry(listOf(file("/p/.git", EntryType.SYMLINK, EntryType.DIRECTORY))))
        assertFalse("broken link", WsEntryRules.hasGitEntry(listOf(file("/p/.git", EntryType.SYMLINK, null))))
        assertFalse("fifo", WsEntryRules.hasGitEntry(listOf(file("/p/.git", EntryType.OTHER))))
        assertFalse(WsEntryRules.hasGitEntry(listOf(file("/p/.gitignore"), file("/p/.github", EntryType.DIRECTORY), file("/p/git", EntryType.DIRECTORY))))
        assertFalse(WsEntryRules.hasGitEntry(emptyList()))
    }

    @Test fun gitStatusRule() {
        val none: (String) -> Boolean? = { null }
        assertTrue(WsEntryRules.showGitStatus("/srv/app", true, emptyList(), none))
        assertFalse(WsEntryRules.showGitStatus("/srv/app", false, listOf("/srv/app"), none)) // unknown pin: no guess
        val known = mapOf("/srv/app" to true, "/srv/app/vendor" to false, "/etc/nginx" to false)
        val k: (String) -> Boolean? = { known[it] }
        assertTrue("pinned repo itself", WsEntryRules.showGitStatus("/srv/app", false, listOf("/srv/app"), k))
        assertTrue("folder inside a repo pin", WsEntryRules.showGitStatus("/srv/app/src/中文 dir", false, listOf("/srv/app"), k))
        assertFalse("prefix is not inside", WsEntryRules.showGitStatus("/srv/application", false, listOf("/srv/app"), k))
        assertFalse("deeper pin says no", WsEntryRules.showGitStatus("/srv/app/vendor/x", false, listOf("/srv/app", "/srv/app/vendor"), k))
        assertTrue("deeper unknown pin, shallower repo pin", WsEntryRules.showGitStatus("/srv/app/docs", false, listOf("/srv/app", "/srv/app/docs"), k))
        assertFalse("known not a repo", WsEntryRules.showGitStatus("/etc/nginx", false, listOf("/etc/nginx"), k))
        assertFalse("not pinned, known map ignored", WsEntryRules.showGitStatus("/srv/app", false, emptyList(), k))
        assertTrue("pins compared normalized", WsEntryRules.showGitStatus("/srv/app/src", false, listOf("/srv//app/"), k))
        assertFalse("bad arg even with .git", WsEntryRules.showGitStatus("/srv/a\nb", true, emptyList(), none))
        assertFalse("empty path", WsEntryRules.showGitStatus("", true, emptyList(), none))
    }

    @Test fun findRule() {
        assertTrue(WsEntryRules.canFind("/"))
        assertTrue(WsEntryRules.canFind("/home/u/my projects/網站"))
        assertFalse(WsEntryRules.canFind(""))
        assertFalse(WsEntryRules.canFind("/a\nb"))
    }

    @Test fun sudoStepsFollowW3() {
        assertEquals(WsEntryRules.FollowStep.FOLLOW, WsEntryRules.followStep(readable = true, denied = false, rootProbe = true))
        assertEquals(WsEntryRules.FollowStep.FOLLOW, WsEntryRules.followStep(readable = true, denied = false, rootProbe = null))
        assertEquals(WsEntryRules.FollowStep.OFFER_SUDO, WsEntryRules.followStep(readable = false, denied = true, rootProbe = true))
        assertEquals(WsEntryRules.FollowStep.EXPLAIN_DENIED, WsEntryRules.followStep(readable = false, denied = true, rootProbe = false))
        assertEquals(WsEntryRules.FollowStep.PROBE_ROOT, WsEntryRules.followStep(readable = false, denied = true, rootProbe = null))
        assertEquals("gone / lost: never sudo", WsEntryRules.FollowStep.FAILED, WsEntryRules.followStep(readable = false, denied = false, rootProbe = true))
    }
}

class ProjectLabelTest {
    @Test fun trimAndEmpty() {
        assertEquals(ProjectLabel.Check.Ok("nginx"), ProjectLabel.check("  nginx  "))
        assertEquals(ProjectLabel.Check.Ok(null), ProjectLabel.check(""))
        assertEquals(ProjectLabel.Check.Ok(null), ProjectLabel.check("   "))
        assertEquals(ProjectLabel.Check.Ok(null), ProjectLabel.check(null))
        assertEquals(ProjectLabel.Check.Ok("my site · 正式機"), ProjectLabel.check("my site · 正式機"))
    }

    @Test fun lengthInCodePoints() {
        assertEquals(ProjectLabel.Check.Ok("中".repeat(32)), ProjectLabel.check("中".repeat(32)))
        assertEquals(ProjectLabel.Check.TooLong(33), ProjectLabel.check("中".repeat(33)))
        assertEquals(ProjectLabel.Check.Ok("😀".repeat(32)), ProjectLabel.check("😀".repeat(32))) // 64 UTF-16 units, 32 chars
        assertEquals(ProjectLabel.Check.TooLong(33), ProjectLabel.check("😀".repeat(33)))
        assertEquals(ProjectLabel.Check.Ok("a".repeat(32)), ProjectLabel.check("  " + "a".repeat(32) + "  "))
        assertEquals(32, ProjectLabel.length(" " + "😀".repeat(32)))
        assertEquals(0, ProjectLabel.length(null))
    }

    @Test fun hiddenCharsRefused() {
        for (s in listOf("a\u202Eb", "\u202Dx", "a\u2066b\u2069", "x\u200Fy", "x\u200E", "\u061Cx", "a\u0007", "a\nb", "a\tb", "a\u007F",
            "a\u0085", "zero\u200Bwidth", "word\u2060joiner", "bom\uFEFF", "line\u2028sep", "lone\uD83D", "lone\uDE00x"))
            assertEquals(s, ProjectLabel.Check.Hidden, ProjectLabel.check(s))
        assertEquals("ZWJ emoji stay", ProjectLabel.Check.Ok("👨\u200D👩\u200D👧 home"), ProjectLabel.check("👨\u200D👩\u200D👧 home"))
        assertEquals(ProjectLabel.Check.Ok("می\u200Cخواهم"), ProjectLabel.check("می\u200Cخواهم"))
        assertNull(ProjectLabel.clean("evil\u202Etxt.exe"))
    }

    @Test fun titlesAndChipTexts() {
        val home = "/home/u"
        assertEquals("nginx", Project("/etc/nginx", null).title(home))
        assertEquals("Web", Project("/etc/nginx", "Web").title(home))
        assertEquals("~", Project("/home/u", null).title(home))
        assertEquals("/", Project("/", null).title(home))
        assertEquals("apps", Project("/home/u/apps", null).title(null))
        assertEquals("bad\uFFFDname", Project("/srv/bad\u202Ename", null).title(home))
        val ps = listOf(Project("/etc/nginx", null), Project("/srv/nginx", null), Project("/home/u/apps", "Apps"),
            Project("/home/u", null), Project("/", null), Project("/home/u/web/nginx", "Proxy"), Project("/srv/b", "Same"),
            Project("/srv/c", "Same"))
        assertEquals(listOf("/etc/nginx", "/srv/nginx", "Apps", "~", "/", "Proxy", "Same", "Same"), ProjectLabel.chipTexts(ps, home))
        val dupHome = listOf(Project("/home/u/a/site", null), Project("/home/u/b/site", null))
        assertEquals(listOf("~/a/site", "~/b/site"), ProjectLabel.chipTexts(dupHome, home))
    }

    @Test fun repoHints() {
        RepoHints.clear()
        assertNull(RepoHints.known("h1", "/srv/app"))
        RepoHints.note("h1", "/srv/app/", true)
        assertEquals(true, RepoHints.known("h1", "/srv/app"))
        assertNull("per host", RepoHints.known("h2", "/srv/app"))
        RepoHints.note("h1", "/srv/app", false)
        assertEquals(false, RepoHints.known("h1", "/srv//app"))
        RepoHints.forget("h1", "/srv/app")
        assertNull(RepoHints.known("h1", "/srv/app"))
        for (i in 1..600) RepoHints.note("h", "/p$i", true)
        assertEquals(RepoHints.MAX_ENTRIES, RepoHints.size())
        assertNull("oldest dropped", RepoHints.known("h", "/p1"))
        assertEquals(true, RepoHints.known("h", "/p600"))
        RepoHints.clear()
    }
}

/** HostPrefs label lines (W-11) and compatibility with the 0.4 prefs format in both directions. */
class PrefsCompatTest {
    /** Frozen copy of the 0.4.0 (vc31) HostPrefs.decode, pins + plain fields: what an older Consolu reads from our file. */
    private data class Prefs04(val pinned: List<String>, val hidden: Boolean, val sort: SortSpec, val grid: Boolean, val last: String?)
    private fun decode04(s: String?): Prefs04 {
        var hidden = false; var grid = false; var last: String? = null
        var sort = SortSpec()
        val pins = ArrayList<String>()
        if (s.isNullOrEmpty()) return Prefs04(pins, hidden, sort, grid, last)
        for (line in s.split('\n')) {
            val i = line.indexOf('=')
            if (i <= 0) continue
            val k = line.substring(0, i); val v = line.substring(i + 1)
            when (k) {
                "hidden" -> hidden = v == "1"
                "grid" -> grid = v == "1"
                "last" -> Esc.dec(v).takeIf { it.startsWith("/") }?.let { last = FsPath.normalize(it) }
                "pin" -> Esc.dec(v).takeIf { it.startsWith("/") }?.let { val n = FsPath.normalize(it); if (n !in pins) pins.add(n) }
                "sort" -> {
                    val f = v.split(',')
                    val key = SortKey.values().firstOrNull { it.name == f.getOrNull(0) } ?: SortKey.NAME
                    sort = SortSpec(key, f.getOrNull(1) == "desc", f.getOrNull(2) != "mixed")
                }
            }
        }
        return Prefs04(pins.takeLast(HostPrefs.MAX_PINS), hidden, sort, grid, last)
    }

    /** A prefs value exactly as Consolu 0.4.0 wrote it (HostPrefs.encode of vc31). */
    private val blob04 = "v1\nhidden=1\nsort=MODIFIED,desc,mixed\ngrid=1\nlast=/var/log\npin=/etc/nginx\npin=/home/consolu/ws-fixtures/proj-dirty\n" +
        "pin=/srv/a\\eb\n"

    @Test fun prefsCompatOld04BlobLoadsUnchanged() {
        val p = HostPrefs.decode(blob04)
        assertEquals(listOf("/etc/nginx", "/home/consolu/ws-fixtures/proj-dirty", "/srv/a=b"), p.pinned)
        assertTrue(p.showHidden); assertTrue(p.grid); assertEquals("/var/log", p.lastPath)
        assertEquals(SortSpec(SortKey.MODIFIED, true, false), p.sort)
        assertTrue(p.labels.isEmpty())
        assertEquals(listOf(Project("/etc/nginx", null), Project("/home/consolu/ws-fixtures/proj-dirty", null), Project("/srv/a=b", null)), p.projects())
        assertEquals("no label = byte-identical to 0.4", blob04, p.encode())
    }

    @Test fun prefsCompatNewBlobStillLoadsIn04() {
        val p = HostPrefs.decode(blob04).withLabel("/etc/nginx", "Web 前台").withLabel("/srv/a=b", "a\tb ok?") // 2nd refused (tab)
        assertEquals(mapOf("/etc/nginx" to "Web 前台"), p.labels)
        val blob = p.encode()
        assertTrue(blob.startsWith(blob04))         // the 0.4 lines first, unchanged; label lines appended after them
        assertTrue(blob.contains("label=/etc/nginx\tWeb 前台\n"))
        val old = decode04(blob)
        assertEquals(p.pinned, old.pinned)
        assertEquals(Prefs04(p.pinned, p.showHidden, p.sort, p.grid, p.lastPath), old)
        assertEquals(p, HostPrefs.decode(blob))
    }

    @Test fun labelRoundTripOddPathsAndText() {
        var p = HostPrefs()
        val paths = listOf("/srv/a=b", "/srv/tab\there", "/srv/back\\slash", "/srv/新 資料夾", "/srv/emoji 😀")
        for (x in paths) p = p.togglePin(x)
        p = p.withLabel("/srv/a=b", "x=y").withLabel("/srv/tab\there", "Tab 專案").withLabel("/srv/back\\slash", "\\ back")
            .withLabel("/srv/新 資料夾", "新").withLabel("/srv/emoji 😀", "😀".repeat(32))
        assertEquals(5, p.labels.size)
        assertEquals(p, HostPrefs.decode(p.encode()))
        assertEquals("x=y", HostPrefs.decode(p.encode()).labelOf("/srv/a=b"))
    }

    @Test fun labelEdits() {
        var p = HostPrefs().togglePin("/etc/nginx")
        assertEquals(p, p.withLabel("/srv/not-pinned", "x"))           // unpinned: unchanged
        assertEquals(p, p.withLabel("/etc/nginx", "a".repeat(33)))      // too long: unchanged
        assertEquals(p, p.withLabel("/etc/nginx", "a\u202Eb"))          // hidden char: unchanged
        p = p.withLabel("/etc/nginx/", "  Web  ")
        assertEquals("Web", p.labelOf("/etc/nginx"))
        p = p.withLabel("/etc/nginx", "   ")
        assertNull(p.labelOf("/etc/nginx"))
        p = p.withLabel("/etc/nginx", "Web")
        p = p.togglePin("/etc/nginx")                                   // unpin drops the label
        assertTrue(p.labels.isEmpty())
        p = p.togglePin("/etc/nginx")
        assertNull("re-pin starts without a label", p.labelOf("/etc/nginx"))
        p = p.withLabel("/etc/nginx", "Oldest")
        for (i in 1..HostPrefs.MAX_PINS) p = p.togglePin("/p$i")       // pushes /etc/nginx out
        assertFalse(p.isPinned("/etc/nginx"))
        assertTrue(p.labels.isEmpty())
        assertEquals(HostPrefs.MAX_PINS, p.projects().size)
    }

    @Test fun decodeDropsBadLabelLines() {
        val s = "v1\npin=/a\npin=/b\npin=/c//d/\n" +
            "label=/a\tAlpha\n" +                  // ok
            "label=/zz\tOrphan\n" +                // not pinned
            "label=/b\tevil\\u202E\n" +            // literal text, fine as typed (no real U+202E)
            "label=/b\tbad\u202Ebidi\n" +          // real U+202E: dropped (the earlier /b label stays)
            "label=relative\tR\n" +                // relative path
            "label=/a\n" +                         // no tab
            "label=\tNoPath\n" +                   // empty path
            "label=/c/d\t" + "x".repeat(33) + "\n" + // too long
            "label=/c/d/\t  Spaced  \n"            // normalized path + trimmed
        val p = HostPrefs.decode(s)
        assertEquals(listOf("/a", "/b", "/c/d"), p.pinned)
        assertEquals(mapOf("/a" to "Alpha", "/b" to "evil\\u202E", "/c/d" to "Spaced"), p.labels)
    }
}
