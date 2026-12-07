package com.lulabs.consolu.service

import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.CfIdentity
import com.lulabs.consolu.core.model.CfIdentityKind
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.HostKeyCheck
import com.lulabs.consolu.core.model.Json
import com.lulabs.consolu.core.model.JsonObj
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.core.model.Settings
import com.lulabs.consolu.data.CfIdentityStore
import com.lulabs.consolu.data.HostStore
import com.lulabs.consolu.data.JwtClaims
import com.lulabs.consolu.data.KnownHostsStore
import com.lulabs.consolu.data.Notifier
import com.lulabs.consolu.data.SettingsStore
import com.lulabs.consolu.data.SshKeyStore
import com.lulabs.consolu.data.Vault
import com.lulabs.consolu.data.VaultKind
import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.RawChannelEnd
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.term.TerminalExit
import com.lulabs.consolu.term.TerminalTransport
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Lifecycle of a session (one SSH connection to one host). */
enum class SessionState { CONNECTING, CONNECTED, RECONNECTING, DISCONNECTED, FAILED }

/** Snapshot of a session for the UI (immutable; a new one is published on every change). */
data class SessionInfo(
    val id: String,
    val host: Host,
    val state: SessionState,
    /** Set in FAILED (and while RECONNECTING: the drop that caused it). */
    val failure: FailureCause? = null,
    val failureMessage: String? = null,
    /** Reconnect attempt number while RECONNECTING (1-based). */
    val attempt: Int = 0,
    /** When the next reconnect try starts (epoch ms), RECONNECTING only; null = waiting for the network. */
    val nextRetryAtMs: Long? = null,
    val connectedAtMs: Long? = null,
    val startedAtMs: Long,
    /** tmux auto-attach was used for the current shell. */
    val tmux: Boolean = false,
    /** Engine-provided details (host key fingerprint, kex/cipher...), for the info sheet. */
    val serverInfo: Map<String, String> = emptyMap(),
    /** Lane net's raw error code behind [failure] (ConnectFailure.netCode: "refused", "access_tunnel_down", …), when known. */
    val netCode: String? = null,
    /**
     * RC3-10 (fix4-flow): the running connect attempt's step while CONNECTING / RECONNECTING (null otherwise, and
     * before the engine reports one). Mirrored as plain strings in [serverInfo] (ServerInfoKeys.CONNECT_STAGE /
     * ACCESS_OK). [ConnectStage.CREDENTIALS] = a password / sign-in-answers prompt is showing.
     */
    val stage: ConnectStage? = null,
    /**
     * 0.2 (lane conn-fix, D6): CONNECTED without a terminal shell — the shell ended (`exit`, Ctrl-D, tmux detach) while a
     * [SessionLease] (Files, a transfer, a running command) kept the SSH connection up. The terminal shows its ended card;
     * [SessionRegistry.retry] opens a new shell on the same connection. Always false in other states.
     */
    val shellEnded: Boolean = false,
    /** 0.2: leases currently holding this session's connection (Files tabs, transfers, running commands, open file channels). */
    val leaseCount: Int = 0,
    /**
     * 0.4 (net04, P-5): a Route.Jump session's jump host — while CONNECTING / RECONNECTING the hop the attempt is on now
     * (null = the target itself), in FAILED the hop the failure happened on (ConnectFailure.hop; null = the target).
     * For "via bastion (1/2)" on the connecting card and naming the hop on the failure card. Always null without a chain.
     */
    val hop: HopInfo? = null,
    /**
     * 0.4 (net04, drops04 F3): this CONNECTED came from an automatic reconnect after the connection was reset on its way
     * through Cloudflare (end trigger [SessionRegistry.RESET_TRIGGER]): the network path to the edge changed. Read it on the
     * RECONNECTING → CONNECTED transition (snack R.string.cn_reconnected_path); it keeps its value until the next connect.
     */
    val pathChanged: Boolean = false,
    /**
     * 1.0 (home10, M12): how many times this session came back CONNECTED from an AUTOMATIC reconnect (a timer, the network
     * returning, a screen / pause resume, a revive) — never the first connect and never a user retry (the ended card's
     * Reconnect, "Retry now"). Each one is a NEW SSH connection and, without tmux, a new shell: the workspace shows a short
     * note once per increase for the session on screen (dev-phone-vc38: the shell reconnected unseen while the editor was
     * in front).
     */
    val autoReconnects: Int = 0,
) {
    val isLive: Boolean get() = state == SessionState.CONNECTING || state == SessionState.CONNECTED || state == SessionState.RECONNECTING
}

/** Session events, delivered on the main thread (Android) via the registry's [Notifier]. */
interface SessionListener {
    /** Any add / remove / state change. [sessions] = all sessions, oldest first. */
    fun onSessionsChanged(sessions: List<SessionInfo>) {}

    /**
     * A shell channel is ready for [sessionId] — first connect AND after every reconnect (new transport each time).
     * The terminal screen creates its TerminalSession on it (lane term).
     */
    fun onShellReady(sessionId: String, transport: TerminalTransport) {}

    /**
     * 0.5 (NEXT_0.5, SessionRegistry reopenShell): opening a new shell on the live connection of [sessionId] failed (the
     * ended card's Reconnect). The session stays as it was (ended card); the screen tells the user it didn't work.
     */
    fun onShellReopenFailed(sessionId: String) {}
}

/** Prompts the connect pipeline needs from the UI. Complete exactly once (later calls are ignored). */
sealed class Prompt(val session: SessionInfo) {
    private val latch = CountDownLatch(1)
    @Volatile internal var cancelled = false
        private set

    /** Connect-attempt generation that asked (SessionRegistry); a newer attempt cancels older prompts (SHOULD-03). */
    @Volatile internal var generation = 0

    /**
     * 0.4 (net04, P-5): the jump host this prompt is for (its host key, its password, its Access sign-in), null = the
     * session's own host. The sheet names [HopInfo.host] instead of [session]'s host ("Jump host 1 of 2 · on the way to …").
     */
    @Volatile var hop: HopInfo? = null
        internal set

    internal fun await(timeoutMs: Long): Boolean = latch.await(timeoutMs, TimeUnit.MILLISECONDS) && !cancelled

    protected fun done() = latch.countDown()
    val isDone: Boolean get() = latch.count == 0L

    fun cancel() {
        if (isDone) return
        cancelled = true
        latch.countDown()
    }

    /** First time this server key is seen: show fingerprint, accept or cancel. */
    class HostKey(session: SessionInfo, val knownHostId: String, val keyType: String, val fingerprint: String) : Prompt(session) {
        @Volatile internal var accepted = false
        fun accept() { if (!isDone) { accepted = true; done() } }
    }

    /** Password (or a single keyboard-interactive answer). [retry] = the previous one was wrong. */
    class Password(session: SessionInfo, val prompt: String, val retry: Boolean) : Prompt(session) {
        @Volatile internal var answer: CharArray? = null
        @Volatile internal var save = false

        /** [password] is copied; zero your array afterwards. [save] = store it in the Vault for this host. */
        fun submit(password: CharArray, save: Boolean) {
            if (isDone) return
            answer = password.copyOf(); this.save = save; done()
        }
    }

    /** Keyboard-interactive with several prompts (OTP...). */
    class KeyboardInteractive(session: SessionInfo, val name: String, val instruction: String, val prompts: List<KiPrompt>) : Prompt(session) {
        @Volatile internal var answers: List<CharArray>? = null
        fun submit(answers: List<CharArray>) {
            if (isDone) return
            this.answers = answers.map { it.copyOf() }; done()
        }
    }

    /**
     * Cloudflare Access browser sign-in needed for [accessHostname]. The UI opens its sign-in sheet (lane ui + net's
     * core/cf login flow) and calls [complete] with the CF_Authorization JWT. [expired] = a saved token was refused.
     */
    class AccessSignIn(session: SessionInfo, val accessHostname: String, val expired: Boolean) : Prompt(session) {
        @Volatile internal var jwt: CharArray? = null
        fun complete(jwt: CharArray) {
            if (isDone) return
            this.jwt = jwt.copyOf(); done()
        }
    }
}

/** Shows prompts. The visible activity sets itself in onResume and clears in onPause; pending prompts are re-sent. */
fun interface PromptHandler {
    fun onPrompt(prompt: Prompt)
}

/**
 * 0.2 (lane conn-fix, D6): keeps a session's SSH connection up for Files / transfers / commands while the terminal shell
 * is gone. From [SessionRegistry.acquireLease]. While any lease exists, a clean shell end (`exit`) leaves the session
 * CONNECTED with [SessionInfo.shellEnded] = true instead of closing the connection; the connection closes when the shell
 * is gone AND the last lease is released. A drop still reconnects (the lease survives it; channels don't).
 */
interface SessionLease {
    val sessionId: String
    /** Free-form label for diagnostics (e.g. "files", "transfer"). */
    val tag: String

    /** false after [release], or once the session ended for good (closed by the user, FAILED, DISCONNECTED). */
    val isActive: Boolean

    /** +1 each time a NEW SSH connection is up for the session (first connect = 1). Channels opened under an older epoch are dead. */
    val epoch: Int

    /** Lease events, on the notifier (main) thread. null = none. */
    fun setListener(listener: LeaseListener?)

    /** Idempotent. The last release of a session whose shell has ended closes its connection (→ DISCONNECTED). */
    fun release()
}

/** Events for a [SessionLease] holder (notifier / main thread). Every method is optional. */
interface LeaseListener {
    /**
     * A new SSH connection is up (RECONNECTING → CONNECTED after a drop; also the first connect for a lease taken while
     * CONNECTING): re-open your channels on it now. [epoch] = [SessionLease.epoch] of the new connection.
     */
    fun onReconnected(sessionId: String, epoch: Int) {}

    /** The connection dropped and the session is RECONNECTING; your channels have ended (connectionLost = true). */
    fun onConnectionLost(sessionId: String) {}

    /** The session ended for good (user closed it, FAILED, DISCONNECTED). The lease is inactive; [info] = the last snapshot (null if removed). */
    fun onEnded(sessionId: String, info: SessionInfo?) {}
}

/** Delayed work (reconnect timers). Android: a ScheduledExecutorService; tests: a manual fake. */
interface Scheduler {
    fun schedule(delayMs: Long, r: Runnable): Cancellable
}

fun interface Cancellable {
    fun cancel()
}

/**
 * Connectivity seam (security review 0.1 SHOULD-02). Android ([SessionManager]): ConnectivityManager's active network has
 * NET_CAPABILITY_INTERNET; JVM tests: a flag. Must be cheap and non-blocking (called on worker / timer threads).
 */
fun interface NetworkMonitor {
    fun isOnline(): Boolean

    /**
     * 0.3 (conn03, RC12-X03): the default network now as `<network handle>/<transports>` (e.g. `432/wifi`, `none`), for drop
     * records. Never an SSID or an address. null = unknown (JVM tests).
     */
    fun describe(): String? = null
}

/**
 * The session engine behind [SessionManager] (pure Kotlin, JVM-tested): registry of sessions (one SSH connection per
 * saved host), the connect pipeline (host key → auth → shell → tmux), prompts, reconnect with backoff, shutdown.
 */
class SessionRegistry(
    private val connector: () -> SshConnector,
    private val hosts: HostStore,
    private val keys: SshKeyStore,
    private val knownHosts: KnownHostsStore,
    private val settings: SettingsStore,
    private val cf: CfIdentityStore,
    private val vault: Vault,
    /** Listener + prompt delivery (main thread on Android). */
    private val notifier: Notifier,
    /** Runs the blocking connect pipelines (one task per attempt). */
    private val worker: Executor,
    private val scheduler: Scheduler,
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * 1.2.34 (rev-vc80 NIT-2): a monotonic clock (ms) for the fix96 reconnect windows ([dropDelayMs]: up ≥ 10 s, no drop in
     * the 60 s before) and the drop line's / drop record's age. Android passes SystemClock.elapsedRealtime (counts deep
     * sleep like the wall clock, but a wall-clock / NTP step can't make a drop look aged or quiet). Default = [clock], so
     * a test with one fake clock drives both.
     */
    private val elapsed: () -> Long = clock,
    /** How long a prompt waits for the user before the connect is abandoned. */
    private val promptTimeoutMs: Long = PROMPT_TIMEOUT_MIN * 60_000L,
    /** No network → reconnects wait (no attempt consumed) until [onNetworkAvailable] or an [OFFLINE_RECHECK_MS] recheck. */
    private val network: NetworkMonitor = NetworkMonitor { true },
    /**
     * fix12 (RC10-E01): one line per connection event (probe start / result, drop, attempt, connected, shell / lease
     * closes). Lines carry the session id, reasons, class names and numbers only — never a hostname, username, path, key
     * name, token or command ([scrubForLog]). Android: logcat tag ConsoluConn (SessionManager). Default: no-op.
     */
    private val eventLog: (String) -> Unit = {},
    /** 0.3 (conn03, RC12-X03): the last [DropLog.CAPACITY] drops of every session (Android: persisted by SessionManager). */
    val dropLog: DropLog = DropLog(),
    /** 0.3 (conn03, RC11-X02): the app's state for a drop record ([DropRecord.app]; Android: FGS, visible, screen, hold). */
    private val dropContext: () -> String? = { null },
) {
    companion object {
        /** RC3-09: the whole key check (DNS → Access → SSH → auth) gives up after this long. */
        const val KEY_PROBE_TIMEOUT_MS = 25_000L

        /**
         * 0.4 (net04, drops04 F3): the end trigger of an RST that reached the phone (SshSession.endTrigger). Through
         * Cloudflare (a non-null edge colo) it means the network path to the edge moved (drops04 "Cause (ranked)").
         */
        const val RESET_TRIGGER = "read_error:SocketException(Connection_reset)"

        /**
         * Default prompt timeout, in minutes (F4-NIT-9). The user-facing "Consolu waited 10 minutes…" copy
         * (term_prompt_timeout_body, used by the workspace cover and Fmt.error) states this number: change both together.
         */
        const val PROMPT_TIMEOUT_MIN = 10L

        /** Reconnect delays (ms) for attempts 1, 2, 3, ...; the last value repeats. */
        val BACKOFF_MS = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000, 30_000)
        const val MAX_RECONNECT_ATTEMPTS = 12

        /**
         * 1.2.24 fix87 (test phone 1.2.23 q2 21:31:57): during a reconnect, a shell channel the server refuses (PROTOCOL +
         * netCode "channel_failed", or an open that failed with no code) is almost always the dying sshd of a drop storm,
         * not a verdict on the server. It is retried like a drop, at most this many times since the last shell opened (a
         * failure of another kind in between doesn't reset the count); after that the session fails with the normal
         * 「Couldn't open a shell…」 card. A first connect's refusal still fails at once. Reset by a connect that opened its
         * shell or the user's Try again. Only cause PROTOCOL is retried (C59-B2, rev-vc71 NIT-3).
         */
        const val MAX_SHELL_REFUSALS = 3

        /** fix87: does this shell-open failure get another reconnect? [refusalsSoFar] = refusals already retried. */
        fun shellRefusalRetries(reconnecting: Boolean, shellOpen: Boolean, netCode: String?, refusalsSoFar: Int, attempt: Int): Boolean =
            reconnecting && shellOpen && (netCode == null || netCode == "channel_failed") &&
                refusalsSoFar < MAX_SHELL_REFUSALS && attempt < MAX_RECONNECT_ATTEMPTS

        /** While waiting offline: re-check [NetworkMonitor] this often, in case the network callback never comes. */
        const val OFFLINE_RECHECK_MS = 30_000L
        /** BUG-06: a shell that ended without an exit status counts as a clean end only if the connection is still up this long after. */
        const val SHELL_END_GRACE_MS = 2_000L
        const val TMUX_SESSION = "consolu"

        /** POSIX-sh command for tmux auto-attach: attach-or-create, fall back to the login shell when tmux is absent. */
        fun tmuxCommand(name: String = TMUX_SESSION): String =
            "sh -c 'if command -v tmux >/dev/null 2>&1; then exec tmux new-session -A -s $name; " +
                "else echo \"consolu: tmux not found, starting the login shell\" >&2; exec \"\${SHELL:-/bin/sh}\" -l; fi'"

        fun backoffMs(attempt: Int): Long = BACKOFF_MS[(attempt - 1).coerceIn(0, BACKOFF_MS.size - 1)]

        /**
         * 1.2.33 fix96 (SHIP_REPORT_1.2.32 backlog, test phone 1.2.25 conn.txt): the first reconnect after a drop waited the full
         * BACKOFF_MS[0] (1 s) before the route connect even started. A FIRST drop (the connection had been up at least
         * [FIRST_DROP_MIN_AGE_MS] and no drop in the [FIRST_DROP_QUIET_MS] before it) now waits only [FIRST_DROP_MS] for
         * attempt 1. Attempt 2 on, the give-up count and every storm (a quick re-drop, a short-lived connection) keep the
         * BACKOFF_MS ladder unchanged.
         */
        const val FIRST_DROP_MS = 300L
        const val FIRST_DROP_MIN_AGE_MS = 10_000L
        const val FIRST_DROP_QUIET_MS = 60_000L

        /** fix96: the delay before attempt 1 after a drop at [nowMs] of a connection up since [connectedAtMs], previous drop at [prevDropAtMs]. */
        fun dropDelayMs(nowMs: Long, connectedAtMs: Long?, prevDropAtMs: Long?): Long {
            val aged = connectedAtMs != null && nowMs - connectedAtMs >= FIRST_DROP_MIN_AGE_MS
            val quiet = prevDropAtMs == null || nowMs - prevDropAtMs >= FIRST_DROP_QUIET_MS
            return if (aged && quiet) FIRST_DROP_MS else backoffMs(1)
        }

        /** fix12: events kept per session ([events]); logcat gets every one. */
        const val EVENT_RING = 16

        /** fix12: a drop / failure message in an event line is cut to this many chars (after [scrubForLog]). */
        const val EVENT_MSG_MAX = 100

        private val RE_USER_AT_HOST = Regex("""[^\s@"'`]+@[^\s@"'`]+""")
        private val RE_QUOTED = Regex("""(["'`])[^"'`]*\1""")
        private val RE_PATH = Regex("""(?<![\w.])(~?/[^\s,;:)"']+)""")
        private val RE_FQCN = Regex("""\b(?:[a-z][a-z0-9_]*\.)+([A-Z][A-Za-z0-9_$]*)""")
        private val RE_IPV4 = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
        private val RE_IPV6 = Regex("""\[?\b[0-9a-fA-F]{1,4}(?::[0-9a-fA-F]{0,4}){2,7}\]?""")
        /** A dotted name whose last label looks like a TLD (≥ 2 chars, starts with a letter): "box.example", not "12.3s". */
        private val RE_DOTTED_HOST = Regex("""\b(?:[A-Za-z0-9](?:[A-Za-z0-9_-]*[A-Za-z0-9])?\.)+[A-Za-z][A-Za-z0-9-]*[A-Za-z0-9]\b""")

        /**
         * fix12 (RC10-E01): [msg] made safe for the connection event log: every [exact] string (the host's hostname,
         * username, display name, Access hostname) → `<x>`; `user@host` → `<user@host>`; quoted text → `"…"`; paths →
         * `<path>`; Java class names keep only the simple name; IPs → `<ip>`; any other dotted name → `<host>`; one line,
         * at most [max] chars. null → "".
         */
        fun scrubForLog(msg: String?, exact: Collection<String> = emptyList(), max: Int = EVENT_MSG_MAX): String {
            if (msg.isNullOrEmpty()) return ""
            var m = msg.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ')
            for (x in exact.filter { it.length >= 2 }.sortedByDescending { it.length }) {
                m = Regex("(?<![A-Za-z0-9])" + Regex.escape(x) + "(?![A-Za-z0-9])", RegexOption.IGNORE_CASE).replace(m, "<x>")
            }
            m = RE_USER_AT_HOST.replace(m, "<user@host>")
            m = RE_QUOTED.replace(m) { "\"…\"" }
            m = RE_FQCN.replace(m) { it.groupValues[1] }
            m = RE_PATH.replace(m, "<path>")
            m = RE_IPV4.replace(m, "<ip>")
            m = RE_IPV6.replace(m) { if (it.value.count { c -> c == ':' } >= 2) "<ip>" else it.value }
            m = RE_DOTTED_HOST.replace(m, "<host>")
            m = m.replace(Regex("\\s+"), " ").trim()
            return if (m.length <= max) m else m.substring(0, max - 1) + "…"
        }

        /** "12.3s" (Locale.ROOT). */
        internal fun secs(ms: Long): String = String.format(java.util.Locale.ROOT, "%.1fs", ms / 1000.0)
    }

    /**
     * fix12 (RC10-E01): one session's connection counters ([connStats]). [lastDropTrigger] = the dying connection's
     * [SshConnection.endTrigger], else its netCode / cause; [lastDropAtMs] = clock time of that drop (null = none yet).
     */
    data class ConnStats(
        val drops: Int,
        val probes: Int,
        val probeFailures: Int,
        val attempts: Int,
        val connects: Int,
        val lastDropTrigger: String?,
        val lastDropAtMs: Long?,
    ) {
        /** The health-line part: `drops=N probes=P/F last_drop=<trigger> <age>s` (`last_drop=-` before any drop). */
        fun line(nowMs: Long): String {
            val last = if (lastDropAtMs == null) "-" else "${lastDropTrigger ?: "unknown"} ${((nowMs - lastDropAtMs).coerceAtLeast(0)) / 1000}s"
            return "drops=$drops probes=$probes/$probeFailures last_drop=$last"
        }
    }

    /**
     * One session's mutable state. Touched from the main thread (open/retry/close), the network callback thread, the
     * timer thread and workers: every field is volatile/atomic (SHOULD-03); [info] is written under [lock] (update()).
     */
    private inner class Live(initial: SessionInfo) {
        @Volatile var info: SessionInfo = initial
        @Volatile var userClosed = false
        @Volatile var connection: SshConnection? = null
        @Volatile var transport: TerminalTransport? = null
        @Volatile var retryTimer: Cancellable? = null
        @Volatile var waitingForNetwork = false
        val generation = AtomicInteger(0)
        /** Generation of the connect attempt running on a worker, 0 = none: the in-flight guard (SHOULD-03). */
        val activeGen = AtomicInteger(0)
        /** A network-change keepalive probe is running on a worker (one at a time). */
        val probing = AtomicBoolean(false)
        /**
         * FAILED only for network reasons: a retryable cause ran out the reconnects (e.g. a dead path the system still
         * called "online"), or a first connect failed while offline. [onNetworkAvailable] revives it (SHOULD-02).
         */
        @Volatile var revivable = false
        /** Set by verifyHostKey when it refused, to name the failure. */
        @Volatile var hostKeyVerdict: FailureCause? = null
        @Volatile var accessRejectedOnce = false
        /** The newest terminal size for this session; every shell (first open, each reconnect) asks for it (BUG-03). */
        val pty: PtySize = lastPty.copy()
        /** 0.2 (D6): leases holding the connection (public ones + internal holds of running execs / open raw channels). */
        val leases = CopyOnWriteArrayList<LeaseImpl>()
        /** false = the shell ended cleanly while leased: reconnects come back without a shell until [retry] asks for one. */
        @Volatile var shellWanted = true
        /** Count of SSH connections that came up for this session ([SessionLease.epoch]). */
        val epoch = AtomicInteger(0)
        /** A shell (re)open on the live connection is running ([reopenShell]). */
        val reopening = AtomicBoolean(false)
        /** fix12 (RC10-E01): the newest [EVENT_RING] event lines (guarded by itself) and the counters behind [connStats]. */
        val ring = ArrayDeque<String>()
        val drops = AtomicInteger(0)
        /** fix87: shell refusals retried since the last connect that opened its shell or the user's retry ([MAX_SHELL_REFUSALS]). */
        val shellRefusals = AtomicInteger(0)
        val probes = AtomicInteger(0)
        val probeFailures = AtomicInteger(0)
        val attempts = AtomicInteger(0)
        val connects = AtomicInteger(0)
        @Volatile var lastDropTrigger: String? = null
        @Volatile var lastDropAtMs: Long? = null
        /** 1.2.34 (NIT-2): [elapsed] time of the last drop (fix96 quiet window); [lastDropAtMs] stays wall time (health line). */
        @Volatile var lastDropElapsedMs: Long? = null
        /** 0.3 (conn03): [NetworkMonitor.describe] when the current connection came up (drop records). */
        @Volatile var netAtConnect: String? = null
        /** 0.3 (conn03): a drop of THIS session (this process) is recorded and waits for its reconnect time. */
        @Volatile var dropAwaitingBack = false
        /** 0.4 (net04, drops04 F2): the Cloudflare edge colo of the current connection (null: TCP / none sent). */
        @Volatile var edgeColo: String? = null
        /** 0.4 (net04, drops04 F2/F3): the colo the last drop left, and whether that drop was an RST through Cloudflare. */
        @Volatile var dropColo: String? = null
        @Volatile var resetDrop = false
        /** 1.0 (home10, M12): the trigger of the attempt of generation [triggerGen] (set with it in [startAttempt], under this Live). */
        var trigger: String = ""
        var triggerGen = 0
    }

    /** One [SessionLease]. [internal] = a hold for a running exec / an open raw channel (not handed out). */
    private inner class LeaseImpl(val live: Live, override val tag: String, val internal: Boolean) : SessionLease {
        override val sessionId: String = live.info.id
        val released = AtomicBoolean(false)
        @Volatile var ended = false
        @Volatile var events: LeaseListener? = null
        override val isActive: Boolean get() = !released.get() && !ended
        override val epoch: Int get() = live.epoch.get()
        override fun setListener(listener: LeaseListener?) { events = listener }
        override fun release() { if (released.compareAndSet(false, true)) onLeaseReleased(live, this) }
        override fun toString() = "SessionLease($sessionId, $tag, active=$isActive)"
    }

    private val lock = Any()
    /** Newest terminal size of any session: a new session's first pty-req uses it (the view is the same size). */
    private val lastPty = PtySize()
    private val sessions = LinkedHashMap<String, Live>()
    private val listeners = CopyOnWriteArrayList<SessionListener>()
    private val pendingPrompts = CopyOnWriteArrayList<Prompt>()
    private val seq = AtomicInteger(0)

    @Volatile var promptHandler: PromptHandler? = null
        set(value) {
            field = value
            if (value != null) for (p in pendingPrompts) if (!p.isDone) notifier.post(Runnable { value.onPrompt(p) })
        }

    /** Called when the last session is removed (the service stops itself). */
    @Volatile var onEmpty: (() -> Unit)? = null

    /** Called when the first session is added (the service starts). */
    @Volatile var onFirst: (() -> Unit)? = null

    fun addListener(l: SessionListener) { listeners.addIfAbsent(l) }
    fun removeListener(l: SessionListener) { listeners.remove(l) }

    fun sessions(): List<SessionInfo> = synchronized(lock) { sessions.values.map { it.info } }
    fun session(id: String): SessionInfo? = synchronized(lock) { sessions[id]?.info }
    fun sessionForHost(hostId: String): SessionInfo? = synchronized(lock) { sessions.values.firstOrNull { it.info.host.id == hostId }?.info }

    init {
        // 0.3 (conn03, RC12-X03 item 5 / RC12-E03): a host renamed (or re-coloured, re-grouped, pinned) while its session is
        // open shows the new label everywhere at once — chips, the terminal header, Hosts' OPEN NOW, the notification.
        try { hosts.addListener(com.lulabs.consolu.data.StoreListener { refreshHostLabels() }) } catch (_: Throwable) {}
    }

    /**
     * 0.3 (conn03, RC12-E03): copy the saved host's DISPLAY fields (name, group, tags, colour, pin, notes) into every open
     * session of it and publish when one changed. The connection fields (address, user, port, route, auth) stay as the live
     * connection was made: they take effect with the next connect, which re-reads the host (runAttemptInner).
     */
    internal fun refreshHostLabels() {
        val snap = synchronized(lock) { sessions.values.toList() }
        if (snap.isEmpty()) return
        val stored = HashMap<String, Host>()
        for (live in snap) { val id = live.info.host.id; if (id !in stored) hosts.get(id)?.let { stored[id] = it } }
        var changed = false
        synchronized(lock) {
            for (live in snap) {
                val h = live.info.host
                val st = stored[h.id] ?: continue
                val fresh = h.copy(name = st.name, group = st.group, tags = st.tags, color = st.color, pinned = st.pinned, notes = st.notes)
                if (fresh != h) { live.info = live.info.copy(host = fresh); changed = true }
            }
        }
        if (changed) publish()
    }

    /**
     * Runs [command] WITHOUT a PTY on the live connection of CONNECTED session [sessionId] (new exec channel on the
     * same login, no prompts), on a worker thread; [done] is called once on the notifier (main) thread with the output,
     * or with a failure: session not connected / dropped → CONNECTION_DROPPED; engine can't exec → ENGINE_MISSING.
     * Used by Vault "Install on a host…" with `SshKeys.installCommand(publicLine)`.
     */
    fun exec(sessionId: String, command: String, timeoutMs: Long = 30_000, done: (ExecOutput?, ConnectFailure?) -> Unit) =
        exec(sessionId, command, timeoutMs, null, done)

    /**
     * 0.4 (net04, ui04-power R2-net): as above with an output cap — [maxOutputBytes] null = the engine default (4 MiB,
     * runs to the end); non-null = the channel is closed once a stream passes it (ExecOutput.truncated, exitCode null).
     */
    fun exec(sessionId: String, command: String, timeoutMs: Long, maxOutputBytes: Int?, done: (ExecOutput?, ConnectFailure?) -> Unit) {
        // NIT-D6: the running command holds the connection, so an `exit` in the terminal meanwhile doesn't abort it.
        val (conn, hold) = connectedWithHold(sessionId, "exec")
        if (conn == null || hold == null) {
            val f = ConnectFailure(FailureCause.CONNECTION_DROPPED, "The session isn't connected")
            notifier.post(Runnable { done(null, f) })
            return
        }
        try {
            worker.execute {
                val (out, fail) = try {
                    Pair(if (maxOutputBytes == null) conn.exec(command, timeoutMs) else conn.exec(command, timeoutMs, maxOutputBytes), null)
                } catch (e: ConnectFailure) {
                    Pair(null, e)
                } catch (e: Throwable) {
                    Pair(null, ConnectFailure(FailureCause.UNKNOWN, e.javaClass.simpleName + ": " + (e.message ?: ""), e))
                }
                hold.release()
                notifier.post(Runnable { done(out, fail) })
            }
        } catch (e: RejectedExecutionException) {
            hold.release()
            notifier.post(Runnable { done(null, ConnectFailure(FailureCause.UNKNOWN, "Shutting down", e)) })
        }
    }

    /**
     * 0.2 (lane conn-fix): opens a non-PTY channel ([RawChannelRequest.Subsystem] "sftp", or an [RawChannelRequest.Exec]
     * without a PTY) on the live connection of CONNECTED session [sessionId], on a worker; [done] runs once on the notifier
     * (main) thread with the channel or a failure: not connected / dropped → CONNECTION_DROPPED; server refused →
     * PROTOCOL + netCode "channel_failed"; engine without raw channels → ENGINE_MISSING. An open channel holds the
     * connection like a lease until it ends (so `exit` in the terminal doesn't cut a transfer); take a [SessionLease] too
     * to keep the connection between channels. Works while the shell has ended ([SessionInfo.shellEnded]).
     */
    fun openRaw(sessionId: String, request: RawChannelRequest, done: (RawChannel?, ConnectFailure?) -> Unit) {
        val (conn, hold) = connectedWithHold(sessionId, "raw")
        if (conn == null || hold == null) {
            val f = ConnectFailure(FailureCause.CONNECTION_DROPPED, "The session isn't connected")
            notifier.post(Runnable { done(null, f) })
            return
        }
        try {
            worker.execute {
                val (raw, fail) = try {
                    Pair(LeasedRawChannel(conn.openRaw(request), hold), null)
                } catch (e: ConnectFailure) {
                    Pair(null, e)
                } catch (e: Throwable) {
                    Pair(null, ConnectFailure(FailureCause.UNKNOWN, e.javaClass.simpleName + ": " + (e.message ?: ""), e))
                }
                if (raw == null) hold.release()
                notifier.post(Runnable { done(raw, fail) })
            }
        } catch (e: RejectedExecutionException) {
            hold.release()
            notifier.post(Runnable { done(null, ConnectFailure(FailureCause.UNKNOWN, "Shutting down", e)) })
        }
    }

    /**
     * 0.4 (lane net04): blocking [openRaw] for the port-forward engine's own threads (never the main thread). The channel
     * holds the connection like a lease until it ends. Throws [ConnectFailure]: CONNECTION_DROPPED when the session isn't
     * CONNECTED; the engine's failure otherwise (a refused direct-tcpip = netCode "channel_refused", cause SshError.ChannelRefused).
     */
    fun openRawNow(sessionId: String, request: RawChannelRequest): RawChannel {
        val (conn, hold) = connectedWithHold(sessionId, "fwd")
        if (conn == null || hold == null) throw ConnectFailure(FailureCause.CONNECTION_DROPPED, "The session isn't connected")
        try {
            return LeasedRawChannel(conn.openRaw(request), hold)
        } catch (e: ConnectFailure) {
            hold.release()
            throw e
        } catch (e: Throwable) {
            hold.release()
            throw ConnectFailure(FailureCause.UNKNOWN, e.javaClass.simpleName + ": " + (e.message ?: ""), e)
        }
    }

    /**
     * 0.2 (lane conn-fix, D6): holds session [sessionId]'s SSH connection for Files / transfers ([SessionLease]). null if
     * the session doesn't exist or isn't live (FAILED / DISCONNECTED). A lease may be taken while CONNECTING or
     * RECONNECTING; it then sees [LeaseListener.onReconnected] when the connection is up.
     */
    fun acquireLease(sessionId: String, tag: String): SessionLease? {
        val lease = synchronized(lock) {
            val live = sessions[sessionId] ?: return null
            if (live.userClosed || !live.info.isLive) return null
            val l = LeaseImpl(live, tag, internal = false)
            live.leases.add(l)
            live.info = live.info.copy(leaseCount = live.leases.size)
            l
        }
        publish()
        return lease
    }

    /** The CONNECTED connection of [sessionId] plus an internal hold on it, both under the lock (or nulls). */
    private fun connectedWithHold(sessionId: String, tag: String): Pair<SshConnection?, LeaseImpl?> {
        val r = synchronized(lock) {
            val live = sessions[sessionId]?.takeIf { it.info.state == SessionState.CONNECTED && !it.userClosed }
            val c = live?.connection
            if (live == null || c == null || !c.isOpen) return Pair(null, null)
            val h = LeaseImpl(live, tag, internal = true)
            live.leases.add(h)
            live.info = live.info.copy(leaseCount = live.leases.size)
            Pair(c, h)
        }
        publish()
        return r
    }

    /**
     * A lease went away. When it was the last one and the shell has ended ([Live.shellWanted] false), the session is over:
     * close the connection (or stop reconnecting) → DISCONNECTED, the ended card.
     */
    private fun onLeaseReleased(live: Live, lease: LeaseImpl) {
        var conn: SshConnection? = null
        var endedNow = false
        synchronized(lock) {
            if (!live.leases.remove(lease)) return // already ended with the session
            live.info = live.info.copy(leaseCount = live.leases.size)
            if (live.leases.isEmpty() && !live.shellWanted && !live.userClosed && sessions[live.info.id] === live && live.info.isLive) {
                conn = live.connection
                live.connection = null
                live.transport = null
                live.generation.incrementAndGet() // late callbacks of this connection / attempt are stale now
                live.info = live.info.copy(state = SessionState.DISCONNECTED, shellEnded = false, failure = null, failureMessage = null,
                    netCode = null, nextRetryAtMs = null, attempt = 0)
                live.info = withStage(live.info, null, false)
                endedNow = true
            }
        }
        if (endedNow) {
            event(live, "last lease released after shell end, closing connection")
            live.retryTimer?.cancel()
            cancelPrompts(live)
        }
        publish()
        conn?.let(::closeQuietly)
    }

    /** The session ended for good: every lease is inactive now; holders hear onEnded. */
    private fun endLeases(live: Live) {
        val ls = synchronized(lock) {
            val l = live.leases.toList()
            live.leases.clear()
            if (live.info.leaseCount != 0) live.info = live.info.copy(leaseCount = 0)
            l
        }
        if (ls.isEmpty()) return
        for (l in ls) l.ended = true
        val sid = live.info.id
        // 1.2.20 C54-B (scope g): the session as it ended (FAILED + its reason), for when the registry has dropped it by the
        // time this runs (closed / cleared / host removed) — onEnded's info was null then and the editor's failed
        // Reconnect had no reason to show. Only a FAILED end is handed on: a closed / cleared session still reads null
        // ("removed"), as before (SessionLeaseTest.closingTheSessionEndsItsLeases)
        val atEnd = live.info
        notifier.post(Runnable {
            val info = session(sid) ?: atEnd.takeIf { it.state == SessionState.FAILED }
            for (l in ls) if (!l.internal) try { l.events?.onEnded(sid, info) } catch (_: Throwable) {}
        })
    }

    private fun notifyLeases(live: Live, event: (LeaseListener, String) -> Unit) {
        val ls = live.leases.filter { !it.internal && it.isActive }
        if (ls.isEmpty()) return
        val sid = live.info.id
        notifier.post(Runnable { for (l in ls) if (l.isActive) try { l.events?.let { event(it, sid) } } catch (_: Throwable) {} })
    }

    private fun closeQuietly(c: SshConnection) {
        try {
            worker.execute { try { c.close() } catch (_: Exception) {} }
        } catch (_: RejectedExecutionException) {
            try { c.close() } catch (_: Exception) {}
        }
    }

    private fun cancelPrompts(live: Live) {
        for (p in pendingPrompts) if (p.session.id == live.info.id) { p.cancel(); pendingPrompts.remove(p) }
    }

    /** The current shell transport of a CONNECTED session (e.g. when the terminal screen is recreated). */
    fun transport(sessionId: String): TerminalTransport? = synchronized(lock) { sessions[sessionId]?.transport }

    /** Prompts waiting for an answer (the UI may show them again after a rotation). */
    fun pendingPrompts(): List<Prompt> = pendingPrompts.filter { !it.isDone }

    /**
     * Connects to [host] or returns its live session (one connection per host). A FAILED / DISCONNECTED session for
     * the host is replaced by a fresh connect.
     */
    fun open(host: Host): SessionInfo {
        var first = false
        val live: Live
        synchronized(lock) {
            sessions.values.firstOrNull { it.info.host.id == host.id && it.info.isLive }?.let { l ->
                // 0.2 (D6): Files kept the connection after `exit`; opening the host again = a new shell on it.
                if (l.info.state == SessionState.CONNECTED && l.info.shellEnded) reopenShell(l)
                return l.info
            }
            sessions.values.filter { it.info.host.id == host.id }.map { it.info.id }.forEach { sessions.remove(it) }
            first = sessions.isEmpty()
            val id = "s" + seq.incrementAndGet() + "-" + clock().toString(36)
            live = Live(SessionInfo(id = id, host = host, state = SessionState.CONNECTING, startedAtMs = clock(), attempt = 1))
            sessions[id] = live
        }
        if (first) onFirst?.invoke()
        publish()
        startAttempt(live, 1, trigger = "first")
        return live.info
    }

    /** User retry from a FAILED / DISCONNECTED card, or "reconnect now" while RECONNECTING. */
    fun retry(sessionId: String) {
        val live = synchronized(lock) { sessions[sessionId] } ?: return
        // 0.2 (D6): the ended card's Reconnect on a connection Files kept = a new shell on that same connection.
        if (live.info.state == SessionState.CONNECTED && live.info.shellEnded) { reopenShell(live); return }
        if (live.info.state == SessionState.CONNECTING || live.info.state == SessionState.CONNECTED) return
        live.shellWanted = true
        live.retryTimer?.cancel()
        live.waitingForNetwork = false
        live.revivable = false
        live.userClosed = false
        live.hostKeyVerdict = null
        live.accessRejectedOnce = false
        live.shellRefusals.set(0) // fix87: the user's retry gets a fresh shell-refusal budget
        val attempt = if (live.info.state == SessionState.RECONNECTING) live.info.attempt else 1
        update(live) { it.copy(state = if (attempt > 1) SessionState.RECONNECTING else SessionState.CONNECTING, nextRetryAtMs = null) }
        startAttempt(live, attempt, trigger = "user") // the user's retry supersedes an attempt in flight (its prompts are cancelled)
    }

    /** Ends one session (user). Removes it from the registry. */
    fun close(sessionId: String) {
        val live = synchronized(lock) { sessions.remove(sessionId) } ?: return
        shutdown(live)
        publish()
        if (synchronized(lock) { sessions.isEmpty() }) onEmpty?.invoke()
    }

    /** Ends every session (notification "Disconnect all", app exit). */
    fun closeAll() {
        val all = synchronized(lock) { val l = sessions.values.toList(); sessions.clear(); l }
        all.forEach(::shutdown)
        publish()
        onEmpty?.invoke()
    }

    /** Removes FAILED / DISCONNECTED sessions (Sessions screen "clear"). */
    fun clearEnded() {
        val empty: Boolean
        synchronized(lock) {
            sessions.values.filter { !it.info.isLive }.map { it.info.id }.forEach { sessions.remove(it) }
            empty = sessions.isEmpty()
        }
        publish()
        if (empty) onEmpty?.invoke()
    }

    /**
     * A network came up (ConnectivityManager onAvailable; fires once per network, e.g. Wi-Fi joining while cell is up):
     *  - RECONNECTING sessions try now, unless an attempt is already in flight (no duplicate attempts, SHOULD-03);
     *  - FAILED sessions that failed only for network reasons ([Live.revivable]) are revived (attempt 1, SHOULD-02);
     *  - CONNECTED sessions get one keepalive probe ([SshConnection.checkAlive]) so a socket left on the old network is
     *    found dead in one round trip (the drop then reconnects as usual).
     */
    /**
     * 0.2 (conn-fix, gap 9): Consolu is running again after time away — a Consolu screen came back, or SessionManager's
     * PauseDetector saw the process resume after Android paused it. Same as a network return: CONNECTED sessions get one
     * keepalive probe (a socket Android destroyed meanwhile is found dead in one round trip), RECONNECTING ones retry now
     * instead of waiting out the backoff, revivable FAILED ones start again.
     */
    /**
     * fix12 (RC10-E01): [source] = what woke us ("screen" = a Consolu screen came back after [awayMs] away, "pause" = the
     * PauseDetector saw the process resume after [awayMs] frozen); it goes into the probe / attempt events. -1 = unknown.
     */
    fun onResumed(source: String, awayMs: Long = -1) = wake(source, awayMs)

    /** 0.2 (conn-fix): [SshConnection.diagnostics] of [sessionId]'s live connection, or null. */
    fun diagnostics(sessionId: String): String? = synchronized(lock) { sessions[sessionId]?.connection }?.diagnostics

    /** fix12 (RC10-E01): the newest connection events of [sessionId] (oldest first, ≤ [EVENT_RING]); empty if unknown. */
    fun events(sessionId: String): List<String> {
        val live = synchronized(lock) { sessions[sessionId] } ?: return emptyList()
        return synchronized(live.ring) { live.ring.toList() }
    }

    /** fix12 (RC10-E01): [sessionId]'s drop / probe / attempt counters, or null if unknown. */
    fun connStats(sessionId: String): ConnStats? {
        val live = synchronized(lock) { sessions[sessionId] } ?: return null
        return ConnStats(live.drops.get(), live.probes.get(), live.probeFailures.get(), live.attempts.get(), live.connects.get(),
            live.lastDropTrigger, live.lastDropAtMs)
    }

    /** fix12: SessionManager logs its own network / visibility / pause events into the same stream (no session id). */
    fun logEvent(text: String) {
        try { eventLog("- ${scrubForLog(text, emptyList(), 200)}") } catch (_: Throwable) {}
    }

    /** One event line for [live]: `<session id> +<s since start> <text>` into its ring and [eventLog]. */
    private fun event(live: Live, text: String) {
        val line = live.info.id + " +" + secs(clock() - live.info.startedAtMs) + " " + text
        synchronized(live.ring) {
            live.ring.addLast(line)
            while (live.ring.size > EVENT_RING) live.ring.removeFirst()
        }
        try { eventLog(line) } catch (_: Throwable) {}
    }

    /** fix13 add-on (C04 11:14): [conn]'s end trigger (may carry read-error words) scrubbed like any message. */
    private fun endTriggerOf(live: Live, conn: SshConnection): String? =
        conn.endTrigger?.let { scrubForLog(it, secretsOf(live), 200) }?.takeIf { it.isNotEmpty() }

    /** The strings of [live]'s host that must never reach an event line ([scrubForLog]). */
    private fun secretsOf(live: Live): List<String> {
        val h = live.info.host
        val l = arrayListOf(h.hostname, h.username, h.name, h.address)
        (h.route as? Route.CloudflareAccess)?.let { l.add(it.accessHostname) }
        hosts.get(h.id)?.let { c -> l.add(c.hostname); l.add(c.username); l.add(c.name); (c.route as? Route.CloudflareAccess)?.let { l.add(it.accessHostname) } }
        // 0.4 (net04, P-5): a jump chain's hops are named in its errors and end details too.
        (h.route as? Route.Jump)?.via?.forEach { id ->
            hosts.get(id)?.let { c -> l.add(c.hostname); l.add(c.username); l.add(c.name); l.add(c.address); (c.route as? Route.CloudflareAccess)?.let { l.add(it.accessHostname) } }
        }
        return l.filter { it.isNotBlank() }.distinct()
    }

    fun onNetworkAvailable() = wake("network", -1)

    private fun wake(source: String, awayMs: Long) {
        val all = synchronized(lock) { sessions.values.filter { !it.userClosed } }
        for (live in all) {
            when (live.info.state) {
                SessionState.RECONNECTING -> {
                    live.waitingForNetwork = false
                    if (live.activeGen.get() != 0) continue
                    live.retryTimer?.cancel()
                    update(live) { it.copy(nextRetryAtMs = null) }
                    startAttempt(live, live.info.attempt, onlyIfIdle = true, trigger = if (source == "network") "network" else "resume src=$source")
                }
                SessionState.FAILED -> {
                    if (!live.revivable || live.activeGen.get() != 0) continue
                    live.revivable = false
                    live.retryTimer?.cancel()
                    live.waitingForNetwork = false
                    live.hostKeyVerdict = null
                    live.accessRejectedOnce = false
                    val st = if (live.info.connectedAtMs != null) SessionState.RECONNECTING else SessionState.CONNECTING
                    update(live) { it.copy(state = st, attempt = 1, nextRetryAtMs = null) }
                    startAttempt(live, 1, onlyIfIdle = true, trigger = "revive src=$source")
                }
                SessionState.CONNECTED -> probe(live, source, awayMs)
                else -> Unit
            }
        }
    }

    private fun probe(live: Live, source: String, awayMs: Long) {
        val conn = live.connection ?: return
        if (!live.probing.compareAndSet(false, true)) return
        live.probes.incrementAndGet()
        event(live, "probe start src=$source away=${if (awayMs < 0) "?" else "${awayMs}ms"} in=${conn.inboundAgeMs}ms")
        try {
            worker.execute {
                val t0 = System.nanoTime()
                try {
                    val alive = conn.checkAlive() // false → the connection's disconnect listener reports the drop (onDropped)
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    if (alive) event(live, "probe alive ${ms}ms")
                    else { live.probeFailures.incrementAndGet(); event(live, "probe dead ${ms}ms trigger=${endTriggerOf(live, conn) ?: "unknown"}") }
                } catch (e: Throwable) {
                    live.probeFailures.incrementAndGet()
                    event(live, "probe error ${(System.nanoTime() - t0) / 1_000_000}ms ${e.javaClass.simpleName}")
                } finally {
                    live.probing.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            live.probing.set(false)
            event(live, "probe rejected (worker shut down)")
        }
    }

    /** All networks lost: pending reconnect timers pause until [onNetworkAvailable]. */
    fun onNetworkLost() {
        val waiting = synchronized(lock) { sessions.values.filter { it.info.state == SessionState.RECONNECTING } }
        for (live in waiting) {
            live.retryTimer?.cancel()
            live.waitingForNetwork = true
            update(live) { it.copy(nextRetryAtMs = null) }
        }
    }

    // ------------------------------------------------------------------------------------------ pipeline

    /**
     * Starts connect attempt [attempt] on a worker as a new generation (an older attempt's CancelCheck then fires and
     * its prompts are cancelled). [onlyIfIdle] = do nothing if an attempt is already in flight (network callbacks,
     * timers). Returns whether an attempt was started.
     */
    private fun startAttempt(live: Live, attempt: Int, onlyIfIdle: Boolean = false, trigger: String): Boolean {
        val gen = synchronized(live) {
            if (onlyIfIdle && live.activeGen.get() != 0) return false
            // fix12 (RC10-E01): background triggers (timers, network, resume, revive) only ever reconnect a session that is
            // waiting to connect — never one that is CONNECTED (its connection reports its own drop) or ended. Read after
            // activeGen: the attempt publishes CONNECTED before it clears activeGen, so this sees it.
            val st = live.info.state
            if (onlyIfIdle && st != SessionState.RECONNECTING && st != SessionState.CONNECTING) {
                event(live, "attempt_skipped trigger=$trigger state=$st")
                return false
            }
            val g = live.generation.incrementAndGet()
            live.activeGen.set(g)
            live.trigger = trigger; live.triggerGen = g // 1.0 (home10, M12): read back by the CONNECTED commit
            g
        }
        for (p in pendingPrompts) {
            if (p.session.id == live.info.id && p.generation in 1 until gen) { p.cancel(); pendingPrompts.remove(p) }
        }
        live.attempts.incrementAndGet()
        event(live, "attempt $attempt trigger=$trigger")
        try {
            worker.execute { runAttempt(live, attempt, gen) }
        } catch (e: RejectedExecutionException) {
            live.activeGen.compareAndSet(gen, 0)
            return false
        }
        return true
    }

    /** The attempt of generation [gen] is over (call before scheduling the next one, so its timer isn't blocked). */
    private fun endAttempt(live: Live, gen: Int) {
        live.activeGen.compareAndSet(gen, 0)
    }

    private fun runAttempt(live: Live, attempt: Int, gen: Int) {
        try {
            runAttemptInner(live, attempt, gen)
        } finally {
            endAttempt(live, gen)
        }
    }

    private fun runAttemptInner(live: Live, attempt: Int, gen: Int) {
        if (live.userClosed || gen != live.generation.get()) return
        live.hostKeyVerdict = null
        // 1.0 fix43 (review-sec-vc41 SEC41-1 race note): the hold is read BEFORE the store. Undo writes the host back, then
        // releases the hold (HostUndo), so an attempt in between sees either the hold or the restored host — never neither.
        // 1.0 fix44 (review-sec-vc42 SEC42-4): a delete is the mirror image — it holds first, then removes
        // (HostGoneGuard.holdThenRemove, from HostUndo.delete and the host editor) — so never neither there too.
        val heldNow = HostGoneGuard.isHeld(live.info.host.id)
        val stored = hosts.get(live.info.host.id)
        // 1.0 fix42 (review-sec-vc40 SEC40-1): a SAVED host that left the store connects only while its delete's Undo window
        // holds it ([HostGoneGuard]); once Undo is over (or was never offered) every attempt — auto-reconnect, the user's
        // retry, a Workspace reconnect — is refused and the session closes. Quick connects (never saved) are unaffected.
        if (stored == null && !HostGoneGuard.mayConnect(live.info.host.id, saved = false, heldNow = heldNow)) {
            event(live, "attempt_refused host_deleted")
            val id = live.info.id
            notifier.post(Runnable { close(id) })
            return
        }
        val host = stored ?: live.info.host
        val s = settings.get()
        update(live) { withStage(it.copy(host = host, hop = null), null, false) }
        val cancel = CancelCheck { live.userClosed || gen != live.generation.get() }
        // 0.4 (net04, P-5): a Jump host's hops are read fresh from the store at every attempt.
        val request = ConnectRequest(host, KnownHost.idFor(host), host.effectiveKeepAliveSec(s), attempt = attempt,
            hopLookup = { id -> hosts.get(id) })
        val conn: SshConnection
        val cb = Callbacks(live, gen)
        try {
            conn = connector().connect(request, cb, cancel)
        } catch (e: ConnectFailure) {
            // RC3-10/11: a prompt that ran out the prompt timeout is not the user's verdict on the host key / password:
            // the neutral "cancelled" outcome with netCode "prompt_timeout" (fix4-ws REQUEST 2). A connection that died
            // under an open prompt (AUTH_TIMED_OUT) keeps its own cause, never "host key rejected".
            val timedOut = cb.promptTimedOut && !cb.abandoned && e.reason != FailureCause.AUTH_TIMED_OUT
            val verdict = if (cb.abandoned || timedOut) null else live.hostKeyVerdict
            when {
                timedOut -> onAttemptFailed(live, attempt, gen, FailureCause.AUTH_CANCELLED, "No answer to the prompt in time", ConnectFailure.NET_PROMPT_TIMEOUT, e.hop)
                else -> onAttemptFailed(live, attempt, gen, verdict ?: e.reason, e.message ?: e.reason.name, if (verdict != null) null else e.netCode, e.hop)
            }
            return
        } catch (e: Throwable) {
            // Throwable, not Exception: a LinkageError from the engine must fail the card, not leave it CONNECTING forever.
            onAttemptFailed(live, attempt, gen, live.hostKeyVerdict ?: FailureCause.UNKNOWN, e.javaClass.simpleName + ": " + (e.message ?: ""))
            return
        }
        if (cancel.isCancelled()) { conn.close(); return }
        val tmux = host.effectiveTmux(s)
        // 0.2 (D6): after `exit` with Files still leasing the connection, a reconnect (drop) comes back without a shell:
        // the terminal keeps its ended card; retry() opens a shell when the user asks.
        val wantShell = live.shellWanted || live.leases.isEmpty()
        var transport: RegistryTransport? = null
        if (wantShell) {
            cb.onStage(ConnectStage.SHELL, cb.accessOk)
            // BUG-03: the pty-req carries the terminal's current size (it used to be 80x24 every time, so a reconnect —
            // or a first open before the view's resize got through — left the server at the wrong size).
            val size = live.pty.snapshot()
            transport = try {
                RegistryTransport(conn.openShell(ShellRequest(cols = size[0], rows = size[1], widthPx = size[2], heightPx = size[3],
                    command = if (tmux) tmuxCommand() else null))) { c, r, w, h -> live.pty.set(c, r, w, h); lastPty.set(c, r, w, h) }
            } catch (e: Throwable) {
                conn.close()
                onAttemptFailed(live, attempt, gen, (e as? ConnectFailure)?.reason ?: FailureCause.PROTOCOL, "Couldn't open a shell: ${e.message ?: e.javaClass.simpleName}",
                    (e as? ConnectFailure)?.netCode, shellOpen = true)
                return
            }
        }
        var replaced: SshConnection? = null
        val superseded = synchronized(lock) {
            if (live.userClosed || gen != live.generation.get()) true
            else {
                // fix12 (RC10-E01, C04 09:10): one SSH connection per session. A connection still held here (should never
                // happen now that attempts are single-flight until CONNECTED) is closed below, never left running.
                replaced = live.connection?.takeIf { it !== conn }
                live.connection = conn
                live.transport = transport
                if (transport != null) live.shellWanted = true
                false
            }
        }
        if (superseded) { try { conn.close() } catch (_: Exception) {}; return }
        replaced?.let { old ->
            event(live, "replaced a still-held connection: closing it")
            closeQuietly(old)
        }
        live.waitingForNetwork = false
        live.revivable = false
        if (transport != null) live.shellRefusals.set(0) // fix87: a shell opened, the refusal streak is over
        val ep = live.epoch.incrementAndGet()
        live.connects.incrementAndGet()
        // 0.4 (net04, drops04 F2): the edge colo (3-letter code, never an IP) on the connected line; a reconnect after a drop
        // also says where the old connection went through ("colo SJC→PDX" on the back line below).
        val colo = conn.serverInfo[ServerInfoKeys.EDGE_COLO]
        live.edgeColo = colo
        event(live, "connected epoch=$ep attempt=$attempt shell=${transport != null}" +
            (conn.serverInfo[ServerInfoKeys.CONNECT_MS]?.let { " connect=${it}ms" } ?: "") + (colo?.let { " colo=$it" } ?: ""))
        // 1.2.34 (rev-vc80 NIT-1): this connection's own up time rides with its listener. A drop before the CONNECTED update
        // below (markConnected is a disk write) used to read the PREVIOUS connection's connectedAtMs: aged → 300 ms, wrong age=.
        val upAt = elapsed()
        conn.setDisconnectListener { cause -> onDropped(live, gen, cause, conn, upAt, ep) }
        hosts.markConnected(host.id)
        // fix12 (RC10-E01): CONNECTED only while this connection is still the session's (a drop in the last few lines already
        // moved it to RECONNECTING: don't paint a dead connection CONNECTED).
        var orphaned = false
        val netNow = describeNetwork()
        // 1.0 (home10, M12): an automatic reconnect = this attempt was started by a background trigger (timer / network /
        // resume / revive / drop), not the first connect and not the user's retry, on a session that was connected before.
        val trig = synchronized(live) { if (live.triggerGen == gen) live.trigger else "" }
        val autoBack = trig.isNotEmpty() && trig != "first" && trig != "user"
        val published = synchronized(lock) {
            if (live.userClosed || gen != live.generation.get() || live.connection !== conn) {
                // Superseded / closed while committing: a connection still parked here belongs to no attempt now.
                if (live.connection === conn) { live.connection = null; live.transport = null; orphaned = true }
                false
            } else {
                // 0.4 (net04, drops04 F3): an automatic reconnect after an RST through Cloudflare = the network path to the
                // edge moved (drops04 "Cause (ranked)"); the workspace says so in plain words (cn_reconnected_path).
                val pathChanged = live.dropAwaitingBack && live.resetDrop && live.info.connectedAtMs != null
                val autoCount = live.info.autoReconnects + if (autoBack && live.info.connectedAtMs != null) 1 else 0
                live.info = live.info.copy(state = SessionState.CONNECTED, failure = null, failureMessage = null, netCode = null, attempt = 0,
                    nextRetryAtMs = null, connectedAtMs = clock(), tmux = tmux && transport != null, serverInfo = conn.serverInfo, stage = null,
                    shellEnded = transport == null, hop = null, pathChanged = pathChanged, autoReconnects = autoCount)
                live.netAtConnect = netNow
                true
            }
        }
        publish()
        // fix12 (RC10-E01 root cause, C04 09:10): the attempt stays "in flight" (activeGen) until CONNECTED is published. It used
        // to end BEFORE setDisconnectListener / markConnected (a disk write) / the CONNECTED update: in that window the session
        // was still RECONNECTING with no attempt in flight, so a network callback / screen resume / pause tick started a SECOND
        // connect, which then replaced live.connection without closing this one (shell + Files sftp left running on the server).
        endAttempt(live, gen)
        if (orphaned) closeQuietly(conn)
        if (!published) return
        // 0.3 (conn03, RC12-X03): how long the user waited — the drop record of this session gets its reconnect time.
        if (live.dropAwaitingBack) {
            live.dropAwaitingBack = false
            val coloMove = if (live.dropColo != null || colo != null) " colo ${live.dropColo ?: "-"}→${colo ?: "-"}" else ""
            live.resetDrop = false
            try {
                dropLog.markReconnected(live.info.id, clock())?.let { r -> event(live, "back after_drop=${secs(r.reconnectMs)} network=${netNow ?: "?"}$coloMove") }
            } catch (_: Throwable) {}
        }
        // Leaseholders re-open their channels on every new connection (a lease taken while CONNECTING hears the first one too).
        notifyLeases(live) { l, sid -> l.onReconnected(sid, ep) }
        if (transport == null) return
        // BUG-06: watch the shell itself (the terminal only listens once a screen shows it). NIT-D4: observe() fires at once
        // when the shell already ended between the publish above and this line (a screen may have installed it first).
        transport.observe { exit -> onShellEnded(live, gen, transport, exit) }
        val sid = live.info.id
        notifier.post(Runnable { for (l in listeners) l.onShellReady(sid, transport) })
    }

    /**
     * 0.2 (D6): a new shell on the live connection of a CONNECTED session whose shell ended while leased (the ended card's
     * Reconnect, or opening the host again). On a worker; on success the terminal gets [SessionListener.onShellReady]
     * as after a reconnect. A failure leaves the session as it was (the ended card stays).
     */
    private fun reopenShell(live: Live) {
        val gen = live.generation.get()
        val conn = live.connection ?: return
        if (!live.reopening.compareAndSet(false, true)) return
        val task = Runnable {
            try {
                // 1.2.18 C52-B2 (D04_ROOT4): a user-triggered reopen shows in the ConsoluConn stream like every other shell event
                event(live, "shell reopen start")
                val tmux = (hosts.get(live.info.host.id) ?: live.info.host).effectiveTmux(settings.get())
                val size = live.pty.snapshot()
                val t = try {
                    RegistryTransport(conn.openShell(ShellRequest(cols = size[0], rows = size[1], widthPx = size[2], heightPx = size[3],
                        command = if (tmux) tmuxCommand() else null))) { c, r, w, h -> live.pty.set(c, r, w, h); lastPty.set(c, r, w, h) }
                } catch (e: Throwable) {
                    event(live, "shell reopen failed ${e.javaClass.simpleName}")
                    publish() // the card stays; a dead connection reports itself through its disconnect listener
                    // 0.5: say so (before, a failed Reconnect left the ended card with no feedback at all)
                    val sid = live.info.id
                    notifier.post(Runnable { for (l in listeners) l.onShellReopenFailed(sid) })
                    return@Runnable
                }
                val ok = synchronized(lock) {
                    if (live.userClosed || gen != live.generation.get() || live.connection !== conn || live.transport != null ||
                        live.info.state != SessionState.CONNECTED) false
                    else {
                        live.transport = t
                        live.shellWanted = true
                        // RC9-E17 (fix10b-core): republish the connection's serverInfo so "shell open N ms" is this shell's
                        live.info = live.info.copy(shellEnded = false, tmux = tmux, serverInfo = live.info.serverInfo + conn.serverInfo)
                        true
                    }
                }
                if (!ok) { event(live, "shell reopen dropped (session moved on)"); try { t.close() } catch (_: Exception) {}; return@Runnable }
                event(live, "shell reopen ok")
                publish()
                t.observe { exit -> onShellEnded(live, gen, t, exit) }
                val sid = live.info.id
                notifier.post(Runnable { for (l in listeners) l.onShellReady(sid, t) })
            } finally {
                live.reopening.set(false)
            }
        }
        try {
            worker.execute(task)
        } catch (_: RejectedExecutionException) {
            live.reopening.set(false)
        }
    }

    /**
     * BUG-06 (lane polish): the shell ended on its own — `exit`, Ctrl-D, tmux detach, the server closed the channel —
     * while the SSH connection is still up. OpenSSH keeps a connection open until the CLIENT closes it, so no disconnect
     * ever came and the session stayed CONNECTED (chip "Connected", no ended card, still counted by the foreground
     * service, server-side sshd-session left running). End it like a clean remote close: DISCONNECTED (ended card,
     * no auto-reconnect) and close the connection. A shell that ended because the connection dropped is left to
     * [onDropped] (auto-reconnect); one this app closed (CLOSED) is ignored.
     */
    private fun onShellEnded(live: Live, gen: Int, t: TerminalTransport, exit: TerminalExit) {
        when (exit.kind) {
            TerminalExit.Kind.CLOSED -> return
            TerminalExit.Kind.EXITED -> endShell(live, gen, t)
            // No exit status: the server closed the channel, or the whole connection is going down (JSch closes the
            // channels first, so the connection can still look open for a moment). Give a dropping connection time to
            // report itself (onDropped → auto-reconnect) before treating it as a clean end.
            else -> scheduler.schedule(SHELL_END_GRACE_MS, Runnable { endShell(live, gen, t) })
        }
    }

    private fun endShell(live: Live, gen: Int, t: TerminalTransport) {
        var kept = false
        val conn = synchronized(lock) {
            if (live.userClosed || gen != live.generation.get() || live.transport !== t) return
            val c = live.connection ?: return
            if (!c.isOpen) return // the connection itself ended: onDropped decides
            live.transport = null
            if (live.leases.isNotEmpty()) {
                // 0.2 (D6): Files / a transfer / a running command still uses the connection: keep it (same generation,
                // so a later drop still reconnects for them). The terminal shows its ended card (shellEnded).
                live.shellWanted = false
                live.info = live.info.copy(shellEnded = true, tmux = false)
                kept = true
                null
            } else {
                live.connection = null
                live.generation.incrementAndGet() // late callbacks of this connection are stale now
                live.info = live.info.copy(state = SessionState.DISCONNECTED, failure = null, failureMessage = null, netCode = null,
                    nextRetryAtMs = null, shellEnded = false)
                c
            }
        }
        if (kept) event(live, "shell ended, connection kept (leases=${live.leases.size})")
        if (kept || conn == null) { publish(); return }
        event(live, "shell ended, closing connection")
        live.retryTimer?.cancel()
        publish()
        closeQuietly(conn)
    }

    private fun onAttemptFailed(live: Live, attempt: Int, gen: Int, cause: FailureCause, message: String, netCode: String? = null,
                                hop: HopInfo? = null, shellOpen: Boolean = false) {
        endAttempt(live, gen)
        if (live.userClosed || gen != live.generation.get()) return
        event(live, "attempt $attempt failed reason=$cause net=${netCode ?: "-"} msg=\"${scrubForLog(message, secretsOf(live))}\"")
        val wasConnectedBefore = live.info.connectedAtMs != null
        val reconnecting = wasConnectedBefore || attempt > 1
        when {
            // fix87: a refused shell channel during a reconnect (drop storm) is retried like a drop, bounded.
            // C59-B2 (rev-vc71 NIT-3): PROTOCOL only (the refusal's cause), not any non-retryable cause from openShell
            cause == FailureCause.PROTOCOL && shellRefusalRetries(reconnecting, shellOpen, netCode, live.shellRefusals.get(), attempt) -> {
                val n = live.shellRefusals.incrementAndGet()
                event(live, "shell refused during reconnect: retry $n/$MAX_SHELL_REFUSALS")
                scheduleReconnect(live, attempt + 1, cause, message, netCode, trigger = "timer")
            }
            // Offline: this failure says nothing about the server. Wait for the network; the attempt isn't used up.
            cause.retryable && reconnecting && !network.isOnline() -> scheduleReconnect(live, attempt, cause, message, netCode, trigger = "timer")
            cause.retryable && reconnecting && attempt < MAX_RECONNECT_ATTEMPTS -> scheduleReconnect(live, attempt + 1, cause, message, netCode, trigger = "timer")
            else -> {
                // Revivable by onNetworkAvailable: ran out of reconnects (dead path the system called "online"), or a
                // first connect that failed while offline.
                live.revivable = cause.retryable && (reconnecting || !network.isOnline())
                update(live) { withStage(it.copy(state = SessionState.FAILED, failure = cause, failureMessage = message, nextRetryAtMs = null, netCode = netCode, shellEnded = false, hop = hop), null, false) }
                endLeases(live)
            }
        }
    }

    /** [i] with `stage` = [st] and its serverInfo mirror (ServerInfoKeys.CONNECT_STAGE / ACCESS_OK) set or removed (RC3-10). */
    private fun withStage(i: SessionInfo, st: ConnectStage?, accessOk: Boolean): SessionInfo {
        var m = i.serverInfo - ServerInfoKeys.CONNECT_STAGE - ServerInfoKeys.ACCESS_OK
        if (st != null) {
            m = m + (ServerInfoKeys.CONNECT_STAGE to st.key)
            if (accessOk) m = m + (ServerInfoKeys.ACCESS_OK to "1")
        }
        return if (i.stage == st && m == i.serverInfo) i else i.copy(stage = st, serverInfo = m)
    }

    /**
     * [upAt] = the [elapsed] time [conn] came up (set with its listener, 1.2.34 NIT-1); null = unknown (never aged).
     * [ep] = [conn]'s epoch (1.2.34, d04 tracing: the drop / remote-close line and an ignored end of a replaced connection
     * say which connection ended, so one drop that shows two ends can be tied to one or two connections); 0 = unknown.
     */
    private fun onDropped(live: Live, gen: Int, cause: ConnectFailure?, conn: SshConnection? = null, upAt: Long? = null, ep: Int = 0) {
        // NIT-D3: the generation check and the clear happen under one lock, so an endShell (which bumps the generation under
        // the same lock) can't slip in between; the captured [gen] is what the reconnect timer checks, never a re-read.
        var replacedEnd = false
        var staleEnd = false
        synchronized(lock) {
            if (live.userClosed) return
            if (gen != live.generation.get()) {
                staleEnd = true
            } else if (conn != null && live.connection !== conn && live.connection != null) {
                // fix12: a drop of a connection this session no longer holds (it was replaced): not the session's drop.
                replacedEnd = true
            } else {
                live.connection = null
                live.transport = null
                if (cause == null) {
                    // Clean remote close (user typed `exit`, server shut the channel): no auto-reconnect.
                    live.info = live.info.copy(state = SessionState.DISCONNECTED, failure = null, failureMessage = null, netCode = null, shellEnded = false)
                }
            }
        }
        val epTag = if (ep > 0) " epoch=$ep" else ""
        if (staleEnd || replacedEnd) {
            // 1.2.34 (d04): these ends used to vanish without a line; now each names its connection's epoch (no other data),
            // so a drop that shows two ends can be tied to one connection (same epoch) or two.
            event(live, "end ignored (${if (staleEnd) "stale" else "replaced"})$epTag clean=${cause == null}")
            return
        }
        // fix12 (RC10-E01): why it dropped, from the dying connection itself (end trigger + its gap-9 diagnostics).
        val trigger = conn?.let { endTriggerOf(live, it) }
        val now = elapsed()
        val ageMs = upAt?.let { (now - it).coerceAtLeast(0) }
        val age = ageMs?.let { secs(it) } ?: "?"
        val diag = try { conn?.diagnostics } catch (_: Throwable) { null }
        // fix12 (RC10-E01, C04 09:10): close the dying connection for sure (idempotent; its own end normally closed the
        // transport already) so its shell and Files' sftp channels can't outlive it, whatever path reported the drop.
        if (conn != null) closeQuietly(conn)
        if (cause == null) {
            event(live, "remote close (clean) age=$age end=${trigger ?: "-"}$epTag")
            publish()
            endLeases(live)
            return
        }
        live.drops.incrementAndGet()
        live.lastDropTrigger = trigger ?: cause.netCode ?: cause.reason.name.lowercase(java.util.Locale.ROOT)
        val prevDropAt = live.lastDropElapsedMs // fix96: read before this drop replaces it (1.2.34: elapsed, not wall)
        live.lastDropElapsedMs = now
        live.lastDropAtMs = clock()
        // 0.4 (net04, drops04 F2/F3): the old colo for the back line; an RST through Cloudflare = the edge path moved.
        live.dropColo = live.edgeColo
        live.resetDrop = live.edgeColo != null && trigger == RESET_TRIGGER
        event(live, "drop reason=${cause.reason} net=${cause.netCode ?: "-"} end=${trigger ?: "-"} age=$age online=${network.isOnline()} " +
            (if (ep > 0) "epoch=$ep " else "") + "diag=[${diag ?: "-"}] msg=\"${scrubForLog(cause.message, secretsOf(live))}\"")
        recordDrop(live, conn, ageMs, trigger, cause, diag)
        // scheduleReconnect checks the network first: a drop noticed while offline waits instead of using attempts.
        if (cause.reason.retryable) {
            scheduleReconnect(live, 1, cause.reason, cause.message ?: cause.reason.name, cause.netCode, gen, trigger = "drop",
                delayMs = dropDelayMs(now, upAt, prevDropAt))
            notifyLeases(live) { l, sid -> l.onConnectionLost(sid) }
        } else {
            live.revivable = false
            update(live) { it.copy(state = SessionState.FAILED, failure = cause.reason, failureMessage = cause.message, netCode = cause.netCode, shellEnded = false) }
            endLeases(live)
        }
    }

    /** 0.3 (conn03): [NetworkMonitor.describe], never throwing. */
    private fun describeNetwork(): String? = try { network.describe() } catch (_: Throwable) { null }

    /**
     * 0.3 (conn03, RC12-X03 / RC11-R03): one [DropRecord] for this drop into [dropLog] and the event log (`drop_record …`):
     * which layer ended the connection, its end trigger + scrubbed details, the network it was made on vs the one now,
     * the server's silence and the connection's counters. Never throws (diagnostics only).
     */
    private fun recordDrop(live: Live, conn: SshConnection?, ageMs: Long?, trigger: String?, cause: ConnectFailure, diag: String?) {
        try {
            val secrets = secretsOf(live)
            val detail = try { conn?.endDetail } catch (_: Throwable) { null }
            val r = DropRecord(
                atMs = clock(), sessionId = live.info.id, hostId = live.info.host.id,
                ageMs = ageMs ?: -1,
                layer = DropLog.layerOf(trigger), trigger = trigger ?: "-", reason = cause.reason.name, netCode = cause.netCode,
                message = scrubForLog(cause.message, secrets), detail = detail?.let { scrubForLog(it, secrets, 200) }?.ifEmpty { null },
                inboundAgeMs = try { conn?.inboundAgeMs ?: -1 } catch (_: Throwable) { -1 },
                netAtConnect = live.netAtConnect, netAtDrop = describeNetwork(), online = network.isOnline(), diag = diag,
                app = try { dropContext() } catch (_: Throwable) { null },
            )
            dropLog.add(r)
            live.dropAwaitingBack = true
            try { eventLog("drop_record " + r.line()) } catch (_: Throwable) {}
        } catch (_: Throwable) {}
    }

    /** 0.3 (conn03): the drop records of [hostId]'s sessions, newest first (Host info sheet). */
    fun dropsForHost(hostId: String): List<DropRecord> = dropLog.forHost(hostId)

    /** [gen] = the generation the caller checked (NIT-D3); the timer fires only while it is still current. */
    private fun scheduleReconnect(live: Live, attempt: Int, cause: FailureCause, message: String, netCode: String? = null,
                                  gen: Int = live.generation.get(), trigger: String = "timer", delayMs: Long = backoffMs(attempt)) {
        val delay = delayMs // fix96: onDropped passes dropDelayMs for attempt 1; every other caller keeps the ladder
        if (gen != live.generation.get()) return
        val offline = !network.isOnline()
        if (offline) live.waitingForNetwork = true
        val waiting = live.waitingForNetwork
        // 0.3 (conn03, item 5): the new state is SET first (the timer below checks it) but PUBLISHED only once the reconnect
        // is scheduled, so a listener that reacts to RECONNECTING (Retry now, a resume probe) never finds an old timer
        // still armed / no timer yet behind the countdown it shows.
        synchronized(lock) {
            live.info = withStage(live.info.copy(state = SessionState.RECONNECTING, failure = cause, failureMessage = message, netCode = netCode,
                attempt = attempt, nextRetryAtMs = if (waiting) null else clock() + delay), null, false)
        }
        live.retryTimer?.cancel()
        if (offline) {
            armOfflineRecheck(live, attempt, gen)
            publish()
            return
        }
        if (waiting) { publish(); return } // onNetworkLost said so: onNetworkAvailable restarts it
        live.retryTimer = scheduler.schedule(delay, Runnable {
            if (!live.userClosed && gen == live.generation.get() && live.info.state == SessionState.RECONNECTING) {
                if (!network.isOnline()) { // went offline during the backoff: wait instead of burning the attempt
                    live.waitingForNetwork = true
                    update(live) { it.copy(nextRetryAtMs = null) }
                    armOfflineRecheck(live, attempt, gen)
                } else {
                    startAttempt(live, attempt, onlyIfIdle = true, trigger = trigger)
                }
            }
        })
        publish()
    }

    /**
     * Offline wait without depending on the network callback alone (it may be missing: registerNetworkCallback can fail):
     * every [OFFLINE_RECHECK_MS] ask [network] again; online → start [attempt] (still the same number). Consumes nothing.
     */
    private fun armOfflineRecheck(live: Live, attempt: Int, gen: Int) {
        live.retryTimer = scheduler.schedule(OFFLINE_RECHECK_MS, Runnable {
            if (live.userClosed || gen != live.generation.get() || live.info.state != SessionState.RECONNECTING) return@Runnable
            if (network.isOnline()) {
                live.waitingForNetwork = false
                startAttempt(live, live.info.attempt, onlyIfIdle = true, trigger = "timer offline_recheck")
            } else {
                armOfflineRecheck(live, attempt, gen)
            }
        })
    }

    private fun shutdown(live: Live) {
        event(live, "closed by the app (state=${live.info.state})")
        live.userClosed = true
        live.generation.incrementAndGet()
        live.retryTimer?.cancel()
        cancelPrompts(live)
        val c = synchronized(lock) { val c = live.connection; live.connection = null; live.transport = null; c }
        endLeases(live)
        if (c != null) closeQuietly(c)
    }

    private fun update(live: Live, change: (SessionInfo) -> SessionInfo) {
        synchronized(lock) { live.info = change(live.info) }
        publish()
    }

    private fun publish() {
        val snap = sessions()
        notifier.post(Runnable { for (l in listeners) l.onSessionsChanged(snap) })
    }

    /**
     * Shows [p] and waits for the answer on the worker thread. false = cancelled / timed out / session closed / the
     * attempt [gen] was superseded by a newer one (its prompt is cancelled so the UI closes it, SHOULD-03).
     */
    private fun ask(live: Live, gen: Int, p: Prompt, cb: Callbacks? = null): Boolean {
        if (live.userClosed || gen != live.generation.get()) { p.cancel(); return false }
        if (cb?.abandoned == true) { p.cancel(); return false } // RC3-10: the connection is already gone — no sheet
        p.generation = gen
        pendingPrompts.add(p)
        // A newer attempt may have started between the check and the add (its sweep missed this prompt): check again.
        if (gen != live.generation.get()) { p.cancel(); pendingPrompts.remove(p); return false }
        // RC3-10: a password / answers prompt = waiting for the user (the stage line says so; restored when answered).
        val credentials = p is Prompt.Password || p is Prompt.KeyboardInteractive
        cb?.open?.add(p)
        // abandonPrompts sets the flag BEFORE it sweeps [Callbacks.open]: added after the sweep → the flag is seen here.
        if (cb?.abandoned == true) { p.cancel(); cb.open.remove(p); pendingPrompts.remove(p); return false }
        if (cb != null && credentials) cb.stageAt(cb.hop, ConnectStage.CREDENTIALS, cb.accessOk)
        promptHandler?.let { h -> notifier.post(Runnable { if (!p.isDone) h.onPrompt(p) }) }
        val ok = p.await(promptTimeoutMs)
        if (!p.isDone) { p.cancel(); cb?.promptTimedOut = true } // nobody answered in promptTimeoutMs
        cb?.open?.remove(p)
        pendingPrompts.remove(p)
        // Published so the UI drops a sheet whose prompt ended without it (timeout, abandoned, superseded).
        // 0.4 (net04): the stage stays on the hop that asked (Callbacks.hop), never back on the target.
        if (cb != null && credentials) cb.stageAt(cb.hop, if (ok) ConnectStage.AUTH else cb.lastStage ?: ConnectStage.AUTH, cb.accessOk)
        else publish()
        return ok && !live.userClosed && gen == live.generation.get()
    }

    /**
     * RC3-09 (fix4-flow): checks that saved host [hostId] lets key [keyId] sign in — before the UI switches the host to
     * it and erases its saved password. A separate connection over the host's own route (same transport + Access
     * credential as a normal connect), public-key auth only: the password is never sent, nothing is asked (a host key
     * that isn't trusted yet, an expired browser sign-in → FAILED), no shell, closed at once, KEY_PROBE_TIMEOUT_MS
     * overall. Changes nothing itself. [done] runs once on the notifier (main) thread; after [Cancellable.cancel] never.
     */
    fun probeKeyLogin(hostId: String, keyId: String, timeoutMs: Long = KEY_PROBE_TIMEOUT_MS, done: (KeyProbeResult) -> Unit): Cancellable {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val reported = java.util.concurrent.atomic.AtomicBoolean(false)
        fun report(r: KeyProbeResult) {
            if (!cancelled.get() && reported.compareAndSet(false, true)) notifier.post(Runnable { if (!cancelled.get()) done(r) })
        }
        worker.execute {
            val host = hosts.get(hostId)
            if (host == null) { report(KeyProbeResult(KeyProbe.FAILED, FailureCause.UNKNOWN, "The host was deleted")); return@execute }
            if (keys.get(keyId) == null) { report(KeyProbeResult(KeyProbe.FAILED, FailureCause.KEY_UNUSABLE, "The key was deleted")); return@execute }
            val probe = host.copy(auth = HostAuth.Key(keyId))
            val t0 = System.nanoTime()
            val late = { (System.nanoTime() - t0) / 1_000_000L > timeoutMs }
            val cancel = CancelCheck { cancelled.get() || late() }
            val req = ConnectRequest(probe, KnownHost.idFor(probe), keepAliveSec = 0,
                connectTimeoutMs = minOf(15_000L, timeoutMs).toInt(), keyOnly = true, hopLookup = { id -> hosts.get(id) })
            val pc = ProbeCallbacks(probe)
            try {
                val c = connector().connect(req, pc, cancel)
                try { c.close() } catch (_: Exception) { }
                report(KeyProbeResult(KeyProbe.ACCEPTED))
            } catch (e: ConnectFailure) {
                report(when {
                    late() && !cancelled.get() -> KeyProbeResult(KeyProbe.FAILED, FailureCause.TIMEOUT, "The key check took too long", "timeout")
                    // F4-NIT-1 / F4-NIT-2 (fix4-rf): the check stopped because it never asks — not because the user declined
                    // a host key or cancelled a sign-in. Own netCodes, so the dialog says what to do (connect once first).
                    pc.untrustedHostKey -> KeyProbeResult(KeyProbe.FAILED, FailureCause.HOST_KEY_REJECTED,
                        "The host key of ${probe.displayName} isn't trusted yet; a key check never asks to trust it",
                        KeyProbeResult.NET_UNTRUSTED_HOST)
                    pc.needsSignIn -> KeyProbeResult(KeyProbe.FAILED, FailureCause.ACCESS_SIGN_IN_CANCELLED,
                        "No current Cloudflare Access sign-in is saved for ${probe.displayName}; a key check never opens the sign-in",
                        KeyProbeResult.NET_NEEDS_SIGN_IN)
                    // 0.4 (net04): a jump host refusing ITS sign-in says nothing about the key being checked on the target.
                    e.hop != null -> KeyProbeResult(KeyProbe.FAILED, e.reason, e.message, e.netCode)
                    e.reason == FailureCause.AUTH_FAILED || e.reason == FailureCause.AUTH_NO_METHOD ->
                        KeyProbeResult(KeyProbe.REJECTED, e.reason, e.message, e.netCode)
                    else -> KeyProbeResult(KeyProbe.FAILED, e.reason, e.message, e.netCode)
                })
            } catch (e: Throwable) {
                report(KeyProbeResult(KeyProbe.FAILED, FailureCause.UNKNOWN, e.javaClass.simpleName))
            }
        }
        return Cancellable { cancelled.set(true) }
    }

    /**
     * The key check's answers: nothing is ever asked (RC3-09). It records WHY it had to stop (F4-NIT-1 / F4-NIT-2), so
     * probeKeyLogin can tell "not trusted yet" / "not signed in" from a real refusal.
     */
    private inner class ProbeCallbacks(
        val host: Host,
        /** 0.4 (net04): where [host]'s key is trusted (a jump hop's own id); the probe's flags land on [parent] for a hop. */
        val knownHostId: String = KnownHost.idFor(host),
        val parent: ProbeCallbacks? = null,
    ) : ConnectCallbacks {
        /** The server showed a host key Consolu hasn't trusted yet (the check answered REJECT without asking). */
        @Volatile var untrustedHostKey = false

        /** Browser sign-in route with no current saved sign-in (none, expired, unreadable, or Access refused it). */
        @Volatile var needsSignIn = false

        private val flags: ProbeCallbacks get() = parent ?: this

        override fun verifyHostKey(keyType: String, publicKeyBlob: ByteArray): HostKeyVerdict =
            when (knownHosts.check(knownHostId, keyType, publicKeyBlob)) {
                is HostKeyCheck.Match -> HostKeyVerdict.ACCEPT
                is HostKeyCheck.Changed -> HostKeyVerdict.MISMATCH
                is HostKeyCheck.New -> { flags.untrustedHostKey = true; HostKeyVerdict.REJECT } // only trusted servers; no TOFU sheet here
            }

        override fun <R> withPrivateKey(keyId: String, use: (ByteArray) -> R): R = usePrivateKey(keyId, use)

        /** Never asks. 0.4 (net04): a jump hop of the checked host signs in with its SAVED password (never the target's). */
        override fun password(prompt: String, retry: Boolean): CharArray? {
            if (parent == null || retry) return null
            val saved = (host.auth as? HostAuth.Password)?.secretRef ?: return null
            return try { if (vault.contains(saved)) vault.useChars(saved) { it.copyOf() } else null } catch (_: Exception) { null }
        }

        override fun keyboardInteractive(name: String, instruction: String, prompts: List<KiPrompt>): List<CharArray>? = null

        /** 0.4 (net04, P-5): the checked host's jump hosts — their own keys, saved auth and Access tokens; nothing asked. */
        override fun forHop(hop: HopInfo): ConnectCallbacks? = if (parent != null) null else ProbeCallbacks(hop.host, hop.knownHostId, this)

        override fun accessCredential(accessHostname: String, rejected: Boolean): AccessSecret? {
            val route = host.route as? Route.CloudflareAccess ?: return null
            if (rejected) {
                if (route.auth is AccessAuth.BrowserSignIn) flags.needsSignIn = true // the saved sign-in was refused (expired at Access)
                return null
            }
            return when (val a = route.auth) {
                is AccessAuth.ServiceToken -> {
                    val ident = cf.get(a.tokenRef) ?: throw ConnectFailure(FailureCause.ACCESS_DENIED, "The service token for this host was deleted")
                    cf.useSecret(ident) { bytes -> parseServiceToken(bytes) }
                }
                is AccessAuth.BrowserSignIn -> {
                    val ident = cf.browserFor(accessHostname)?.takeIf { !it.isExpired(clock()) }
                    val secret = ident?.let { i -> try { cf.useSecret(i) { b -> AccessSecret.AppToken(Vault.chars(b)) } } catch (_: Exception) { null } }
                    if (secret == null) flags.needsSignIn = true
                    secret
                }
            }
        }
    }

    private fun <R> usePrivateKey(keyId: String, use: (ByteArray) -> R): R {
        val entry = keys.get(keyId) ?: throw ConnectFailure(FailureCause.KEY_UNUSABLE, "The key for this host was deleted")
        return try {
            vault.use(entry.vaultRef, use)
        } catch (e: com.lulabs.consolu.data.VaultUnreadableException) {
            throw ConnectFailure(FailureCause.KEY_UNUSABLE, "The key \"${entry.name}\" can't be unlocked on this device", e)
        } catch (e: NoSuchElementException) {
            throw ConnectFailure(FailureCause.KEY_UNUSABLE, "The key \"${entry.name}\" is missing from the Vault", e)
        }
    }

    private inner class Callbacks(val live: Live, val gen: Int) : ConnectCallbacks {
        /** Prompts of this attempt waiting for the user right now ([abandonPrompts] cancels them). */
        val open = CopyOnWriteArrayList<Prompt>()
        /** The engine said the connection died under an open prompt (its own failure, AUTH_TIMED_OUT, is thrown). */
        @Volatile var abandoned = false
        /** A prompt of this attempt went unanswered for the whole prompt timeout. */
        @Volatile var promptTimedOut = false
        @Volatile var accessOk = false
        @Volatile var lastStage: ConnectStage? = null

        /** 0.4 (net04, P-5): the jump host the attempt is on now (null = the target / no chain); see SessionInfo.hop. */
        @Volatile var hop: HopInfo? = null

        /** The target's own steps (and the registry's SHELL stage): the attempt has left the hops behind. */
        override fun onStage(stage: ConnectStage, accessOk: Boolean) = stageAt(null, stage, accessOk)

        /** [stage] of jump host [hop] (null = the target). Published when the stage, the hop or the Access mark changed. */
        fun stageAt(hop: HopInfo?, stage: ConnectStage, accessOk: Boolean) {
            if (accessOk) this.accessOk = true
            if (stage != ConnectStage.CREDENTIALS) lastStage = stage
            this.hop = hop
            if (live.userClosed || gen != live.generation.get()) return
            if (live.info.state != SessionState.CONNECTING && live.info.state != SessionState.RECONNECTING) return
            val cur = live.info
            if (cur.stage == stage && cur.hop == hop && (!this.accessOk || cur.serverInfo[ServerInfoKeys.ACCESS_OK] == "1")) return // nothing new
            update(live) { withStage(it, stage, this.accessOk).let { s -> if (s.hop == hop) s else s.copy(hop = hop) } }
        }

        /** 0.4 (net04, P-5): jump host [hop]'s own answers (its key id, its saved auth, prompts naming it). */
        override fun forHop(hop: HopInfo): ConnectCallbacks = HopCallbacks(this, hop)

        override fun abandonPrompts() {
            abandoned = true
            for (p in open) p.cancel()
        }

        override fun verifyHostKey(keyType: String, publicKeyBlob: ByteArray): HostKeyVerdict {
            val host = live.info.host
            return checkHostKey(host, KnownHost.idFor(host), null, keyType, publicKeyBlob)
        }

        /**
         * The host-key check of the target ([hop] null) or of a jump host: [id] = where [host]'s key is trusted. A new key
         * asks (the sheet names the hop); a different one is HOST_KEY_CHANGED for the whole session (the presented key and
         * [id] go into serverInfo, so the changed-key screen compares and replaces it under the right id).
         */
        fun checkHostKey(host: Host, id: String, hop: HopInfo?, keyType: String, publicKeyBlob: ByteArray): HostKeyVerdict {
            return when (knownHosts.check(id, keyType, publicKeyBlob)) {
                is HostKeyCheck.Match -> { knownHosts.touch(id); HostKeyVerdict.ACCEPT }
                is HostKeyCheck.Changed -> {
                    live.hostKeyVerdict = FailureCause.HOST_KEY_CHANGED
                    update(live) {
                        it.copy(serverInfo = it.serverInfo + mapOf(
                            ServerInfoKeys.PRESENTED_FINGERPRINT to KnownHostsStore.fingerprintOf(publicKeyBlob),
                            ServerInfoKeys.PRESENTED_TYPE to keyType,
                            ServerInfoKeys.PRESENTED_KNOWN_HOST_ID to id))
                    }
                    HostKeyVerdict.MISMATCH
                }
                is HostKeyCheck.New -> {
                    val p = Prompt.HostKey(live.info, id, keyType, KnownHostsStore.fingerprintOf(publicKeyBlob))
                    p.hop = hop
                    if (ask(live, gen, p, this) && p.accepted) {
                        knownHosts.trust(id, keyType, publicKeyBlob, host.displayName)
                        HostKeyVerdict.ACCEPT
                    } else {
                        // Only the user's own "Cancel" names the failure; a dead connection / timeout keeps its own.
                        if (!abandoned && !promptTimedOut) live.hostKeyVerdict = FailureCause.HOST_KEY_REJECTED
                        HostKeyVerdict.REJECT
                    }
                }
            }
        }

        override fun <R> withPrivateKey(keyId: String, use: (ByteArray) -> R): R = usePrivateKey(keyId, use)

        override fun password(prompt: String, retry: Boolean): CharArray? = passwordFor(live.info.host, null, prompt, retry)

        /**
         * [host]'s saved password first (no UI), else the sheet. "Remember" saves it on [host] — the session's host, or for
         * jump host [hop] the hop's own saved host (re-read from the store; the session's host is untouched).
         */
        fun passwordFor(host: Host, hop: HopInfo?, prompt: String, retry: Boolean): CharArray? {
            val saved = (host.auth as? HostAuth.Password)?.secretRef
            if (!retry && saved != null && vault.contains(saved)) {
                try {
                    return vault.useChars(saved) { it.copyOf() }
                } catch (_: Exception) { /* fall through to asking */ }
            }
            val p = Prompt.Password(live.info, prompt, retry)
            p.hop = hop
            if (!ask(live, gen, p, this)) return null
            val answer = p.answer ?: return null
            if (p.save) {
                // 1.0 fix43 (review-sec-vc41 SEC41-1): a host deleted meanwhile (its Undo window still holds it) is not saved
                // back — that re-added it without Undo, and Undo's own write-back then lost the new vault entry. The answer is
                // still used for this attempt.
                if (HostGoneGuard.isHeld(host.id) && hosts.get(host.id) == null) return answer
                // 1.0 fix44 (review-sec-vc42 SEC42-1): nor after the window — a host that is in neither the store nor a
                // quick connect's own (a jump host deleted while its prompt was open, Undo window over) is never written
                // back: no vault entry, no hosts.save. The answer is still used for this attempt.
                if (!HostGoneGuard.maySaveBack(host.id, saved = hosts.get(host.id) != null)) return answer
                // 1.0 fix46 (review-sec-vc43 SEC43-1): the store's entry, read once. Re-pointed while the sheet was open (its
                // address, port, user or route edited and saved — PasswordSaveBack.moved) → the answer is saved nowhere: no
                // vault entry, no hosts.save, so the edit stays and a jump hop's new server never gets the old one's password.
                // It is still used for this attempt; the next connect asks again.
                // fix46b (A6 tightening): nor when the host was switched to a key meanwhile (PasswordSaveBack.switchedToKey): the
                // user's later choice stays, no vault entry is made, and the answer is still used once.
                val current = hosts.get(host.id)
                if (PasswordSaveBack.moved(answeredFor = host, stored = current) ||
                    PasswordSaveBack.switchedToKey(answeredFor = host, stored = current)) return answer
                try {
                    val ref = vault.putChars(VaultKind.PASSWORD, answer, label = host.displayName)
                    // fix46 (SEC43-1): the secret replaced is the one the STORED entry held (the editor may have set a new
                    // one meanwhile; the snapshot's is then gone already) — no orphaned vault entry.
                    val old: String?
                    if (hop == null) {
                        // fix46 (SEC43-1): the stored entry + the new sign-in, so the user's other edits (name, forwards, tmux,
                        // keep-alive…) stay; a quick connect's own host (never stored; maySaveBack) from its snapshot as before.
                        // The session keeps its own snapshot (label refreshes included) with the new sign-in only.
                        val base = current ?: host
                        old = (base.auth as? HostAuth.Password)?.secretRef
                        hosts.save(base.copy(auth = HostAuth.Password(ref)))
                        synchronized(lock) { live.info = live.info.copy(host = live.info.host.copy(auth = HostAuth.Password(ref))) }
                    } else {
                        // fix44 (SEC42-1): the hop's own stored entry only — never its session snapshot (`?: host` re-added
                        // a deleted jump host); gone between the check above and here → the new entry is dropped again.
                        val stored = hosts.get(host.id)
                        if (stored == null) { vault.delete(ref); return answer }
                        old = (stored.auth as? HostAuth.Password)?.secretRef
                        hosts.save(stored.copy(auth = HostAuth.Password(ref)))
                    }
                    if (old != null && old != ref) vault.delete(old)
                } catch (_: Exception) { /* saving is best effort; the connect goes on */ }
            }
            return answer
        }

        override fun keyboardInteractive(name: String, instruction: String, prompts: List<KiPrompt>): List<CharArray>? =
            answersFor(null, name, instruction, prompts)

        fun answersFor(hop: HopInfo?, name: String, instruction: String, prompts: List<KiPrompt>): List<CharArray>? {
            if (prompts.isEmpty()) return emptyList()
            val p = Prompt.KeyboardInteractive(live.info, name, instruction, prompts)
            p.hop = hop
            return if (ask(live, gen, p, this)) p.answers else null
        }

        override fun accessCredential(accessHostname: String, rejected: Boolean): AccessSecret? =
            accessFor(live.info.host.route as? Route.CloudflareAccess, null, accessHostname, rejected)

        /** The Access credential of [route] (the session's host's, or jump host [hop]'s: hop 1 on an Access route). */
        fun accessFor(route: Route.CloudflareAccess?, hop: HopInfo?, accessHostname: String, rejected: Boolean): AccessSecret? {
            if (route == null) return null
            when (val a = route.auth) {
                is AccessAuth.ServiceToken -> {
                    if (rejected) return null // a refused service token won't get better by asking: ACCESS_DENIED
                    val ident = cf.get(a.tokenRef) ?: throw ConnectFailure(FailureCause.ACCESS_DENIED, "The service token for this host was deleted")
                    return cf.useSecret(ident) { bytes -> parseServiceToken(bytes) }
                }
                is AccessAuth.BrowserSignIn -> {
                    var ident: CfIdentity? = cf.browserFor(accessHostname)
                    if (ident != null && (rejected || ident.isExpired(clock()))) {
                        cf.delete(ident.id)
                        ident = null
                    }
                    if (ident != null) {
                        return try {
                            cf.useSecret(ident) { b -> AccessSecret.AppToken(Vault.chars(b)) }
                        } catch (_: Exception) {
                            cf.delete(ident.id); signIn(accessHostname, rejected, hop)
                        }
                    }
                    return signIn(accessHostname, rejected, hop)
                }
            }
        }

        private fun signIn(accessHostname: String, expired: Boolean, hop: HopInfo?): AccessSecret? {
            val p = Prompt.AccessSignIn(live.info, accessHostname, expired)
            p.hop = hop
            if (!ask(live, gen, p, this)) return null
            val jwt = p.jwt ?: return null
            val claims = JwtClaims.read(String(jwt))
            try {
                cf.saveBrowserToken(accessHostname, Vault.utf8(jwt), claims?.email, claims?.expiresAtMs)
            } catch (_: Exception) { /* not saved: next connect asks again */ }
            return AccessSecret.AppToken(jwt)
        }
    }

    /**
     * 0.4 (net04, POWER_CONTRACT P-5): the answers for one jump host of a [Callbacks] attempt. Same prompts, the same
     * open-prompt list and the same attempt generation as the target ([main]), but [hop]'s known-host id, ITS saved
     * password (saved back to the hop host), its Access credential (hop 1), and every prompt names the hop. No nesting.
     */
    private inner class HopCallbacks(val main: Callbacks, val hop: HopInfo) : ConnectCallbacks {
        override fun onStage(stage: ConnectStage, accessOk: Boolean) = main.stageAt(hop, stage, accessOk)
        override fun abandonPrompts() = main.abandonPrompts()
        override fun forHop(hop: HopInfo): ConnectCallbacks? = null

        override fun verifyHostKey(keyType: String, publicKeyBlob: ByteArray): HostKeyVerdict {
            main.hop = hop
            return main.checkHostKey(hop.host, hop.knownHostId, hop, keyType, publicKeyBlob)
        }

        override fun <R> withPrivateKey(keyId: String, use: (ByteArray) -> R): R = usePrivateKey(keyId, use)

        override fun password(prompt: String, retry: Boolean): CharArray? {
            main.hop = hop
            return main.passwordFor(hop.host, hop, prompt, retry)
        }

        override fun keyboardInteractive(name: String, instruction: String, prompts: List<KiPrompt>): List<CharArray>? {
            main.hop = hop
            return main.answersFor(hop, name, instruction, prompts)
        }

        override fun accessCredential(accessHostname: String, rejected: Boolean): AccessSecret? {
            main.hop = hop
            return main.accessFor(hop.host.route as? Route.CloudflareAccess, hop, accessHostname, rejected)
        }
    }
}

/**
 * A saved service token (Vault JSON `{"client_id","client_secret"}`) → [AccessSecret.ServiceToken]; the caller wipes it.
 * Used by Callbacks.accessCredential and by RouteTestRunner (ui-wire REQUEST 1; was private in Callbacks, moved unchanged).
 */
internal fun parseServiceToken(bytes: ByteArray): AccessSecret.ServiceToken {
    val o = JsonObj(Json.parseObject(String(bytes, Charsets.UTF_8)))
    return AccessSecret.ServiceToken(o.str("client_id").toCharArray(), o.str("client_secret").toCharArray())
}

/** A terminal size in cells + pixels (thread-safe; BUG-03). */
internal class PtySize(private var cols: Int = 80, private var rows: Int = 24, private var widthPx: Int = 0, private var heightPx: Int = 0) {
    @Synchronized fun set(c: Int, r: Int, w: Int, h: Int) {
        if (c < 1 || r < 1) return
        cols = c; rows = r; widthPx = maxOf(0, w); heightPx = maxOf(0, h)
    }

    /** cols, rows, widthPx, heightPx */
    @Synchronized fun snapshot(): IntArray = intArrayOf(cols, rows, widthPx, heightPx)

    @Synchronized fun copy(): PtySize = PtySize(cols, rows, widthPx, heightPx)
}

/**
 * The registry's wrapper around one shell transport (lane polish):
 *  - BUG-03: records every size the terminal asks for ([onResize]) so the next pty-req — after a reconnect — opens at
 *    the current size instead of 80x24;
 *  - BUG-06: [observe] owns the transport's closed-listener slot and fans the end out to the registry AND to the
 *    terminal's own listener (set later, when a screen shows the session; a pending end is delivered then).
 */
internal class RegistryTransport(
    private val inner: TerminalTransport,
    private val onResize: (Int, Int, Int, Int) -> Unit,
) : TerminalTransport {
    private val lock = Any()
    private var downstream: TerminalTransport.ClosedListener? = null
    private var exit: TerminalExit? = null
    private var delivered = false
    @Volatile private var onEnd: ((TerminalExit) -> Unit)? = null
    private val endFired = AtomicBoolean(false)

    /**
     * Starts watching for the shell's end; [end] runs once, on an internal thread — or at once, on the caller's thread,
     * if the shell already ended (NIT-D4: a screen that installed this transport first got the one delivery
     * ShellChannelTransport makes, so re-arming the inner listener alone would never fire).
     */
    fun observe(end: (TerminalExit) -> Unit) {
        onEnd = end
        val already = synchronized(lock) { exit }
        if (already != null) fireEnd(already)
        else inner.setClosedListener(TerminalTransport.ClosedListener { e -> ended(e) })
    }

    private fun fireEnd(e: TerminalExit) {
        val l = onEnd ?: return
        if (!endFired.compareAndSet(false, true)) return
        try { l(e) } catch (_: Throwable) {}
    }

    private fun ended(e: TerminalExit) {
        val l: TerminalTransport.ClosedListener?
        synchronized(lock) {
            if (exit != null) return
            exit = e
            l = downstream
            if (l != null) delivered = true
        }
        fireEnd(e)
        l?.onTransportClosed(e)
    }

    override fun getInput(): InputStream = inner.input
    override fun getOutput(): OutputStream = inner.output

    override fun resize(columns: Int, rows: Int, widthPixels: Int, heightPixels: Int) {
        try { onResize(columns, rows, widthPixels, heightPixels) } catch (_: Throwable) {}
        inner.resize(columns, rows, widthPixels, heightPixels)
    }

    override fun close() = inner.close()

    override fun setClosedListener(listener: TerminalTransport.ClosedListener?) {
        val e: TerminalExit?
        synchronized(lock) {
            downstream = listener
            e = if (listener != null && !delivered) exit else null
            if (e != null) delivered = true
        }
        if (e != null) listener!!.onTransportClosed(e)
        if (onEnd == null) inner.setClosedListener(TerminalTransport.ClosedListener { x -> ended(x) })
    }
}

/**
 * 0.2 (D6): a raw channel opened through the registry holds its session's connection ([hold], an internal lease) until
 * it ends — closed by its user, by the server, or with the connection. Everything else is the engine's channel.
 */
internal class LeasedRawChannel(private val inner: RawChannel, private val hold: SessionLease) : RawChannel by inner {
    private val listener = AtomicReference<((RawChannelEnd) -> Unit)?>(null)
    @Volatile private var end: RawChannelEnd? = null

    init {
        inner.setOnClosed { e ->
            end = e
            hold.release()
            listener.getAndSet(null)?.let { l -> try { l(e) } catch (_: Throwable) {} }
        }
    }

    override fun setOnClosed(listener: ((RawChannelEnd) -> Unit)?) {
        this.listener.set(listener)
        val e = end
        if (e != null && listener != null && this.listener.compareAndSet(listener, null)) listener(e)
    }

    override fun close() = inner.close()

    override fun toString() = inner.toString()
}

// ---------------------------------------------------------------------------------------------------- 0.3 drop records
// (in this file so tools/core_test.sh, core_it.sh and fix12_race_proof.sh, which list SessionRegistry.kt by name, need no change)

/**
 * 0.3 (lane conn03, RC12-X03 / RC11-R03): one dropped SSH connection, for QA and the Host info sheet. Every text field is
 * already scrubbed by [SessionRegistry.scrubForLog] (no host, user, address, path, token) when the record is made; the
 * network fields are Android's network handle + transport names (never an SSID or an address). No terminal content.
 */
data class DropRecord(
    /** Wall clock (epoch ms) of the drop. */
    val atMs: Long,
    val sessionId: String,
    /** The saved host's internal id (filters the Host info sheet; never written to logcat). */
    val hostId: String,
    /** How long the dying connection had been up, ms (-1 = unknown). */
    val ageMs: Long,
    /** Which layer ended it: [DropLog.layerOf]. */
    val layer: String,
    /** The connection's end trigger (SshSession.endTrigger), e.g. `read_error:SocketException(Connection_reset)`. */
    val trigger: String,
    /** FailureCause name of the drop. */
    val reason: String,
    val netCode: String?,
    /** The drop's message (scrubbed, one line). */
    val message: String,
    /** WebSocket close reason / SSH disconnect text / read error (scrubbed; SshConnection.endDetail), null = none. */
    val detail: String?,
    /** ms since the server last sent a byte, at the drop (-1 = unknown). */
    val inboundAgeMs: Long,
    /** "<network handle>/<transports>" when this connection came up, e.g. `432/wifi`; null = unknown. */
    val netAtConnect: String?,
    /** The same at the drop; `none` = no default network. */
    val netAtDrop: String?,
    val online: Boolean,
    /** The connection's counters at the drop (SshSession.diagnostics: keepalives, inbound gaps, WebSocket pings). */
    val diag: String?,
    /**
     * The app's state at the drop (Android: `fgs=fg|off|none visible=… screen=on|off bg_hold=…`): was the foreground service
     * really foreground, was Consolu on screen (RC11-X02 HyperOS background freeze). null = unknown (JVM tests).
     */
    val app: String? = null,
    /** ms from the drop until the session was CONNECTED again (-1 = not (yet) back). */
    val reconnectMs: Long = -1,
) {
    /** True when the default network at the drop differs from the one the connection was made on. */
    val networkChanged: Boolean get() = netAtConnect != null && netAtDrop != null && netAtConnect != netAtDrop

    /** One line for logcat ConsoluConn and the Host info sheet (no host id). [tz] for the time stamp. */
    fun line(tz: TimeZone = TimeZone.getDefault()): String {
        val sb = StringBuilder()
        sb.append(DropLog.stamp(atMs, tz)).append(' ').append(sessionId)
        sb.append(" age=").append(if (ageMs < 0) "?" else SessionRegistry.secs(ageMs))
        sb.append(" layer=").append(layer)
        sb.append(" end=").append(trigger)
        sb.append(" reason=").append(reason)
        sb.append(" net=").append(netCode ?: "-")
        sb.append(" in=").append(if (inboundAgeMs < 0) "?" else SessionRegistry.secs(inboundAgeMs))
        sb.append(" network=").append(netAtConnect ?: "?").append(if (networkChanged) ">" + netAtDrop else "")
        sb.append(" online=").append(online)
        sb.append(" back=").append(if (reconnectMs < 0) "-" else SessionRegistry.secs(reconnectMs))
        if (!diag.isNullOrEmpty()) sb.append(" diag=[").append(diag).append(']')
        if (!app.isNullOrEmpty()) sb.append(" app=[").append(app).append(']')
        if (!detail.isNullOrEmpty()) sb.append(" detail=[").append(detail).append(']')
        if (message.isNotEmpty()) sb.append(" msg=\"").append(message).append('"')
        return sb.toString()
    }
}

/**
 * 0.3 (lane conn03): the newest [capacity] drop records of all sessions, newest last, kept across app restarts through
 * [store] (an app-private file on Android; none in JVM tests). Thread-safe; [store] is written on the caller's thread
 * (a few KB, on a drop or a reconnect only).
 */
class DropLog(private val capacity: Int = CAPACITY, private val store: Store? = null) {
    /** Persistence seam: [load] the saved lines (oldest first), [save] all lines. Failures are ignored (QA aid only). */
    interface Store {
        fun load(): List<String>
        fun save(lines: List<String>)
    }

    private val ring = ArrayDeque<DropRecord>()
    private var loaded = false

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val lines = try { store?.load() } catch (_: Exception) { null } ?: return
        for (l in lines) decode(l)?.let { ring.addLast(it) }
        while (ring.size > capacity) ring.removeFirst()
    }

    private fun persist() {
        val s = store ?: return
        val lines = ring.map { encode(it) }
        try { s.save(lines) } catch (_: Exception) {}
    }

    /** Adds [r] (the oldest record goes once there are more than [capacity]). */
    fun add(r: DropRecord) = synchronized(this) {
        ensureLoaded()
        ring.addLast(r)
        while (ring.size > capacity) ring.removeFirst()
        persist()
    }

    /**
     * The session [sessionId] is CONNECTED again at [atMs]: its newest record without a reconnect time gets one. Returns
     * the updated record, or null when there was none (first connect, or already marked).
     */
    fun markReconnected(sessionId: String, atMs: Long): DropRecord? = synchronized(this) {
        ensureLoaded()
        val i = ring.indexOfLast { it.sessionId == sessionId }
        if (i < 0 || ring[i].reconnectMs >= 0) return null
        val r = ring[i].copy(reconnectMs = (atMs - ring[i].atMs).coerceAtLeast(0))
        ring[i] = r
        persist()
        r
    }

    /** All records, oldest first. */
    fun records(): List<DropRecord> = synchronized(this) { ensureLoaded(); ring.toList() }

    /** [hostId]'s records, newest first. */
    fun forHost(hostId: String): List<DropRecord> = records().filter { it.hostId == hostId }.asReversed()

    fun clear() = synchronized(this) { ensureLoaded(); ring.clear(); persist() }

    companion object {
        /** The brief's number: the last 20 drops. */
        const val CAPACITY = 20

        private const val V = "d1"
        private const val FIELDS = 18

        /**
         * The layer that ended a connection, from its end trigger (SshSession.endTrigger; a `watchdog_not_connected(…)`
         * wrapper is looked through): `ws` (the WebSocket closed: edge / Access), `tcp` (socket reset / EOF / write error),
         * `ssh` (the server's SSH_MSG_DISCONNECT, JSch's loop ended), `keepalive` (no answer to our SSH keepalives),
         * `probe` (no answer to a resume / network probe), `app` (we closed it), `unknown`.
         */
        fun layerOf(trigger: String?): String {
            if (trigger.isNullOrEmpty()) return "unknown"
            var t = trigger
            val open = t.indexOf('(')
            if (t.startsWith("watchdog_not_connected") && open > 0 && t.endsWith(")")) t = t.substring(open + 1, t.length - 1)
            return when {
                t.startsWith("eof_ws_") -> "ws"
                t == "eof" || t.startsWith("read_error") || t.startsWith("probe_write") -> "tcp"
                t == "server_disconnect" || t == "loop_exit" -> "ssh"
                t == "keepalive_timeout" -> "keepalive"
                t == "probe_timeout" -> "probe"
                t == "user" -> "app"
                else -> "unknown"
            }
        }

        /** `2026-11-12 14:03:07` in [tz] (Locale.ROOT). */
        fun stamp(ms: Long, tz: TimeZone): String =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply { timeZone = tz }.format(Date(ms))

        private fun clean(s: String?): String = (s ?: "").replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

        /** One persisted line (tab-separated, versioned). */
        fun encode(r: DropRecord): String = listOf(
            V, r.atMs.toString(), clean(r.sessionId), clean(r.hostId), r.ageMs.toString(), clean(r.layer), clean(r.trigger),
            clean(r.reason), r.netCode?.let { clean(it) } ?: "", clean(r.message), r.detail?.let { clean(it) } ?: "",
            r.inboundAgeMs.toString(), r.netAtConnect?.let { clean(it) } ?: "", r.netAtDrop?.let { clean(it) } ?: "",
            r.online.toString(), r.diag?.let { clean(it) } ?: "", r.app?.let { clean(it) } ?: "", r.reconnectMs.toString(),
        ).joinToString("\t")

        /** [encode]'s line back, or null for a line of another version / a damaged one. */
        fun decode(line: String): DropRecord? {
            val f = line.split('\t')
            if (f.size != FIELDS || f[0] != V) return null
            return try {
                DropRecord(
                    atMs = f[1].toLong(), sessionId = f[2], hostId = f[3], ageMs = f[4].toLong(), layer = f[5], trigger = f[6],
                    reason = f[7], netCode = f[8].ifEmpty { null }, message = f[9], detail = f[10].ifEmpty { null },
                    inboundAgeMs = f[11].toLong(), netAtConnect = f[12].ifEmpty { null }, netAtDrop = f[13].ifEmpty { null },
                    online = f[14] == "true", diag = f[15].ifEmpty { null }, app = f[16].ifEmpty { null }, reconnectMs = f[17].toLong(),
                )
            } catch (_: NumberFormatException) {
                null
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------ 0.3 polish03 (UX N15)
// (in this file so tools/core_test.sh, which compiles a fixed file list, builds and tests it with no change)

/**
 * 0.3 (lane polish03, UX N15): the Host info sheet's connection health in plain words. Built from the same sources as
 * SessionManager.health() (whose raw line now sits under the sheet's "Diagnostics" expander): the connection's
 * diagnostics line (SshSession.diagnostics: `inbound_age=4.1s … rtt=41ms …`), [SessionRegistry.ConnStats], the process
 * freeze count (PauseDetector.frozenCount) and the session's keep-alive interval. Pure JVM; the words come from [Words]
 * (string resources on Android, a fake in the JVM tests). No host, user or content in any field.
 */
data class ConnHealth(
    val level: Level,
    /** ms since the server last sent a byte (-1 = unknown). */
    val inboundAgeMs: Long,
    /** Our last WebSocket ping's round trip, ms (Access routes once a pong came back; -1 = none / Direct). */
    val rttMs: Long,
    /** The session's SSH keep-alive interval, s (0 = off). */
    val keepAliveSec: Int,
    /** How often this session dropped so far (it is connected again now). */
    val drops: Int,
    /** ms since the last drop (-1 = none). */
    val lastDropAgeMs: Long,
    /** Times Android froze Consolu while sessions were open (PauseDetector.frozenCount; process-wide). */
    val frozen: Int,
) {
    /**
     * GOOD: the server answered within one keep-alive interval (+ [SLACK_MS]); SLOW: within two; SILENT: longer (the
     * keep-alive watchdog ends the connection after 3 unanswered keep-alives); CONNECTED: can't judge (keep-alive off, so
     * an idle server may stay quiet for good reason, or no reading).
     */
    enum class Level { GOOD, SLOW, SILENT, CONNECTED }

    /** The words (EN / zh-TW on Android). Durations arrive already formatted by [duration]. */
    interface Words {
        fun status(level: Level): String
        /** "Last reply 1.2 s ago" */
        fun lastReply(ago: String): String
        /** "Round trip 41 ms" */
        fun roundTrip(ms: Long): String
        fun keepAliveOff(): String
        /** "No drops this session" */
        fun noDrops(): String
        /** "Reconnected 2 times" (plural) */
        fun reconnected(n: Int): String
        /** "last drop 4 min ago" */
        fun lastDrop(ago: String): String
        /** "Android paused Consolu 1 time" (plural) */
        fun frozen(n: Int): String
        /** "1.2 s" (one decimal) */
        fun seconds1(s: Double): String
        fun seconds(n: Int): String
        fun minutes(n: Int): String
        fun hours(n: Int): String
        /** " · " (EN) / 「・」 (zh-TW) */
        val sep: String
    }

    /** The three lines of the row: [status] (coloured), [detail] (last reply, round trip), [history] (drops, freezes). */
    data class Plain(val status: String, val detail: String, val history: String)

    fun plain(w: Words): Plain {
        val detail = ArrayList<String>(3)
        if (inboundAgeMs >= 0) detail.add(w.lastReply(duration(inboundAgeMs, w)))
        if (rttMs >= 0) detail.add(w.roundTrip(rttMs))
        if (keepAliveSec <= 0) detail.add(w.keepAliveOff())
        val history = ArrayList<String>(3)
        if (drops <= 0) history.add(w.noDrops())
        else {
            history.add(w.reconnected(drops))
            if (lastDropAgeMs >= 0) history.add(w.lastDrop(duration(lastDropAgeMs, w)))
        }
        if (frozen > 0) history.add(w.frozen(frozen))
        return Plain(w.status(level), detail.joinToString(w.sep), history.joinToString(w.sep))
    }

    companion object {
        /** Scheduler jitter + one round trip on top of the keep-alive interval before a quiet server counts as slow. */
        const val SLACK_MS = 15_000L

        fun levelOf(inboundAgeMs: Long, keepAliveSec: Int): Level {
            if (keepAliveSec <= 0 || inboundAgeMs < 0) return Level.CONNECTED
            val k = keepAliveSec * 1000L
            return when {
                inboundAgeMs <= k + SLACK_MS -> Level.GOOD
                inboundAgeMs <= 2 * k + SLACK_MS -> Level.SLOW
                else -> Level.SILENT
            }
        }

        /** [diag] = SshConnection.diagnostics (null = no reading), [stats] = connStats, [nowMs] = wall clock. */
        fun of(diag: String?, stats: SessionRegistry.ConnStats?, frozen: Int, keepAliveSec: Int, nowMs: Long): ConnHealth {
            val f = fields(diag)
            val inbound = f["inbound_age"]?.let { secsToMs(it) } ?: -1L
            val rtt = f["rtt"]?.removeSuffix("ms")?.toLongOrNull()?.takeIf { it >= 0 } ?: -1L
            val lastDrop = stats?.lastDropAtMs?.let { (nowMs - it).coerceAtLeast(0) } ?: -1L
            return ConnHealth(levelOf(inbound, keepAliveSec), inbound, rtt, keepAliveSec.coerceAtLeast(0),
                stats?.drops ?: 0, lastDrop, frozen.coerceAtLeast(0))
        }

        /** `key=value` tokens of a diagnostics line (first one wins); anything else is skipped. */
        fun fields(line: String?): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            if (line.isNullOrBlank()) return out
            for (t in line.split(' ', '\t')) {
                val i = t.indexOf('=')
                if (i > 0 && i < t.length - 1) out.putIfAbsent(t.substring(0, i), t.substring(i + 1))
            }
            return out
        }

        /** "4.1s" → 4100 (null if not a number of seconds). */
        fun secsToMs(s: String): Long? =
            s.removeSuffix("s").toDoubleOrNull()?.takeIf { it >= 0 && !it.isInfinite() }?.let { Math.round(it * 1000) }

        /** "1.2 s" under 10 s, "45 s" under a minute, "4 min" under an hour, else "2 h" (all rounded down). */
        fun duration(ms: Long, w: Words): String = when {
            ms < 10_000 -> w.seconds1((ms.coerceAtLeast(0) / 100) / 10.0)
            ms < 60_000 -> w.seconds((ms / 1000).toInt())
            ms < 3_600_000 -> w.minutes((ms / 60_000).toInt())
            else -> w.hours((ms / 3_600_000).toInt())
        }
    }
}

/**
 * 1.0 fix46 (review-sec-vc43 SEC43-1): a "Remember" answer is saved only onto the host it was answered for. [moved] = the
 * store's entry now ([stored]) connects somewhere else than the copy the password sheet was answered for ([answeredFor]):
 * address, port, user or route (the Cloudflare Access hostname + its sign-in, or the jump hop ids) differ — the fields of
 * ui/sessions SessionCardRules.ConnFields with the sign-in (auth) left out on both sides, since the answer IS the sign-in.
 * No stored entry (a quick connect's own host; HostGoneGuard.maySaveBack decides that case) is not "moved". Pure (core.model
 * only — core_test / fwd_test / core_it compile this file without ui/sessions); JVM-tested in test/jvm/fix46.
 */
object PasswordSaveBack {
    fun moved(answeredFor: Host, stored: Host?): Boolean =
        stored != null && (stored.hostname != answeredFor.hostname || stored.port != answeredFor.port ||
            stored.username != answeredFor.username || stored.route != answeredFor.route)

    /**
     * 1.0 fix46b (fix46's A6 tightening): the user switched the host to a key while the password sheet was open — the copy it
     * was answered for ([answeredFor]) signed in with a password method (a saved password or Ask every time) and the store's
     * entry ([stored]) now uses a key — so a stale "Remember" tick never overwrites that later choice. A host that already
     * used a key when the sheet opened (the server fell back to a password prompt) keeps today's behaviour, and so does a
     * jump hop's retry after its first save. No stored entry → false (as [moved]). Fully qualified: test/jvm/fix46's
     * extracted copy imports only Host.
     */
    fun switchedToKey(answeredFor: Host, stored: Host?): Boolean =
        stored != null && stored.auth is com.lulabs.consolu.core.model.HostAuth.Key &&
            answeredFor.auth !is com.lulabs.consolu.core.model.HostAuth.Key
}

/**
 * 1.0 fix42 (review-sec-vc40 SEC40-1): which deleted hosts may still connect. A host deleted from the store keeps its
 * sessions only while its delete's Undo window is open (ui/hosts/HostUndo holds the id for exactly that long and releases
 * it when Undo is used or the window ends — by its own timer, never only by the snack's end animation). [SessionRegistry]
 * asks [mayConnect] before every attempt; the UI's retry / connect paths ask it too, so a deleted host's address is never
 * dialled once Undo is over. Quick connects (never saved) always may. Pure JVM (no android.*), thread-safe.
 *
 * 1.0 fix43 (review-sec-vc41 SEC41-1): a quick connect is a host ConnectFlow.quickConnect made just now ([markQuick]), not
 * any id that starts with "quick-": such a host can be SAVED (a "Remember" password, a backup restore keeps ids), and once it
 * is deleted and its Undo is over it must be refused like any other. [hold] (a delete from the store) ends the mark.
 * [firstNotice] (fix43 UX41-2): one "…was deleted" message per session, whichever screen says it first.
 */
object HostGoneGuard {
    const val QUICK_PREFIX = "quick-"
    private val held = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val quick = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val noticed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** A delete from the hosts store: its Undo window holds the id. The host was saved, so it is no quick connect now. */
    fun hold(hostId: String) { quick.remove(hostId); held.add(hostId) }
    fun release(hostId: String) { held.remove(hostId) }
    fun isHeld(hostId: String): Boolean = hostId in held

    /** fix43: [hostId] is a quick connect's own (never saved) host; only "quick-…" ids are marked. */
    fun markQuick(hostId: String) { if (hostId.startsWith(QUICK_PREFIX)) quick.add(hostId) }
    fun isQuick(hostId: String): Boolean = hostId in quick

    /** [saved] = the hosts store has [hostId] now. */
    fun mayConnect(hostId: String, saved: Boolean, heldNow: Boolean = isHeld(hostId)): Boolean =
        saved || isQuick(hostId) || heldNow

    /**
     * 1.0 fix44 (review-sec-vc42 SEC42-1): a "Remember" answer may be written back to [hostId] only while the store has it
     * ([saved]) or it is a quick connect's own host. A host deleted meanwhile — in its Undo window or after it — never is.
     */
    fun maySaveBack(hostId: String, saved: Boolean): Boolean = saved || isQuick(hostId)

    /**
     * 1.0 fix44 (review-sec-vc42 SEC42-4): a delete holds [hostId] BEFORE the store forgets it, so a connect attempt that
     * reads the hold, then the store (SessionRegistry.runAttemptInner) sees one or the other, never neither. [remove]
     * false (the host was already gone) or throwing → the hold (and a quick mark) is put back as it was.
     */
    fun holdThenRemove(hostId: String, remove: () -> Boolean): Boolean {
        val wasHeld = isHeld(hostId)
        val wasQuick = isQuick(hostId)
        hold(hostId)
        val ok = try { remove() } catch (t: Throwable) { undoHold(hostId, wasHeld, wasQuick); throw t }
        if (!ok) undoHold(hostId, wasHeld, wasQuick)
        return ok
    }

    private fun undoHold(hostId: String, wasHeld: Boolean, wasQuick: Boolean) {
        if (!wasHeld) held.remove(hostId)
        if (wasQuick) quick.add(hostId)
    }

    /** fix43 (UX41-2): true the first time for [sessionId] — its host-gone message is shown once. */
    fun firstNotice(sessionId: String): Boolean = noticed.add(sessionId)

    /** Tests only: forget every hold, quick mark and notice. */
    internal fun clearForTest() { held.clear(); quick.clear(); noticed.clear() }
}
