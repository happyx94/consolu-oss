package com.lulabs.consolu.files10test

import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.ui.files.model.Listing
import com.lulabs.consolu.ui.files.model.SortKey
import com.lulabs.consolu.ui.files.model.SortSpec
import org.junit.Assert.assertEquals
import org.junit.Test

/** files10 (P-3): the precomputed-key sort and the allocation-free natural compare give exactly the vc38 answers. */
class SortKeysTest {
    private val specs = SortKey.values().flatMap { k -> listOf(false, true).flatMap { d -> listOf(true, false).map { ff -> SortSpec(k, d, ff) } } }

    @Test fun sameOrderAsVc38ForEverySpecOn2000And10000() {
        var checked = 0
        for (n in listOf(2_000, 10_000)) {
            val list = Synth.listing(n)
            for (s in specs) {
                assertEquals("n=$n $s", Ref.sort(list, s).map { it.path }, Listing.sort(list, s).map { it.path })
                checked++
            }
        }
        assertEquals(32, checked)
    }

    @Test fun sameOrderOnTiesAndOddNames() {
        // equal sizes / mtimes / extensions (ties fall to the name), leading zeros, zh, NBSP, empty-after-dot names
        val names = listOf("f1", "f01", "f001", "F1", "f10", "f2", ".f1", "f1.", "..", ".", "a00", "a0", "a", "日誌2", "日誌10",
            "x\u00A0copy", "x copy", "ARCHIVE.TAR.GZ", "b.tar.gz", "c.gz", "z.tar.gzx", "٣file", "٢file", "１file")
        val list = names.mapIndexed { i, n ->
            val t = if (i % 5 == 0) EntryType.DIRECTORY else EntryType.FILE
            RemoteEntry(n, "/t/$n", t, (i % 3).toLong(), (i % 2).toLong(), 0, 0, 0)
        }
        for (s in specs) assertEquals(s.toString(), Ref.sort(list, s).map { it.path }, Listing.sort(list, s).map { it.path })
        assertEquals(emptyList<RemoteEntry>(), Listing.sort(emptyList(), SortSpec()))
        assertEquals(listOf("/t/f1"), Listing.sort(list.subList(0, 1), SortSpec()).map { it.path })
    }

    @Test fun naturalCompareReturnsTheSameValues() {
        val names = Synth.listing(2_000).map { it.name } + listOf("a01", "a1", "a001b", "a1b", "0", "00", "", "9", "10", "٣", "３")
        var pairs = 0
        val r = Synth.Rnd(7)
        repeat(60_000) {
            val a = names[r.next(names.size)]; val b = names[r.next(names.size)]
            assertEquals("$a | $b", Ref.naturalCompare(a, b), Listing.naturalCompare(a, b))
            pairs++
        }
        for (a in names.takeLast(11)) for (b in names.takeLast(11)) { assertEquals("$a | $b", Ref.naturalCompare(a, b), Listing.naturalCompare(a, b)); pairs++ }
        assertEquals(60_121, pairs)
    }

    @Test fun extensionIsUnchanged() {
        val names = Synth.listing(10_000).map { it.name } + listOf("a.tar.gz", ".tar.gz", "x.TAR.XZ", "tar.gz", "a.tar.gz.", "..tar.gz", "Makefile", ".bashrc")
        for (n in names) assertEquals(n, Ref.extension(n), Listing.extension(n))
    }
}
