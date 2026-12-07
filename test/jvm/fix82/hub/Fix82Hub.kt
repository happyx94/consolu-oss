// Lu Labs — Consolu 1.2.19 vc66, lane C53-B2: fix82 `hub` — rev-vc66 NIT-1. FilesHub.clientClosed's quiet re-open
// (sftp-server ended while SSH is fine) runs openFs 400 ms later. Before B2 that delayed openFs carried no generation: a
// reconnect (or a screen re-attach) that opened a client inside those 400 ms was followed by a SECOND open whose client
// overwrote c.fs without closing the first one (a leaked SFTP channel). Runs the REAL FilesHub connection code
// (tools/fix81_extract.py) against test/jvm/fix81/hub/Stubs.kt with Main.holdDelayed, so the test fires the delayed
// runnable when it wants. Tree: all pass. CONTROL (FIX82_HUB_SRC = the pre-B2 vc66 FilesHub.kt): `nit1` fails as counts.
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
    val c = FilesHub.Conn(World.SID)
    FilesHub.conns[World.SID] = c
    val s = Seen()
    c.listeners.add(s)
    FilesHub.ensure(c)
    return c to s
}

private fun state(c: FilesHub.Conn) = "phase=${c.phase} fs=${c.fs} open=${c.fs?.isOpen} leaked=${World.leaked(c)} clients=${World.clients}"

private fun settledOpen(g: String, name: String, c: FilesHub.Conn) {
    check(g, "$name: phase OPEN once everything settled", c.phase == FilesHub.Phase.OPEN, state(c))
    check(g, "$name: the Conn holds an open client of the live connection", c.fs?.isOpen == true && c.fs?.epoch == World.epoch, state(c))
    check(g, "$name: no leaked open SFTP client", World.leaked(c).isEmpty(), state(c))
}

fun main() {
    val g1 = "nit1"
    run { // the sftp-server ends; a drop + reconnect happen inside the 400 ms; the reconnect's open wins; then the delayed open fires
        val (c, _) = attach(); World.drainAll()
        Main.holdDelayed = true
        c.fs!!.kill(); Main.pump()                                 // clientClosed → quiet re-open scheduled (held)
        check(g1, "quiet re-open scheduled (1 delayed runnable, phase OPENING)", Main.delayed.size == 1 && c.phase == FilesHub.Phase.OPENING, state(c))
        World.drop(); Main.pump(); World.reconnect(); World.drainAll() // reopen → open B → OPEN
        check(g1, "reconnect's open → OPEN", c.phase == FilesHub.Phase.OPEN, state(c))
        val b = c.fs
        Main.fireDelayed(); World.drainAll()
        settledOpen(g1, "reconnect inside the 400 ms", c)
        check(g1, "reconnect inside the 400 ms: B stays the client, no second open", c.fs === b && World.clients.size == 2, "b=$b ${state(c)}")
    }
    run { // the sftp-server ends; the screen re-attaches (ensure) and its open finishes inside the 400 ms
        val (c, _) = attach(); World.drainAll()
        Main.holdDelayed = true
        c.fs!!.kill(); Main.pump()
        FilesHub.ensure(c); World.drainAll()                        // re-attach opens B (same generation)
        check(g1, "re-attach's open → OPEN", c.phase == FilesHub.Phase.OPEN, state(c))
        val b = c.fs
        Main.fireDelayed(); World.drainAll()
        settledOpen(g1, "re-attach inside the 400 ms", c)
        check(g1, "re-attach inside the 400 ms: B stays the client, no second open", c.fs === b && World.clients.size == 2, "b=$b ${state(c)}")
    }

    val g2 = "keep" // behaviour that must not change (passes on both)
    run { // nothing else happens: the quiet re-open still re-opens
        val (c, _) = attach(); World.drainAll()
        Main.holdDelayed = true
        val first = c.fs!!
        first.kill(); Main.pump()
        check(g2, "before the 400 ms: no client, OPENING", c.fs == null && c.phase == FilesHub.Phase.OPENING, state(c))
        Main.fireDelayed(); World.drainAll()
        settledOpen(g2, "quiet re-open with nothing in between", c)
        check(g2, "quiet re-open made a new client", c.fs !== first && World.clients.size == 2, state(c))
    }
    run { // the session ends inside the 400 ms
        val (c, _) = attach(); World.drainAll()
        Main.holdDelayed = true
        c.fs!!.kill(); Main.pump()
        World.endSession(); World.drainAll()
        Main.fireDelayed(); World.drainAll()
        check(g2, "ended inside the 400 ms → ENDED, no open client, no new open", c.phase == FilesHub.Phase.ENDED && World.clients.none { it.isOpen } && World.clients.size == 1, state(c))
    }
    run { // rev-vc66 NIT-1 (i), checked: 3 sftp-server exits in a row with SSH up never strand the Conn in LOST
        // (reopenTries is reset by every successful open, and clientClosed only runs for the client that open installed)
        val (c, s) = attach(); World.drainAll()
        repeat(3) { c.fs!!.kill(); World.drainAll() }
        settledOpen(g2, "3 quiet closes in a row", c)
        check(g2, "3 quiet closes: never LOST, 4 clients made", FilesHub.Phase.LOST !in s.phases && World.clients.size == 4, "phases=${s.phases} ${state(c)}")
    }

    val g3 = "storm" // drops, reconnects, sftp-server exits and late delayed runnables in a seeded random order
    var bad = 0; var worst = ""
    for (seed in 1..300) {
        val rnd = java.util.Random(seed.toLong())
        val (c, _) = attach(); World.drainAll()
        Main.holdDelayed = true
        repeat(25) {
            when (rnd.nextInt(6)) {
                0 -> { World.drop(); if (rnd.nextBoolean()) Main.pump(); World.reconnect() }
                1 -> c.fs?.takeIf { it.isOpen && World.state == SessionState.CONNECTED }?.kill()
                2 -> Main.fireDelayed()
                3 -> Main.pump()
                4 -> if (FakeSm.raws.isNotEmpty()) World.answerRaw(rnd.nextInt(FakeSm.raws.size))
                else -> if (Bg.q.isNotEmpty()) World.answerBg(rnd.nextInt(Bg.q.size))
            }
        }
        var guard = 0
        while (Main.q.isNotEmpty() || FakeSm.raws.isNotEmpty() || Bg.q.isNotEmpty() || Main.delayed.isNotEmpty()) {
            when (rnd.nextInt(4)) {
                0 -> Main.pump()
                1 -> if (FakeSm.raws.isNotEmpty()) World.answerRaw(rnd.nextInt(FakeSm.raws.size)) else Main.pump()
                2 -> if (Bg.q.isNotEmpty()) World.answerBg(rnd.nextInt(Bg.q.size)) else Main.pump()
                else -> Main.fireDelayed()
            }
            if (++guard > 50_000) break
        }
        val ok = c.phase == FilesHub.Phase.OPEN && c.fs?.isOpen == true && c.fs?.epoch == World.epoch && World.leaked(c).isEmpty()
        if (!ok) { bad++; if (worst.isEmpty()) worst = "seed $seed: ${state(c)}" }
    }
    check(g3, "300 seeded storms with sftp-server exits: every one settles OPEN on the live connection, 0 leaks", bad == 0, "$bad of 300 stuck/leaky; first $worst")

    for ((k, v) in groups) println("  $k: ${v[0]} pass, ${v[1]} fail")
    println("FIX82 HUB: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
