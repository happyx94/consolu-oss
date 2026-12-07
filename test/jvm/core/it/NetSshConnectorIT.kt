package com.lulabs.consolu.service

import com.lulabs.consolu.core.keys.KeyImportResult
import com.lulabs.consolu.core.keys.KeyMaterial
import com.lulabs.consolu.core.model.KeyType
import com.lulabs.consolu.core.keys.SshKeys
import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.Json
import com.lulabs.consolu.core.model.JsonObj
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.core.net.StreamTransport
import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.data.CfIdentityStore
import com.lulabs.consolu.data.HostStore
import com.lulabs.consolu.data.KnownHostsStore
import com.lulabs.consolu.data.Notifier
import com.lulabs.consolu.data.SettingsStore
import com.lulabs.consolu.data.SoftwareVaultCipher
import com.lulabs.consolu.data.SshKeyStore
import com.lulabs.consolu.data.Vault
import com.lulabs.consolu.term.TerminalExit
import com.lulabs.consolu.term.TerminalTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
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

/**
 * Lu Labs (Consolu) integration tests: NetSshConnector (app-core) + core/ssh, core/net, core/cf (lane net) against the
 * lane-testbed server. Runs ON the bed host only (tools/core_it.sh): Direct = 127.0.0.1:2222, Access =
 * ssh-test.example.com (CONSOLU_IT_CF_HOST) with an Access service token from the secrets dir. Test credentials are read at run time from
 * the bed host's ~/consolu-testbed/secrets/ (never copied into the tree) and never printed.
 */
object Testbed {
    val secrets = File(System.getenv("CONSOLU_TESTBED_SECRETS") ?: (System.getProperty("user.home") + "/consolu-testbed/secrets"))
    const val HOST = "127.0.0.1"
    const val PORT = 2222
    val CF_HOST: String = System.getenv("CONSOLU_IT_CF_HOST") ?: "ssh-test.example.com"

    /** Public host-key fingerprints of the bed (CONSOLU_IT_BED_FPS). */
    val HOST_FPS: Set<String> by lazy { itPins("CONSOLU_IT_BED_FPS").values.toSet() }

    /** Client key fingerprints by file name (CONSOLU_IT_CLIENT_FPS). */
    val CLIENT_FPS: Map<String, String> by lazy { itPins("CONSOLU_IT_CLIENT_FPS") }

    /** Imported through SshKeys exactly like the app's key import (→ the unencrypted openssh-v1 bytes the Vault holds). */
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

    fun password(): CharArray {
        val raw = File(secrets, "consolupw.pass").readBytes()
        try {
            var n = raw.size
            while (n > 0 && (raw[n - 1] == '\n'.code.toByte() || raw[n - 1] == '\r'.code.toByte())) n--
            return String(raw, 0, n, Charsets.UTF_8).toCharArray()
        } finally {
            raw.fill(0)
        }
    }

    fun serviceToken(badSecret: Boolean = false): AccessSecret.ServiceToken {
        val o = JsonObj(Json.parseObject(File(secrets, "cf_service_token.json").readText()))
        val secret = if (badSecret) "consolu-it-not-the-secret" else o.str("client_secret")
        return AccessSecret.ServiceToken(o.str("client_id").toCharArray(), secret.toCharArray())
    }

    fun direct(user: String, auth: HostAuth, port: Int = PORT) =
        Host(id = "it-$user", name = "", hostname = HOST, port = port, username = user, auth = auth)

    fun viaAccess(auth: HostAuth) = Host(
        id = "it-cf", name = "", hostname = CF_HOST, port = 22, username = "consolu", auth = auth,
        route = Route.CloudflareAccess(CF_HOST, AccessAuth.ServiceToken("it-token")),
    )

    /** Types [line] into the shell and returns everything read until the channel closes (the line must end the shell). */
    fun runToExit(t: TerminalTransport, line: String, timeoutMs: Long = 20_000): Pair<String, TerminalExit> {
        val exits = LinkedBlockingQueue<TerminalExit>()
        t.setClosedListener { exits.add(it) }
        val out = ByteArrayOutputStream()
        val reader = Thread {
            val buf = ByteArray(8192)
            try {
                while (true) {
                    val n = t.input.read(buf)
                    if (n < 0) break
                    synchronized(out) { out.write(buf, 0, n) }
                }
            } catch (_: Exception) {
            }
        }
        reader.isDaemon = true
        reader.start()
        t.output.write((line + "\n").toByteArray())
        t.output.flush()
        reader.join(timeoutMs)
        val exit = exits.poll(5, TimeUnit.SECONDS) ?: throw AssertionError("no TerminalExit within 5 s; output: " + synchronized(out) { out.toString("UTF-8").takeLast(300) })
        return synchronized(out) { out.toString("UTF-8") } to exit
    }
}

/** Scripted answers; records the order of callbacks (never the secret values). */
class ScriptedCallbacks(
    var verdict: HostKeyVerdict = HostKeyVerdict.ACCEPT,
    val key: KeyMaterial? = null,
    passwords: List<CharArray?> = emptyList(),
    val access: (Boolean) -> AccessSecret? = { null },
) : ConnectCallbacks {
    val events = CopyOnWriteArrayList<String>()
    private val queue = ArrayDeque(passwords)

    @Volatile
    var seenFingerprint: String? = null

    @Volatile
    var seenKeyType: String? = null

    override fun verifyHostKey(keyType: String, publicKeyBlob: ByteArray): HostKeyVerdict {
        events += "hostkey"
        seenKeyType = keyType
        seenFingerprint = KnownHostsStore.fingerprintOf(publicKeyBlob)
        return verdict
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
        return synchronized(queue) { if (queue.isEmpty()) null else queue.removeFirst() }
    }

    override fun keyboardInteractive(name: String, instruction: String, prompts: List<KiPrompt>): List<CharArray>? {
        events += "ki(${prompts.size})"
        return null
    }

    override fun accessCredential(accessHostname: String, rejected: Boolean): AccessSecret? {
        events += "access(rejected=$rejected)"
        return access(rejected)
    }
}

/** RFC 6761 special-use name: guaranteed not to resolve anywhere (no real host is ever contacted). */
const val RC3_MISSING_NAME = "consolu-check.invalid"

class NetSshConnectorIT {
    private val noCancel = CancelCheck { false }

    private fun req(h: Host) = ConnectRequest(h, KnownHost.idFor(h), keepAliveSec = 0)

    private fun expectFailure(cause: FailureCause, block: () -> Unit): ConnectFailure {
        try {
            block()
        } catch (e: ConnectFailure) {
            assertEquals("cause (message: ${e.message})", cause, e.reason)
            return e
        }
        fail("expected ConnectFailure $cause")
        throw IllegalStateException()
    }

    private fun keyLogin(file: String) {
        val m = Testbed.key(file)
        assertEquals("imported fingerprint of $file", Testbed.CLIENT_FPS[file], m.fingerprint)
        val cb = ScriptedCallbacks(key = m)
        val c = NetSshConnector.connect(req(Testbed.direct("consolu", HostAuth.Key("k"))), cb, noCancel)
        try {
            assertTrue(c.isOpen)
            assertEquals("publickey", c.serverInfo[ServerInfoKeys.AUTH_METHOD])
            assertTrue("host key ${cb.seenFingerprint}", cb.seenFingerprint in Testbed.HOST_FPS)
            assertEquals(cb.seenFingerprint, c.serverInfo[ServerInfoKeys.FINGERPRINT])
            assertEquals(listOf("key", "hostkey"), cb.events.toList())
        } finally {
            c.close()
            m.wipe()
        }
    }

    /** SHOULD-02: the network-change probe on a live connection is one keepalive round trip → true, connection stays up. */
    @Test fun checkAliveProbesALiveConnection() {
        val m = Testbed.key("id_ed25519")
        val cb = ScriptedCallbacks(key = m)
        val c = NetSshConnector.connect(req(Testbed.direct("consolu", HostAuth.Key("k"))), cb, noCancel)
        try {
            val t0 = System.nanoTime()
            assertTrue("checkAlive on a live connection", c.checkAlive())
            val ms = (System.nanoTime() - t0) / 1_000_000
            println("NUM core.it.checkAlive.ms=$ms")
            assertTrue("probe took $ms ms", ms < NetSshConnector.PROBE_REPLY_MS)
            assertTrue(c.isOpen)
            assertEquals(0, c.exec("true", 10_000).exitCode)
        } finally {
            c.close()
            m.wipe()
        }
    }

    @Test fun ed25519KeyShellEchoAndExitStatus() {
        val m = Testbed.key("id_ed25519")
        val cb = ScriptedCallbacks(key = m)
        val c = NetSshConnector.connect(req(Testbed.direct("consolu", HostAuth.Key("k"))), cb, noCancel)
        try {
            val si = c.serverInfo
            assertTrue(si[ServerInfoKeys.SERVER_VERSION]!!, si[ServerInfoKeys.SERVER_VERSION]!!.contains("OpenSSH_10.3"))
            for (k in listOf(ServerInfoKeys.HOST_KEY_TYPE, ServerInfoKeys.KEX, ServerInfoKeys.CIPHER, ServerInfoKeys.ROUTE, ServerInfoKeys.CONNECT_MS)) {
                assertNotNull("serverInfo[$k]", si[k])
            }
            assertNull("no shell yet → no latency figure", si[ServerInfoKeys.SHELL_OPEN_MS])
            val t = c.openShell(ShellRequest(cols = 100, rows = 30))
            val lat = c.serverInfo[ServerInfoKeys.SHELL_OPEN_MS]
            assertTrue("shell.open.ms = $lat", lat != null && lat.toLong() in 0..20_000)
            // `stty size` (POSIX; the Alpine testbed has no tput) prints "<rows> <cols>" of the PTY
            val (out, exit) = Testbed.runToExit(t, "echo consolu-\$((6*7)) size=\$(stty size); exit 3")
            assertTrue("output: ${out.takeLast(200)}", out.contains("consolu-42"))
            assertTrue("PTY 30x100: ${out.takeLast(200)}", out.contains("size=30 100"))
            assertEquals(TerminalExit.Kind.EXITED, exit.kind)
            assertEquals(3, exit.exitStatus)
        } finally {
            c.close()
            m.wipe()
        }
    }

    /**
     * exec over the live connection + SshKeys.installCommand end to end. The install runs with HOME set to a fresh
     * mktemp dir on the testbed (removed afterwards), so the testbed user's real ~/.ssh/authorized_keys is untouched.
     * The key is a throwaway generated here; nothing is written to the tree.
     */
    @Test fun execRunsOnSameLoginAndInstallCommandIsIdempotent() {
        val m = Testbed.key("id_ed25519")
        val cb = ScriptedCallbacks(key = m)
        val c = NetSshConnector.connect(req(Testbed.direct("consolu", HostAuth.Key("k"))), cb, noCancel)
        val throwaway = SshKeys.generate(KeyType.ED25519, "consolu@it")
        try {
            val r = c.exec("echo consolu-\$((6*7)); echo err >&2; exit 4", 15_000)
            assertEquals("consolu-42\n", r.stdoutText()); assertEquals("err\n", r.stderrText())
            assertEquals(4, r.exitCode); assertFalse(r.ok); assertFalse(r.timedOut)
            val cmd = SshKeys.installCommand(throwaway.publicLine)
            val script = "d=\$(mktemp -d) || exit 9; " +
                "HOME=\"\$d\" $cmd; HOME=\"\$d\" $cmd; " +
                "echo lines=\$(wc -l < \"\$d/.ssh/authorized_keys\"); " +
                "echo modes=\$(stat -c %a \"\$d/.ssh\")/\$(stat -c %a \"\$d/.ssh/authorized_keys\"); " +
                "grep -c consolu@it \"\$d/.ssh/authorized_keys\"; rm -rf \"\$d\""
            val i = c.exec(script, 15_000)
            val out = i.stdoutText()
            assertEquals("install exit (stderr: ${i.stderrText()})", 0, i.exitCode)
            assertTrue(out, out.contains("consolu: key installed\n"))
            assertTrue(out, out.contains("consolu: key already installed\n"))
            assertTrue(out, out.contains("lines=1\n"))
            assertTrue(out, out.contains("modes=700/600\n"))
            // one exec channel per call, the login stays up and a shell still opens afterwards
            assertTrue(c.isOpen)
            assertEquals("publickey", c.serverInfo[ServerInfoKeys.AUTH_METHOD])
        } finally {
            throwaway.wipe()
            c.close()
            m.wipe()
        }
    }

    @Test fun rsa4096KeyLogin() = keyLogin("id_rsa4096")

    @Test fun ecdsa256KeyLogin() = keyLogin("id_ecdsa256")

    @Test fun hostKeyRejectedStopsBeforeAuth() {
        val cb = ScriptedCallbacks(verdict = HostKeyVerdict.REJECT, key = Testbed.key("id_ed25519"))
        expectFailure(FailureCause.HOST_KEY_REJECTED) { NetSshConnector.connect(req(Testbed.direct("consolu", HostAuth.Key("k"))), cb, noCancel) }
        assertEquals(listOf("key", "hostkey"), cb.events.toList())
    }

    @Test fun hostKeyMismatchIsHardStop() {
        val cb = ScriptedCallbacks(verdict = HostKeyVerdict.MISMATCH, key = Testbed.key("id_ed25519"))
        expectFailure(FailureCause.HOST_KEY_CHANGED) { NetSshConnector.connect(req(Testbed.direct("consolu", HostAuth.Key("k"))), cb, noCancel) }
    }

    @Test fun unknownKeyIsAuthFailedWithoutPasswordAsk() {
        val fresh = SshKeys.generate(KeyType.ED25519, "consolu-it")
        val cb = ScriptedCallbacks(key = fresh)
        expectFailure(FailureCause.AUTH_FAILED) { NetSshConnector.connect(req(Testbed.direct("consolu", HostAuth.Key("k"))), cb, noCancel) }
        assertFalse(cb.events.toString(), cb.events.any { it.startsWith("password") })
        fresh.wipe()
    }

    @Test fun savedPasswordLogsInWithoutRetry() {
        val cb = ScriptedCallbacks(passwords = listOf(Testbed.password()))
        val c = NetSshConnector.connect(req(Testbed.direct("consolupw", HostAuth.Password("ref"))), cb, noCancel)
        try {
            assertTrue(c.serverInfo[ServerInfoKeys.AUTH_METHOD] in setOf("password", "keyboard-interactive"))
            assertEquals(listOf("password(retry=false)", "hostkey"), cb.events.toList())
        } finally {
            c.close()
        }
    }

    @Test fun askEveryTimeAsksPasswordAfterHostKey() {
        val cb = ScriptedCallbacks(passwords = listOf(Testbed.password()))
        val c = NetSshConnector.connect(req(Testbed.direct("consolupw", HostAuth.AskEveryTime)), cb, noCancel)
        try {
            assertEquals(listOf("hostkey", "password(retry=false)"), cb.events.toList())
            val (out, exit) = Testbed.runToExit(c.openShell(ShellRequest(80, 24)), "echo pw-\$((40+2)); exit")
            assertTrue(out.takeLast(200), out.contains("pw-42"))
            assertEquals(0, exit.exitStatus)
        } finally {
            c.close()
        }
    }

    @Test fun wrongPasswordThenRightOne() {
        val cb = ScriptedCallbacks(passwords = listOf("consolu-it-wrong".toCharArray(), Testbed.password()))
        val c = NetSshConnector.connect(req(Testbed.direct("consolupw", HostAuth.AskEveryTime)), cb, noCancel)
        c.close()
        assertEquals(listOf("password(retry=false)", "password(retry=true)"), cb.events.filter { it.startsWith("password") })
    }

    @Test fun threeWrongPasswordsStop() {
        val wrong = List(5) { "consolu-it-wrong-$it".toCharArray() }
        val cb = ScriptedCallbacks(passwords = wrong)
        expectFailure(FailureCause.AUTH_FAILED) { NetSshConnector.connect(req(Testbed.direct("consolupw", HostAuth.AskEveryTime)), cb, noCancel) }
        assertEquals(cb.events.toString(), NetSshConnector.MAX_PASSWORD_TRIES, cb.events.count { it.startsWith("password") })
    }

    @Test fun cancelledPasswordIsAuthCancelled() {
        val cb = ScriptedCallbacks(passwords = listOf(null))
        expectFailure(FailureCause.AUTH_CANCELLED) { NetSshConnector.connect(req(Testbed.direct("consolupw", HostAuth.AskEveryTime)), cb, noCancel) }
    }

    @Test fun refusedPortIsUnreachable() {
        val cb = ScriptedCallbacks(key = Testbed.key("id_ed25519"))
        val e = expectFailure(FailureCause.UNREACHABLE) { NetSshConnector.connect(req(Testbed.direct("consolu", HostAuth.Key("k"), port = 1)), cb, noCancel) }
        assertFalse(cb.events.contains("hostkey"))
        assertEquals("raw net code for the UI (ui-wire REQUEST 2)", "refused", e.netCode)
    }

    /**
     * rc3-fix: a name that can't exist (RFC 6761 `.invalid`, never resolvable, no network target) → the real Dialer lookup
     * fails → net code "dns" → FailureCause.DNS with netCode "dns" → the "this address doesn't exist yet" card (online).
     */
    @Test fun nonexistentNameIsDnsWithNetCode() {
        val cb = ScriptedCallbacks(key = Testbed.key("id_ed25519"))
        val h = Testbed.direct("consolu", HostAuth.Key("k")).copy(hostname = RC3_MISSING_NAME, port = 22)
        val e = expectFailure(FailureCause.DNS) { NetSshConnector.connect(req(h), cb, noCancel) }
        assertEquals("raw net code", "dns", e.netCode)
        assertFalse("no host key before a lookup", cb.events.contains("hostkey"))
        assertEquals(ErrorCard.ADDRESS_MISSING_DIRECT, ErrorCards.pick(e.reason, e.netCode, accessRoute = false) { true })
        assertEquals(ErrorCard.OFFLINE, ErrorCards.pick(e.reason, e.netCode, accessRoute = false) { false })
    }

    /** Same through the Cloudflare Access route (the lookup of the Access hostname fails before any request is sent). */
    @Test fun nonexistentAccessNameIsDnsWithNetCode() {
        val cb = ScriptedCallbacks(key = Testbed.key("id_ed25519"),
            access = { _ -> AccessSecret.ServiceToken("rc3-it-dummy-id".toCharArray(), "rc3-it-dummy-not-a-secret".toCharArray()) })
        val h = Host(id = "it-missing", name = "", hostname = RC3_MISSING_NAME, port = 22, username = "consolu", auth = HostAuth.Key("k"),
            route = Route.CloudflareAccess(RC3_MISSING_NAME, AccessAuth.ServiceToken("it-token")))
        val e = expectFailure(FailureCause.DNS) { NetSshConnector.connect(req(h), cb, noCancel) }
        assertEquals("raw net code", "dns", e.netCode)
        assertFalse(cb.events.contains("hostkey"))
        assertEquals(ErrorCard.ADDRESS_MISSING_ACCESS, ErrorCards.pick(e.reason, e.netCode, accessRoute = true) { true })
    }

    @Test fun tmuxAutoAttachRunsTmux() {
        val cb = ScriptedCallbacks(key = Testbed.key("id_ed25519"))
        val c = NetSshConnector.connect(req(Testbed.direct("consolu", HostAuth.Key("k"))), cb, noCancel)
        try {
            val name = "consolu-it-${System.nanoTime() % 100000}"
            val t = c.openShell(ShellRequest(100, 30, command = SessionRegistry.tmuxCommand(name)))
            // Inside tmux: print a marker, then end the tmux session (which ends the channel).
            val (out, exit) = Testbed.runToExit(t, "echo in-tmux-\$TMUX_PANE-\$((5*5)); tmux kill-session -t $name")
            assertTrue("tmux output: ${out.takeLast(300)}", out.contains("in-tmux-%") && out.contains("-25"))
            assertEquals(TerminalExit.Kind.EXITED, exit.kind)
        } finally {
            c.close()
        }
    }

    @Test fun userCloseDoesNotFireDisconnect() {
        val cb = ScriptedCallbacks(key = Testbed.key("id_ed25519"))
        val c = NetSshConnector.connect(req(Testbed.direct("consolu", HostAuth.Key("k"))), cb, noCancel)
        val fired = LinkedBlockingQueue<Any>()
        c.setDisconnectListener { fired.add(it ?: "clean") }
        c.close()
        assertEquals(null, fired.poll(1500, TimeUnit.MILLISECONDS))
        assertFalse(c.isOpen)
    }

    @Test fun accessServiceTokenRoute() {
        val m = Testbed.key("id_ed25519")
        val cb = ScriptedCallbacks(key = m, access = { rejected -> if (rejected) null else Testbed.serviceToken() })
        val c = NetSshConnector.connect(req(Testbed.viaAccess(HostAuth.Key("k"))), cb, noCancel)
        try {
            assertTrue("host key via Access ${cb.seenFingerprint}", cb.seenFingerprint in Testbed.HOST_FPS)
            assertEquals(listOf("access(rejected=false)", "key", "hostkey"), cb.events.toList())
            val (out, exit) = Testbed.runToExit(c.openShell(ShellRequest(80, 24)), "echo cf-\$((6*7)); exit 4")
            assertTrue(out.takeLast(200), out.contains("cf-42"))
            assertEquals(4, exit.exitStatus)
        } finally {
            c.close()
            m.wipe()
        }
    }

    @Test fun badServiceTokenGetsOneFreshAskThenDenied() {
        val cb = ScriptedCallbacks(key = Testbed.key("id_ed25519"), access = { rejected -> if (rejected) null else Testbed.serviceToken(badSecret = true) })
        expectFailure(FailureCause.ACCESS_DENIED) { NetSshConnector.connect(req(Testbed.viaAccess(HostAuth.Key("k"))), cb, noCancel) }
        assertEquals(listOf("access(rejected=false)", "key", "access(rejected=true)"), cb.events.toList())
    }

    // ------------------------------------------------------------------------------- RC3-09 (fix4-flow)

    /**
     * RC3-09: the key-only check. consolupw (PubkeyAuthentication no) refuses the key → AUTH_NO_METHOD / AUTH_FAILED and the
     * password is never asked for or sent (no "password" callback, though one is queued); consolu with its authorized key
     * → signed in, Direct and over Cloudflare Access with the service token.
     */
    @Test fun keyOnlyCheckRefusedForPasswordOnlyUserAndAcceptedForKeyUser() {
        val pwOnly = ScriptedCallbacks(key = Testbed.key("id_ed25519"), passwords = listOf(Testbed.password()))
        val h = Testbed.direct("consolupw", HostAuth.Key("k"))
        val e = try {
            NetSshConnector.connect(ConnectRequest(h, KnownHost.idFor(h), keepAliveSec = 0, keyOnly = true), pwOnly, noCancel).close()
            fail("consolupw must refuse a key"); throw IllegalStateException()
        } catch (f: ConnectFailure) { f }
        assertTrue("refused, not another failure: ${e.reason} ${e.message}", e.reason == FailureCause.AUTH_NO_METHOD || e.reason == FailureCause.AUTH_FAILED)
        assertFalse("the password is never asked for: ${pwOnly.events}", pwOnly.events.any { it.startsWith("password") || it.startsWith("ki(") })
        pwOnly.key?.wipe()

        val ok = ScriptedCallbacks(key = Testbed.key("id_ed25519"))
        val hk = Testbed.direct("consolu", HostAuth.Key("k"))
        NetSshConnector.connect(ConnectRequest(hk, KnownHost.idFor(hk), keepAliveSec = 0, keyOnly = true), ok, noCancel).close()
        assertTrue(ok.events.toString(), ok.events.contains("hostkey") && ok.events.contains("key"))
        ok.key?.wipe()

        val viaCf = ScriptedCallbacks(key = Testbed.key("id_ed25519"), access = { _ -> Testbed.serviceToken() })
        val ha = Testbed.viaAccess(HostAuth.Key("k"))
        NetSshConnector.connect(ConnectRequest(ha, KnownHost.idFor(ha), keepAliveSec = 0, keyOnly = true), viaCf, noCancel).close()
        assertTrue(viaCf.events.toString(), viaCf.events.contains("access(rejected=false)") && viaCf.events.contains("key"))
        viaCf.key?.wipe()
    }

    // ------------------------------------------------------------------------------- RC3-10 (fix4-flow)

    /** A StreamTransport over a plain loopback socket (setReadTimeoutMs = soTimeout, like net's TcpTransport). */
    private class SocketTransport(val s: java.net.Socket) : StreamTransport {
        override val input: java.io.InputStream = s.getInputStream()
        override val output: java.io.OutputStream = s.getOutputStream()
        override val description = "loopback"
        override fun setReadTimeoutMs(ms: Int) { s.soTimeout = ms }
        override fun close() = s.close()
    }

    private fun readN(i: java.io.InputStream, n: Int): String {
        val b = ByteArray(n); var got = 0
        while (got < n) { val k = i.read(b, got, n - got); if (k < 0) break; got += k }
        return String(b, 0, got, Charsets.US_ASCII)
    }

    /**
     * RC3-10: the prompt watcher. Data that arrives while a prompt is open is buffered and served first, in order, after
     * the prompt closes; reads then go straight to the socket again; a read timeout set while it pumps still fires
     * (SocketTimeoutException, nothing lost); EOF while a prompt is open reaches the watcher at once; and a connect with
     * no prompt (or a callback that returns within the arm delay) never starts a pump.
     */
    @Test fun promptWatchTransportBuffersHandsBackAndSeesEof() {
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { ss ->
            val client = java.net.Socket(java.net.InetAddress.getLoopbackAddress(), ss.localPort)
            val server = ss.accept()
            val w = PromptWatchTransport(SocketTransport(client))
            val so = server.getOutputStream()
            // quick callback (< arm delay): no pump
            w.watch(300) { fail("not dead") }
            w.unwatch()
            Thread.sleep(400)
            assertEquals("no pump for a callback that returned at once", 0, w.pumpsStarted)
            so.write("abc".toByteArray()); so.flush()
            assertEquals("abc", readN(w.input, 3))
            // a prompt stays open: the pump reads; nothing is lost when it hands back
            val dead = java.util.concurrent.atomic.AtomicReference<String?>(null)
            w.watch(50) { e -> dead.set("dead:" + (e?.javaClass?.simpleName ?: "eof")) }
            Thread.sleep(300)
            assertEquals(1, w.pumpsStarted)
            so.write("def".toByteArray()); so.flush()
            Thread.sleep(200)
            w.setReadTimeoutMs(300)
            w.unwatch()
            assertEquals("buffered bytes first, in order", "def", readN(w.input, 3))
            so.write("ghi".toByteArray()); so.flush()
            assertEquals("direct again after the hand-back", "ghi", readN(w.input, 3))
            // the read timeout still applies (nothing to read) — on the socket path
            val t0 = System.nanoTime()
            try { w.input.read(ByteArray(4)); fail("expected a read timeout") } catch (_: java.net.SocketTimeoutException) { }
            assertTrue("timeout honoured", (System.nanoTime() - t0) / 1_000_000 in 200..3_000)
            // …and while the pump owns the stream
            w.watch(0) { e -> dead.set("dead:" + (e?.javaClass?.simpleName ?: "eof")) }
            Thread.sleep(150)
            val t1 = System.nanoTime()
            try { w.input.read(ByteArray(4)); fail("expected a read timeout (pumping)") } catch (_: java.net.SocketTimeoutException) { }
            assertTrue("timeout honoured while pumping", (System.nanoTime() - t1) / 1_000_000 in 200..3_000)
            assertNull("no false alarm", dead.get())
            // the server hangs up while the prompt is open → the watcher hears it at once (not when the prompt closes)
            server.close()
            val end = System.currentTimeMillis() + 3_000
            while (dead.get() == null && System.currentTimeMillis() < end) Thread.sleep(10)
            assertEquals("dead:eof", dead.get())
            w.unwatch()
            w.setReadTimeoutMs(0)
            assertEquals(-1, w.input.read(ByteArray(4)))
            w.close()
        }
    }

    /**
     * RC3-10 live: a password prompt left open past the test bed's LoginGraceTime (60 s). sshd closes the connection
     * ("Timeout before authentication"); the connector notices while the prompt is still open, closes it
     * (abandonPrompts) and fails with AUTH_TIMED_OUT — not after the user finally answers, and never as a refusal.
     * Also checks the stage feed of a Direct route (ssh → credentials are the registry's; the engine sends ssh / auth).
     */
    @Test fun serverTimeoutUnderAnOpenPromptIsNoticedAndClosesIt() {
        val base = ScriptedCallbacks()
        val abandoned = java.util.concurrent.CountDownLatch(1)
        val stages = CopyOnWriteArrayList<String>()
        val cb = object : ConnectCallbacks by base {
            override fun password(prompt: String, retry: Boolean): CharArray? {
                base.events += "password(retry=$retry)"
                abandoned.await(110, TimeUnit.SECONDS) // the sheet stays up until the connector closes it
                return null
            }

            override fun keyboardInteractive(name: String, instruction: String, prompts: List<KiPrompt>): List<CharArray>? {
                base.events += "ki(${prompts.size})"
                abandoned.await(110, TimeUnit.SECONDS)
                return null
            }

            override fun abandonPrompts() { base.events += "abandon"; abandoned.countDown() }
            override fun onStage(stage: ConnectStage, accessOk: Boolean) { stages += stage.key + (if (accessOk) "+ok" else "") }
        }
        val t0 = System.nanoTime()
        val e = expectFailure(FailureCause.AUTH_TIMED_OUT) {
            NetSshConnector.connect(req(Testbed.direct("consolupw", HostAuth.AskEveryTime)), cb, noCancel)
        }
        val sec = (System.nanoTime() - t0) / 1e9
        assertEquals("auth_timeout", e.netCode)
        assertTrue("the prompt was closed by the connector: ${base.events}", base.events.contains("abandon"))
        assertEquals("one prompt, no re-ask on a dead connection: ${base.events}", 1,
            base.events.count { it.startsWith("password") || it.startsWith("ki(") })
        assertTrue("noticed at LoginGraceTime (60 s), took $sec s", sec in 50.0..90.0)
        assertTrue("stage feed: $stages", stages.contains("ssh") && stages.indexOf("ssh") < stages.lastIndexOf("auth"))
        assertFalse("Direct route never reports Access: $stages", stages.any { it.startsWith("access") || it.endsWith("+ok") })
        assertEquals(ErrorDetail.AUTH_TIMEOUT, ErrorDetail.of(e.reason, e.netCode))
    }

    /**
     * fix4-rf F4-SHOULD-1: a fake Cloudflare edge. A plain loopback socket to the test bed's sshd that, on
     * [closeFromEdge], behaves like WebSocketTransport receiving a close frame: peerCloseCode is set and reads return EOF.
     */
    private class EdgeFake(val s: java.net.Socket) : StreamTransport {
        @Volatile private var code: Int? = null
        private val raw = s.getInputStream()
        override val input: java.io.InputStream = object : java.io.InputStream() {
            override fun read(): Int = if (code != null) -1 else raw.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = if (code != null) -1 else raw.read(b, off, len)
        }
        override val output: java.io.OutputStream = s.getOutputStream()
        override val description = "edge-fake"
        override val peerCloseCode: Int? get() = code
        override fun setReadTimeoutMs(ms: Int) { s.soTimeout = ms }
        override fun close() = s.close()
        fun closeFromEdge(c: Int) { code = c; try { s.shutdownInput() } catch (_: Exception) { } }
    }

    /** F4-SHOULD-1: the prompt watcher forwards the inner transport's close code (null on TCP). */
    @Test fun promptWatchTransportForwardsPeerCloseCode() {
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { ss ->
            val client = java.net.Socket(java.net.InetAddress.getLoopbackAddress(), ss.localPort)
            ss.accept().use { _ ->
                val edge = EdgeFake(client)
                val w = PromptWatchTransport(edge)
                assertNull("open → null", w.peerCloseCode)
                edge.closeFromEdge(1011)
                assertEquals(1011, w.peerCloseCode)
                assertEquals(-1, w.input.read(ByteArray(4)))
                w.close()
                // A transport that doesn't override peerCloseCode (TCP, TLS) → null through the wrapper too. (Not a
                // SocketTransport on an unconnected Socket: its constructor reads getInputStream() and would throw.)
                val plain = object : StreamTransport {
                    override val input: java.io.InputStream = java.io.ByteArrayInputStream(ByteArray(0))
                    override val output: java.io.OutputStream = java.io.ByteArrayOutputStream()
                    override val description = "plain"
                    override fun setReadTimeoutMs(ms: Int) {}
                    override fun close() {}
                }
                assertNull("plain transport → null", PromptWatchTransport(plain).peerCloseCode)
            }
        }
    }

    /**
     * F4-SHOULD-1 end to end, on the test bed: a real SSH session over (edge → PromptWatchTransport), wrapped exactly as
     * NetSshConnector wraps every transport. The edge closes with 1011 → SshSession reports a SERVER end whose reason is
     * "WebSocket close 1011", and the connector's failure for it (failureOf, after connect) carries the same text.
     */
    @Test fun accessEdgeCloseCodeSurvivesThePromptWatcher() {
        val m = Testbed.key("id_ed25519")
        var edge: EdgeFake? = null
        val spec = com.lulabs.consolu.core.ssh.ConnectSpec(
            host = Testbed.HOST, port = Testbed.PORT, user = "consolu",
            transport = com.lulabs.consolu.core.net.TransportFactory { _, _ ->
                PromptWatchTransport(EdgeFake(java.net.Socket(Testbed.HOST, Testbed.PORT)).also { edge = it })
            },
            auth = listOf(com.lulabs.consolu.core.ssh.AuthMethod.PublicKey(m.privateOpenSsh.copyOf())),
            hostKeyVerifier = com.lulabs.consolu.core.ssh.HostKeyVerifier { com.lulabs.consolu.core.ssh.HostKeyDecision.ACCEPT_ONCE },
            keepaliveIntervalSec = 0,
        )
        val s = com.lulabs.consolu.core.ssh.SshSession.connect(spec)
        try {
            val ends = LinkedBlockingQueue<com.lulabs.consolu.core.ssh.Disconnect>()
            s.addDisconnectListener { ends.add(it) }
            assertTrue(s.isConnected)
            edge!!.closeFromEdge(1011)
            val d = ends.poll(20, TimeUnit.SECONDS) ?: throw AssertionError("no Disconnect within 20 s")
            assertEquals(com.lulabs.consolu.core.ssh.Disconnect.Kind.SERVER, d.kind)
            val err = d.error as com.lulabs.consolu.core.ssh.SshError.ServerClosed
            assertEquals("WebSocket close 1011", err.reason)
            val f = NetSshConnector.failureOf(err, afterConnected = true)
            assertTrue("failure message: ${f.message}", f.message!!.contains("WebSocket close 1011"))
        } finally {
            s.close()
            m.wipe()
        }
    }

    /** RC3-10: the Access route's stage feed: access → (Access passed) ssh → auth, with accessOk after the Access hop. */
    @Test fun accessRouteReportsStagesWithAccessOk() {
        val base = ScriptedCallbacks(key = Testbed.key("id_ed25519"), access = { _ -> Testbed.serviceToken() })
        val stages = CopyOnWriteArrayList<String>()
        val cb = object : ConnectCallbacks by base {
            override fun onStage(stage: ConnectStage, accessOk: Boolean) { stages += stage.key + (if (accessOk) "+ok" else "") }
        }
        val c = NetSshConnector.connect(req(Testbed.viaAccess(HostAuth.Key("k"))), cb, noCancel)
        try {
            assertTrue("access first: $stages", stages.contains("access"))
            val ok = stages.indexOf("ssh+ok")
            assertTrue("ssh with Access passed: $stages", ok > stages.indexOf("access"))
            assertTrue("auth after: $stages", stages.lastIndexOf("auth+ok") > ok)
            assertFalse("accessOk is never reported before the Access hop: $stages", stages.takeWhile { it != "ssh+ok" }.any { it.endsWith("+ok") })
        } finally {
            c.close()
            base.key?.wipe()
        }
    }
}

/** The whole pipeline: SessionRegistry + real stores + NetSshConnector + net's engine, against the test bed. */
class RegistryLiveIT {
    /**
     * RC3-09 live: SessionRegistry.probeKeyLogin against the test bed. An untrusted server key → FAILED without any prompt;
     * after trust: consolupw (password-only) + key → REJECTED and the host keeps its saved password; consolu + its
     * authorized key → ACCEPTED. The probe changes no host itself.
     */
    @Test fun keyProbeOnTheTestBed() {
        val dir = Files.createTempDirectory("consolu-it-probe").toFile()
        val direct = Notifier { it.run() }
        val clock = { System.currentTimeMillis() }
        val vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct, clock)
        val hosts = HostStore(File(dir, "hosts.json"), direct, clock)
        val keys = SshKeyStore(File(dir, "keys.json"), direct, vault)
        val known = KnownHostsStore(File(dir, "known_hosts.json"), direct, clock)
        val settings = SettingsStore(File(dir, "settings.json"), direct)
        val cf = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
        val pool = Executors.newCachedThreadPool()
        val sched = object : Scheduler { override fun schedule(delayMs: Long, r: Runnable) = Cancellable { } }
        val reg = SessionRegistry({ NetSshConnector }, hosts, keys, known, settings, cf, vault, direct, pool, sched, clock, promptTimeoutMs = 10_000)
        val prompts = CopyOnWriteArrayList<String>()
        reg.promptHandler = PromptHandler { p -> prompts += p.javaClass.simpleName; if (p is Prompt.HostKey) p.accept() else p.cancel() }
        fun probe(hostId: String, keyId: String): KeyProbeResult {
            val q = LinkedBlockingQueue<KeyProbeResult>()
            reg.probeKeyLogin(hostId, keyId) { q.add(it) }
            return q.poll(40, TimeUnit.SECONDS) ?: throw AssertionError("no probe result")
        }
        try {
            val m = Testbed.key("id_ed25519")
            val entry = keys.add(m, name = "testbed ed25519", origin = "import", hadPassphrase = false)
            m.wipe()
            val pw = Testbed.password()
            val ref = vault.putChars(com.lulabs.consolu.data.VaultKind.PASSWORD, pw, label = "it", zeroInput = true)
            val pwHost = hosts.save(Testbed.direct("consolupw", HostAuth.Password(ref)).copy(id = "pw"))
            val keyHost = hosts.save(Testbed.direct("consolu", HostAuth.Key(entry.id)).copy(id = "key", tmuxAutoAttach = false))

            val untrusted = probe(pwHost.id, entry.id)
            assertEquals(KeyProbe.FAILED, untrusted.verdict)
            assertTrue("no TOFU sheet from a key check: $prompts", prompts.isEmpty())
            assertNull(known.get(KnownHost.idFor(pwHost)))

            // trust the test bed's key the normal way (one connect), then close
            val shells = LinkedBlockingQueue<TerminalTransport>()
            reg.addListener(object : SessionListener { override fun onShellReady(sessionId: String, transport: TerminalTransport) { shells.add(transport) } })
            val s = reg.open(keyHost)
            val t = shells.poll(30, TimeUnit.SECONDS) ?: throw AssertionError("no shell: ${reg.sessions().map { "${it.state} ${it.failure}" }}")
            t.close(); reg.close(s.id)
            assertNotNull(known.get(KnownHost.idFor(pwHost)))
            prompts.clear()

            val refused = probe(pwHost.id, entry.id)
            assertEquals("consolupw refuses keys: ${refused.failure} ${refused.message}", KeyProbe.REJECTED, refused.verdict)
            assertEquals("the saved password is kept", HostAuth.Password(ref), hosts.get("pw")!!.auth)
            assertTrue(vault.contains(ref))
            assertTrue("nothing asked: $prompts", prompts.isEmpty())

            val accepted = probe(keyHost.id, entry.id)
            assertEquals("consolu accepts its authorized key: ${accepted.failure} ${accepted.message}", KeyProbe.ACCEPTED, accepted.verdict)
            assertTrue(prompts.isEmpty())
            assertTrue("the probe opens no session", reg.sessions().none { it.state == SessionState.CONNECTED })
        } finally {
            reg.closeAll()
            pool.shutdownNow()
            dir.deleteRecursively()
        }
    }

    @Test fun openTrustOnFirstUseShellThenKnownHostOnSecondOpen() {
        val dir = Files.createTempDirectory("consolu-it").toFile()
        val direct = Notifier { it.run() }
        val clock = { System.currentTimeMillis() }
        val vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct, clock)
        val hosts = HostStore(File(dir, "hosts.json"), direct, clock)
        val keys = SshKeyStore(File(dir, "keys.json"), direct, vault)
        val known = KnownHostsStore(File(dir, "known_hosts.json"), direct, clock)
        val settings = SettingsStore(File(dir, "settings.json"), direct)
        val cf = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
        val pool = Executors.newCachedThreadPool()
        val timers = Executors.newSingleThreadScheduledExecutor()
        val sched = object : Scheduler {
            override fun schedule(delayMs: Long, r: Runnable): Cancellable {
                val f = timers.schedule(r, delayMs, TimeUnit.MILLISECONDS)
                return Cancellable { f.cancel(false) }
            }
        }
        val reg = SessionRegistry({ NetSshConnector }, hosts, keys, known, settings, cf, vault, direct, pool, sched, clock, promptTimeoutMs = 10_000)
        val prompts = CopyOnWriteArrayList<String>()
        reg.promptHandler = PromptHandler { p ->
            prompts += p.javaClass.simpleName
            if (p is Prompt.HostKey) p.accept() else p.cancel()
        }
        val shells = LinkedBlockingQueue<TerminalTransport>()
        reg.addListener(object : SessionListener {
            override fun onShellReady(sessionId: String, transport: TerminalTransport) { shells.add(transport) }
        })
        try {
            val m = Testbed.key("id_ed25519")
            val entry = keys.add(m, name = "testbed ed25519", origin = "import", hadPassphrase = false)
            val host = hosts.save(Testbed.direct("consolu", HostAuth.Key(entry.id)).copy(id = "live", tmuxAutoAttach = false))

            val s1 = reg.open(host)
            val t1 = shells.poll(30, TimeUnit.SECONDS) ?: fail("no shell; state=${reg.sessions().map { "${it.state} ${it.failure} ${it.failureMessage}" }}").let { throw IllegalStateException() }
            val info1 = reg.sessions().first { it.id == s1.id }
            assertEquals(SessionState.CONNECTED, info1.state)
            assertEquals(listOf("HostKey"), prompts.toList())
            val kh = known.get(KnownHost.idFor(host))
            assertNotNull("known host saved after TOFU", kh)
            assertTrue(kh!!.fingerprint in Testbed.HOST_FPS)
            assertEquals(kh.fingerprint, info1.serverInfo[ServerInfoKeys.FINGERPRINT])
            val (out, exit) = Testbed.runToExit(t1, "echo live-\$((6*7)); exit")
            assertTrue(out.takeLast(200), out.contains("live-42"))
            assertEquals(0, exit.exitStatus)
            reg.close(s1.id)

            // Second open: the host key is known now → no prompt at all.
            val s2 = reg.open(hosts.get("live")!!)
            val t2 = shells.poll(30, TimeUnit.SECONDS) ?: fail("no shell on 2nd open: ${reg.sessions().map { "${it.state} ${it.failure} ${it.failureMessage}" }}").let { throw IllegalStateException() }
            assertEquals(listOf("HostKey"), prompts.toList())
            assertNotNull(hosts.get("live")!!.lastConnectedAt)
            t2.close()
            reg.close(s2.id)
            m.wipe()
        } finally {
            reg.closeAll()
            pool.shutdownNow()
            timers.shutdownNow()
            dir.deleteRecursively()
        }
    }

    /**
     * Lane polish, BUG-03 + BUG-06 at the registry level: the PTY follows resize() (as the terminal view calls it), a
     * forced server-side drop auto-reconnects with the shell opened at the CURRENT size (not 80x24), and `exit` in
     * the shell ends the session (DISCONNECTED, no auto-reconnect) even though OpenSSH keeps the connection open.
     */
    @Test fun ptySizeSurvivesReconnectAndShellExitEndsSession() {
        val dir = Files.createTempDirectory("consolu-it").toFile()
        val direct = Notifier { it.run() }
        val clock = { System.currentTimeMillis() }
        val vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct, clock)
        val hosts = HostStore(File(dir, "hosts.json"), direct, clock)
        val keys = SshKeyStore(File(dir, "keys.json"), direct, vault)
        val known = KnownHostsStore(File(dir, "known_hosts.json"), direct, clock)
        val settings = SettingsStore(File(dir, "settings.json"), direct)
        val cf = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
        val pool = Executors.newCachedThreadPool()
        val timers = Executors.newSingleThreadScheduledExecutor()
        val sched = object : Scheduler {
            override fun schedule(delayMs: Long, r: Runnable): Cancellable {
                val f = timers.schedule(r, delayMs, TimeUnit.MILLISECONDS)
                return Cancellable { f.cancel(false) }
            }
        }
        val reg = SessionRegistry({ NetSshConnector }, hosts, keys, known, settings, cf, vault, direct, pool, sched, clock, promptTimeoutMs = 10_000)
        reg.promptHandler = PromptHandler { p -> if (p is Prompt.HostKey) p.accept() else p.cancel() }
        val shells = LinkedBlockingQueue<TerminalTransport>()
        reg.addListener(object : SessionListener {
            override fun onShellReady(sessionId: String, transport: TerminalTransport) { shells.add(transport) }
        })
        fun states() = reg.sessions().map { "${it.state} ${it.failure} ${it.failureMessage}" }
        fun waitState(id: String, want: SessionState, ms: Long = 20_000) {
            val end = System.currentTimeMillis() + ms
            while (reg.session(id)?.state != want) {
                if (System.currentTimeMillis() > end) fail("wanted $want; sessions=${states()}")
                Thread.sleep(20)
            }
        }
        try {
            val m = Testbed.key("id_ed25519")
            val entry = keys.add(m, name = "testbed ed25519", origin = "import", hadPassphrase = false)
            val host = hosts.save(Testbed.direct("consolu", HostAuth.Key(entry.id)).copy(id = "pty", tmuxAutoAttach = false))
            val s = reg.open(host)
            val t1 = shells.poll(30, TimeUnit.SECONDS) ?: throw AssertionError("no shell; ${states()}")
            val r1 = LiveShell(t1)
            r1.send("echo READY-\$((6*7))"); r1.waitFor(Regex("READY-42"))
            // What the view does: resize to its real grid (on Android: from the main thread — see net_integration).
            t1.resize(49, 42, 980, 1260)
            assertEquals("42 49", r1.sttySize("42 49"))
            t1.resize(60, 20, 1200, 600)
            assertEquals("20 60", r1.sttySize("20 60"))

            // Forced drop: kill this login's sshd-session from inside the shell → auto-reconnect.
            val t0 = System.nanoTime()
            r1.send("kill -KILL \$PPID")
            val t2 = shells.poll(40, TimeUnit.SECONDS) ?: throw AssertionError("no shell after the drop; ${states()}")
            println("    reconnected after ${(System.nanoTime() - t0) / 1_000_000} ms")
            assertTrue("a new transport", t2 !== t1)
            assertEquals(SessionState.CONNECTED, reg.session(s.id)!!.state)
            val r2 = LiveShell(t2)
            // No resize() on the new transport: the reconnect's pty-req must already carry 60x20.
            assertEquals("20 60", r2.sttySize("20 60"))

            // `exit`: the shell ends, the connection is still up server-side → the registry must end the session.
            r2.send("exit")
            waitState(s.id, SessionState.DISCONNECTED, 15_000)
            val info = reg.session(s.id)!!
            assertNull(info.failure)
            assertFalse(info.isLive)
            assertNull(reg.transport(s.id))
            val heard = LinkedBlockingQueue<TerminalExit>()
            t2.setClosedListener { heard.add(it) }
            val ex = heard.poll(5, TimeUnit.SECONDS) ?: throw AssertionError("terminal never heard the end")
            assertEquals(TerminalExit.Kind.EXITED, ex.kind)
            assertEquals(0, ex.exitStatus)
            Thread.sleep(SessionRegistry.SHELL_END_GRACE_MS + 1_500)
            assertEquals("no auto-reconnect after exit", SessionState.DISCONNECTED, reg.session(s.id)!!.state)
            assertNull(shells.poll())
            reg.close(s.id)
            m.wipe()
        } finally {
            reg.closeAll()
            pool.shutdownNow()
            timers.shutdownNow()
            dir.deleteRecursively()
        }
    }

    /**
     * BUG-06 (lane polish): a shell that ends on its own — `exit` (after an exec channel ran on the same connection,
     * as Install-key does), `exit 3`, death by a signal — ends the session within 2 s: DISCONNECTED, no failure, no
     * auto-reconnect, the terminal hears the real exit, and the server's sshd-session processes for that login are gone
     * (checked from a second login's exec channel via /proc). Testbed Direct = the bed host's 127.0.0.1:2222 container only.
     */
    @Test fun shellEndEndsSessionAndFreesTheServerLogin() {
        val dir = Files.createTempDirectory("consolu-it").toFile()
        val direct = Notifier { it.run() }
        val clock = { System.currentTimeMillis() }
        val vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct, clock)
        val hosts = HostStore(File(dir, "hosts.json"), direct, clock)
        val keys = SshKeyStore(File(dir, "keys.json"), direct, vault)
        val known = KnownHostsStore(File(dir, "known_hosts.json"), direct, clock)
        val settings = SettingsStore(File(dir, "settings.json"), direct)
        val cf = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
        val pool = Executors.newCachedThreadPool()
        val timers = Executors.newSingleThreadScheduledExecutor()
        val sched = object : Scheduler {
            override fun schedule(delayMs: Long, r: Runnable): Cancellable {
                val f = timers.schedule(r, delayMs, TimeUnit.MILLISECONDS)
                return Cancellable { f.cancel(false) }
            }
        }
        val reg = SessionRegistry({ NetSshConnector }, hosts, keys, known, settings, cf, vault, direct, pool, sched, clock, promptTimeoutMs = 10_000)
        reg.promptHandler = PromptHandler { p -> if (p is Prompt.HostKey) p.accept() else p.cancel() }
        val shells = LinkedBlockingQueue<Pair<String, TerminalTransport>>()
        reg.addListener(object : SessionListener {
            override fun onShellReady(sessionId: String, transport: TerminalTransport) { shells.add(Pair(sessionId, transport)) }
        })
        fun states() = reg.sessions().map { "${it.host.id} ${it.state} ${it.failure} ${it.failureMessage}" }
        fun execSync(id: String, cmd: String): String {
            val q = LinkedBlockingQueue<Pair<ExecOutput?, ConnectFailure?>>()
            reg.exec(id, cmd) { o, f -> q.add(Pair(o, f)) }
            val (o, f) = q.poll(30, TimeUnit.SECONDS) ?: throw AssertionError("exec never answered; ${states()}")
            if (f != null) throw AssertionError("exec failed: ${f.reason} ${f.message}")
            return String(o!!.stdout, Charsets.UTF_8)
        }
        try {
            val m = Testbed.key("id_ed25519")
            val entry = keys.add(m, name = "testbed ed25519", origin = "import", hadPassphrase = false)
            val checker = reg.open(hosts.save(Testbed.direct("consolu", HostAuth.Key(entry.id)).copy(id = "exit-check", tmuxAutoAttach = false)))
            val (cid, _) = shells.poll(30, TimeUnit.SECONDS) ?: throw AssertionError("no checker shell; ${states()}")
            assertEquals(checker.id, cid)

            fun endCase(label: String, hostId: String, runExecFirst: Boolean, line: String, check: (TerminalExit) -> Unit) {
                val s = reg.open(hosts.save(Testbed.direct("consolu", HostAuth.Key(entry.id)).copy(id = hostId, tmuxAutoAttach = false)))
                val (sid, t) = shells.poll(30, TimeUnit.SECONDS) ?: throw AssertionError("$label: no shell; ${states()}")
                assertEquals(s.id, sid)
                val heard = LinkedBlockingQueue<TerminalExit>()
                val sh = LiveShell(t)
                t.setClosedListener { heard.add(it) } // the terminal's own listener slot (TerminalSession sets it the same way)
                // This login's two sshd-session processes: the user-side one ($PPID of the shell) and its privileged parent.
                sh.send("echo PIDS-\$PPID-\$(awk '/^PPid/{print \$2}' /proc/\$PPID/status)-END")
                val pm = sh.waitFor(Regex("PIDS-(\\d+)-(\\d+)-END"))
                val pids = listOf(pm.groupValues[1], pm.groupValues[2])
                assertTrue("$label: both sshd-session pids alive before", execSync(checker.id, pids.joinToString("; ") { "test -d /proc/$it && echo ALIVE-$it" }).contains("ALIVE-${pids[0]}"))
                if (runExecFirst) assertTrue(execSync(s.id, "echo EXEC-\$((40+2))").contains("EXEC-42"))
                val t0 = System.nanoTime()
                sh.send(line)
                val end = System.currentTimeMillis() + 10_000
                while (reg.session(s.id)?.state != SessionState.DISCONNECTED) {
                    if (System.currentTimeMillis() > end) fail("$label: wanted DISCONNECTED; ${states()}")
                    Thread.sleep(10)
                }
                val ms = (System.nanoTime() - t0) / 1_000_000
                println("    $label: ended after $ms ms")
                assertTrue("$label: ended within 2 s ($ms ms)", ms <= 2_000)
                val info = reg.session(s.id)!!
                assertNull("$label: no failure", info.failure)
                assertFalse(info.isLive)
                assertNull(reg.transport(s.id))
                val ex = heard.poll(5, TimeUnit.SECONDS) ?: throw AssertionError("$label: terminal never heard the end")
                check(ex)
                // Server side: the login's sshd-session processes go away once the client closes the connection.
                val gone = System.currentTimeMillis() + 3_000
                var alive = ""
                do {
                    alive = execSync(checker.id, pids.joinToString("; ") { "test -d /proc/$it && echo ALIVE-$it" } + "; echo CHECKED")
                    if (!alive.contains("ALIVE-")) break
                    Thread.sleep(100)
                } while (System.currentTimeMillis() < gone)
                assertTrue("$label: checker ran", alive.contains("CHECKED"))
                assertFalse("$label: sshd-session left on the server: $alive", alive.contains("ALIVE-"))
                println("    $label: 0 of 2 sshd-session processes left")
                reg.close(s.id)
            }

            endCase("exit after exec", "exit-0", true, "exit") { ex ->
                assertEquals(TerminalExit.Kind.EXITED, ex.kind); assertEquals(0, ex.exitStatus)
            }
            endCase("exit 3", "exit-3", false, "exit 3") { ex ->
                assertEquals(TerminalExit.Kind.EXITED, ex.kind); assertEquals(3, ex.exitStatus)
            }
            endCase("killed by a signal", "exit-sig", false, "kill -KILL \$\$") { ex ->
                assertEquals(TerminalExit.Kind.EXITED, ex.kind); assertEquals("KILL", ex.signal)
            }
            Thread.sleep(SessionRegistry.SHELL_END_GRACE_MS + 1_000)
            assertNull("no auto-reconnect after any clean end", shells.poll())
            assertEquals(SessionState.CONNECTED, reg.session(checker.id)!!.state) // other sessions untouched
            reg.close(checker.id)
            m.wipe()
        } finally {
            reg.closeAll()
            pool.shutdownNow()
            timers.shutdownNow()
            dir.deleteRecursively()
        }
    }

    /**
     * fix12 item 2 (RC10-E01): resume probes never reconnect a HEALTHY session, over the real Cloudflare Access route with
     * the registry's real timers + keepalive (30 s default). 30 screen-resume probes (0.3–4 s apart, an SFTP lease +
     * channel open/close every 5th, the close on a separate "main" thread), 75 s idle, then 10 back-to-back wake-ups
     * (screen / pause / network). Wanted: 1 attempt, 1 connect, 1 shell, 0 drops, every probe alive, connectedAtMs
     * unchanged, and every channel (shell + execs) on the SAME server login ($PPID) start to end. After close(): that
     * login is gone from the bed (checked over a separate Direct login, closed too) — 0 sessions of this test left.
     */
    @Test fun fix12ResumeProbesNeverReconnectAHealthyAccessSession() {
        val dir = Files.createTempDirectory("consolu-it-fix12").toFile()
        val direct = Notifier { it.run() }
        val clock = { System.currentTimeMillis() }
        val vault = Vault(File(dir, "vault.json"), SoftwareVaultCipher(), direct, clock)
        val hosts = HostStore(File(dir, "hosts.json"), direct, clock)
        val keys = SshKeyStore(File(dir, "keys.json"), direct, vault)
        val known = KnownHostsStore(File(dir, "known_hosts.json"), direct, clock)
        val settings = SettingsStore(File(dir, "settings.json"), direct)
        val cf = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
        val pool = Executors.newCachedThreadPool()
        val timers = Executors.newSingleThreadScheduledExecutor()
        val mainThread = Executors.newSingleThreadExecutor()
        val sched = object : Scheduler {
            override fun schedule(delayMs: Long, r: Runnable): Cancellable {
                val f = timers.schedule(r, delayMs, TimeUnit.MILLISECONDS)
                return Cancellable { f.cancel(false) }
            }
        }
        val logged = CopyOnWriteArrayList<String>()
        val reg = SessionRegistry({ NetSshConnector }, hosts, keys, known, settings, cf, vault, direct, pool, sched, clock,
            promptTimeoutMs = 10_000, eventLog = { logged.add(it) })
        reg.promptHandler = PromptHandler { p -> if (p is Prompt.HostKey) p.accept() else p.cancel() }
        val shells = LinkedBlockingQueue<Pair<String, TerminalTransport>>()
        reg.addListener(object : SessionListener {
            override fun onShellReady(sessionId: String, transport: TerminalTransport) { shells.add(Pair(sessionId, transport)) }
        })
        fun states() = reg.sessions().map { "${it.host.id} ${it.state} ${it.failure} ${it.failureMessage}" }
        fun execSync(id: String, cmd: String): String {
            val q = LinkedBlockingQueue<Pair<ExecOutput?, ConnectFailure?>>()
            reg.exec(id, cmd) { o, f -> q.add(Pair(o, f)) }
            val (o, f) = q.poll(30, TimeUnit.SECONDS) ?: throw AssertionError("exec never answered; ${states()}")
            if (f != null) throw AssertionError("exec failed: ${f.reason} ${f.message}; ${states()}")
            return String(o!!.stdout, Charsets.UTF_8)
        }
        fun count(text: String) = logged.count { it.contains(text) }
        var sid: String? = null
        var checkerId: String? = null
        try {
            val m = Testbed.key("id_ed25519")
            val entry = keys.add(m, name = "testbed ed25519", origin = "import", hadPassphrase = false)
            m.wipe()
            val st = Testbed.serviceToken()
            val token = cf.addServiceToken("it fix12", Testbed.CF_HOST, st.clientId, st.clientSecret)
            val host = hosts.save(Testbed.viaAccess(HostAuth.Key(entry.id)).copy(id = "fix12-cf", tmuxAutoAttach = false,
                route = Route.CloudflareAccess(Testbed.CF_HOST, AccessAuth.ServiceToken(token.id))))
            val s = reg.open(host)
            sid = s.id
            val (shellSid, t) = shells.poll(60, TimeUnit.SECONDS) ?: throw AssertionError("no shell over Access; ${states()}")
            assertEquals(s.id, shellSid)
            val connectedAt = reg.session(s.id)!!.connectedAtMs
            assertNotNull(connectedAt)
            val sh = LiveShell(t)
            sh.send("echo FIX12-PPID-\$PPID-END")
            val ppid = sh.waitFor(Regex("FIX12-PPID-(\\d+)-END")).groupValues[1]
            fun execPpid() = Regex("EX-(\\d+)-END").find(execSync(s.id, "echo EX-\$PPID-END"))?.groupValues?.get(1)
            assertEquals("an exec channel rides the shell's login", ppid, execPpid())
            fun loginsOnBed() = execSync(s.id, "for d in /proc/[0-9]*; do c=\$(cat \$d/comm 2>/dev/null); case \"\$c\" in sshd*) [ -O \$d ] && echo \${d#/proc/};; esac; done")
                .lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            val bed0 = loginsOnBed()
            assertTrue("my login is on the bed: $ppid in $bed0", ppid in bed0)
            println("    fix12: consolu logins on the bed at start: ${bed0.size} (incl. this test's 1; the rest predate it)")

            // probe durations from the event lines ("probe alive Nms")
            val probeMs = ArrayList<Long>()
            fun waitProbesSettled(label: String) {
                val end = System.currentTimeMillis() + 20_000
                while (count(" probe start ") != count(" probe alive ") + count(" probe dead ") + count(" probe error ")) {
                    if (System.currentTimeMillis() > end) fail("$label: a probe never finished; ${logged.takeLast(6)}")
                    Thread.sleep(20)
                }
            }
            val rnd = java.util.Random(12)
            val sftpHomes = ArrayList<String>()
            // 1) 30 screen-resume probes, an SFTP lease + channel cycle every 5th
            for (i in 1..30) {
                Thread.sleep(300L + rnd.nextInt(3_700))
                reg.onResumed("screen", 4_000)
                waitProbesSettled("probe $i")
                if (i % 5 == 0) {
                    val lease = reg.acquireLease(s.id, "it-files") ?: throw AssertionError("no lease; ${states()}")
                    val q = LinkedBlockingQueue<Pair<RawChannel?, ConnectFailure?>>()
                    reg.openRaw(s.id, RawChannelRequest.Subsystem("sftp")) { r, f -> q.add(Pair(r, f)) }
                    val (raw, f) = q.poll(30, TimeUnit.SECONDS) ?: throw AssertionError("sftp channel never answered")
                    if (f != null) throw AssertionError("sftp channel failed at probe $i: ${f.reason}; ${states()}")
                    // SFTP INIT (v3) → VERSION by hand (core_it doesn't compile core/sftp): the subsystem really runs
                    val ch = raw!!
                    ch.output.write(byteArrayOf(0, 0, 0, 5, 1, 0, 0, 0, 3)); ch.output.flush()
                    val hdr = ByteArray(9)
                    var got = 0
                    while (got < hdr.size) { val n = ch.input.read(hdr, got, hdr.size - got); if (n < 0) break; got += n }
                    assertEquals("SFTP VERSION reply", 9, got)
                    assertEquals("SSH_FXP_VERSION", 2, hdr[4].toInt())
                    sftpHomes += "v${hdr[8].toInt()}"
                    mainThread.submit(Runnable { ch.close(); lease.release() }).get(10, TimeUnit.SECONDS)
                }
            }
            assertEquals(6, sftpHomes.size)
            val afterProbes = count(" probe alive ")
            // 2) 75 s idle (two+ keepalive rounds at the 30 s default)
            Thread.sleep(75_000)
            assertEquals("still CONNECTED after 75 s idle; ${states()}", SessionState.CONNECTED, reg.session(s.id)!!.state)
            assertEquals("same login after idle", ppid, execPpid())
            // 3) back-to-back wake-ups (the single-flight probe takes them; none may reconnect)
            repeat(10) { k ->
                when (k % 3) { 0 -> reg.onResumed("screen", 4_000); 1 -> reg.onResumed("pause", 12_000); else -> reg.onNetworkAvailable() }
            }
            waitProbesSettled("back-to-back")
            Thread.sleep(2_000)
            waitProbesSettled("back-to-back 2")

            for (line in logged) if (line.contains(" probe alive ")) Regex("probe alive (\\d+)ms").find(line)?.let { probeMs += it.groupValues[1].toLong() }
            val stats = reg.connStats(s.id)!!
            val info = reg.session(s.id)!!
            sh.send("echo FIX12-END-\$PPID-END")
            val ppidEnd = sh.waitFor(Regex("FIX12-END-(\\d+)-END")).groupValues[1]
            val bed1 = loginsOnBed()
            val sorted = probeMs.sorted()
            println("NUM fix12.probe.ms min=${sorted.firstOrNull()} median=${sorted.getOrNull(sorted.size / 2)} max=${sorted.lastOrNull()} n=${sorted.size}")
            println("NUM fix12.reconnects=${stats.connects - 1} attempts=${stats.attempts} connects=${stats.connects} drops=${stats.drops} probes=${stats.probes}/${stats.probeFailures} probe_events_phase1=$afterProbes")
            println("NUM fix12.same_ppid=${ppid == ppidEnd} bed_logins_start=${bed0.size} bed_logins_end=${bed1.size} new_on_bed=${(bed1 - bed0).size}")
            println("    fix12: ${reg.connStats(s.id)!!.line(clock())}")
            assertEquals("0 reconnects: ${logged.filter { it.contains(" attempt ") || it.contains(" drop ") }}", 1, stats.connects)
            assertEquals(1, stats.attempts)
            assertEquals(0, stats.drops)
            assertEquals("every probe alive: ${logged.filter { it.contains("probe dead") || it.contains("probe error") }}", 0, stats.probeFailures)
            assertEquals(0, count(" probe dead ") + count(" probe error "))
            assertTrue("probes ran: ${stats.probes}", stats.probes >= 31)
            assertEquals(stats.probes, count(" probe alive "))
            assertNull("one shell only", shells.poll())
            assertEquals(SessionState.CONNECTED, info.state)
            assertEquals("connectedAtMs unchanged", connectedAt, info.connectedAtMs)
            assertEquals("same server login (\$PPID) start to end", ppid, ppidEnd)
            assertTrue("my login still on the bed", ppid in bed1)
            assertEquals(0, count("attempt_skipped"))
            assertEquals(0, count("replaced a still-held connection"))

            // close → my login leaves the bed (checked from a separate Direct login, closed after)
            reg.close(s.id); sid = null
            val checker = reg.open(hosts.save(Testbed.direct("consolu", HostAuth.Key(entry.id)).copy(id = "fix12-check", tmuxAutoAttach = false)))
            checkerId = checker.id
            shells.poll(30, TimeUnit.SECONDS) ?: throw AssertionError("no checker shell; ${states()}")
            val gone = System.currentTimeMillis() + 5_000
            var alive: String
            do {
                alive = execSync(checker.id, "test -d /proc/$ppid && echo ALIVE-$ppid; echo CHECKED")
                if (!alive.contains("ALIVE-")) break
                Thread.sleep(200)
            } while (System.currentTimeMillis() < gone)
            assertTrue(alive.contains("CHECKED"))
            assertFalse("my Access login left on the bed after close", alive.contains("ALIVE-"))
            println("    fix12: after close() my login is gone from the bed")
            reg.close(checker.id); checkerId = null
        } catch (e: Throwable) {
            println("    fix12: FAILED — connection events (scrubbed, ${logged.size}):")
            for (l in logged) println("      $l")
            throw e
        } finally {
            sid?.let { reg.close(it) }
            checkerId?.let { reg.close(it) }
            reg.closeAll()
            // fix12: the registry closes connections on its worker pool — let those closes run before the pool goes, so a
            // failed run can't leave its login on the bed (over Access an abandoned login lingers server-side for minutes).
            pool.shutdown()
            if (!pool.awaitTermination(15, TimeUnit.SECONDS)) println("    fix12: worker pool still busy after 15 s at teardown")
            mainThread.shutdownNow()
            pool.shutdownNow()
            timers.shutdownNow()
            dir.deleteRecursively()
        }
    }
}

/** Reads a live shell into a buffer; [waitFor] polls it (lane polish). */
class LiveShell(private val t: TerminalTransport) {
    private val out = StringBuilder()
    init {
        val th = Thread {
            val buf = ByteArray(8192)
            try {
                while (true) {
                    val n = t.input.read(buf)
                    if (n < 0) break
                    synchronized(out) { out.append(String(buf, 0, n, Charsets.UTF_8)) }
                }
            } catch (_: Exception) {
            }
        }
        th.isDaemon = true
        th.start()
    }

    fun send(line: String) { t.output.write((line + "\n").toByteArray()); t.output.flush() }

    fun mark(): Int = synchronized(out) { out.length }

    fun waitFor(re: Regex, ms: Long = 15_000, from: Int = 0): MatchResult {
        val end = System.currentTimeMillis() + ms
        while (true) {
            val m = synchronized(out) { re.find(out, from) }
            if (m != null) return m
            if (System.currentTimeMillis() > end) throw AssertionError("no /$re/ within $ms ms; tail: " + synchronized(out) { out.takeLast(300).toString() })
            Thread.sleep(20)
        }
    }

    /** Polls `stty size` (rows cols) until it equals [want] or 6 s pass; returns the last answer. */
    fun sttySize(want: String): String {
        val end = System.currentTimeMillis() + 6_000
        var last = ""
        while (true) {
            val from = mark()
            send("echo SZ=\$(stty size)=")
            last = waitFor(Regex("SZ=(\\d+ \\d+)="), 10_000, from).groupValues[1]
            if (last == want || System.currentTimeMillis() > end) return last
            Thread.sleep(150)
        }
    }
}
