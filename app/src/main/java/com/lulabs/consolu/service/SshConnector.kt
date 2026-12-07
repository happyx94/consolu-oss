package com.lulabs.consolu.service

import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.term.TerminalTransport

/**
 * The seam between SessionManager (lane app-core) and the SSH engine (lane net, `core/ssh` + `core/cf` + `core/net`).
 * Pure Kotlin. Until net publishes "API FOR OTHER LANES", [PendingNetConnector] fills this in and every connect
 * fails with [FailureCause.ENGINE_MISSING]; the adapter to net's real API replaces it (one file, `NetSshConnector`).
 */
interface SshConnector {
    /**
     * Opens and authenticates one SSH connection. Blocking; called on a SessionManager worker thread (never main).
     * Must call [ConnectCallbacks.verifyHostKey] before authenticating and honour a false answer; must check
     * [CancelCheck.isCancelled] between steps. Failures throw [ConnectFailure].
     */
    @Throws(ConnectFailure::class)
    fun connect(request: ConnectRequest, callbacks: ConnectCallbacks, cancel: CancelCheck): SshConnection
}

class ConnectRequest(
    val host: Host,
    /** [com.lulabs.consolu.core.model.KnownHost.idFor] of the host. */
    val knownHostId: String,
    /** 0 = off. */
    val keepAliveSec: Int,
    val connectTimeoutMs: Int = 15_000,
    /** 1 for the first attempt, 2+ for reconnects (net may log it; no behavioural change expected). */
    val attempt: Int = 1,
    /**
     * RC3-09 (fix4-flow): a sign-in check, not a session: authenticate with the host's key ONLY (no saved password, no
     * password / answers prompt, no retries), then the caller closes the connection. A refusal → AUTH_FAILED /
     * AUTH_NO_METHOD. Used by [SessionRegistry.probeKeyLogin].
     */
    val keyOnly: Boolean = false,
    /**
     * 0.4 (net04, P-5): reads a saved host by id — the hops of a [com.lulabs.consolu.core.model.Route.Jump] target, looked up
     * fresh at every attempt (an edited hop applies on the next reconnect). null = this caller can't resolve hops: a Jump
     * host then fails with [FailureCause.JUMP_INVALID] ("jump_unknown_hop"). Unused for Direct / Access routes.
     */
    val hopLookup: ((String) -> Host?)? = null,
)

/**
 * 0.4 (net04, POWER_CONTRACT P-5): one jump host of a Route.Jump chain, for the prompts and the stage line
 * ("via bastion (1/2)"). [index] is 1-based; [count] = hops in the chain (the target is not one); [host] = the saved hop
 * host (its own auth); [knownHostId] = where ITS host key is trusted (hop 1: KnownHost.idFor(hop); later hops:
 * KnownHost.idForDirect(hostname, port)); [viaIds] = ids of the hops before this one (empty for hop 1), i.e. what decides
 * which server "hostname:port" reaches (PromptTargets).
 */
data class HopInfo(val index: Int, val count: Int, val host: Host, val knownHostId: String, val viaIds: List<String> = emptyList()) {
    val label: String get() = host.displayName
    override fun toString() = "hop $index/$count" // no host name: this reaches logs
}

/** RC3-09 (fix4-flow): what [SessionRegistry.probeKeyLogin] found. */
enum class KeyProbe {
    /** The server let the key sign in (the check closed the connection right after). */
    ACCEPTED,

    /** The server refused the key for this user (or doesn't allow key sign-in for it). */
    REJECTED,

    /** Couldn't tell: the route, network, host key, Access or the key itself failed first. [KeyProbeResult.failure] says which. */
    FAILED,
}

class KeyProbeResult(
    val verdict: KeyProbe,
    val failure: FailureCause? = null,
    /** Engine line (English, may name the host) for Details — show it through ErrorReport.technicalLine. */
    val message: String? = null,
    val netCode: String? = null,
) {
    companion object {
        /**
         * F4-NIT-1 (fix4-rf): FAILED because the server's host key isn't trusted yet — the user declined nothing; a key
         * check never shows the trust sheet. failure = HOST_KEY_REJECTED. The fix is to connect once and check the key.
         */
        const val NET_UNTRUSTED_HOST = "probe_untrusted_host"

        /**
         * F4-NIT-2 (fix4-rf): FAILED because the host's route uses Cloudflare Access browser sign-in and no current
         * sign-in is saved (none, expired, or Access refused it) — a key check never opens the sign-in page.
         * failure = ACCESS_SIGN_IN_CANCELLED. The fix is to sign in (connect once), not to try the check again.
         */
        const val NET_NEEDS_SIGN_IN = "probe_needs_sign_in"
    }
}

/** Answers the engine needs while connecting. Called on the worker thread; may block waiting for the UI. */
interface ConnectCallbacks {
    /**
     * Server host key presented (before auth). ACCEPT = known match or the user accepted it now; REJECT = the user
     * declined (→ HOST_KEY_REJECTED); MISMATCH = a DIFFERENT key is trusted for this host (→ HOST_KEY_CHANGED, hard stop).
     * May block while the TOFU sheet is open.
     */
    fun verifyHostKey(keyType: String, publicKeyBlob: ByteArray): HostKeyVerdict

    /**
     * Runs [use] with the private key (OpenSSH `openssh-key-v1`, unencrypted bytes) of key [keyId]; the bytes are
     * zeroed after [use] returns, so the engine must parse/copy what it needs inside the block.
     */
    fun <R> withPrivateKey(keyId: String, use: (ByteArray) -> R): R

    /**
     * Password for password auth (and as the single answer of a one-prompt keyboard-interactive). Saved password
     * first (host auth Password), else the UI asks. null = user cancelled. Caller zeroes the array after use.
     */
    fun password(prompt: String, retry: Boolean): CharArray?

    /** Keyboard-interactive with several prompts (OTP etc.): one answer per prompt, or null = cancelled. */
    fun keyboardInteractive(name: String, instruction: String, prompts: List<KiPrompt>): List<CharArray>?

    /**
     * Cloudflare Access credentials for the WebSocket upgrade of a CloudflareAccess route.
     * [rejected] = true when the previous credential was refused (expired / revoked app token): the manager then
     * forgets it and asks the UI for a fresh sign-in. null = user cancelled the sign-in.
     */
    fun accessCredential(accessHostname: String, rejected: Boolean): AccessSecret?

    /**
     * RC3-10 (fix4-flow): the connect reached [stage] (engine route steps, so the UI can say what it is waiting for).
     * [accessOk] = the Cloudflare Access hop of this attempt has passed. Called on the worker thread; default: ignored.
     */
    fun onStage(stage: ConnectStage, accessOk: Boolean) {}

    /**
     * RC3-10 (fix4-flow): the connection behind the prompt that is open right now died (the server's LoginGraceTime
     * ran out while the user was typing, or the network went). The engine has recorded the failure it will throw; the
     * callee cancels this attempt's open prompts so their sheets close. Default: ignored. Any thread.
     */
    fun abandonPrompts() {}

    /**
     * 0.4 (net04, P-5): the answers for jump host [hop] of this attempt — its host key under [HopInfo.knownHostId], its own
     * saved auth (HostAuth of [HopInfo.host]), its own Access credential (hop 1 on an Access route), prompts that name the
     * hop. [onStage] of the returned callbacks reports the stage of THAT hop. Called on the worker thread, once per hop per
     * attempt, in chain order. Default null = this caller can't connect jump hosts: the connect fails with
     * [FailureCause.JUMP_INVALID] ("jump_unsupported"); never answer a hop with the target's callbacks (its host key
     * would be checked — and trusted — under the target's known-host id).
     */
    fun forHop(hop: HopInfo): ConnectCallbacks? = null
}

/**
 * RC3-10 (fix4-flow): where a connect attempt is, for the connecting card. [key] is the stable string the UI may read
 * from `SessionInfo.serverInfo[ServerInfoKeys.CONNECT_STAGE]` (plain strings, no compile dependency).
 */
enum class ConnectStage(val key: String) {
    /** Looking up the host (the Access hostname on an Access route). */
    DNS("dns"),

    /** TCP / TLS / WebSocket upgrade to Cloudflare Access (Access routes only). */
    ACCESS("access"),

    /** SSH banner, key exchange and host-key check (and the TCP connect on a Direct route). */
    SSH("ssh"),

    /** The server is checking a key / password. */
    AUTH("auth"),

    /** Waiting for the user: a password or sign-in-answers prompt is showing (host key and Access already passed). */
    CREDENTIALS("credentials"),

    /** Signed in; opening the shell (and tmux). */
    SHELL("shell"),
}

enum class HostKeyVerdict { ACCEPT, REJECT, MISMATCH }

class KiPrompt(val text: String, val echo: Boolean)

/**
 * What goes on the Access WebSocket request (mapped to net's `core.cf.AccessCredential` by the adapter).
 * The connector calls [wipe] when the connect attempt is over.
 */
sealed class AccessSecret {
    /** `cf-access-token: <jwt>` header (and/or `CF_Authorization` cookie), from the browser sign-in. */
    class AppToken(val jwt: CharArray) : AccessSecret()

    /** `CF-Access-Client-Id` / `CF-Access-Client-Secret` headers. */
    class ServiceToken(val clientId: CharArray, val clientSecret: CharArray) : AccessSecret()

    fun wipe() {
        when (this) {
            is AppToken -> jwt.fill('\u0000')
            is ServiceToken -> { clientId.fill('\u0000'); clientSecret.fill('\u0000') }
        }
    }
}

fun interface CancelCheck {
    fun isCancelled(): Boolean
}

/** A live, authenticated connection. */
interface SshConnection {
    val isOpen: Boolean

    /** Server's host key fingerprint ("SHA256:…") and the negotiated algorithms, for the session info sheet. */
    val serverInfo: Map<String, String>

    /**
     * Opens an interactive channel with a PTY. [command] null = the login shell; non-null = run it with a PTY
     * (tmux auto-attach). The returned transport is handed to the terminal (lane term, `TerminalSession`).
     */
    fun openShell(request: ShellRequest): TerminalTransport

    /**
     * Runs [command] WITHOUT a PTY on this already-authenticated connection (a new exec channel, no new login) and
     * collects its output; blocks up to [timeoutMs]. Throws [ConnectFailure] (e.g. CONNECTION_DROPPED when the
     * connection is gone). Used for "Install on a host…" (SshKeys.installCommand) on a live session.
     */
    fun exec(command: String, timeoutMs: Long): ExecOutput =
        throw ConnectFailure(FailureCause.ENGINE_MISSING, "This connection can't run commands")

    /**
     * 0.4 (net04, ui04-power R2-net): as [exec], with an output cap. [maxOutputBytes] null = the engine default (net:
     * 4 MiB per stream, the command runs to its end). Non-null: once stdout or stderr passes it, the engine stops reading
     * and closes the channel; the result has truncated = true and exitCode null (the command was cut off). Default here
     * (fakes / other engines): the plain [exec], then cut to the cap.
     */
    fun exec(command: String, timeoutMs: Long, maxOutputBytes: Int?): ExecOutput {
        val r = exec(command, timeoutMs)
        val cap = maxOutputBytes ?: return r
        if (r.stdout.size <= cap && r.stderr.size <= cap) return r
        return ExecOutput(r.stdout.copyOf(minOf(cap, r.stdout.size)), r.stderr.copyOf(minOf(cap, r.stderr.size)),
            null, null, r.timedOut, truncated = true)
    }

    /**
     * 0.2 (lane conn-fix): opens a non-PTY channel on this connection as raw byte streams — the "sftp" subsystem, or an
     * exec without a PTY (root browsing). Blocking (up to ~15 s for the server's answer); call on a worker. Throws
     * [ConnectFailure]: CONNECTION_DROPPED when the connection is gone; PROTOCOL + netCode "channel_failed" when the
     * server refused the subsystem / command. Closing the channel closes only that channel.
     */
    fun openRaw(request: com.lulabs.consolu.core.ssh.RawChannelRequest): com.lulabs.consolu.core.ssh.RawChannel =
        throw ConnectFailure(FailureCause.ENGINE_MISSING, "This connection can't open file channels")

    /**
     * Called once, on any thread, when the connection ends for a reason other than [close]: [cause] tells why
     * (null = clean remote close).
     */
    fun setDisconnectListener(listener: (ConnectFailure?) -> Unit)

    /**
     * Network just changed (SessionRegistry.onNetworkAvailable while CONNECTED): send one keepalive now and wait briefly
     * for the server's answer, so a socket left on the old network is found dead in one round trip instead of after the
     * keepalive watchdog (~interval × (maxMissed + 1)). Blocking; call on a worker. true = alive; false = the connection
     * is gone (the disconnect listener fires as for any drop). Default: no probe available → true.
     */
    fun checkAlive(): Boolean = true

    /**
     * 0.2 (conn-fix, gap 9): one line of connection health for the session info sheet and DEVICE CHECKS — keepalives
     * sent, current / longest silence from the server, Access WebSocket pings seen, open file channels. null = n/a.
     */
    val diagnostics: String? get() = null

    /**
     * fix12 (RC10-E01): why this connection ended, once it has (net: SshSession.endTrigger — `keepalive_timeout`,
     * `probe_timeout`, `probe_write:<Class>`, `server_disconnect`, `eof`, `eof_ws_<code>`, `read_error:<Class>[(<words>)]`,
     * `loop_exit`, `watchdog_not_connected(…)`, `user`, `unknown`). Short whitespace-free tokens, never a host / address /
     * path (fix13: a read error's message words only); SessionRegistry scrubs it again. null while open or unknown.
     */
    val endTrigger: String? get() = null

    /** fix12: ms since the server last sent any bytes (-1 = unknown) — the connection event log's `in=` field. */
    val inboundAgeMs: Long get() = -1

    /**
     * 0.3 (conn03, RC12-X03): free-text details of how this connection ended (net: SshSession.endDetail — the edge's WebSocket
     * close reason, the server's SSH disconnect text, the read error's class + message). RAW server / exception text:
     * SessionRegistry scrubs it ([SessionRegistry.scrubForLog]) before a drop record or log line. null while open / none.
     */
    val endDetail: String? get() = null

    fun close()
}

/** Result of [SshConnection.exec]. Output is capped (net: 4 MiB per stream; [truncated] = some was dropped). */
class ExecOutput(
    val stdout: ByteArray,
    val stderr: ByteArray,
    /** Remote exit status; null if the command ended by a signal or the timeout hit first. */
    val exitCode: Int?,
    val exitSignal: String?,
    val timedOut: Boolean,
    val truncated: Boolean,
) {
    val ok: Boolean get() = exitCode == 0 && !timedOut
    fun stdoutText(): String = String(stdout, Charsets.UTF_8)
    fun stderrText(): String = String(stderr, Charsets.UTF_8)
}

class ShellRequest(
    val cols: Int,
    val rows: Int,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val term: String = "xterm-256color",
    val command: String? = null,
    val env: Map<String, String> = mapOf("LANG" to "en_US.UTF-8", "COLORTERM" to "truecolor"),
)

/** Why a connect / session failed — the UI picks the message and the recovery action from it. */
enum class FailureCause(val retryable: Boolean) {
    /** Server key differs from the trusted one: hard stop, never retried automatically. */
    HOST_KEY_CHANGED(false),

    /** User declined the new host key. */
    HOST_KEY_REJECTED(false),
    AUTH_FAILED(false),

    /**
     * The user cancelled a prompt (password, sign-in answers) — not a server refusal. Also a prompt left unanswered
     * for SessionRegistry's prompt timeout (then [ConnectFailure.netCode] = "prompt_timeout").
     */
    AUTH_CANCELLED(false),

    /** No usable auth method (server offers none Consolu has, e.g. publickey only and no key set). */
    AUTH_NO_METHOD(false),
    ACCESS_SIGN_IN_CANCELLED(false),

    /** Access said 403 for this identity (policy doesn't allow it). */
    ACCESS_DENIED(false),

    /** The Access hostname has no SSH tunnel behind it / wrong origin (HTTP 4xx/5xx other than auth). */
    ACCESS_BAD_ORIGIN(false),
    DNS(true),
    UNREACHABLE(true),
    TIMEOUT(true),
    NETWORK_LOST(true),

    /** Transport dropped mid-session (EOF / reset) — reconnect. */
    CONNECTION_DROPPED(true),

    /**
     * Protocol / negotiation error: not an SSH server, no common algorithm, a reply that makes no sense. The card's text
     * comes from the net code ([ErrorCards.pick], fix7-flow RC5-06), never from this cause alone.
     */
    PROTOCOL(false),

    /** Key file problem (can't read the stored key, Vault unreadable after a device reset). */
    KEY_UNUSABLE(false),

    /** The SSH engine isn't wired into this build yet (lane net pending). */
    ENGINE_MISSING(false),
    UNKNOWN(false),

    /**
     * RC3-10 (fix4-flow): the server closed the connection while a prompt was waiting for the user (OpenSSH
     * LoginGraceTime, default 120 s: "Timeout before authentication"). Not retried automatically — a retry would only
     * show the same prompt again; the card offers Try again. netCode "auth_timeout". (Last, so ordinals don't move.)
     */
    AUTH_TIMED_OUT(false),

    /**
     * 0.4 (net04, P-5): the host's jump chain can't be used as saved — no hops, more than 3, the host itself or a hop twice
     * in it, a hop that was deleted or that is itself a Jump host ("jump_no_hops", "jump_too_many", "jump_self",
     * "jump_duplicate", "jump_unknown_hop", "jump_hop_is_jump"), or a jump host that doesn't allow forwarded connections
     * ("jump_prohibited", AllowTcpForwarding). Not retried; the card offers Edit host. [ConnectFailure.hop] names the hop
     * when one is at fault. (Last, so ordinals don't move.)
     */
    JUMP_INVALID(false),
}

/**
 * [netCode] = lane net's raw `ConnectError.code` when the failure came from the engine (e.g. "refused" vs "unreachable",
 * "access_tunnel_down" (HTTP 530) vs "access_origin_down" (502), "access_login_failed"), null otherwise. Additive: [reason]
 * stays the coarse cause the UI switches on; [netCode] only refines the wording (ui-wire REQUEST 2).
 */
class ConnectFailure(
    val reason: FailureCause,
    message: String,
    cause: Throwable? = null,
    val netCode: String? = null,
    /**
     * 0.4 (net04, P-5): the jump host this failure happened on (its host key, its sign-in, its route), null = the target
     * itself or not a jump chain. SessionInfo.hop carries it to the UI so the card can name the hop.
     */
    val hop: HopInfo? = null,
) : Exception(message, cause) {
    /** 0.4 (net04): the same failure, attributed to jump host [hop] (message prefixed with the hop's place in the chain). */
    fun onHop(hop: HopInfo): ConnectFailure =
        if (this.hop != null) this else ConnectFailure(reason, "Jump host ${hop.index}/${hop.count}: ${message ?: reason.name}", cause ?: this, netCode, hop)

    companion object {
        /**
         * The netCode of an attempt whose prompt (host key / password / answers / sign-in) nobody answered within the
         * registry's prompt timeout (SessionRegistry.PROMPT_TIMEOUT_MIN): reason AUTH_CANCELLED, but not the user's cancel
         * (F4-NIT-9: Fmt.error and the workspace cover say Consolu stopped waiting). SessionInfo.netCode carries it.
         */
        const val NET_PROMPT_TIMEOUT = "prompt_timeout"

        /**
         * 1.2.6 fix59: net's "tls" with reason INTERRUPTED (the secure handshake was cut off by the network), set by
         * NetSshConnector.netCodeOf. Net's own code stays "tls" (certificate problems keep it).
         */
        const val NET_TLS_HANDSHAKE = "tls_handshake"

        /**
         * 1.2.6 fix59 (rev-vc53 MUST-2): any other non-certificate TLS failure (plaintext on :443, a handshake_failure alert,
         * a middlebox) — repeats every time and points at the Access hostname: the old meaning (ACCESS_BAD_ORIGIN, Edit host).
         */
        const val NET_TLS_REJECTED = "tls_rejected"
        // 1.2.6 fix59 (rev-vc53 SHOULD-2): NetSshConnector.netCodeOf is the one place that sets these two from net's "tls".

        /**
         * Lane net's stable `ConnectError.code` → cause (net.md "API FOR OTHER LANES" draft 2, 07:50 UTC Nov 11). [afterConnected] = the
         * error ended a session that was up (a drop), which makes transport errors retryable drops.
         */
        fun causeForNetCode(code: String, afterConnected: Boolean = false): FailureCause = when (code) {
            // fix7-flow: keep [NET_CODES] in step with this list (SessionRegistryTest walks it).
            "dns" -> FailureCause.DNS
            "refused", "unreachable", "proxy" -> FailureCause.UNREACHABLE
            "timeout" -> if (afterConnected) FailureCause.CONNECTION_DROPPED else FailureCause.TIMEOUT
            "lost", "server_closed", "keepalive_timeout", "not_connected" -> FailureCause.CONNECTION_DROPPED
            "tls", "ws_rejected", "access_not_found", "access_unexpected", "access_route_missing" -> FailureCause.ACCESS_BAD_ORIGIN
            NET_TLS_REJECTED -> FailureCause.ACCESS_BAD_ORIGIN // 1.2.6 fix59: no card → "Not a Cloudflare Access host" + Edit host
            // 1.2.6 fix59: a TLS handshake cut off (no certificate verdict) is a network problem, not a wrong route —
            // retryable (an auto-reconnect keeps trying), card ErrorCard.TLS_INTERRUPTED (Try again).
            NET_TLS_HANDSHAKE -> if (afterConnected) FailureCause.CONNECTION_DROPPED else FailureCause.UNREACHABLE
            "access_tunnel_down", "access_origin_down" -> FailureCause.UNREACHABLE
            "access_denied", "access_token_rejected" -> FailureCause.ACCESS_DENIED
            "auth_timeout" -> FailureCause.AUTH_TIMED_OUT
            "access_login_required", "access_expired", "access_login_timeout", "access_login_cancelled", "access_login_failed" ->
                FailureCause.ACCESS_SIGN_IN_CANCELLED
            "ws_protocol" -> if (afterConnected) FailureCause.CONNECTION_DROPPED else FailureCause.PROTOCOL
            "not_ssh", "no_common_algorithm", "protocol", "channel_failed", "channel_refused" -> FailureCause.PROTOCOL
            "host_key_rejected" -> FailureCause.HOST_KEY_REJECTED
            "host_key_mismatch" -> FailureCause.HOST_KEY_CHANGED
            "auth_failed" -> FailureCause.AUTH_FAILED
            "key_unusable" -> FailureCause.KEY_UNUSABLE
            "cancelled" -> FailureCause.AUTH_CANCELLED
            // 0.4 (net04, P-5): jump chains. A hop that can't reach the next server is "unreachable" (Try again).
            "jump_no_hops", "jump_too_many", "jump_self", "jump_duplicate", "jump_unknown_hop", "jump_hop_is_jump",
            "jump_unsupported", "jump_prohibited" -> FailureCause.JUMP_INVALID
            "jump_unreachable" -> FailureCause.UNREACHABLE
            // 1.2 fix52 (sec-vc47 MUST-1): a host name that can't be converted safely (IDN deviation character, not a
            // host name after conversion) — nothing was sent; the card is HOST_NAME_UNSAFE (Edit host).
            "bad_host_name" -> FailureCause.ACCESS_BAD_ORIGIN
            else -> FailureCause.UNKNOWN
        }

        /**
         * fix7-flow (RC5-06): every net code [causeForNetCode] maps explicitly (anything else is UNKNOWN). The error-card
         * tests walk this list (each code × every cause), e.g. to prove only "no_common_algorithm" ever gets the cipher
         * card. Add a code here when you add it above.
         */
        val NET_CODES: List<String> = listOf(
            "dns", "refused", "unreachable", "proxy", "timeout", "lost", "server_closed", "keepalive_timeout", "not_connected",
            "tls", "ws_rejected", "access_not_found", "access_unexpected", "access_route_missing", "access_tunnel_down",
            "access_origin_down", "access_denied", "access_token_rejected", "auth_timeout", "access_login_required",
            "access_expired", "access_login_timeout", "access_login_cancelled", "access_login_failed", "ws_protocol", "not_ssh",
            "no_common_algorithm", "protocol", "channel_failed", "host_key_rejected", "host_key_mismatch", "auth_failed",
            "key_unusable", "cancelled",
            // RC9-E16 (lane fix10b-core): the server refused a channel open (MaxSessions used up on this connection)
            "channel_refused",
            // 0.4 (net04, P-5): jump chains
            "jump_no_hops", "jump_too_many", "jump_self", "jump_duplicate", "jump_unknown_hop", "jump_hop_is_jump",
            "jump_unsupported", "jump_prohibited", "jump_unreachable",
            // 1.2 fix52 (sec-vc47 MUST-1)
            "bad_host_name",
            // 1.2.6 fix59
            NET_TLS_HANDSHAKE, NET_TLS_REJECTED,
        )
    }
}

/**
 * rc3-fix: the specific error card a failure gets, one level finer than [FailureCause]. Picked by [ErrorCards.pick]
 * (pure, JVM-tested in SessionRegistryTest); ui's `Fmt.error` (connect card) and `Fmt.routeError` (Test route rows) turn
 * it into text. No card (null) = the cause-based wording.
 */
enum class ErrorCard {
    /** A name lookup failed while the phone has no internet: says nothing about the address → the offline wording. */
    OFFLINE,

    /** The name has no address (NXDOMAIN / no record) and the host uses the Cloudflare Access route: the public hostname may not be published yet. */
    ADDRESS_MISSING_ACCESS,

    /** The name has no address, Direct route: typo / .local hint. */
    ADDRESS_MISSING_DIRECT,

    /** TCP RST: the server is up but nothing listens on the port. */
    REFUSED,

    /** HTTP 404 from the edge / tunnel catch-all (`access_route_missing`): no public hostname on the tunnel for this name. */
    ACCESS_ROUTE_MISSING,

    /** HTTP 530 (or 502 + error 1033) (`access_tunnel_down`): no cloudflared connected for the tunnel. */
    ACCESS_TUNNEL_DOWN,

    /** HTTP 502 / 503 / 504 (`access_origin_down`): the tunnel is up but the SSH server behind it isn't answering. */
    ACCESS_ORIGIN_DOWN,

    /**
     * fix7-flow (RC5-06): `not_ssh` — something answered, but not with an SSH banner (wrong port, e.g. a web server on
     * :80; behind Access: the hostname's tunnel service isn't SSH). Edit the host.
     */
    NOT_SSH,

    /** fix7-flow (RC5-06): `no_common_algorithm` — the only code that gets the cipher card ("No shared encryption"). */
    NO_COMMON_ALGORITHM,

    /**
     * fix7-flow (RC5-06): any other protocol failure (`protocol`, `channel_failed`, `ws_protocol` before connect, or
     * [FailureCause.PROTOCOL] with no code): an honest generic "unexpected reply" card with Try again — never the cipher
     * card, which used to be every PROTOCOL failure's text.
     */
    UNEXPECTED_REPLY,

    /**
     * ux04fix (diag-e16 NIT, C08 19:20): `channel_refused` — the server is up and signed us in but won't open another
     * channel on this connection (e.g. its MaxSessions is used up): the plain cn_err_channel_refused text, Try again,
     * never the "check the port and route" hint of [UNEXPECTED_REPLY].
     */
    CHANNEL_REFUSED,

    /**
     * 1.2 fix52 (sec-vc47 MUST-1): `bad_host_name` — the host name (SSH address or Access hostname) has a character that
     * could lead to a different server once converted (ß, ς, invisible joiners …) or isn't a host name after conversion;
     * nothing was sent. Edit host.
     */
    HOST_NAME_UNSAFE,

    /** 1.2.6 fix59: net "tls" — the certificate didn't check out (untrusted / other name). No retry. */
    TLS_UNTRUSTED,

    /** 1.2.6 fix59: "tls_handshake" — the secure handshake broke off (usually a brief network drop). Try again. */
    TLS_INTERRUPTED,
}

object ErrorCards {
    /**
     * 1.2.25 C60-B (fix88 item 2, phone report 1.2.24 NIT 1): a session that failed because the server refused its
     * shell / terminal channel (netCode "channel_failed" — SshError.ChannelFailed, e.g. no-pty in authorized_keys, or the
     * retries after a drop storm ran out) gets a card that says so (Fmt.causeError: 「Couldn't open a shell」 + why),
     * instead of the generic 「Unexpected reply」 with the real reason only under Details. [pick] is unchanged (the
     * Test-route rows keep their card).
     */
    fun shellRefused(cause: FailureCause?, netCode: String?): Boolean =
        netCode == "channel_failed" && (cause == null || cause == FailureCause.PROTOCOL)

    /**
     * [netCode] (lane net's raw `ConnectError.code`) refines [cause] only when the two agree (`causeForNetCode`), so a
     * host-key verdict or any other override keeps its own card. A name-lookup failure ("dns" / [FailureCause.DNS]) is
     * only called "doesn't exist" when [online] says the phone has internet: getaddrinfo fails the same way offline.
     * [online] is read lazily (only for lookup failures); it should fail open (true) when the platform can't tell.
     * fix7-flow (RC5-06): every [FailureCause.PROTOCOL] failure gets a card here (never null), chosen by its code:
     * NOT_SSH / NO_COMMON_ALGORITHM / UNEXPECTED_REPLY (no or a disagreeing code → UNEXPECTED_REPLY).
     */
    fun pick(cause: FailureCause?, netCode: String?, accessRoute: Boolean, online: () -> Boolean): ErrorCard? {
        val code = netCode?.takeIf {
            cause == null || ConnectFailure.causeForNetCode(it) == cause || ConnectFailure.causeForNetCode(it, afterConnected = true) == cause
        }
        if (code == "dns" || (code == null && cause == FailureCause.DNS)) return when {
            !online() -> ErrorCard.OFFLINE
            accessRoute -> ErrorCard.ADDRESS_MISSING_ACCESS
            else -> ErrorCard.ADDRESS_MISSING_DIRECT
        }
        return when (code) {
            "refused" -> ErrorCard.REFUSED
            "access_route_missing" -> ErrorCard.ACCESS_ROUTE_MISSING
            "access_tunnel_down" -> ErrorCard.ACCESS_TUNNEL_DOWN
            "access_origin_down" -> ErrorCard.ACCESS_ORIGIN_DOWN
            // fix7-flow (RC5-06): a protocol failure's text comes from its code, never from the cause alone.
            "not_ssh" -> ErrorCard.NOT_SSH
            "no_common_algorithm" -> ErrorCard.NO_COMMON_ALGORITHM
            "protocol", "channel_failed" -> ErrorCard.UNEXPECTED_REPLY
            "channel_refused" -> ErrorCard.CHANNEL_REFUSED // ux04fix: its own plain card (FilesHub already words it so)
            "bad_host_name" -> ErrorCard.HOST_NAME_UNSAFE // 1.2 fix52 (MUST-1)
            // 1.2.6 fix59: the TLS cards by their code, never "Not a Cloudflare Access host" (the cause's text).
            "tls" -> ErrorCard.TLS_UNTRUSTED
            ConnectFailure.NET_TLS_HANDSHAKE -> ErrorCard.TLS_INTERRUPTED
            "ws_protocol" -> if (cause == FailureCause.CONNECTION_DROPPED) null else ErrorCard.UNEXPECTED_REPLY
            else -> if (cause == FailureCause.PROTOCOL) ErrorCard.UNEXPECTED_REPLY else null
        }
    }
}

/**
 * NIT-08 (lane polish): what the failure card's Details dialog says in the user's language before the raw engine line
 * (which is English and stays below, labelled "Technical detail"). Chosen by the raw net code first (finer), else by
 * the cause. Pure, JVM-tested (SessionRegistryTest.errorDetailMapping).
 */
enum class ErrorDetail { DNS, REFUSED, UNREACHABLE, TIMEOUT, DROPPED, TLS, ACCESS_ROUTE, ACCESS_DOWN, ACCESS_DENIED, ACCESS_SIGN_IN,
    NOT_SSH, NO_ALGORITHM, PROTOCOL, HOST_KEY, AUTH, KEY, CANCELLED, UNKNOWN,

    /** RC3-10: the server stopped waiting for the sign-in (FailureCause.AUTH_TIMED_OUT). */
    AUTH_TIMEOUT,

    /** F4-NIT-1 (fix4-rf): key check on a server whose host key isn't trusted yet (KeyProbeResult.NET_UNTRUSTED_HOST). */
    HOST_KEY_NEW,

    /** F4-NIT-2 (fix4-rf): key check with no current Access browser sign-in (KeyProbeResult.NET_NEEDS_SIGN_IN). */
    ACCESS_NO_SIGN_IN,

    /** F4-NIT-9 (fix4-rf): nobody answered the prompt in time (ConnectFailure.NET_PROMPT_TIMEOUT). Last three: additive. */
    PROMPT_TIMEOUT,

    /**
     * 1.2 fix53 (rev-vc47b NIT-5): `bad_host_name` — the host name (SSH address or Access hostname) was refused before
     * anything was sent; neutral wording, not the Cloudflare-route sentence the cause (ACCESS_BAD_ORIGIN) alone would give.
     */
    HOST_NAME,

    /** 1.2.6 fix59: the TLS handshake was cut off ("tls_handshake"). Additive (last). */
    TLS_HANDSHAKE;

    companion object {
        fun of(cause: FailureCause?, netCode: String?): ErrorDetail {
            when (netCode) {
                "dns" -> return DNS
                "refused" -> return REFUSED
                "unreachable", "proxy" -> return UNREACHABLE
                "timeout" -> return if (cause == FailureCause.CONNECTION_DROPPED) DROPPED else TIMEOUT
                "lost", "server_closed", "keepalive_timeout", "not_connected" -> return DROPPED
                "tls" -> return TLS
                ConnectFailure.NET_TLS_HANDSHAKE -> return TLS_HANDSHAKE // 1.2.6 fix59
                ConnectFailure.NET_TLS_REJECTED -> return TLS // 1.2.6 fix59 (the TLS sentence, as before)
                "ws_rejected", "access_not_found", "access_unexpected", "access_route_missing" -> return ACCESS_ROUTE
                "access_tunnel_down", "access_origin_down" -> return ACCESS_DOWN
                "access_denied", "access_token_rejected" -> return ACCESS_DENIED
                "access_login_required", "access_expired", "access_login_timeout", "access_login_cancelled", "access_login_failed" -> return ACCESS_SIGN_IN
                "ws_protocol" -> return if (cause == FailureCause.CONNECTION_DROPPED) DROPPED else PROTOCOL
                "not_ssh" -> return NOT_SSH
                "no_common_algorithm" -> return NO_ALGORITHM
                "protocol", "channel_failed", "channel_refused" -> return PROTOCOL
                "host_key_rejected", "host_key_mismatch" -> return HOST_KEY
                "auth_failed" -> return AUTH
                "key_unusable" -> return KEY
                "cancelled" -> return CANCELLED
                ConnectFailure.NET_PROMPT_TIMEOUT -> return PROMPT_TIMEOUT
                "auth_timeout" -> return AUTH_TIMEOUT
                KeyProbeResult.NET_UNTRUSTED_HOST -> return HOST_KEY_NEW
                KeyProbeResult.NET_NEEDS_SIGN_IN -> return ACCESS_NO_SIGN_IN
                "bad_host_name" -> return HOST_NAME // 1.2 fix53 (NIT-5): before the cause switch (ACCESS_BAD_ORIGIN)
            }
            return when (cause) {
                FailureCause.DNS -> DNS
                FailureCause.NETWORK_LOST, FailureCause.UNREACHABLE -> UNREACHABLE
                FailureCause.TIMEOUT -> TIMEOUT
                FailureCause.CONNECTION_DROPPED -> DROPPED
                FailureCause.ACCESS_BAD_ORIGIN -> ACCESS_ROUTE
                FailureCause.ACCESS_DENIED -> ACCESS_DENIED
                FailureCause.ACCESS_SIGN_IN_CANCELLED -> ACCESS_SIGN_IN
                FailureCause.PROTOCOL -> PROTOCOL
                FailureCause.HOST_KEY_REJECTED, FailureCause.HOST_KEY_CHANGED -> HOST_KEY
                FailureCause.AUTH_FAILED, FailureCause.AUTH_NO_METHOD -> AUTH
                FailureCause.KEY_UNUSABLE -> KEY
                FailureCause.AUTH_CANCELLED -> CANCELLED
                FailureCause.AUTH_TIMED_OUT -> AUTH_TIMEOUT
                else -> UNKNOWN
            }
        }
    }
}

/**
 * rc3-fix (UX review M3): the "Copy details" text of a failure card. Pure, so the redaction is JVM-tested
 * (SessionRegistryTest.errorReportRedacts). Never carries a secret: Access JWTs, service-token client ids / secrets,
 * cookies, passwords, PEM blocks, long hex / base64 runs and URL query strings are replaced before anything is copied.
 */
object ErrorReport {
    private val RULES: List<Pair<Regex, String>> = listOf(
        Regex("-----BEGIN [A-Z0-9 ]+-----[\\s\\S]*?(-----END [A-Z0-9 ]+-----|\\z)") to "[pem]",
        Regex("eyJ[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]{4,}\\.?[A-Za-z0-9_-]*") to "[jwt]",
        Regex("(?i)\\b(cf[-_]access[-_]client[-_]id|cf[-_]access[-_]client[-_]secret|cf[-_]access[-_]token|cf_authorization|" +
            "authorization|set-cookie|cookie|password|passphrase|passwd|secret|token|client[-_]?id|client[-_]?secret)" +
            "(\\s*[:=]\\s*)(\"[^\"]*\"|'[^']*'|bearer\\s+\\S+|[^\\s,;&]+)") to "$1$2[redacted]",
        Regex("(?i)\\b[0-9a-f]{16,}\\.access\\b") to "[client-id]",
        Regex("(https?://[^\\s?#]+)\\?[^\\s#]*") to "$1?[redacted]",
        Regex("\\b[0-9a-fA-F]{32,}\\b") to "[hex]",
        Regex("[A-Za-z0-9+/_-]{40,}={0,2}") to "[redacted]",
    )

    fun redact(text: String, known: Collection<String> = emptyList()): String {
        var s = text
        for (k in known) if (k.length >= 4) s = s.replace(k, "[redacted]")
        for ((re, rep) in RULES) s = re.replace(s, rep)
        return s
    }

    /**
     * NIT-D7 (security delta review, lane sec-fix): the engine's raw line as the localized Details dialog shows it under
     * "Technical detail" — the same [redact] as Copy details (server-controlled text such as an SSH disconnect reason
     * can carry anything), capped at 2000 chars. Null when blank.
     */
    fun technicalLine(raw: String?, known: Collection<String> = emptyList()): String? {
        val t = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return redact(t, known).take(2000)
    }

    /** Plain-text report: app version, the card's title + body, code / cause, route kind, then the redacted detail. */
    fun build(app: String, title: String, body: String, netCode: String?, cause: String?, route: String, detail: String?,
              known: Collection<String> = emptyList()): String {
        val sb = StringBuilder()
        sb.append(app).append('\n').append(title).append('\n').append(body).append('\n')
        sb.append("code: ").append(netCode ?: "-").append("; cause: ").append(cause ?: "-").append('\n')
        sb.append("route: ").append(route)
        if (!detail.isNullOrBlank()) sb.append('\n').append("detail: ").append(detail.trim().take(2000))
        return redact(sb.toString(), known)
    }
}

/** Keys of [SshConnection.serverInfo] / `SessionInfo.serverInfo` (session info sheet, host-key-changed screen). */
object ServerInfoKeys {
    const val FINGERPRINT = "hostkey.fingerprint"
    const val HOST_KEY_TYPE = "hostkey.type"
    const val SERVER_VERSION = "server.version"
    const val KEX = "kex"
    const val CIPHER = "cipher"
    const val MAC = "mac"

    /** Transport description from net, e.g. "tcp host:22" / "Cloudflare Access wss://host". */
    const val ROUTE = "route"
    const val AUTH_METHOD = "auth.method"
    /**
     * Milliseconds for the whole connect (DNS + transport + SSH handshake + auth) — INCLUDES time the user spent on
     * the host-key / password prompts, so it is not a latency figure.
     */
    const val CONNECT_MS = "connect.ms"

    /**
     * Milliseconds to open the first shell channel on the authenticated connection (≈ 1–2 network round trips + the
     * server's PTY setup; no user waiting). The 0.1 "latency" figure for the session info sheet. Absent until a shell
     * opened. A live keepalive RTT needs lane net to time keepalive replies (not in net draft 2).
     */
    const val SHELL_OPEN_MS = "shell.open.ms"

    /** Set on HOST_KEY_CHANGED: what the server presented (the trusted one is in KnownHostsStore). Requested by lane ui. */
    const val PRESENTED_FINGERPRINT = "hostkey.presented.fingerprint"
    const val PRESENTED_TYPE = "hostkey.presented.type"

    /**
     * RC3-10 (fix4-flow, fix4-ws REQUEST 1): while CONNECTING / RECONNECTING, the attempt's [ConnectStage.key]
     * ("dns" | "access" | "ssh" | "auth" | "credentials" | "shell"), updated (published) as each step starts. Removed when
     * the attempt ends (a connected session's map is the connection's own). Mirrors `SessionInfo.stage`.
     */
    const val CONNECT_STAGE = "connect.stage"

    /** "1" once this attempt's Cloudflare Access hop has passed (Access routes only); same lifetime as [CONNECT_STAGE]. */
    const val ACCESS_OK = "access.ok"

    /**
     * 0.4 (net04, P-5): on a connection through jump hosts, the hops' names in order joined by " → " (e.g. "bastion → inner");
     * absent on Direct / Access connections. For the session info sheet ("Route: via bastion → inner").
     */
    const val JUMP_VIA = "jump.via"

    /** 0.4 (net04): number of jump hosts of the connection ("1".."3"); absent without a jump chain. */
    const val JUMP_HOPS = "jump.hops"

    /**
     * 0.4 (net04, P-5): set with [PRESENTED_FINGERPRINT] on HOST_KEY_CHANGED — the known-host id whose trusted key didn't
     * match (a jump host's own id when SessionInfo.hop names one; else the target's KnownHost.idFor). The host-key-changed
     * screen compares and replaces the key under THIS id.
     */
    const val PRESENTED_KNOWN_HOST_ID = "hostkey.presented.id"

    /**
     * 0.4 (net04, drops04 F2): the Cloudflare edge colo the connection went through ("LAX", from the 101's CF-RAY; for a
     * jump chain hop 1's). Absent on TCP routes or when the edge sent none. A 3–4 letter code, never an IP.
     */
    const val EDGE_COLO = "edge.colo"
}

/** Placeholder until lane net's API lands. */
object PendingNetConnector : SshConnector {
    override fun connect(request: ConnectRequest, callbacks: ConnectCallbacks, cancel: CancelCheck): SshConnection =
        throw ConnectFailure(FailureCause.ENGINE_MISSING, "The SSH engine isn't in this build yet")
}
