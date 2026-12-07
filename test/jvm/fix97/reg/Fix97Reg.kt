// Lu Labs — Consolu 1.2.34 vc81, lane C69-B: fix97 — rev-vc80 NIT-1 / NIT-2 / NIT-6 + d04 tracing on the fix96 reconnect.
//   NIT-1 (window): a drop between setDisconnectListener and the CONNECTED update used to read the PREVIOUS connection's
//     connectedAtMs (aged → 300 ms, wrong age= on the drop line / drop record). 1.2.34 passes the connection's own up time
//     into its listener: such a drop is young → 1 s, age=0.0s.
//   NIT-2 (split): the fix96 windows (up ≥ 10 s, no drop in 60 s) and the drop ages run on an injectable monotonic clock
//     (`elapsed`, Android: SystemClock.elapsedRealtime) instead of the wall clock; a wall-clock step changes nothing.
//   NIT-6 (offwait, netwait): online at the drop → offline during the 300 ms wait → parked, attempt unchanged, network back
//     → attempt 1; onNetworkAvailable during the 300 ms wait → exactly one attempt.
//   d04: the drop / remote-close lines carry the connection's epoch, and a later end of an old connection (silently
//     ignored before) logs "end ignored (stale) epoch=N".
// Runs against the REAL SessionRegistry (FIX97_REG_SRC: the tree's, or the vc80 copy for the CONTROL) + the core suite's
// fakes (test/jvm/core: FakeConnection, FakeConnector, ManualScheduler). The split bed needs the 1.2.34 constructor
// (an `elapsed` parameter) and is built by REFLECTION, so the CONTROL compiles; there every split row fails by design.
// Rows: [new] = fails on vc80 by design; [keep] = must pass on vc80 and on 1.2.34. The CONTROL must fail exactly the [new].
package com.lulabs.consolu.service

import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.data.CfIdentityStore
import com.lulabs.consolu.data.HostStore
import com.lulabs.consolu.data.KnownHostsStore
import com.lulabs.consolu.data.Notifier
import com.lulabs.consolu.data.SettingsStore
import com.lulabs.consolu.data.SoftwareVaultCipher
import com.lulabs.consolu.data.SshKeyStore
import com.lulabs.consolu.data.Vault
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private var pass = 0
private var fail = 0
private val tags = LinkedHashMap<String, IntArray>()
private fun check(tag: String, g: String, name: String, ok: Boolean, detail: String = "") {
    val a = tags.getOrPut(tag) { IntArray(2) }
    if (ok) { pass++; a[0]++ } else { fail++; a[1]++; println("FAIL [$tag] [$g] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private val keyBlob = byteArrayOf(0, 0, 0, 11) + "ssh-ed25519".toByteArray() + byteArrayOf(0, 0, 0, 32) + ByteArray(32) { 7 }

private const val QUICK = 300L
private const val LADDER1 = 1_000L

class Bed97(split: Boolean) {
    val dir: File = Files.createTempDirectory("consolu-fix97").toFile()
    private val direct = Notifier { it.run() }
    /** Wall clock (the registry's `clock`). */
    @Volatile var now = 1_000_000_000L
    /** Monotonic clock (the registry's `elapsed`; the split bed only — else `now` drives both). */
    @Volatile var mono = 5_000_000L
    @Volatile var online = true
    val pool = Executors.newCachedThreadPool()
    val vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct) { now }
    val hosts = HostStore(File(dir, "hosts.json"), direct) { now }
    val keys = SshKeyStore(File(dir, "keys.json"), direct, vault)
    val known = KnownHostsStore(File(dir, "known_hosts.json"), direct) { now }
    val settings = SettingsStore(File(dir, "settings.json"), direct)
    val cf = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault) { now }
    val sched = ManualScheduler()
    val logged = CopyOnWriteArrayList<String>()
    /** Set → the NEXT connection blocks inside setDisconnectListener (between "connection up" and CONNECTED). */
    @Volatile var nextGate: Pair<CountDownLatch, CountDownLatch>? = null
    val conns = CopyOnWriteArrayList<FakeConnection>()
    val conn = FakeConnector { _, cb, _ ->
        when (cb.verifyHostKey("ssh-ed25519", keyBlob)) {
            HostKeyVerdict.ACCEPT -> {}
            else -> throw ConnectFailure(FailureCause.UNKNOWN, "rejected")
        }
        FakeConnection().also { c -> nextGate?.let { c.listenerGate = it; nextGate = null }; conns.add(c) }
    }
    val host = Host(id = "h1", name = "box", hostname = "box.example", username = "ubuntu")
    private val net = object : NetworkMonitor { override fun isOnline() = online; override fun describe(): String? = null }
    /** null = the split constructor doesn't exist (vc80). */
    val reg: SessionRegistry? = if (!split) {
        SessionRegistry({ conn }, hosts, keys, known, settings, cf, vault, direct, pool, sched, { now }, promptTimeoutMs = 5_000,
            network = net, eventLog = { logged.add(it) })
    } else splitCtor()

    private fun splitCtor(): SessionRegistry? = try {
        val k = SessionRegistry::class.java.constructors.firstOrNull { c ->
            val p = c.parameterTypes
            p.size == 17 && p[10] == Function0::class.java && p[11] == Function0::class.java && p[12] == java.lang.Long.TYPE
        }
        val clock: () -> Long = { now }
        val elapsed: () -> Long = { mono }
        val log: (String) -> Unit = { logged.add(it) }
        val ctx: () -> String? = { null }
        val connector: () -> SshConnector = { conn }
        k?.newInstance(connector, hosts, keys, known, settings, cf, vault, direct, pool as Executor, sched, clock, elapsed, 5_000L,
            net, log, DropLog(), ctx) as SessionRegistry?
    } catch (t: Throwable) { println("  split ctor: $t"); null }

    init {
        hosts.save(host)
        known.trust(KnownHost.idFor(host), "ssh-ed25519", keyBlob, "box")
    }

    fun close() { try { reg?.closeAll() } catch (_: Throwable) { }; pool.shutdownNow(); pool.awaitTermination(5, TimeUnit.SECONDS); dir.deleteRecursively() }
    fun r(): SessionRegistry = reg!!
    fun state(id: String) = reg?.session(id)?.state
    fun waitFor(timeoutMs: Long = 5_000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) { if (System.currentTimeMillis() > end) return false; Thread.sleep(2) }
        return true
    }
    fun liveConn(): FakeConnection? = conns.lastOrNull { it.transports.isNotEmpty() && it.isOpen }
    fun advance(ms: Long) { now += ms; mono += ms }

    fun connected(): String {
        val s = r().open(host)
        waitFor { (state(s.id) == SessionState.CONNECTED && liveConn() != null) || state(s.id) == SessionState.FAILED }
        Thread.sleep(60)
        return s.id
    }

    /** Drop the live connection now (no clock change); the reconnect timers' delays once RECONNECTING. */
    fun dropNow(id: String): List<Long>? {
        val c = liveConn() ?: return null
        c.drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        if (!waitFor { state(id) == SessionState.RECONNECTING && (sched.live().isNotEmpty() || !online) }) return null
        return sched.live().map { it.delayMs }
    }
    fun dropAfter(id: String, upMs: Long): List<Long>? { advance(upMs); return dropNow(id) }

    fun reconnect(id: String): Boolean {
        if (sched.live().isEmpty()) return false
        val n = conns.size
        val t = sched.runNext()
        advance(t.delayMs)
        val ok = waitFor { state(id) == SessionState.CONNECTED && conns.size > n && liveConn() != null }
        Thread.sleep(30)
        return ok
    }

    fun dropLines(id: String) = r().events(id).filter { it.contains(" drop reason=") }
}

private fun bed(g: String, split: Boolean = false, block: (Bed97) -> Unit) {
    val b = Bed97(split)
    try { block(b) } catch (t: Throwable) { check("crash", g, "scenario threw", false, t.toString()) } finally { b.close() }
}

/** A split-bed scenario: on a registry without the `elapsed` constructor (vc80) every one of [names] fails. */
private fun splitBed(g: String, names: List<String>, block: (Bed97) -> Unit) {
    val b = Bed97(true)
    try {
        if (b.reg == null) { for (n in names) check("new", g, n, false, "no `elapsed` constructor"); return }
        block(b)
    } catch (t: Throwable) { check("crash", g, "scenario threw", false, t.toString()) } finally { b.close() }
}

fun main() {
    // ------------------------------------------------------------------ split (NIT-2: windows on the monotonic clock)
    var g = "split"
    val s1 = listOf("wall +120 s, elapsed up 2 s → 1 s (young on elapsed)", "drop line age=2.0s (elapsed)", "drop record ageMs = 2000",
        "health line's last drop stays wall time (ConnStats.lastDropAtMs = wall now)")
    splitBed(g, s1) { b ->
        val id = b.connected()
        b.mono += 2_000; b.now += 120_000
        val wallAtDrop = b.now
        val d = b.dropNow(id)
        check("new", g, s1[0], d == listOf(LADDER1), "$d")
        val line = b.dropLines(id).lastOrNull() ?: ""
        check("new", g, s1[1], line.contains(" age=2.0s "), line)
        check("new", g, s1[2], b.r().dropLog.records().lastOrNull()?.ageMs == 2_000L, "${b.r().dropLog.records().lastOrNull()?.ageMs}")
        check("new", g, s1[3], b.r().connStats(id)?.lastDropAtMs == wallAtDrop, "${b.r().connStats(id)?.lastDropAtMs?.minus(wallAtDrop)}")
    }
    val s2 = listOf("wall −1 h, elapsed up 2 min → 300 ms (aged on elapsed)", "… and reconnects")
    splitBed(g, s2) { b ->
        val id = b.connected()
        b.mono += 120_000; b.now -= 3_600_000
        val d = b.dropNow(id)
        check("new", g, s2[0], d == listOf(QUICK), "$d")
        check("new", g, s2[1], b.reconnect(id))
    }
    val s3 = listOf("split bed: first drop after 2 min → 300 ms", "re-drop 20 s (elapsed) after the last, wall +5 min → 1 s (quiet window on elapsed)")
    splitBed(g, s3) { b ->
        val id = b.connected()
        check("new", g, s3[0], b.dropAfter(id, 120_000) == listOf(QUICK))
        b.reconnect(id)
        b.mono += 20_000; b.now += 300_000
        val d = b.dropNow(id)
        check("new", g, s3[1], d == listOf(LADDER1), "$d")
    }
    val s4 = listOf("re-drop 61 s (elapsed) after the last, up 61 s, wall stepped back 30 s → 300 ms")
    splitBed(g, s4) { b ->
        val id = b.connected()
        b.dropAfter(id, 120_000)
        b.reconnect(id)
        b.mono += 61_000; b.now -= 30_000
        val d = b.dropNow(id)
        check("new", g, s4[0], d == listOf(QUICK), "$d")
    }

    // ------------------------------------------------------------------ window (NIT-1)
    g = "window"
    bed(g) { b ->
        val id = b.connected()
        check("keep", g, "setup: first drop after 2 min → 300 ms", b.dropAfter(id, 120_000) == listOf(QUICK))
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        b.nextGate = entered to release
        b.advance(61_000) // ≥ 60 s since the first drop: the quiet rule alone would allow 300 ms
        val n = b.conns.size
        b.sched.runNext()
        val inWindow = entered.await(5, TimeUnit.SECONDS)
        check("keep", g, "attempt reached the window (setDisconnectListener)", inWindow && b.conns.size == n + 1)
        val c = b.conns.last()
        c.drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        release.countDown()
        b.waitFor { b.state(id) == SessionState.RECONNECTING && b.sched.live().isNotEmpty() }
        Thread.sleep(60)
        val d = b.sched.live().map { it.delayMs }
        check("new", g, "drop in the window → attempt 1 waits 1 s (not the old connection's age → 300 ms)", d == listOf(LADDER1), "$d")
        val line = b.dropLines(id).lastOrNull() ?: ""
        check("new", g, "window drop line says age=0.0s (was the old connection's 181 s)", line.contains(" age=0.0s "), line)
        check("new", g, "window drop record ageMs = 0", b.r().dropLog.records().lastOrNull()?.ageMs == 0L, "${b.r().dropLog.records().lastOrNull()?.ageMs}")
        val i = b.r().session(id)
        check("keep", g, "window drop is the session's: RECONNECTING attempt 1, drops = 2", i?.state == SessionState.RECONNECTING && i.attempt == 1 &&
            b.r().connStats(id)?.drops == 2, "${i?.state} ${i?.attempt} ${b.r().connStats(id)?.drops}")
        check("keep", g, "the window connection is closed", !c.isOpen)
        check("keep", g, "timer → CONNECTED on a new connection", b.reconnect(id))
    }

    // ------------------------------------------------------------------ offwait (NIT-6 a)
    g = "offwait"
    bed(g) { b ->
        val id = b.connected()
        check("keep", g, "online first drop → 300 ms timer", b.dropAfter(id, 120_000) == listOf(QUICK))
        b.online = false
        val before = b.conn.attempts.get()
        b.sched.runNext(); b.advance(QUICK)
        b.waitFor { b.sched.live().isNotEmpty() }
        Thread.sleep(30)
        val i = b.r().session(id)
        check("keep", g, "offline during the 300 ms wait → parked (RECONNECTING, no countdown)", i?.state == SessionState.RECONNECTING && i.nextRetryAtMs == null,
            "${i?.state} ${i?.nextRetryAtMs}")
        check("keep", g, "only the 30 s offline recheck is armed", b.sched.live().map { it.delayMs } == listOf(SessionRegistry.OFFLINE_RECHECK_MS),
            "${b.sched.live().map { it.delayMs }}")
        check("keep", g, "attempt unchanged (1), no connect made", i?.attempt == 1 && b.conn.attempts.get() == before, "${i?.attempt} ${b.conn.attempts.get() - before}")
        b.online = true
        b.r().onNetworkAvailable()
        check("keep", g, "network back → CONNECTED", b.waitFor { b.state(id) == SessionState.CONNECTED && b.liveConn() != null && b.conns.size == 2 })
        Thread.sleep(30)
        check("keep", g, "exactly one connect after the network came back", b.conn.attempts.get() == before + 1, "${b.conn.attempts.get() - before}")
        val ev = b.r().events(id)
        check("keep", g, "event: attempt 1 trigger=network", ev.count { it.contains(" attempt 1 trigger=network") } == 1, ev.toString())
        check("keep", g, "no timer left", b.sched.live().isEmpty(), "${b.sched.live().map { it.delayMs }}")
    }

    // ------------------------------------------------------------------ netwait (NIT-6 b)
    g = "netwait"
    bed(g) { b ->
        val id = b.connected()
        check("keep", g, "first drop → 300 ms timer", b.dropAfter(id, 120_000) == listOf(QUICK))
        val before = b.conn.attempts.get()
        b.r().onNetworkAvailable()
        check("keep", g, "network callback during the wait → CONNECTED", b.waitFor { b.state(id) == SessionState.CONNECTED && b.liveConn() != null && b.conns.size == 2 })
        Thread.sleep(30)
        check("keep", g, "the 300 ms timer was cancelled", b.sched.live().isEmpty(), "${b.sched.live().map { it.delayMs }}")
        // even if a cancelled timer ran anyway, no second attempt: run whatever is left, wait, recount
        for (t in b.sched.live()) t.r.run()
        Thread.sleep(150)
        check("keep", g, "exactly one attempt", b.conn.attempts.get() == before + 1 && b.conns.size == 2, "${b.conn.attempts.get() - before} conns=${b.conns.size}")
        val ev = b.r().events(id)
        check("keep", g, "one attempt line (trigger=network), none trigger=drop", ev.count { it.contains(" attempt 1 trigger=network") } == 1 &&
            ev.none { it.contains(" attempt 1 trigger=drop") }, ev.toString())
    }

    // ------------------------------------------------------------------ d04 (epoch tracing)
    g = "d04"
    bed(g) { b ->
        val id = b.connected()
        val c1 = b.liveConn()!!
        b.dropAfter(id, 120_000)
        val ev1 = b.r().events(id)
        check("keep", g, "connected line epoch=1", ev1.any { it.contains(" connected epoch=1 ") }, ev1.toString())
        val dl = b.dropLines(id).lastOrNull() ?: ""
        check("new", g, "drop line names the connection: epoch=1", dl.contains(" epoch=1 diag=["), dl)
        check("keep", g, "reconnect", b.reconnect(id))
        val c2 = b.liveConn()!!
        // the d04 shape: the old connection reports its end a second time after the reconnect
        c1.dropWithoutClosing(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost again"))
        Thread.sleep(60)
        val ev2 = b.r().events(id)
        check("new", g, "second end of epoch 1 is logged: end ignored (stale) epoch=1", ev2.any { it.contains(" end ignored (stale) epoch=1 clean=false") }, ev2.takeLast(4).toString())
        check("keep", g, "… and ignored: still CONNECTED, drops = 1, no timer", b.state(id) == SessionState.CONNECTED && b.r().connStats(id)?.drops == 1 &&
            b.sched.live().isEmpty(), "${b.state(id)} ${b.r().connStats(id)?.drops} ${b.sched.live().size}")
        check("keep", g, "no extra drop line", b.dropLines(id).size == 1, "${b.dropLines(id).size}")
        check("keep", g, "event lines carry no host / user names", ev2.none { it.contains("box.example") || it.contains("ubuntu") })
        c2.drop(null)
        b.waitFor { b.state(id) == SessionState.DISCONNECTED }
        val rc = b.r().events(id).lastOrNull { it.contains("remote close (clean)") } ?: ""
        check("new", g, "remote close line names the connection: epoch=2", rc.endsWith(" epoch=2"), rc)
    }
    // rev-vc81 NIT-2 (1.2.34 C69-F): the "end ignored (replaced)" branch — the old connection ends at the SAME generation
    // after live.connection was replaced (the fix12 shape). The replacement is set by reflection (no public path reaches it
    // without a new generation), so the CONTROL compiles and runs; vc80 ignored it silently → the line row is [new].
    bed(g) { b ->
        val id = b.connected()
        val c1 = b.liveConn()!!
        val live = try {
            val f = SessionRegistry::class.java.getDeclaredField("sessions").also { it.isAccessible = true }
            (f.get(b.r()) as Map<*, *>)[id]
        } catch (t: Throwable) { null }
        val setConn = live?.javaClass?.methods?.firstOrNull { it.name == "setConnection" }?.also { it.isAccessible = true }
        val other = FakeConnection()
        val swapped = try { setConn?.invoke(live, other); setConn != null } catch (t: Throwable) { false }
        check("keep", g, "replaced: live.connection swapped at the same generation (reflection)", swapped)
        val before = b.r().events(id).size
        c1.dropWithoutClosing(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        Thread.sleep(80)
        val ev = b.r().events(id)
        check("new", g, "replaced: the old connection's end logs end ignored (replaced) epoch=1 clean=false",
            ev.drop(before).any { it.contains(" end ignored (replaced) epoch=1 clean=false") }, ev.takeLast(3).toString())
        check("keep", g, "replaced: no drop line, drops = 0, no timer, still CONNECTED", b.dropLines(id).isEmpty() &&
            (b.r().connStats(id)?.drops ?: 0) == 0 && b.sched.live().isEmpty() && b.state(id) == SessionState.CONNECTED,
            "${b.dropLines(id).size} ${b.r().connStats(id)?.drops} ${b.sched.live().size} ${b.state(id)}")
        try { setConn?.invoke(live, c1) } catch (_: Throwable) { }
    }

    // ------------------------------------------------------------------ shape (source pins)
    g = "shape"
    val src = File(System.getProperty("fix97.reg") ?: "").let { if (it.isFile) it.readText() else "" }
    val mgr = File(System.getProperty("fix97.mgr") ?: "").let { if (it.isFile) it.readText() else "" }
    check("keep", g, "sources read", src.length > 10_000 && mgr.length > 5_000, "${src.length} ${mgr.length}")
    check("new", g, "constructor: private val elapsed: () -> Long = clock", src.contains("private val elapsed: () -> Long = clock,"))
    check("new", g, "SessionManager passes elapsed = { SystemClock.elapsedRealtime() }", mgr.contains("elapsed = { SystemClock.elapsedRealtime() },"))
    check("new", g, "upAt taken right before the listener, passed with the epoch",
        src.contains("val upAt = elapsed()\n        conn.setDisconnectListener { cause -> onDropped(live, gen, cause, conn, upAt, ep) }"))
    check("new", g, "onDropped no longer reads live.info.connectedAtMs", !src.contains("connectedAt = live.info.connectedAtMs"))
    check("keep", g, "FIRST_DROP_MS 300 / MIN_AGE 10 s / QUIET 60 s unchanged", src.contains("const val FIRST_DROP_MS = 300L") &&
        src.contains("const val FIRST_DROP_MIN_AGE_MS = 10_000L") && src.contains("const val FIRST_DROP_QUIET_MS = 60_000L"))
    check("keep", g, "BACKOFF_MS literal unchanged", src.contains("val BACKOFF_MS = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000, 30_000)"))
    check("keep", g, "MAX_RECONNECT_ATTEMPTS = 12", SessionRegistry.MAX_RECONNECT_ATTEMPTS == 12)
    check("keep", g, "only onDropped schedules with trigger=\"drop\"", Regex("trigger = \"drop\"").findAll(src).count() == 1)
    // scope 3: the editor's sudo-check timing lines (ConsoluEditor tag), free of user data (no path, host, user or text)
    val ed = File(System.getProperty("fix97.ed") ?: "").let { if (it.isFile) it.readText() else "" }
    check("keep", g, "EditorActivity read", ed.length > 100_000, "${ed.length}")
    val sudoLogs = Regex("Log\\.i\\(SealedWebView\\.LOG_TAG, \"sudo check[^\\n]*").findAll(ed).map { it.value }.toList()
    check("new", g, "sudo check start / banner shown / settled lines logged", sudoLogs.size == 3 &&
        sudoLogs.any { it.contains("\"sudo check start first=\$first\"") } &&
        sudoLogs.any { it.contains("sudo check banner shown after=") } &&
        sudoLogs.any { it.contains("sudo check settled answer=\${EditLines.sudoCheck(ok, c.rootProbe)} after=") }, "${sudoLogs.size}")
    check("keep", g, "sudo lines carry no user data (no path/name/host/user)", sudoLogs.none {
        it.contains("o.entry") || it.contains("path") || it.contains("name") || it.contains("host") || it.contains("user") }, sudoLogs.joinToString(" | "))
    check("keep", g, "checkRoot still reads when (EditLines.sudoCheck(ok, c.rootProbe)) (fix86 pin)",
        ed.contains("when (EditLines.sudoCheck(ok, c.rootProbe)) {"))

    println("tags: " + tags.entries.joinToString(", ") { "${it.key} ${it.value[0]}/${it.value[1]}" })
    println("FIX97 REG+SHAPE: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
    System.exit(0)
}
