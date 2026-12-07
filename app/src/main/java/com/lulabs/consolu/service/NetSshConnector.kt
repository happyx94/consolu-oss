package com.lulabs.consolu.service

import com.lulabs.consolu.core.cf.AccessCredential
import com.lulabs.consolu.core.cf.AccessTransportFactory
import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.QuickConnect
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.core.net.ConnectError
import com.lulabs.consolu.core.net.RouteListener
import com.lulabs.consolu.core.net.RouteStep
import com.lulabs.consolu.core.net.StepResult
import com.lulabs.consolu.core.net.StreamTransport
import com.lulabs.consolu.core.net.TcpTransport
import com.lulabs.consolu.core.net.Timeouts
import com.lulabs.consolu.core.net.TransportFactory
import com.lulabs.consolu.core.ssh.AuthMethod
import com.lulabs.consolu.core.ssh.CancelSignal
import com.lulabs.consolu.core.ssh.ConnectSpec
import com.lulabs.consolu.core.ssh.Disconnect
import com.lulabs.consolu.core.ssh.HostKeyDecision
import com.lulabs.consolu.core.ssh.HostKeyVerifier
import com.lulabs.consolu.core.ssh.HopTransport
import com.lulabs.consolu.core.ssh.KbdPrompt
import com.lulabs.consolu.core.ssh.KbdPrompter
import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.core.ssh.ShellChannel
import com.lulabs.consolu.core.ssh.SshError
import com.lulabs.consolu.core.ssh.SshSession
import com.lulabs.consolu.term.TerminalTransport
import com.lulabs.consolu.term.ssh.ShellChannelTransport
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lu Labs (Consolu): the adapter from SessionManager's [SshConnector] seam to lane net's engine
 * (`core/ssh` SshSession over `core/net` TCP or `core/cf` Cloudflare Access WebSocket). Pure Kotlin (no android.*).
 *
 * Mapping (net.md "API FOR OTHER LANES"):
 *  - Route.Direct → [TcpTransport.factory]; Route.CloudflareAccess → [AccessTransportFactory] with the credential from
 *    [ConnectCallbacks.accessCredential]. A refused / expired credential (`access_login_required`, `access_expired`,
 *    `access_token_rejected`) gets ONE fresh credential (`rejected = true`) and one more try.
 *  - Host key → [ConnectCallbacks.verifyHostKey] (ACCEPT / REJECT / MISMATCH map 1:1; ACCEPT_ONCE is never used).
 *  - HostAuth.Key → PublicKey (+ keyboard-interactive for 2FA / PAM); HostAuth.Password → the saved password first
 *    (no UI), then up to [MAX_PASSWORD_TRIES] asks; HostAuth.AskEveryTime → keyboard-interactive first, so the
 *    password sheet comes AFTER the host-key sheet, then a password-method reconnect if the server only allows
 *    `password` (net's engine takes the password up front, before the host key is known).
 *  - ShellChannel → term's [ShellChannelTransport] (TerminalExit mapping is term's).
 *  - ConnectError.code → [FailureCause] via [ConnectFailure.causeForNetCode]; a Disconnect of kind USER is silent.
 *  - RC3-10 (fix4-flow): net's route steps → [ConnectCallbacks.onStage]; while a host-key / password / answers prompt
 *    holds the connect thread, [PromptWatchTransport] keeps reading the socket, so a connection that is closed or reset
 *    under the prompt (the server giving up at LoginGraceTime → EOF, an RST, an Access / edge close) is noticed at once:
 *    the attempt fails with AUTH_TIMED_OUT (or CONNECTION_DROPPED) and [ConnectCallbacks.abandonPrompts] closes the
 *    sheet, instead of the user typing into a connection that is already gone. A SILENT network loss (no FIN / RST
 *    reaches the phone) is not noticed while the prompt is up — the pump only sees EOF, RST or an I/O error, and no
 *    keepalive runs before authentication — so that case still waits for the user's answer or the registry's 10-minute
 *    prompt timeout.
 *
 * Secrets: the private key and password byte arrays this class makes are zeroed after each attempt. Net's API takes
 * keyboard-interactive answers and Access credentials as Strings, which can't be zeroed (noted in app-core.md).
 */
object NetSshConnector : SshConnector {
    const val MAX_PASSWORD_TRIES = 3

    private val ACCESS_RETRY_CODES = setOf("access_login_required", "access_expired", "access_token_rejected")

    override fun connect(request: ConnectRequest, callbacks: ConnectCallbacks, cancel: CancelCheck): SshConnection {
        // 0.4 (net04, P-5): a jump target is a chain of sessions (connectJump); everything else is one session.
        if (request.host.route is Route.Jump) return connectJump(request, callbacks, cancel)
        return NetConnection(connectLeg(request, callbacks, cancel, via = null, legDescription = ""))
    }

    /**
     * 0.4 (net04, POWER_CONTRACT P-5): Route.Jump(via) — hop 1 over its own route (Direct or Cloudflare Access: the same
     * [connectLeg] as any host), then each next hop and finally the target over a direct-tcpip channel on the previous
     * session ([HopTransport]). Every hop is a full SSH session of its own: its host key under [HopInfo.knownHostId], its
     * own saved auth and prompts ([ConnectCallbacks.forHop]), its own keepalive. A failure on a hop is attributed to it
     * ([ConnectFailure.hop]); every session opened so far is closed. The chain becomes one [NetConnection]: terminal,
     * files, exec and forwards ride the target's session; any session ending ends them all.
     */
    private fun connectJump(request: ConnectRequest, callbacks: ConnectCallbacks, cancel: CancelCheck): SshConnection {
        val hops = JumpChain.plan(request.host, request.hopLookup)
        val sessions = ArrayList<SshSession>(hops.size + 1)
        var current: HopInfo? = null
        try {
            for (hop in hops) {
                current = hop
                if (cancel.isCancelled()) throw ConnectFailure(FailureCause.AUTH_CANCELLED, "Canceled")
                val cb = callbacks.forHop(hop)
                    ?: throw ConnectFailure(FailureCause.JUMP_INVALID, "This connection can't go through jump hosts", netCode = "jump_unsupported")
                val req = ConnectRequest(hop.host, hop.knownHostId, request.keepAliveSec, request.connectTimeoutMs, request.attempt)
                sessions += connectLeg(req, cb, cancel, via = sessions.lastOrNull(), legDescription = "direct-tcpip via jump host ${hop.index - 1}")
            }
            current = null
            if (cancel.isCancelled()) throw ConnectFailure(FailureCause.AUTH_CANCELLED, "Canceled")
            val target = connectLeg(request, callbacks, cancel, via = sessions.last(), legDescription = "direct-tcpip via jump host ${hops.size}")
            return NetConnection(target, sessions.toList(), hops)
        } catch (e: ConnectFailure) {
            closeAll(sessions)
            // A refused / failed direct-tcpip open is the FORWARDING hop's answer (the one before the leg being opened;
            // for the target's leg the last hop), not the hop (or target) it was meant to reach.
            val forwarder = if (e.netCode == "jump_prohibited" || e.netCode == "jump_unreachable") {
                current?.let { c -> hops.getOrNull(c.index - 2) } ?: hops.lastOrNull()
            } else current
            throw forwarder?.let { e.onHop(it) } ?: e
        } catch (e: Throwable) {
            closeAll(sessions)
            throw e
        }
    }

    /** Last opened first, so no session sees its upstream go before it is closed itself. */
    private fun closeAll(sessions: List<SshSession>) {
        for (s in sessions.asReversed()) try { s.close() } catch (_: Exception) { }
    }

    /**
     * One authenticated SSH session to [request]'s host: over the host's own route ([via] null: TCP or the Access
     * WebSocket), or over a direct-tcpip channel on [via] (a jump chain's hop 2..n or its target; [legDescription] = the
     * transport's description, no host names). Same auth, retries and prompt watching either way.
     */
    private fun connectLeg(request: ConnectRequest, callbacks: ConnectCallbacks, cancel: CancelCheck, via: SshSession?,
                           legDescription: String): SshSession {
        val host = request.host
        val route = host.route
        // 0.4 (net04): only a leg over the host's own Access route talks to Cloudflare (a hop 2..n is reached by its hop).
        val accessLeg = via == null && route is Route.CloudflareAccess
        // IDN hostnames are kept in Unicode in the model; DNS and the SSH layer get the ASCII (punycode) form.
        val dnsHost = sshHostOf(host)
        var access: AccessSecret? = null
        var accessRetried = false
        var password: CharArray? = null
        val tries = PasswordTries()
        // RC3-10: this attempt's transport (watched while a prompt is open) and whether its Access hop passed.
        var watched: PromptWatchTransport? = null
        var accessOk = false
        fun stage(st: ConnectStage) = try { callbacks.onStage(st, accessOk) } catch (_: RuntimeException) { }
        val steps = RouteListener { step, result ->
            when (result) {
                is StepResult.Started -> stage(when (step) {
                    RouteStep.DNS -> ConnectStage.DNS
                    RouteStep.TCP, RouteStep.TLS -> if (accessLeg) ConnectStage.ACCESS else ConnectStage.SSH
                    RouteStep.ACCESS -> ConnectStage.ACCESS
                    RouteStep.SSH_BANNER, RouteStep.HOST_KEY -> ConnectStage.SSH
                    RouteStep.AUTH -> ConnectStage.AUTH
                })
                is StepResult.Ok -> if (step == RouteStep.ACCESS) { accessOk = true; stage(ConnectStage.SSH) }
                else -> Unit
            }
        }
        try {
            if (host.auth is HostAuth.Password && !request.keyOnly) {
                // Saved password: returned without UI (or the UI asks if it's gone from the Vault).
                password = callbacks.password(passwordPrompt(host), retry = false)
                    ?: throw ConnectFailure(FailureCause.AUTH_CANCELLED, "Canceled")
                tries.asked++
            }
            while (true) {
                if (cancel.isCancelled()) throw ConnectFailure(FailureCause.AUTH_CANCELLED, "Canceled")
                // Route → transport: shared with RouteTestRunner (transportFor, end of this file); the lambda runs for Access routes only.
                // 0.4 (net04): a leg through a jump host is a direct-tcpip channel on it instead.
                val base: TransportFactory = if (via != null) HopTransport.factory(via, dnsHost, host.port, legDescription)
                else transportFor(route, dnsHost, host.port) { accessRoute ->
                    val secret = access ?: (callbacks.accessCredential(accessRoute.accessHostname, rejected = accessRetried)
                        ?: throw accessGivenUp(accessRoute, accessRetried)).also { access = it }
                    secret.toCredential()
                }
                watched = null
                val transport = TransportFactory { t, l -> PromptWatchTransport(base.open(t, l)).also { watched = it } }
                val attempt = Attempt(callbacks, host, tries) { watched }
                val keyBytes = (host.auth as? HostAuth.Key)?.let { a -> callbacks.withPrivateKey(a.keyId) { it.copyOf() } }
                val pwBytes = password?.let { utf8(it) }
                try {
                    val auth = ArrayList<AuthMethod>(3)
                    if (keyBytes != null) auth += AuthMethod.PublicKey(keyBytes, null, label = "for ${host.displayName}")
                    if (pwBytes != null) auth += AuthMethod.Password(pwBytes)
                    // RC3-09: a key check offers the key and nothing else (no password, no answers).
                    if (!request.keyOnly) auth += AuthMethod.KeyboardInteractive(attempt)
                    else if (keyBytes == null) throw ConnectFailure(FailureCause.KEY_UNUSABLE, "No key to check")
                    val spec = ConnectSpec(
                        host = dnsHost,
                        port = host.port,
                        user = host.username,
                        transport = transport,
                        auth = auth,
                        hostKeyVerifier = attempt,
                        timeouts = Timeouts(connectMs = request.connectTimeoutMs),
                        keepaliveIntervalSec = request.keepAliveSec.coerceAtLeast(0),
                        listener = steps,
                    )
                    val session = withCancel(cancel) { sig -> SshSession.connect(spec, sig) }
                    return session
                } catch (e: ConnectError) {
                    attempt.failure?.let { throw it }
                    if (cancel.isCancelled()) throw ConnectFailure(FailureCause.AUTH_CANCELLED, "Canceled", e)
                    if (request.keyOnly && e is SshError.AuthFailed) throw failureOf(e, afterConnected = false).let {
                        if (it.reason == FailureCause.AUTH_NO_METHOD || it.reason == FailureCause.AUTH_FAILED) it
                        else ConnectFailure(FailureCause.AUTH_FAILED, it.message ?: "The server didn't accept the key", e, netCode = e.code)
                    }
                    if (tries.exhausted || tooManyAuthFailures(e)) {
                        throw ConnectFailure(FailureCause.AUTH_FAILED, "The server didn't accept the password ($MAX_PASSWORD_TRIES tries).", e)
                    }
                    if (accessLeg && route is Route.CloudflareAccess && !accessRetried && e.code in ACCESS_RETRY_CODES) {
                        accessRetried = true
                        access?.wipe(); access = null
                        continue
                    }
                    if (e is SshError.AuthFailed && host.auth !is HostAuth.Key && tries.asked < MAX_PASSWORD_TRIES) {
                        if ("password" in e.serverAllows) {
                            val pw = callbacks.password(passwordPrompt(host), retry = tries.asked > 0)
                                ?: throw ConnectFailure(FailureCause.AUTH_CANCELLED, "Canceled", e)
                            tries.asked++
                            password?.fill('\u0000'); password = pw
                            continue
                        }
                        if ("keyboard-interactive" in e.serverAllows && attempt.answered) continue // wrong answer: ask again
                    }
                    throw failureOf(e, afterConnected = false)
                } finally {
                    keyBytes?.fill(0)
                    pwBytes?.fill(0)
                }
            }
        } finally {
            password?.fill('\u0000')
            access?.wipe()
        }
    }

    private fun accessGivenUp(route: Route.CloudflareAccess, rejected: Boolean): ConnectFailure =
        if (rejected && route.auth is AccessAuth.ServiceToken) {
            ConnectFailure(FailureCause.ACCESS_DENIED, "Cloudflare Access didn't accept the service token for ${route.accessHostname}")
        } else {
            ConnectFailure(FailureCause.ACCESS_SIGN_IN_CANCELLED, "Sign-in for ${route.accessHostname} was canceled")
        }

    internal fun passwordPrompt(host: Host) = "Password for ${host.username}@${host.hostname}"

    /**
     * 1.2.6 fix59 (rev-vc53 SHOULD-2): the net code for a ConnectError, the one place that splits net's "tls" by reason
     * (certificate → "tls", cut off → [ConnectFailure.NET_TLS_HANDSHAKE], other handshake failures →
     * [ConnectFailure.NET_TLS_REJECTED]). Used by failureOf, CoreRouteTester and CoreBinding. (Here, not in SshConnector.kt,
     * which stays free of core.net for the core suite.) 1.2.7 fix60: delegates to core.net NetCodes.of, where the mapping
     * now lives (rev-vc54b NIT-2).
     */
    fun netCodeOf(e: ConnectError): String = com.lulabs.consolu.core.net.NetCodes.of(e) // 1.2.7 fix60: pure, net_unit-tested

    /** net's ConnectError → the UI's cause. */
    internal fun failureOf(e: ConnectError, afterConnected: Boolean): ConnectFailure {
        // 1.2.6 fix59: net's "tls" split by reason (a handshake cut off → Try again; see netCodeOf).
        val code = netCodeOf(e)
        val cause = when {
            e is SshError.AuthFailed && e.tried.isEmpty() && e.serverAllows.isNotEmpty() -> FailureCause.AUTH_NO_METHOD
            tooManyAuthFailures(e) -> FailureCause.AUTH_FAILED
            else -> ConnectFailure.causeForNetCode(code, afterConnected)
        }
        val msg = when {
            e is SshError.KeyUnusable -> "The saved key for this host can't be used (it may be damaged). Import it again in Vault."
            else -> e.message ?: cause.name
        }
        return ConnectFailure(cause, msg, e, netCode = code)
    }

    /** Bridges SessionManager's polled [CancelCheck] to net's pushed [CancelSignal] while [block] runs. */
    private fun <T> withCancel(cancel: CancelCheck, block: (CancelSignal) -> T): T {
        val signal = CancelSignal()
        val done = AtomicBoolean(false)
        val watcher = Thread({
            try {
                while (!done.get()) {
                    if (cancel.isCancelled()) { signal.cancel(); return@Thread }
                    Thread.sleep(150)
                }
            } catch (_: InterruptedException) {
            }
        }, "consolu-connect-cancel")
        watcher.isDaemon = true
        watcher.start()
        try {
            return block(signal)
        } finally {
            done.set(true)
            watcher.interrupt()
        }
    }

    private fun utf8(chars: CharArray): ByteArray {
        val bb = Charsets.UTF_8.newEncoder().encode(java.nio.CharBuffer.wrap(chars))
        val out = ByteArray(bb.remaining())
        bb.get(out)
        if (bb.hasArray()) bb.array().fill(0)
        return out
    }

    private class PasswordTries {
        @Volatile
        var asked = 0

        /** The keyboard-interactive prompter refused a 4th ask in the same connection. */
        @Volatile
        var exhausted = false
    }

    /** OpenSSH ends the connection after MaxAuthTries with SSH_MSG_DISCONNECT 2 "Too many authentication failures". */
    private fun tooManyAuthFailures(e: ConnectError) =
        (e.message ?: "").contains("Too many authentication failures", ignoreCase = true)

    /**
     * Per-attempt host-key verifier + keyboard-interactive prompter; keeps the first callback failure. [transport] = the
     * attempt's open transport (null before it opened): watched while a callback (which may show a prompt) runs.
     */
    private class Attempt(val callbacks: ConnectCallbacks, val host: Host, val tries: PasswordTries,
                          val transport: () -> PromptWatchTransport?) : HostKeyVerifier, KbdPrompter {
        @Volatile
        var failure: ConnectFailure? = null

        @Volatile
        var answered = false

        /**
         * RC3-10: runs [block] (a callback that may wait for the user) with the transport watched. JSch's connect thread
         * is the only reader of the socket and it is parked in [block], so nobody would see the server hang up.
         */
        private inline fun <T> watching(block: () -> T): T {
            val w = transport()
            w?.watch(PROMPT_WATCH_ARM_MS) { e -> connectionDied(e) }
            try {
                return block()
            } finally {
                w?.unwatch()
            }
        }

        /** The connection ended under an open prompt: record why (thrown when connect() unwinds) and close the prompt. */
        private fun connectionDied(e: IOException?) {
            if (failure == null) failure = if (e == null) {
                ConnectFailure(FailureCause.AUTH_TIMED_OUT, "The server closed the connection while it waited for the sign-in", netCode = "auth_timeout")
            } else {
                ConnectFailure(FailureCause.CONNECTION_DROPPED, "The connection was lost while waiting for the sign-in (${e.javaClass.simpleName})", e, netCode = "lost")
            }
            try { callbacks.abandonPrompts() } catch (_: RuntimeException) { }
        }

        override fun verify(info: com.lulabs.consolu.core.ssh.HostKeyInfo): HostKeyDecision = try {
            when (watching { callbacks.verifyHostKey(info.keyType, info.publicKeyBlob) }) {
                HostKeyVerdict.ACCEPT -> HostKeyDecision.ACCEPT
                HostKeyVerdict.REJECT -> HostKeyDecision.REJECT
                HostKeyVerdict.MISMATCH -> HostKeyDecision.MISMATCH
            }
        } catch (e: ConnectFailure) {
            failure = e; HostKeyDecision.REJECT
        } catch (e: RuntimeException) {
            failure = ConnectFailure(FailureCause.UNKNOWN, "Host key check failed: ${e.javaClass.simpleName}", e); HostKeyDecision.REJECT
        }

        override fun prompt(name: String, instruction: String, prompts: List<KbdPrompt>): List<String>? {
            if (prompts.isEmpty()) return emptyList()
            try {
                val one = prompts.singleOrNull()
                if (one != null && !one.echo && looksLikePassword(one.text)) {
                    // JSch repeats keyboard-interactive in the same connection after a wrong answer: cap the asks.
                    // RC11-R02: every null below (cap reached, sheet cancelled) makes core/ssh Prompts throw KbdAbort, so JSch
                    // aborts the connect WITHOUT sending an (empty) answer → no extra failed login on the server; connect()'s
                    // catch then checks tries.exhausted before classifying the SshError.Cancelled it gets.
                    if (tries.asked >= MAX_PASSWORD_TRIES) { tries.exhausted = true; return null }
                    val pw = watching { callbacks.password(one.text.trim().ifEmpty { passwordPrompt(host) }, retry = tries.asked > 0) } ?: return null
                    tries.asked++
                    answered = true
                    return try { listOf(String(pw)) } finally { pw.fill('\u0000') }
                }
                val answers = watching { callbacks.keyboardInteractive(name, instruction, prompts.map { KiPrompt(it.text, it.echo) }) } ?: return null
                answered = true
                return try { answers.map { String(it) } } finally { answers.forEach { it.fill('\u0000') } }
            } catch (e: ConnectFailure) {
                failure = e
                return null
            }
        }

        private fun looksLikePassword(text: String): Boolean {
            val t = text.lowercase()
            return "password" in t || "passwort" in t || "密碼" in t || "密码" in t || "パスワード" in t
        }
    }

    /**
     * One authenticated net session as SessionManager's [SshConnection]. 0.4 (net04, P-5): with [hopSessions] (a jump
     * chain, hop 1 first) the connection is the whole chain: channels open on [session] (the target); the end fields
     * (trigger, detail, inbound age) come from the session that ended FIRST in chain order ([root]); [close] closes the
     * target, then the hops from the last to hop 1.
     */
    private class NetConnection(
        val session: SshSession,
        val hopSessions: List<SshSession> = emptyList(),
        val hops: List<HopInfo> = emptyList(),
    ) : SshConnection {
        private val shells = CopyOnWriteArrayList<ShellChannel>()

        /** Hop 1 … hop n, then the target. */
        private val chain: List<SshSession> = hopSessions + session

        /**
         * The session whose end ended the chain: the first one (hop 1 first) that is no longer connected — an upstream end
         * reaches the sessions behind it as an EOF on their direct-tcpip channel, so the earliest ended one is the cause.
         */
        private fun root(): SshSession = chain.firstOrNull { !it.isConnected } ?: session

        private fun hopOf(s: SshSession): HopInfo? = hopSessions.indexOf(s).takeIf { it >= 0 }?.let { hops.getOrNull(it) }

        override val isOpen: Boolean get() = chain.all { it.isConnected }

        override val diagnostics: String? get() = try {
            if (hopSessions.isEmpty()) session.diagnostics()
            else session.diagnostics() + hopSessions.mapIndexed { i, s -> " | hop ${i + 1}: " + s.diagnostics() }.joinToString("")
        } catch (_: RuntimeException) { null }

        override val endTrigger: String? get() = root().endTrigger

        override val endDetail: String? get() = try {
            val r = root()
            val hop = hopOf(r)
            val d = r.endDetail()
            if (hop == null) d else listOfNotNull("jump_hop=${hop.index}/${hop.count}", d).joinToString(" ")
        } catch (_: RuntimeException) { null } // 0.3 conn03

        override val inboundAgeMs: Long get() = try { root().lastInboundAgeMs } catch (_: RuntimeException) { -1 }

        /** The latest shell-channel open time (ms), set by every [openShell] (RC9-E17: a Reconnect on this connection
         *  opens a new shell; the workspace subtitle showed the first one's figure for hours). */
        @Volatile private var shellOpenMs: Long = -1

        override val serverInfo: Map<String, String> get() = baseInfo.let { b ->
            val ms = shellOpenMs
            if (ms < 0) b else b + (ServerInfoKeys.SHELL_OPEN_MS to ms.toString())
        }

        private val baseInfo: Map<String, String> = buildMap {
            put(ServerInfoKeys.FINGERPRINT, session.hostKey.fingerprint)
            put(ServerInfoKeys.HOST_KEY_TYPE, session.hostKey.keyType)
            put(ServerInfoKeys.SERVER_VERSION, session.serverVersion)
            val n = session.negotiated
            put(ServerInfoKeys.KEX, n.kex)
            put(ServerInfoKeys.CIPHER, if (n.cipherC2S == n.cipherS2C) n.cipherC2S else "${n.cipherC2S} / ${n.cipherS2C}")
            val mac = n.macC2S ?: n.macS2C
            if (mac != null) put(ServerInfoKeys.MAC, mac)
            put(ServerInfoKeys.ROUTE, session.transportDescription)
            put(ServerInfoKeys.AUTH_METHOD, session.authMethod)
            put(ServerInfoKeys.CONNECT_MS, session.connectMs.toString())
            if (hopSessions.isNotEmpty()) {
                // 0.4 (net04): the route starts at hop 1's own transport; the legs are sequential, so the connect time adds up.
                put(ServerInfoKeys.ROUTE, hopSessions[0].transportDescription + " → direct-tcpip ×" + hopSessions.size)
                put(ServerInfoKeys.CONNECT_MS, chain.sumOf { it.connectMs }.toString())
                put(ServerInfoKeys.JUMP_VIA, JumpChain.describe(hops))
                put(ServerInfoKeys.JUMP_HOPS, hopSessions.size.toString())
            }
            // 0.4 (net04, drops04 F2): the edge colo of the connection's own Cloudflare leg (hop 1 for a chain).
            (hopSessions.firstOrNull() ?: session).edgeColo?.let { put(ServerInfoKeys.EDGE_COLO, it) }
        }

        override fun openShell(request: ShellRequest): TerminalTransport {
            val t0 = System.nanoTime()
            val ch = try {
                session.openShell(request.term, request.cols, request.rows, request.widthPx, request.heightPx, request.env, request.command)
            } catch (e: ConnectError) {
                throw failureOf(e, afterConnected = true)
            }
            shellOpenMs = (System.nanoTime() - t0) / 1_000_000
            shells.add(ch)
            return ShellChannelTransport(ch)
        }

        override fun exec(command: String, timeoutMs: Long): ExecOutput = exec(command, timeoutMs, null)

        /** 0.4 (net04): [maxOutputBytes] non-null = stop + close the channel once a stream passes it (SshSession.exec stopAtCap). */
        override fun exec(command: String, timeoutMs: Long, maxOutputBytes: Int?): ExecOutput {
            val r = try {
                if (maxOutputBytes == null) session.exec(command, timeoutMs)
                else session.exec(command, timeoutMs, maxOutputBytes.coerceIn(1, 4 shl 20), stopAtCap = true)
            } catch (e: ConnectError) {
                throw failureOf(e, afterConnected = true)
            }
            return ExecOutput(r.stdout, r.stderr, r.exitCode, r.exitSignal, r.timedOut, r.truncated)
        }

        override fun openRaw(request: RawChannelRequest): RawChannel = try {
            session.openRaw(request)
        } catch (e: ConnectError) {
            throw failureOf(e, afterConnected = true)
        }

        override fun setDisconnectListener(listener: (ConnectFailure?) -> Unit) {
            if (hopSessions.isNotEmpty()) return setChainListener(listener)
            session.addDisconnectListener { d ->
                when (d.kind) {
                    Disconnect.Kind.USER -> Unit
                    else -> {
                        // The server hung up after every shell ended on its own (`exit`, `logout`): a clean close — unless a
                        // file channel was still open then (0.2: a leased connection outlives its shell; Files was busy).
                        val clean = d.kind == Disconnect.Kind.SERVER && shells.isNotEmpty() &&
                            shells.all { it.exitStatus != null || it.exitSignal != null } && session.rawChannelsOpenAtEnd == 0
                        listener(if (clean) null else d.error?.let { failureOf(it, afterConnected = true) }
                            ?: ConnectFailure(FailureCause.CONNECTION_DROPPED, "The connection ended"))
                    }
                }
            }
        }

        /**
         * 0.4 (net04, P-5): any session of the chain ending (not by [close]) ends the chain — once. The failure is the
         * [root]'s (attributed to its hop); every other session is closed (their USER ends are silent). A clean `exit`
         * counts only when the target itself ended first.
         */
        private fun setChainListener(listener: (ConnectFailure?) -> Unit) {
            val fired = AtomicBoolean(false)
            for (s in chain) s.addDisconnectListener { d ->
                if (d.kind == Disconnect.Kind.USER || !fired.compareAndSet(false, true)) return@addDisconnectListener
                val r = root()
                val rd = if (r === s) d else r.disconnect ?: d
                val hop = hopOf(r)
                val clean = hop == null && rd.kind == Disconnect.Kind.SERVER && shells.isNotEmpty() &&
                    shells.all { it.exitStatus != null || it.exitSignal != null } && session.rawChannelsOpenAtEnd == 0
                for (o in chain.asReversed()) if (o !== r) try { o.close() } catch (_: Exception) { }
                val f = if (clean) null else (rd.error?.let { failureOf(it, afterConnected = true) }
                    ?: ConnectFailure(FailureCause.CONNECTION_DROPPED, "The connection ended"))
                listener(if (f != null && hop != null) f.onHop(hop) else f)
            }
        }

        /** SHOULD-02: one keepalive now + up to [PROBE_REPLY_MS] for the answer (net's SshSession.checkAliveNow); 0.4: hop 1 first. */
        override fun checkAlive(): Boolean = chain.all { it.checkAliveNow(PROBE_REPLY_MS) }

        override fun close() {
            for (s in chain.asReversed()) try { s.close() } catch (_: Exception) { }
        }
    }

    /** Reply deadline of the network-change probe: generous for slow mobile links, far below the watchdog's ~2 min. */
    const val PROBE_REPLY_MS = 15_000L

    /** RC3-10: a callback still waiting after this long is a prompt on screen → the transport gets watched. */
    const val PROMPT_WATCH_ARM_MS = 400L
}

/**
 * RC3-10 (fix4-flow): a [StreamTransport] whose input can be watched while a prompt parks JSch's connect thread.
 *
 * During the handshake JSch reads the socket only from the thread that called connect(), and that thread is blocked in
 * our host-key / password / answers callback while the sheet is up. A server that stops waiting (OpenSSH LoginGraceTime
 * → "Timeout before authentication", plain FIN) or a connection reset was therefore noticed only after the user
 * answered — RC3 showed the password sheet again on a connection that was long gone. With the pump, a close or reset
 * (EOF / I/O error on [inner]) is noticed at once; a silent network loss (Wi-Fi gone without FIN / RST, a NAT timeout) is
 * not: the pump just times out every [POLL_MS], and no keepalive runs before authentication that could fail.
 *
 * [watch] (a callback that may prompt started): if it is still running after the arm delay
 * ([NetSshConnector.PROMPT_WATCH_ARM_MS]) a pump thread takes over reading [inner] into a buffer; EOF / an I/O error calls the watcher at once (not after our own [close], e.g. a cancel). [unwatch] (prompt
 * closed): the pump hands the stream back after its current read (data arrives → buffered → served first; or its
 * [POLL_MS] poll ends). Reads are served from the buffer while the pump owns the stream, honouring [setReadTimeoutMs]
 * (SocketTimeoutException, nothing lost), then go straight to [inner] again — no copy and no extra thread for the rest
 * of the session. Connects without a prompt never start a pump.
 */
internal class PromptWatchTransport(private val inner: StreamTransport) : StreamTransport {
    private val lock = Object()
    private val chunks = ArrayDeque<ByteArray>()
    private var head = 0
    private var buffered = 0
    private var pumping = false
    private var stop = false
    private var eof = false
    private var error: IOException? = null
    private var readTimeoutMs = 0
    private var watcher: ((IOException?) -> Unit)? = null
    private var armTask: java.util.concurrent.ScheduledFuture<*>? = null
    @Volatile private var closed = false

    /** Pump threads started (tests: 0 for a prompt-free connect). */
    @Volatile var pumpsStarted = 0
        private set

    override val output: OutputStream get() = inner.output
    override val description: String get() = inner.description

    /** fix4-rf F4-SHOULD-1: the inner WebSocket's close code, so SshSession's end reason keeps "WebSocket close NNNN". */
    override val peerCloseCode: Int? get() = inner.peerCloseCode
    override val pingStats: com.lulabs.consolu.core.net.PingStats? get() = inner.pingStats
    override val peerCloseReasonText: String? get() = inner.peerCloseReasonText // 0.3 conn03
    override val edgeColo: String? get() = inner.edgeColo // 0.4 net04 (drops04 F2)

    override fun setReadTimeoutMs(ms: Int) {
        synchronized(lock) {
            readTimeoutMs = ms
            if (!pumping) inner.setReadTimeoutMs(ms)
        }
    }

    override fun close() {
        closed = true
        try {
            inner.close()
        } finally {
            synchronized(lock) { lock.notifyAll() }
        }
    }

    /**
     * A callback that may show a prompt started (JSch's connect thread is parked in it until [unwatch]). If it is still
     * running after [armMs], a pump starts reading and EOF / errors reach [onDead] (once, on the pump thread).
     */
    fun watch(armMs: Long, onDead: (IOException?) -> Unit) {
        var deadNow = false
        var err: IOException? = null
        synchronized(lock) {
            if (closed) return
            stop = false
            if (eof || error != null) {
                deadNow = true; err = error
            } else {
                watcher = onDead
                armTask?.cancel(false)
                armTask = ARMER.schedule({ arm() }, armMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
        }
        if (deadNow) onDead(err)
    }

    /** The callback returned: no more [watch] callbacks; the pump (if any) hands the stream back. */
    fun unwatch() {
        synchronized(lock) {
            watcher = null
            stop = true
            armTask?.cancel(false)
            armTask = null
            lock.notifyAll()
        }
    }

    /** Still inside the callback after the arm delay: a prompt is on screen. The pump takes over reading. */
    private fun arm() {
        synchronized(lock) {
            if (stop || closed || watcher == null || pumping) return
            pumping = true
            pumpsStarted++
        }
        val t = Thread({ pump() }, "consolu-prompt-watch")
        t.isDaemon = true
        t.start()
    }

    private fun pump() {
        try {
            synchronized(lock) {
                if (stop || closed) return
                inner.setReadTimeoutMs(POLL_MS)
            }
            val b = ByteArray(8192)
            while (true) {
                synchronized(lock) { if (stop || closed) return }
                val n = try {
                    inner.input.read(b)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                if (n < 0) { dead(null); return }
                if (n > 0) synchronized(lock) {
                    chunks.addLast(b.copyOf(n)); buffered += n; lock.notifyAll()
                }
            }
        } catch (e: IOException) {
            dead(e)
        } catch (_: InterruptedException) {
        } finally {
            synchronized(lock) {
                if (!eof && error == null && !closed) try { inner.setReadTimeoutMs(readTimeoutMs) } catch (_: Exception) { }
                pumping = false
                lock.notifyAll()
            }
        }
    }

    private fun dead(e: IOException?) {
        val w: ((IOException?) -> Unit)?
        synchronized(lock) {
            if (e == null) eof = true else error = e
            lock.notifyAll()
            w = if (closed) null else watcher
            watcher = null
        }
        w?.invoke(e)
    }

    private fun take(b: ByteArray, off: Int, len: Int): Int {
        var n = 0
        while (n < len && chunks.isNotEmpty()) {
            val c = chunks.first()
            val k = minOf(len - n, c.size - head)
            System.arraycopy(c, head, b, off + n, k)
            n += k; head += k
            if (head == c.size) { chunks.removeFirst(); head = 0 }
        }
        buffered -= n
        return n
    }

    override val input: InputStream = object : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            val n = read(one, 0, 1)
            return if (n <= 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            synchronized(lock) {
                val deadline = if (readTimeoutMs > 0) System.nanoTime() + readTimeoutMs * 1_000_000L else 0L
                while (true) {
                    if (buffered > 0) return take(b, off, len)
                    error?.let { throw it }
                    if (eof) return -1
                    if (!pumping) break
                    if (closed) throw IOException("transport closed")
                    try {
                        if (deadline == 0L) lock.wait() else {
                            val left = (deadline - System.nanoTime()) / 1_000_000L
                            if (left <= 0) throw SocketTimeoutException("Read timed out")
                            lock.wait(left)
                        }
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw InterruptedIOException("interrupted")
                    }
                }
            }
            return inner.input.read(b, off, len)
        }

        override fun available(): Int {
            synchronized(lock) {
                if (buffered > 0) return buffered
                if (pumping) return 0
            }
            return inner.input.available()
        }

        override fun close() {
            try {
                inner.input.close()
            } finally {
                synchronized(lock) { lock.notifyAll() }
            }
        }
    }

    companion object {
        /** How often the pump looks up from a quiet socket to see whether it should hand the stream back. */
        const val POLL_MS = 500

        /** One daemon timer for every transport's arm delay (cancelled arms are dropped from its queue). */
        private val ARMER: java.util.concurrent.ScheduledThreadPoolExecutor by lazy {
            java.util.concurrent.ScheduledThreadPoolExecutor(1) { r -> Thread(r, "consolu-prompt-arm").apply { isDaemon = true } }
                .apply { removeOnCancelPolicy = true }
        }
    }
}

// ---- Shared with RouteTestRunner (Add/Edit host → "Test route"), so the probe opens the same transport a connect would
// (ui-wire REQUEST 1, lane rc2). Were private / inline in NetSshConnector; moved out unchanged. Pure Kotlin.

/**
 * The hostname DNS and the SSH layer get: IDN hostnames stay Unicode in the model, the wire gets ASCII (punycode).
 * 1.2 fix52 (sec-vc47 MUST-1 / NIT-6): never the raw Unicode name — a name QuickConnect refuses (an IDNA2003/2008
 * deviation or silently-dropped character, or not a host name after conversion) fails here with "bad_host_name" (card
 * "This host name can't be used", Edit host) before anything is sent. A plain-ASCII name keeps the old passthrough.
 */
internal fun sshHostOf(host: Host): String = QuickConnect.toAsciiHost(host.hostname)
    ?: host.hostname.takeIf { h -> h.all { it.code < 128 } }
    ?: throw ConnectFailure(FailureCause.ACCESS_BAD_ORIGIN, "The host name can't be used safely.", netCode = "bad_host_name")

/**
 * Route.Direct → TCP to [sshHost]:[port]; Route.CloudflareAccess → the Access WebSocket on its Access hostname with the
 * credential [accessCredential] returns. [accessCredential] runs only for Access routes, once, before the factory is
 * built; whatever it throws propagates unchanged (inline, so callers keep their own control flow).
 */
internal inline fun transportFor(route: Route, sshHost: String, port: Int,
                                 accessCredential: (Route.CloudflareAccess) -> AccessCredential): TransportFactory =
    when (route) {
        is Route.CloudflareAccess -> AccessTransportFactory(route.accessHostname, accessCredential(route))
        Route.Direct -> TcpTransport.factory(sshHost, port)
        // 0.4 (net04, P-5): a jump target has no transport of its own — NetSshConnector.connect builds the hop chain
        // (hop 1 over ITS route through this function, the rest over direct-tcpip) and RouteTestRunner.prepare refuses
        // Jump routes before calling this. Reaching here is a caller bug, not a user error.
        is Route.Jump -> throw IllegalArgumentException("Route.Jump has no single transport (the connector builds the hop chain)")
    }

/** [AccessSecret] → lane net's [AccessCredential] (Strings: net's API takes no CharArray yet — NIT-04, 0.2). */
internal fun AccessSecret.toCredential(): AccessCredential = when (this) {
    is AccessSecret.AppToken -> AccessCredential.AppToken(String(jwt))
    is AccessSecret.ServiceToken -> AccessCredential.ServiceToken(String(clientId), String(clientSecret))
}
