package com.lulabs.consolu.nettest.integration

import com.lulabs.consolu.core.cf.AccessCredential
import com.lulabs.consolu.core.cf.AccessError
import com.lulabs.consolu.core.cf.AccessLogin
import com.lulabs.consolu.core.cf.AccessTransportFactory
import com.lulabs.consolu.core.cf.MiniJson
import com.lulabs.consolu.core.net.ConnectError
import com.lulabs.consolu.core.net.RouteListener
import com.lulabs.consolu.core.net.StepResult
import com.lulabs.consolu.core.net.StreamTransport
import com.lulabs.consolu.core.net.TcpTransport
import com.lulabs.consolu.core.net.Timeouts
import com.lulabs.consolu.core.net.TransportFactory
import com.lulabs.consolu.core.ssh.AuthMethod
import com.lulabs.consolu.core.ssh.ConnectSpec
import com.lulabs.consolu.core.ssh.Disconnect
import com.lulabs.consolu.core.ssh.HostKeyDecision
import com.lulabs.consolu.core.ssh.HostKeyInfo
import com.lulabs.consolu.core.ssh.KbdPrompter
import com.lulabs.consolu.core.ssh.ShellChannel
import com.lulabs.consolu.core.ssh.ShellEnd
import com.lulabs.consolu.core.ssh.SshCommands
import com.lulabs.consolu.core.ssh.RouteTest
import com.lulabs.consolu.core.ssh.SshError
import com.lulabs.consolu.core.ssh.SshSession
import com.lulabs.consolu.core.ssh.StepStatus
import com.lulabs.consolu.nettest.T
import com.lulabs.consolu.nettest.expect
import com.lulabs.consolu.nettest.expectEq
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
 * Lane net integration tests against the Consolu test bed, run ON the bed host by tools/net_integration.sh.
 * Test credentials are read by PATH from the secrets dir at runtime and never printed, logged or copied.
 * Output: PASS/FAIL lines + "NUM key=value" lines (medians) that net.md quotes with the run id.
 */

val CF_HOST: String = System.getenv("CONSOLU_IT_CF_HOST") ?: "ssh-test.example.com"
val KNOWN_FP: Map<String, String> by lazy { itPins("CONSOLU_IT_BED_FPS") }

class Bed(val secrets: File, val directHost: String, val directPort: Int) {
    private fun bytes(name: String): ByteArray = File(secrets, name).readBytes()
    fun key(name: String) = AuthMethod.PublicKey(bytes(name), label = name)
    val ed25519 get() = key("id_ed25519")
    val rsa4096 get() = key("id_rsa4096")
    val ecdsa256 get() = key("id_ecdsa256")
    val password: ByteArray get() = String(bytes("consolupw.pass"), Charsets.UTF_8).trimEnd('\r', '\n').toByteArray(Charsets.UTF_8)
    val serviceToken: AccessCredential.ServiceToken
        get() {
            val m = MiniJson.parse(String(bytes("cf_service_token.json"), Charsets.UTF_8)) as Map<*, *>
            return AccessCredential.ServiceToken(m["client_id"] as String, m["client_secret"] as String)
        }
    val serviceTokenId: String get() = serviceToken.clientId
}

enum class Route { DIRECT, CF }

fun transportFor(bed: Bed, route: Route, cred: AccessCredential? = null): TransportFactory = when (route) {
    Route.DIRECT -> TcpTransport.factory(bed.directHost, bed.directPort)
    Route.CF -> AccessTransportFactory(CF_HOST, cred ?: bed.serviceToken)
}

fun spec(
    bed: Bed, route: Route, user: String, auth: List<AuthMethod>,
    decision: HostKeyDecision = HostKeyDecision.ACCEPT_ONCE,
    seen: AtomicReference<HostKeyInfo?>? = null,
    cred: AccessCredential? = null,
    keepaliveSec: Int = 30, keepaliveMaxMissed: Int = 3,
    preferredHostKeyTypes: List<String> = emptyList(),
    steps: MutableList<String>? = null,
) = ConnectSpec(
    host = if (route == Route.DIRECT) bed.directHost else CF_HOST,
    port = if (route == Route.DIRECT) bed.directPort else 22,
    user = user,
    transport = transportFor(bed, route, cred),
    auth = auth,
    hostKeyVerifier = { info -> seen?.set(info); decision },
    timeouts = Timeouts(15_000, 20_000),
    keepaliveIntervalSec = keepaliveSec,
    keepaliveMaxMissed = keepaliveMaxMissed,
    listener = steps?.let { l ->
        RouteListener { s, r ->
            synchronized(l) {
                l.add(
                    when (r) {
                        is StepResult.Ok -> "$s:ok(${r.detail})"
                        is StepResult.Failed -> "$s:FAILED(${r.error.code})"
                        StepResult.Skipped -> "$s:skipped"
                        StepResult.Started -> "$s:start"
                    },
                )
            }
        }
    },
    preferredHostKeyTypes = preferredHostKeyTypes,
)

/** Single reader thread over a ShellChannel; matching runs on ANSI-stripped text. */
class ShellReader(val ch: ShellChannel) {
    private val sb = StringBuilder()
    private val lock = Object()
    @Volatile var eof = false
    private val t = Thread({
        val b = ByteArray(16384)
        try {
            while (true) {
                val n = ch.input.read(b, 0, b.size)
                if (n < 0) break
                synchronized(lock) { sb.append(String(b, 0, n, Charsets.UTF_8)); lock.notifyAll() }
            }
        } catch (_: Exception) {
        } finally {
            eof = true
            synchronized(lock) { lock.notifyAll() }
        }
    }, "shell-reader").apply { isDaemon = true; start() }

    fun send(line: String) {
        ch.output.write(line.toByteArray(Charsets.UTF_8))
        ch.output.flush()
    }

    fun text(): String = synchronized(lock) { strip(sb.toString()) }

    fun mark(): Int = text().length

    fun waitFor(re: Regex, timeoutMs: Long = 15_000, from: Int = 0): MatchResult {
        val end = System.currentTimeMillis() + timeoutMs
        synchronized(lock) {
            while (true) {
                val s = strip(sb.toString())
                re.find(s, minOf(from, s.length))?.let { return it }
                val left = end - System.currentTimeMillis()
                if (left <= 0 || eof) throw AssertionError("timeout waiting for /$re/; tail=" + s.takeLast(300).replace("\n", "\\n"))
                lock.wait(minOf(left, 200))
            }
        }
    }

    companion object {
        private val ANSI = Regex("\u001b\\[[0-9;?<=>]*[ -/]*[@-~]|\u001b\\][^\u0007\u001b]*(\u0007|\u001b\\\\)|\u001b[()][0-9A-Za-z]|\u001b[=>78MDEc]|\r")
        fun strip(s: String) = s.replace(ANSI, "")
    }
}

fun median(xs: List<Double>): Double = xs.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }
fun fmt(d: Double, n: Int = 1) = "%.${n}f".format(d)
fun num(k: String, v: String) = println("NUM $k=$v")

fun <T> SshSession.use2(f: (SshSession) -> T): T = try { f(this) } finally { close() }

fun main(args: Array<String>) {
    fun arg(name: String, def: String) = args.indexOf(name).takeIf { it >= 0 }?.let { args[it + 1] } ?: def
    T.setFilter(arg("--filter", "").ifEmpty { null })
    val home = System.getProperty("user.home")
    val bed = Bed(File(arg("--secrets", "$home/consolu-testbed/secrets")), arg("--direct-host", "127.0.0.1"), arg("--direct-port", "2222").toInt())
    val idleS = arg("--idle-s", "150").toLong()
    val connectN = arg("--connect-n", "7").toInt()
    val routes = arg("--routes", "direct,cf").split(',').map { Route.valueOf(it.trim().uppercase()) }
    expect(bed.secrets.isDirectory) { "secrets dir missing" }
    println("== lane net integration on ${java.net.InetAddress.getLocalHost().hostName}; routes=$routes; idle=${idleS}s; connect-n=$connectN")

    // Keepalive sessions start first and are checked last (≥ idleS of silence).
    class Idle(val route: Route, val s: SshSession, val sh: ShellChannel, val r: ShellReader, val t0: Long)
    val idles = ArrayList<Idle>()
    if (T.wants("keepalive")) for (rt in routes) {
        try {
            val s = SshSession.connect(spec(bed, rt, "consolu", listOf(bed.ed25519), keepaliveSec = 30))
            val sh = s.openShell("xterm-256color", 80, 24, 0, 0)
            val r = ShellReader(sh)
            r.send("echo IDLE-START-$((1+1))\n"); r.waitFor(Regex("IDLE-START-2"))
            idles.add(Idle(rt, s, sh, r, System.nanoTime()))
        } catch (e: Exception) {
            T.check("keepalive.$rt.setup") { throw e }
        }
    }

    val dropDiag = if (Route.CF in routes && T.wants("cf.server-drop.edge-propagation")) startDropDiag(bed) else null
    for (rt in routes) routeTestTests(bed, rt)
    for (rt in routes) routeTests(bed, rt, connectN)
    for (rt in routes) ptyMainThreadTests(bed, rt)
    for (rt in routes) rawChannelTests(bed, rt)
    if (Route.CF in routes) accessErrorTests(bed)
    val gap9S = arg("--gap9-s", "0").toLong()
    if (gap9S > 0) for (rt in routes) gap9Probe(bed, rt, gap9S)

    for (i in idles) T.check("keepalive.${i.route}.idle-${idleS}s") {
        val waitMs = idleS * 1000 - (System.nanoTime() - i.t0) / 1_000_000
        if (waitMs > 0) Thread.sleep(waitMs)
        val idleFor = (System.nanoTime() - i.t0) / 1_000_000_000
        expect(i.s.isConnected) { "session dropped while idle: ${i.s.disconnect}" }
        val m = i.r.mark()
        i.r.send("echo ALIVE-$((40+2))\n")
        i.r.waitFor(Regex("ALIVE-42"), 15_000, m)
        println("    ${i.route}: alive after ${idleFor}s idle, keepalivesSent=${i.s.keepalivesSent}")
        num("keepalive_${i.route.name.lowercase()}_idle_s", idleFor.toString())
        num("keepalive_${i.route.name.lowercase()}_sent", i.s.keepalivesSent.toString())
        // 0.4 net04: since 22:34 UTC Nov 13 the bed sshd has ClientAliveInterval 30 (drops04 F4, see tools/testbed_image/). The server
        // then pings first and our watchdog — like OpenSSH ServerAliveInterval: only after 30 s with NO inbound bytes —
        // rightly sends nothing (run 51b9: 0 sent, alive). What must hold either way: inbound SSH traffic never stopped
        // longer than interval + watchdog tick (5 s) + 5 s slack. A silent server + broken client keepalive = a ~150 s gap.
        // (Client-sent keepalives on a silent server: the keepalive-timeout / probe tests, keepalivesSent 2 and 0→3.)
        val gapMs = i.s.maxInboundGapMs
        val by = if (i.s.keepalivesSent >= 3) "client" else if (gapMs <= 40_000) "server" else "none"
        println("    ${i.route}: max inbound gap ${gapMs} ms; kept warm by $by")
        num("keepalive_${i.route.name.lowercase()}_max_inbound_gap_ms", gapMs.toString())
        num("keepalive_${i.route.name.lowercase()}_by", by)
        expect(gapMs <= 40_000) { "inbound SSH gap ${gapMs} ms over ${idleFor}s idle (limit 40,000: interval 30 s + tick 5 s + 5 s)" }
        expect(by != "none") { "neither ≥3 client keepalives nor server traffic over ${idleFor}s" }
        i.sh.close(); i.s.close()
        expectEq(Disconnect.Kind.USER, i.s.disconnect?.kind, "disconnect kind after close()")
    }

    if (dropDiag != null) T.check("cf.server-drop.edge-propagation(keepalive off, informational)") {
        val elapsedS = (System.nanoTime() - dropDiag.t0) / 1_000_000_000
        val got = dropDiag.at.get()
        if (got == null) println("    NO disconnect ${elapsedS}s after kill -KILL of sshd-session with SSH keepalive off: the edge did not close the client WebSocket")
        else println("    disconnect ${got.first} ms after kill -KILL (keepalive off): ${got.second.kind} ${got.second.error?.code} '${got.second.error?.message}'")
        num("cf_drop_propagation", got?.let { "${it.second.kind}/${it.first}ms" } ?: "none_within_${elapsedS}s")
        dropDiag.s.close()
    }
    println("== RESULT pass=${T.pass} fail=${T.fail}")
    for (f in T.failures) println("   FAILED: $f")
    kotlin.system.exitProcess(if (T.fail == 0) 0 else 1)
}

class DropDiag(val s: SshSession, val t0: Long, val at: AtomicReference<Pair<Long, Disconnect>?>)

fun startDropDiag(bed: Bed): DropDiag? = try {
    val s = SshSession.connect(spec(bed, Route.CF, "consolu", listOf(bed.ed25519), keepaliveSec = 0))
    val sh = s.openShell("xterm-256color", 80, 24, 0, 0)
    val rd = ShellReader(sh)
    rd.send("echo PID=\$PPID\n"); rd.waitFor(Regex("PID=\\d+"))
    val at = AtomicReference<Pair<Long, Disconnect>?>()
    val t0 = System.nanoTime()
    s.addDisconnectListener { at.set((System.nanoTime() - t0) / 1_000_000 to it) }
    rd.send("kill -KILL \$PPID\n")
    DropDiag(s, t0, at)
} catch (e: Exception) {
    println("    drop diag setup failed: $e"); null
}

fun routeTests(bed: Bed, rt: Route, connectN: Int) {
    val r = rt.name.lowercase()
    // --- connect medians + route steps ------------------------------------------------------------------------------
    T.check("$r.connect-median(ed25519)×$connectN") {
        val cms = ArrayList<Double>(); val walls = ArrayList<Double>()
        var firstSteps: List<String> = emptyList()
        repeat(connectN) { i ->
            val steps = ArrayList<String>()
            val seen = AtomicReference<HostKeyInfo?>()
            val t0 = System.nanoTime()
            SshSession.connect(spec(bed, rt, "consolu", listOf(bed.ed25519), seen = seen, steps = steps)).use2 { s ->
                val wall = (System.nanoTime() - t0) / 1e6
                expectEq(0, s.exec("true").exitCode, "exec true")
                cms.add(s.connectMs.toDouble()); walls.add(wall)
                expectEq("publickey", s.authMethod)
                expectEq(KNOWN_FP["ssh-ed25519"], seen.get()?.fingerprint, "host key fp")
                if (i == 0) {
                    firstSteps = steps.toList()
                    println("    server=${s.serverVersion} transport=${s.transportDescription} negotiated=${s.negotiated} colo=${s.edgeColo ?: "-"}")
                    // 0.4 net04 (drops04 F2): an Access connect names its edge colo (3–4 letters A–Z; diagnostics " colo="),
                    // plain TCP none.
                    if (rt == Route.CF) {
                        val c = s.edgeColo
                        expect(c != null && c.length in 3..4 && c.all { ch -> ch in 'A'..'Z' }) { "cf edge colo: $c" }
                        expect(s.diagnostics().contains(" colo=$c")) { "diagnostics without colo: ${s.diagnostics()}" }
                    } else {
                        expectEq(null, s.edgeColo, "direct edge colo")
                    }
                }
            }
        }
        println("    steps: ${firstSteps.joinToString(" → ")}")
        val want = if (rt == Route.DIRECT) listOf("DNS", "TCP", "TLS:skipped", "ACCESS:skipped", "SSH_BANNER", "HOST_KEY", "AUTH") else listOf("DNS", "TCP", "TLS", "ACCESS", "SSH_BANNER", "HOST_KEY", "AUTH")
        val oks = firstSteps.filter { !it.endsWith(":start") }
        expectEq(want.size, oks.size, "step count $oks")
        for ((w, g) in want.zip(oks)) expect(g.startsWith(if (w.contains(':')) w else "$w:ok")) { "step $g, wanted $w" }
        println("    connectMs: ${cms.map { it.toLong() }}  wall: ${walls.map { it.toLong() }}")
        num("connect_ms_median_$r", fmt(median(cms), 0)); num("connect_wall_ms_median_$r", fmt(median(walls), 0))
    }
    // --- each key type + password + keyboard-interactive ---------------------------------------------------------------
    for ((label, key) in listOf("rsa4096" to { bed.rsa4096 }, "ecdsa256" to { bed.ecdsa256 })) T.check("$r.auth.$label") {
        SshSession.connect(spec(bed, rt, "consolu", listOf(key()))).use2 { s ->
            expectEq("publickey", s.authMethod); expectEq("consolu\n", s.exec("id -un").stdoutText)
        }
    }
    T.check("$r.auth.password(consolupw)") {
        SshSession.connect(spec(bed, rt, "consolupw", listOf(AuthMethod.Password(bed.password)))).use2 { s ->
            println("    authMethod=${s.authMethod}")
            expect(s.authMethod == "password" || s.authMethod == "keyboard-interactive") { s.authMethod }
            expectEq("consolupw\n", s.exec("id -un").stdoutText)
        }
    }
    T.check("$r.auth.keyboard-interactive(consolupw)") {
        val prompts = ArrayList<String>()
        val prompter = KbdPrompter { _, _, ps -> prompts.addAll(ps.map { "${it.text.trim()}/echo=${it.echo}" }); ps.map { String(bed.password, Charsets.UTF_8) } }
        SshSession.connect(spec(bed, rt, "consolupw", listOf(AuthMethod.KeyboardInteractive(prompter)))).use2 { s ->
            expectEq("keyboard-interactive", s.authMethod); println("    prompts=$prompts")
            expect(prompts.isNotEmpty() && prompts.all { it.endsWith("echo=false") }) { "prompts $prompts" }
        }
    }
    T.check("$r.auth.failures") {
        val e1 = runCatching { SshSession.connect(spec(bed, rt, "consolupw", listOf(AuthMethod.Password("wrong-password-1".toByteArray())))) }.exceptionOrNull()
        expect(e1 is SshError.AuthFailed) { "wrong password → ${e1?.javaClass?.simpleName}: ${e1?.message}" }
        e1 as SshError.AuthFailed
        println("    wrong password: tried=${e1.tried} serverAllows=${e1.serverAllows} msg='${e1.message}'")
        val e2 = runCatching { SshSession.connect(spec(bed, rt, "consolupw", listOf(bed.ed25519))) }.exceptionOrNull()
        expect(e2 is SshError.AuthFailed) { "key for pw-only user → ${e2?.javaClass?.simpleName}: ${e2?.message}" }
        e2 as SshError.AuthFailed
        println("    key on pw-only user: tried=${e2.tried} serverAllows=${e2.serverAllows}")
        expect("password" in e2.serverAllows || "keyboard-interactive" in e2.serverAllows) { "serverAllows ${e2.serverAllows}" }
        val e3 = runCatching { SshSession.connect(spec(bed, rt, "consolu", listOf(AuthMethod.Password(bed.password)))) }.exceptionOrNull()
        expect(e3 is SshError.AuthFailed) { "password for key-only user → ${e3?.javaClass?.simpleName}" }
        e3 as SshError.AuthFailed
        println("    password on key-only user: tried=${e3.tried} serverAllows=${e3.serverAllows}")
        expectEq(listOf("publickey"), e3.serverAllows, "key-only user allows")
    }
    // --- host keys -------------------------------------------------------------------------------------------------------
    T.check("$r.hostkey.types+fingerprints") {
        for ((pref, type) in listOf(listOf("ecdsa-sha2-nistp256") to "ecdsa-sha2-nistp256", listOf("ssh-rsa") to "ssh-rsa", emptyList<String>() to "ssh-ed25519")) {
            val seen = AtomicReference<HostKeyInfo?>()
            SshSession.connect(spec(bed, rt, "consolu", listOf(bed.ed25519), seen = seen, preferredHostKeyTypes = pref)).use2 { s ->
                val h = seen.get()!!
                expectEq(type, h.keyType, "key type for pref $pref"); expectEq(KNOWN_FP[type], h.fingerprint, "fp $type")
                expectEq(h, s.hostKey, "session.hostKey")
                println("    pref=$pref → ${h.keyType} ${h.fingerprint} (alg ${s.negotiated.hostKeyAlgorithm})")
            }
        }
    }
    T.check("$r.hostkey.mismatch+reject") {
        val m = runCatching { SshSession.connect(spec(bed, rt, "consolu", listOf(bed.ed25519), decision = HostKeyDecision.MISMATCH)) }.exceptionOrNull()
        expect(m is SshError.HostKeyMismatch) { "MISMATCH → ${m?.javaClass?.simpleName}: ${m?.message}" }
        m as SshError.HostKeyMismatch
        expectEq(KNOWN_FP["ssh-ed25519"], m.info.fingerprint); expectEq("host_key_mismatch", m.code); println("    mismatch msg='${m.message}'")
        val j = runCatching { SshSession.connect(spec(bed, rt, "consolu", listOf(bed.ed25519), decision = HostKeyDecision.REJECT)) }.exceptionOrNull()
        expect(j is SshError.HostKeyRejected) { "REJECT → ${j?.javaClass?.simpleName}: ${j?.message}" }
    }
    // --- PTY shell, resize, exit status, tmux -----------------------------------------------------------------------------
    SshSession.connect(spec(bed, rt, "consolu", listOf(bed.ed25519))).use2 { s ->
        T.check("$r.pty.echo+resize+exit") {
            val sh = s.openShell("xterm-256color", 80, 24, 640, 384, env = mapOf("LANG" to "C.UTF-8"))
            val rd = ShellReader(sh)
            val ended = CountDownLatch(1); val end = AtomicReference<ShellEnd?>()
            sh.setOnClosed { end.set(it); ended.countDown() }
            rd.send("echo MARK-$((6*7)) \$TERM\n"); rd.waitFor(Regex("MARK-42 xterm-256color"))
            rd.send("stty size\n"); rd.waitFor(Regex("(?m)^24 80\\s*$"))
            val m = rd.mark()
            sh.resize(132, 43, 1056, 688)
            rd.send("stty size\n"); rd.waitFor(Regex("(?m)^43 132\\s*$"), 10_000, m)
            // NIT-D5 (conn-fix 0.2): window-change goes out with want-reply=false, and the applied size is the one asked for.
            val impl = sh as com.lulabs.consolu.core.ssh.ShellChannelImpl
            expect(impl.wantReplyOff) { "window-change still wants a reply (NoReplyRequests did not apply)" }
            expectEq(listOf(132, 43, 1056, 688), impl.appliedSize?.toList()); expectEq(0, impl.resizeFailures)
            rd.send("printf 'UTF8-%s\\n' 'héllo ✓ 日本'\n"); rd.waitFor(Regex("UTF8-héllo ✓ 日本"))
            rd.send("exit 7\n")
            expect(ended.await(10, TimeUnit.SECONDS)) { "shell did not end" }
            expectEq(ShellEnd.Kind.EXITED, end.get()?.kind); expectEq(7, end.get()?.exitStatus); expectEq(7, sh.exitStatus)
            expect(s.isConnected) { "session should survive a shell exit" }
        }
        T.check("$r.exec.exit-codes+streams") {
            expectEq(0, s.exec("true").exitCode)
            expectEq(3, s.exec("exit 3").exitCode)
            val x = s.exec("echo out; echo err 1>&2; exit 42")
            expectEq("out\n", x.stdoutText); expectEq("err\n", x.stderrText); expectEq(42, x.exitCode)
            val k = s.exec("kill -TERM \$\$")
            println("    killed by TERM: exitCode=${k.exitCode} exitSignal=${k.exitSignal}")
            expectEq("TERM", k.exitSignal)
            val to = s.exec("sleep 10", timeoutMs = 1500)
            expect(to.timedOut) { "timeout flag" }
            expectEq("127", s.exec("no-such-command-xyz").exitCode.toString())
        }
        T.check("$r.exec.10MB-throughput×3") {
            val want = s.exec("sha256sum ~/samples/10mb.txt | cut -d' ' -f1").stdoutText.trim()
            val rates = ArrayList<Double>()
            repeat(3) {
                val t0 = System.nanoTime()
                val x = s.exec("cat ~/samples/10mb.txt", timeoutMs = 120_000, maxOutputBytes = 12 shl 20)
                val sec = (System.nanoTime() - t0) / 1e9
                expectEq(10_485_760, x.stdout.size, "bytes"); expectEq(0, x.exitCode)
                expectEq(want, MessageDigest.getInstance("SHA-256").digest(x.stdout).joinToString("") { "%02x".format(it.toInt() and 0xff) }, "sha256")
                rates.add(x.stdout.size / 1e6 / sec)
            }
            println("    MB/s: ${rates.map { fmt(it, 2) }}")
            num("throughput_MBps_median_$r", fmt(median(rates), 2)); num("throughput_Mbitps_median_$r", fmt(median(rates) * 8, 1))
        }
        T.check("$r.tmux.attach+reattach+fallback") {
            val pre = s.exec("tmux has-session -t consolu 2>/dev/null && echo yes || echo no").stdoutText.trim()
            expectEq("no", pre, "a 'consolu' tmux session already exists on the test bed (someone else testing?)")
            try {
                val a = s.openShell("xterm-256color", 100, 30, 0, 0, command = SshCommands.TMUX_ATTACH)
                val ra = ShellReader(a)
                Thread.sleep(800)
                ra.send("tmux display -p 'S=#{session_name}:#{session_attached}'\n"); ra.waitFor(Regex("S=consolu:1"))
                a.close()
                Thread.sleep(800)
                expectEq("consolu:0", s.exec("tmux ls -F '#{session_name}:#{session_attached}'").stdoutText.trim(), "detached, still there")
                val b = s.openShell("xterm-256color", 100, 30, 0, 0, command = SshCommands.TMUX_ATTACH)
                val rb = ShellReader(b)
                Thread.sleep(800)
                rb.send("tmux display -p 'R=#{session_name}:#{session_windows}:#{session_attached}'\n"); rb.waitFor(Regex("R=consolu:1:1"))
                expectEq("1", s.exec("tmux ls | wc -l").stdoutText.trim(), "one session (reattached, not a new one)")
                b.close()
                // Fallback branch: tmux not on PATH → login shell.
                val c = s.openShell("xterm-256color", 80, 24, 0, 0)
                val rc = ShellReader(c)
                rc.send("env PATH=/nonexistent /bin/sh -c '${SshCommands.TMUX_ATTACH}'\n")
                Thread.sleep(500)
                // `exec "$SHELL" -l` → $0 stays "/bin/bash" (no leading dash); ask bash itself whether it is a login shell.
                rc.send("echo FB-\${TMUX:-none}-\$0-\$(shopt -q login_shell && echo login || echo nologin)-$((40+2))\n")
                val fb = rc.waitFor(Regex("FB-none-(\\S+)-(login|nologin)-42"))
                println("    fallback shell: \$0=${fb.groupValues[1]} ${fb.groupValues[2]}")
                expectEq("login", fb.groupValues[2], "fallback must be a login shell")
                rc.send("exit\n"); rc.send("exit\n"); c.close()
            } finally {
                s.exec("tmux kill-session -t consolu 2>/dev/null; true")
            }
        }
    }
    // --- server-side drops ---------------------------------------------------------------------------------------------
    for (sig in listOf("KILL", "TERM")) T.check("$r.server-drop.$sig→cause") {
        val s = SshSession.connect(spec(bed, rt, "consolu", listOf(bed.ed25519), keepaliveSec = 5, keepaliveMaxMissed = 2))
        val latch = CountDownLatch(1); val d = AtomicReference<Disconnect?>()
        s.addDisconnectListener { d.set(it); latch.countDown() }
        val sh = s.openShell("xterm-256color", 80, 24, 0, 0)
        val rd = ShellReader(sh)
        val shEnd = AtomicReference<ShellEnd?>(); sh.setOnClosed { shEnd.set(it) }
        rd.send("echo PID=\$PPID\n"); rd.waitFor(Regex("PID=\\d+"))
        val t0 = System.nanoTime()
        rd.send("kill -$sig \$PPID\n")
        if (!latch.await(30, TimeUnit.SECONDS)) {
            println("    DIAG no callback after 30 s: isConnected=${s.isConnected} keepalivesSent=${s.keepalivesSent} shellOpen=${sh.isOpen} shellEnd=${shEnd.get()?.kind} readerEof=${rd.eof}")
            for ((th, st) in Thread.getAllStackTraces()) {
                if (!(th.name.startsWith("consolu") || th.name.startsWith("Connect thread") || th.name.contains("shell-reader"))) continue
                println("    DIAG thread '${th.name}' ${th.state}")
                for (f in st.take(14)) println("        at $f")
            }
            s.connectLog.takeLast(12).forEach { println("    DIAG log: $it") }
            throw AssertionError("no disconnect callback within 30 s")
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        val dd = d.get()!!
        println("    kill -$sig sshd-session → ${dd.kind} ${dd.error?.code} '${dd.error?.message}' after ${ms} ms; shell=${shEnd.get()?.kind}")
        num("drop_${sig.lowercase()}_${r}_detect", "${dd.kind}/${ms}ms")
        expect(dd.kind == Disconnect.Kind.SERVER || dd.kind == Disconnect.Kind.NETWORK || dd.kind == Disconnect.Kind.KEEPALIVE_TIMEOUT) { "kind ${dd.kind}" }
        expect(dd.error != null) { "no error" }
        expect(!s.isConnected) { "still connected" }
        Thread.sleep(200)
        expectEq(ShellEnd.Kind.DISCONNECTED, shEnd.get()?.kind, "shell end kind")
        val e = runCatching { s.exec("true") }.exceptionOrNull()
        // By design: calls after the end throw the session's own Disconnect error (or NotConnected if it has none).
        expect(e is ConnectError && (e is SshError.NotConnected || e.code == dd.error?.code)) { "exec after drop → ${e?.javaClass?.simpleName}" }
        s.close()
    }
    T.check("$r.keepalive-timeout(server frozen)") {
        val s = SshSession.connect(spec(bed, rt, "consolu", listOf(bed.ed25519), keepaliveSec = 3, keepaliveMaxMissed = 2))
        val latch = CountDownLatch(1); val d = AtomicReference<Disconnect?>()
        s.addDisconnectListener { d.set(it); latch.countDown() }
        val sh = s.openShell("xterm-256color", 80, 24, 0, 0)
        val rd = ShellReader(sh)
        rd.send("echo PID=\$PPID\n"); val pid = rd.waitFor(Regex("PID=(\\d+)")).groupValues[1]
        try {
            val t0 = System.nanoTime()
            rd.send("kill -STOP \$PPID\n")
            expect(latch.await(40, TimeUnit.SECONDS)) { "no keepalive timeout within 40 s" }
            val dd = d.get()!!
            println("    frozen server → ${dd.kind} ${dd.error?.code} '${dd.error?.message}' after ${(System.nanoTime() - t0) / 1_000_000} ms, keepalivesSent=${s.keepalivesSent}")
            expectEq(Disconnect.Kind.KEEPALIVE_TIMEOUT, dd.kind); expect(dd.error is SshError.KeepaliveTimeout) { "error type" }
        } finally {
            s.close()
            SshSession.connect(spec(bed, rt, "consolu", listOf(bed.ed25519))).use2 { c -> c.exec("kill -KILL $pid 2>/dev/null; true") }
        }
    }
    // core-fix: NIT-03 (JSch drops the private keys once auth is over) + SHOULD-02 probe (checkAliveNow on a network change).
    T.check("$r.check-alive-now(live→true; frozen→KEEPALIVE_TIMEOUT)+identities-wiped") {
        val s = SshSession.connect(spec(bed, rt, "consolu", listOf(bed.ed25519, bed.rsa4096), keepaliveSec = 60))
        try {
            expectEq(0, s.loadedIdentityCount, "identities JSch still holds after auth")
            val sent0 = s.keepalivesSent
            val rtts = ArrayList<Double>()
            repeat(3) {
                val t0 = System.nanoTime()
                expect(s.checkAliveNow(10_000)) { "probe on a live session returned false: ${s.disconnect}" }
                rtts.add((System.nanoTime() - t0) / 1e6)
            }
            val until = System.currentTimeMillis() + 2_000
            while (s.keepalivesSent < sent0 + 3 && System.currentTimeMillis() < until) Thread.sleep(20)
            expectEq(sent0 + 3, s.keepalivesSent, "keepalivesSent after 3 probes")
            expect(s.isConnected) { "probe ended a live session" }
            expectEq(0, s.exec("true").exitCode, "exec after probes")
            println("    $r: probe rtt median ${fmt(median(rtts))} ms (${rtts.joinToString { fmt(it) }}), keepalivesSent ${sent0}→${s.keepalivesSent}")
            num("probe_${r}_rtt_ms", fmt(median(rtts)))
        } finally {
            s.close()
        }
        val f = SshSession.connect(spec(bed, rt, "consolu", listOf(bed.ed25519), keepaliveSec = 60))
        val d = AtomicReference<Disconnect?>()
        f.addDisconnectListener { d.set(it) }
        val rd = ShellReader(f.openShell("xterm-256color", 80, 24, 0, 0))
        rd.send("echo PID=\$PPID\n"); val pid = rd.waitFor(Regex("PID=(\\d+)")).groupValues[1]
        try {
            rd.send("kill -STOP \$PPID\n")
            Thread.sleep(300)
            val t0 = System.nanoTime()
            val alive = f.checkAliveNow(3_000)
            val ms = (System.nanoTime() - t0) / 1_000_000
            val until = System.currentTimeMillis() + 2_000
            while (d.get() == null && System.currentTimeMillis() < until) Thread.sleep(20)
            println("    $r: frozen server → probe=$alive after $ms ms, disconnect=${d.get()?.kind} ${d.get()?.error?.code}")
            num("probe_${r}_frozen_detect_ms", ms.toString())
            expect(!alive) { "probe said alive on a frozen server" }
            expect(ms in 2_900..6_000) { "probe gave up after $ms ms (want ~3000)" }
            expectEq(Disconnect.Kind.KEEPALIVE_TIMEOUT, d.get()?.kind, "disconnect kind")
            expect(!f.isConnected) { "still connected" }
        } finally {
            f.close()
            SshSession.connect(spec(bed, rt, "consolu", listOf(bed.ed25519))).use2 { c -> c.exec("kill -KILL $pid 2>/dev/null; true") }
        }
    }
}

/** sshd log lines (docker logs) mentioning [needle] in the last [sinceS] seconds, or -1 if docker isn't usable.
 *  1.0 (C20): the build brief §9 forbids any docker command on the bed host, so this is opt-in (CONSOLU_IT_DOCKER_LOGS=1) and
 *  returns -1 ("docker logs unavailable") by default; the route-test assertion then rests on its client-side checks. */
fun sshdLogCount(needle: String, sinceS: Int): Int = if (System.getenv("CONSOLU_IT_DOCKER_LOGS") != "1") -1 else try {
    val p = ProcessBuilder("docker", "logs", "--since", "${sinceS}s", "consolu-testbed-sshd").redirectErrorStream(true).start()
    val text = p.inputStream.bufferedReader().readText()
    if (p.waitFor() != 0) -1 else text.lines().count { it.contains(needle) }
} catch (_: Exception) {
    -1
}

fun routeTestTests(bed: Bed, rt: Route) {
    val r = rt.name.lowercase()
    T.check("$r.routetest.ok(no auth)") {
        val times = ArrayList<Double>()
        repeat(3) { i ->
            val res = RouteTest.run(if (rt == Route.DIRECT) bed.directHost else CF_HOST, if (rt == Route.DIRECT) bed.directPort else 22, transportFor(bed, rt))
            if (i == 0) {
                println("    $res")
                for (st in res.steps) println("      ${st.step}: ${st.status} ${st.detail ?: ""} ${st.elapsedMs?.let { "${it}ms" } ?: ""}")
            }
            expect(res.ok) { "not ok: ${res.error?.code} ${res.error?.message}" }
            expectEq(KNOWN_FP["ssh-ed25519"], res.hostKey?.fingerprint, "fp")
            expectEq("SSH-2.0-OpenSSH_10.3", res.sshBanner, "banner")
            expectEq(StepStatus.SKIPPED, res.steps.last().status, "AUTH skipped")
            expectEq(if (rt == Route.CF) 101 else null, res.accessHttpStatus, "access status")
            val want = if (rt == Route.CF) List(6) { StepStatus.OK } else listOf(StepStatus.OK, StepStatus.OK, StepStatus.SKIPPED, StepStatus.SKIPPED, StepStatus.OK, StepStatus.OK)
            expectEq(want, res.steps.take(6).map { it.status }, "step statuses")
            expect(res.transportMs != null && res.negotiated != null) { "transportMs/negotiated" }
            times.add(res.totalMs.toDouble())
        }
        num("routetest_total_ms_median_$r", fmt(median(times), 0))
        Thread.sleep(500)
        val n = sshdLogCount("route-test", 120)
        val pre = sshdLogCount("preauth", 120)
        println("    sshd log (last 120 s): lines naming user 'route-test' = ${if (n < 0) "docker logs unavailable" else n.toString()}; '[preauth]' lines = $pre (proves logging works)")
        if (n >= 0) expectEq(0, n, "the route test must not reach userauth")
    }
    if (rt == Route.CF) T.check("cf.routetest.no-credential→ACCESS failed") {
        val res = RouteTest.run(CF_HOST, 22, AccessTransportFactory(CF_HOST, AccessCredential.None))
        println("    $res")
        expect(!res.ok && res.error is AccessError.LoginRequired) { "got ${res.error}" }
        expectEq(listOf(StepStatus.OK, StepStatus.OK, StepStatus.OK, StepStatus.FAILED, StepStatus.NOT_REACHED, StepStatus.NOT_REACHED, StepStatus.SKIPPED), res.steps.map { it.status })
    }
    if (rt == Route.DIRECT) T.check("direct.routetest.refused-port→TCP failed") {
        val res = RouteTest.run("127.0.0.1", 1, TcpTransport.factory("127.0.0.1", 1))
        println("    $res")
        expectEq("refused", res.error?.code)
        expectEq(StepStatus.FAILED, res.steps[1].status, "TCP")
        expectEq(StepStatus.NOT_REACHED, res.steps[4].status, "SSH_BANNER")
    }
}

fun accessErrorTests(bed: Bed) {
    fun attempt(cred: AccessCredential): Throwable? {
        val steps = ArrayList<String>()
        val e = runCatching { SshSession.connect(spec(bed, Route.CF, "consolu", listOf(bed.ed25519), cred = cred, steps = steps)).close() }.exceptionOrNull()
        println("    ${cred.javaClass.simpleName}: ${e?.javaClass?.simpleName} code=${(e as? ConnectError)?.code} cfRay=${if ((e as? AccessError)?.cfRay != null) "present" else "none"} msg='${e?.message}' steps=${steps.joinToString(" → ")}")
        return e
    }
    // MUST-02: the real edge must pass the signed-metadata path (no unsigned fallback exists any more).
    T.check("cf.access.appInfo.signed-metadata-verified(live, no credential)") {
        val t0 = System.nanoTime()
        val head = AccessLogin.metadataFetcher(CF_HOST, 7_000)
        val raw = head.header("cf-access-metadata")
        val headMs = (System.nanoTime() - t0) / 1_000_000
        val t1 = System.nanoTime()
        val info = AccessLogin.appInfo(CF_HOST)
        val infoMs = (System.nanoTime() - t1) / 1_000_000
        println("    metadata HEAD status=${head.status} cf_access_metadata_len=${raw?.length ?: 0} (${headMs} ms); appInfo verified=${info.verified} team=${info.authDomain} aud_len=${info.aud.length} (${infoMs} ms)")
        num("cf_metadata_len", (raw?.length ?: 0).toString())
        expect(!raw.isNullOrBlank()) { "edge sent no cf-access-metadata header" }
        expect(info.verified) { "appInfo not verified" }
        expect(info.authDomain.endsWith(".cloudflareaccess.com")) { "team ${info.authDomain}" }
        expect(info.aud.isNotEmpty()) { "empty aud" }
        val a = AccessLogin.begin(CF_HOST) // full begin(): verified path → attempt (cancelled at once; nothing opened)
        expectEq(info.aud, a.aud, "begin() aud"); a.cancel()
    }
    T.check("cf.access.no-credential→login-required") {
        val e = attempt(AccessCredential.None)
        expect(e is AccessError.LoginRequired) { "got $e" }; expect((e as AccessError).cfRay != null) { "cfRay" }
    }
    T.check("cf.access.wrong-secret→token-rejected") {
        val e = attempt(AccessCredential.ServiceToken(bed.serviceTokenId, "0".repeat(64)))
        expect(e is AccessError.ServiceTokenRejected) { "got $e" }
    }
    T.check("cf.access.unknown-service-token→token-rejected") {
        val e = attempt(AccessCredential.ServiceToken("00000000000000000000000000000000.access", "0".repeat(64)))
        expect(e is AccessError.ServiceTokenRejected) { "got $e" }
    }
    T.check("cf.access.forged-app-token→login-required") {
        val b64 = Base64.getUrlEncoder().withoutPadding()
        val now = System.currentTimeMillis() / 1000
        val jwt = b64.encodeToString("""{"alg":"RS256","kid":"x"}""".toByteArray()) + "." +
            b64.encodeToString("""{"aud":["x"],"email":"nobody@example.com","exp":${now + 3600},"iat":$now}""".toByteArray()) + "." + b64.encodeToString(ByteArray(64))
        val e = attempt(AccessCredential.AppToken(jwt))
        expect(e is AccessError.LoginRequired) { "got $e" }
    }
}

// ---- BUG-03 (lane polish, Nov 11, 2026): PTY size from the UI thread ------------------------------------------------
// Android forbids socket writes on the main thread (StrictMode death-on-network → NetworkOnMainThreadException), and the
// terminal view calls resize() from the main thread (layout / attach). JSch's setPtySize swallows the exception, so the
// window-change never left the phone and the server kept the 80x24 pty-req size. The JVM has no StrictMode: this guard
// plays it — every write or flush on the thread named [FAKE_MAIN] throws, like ART does on the main thread.
const val FAKE_MAIN = "consolu-fake-main"

class MainThreadGuard(private val inner: StreamTransport) : StreamTransport {
    val blocked = java.util.concurrent.atomic.AtomicInteger()
    private fun guard() {
        if (Thread.currentThread().name == FAKE_MAIN) {
            blocked.incrementAndGet()
            throw RuntimeException("NetworkOnMainThreadException (simulated)")
        }
    }
    override val input: java.io.InputStream get() = inner.input
    override val output: java.io.OutputStream = object : java.io.OutputStream() {
        override fun write(b: Int) { guard(); inner.output.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { guard(); inner.output.write(b, off, len) }
        override fun flush() { guard(); inner.output.flush() }
        override fun close() = inner.output.close()
    }
    override val description: String get() = inner.description
    override val peerCloseCode: Int? get() = inner.peerCloseCode // wrappers forward it (fix4-rf F4-SHOULD-1)
    override val pingStats: com.lulabs.consolu.core.net.PingStats? get() = inner.pingStats
    override val edgeColo: String? get() = inner.edgeColo // 0.4 net04 (drops04 F2): wrappers forward it
    override fun setReadTimeoutMs(ms: Int) = inner.setReadTimeoutMs(ms)
    override fun close() = inner.close()
}

fun ptyMainThreadTests(bed: Bed, rt: Route) {
    val r = rt.name.lowercase()
    T.check("$r.pty.resize-from-main-thread(BUG-03)") {
        val guards = java.util.concurrent.CopyOnWriteArrayList<MainThreadGuard>()
        val base = transportFor(bed, rt)
        val sp = spec(bed, rt, "consolu", listOf(bed.ed25519)).copy(transport = TransportFactory { t, l -> MainThreadGuard(base.open(t, l)).also { guards.add(it) } })
        val main = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, FAKE_MAIN).apply { isDaemon = true } }
        try {
            SshSession.connect(sp).use2 { s ->
                // The app opens the pty-req before the view is measured (SessionRegistry: last known size, else 80x24).
                val sh = s.openShell("xterm-256color", 80, 24, 0, 0)
                val rd = ShellReader(sh)
                rd.send("echo READY-$((6*7))\n"); rd.waitFor(Regex("READY-42"))
                val callUs = ArrayList<Long>()
                fun resizeOnMain(c: Int, rows: Int) {
                    callUs.add(main.submit(java.util.concurrent.Callable {
                        val t0 = System.nanoTime(); sh.resize(c, rows, c * 22, rows * 46); (System.nanoTime() - t0) / 1000
                    }).get(5, TimeUnit.SECONDS))
                }
                // The window-change is sent off the calling thread, so it can trail a line typed right after: poll.
                fun waitSize(want: String): Int {
                    val end = System.currentTimeMillis() + 6_000
                    var tries = 0
                    var last = "?"
                    while (System.currentTimeMillis() < end) {
                        tries++
                        val m = rd.mark()
                        rd.send("echo SZ=\$(stty size)=\n")
                        last = rd.waitFor(Regex("SZ=(\\d+ \\d+)="), 10_000, m).groupValues[1]
                        if (last == want) return tries
                        Thread.sleep(100)
                    }
                    throw AssertionError("stty size = '$last', wanted '$want' (rows cols)")
                }
                expectEq(1, waitSize("24 80"), "pty-req size")
                resizeOnMain(49, 42)
                val t1 = waitSize("42 49")
                resizeOnMain(60, 20)
                val t2 = waitSize("20 60")
                // keyboard show/hide animates the view: a burst of sizes, the last one must win
                for (i in 0 until 20) resizeOnMain(40 + i, 15 + i % 5)
                resizeOnMain(57, 19)
                val t3 = waitSize("19 57")
                val m = rd.mark()
                rd.send("echo ALIVE-$((40+2))\n"); rd.waitFor(Regex("ALIVE-42"), 10_000, m)
                expect(s.isConnected) { "session dropped: ${s.disconnect}" }
                val blocked = guards.sumOf { it.blocked.get() }
                println("    resize() on the fake main thread: ${callUs.size} calls, max ${callUs.maxOrNull()} us; stty polls 42x49=$t1 20x60=$t2 burst=$t3; socket writes attempted on main=$blocked")
                num("pty_resize_main_call_us_max_$r", (callUs.maxOrNull() ?: -1).toString())
                expectEq(0, blocked, "socket writes attempted on the main thread")
                sh.close()
            }
        } finally {
            main.shutdownNow()
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// 0.2 lane conn-fix: SshSession.openRaw (contract core/ssh/RawChannel.kt) against the real test bed.

fun readAllBytes(input: java.io.InputStream, max: Int = 64 shl 20): ByteArray {
    val out = java.io.ByteArrayOutputStream(); val b = ByteArray(32768)
    while (out.size() < max) { val n = input.read(b, 0, b.size); if (n < 0) break; out.write(b, 0, n) }
    return out.toByteArray()
}

fun readFully(input: java.io.InputStream, n: Int): ByteArray {
    val b = ByteArray(n); var o = 0
    while (o < n) { val k = input.read(b, o, n - o); if (k < 0) throw java.io.EOFException("EOF after $o of $n"); o += k }
    return b
}

fun be32(b: ByteArray, o: Int = 0) = ((b[o].toInt() and 0xff) shl 24) or ((b[o + 1].toInt() and 0xff) shl 16) or ((b[o + 2].toInt() and 0xff) shl 8) or (b[o + 3].toInt() and 0xff)

class EndWatch(ch: com.lulabs.consolu.core.ssh.RawChannel) {
    val end = AtomicReference<com.lulabs.consolu.core.ssh.RawChannelEnd?>()
    val latch = CountDownLatch(1)
    init { ch.setOnClosed { end.set(it); latch.countDown() } }
    fun await(ms: Long = 10_000): com.lulabs.consolu.core.ssh.RawChannelEnd {
        expect(latch.await(ms, TimeUnit.MILLISECONDS)) { "channel end not reported within $ms ms" }
        return end.get()!!
    }
}

fun rawChannelTests(bed: Bed, rt: Route) {
    val r = rt.name.lowercase()
    if (!T.wants("$r.raw")) return
    val s = try {
        SshSession.connect(spec(bed, rt, "consolu", listOf(bed.ed25519)))
    } catch (e: Exception) {
        T.check("$r.raw.setup") { throw e }; return
    }
    s.use2 {
        val sh = s.openShell("xterm-256color", 80, 24, 0, 0)
        val rd = ShellReader(sh)
        rd.send("echo RAW-READY-$((2+3))\n"); rd.waitFor(Regex("RAW-READY-5"))
        T.check("$r.raw.sftp-init→version(3)+close-keeps-shell") {
            val t0 = System.nanoTime()
            val ch = s.openRaw(com.lulabs.consolu.core.ssh.RawChannelRequest.Subsystem("sftp"))
            val openMs = (System.nanoTime() - t0) / 1_000_000
            val w = EndWatch(ch)
            expectEq(1, s.rawChannelCount, "raw channels open")
            // SSH_FXP_INIT: uint32 length 5, byte 1, uint32 version 3.
            ch.output.write(byteArrayOf(0, 0, 0, 5, 1, 0, 0, 0, 3))
            val len = be32(readFully(ch.input, 4))
            val body = readFully(ch.input, len)
            expectEq(2, body[0].toInt(), "SSH_FXP_VERSION")
            expectEq(3, be32(body, 1), "server SFTP version")
            println("    sftp channel open ${openMs} ms; VERSION packet ${len} B")
            num("raw_sftp_open_ms_$r", openMs.toString())
            ch.close(); ch.close()
            val e = w.await()
            expect(!e.connectionLost) { "a channel close is not a connection loss" }
            expect(!ch.isOpen) { "isOpen after close" }
            expectEq(0, s.rawChannelCount, "raw channels after close")
            expect(s.isConnected) { "connection must survive a channel close" }
            val m = rd.mark(); rd.send("echo SHELL-STILL-$((6*7))\n"); rd.waitFor(Regex("SHELL-STILL-42"), 15_000, m)
        }
        T.check("$r.raw.exec-streams+exit-status") {
            val ch = s.openRaw(com.lulabs.consolu.core.ssh.RawChannelRequest.Exec("printf abc; printf err 1>&2; exit 3"))
            val w = EndWatch(ch)
            val out = String(readAllBytes(ch.input))
            val e = w.await()
            val err = String(readAllBytes(ch.stderr))
            expectEq("abc", out); expectEq("err", err, "stderr kept apart"); expectEq(3, e.exitStatus); expectEq(3, ch.exitStatus)
            expect(!e.connectionLost) { "normal end" }
        }
        T.check("$r.raw.half-close(stdout closed first, end later)") {
            val ch = s.openRaw(com.lulabs.consolu.core.ssh.RawChannelRequest.Exec("exec 1>&-; sleep 1; echo late 1>&2; exit 5"))
            val w = EndWatch(ch)
            val t0 = System.nanoTime()
            expectEq(0, readAllBytes(ch.input).size, "stdout EOF")
            val eofMs = (System.nanoTime() - t0) / 1_000_000
            val e = w.await()
            val endMs = (System.nanoTime() - t0) / 1_000_000
            println("    stdout EOF after $eofMs ms, channel end after $endMs ms")
            expectEq(5, e.exitStatus); expectEq("late\n", String(readAllBytes(ch.stderr)))
            expect(endMs >= 800) { "the end must wait for the channel close, not the stdout EOF ($endMs ms)" }
        }
        T.check("$r.raw.refused-subsystem→ChannelFailed") {
            val err = try { s.openRaw(com.lulabs.consolu.core.ssh.RawChannelRequest.Subsystem("consolu-no-such-subsystem")); null } catch (e: SshError) { e }
            expect(err is SshError.ChannelFailed) { "expected ChannelFailed, got $err" }
            expectEq("channel_failed", err!!.code)
            expect(s.isConnected) { "a refused channel must not end the connection" }
            expectEq(0, s.rawChannelCount)
        }
        T.check("$r.raw.echo-1MiB+8MiB-down") {
            val ch = s.openRaw(com.lulabs.consolu.core.ssh.RawChannelRequest.Exec("head -c 1048576"))
            val data = ByteArray(1 shl 20) { i -> ((i * 31 + (i ushr 9)) and 0xff).toByte() }
            val wr = Thread { var o = 0; while (o < data.size) { val n = minOf(40_000, data.size - o); ch.output.write(data, o, n); o += n } }
            val t0 = System.nanoTime(); wr.start()
            val back = readAllBytes(ch.input)
            wr.join(30_000)
            val echoS = (System.nanoTime() - t0) / 1e9
            expect(back.contentEquals(data)) { "echo damaged: ${back.size} B back" }
            ch.close()
            // One 8 MiB download (= the stdout pipe cap) — correctness, not a benchmark: lane sftp-spike owns throughput numbers and
            // runs its chains on the same test bed, so keep this short.
            val rates = ArrayList<Double>()
            repeat(1) {
                val d = s.openRaw(com.lulabs.consolu.core.ssh.RawChannelRequest.Exec("head -c 8388608 /dev/zero"))
                val t1 = System.nanoTime()
                var total = 0L; val b = ByteArray(65536)
                while (true) { val n = d.input.read(b, 0, b.size); if (n < 0) break; total += n }
                val sec = (System.nanoTime() - t1) / 1e9
                expectEq(8_388_608L, total, "bytes down")
                rates.add(total / 1e6 / sec)
                d.close()
            }
            println("    1 MiB echo ${fmt(echoS, 2)} s; 8 MiB down MB/s ${rates.map { fmt(it, 2) }}")
            num("raw_down8_MBps_$r", fmt(median(rates), 2))
        }
        T.check("$r.raw.connection-close→connectionLost") {
            val ch = s.openRaw(com.lulabs.consolu.core.ssh.RawChannelRequest.Subsystem("sftp"))
            val w = EndWatch(ch)
            sh.close()
            s.close()
            val e = w.await()
            expect(e.connectionLost) { "connectionLost on a session close" }
            expectEq(-1, ch.input.read(), "input at EOF")
            expect(!ch.isOpen) { "isOpen" }
            val again = try { s.openRaw(com.lulabs.consolu.core.ssh.RawChannelRequest.Subsystem("sftp")); null } catch (e: SshError) { e }
            expect(again != null) { "openRaw on a closed session must throw" }
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// 0.2 conn-fix, gap 9 (SHIP_REPORT_0.1): who pings whom on an idle session, and does it survive? Only with --gap9-s N.
// A = the app's defaults (SSH keepalive 30 s, 3 missed); B = SSH keepalive OFF (only the edge's WebSocket pings keep it).
// A row every 30 s with each session's diagnostics(); at the end a command must echo on both.
fun gap9Probe(bed: Bed, rt: Route, seconds: Long) {
    val r = rt.name.lowercase()
    T.check("gap9.$r.idle-${seconds}s(A keepalive 30s, B keepalive off)") {
        val a = SshSession.connect(spec(bed, rt, "consolu", listOf(bed.ed25519), keepaliveSec = 30))
        val b = SshSession.connect(spec(bed, rt, "consolu", listOf(bed.ed25519), keepaliveSec = 0))
        a.use2 { _ ->
            b.use2 { _ ->
                val sa = a.openShell("xterm-256color", 80, 24, 0, 0); val ra = ShellReader(sa)
                val sb = b.openShell("xterm-256color", 80, 24, 0, 0); val rb = ShellReader(sb)
                ra.send("echo G9A-$((3*3))\n"); ra.waitFor(Regex("G9A-9"))
                rb.send("echo G9B-$((4*4))\n"); rb.waitFor(Regex("G9B-16"))
                val t0 = System.nanoTime()
                fun el() = (System.nanoTime() - t0) / 1_000_000_000
                while (el() < seconds) {
                    Thread.sleep(minOf(30_000L, (seconds - el()) * 1000 + 50))
                    println("    t=${el()}s A[${if (a.isConnected) "up" else "DOWN"}] ${a.diagnostics()} | B[${if (b.isConnected) "up" else "DOWN"}] ${b.diagnostics()}")
                    if (!a.isConnected && !b.isConnected) break
                }
                val idle = el()
                expect(a.isConnected) { "A (keepalive 30 s) dropped while idle after ${idle}s: ${a.disconnect}" }
                expect(b.isConnected) { "B (keepalive off) dropped while idle after ${idle}s: ${b.disconnect}" }
                val ma = ra.mark(); ra.send("echo G9A-BACK-$((5*5))\n"); ra.waitFor(Regex("G9A-BACK-25"), 15_000, ma)
                val mb = rb.mark(); rb.send("echo G9B-BACK-$((6*6))\n"); rb.waitFor(Regex("G9B-BACK-36"), 15_000, mb)
                val pa = a.pingStats; val pb = b.pingStats
                num("gap9_${r}_idle_s", idle.toString())
                num("gap9_${r}_A_keepalives", a.keepalivesSent.toString())
                num("gap9_${r}_A_max_inbound_gap_ms", a.maxInboundGapMs.toString())
                num("gap9_${r}_B_keepalives", b.keepalivesSent.toString())
                num("gap9_${r}_B_max_inbound_gap_ms", b.maxInboundGapMs.toString())
                if (pa != null) { num("gap9_${r}_A_ws_pings", pa.count.toString()); num("gap9_${r}_A_max_ping_gap_ms", pa.maxGapMs.toString()) }
                if (pb != null) { num("gap9_${r}_B_ws_pings", pb.count.toString()); num("gap9_${r}_B_max_ping_gap_ms", pb.maxGapMs.toString()) }
                expectEq(0, b.keepalivesSent, "B sends no SSH keepalives")
            }
        }
    }
}
