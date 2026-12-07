package com.lulabs.consolu.ui.files.model

import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal fun f(name: String, size: Long = 100, mtime: Long = 1_000, dir: String = "/srv", mode: Int = 0x1A4) =
    RemoteEntry(name, "$dir/$name", EntryType.FILE, size, mtime, 0x8000 or mode, 0, 0, "root", "root")
internal fun d(name: String, mtime: Long = 1_000, dir: String = "/srv") =
    RemoteEntry(name, "$dir/$name", EntryType.DIRECTORY, 4096, mtime, 0x4000 or 0x1ED, 0, 0, "root", "root")
internal fun l(name: String, target: EntryType?, dir: String = "/srv") =
    RemoteEntry(name, "$dir/$name", EntryType.SYMLINK, 12, 1_000, 0xA000 or 0x1FF, 0, 0, "root", "root",
        linkTarget = "/x", linkTargetType = target)

class ListingTest {
    private fun names(l: List<RemoteEntry>) = l.map { it.name }

    @Test fun naturalOrderIsCaseInsensitiveAndNumeric() {
        val s = listOf("file10", "File2", "file1", "file02", "a", "B").sortedWith(Comparator(Listing::naturalCompare))
        assertEquals(listOf("a", "B", "file1", "File2", "file02", "file10"), s)
    }

    @Test fun foldersFirstInBothDirectionsAndDirSymlinksCountAsFolders() {
        val list = listOf(f("zeta.conf"), d("conf.d"), f("alpha.conf"), l("sites-enabled", EntryType.DIRECTORY), d("ssl"))
        assertEquals(listOf("conf.d", "sites-enabled", "ssl", "alpha.conf", "zeta.conf"), names(Listing.sort(list, SortSpec())))
        assertEquals(listOf("ssl", "sites-enabled", "conf.d", "zeta.conf", "alpha.conf"),
            names(Listing.sort(list, SortSpec(SortKey.NAME, descending = true))))
        // folders-first off: plain name order
        assertEquals(listOf("alpha.conf", "conf.d", "sites-enabled", "ssl", "zeta.conf"),
            names(Listing.sort(list, SortSpec(foldersFirst = false))))
    }

    @Test fun leadingDotIgnoredForNameOrder() {
        val list = listOf(f("zz"), f(".env"), f("env.example"), f(".bashrc"), f("app.py"))
        assertEquals(listOf("app.py", ".bashrc", ".env", "env.example", "zz"), names(Listing.sort(list, SortSpec())))
    }

    @Test fun sizeSortKeepsFoldersByNameAndFilesBySize() {
        val list = listOf(f("small", 10), d("b"), f("big", 9_000), d("a"), f("mid", 500), f("mid2", 500))
        assertEquals(listOf("a", "b", "big", "mid", "mid2", "small"), names(Listing.sort(list, SortSpec(SortKey.SIZE, true))))
        assertEquals(listOf("a", "b", "small", "mid", "mid2", "big"), names(Listing.sort(list, SortSpec(SortKey.SIZE, false))))
    }

    @Test fun modifiedAndTypeSorts() {
        val list = listOf(f("a.yml", mtime = 30), f("b.conf", mtime = 10), f("c.conf", mtime = 20), f("d.tar.gz", mtime = 5))
        assertEquals(listOf("a.yml", "c.conf", "b.conf", "d.tar.gz"), names(Listing.sort(list, SortSpec(SortKey.MODIFIED, true))))
        assertEquals(listOf("b.conf", "c.conf", "d.tar.gz", "a.yml"), names(Listing.sort(list, SortSpec(SortKey.TYPE))))
    }

    @Test fun tapFlipsOrPicksNaturalDirection() {
        val s = SortSpec()
        assertTrue(s.tap(SortKey.NAME).descending)
        assertEquals(SortSpec(SortKey.MODIFIED, true), s.tap(SortKey.MODIFIED))
        assertEquals(SortSpec(SortKey.SIZE, true), s.tap(SortKey.SIZE))
        assertEquals(SortSpec(SortKey.TYPE, false), s.tap(SortKey.TYPE))
        assertFalse(s.tap(SortKey.MODIFIED).tap(SortKey.MODIFIED).descending)
    }

    @Test fun filterSubstringGlobAndHidden() {
        val list = listOf(f("nginx.conf"), f("NGINX.bak"), f(".env"), f("mime.types"), d(".git"), f("sites.conf"))
        assertEquals(listOf("nginx.conf", "NGINX.bak"), names(Listing.filter(list, "nginx", false)))
        assertEquals(listOf("nginx.conf", "sites.conf"), names(Listing.filter(list, "*.conf", false)))
        assertEquals(listOf("nginx.conf", "NGINX.bak", "mime.types", "sites.conf"), names(Listing.filter(list, "", false)))
        assertEquals(6, Listing.filter(list, "", true).size)
        // typing a dot-name finds hidden entries even with hidden off
        assertEquals(listOf(".env"), names(Listing.filter(list, ".env", false)))
        assertEquals(listOf("mime.types"), names(Listing.filter(list, "m?me*", false)))
        // regex metacharacters in a query are literal
        assertEquals(0, Listing.filter(list, "(", true).size)
        assertEquals(listOf("nginx.conf", "sites.conf"), names(Listing.filter(list, "  .conf ", false)))
    }

    @Test fun viewCountsAndIndex() {
        val all = listOf(f("a"), f(".h1"), d(".h2"), d("dir"))
        val shown = Listing.view(all, SortSpec(), "", false)
        assertEquals(listOf("dir", "a"), names(shown))
        val c = Listing.counts(all, shown)
        assertEquals(Listing.Counts(2, 2, 1, 1), c)
        assertEquals(1, Listing.indexOf(shown, "/srv/a"))
        assertEquals(-1, Listing.indexOf(shown, "/srv/zz"))
    }

    @Test fun extensions() {
        assertEquals("tar.gz", Listing.extension("backup.tar.gz"))
        assertEquals("conf", Listing.extension("nginx.conf"))
        assertEquals("", Listing.extension(".bashrc"))
        assertEquals("", Listing.extension("Makefile"))
        assertEquals("", Listing.extension("trailing."))
        assertEquals("gz", Listing.extension("access.log.1.gz"))
    }

    @Test fun progressiveBufferRateLimits() {
        val b = ListingBuffer(100)
        assertTrue(b.add(listOf(f("a")), 0))
        assertFalse(b.add(listOf(f("b")), 50))
        assertTrue(b.add(listOf(f("c")), 120))
        assertEquals(3, b.size)
        b.finish(listOf(f("x")))
        assertTrue(b.complete)
        assertEquals(listOf("x"), names(b.snapshot()))
    }

    @Test fun fiveThousandEntriesSortFast() {
        val list = (0 until 5000).map { if (it % 7 == 0) d("dir$it") else f("file$it.conf", size = (it * 37L) % 9000, mtime = it.toLong()) }.shuffled(java.util.Random(7))
        val t = System.nanoTime()
        repeat(5) { Listing.view(list, SortSpec(), "conf", false) }
        val ms = (System.nanoTime() - t) / 5_000_000
        val v = Listing.view(list, SortSpec(), "", false)
        assertEquals("dir0", v.first().name)
        assertEquals(5000, v.size)
        println("   5k view (filter+sort) avg ${ms} ms")
        assertTrue("5k view took $ms ms", ms < 400)
    }
}

class PathAndCrumbTest {
    @Test fun normalizeJoinParentName() {
        assertEquals("/a/b/d", FsPath.normalize("/a//b/./c/../d/"))
        assertEquals("/", FsPath.normalize("/../.."))
        assertEquals("/home/u/x", FsPath.normalize("x", "/home/u"))
        assertEquals("/etc/nginx", FsPath.join("/etc", "nginx"))
        assertEquals("/nginx", FsPath.join("/", "nginx"))
        assertEquals("/etc", FsPath.parent("/etc/nginx"))
        assertEquals("/", FsPath.parent("/etc"))
        assertEquals("/", FsPath.parent("/"))
        assertEquals("nginx", FsPath.name("/etc/nginx/"))
        assertEquals("", FsPath.name("/"))
    }

    @Test fun withinEtcAndTilde() {
        assertTrue(FsPath.isUnderEtc("/etc"))
        assertTrue(FsPath.isUnderEtc("/etc/nginx/sites-available/default"))
        assertTrue(FsPath.isUnderEtc("/etc/../etc/hosts"))
        assertFalse(FsPath.isUnderEtc("/etcetera/x"))
        assertFalse(FsPath.isUnderEtc("/home/u/etc/x"))
        assertEquals("~/apps", FsPath.tilde("/home/u/apps", "/home/u"))
        assertEquals("~", FsPath.tilde("/home/u", "/home/u/"))
        assertEquals("/home/uu", FsPath.tilde("/home/uu", "/home/u"))
        assertTrue(FsPath.isSelfOrDescendant("/a/b/c", "/a/b"))
        assertFalse(FsPath.isSelfOrDescendant("/a/bc", "/a/b"))
    }

    @Test fun crumbsAndCollapse() {
        val c = Crumbs.of("/etc/nginx/sites-available")
        assertEquals(listOf("/", "etc", "nginx", "sites-available"), c.map { it.label })
        assertEquals("/etc/nginx", c[2].path)
        assertTrue(c[0].isRoot)
        assertEquals(1, Crumbs.of("/").size)
        val deep = Crumbs.of("/var/lib/docker/volumes/app_data/_data")
        val k = Crumbs.collapse(deep, 4)
        assertEquals(listOf("/", "…", "app_data", "_data"), k.map { it.label })
        assertEquals(listOf("var", "lib", "docker", "volumes"), k[1].hidden.map { it.label })
        assertEquals("/var/lib/docker/volumes", k[1].path)
        assertEquals(deep, Crumbs.collapse(deep, 10))
        assertEquals("_data", Crumbs.collapse(deep, 2).last().label) // current always last
    }

    // fix10 RC9-E04: the terminal passes the prompt's "~" form; Files expands it with the SFTP home.
    @Test fun expandTildeFromThePrompt() {
        assertEquals("/home/u", FsPath.expandTilde("~", "/home/u"))
        assertEquals("/home/u/samples/0.2/emu9", FsPath.expandTilde("~/samples/0.2/emu9", "/home/u"))
        assertEquals("/home/u/a", FsPath.expandTilde("~/a/", "/home/u/"))
        assertEquals("/home/etc", FsPath.expandTilde("~/../etc", "/home/u")) // normalized, never above "/"
        assertEquals("/etc/nginx", FsPath.expandTilde("/etc//nginx/", "/home/u")) // absolute: as is (normalized)
        assertEquals("/etc/nginx", FsPath.expandTilde("/etc/nginx", null))
        assertNull("home unknown: caller falls back", FsPath.expandTilde("~/x", null))
        assertNull(FsPath.expandTilde("~", ""))
        assertNull("another user's home isn't known", FsPath.expandTilde("~root/x", "/home/u"))
        assertNull(FsPath.expandTilde("relative/dir", "/home/u"))
        assertNull(FsPath.expandTilde(null, "/home/u"))
        assertNull(FsPath.expandTilde("", "/home/u"))
    }

    @Test fun fitPicksTheMostCrumbsThatFit() {
        val w = listOf(30, 50, 50, 80, 60, 90) // root .. current
        assertEquals(6, Crumbs.fit(w, 30, 400))
        assertEquals(5, Crumbs.fit(w, 30, 340)) // root + … + last 3 = 30+30+230 = 290; last 4 = 340
        assertEquals(3, Crumbs.fit(w, 30, 100))
    }
}

class PermsTest {
    @Test fun rwxAndOctal() {
        assertEquals("rw-r--r--", Perms.rwx(0x1A4)) // 0644
        assertEquals("rwxr-xr-x", Perms.rwx(0x1ED)) // 0755
        assertEquals("644", Perms.octal(0x1A4))
        assertEquals("0600".toInt(8), Perms.parseOctal("600"))
        assertEquals("0600".toInt(8), Perms.parseOctal("0600"))
        assertEquals("drwxr-xr-x", Perms.lsMode(EntryType.DIRECTORY, 0x1ED))
        assertEquals("lrwxrwxrwx", Perms.lsMode(EntryType.SYMLINK, 0x1FF))
    }

    @Test fun specialBits() {
        assertEquals("rwsr-xr-x", Perms.rwx("4755".toInt(8)))
        assertEquals("rwSr--r--", Perms.rwx("4644".toInt(8)))
        assertEquals("rwxr-sr-x", Perms.rwx("2755".toInt(8)))
        assertEquals("rwxrwxrwt", Perms.rwx("1777".toInt(8)))
        assertEquals("rwxrwxrwT", Perms.rwx("1776".toInt(8)))
        assertEquals("4755", Perms.octal("4755".toInt(8)))
        assertEquals("1777", Perms.octal("1777".toInt(8)))
    }

    @Test fun roundTripAllModes() {
        for (p in 0..0xFFF) {
            assertEquals(p, Perms.parseRwx(Perms.rwx(p)))
            assertEquals(p, Perms.parseOctal(Perms.octal(p)))
        }
    }

    @Test fun badInput() {
        for (s in listOf("", "8", "64", "6444x", "12345", "778", "-644", "abc")) assertNull(s, Perms.parseOctal(s))
        assertNull(Perms.parseRwx("rwxr-xr-"))
        assertNull(Perms.parseRwx("rwxr-xr-q"))
        assertNull(Perms.parseRwx("rwsr-xr-t".replace('s', 't'))) // t only valid for other
    }

    @Test fun bitToggles() {
        var p = 0x1A4 // 644
        p = Perms.with(p, Perms.Who.USER, Perms.Bit.EXEC, true)
        assertEquals("744", Perms.octal(p))
        p = Perms.with(p, Perms.Who.OTHER, Perms.Bit.READ, false)
        assertEquals("740", Perms.octal(p))
        p = Perms.withSpecial(p, Perms.SETGID, true)
        assertEquals("2740", Perms.octal(p))
        assertTrue(Perms.has(p, Perms.Who.GROUP, Perms.Bit.READ))
        assertFalse(Perms.has(p, Perms.Who.GROUP, Perms.Bit.WRITE))
    }

    @Test fun warnings() {
        assertEquals(listOf(Perms.Warning.WORLD_WRITABLE), Perms.warnings("644".toInt(8), "646".toInt(8), false))
        assertEquals(emptyList<Perms.Warning>(), Perms.warnings("755".toInt(8), "1777".toInt(8), true)) // /tmp-style
        assertEquals(listOf(Perms.Warning.LOSES_OWNER_READ), Perms.warnings("600".toInt(8), "200".toInt(8), false))
        assertEquals(listOf(Perms.Warning.SPECIAL_BITS), Perms.warnings("755".toInt(8), "4755".toInt(8), false))
        assertEquals(emptyList<Perms.Warning>(), Perms.warnings("4755".toInt(8), "4755".toInt(8), false))
    }
}
