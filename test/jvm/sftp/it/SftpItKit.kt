package com.lulabs.consolu.sftptest.it

import com.lulabs.consolu.core.cf.AccessCredential
import com.lulabs.consolu.core.cf.AccessTransportFactory
import com.lulabs.consolu.core.cf.MiniJson
import com.lulabs.consolu.core.net.StreamTransport
import com.lulabs.consolu.core.net.TcpTransport
import com.lulabs.consolu.core.net.Timeouts
import com.lulabs.consolu.core.ssh.AuthMethod
import com.lulabs.consolu.core.ssh.BytePipe
import com.lulabs.consolu.core.ssh.ConnectSpec
import com.lulabs.consolu.core.ssh.HostKeyDecision
import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.RawChannelEnd
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.core.ssh.SshSession
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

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
 * Lane sftp-core IT kit (test-only, never shipped). Runs ON the bed host (tools/sftp_it.sh). Test credentials are read by PATH from
 * the secrets dir at run time and never printed, logged or copied. Reflection into SshSession (field `js`, `transport`) is
 * test-only: the JSch adapter stands in for SshSession.openRaw until lane conn-fix posts "RAW API LANDED", and the
 * transport close simulates a network drop.
 */

val CF_HOST: String = System.getenv("CONSOLU_IT_CF_HOST") ?: "ssh-test.example.com"
val KNOWN_FP: Set<String> by lazy { itPins("CONSOLU_IT_BED_FPS").values.toSet() }
const val BASE = "/home/consolu/samples/0.2"
const val BIG = "$BASE/100mb.bin"
const val BIG_SHA = "8e4e498d92c74ac3d9c079161eae560236b43dc9bc812e8a214ae5c1196e4983"
const val BIG_SIZE = 104_857_600L
const val MINE = "$BASE/tmp-sftp-core"          // everything this IT writes in the home dir (removed at the end)
const val MINE_ROOT = "/tmp/consolu-0.2-sftp-core-root" // root-owned scratch (removed at the end)

enum class Route { DIRECT, ACCESS }

object Bed {
    val secrets = File(System.getProperty("sftp.it.secrets") ?: (System.getProperty("user.home") + "/consolu-testbed/secrets"))
    private fun bytes(name: String): ByteArray = File(secrets, name).readBytes()
    val ed25519 get() = AuthMethod.PublicKey(bytes("id_ed25519"), label = "id_ed25519")
    val password: ByteArray get() = String(bytes("consolupw.pass"), Charsets.UTF_8).trimEnd('\r', '\n').toByteArray(Charsets.UTF_8)
    val token: AccessCredential.ServiceToken
        get() {
            val m = MiniJson.parse(String(bytes("cf_service_token.json"), Charsets.UTF_8)) as Map<*, *>
            return AccessCredential.ServiceToken(m["client_id"] as String, m["client_secret"] as String)
        }
    /** "openraw" = SshSession.openRaw (lane conn-fix); "jsch" = the test adapter below. */
    val rawMode: String = System.getProperty("sftp.it.raw") ?: "jsch"
    val routes: List<Route> = (System.getProperty("sftp.it.routes") ?: "DIRECT,ACCESS").split(',').filter { it.isNotBlank() }.map { Route.valueOf(it.trim()) }
}

fun connect(route: Route, user: String = "consolu", auth: List<AuthMethod>? = null): SshSession =
    SshSession.connect(
        ConnectSpec(
            host = if (route == Route.DIRECT) "127.0.0.1" else CF_HOST,
            port = if (route == Route.DIRECT) 2222 else 22,
            user = user,
            transport = if (route == Route.DIRECT) TcpTransport.factory("127.0.0.1", 2222) else AccessTransportFactory(CF_HOST, Bed.token),
            auth = auth ?: listOf(Bed.ed25519),
            hostKeyVerifier = { info -> if (info.fingerprint in KNOWN_FP) HostKeyDecision.ACCEPT_ONCE else HostKeyDecision.REJECT },
            timeouts = Timeouts(15_000, 20_000),
            keepaliveIntervalSec = 30,
        )
    )

fun SshSession.jsch(): com.jcraft.jsch.Session =
    SshSession::class.java.getDeclaredField("js").let { it.isAccessible = true; it.get(this) as com.jcraft.jsch.Session }

/** Simulated network drop: close the byte transport under the SSH connection (no SSH disconnect message). */
fun SshSession.killTransport() {
    val t = SshSession::class.java.getDeclaredField("transport").let { it.isAccessible = true; it.get(this) as StreamTransport }
    t.close()
}

fun SshSession.raw(req: RawChannelRequest): RawChannel = if (Bed.rawMode == "openraw") openRaw(req) else JschRawChannel.open(this, req)

/** Test-only RawChannel over a JSch channel (what SshSession.openRaw does in the app, minus its tuning and pipes). */
class JschRawChannel private constructor(private val js: com.jcraft.jsch.Session, private val ch: com.jcraft.jsch.Channel,
                                         override val input: InputStream, override val stderr: InputStream) : RawChannel {
    override val output: OutputStream = ch.outputStream
    private val listener = AtomicReference<((RawChannelEnd) -> Unit)?>(null)
    private val fired = AtomicBoolean(false)
    private val userClosed = AtomicBoolean(false)
    @Volatile private var end: RawChannelEnd? = null

    private val watcher = Thread({
        while (!ch.isClosed && js.isConnected) try { Thread.sleep(25) } catch (_: InterruptedException) { break }
        val e = RawChannelEnd(exitStatus, null, connectionLost = !js.isConnected && !userClosed.get())
        end = e
        if (fired.compareAndSet(false, true)) listener.get()?.invoke(e)
    }, "it-raw-watch").apply { isDaemon = true }

    override val exitStatus: Int? get() = ch.exitStatus.takeIf { it >= 0 }
    override val isOpen: Boolean get() = !ch.isClosed && js.isConnected

    override fun setOnClosed(listener: ((RawChannelEnd) -> Unit)?) {
        this.listener.set(listener)
        val e = end
        if (e != null && listener != null && fired.compareAndSet(false, true)) listener(e)
    }

    override fun close() { userClosed.set(true); try { ch.disconnect() } catch (_: Exception) { } }

    companion object {
        fun open(s: SshSession, req: RawChannelRequest): JschRawChannel {
            val js = s.jsch()
            val ch: com.jcraft.jsch.Channel
            var err: InputStream = ByteArrayInputStream(ByteArray(0))
            when (req) {
                is RawChannelRequest.Subsystem -> {
                    val sub: com.jcraft.jsch.ChannelSubsystem = js.openChannel("subsystem") as com.jcraft.jsch.ChannelSubsystem
                    sub.setSubsystem(req.name); sub.setWantReply(true)
                    ch = sub
                }
                is RawChannelRequest.Exec -> {
                    val x: com.jcraft.jsch.ChannelExec = js.openChannel("exec") as com.jcraft.jsch.ChannelExec
                    x.setCommand(req.command)
                    ch = x // stderr: a BytePipe below (not x.extInputStream, the same PipedInputStream trap)
                }
                // 0.4 (net04): the SFTP ITs never open forwarded connections; the real path is SshSession.openRaw.
                is RawChannelRequest.DirectTcpip -> throw UnsupportedOperationException("direct-tcpip is not used by the SFTP ITs")
            }
            ch.setLocalWindowSizeMax(2 shl 20); ch.setLocalPacketSize(32 * 1024)
            // diag-e16 (0.4, Nov 13 2026): NOT ch.inputStream. JSch's getInputStream() is a java.io.PipedInputStream, whose
            // receive() throws "Read end dead" once the last thread that read it has exited. SftpClient.start reads VERSION on
            // its short-lived "sftp-handshake" thread, then its "sftp-reader" takes over: a reply landing in that gap made
            // JSch's Session.run (CHANNEL_DATA case) call channel.disconnect() → CHANNEL_CLOSE → the server freed the slot
            // (measured: lanes/diag-e16.md). The app's openRaw uses BytePipe (no thread-liveness check); so does the adapter now.
            // The adapter's point — the OLD close path, ch.disconnect() on the calling thread — is unchanged.
            val pipe = BytePipe(initial = 64 * 1024, max = 4 shl 20) { }
            ch.setOutputStream(pipe.sink, false)
            if (ch is com.jcraft.jsch.ChannelExec) {
                val errPipe = BytePipe(initial = 4 * 1024, max = 256 * 1024, dropWhenFull = true) { }
                ch.setExtOutputStream(errPipe.sink, false)
                err = errPipe.source
            }
            ch.connect(15_000)
            return JschRawChannel(js, ch, pipe.source, err).also { it.watcher.start() }
        }
    }
}
