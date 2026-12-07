package com.lulabs.consolu.ui.glance

import com.lulabs.consolu.core.model.ParseErrorCode
import com.lulabs.consolu.core.model.QuickConnect
import com.lulabs.consolu.core.ws.ContainersState
import com.lulabs.consolu.core.ws.Container
import com.lulabs.consolu.core.ws.GlanceCommands
import com.lulabs.consolu.core.ws.GlanceLine
import com.lulabs.consolu.core.ws.GlanceText
import com.lulabs.consolu.core.ws.LogSource
import com.lulabs.consolu.core.ws.WsCommand
import com.lulabs.consolu.core.ws.WsTyped
import com.lulabs.consolu.ui.hosts.FabBand
import com.lulabs.consolu.ui.hosts.QuickHint
import java.io.File
import java.util.Locale

/*
 * Consolu 0.5 lane glance05 — JVM suite for the pure Glance / Hosts logic (no JUnit; tools/glance05_test.sh):
 * GlanceStore (one exec in flight per session, joins, CPU delta, failures keep the snapshot, forget/prune), RefreshRules
 * (W-6 visibility + period on a fake clock, host cards 60 s, shared with the tab), GlanceRules thresholds, GlanceFmt,
 * HostLine EN / zh-TW from the shipped p5g XML, EN = zh-TW key + placeholder parity, RecentLogs, QuickHint, FabBand (D-1),
 * the typed restart builders (one line, never run) and the Glance command being read-only.
 */

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private fun <T> eq(name: String, want: T, got: T) = check(name, want == got) { "want <$want> got <$got>" }

private class FakeClock { var now = 1_000_000L }

private class FakeRunner : GlanceRunner {
    val calls = ArrayList<Pair<String, WsCommand>>()
    val pending = ArrayList<Pair<String, (ExecResult) -> Unit>>()
    override fun run(sessionId: String, cmd: WsCommand, done: (ExecResult) -> Unit) { calls.add(sessionId to cmd); pending.add(sessionId to done) }
    fun answer(sid: String, r: ExecResult) {
        val i = pending.indexOfFirst { it.first == sid }
        if (i < 0) error("no pending exec for $sid")
        pending.removeAt(i).second(r)
    }
}

private const val DISK_OK = "/dev/sda1        100000000  72000000  28000000      72% /\n"
private const val DISK_FULL = "/dev/sdb1         50000000  46500000   3500000      93% /data\n"

private fun fixture(stat: String = "cpu  100 0 100 700 100 0 0 0 0 0", disks: String = DISK_OK, failedUnits: String = "",
                    docker: String = "", end: Boolean = true, withStat: Boolean = true, dockerRc: Int = 0): String = buildString {
    append("@@uptime\n1036800.50 100.0\n")
    append("@@load\n0.42 0.30 0.25 1/100 999\n")
    if (withStat) append("@@stat\n$stat\n")
    append("@@nproc\n4\n")
    append("@@mem\nMemTotal:        8000000 kB\nMemFree:         1000000 kB\nMemAvailable:    3120000 kB\n")
    append("Buffers:          100000 kB\nCached:          2000000 kB\nSwapTotal:       2097152 kB\nSwapFree:        1048576 kB\n")
    append("@@disk\nFilesystem     1024-blocks      Used Available Capacity Mounted on\n").append(disks).append("@@rc 0\n")
    append("@@os\nPRETTY_NAME=\"Ubuntu 24.04 LTS\"\n@@kernel\nLinux 6.8.0\n")
    append("@@failed\n").append(failedUnits).append("@@rc 0\n")
    append("@@docker\n").append(docker).append("@@rc $dockerRc\n")
    if (end) append("@@end\n")
}

private fun ok(s: String, truncated: Boolean = false, timedOut: Boolean = false) = ExecResult.Output(s, 0, timedOut, truncated)

// ------------------------------------------------------------------------------------------------ p5g XML
private val STRING_RE = Regex("<string name=\"(p5g_[a-z0-9_]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
private val PLURALS_RE = Regex("<plurals name=\"(p5g_[a-z0-9_]+)\"[^>]*>(.*?)</plurals>", RegexOption.DOT_MATCHES_ALL)
private val ITEM_RE = Regex("<item quantity=\"(\\w+)\">(.*?)</item>", RegexOption.DOT_MATCHES_ALL)
private val PH_RE = Regex("%(\\d+\\$)?[sd%]")

private fun unescape(raw: String): String {
    var v = raw
    if (v.length >= 2 && v.startsWith("\"") && v.endsWith("\"")) v = v.substring(1, v.length - 1)
    return v.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
}

private fun strings(f: File): Map<String, String> = STRING_RE.findAll(f.readText()).associate { it.groupValues[1] to unescape(it.groupValues[2]) }
private fun plurals(f: File): Map<String, Map<String, String>> = PLURALS_RE.findAll(f.readText()).associate { m ->
    m.groupValues[1] to ITEM_RE.findAll(m.groupValues[2]).associate { it.groupValues[1] to unescape(it.groupValues[2]) }
}

private fun words(s: Map<String, String>) = GlanceWords(
    load = s.getValue("p5g_line_load"), mem = s.getValue("p5g_line_mem"), disk = s.getValue("p5g_line_disk"),
    up = s.getValue("p5g_line_up"), sep = s.getValue("p5g_line_sep"), failed = s.getValue("p5g_line_failed"),
    diskFull = s.getValue("p5g_line_disk_full"), pct = s.getValue("p5g_line_pct"), days = s.getValue("p5g_line_days"),
    hours = s.getValue("p5g_line_hours"), mins = s.getValue("p5g_line_mins"), secs = s.getValue("p5g_line_secs"),
    dash = s.getValue("p5g_dash"),
)

private fun placeholders(s: String): List<String> = PH_RE.findAll(s).map { it.value }.sorted().toList()

/** WorkspaceEntry.typeable's rule (that file imports android.*; same checks, copied for the JVM). */
private fun typeable(command: String): Boolean {
    if (command.isBlank() || command.length > 1024) return false
    for (ch in command) {
        val c = ch.code
        if (c < 0x20 || c == 0x7f || c in 0x80..0x9f) return false
        if (c in 0x200b..0x200f || c in 0x202a..0x202e || c in 0x2066..0x2069 || c == 0xfeff || c == 0x061c) return false
    }
    return true
}

fun main(args: Array<String>) {
    val res = File(System.getProperty("p5g.res") ?: (args.firstOrNull() ?: "app/src/main/res"))
    Locale.setDefault(Locale.GERMANY) // decimal comma by default: every number must still use Locale.ROOT

    storeTests()
    refreshTests()
    rulesTests()
    fmtTests()
    hostLineTests(res)
    recentLogTests()
    quickHintTests()
    fabBandTests()
    typedTests()

    println("$passed/${passed + failed} passed")
    if (failed > 0) { println("FAILED: $failed"); System.exit(1) }
}

// ------------------------------------------------------------------------------------------------ GlanceStore
private fun storeTests() {
    val clock = FakeClock(); val runner = FakeRunner()
    val store = GlanceStore({ clock.now }, runner)
    val events = ArrayList<String>()
    store.addListener { sid, st -> events.add("$sid:${st.inFlight}") }

    eq("store: no state before a refresh", null, store.state("s1"))
    check("store: first refresh starts an exec", store.refresh("s1"))
    var joined = 0
    check("store: second refresh while in flight joins (no exec)", !store.refresh("s1") { joined++ })
    check("store: third caller joins too", !store.refresh("s1") { joined++ })
    eq("store: one exec in flight per session (execCount)", 1, store.execCount)
    eq("store: runner called once", 1, runner.calls.size)
    eq("store: W-6 timeout 8 s", 8_000L, runner.calls[0].second.timeoutMs)
    eq("store: W-6 cap 256 KiB", 256 * 1024, runner.calls[0].second.maxOutputBytes)
    check("store: state in flight", store.state("s1")?.inFlight == true)
    eq("store: in-flight state has no snapshot yet", null, store.state("s1")?.snapshot)
    eq("store: CPU reason while loading", Missing.LOADING, store.state("s1")?.cpuMissing)
    check("store: a second session may run alongside", store.refresh("s2"))
    eq("store: execCount 2 with two sessions", 2, store.execCount)

    clock.now += 700
    runner.answer("s1", ok(fixture()))
    val a = store.state("s1")!!
    eq("store: joined callers both answered", 2, joined)
    check("store: snapshot after the answer", a.snapshot != null)
    check("store: not in flight after the answer", !a.inFlight)
    eq("store: lastAnswerAtMs = clock", clock.now, a.lastAnswerAtMs)
    eq("store: first CPU % is null", null, a.cpuPct)
    eq("store: first CPU reason FIRST_SAMPLE", Missing.FIRST_SAMPLE, a.cpuMissing)
    eq("store: no error", null, a.error)
    check("store: listener saw start + answer", events.contains("s1:true") && events.contains("s1:false")) { events.toString() }

    // CPU delta: busy 200→400, total 1000→1800 → 25 %
    clock.now += 10_000
    store.refresh("s1")
    clock.now += 500
    runner.answer("s1", ok(fixture(stat = "cpu  200 0 200 1300 100 0 0 0 0 0")))
    eq("store: CPU % from two consecutive samples", 25, store.state("s1")?.cpuPct)
    eq("store: CPU reason cleared with a value", null, store.state("s1")?.cpuMissing)

    // a gap > 120 s → back to "—" FIRST_SAMPLE (the delta would be a long average, not "now")
    clock.now += GlanceStore.CPU_MAX_GAP_MS + 1
    store.refresh("s1")
    runner.answer("s1", ok(fixture(stat = "cpu  300 0 300 1900 100 0 0 0 0 0")))
    eq("store: CPU after a > 120 s gap is null", null, store.state("s1")?.cpuPct)
    eq("store: CPU reason after a gap FIRST_SAMPLE", Missing.FIRST_SAMPLE, store.state("s1")?.cpuMissing)

    // failures keep the last snapshot (shown with its age)
    val keptAt = store.state("s1")?.snapshot?.takenAtMs
    clock.now += 10_000
    store.refresh("s1")
    runner.answer("s1", ok(fixture(end = false).substringBefore("@@disk"), timedOut = true))
    val t = store.state("s1")!!
    eq("store: timeout without @@end → TIMED_OUT", GlanceError.TIMED_OUT, t.error)
    eq("store: timeout keeps the previous snapshot", keptAt, t.snapshot?.takenAtMs)
    eq("store: errorAtMs = clock", clock.now, t.errorAtMs)

    clock.now += 10_000
    store.refresh("s1")
    runner.answer("s1", ExecResult.NotConnected("reconnecting"))
    eq("store: not connected → NOT_CONNECTED", GlanceError.NOT_CONNECTED, store.state("s1")?.error)
    eq("store: not connected keeps the snapshot", keptAt, store.state("s1")?.snapshot?.takenAtMs)

    clock.now += 10_000
    store.refresh("s1")
    runner.answer("s1", ExecResult.Output("bash: syntax error\n", 2, false, false))
    eq("store: no @@uptime / @@load → FAILED", GlanceError.FAILED, store.state("s1")?.error)
    eq("store: FAILED detail names the exit code", "exit 2", store.state("s1")?.errorDetail)

    clock.now += 10_000
    store.refresh("s1")
    runner.answer("s1", ok(fixture()))
    eq("store: a good answer clears the error", null, store.state("s1")?.error)
    check("store: a good answer replaces the snapshot", store.state("s1")?.snapshot?.takenAtMs == clock.now)

    // cut at 256 KiB before @@stat → CPU "—" with CUT_OFF, truncated flag
    val r2 = FakeRunner(); val s2 = GlanceStore({ clock.now }, r2)
    s2.refresh("x"); r2.answer("x", ok(fixture(withStat = false, end = false), truncated = true))
    eq("store: cut answer → truncated", true, s2.state("x")?.truncated)
    eq("store: cut answer without /proc/stat → CPU reason CUT_OFF", Missing.CUT_OFF, s2.state("x")?.cpuMissing)
    s2.refresh("x"); r2.answer("x", ok(fixture(withStat = false)))
    eq("store: whole answer without /proc/stat → NOT_REPORTED", Missing.NOT_REPORTED, s2.state("x")?.cpuMissing)
    eq("store: whole answer → not truncated", false, s2.state("x")?.truncated)

    // forget while in flight: the late answer is dropped, nothing comes back
    store.refresh("s1")
    store.forget("s1")
    runner.answer("s1", ok(fixture()))
    eq("store: forgotten session stays forgotten", null, store.state("s1"))
    // prune keeps the live ones
    runner.answer("s2", ok(fixture()))
    store.refresh("s3"); runner.answer("s3", ok(fixture()))
    store.prune(setOf("s3"))
    eq("store: prune drops gone sessions", null, store.state("s2"))
    check("store: prune keeps live sessions", store.state("s3") != null)
    store.refresh("s3")
    check("store: refresh after prune works", store.inFlight("s3"))
    runner.answer("s3", ok(fixture()))
    eq("store: no exec left pending", 0, runner.pending.size)
}

// ------------------------------------------------------------------------------------------------ RefreshRules (W-6)
private fun refreshTests() {
    val p = GlanceInterval.S10.ms
    eq("rules: default interval 10 s", 10_000L, GlanceInterval.DEFAULT.ms)
    eq("rules: 30 s option", 30_000L, GlanceInterval.S30.ms)
    eq("rules: Off has no period", null, GlanceInterval.OFF.ms)
    eq("rules: interval by name", GlanceInterval.S30, GlanceInterval.of("S30"))
    eq("rules: unknown name → default", GlanceInterval.S10, GlanceInterval.of("nope"))
    check("rules: hidden → never due", !RefreshRules.due(false, p, false, null, 0))
    check("rules: Off → never due", !RefreshRules.due(true, null, false, null, 0))
    check("rules: in flight → not due", !RefreshRules.due(true, p, true, null, 0))
    check("rules: no answer yet → due", RefreshRules.due(true, p, false, null, 0))
    check("rules: 9.999 s after → not due", !RefreshRules.due(true, p, false, 0, 9_999))
    check("rules: 10 s after → due", RefreshRules.due(true, p, false, 0, 10_000))
    eq("rules: delay hidden → none", null, RefreshRules.delayMs(false, p, false, 0, 0))
    eq("rules: delay Off → none", null, RefreshRules.delayMs(true, null, false, 0, 0))
    eq("rules: delay 3 s after an answer → 7 s", 7_000L, RefreshRules.delayMs(true, p, false, 0, 3_000))
    eq("rules: delay in flight → one period", 10_000L, RefreshRules.delayMs(true, p, true, 0, 3_000))
    eq("rules: delay never read → 0 (read now)", 0L, RefreshRules.delayMs(true, p, false, null, 3_000))
    eq("rules: delay overdue → 0", 0L, RefreshRules.delayMs(true, p, false, 0, 25_000))
    check("rules: shown, never read → refresh at once", RefreshRules.onVisible(p, false, null, 0))
    check("rules: shown, read 5 s ago → wait", !RefreshRules.onVisible(p, false, 0, 5_000))
    check("rules: shown, read 12 s ago → refresh", RefreshRules.onVisible(p, false, 0, 12_000))
    check("rules: shown, Off, read before → no auto refresh", !RefreshRules.onVisible(null, false, 0, 99_000))
    check("rules: shown while in flight → no second exec", !RefreshRules.onVisible(p, true, null, 0))

    // 60 s simulation: visible 0–29 s, hidden 30–59 s; the screen's timer asks every second; answers come in 400 ms.
    val clock = FakeClock(); clock.now = 0
    val runner = FakeRunner(); val store = GlanceStore({ clock.now }, runner)
    val execAt = ArrayList<Long>()
    for (sec in 0 until 60) {
        clock.now = sec * 1000L
        val visible = sec < 30
        val st = store.state("s")
        if (RefreshRules.due(visible, p, st?.inFlight == true, st?.lastAnswerAtMs, clock.now)) { store.refresh("s"); execAt.add(clock.now) }
        if (runner.pending.isNotEmpty()) { clock.now += 400; runner.answer("s", ok(fixture())) }
    }
    eq("sim: execs while visible (0 s, 10.4 s → 11 s, 22 s)", listOf(0L, 11_000L, 22_000L), execAt.filter { it < 30_000 })
    eq("sim: zero execs while hidden", 0, execAt.count { it >= 30_000 })
    eq("sim: one exec per refresh", execAt.size, store.execCount)

    // Host cards: 60 s period, shared answers, one in flight per session
    val hc = GlanceStore({ clock.now }, runner)
    clock.now = 100_000
    hc.refresh("a"); runner.answer("a", ok(fixture()))          // a: read now (e.g. by the Glance tab)
    clock.now = 130_000
    eq("cards: hidden → nothing due", emptyList<String>(), RefreshRules.hostCardsDue(listOf("a", "b"), false, { hc.state(it) }, clock.now))
    eq("cards: never-read host due, fresh one waits", listOf("b"), RefreshRules.hostCardsDue(listOf("a", "b"), true, { hc.state(it) }, clock.now))
    eq("cards: delay = 0 for the never-read host", 0L, RefreshRules.hostCardsDelay(listOf("a", "b"), true, { hc.state(it) }, clock.now))
    eq("cards: delay = 30 s left on the fresh one", 30_000L, RefreshRules.hostCardsDelay(listOf("a"), true, { hc.state(it) }, clock.now))
    eq("cards: hidden → no delay (nothing scheduled)", null, RefreshRules.hostCardsDelay(listOf("a"), false, { hc.state(it) }, clock.now))
    eq("cards: none connected → no delay", null, RefreshRules.hostCardsDelay(emptyList(), true, { hc.state(it) }, clock.now))
    clock.now = 160_000
    hc.refresh("a") // the Glance tab starts one…
    val before = hc.execCount
    for (sid in RefreshRules.hostCardsDue(listOf("a"), true, { hc.state(it) }, clock.now)) hc.refresh(sid)
    eq("cards: a session in flight from the tab is skipped (no second exec)", before, hc.execCount)
    check("cards: and a direct refresh would only join", !hc.refresh("a"))
    runner.answer("a", ok(fixture()))
    eq("cards: the tab's answer counts for the cards (not due)", emptyList<String>(),
        RefreshRules.hostCardsDue(listOf("a"), true, { hc.state(it) }, clock.now + 59_999))
    eq("cards: due again at 60 s", listOf("a"), RefreshRules.hostCardsDue(listOf("a"), true, { hc.state(it) }, clock.now + 60_000))
}

// ------------------------------------------------------------------------------------------------ GlanceRules
private fun rulesTests() {
    check("warn: disk 89 % → no", !GlanceRules.diskWarn(89))
    check("warn: disk 90 % → yes", GlanceRules.diskWarn(90))
    check("warn: disk unknown → no", !GlanceRules.diskWarn(null))
    check("warn: failed 0 → no", !GlanceRules.failedWarn(0))
    check("warn: failed 1 → yes", GlanceRules.failedWarn(1))
    check("warn: failed unknown → no", !GlanceRules.failedWarn(null))
    check("warn: line with disk 90", GlanceRules.warn(GlanceLine(0.1, 10, 90, 1, 0)))
    check("warn: line with a failed unit", GlanceRules.warn(GlanceLine(0.1, 10, 50, 1, 2)))
    check("warn: quiet line", !GlanceRules.warn(GlanceLine(0.1, 10, 89, 1, 0)))

    val snap = com.lulabs.consolu.core.ws.GlanceParser.parse(fixture(disks = DISK_OK + DISK_FULL,
        failedUnits = "● backup@nas\\x2d01.service loaded failed failed Backup to NAS\ndemo-api.service loaded failed failed Demo API\n",
        docker = "web\tnginx:1.25\trunning\tUp 2 hours\ndb\tpostgres:16\texited\tExited (0) 2 days ago\nold\tbusybox\tdead\tDead\n"), 0, 5L)
    eq("rules: mem used KiB (total − available)", 4_880_000L, GlanceRules.memUsedKiB(snap))
    eq("rules: mem % 61", 61, GlanceRules.memPct(snap))
    eq("rules: swap used KiB", 1_048_576L, GlanceRules.swapUsedKiB(snap))
    eq("rules: failed count 2", 2, GlanceRules.failedCount(snap.failedUnits))
    eq("rules: bed unit names parsed (● prefix, \\x2d kept)", listOf("backup@nas\\x2d01.service", "demo-api.service"),
        (snap.failedUnits as? com.lulabs.consolu.core.ws.UnitsState.Failed)?.units)
    eq("rules: running containers 1 of 3", 1, GlanceRules.runningCount(snap.containers))
    eq("rules: 3 containers listed", 3, (snap.containers as? ContainersState.Listed)?.items?.size)
    val line = GlanceText.cardLine(snap)
    eq("rules: card line worst disk 93", 93, line.worstDiskPct)
    eq("rules: card line failed 2", 2, line.failed)
    check("rules: card line warns", GlanceRules.warn(line))
    eq("tone: running OK", GlanceRules.Tone.OK, GlanceRules.containerTone("running"))
    eq("tone: Running (case) OK", GlanceRules.Tone.OK, GlanceRules.containerTone("Running"))
    eq("tone: restarting BUSY", GlanceRules.Tone.BUSY, GlanceRules.containerTone("restarting"))
    eq("tone: dead BAD", GlanceRules.Tone.BAD, GlanceRules.containerTone("dead"))
    eq("tone: exited IDLE", GlanceRules.Tone.IDLE, GlanceRules.containerTone("exited"))
    eq("rules: not listed → no running count", null, GlanceRules.runningCount(ContainersState.NoPermission))
    eq("rules: listed empty → 0", 0, GlanceRules.runningCount(ContainersState.Listed(emptyList<Container>(), 0)))
    // W-3: user consolupw on the bed (Docker 29.8.1 wording) → the plain-words permission state, not an error dump
    val denied = com.lulabs.consolu.core.ws.GlanceParser.parse(fixture(
        docker = "permission denied while trying to connect to the docker API at unix:///var/run/docker.sock\n", dockerRc = 1), 0, 5L)
    eq("W-3: docker permission denied → NoPermission", ContainersState.NoPermission, denied.containers)
    eq("W-3: no running count without a list", null, GlanceRules.runningCount(denied.containers))
}

// ------------------------------------------------------------------------------------------------ GlanceFmt
private fun fmtTests() {
    val w = GlanceWords("load %s", "mem %s", "disk %s", "up %s", " · ", "%d failed", "disk %d%% full", "%d%%", "%d d", "%d h", "%d min", "%d s", "—")
    eq("fmt: load 2 decimals, Locale.ROOT under a German default", "0.42", GlanceFmt.load(0.4199))
    eq("fmt: load null", null, GlanceFmt.load(null))
    eq("fmt: pct", "61%", GlanceFmt.pct(w, 61))
    eq("fmt: pct null → dash", "—", GlanceFmt.pct(w, null))
    eq("fmt: 12 days", "12 d", GlanceFmt.duration(w, 1_036_800))
    eq("fmt: 5 h", "5 h", GlanceFmt.duration(w, 5 * 3600 + 59))
    eq("fmt: 34 min", "34 min", GlanceFmt.duration(w, 34 * 60 + 5))
    eq("fmt: duration null → dash", "—", GlanceFmt.duration(w, null))
    eq("fmt: age 3 s", "3 s", GlanceFmt.age(w, 3_400))
    eq("fmt: age 59 s", "59 s", GlanceFmt.age(w, 59_999))
    eq("fmt: age 90 s → 1 min", "1 min", GlanceFmt.age(w, 90_000))
    eq("fmt: age with the clock stepping back → 0 s", "0 s", GlanceFmt.age(w, -5_000))
    eq("fmt: size 8000000 KiB", "7.6 GiB", GlanceFmt.size(8_000_000))
    eq("fmt: size 512 MiB", "512 MiB", GlanceFmt.size(512L * 1024))
    eq("fmt: size 900 KiB", "900 KiB", GlanceFmt.size(900))
    eq("fmt: size null", null, GlanceFmt.size(null))
}

// ------------------------------------------------------------------------------------------------ HostLine EN / zh-TW
private fun hostLineTests(res: File) {
    val enF = File(res, "values/p5g_strings.xml"); val zhF = File(res, "values-zh-rTW/p5g_strings.xml")
    check("xml: EN p5g file exists", enF.isFile) { enF.path }
    check("xml: zh-TW p5g file exists", zhF.isFile) { zhF.path }
    if (!enF.isFile || !zhF.isFile) return
    val en = strings(enF); val zh = strings(zhF)
    val enP = plurals(enF); val zhP = plurals(zhF)
    check("xml: EN has strings", en.size > 50) { "${en.size}" }
    eq("parity: same string keys EN = zh-TW", en.keys.sorted(), zh.keys.sorted())
    eq("parity: same plurals keys EN = zh-TW", enP.keys.sorted(), zhP.keys.sorted())
    val phDiff = en.keys.filter { it in zh && placeholders(en.getValue(it)) != placeholders(zh.getValue(it)) }
    check("parity: same placeholders per string", phDiff.isEmpty()) { phDiff.toString() }
    val plDiff = enP.keys.filter { k -> zhP[k]?.get("other")?.let { placeholders(it) } != enP.getValue(k)["other"]?.let { placeholders(it) } }
    check("parity: same placeholders per plural (other)", plDiff.isEmpty()) { plDiff.toString() }
    val emptyZh = zh.filterValues { it.isBlank() }.keys
    check("parity: no blank zh-TW string", emptyZh.isEmpty()) { emptyZh.toString() }
    println("   p5g strings: ${en.size} EN / ${zh.size} zh-TW, plurals ${enP.size} / ${zhP.size}")

    val we = words(en); val wz = words(zh)
    val quiet = GlanceLine(0.42, 61, 72, 1_036_800, 0)
    eq("line EN (spec)", "load 0.42 · mem 61% · disk 72% · up 12 d", HostLine.full(quiet, we))
    eq("line zh-TW (spec)", "負載 0.42・記憶體 61%・磁碟 72%・運作 12 天", HostLine.full(quiet, wz))
    eq("line EN: unknown values → dashes", "load — · mem — · disk — · up —", HostLine.full(GlanceLine(null, null, null, null, null), we))
    val full = GlanceLine(0.42, 61, 93, 1_036_800, 0)
    eq("line EN: disk warn word first, plain disk part dropped", "disk 93% full · load 0.42 · mem 61% · up 12 d", HostLine.full(full, we))
    eq("line zh-TW: disk warn", "磁碟 93% 滿・負載 0.42・記憶體 61%・運作 12 天", HostLine.full(full, wz))
    val bad = GlanceLine(1.5, 40, 72, 7200, 2)
    eq("line EN: failed warn first", "2 failed · load 1.50 · mem 40% · disk 72% · up 2 h", HostLine.full(bad, we))
    eq("line zh-TW: failed warn", "2 個失敗・負載 1.50・記憶體 40%・磁碟 72%・運作 2 小時", HostLine.full(bad, wz))
    for ((name, l) in listOf("quiet" to quiet, "disk" to full, "failed" to bad)) {
        for ((lang, w) in listOf("EN" to we, "zh" to wz)) {
            val v = HostLine.variants(l, w)
            check("variants $name $lang: first = full", v.first() == HostLine.full(l, w))
            check("variants $name $lang: strictly shorter", v.zipWithNext().all { (a, b) -> b.length < a.length }) { v.toString() }
            val ww = HostLine.warnWords(l, w)
            check("variants $name $lang: warn words in every variant", v.all { s -> ww.all { s.contains(it) } }) { v.toString() }
        }
    }
    eq("variants EN quiet: drop order up → load → mem", listOf("load 0.42 · mem 61% · disk 72% · up 12 d", "load 0.42 · mem 61% · disk 72%",
        "mem 61% · disk 72%", "disk 72%"), HostLine.variants(quiet, we))
    eq("variants EN disk-warn shortest = the warn word", "disk 93% full", HostLine.variants(full, we).last())
}

// ------------------------------------------------------------------------------------------------ RecentLogs
private fun recentLogTests() {
    val r = RecentLogs()
    for (i in 1..10) r.note("h1", LogSource.File("/var/log/f$i.log"))
    val l = r.list("h1")
    eq("logs: at most 8 per host", 8, l.size)
    eq("logs: newest first", "/var/log/f10.log", (l.first() as LogSource.File).path)
    eq("logs: oldest dropped", "/var/log/f3.log", (l.last() as LogSource.File).path)
    r.note("h1", LogSource.File("/var/log/f5.log", sudo = true))
    val l2 = r.list("h1")
    eq("logs: re-open moves to top, no duplicate", 8, l2.size)
    check("logs: sudo re-open = same entry, newest mode kept", (l2.first() as LogSource.File).let { it.path == "/var/log/f5.log" && it.sudo })
    eq("logs: one entry per file", 1, l2.count { (it as? LogSource.File)?.path == "/var/log/f5.log" })
    r.note("h1", LogSource.Journal("nginx.service")); r.note("h1", LogSource.Docker("web")); r.note("h1", LogSource.Journal("nginx.service"))
    eq("logs: journal re-open deduped", 1, r.list("h1").count { it is LogSource.Journal })
    check("logs: kinds never collide (journal vs docker)", r.list("h1").any { it is LogSource.Docker })
    eq("logs: other host separate", 0, r.list("h2").size)
    r.clear("h1")
    eq("logs: clear", 0, r.list("h1").size)
    eq("logs: MAX = 8", 8, RecentLogs.MAX)
}

// ------------------------------------------------------------------------------------------------ QuickHint
private fun quickHintTests() {
    val port = QuickHint.of("user@host:99999", false)
    eq("qc: port 99999 → PORT_RANGE", ParseErrorCode.PORT_RANGE, port?.error?.code)
    eq("qc: a definite mistake shows after 600 ms", QuickHint.SOON_MS, port?.delayMs)
    eq("qc: EN text (existing QuickConnect message)", "The port must be between 1 and 65535", port?.error?.message(false))
    eq("qc: zh-TW text", "通訊埠必須介於 1 到 65535", port?.error?.message(true))
    val unfinished = QuickHint.of("user@", false)
    eq("qc: user@ → MISSING_HOST", ParseErrorCode.MISSING_HOST, unfinished?.error?.code)
    eq("qc: unfinished input waits 2 s", QuickHint.LATER_MS, unfinished?.delayMs)
    eq("qc: plain search word → no hint", null, QuickHint.of("web", false))
    eq("qc: empty → no hint", null, QuickHint.of("", false))
    eq("qc: blank → no hint", null, QuickHint.of("   ", false))
    eq("qc: valid destination → no hint", null, QuickHint.of("user@host", false))
    eq("qc: valid host:port → no hint", null, QuickHint.of("host.example:2222", false))
    eq("qc: dotted query that matches a saved host is a search", null, QuickHint.of("prod.db:99999", true))
    check("qc: same dotted query with no saved match → hint", QuickHint.of("prod.db:99999", false) != null)
    check("qc: explicit user@ even with a saved match → hint", QuickHint.of("me@:22", true) != null)
    val ws = QuickHint.of("user@my host", false)
    check("qc: space in a host → a hint with text", ws != null && ws.error.message(false).isNotBlank()) { "${ws?.error?.code}" }
    check("qc: every hint has EN + zh text", listOfNotNull(port, unfinished, ws).all { it.error.message(false).isNotBlank() && it.error.message(true).isNotBlank() })
    check("qc: parse agrees (Err)", QuickConnect.parse("user@host:99999") is QuickConnect.Result.Err)
}

// ------------------------------------------------------------------------------------------------ FabBand (D-1)
private fun fabBandTests() {
    eq("D-1: band = FAB 58 + margin 16 + gap 8", 82, FabBand.BAND_DP)
    eq("D-1 before (padding band, viewport to the bottom): worst overlap 58 dp", 58, FabBand.maxOverlapDp(0))
    eq("D-1 after (margin band): overlap 0", 0, FabBand.maxOverlapDp(FabBand.BAND_DP))
    eq("D-1 after: 8 dp gap above the FAB", 8, FabBand.gapDp(FabBand.BAND_DP))
    // vc23 dev emulator frame, 360 dp at density 2.0: ⋮ [1048..1092] vs FAB [944..1060]; tab bottom 1092
    eq("D-1 measured before: ⋮ node overlaps the FAB by 12 px", 12, FabBand.overlap(1048, 1092, 944, 1060))
    val viewportBottom = 1092 - FabBand.BAND_DP * 2
    eq("D-1 after: viewport bottom 928 px", 928, viewportBottom)
    eq("D-1 after: the clipped ⋮ box overlaps 0 px", 0, FabBand.overlap(1048, FabBand.clipBottom(1092, viewportBottom), 944, 1060))
    eq("D-1 after: a row ending at the viewport edge clears the FAB by 16 px", 16, 944 - viewportBottom)
}

// ------------------------------------------------------------------------------------------------ typed restart (W-5)
private fun typedTests() {
    val u = WsTyped.restartUnit("nginx.service")
    eq("W-5: restart unit command", "sudo systemctl restart -- 'nginx.service'", u)
    check("W-5: restart unit is one typeable line (no Enter, no control chars)", u != null && typeable(u))
    eq("W-5: instance unit with @", "sudo systemctl restart -- 'getty@tty1.service'", WsTyped.restartUnit("getty@tty1.service"))
    eq("W-5: unit with ; refused", null, WsTyped.restartUnit("x;reboot"))
    eq("W-5: unit with newline refused", null, WsTyped.restartUnit("a\nb"))
    eq("W-5: option-looking unit refused", null, WsTyped.restartUnit("--now"))
    eq("W-5: unit with space refused", null, WsTyped.restartUnit("a b"))
    val c = WsTyped.restartContainer("web")
    eq("W-5: restart container command", "docker restart -- 'web'", c)
    check("W-5: restart container is one typeable line", c != null && typeable(c))
    eq("W-5: container with $( refused", null, WsTyped.restartContainer("web$(id)"))
    eq("W-5: container starting with - refused", null, WsTyped.restartContainer("-rm"))
    // the testbed05 bed's own names (2 failed units, 3 containers)
    for (unit in listOf("backup@nas\\x2d01.service", "demo-api.service")) {
        val t = WsTyped.restartUnit(unit)
        check("W-5 bed: restart $unit builds one typeable line", t != null && typeable(t) && t.startsWith("sudo systemctl restart -- '")) { "$t" }
    }
    for (name in listOf("web", "worker_queue.1", "backup-nightly")) {
        val t = WsTyped.restartContainer(name)
        eq("W-5 bed: restart container $name", "docker restart -- '$name'", t)
    }
    val g = GlanceCommands.snapshot().command
    for (bad in listOf("restart", "reboot", "kill ", "sudo", "rm ", "systemctl start", "systemctl stop", "docker rm", "docker stop", "> /")) {
        check("read-only: the Glance command has no \"$bad\"", !g.contains(bad))
    }
    check("read-only: the Glance command lists failed units only", g.contains("list-units --failed"))
    check("read-only: docker is ps only", g.contains("docker ps -a"))
}
