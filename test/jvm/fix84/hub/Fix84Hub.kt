// Lu Labs — Consolu 1.2.21 vc68, lane C55-B: fix84 `hub` — BUG-1 (test phone row 6a: an editor open given up inside a 60 s
// drop storm, "Not connected yet", never reopened by itself) against the REAL FilesHub connection code
// (tools/fix81_extract.py) + test/jvm/fix81/hub/Stubs.kt, with an editor model over the REAL OpenRetry.
//   EdModel mirrors EditorActivity's open path of the SAME version as the sources under test: onTabConn (auto open on OPEN,
//   OpenRetry.onHub while waiting), startOpen (an io task on Bg: no usable client → vc68 FsException CONNECTION_LOST /
//   vc67 EditSession.engine's IOException "Not connected"), its answer (vc68 OpenRetry.connectionFailure / vc67
//   CONNECTION_LOST only) and onOpenRetryTick (vc68 expired(now, down) + new-client check / vc67 expired(now)). Which one
//   is picked by whether OpenRetry has connectionFailure (fix84 shape pins that EditorActivity really does these things).
//   drop   : drop storms (the row 6a shape: connections living 0.0–5 s for 60 s) — the pending open must open by itself once
//            the session is back; vc67 gives up (counted fail).
//   racy   : a drop ordered as the real registry does it (channels end while the session still reads CONNECTED) is never
//            counted toward the keeps-closing cap; an SFTP close settled on another epoch isn't either.
//   crash  : a real sftp-server crash loop on a CONNECTED session still goes FAILED on the 3rd quick close; the editor
//            waiting on it opens after Try again; a reconnect leaves FAILED too.
//   seed   : rev-vc67 NIT-4 — 300 seeded storms, cap able to fire (autoStepMs 0 or random 0–60 s), interleaving drops
//            (plain + racy), reconnects, short closes, late raw / start answers, held delayed runnables, Try again and
//            editor ticks: no leak, no stuck OPENING, FAILED left only by retry() / reopen(), pending opens always open.
//   log    : scope (e) — the ConsoluConn lines count quiet re-opens / verdicts (vc68 only; CONTROL: no lines).
// Tree: all pass. CONTROL (FIX84_HUB_SRC + FIX84_PURE_DIR = the vc67 copies): drop / racy / seed / log fail as counts.
package com.lulabs.consolu.fix81h

import com.lulabs.consolu.ui.edit.OpenRetry

private var pass = 0
private var fail = 0
private val groups = LinkedHashMap<String, IntArray>()
private fun check(g: String, name: String, ok: Boolean, detail: String = "") {
    val a = groups.getOrPut(g) { IntArray(2) }
    if (ok) { pass++; a[0]++ } else { fail++; a[1]++; println("FAIL [$g] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

/** EditSession.engine's IOException("Not connected") (vc67: not a connection failure for OpenRetry). */
class NotConnected : Exception("Not connected")

private val companion: Any? = try { OpenRetry::class.java.getField("Companion").get(null) } catch (_: Throwable) { null }
private val cfMethod = companion?.javaClass?.methods?.firstOrNull { it.name == "connectionFailure" && it.parameterTypes.size == 5 }
/** true = the sources under test are 1.2.21's (OpenRetry.connectionFailure exists). */
val V68: Boolean = cfMethod != null
private val expired2 = OpenRetry::class.java.methods.firstOrNull { it.name == "expired" && it.parameterTypes.size == 2 }

private fun expired(r: OpenRetry, now: Long, down: Boolean): Boolean =
    if (expired2 != null) expired2.invoke(r, now, down) as Boolean else r.expired(now)

/** The editor tab (one open of one file). */
internal class EdModel(val c: FilesHub.Conn) : FilesHub.ConnListener {
    val retry = OpenRetry()
    var opened = false
    var inFlight = false
    var error: String? = null
    var waitFs: Any? = null
    var opens = 0
    val log = ArrayList<String>()
    fun now() = SystemClock.now

    override fun onConn(c: FilesHub.Conn) {
        if (opened) return
        val hubOpen = c.phase == FilesHub.Phase.OPEN
        if (retry.waiting) {
            if (retry.onHub(hubOpen, reconnected = c.isOpen && c.fs !== waitFs) && !inFlight) { log += "retry"; start() }
        } else if (hubOpen && !inFlight && error == null) start()
    }

    fun start() {
        if (opened || inFlight) return
        opens++; inFlight = true
        val fs0 = c.fs
        log += "open#$opens"
        Bg.run({
            val cl = c.client(false)
            if (cl == null) { if (V68) throw FsException(FsError.CONNECTION_LOST) else throw NotConnected() }
            val sc = cl as SftpClient
            // reading the file needs its connection to still be up
            if (!sc.isOpen || World.state != SessionState.CONNECTED || sc.epoch != World.epoch) throw FsException(FsError.CONNECTION_LOST)
            true
        }) { r -> answer(r.exceptionOrNull(), fs0) }
    }

    private fun answer(t: Throwable?, fs0: Any?) {
        inFlight = false
        if (t == null) { opened = true; retry.reset(); waitFs = null; log += "opened"; return }
        val fe = t as? FsException
        val fsLost = fe?.error == FsError.CONNECTION_LOST
        val lost = if (V68) cfMethod!!.invoke(companion, fsLost, fe != null, true, c.client(false) == null,
            c.fs !== fs0 || c.phase != FilesHub.Phase.OPEN) as Boolean else fsLost
        val fresh = lost && c.isOpen && c.fs !== fs0
        when (retry.onFailure(lost, c.phase == FilesHub.Phase.OPEN, now(), reconnected = fresh).name) {
            "RETRY_NOW" -> { log += "retry-now"; Main.post { if (!opened && !inFlight && error == null) start() } }
            "WAIT" -> { waitFs = fs0; log += "wait" }
            else -> { error = t.message ?: t.javaClass.simpleName; log += "error:${error}" }
        }
    }

    /** onOpenRetryTick. */
    fun tick() {
        if (opened || inFlight) return
        if (V68 && retry.waiting && c.isOpen && c.fs !== waitFs && retry.onHub(true, reconnected = true)) { log += "retry-tick"; start(); return }
        if (!retry.waiting) return
        if (expired(retry, now(), !c.isOpen)) {
            val ph = c.phase
            if (ph != FilesHub.Phase.ENDED && ph != FilesHub.Phase.FAILED) { error = "expired"; log += "expired" }
        }
    }

    fun ok() = opened && error == null
}

private fun attach(autoStep: Long = 0L): Triple<FilesHub.Conn, EdModel, ArrayList<FilesHub.Phase>> {
    World.reset()
    FilesHub.connLines.clear()
    SystemClock.autoStepMs = autoStep
    val c = FilesHub.Conn(World.SID)
    FilesHub.conns[World.SID] = c
    val phases = ArrayList<FilesHub.Phase>()
    c.listeners.add(FilesHub.ConnListener { phases.add(it.phase) })
    val ed = EdModel(c)
    c.listeners.add(ed)
    FilesHub.ensure(c)
    return Triple(c, ed, phases)
}

private fun state(c: FilesHub.Conn, ed: EdModel? = null) =
    "phase=${c.phase} fs=${c.fs} failure=${c.failure} tries=${c.reopenTries} leaked=${World.leaked(c)} clients=${World.clients.size}" +
        (if (ed != null) " ed: opened=${ed.opened} err=${ed.error} waiting=${ed.retry.waiting} opens=${ed.opens} log=${ed.log.takeLast(8)}" else "")

/** Advance time by [ms] in steps, ticking the editor like its deadline runnable would. */
private fun elapse(ed: EdModel, ms: Long) {
    var left = ms
    while (left > 0) { val st = minOf(left, 1_000L); SystemClock.now += st; left -= st; ed.tick(); Main.pump() }
}

/** After a storm: the session stays up; everything pending answers; the editor's deadline runs a few times. */
private fun settle(c: FilesHub.Conn, ed: EdModel) {
    Main.holdDelayed = false; Main.fireDelayed()
    World.drainAll() // (a racy drop's RECONNECTING may still be queued: let it land before looking at the state)
    if (World.state != SessionState.CONNECTED) World.reconnect()
    World.drainAll()
    repeat(4) { elapse(ed, 16_000); World.drainAll() }
}

fun main() {
    println("sources: ${if (V68) "1.2.21 (OpenRetry.connectionFailure present)" else "older (no OpenRetry.connectionFailure)"}")
    // ------------------------------------------------------------------ drop
    var g = "drop"
    run { // row 6a: open while the server kills every new connection for 60 s; each connection lives 0.0–0.3 s (some 2–5 s)
        var bad = 0; var worst = ""
        for (seed in 1..200) {
            val rnd = java.util.Random(seed * 7919L)
            val (c, ed, _) = attach()                 // the file is opened as the storm starts: the first SFTP open is in flight
            World.drop(); Main.pump()
            var t = 0L
            while (t < 60_000) {
                // reconnect after ~1 s back-off, the connection lives 0.0–0.3 s (1 in 6: 2–5 s), then dies
                elapse(ed, 600L + rnd.nextInt(800)); t += 1_400
                World.reconnect(); Main.pump()
                // the new connection comes up: its SFTP channel opens and the client starts (→ OPEN; the editor's io is queued)
                if (rnd.nextInt(5) != 0) { while (FakeSm.raws.isNotEmpty()) { World.answerRaw(); Main.pump() }; if (Bg.q.isNotEmpty()) { World.answerBg(0); Main.pump() } }
                val life = if (rnd.nextInt(6) == 0) 2_000L + rnd.nextInt(3_000) else rnd.nextInt(300).toLong()
                SystemClock.now += life; t += life
                if (rnd.nextBoolean()) World.drop() else World.dropRacy()
                // the editor's io runs before the death is handled (sees a dead channel) or after it (no client at all: the
                // test phone's "Not connected yet")
                if (rnd.nextBoolean()) { while (Bg.q.isNotEmpty()) World.answerBg(0); Main.pump() } else { Main.pump(); while (Bg.q.isNotEmpty()) { World.answerBg(0); Main.pump() } }
                ed.tick()
            }
            settle(c, ed)
            val okHub = c.phase == FilesHub.Phase.OPEN && c.fs?.isOpen == true && World.leaked(c).isEmpty()
            if (!(ed.ok() && okHub)) { bad++; if (worst.isEmpty()) worst = "seed $seed: ${state(c, ed)}" }
        }
        // 1.2.25 C60-B: the explicit count line the release bar records (a PASS needs the measured value)
        println("drop storms ok=${200 - bad}/200")
        check(g, "200 row-6a storms (60 s of 0–5 s connections): the editor's pending open opens by itself, no error, hub OPEN, 0 leaks",
            bad == 0, "$bad of 200 failed; first $worst")
    }
    run { // deterministic: the hub announces OPEN, the connection dies before the open's io ran (the test phone "Not connected yet")
        val (c, ed, _) = attach(); Main.pump()
        World.answerRaw(); Main.pump(); World.answerBg(); Main.pump()   // client up → OPEN → editor start() queued on Bg
        check(g, "open in flight on the fresh client", ed.inFlight && c.phase == FilesHub.Phase.OPEN, state(c, ed))
        World.drop(); Main.pump()                                       // dies 0.1 s later
        World.answerBg(); Main.pump()                                   // the io runs now: no usable client
        check(g, "no usable client at io time → waits (not \"Not connected yet\")", ed.error == null && ed.retry.waiting, state(c, ed))
        World.reconnect(); World.drainAll(); elapse(ed, 2_000); World.drainAll()
        check(g, "session back → the file opens by itself", ed.ok(), state(c, ed))
    }
    run { // five drops in a row while the open waits: every one waits again (vc67: the 2nd → error)
        val (c, ed, _) = attach(); Main.pump()
        World.answerRaw(); Main.pump(); World.answerBg(); Main.pump()
        repeat(5) {
            World.drop(); Main.pump(); World.drainAll()
            elapse(ed, 1_000)
            World.reconnect(); Main.pump(); World.answerRaw(); Main.pump()
            if (Bg.q.isNotEmpty()) World.answerBg(0) // the client start
            Main.pump()
        }
        check(g, "5 drops: no error yet", ed.error == null, state(c, ed))
        World.drainAll(); elapse(ed, 2_000); World.drainAll()
        check(g, "5 drops then up: opened", ed.ok(), state(c, ed))
    }
    run { // down for 40 s (longer than the 15 s window): the wait goes on, then it opens
        val (c, ed, _) = attach(); Main.pump()
        World.answerRaw(); Main.pump(); World.answerBg(); Main.pump()
        World.drop(); Main.pump(); World.drainAll()
        elapse(ed, 40_000)
        check(g, "40 s down: still waiting, no error", ed.error == null && !ed.opened, state(c, ed))
        World.reconnect(); World.drainAll(); elapse(ed, 1_000); World.drainAll()
        check(g, "back after 40 s: opened by itself", ed.ok(), state(c, ed))
    }

    // ------------------------------------------------------------------ racy
    g = "racy"
    run {
        val (c, _, _) = attach(); World.drainAll()
        World.dropRacy(); Main.pump()
        check(g, "a racy drop (channel ends while still CONNECTED) → LOST", c.phase == FilesHub.Phase.LOST, state(c))
        check(g, "a racy drop is not counted (reopenTries 0)", c.reopenTries == 0, state(c))
        World.reconnect(); World.drainAll()
        check(g, "reconnect → OPEN, no leak", c.phase == FilesHub.Phase.OPEN && World.leaked(c).isEmpty(), state(c))
    }
    run { // 3 racy drops with the delayed runnables held until after each reconnect: never FAILED, never counted
        val (c, _, phases) = attach(); World.drainAll()
        repeat(3) {
            Main.holdDelayed = true
            World.dropRacy(); Main.pump()
            World.reconnect(); World.drainAll()
            Main.fireDelayed(); World.drainAll()
        }
        Main.holdDelayed = false
        check(g, "3 racy drops + reconnects: never FAILED", FilesHub.Phase.FAILED !in phases, "phases=$phases ${state(c)}")
        check(g, "3 racy drops: OPEN, tries 0, no leak", c.phase == FilesHub.Phase.OPEN && c.reopenTries == 0 && World.leaked(c).isEmpty(), state(c))
    }
    run { // a close that settles while the session is CONNECTED again on a NEW epoch (onReconnected not delivered yet)
        val (c, _, _) = attach(); World.drainAll()
        Main.holdDelayed = true
        c.fs!!.kill(); Main.pump()                       // close of the epoch-1 client, verdict held
        World.state = SessionState.RECONNECTING; World.state = SessionState.CONNECTED; World.epoch++ // reconnected, event not yet out
        Main.fireDelayed(); World.drainAll()
        Main.holdDelayed = false
        check(g, "a close settled on another epoch is not counted", c.reopenTries == 0 && c.phase == FilesHub.Phase.OPEN, state(c))
    }
    run { // 2 real quick crashes, then a racy drop: the drop doesn't push it over the cap
        val (c, _, phases) = attach(); World.drainAll()
        repeat(2) { SystemClock.now += 300; c.fs?.kill(); World.drainAll() }
        val t2 = c.reopenTries
        World.dropRacy(); Main.pump(); World.drainAll()
        check(g, "2 crashes (tries $t2) + a racy drop → LOST, not FAILED", c.phase == FilesHub.Phase.LOST && FilesHub.Phase.FAILED !in phases, "phases=$phases ${state(c)}")
        World.reconnect(); World.drainAll()
        check(g, "and the reconnect clears the count (OPEN, tries 0)", c.phase == FilesHub.Phase.OPEN && c.reopenTries == 0, state(c))
    }

    // ------------------------------------------------------------------ crash
    g = "crash"
    run {
        val (c, ed, _) = attach(); World.drainAll()
        check(g, "editor opened on the first client", ed.ok(), state(c, ed))
        repeat(3) { SystemClock.now += 300; c.fs?.kill(); World.drainAll() }
        check(g, "3 quick sftp-server exits on a CONNECTED session → FAILED (keeps closing)",
            c.phase == FilesHub.Phase.FAILED && c.failure == "KEEPS_CLOSING" && World.clients.size == 3, state(c))
        check(g, "FAILED: no open client, nothing pending, no leak", c.fs == null && World.leaked(c).isEmpty() && FakeSm.raws.isEmpty() && Main.q.isEmpty(), state(c))
    }
    run { // the crash loop while the editor's open is pending: FAILED shows; Try again → it opens
        val (c, ed, _) = attach(); Main.pump()
        World.answerRaw(); Main.pump()                       // raw up; the client start pending
        World.answerBg(); Main.pump()                        // client 1 up → OPEN → editor io queued
        c.fs!!.kill(); Main.pump()                           // the server process exits
        World.answerBg(); Main.pump()                        // the io: no client → waits
        World.drainAll()
        repeat(2) { SystemClock.now += 300; c.fs?.let { it.kill(); Main.pump() }; World.drainAll() }
        // the editor's re-open attempts may have landed on the short-lived clients; whatever: the hub must be FAILED now
        check(g, "crash loop during a pending open → FAILED", c.phase == FilesHub.Phase.FAILED, state(c, ed))
        check(g, "the editor shows no error of its own over FAILED", ed.error == null, state(c, ed))
        FilesHub.retry(c); World.drainAll(); elapse(ed, 1_000); World.drainAll()
        check(g, "Try again → OPEN → the pending open opens", c.phase == FilesHub.Phase.OPEN && ed.ok(), state(c, ed))
    }
    run { // FAILED is left by a reconnect too
        val (c, _, _) = attach(); World.drainAll()
        repeat(3) { SystemClock.now += 300; c.fs?.kill(); World.drainAll() }
        World.drop(); World.drainAll(); World.reconnect(); World.drainAll()
        check(g, "FAILED → drop + reconnect → OPEN (count reset)", c.phase == FilesHub.Phase.OPEN && c.reopenTries == 0, state(c))
    }
    run { // a close after a client stayed ≥ STABLE_MS still clears the count (fix83 behaviour kept)
        val (c, _, _) = attach(); World.drainAll()
        repeat(2) { SystemClock.now += 300; c.fs?.kill(); World.drainAll() }
        SystemClock.now += FilesOpenGen.STABLE_MS; c.fs?.kill(); World.drainAll()
        check(g, "stable client close → quiet re-open, count restarted", c.phase == FilesHub.Phase.OPEN && c.reopenTries == 1, state(c))
    }

    // ------------------------------------------------------------------ seed (rev-vc67 NIT-4)
    g = "seed"
    var bad = 0; var worst = ""; var failedSeen = 0; var badExit = 0; var exitWhere = ""
    for (seed in 1..300) {
        val rnd = java.util.Random(seed.toLong() * 31L + 7L)
        val step = if (seed % 2 == 0) 0L else rnd.nextInt(60_001).toLong()
        val (c, ed, _) = attach(step)
        var prev = c.phase
        var sawFailed = false
        c.listeners.add(0, FilesHub.ConnListener { cc ->
            if (prev == FilesHub.Phase.FAILED && cc.phase != FilesHub.Phase.FAILED) {
                val names = Throwable().stackTrace.map { it.methodName }
                // retry = Try again; reopen = the reconnect; lost / end = the connection dropped / ended (a reconnect or the
                // ENDED card follows) — never a settled close, an open's answer or a probe
                if (names.none { n -> listOf("retry", "reopen", "lost", "end").any { n == it || n.startsWith("$it$") } }) { // (internal funs are name$module)
                    badExit++; if (exitWhere.isEmpty()) exitWhere = "seed $seed → ${cc.phase} via ${names.take(6)}" }
            }
            if (cc.phase == FilesHub.Phase.FAILED) sawFailed = true
            prev = cc.phase
        })
        World.drainAll()
        repeat(40) {
            when (rnd.nextInt(12)) {
                11 -> if (World.state == SessionState.CONNECTED) { // an sftp-server crash loop: 3 quick exits in a row
                    Main.holdDelayed = false; Main.fireDelayed(); World.drainAll()
                    repeat(3) { c.fs?.takeIf { it.isOpen && World.state == SessionState.CONNECTED }?.kill(); World.drainAll() }
                }
                0 -> if (World.state == SessionState.CONNECTED) World.drop()
                1 -> if (World.state == SessionState.CONNECTED) World.dropRacy()
                2 -> if (World.state != SessionState.CONNECTED) World.reconnect()
                3, 4 -> c.fs?.takeIf { it.isOpen && World.state == SessionState.CONNECTED }?.let { SystemClock.now += rnd.nextInt(2_000); it.kill() }
                5 -> if (FakeSm.raws.isNotEmpty()) World.answerRaw(rnd.nextInt(FakeSm.raws.size))
                6 -> if (Bg.q.isNotEmpty()) World.answerBg(rnd.nextInt(Bg.q.size))
                7 -> { Main.holdDelayed = rnd.nextBoolean(); Main.fireDelayed() }
                8 -> if (c.phase == FilesHub.Phase.FAILED && rnd.nextInt(3) == 0) FilesHub.retry(c)
                9 -> { SystemClock.now += rnd.nextInt(20_000); ed.tick() }
                else -> Main.pump()
            }
        }
        if (sawFailed) failedSeen++
        settle(c, ed)
        if (c.phase == FilesHub.Phase.FAILED) { FilesHub.retry(c); World.drainAll(); repeat(2) { elapse(ed, 16_000); World.drainAll() } } // the user's Try again
        val ok = c.phase == FilesHub.Phase.OPEN && c.fs?.isOpen == true && c.fs?.epoch == World.epoch && World.leaked(c).isEmpty() &&
            FakeSm.raws.isEmpty() && Bg.q.isEmpty() && Main.q.isEmpty() && Main.delayed.isEmpty() && ed.ok()
        if (!ok) { bad++; if (worst.isEmpty()) worst = "seed $seed (step $step): ${state(c, ed)}" }
    }
    println("seeded storms ok=${300 - bad}/300") // 1.2.25 C60-B: explicit count line
    check(g, "300 seeded storms (cap able to fire): every one settles OPEN on the live connection, 0 leaks, nothing pending, never stuck OPENING, the pending open opened",
        bad == 0, "$bad of 300 bad; first $worst")
    check(g, "FAILED is left only through retry() / reopen() (or lost() / end() of the connection) — stack-checked, every transition", badExit == 0, "$badExit; first $exitWhere")
    check(g, "the cap really fired in some storms (FAILED seen in ≥ 1 seed)", failedSeen >= 1, "failedSeen=$failedSeen")
    println("  seed: FAILED seen in $failedSeen of 300 storms")

    // ------------------------------------------------------------------ log (scope e)
    g = "log"
    run {
        val (c, _, _) = attach(); World.drainAll()
        repeat(2) { SystemClock.now += 300; c.fs?.kill(); World.drainAll() }
        Main.holdDelayed = true; c.fs?.kill(); Main.pump()          // a close whose verdict lands after a drop + reconnect
        World.drop(); World.drainAll(); World.reconnect(); World.drainAll()
        Main.holdDelayed = false; Main.fireDelayed(); World.drainAll()
        val lines = FilesHub.connLines
        check(g, "2 quiet re-opens → 2 'files reopen … counted=yes' lines (n=1, n=2)",
            lines.count { it.startsWith("files reopen ") && "counted=yes" in it } == 2 && lines.none { "counted=no" in it } && lines.any { "n=2" in it }, "$lines")
        check(g, "the close settled after the drop → 'files close … verdict=drop' (uncounted) + a 'files reconnect' line",
            lines.any { it.startsWith("files close ") && "verdict=drop" in it } && lines.any { it.startsWith("files reconnect ") }, "$lines")
        check(g, "lines carry the session id + counters only (no host / user / path)",
            lines.isNotEmpty() && lines.all { it.contains("s=${World.SID}") && !it.contains("/") && !it.contains("@") }, "$lines")
        repeat(3) { SystemClock.now += 300; c.fs?.kill(); World.drainAll() }
        check(g, "the cap → one 'files keeps-closing' line", lines.count { it.startsWith("files keeps-closing ") } == 1, "$lines")
    }

    for ((k, v) in groups) println("  $k: ${v[0]} pass, ${v[1]} fail")
    println("FIX84 HUB: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
