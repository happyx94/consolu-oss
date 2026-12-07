// Lu Labs — Consolu 1.2.22 vc69, lane C56-B: fix85 `hub` against the REAL FilesHub connection code (tools/fix81_extract.py)
// + test/jvm/fix81/hub/Stubs.kt. The hub always gets the TREE's FilesOpenGen (a superset), so the CONTROL (vc68 FilesHub)
// compiles and its misses are counted fails.
//   log   : NIT-3 — an ignored settled close logs the precise word (held / ended / drop), never "drop" for all; every
//           ConsoluConn line is `files <what> s=<sessionId>` + word/counter pairs only (no host, user, path).
//   probe : rev-vc68 NIT-2 — the probe's exec fails with no answer while the Conn stays OPEN on the same generation →
//           execFailedOpen (FilesActivity's formula) → afterProbe = FAILED (root-failed text), not a silent park; the same
//           failure caused by a drop keeps the request (WAIT_OPEN); a real "no" → UNAVAILABLE.
//   row   : NIT-C (test phone row 6i) — a screen that re-renders its open ⋮ sheet's root row on every Conn change / probe answer
//           (FilesActivity.refreshRootRow; the model below = rootRow(open, probe, pending)): while reconnecting the row is
//           QUEUE (enabled), a tap remembers it (QUEUED), and after the reconnect + probe the request goes and the row
//           reads READY without reopening the sheet; a request older than ROOT_PENDING_MS is not applied.
package com.lulabs.consolu.fix81h

private var pass = 0
private var fail = 0
private val groups = LinkedHashMap<String, IntArray>()
private fun check(g: String, name: String, ok: Boolean, detail: String = "") {
    val a = groups.getOrPut(g) { IntArray(2) }
    if (ok) { pass++; a[0]++ } else { fail++; a[1]++; println("FAIL [$g] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun open(autoStep: Long = 0L): FilesHub.Conn {
    World.reset()
    FilesHub.connLines.clear()
    SystemClock.autoStepMs = autoStep
    val c = FilesHub.Conn(World.SID)
    FilesHub.conns[World.SID] = c
    c.listeners.add(FilesHub.ConnListener { })
    FilesHub.ensure(c)
    World.drainAll()
    return c
}

private fun closeLines() = FilesHub.connLines.filter { it.startsWith("files close ") }

/** Kill the live SFTP client with delayed runnables held (the settle waits), run [between], then let the settle fire. */
private fun closeThen(c: FilesHub.Conn, between: () -> Unit) {
    val fs = c.fs as? SftpClient ?: run { println("note: no live client to close (${c.phase})"); return }
    Main.holdDelayed = true
    fs.kill()
    Main.pump()
    between()
    Main.pump()
    Main.holdDelayed = false
    Main.fireDelayed()
    Main.pump()
}

/** The screen side of the probe (FilesActivity.enterRoot's PROBE branch, 1.2.22). */
private fun probeDecision(c: FilesHub.Conn, ok: Boolean, gen: Int): FilesOpenGen.RootEnter {
    val execFailedOpen = !ok && c.rootProbe == null && c.phase == FilesHub.Phase.OPEN && !FilesOpenGen.stale(gen, c.openGen)
    return FilesOpenGen.afterProbe(ok, c.rootProbe, execFailedOpen)
}

/** A Files screen with the ⋮ sheet open: its root row re-rendered on every Conn change (refreshRootRow's model). */
private class Screen(val c: FilesHub.Conn) : FilesHub.ConnListener {
    var pendingAt = -1L
    val pending get() = pendingAt >= 0
    var asRoot = false
    var probing = false
    val rows = ArrayList<FilesOpenGen.RootRow>()
    var applied = 0
    fun row() = FilesOpenGen.rootRow(c.phase == FilesHub.Phase.OPEN, c.rootProbe, pending)
    fun render() { val r = row(); if (rows.lastOrNull() != r) rows.add(r) }
    override fun onConn(c: FilesHub.Conn) {
        render()
        if (c.phase == FilesHub.Phase.OPEN && c.rootProbe == null && !probing) {
            probing = true
            FilesHub.probeRoot(c) { _ -> probing = false; render(); onConn(c) }
        }
        if (c.phase == FilesHub.Phase.OPEN && pending && !asRoot) {
            val live = FilesOpenGen.pendingLive(pendingAt, SystemClock.now)
            pendingAt = -1L
            if (live) tap() else render()
        }
    }
    fun tap() {
        when (FilesOpenGen.rootEnter(c.phase == FilesHub.Phase.OPEN, c.rootProbe)) {
            FilesOpenGen.RootEnter.WAIT_OPEN -> { pendingAt = SystemClock.now; render() }
            FilesOpenGen.RootEnter.GO -> { asRoot = true; applied++; render() }
            FilesOpenGen.RootEnter.PROBE -> { pendingAt = SystemClock.now; render() }
            else -> {}
        }
    }
}

fun main() {
    // ------------------------------------------------------------------ log (NIT-3)
    var g = "log"
    run {
        val c = open()
        check(g, "setup: OPEN", c.phase == FilesHub.Phase.OPEN, "${c.phase}")
        closeThen(c) { FilesHub.retry(c) } // Try again while the settle waits: an open in flight owns the channel
        check(g, "held: a close settled while an open is in flight logs verdict=held", closeLines() == listOf("files close s=${World.SID} verdict=held"), "${closeLines()}")
        World.drainAll()
        check(g, "held: the Conn is OPEN again afterwards", c.phase == FilesHub.Phase.OPEN, "${c.phase}")
    }
    run {
        val c = open()
        closeThen(c) { World.endSession() }
        check(g, "ended: a close settled after the session ended logs verdict=ended", closeLines() == listOf("files close s=${World.SID} verdict=ended"), "${closeLines()}")
    }
    run {
        val c = open()
        closeThen(c) { World.drop() }
        check(g, "drop: a close settled after a drop logs verdict=drop", closeLines() == listOf("files close s=${World.SID} verdict=drop"), "${closeLines()}")
    }
    run {
        val c = open()
        closeThen(c) { World.drop(); Main.pump(); World.reconnect() }
        check(g, "drop: drop + reconnect before the settle still logs verdict=drop (fix84's log test)", closeLines() == listOf("files close s=${World.SID} verdict=drop"), "${closeLines()}")
        World.drainAll()
        check(g, "drop: OPEN on the new connection", c.phase == FilesHub.Phase.OPEN && (c.fs as SftpClient).epoch == World.epoch, "${c.phase}")
    }
    run {
        val c = open()
        closeThen(c) { }
        check(g, "a real sftp-server exit on a CONNECTED session is not ignored (reopen counted)",
            closeLines().isEmpty() && FilesHub.connLines.any { it.startsWith("files reopen s=${World.SID} n=1 counted=yes") }, "${FilesHub.connLines}")
    }
    // every line any scenario above (and a storm) produced: s=<id> + word/counter pairs only
    run {
        val all = ArrayList<String>()
        val c = open()
        repeat(6) { i ->
            closeThen(c) { if (i % 3 == 0) World.drop() else if (i % 3 == 1) FilesHub.retry(c) }
            all += FilesHub.connLines; FilesHub.connLines.clear()
            if (World.state != SessionState.CONNECTED) World.reconnect()
            World.drainAll(); all += FilesHub.connLines; FilesHub.connLines.clear()
        }
        val shape = Regex("""^files (close|reopen|keeps-closing|reconnect) s=${World.SID}( [a-z]+=[A-Za-z0-9]+)+$""")
        val bad = all.filter { !shape.matches(it) }
        check(g, "ConsoluConn lines: only s=<id> + word/counter pairs (${all.size} lines)", all.isNotEmpty() && bad.isEmpty(), "$bad")
        val words = all.mapNotNull { Regex("verdict=([a-z]+)").find(it)?.groupValues?.get(1) }.toSet()
        check(g, "verdict words are from {held, ended, drop, stale, lost}", (words - setOf("held", "ended", "drop", "stale", "lost")).isEmpty(), "$words")
    }

    // ------------------------------------------------------------------ probe (rev-vc68 NIT-2)
    g = "probe"
    run {
        val c = open()
        var got: Boolean? = null
        val gen = c.openGen
        FilesHub.probeRoot(c) { got = it }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(null, ConnectFailure(FailureCause.UNKNOWN, "timed out")) } // exec timeout, connection fine
        Main.pump()
        check(g, "exec failure while OPEN: done(false), no answer kept, still OPEN", got == false && c.rootProbe == null && c.phase == FilesHub.Phase.OPEN, "got=$got probe=${c.rootProbe} ${c.phase}")
        check(g, "exec failure while OPEN → FAILED (root-failed text), not a silent park", probeDecision(c, got!!, gen) == FilesOpenGen.RootEnter.FAILED, "${probeDecision(c, got!!, gen)}")
    }
    run {
        val c = open()
        var got: Boolean? = null
        val gen = c.openGen
        FilesHub.probeRoot(c) { got = it }
        World.drop(); Main.pump()
        World.answerExec()
        Main.pump()
        check(g, "exec lost with a drop → the request is kept (WAIT_OPEN)", got == false && probeDecision(c, false, gen) == FilesOpenGen.RootEnter.WAIT_OPEN, "got=$got ${c.phase} ${probeDecision(c, false, gen)}")
    }
    run {
        val c = open()
        var got: Boolean? = null
        val gen = c.openGen
        FilesHub.probeRoot(c) { got = it }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(ExecOutput(1, "sudo: a password is required"), null) }
        Main.pump()
        check(g, "a real no → rootProbe=false → UNAVAILABLE", got == false && c.rootProbe == false && probeDecision(c, false, gen) == FilesOpenGen.RootEnter.UNAVAILABLE, "got=$got probe=${c.rootProbe}")
    }
    run {
        val c = open()
        var got: Boolean? = null
        val gen = c.openGen
        FilesHub.probeRoot(c) { got = it }
        World.answerExec()
        Main.pump()
        check(g, "a yes → GO", got == true && c.rootProbe == true && probeDecision(c, true, gen) == FilesOpenGen.RootEnter.GO, "got=$got probe=${c.rootProbe}")
    }

    // ------------------------------------------------------------------ row (NIT-C, test phone row 6i)
    g = "row"
    run {
        val c = open()
        val s = Screen(c); c.listeners.add(s)
        World.drop(); Main.pump()
        check(g, "reconnecting: the row is QUEUE (enabled), not a greyed Checking sudo…", s.row() == FilesOpenGen.RootRow.QUEUE && FilesOpenGen.rootRowEnabled(s.row()), "${s.row()} ${c.phase}")
        s.tap()
        check(g, "tap while reconnecting: request remembered, row QUEUED", s.pending && s.row() == FilesOpenGen.RootRow.QUEUED, "${s.row()}")
        SystemClock.now += 20_000
        World.reconnect()
        World.drainAll()
        check(g, "after reconnect + probe: the request went (as root) by itself", s.asRoot && s.applied == 1, "asRoot=${s.asRoot} applied=${s.applied} rows=${s.rows}")
        check(g, "the open sheet's row changed after the reconnect without reopening it", s.rows.contains(FilesOpenGen.RootRow.QUEUED) && s.rows.last() == FilesOpenGen.RootRow.READY, "${s.rows}")
    }
    run {
        val c = open()
        val s = Screen(c); c.listeners.add(s)
        World.drop(); Main.pump()
        World.reconnect()
        World.drainAll()
        check(g, "no tap: after reconnect the open sheet reads READY (was stuck on Checking sudo… in 1.2.21)", s.rows.last() == FilesOpenGen.RootRow.READY && !s.asRoot, "${s.rows}")
    }
    run {
        val c = open()
        val s = Screen(c); c.listeners.add(s)
        World.drop(); Main.pump()
        s.tap()
        SystemClock.now += FilesOpenGen.ROOT_PENDING_MS + 5_000
        World.reconnect()
        World.drainAll()
        check(g, "a request older than ROOT_PENDING_MS is not applied", !s.asRoot && !s.pending && s.applied == 0, "asRoot=${s.asRoot} pending=${s.pending}")
    }
    run {
        val c = open()
        val s = Screen(c); c.listeners.add(s)
        World.drop(); Main.pump()
        s.tap()
        World.reconnect()
        // the probe answers "no" on the new connection
        Main.pump()
        while (FakeSm.raws.isNotEmpty() || Bg.q.isNotEmpty()) { if (FakeSm.raws.isNotEmpty()) World.answerRaw() else World.answerBg(); Main.pump() }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(ExecOutput(1, ""), null) }
        Main.pump()
        check(g, "probe says no after reconnect: row UNAVAILABLE (disabled), not as root", s.rows.last() == FilesOpenGen.RootRow.UNAVAILABLE && !FilesOpenGen.rootRowEnabled(s.rows.last()) && !s.asRoot, "${s.rows}")
    }

    for ((k, v) in groups) println("  $k: ${v[0]} pass, ${v[1]} fail")
    println("FIX85 HUB: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
