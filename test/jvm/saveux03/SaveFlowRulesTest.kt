package com.lulabs.consolu.saveux03test

import com.lulabs.consolu.core.edit.Block
import com.lulabs.consolu.core.edit.CheckMode
import com.lulabs.consolu.core.edit.ConflictKind
import com.lulabs.consolu.core.edit.Opened
import com.lulabs.consolu.core.edit.SaveEngine
import com.lulabs.consolu.core.edit.SaveOptions
import com.lulabs.consolu.core.edit.SaveResult
import com.lulabs.consolu.core.edit.Step
import com.lulabs.consolu.core.edit.StepId
import com.lulabs.consolu.core.edit.StepStatus
import com.lulabs.consolu.core.edit.Validators
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.SftpPaths
import com.lulabs.consolu.edittest.unit.FakeExec
import com.lulabs.consolu.edittest.unit.FakeFs
import com.lulabs.consolu.edittest.unit.FakeServer
import com.lulabs.consolu.ui.edit.save.BackupRead
import com.lulabs.consolu.ui.edit.save.ConflictReason
import com.lulabs.consolu.ui.edit.save.ConflictRules
import com.lulabs.consolu.ui.edit.save.Recheck
import com.lulabs.consolu.ui.edit.save.RestoreRules
import com.lulabs.consolu.ui.edit.save.SaveRules
import java.io.IOException

/*
 * Lane saveux03: the save flow's pure rules on the REAL SaveEngine + the edit suite's FakeServer / FakeFs / FakeExec.
 * Plain main (no JUnit): prints one line per failed check and a TOTAL line; exit 1 on any failure.
 */

private var checks = 0
private var failed = 0
private fun ok(what: String, cond: Boolean, detail: () -> String = { "" }) {
    checks++
    if (!cond) { failed++; println("FAIL $what ${detail()}") }
}
private fun b(s: String) = s.toByteArray(Charsets.UTF_8)

private class Bed {
    val srv = FakeServer()
    val user = FakeFs(srv, 1000, false, "/home/consolu")
    val root = FakeFs(srv, 0, true, "/root")
    val ex = FakeExec(srv)
    var t = 1_763_000_000_000L
    val eng = SaveEngine(user, ex, "/home/consolu", "consolu", { t }, root)

    init {
        srv.dir("/home/consolu", 0x1ED, 1000, 1000)
        srv.dir("/tmp", 0x3FF)
        srv.dir("/root", 0x1C0)
        srv.dir("/etc/nginx"); srv.dir("/var/backups")
        srv.rootOnly += listOf("/etc", "/root", "/var")
        ex.tools["nginx"] = { _, sudo ->
            if (!sudo) FakeExec.out(1, stderr = "nginx: [alert] could not open error log file: open() \"/var/lib/nginx/logs/error.log\" failed (13: Permission denied)\n")
            else if (String(srv.bytes("/etc/nginx/nginx.conf")).contains("proxy_passs"))
                FakeExec.out(1, stderr = "nginx: [emerg] unknown directive \"proxy_passs\" in /etc/nginx/nginx.conf:3\nnginx: configuration file /etc/nginx/nginx.conf test failed\n")
            else FakeExec.out(0, stderr = "nginx: the configuration file /etc/nginx/nginx.conf syntax is ok\nnginx: configuration file /etc/nginx/nginx.conf test is successful\n")
        }
    }
}

private val seen = HashSet<String>()

private fun blocked(what: String, r: SaveResult): SaveResult.Blocked? {
    ok("$what: blocked as CONFLICT", r is SaveResult.Blocked && r.reason == Block.CONFLICT) { "got $r ${(r as? SaveResult.Blocked)?.message}" }
    val bl = r as? SaveResult.Blocked ?: return null
    seen += bl.message
    ok("$what: sentence is a known one (fallback stays complete)", bl.message in ConflictRules.MESSAGES || bl.message == ConflictRules.REPLACED_WHILE_SAVING) { "'${bl.message}'" }
    ok("$what: engine sets ConflictKind", bl.conflict != null)
    ok("$what: kind and sentence fallback agree", bl.conflict == null || ConflictRules.reason(bl.message, bl.theirs).name == bl.conflict!!.name) {
        "${bl.conflict} vs ${ConflictRules.reason(bl.message, bl.theirs)}" }
    return bl
}

private fun expectPlan(what: String, bl: SaveResult.Blocked, o: Opened, reason: ConflictReason, view: Boolean, overwrite: Boolean,
                       saveAgain: Boolean, saveOwner: Boolean, reload: Boolean) {
    val r = ConflictRules.reason(bl.conflict, bl.message, bl.theirs)
    val p = ConflictRules.plan(r, bl.theirs, o.bytes)
    ok("$what: reason", p.reason == reason) { "got ${p.reason} from '${bl.message}'" }
    ok("$what: plan", p.view == view && p.overwrite == overwrite && p.saveAgain == saveAgain && p.saveOwner == saveOwner && p.reload == reload) { "$p" }
}

// ------------------------------------------------------------------------------------------------ S8 conflicts
private fun conflicts() {
    val p = "/home/consolu/app.conf"
    // CONFLICT step: content changed
    run {
        val e = Bed(); e.srv.file(p, b("mine\n")); val o = e.eng.open(p, false)
        e.srv.nodes[p]!!.bytes = b("theirs\n")
        val bl = blocked("changed", e.eng.save(o, "edited\n", SaveOptions())) ?: return@run
        expectPlan("changed", bl, o, ConflictReason.CHANGED, view = true, overwrite = true, saveAgain = false, saveOwner = false, reload = true)
        // Overwrite = force: lands, and the server's version is the backup (S9 confirm "saved as a backup first")
        val f = e.eng.save(o, "edited\n", SaveOptions(force = true))
        ok("changed: Overwrite saves", f is SaveResult.Saved && String(e.srv.bytes(p)) == "edited\n")
        ok("changed: Overwrite backup = the server's version", (f as? SaveResult.Saved)?.backupPath?.let { String(e.srv.bytes(it)) } == "theirs\n")
        // Overwrite with Keep a backup OFF: no backup (S9 confirm "will be lost")
        val o2 = e.eng.open(p, false); e.srv.nodes[p]!!.bytes = b("theirs2\n")
        val f2 = e.eng.save(o2, "edited2\n", SaveOptions(force = true, backup = false))
        ok("changed: Overwrite without backup keeps none", f2 is SaveResult.Saved && f2.backupPath == null)
    }
    // CONFLICT step: removed → Save it again re-creates it
    run {
        val e = Bed(); e.srv.file(p, b("mine\n")); val o = e.eng.open(p, false)
        e.srv.nodes.remove(p)
        val bl = blocked("removed", e.eng.save(o, "edited\n", SaveOptions())) ?: return@run
        expectPlan("removed", bl, o, ConflictReason.REMOVED, view = false, overwrite = false, saveAgain = true, saveOwner = false, reload = false)
        val f = e.eng.save(o, "edited\n", SaveOptions(force = true))
        ok("removed: Save it again re-creates the file", f is SaveResult.Saved && String(e.srv.bytes(p)) == "edited\n") { "$f" }
    }
    // CONFLICT step: replaced by a link → no write action (and a forced save is refused anyway)
    run {
        val e = Bed(); e.srv.file(p, b("a\n")); e.srv.file("/home/consolu/decoy.txt", b("DECOY\n")); val o = e.eng.open(p, false)
        e.srv.nodes.remove(p); e.srv.link(p, "decoy.txt")
        val bl = blocked("link since open", e.eng.save(o, "b\n", SaveOptions())) ?: return@run
        expectPlan("link since open", bl, o, ConflictReason.REPLACED_BY_LINK, view = false, overwrite = false, saveAgain = false, saveOwner = false, reload = false)
        val f = e.eng.save(o, "b\n", SaveOptions(force = true))
        ok("link since open: a forced save would be refused (plan offers none)", f is SaveResult.Blocked && f.reason == Block.WRITE_FAILED)
        ok("link since open: decoy untouched", String(e.srv.bytes("/home/consolu/decoy.txt")) == "DECOY\n")
    }
    // CONFLICT step: replaced by a folder
    run {
        val e = Bed(); e.srv.file(p, b("a\n")); val o = e.eng.open(p, false)
        e.srv.nodes.remove(p); e.srv.dir(p, 0x1ED, 1000, 1000)
        val bl = blocked("not a file", e.eng.save(o, "b\n", SaveOptions())) ?: return@run
        expectPlan("not a file", bl, o, ConflictReason.NOT_A_FILE, view = false, overwrite = false, saveAgain = false, saveOwner = false, reload = false)
    }
    // CONFLICT step: the link you opened points elsewhere now
    run {
        val e = Bed()
        e.srv.dir("/home/consolu/real", 0x1ED, 1000, 1000)
        e.srv.file("/home/consolu/real/target.conf", b("t1\n")); e.srv.file("/home/consolu/real/other.conf", b("o1\n"))
        e.srv.link("/home/consolu/link.conf", "real/target.conf")
        val o = e.eng.open("/home/consolu/link.conf", false)
        e.srv.nodes["/home/consolu/link.conf"]!!.link = "real/other.conf"
        val bl = blocked("link moved", e.eng.save(o, "t3\n", SaveOptions())) ?: return@run
        expectPlan("link moved", bl, o, ConflictReason.LINK_MOVED, view = false, overwrite = false, saveAgain = false, saveOwner = false, reload = false)
        ok("link moved: neither file written", String(e.srv.bytes("/home/consolu/real/target.conf")) == "t1\n" && String(e.srv.bytes("/home/consolu/real/other.conf")) == "o1\n")
    }
    // driftSince (WRITE step): every sentence
    data class Drift(val what: String, val reason: ConflictReason, val view: Boolean, val overwrite: Boolean, val saveAgain: Boolean,
                     val saveOwner: Boolean, val reload: Boolean, val change: (Bed) -> Unit)
    val drifts = listOf(
        Drift("drift appended", ConflictReason.CHANGED, true, true, false, false, true) { e -> e.srv.nodes[p]!!.bytes = b("w1\nmore\n") },
        Drift("drift same size", ConflictReason.CHANGED, true, true, false, false, true) { e -> e.srv.nodes[p]!!.bytes = b("W2\n") },
        Drift("drift link", ConflictReason.REPLACED_BY_LINK, false, false, false, false, false) { e -> e.srv.nodes.remove(p); e.srv.link(p, "/home/consolu/decoy.txt") },
        Drift("drift removed", ConflictReason.REMOVED, false, false, true, false, false) { e -> e.srv.nodes.remove(p) },
        Drift("drift chmod", ConflictReason.OWNER_MODE, false, false, false, true, false) { e -> e.srv.nodes[p]!!.mode = 0x1B6 },
        Drift("drift chown", ConflictReason.OWNER_MODE, false, false, false, true, false) { e -> e.srv.nodes[p]!!.uid = 0 },
        Drift("drift folder", ConflictReason.NOT_A_FILE, false, false, false, false, false) { e -> e.srv.nodes.remove(p); e.srv.dir(p, 0x1ED, 1000, 1000) },
    )
    for (d in drifts) {
        val e = Bed(); e.srv.file(p, b("w1\n")); e.srv.file("/home/consolu/decoy.txt", b("DECOY\n"))
        val o = e.eng.open(p, false)
        val bl = blocked(d.what, e.eng.save(o, "edited\n", SaveOptions()) { id -> if (id == StepId.WRITE) d.change(e) }) ?: continue
        ok("${d.what}: reported at WRITE", bl.steps.last().id == StepId.WRITE)
        expectPlan(d.what, bl, o, d.reason, d.view, d.overwrite, d.saveAgain, d.saveOwner, d.reload)
        if (d.reason == ConflictReason.OWNER_MODE) {
            // "Save again" = a normal save (no force): the text on the server is still what was opened, so it goes through
            val again = e.eng.save(o, "edited\n", SaveOptions())
            ok("${d.what}: Save again (no force) saves", again is SaveResult.Saved && String(e.srv.bytes(p)) == "edited\n") { "$again ${(again as? SaveResult.Blocked)?.message}" }
            if (d.what == "drift chmod") ok("drift chmod: the file keeps the server's new mode", e.srv.nodes[p]!!.mode == 0x1B6) { Integer.toOctalString(e.srv.nodes[p]!!.mode) }
        }
    }
    // driftSince: a file appeared while a forced save re-created a removed one
    run {
        val e = Bed(); e.srv.file(p, b("w1\n")); val o = e.eng.open(p, false)
        e.srv.nodes.remove(p)
        val bl = blocked("drift appeared", e.eng.save(o, "edited\n", SaveOptions(force = true, backup = false)) { id -> if (id == StepId.WRITE) e.srv.file(p, b("someone\n")) }) ?: return@run
        expectPlan("drift appeared", bl, o, ConflictReason.APPEARED, view = true, overwrite = true, saveAgain = false, saveOwner = false, reload = true)
    }
    // driftSince: a forced save over a folder, and a file replaced it meanwhile → "replaced on the server" with theirs
    run {
        val e = Bed(); e.srv.file(p, b("w1\n")); val o = e.eng.open(p, false)
        e.srv.nodes.remove(p); e.srv.dir(p, 0x1ED, 1000, 1000)
        val r = e.eng.save(o, "edited\n", SaveOptions(force = true, backup = false)) { id -> if (id == StepId.WRITE) { e.srv.nodes.remove(p); e.srv.file(p, b("file again\n")) } }
        val bl = blocked("drift folder→file", r) ?: return@run
        ok("drift folder→file: sentence", bl.message == ConflictRules.REPLACED_WHILE_SAVING) { bl.message }
        expectPlan("drift folder→file", bl, o, ConflictReason.CHANGED, view = true, overwrite = true, saveAgain = false, saveOwner = false, reload = true)
    }
    val all = ConflictRules.MESSAGES.keys + ConflictRules.REPLACED_WHILE_SAVING
    ok("every engine sentence produced (${seen.size}/${all.size})", seen.containsAll(all)) { "missing ${all - seen}" }
    println("conflict sentences produced on the real engine: ${seen.intersect(all).size}/${all.size}")
    // fallbacks + owner/mode with changed bytes
    ok("unknown sentence + theirs → CHANGED", ConflictRules.reason("Something new.", b("x")) == ConflictReason.CHANGED)
    ok("unknown sentence, no theirs → REMOVED", ConflictRules.reason("Something new.", null) == ConflictReason.REMOVED)
    ok("kind wins over the sentence", ConflictRules.reason(ConflictKind.LINK_MOVED, "Changed on the server since you opened it.", b("x")) == ConflictReason.LINK_MOVED)
    ok("no kind → sentence", ConflictRules.reason(null, "The link now points somewhere else.", null) == ConflictReason.LINK_MOVED)
    ok("every ConflictKind maps to a ConflictReason", ConflictKind.values().all { k -> ConflictRules.reason(k, null, null).name == k.name })
    ok("owner/mode with different bytes plans as CHANGED", ConflictRules.plan(ConflictReason.OWNER_MODE, b("x\n"), b("y\n")).reason == ConflictReason.CHANGED)
    ok("owner/mode with unknown bytes plans as CHANGED (no View)", ConflictRules.plan(ConflictReason.OWNER_MODE, null, b("y\n")).let { it.reason == ConflictReason.CHANGED && !it.view && it.overwrite })
    ok("changed over the cap: no View, Overwrite + Reload", ConflictRules.plan(ConflictReason.CHANGED, null, b("y\n")).let { !it.view && it.overwrite && it.reload })
}

// ------------------------------------------------------------------------------------------------ S5 re-check parity
private fun same(what: String, a: Step?, b: Step?) {
    ok("$what: engine step present", a != null)
    ok("$what: recheck step present", b != null)
    if (a == null || b == null) return
    ok("$what: status", a.status == b.status) { "${a.status} vs ${b.status}" }
    ok("$what: command", a.command == b.command) { "'${a.command}' vs '${b.command}'" }
    ok("$what: output", a.output == b.output) { "'${a.output}' vs '${b.output}'" }
    ok("$what: detail", a.detail == b.detail) { "'${a.detail}' vs '${b.detail}'" }
    ok("$what: validator/exit/truncated", a.validatorId == b.validatorId && a.exit == b.exit && a.truncated == b.truncated) {
        "${a.validatorId}/${a.exit}/${a.truncated} vs ${b.validatorId}/${b.exit}/${b.truncated}" }
}

private fun recheck() {
    val p = "/etc/nginx/nginx.conf"
    val good = "events {}\nhttp {\n  server { listen 80; }\n}\n"
    val bad = "events {}\nhttp {\n  server { proxy_passs x; }\n}\n"
    fun bed(): Pair<Bed, Opened> { val e = Bed(); e.srv.file(p, b(good), uid = 0, gid = 0); return e to e.eng.open(p, true) }
    fun opts(o: Opened, over: Map<String, String> = emptyMap(), timeout: Long = Validators.DEFAULT_TIMEOUT_MS) =
        SaveOptions(checks = Validators.pickFor(o), sudoForChecks = Validators.checksNeedSudo(o, Validators.pickFor(o)), commandOverrides = over, checkTimeoutMs = timeout)
    fun post(r: SaveResult) = r.steps.firstOrNull { it.id == StepId.POST_CHECK }
    // what Review.recheck sends: POST_SAVE specs only, the overrides, the sudo rule on the restored file → SaveEngine.check
    fun re(e: Bed, o: Opened, over: Map<String, String> = emptyMap(), timeout: Long = Validators.DEFAULT_TIMEOUT_MS): List<Step> {
        val w0 = e.srv.writes.size
        val out = e.eng.check(o, SaveOptions(backup = false, checks = Recheck.specs(Validators.pickFor(o)), commandOverrides = over,
            sudoForChecks = Validators.checksNeedSudo(o, Validators.pickFor(o)), checkTimeoutMs = timeout))
        ok("recheck wrote nothing", e.srv.writes.size == w0)
        return out
    }

    // FAILED → restore → OK: the S5 flow end to end
    run {
        val (e, o) = bed()
        val r = e.eng.save(o, bad, opts(o)) as SaveResult.Saved
        ok("post-check failed", r.postCheckFailed)
        same("recheck FAILED", post(r), re(e, r.reopened).singleOrNull())
        e.t += 5000
        val back = e.eng.restore(r.reopened, r.backupPath!!)
        val v = Recheck.verdict(re(e, back))
        ok("after restore: recheck OK", v?.status == StepStatus.OK && v.detail == "nginx -t passed." && v.exit == 0) { "${v?.status} ${v?.detail}" }
        val g = e.eng.save(back, good.replace("80", "8080"), opts(back)) as SaveResult.Saved
        same("recheck OK", post(g), re(e, g.reopened).singleOrNull())
    }
    // command override
    run {
        val (e, o) = bed()
        val over = mapOf("nginx" to "nginx -t -q")
        val r = e.eng.save(o, bad, opts(o, over)) as SaveResult.Saved
        same("recheck override", post(r), re(e, r.reopened, over).singleOrNull())
        ok("override shown", post(r)?.command == "nginx -t -q") { "${post(r)?.command}" }
    }
    // no tool on the server
    run {
        val (e, o) = bed(); e.ex.tools.remove("nginx")
        val r = e.eng.save(o, bad, opts(o)) as SaveResult.Saved
        same("recheck not available", post(r), re(e, r.reopened).singleOrNull())
    }
    // sudo refused (user-owned nginx config → sudo preferred)
    run {
        val e = Bed(); e.ex.sudoWorks = false
        e.srv.dir("/home/consolu/etc", 0x1ED, 1000, 1000); e.srv.dir("/home/consolu/etc/nginx", 0x1ED, 1000, 1000)
        val q = "/home/consolu/etc/nginx/nginx.conf"; e.srv.file(q, b("x\n"))
        val o = e.eng.open(q, false)
        val r = e.eng.save(o, "y\n", opts(o)) as SaveResult.Saved
        same("recheck sudo refused", post(r), re(e, r.reopened).singleOrNull())
        ok("sudo refused is NOT_AVAILABLE", post(r)?.status == StepStatus.NOT_AVAILABLE)
    }
    // timeout
    run {
        val (e, o) = bed()
        e.ex.tools["nginx"] = { _, _ -> FakeExec.out(null, stderr = "slow\n", timedOut = true) }
        val r = e.eng.save(o, bad, opts(o, timeout = 7000)) as SaveResult.Saved
        same("recheck timeout", post(r), re(e, r.reopened, timeout = 7000).singleOrNull())
    }
    // long output is capped the same way
    run {
        val (e, o) = bed()
        e.ex.tools["nginx"] = { _, _ -> FakeExec.out(1, stderr = "x".repeat(Validators.OUTPUT_CAP + 500) + "\n") }
        val r = e.eng.save(o, bad, opts(o)) as SaveResult.Saved
        same("recheck capped output", post(r), re(e, r.reopened).singleOrNull())
        ok("capped output marked truncated", post(r)?.truncated == true)
    }
    // pre-save checks are never re-run (sshd: the file is checked before writing)
    ok("Recheck runs POST_SAVE only", Recheck.specs(listOf(Validators.SSHD, Validators.NGINX, Validators.SSHD_DROPIN, Validators.JSON)).map { it.id } == listOf("nginx", "sshd-dropin"))
    // connection gone → IOException (the sheet says "Couldn't run nginx -t again")
    run {
        val (e, o) = bed()
        e.ex.fail = IOException("Not connected")
        val threw = try { re(e, o); false } catch (x: IOException) { true }
        ok("recheck: connection gone throws IOException", threw)
    }
    ok("verdict prefers FAILED", Recheck.verdict(listOf(
        Step(StepId.POST_CHECK, StepStatus.OK, 1, "a", null, "a"), Step(StepId.POST_CHECK, StepStatus.FAILED, 1, "b", null, "b")))?.command == "b")
    ok("verdict of nothing is null", Recheck.verdict(emptyList()) == null)
}

// ------------------------------------------------------------------------------------------------ S6 restore failures
private fun restoreRules() {
    ok("lost: CONNECTION_LOST", RestoreRules.lost(FsException(FsError.CONNECTION_LOST, null, "x")))
    ok("lost: CANCELLED", RestoreRules.lost(FsException(FsError.CANCELLED, null, "x")))
    ok("lost: plain IOException (Not connected)", RestoreRules.lost(IOException("Not connected")))
    ok("not lost: FAILURE", !RestoreRules.lost(FsException(FsError.FAILURE, null, "x")))
    ok("not lost: IllegalArgumentException", !RestoreRules.lost(IllegalArgumentException("not a backup of this file")))
    val p = "/home/consolu/app.conf"
    val e = Bed(); e.srv.file(p, b("v1\n"))
    val s = e.eng.save(e.eng.open(p, false), "v2\n", SaveOptions()) as SaveResult.Saved
    // real engine: a foreign path is refused before anything is written
    val w0 = e.srv.writes.size
    val t1 = try { e.eng.restore(s.reopened, "/etc/passwd"); null } catch (x: Throwable) { x }
    ok("engine: foreign backup refused, not 'lost'", t1 is IllegalArgumentException && !RestoreRules.lost(t1))
    ok("engine: foreign backup wrote nothing", e.srv.writes.size == w0 && String(e.srv.bytes(p)) == "v2\n")
    // real engine: the connection drops → 'lost'
    e.user.failAll = FsError.CONNECTION_LOST
    val t2 = try { e.eng.restore(s.reopened, s.backupPath!!); null } catch (x: Throwable) { x }
    ok("engine: dropped connection is 'lost'", t2 != null && RestoreRules.lost(t2)) { "$t2" }
    e.user.failAll = null
    // real engine: a backup turned into a link → FAILURE, not 'lost', file unchanged ("The server still has the version…")
    e.srv.nodes.remove(s.backupPath!!); e.srv.link(s.backupPath!!, "/home/consolu/app.conf")
    val t3 = try { e.eng.restore(s.reopened, s.backupPath!!); null } catch (x: Throwable) { x }
    ok("engine: link backup refused as FAILURE", t3 is FsException && t3.error == FsError.FAILURE && !RestoreRules.lost(t3)) { "$t3" }
    ok("engine: link backup left the file as saved", String(e.srv.bytes(p)) == "v2\n")
}

// ------------------------------------------------------------------------------------------------ S10 backups View / Same as now
private fun backups() {
    val p = "/home/consolu/app.conf"
    val e = Bed(); e.srv.file(p, b("v1\n"))
    val s1 = e.eng.save(e.eng.open(p, false), "v2\n", SaveOptions()) as SaveResult.Saved
    e.t += 5000
    val s2 = e.eng.save(s1.reopened, "v3\n", SaveOptions()) as SaveResult.Saved
    e.t += 5000
    val back = e.eng.restore(s2.reopened, s2.backupPath!!) // current = v2 again; a backup of v3 is kept first
    val items = e.eng.backups(back)
    ok("3 backups listed", items.size == 3) { "${items.size}" }
    fun rd(o: Opened, path: String, limit: Int = com.lulabs.consolu.core.edit.TextCodec.EDIT_LIMIT): ByteArray? =
        try { e.eng.readBackup(o, path, limit) } catch (t: Throwable) { if (BackupRead.unreadable(t)) null else throw t }
    val w0 = e.srv.writes.size
    var read = 0
    for (it in items) {
        val bytes = rd(back, it.path)
        ok("read == server bytes ${SftpPaths.name(it.path)}", bytes != null && bytes.contentEquals(e.srv.bytes(it.path)))
        if (bytes != null) read++
    }
    // "Same as now": only the v2 backup matches the restored v2 (what BackupsSheet.load computes)
    val cand = BackupRead.sameCandidates(items.map { it.path to it.size }, back.bytes.size)
    val same = cand.filter { rd(back, it)?.contentEquals(back.bytes) == true }
    ok("Same as now = exactly the v2 backup", same.size == 1 && String(e.srv.bytes(same[0])) == "v2\n") { "$same" }
    println("backups: ${items.size} listed, $read read, ${same.size} same as now, ${cand.size} same-size candidates")
    // gates (SaveEngine.readBackup = restore's): refused ones only hide View / Same as now
    ok("not a backup name → hidden", rd(back, items[0].path + "x") == null)
    ok("foreign path → hidden", rd(back, "/etc/passwd") == null)
    ok("dot-dot path → hidden", rd(back, SftpPaths.parent(items[0].path) + "/../x/20250101-000000-app.conf.bak") == null)
    ok("over the editor limit → hidden", rd(back, items[0].path, limit = 2) == null)
    val victim = items[1].path
    val saved = e.srv.nodes[victim]!!
    e.srv.nodes.remove(victim); e.srv.link(victim, "/home/consolu/app.conf")
    ok("backup is a link → hidden", rd(back, victim) == null)
    e.srv.nodes[victim] = saved
    val keyDir = SftpPaths.parent(victim)
    val dirNode = e.srv.nodes[keyDir]!!
    e.srv.nodes[keyDir] = FakeServer.Node(EntryType.SYMLINK, mode = 0x1FF, uid = 1000, gid = 1000, mtime = e.srv.now, link = "/tmp")
    ok("folder chain has a link → hidden", rd(back, victim) == null)
    e.srv.nodes[keyDir] = dirNode
    ok("restored chain reads again", rd(back, victim) != null)
    ok("View / Same as now wrote nothing", e.srv.writes.size == w0)
    // a dropped connection is NOT hidden: the load fails and offers Retry
    e.user.failAll = FsError.CONNECTION_LOST
    val dropped = try { rd(back, victim); false } catch (x: FsException) { x.error == FsError.CONNECTION_LOST }
    ok("dropped connection propagates", dropped)
    e.user.failAll = null
    ok("unreadable: FAILURE / IllegalArgument hide; CONNECTION_LOST / CANCELLED / IOException don't",
        BackupRead.unreadable(FsException(FsError.FAILURE, null, "x")) && BackupRead.unreadable(IllegalArgumentException("x")) &&
            !BackupRead.unreadable(FsException(FsError.CONNECTION_LOST, null, "x")) && !BackupRead.unreadable(FsException(FsError.CANCELLED, null, "x")) &&
            !BackupRead.unreadable(IOException("Not connected")))
    // budget: same-size candidates stop at the budget
    ok("candidates: size filter + budget", BackupRead.sameCandidates(listOf("a" to 3L, "b" to 4L, "c" to 3L, "d" to 3L), 3, budget = 7) == listOf("a", "c"))
    // root channel: a root save's backups read back through the root channel
    val q = "/etc/nginx/site.conf"; e.srv.file(q, b("a\n"), uid = 0, gid = 0)
    val ro = e.eng.open(q, true)
    val rs = e.eng.save(ro, "b\n", SaveOptions()) as SaveResult.Saved
    val ritems = e.eng.backups(rs.reopened)
    ok("root save backed up under /root", ritems.isNotEmpty() && ritems.all { it.path.startsWith("/root/.consolu/backups/") }) { "$ritems" }
    ok("root backup readable", ritems.all { rd(rs.reopened, it.path)?.contentEquals(e.srv.bytes(it.path)) == true })
    // root channel + a backup another user planted in the login user's home folder: never read (secfix03 NIT-4)
    val key = SaveEngine.backupKey(q)
    val home = "/home/consolu/.consolu/backups"
    if (e.srv.nodes["/home/consolu/.consolu"] == null) e.srv.dir("/home/consolu/.consolu", 0x1C0, 1000, 1000)
    if (e.srv.nodes[home] == null) e.srv.dir(home, 0x1C0, 1000, 1000)
    if (e.srv.nodes["$home/$key"] == null) e.srv.dir("$home/$key", 0x1C0, 1000, 1000)
    val planted = "$home/$key/20250101-000000-site.conf.bak"
    e.srv.file(planted, b("PLANTED\n"), uid = 2000, gid = 2000)
    ok("root: another user's file in the user's backup folder is never read", rd(rs.reopened, planted) == null)
}

// ------------------------------------------------------------------------------------------------ N9 / S7 / S5 helpers
private fun helpers() {
    ok("statItems order + zero drop", SaveRules.statItems(1, 0, 2) == listOf(0 to 1, 2 to 2))
    ok("statItems all", SaveRules.statItems(3, 2, 1).map { it.first } == listOf(0, 1, 2))
    ok("statItems none", SaveRules.statItems(0, 0, 0).isEmpty())
    ok("timing nginx + backup", SaveRules.checkTiming(listOf(Validators.NGINX), true) == listOf(SaveRules.CheckWhen.POST))
    ok("timing nginx no backup", SaveRules.checkTiming(listOf(Validators.NGINX), false) == listOf(SaveRules.CheckWhen.POST_NO_BACKUP))
    ok("timing sshd", SaveRules.checkTiming(listOf(Validators.SSHD), true) == listOf(SaveRules.CheckWhen.PRE))
    ok("timing pre first", SaveRules.checkTiming(listOf(Validators.NGINX, Validators.SSHD), true) == listOf(SaveRules.CheckWhen.PRE, SaveRules.CheckWhen.POST))
    ok("timing local only", SaveRules.checkTiming(listOf(Validators.JSON), true).isEmpty())
    ok("service nginx", SaveRules.serviceName(Validators.NGINX) == "nginx")
    ok("service sshd drop-in", SaveRules.serviceName(Validators.SSHD_DROPIN) == "sshd")
    ok("service systemd (not systemd-analyze)", SaveRules.serviceName(Validators.SYSTEMD) == "systemd") { SaveRules.serviceName(Validators.SYSTEMD) }
    ok("service none", SaveRules.serviceName(null) == "")
    ok("POST_SAVE specs exist for nginx", Validators.NGINX.mode == CheckMode.POST_SAVE)
}

fun main() {
    conflicts(); recheck(); restoreRules(); backups(); helpers()
    println("TOTAL saveux03 checks=$checks failed=$failed")
    if (failed > 0) kotlin.system.exitProcess(1)
}
