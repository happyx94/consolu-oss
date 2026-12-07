package com.lulabs.consolu.edittest.it

import com.lulabs.consolu.core.cf.AccessCredential
import com.lulabs.consolu.core.cf.AccessTransportFactory
import com.lulabs.consolu.core.cf.MiniJson
import com.lulabs.consolu.core.net.TcpTransport
import com.lulabs.consolu.core.net.Timeouts
import com.lulabs.consolu.core.ssh.AuthMethod
import com.lulabs.consolu.core.ssh.ConnectSpec
import com.lulabs.consolu.core.ssh.HostKeyDecision
import com.lulabs.consolu.core.ssh.HopTransport
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.core.ssh.SshSession
import com.lulabs.consolu.core.sftp.SftpClient
import com.lulabs.consolu.core.sftp.SftpRoot
import java.io.File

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
 * Lane edit-core live IT kit (test-only, never shipped). Runs ON the bed host (tools/edit_it.sh) against the lane test bed
 *. Throwaway test credentials are read by PATH at run time from the bed host's ~/consolu-testbed/secrets/ and
 * never printed, logged or copied. Host keys are pinned to the bed's public fingerprints (CONSOLU_IT_BED_FPS).
 */

val CF_HOST: String = System.getenv("CONSOLU_IT_CF_HOST") ?: "ssh-test.example.com"
val KNOWN_FP: Set<String> by lazy { itPins("CONSOLU_IT_BED_FPS").values.toSet() }

enum class Route { DIRECT, ACCESS }

object Bed {
    val secrets = File(System.getProperty("edit.it.secrets") ?: (System.getProperty("user.home") + "/consolu-testbed/secrets"))
    private fun bytes(name: String): ByteArray = File(secrets, name).readBytes()
    val ed25519 get() = AuthMethod.PublicKey(bytes("id_ed25519"), label = "id_ed25519")
    val password: ByteArray get() = String(bytes("consolupw.pass"), Charsets.UTF_8).trimEnd('\r', '\n').toByteArray(Charsets.UTF_8)
    val token: AccessCredential.ServiceToken
        get() {
            val m = MiniJson.parse(String(bytes("cf_service_token.json"), Charsets.UTF_8)) as Map<*, *>
            return AccessCredential.ServiceToken(m["client_id"] as String, m["client_secret"] as String)
        }
    val routes: List<Route> = (System.getProperty("edit.it.routes") ?: "DIRECT,ACCESS").split(',').filter { it.isNotBlank() }.map { Route.valueOf(it.trim()) }
    val runId: String = (System.getProperty("edit.it.run") ?: "").ifBlank { "local" + System.currentTimeMillis() }
        .replace(Regex("[^A-Za-z0-9-]"), "-").takeLast(40)
    /** Everything this IT writes in the login user's home (removed at the end). */
    val mine: String = "/home/consolu/it-edit-$runId"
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

fun userFs(s: SshSession): SftpClient = SftpClient.start(s.openRaw(RawChannelRequest.Subsystem("sftp")))
fun rootFs(s: SshSession): SftpClient = SftpRoot.start(s.openRaw(SftpRoot.request()))

/** fix20-host-r: host keys of the bed's hop container `consolu-testbed-hop`. */
val HOP_FP: Set<String> by lazy { itPins("CONSOLU_IT_HOP_FPS").values.toSet() }

/**
 * fix20-host-r: [user] on the hop (hopper /bin/sh, hopfish fish 4.6.0, hopzsh zsh 5.9), reached through [via] (a bed
 * session) over a direct-tcpip leg like a jump chain's second hop. Null when the hop key isn't in the secrets dir.
 */
fun connectHop(via: SshSession, user: String): SshSession? {
    val key = File(Bed.secrets, "id_ed25519_hop")
    if (!key.canRead()) return null
    return SshSession.connect(
        ConnectSpec(
            host = "consolu-testbed-hop",
            port = 22,
            user = user,
            transport = HopTransport.factory(via, "consolu-testbed-hop", 22, "bed hop"),
            auth = listOf(AuthMethod.PublicKey(key.readBytes(), label = "id_ed25519_hop")),
            hostKeyVerifier = { info -> if (info.fingerprint in HOP_FP) HostKeyDecision.ACCEPT_ONCE else HostKeyDecision.REJECT },
            timeouts = Timeouts(15_000, 20_000),
            keepaliveIntervalSec = 30,
        )
    )
}

/** Runs [cmd] and returns trimmed stdout; fails loudly on a non-zero exit (stderr shown — never file content). */
fun SshSession.sh(cmd: String, timeoutMs: Long = 30_000): String {
    val r = exec(cmd, timeoutMs)
    if (r.exitCode != 0) throw AssertionError("exit ${r.exitCode}: ${String(r.stderr, Charsets.UTF_8).take(400)}")
    return String(r.stdout, Charsets.UTF_8).trimEnd('\n')
}

/** Server-side sha-256 of [path] (sudo when [root]). */
fun SshSession.sha(path: String, root: Boolean = false): String {
    val q = com.lulabs.consolu.core.edit.Validators.quote(path)
    return sh((if (root) "sudo -n " else "") + "sha256sum -- $q").substringBefore(' ')
}
