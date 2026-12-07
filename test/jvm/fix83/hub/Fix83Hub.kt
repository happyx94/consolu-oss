// Lu Labs — Consolu 1.2.20 vc67, lane C54-B: fix83 `hub` — the REAL FilesHub connection code (tools/fix81_extract.py)
// against test/jvm/fix81/hub/Stubs.kt (SystemClock under test control: autoStepMs = 0).
//   cap    (rev-vc66b NIT-2): an sftp-server that exits right after every start is re-opened quietly at most
//          MAX_QUIET_REOPENS times, then the Conn is FAILED (reason + Try again); Try again resets the count; a client that
//          stayed open ≥ STABLE_MS clears it (a later close re-opens quietly again); a storm replay (40 short closes) ends
//          FAILED with a bounded number of clients and no leak. vc66 re-opened forever (every successful open reset the count).
//   root   (rev-vc66 NIT-2): a root open superseded by a drop answers FilesOpenGen.ROOT_SUPERSEDED (vc66: "").
//   ended  (scope g): the Conn keeps the session info onEnded gave it (FAILED + id) after the session ended.
//   keep   : behaviour that must not change (passes on both).
// Tree: all pass. CONTROL (FIX83_HUB_SRC = the vc66 FilesHub.kt): cap / root / ended fail as counts.
package com.lulabs.consolu.fix81h

private var pass = 0
private var fail = 0
private val groups = LinkedHashMap<String, IntArray>()
private fun check(g: String, name: String, ok: Boolean, detail: String = "") {
    val a = groups.getOrPut(g) { IntArray(2) }
    if (ok) { pass++; a[0]++ } else { fail++; a[1]++; println("FAIL [$g] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private class Seen : FilesHub.ConnListener {
    val phases = ArrayList<FilesHub.Phase>()
    override fun onConn(c: FilesHub.Conn) { phases.add(c.phase) }
}

private fun attach(): Pair<FilesHub.Conn, Seen> {
    World.reset()
    SystemClock.autoStepMs = 0L
    val c = FilesHub.Conn(World.SID)
    FilesHub.conns[World.SID] = c
    val s = Seen()
    c.listeners.add(s)
    FilesHub.ensure(c)
    return c to s
}

private fun state(c: FilesHub.Conn) = "phase=${c.phase} fs=${c.fs} open=${c.fs?.isOpen} failure=${c.failure} leaked=${World.leaked(c)} clients=${World.clients.size}"

/** The sftp-server exits [afterMs] after the client opened; the quiet re-open (if any) fires; everything settles. */
private fun shortClose(c: FilesHub.Conn, afterMs: Long) {
    SystemClock.now += afterMs
    c.fs?.kill()
    World.drainAll()
}

/** Reflection: Conn.endedInfo exists only from 1.2.20 (the CONTROL's Conn has none → null, a counted fail). */
private fun endedInfo(c: FilesHub.Conn): SessionInfo? = try {
    c.javaClass.methods.firstOrNull { it.name == "getEndedInfo" }?.invoke(c) as SessionInfo?
} catch (_: Throwable) { null }

fun main() {
    // ------------------------------------------------------------------ cap
    var g = "cap"
    run { // three quick exits: 2 quiet re-opens, the 3rd close → FAILED with the reason
        val (c, _) = attach(); World.drainAll()
        check(g, "attach → OPEN", c.phase == FilesHub.Phase.OPEN, state(c))
        shortClose(c, 500)
        check(g, "1st quick exit → re-opened quietly (OPEN, 2 clients)", c.phase == FilesHub.Phase.OPEN && World.clients.size == 2, state(c))
        shortClose(c, 500)
        check(g, "2nd quick exit → re-opened quietly (OPEN, 3 clients)", c.phase == FilesHub.Phase.OPEN && World.clients.size == 3, state(c))
        shortClose(c, 500)
        check(g, "3rd quick exit → FAILED (no 4th client)", c.phase == FilesHub.Phase.FAILED && World.clients.size == 3, state(c))
        check(g, "FAILED carries the keeps-closing reason, not 'no SFTP'", c.failure == "KEEPS_CLOSING" && !c.noSftp, state(c))
        check(g, "FAILED: no open client, none leaked", c.fs == null && World.leaked(c).isEmpty(), state(c))
        FilesHub.retry(c); World.drainAll()
        check(g, "Try again → OPEN with a fresh client", c.phase == FilesHub.Phase.OPEN && c.fs?.isOpen == true && World.clients.size == 4, state(c))
        shortClose(c, 500)
        check(g, "after Try again the count starts over (quick exit → quiet re-open, OPEN)", c.phase == FilesHub.Phase.OPEN && World.clients.size == 5, state(c))
    }
    run { // a client that stayed open ≥ STABLE_MS clears the count
        val (c, _) = attach(); World.drainAll()
        shortClose(c, 500); shortClose(c, 500)
        check(g, "two quick exits used both quiet re-opens (OPEN, 3 clients)", c.phase == FilesHub.Phase.OPEN && World.clients.size == 3, state(c))
        shortClose(c, FilesOpenGen.STABLE_MS)
        check(g, "a close after STABLE_MS open → quiet re-open again (OPEN, 4 clients)", c.phase == FilesHub.Phase.OPEN && World.clients.size == 4, state(c))
        shortClose(c, 500)
        check(g, "and the count restarted: one more quick exit still re-opens (5 clients)", c.phase == FilesHub.Phase.OPEN && World.clients.size == 5, state(c))
        shortClose(c, FilesOpenGen.STABLE_MS - 1)
        check(g, "STABLE_MS - 1 ms is still short: the cap reached → FAILED", c.phase == FilesHub.Phase.FAILED && World.clients.size == 5, state(c))
    }
    run { // storm replay: 40 quick exits in a row (the 1.2.19 phone storm shape: ~0.1–0.2 s after each start)
        val (c, s) = attach(); World.drainAll()
        var n = 0
        while (n < 40 && c.fs != null) { shortClose(c, 150); n++ }
        check(g, "storm: ends FAILED after ${n} closes (≤ ${FilesOpenGen.MAX_QUIET_REOPENS + 1})", c.phase == FilesHub.Phase.FAILED && n == FilesOpenGen.MAX_QUIET_REOPENS + 1, "n=$n ${state(c)}")
        check(g, "storm: clients started ≤ ${FilesOpenGen.MAX_QUIET_REOPENS + 1}", World.clients.size <= FilesOpenGen.MAX_QUIET_REOPENS + 1, state(c))
        check(g, "storm: no leaked client, no pending opens", World.leaked(c).isEmpty() && FakeSm.raws.isEmpty() && Main.q.isEmpty(), state(c))
        check(g, "storm: screens heard FAILED", s.phases.lastOrNull() == FilesHub.Phase.FAILED, "${s.phases.takeLast(4)}")
    }

    // ------------------------------------------------------------------ root
    g = "root"
    run { // root open starts, the connection drops before the root client finished starting
        val (c, _) = attach(); World.drainAll()
        var answer: String? = "unset"
        FilesHub.openRoot(c) { e -> answer = e }
        World.answerRaw(); Main.pump()                 // raw root granted on epoch 1 → SftpRoot.start queued on Bg
        World.drop(); Main.pump()                      // lost → openGen++
        World.answerBg(); Main.pump()                  // the start finishes: stale
        check(g, "superseded root open answers ROOT_SUPERSEDED (not \"\")", answer == FilesOpenGen.ROOT_SUPERSEDED, "answer=${answer?.replace("\u0000", "\\0")}")
        check(g, "ROOT_SUPERSEDED reads as SUPERSEDED, \"\" as FAILED",
            FilesOpenGen.rootAnswer(answer) == FilesOpenGen.RootAnswer.SUPERSEDED && FilesOpenGen.rootAnswer("") == FilesOpenGen.RootAnswer.FAILED)
        check(g, "superseded: no root client kept, none leaked", c.root == null && World.leaked(c).isEmpty(), state(c))
        World.reconnect(); World.drainAll()
        var again: String? = "unset"
        FilesHub.openRoot(c) { e -> again = e }; World.drainAll()
        check(g, "after the reconnect a retry opens root (null)", again == null && c.rootOpen, "again=$again ${state(c)}")
    }

    // ------------------------------------------------------------------ ended
    g = "ended"
    run {
        val (c, _) = attach(); World.drainAll()
        World.endSession(); World.drainAll()
        val e = endedInfo(c)
        check(g, "Conn kept the ended session's info (FAILED, same id)", e != null && e.state == SessionState.FAILED && e.id == World.SID, "e=${e?.id}/${e?.state}")
        check(g, "phase ENDED", c.phase == FilesHub.Phase.ENDED, state(c))
    }

    // ------------------------------------------------------------------ keep
    g = "keep"
    run { // a single sftp-server exit while SSH is fine is still re-opened quietly (OPEN, new client)
        val (c, _) = attach(); World.drainAll()
        val first = c.fs
        shortClose(c, 2_000)
        check(g, "one exit → quiet re-open, OPEN, new client", c.phase == FilesHub.Phase.OPEN && c.fs !== first && c.fs?.isOpen == true, state(c))
    }
    run { // a drop + reconnect still go LOST → OPEN
        val (c, _) = attach(); World.drainAll()
        World.drop(); Main.pump()
        check(g, "drop → LOST", c.phase == FilesHub.Phase.LOST, state(c))
        World.reconnect(); World.drainAll()
        check(g, "reconnect → OPEN, live epoch, no leak", c.phase == FilesHub.Phase.OPEN && c.fs?.epoch == World.epoch && World.leaked(c).isEmpty(), state(c))
    }
    run { // a quick exit while RECONNECTING is a drop (lost), not a counted quiet re-open
        val (c, _) = attach(); World.drainAll()
        World.state = SessionState.RECONNECTING
        shortClose(c, 100)
        check(g, "close while not CONNECTED → LOST", c.phase == FilesHub.Phase.LOST, state(c))
    }

    for ((k, v) in groups) println("  $k: ${v[0]} pass, ${v[1]} fail")
    println("FIX83 HUB: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
