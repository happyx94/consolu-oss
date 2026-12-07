package com.lulabs.consolu.edittest.unit

import com.lulabs.consolu.core.edit.BackupOrigin
import com.lulabs.consolu.core.edit.RecentFiles
import com.lulabs.consolu.core.edit.SaveEngine
import com.lulabs.consolu.core.edit.SaveOptions
import com.lulabs.consolu.core.edit.TextCodec
import com.lulabs.consolu.core.edit.Validators
import com.lulabs.consolu.core.sftp.SftpPaths
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lane fix20-host (Consolu 0.4): RC18-E05 — Recent remembers each entry's root mode, stored so vc19 and older builds keep
 * every non-root entry; UX S10b — backup names carry their origin (`<stamp>-<file>.<save|restore|overwrite>.bak`) and
 * untagged (pre-0.4) backups stay listed, ordered and pruned. Synthetic paths only.
 */
class Fix20EditTest {
    /** vc19's decode: exactly 3 fields per line, else the line is skipped (RecentFiles.kt before fix20-host). */
    private fun vc19Decode(s: String): List<Triple<String, Long, String>> {
        val lines = s.split('\n')
        if (lines.isEmpty() || lines[0].trim() != "consolu-recent v1") return emptyList()
        return lines.drop(1).filter { it.isNotEmpty() }.map { it.split('\t') }.filter { it.size == 3 && it[1].toLongOrNull() != null }
            .map { Triple(it[0], it[1].toLong(), it[2]) }
    }

    @Test fun recentRootModeRoundTrip() {
        val r = RecentFiles()
        r.add("h1", "/etc/shadow.d/app.key", 300, true)
        r.add("h1", "/home/u/app.conf", 200)
        r.add("h1", "/etc/nginx/nginx.conf", 100, false)
        r.add("h2", "/root/x 中文.conf", 50, true)
        val enc = r.encode()
        assertTrue(enc.startsWith("consolu-recent v1\n"))
        val lines = enc.split('\n').drop(1).filter { it.isNotEmpty() }
        assertEquals(4, lines.size)
        assertEquals(listOf(4, 3, 3, 4), lines.map { it.split('\t').size })
        assertTrue(lines[0].endsWith("\tr")); assertFalse(lines[1].endsWith("\tr"))
        val d = RecentFiles.decode(enc)
        assertEquals(r.entries("h1"), d.entries("h1")); assertEquals(r.entries("h2"), d.entries("h2"))
        assertTrue(d.isRoot("h1", "/etc/shadow.d/app.key")); assertFalse(d.isRoot("h1", "/home/u/app.conf"))
        assertTrue(d.isRoot("h2", "/root/x 中文.conf")); assertFalse(d.isRoot("h2", "/nope")); assertFalse(d.isRoot("h9", "/x"))
        // the Pair API is unchanged
        assertEquals(listOf("/etc/shadow.d/app.key", "/home/u/app.conf", "/etc/nginx/nginx.conf"), d.list("h1").map { it.first })
    }

    @Test fun recentNoRootIsByteIdenticalToV1() {
        val r = RecentFiles(); r.add("h", "/a", 2); r.add("h", "/b\tc", 1)
        val enc = r.encode()
        assertEquals("consolu-recent v1\nh\t2\t/a\nh\t1\t/b\\tc\n", enc)
    }

    @Test fun recentOlderBuildKeepsNonRootEntries() {
        val r = RecentFiles()
        r.add("h", "/root/only", 3, true); r.add("h", "/etc/a.conf", 2); r.add("h", "/etc/b.conf", 1)
        val old = vc19Decode(r.encode())
        assertEquals(listOf("/etc/a.conf", "/etc/b.conf"), old.map { it.third }) // root line dropped, never the whole list
    }

    @Test fun recentDecodesV1AndUnknownFlags() {
        val v1 = RecentFiles.decode("consolu-recent v1\nh\t5\t/x\nh\t4\t/y\n")
        assertEquals(listOf(false, false), v1.entries("h").map { it.asRoot })
        val v2 = RecentFiles.decode("consolu-recent v2\nh\t5\t/x\tr\nh\t4\t/y\tq\nh\t3\t/z\tr\textra\nh\tbad\t/w\n")
        assertEquals(listOf("/x" to true, "/y" to false), v2.entries("h").map { it.path to it.asRoot }) // 5 fields / bad time skipped
        assertTrue(RecentFiles.decode("consolu-recent v9\nh\t5\t/x\tr\n").hosts().isEmpty())
    }

    @Test fun recentReAddTakesTheNewMode() {
        val r = RecentFiles()
        r.add("h", "/etc/x", 1, true); assertTrue(r.isRoot("h", "/etc/x"))
        r.add("h", "/etc/x", 2); assertFalse(r.isRoot("h", "/etc/x")) // 3-arg add = not root
        r.add("h", "/etc/x", 3, true); assertTrue(r.isRoot("h", "/etc/x")); assertEquals(1, r.entries("h").size)
    }

    @Test fun backupNamesCarryOrigin() {
        val st = "20261113-213000"
        assertEquals("$st-nginx.conf.save.bak", SaveEngine.backupName(st, "/etc/nginx/nginx.conf", BackupOrigin.SAVE))
        assertEquals("$st-nginx.conf.restore.bak", SaveEngine.backupName(st, "/etc/nginx/nginx.conf", BackupOrigin.RESTORE))
        assertEquals("$st-nginx.conf.overwrite.bak", SaveEngine.backupName(st, "/etc/nginx/nginx.conf", BackupOrigin.OVERWRITE))
        for (o in BackupOrigin.values()) assertEquals(o, SaveEngine.originOf(SaveEngine.backupName(st, "/etc/a b.conf", o), "/etc/a b.conf"))
        assertNull(SaveEngine.originOf("$st-nginx.conf.bak", "/etc/nginx/nginx.conf")) // untagged (vc19)
        assertNull(SaveEngine.originOf("nginx.conf.save.bak", "/etc/nginx/nginx.conf")) // no stamp
        assertNull(SaveEngine.originOf("$st-other.conf.save.bak", "/etc/nginx/nginx.conf")) // another file's name
        // a file that is itself called "x.save": its old untagged backup is not read as a tagged backup of "x"
        assertNull(SaveEngine.originOf("$st-x.save.bak", "/srv/x.save"))
        assertEquals(BackupOrigin.SAVE, SaveEngine.originOf("$st-x.save.save.bak", "/srv/x.save"))
        assertEquals(BackupOrigin.SAVE, SaveEngine.originOf("$st-x.save.bak", "/srv/x"))
        assertEquals("save restore overwrite", BackupOrigin.values().joinToString(" ") { it.tag })
    }

    @Test fun saveOverwriteRestoreTagsAndUntaggedCompat() {
        val e = Bed(); val p = "/home/consolu/t.conf"
        e.srv.file(p, b("v0\n"))
        var o = e.eng.open(p, false)
        e.t += 60_000
        val s1 = e.saved(e.eng.save(o, "v1\n", SaveOptions())); o = s1.reopened
        assertTrue(s1.backupPath!!, s1.backupPath!!.endsWith("/${SaveEngine.stamp(e.t)}-t.conf.save.bak"))
        val sub = SftpPaths.parent(s1.backupPath!!)
        // a vc19 backup (untagged), older than all of these
        val old = "$sub/${SaveEngine.stamp(e.t - 3_600_000)}-t.conf.bak"
        e.srv.file(old, b("old\n"), mode = 0x180)
        // forced save over someone else's change: their version is kept, tagged "overwrite"
        e.srv.nodes[p]!!.bytes = b("theirs\n")
        e.t += 60_000
        val f = e.saved(e.eng.save(o, "v2\n", SaveOptions(force = true))); o = f.reopened
        assertTrue(f.backupPath!!, f.backupPath!!.endsWith("-t.conf.overwrite.bak"))
        assertArrayEquals(b("theirs\n"), e.srv.bytes(f.backupPath!!))
        // restore: the replaced version is kept, tagged "restore"
        e.t += 60_000
        o = e.eng.restore(o, s1.backupPath!!)
        assertArrayEquals(b("v0\n"), e.srv.bytes(p)); assertEquals(TextCodec.sha256(b("v0\n")), o.sha256)
        val list = e.eng.backups(o)
        assertEquals(listOf(BackupOrigin.RESTORE, BackupOrigin.OVERWRITE, BackupOrigin.SAVE, null), list.map { it.origin })
        assertEquals(old, list.last().path)
        assertArrayEquals(b("v2\n"), e.srv.bytes(list[0].path))
        // the same second again: the stamp moves on even though the names differ by tag (restore took stamp(t))
        val r1 = e.saved(e.eng.save(o, "v3\n", SaveOptions()))
        val r2 = e.saved(e.eng.save(r1.reopened, "v4\n", SaveOptions()))
        assertEquals("${SaveEngine.stamp(e.t)}-t.conf.restore.bak", SftpPaths.name(list[0].path))
        assertEquals("${SaveEngine.stamp(e.t + 1000)}-t.conf.save.bak", SftpPaths.name(r1.backupPath!!))
        assertEquals("${SaveEngine.stamp(e.t + 2000)}-t.conf.save.bak", SftpPaths.name(r2.backupPath!!))
        // pruning keeps the ten newest by stamp, tagged or not: the untagged one goes first
        o = r2.reopened
        for (i in 5..9) { e.t += 60_000; o = e.saved(e.eng.save(o, "v$i\n", SaveOptions())).reopened }
        val baks = e.srv.children(sub).filter { it.endsWith(".bak") }
        assertEquals(10, baks.size)
        assertFalse(SftpPaths.name(old) in baks)
        assertTrue(baks.all { SaveEngine.originOf(it, p) != null })
    }

    /**
     * fix20-host-r (C08 13:47, D-8 under a fish login shell; testbed04 measured fish 4.6.0 turning `'g\\h'` into g\h):
     * [Validators.quote] writes every `\` (and `'`, `!`) OUTSIDE the single quotes, escaped, so no single-quoted run
     * ever holds a `\` — fish's in-quote escapes (`\\`, `\'`) have nothing to act on. Checked on exact strings and, for
     * every [ShellQuoteTest.CASES] word + the backslash set, with word models of POSIX sh and fish (the fish model
     * reproduces testbed04's measured loss for the plain `'…'` wrap, so it models the bug). The live proof is
     * EditLiveIT.fishLoginShellGetsScriptsByteExact (hopfish on the bed's hop).
     */
    @Test fun quoteIsFishSafe() {
        assertEquals("'plain text'", Validators.quote("plain text"))
        assertEquals("'g'\\\\''\\\\'h'", Validators.quote("g\\\\h"))     // g\\h  → 'g'\\''\\'h'
        assertEquals("'a'\\\\'nb'", Validators.quote("a\\nb"))              // a\nb  → 'a'\\'nb'
        assertEquals("''\\\\''\\'''", Validators.quote("\\'"))              // \'    → ''\\''\'''
        assertEquals("'c'\\\\''", Validators.quote("c\\"))                  // c\    → 'c'\\''
        val words = ShellQuoteTest.CASES + listOf("g\\\\h", "a\\nb", "c\\", "\\'x\\'", "\\\\\\", "plain text", "x\\'y'\\z!", "")
        for (w in words) {
            val q = Validators.quote(w)
            assertTrue("a backslash inside single quotes for <$w>: $q", quotedRuns(q).none { '\\' in it })
            assertEquals("POSIX sh reads <$w>", w, readPosix(q))
            assertEquals("fish reads <$w>", w, readFish(q))
        }
        // the D-8 wrap: the script sh receives is the script, under either login shell
        for (s in listOf("printf '[%s]' \"a b\" 'c\$d' \"e'f\" 'g\\\\h' \"中文 x\"; echo", "printf '%s|' 'a\\nb' 'c\\'; echo")) {
            val word = Validators.wrap(s, false).removePrefix("sh -c ")
            assertEquals(s, readFish(word)); assertEquals(s, readPosix(word))
        }
        // the model reproduces testbed04's measurement for the plain wrap (only ' escaped): fish loses one backslash
        val naive = "'" + "'g\\\\h'".replace("'", "'\\''") + "'"
        assertEquals("'g\\h'", readFish(naive)); assertEquals("'g\\\\h'", readPosix(naive))
    }

    /** The single-quoted runs of a word made only of '…' runs and \x escapes. */
    private fun quotedRuns(w: String): List<String> {
        val out = ArrayList<String>(); var i = 0
        while (i < w.length) when (w[i]) {
            '\'' -> { val j = w.indexOf('\'', i + 1); require(j > 0) { "unterminated quote in $w" }; out += w.substring(i + 1, j); i = j + 1 }
            '\\' -> i += 2
            else -> i++
        }
        return out
    }

    /** POSIX sh word model: '…' is literal, \x outside quotes is x, other chars as is (no expansions in these words). */
    private fun readPosix(w: String): String {
        val sb = StringBuilder(); var i = 0
        while (i < w.length) when (w[i]) {
            '\'' -> { val j = w.indexOf('\'', i + 1); require(j > 0) { "unterminated quote in $w" }; sb.append(w, i + 1, j); i = j + 1 }
            '\\' -> { require(i + 1 < w.length) { "trailing backslash in $w" }; sb.append(w[i + 1]); i += 2 }
            else -> { sb.append(w[i]); i++ }
        }
        return sb.toString()
    }

    /**
     * fish word model (fish docs, "Quotes"): inside '…' only \\ → \ and \' → ' are escapes (any other \x stays \x);
     * outside, \\ \' and \! are the char itself (the outside escapes quote() uses; `\!` measured by the sec-0.3 reviewer).
     */
    private fun readFish(w: String): String {
        val sb = StringBuilder(); var i = 0
        while (i < w.length) {
            val c = w[i]
            if (c == '\'') {
                i++
                while (true) {
                    require(i < w.length) { "unterminated quote in $w" }
                    val d = w[i]
                    if (d == '\'') { i++; break }
                    if (d == '\\' && i + 1 < w.length && (w[i + 1] == '\\' || w[i + 1] == '\'')) { sb.append(w[i + 1]); i += 2; continue }
                    sb.append(d); i++
                }
            } else if (c == '\\') {
                require(i + 1 < w.length && w[i + 1] in "\\'!") { "fish escape outside quotes not modelled: $w" }
                sb.append(w[i + 1]); i += 2
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }
}
