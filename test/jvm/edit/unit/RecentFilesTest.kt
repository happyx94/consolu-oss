package com.lulabs.consolu.edittest.unit

import com.lulabs.consolu.core.edit.RecentFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentFilesTest {
    @Test fun orderDedupeAndCap() {
        val r = RecentFiles(3)
        r.add("h1", "/a", 1); r.add("h1", "/b", 2); r.add("h1", "/c", 3)
        assertEquals(listOf("/c", "/b", "/a"), r.list("h1").map { it.first })
        r.add("h1", "/a", 4)
        assertEquals(listOf("/a", "/c", "/b"), r.list("h1").map { it.first })
        r.add("h1", "/d", 5)
        assertEquals(listOf("/d", "/a", "/c"), r.list("h1").map { it.first })
        r.add("h2", "/x", 1)
        assertEquals(setOf("h1", "h2"), r.hosts())
        r.remove("h1", "/a"); assertEquals(listOf("/d", "/c"), r.list("h1").map { it.first })
        r.remove("h2", "/x"); assertEquals(setOf("h1"), r.hosts())
        r.clear("h1"); assertTrue(r.list("h1").isEmpty()); assertTrue(r.hosts().isEmpty())
        assertEquals(20, RecentFiles().max)
    }

    @Test fun encodeDecodeRoundTrip() {
        val r = RecentFiles()
        val paths = listOf("/etc/nginx/nginx.conf", "/a b/it's", "/tab\there", "/new\nline", "/back\\slash\\t", "/中文/設定.conf", "/😀", "/cr\rx")
        for ((i, p) in paths.withIndex()) r.add("host\tid\\$i", p, 1000L + i)
        r.add("h2", "/x", 7)
        val enc = r.encode()
        assertTrue(enc.startsWith("consolu-recent v1\n"))
        assertEquals(1 + paths.size + 1, enc.trimEnd('\n').split('\n').size) // one line per entry: \n and \t are escaped
        val d = RecentFiles.decode(enc)
        assertEquals(r.hosts(), d.hosts())
        for (h in r.hosts()) assertEquals(r.list(h), d.list(h))
        assertEquals(enc, d.encode())
    }

    @Test fun damagedInputNeverThrows() {
        assertTrue(RecentFiles.decode("").hosts().isEmpty())
        assertTrue(RecentFiles.decode("other v9\nh\t1\t/p\n").hosts().isEmpty())
        val d = RecentFiles.decode("consolu-recent v1\nh\t1\t/ok\nbroken line\nh\tnotanumber\t/p\nh\t2\t/bad\\q\n\t3\t/nohost\nh\t4\t\nh\t5\t/ok2\n")
        assertEquals(listOf("/ok2", "/ok"), d.list("h").map { it.first })
        val capped = RecentFiles.decode(RecentFiles().apply { for (i in 1..30) add("h", "/p$i", i.toLong()) }.encode(), 5)
        assertEquals(listOf("/p30", "/p29", "/p28", "/p27", "/p26"), capped.list("h").map { it.first })
        assertEquals(20, RecentFiles.decode(RecentFiles(50).apply { for (i in 1..30) add("h", "/p$i", i.toLong()) }.encode()).list("h").size)
    }
}
