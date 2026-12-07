// Lu Labs — Consolu 1.2.23 vc70, lane C57-B (scope g): why does fix84's 200-storm drop test fail 129/200 on the vc66
// (1.2.19) sources when 1.2.19 passed test phone row 6a 3/3? Same storm as Fix84Hub's `drop` group (same EdModel, same REAL
// FilesHub via fix81_extract, same seeds), with ONE knob: pIoAfterDeath = how often the editor's queued open io runs only
// AFTER the main thread has already handled the connection's death (→ no client at io start → EditSession.engine's
// IOException "Not connected", which vc66's OpenRetry doesn't count as a connection loss → the open gives up).
// Fix84Hub hard-codes 0.5 (rnd.nextBoolean()). Also counts how many storm cycles ended with "no client at io start".
// Compiled with Fix84Hub.kt (for EdModel) — see tools/bug1_probe.sh. Not a regression suite; evidence for BUG1_ROOT.md.
package com.lulabs.consolu.fix81h

private fun attach2(): Pair<FilesHub.Conn, EdModel> {
    World.reset()
    FilesHub.connLines.clear()
    SystemClock.autoStepMs = 0L
    val c = FilesHub.Conn(World.SID)
    FilesHub.conns[World.SID] = c
    val ed = EdModel(c)
    c.listeners.add(ed)
    FilesHub.ensure(c)
    return c to ed
}

private fun elapse2(ed: EdModel, ms: Long) {
    var left = ms
    while (left > 0) { val st = minOf(left, 1_000L); SystemClock.now += st; left -= st; ed.tick(); Main.pump() }
}

private fun settle2(c: FilesHub.Conn, ed: EdModel) {
    Main.holdDelayed = false; Main.fireDelayed()
    World.drainAll()
    if (World.state != SessionState.CONNECTED) World.reconnect()
    World.drainAll()
    repeat(4) { elapse2(ed, 16_000); World.drainAll() }
}

/** One knob set → (failed storms of 200, storms that had ≥1 "Not connected" answer, total io-after-death cycles). */
private fun storms(pIoAfterDeath: Double, lifeShort: Boolean): Triple<Int, Int, Int> {
    var bad = 0; var withNc = 0; var lateCycles = 0; var opensSum = 0; val modes = java.util.TreeMap<String, Int>()
    for (seed in 1..200) {
        val rnd = java.util.Random(seed * 7919L)
        val pick = java.util.Random(seed * 104729L) // a second stream so the storm itself is the same for every p
        val (c, ed) = attach2()
        World.drop(); Main.pump()
        var t = 0L
        while (t < 60_000) {
            elapse2(ed, 600L + rnd.nextInt(800)); t += 1_400
            World.reconnect(); Main.pump()
            if (rnd.nextInt(5) != 0) { while (FakeSm.raws.isNotEmpty()) { World.answerRaw(); Main.pump() }; if (Bg.q.isNotEmpty()) { World.answerBg(0); Main.pump() } }
            val life = if (lifeShort) { if (rnd.nextInt(6) == 0) 2_000L + rnd.nextInt(3_000) else rnd.nextInt(300).toLong() }
                       else 1_000L + rnd.nextInt(2_000) // a slower-dying connection (1–3 s): same draws count, other lifetimes
            SystemClock.now += life; t += life
            if (rnd.nextBoolean()) World.drop() else World.dropRacy()
            rnd.nextBoolean() // keep Fix84Hub's draw sequence (it draws the ordering here)
            val late = pick.nextDouble() < pIoAfterDeath
            if (late && Bg.q.isNotEmpty()) lateCycles++
            if (!late) { while (Bg.q.isNotEmpty()) World.answerBg(0); Main.pump() } else { Main.pump(); while (Bg.q.isNotEmpty()) { World.answerBg(0); Main.pump() } }
            ed.tick()
        }
        settle2(c, ed)
        if (ed.log.any { it == "error:Not connected" }) withNc++
        val okHub = c.phase == FilesHub.Phase.OPEN && c.fs?.isOpen == true && World.leaked(c).isEmpty()
        if (!(ed.ok() && okHub)) { bad++; val k = ed.log.lastOrNull { it.startsWith("error:") || it == "expired" } ?: "other"; modes[k] = (modes[k] ?: 0) + 1
            if (pIoAfterDeath == 0.0 && lifeShort && bad <= 2) println("  p=0 fail seed $seed: opens=${ed.opens} log=${ed.log.takeLast(8)}") }
        opensSum += ed.opens
    }
    println("  modes p=$pIoAfterDeath life=$lifeShort: $modes; mean open attempts per storm ${opensSum / 200.0}")
    return Triple(bad, withNc, lateCycles)
}

fun main() {
    println("bug1 probe — sources: ${if (V68) "1.2.21+ (OpenRetry.connectionFailure present)" else "older (no OpenRetry.connectionFailure)"}")
    for (life in listOf(true, false)) for (p in listOf(0.5, 0.2, 0.05, 0.01, 0.0)) {
        val (bad, nc, late) = storms(p, life)
        println("BUG1 life=${if (life) "fix84(0-0.3s,1/6 2-5s)" else "1-3s"} pIoAfterDeath=$p → failed $bad/200, storms with 'Not connected' $nc, io-after-death cycles with an io queued $late")
    }
}
