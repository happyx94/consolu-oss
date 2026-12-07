package com.lulabs.consolu.edittest.unit

import com.lulabs.consolu.core.edit.Block
import com.lulabs.consolu.core.edit.ConflictKind
import com.lulabs.consolu.core.edit.SaveEngine
import com.lulabs.consolu.core.edit.SaveOptions
import com.lulabs.consolu.core.edit.Step
import com.lulabs.consolu.core.edit.StepId
import com.lulabs.consolu.core.edit.StepStatus
import com.lulabs.consolu.core.edit.Validators
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.SftpPaths
import com.lulabs.consolu.edittest.Metrics
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Lane saveux03 (vc17, C06-approved): SaveResult.Blocked.conflict is set at every CONFLICT site of SaveEngine — the 5
 * CONFLICT-step cases and the 6 driftSince sites (its type-change site has 3 branches) — and is null for other blocks;
 * plus the two read-only calls added for the save sheet: SaveEngine.check (S5 re-check) and readBackup (S10 View).
 */
class ConflictKindTest {
    private val p = "/home/consolu/app.conf"

    @Test fun conflictStepSitesSetTheirKind() {
        val cases = listOf<Triple<ConflictKind, String, (Bed) -> Unit>>(
            Triple(ConflictKind.CHANGED, "Changed on the server since you opened it.") { e -> e.srv.nodes[p]!!.bytes = b("theirs\n") },
            Triple(ConflictKind.REMOVED, "The file is no longer on the server.") { e -> e.srv.nodes.remove(p) },
            Triple(ConflictKind.REPLACED_BY_LINK, "The file was replaced by a link since you opened it.") { e -> e.srv.nodes.remove(p); e.srv.link(p, "decoy.txt") },
            Triple(ConflictKind.NOT_A_FILE, "The file was replaced by something that isn't a regular file.") { e -> e.srv.nodes.remove(p); e.srv.dir(p, 0x1ED, 1000, 1000) },
        )
        var n = 0
        for ((kind, why, change) in cases) {
            val e = Bed(); e.srv.file(p, b("mine\n")); e.srv.file("/home/consolu/decoy.txt", b("DECOY\n"))
            val o = e.eng.open(p, false)
            change(e)
            val r = e.blocked(e.eng.save(o, "edited\n", SaveOptions()))
            assertEquals(why, Block.CONFLICT, r.reason); assertEquals(why, why, r.message)
            assertEquals(why, kind, r.conflict)
            assertEquals(why, StepId.CONFLICT, r.steps.last().id)
            n++
        }
        // the link the user opened now points to another file
        val e = Bed()
        e.srv.dir("/home/consolu/real", 0x1ED, 1000, 1000)
        e.srv.file("/home/consolu/real/target.conf", b("t1\n")); e.srv.file("/home/consolu/real/other.conf", b("o1\n"))
        e.srv.link("/home/consolu/link.conf", "real/target.conf")
        val o = e.eng.open("/home/consolu/link.conf", false)
        e.srv.nodes["/home/consolu/link.conf"]!!.link = "real/other.conf"
        val r = e.blocked(e.eng.save(o, "t3\n", SaveOptions()))
        assertEquals(Block.CONFLICT, r.reason); assertEquals("The link now points somewhere else.", r.message)
        assertEquals(ConflictKind.LINK_MOVED, r.conflict)
        n++
        assertEquals(5, n)
        Metrics.num("edit.conflict_kind.conflict_step_sites", n)
    }

    @Test fun driftSitesSetTheirKind() {
        class Case(val what: String, val kind: ConflictKind, val why: String, val force: Boolean, val before: (Bed) -> Unit, val change: (Bed) -> Unit)
        val big = ByteArray(SaveEngine.REHASH_MAX + 10) { 'x'.code.toByte() }
        val cases = listOf(
            Case("re-read differs", ConflictKind.CHANGED, "The file changed on the server while saving.", false, {}) { e -> e.srv.nodes[p]!!.bytes = b("W2\n") },
            Case("grew past the re-read limit (size/mtime)", ConflictKind.CHANGED, "The file changed on the server while saving.", false, {}) { e -> e.srv.nodes[p]!!.bytes = big },
            Case("replaced by a link", ConflictKind.REPLACED_BY_LINK, "The file was replaced by a link while saving.", false, {}) { e -> e.srv.nodes.remove(p); e.srv.link(p, "/home/consolu/decoy.txt") },
            Case("replaced by a folder", ConflictKind.NOT_A_FILE, "The file was replaced on the server while saving.", false, {}) { e -> e.srv.nodes.remove(p); e.srv.dir(p, 0x1ED, 1000, 1000) },
            Case("removed", ConflictKind.REMOVED, "The file was removed from the server while saving.", false, {}) { e -> e.srv.nodes.remove(p) },
            Case("chmod", ConflictKind.OWNER_MODE, "The file's owner or permissions changed on the server while saving.", false, {}) { e -> e.srv.nodes[p]!!.mode = 0x1B6 },
            Case("appeared (forced re-create)", ConflictKind.APPEARED, "A file appeared at this path on the server while saving.", true,
                { e -> e.srv.nodes.remove(p) }) { e -> e.srv.file(p, b("someone\n")) },
            Case("a file replaced the folder (forced)", ConflictKind.CHANGED, "The file was replaced on the server while saving.", true,
                { e -> e.srv.nodes.remove(p); e.srv.dir(p, 0x1ED, 1000, 1000) }) { e -> e.srv.nodes.remove(p); e.srv.file(p, b("file again\n")) },
        )
        var n = 0
        for (c in cases) {
            val e = Bed(); e.srv.file(p, b("w1\n")); e.srv.file("/home/consolu/decoy.txt", b("DECOY\n"))
            val o = e.eng.open(p, false)
            c.before(e)
            val r = e.blocked(e.eng.save(o, "edited\n", SaveOptions(force = c.force, backup = !c.force)) { id -> if (id == StepId.WRITE) c.change(e) })
            assertEquals(c.what, Block.CONFLICT, r.reason); assertEquals(c.what, c.why, r.message)
            assertEquals(c.what, c.kind, r.conflict)
            assertEquals(c.what, StepId.WRITE, r.steps.last().id)
            assertArrayEquals(c.what, b("DECOY\n"), e.srv.bytes("/home/consolu/decoy.txt"))
            n++
        }
        assertEquals(8, n)
        Metrics.num("edit.conflict_kind.drift_cases", n)
    }

    @Test fun otherBlocksAndSavesHaveNoKind() {
        val e = Bed(); e.srv.file(p, b("a\n"))
        val o = e.eng.open(p, false)
        val r = e.blocked(e.eng.save(o, "b\n", SaveOptions(localCheck = Step(StepId.LOCAL_CHECK, StepStatus.FAILED, 0, null, null, "bad"))))
        assertTrue("${r.reason}", r.reason != Block.CONFLICT)
        assertNull(r.conflict)
        e.saved(e.eng.save(o, "b\n", SaveOptions()))
    }

    @Test fun checkRunsThePostSaveChecksAndWritesNothing() {
        val q = "/etc/nginx/nginx.conf"
        val e = Bed(); e.srv.file(q, b("events {}\nhttp {\n  server { listen 80; }\n}\n"), uid = 0, gid = 0)
        val o = e.eng.open(q, true)
        val specs = Validators.pickFor(o)
        fun opts(over: Map<String, String> = emptyMap()) = SaveOptions(checks = specs, commandOverrides = over, sudoForChecks = Validators.checksNeedSudo(o, specs))
        val w0 = e.srv.writes.size
        val good = e.eng.check(o, opts())
        assertEquals(1, good.size)
        assertEquals(StepStatus.OK, good[0].status); assertEquals(StepId.POST_CHECK, good[0].id); assertEquals("nginx -t passed.", good[0].detail)
        // a bad file on the server: the same step save()'s POST_CHECK reports
        val saved = e.saved(e.eng.save(o, "events {}\nhttp {\n  server { proxy_passs x; }\n}\n", opts()))
        val post = saved.steps.single { it.id == StepId.POST_CHECK }
        val w1 = e.srv.writes.size
        val again = e.eng.check(saved.reopened, opts()).single()
        assertEquals(StepStatus.FAILED, post.status)
        assertEquals(post.status, again.status); assertEquals(post.command, again.command); assertEquals(post.output, again.output)
        assertEquals(post.detail, again.detail); assertEquals(post.exit, again.exit); assertEquals(post.validatorId, again.validatorId)
        // an override is used as typed
        assertEquals("nginx -t -q", e.eng.check(saved.reopened, opts(mapOf("nginx" to "nginx -t -q"))).single().command)
        assertEquals("check writes nothing", w1, e.srv.writes.size)
        assertTrue(w1 > w0)
        // pre-save checks (sshd: on a temp copy before writing) are not re-run
        assertTrue(e.eng.check(o, SaveOptions(checks = listOf(Validators.SSHD))).isEmpty())
        // no connection → IOException, nothing written
        e.ex.fail = java.io.IOException("Not connected")
        try { e.eng.check(saved.reopened, opts()); fail("expected IOException") } catch (_: java.io.IOException) {}
    }

    @Test fun readBackupUsesRestoresGatesAndWritesNothing() {
        val e = Bed(); e.srv.file(p, b("v1\n"))
        val s1 = e.saved(e.eng.save(e.eng.open(p, false), "v2\n", SaveOptions()))
        e.t += 5000
        val s2 = e.saved(e.eng.save(s1.reopened, "v3\n", SaveOptions()))
        val items = e.eng.backups(s2.reopened)
        assertEquals(2, items.size)
        val w0 = e.srv.writes.size
        for (it in items) assertArrayEquals(it.path, e.srv.bytes(it.path), e.eng.readBackup(s2.reopened, it.path))
        assertNull("over the limit → null", e.eng.readBackup(s2.reopened, items[0].path, 2))
        fun refused(path: String): Throwable? = try { e.eng.readBackup(s2.reopened, path); null } catch (t: Throwable) { t }
        assertTrue("foreign path", refused("/etc/passwd") is IllegalArgumentException)
        assertTrue("not a backup name", refused(items[0].path + "x") is IllegalArgumentException)
        assertTrue("dot-dot", refused(SftpPaths.parent(items[0].path) + "/../x/20250101-000000-app.conf.bak") is IllegalArgumentException)
        // a backup turned into a link is never read through
        val victim = items[1].path
        val node = e.srv.nodes[victim]!!
        e.srv.nodes.remove(victim); e.srv.link(victim, p)
        val t = refused(victim)
        assertTrue("$t", t is FsException && t.error == FsError.FAILURE)
        e.srv.nodes[victim] = node
        assertNotNull(e.eng.readBackup(s2.reopened, victim))
        assertEquals("readBackup writes nothing", w0, e.srv.writes.size)
        Metrics.num("edit.read_backup.gates_checked", 5)
    }
}
