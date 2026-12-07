// Lu Labs — Consolu 1.2.19 vc66, lane C53-B: fix81 `recent` — rev-vc65b NIT-2: RecentRules.prune dropped every saved
// host's Recent files when the host list read EMPTY after a damaged hosts.json was set aside (the same case fix80 nit2
// fixed for the Files settings). Uses the 3-argument prune(r, known, held) that both the vc65 file and the fix have, plus
// the full form by reflection (absent on vc65 = a counted FAIL). Tree: all pass. CONTROL (FIX81_RECENT_PURE = the vc65
// RecentRules.kt): the empty-list checks fail as counts.
package com.lulabs.consolu.fix81r

import com.lulabs.consolu.core.edit.RecentFiles
import com.lulabs.consolu.ui.edit.recent.RecentRules

private var pass = 0
private var fail = 0
private fun check(name: String, ok: Boolean, detail: String = "") {
    if (ok) pass++ else { fail++; println("FAIL [recent] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun files(): RecentFiles = RecentFiles().apply {
    add("h-work", "/etc/nginx/nginx.conf", 1_000L)
    add("h-home", "/etc/ssh/sshd_config", 2_000L, true)
    add("h-pi", "/srv/compose.yml", 3_000L)
    add("quick-u@box.example", "/tmp/a.txt", 4_000L)
}

/** prune(r, known, setAside, cleanRead, held) by reflection (1.2.19 only). */
private fun prune5(r: RecentFiles, known: Set<String>?, setAside: Boolean, cleanRead: Boolean): Any? = try {
    val m = RecentRules::class.java.methods.firstOrNull { it.name == "prune" && it.parameterCount == 5 }
    if (m == null) "missing" else m.invoke(RecentRules, r, known, setAside, cleanRead, { _: String -> false })
} catch (t: Throwable) { "error ${t.javaClass.simpleName}" }

private fun mayPrune(known: Set<String>?, setAside: Boolean, cleanRead: Boolean): Any? = try {
    val m = RecentRules::class.java.methods.firstOrNull { it.name == "mayPrune" && it.parameterCount == 3 }
    if (m == null) "missing" else m.invoke(RecentRules, known, setAside, cleanRead)
} catch (t: Throwable) { "error ${t.javaClass.simpleName}" }

fun main() {
    val held = { _: String -> false }
    // the review's case: process 2 after a damaged hosts.json was set aside reads an EMPTY list
    val r1 = files()
    val dropped1 = RecentRules.prune(r1, emptySet(), held)
    check("empty host list: nothing dropped (3-arg form)", !dropped1 && r1.hosts().size == 4, "dropped=$dropped1 left=${r1.hosts()}")
    check("empty host list: h-work's recent files kept", r1.entries("h-work").size == 1)
    check("empty host list: h-home's recent files kept", r1.entries("h-home").size == 1)
    check("empty host list: h-pi's recent files kept", r1.entries("h-pi").size == 1)
    // full form: a set-aside copy / an unclean read blocks pruning even with a non-empty list
    val r2 = files()
    val p2 = prune5(r2, setOf("h-work"), true, true)
    check("set-aside copy present: nothing dropped (full form)", p2 == false && r2.hosts().size == 4, "result=$p2 left=${r2.hosts()}")
    val r3 = files()
    val p3 = prune5(r3, setOf("h-work"), false, false)
    check("unclean read: nothing dropped (full form)", p3 == false && r3.hosts().size == 4, "result=$p3 left=${r3.hosts()}")
    val r4 = files()
    val p4 = prune5(r4, setOf("h-work", "h-home"), false, true)
    check("clean read, 2 saved hosts: the deleted h-pi goes, quick kept (full form)",
        p4 == true && r4.hosts() == setOf("h-work", "h-home", "quick-u@box.example"), "result=$p4 left=${r4.hosts()}")
    // unchanged behaviour
    val r5 = files()
    check("known null: nothing dropped (unchanged)", !RecentRules.prune(r5, null, held) && r5.hosts().size == 4)
    val r6 = files()
    check("normal start (3-arg): a deleted host still goes", RecentRules.prune(r6, setOf("h-work", "h-home"), held) &&
        r6.hosts() == setOf("h-work", "h-home", "quick-u@box.example"), "${r6.hosts()}")
    // the rule is the same as FilesPrefsRules.maySweep (every input combination)
    var same = 0; var diff = ""
    for (k in listOf<Set<String>?>(null, emptySet(), setOf("a"))) for (sa in listOf(false, true)) for (cr in listOf(false, true)) {
        val want = com.lulabs.consolu.ui.files.FilesPrefsRules.maySweep(k, sa, cr) // the C52-B2 rule itself
        if (mayPrune(k, sa, cr) == want) same++ else if (diff.isEmpty()) diff = "known=$k setAside=$sa clean=$cr → ${mayPrune(k, sa, cr)}"
    }
    check("mayPrune = FilesPrefsRules.maySweep on all 12 input combinations", same == 12, "$same/12; $diff")
    println("FIX81 RECENT: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
