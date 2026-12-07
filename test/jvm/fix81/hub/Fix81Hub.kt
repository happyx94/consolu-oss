// Lu Labs — Consolu 1.2.19 vc66, lane C53-B: fix81 `hub` — phone F1 (1.2.18 row 6d): after ~20 drops in 60 s while a
// 615 KB file opened, editor + Files kept 「Reconnecting to test phone bed 2…」 for ≥4.5 min although both sessions were back.
// Runs the REAL FilesHub connection code (tools/fix81_extract.py) against Stubs.kt and replays the shapes of that storm.
// Tree: all pass. CONTROL (FIX81_SRC = vc65 FilesHub.kt): the stale-answer checks fail as counts.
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

/** = FilesHub.attach for one screen, without the Context part. */
private fun attach(): Pair<FilesHub.Conn, Seen> {
    World.reset()
    val c = FilesHub.Conn(World.SID)
    FilesHub.conns[World.SID] = c
    val s = Seen()
    c.listeners.add(s)
    FilesHub.ensure(c)
    return c to s
}

private fun state(c: FilesHub.Conn) = "phase=${c.phase} fs=${c.fs} open=${c.fs?.isOpen} leaked=${World.leaked(c)}"

/** What the screens show: "Reconnecting…" (LOST) while the session is CONNECTED and nothing is in flight = the F1 bug. */
private fun settledOpen(g: String, name: String, c: FilesHub.Conn) {
    check(g, "$name: phase OPEN once everything settled (session CONNECTED)", c.phase == FilesHub.Phase.OPEN, state(c))
    check(g, "$name: the Conn holds an open client of the live connection", c.fs?.isOpen == true && c.fs?.epoch == World.epoch, state(c))
    check(g, "$name: no leaked open SFTP client", World.leaked(c).isEmpty(), state(c))
}

fun main() {
    val g0 = "base"
    run { // first open
        val (c, _) = attach(); World.drainAll()
        settledOpen(g0, "first open", c)
    }
    run { // one drop, one reconnect
        val (c, _) = attach(); World.drainAll()
        World.drop(); World.drainAll()
        check(g0, "drop → LOST (\"Reconnecting…\" is right while RECONNECTING)", c.phase == FilesHub.Phase.LOST, state(c))
        World.reconnect(); World.drainAll()
        settledOpen(g0, "drop + reconnect", c)
    }
    run { // open in flight, drop, its answer, then reconnect
        val (c, _) = attach(); World.drainAll()
        World.drop(); World.reconnect(); Main.pump() // reopen → raw A on epoch 2 pending
        World.drop(); Main.pump()
        World.answerRaw(); Main.pump() // A fails: connection dropped
        check(g0, "answer of an open on a dropped connection while RECONNECTING → LOST", c.phase == FilesHub.Phase.LOST, state(c))
        World.reconnect(); World.drainAll()
        settledOpen(g0, "late failure then reconnect", c)
    }
    run { // sftp-server exits on its own, SSH fine → one quiet re-open
        val (c, _) = attach(); World.drainAll()
        val first = c.fs!!
        first.kill(); World.drainAll()
        check(g0, "sftp-server ended, SSH up → re-opened quietly (new client)", c.fs !== first, state(c))
        settledOpen(g0, "quiet re-open", c)
    }
    run { // session ends while an open is in flight: the late client is closed
        val (c, _) = attach(); World.drainAll()
        World.drop(); World.reconnect(); Main.pump(); World.answerRaw(); Main.pump() // Bg start pending
        World.endSession(); Main.pump()
        World.drainAll()
        check(g0, "ended → ENDED", c.phase == FilesHub.Phase.ENDED, state(c))
        check(g0, "ended: no open client left", World.clients.none { it.isOpen }, World.clients.toString())
    }

    // ---- F1: the storm shapes. Reconnect epoch 2 starts open A; a drop + reconnect (epoch 3) start open B, which wins.
    val g1 = "f1"
    fun stormToB(): FilesHub.Conn {
        val (c, _) = attach(); World.drainAll()
        World.drop(); Main.pump()
        World.reconnect(); Main.pump()            // reopen → raw A (epoch 2) pending
        return c
    }
    run { // A's raw open succeeded, its client start is slow; B finishes first; A's start then fails (CONNECTION_LOST)
        val c = stormToB()
        World.answerRaw(); Main.pump()            // A raw ok → Bg A pending
        World.drop(); Main.pump()                 // epoch 2 drops
        World.reconnect(); Main.pump()            // epoch 3: reopen → raw B
        World.answerRaw(); Main.pump()            // B raw ok → Bg B pending (index 1; A is index 0)
        World.answerBg(1); Main.pump()            // B start ok → OPEN
        check(g1, "B open → OPEN", c.phase == FilesHub.Phase.OPEN, state(c))
        World.answerBg(0); Main.pump()            // A's late CONNECTION_LOST
        World.drainAll()
        settledOpen(g1, "late CONNECTION_LOST from a superseded client start (the phone's shape)", c)
        check(g1, "the screens never show LOST after B was OPEN", Main.q.isEmpty() && c.phase != FilesHub.Phase.LOST, state(c))
    }
    run { // A's raw open itself answers late (CONNECTION_DROPPED) after B is OPEN
        val c = stormToB()
        World.drop(); Main.pump(); World.reconnect(); Main.pump() // raw B pending at index 1
        World.answerRaw(1); Main.pump(); World.answerBg(); Main.pump() // B OPEN
        check(g1, "B open → OPEN (2)", c.phase == FilesHub.Phase.OPEN, state(c))
        World.answerRaw(0); World.drainAll()      // A: connection dropped
        settledOpen(g1, "late CONNECTION_DROPPED from a superseded raw open", c)
    }
    run { // A's start "succeeds" late on the dead connection (its channel then ends)
        val c = stormToB()
        World.lateStartSucceeds = true
        World.answerRaw(); Main.pump()
        World.drop(); Main.pump(); World.reconnect(); Main.pump()
        World.answerRaw(); Main.pump(); World.answerBg(1); Main.pump()
        val b = c.fs
        World.answerBg(0); World.drainAll()
        settledOpen(g1, "late success of a superseded start", c)
        check(g1, "late success: B stays the client (not replaced by A)", c.fs === b, "b=$b ${state(c)}")
    }
    run { // A's start fails late with another error
        val c = stormToB()
        World.lateStartOtherError = true
        World.answerRaw(); Main.pump()
        World.drop(); Main.pump(); World.reconnect(); Main.pump()
        World.answerRaw(); Main.pump(); World.answerBg(1); Main.pump()
        World.answerBg(0); World.drainAll()
        check(g1, "late other error of a superseded start → not FAILED", c.phase != FilesHub.Phase.FAILED, state(c))
        settledOpen(g1, "late other error", c)
    }

    // ---- storm: 20 drop/reconnect cycles, answers in a seeded random order (what the phone's threads may do)
    val g2 = "storm"
    var bad = 0; var worst = ""
    for (seed in 1..300) {
        val rnd = java.util.Random(seed.toLong())
        val (c, _) = attach(); World.drainAll()
        repeat(20) {
            World.drop(); if (rnd.nextBoolean()) Main.pump()
            World.reconnect()
            repeat(rnd.nextInt(4)) {
                when (rnd.nextInt(3)) {
                    0 -> Main.pump()
                    1 -> if (FakeSm.raws.isNotEmpty()) World.answerRaw(rnd.nextInt(FakeSm.raws.size))
                    else -> if (Bg.q.isNotEmpty()) World.answerBg(rnd.nextInt(Bg.q.size))
                }
            }
        }
        // the storm is over, the session stays CONNECTED: every late answer comes in, in random order
        var guard = 0
        while (Main.q.isNotEmpty() || FakeSm.raws.isNotEmpty() || Bg.q.isNotEmpty()) {
            when (rnd.nextInt(3)) {
                0 -> Main.pump()
                1 -> if (FakeSm.raws.isNotEmpty()) World.answerRaw(rnd.nextInt(FakeSm.raws.size)) else Main.pump()
                else -> if (Bg.q.isNotEmpty()) World.answerBg(rnd.nextInt(Bg.q.size)) else Main.pump()
            }
            if (++guard > 50_000) break
        }
        val ok = c.phase == FilesHub.Phase.OPEN && c.fs?.isOpen == true && c.fs?.epoch == World.epoch && World.leaked(c).isEmpty()
        if (!ok) { bad++; if (worst.isEmpty()) worst = "seed $seed: ${state(c)}" }
    }
    check(g2, "300 seeded storms (20 drops each): every one settles OPEN on the live connection, 0 leaks", bad == 0, "$bad of 300 stuck/leaky; first $worst")

    // ---- root channel + root probe (sibling paths)
    val g3 = "root" // sibling paths; the root-client case also self-heals on vc65 in this model (its channel ends)
    run { // a root client started on epoch 2 finishes after the epoch-3 reconnect
        val (c, _) = attach(); World.drainAll()
        World.lateStartSucceeds = true
        var answer: String? = "unset"
        FilesHub.openRoot(c) { e -> answer = e }  // raw root pending (epoch 1)
        World.answerRaw(); Main.pump()           // ok → Bg root start pending
        World.drop(); Main.pump(); World.reconnect(); World.drainAll()   // reopen opens the fs client on epoch 2 (Bg index ≥ 1)
        // the root start (index 0) was answered by drainAll in order; check what it left
        check(g3, "root client from a dropped connection is not kept", c.root == null || c.root?.epoch == World.epoch,
            "root=${c.root} answer=$answer")
        check(g3, "root: no leaked open client", World.leaked(c).isEmpty(), state(c))
        settledOpen(g3, "root storm", c)
    }
    run { // the sudo probe answered on the old connection isn't this connection's answer
        val (c, _) = attach(); World.drainAll()
        var got: Boolean? = null
        FilesHub.probeRoot(c) { got = it }
        World.drop(); Main.pump(); World.reconnect(); Main.pump()   // reopen clears rootProbe
        World.answerExec(0, forceOk = true); World.drainAll()       // the old connection's "ok" arrives now
        check(g3, "probe answered across a reconnect: rootProbe not set from the old connection", c.rootProbe == null, "rootProbe=${c.rootProbe} got=$got")
    }

    for ((k, v) in groups) println("  $k: ${v[0]} pass, ${v[1]} fail")
    println("FIX81 HUB: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
