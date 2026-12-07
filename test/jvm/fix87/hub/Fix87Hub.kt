// Lu Labs — Consolu 1.2.24 vc71, lane C59-B: fix87 `hub` against the REAL FilesHub (tools/fix81_extract.py of FIX87_HUB_SRC,
// the tree's or the vc70 copy for the CONTROL) + test/jvm/fix81/hub/Stubs.kt, with the TREE's FilesOpenGen.
//   race : rev-vc70b NIT-1 (the small race in the 400 ms settle) — a probe whose answer is settling (closed channel, no
//          exit code) keeps its waiters until the delayed delivery, so a second probeRoot inside that window JOINS it (no
//          second exec that the late block could then mark "no answer"); a real answer stored meanwhile is never turned
//          into "no answer" by the late block; a real answer clears an older no-answer flag.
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

private fun noAnswer(c: FilesHub.Conn): Boolean? = try {
    c.javaClass.methods.firstOrNull { it.name == "getRootNoAnswer" && it.parameterTypes.isEmpty() }?.invoke(c) as Boolean?
} catch (_: Throwable) { null }

private fun setNoAnswer(c: FilesHub.Conn, v: Boolean) = try {
    c.javaClass.methods.firstOrNull { it.name == "setRootNoAnswer" && it.parameterTypes.size == 1 }?.invoke(c, v); true
} catch (_: Throwable) { false }

fun main() {
    val g = "race"
    // 1. a second probe inside the settle window joins the settling one
    run {
        val c = open()
        var a: Boolean? = null; var b: Boolean? = null
        Main.holdDelayed = true
        FilesHub.probeRoot(c) { a = it }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(ExecOutput(null, ""), null) } // closed channel: settles CLOSE_SETTLE_MS later
        Main.pump()
        check(g, "setup: the first answer is settling (deferred)", a == null && Main.delayed.size == 1, "a=$a delayed=${Main.delayed.size}")
        FilesHub.probeRoot(c) { b = it } // inside the 400 ms window
        check(g, "a probeRoot inside the settle window starts NO second exec (joins)", FakeSm.execs.isEmpty(), "execs=${FakeSm.execs.size}")
        Main.holdDelayed = false; Main.fireDelayed(); Main.pump()
        check(g, "both callers answered by the one settle", a == false && b == false, "a=$a b=$b")
        check(g, "nothing stored as an answer", c.rootProbe == null, "${c.rootProbe}")
        FakeSm.execs.clear()
        var d: Boolean? = null
        FilesHub.probeRoot(c) { d = it }
        check(g, "after the settle a new probe runs its own exec", FakeSm.execs.size == 1, "execs=${FakeSm.execs.size}")
        FakeSm.execs.removeAt(0).let { q -> Main.post { q.done(ExecOutput(0, "yes"), null) } }
        Main.pump()
        check(g, "… and its real answer lands", d == true || c.rootProbe != null, "d=$d probe=${c.rootProbe}")
    }
    // 2. the late block never flags no-answer once a real answer is stored
    run {
        val c = open()
        var a: Boolean? = null
        Main.holdDelayed = true
        FilesHub.probeRoot(c) { a = it }
        val p = FakeSm.execs.removeAt(0)
        Main.post { p.done(ExecOutput(null, ""), null) }
        Main.pump()
        c.rootProbe = false // a real answer stored meanwhile (e.g. another path's finished check)
        Main.holdDelayed = false; Main.fireDelayed(); Main.pump()
        check(g, "settle after a real answer was stored: no-answer stays false", noAnswer(c) == false, "${noAnswer(c)} a=$a")
    }
    // 3. a real answer clears an older no-answer
    run {
        val c = open()
        val can = setNoAnswer(c, true)
        var a: Boolean? = null
        FilesHub.probeRoot(c) { a = it }
        FakeSm.execs.removeAt(0).let { q -> Main.post { q.done(ExecOutput(1, ""), null) } }
        Main.pump()
        check(g, "a real \"no\" (exit 1) after a no-answer: stored, flag cleared", can && c.rootProbe == false && noAnswer(c) == false, "probe=${c.rootProbe} na=${noAnswer(c)} a=$a")
    }
    val gs = groups.entries.joinToString(", ") { "${it.key} ${it.value[0]}/${it.value[1]}" }
    println("groups: $gs")
    println("FIX87 HUB: $pass pass, $fail fail")
    System.exit(if (fail == 0) 0 else 1)
}
