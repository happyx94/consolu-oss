package com.lulabs.consolu.fwdit

import com.lulabs.consolu.core.fwd.ChannelOpener
import com.lulabs.consolu.core.fwd.ForwardErrors
import com.lulabs.consolu.core.fwd.ForwardState
import com.lulabs.consolu.core.fwd.Forwarder
import com.lulabs.consolu.core.keys.KeyImportResult
import com.lulabs.consolu.core.keys.KeyMaterial
import com.lulabs.consolu.core.keys.SshKeys
import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.Json
import com.lulabs.consolu.core.model.JsonObj
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.core.sftp.SftpPaths
import com.lulabs.consolu.core.sftp.SftpRoot
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.data.CfIdentityStore
import com.lulabs.consolu.data.HostStore
import com.lulabs.consolu.data.KnownHostsStore
import com.lulabs.consolu.data.Notifier
import com.lulabs.consolu.data.Sealed
import com.lulabs.consolu.data.SettingsStore
import com.lulabs.consolu.data.SshKeyStore
import com.lulabs.consolu.data.Vault
import com.lulabs.consolu.data.VaultCipher
import com.lulabs.consolu.fwdtest.T
import com.lulabs.consolu.fwdtest.LO4
import com.lulabs.consolu.fwdtest.connectLoopback
import com.lulabs.consolu.fwdtest.bytesOf
import com.lulabs.consolu.fwdtest.expect
import com.lulabs.consolu.fwdtest.expectEq
import com.lulabs.consolu.fwdtest.readFully
import com.lulabs.consolu.fwdtest.readToEnd
import com.lulabs.consolu.fwdtest.threadsNamed
import com.lulabs.consolu.fwdtest.waitFor
import com.lulabs.consolu.service.AccessSecret
import com.lulabs.consolu.service.CancelCheck
import com.lulabs.consolu.service.Cancellable
import com.lulabs.consolu.service.ConnectCallbacks
import com.lulabs.consolu.service.ConnectFailure
import com.lulabs.consolu.service.ConnectRequest
import com.lulabs.consolu.service.FailureCause
import com.lulabs.consolu.service.ForwardManager
import com.lulabs.consolu.service.HopInfo
import com.lulabs.consolu.service.HostKeyVerdict
import com.lulabs.consolu.service.KiPrompt
import com.lulabs.consolu.service.NetSshConnector
import com.lulabs.consolu.service.Prompt
import com.lulabs.consolu.service.PromptHandler
import com.lulabs.consolu.service.Scheduler
import com.lulabs.consolu.service.ServerInfoKeys
import com.lulabs.consolu.service.SessionRegistry
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.service.SshConnection
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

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
 * Lu Labs (Consolu 0.4, lane net04): jump hosts (P-5) + port forwarding (P-3/P-4) against the test bed:
 * bed sshd 127.0.0.1:2222 (user consolu, bed key) / Access ssh-test.example.com; hop `consolu-testbed-hop` (hopper /
 * hoppw / hopfish / hopzsh, hop key or password) and echo `consolu-testbed-echo` (7777 echo, 8080 HTTP) on the bed's Docker
 * network, reached only through the bed. Credentials are read at run time from the bed host's ~/consolu-testbed/secrets/ and never printed.
 * Run: tools/fwd_it.sh (bed host only).
 */

object Bed {
    val secrets = File(System.getenv("CONSOLU_TESTBED_SECRETS") ?: (System.getProperty("user.home") + "/consolu-testbed/secrets"))
    val CF_HOST: String = System.getenv("CONSOLU_IT_CF_HOST") ?: "ssh-test.example.com"
    const val HOP = "consolu-testbed-hop"
    const val ECHO = "consolu-testbed-echo"
    const val HTTP_BODY = "hello from consolu-testbed-echo\n"

    /** Bed host keys and hop host keys, from CONSOLU_IT_BED_FPS / CONSOLU_IT_HOP_FPS. */
    val BED_FPS: Set<String> by lazy { itPins("CONSOLU_IT_BED_FPS").values.toSet() }
    val HOP_FPS: Set<String> by lazy { itPins("CONSOLU_IT_HOP_FPS").values.toSet() }

    fun key(file: String): KeyMaterial {
        val raw = File(secrets, file).readBytes()
        try {
            val r = SshKeys.import(raw)
            if (r !is KeyImportResult.Ok) throw AssertionError("test key $file did not import: ${r.javaClass.simpleName}")
            return r.material
        } finally {
            raw.fill(0)
        }
    }

    fun secretChars(file: String): CharArray {
        val raw = File(secrets, file).readBytes()
        try {
            var n = raw.size
            while (n > 0 && (raw[n - 1] == '\n'.code.toByte() || raw[n - 1] == '\r'.code.toByte())) n--
            return String(raw, 0, n, Charsets.UTF_8).toCharArray()
        } finally {
            raw.fill(0)
        }
    }

    fun token(): Pair<CharArray, CharArray> {
        val o = JsonObj(Json.parseObject(File(secrets, "cf_service_token.json").readText()))
        return o.str("client_id").toCharArray() to o.str("client_secret").toCharArray()
    }

    fun bed(port: Int = 2222, auth: HostAuth = HostAuth.Key("bedkey"), id: String = "bed") =
        Host(id = id, name = "bed", hostname = "127.0.0.1", port = port, username = "consolu", auth = auth, tmuxAutoAttach = false)

    fun bedAccess(auth: HostAuth = HostAuth.Key("bedkey")) = Host(
        id = "bedcf", name = "bed (Access)", hostname = CF_HOST, port = 22, username = "consolu", auth = auth, tmuxAutoAttach = false,
        route = Route.CloudflareAccess(CF_HOST, AccessAuth.ServiceToken("it-token")),
    )

    fun onHop(user: String, via: List<String>, auth: HostAuth = HostAuth.Key("hopkey"), id: String = "hop-$user") = Host(
        id = id, name = user, hostname = HOP, port = 22, username = user, auth = auth, tmuxAutoAttach = false, route = Route.Jump(via),
    )
}

/** Scripted answers for one leg; records events (never secret values). */
class LegCb(
    private val key: KeyMaterial?,
    private val pw: CharArray?,
    private val fps: Set<String>,
    private val token: Pair<CharArray, CharArray>? = null,
    private val hopCb: (HopInfo) -> ConnectCallbacks? = { null },
) : ConnectCallbacks {
    val events = CopyOnWriteArrayList<String>()
    val hops = CopyOnWriteArrayList<HopInfo>()
    @Volatile var fingerprint: String? = null

    override fun verifyHostKey(keyType: String, publicKeyBlob: ByteArray): HostKeyVerdict {
        val fp = KnownHostsStore.fingerprintOf(publicKeyBlob)
        fingerprint = fp
        events += "hostkey"
        return if (fp in fps) HostKeyVerdict.ACCEPT else HostKeyVerdict.REJECT
    }

    override fun <R> withPrivateKey(keyId: String, use: (ByteArray) -> R): R {
        events += "key"
        val b = (key ?: throw ConnectFailure(FailureCause.KEY_UNUSABLE, "no key")).privateOpenSsh.copyOf()
        try {
            return use(b)
        } finally {
            b.fill(0)
        }
    }

    override fun password(prompt: String, retry: Boolean): CharArray? {
        events += "password(retry=$retry)"
        return if (retry) null else pw?.copyOf()
    }

    override fun keyboardInteractive(name: String, instruction: String, prompts: List<KiPrompt>): List<CharArray>? {
        events += "ki(${prompts.size})"
        val p = pw ?: return null
        return if (prompts.size == 1 && !prompts[0].echo && !events.contains("ki-answered")) {
            events += "ki-answered"; listOf(p.copyOf())
        } else null
    }

    override fun accessCredential(accessHostname: String, rejected: Boolean): AccessSecret? {
        events += "access(rejected=$rejected)"
        val t = token ?: return null
        return if (rejected) null else AccessSecret.ServiceToken(t.first.copyOf(), t.second.copyOf())
    }

    override fun forHop(hop: HopInfo): ConnectCallbacks? {
        hops += hop
        return hopCb(hop)
    }
}

/** A loopback TCP relay to the bed sshd: [cut] drops every relayed connection the way a lost network would (RST). */
class Relay(private val upHost: String = "127.0.0.1", private val upPort: Int = 2222) : Closeable {
    private val server = ServerSocket(0, 50, LO4)
    val port: Int get() = server.localPort
    private val socks = CopyOnWriteArrayList<Socket>()
    @Volatile var accepted = 0
        private set

    init {
        thread(isDaemon = true, name = "it-relay-accept") {
            while (!server.isClosed) {
                val a = try { server.accept() } catch (_: IOException) { break }
                val b = try { Socket(upHost, upPort) } catch (_: IOException) { a.close(); continue }
                accepted++
                socks += a; socks += b
                pump(a, b); pump(b, a)
            }
        }
    }

    private fun pump(from: Socket, to: Socket) = thread(isDaemon = true, name = "it-relay-pump") {
        val buf = ByteArray(32 * 1024)
        try {
            val i = from.getInputStream(); val o = to.getOutputStream()
            while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n) }
        } catch (_: IOException) {
        }
        try { from.close() } catch (_: IOException) { }
        try { to.close() } catch (_: IOException) { }
    }

    fun cut(): Int {
        val n = socks.size / 2
        for (s in socks) try { s.setSoLinger(true, 0); s.close() } catch (_: IOException) { }
        socks.clear()
        return n
    }

    override fun close() { try { server.close() } catch (_: IOException) { }; cut() }
}

private val noCancel = CancelCheck { false }
private val opened = CopyOnWriteArrayList<SshConnection>()

private fun connect(target: Host, cb: ConnectCallbacks, vararg hops: Host): SshConnection {
    val all = hops.associateBy { it.id }
    val c = NetSshConnector.connect(ConnectRequest(target, KnownHost.idFor(target), keepAliveSec = 0, hopLookup = { all[it] }), cb, noCancel)
    opened += c
    return c
}

private fun failure(block: () -> Unit): ConnectFailure {
    try {
        block()
    } catch (e: ConnectFailure) {
        return e
    }
    throw AssertionError("expected a ConnectFailure")
}

private fun run(c: SshConnection, cmd: String): String {
    val r = c.exec(cmd, 15_000)
    expect(r.exitCode == 0) { "`$cmd` exit ${r.exitCode}: ${String(r.stderr).take(200)}" }
    return String(r.stdout, Charsets.UTF_8).trim()
}

private fun ms(t0: Long) = (System.nanoTime() - t0) / 1_000_000

private fun freePort(): Int = ServerSocket().use { it.bind(InetSocketAddress(LO4, 0)); it.localPort }

private fun portFree(p: Int): Boolean = try {
    ServerSocket().use { it.bind(InetSocketAddress(LO4, p)) }; true
} catch (_: IOException) { false }

private fun opener(c: SshConnection) = ChannelOpener { h, p, o -> c.openRaw(RawChannelRequest.DirectTcpip(h, p, "127.0.0.1", o)) }

/** Sends [data] to the echo service through 127.0.0.1:[port] (writer thread), reads until the server closes. */
private fun echoRound(port: Int, data: ByteArray): ByteArray = connectLoopback(port, 10_000).use { s ->
    s.soTimeout = 30_000
    val w = thread(isDaemon = true, name = "it-echo-writer") {
        try { s.getOutputStream().write(data); s.getOutputStream().flush(); s.shutdownOutput() } catch (_: IOException) { }
    }
    val back = s.getInputStream().readToEnd()
    w.join(5_000)
    back
}

private fun httpGet(port: Int, socks: Pair<String, Int>? = null): String = connectLoopback(port, 10_000).use { s ->
    s.soTimeout = 20_000
    if (socks != null) {
        val rep = socksConnect(s, socks.first, socks.second)
        expectEq(0, rep, "SOCKS reply for ${socks.first}:${socks.second}")
    }
    s.getOutputStream().write("GET / HTTP/1.0\r\nHost: echo\r\n\r\n".toByteArray())
    s.getOutputStream().flush()
    String(s.getInputStream().readToEnd(), Charsets.UTF_8)
}

/** SOCKS5 no-auth + CONNECT by domain name; returns the reply code (the bound address is read and discarded). */
private fun socksConnect(s: Socket, host: String, port: Int): Int {
    val o = s.getOutputStream(); val i = s.getInputStream()
    o.write(byteArrayOf(5, 1, 0)); o.flush()
    val m = i.readFully(2)
    expect(m[0].toInt() == 5 && m[1].toInt() == 0) { "method reply ${m.toList()}" }
    val name = host.toByteArray(Charsets.US_ASCII)
    o.write(byteArrayOf(5, 1, 0, 3, name.size.toByte()) + name + byteArrayOf((port shr 8).toByte(), port.toByte())); o.flush()
    val head = i.readFully(4)
    expectEq(5, head[0].toInt(), "reply version")
    when (head[3].toInt()) {
        1 -> i.readFully(4 + 2)
        4 -> i.readFully(16 + 2)
        3 -> i.readFully((i.read() and 0xff) + 2)
    }
    return head[1].toInt() and 0xff
}

private fun httpOk(resp: String, what: String) {
    expect(resp.startsWith("HTTP/1.") && resp.substringBefore("\r\n").contains("200")) { "$what status: ${resp.take(80)}" }
    expect(resp.endsWith(Bed.HTTP_BODY)) { "$what body: ${resp.takeLast(60)}" }
}

private class ItCipher : VaultCipher {
    override val keyAlias = "fwd_it_plain"
    override fun seal(plain: ByteArray, aad: ByteArray) = Sealed(ByteArray(12), plain.copyOf())
    override fun open(sealed: Sealed, aad: ByteArray) = sealed.ciphertext.copyOf()
    override fun destroyKey() {}
}

/** A live SessionRegistry (NetSshConnector, real stores in a temp dir, a real scheduler) + ForwardManager, like the app's. */
private class LiveWorld : Closeable {
    val dir: File = Files.createTempDirectory("consolu-fwd-it").toFile()
    private val direct = Notifier { it.run() }
    private val clock = { System.currentTimeMillis() }
    val vault = Vault(File(dir, "vault.json"), ItCipher(), direct, clock)
    val hosts = HostStore(File(dir, "hosts.json"), direct, clock)
    val keys = SshKeyStore(File(dir, "keys.json"), direct, vault)
    val known = KnownHostsStore(File(dir, "known_hosts.json"), direct, clock)
    val settings = SettingsStore(File(dir, "settings.json"), direct)
    val cf = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
    val pool = Executors.newCachedThreadPool()
    private val ses = Executors.newSingleThreadScheduledExecutor()
    private val sched = object : Scheduler {
        override fun schedule(delayMs: Long, r: Runnable): Cancellable {
            val f = ses.schedule(r, delayMs, TimeUnit.MILLISECONDS)
            return Cancellable { f.cancel(false) }
        }
    }
    val reg = SessionRegistry({ NetSshConnector }, hosts, keys, known, settings, cf, vault, direct, pool, sched, clock, promptTimeoutMs = 15_000)
    val log = CopyOnWriteArrayList<String>()
    val fm = ForwardManager(reg, hostById = { hosts.get(it) }, worker = pool, notifier = direct, log = { log += it })
    val prompts = CopyOnWriteArrayList<String>()

    init {
        reg.addListener(fm)
        reg.promptHandler = PromptHandler { p ->
            if (p is Prompt.HostKey) {
                val pin = if (p.knownHostId.contains(Bed.HOP)) Bed.HOP_FPS else Bed.BED_FPS
                prompts += "hostkey hop=${p.hop?.index ?: 0} id=${p.knownHostId} pinned=${p.fingerprint in pin}"
                if (p.fingerprint in pin) p.accept() else p.cancel()
            } else {
                prompts += p.javaClass.simpleName + " hop=${p.hop?.index ?: 0}"
                p.cancel()
            }
        }
    }

    fun addKey(file: String): String {
        val m = Bed.key(file)
        try { return keys.add(m, name = file, origin = "import", hadPassphrase = false).id } finally { m.wipe() }
    }

    fun state(sid: String) = reg.session(sid)?.state

    fun exec(sid: String, cmd: String): String {
        val q = LinkedBlockingQueue<Any>()
        reg.exec(sid, cmd, 15_000, null) { out, f -> q.add(out ?: f ?: "null") }
        val r = q.poll(20, TimeUnit.SECONDS) ?: throw AssertionError("exec `$cmd`: no answer")
        if (r !is com.lulabs.consolu.service.ExecOutput) throw AssertionError("exec `$cmd`: $r")
        return String(r.stdout, Charsets.UTF_8).trim()
    }

    override fun close() {
        try { reg.closeAll() } catch (_: Exception) { }
        pool.shutdownNow(); ses.shutdownNow()
        dir.deleteRecursively()
    }
}

fun main(args: Array<String>) {
    T.filter = args.getOrNull(0) ?: "-"
    val t0 = System.currentTimeMillis()
    val bedKey = Bed.key("id_ed25519")
    val hopKey = Bed.key("id_ed25519_hop")
    val hoppw = Bed.secretChars("hoppw.pass")
    val token = Bed.token()
    fun bedCb(key: KeyMaterial = bedKey, fps: Set<String> = Bed.BED_FPS, tok: Pair<CharArray, CharArray>? = null) = LegCb(key, null, fps, tok)
    fun hopCbs(vararg legs: LegCb): (HopInfo) -> ConnectCallbacks? = { h -> legs.getOrNull(h.index - 1) }
    try {
        T.check("it.jump.direct(bed → hop, own key + host key per leg)") {
            val bed = Bed.bed(); val target = Bed.onHop("hopper", listOf("bed"))
            val b = bedCb(); val cb = LegCb(hopKey, null, Bed.HOP_FPS, hopCb = hopCbs(b))
            val t = System.nanoTime()
            val c = connect(target, cb, bed)
            println("NUM fwd.it.jump.direct.connect.ms=${ms(t)}")
            expectEq("hopper\n${Bed.HOP}", run(c, "id -un; hostname"), "who/where")
            expect(b.fingerprint in Bed.BED_FPS) { "hop 1 key ${b.fingerprint}" }
            expect(cb.fingerprint in Bed.HOP_FPS) { "target key ${cb.fingerprint}" }
            expectEq(listOf("key", "hostkey"), b.events.toList(), "hop 1 events")
            expectEq(listOf("key", "hostkey"), cb.events.filter { it == "key" || it == "hostkey" }, "target events")
            val h = cb.hops.single()
            expectEq(1, h.index, "hop index"); expectEq(KnownHost.idFor(bed), h.knownHostId, "hop 1 known-host id")
            expectEq("1", c.serverInfo[ServerInfoKeys.JUMP_HOPS], "jump.hops")
            expect(!c.serverInfo[ServerInfoKeys.JUMP_VIA].isNullOrEmpty()) { "jump.via" }
            c.close()
            expect(!c.isOpen) { "closed" }
        }
        T.check("it.jump.access(Access → bed → hop)") {
            val bed = Bed.bedAccess(); val target = Bed.onHop("hopper", listOf("bedcf"))
            val b = bedCb(tok = token); val cb = LegCb(hopKey, null, Bed.HOP_FPS, hopCb = hopCbs(b))
            val t = System.nanoTime()
            val c = connect(target, cb, bed)
            println("NUM fwd.it.jump.access.connect.ms=${ms(t)} colo=${c.serverInfo[ServerInfoKeys.EDGE_COLO] ?: "-"}")
            expectEq("hopper", run(c, "id -un"), "user")
            expect(b.events.contains("access(rejected=false)")) { "hop 1 asked for its Access credential: ${b.events}" }
            expect(cb.events.none { it.startsWith("access") }) { "the target leg never talks to Cloudflare: ${cb.events}" }
            expectEq("cf:${Bed.CF_HOST}", cb.hops.single().knownHostId, "hop 1 known-host id (Access)")
            val colo = c.serverInfo[ServerInfoKeys.EDGE_COLO]
            expect(colo != null && colo.matches(Regex("[A-Z]{3,4}"))) { "edge colo of the Access leg: $colo" }
            c.close()
        }
        T.check("it.jump.authPerHop(password target, refused keys named per leg)") {
            val bed = Bed.bed()
            val b = bedCb(); val cb = LegCb(null, hoppw, Bed.HOP_FPS, hopCb = hopCbs(b))
            val c = connect(Bed.onHop("hoppw", listOf("bed"), HostAuth.AskEveryTime), cb, bed)
            expectEq("hoppw", run(c, "id -un"), "password user")
            expect(cb.events.any { it.startsWith("password") || it == "ki-answered" }) { "target used its password: ${cb.events}" }
            expect(b.events.contains("key") && b.events.none { it.startsWith("password") }) { "hop 1 used its key only: ${b.events}" }
            c.close()
            // the bed key is refused on the hop → the TARGET's failure (no hop attribution)
            val f1 = failure { connect(Bed.onHop("hopper", listOf("bed")), LegCb(bedKey, null, Bed.HOP_FPS, hopCb = hopCbs(bedCb())), bed) }
            println("NUM fwd.it.auth.targetRefused cause=${f1.reason} net=${f1.netCode} hop=${f1.hop}")
            expect(f1.reason == FailureCause.AUTH_FAILED || f1.reason == FailureCause.AUTH_NO_METHOD) { "target refusal: ${f1.reason} ${f1.message}" }
            expect(f1.hop == null) { "a target failure names no hop: ${f1.hop}" }
            // the hop key is refused by the bed → hop 1's failure
            val f2 = failure { connect(Bed.onHop("hopper", listOf("bed")), LegCb(hopKey, null, Bed.HOP_FPS, hopCb = hopCbs(bedCb(key = hopKey))), bed) }
            println("NUM fwd.it.auth.hopRefused cause=${f2.reason} net=${f2.netCode} hop=${f2.hop}")
            expect(f2.reason == FailureCause.AUTH_FAILED || f2.reason == FailureCause.AUTH_NO_METHOD) { "hop refusal: ${f2.reason} ${f2.message}" }
            expectEq(1, f2.hop?.index, "attributed to hop 1")
        }
        T.check("it.jump.hostKeyPerHop(a wrong pin fails that leg only)") {
            val bed = Bed.bed()
            val f1 = failure { connect(Bed.onHop("hopper", listOf("bed")), LegCb(hopKey, null, Bed.HOP_FPS, hopCb = hopCbs(bedCb(fps = Bed.HOP_FPS))), bed) }
            expectEq(FailureCause.HOST_KEY_REJECTED, f1.reason, "hop 1 key rejected"); expectEq(1, f1.hop?.index, "on hop 1")
            val tcb = LegCb(hopKey, null, Bed.BED_FPS, hopCb = hopCbs(bedCb()))
            val f2 = failure { connect(Bed.onHop("hopper", listOf("bed")), tcb, bed) }
            expectEq(FailureCause.HOST_KEY_REJECTED, f2.reason, "target key rejected"); expect(f2.hop == null) { "target: no hop" }
            expect(tcb.fingerprint in Bed.HOP_FPS) { "the target leg saw the HOP's key (${tcb.fingerprint}), checked under its own id" }
        }
        T.check("it.jump.twoHops(bed → hop → bed) + hop 1 drop ends the chain") {
            Relay().use { relay ->
                val bed = Bed.bed(port = relay.port, id = "bedr")
                val hop2 = Bed.onHop("hopper", emptyList(), id = "hop2").copy(route = Route.Direct)
                val target = Host(id = "loop", name = "loop", hostname = "consolu-testbed", port = 22, username = "consolu",
                    auth = HostAuth.Key("bedkey"), tmuxAutoAttach = false, route = Route.Jump(listOf("bedr", "hop2")))
                val b1 = bedCb(); val b2 = LegCb(hopKey, null, Bed.HOP_FPS)
                val cb = LegCb(bedKey, null, Bed.BED_FPS, hopCb = hopCbs(b1, b2))
                val t = System.nanoTime()
                val c = connect(target, cb, bed, hop2)
                println("NUM fwd.it.jump.twoHops.connect.ms=${ms(t)}")
                expectEq("consolu", run(c, "id -un"), "target user")
                expectEq(listOf(1, 2), cb.hops.map { it.index }, "hop order")
                expectEq(KnownHost.idForDirect(Bed.HOP, 22), cb.hops[1].knownHostId, "hop 2 id = hostname:port seen through hop 1")
                expect(b1.fingerprint in Bed.BED_FPS && b2.fingerprint in Bed.HOP_FPS && cb.fingerprint in Bed.BED_FPS) { "3 host keys, one per leg" }
                expectEq("2", c.serverInfo[ServerInfoKeys.JUMP_HOPS], "jump.hops")
                val ends = LinkedBlockingQueue<Any>()
                c.setDisconnectListener { f -> ends.add(f ?: "clean") }
                val tc = System.nanoTime()
                expectEq(1, relay.cut(), "relayed connections cut")
                val end = ends.poll(20, TimeUnit.SECONDS) ?: throw AssertionError("chain still up 20 s after hop 1 dropped")
                println("NUM fwd.it.jump.hop1Drop.ms=${ms(tc)} end=${(end as? ConnectFailure)?.reason ?: end}")
                expect(end is ConnectFailure) { "a dropped hop is a failure, not a clean close: $end" }
                expect(!c.isOpen) { "chain closed" }
                Thread.sleep(300)
                expect(ends.isEmpty()) { "one end per chain: ${ends.toList()}" }
                c.close()
            }
        }
        T.check("it.fwd.local(echo 20 × 256 KiB parallel, HTTP, over the chain)") {
            val c = connect(Bed.bed(), bedCb())
            val base = threadsNamed("consolu-fwd-")
            val p = freePort()
            val fw = Forwarder(ForwardSpec("e", ForwardKind.LOCAL, p, Bed.ECHO, 7777), opener(c))
            expectEq(ForwardState.LISTENING, fw.start().state, "listening")
            val one = bytesOf(1 shl 20, 7)
            expect(echoRound(p, one).contentEquals(one)) { "1 MiB echo" }
            val n = 20; val size = 256 * 1024
            val results = arrayOfNulls<Boolean>(n)
            val t = System.nanoTime()
            val ts = (0 until n).map { i ->
                thread(name = "it-par-$i") { val d = bytesOf(size, 100 + i); results[i] = try { echoRound(p, d).contentEquals(d) } catch (_: IOException) { false } }
            }
            ts.forEach { it.join(60_000) }
            val okN = results.count { it == true }
            println("NUM fwd.it.local.parallel ok=$okN/$n bytes=${n * size} ms=${ms(t)}")
            expectEq(n, okN, "byte-exact parallel echoes")
            val st = fw.status()
            expectEq(1L + n, st.totalConnections, "connections counted")
            expectEq((1L shl 20) + n.toLong() * size, st.bytesUp, "bytes up"); expectEq(st.bytesUp, st.bytesDown, "bytes down")
            val ph = freePort()
            val http = Forwarder(ForwardSpec("h", ForwardKind.LOCAL, ph, Bed.ECHO, 8080), opener(c))
            http.start(); httpOk(httpGet(ph), "HTTP via LOCAL")
            fw.stop(); http.stop()
            expect(fw.awaitStopped(5_000) && http.awaitStopped(5_000)) { "stopped" }
            waitFor("fwd threads back to $base", 5_000) { threadsNamed("consolu-fwd-") <= base }
            expect(portFree(p) && portFree(ph)) { "ports released" }
            c.close()
            // the same over a jump chain: forwards ride the TARGET's session (the hop opens the echo connection)
            val cj = connect(Bed.onHop("hopper", listOf("bed")), LegCb(hopKey, null, Bed.HOP_FPS, hopCb = hopCbs(bedCb())), Bed.bed())
            val pj = freePort()
            val fj = Forwarder(ForwardSpec("j", ForwardKind.LOCAL, pj, Bed.ECHO, 8080), opener(cj))
            fj.start(); httpOk(httpGet(pj), "HTTP via LOCAL over bed → hop")
            fj.stop(); cj.close()
        }
        T.check("it.fwd.socks(CONNECT by name, refusals, recovers)") {
            val c = connect(Bed.bed(), bedCb())
            val p = freePort()
            val fw = Forwarder(ForwardSpec("s", ForwardKind.DYNAMIC, p), opener(c))
            expectEq(ForwardState.LISTENING, fw.start().state, "listening")
            val t = System.nanoTime()
            httpOk(httpGet(p, Bed.ECHO to 8080), "HTTP via SOCKS by name")
            println("NUM fwd.it.socks.http.ms=${ms(t)}")
            val refused = connectLoopback(p).use { s -> s.soTimeout = 15_000; socksConnect(s, Bed.ECHO, 9) }
            val noName = connectLoopback(p).use { s -> s.soTimeout = 15_000; socksConnect(s, "no-such-host.invalid", 80) }
            println("NUM fwd.it.socks.refused=0x%02x noName=0x%02x error=${fw.status().errorCode}".format(refused, noName))
            expectEq(0x05, refused, "closed port → connection refused")
            expect(noName != 0) { "unknown name → an error reply" }
            expectEq(ForwardErrors.OPEN_FAILED, fw.status().errorCode, "open failure shown")
            expectEq(ForwardState.LISTENING, fw.status().state, "a refused open doesn't stop the forward")
            httpOk(httpGet(p, Bed.ECHO to 8080), "HTTP after the refusals")
            expect(fw.status().errorCode == null) { "a good open clears the error" }
            fw.stop(); c.close()
        }
        T.check("it.fwd.portInUse") {
            val c = connect(Bed.bed(), bedCb())
            ServerSocket().use { busy ->
                busy.bind(InetSocketAddress(LO4, 0))
                val st = Forwarder(ForwardSpec("b", ForwardKind.LOCAL, busy.localPort, Bed.ECHO, 7777), opener(c)).start()
                expectEq(ForwardState.FAILED, st.state, "state"); expectEq(ForwardErrors.PORT_IN_USE, st.errorCode, "code")
            }
            c.close()
        }
        T.check("it.registry.forwardsRestartAfterReconnect") {
            Relay().use { relay ->
                LiveWorld().use { w ->
                    val kid = w.addKey("id_ed25519")
                    val p = freePort()
                    val host = w.hosts.save(Bed.bed(port = relay.port, auth = HostAuth.Key(kid), id = "relay")
                        .copy(forwards = listOf(ForwardSpec("f1", ForwardKind.LOCAL, p, Bed.ECHO, 7777, autoStart = true))))
                    val s = w.reg.open(host)
                    waitFor("connected: ${w.prompts}", 30_000) { w.state(s.id) == SessionState.CONNECTED }
                    waitFor("autoStart forward listening", 10_000) { w.fm.list(s.id).singleOrNull()?.state == ForwardState.LISTENING }
                    val d = bytesOf(64 * 1024, 3)
                    expect(echoRound(p, d).contentEquals(d)) { "echo before the drop" }
                    val tc = System.nanoTime()
                    relay.cut()
                    waitFor("left CONNECTED", 15_000) { w.state(s.id) != SessionState.CONNECTED }
                    waitFor("reconnected (${w.state(s.id)})", 45_000) { w.state(s.id) == SessionState.CONNECTED }
                    waitFor("forward listening again", 10_000) { w.fm.list(s.id).singleOrNull()?.state == ForwardState.LISTENING }
                    expect(echoRound(p, d).contentEquals(d)) { "echo after the reconnect" }
                    println("NUM fwd.it.reconnect.forwardBack.ms=${ms(tc)} relayConns=${relay.accepted}")
                    expectEq(p, w.fm.list(s.id).single().spec.bindPort, "same port")
                    w.reg.close(s.id)
                    waitFor("port released after close", 10_000) { portFree(p) }
                    println("LOG ${w.log.joinToString(" | ")}")
                }
            }
        }
        T.check("it.registry.jump(per-hop host-key prompts, reconnect rebuilds the chain)") {
            Relay().use { relay ->
                LiveWorld().use { w ->
                    val bk = w.addKey("id_ed25519"); val hk = w.addKey("id_ed25519_hop")
                    val bed = w.hosts.save(Bed.bed(port = relay.port, auth = HostAuth.Key(bk), id = "relaybed"))
                    val target = w.hosts.save(Bed.onHop("hopper", listOf(bed.id), HostAuth.Key(hk), id = "viahop"))
                    val s = w.reg.open(target)
                    waitFor("connected: ${w.prompts} ${w.reg.session(s.id)?.failure}", 40_000) { w.state(s.id) == SessionState.CONNECTED }
                    expectEq(listOf(
                        "hostkey hop=1 id=${KnownHost.idFor(bed)} pinned=true",
                        "hostkey hop=0 id=${KnownHost.idForDirect(Bed.HOP, 22)} pinned=true",
                    ), w.prompts.toList(), "one trust prompt per leg, naming the hop")
                    expectEq("hopper", w.exec(s.id, "id -un"), "exec rides the target")
                    relay.cut()
                    waitFor("left CONNECTED", 15_000) { w.state(s.id) != SessionState.CONNECTED }
                    waitFor("chain rebuilt", 45_000) { w.state(s.id) == SessionState.CONNECTED }
                    expectEq(2, w.prompts.size, "no new prompts: both keys trusted under their own ids")
                    expectEq("hopper", w.exec(s.id, "id -un"), "exec after the rebuild")
                    w.reg.close(s.id)
                }
            }
        }
        T.check("it.sftp.shellQuote(sh / zsh / fish 4.6 via the chain)") {
            // Q-1 (review sec-0.4): 'h!i' — the ! reaches each login shell as '\!' and must come back as a plain !.
            val script = "printf '[%s]' \"a b\" 'c\$d' \"e'f\" 'g\\\\h' \"中文 x\" 'h!i' 'tail\\'; echo"
            val want = "[a b][c\$d][e'f][g\\\\h][中文 x][h!i][tail\\]"
            for (user in listOf("hopper", "hopzsh", "hopfish")) {
                val c = connect(Bed.onHop(user, listOf("bed")), LegCb(hopKey, null, Bed.HOP_FPS, hopCb = hopCbs(bedCb())), Bed.bed())
                val got = run(c, "sh -c " + SftpPaths.shellQuote(script))
                println("NUM fwd.it.quote.$user=${if (got == want) "exact" else got}")
                expectEq(want, got, "$user: sh -c <shellQuote(script)>")
                val r = c.exec(SftpRoot.command(), 15_000)
                val err = String(r.stderr, Charsets.UTF_8)
                expect(r.exitCode == SftpRoot.EXIT_SUDO_REFUSED && err.contains(SftpRoot.MARK_SUDO)) {
                    "$user: SftpRoot.command parses (no sudo on the hop → exit ${SftpRoot.EXIT_SUDO_REFUSED}): exit ${r.exitCode} ${err.take(200)}"
                }
                c.close()
            }
        }
    } finally {
        for (c in opened) try { c.close() } catch (_: Exception) { }
        bedKey.wipe(); hopKey.wipe(); hoppw.fill('\u0000'); token.first.fill('\u0000'); token.second.fill('\u0000')
    }
    println("== fwd ITs: pass=${T.pass} fail=${T.fail} total=${T.pass + T.fail} in ${System.currentTimeMillis() - t0} ms")
    if (T.fail > 0) println("FAILED: ${T.failures.joinToString(", ")}")
    System.exit(if (T.fail == 0 && T.pass > 0) 0 else 1)
}
