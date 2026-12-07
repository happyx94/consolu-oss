// Lu Labs — Consolu 1.2.24 vc71, lane C59-B: fix87 `reg` against the REAL SessionRegistry (FIX87_REG_SRC: the tree's, or the
// vc70 copy for the CONTROL) + the core suite's fakes (test/jvm/core/SessionRegistryTest.kt: FakeConnection, FakeConnector,
// ManualScheduler). Members only the 1.2.24 registry has (MAX_SHELL_REFUSALS, shellRefusalRetries) are reached by
// REFLECTION, so the CONTROL compiles and its misses are counted fails.
//   test phone 1.2.23 row 6i (the QA captures 21:31:57.973): during a drop hold, reconnect attempt 1 got
//   `PROTOCOL net=channel_failed "Couldn't open a shell: The server refused to open a terminal."`; PROTOCOL is not
//   retryable, so the session went FAILED and the Files lease ended for good. 1.2.24: a refused shell channel DURING A
//   RECONNECT is retried like a drop, at most MAX_SHELL_REFUSALS (3) in a row; the 4th gives the normal FAILED card.
//   groups: first (first connect unchanged), retry (1 / 3 refusals recover, lease survives), giveup (4th → FAILED with the
//   message, lease ended), reset (budget per streak / per user retry), storm (200 seeded drops, ≤ 3 refusals each),
//   other (non-shell PROTOCOL / another net code still FAILED at once), rule (the pure companion rule).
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
import com.lulabs.consolu.term.TerminalTransport
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private var pass = 0
private var fail = 0
private val groups = LinkedHashMap<String, IntArray>()
private fun check(g: String, name: String, ok: Boolean, detail: String = "") {
    val a = groups.getOrPut(g) { IntArray(2) }
    if (ok) { pass++; a[0]++ } else { fail++; a[1]++; println("FAIL [$g] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

const val REFUSED = "The server refused to open a terminal."

/** A FakeConnection whose openShell throws the test phone's refusal when [refuse] says so (FakeConnection itself is final). */
class RefusingConn(val inner: FakeConnection, private val refuse: Boolean, private val netCode: String,
                   private val cause: FailureCause = FailureCause.PROTOCOL) : SshConnection by inner {
    override fun openShell(request: ShellRequest): TerminalTransport {
        if (refuse) throw ConnectFailure(cause, REFUSED, null, netCode)
        return inner.openShell(request)
    }
}

private val keyBlob = byteArrayOf(0, 0, 0, 11) + "ssh-ed25519".toByteArray() + byteArrayOf(0, 0, 0, 32) + ByteArray(32) { 7 }

class Bed {
    val dir: File = Files.createTempDirectory("consolu-fix87").toFile()
    private val direct = Notifier { it.run() }
    @Volatile var now = 1_000_000L
    val pool = Executors.newCachedThreadPool()
    val vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct) { now }
    val hosts = HostStore(File(dir, "hosts.json"), direct) { now }
    val keys = SshKeyStore(File(dir, "keys.json"), direct, vault)
    val known = KnownHostsStore(File(dir, "known_hosts.json"), direct) { now }
    val settings = SettingsStore(File(dir, "settings.json"), direct)
    val cf = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault) { now }
    val sched = ManualScheduler()
    /** Per openShell call: true = refuse. Empty = allow. */
    val plan = java.util.concurrent.ConcurrentLinkedQueue<Boolean>()
    @Volatile var netCode = "channel_failed"
    /** C59-B2 (rev-vc71 NIT-3): the cause a refused openShell throws (the test phone's = PROTOCOL). */
    @Volatile var refuseCause = FailureCause.PROTOCOL
    /** null = connect normally; else connect throws this. */
    @Volatile var connectThrows: ConnectFailure? = null
    val conns = CopyOnWriteArrayList<RefusingConn>()
    val conn = FakeConnector { _, cb, _ ->
        connectThrows?.let { throw it }
        when (cb.verifyHostKey("ssh-ed25519", keyBlob)) {
            HostKeyVerdict.ACCEPT -> {}
            else -> throw ConnectFailure(FailureCause.UNKNOWN, "rejected")
        }
        RefusingConn(FakeConnection(), plan.poll() == true, netCode, refuseCause).also { conns.add(it) }
    }
    val host = Host(id = "h1", name = "box", hostname = "box.example", username = "ubuntu")
    val reg = SessionRegistry({ conn }, hosts, keys, known, settings, cf, vault, direct, pool, sched, { now }, promptTimeoutMs = 5_000,
        network = object : NetworkMonitor { override fun isOnline() = true; override fun describe(): String? = null }, eventLog = { })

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

    /** The connection the session runs on now (the last one whose shell opened). */
    fun liveConn(): RefusingConn? = conns.lastOrNull { it.inner.transports.isNotEmpty() }

    /**
     * Runs reconnect timers until the session is CONNECTED with a shell on a NEW connection, or FAILED (or [maxSteps]).
     * Returns the final state.
     */
    fun drive(id: String, maxSteps: Int = 20, settled: () -> Boolean = { true }): SessionState? {
        repeat(maxSteps) {
            val st = state(id)
            if (st == SessionState.FAILED) return st
            // CONNECTED is published before the attempt ends and the leases hear onReconnected: wait for that too, so the
            // next drop never lands inside the finishing attempt (a bed race, not an app path)
            if (st == SessionState.CONNECTED && liveConn()?.inner?.isOpen == true) { waitFor(cond = settled); return state(id) }
            if (!waitFor { sched.live().isNotEmpty() || state(id) == SessionState.FAILED || (state(id) == SessionState.CONNECTED && liveConn()?.inner?.isOpen == true) }) return state(id)
            if (sched.live().isNotEmpty() && state(id) == SessionState.RECONNECTING) {
                val before = conn.attempts.get()
                sched.runNext()
                waitFor { conn.attempts.get() > before && state(id) != SessionState.CONNECTING &&
                    (state(id) == SessionState.FAILED || state(id) == SessionState.CONNECTED || sched.live().isNotEmpty()) }
            }
        }
        return state(id)
    }

    /** Open + wait for the first CONNECTED with a shell; then a Files lease (the test phone drop hold had Files open). */
    fun connected(): Pair<String, SessionLease?> {
        val s = reg.open(host)
        waitFor { state(s.id) == SessionState.CONNECTED || state(s.id) == SessionState.FAILED }
        Thread.sleep(100) // let the first attempt finish (endAttempt runs after CONNECTED is published)
        return s.id to reg.acquireLease(s.id, "files")
    }

    /** Drop the live connection; the session goes RECONNECTING with a timer. */
    fun drop(id: String): Boolean {
        now += 60_000
        val c = liveConn() ?: return false
        c.inner.drop(ConnectFailure(FailureCause.CONNECTION_DROPPED, "lost"))
        return waitFor { state(id) == SessionState.RECONNECTING && sched.live().isNotEmpty() }
    }
}

class Seen : LeaseListener {
    val reconnected = CopyOnWriteArrayList<Int>()
    val ended = CopyOnWriteArrayList<String>()
    override fun onReconnected(sessionId: String, epoch: Int) { reconnected.add(epoch) }
    override fun onEnded(sessionId: String, info: SessionInfo?) { ended.add(sessionId) }
}

private val regClass: Class<*>? = try { Class.forName("com.lulabs.consolu.service.SessionRegistry") } catch (_: Throwable) { null }
private fun maxRefusals(): Int? = try { regClass?.getField("MAX_SHELL_REFUSALS")?.get(null) as Int? } catch (_: Throwable) { null }
private fun rule(reconnecting: Boolean, shellOpen: Boolean, netCode: String?, so: Int, attempt: Int): Boolean? = try {
    val comp = regClass?.getField("Companion")?.get(null)
    val m = comp?.javaClass?.methods?.firstOrNull { it.name == "shellRefusalRetries" && it.parameterTypes.size == 5 }
    m?.invoke(comp, reconnecting, shellOpen, netCode, so, attempt) as Boolean?
} catch (_: Throwable) { null }

private fun bed(block: (Bed) -> Unit) { val b = Bed(); try { block(b) } catch (t: Throwable) { check("crash", "scenario threw", false, t.toString()) } finally { b.close() } }

fun main() {
    // ------------------------------------------------------------------ first (unchanged: a first connect's refusal fails)
    var g = "first"
    bed { b ->
        b.plan.add(true)
        val s = b.reg.open(b.host)
        b.waitFor { b.state(s.id) == SessionState.FAILED || b.state(s.id) == SessionState.CONNECTED }
        val i = b.reg.session(s.id)
        check(g, "first connect refused → FAILED at once (not a reconnect)", i?.state == SessionState.FAILED, "${i?.state}")
        check(g, "… with the shell message", i?.failureMessage == "Couldn't open a shell: $REFUSED", "${i?.failureMessage}")
        check(g, "… after 1 attempt, no timer", b.conn.attempts.get() == 1 && b.sched.live().isEmpty(), "attempts=${b.conn.attempts.get()} timers=${b.sched.live().size}")
    }

    // ------------------------------------------------------------------ retry (test phone row 6i)
    g = "retry"
    for (k in listOf(1, 2, 3)) bed { b ->
        val (id, lease) = b.connected()
        val seen = Seen(); lease?.setListener(seen)
        check(g, "k=$k setup: CONNECTED + lease", b.state(id) == SessionState.CONNECTED && lease?.isActive == true)
        repeat(k) { b.plan.add(true) }
        check(g, "k=$k drop → RECONNECTING", b.drop(id))
        val before = b.conn.attempts.get()
        val st = b.drive(id) { seen.reconnected.isNotEmpty() }
        check(g, "k=$k refused shell(s) during the reconnect → CONNECTED again (was FAILED)", st == SessionState.CONNECTED, "$st msg=${b.reg.session(id)?.failureMessage}")
        check(g, "k=$k attempts = $k refused + 1 ok", b.conn.attempts.get() - before == k + 1, "${b.conn.attempts.get() - before}")
        check(g, "k=$k Files lease still active, never ended", lease?.isActive == true && seen.ended.isEmpty(), "active=${lease?.isActive} ended=${seen.ended}")
        check(g, "k=$k lease told about the new connection", seen.reconnected.isNotEmpty(), "${seen.reconnected}")
        val ev = b.reg.events(id)
        check(g, "k=$k event line per refusal (… retry n/3)", (1..k).all { n -> ev.any { it.contains("shell refused during reconnect: retry $n/3") } },
            ev.filter { it.contains("refused") }.toString())
    }

    // ------------------------------------------------------------------ giveup (the 4th refusal in a row)
    g = "giveup"
    bed { b ->
        val (id, lease) = b.connected()
        val seen = Seen(); lease?.setListener(seen)
        repeat(4) { b.plan.add(true) }
        b.drop(id)
        val before = b.conn.attempts.get()
        val st = b.drive(id)
        val i = b.reg.session(id)
        check(g, "4 refusals in a row → FAILED", st == SessionState.FAILED, "$st")
        check(g, "4 reconnect attempts before giving up (3 retried + the 4th)", b.conn.attempts.get() - before == 4, "${b.conn.attempts.get() - before}")
        check(g, "the normal give-up text: Couldn't open a shell: …", i?.failureMessage == "Couldn't open a shell: $REFUSED", "${i?.failureMessage}")
        check(g, "failure = PROTOCOL, net channel_failed", i?.failure == FailureCause.PROTOCOL && i.netCode == "channel_failed", "${i?.failure} ${i?.netCode}")
        b.waitFor { seen.ended.isNotEmpty() } // C59-B2: onEnded may land just after FAILED is published (a bed race seen in the ffe9 CONTROL)
        check(g, "lease ended (onEnded), inactive", seen.ended.isNotEmpty() && lease?.isActive == false, "ended=${seen.ended} active=${lease?.isActive}")
        check(g, "no timer left", b.sched.live().isEmpty(), "${b.sched.live().size}")
        // a user retry after the give-up has a fresh budget
        repeat(2) { b.plan.add(true) }
        b.reg.retry(id)
        b.waitFor { b.state(id) != SessionState.FAILED }
        val st2 = b.drive(id)
        check(g, "Try again after the give-up: 2 refusals then ok → CONNECTED (fresh budget)", st2 == SessionState.CONNECTED, "$st2 ${b.reg.session(id)?.failureMessage}")
    }

    // ------------------------------------------------------------------ reset (the budget is per streak)
    g = "reset"
    bed { b ->
        val (id, lease) = b.connected()
        val seen = Seen(); lease?.setListener(seen)
        repeat(3) { b.plan.add(true) }
        b.drop(id)
        check(g, "streak 1: 3 refusals → CONNECTED", b.drive(id) { seen.reconnected.size >= 1 } == SessionState.CONNECTED, "${b.state(id)}")
        repeat(3) { b.plan.add(true) }
        b.drop(id)
        check(g, "streak 2 after a shell opened: 3 more → CONNECTED (budget reset)", b.drive(id) { seen.reconnected.size >= 2 } == SessionState.CONNECTED, "${b.state(id)}")
    }

    // ------------------------------------------------------------------ storm (200 seeded drops, never 4 in a row)
    g = "storm"
    bed { b ->
        val (id, lease) = b.connected()
        val seen = Seen(); lease?.setListener(seen)
        val rnd = java.util.Random(87)
        var bad = 0; var refused = 0; var drops = 0
        for (n in 1..200) {
            val k = rnd.nextInt(4) // 0..3
            repeat(k) { b.plan.add(true) }; refused += k
            if (!b.drop(id)) { bad++; println("storm drop $n: no RECONNECTING"); continue }
            drops++
            val r0 = seen.reconnected.size
            if (b.drive(id) { seen.reconnected.size > r0 } != SessionState.CONNECTED) { bad++; println("storm drop $n (k=$k): ${b.state(id)} ${b.reg.session(id)?.failureMessage}"); break }
        }
        println("storm: drops=$drops refused=$refused bad=$bad / 200")
        check(g, "200 drops with 0–3 refused shells each: bad == 0", bad == 0 && drops == 200, "bad=$bad drops=$drops")
        check(g, "lease alive through the storm", lease?.isActive == true && seen.ended.isEmpty())
    }

    // ------------------------------------------------------------------ other (what stays FAILED at once)
    g = "other"
    bed { b ->
        val (id, _) = b.connected()
        b.connectThrows = ConnectFailure(FailureCause.PROTOCOL, "not an SSH server", null, "not_ssh")
        b.drop(id)
        b.sched.runNext()
        b.waitFor { b.state(id) == SessionState.FAILED }
        check(g, "a non-shell PROTOCOL (not_ssh) during a reconnect → FAILED at once", b.state(id) == SessionState.FAILED && b.sched.live().isEmpty(), "${b.state(id)}")
    }
    bed { b ->
        val (id, _) = b.connected()
        b.netCode = "channel_refused"
        b.plan.add(true)
        b.drop(id)
        b.sched.runNext()
        b.waitFor { b.state(id) == SessionState.FAILED || b.sched.live().isNotEmpty() }
        check(g, "a shell refusal with another net code (channel_refused) → FAILED at once", b.state(id) == SessionState.FAILED, "${b.state(id)}")
    }
    // C59-B2 (rev-vc71 NIT-3): only PROTOCOL is retried — another non-retryable cause from openShell fails at once
    bed { b ->
        val (id, _) = b.connected()
        b.refuseCause = FailureCause.AUTH_FAILED
        b.plan.add(true)
        b.drop(id)
        b.sched.runNext()
        b.waitFor { b.state(id) == SessionState.FAILED || b.sched.live().isNotEmpty() }
        val ev = b.reg.events(id)
        check(g, "a non-PROTOCOL shell-open failure (AUTH_FAILED, channel_failed) during a reconnect → FAILED at once, no retry",
            b.state(id) == SessionState.FAILED && ev.none { it.contains("shell refused during reconnect") }, "${b.state(id)}")
    }

    // ------------------------------------------------------------------ rule (pure companion rule, by reflection)
    g = "rule"
    check(g, "MAX_SHELL_REFUSALS = 3", maxRefusals() == 3, "${maxRefusals()}")
    val m = SessionRegistry.MAX_RECONNECT_ATTEMPTS
    for (rc in listOf(true, false)) for (so in listOf(true, false)) for (nc in listOf<String?>(null, "channel_failed", "channel_refused", "not_ssh"))
        for (n in 0..4) for (at in listOf(1, m - 1, m)) {
            val want = rc && so && (nc == null || nc == "channel_failed") && n < 3 && at < m
            val got = rule(rc, so, nc, n, at)
            check(g, "shellRefusalRetries($rc, $so, $nc, $n, $at) = $want", got == want, "$got")
        }

    val gs = groups.entries.joinToString(", ") { "${it.key} ${it.value[0]}/${it.value[1]}" }
    println("groups: $gs")
    println("FIX87 REG: $pass pass, $fail fail")
    System.exit(if (fail == 0) 0 else 1)
}
