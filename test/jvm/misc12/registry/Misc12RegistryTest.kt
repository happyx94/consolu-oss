// Lu Labs — Consolu 1.2, lane misc12 (coordinator C31): the core_test flake (fix12ResumeProbesNeverReconnectAHealthySession,
// "timed out waiting for probe 49", vc44 tree, build host under a kotlinc compile) on a REAL SessionRegistry.
// JUnit 4, run by tools/misc12_test.sh phase 2 with tools/core_test.sh's sources + test/jvm/core (its FakeConnector /
// FakeConnection / ManualScheduler are reused).
//   (a) the one-probe-at-a-time guard ignores a resume while a probe runs (probeGate holds checkAlive);
//   (b) the race behind the flake, made deterministic: the registry logs "probe alive" BEFORE its worker's finally clears
//       the guard, so a resume issued at that exact moment (here from inside the eventLog hook, on the probe's own thread)
//       is ignored. The old test loop sent one resume per step right after seeing that line, so a slow finally = a lost step.
//   (c) Misc12RegistryMain re-runs the fixed SessionRegistryTest method N times with CPU stress threads (box-load stand-in).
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess

class Misc12RegistryTest {
    private lateinit var dir: File
    private val direct = Notifier { it.run() }
    private var now = 1_000_000L
    private val clock = { now }
    private val pool = Executors.newCachedThreadPool()
    private lateinit var conn: FakeConnector
    private lateinit var reg: SessionRegistry
    private val logged = CopyOnWriteArrayList<String>()
    /** (b): when set, the eventLog hook resumes from inside the "probe alive" line, once, and records how many probes had started right after. */
    private val hookArmed = AtomicBoolean(false)
    private val startsAfterHookedResume = AtomicInteger(-1)

    private val keyBlob = byteArrayOf(0, 0, 0, 11) + "ssh-ed25519".toByteArray() + byteArrayOf(0, 0, 0, 32) + ByteArray(32) { 7 }
    private val host = Host(id = "h1", name = "box", hostname = "box.example", username = "ubuntu")

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("consolu-misc12-test").toFile()
        val vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct, clock)
        val hosts = HostStore(File(dir, "hosts.json"), direct, clock)
        val keys = SshKeyStore(File(dir, "keys.json"), direct, vault)
        val known = KnownHostsStore(File(dir, "known_hosts.json"), direct, clock)
        val settings = SettingsStore(File(dir, "settings.json"), direct)
        val cf = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
        conn = FakeConnector { _, cb, _ ->
            if (cb.verifyHostKey("ssh-ed25519", keyBlob) != HostKeyVerdict.ACCEPT) throw ConnectFailure(FailureCause.UNKNOWN, "host key")
            FakeConnection()
        }
        reg = SessionRegistry({ conn }, hosts, keys, known, settings, cf, vault, direct, pool, ManualScheduler(), clock, promptTimeoutMs = 5_000,
            network = object : NetworkMonitor {
                override fun isOnline() = true
                override fun describe(): String? = null
            }, eventLog = { line ->
                logged.add(line)
                if (line.contains(" probe alive ") && hookArmed.compareAndSet(true, false)) {
                    reg.onResumed("screen", 1) // still inside the probe task: its finally hasn't run yet
                    startsAfterHookedResume.set(starts())
                }
            })
        hosts.save(host)
        known.trust(KnownHost.idFor(host), "ssh-ed25519", keyBlob, "box")
    }

    @After
    fun tearDown() {
        reg.closeAll()
        pool.shutdownNow()
        pool.awaitTermination(5, TimeUnit.SECONDS)
        dir.deleteRecursively()
    }

    private fun waitFor(what: String, timeoutMs: Long = 5_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for $what")
            Thread.sleep(2)
        }
    }

    private fun starts() = logged.count { it.contains(" probe start ") }
    private fun alive() = logged.count { it.contains(" probe alive ") }

    private fun connected(): Pair<String, FakeConnection> {
        val s = reg.open(host)
        waitFor("connected") { reg.session(s.id)?.state == SessionState.CONNECTED && reg.transport(s.id) != null }
        return s.id to conn.connections.last()
    }

    /** (a) the guard: a resume while a probe runs starts nothing; after it ends, the next resume starts one. */
    @Test
    fun guardIgnoresAResumeWhileAProbeRuns() {
        val (id, c) = connected()
        val gate = CountDownLatch(1)
        c.probeGate = gate
        reg.onResumed("screen", 4_000)
        waitFor("probe 1 in checkAlive") { c.probes.get() == 1 }
        repeat(5) { reg.onResumed("pause", it.toLong()) }
        assertEquals("ignored while running", 1, starts())
        assertEquals(1, c.probes.get())
        c.probeGate = null
        gate.countDown()
        waitFor("probe 1 alive") { alive() == 1 }
        waitFor("probe 2 started") { reg.onResumed("screen", 4_000); starts() == 2 }
        waitFor("probe 2 alive") { alive() == 2 }
        assertEquals(2, c.probes.get())
        assertEquals(SessionState.CONNECTED, reg.session(id)!!.state)
        assertEquals(1, conn.attempts.get())
    }

    /** (b) the flake's cause, deterministic: a resume at the moment "probe alive" is logged is ignored (guard not cleared yet). */
    @Test
    fun aResumeAtTheProbeAliveLineIsIgnored() {
        val (id, c) = connected()
        hookArmed.set(true)
        reg.onResumed("screen", 4_000)
        waitFor("hooked resume ran") { startsAfterHookedResume.get() >= 0 }
        assertEquals("the resume sent at the 'probe alive' line started no probe", 1, startsAfterHookedResume.get())
        // the old loop's next waitFor ("probe 2") would now wait for nothing; the fixed loop resumes until it starts
        waitFor("probe 2 started") { reg.onResumed("screen", 4_000); starts() == 2 }
        waitFor("probe 2 alive") { alive() == 2 }
        assertEquals(2, c.probes.get())
        assertEquals(SessionState.CONNECTED, reg.session(id)!!.state)
        assertEquals("no reconnect", 1, conn.attempts.get())
    }
}

/** Phase 2 runner: the two tests above, then the FIXED SessionRegistryTest method [REPS] times under CPU stress. */
object Misc12RegistryMain {
    private const val METHOD = "fix12ResumeProbesNeverReconnectAHealthySession"

    @JvmStatic
    fun main(args: Array<String>) {
        val reps = args.getOrNull(0)?.toIntOrNull() ?: 20
        val stressors = args.getOrNull(1)?.toIntOrNull() ?: 2
        var rc = 0
        val r1 = JUnitCore().run(Request.aClass(Misc12RegistryTest::class.java))
        for (f in r1.failures) println("FAIL ${f.testHeader}: ${f.message}")
        println("MISC12 REGISTRY run=${r1.runCount} failed=${r1.failureCount}")
        if (!r1.wasSuccessful()) rc = 1
        val stop = AtomicBoolean(false)
        val spin = (1..stressors).map { n ->
            Thread {
                var x = 0L
                while (!stop.get()) { x = x * 6364136223846793005L + n; if (x == 42L) println(x) }
            }.apply { isDaemon = true; priority = Thread.NORM_PRIORITY; start() }
        }
        var ok = 0; var bad = 0
        val t0 = System.currentTimeMillis()
        try {
            for (i in 1..reps) {
                val r = JUnitCore().run(Request.method(SessionRegistryTest::class.java, METHOD))
                if (r.wasSuccessful() && r.runCount == 1) ok++ else { bad++; for (f in r.failures) println("FAIL rep $i: ${f.message}") }
            }
        } finally {
            stop.set(true); spin.forEach { it.join(2_000) }
        }
        println("MISC12 FLAKE $METHOD reps=$reps stressors=$stressors passed=$ok failed=$bad time=${System.currentTimeMillis() - t0}ms")
        if (bad > 0) rc = 1
        println(if (rc == 0) "RESULT OK" else "RESULT FAILED")
        exitProcess(rc)
    }
}
