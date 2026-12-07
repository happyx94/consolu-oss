package com.lulabs.consolu.sftptest.it

import com.lulabs.consolu.core.cf.AccessTransportFactory
import com.lulabs.consolu.core.net.ConnectError
import com.lulabs.consolu.core.net.StreamTransport
import com.lulabs.consolu.core.net.TcpTransport
import com.lulabs.consolu.core.net.Timeouts
import com.lulabs.consolu.core.net.TransportFactory
import com.lulabs.consolu.core.sftp.SftpClient
import com.lulabs.consolu.core.sftp.SftpRoot
import com.lulabs.consolu.core.ssh.ConnectSpec
import com.lulabs.consolu.core.ssh.HostKeyDecision
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.core.ssh.SshSession
import com.lulabs.consolu.sftptest.Metrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/*
 * Lane fix10b-core (Consolu 0.2 RC10), RC9-E15 / RC9-E11 / RC9-E16. Test-only, runs ON the bed host via tools/sftp_it.sh
 * (delegated from SftpLiveIT so the suite's class filter picks it up).
 *
 * The bug: FilesHub closes its SftpClient / SftpRoot on Android's MAIN thread; RawChannelImpl.close() called JSch's
 * Channel.disconnect() right there; JSch writes SSH_MSG_CHANNEL_CLOSE to the socket on the calling thread, Android's
 * BlockGuard throws NetworkOnMainThreadException, and JSch's Channel.close() swallows every exception (javap of
 * jsch-2.28.8: catch Exception, never retried). The server never learns the channel closed: each Files visit leaks an
 * sftp child + one of OpenSSH's MaxSessions (default 10) slots, until "open failed" (RC9-E15, RC9-E11).
 *
 * The JVM has no BlockGuard, so [MainGuard] stands in for it: one designated thread ("it-ui-main") plays Android's main
 * thread, and [GuardedTransport] — wrapped around the real transport, exactly where Android's socket sits — throws a
 * RuntimeException (like NetworkOnMainThreadException) for any write or flush made on it, before a byte is sent.
 * Server-side proof: an exec on the SAME connection reads its own parent pid ($PPID = this connection's per-user
 * sshd-session) and counts that process's other children (internal-sftp children = "consolu@internal-sftp", root =
 * "sudo -n …sftp-server", shells = "-bash"). A channel the server saw closed has no child left.
 */
object MainGuard {
    @Volatile private var main: Thread? = null
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "it-ui-main").also { it.isDaemon = true; main = it } }
    /** Writes refused on the main thread since the JVM started (the BlockGuard stand-in fired). */
    val blocked = AtomicInteger()

    fun check() {
        if (Thread.currentThread() === main) {
            blocked.incrementAndGet()
            throw MainThreadNetworkException()
        }
    }

    /** Run [block] on the designated main thread and wait for it (rethrows its exception). */
    fun <T> onMain(block: () -> T): T = try {
        exec.submit(Callable { block() }).get(60, TimeUnit.SECONDS)
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    }
}

/** Stands in for android.os.NetworkOnMainThreadException (a RuntimeException thrown before any byte is written). */
class MainThreadNetworkException : RuntimeException("network write on it-ui-main (stand-in for NetworkOnMainThreadException)")

/** The real transport with Android's main-thread rule on its output (reads are never on main: JSch's own thread). */
class GuardedTransport(private val inner: StreamTransport) : StreamTransport {
    override val input: InputStream get() = inner.input
    override val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) { MainGuard.check(); inner.output.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { MainGuard.check(); inner.output.write(b, off, len) }
        override fun flush() { MainGuard.check(); inner.output.flush() }
        override fun close() = inner.output.close()
    }
    override val description: String get() = inner.description
    override fun setReadTimeoutMs(ms: Int) = inner.setReadTimeoutMs(ms)
    override val peerCloseCode: Int? get() = inner.peerCloseCode
    override val pingStats get() = inner.pingStats
    override val edgeColo: String? get() = inner.edgeColo
    override fun close() = inner.close()
}

object ChannelCloseIT {
    private const val CYCLES = 12
    private const val SHELLS = 3

    fun connectGuarded(route: Route): SshSession {
        val inner: TransportFactory = if (route == Route.DIRECT) TcpTransport.factory("127.0.0.1", 2222) else AccessTransportFactory(CF_HOST, Bed.token)
        return SshSession.connect(
            ConnectSpec(
                host = if (route == Route.DIRECT) "127.0.0.1" else CF_HOST,
                port = if (route == Route.DIRECT) 2222 else 22,
                user = "consolu",
                transport = TransportFactory { t, l -> GuardedTransport(inner.open(t, l)) },
                auth = listOf(Bed.ed25519),
                hostKeyVerifier = { info -> if (info.fingerprint in KNOWN_FP) HostKeyDecision.ACCEPT_ONCE else HostKeyDecision.REJECT },
                timeouts = Timeouts(15_000, 20_000),
                keepaliveIntervalSec = 30,
            )
        )
    }

    /** (this connection's sshd pid, children of it other than the counting shell, how many of those mention sftp). */
    data class Kids(val connPid: Int, val all: Int, val sftp: Int, val names: String)

    private const val COUNT_SCRIPT = "P=\$PPID; S=\$\$; a=0; n=0; names=''; for d in /proc/[0-9]*; do " +
        "pp=\$(awk '/^PPid:/{print \$2}' \"\$d/status\" 2>/dev/null); [ \"\$pp\" = \"\$P\" ] || continue; " +
        "[ \"\${d#/proc/}\" = \"\$S\" ] && continue; c=\$(tr '\\0' ' ' < \"\$d/cmdline\" 2>/dev/null); a=\$((a+1)); " +
        "names=\"\$names|\$(printf '%s' \"\$c\" | cut -c1-40)\"; case \"\$c\" in *sftp*) n=\$((n+1));; esac; done; " +
        "echo \"P=\$P A=\$a N=\$n K=\$names\""

    fun kids(s: SshSession): Kids {
        val out = String(s.exec(COUNT_SCRIPT).stdout).trim()
        val m = Regex("P=(\\d+) A=(\\d+) N=(\\d+) K=(.*)").find(out) ?: throw AssertionError("count script said: $out")
        return Kids(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(), m.groupValues[4])
    }

    /** Poll until no child of this connection is left (or [ms] passed); returns the last count. */
    fun kidsSettle(s: SshSession, ms: Long = 10_000): Kids {
        val deadline = System.currentTimeMillis() + ms
        var k = kids(s)
        while (k.all > 0 && System.currentTimeMillis() < deadline) { Thread.sleep(200); k = kids(s) }
        return k
    }

    private fun closeOnMain(c: AutoCloseable): Long {
        val t = System.nanoTime()
        MainGuard.onMain { c.close() }
        return (System.nanoTime() - t) / 1_000_000
    }

    /**
     * RC9-E15 MUST: on ONE connection under the bed's default MaxSessions 10, 12 SftpClient (subsystem sftp) and 12
     * SftpRoot (sudo -n sftp-server) open/close cycles, every close() from the designated main thread, plus [SHELLS]
     * PTY shells closed the same way (termux's finishIfRunning → ShellChannelTransport.close() also runs on main).
     * Every open must succeed, no write may be attempted on main, and the server must have no child of this connection
     * left (= it received every CHANNEL_CLOSE).
     */
    fun closeFromMainDeliversChannelClose() {
        for (r in Bed.routes) {
            val tag = "it.e15.${r.name.lowercase()}"
            val s = connectGuarded(r)
            try {
                assertEquals(0, s.exec(SftpRoot.PROBE_COMMAND).exitCode)
                val k0 = kids(s)
                assertEquals("children before: ${k0.names}", 0, k0.all)
                val blocked0 = MainGuard.blocked.get()
                var maxCloseMs = 0L
                for (i in 1..CYCLES) {
                    val c = try { SftpClient.start(s.openRaw(RawChannelRequest.Subsystem("sftp"))) } catch (e: Exception) {
                        throw AssertionError("sftp open #$i failed: ${e.message} (children: ${runCatching { kids(s) }.getOrElse { "n/a, exec refused too" }})", e)
                    }
                    assertEquals("/home/consolu", c.home())
                    maxCloseMs = maxOf(maxCloseMs, closeOnMain(c))
                }
                val kS = kidsSettle(s)
                Metrics.num("$tag.sftp_opens_ok", CYCLES)
                Metrics.num("$tag.sftp_children_after", "${kS.all} (sftp ${kS.sftp})")
                for (i in 1..CYCLES) {
                    val root = try { SftpRoot.start(s.openRaw(SftpRoot.request())) } catch (e: Exception) {
                        throw AssertionError("root open #$i failed: ${e.message} (children: ${runCatching { kids(s) }.getOrElse { "n/a, exec refused too" }})", e)
                    }
                    assertTrue(root.isRoot)
                    assertEquals("/root", root.home())
                    maxCloseMs = maxOf(maxCloseMs, closeOnMain(root))
                }
                val kR = kidsSettle(s)
                Metrics.num("$tag.root_opens_ok", CYCLES)
                Metrics.num("$tag.root_children_after", "${kR.all} (sftp ${kR.sftp})")
                for (i in 1..SHELLS) {
                    val sh = s.openShell("xterm-256color", 80, 24, 0, 0)
                    sh.output.write("echo e15-$i\n".toByteArray()); sh.output.flush()
                    maxCloseMs = maxOf(maxCloseMs, closeOnMain(sh))
                }
                val kH = kidsSettle(s)
                val blocked = MainGuard.blocked.get() - blocked0
                Metrics.num("$tag.shells_ok", SHELLS)
                Metrics.num("$tag.shell_children_after", kH.all)
                Metrics.num("$tag.main_thread_writes_blocked", blocked)
                Metrics.num("$tag.close_on_main_ms_max", maxCloseMs)
                Metrics.num("$tag.raw_channels_tracked_after", s.rawChannelCount)
                Metrics.num("$tag.conn_pid", kH.connPid)
                assertEquals("server children left after sftp cycles: ${kS.names}", 0, kS.all)
                assertEquals("server children left after root cycles: ${kR.names}", 0, kR.all)
                assertEquals("server children left after shells: ${kH.names}", 0, kH.all)
                assertEquals("writes attempted on the main thread", 0, blocked)
                assertEquals(0, s.rawChannelCount)
                assertTrue("close() on main took $maxCloseMs ms", maxCloseMs < 500)
            } finally { s.close() }
        }
    }

    /**
     * Control (proves the guard reproduces RC9-E15, so the test above can't pass vacuously): the OLD close path —
     * Channel.disconnect() on the calling thread, which is what SftpItKit's JschRawChannel adapter does — called from
     * the main thread. Expect: the guard refuses the CHANNEL_CLOSE write, the sftp child stays alive on the server, and
     * after 10 leaked channels the server refuses new ones (MaxSessions 10).
     */
    fun oldClosePathLeaksOnMain() {
        val s = connectGuarded(Route.DIRECT)
        var connPid = -1
        try {
            val blocked0 = MainGuard.blocked.get()
            for (i in 1..3) {
                val c = SftpClient.start(JschRawChannel.open(s, RawChannelRequest.Subsystem("sftp")))
                assertEquals("/home/consolu", c.home())
                closeOnMain(c)
            }
            Thread.sleep(2000)
            val k = kids(s)
            connPid = k.connPid
            val blocked = MainGuard.blocked.get() - blocked0
            Metrics.num("it.e15.control.main_thread_writes_blocked", blocked)
            Metrics.num("it.e15.control.leaked_sftp_children_after_3", "${k.all} (sftp ${k.sftp})")
            assertTrue("the guard never fired: $blocked", blocked >= 3)
            assertEquals("old path should leak one server child per close: ${k.names}", 3, k.sftp)
            var failedAt = -1
            var failure = ""
            for (i in 4..CYCLES) {
                try {
                    val c = SftpClient.start(JschRawChannel.open(s, RawChannelRequest.Subsystem("sftp")))
                    closeOnMain(c)
                } catch (e: Exception) { failedAt = i; failure = "${e.javaClass.simpleName}: ${e.message}"; break }
            }
            Metrics.num("it.e15.control.open_failed_at_cycle", failedAt)
            Metrics.num("it.e15.control.open_failure", failure)
            assertTrue("old path should exhaust MaxSessions 10 before cycle $CYCLES", failedAt in 9..11)
        } finally { s.close() }
        assertGone(connPid, "it.e15.control")
    }

    /**
     * RC9-E16: when the server refuses a channel (here: MaxSessions exhausted by 10 leaked channels), SshSession.openRaw
     * fails with code channel_refused and a plain message, not "refused to open a sftp channel" (which FilesHub showed
     * as "no SFTP on this server").
     */
    fun refusedChannelPlainMessage() {
        val s = connectGuarded(Route.DIRECT)
        var connPid = -1
        try {
            connPid = kids(s).connPid
            // Leak slots on purpose the old way (adapter close on main: nothing reaches the server) until one is refused.
            var leaked = 0
            var leakStop = ""
            while (leaked < CYCLES) {
                try {
                    val c = SftpClient.start(JschRawChannel.open(s, RawChannelRequest.Subsystem("sftp")))
                    closeOnMain(c)
                    leaked++
                } catch (e: Exception) { leakStop = "${e.javaClass.simpleName}: ${e.message}"; break }
            }
            Metrics.num("it.e16.leak_stop", leakStop)
            // Now the app's own open path must say why, plainly.
            var err: ConnectError? = null
            try { s.openRaw(RawChannelRequest.Subsystem("sftp")).close() } catch (e: ConnectError) { err = e }
            assertNotNull("server never refused a channel after $leaked leaked (leak loop stopped by: $leakStop)", err)
            Metrics.num("it.e16.leaked_before_refusal", leaked)
            // diag-e16: the leak loop must end at the server's refusal of a channel OPEN (sshd "no more sessions" at the bed's
            // default MaxSessions 10), not at anything else — before the adapter fix a "Read end dead" race inside JSch freed a
            // slot instead (lanes/diag-e16.md), and the test then failed far from its cause.
            assertTrue("leak loop should stop at the server's open refusal, stopped by: $leakStop", leakStop.contains("channel is not opened"))
            assertEquals("leaked channels before the refusal (MaxSessions 10)", 10, leaked)
            Metrics.num("it.e16.refused_code", err!!.code)
            Metrics.num("it.e16.refused_reason", (err as? com.lulabs.consolu.core.ssh.SshError.ChannelRefused)?.reason ?: -1)
            Metrics.num("it.e16.refused_message", err.message ?: "")
            assertEquals("channel_refused", err.code)
            assertTrue(err.message!!, err.message!!.contains("won't open more channels"))
        } finally { s.close() }
        assertGone(connPid, "it.e16")
    }

    /** After s.close() the server's per-connection process (and the leaked children with it) must be gone. */
    private fun assertGone(connPid: Int, tag: String) {
        if (connPid <= 0) return
        val probe = connect(Route.DIRECT)
        try {
            val deadline = System.currentTimeMillis() + 10_000
            var left: String
            do {
                left = String(probe.exec("if [ -d /proc/$connPid ]; then echo alive; else echo gone; fi").stdout).trim()
                if (left == "gone") break
                Thread.sleep(200)
            } while (System.currentTimeMillis() < deadline)
            Metrics.num("$tag.conn_process_after_close", left)
            assertEquals("connection process $connPid still alive after close", "gone", left)
        } finally { probe.close() }
    }
}
