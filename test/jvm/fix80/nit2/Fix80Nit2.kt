// Lu Labs — Consolu 1.2.18 vc65 lane C52-B2, rewritten 1.2.19 vc66 lane C53-B (rev-vc65b NIT-1): fix80 phase 3 "nit2"
// (rev-vc65 NIT-2) — the Files-settings startup sweep in the case the review found, now on the REAL data layer: process 1's
// HostStore (data/StoreBase.kt JsonListStore) meets a damaged hosts.json on a temp folder and sets it aside itself; process
// 2 = a NEW HostStore on the same folder (what the next app start builds). Each process's (known, setAside, cleanRead) is
// computed exactly as RecentStore.knownHostIds + FilesHub.sweepOrphans do. The sweep decision uses the 3-argument
// FilesPrefsRules.orphanIds(keys, known, held) — present in both the pre-B2 vc65 file and the current one — so the test
// compiles against either: current tree → all pass; CONTROL (FIX80_NIT2_PURE = the pre-B2 FilesPrefsRules.kt) → the old
// rule sweeps every saved host's settings in process 2 and those checks fail as counts. maySweep / hasSetAside (B2 only)
// are reached by reflection, so their absence on the control is a counted FAIL, not a compile error.
package com.lulabs.consolu.fix80n2

import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.data.HostStore
import com.lulabs.consolu.data.Notifier
import com.lulabs.consolu.ui.files.FilesPrefsRules
import java.io.File
import java.nio.file.Files

private var pass = 0
private var fail = 0
private fun check(name: String, ok: Boolean, detail: String = "") {
    if (ok) pass++ else { fail++; println("FAIL [nit2] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

/** = RecentStore.knownHostIds (minus the Context): null when the hosts file couldn't be read reliably. */
private fun knownHostIds(hs: HostStore): Set<String>? {
    val all = hs.all()
    return if (hs.lastLoadProblem != null || hs.readOnlyReason != null) null else all.mapTo(HashSet()) { it.id }
}

private fun rule(name: String, vararg args: Any?): Any? = try {
    val m = FilesPrefsRules::class.java.methods.firstOrNull { it.name == name && it.parameterCount == args.size }
    if (m == null) "missing" else m.invoke(FilesPrefsRules, *args)
} catch (t: Throwable) { "error ${t.javaClass.simpleName}" }

/** = FilesHub.sweepOrphans's two extra facts (hasSetAside by reflection: it exists only from C52-B2). */
private fun readState(hs: HostStore): Pair<Any?, Boolean> {
    val f = hs.file
    val setAside = rule("hasSetAside", f.parentFile?.list()?.toList() ?: emptyList<String>(), f.name)
    return setAside to (hs.lastLoadProblem == null && hs.readOnlyReason == null && f.isFile)
}

private fun host(id: String) = Host(id = id, name = id, hostname = "$id.example", username = "u")

fun main() {
    val dir = Files.createTempDirectory("fix80n2").toFile()
    try {
        val held = { _: String -> false }
        val keys = listOf("host.h-work", "host.h-home", "host.h-pi", "host.quick-x", "other.key")
        // ---- the hosts file as the app wrote it, then damaged on disk
        val hosts = File(dir, "hosts.json")
        val p0 = HostStore(hosts, Notifier.DIRECT)
        p0.save(host("h-work")); p0.save(host("h-home")); p0.save(host("h-pi"))
        check("setup: the real store wrote hosts.json with 3 hosts", hosts.isFile && HostStore(hosts, Notifier.DIRECT).all().size == 3)
        hosts.writeText("{ not json")
        // ---- process 1: the real store reads the damaged file
        val p1 = HostStore(hosts, Notifier.DIRECT)
        val all1 = p1.all()
        val asideNames = dir.list()!!.filter { it.startsWith("hosts.json.corrupt-") }
        check("process 1: the real JsonListStore set the damaged file aside", all1.isEmpty() && !hosts.exists() && asideNames.size == 1,
            "list=${all1.size} hosts.json exists=${hosts.exists()} aside=$asideNames")
        check("process 1: lastLoadProblem names the set-aside copy", p1.lastLoadProblem?.contains(asideNames.firstOrNull() ?: "?") == true,
            "${p1.lastLoadProblem}")
        val known1 = knownHostIds(p1)
        check("process 1: knownHostIds = null", known1 == null, "$known1")
        check("process 1 (known null): nothing swept", FilesPrefsRules.orphanIds(keys, known1, held).isEmpty())
        // ---- process 2: a new store on the same folder (the next app start)
        val p2 = HostStore(hosts, Notifier.DIRECT)
        val all2 = p2.all()
        val known2 = knownHostIds(p2)
        check("process 2: the real store reads an EMPTY list with no load problem (the case)",
            all2.isEmpty() && p2.lastLoadProblem == null && p2.readOnlyReason == null && known2 != null && known2.isEmpty(),
            "list=${all2.size} problem=${p2.lastLoadProblem} known=$known2")
        val (setAside2, clean2) = readState(p2)
        check("process 2: hasSetAside sees the hosts.json.corrupt-* copy", setAside2 == true, "$setAside2")
        check("process 2: not a clean read (no hosts file)", !clean2)
        val may2 = rule("maySweep", known2, setAside2 == true, clean2)
        check("process 2: maySweep(known, setAside, cleanRead) = false", may2 == false, "$may2")
        val swept = FilesPrefsRules.orphanIds(keys, known2, held)
        check("process 2: the saved hosts' Files settings are NOT swept", swept.isEmpty(), "swept ${swept.size} of 3: $swept")
        check("process 2: h-work kept", "h-work" !in swept)
        check("process 2: h-home kept", "h-home" !in swept)
        check("process 2: h-pi kept", "h-pi" !in swept)
        // ---- control of the control: a clean real store with a deleted host still sweeps that host's key
        val okDir = File(dir, "ok"); okDir.mkdirs()
        val okFile = File(okDir, "hosts.json")
        val p3 = HostStore(okFile, Notifier.DIRECT)
        p3.save(host("h-work")); p3.save(host("h-home")); p3.save(host("h-pi")); p3.remove("h-pi")
        val p4 = HostStore(okFile, Notifier.DIRECT)
        val known4 = knownHostIds(p4)
        val (setAside4, clean4) = readState(p4)
        check("normal start: clean real read of 2 hosts", known4 == setOf("h-work", "h-home") && setAside4 == false && clean4,
            "known=$known4 setAside=$setAside4 clean=$clean4")
        check("normal start still sweeps a deleted host", FilesPrefsRules.orphanIds(keys, known4, held) == listOf("h-pi"))
        val may4 = rule("maySweep", known4, setAside4 == true, clean4)
        check("normal start: maySweep true on a clean, non-empty read", may4 == true, "$may4")
    } finally { dir.deleteRecursively() }
    println("FIX80 NIT2: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
