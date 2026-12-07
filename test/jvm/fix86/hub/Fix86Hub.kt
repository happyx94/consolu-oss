// Lu Labs — Consolu 1.2.23 vc70, lane C57-B: fix86 `hub` against the REAL FilesHub connection code (tools/fix81_extract.py)
// + test/jvm/fix81/hub/Stubs.kt. The hub always gets the TREE's FilesOpenGen (a superset); members only the 1.2.23 hub has
// (Conn.rootNoAnswer, FilesHub.sessionConnected) are reached by REFLECTION, so the CONTROL (vc69 FilesHub) compiles and
// its misses are counted fails.
//   hang   : scope b (test phone finding 2) — a probe that timed out (hung sudo) or ended by a signal is "no answer": rootProbe
//            stays null, rootNoAnswer is set, the screen's decision is FAILED ("the server didn't answer the sudo check"),
//            never UNAVAILABLE ("needs passwordless sudo"); a real no stays UNAVAILABLE; a reconnect clears no-answer.
//   dedupe : rev-vc69 NIT-1 — a second probe while one runs = one exec, both callers answered; a second openRoot while one
//            runs = one raw open, both answered, no leaked root channel; a live root client is never overwritten (an
//            extra one is closed).
//   settle : rev-vc69 NIT-2 iii — a probe exec that failed outright is answered CLOSE_SETTLE_MS later (postDelayed), so a
//            drop the registry records meanwhile reads as the drop (sessionConnected=false → WAIT_OPEN, not root-failed).
//   closed : 1.2.23 C57-B2 (rev-vc70 NIT-1) — a channel that closed with no exit code + no timeout settles the same way.
//   edsudo : 1.2.23 C57-B2 (rev-vc70 SHOULD-1) — the editor's reading (the TREE's EditLines.sudoCheck) of each hub outcome.
package com.lulabs.consolu.fix81h

private var pass = 0
private var fail = 0
private val groups = LinkedHashMap<String, IntArray>()
private fun check(g: String, name: String, ok: Boolean, detail: String = "") {
    val a = groups.getOrPut(g) { IntArray(2) }
    if (ok) { pass++; a[0]++ } else { fail++; a[1]++; println("FAIL [$g] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun open(): FilesHub.Conn {
    World.reset()
    FilesHub.connLines.clear()
    SystemClock.autoStepMs = 0L
    val c = FilesHub.Conn(World.SID)
    FilesHub.conns[World.SID] = c
    c.listeners.add(FilesHub.ConnListener { })
    FilesHub.ensure(c)
    World.drainAll()
    return c
}

/** Conn.rootNoAnswer (1.2.23 only): null when the hub has no such member (CONTROL). */
private fun noAnswer(c: FilesHub.Conn): Boolean? = try {
    c.javaClass.methods.firstOrNull { it.name == "getRootNoAnswer" && it.parameterTypes.isEmpty() }?.invoke(c) as Boolean?
} catch (_: Throwable) { null }

/** FilesHub.sessionConnected(c) (1.2.23 only): null when absent (CONTROL). */
private fun connected(c: FilesHub.Conn): Boolean? = try {
    FilesHub.javaClass.methods.firstOrNull { it.name == "sessionConnected" && it.parameterTypes.size == 1 }?.invoke(FilesHub, c) as Boolean?
} catch (_: Throwable) { null }

/** FilesActivity.enterRoot's PROBE callback (1.2.23): execFailedOpen with the session state, then afterProbe. */
private fun decision(c: FilesHub.Conn, ok: Boolean, gen: Int): FilesOpenGen.RootEnter {
    val efo = FilesOpenGen.execFailedOpen(ok, c.rootProbe, c.phase == FilesHub.Phase.OPEN, FilesOpenGen.stale(gen, c.openGen), connected(c) ?: true)
    return FilesOpenGen.afterProbe(ok, c.rootProbe, efo)
}

private fun rootClientsOpen() = World.clients.filter { it.root && it.isOpen }

fun main() {
    // ------------------------------------------------------------------ hang (scope b)
    var g = "hang"
    run {
        val c = open()
        check(g, "setup: OPEN", c.phase == FilesHub.Phase.OPEN, "${c.phase}")
        var got: Boolean? = null
        val gen = c.openGen
        FilesHub.probeRoot(c) { got = it }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(ExecOutput(null, "", timedOut = true), null) } // the 10 s exec timeout: sudo hung
        Main.pump()
        check(g, "timed-out probe: done(false), rootProbe stays null (not a stored no)", got == false && c.rootProbe == null, "got=$got probe=${c.rootProbe}")
        check(g, "timed-out probe: rootNoAnswer = true", noAnswer(c) == true, "${noAnswer(c)}")
        check(g, "timed-out probe → FAILED (the server didn't answer the sudo check), never UNAVAILABLE", decision(c, got == true, gen) == FilesOpenGen.RootEnter.FAILED, "${decision(c, got == true, gen)}")
        check(g, "the ⋮ row after a hang: NO_ANSWER (enabled), not UNAVAILABLE",
            FilesOpenGen.rootRow(true, c.rootProbe, false, noAnswer(c) == true) == FilesOpenGen.RootRow.NO_ANSWER &&
                FilesOpenGen.rootRowEnabled(FilesOpenGen.rootRow(true, c.rootProbe, false, noAnswer(c) == true)),
            "${FilesOpenGen.rootRow(true, c.rootProbe, false, noAnswer(c) == true)}")
        // a tap probes again: a new exec (the first one is over), and a real yes then clears no-answer
        var got2: Boolean? = null
        FilesHub.probeRoot(c) { got2 = it }
        check(g, "tap after a hang: probes again (1 new exec)", FakeSm.execs.size == 1, "execs=${FakeSm.execs.size}")
        if (FakeSm.execs.isNotEmpty()) World.answerExec()
        Main.pump()
        check(g, "the retry answers yes → rootProbe true, no-answer cleared", got2 == true && c.rootProbe == true && noAnswer(c) == false, "got2=$got2 probe=${c.rootProbe} na=${noAnswer(c)}")
    }
    run {
        val c = open()
        var got: Boolean? = null
        val gen = c.openGen
        FilesHub.probeRoot(c) { got = it }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(ExecOutput(null, ""), null) } // ended by a signal: no exit status
        Main.pump()
        check(g, "signal (exit status null): rootProbe null + no-answer, → FAILED", got == false && c.rootProbe == null && noAnswer(c) == true &&
            decision(c, false, gen) == FilesOpenGen.RootEnter.FAILED, "got=$got probe=${c.rootProbe} na=${noAnswer(c)}")
    }
    run {
        val c = open()
        var got: Boolean? = null
        val gen = c.openGen
        FilesHub.probeRoot(c) { got = it }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(ExecOutput(1, "sudo: a password is required"), null) }
        Main.pump()
        check(g, "a real no (exit 1) stays rootProbe=false → UNAVAILABLE (passwordless-sudo text), no-answer false",
            got == false && c.rootProbe == false && noAnswer(c) == false && decision(c, false, gen) == FilesOpenGen.RootEnter.UNAVAILABLE,
            "got=$got probe=${c.rootProbe} na=${noAnswer(c)}")
    }
    run {
        val c = open()
        var got: Boolean? = null
        FilesHub.probeRoot(c) { got = it }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(ExecOutput(0, "ok", timedOut = true), null) } // timed out even though some output came
        Main.pump()
        check(g, "timedOut wins over an \"ok\" in the output: no answer, not stored", got == false && c.rootProbe == null && noAnswer(c) == true, "got=$got probe=${c.rootProbe}")
    }
    run {
        val c = open()
        FilesHub.probeRoot(c) { }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(ExecOutput(null, "", timedOut = true), null) }
        Main.pump()
        World.drop(); Main.pump(); World.reconnect(); World.drainAll()
        check(g, "a reconnect clears no-answer (the new connection gets a fresh probe)", c.phase == FilesHub.Phase.OPEN && noAnswer(c) == false && c.rootProbe == null,
            "${c.phase} na=${noAnswer(c)} probe=${c.rootProbe}")
    }

    // ------------------------------------------------------------------ dedupe (rev-vc69 NIT-1)
    g = "dedupe"
    run {
        val c = open()
        val got = ArrayList<Boolean>()
        FilesHub.probeRoot(c) { got.add(it) }
        FilesHub.probeRoot(c) { got.add(it) } // a tap on Checking sudo… while the probe runs
        check(g, "two probes while one runs: 1 exec", FakeSm.execs.size == 1, "execs=${FakeSm.execs.size}")
        World.drainAll()
        check(g, "both callers answered with the one answer (true, true)", got == listOf(true, true), "$got")
    }
    run {
        val c = open()
        val errs = ArrayList<String?>()
        FilesHub.openRoot(c) { errs.add(it) }
        FilesHub.openRoot(c) { errs.add(it) } // second entry while the first open is in flight
        check(g, "two openRoot while one runs: 1 raw open", FakeSm.raws.size == 1, "raws=${FakeSm.raws.size}")
        World.drainAll()
        check(g, "both callers answered null (opened)", errs == listOf<String?>(null, null), "$errs")
        check(g, "one root client open, held by the Conn; nothing leaked", rootClientsOpen().size == 1 && c.root === rootClientsOpen().firstOrNull() && World.leaked(c).isEmpty(),
            "open=${rootClientsOpen()} root=${c.root} leaked=${World.leaked(c)}")
    }
    run {
        val c = open()
        val errs = ArrayList<String?>()
        FilesHub.openRoot(c) { errs.add(it) }
        World.answerRaw(); Main.pump()
        // another root client became the Conn's meanwhile (a path that bypassed the in-flight guard): never overwritten
        val other = SftpClient(World.epoch, true).also { World.clients.add(it) }
        c.root = other
        World.drainAll()
        check(g, "a live held root client is kept; the extra one is closed (no leak)", c.root === other && other.isOpen && World.leaked(c).isEmpty() && rootClientsOpen().size == 1,
            "root=${c.root} leaked=${World.leaked(c)} open=${rootClientsOpen()}")
        check(g, "…and the caller is answered null", errs == listOf<String?>(null), "$errs")
    }
    run {
        // the NIT-1 storm: 50 rounds of tap + tap-on-Checking with random drops, no root client ever leaked
        val rnd = java.util.Random(86)
        var leaks = 0; var maxOpen = 0; var rounds = 0; var unanswered = 0
        repeat(50) {
            val c = open()
            var answered = 0
            FilesHub.openRoot(c) { answered++ }
            if (rnd.nextBoolean()) { World.answerRaw(); Main.pump() }
            FilesHub.openRoot(c) { answered++ }
            if (rnd.nextInt(4) == 0) { World.drop(); Main.pump(); World.reconnect() }
            World.drainAll()
            if (World.leaked(c).isNotEmpty()) leaks++
            maxOpen = maxOf(maxOpen, rootClientsOpen().size)
            if (answered != 2) unanswered++
            rounds++
        }
        check(g, "storm $rounds rounds: 0 leaked root channels, ≤1 root client open, every caller answered",
            leaks == 0 && maxOpen <= 1 && unanswered == 0, "leaks=$leaks maxOpen=$maxOpen unanswered=$unanswered")
    }

    // ------------------------------------------------------------------ settle (rev-vc69 NIT-2 iii)
    g = "settle"
    run {
        val c = open()
        var got: Boolean? = null
        val gen = c.openGen
        Main.holdDelayed = true
        FilesHub.probeRoot(c) { got = it }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(null, ConnectFailure(FailureCause.UNKNOWN, "channel failed")) }
        Main.pump()
        check(g, "exec failed outright: not answered before CLOSE_SETTLE_MS", got == null && Main.delayed.size == 1, "got=$got delayed=${Main.delayed.size}")
        World.state = SessionState.RECONNECTING // the drop the registry recorded meanwhile
        Main.holdDelayed = false; Main.fireDelayed(); Main.pump()
        check(g, "answered after the settle: done(false), nothing stored", got == false && c.rootProbe == null, "got=$got probe=${c.rootProbe}")
        check(g, "sessionConnected = false after the drop", connected(c) == false, "${connected(c)}")
        check(g, "the drop reads as the drop: request kept (WAIT_OPEN), not root-failed", decision(c, false, gen) == FilesOpenGen.RootEnter.WAIT_OPEN, "${decision(c, false, gen)}")
        World.state = SessionState.CONNECTED
        check(g, "sessionConnected = true while CONNECTED", connected(c) == true, "${connected(c)}")
    }
    run {
        val c = open()
        var got: Boolean? = null
        val gen = c.openGen
        FilesHub.probeRoot(c) { got = it }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(null, ConnectFailure(FailureCause.UNKNOWN, "timed out")) }
        Main.pump()
        check(g, "exec failure on a CONNECTED session stays root-failed (fix85's case still holds)",
            got == false && decision(c, false, gen) == FilesOpenGen.RootEnter.FAILED, "got=$got ${decision(c, false, gen)}")
    }

    // ------------------------------------------------------------------ closed (1.2.23 C57-B2, rev-vc70 NIT-1)
    // A channel that CLOSED with no exit code and no timeout (JSch closes a dropping session's channels before the
    // session reads disconnected) settles CLOSE_SETTLE_MS like an outright failure: during a drop → the request is kept
    // (WAIT_OPEN), never "the server didn't answer"; on a session still CONNECTED → no answer (FAILED with retry).
    g = "closed"
    run {
        val c = open()
        var got: Boolean? = null
        val gen = c.openGen
        Main.holdDelayed = true
        FilesHub.probeRoot(c) { got = it }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(ExecOutput(null, ""), null) } // channel closed: no exit status, not the timeout
        Main.pump()
        check(g, "closed channel, no exit code: not answered before CLOSE_SETTLE_MS (deferred)", got == null && Main.delayed.size == 1, "got=$got delayed=${Main.delayed.size}")
        check(g, "closed channel: no-answer NOT flagged before the settle", noAnswer(c) == false, "${noAnswer(c)}")
        World.state = SessionState.RECONNECTING // the registry records the drop meanwhile
        Main.holdDelayed = false; Main.fireDelayed(); Main.pump()
        check(g, "after the settle during a drop: done(false), rootProbe null, no-answer false", got == false && c.rootProbe == null && noAnswer(c) == false,
            "got=$got probe=${c.rootProbe} na=${noAnswer(c)}")
        check(g, "during a drop the screen keeps the request (WAIT_OPEN), not \"didn't answer\"", decision(c, false, gen) == FilesOpenGen.RootEnter.WAIT_OPEN, "${decision(c, false, gen)}")
        check(g, "the ⋮ row during that drop is not NO_ANSWER", FilesOpenGen.rootRow(true, c.rootProbe, false, noAnswer(c) == true) != FilesOpenGen.RootRow.NO_ANSWER)
        World.state = SessionState.CONNECTED
    }
    run {
        val c = open()
        var got: Boolean? = null
        val gen = c.openGen
        Main.holdDelayed = true
        FilesHub.probeRoot(c) { got = it }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(ExecOutput(null, ""), null) } // a signal on a session that stays up
        Main.pump()
        check(g, "signal on a live session: deferred too", got == null && Main.delayed.size == 1, "got=$got delayed=${Main.delayed.size}")
        Main.holdDelayed = false; Main.fireDelayed(); Main.pump()
        check(g, "still CONNECTED after the settle → no answer (rootNoAnswer) → FAILED, never UNAVAILABLE",
            got == false && c.rootProbe == null && noAnswer(c) == true && decision(c, false, gen) == FilesOpenGen.RootEnter.FAILED,
            "got=$got probe=${c.rootProbe} na=${noAnswer(c)} ${decision(c, false, gen)}")
    }
    run {
        val c = open()
        var got: Boolean? = null
        Main.holdDelayed = true
        FilesHub.probeRoot(c) { got = it }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(ExecOutput(null, "", timedOut = true), null) }
        Main.pump()
        check(g, "a timeout (hung sudo) is answered at once, not deferred, and flags no-answer", got == false && Main.delayed.isEmpty() && noAnswer(c) == true,
            "got=$got delayed=${Main.delayed.size} na=${noAnswer(c)}")
        Main.holdDelayed = false
    }
    run {
        val c = open()
        var got: Boolean? = null
        Main.holdDelayed = true
        FilesHub.probeRoot(c) { got = it }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(ExecOutput(1, "sudo: a password is required"), null) }
        Main.pump()
        check(g, "a real exit code (1) is answered at once (not deferred), stored as no", got == false && Main.delayed.isEmpty() && c.rootProbe == false,
            "got=$got delayed=${Main.delayed.size} probe=${c.rootProbe}")
        Main.holdDelayed = false
    }

    // ------------------------------------------------------------------ edsudo (1.2.23 C57-B2, rev-vc70 SHOULD-1)
    // The editor's reading of each hub outcome (EditLines.sudoCheck(ok, c.rootProbe), the tree's rule): only a real exit
    // code is an answer — a hang / timeout / signal / failed exec is NO_ANSWER (Try again), never the no-sudo block.
    g = "edsudo"
    fun editorReads(feed: (FakeSm.PendingExec) -> Unit, drop: Boolean = false): com.lulabs.consolu.ui.edit.EditLines.SudoCheck? {
        val c = open()
        var got: Boolean? = null
        Main.holdDelayed = true
        FilesHub.probeRoot(c) { got = it }
        val p = FakeSm.execs.removeAt(0)
        Main.post { feed(p) }
        Main.pump()
        if (drop) World.state = SessionState.RECONNECTING
        Main.holdDelayed = false; Main.fireDelayed(); Main.pump()
        World.state = SessionState.CONNECTED
        return got?.let { com.lulabs.consolu.ui.edit.EditLines.sudoCheck(it, c.rootProbe) }
    }
    val E = com.lulabs.consolu.ui.edit.EditLines.SudoCheck.NO_ANSWER
    check(g, "timeout (hung sudo) → NO_ANSWER", editorReads({ it.done(ExecOutput(null, "", timedOut = true), null) }) == E)
    check(g, "signal (no exit status) → NO_ANSWER", editorReads({ it.done(ExecOutput(null, ""), null) }) == E)
    check(g, "exec failed outright → NO_ANSWER", editorReads({ it.done(null, ConnectFailure(FailureCause.UNKNOWN, "channel failed")) }) == E)
    check(g, "closed channel during a drop → NO_ANSWER (not NO)", editorReads({ it.done(ExecOutput(null, ""), null) }, drop = true) == E)
    check(g, "real no (exit 1) → NO (the passwordless block)", editorReads({ it.done(ExecOutput(1, "sudo: a password is required"), null) }) == com.lulabs.consolu.ui.edit.EditLines.SudoCheck.NO)
    run {
        val c = open()
        var got: Boolean? = null
        FilesHub.probeRoot(c) { got = it }
        World.answerExec(); Main.pump()
        check(g, "real yes → YES", got?.let { com.lulabs.consolu.ui.edit.EditLines.sudoCheck(it, c.rootProbe) } == com.lulabs.consolu.ui.edit.EditLines.SudoCheck.YES, "got=$got probe=${c.rootProbe}")
        // the cached answer of the same connection (no new exec) reads the same
        var got2: Boolean? = null
        FilesHub.probeRoot(c) { got2 = it }
        check(g, "cached yes on the same connection → YES, no new exec", FakeSm.execs.isEmpty() && got2 == true &&
            com.lulabs.consolu.ui.edit.EditLines.sudoCheck(true, c.rootProbe) == com.lulabs.consolu.ui.edit.EditLines.SudoCheck.YES)
    }
    run {
        // Try again after a no-answer asks again (a new exec) and a real no then reads NO
        val c = open()
        FilesHub.probeRoot(c) { }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(ExecOutput(null, "", timedOut = true), null) }; Main.pump()
        var got: Boolean? = null
        FilesHub.probeRoot(c) { got = it }
        val q = if (FakeSm.execs.isEmpty()) null else FakeSm.execs.removeAt(0)
        check(g, "Try again after a no-answer: a new exec", q != null)
        if (q != null) { Main.post { q.done(ExecOutput(1, "sudo: a password is required"), null) }; Main.pump() }
        check(g, "… and a real no then reads NO", got == false && com.lulabs.consolu.ui.edit.EditLines.sudoCheck(false, c.rootProbe) == com.lulabs.consolu.ui.edit.EditLines.SudoCheck.NO,
            "got=$got probe=${c.rootProbe}")
    }

    for ((k, v) in groups) println("  $k: ${v[0]} pass, ${v[1]} fail")
    println("FIX86 HUB: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
