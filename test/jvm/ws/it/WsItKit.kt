package com.lulabs.consolu.wstest.it

import com.lulabs.consolu.core.net.TcpTransport
import com.lulabs.consolu.core.net.Timeouts
import com.lulabs.consolu.core.ssh.AuthMethod
import com.lulabs.consolu.core.ssh.ConnectSpec
import com.lulabs.consolu.core.ssh.ExecResult
import com.lulabs.consolu.core.ssh.HopTransport
import com.lulabs.consolu.core.ssh.HostKeyDecision
import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.core.ssh.SshSession
import com.lulabs.consolu.core.ws.LogLineSplitter
import com.lulabs.consolu.core.ws.WsCommand
import com.lulabs.consolu.core.ws.WsQuote
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Pinned public fingerprints of the bed, from the environment (no defaults; see tools/testbed_image/README.md):
 * CONSOLU_IT_BED_FPS / CONSOLU_IT_HOP_FPS = `<key type>=SHA256:…` pairs, CONSOLU_IT_CLIENT_FPS = `<key file>=SHA256:…`,
 * comma-separated. A missing variable fails the test that needs it.
 */
private fun itPins(name: String): Map<String, String> {
    val v = System.getenv(name)?.trim().orEmpty()
    if (v.isEmpty()) throw IllegalStateException("$name is not set (see tools/testbed_image/README.md)")
    return v.split(',').map { it.trim() }.filter { it.isNotEmpty() }.associate {
        val i = it.indexOf('='); require(i > 0) { "$name: expected <name>=SHA256:… pairs" }
        it.substring(0, i).trim() to it.substring(i + 1).trim()
    }
}

/*
 * Lane ws-core05 live IT kit (test-only, never shipped). Runs ON the bed host (tools/ws_it.sh) against the throwaway test bed
 * (the design notes: consolu@127.0.0.1:2222, the hop users hopper / hopfish / hopzsh behind it). Test credentials are read
 * by PATH at run time from the bed host's ~/consolu-testbed/secrets/ and never printed, logged or copied. Host keys pinned.
 */

val KNOWN_FP: Set<String> by lazy { itPins("CONSOLU_IT_BED_FPS").values.toSet() }
val HOP_FP: Set<String> by lazy { itPins("CONSOLU_IT_HOP_FPS").values.toSet() }

object Bed {
    val secrets = File(System.getProperty("ws.it.secrets") ?: (System.getProperty("user.home") + "/consolu-testbed/secrets"))
    val out = File(System.getProperty("ws.it.out") ?: "build-ws-it")
    /** testbed05's fixtures. */
    const val F = "/home/consolu/ws-fixtures"
    const val G = "$F/git"
    val runId: String = (System.getProperty("ws.it.run") ?: "").ifBlank { "local" + System.currentTimeMillis() }
        .replace(Regex("[^A-Za-z0-9-]"), "-").takeLast(40)
}

fun connectBed(): SshSession = SshSession.connect(
    ConnectSpec(
        host = "127.0.0.1", port = 2222, user = "consolu",
        transport = TcpTransport.factory("127.0.0.1", 2222),
        auth = listOf(AuthMethod.PublicKey(File(Bed.secrets, "id_ed25519").readBytes(), label = "id_ed25519")),
        hostKeyVerifier = { info -> if (info.fingerprint in KNOWN_FP) HostKeyDecision.ACCEPT_ONCE else HostKeyDecision.REJECT },
        timeouts = Timeouts(15_000, 20_000),
        keepaliveIntervalSec = 30,
    )
)

/** [user] on the hop container through [via] (direct-tcpip, like a jump chain's second hop); null without the hop key. */
fun connectHop(via: SshSession, user: String): SshSession? {
    val key = File(Bed.secrets, "id_ed25519_hop")
    if (!key.canRead()) return null
    return SshSession.connect(
        ConnectSpec(
            host = "consolu-testbed-hop", port = 22, user = user,
            transport = HopTransport.factory(via, "consolu-testbed-hop", 22, "bed hop"),
            auth = listOf(AuthMethod.PublicKey(key.readBytes(), label = "id_ed25519_hop")),
            hostKeyVerifier = { info -> if (info.fingerprint in HOP_FP) HostKeyDecision.ACCEPT_ONCE else HostKeyDecision.REJECT },
            timeouts = Timeouts(15_000, 20_000),
            keepaliveIntervalSec = 30,
        )
    )
}

/** Runs a builder's command exactly as the UI does: its own timeout and output cap (0 = none → 30 s / 4 MiB here). */
fun SshSession.run(c: WsCommand): ExecResult =
    exec(c.command, if (c.timeoutMs > 0) c.timeoutMs + 5_000 else 30_000, if (c.maxOutputBytes > 0) c.maxOutputBytes else 4 shl 20)

/** A test-side helper command (not a builder): `sh -c '<script>'`, stdout trimmed, stderr shown on failure. */
fun SshSession.sh(script: String, timeoutMs: Long = 30_000): String {
    val r = exec(WsQuote.wrap(script), timeoutMs)
    if (r.exitCode != 0) throw AssertionError("exit ${r.exitCode}: ${String(r.stderr, Charsets.UTF_8).take(400)}")
    return String(r.stdout, Charsets.UTF_8).trimEnd('\n')
}

/** Saves one capture like test/jvm/ws/capture/WsCapture.kt: <case>.out / .err / .rc (absent = killed / timed out) / .cmd. */
fun save(variant: String, case: String, c: WsCommand, r: ExecResult?, stdout: ByteArray? = null) {
    val d = File(Bed.out, "fixtures/$variant"); d.mkdirs()
    File(d, "$case.cmd").writeText(c.command + "\n")
    File(d, "$case.out").writeBytes(stdout ?: r?.stdout ?: ByteArray(0))
    File(d, "$case.err").writeBytes(r?.stderr ?: ByteArray(0))
    val rc = File(d, "$case.rc")
    if (r?.exitCode != null && !r.timedOut) rc.writeText("${r.exitCode}\n") else rc.delete()
}

/** A follow on a raw exec channel, as the UI's Logs tab runs it: lines through LogLineSplitter, closed by us. */
class Follow(val raw: RawChannel) {
    val lines: MutableList<String> = Collections.synchronizedList(ArrayList())
    val bytes = java.io.ByteArrayOutputStream()
    private val ended = CountDownLatch(1)
    @Volatile var exit: Int? = null
    private val reader = Thread {
        val sp = LogLineSplitter()
        val buf = ByteArray(8192)
        try {
            while (true) {
                val n = raw.input.read(buf)
                if (n < 0) break
                synchronized(bytes) { bytes.write(buf, 0, n) }
                sp.feed(buf, 0, n) { lines.add(it) }
            }
        } catch (_: Exception) {
        }
        sp.flush { lines.add(it) }
    }.apply { isDaemon = true; start() }

    init { raw.setOnClosed { e -> exit = e.exitStatus; ended.countDown() } }

    /** Waits until [n] lines arrived or [ms] passed; returns the line count. */
    fun waitLines(n: Int, ms: Long): Int {
        val end = System.currentTimeMillis() + ms
        while (lines.size < n && System.currentTimeMillis() < end && !endedNow()) Thread.sleep(20)
        return lines.size
    }

    fun endedNow() = ended.count == 0L
    fun waitEnd(ms: Long): Boolean = ended.await(ms, TimeUnit.MILLISECONDS).also { if (it) reader.join(2_000) }
    fun close() { raw.close(); reader.join(3_000) }
    fun out(): ByteArray = synchronized(bytes) { bytes.toByteArray() }

    companion object {
        fun open(s: SshSession, c: WsCommand): Follow = Follow(s.openRaw(RawChannelRequest.Exec(c.command), 15_000))
    }
}

/** pids of processes whose command line contains [marker] (busybox / procps `ps -o pid,args`). */
fun SshSession.pids(marker: String): List<String> {
    val r = exec("ps -o pid,args", 15_000)
    return String(r.stdout, Charsets.UTF_8).lines().filter { it.contains(marker) }.mapNotNull { it.trim().split(Regex("\\s+")).firstOrNull() }
}
