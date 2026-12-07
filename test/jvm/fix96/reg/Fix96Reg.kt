// Lu Labs — Consolu 1.2.33 vc80, lane C68-B: fix96 — the first reconnect after a drop (SHIP_REPORT_1.2.32 backlog).
// test phone 1.2.25 conn.txt: drop → attempt 1 exactly +1.0 s later (BACKOFF_MS[0]) → connect 1.0–1.6 s through Cloudflare, so
// the first reconnect took up to ~3.3 s. 1.2.33: a FIRST drop (connection up ≥ 10 s, no drop in the 60 s before) waits
// FIRST_DROP_MS (300 ms) for attempt 1; attempt 2 on, the 12-attempt give-up and every storm keep the BACKOFF_MS ladder.
// Runs against the REAL SessionRegistry (FIX96_REG_SRC: the tree's, or the vc79 copy for the CONTROL) + the core suite's
// fakes (test/jvm/core/SessionRegistryTest.kt: FakeConnection, FakeConnector, ManualScheduler). Members only the 1.2.33
// registry has (FIRST_DROP_MS, dropDelayMs …) are reached by REFLECTION, so the CONTROL compiles and its misses are fails.
// Rows are tagged [new] (fail on vc79 by design) or [keep] (must pass on vc79 and on 1.2.33).
//   groups: rule (pure dropDelayMs), first (a first drop: 300 ms, countdown, attempt 1 trigger=drop, reconnects),
//   young (a connection up < 10 s keeps 1 s), redrop (a drop < 60 s after the last keeps 1 s; after 60 s quiet → 300 ms
//   again), ladder (first drop then every attempt fails: 300, 2 s, 4 s … 30 s, 1 + 12 attempts, FAILED), storm (200 seeded
//   drops: each delay = the model, quick ones ≥ 60 s apart), offline (a first drop while offline waits for the network,
//   no 300 ms timer), retry (a failed quick attempt 1 goes on with attempt 2 at 2 s), shape (source pins).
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

/** 1.2.33 values, written out so the CONTROL (no such members) is judged against the same numbers. */
const val QUICK = 300L
const val LADDER1 = 1_000L

class Bed {
    val dir: File = Files.createTempDirectory("consolu-fix96").toFile()
    private val direct = Notifier { it.run() }
    @Volatile var now = 1_000_000L
    @Volatile var online = true
    val pool = Executors.newCachedThreadPool()
    val vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct) { now }
    val hosts = HostStore(File(dir, "hosts.json"), direct) { now }
    val keys = SshKeyStore(File(dir, "keys.json"), direct, vault)
    val known = KnownHostsStore(File(dir, "known_hosts.json"), direct) { now }
    val settings = SettingsStore(File(dir, "settings.json"), direct)
    val cf = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault) { now }
    val sched = ManualScheduler()
    /** null = connect normally; else connect throws this. */
    @Volatile var connectThrows: ConnectFailure? = null
    val conns = CopyOnWriteArrayList<FakeConnection>()
    val conn = FakeConnector { _, cb, _ ->
        connectThrows?.let { throw it }
        when (cb.verifyHostKey("ssh-ed25519", keyBlob)) {
            HostKeyVerdict.ACCEPT -> {}
            else -> throw ConnectFailure(FailureCause.UNKNOWN, "rejected")
        }
        FakeConnection().also { conns.add(it) }
    }
    val host = Host(id = "h1", name = "box", hostname = "box.example", username = "ubuntu")
    val reg = SessionRegistry({ conn }, hosts, keys, known, settings, cf, vault, direct, pool, sched, { now }, promptTimeoutMs = 5_000,
        network = object : NetworkMonitor { override fun isOnline() = online; override fun describe(): String? = null }, eventLog = { })

    init {
        hosts.save(host)
        known.trust(KnownHost.idFor(host), "ssh-ed25519", keyBlob, "box")
    }

    fun close() { try { reg.closeAll() } catch (_: Throwable) { }; pool.shutdownNow(); pool.awaitTermination(5, TimeUnit.SECONDS); dir.deleteRecursively() }

    fun state(id: String) = reg.session(id)?.state

    fun waitFor(timeoutMs: Long = 5_000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) { if (System.currentTimeMillis() > end) return false; Thread.sleep(2) }
        return true
    }

    fun liveConn(): FakeConnection? = conns.lastOrNull { it.transports.isNotEmpty() && it.isOpen }

    /** Open + wait for CONNECTED with a shell (and the first attempt over). */
    fun connected(): String {
        val s = reg.open(host)
        waitFor { (state(s.id) == SessionState.CONNECTED && liveConn() != null) || state(s.id) == SessionState.FAILED }
        Thread.sleep(60) // let the attempt finish (endAttempt runs after CONNECTED is published)
        return s.id
    }

    /** [upMs] later, drop the live connection; returns the reconnect timers' delays once RECONNECTING. */
    fun dropAfter(id: String, upMs: Long): List<Long>? {
        now += upMs
        val c = liveConn() ?: return null
        c.drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        if (!waitFor { state(id) == SessionState.RECONNECTING && (sched.live().isNotEmpty() || !online) }) return null
        return sched.live().map { it.delayMs }
    }

    /** Run the one reconnect timer; true once CONNECTED again on a new connection. */
    fun reconnect(id: String): Boolean {
        if (sched.live().isEmpty()) return false
        val n = conns.size
        val t = sched.runNext()
        now += t.delayMs
        val ok = waitFor { state(id) == SessionState.CONNECTED && conns.size > n && liveConn() != null }
        Thread.sleep(30)
        return ok
    }
}

private val regClass: Class<*>? = try { Class.forName("com.lulabs.consolu.service.SessionRegistry") } catch (_: Throwable) { null }
private fun field(n: String): Any? = try { regClass?.getField(n)?.get(null) } catch (_: Throwable) {
    try { // Kotlin const vals in a companion are static fields on the class; fall back to the companion getter
        val comp = regClass?.getField("Companion")?.get(null)
        comp?.javaClass?.methods?.firstOrNull { it.name == "get" + n.split('_').joinToString("") { p -> p.lowercase().replaceFirstChar { c -> c.uppercase() } } }?.invoke(comp)
    } catch (_: Throwable) { null }
}
private fun dropDelay(now: Long, up: Long?, prev: Long?): Long? = try {
    val comp = regClass?.getField("Companion")?.get(null)
    val m = comp?.javaClass?.methods?.firstOrNull { it.name == "dropDelayMs" && it.parameterTypes.size == 3 }
    m?.invoke(comp, now, up, prev) as Long?
} catch (_: Throwable) { null }

private fun bed(g: String, block: (Bed) -> Unit) { val b = Bed(); try { block(b) } catch (t: Throwable) { check("crash", g, "scenario threw", false, t.toString()) } finally { b.close() } }

fun main() {
    // ------------------------------------------------------------------ rule (pure)
    var g = "rule"
    check("new", g, "FIRST_DROP_MS = 300", field("FIRST_DROP_MS") == 300L, "${field("FIRST_DROP_MS")}")
    check("new", g, "FIRST_DROP_MIN_AGE_MS = 10 s", field("FIRST_DROP_MIN_AGE_MS") == 10_000L, "${field("FIRST_DROP_MIN_AGE_MS")}")
    check("new", g, "FIRST_DROP_QUIET_MS = 60 s", field("FIRST_DROP_QUIET_MS") == 60_000L, "${field("FIRST_DROP_QUIET_MS")}")
    val T = 10_000_000L
    val rows = listOf(
        Triple(Triple(T, T - 10_000L, null as Long?), QUICK, "up exactly 10 s, no earlier drop → 300"),
        Triple(Triple(T, T - 600_000L, null as Long?), QUICK, "up 10 min, no earlier drop → 300"),
        Triple(Triple(T, T - 600_000L, T - 60_000L), QUICK, "earlier drop exactly 60 s ago → 300"),
        Triple(Triple(T, T - 600_000L, T - 3_600_000L), QUICK, "earlier drop 1 h ago → 300"),
    )
    for ((a, want, name) in rows) check("new", g, name, dropDelay(a.first, a.second, a.third) == want, "${dropDelay(a.first, a.second, a.third)}")
    val keepRows = listOf(
        Triple(Triple(T, T - 9_999L, null as Long?), LADDER1, "up 9.999 s → 1 s (ladder)"),
        Triple(Triple(T, T, null as Long?), LADDER1, "up 0 s → 1 s"),
        Triple(Triple(T, null as Long?, null as Long?), LADDER1, "never connected → 1 s"),
        Triple(Triple(T, T - 600_000L, T - 59_999L), LADDER1, "earlier drop 59.999 s ago → 1 s"),
        Triple(Triple(T, T - 600_000L, T - 1_000L), LADDER1, "earlier drop 1 s ago → 1 s"),
    )
    // on vc79 there is no rule: these rows still hold for the delay the registry uses (checked live below); the pure
    // function only exists in 1.2.33, so its rows are [new]
    for ((a, want, name) in keepRows) check("new", g, "pure: $name", dropDelay(a.first, a.second, a.third) == want, "${dropDelay(a.first, a.second, a.third)}")
    check("keep", g, "BACKOFF_MS ladder unchanged (1, 2, 4, 8, 15, 30 s)",
        SessionRegistry.BACKOFF_MS.toList() == listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L), SessionRegistry.BACKOFF_MS.toList().toString())
    check("keep", g, "backoffMs(1..7) unchanged", (1..7).map { SessionRegistry.backoffMs(it) } == listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 30_000L))
    check("keep", g, "MAX_RECONNECT_ATTEMPTS = 12", SessionRegistry.MAX_RECONNECT_ATTEMPTS == 12)

    // ------------------------------------------------------------------ first (the test phone case: a long-lived connection drops)
    g = "first"
    bed(g) { b ->
        val id = b.connected()
        check("keep", g, "setup CONNECTED", b.state(id) == SessionState.CONNECTED)
        val dropAt = b.now + 120_000
        val d = b.dropAfter(id, 120_000)
        check("new", g, "drop after 2 min up → one timer of 300 ms (was 1 s)", d == listOf(QUICK), "$d")
        val i = b.reg.session(id)
        check("new", g, "countdown = drop + 300 ms", i?.nextRetryAtMs == dropAt + QUICK, "${i?.nextRetryAtMs?.minus(dropAt)}")
        check("keep", g, "RECONNECTING attempt 1", i?.state == SessionState.RECONNECTING && i.attempt == 1, "${i?.state} ${i?.attempt}")
        check("keep", g, "timer → CONNECTED on a new connection", b.reconnect(id))
        val ev = b.reg.events(id)
        check("keep", g, "event: attempt 1 trigger=drop", ev.any { it.contains(" attempt 1 trigger=drop") }, ev.toString())
        check("keep", g, "no timer left after the reconnect", b.sched.live().isEmpty(), "${b.sched.live().map { it.delayMs }}")
    }

    // ------------------------------------------------------------------ young (a connection that dies within 10 s)
    g = "young"
    for (up in listOf(0L, 2_000L, 9_999L)) bed(g) { b ->
        val id = b.connected()
        val d = b.dropAfter(id, up)
        check("keep", g, "up ${up} ms → 1 s timer (ladder)", d == listOf(LADDER1), "$d")
        check("keep", g, "up ${up} ms → reconnects", b.reconnect(id))
    }
    bed(g) { b ->
        val id = b.connected()
        val d = b.dropAfter(id, 10_000)
        check("new", g, "up exactly 10 s → 300 ms", d == listOf(QUICK), "$d")
    }

    // ------------------------------------------------------------------ redrop (a second drop soon after the first)
    g = "redrop"
    bed(g) { b ->
        val id = b.connected()
        check("new", g, "1st drop (up 5 min) → 300 ms", b.dropAfter(id, 300_000) == listOf(QUICK))
        check("keep", g, "1st reconnect", b.reconnect(id))
        // 20 s up after the reconnect (≥ 10 s), but only ~20.3 s after the first drop
        val d2 = b.dropAfter(id, 20_000)
        check("keep", g, "2nd drop 20 s after the 1st → 1 s (storm-safe)", d2 == listOf(LADDER1), "$d2")
        check("keep", g, "2nd reconnect", b.reconnect(id))
        val d3 = b.dropAfter(id, 30_000)
        check("keep", g, "3rd drop 31 s after the 2nd → 1 s", d3 == listOf(LADDER1), "$d3")
        check("keep", g, "3rd reconnect", b.reconnect(id))
        val d4 = b.dropAfter(id, 61_000)
        check("new", g, "4th drop 62 s after the 3rd, up 61 s → 300 ms again", d4 == listOf(QUICK), "$d4")
        check("keep", g, "4th reconnect", b.reconnect(id))
        check("keep", g, "attempts = 1 first + 4 reconnects", b.conn.attempts.get() == 5, "${b.conn.attempts.get()}")
    }

    // ------------------------------------------------------------------ ladder (first drop, then every attempt fails)
    g = "ladder"
    bed(g) { b ->
        val id = b.connected()
        b.connectThrows = ConnectFailure(FailureCause.UNREACHABLE, "no route")
        val d = b.dropAfter(id, 600_000)
        val delays = ArrayList<Long>()
        d?.firstOrNull()?.let { delays.add(it) }
        var guard = 0
        while (guard++ < 30) {
            if (b.sched.live().isEmpty()) break
            val before = b.conn.attempts.get()
            val t = b.sched.runNext(); b.now += t.delayMs
            b.waitFor { b.conn.attempts.get() > before && (b.sched.live().isNotEmpty() || b.state(id) == SessionState.FAILED) }
            if (b.state(id) == SessionState.FAILED) break
            b.sched.live().firstOrNull()?.let { delays.add(it.delayMs) }
        }
        val want = listOf(QUICK, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 30_000L, 30_000L, 30_000L, 30_000L, 30_000L, 30_000L)
        check("new", g, "delays = 300 ms, then the unchanged ladder 2 s … 30 s", delays == want, "$delays")
        check("keep", g, "tail of the ladder (attempts 2–12) unchanged", delays.drop(1) == want.drop(1), "${delays.drop(1)}")
        check("keep", g, "gives up after 12 reconnect attempts (1 + 12 connects)", b.conn.attempts.get() == 13, "${b.conn.attempts.get()}")
        check("keep", g, "FAILED UNREACHABLE, no timer", b.state(id) == SessionState.FAILED && b.reg.session(id)?.failure == FailureCause.UNREACHABLE && b.sched.live().isEmpty(),
            "${b.state(id)} ${b.reg.session(id)?.failure}")
        val total = delays.sum()
        check("new", g, "time to give up = 239.3 s of waits (was 240 s)", total == 239_300L, "$total")
    }

    // ------------------------------------------------------------------ retry (the quick attempt fails once)
    g = "retry"
    bed(g) { b ->
        val id = b.connected()
        b.connectThrows = ConnectFailure(FailureCause.UNREACHABLE, "no route")
        val d = b.dropAfter(id, 90_000)
        check("new", g, "first drop → 300 ms", d == listOf(QUICK), "$d")
        val before = b.conn.attempts.get()
        val t = b.sched.runNext(); b.now += t.delayMs
        b.waitFor { b.conn.attempts.get() > before && b.sched.live().isNotEmpty() }
        val i = b.reg.session(id)
        check("keep", g, "attempt 1 failed → attempt 2 at 2 s (ladder)", b.sched.live().map { it.delayMs } == listOf(2_000L) && i?.attempt == 2,
            "${b.sched.live().map { it.delayMs }} attempt=${i?.attempt}")
        b.connectThrows = null
        check("keep", g, "attempt 2 → CONNECTED", b.reconnect(id))
    }

    // ------------------------------------------------------------------ offline (a first drop while the phone is offline)
    g = "offline"
    bed(g) { b ->
        val id = b.connected()
        b.online = false
        val d = b.dropAfter(id, 120_000)
        check("keep", g, "offline first drop: no countdown", b.reg.session(id)?.nextRetryAtMs == null, "${b.reg.session(id)?.nextRetryAtMs}")
        check("keep", g, "offline first drop: only the 30 s offline recheck (no 300 ms / 1 s timer)",
            d == listOf(SessionRegistry.OFFLINE_RECHECK_MS), "$d")
        check("keep", g, "no attempt consumed", b.reg.session(id)?.attempt == 1 && b.conn.attempts.get() == 1, "${b.reg.session(id)?.attempt} ${b.conn.attempts.get()}")
        b.online = true
        b.reg.onNetworkAvailable()
        check("keep", g, "network back → CONNECTED", b.waitFor { b.state(id) == SessionState.CONNECTED && b.conns.size == 2 })
    }

    // ------------------------------------------------------------------ storm (200 seeded drops)
    g = "storm"
    var seeds = 0; var okDelay = 0; var okBack = 0; var quick = 0; var quickGapOk = true; var expQuick = 0
    for (seed in 1..4) bed(g) { b ->
        val rnd = java.util.Random(9_600L + seed)
        val id = b.connected()
        var connectedAt = b.now
        var prevDrop: Long? = null
        var lastQuick: Long? = null
        repeat(50) {
            val up = when (rnd.nextInt(4)) { 0 -> rnd.nextInt(3_000).toLong(); 1 -> 5_000L + rnd.nextInt(20_000); 2 -> 30_000L + rnd.nextInt(60_000); else -> rnd.nextInt(200_000).toLong() }
            val dropAt = b.now + up
            val aged = dropAt - connectedAt >= 10_000L
            val quiet = prevDrop == null || dropAt - prevDrop!! >= 60_000L
            val want = if (aged && quiet) QUICK else LADDER1
            if (want == QUICK) expQuick++
            val d = b.dropAfter(id, up)
            seeds++
            if (d == listOf(want)) okDelay++ else println("  storm seed=$seed up=$up aged=$aged quiet=$quiet want=$want got=$d")
            if (d == listOf(QUICK)) { quick++; if (lastQuick != null && dropAt - lastQuick!! < 60_000L) quickGapOk = false; lastQuick = dropAt }
            prevDrop = dropAt
            if (b.reconnect(id)) okBack++
            connectedAt = b.now
        }
    }
    check("new", g, "200 seeded drops: every attempt-1 delay = the model (300 ms only for a first drop)", okDelay == 200 && seeds == 200, "$okDelay/$seeds")
    check("keep", g, "200 seeded drops: every one reconnects", okBack == 200, "$okBack/200")
    check("new", g, "quick reconnects = the model's count (> 0)", quick == expQuick && quick > 0, "quick=$quick model=$expQuick")
    check("keep", g, "never two quick reconnects < 60 s apart", quickGapOk)

    // ------------------------------------------------------------------ shape (source pins)
    g = "shape"
    val src = File(System.getProperty("fix96.reg") ?: "").let { if (it.isFile) it.readText() else "" }
    check("keep", g, "source read", src.length > 10_000, "${src.length}")
    check("new", g, "FIRST_DROP_MS = 300L", src.contains("const val FIRST_DROP_MS = 300L"))
    // 1.2.34 (C69-B, disclosed): onDropped now passes the connection's own up time and the elapsed clock (rev-vc80 NIT-1/-2),
    // so these two 1.2.33 pins read the 1.2.34 text (fix97 covers the behaviour; on vc80 sources they fail like on vc79).
    check("new", g, "onDropped passes dropDelayMs(now, upAt, prevDropAt) (1.2.34 text)", src.contains("delayMs = dropDelayMs(now, upAt, prevDropAt)"))
    check("new", g, "prevDropAt read before lastDropElapsedMs is replaced (1.2.34 text)",
        src.indexOf("val prevDropAt = live.lastDropElapsedMs").let { p -> p > 0 && p < src.indexOf("live.lastDropElapsedMs = now") })
    check("new", g, "scheduleReconnect default delay = backoffMs(attempt)", src.contains("delayMs: Long = backoffMs(attempt)"))
    check("keep", g, "only onDropped schedules with trigger=\"drop\"", Regex("trigger = \"drop\"").findAll(src).count() == 1)
    check("keep", g, "BACKOFF_MS literal unchanged", src.contains("val BACKOFF_MS = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000, 30_000)"))

    println("tags: " + tags.entries.joinToString(", ") { "${it.key} ${it.value[0]}/${it.value[1]}" })
    println("FIX96 REG+SHAPE: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
    System.exit(0)
}
