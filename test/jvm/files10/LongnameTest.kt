package com.lulabs.consolu.files10test

import com.lulabs.consolu.core.sftp.SftpLongname
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** files10 (P-3): SftpLongname (no regex per READDIR entry) reads the same owner/group as the vc38 split. */
class LongnameTest {
    private fun same(l: String) {
        val old = Ref.ownerGroup(l)
        val new = SftpLongname.ownerGroup(l)
        assertEquals("<$l>", old, new?.let { it.owner to it.group })
    }

    @Test fun fixedCases() {
        val cases = listOf(
            "-rw-r--r--    1 root     adm          812 Nov  9 14:05 nginx.conf",
            "drwxr-xr-x    2 demo     demo        4096 Jan  1  2025 conf.d",
            "lrwxrwxrwx    1 root     root          11 Nov  9 14:05 link -> /etc/hosts",
            "  -rw-r--r-- 1 1000 1000 0 Nov 9 14:05 lead-space",
            "-rw-r--r--\t1\troot\twheel\t5\tNov\t9\t14:05\ttabs",
            "-rw-r--r-- 1 root adm",               // 4 fields: no owner
            "-rw-r--r-- 1 root adm 5",             // 5 fields: owner
            "-rw-r--r-- 1 root",                   // 3 fields
            "-rw-r--r-x+ 1 www-data www-data 9 Nov 9 14:05 acl",
            "Drw------- 1 a b 0 x",                // Solaris door
            "?rw-r--r-- 1 root root 0 x",          // unknown type char
            "-rw-r--r 1 root root 0 x",            // 9-char mode
            "", " ", "\t\n", "nginx.conf",
            "-rw-r--r--\u00A01 root adm 5 Nov 9 n",  // NBSP is not \\s: one field fewer
            "\u00A0-rw-r--r-- 1 root adm 5 Nov 9 n\u00A0", // NBSP trimmed at the ends (isWhitespace)
            "-rw-r--r--  1 使用者 群組 5 Nov 9 名稱",
            "-rw-r--r--\u000B1\u000Croot\radm\n5 x",
            "crw-rw-rw- 1 root root 1, 3 Nov 9 null",
        )
        for (c in cases) same(c)
        assertEquals("adm", SftpLongname.ownerGroup(cases[0])!!.group)
        assertEquals("demo", SftpLongname.ownerGroup(cases[1])!!.owner)
        assertNull(SftpLongname.ownerGroup(cases[5]))
    }

    @Test fun generatedCasesMatch() {
        val r = Synth.Rnd(42)
        val parts = listOf("-rw-r--r--", "drwxr-xr-x", "lrwxrwxrwx", "-rw-r--r--.", "x", "", "1", "12", "root", "adm", "www-data",
            "1000", "使用者", "Nov", " 9", "14:05", "2025", "name with  spaces", "\u00A0", "a\tb")
        val seps = listOf(" ", "  ", "\t", " \t ", "\u00A0", "\u3000", "\n", "")
        var n = 0
        repeat(20_000) {
            val sb = StringBuilder()
            if (r.next(5) == 0) sb.append(seps[r.next(seps.size)])
            repeat(r.next(10)) { k -> if (k > 0) sb.append(seps[r.next(seps.size)]); sb.append(parts[r.next(parts.size)]) }
            if (r.next(5) == 0) sb.append(seps[r.next(seps.size)])
            same(sb.toString()); n++
        }
        assertEquals(20_000, n)
    }
}
