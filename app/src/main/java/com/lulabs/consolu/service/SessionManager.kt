package com.lulabs.consolu.service

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Bundle
import android.os.SystemClock
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.data.AppStores
import com.lulabs.consolu.data.ConnPrefs
import com.lulabs.consolu.data.Notifier
import com.lulabs.consolu.term.TerminalTransport
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Is there a default network with internet? Fails open (true) if ConnectivityManager can't tell. Shared by the
 * registry's [NetworkMonitor] (SHOULD-02) and ui's error cards (rc3-fix: a failed name lookup while offline shows the
 * offline wording, never "this address doesn't exist yet").
 */
object Connectivity {
    fun isOnline(ctx: Context): Boolean = try {
        val cm = ctx.applicationContext.getSystemService(ConnectivityManager::class.java)
        if (cm == null) true
        else {
            val n = cm.activeNetwork
            if (n == null) false
            else cm.getNetworkCapabilities(n)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ?: true
        }
    } catch (_: RuntimeException) {
        true
    }
}

/**
 * Process singleton the UI talks to for live SSH sessions. Thin Android wrapper around [SessionRegistry]:
 * main-thread delivery, worker threads, the network callback (reconnect when the network returns) and
 * starting / stopping [SessionService] (the foreground service that keeps sessions alive in the background).
 *
 *   val sm = SessionManager.get(context)
 *   sm.addListener(listener)            // onSessionsChanged / onShellReady, main thread
 *   sm.promptHandler = this             // in onResume; null in onPause — host key / password / Access sign-in
 *   sm.open(host)                       // call from a visible Activity (FGS start rule), returns the SessionInfo
 *   sm.close(id); sm.closeAll()
 *
 * The SSH engine comes from [connectorFactory]: [NetSshConnector] (lane net's core/ssh + core/net + core/cf);
 * tests may swap it ([PendingNetConnector] makes every connect fail with [FailureCause.ENGINE_MISSING]).
 */
class SessionManager private constructor(private val app: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val notifier = Notifier { r -> if (Looper.myLooper() == Looper.getMainLooper()) r.run() else main.post(r) }
    private val threadNo = AtomicInteger(0)
    private val threads = ThreadFactory { r -> Thread(r, "consolu-ssh-" + threadNo.incrementAndGet()).apply { isDaemon = true } }
    private val worker = Executors.newCachedThreadPool(threads)
    private val timers: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor(threads)

    /** The SSH engine. Lane net's adapter sets this once at startup (e.g. from the Application / MainActivity). */
    @Volatile var connectorFactory: () -> SshConnector = { NetSshConnector }

    val registry: SessionRegistry = AppStores.get(app).let { s ->
        SessionRegistry(
            connector = { connectorFactory() },
            hosts = s.hosts, keys = s.keys, knownHosts = s.knownHosts, settings = s.settings, cf = s.cfIdentities, vault = s.vault,
            notifier = notifier, worker = worker,
            // 1.2.34 (rev-vc80 NIT-2): the fix96 reconnect windows + drop ages on the monotonic clock that counts deep sleep.
            elapsed = { SystemClock.elapsedRealtime() },
            scheduler = object : Scheduler {
                override fun schedule(delayMs: Long, r: Runnable): Cancellable {
                    val f = timers.schedule(r, delayMs, TimeUnit.MILLISECONDS)
                    return Cancellable { f.cancel(false) }
                }
            },
            network = object : NetworkMonitor {
                override fun isOnline() = this@SessionManager.isOnline()
                override fun describe(): String? = describeNetwork() // 0.3 conn03: drop records
            },
            // fix12 (RC10-E01): every connection event to logcat (session id, reasons, classes, numbers — no hosts / users).
            eventLog = { line -> connLog(line) },
            // 0.3 conn03 (RC12-X03): the last 20 drops, kept in an app-private file across restarts (QA: Host info sheet).
            dropLog = DropLog(store = DropFileStore(java.io.File(app.filesDir, DROP_LOG_FILE))),
            dropContext = { appState() },
        )
    }

    /**
     * 0.4 (lane net04, POWER_CONTRACT §3): port forwards on the sessions. Pure-Kotlin [ForwardManager] over the registry;
     * its log lines go to ConsoluConn (ports / kinds / states only, never a destination name).
     */
    private val forwardManager = ForwardManager(
        registry = registry,
        hostById = { id -> try { AppStores.get(app).hosts.get(id) } catch (_: Exception) { null } },
        worker = worker,
        notifier = notifier,
        log = { line -> connLog(line) },
        // P-3 (revised 15:35, review sec-0.4 F-1): IPv4 127.0.0.1 exactly — never getLoopbackAddress() (may be ::1 here).
        bindAddress = com.lulabs.consolu.core.fwd.ForwardAddress.LOOPBACK_V4,
        // review sec-0.4 F-3: one 128-connection ceiling across every forward of the app (this manager is the only one).
        budget = com.lulabs.consolu.core.fwd.ConnectionBudget(com.lulabs.consolu.core.fwd.ConnectionBudget.DEFAULT_MAX),
    )

    /** The UI's port-forward controls (workspace Port forwards sheet, Sessions tab badge). Main thread. */
    val forwards: ForwardControl get() = forwardManager

    /** Forwards listening across all sessions (SessionService's notification line). */
    fun forwardCount(): Int = forwardManager.listeningCount()

    /** fix12 (RC10-E01): logcat tag ConsoluConn — `adb logcat -s ConsoluConn` shows why each drop / reconnect happened. */
    private fun connLog(line: String) {
        try { android.util.Log.i(CONN_LOG_TAG, line) } catch (_: Throwable) {}
    }

    /** fix12: "wifi", "cell", "eth", "vpn" (+ "+" joined) of [network], or "?" — no SSID, no address. */
    private fun transportsOf(network: Network?): String = try {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val c = if (network == null || cm == null) null else cm.getNetworkCapabilities(network)
        if (c == null) "?" else buildList {
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("wifi")
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("cell")
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("eth")
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("vpn")
        }.joinToString("+").ifEmpty { "other" }
    } catch (_: RuntimeException) { "?" }

    /**
     * 0.3 conn03 (RC11-X02): for drop records — `fgs=fg` (SessionService is in the foreground state) / `off` (instance, not
     * foreground) / `none` (no instance), whether a Consolu screen is started, the screen, and the background hold.
     */
    private fun appState(): String = try {
        val fgs = when (SessionService.foregroundNow()) { true -> "fg"; false -> "off"; null -> "none" }
        val screen = app.getSystemService(PowerManager::class.java)?.isInteractive?.let { if (it) "on" else "off" } ?: "?"
        "fgs=$fgs visible=${visibleNow()} screen=$screen $hold"
    } catch (_: RuntimeException) { "?" }

    /** 0.3 conn03: the default network as `<handle>/<transports>` (`none` = no default network), null = can't tell. */
    private fun describeNetwork(): String? = try {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val n = cm?.activeNetwork
        if (cm == null) null else if (n == null) "none" else "${n.networkHandle}/${transportsOf(n)}"
    } catch (_: RuntimeException) { null }

    /**
     * 0.3 conn03: [DropLog]'s file — one tab-separated line per record (scrubbed already: no host, user, address or
     * content), written whole through a temp file; a missing or damaged file = no records.
     */
    private class DropFileStore(private val file: java.io.File) : DropLog.Store {
        override fun load(): List<String> = if (file.isFile) file.readLines(Charsets.UTF_8) else emptyList()
        override fun save(lines: List<String>) {
            val tmp = java.io.File(file.parentFile, file.name + ".tmp")
            tmp.writeText(lines.joinToString("\n", postfix = if (lines.isEmpty()) "" else "\n"), Charsets.UTF_8)
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }

    /**
     * SHOULD-02: is there a default network with internet? Fails open (true) if ConnectivityManager can't tell, so a
     * quirk never blocks reconnects for good (the registry rechecks every SessionRegistry.OFFLINE_RECHECK_MS anyway).
     */
    private fun isOnline(): Boolean = Connectivity.isOnline(app)

    private var networkCallbackRegistered = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            registry.logEvent("net available net=${network.networkHandle} transports=${transportsOf(network)} online=${isOnline()}")
            registry.onNetworkAvailable()
        }
        override fun onLost(network: Network) {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            val active = cm?.activeNetwork
            registry.logEvent("net lost net=${network.networkHandle} active=${active?.networkHandle ?: "none"}" +
                (if (active != null) " active_transports=${transportsOf(active)}" else ""))
            if (active == null) registry.onNetworkLost()
        }
    }

    /**
     * RC3-01: the service must also stop when the last LIVE session ends while its card stays (FAILED / DISCONNECTED
     * cards keep the registry non-empty, so onEmpty doesn't fire). Reads the registry at delivery time, not the snapshot.
     */
    private var hadLive = false
    private val liveWatch = object : SessionListener {
        override fun onSessionsChanged(sessions: List<SessionInfo>) {
            val liveCount = registry.sessions().count { it.isLive }
            val live = liveCount > 0
            if (hadLive && !live) SessionService.stop(app)
            hadLive = live
            onLiveCount(liveCount)
            markLive(registry.sessions().filter { it.isLive }.map { it.host.id }) // 1.2.25 C60-B (fix88 item 1)
        }
    }

    // ------------------------------------------------------------- 1.2.25 C60-B (fix88 item 1): closed by Android
    //
    // phone report 1.2.24 row 7: notifications Off in Settings → Android kills the process (runtime-permission revoke),
    // and the live sessions end with it. The kill can't be prevented; [markLive] keeps the ids of the hosts with a live
    // session (ExitNote marker, app-private prefs, ids only) and [exitCheck] — once per process, before any listener runs —
    // reads it with Android's own exit record and leaves at most one [ExitNote.Note] for the first screen (ExitNoteUi).
    private val exitPrefs = app.getSharedPreferences(EXIT_PREFS, Context.MODE_PRIVATE)
    private var liveMarked: List<String> = emptyList()
    private var liveSince = 0L // 1.2.25 C60-B2 (rev-vc72 N9): when the live set last went from empty to non-empty
    private var liveEmptyAt = 0L // 1.2.26 C61-B (rev-vc72b NIT-3): when it last became empty (a short gap keeps liveSince)
    private var liveNotif: Boolean? = null // 1.2.26 C61-B (fix89 BUG-A): the grant the marker last recorded
    @Volatile private var pendingExitNote: ExitNote.Note? = null

    /** 1.2.26 C61-B (fix89 BUG-A): POST_NOTIFICATIONS granted now (API 33+, where it is a runtime permission), else null. */
    private fun notifGranted(): Boolean? = if (android.os.Build.VERSION.SDK_INT >= 33) try {
        app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) { null } else null

    /**
     * Main thread (liveWatch). Writes only when the set of hosts changes (a drop storm doesn't write per change), or
     * (1.2.26) when the notification grant it recorded changed.
     */
    private fun markLive(ids: List<String>) {
        val d = ids.distinct()
        val notif = if (d.isEmpty()) null else notifGranted()
        if (d == liveMarked && notif == liveNotif) return
        val now = System.currentTimeMillis()
        if (liveMarked.isEmpty() && d.isNotEmpty()) liveSince = ExitNote.nextSince(liveSince, liveEmptyAt, now)
        if (d.isEmpty() && liveMarked.isNotEmpty()) liveEmptyAt = now
        liveMarked = d
        liveNotif = notif
        try {
            val v = ExitNote.encode(now, d, liveSince, notif)
            val e = exitPrefs.edit()
            if (v == null) e.remove(EXIT_KEY) else e.putString(EXIT_KEY, v)
            e.apply()
        } catch (_: Exception) { }
    }

    private fun exitCheck() {
        val now = System.currentTimeMillis()
        val marker = try { ExitNote.decode(exitPrefs.getString(EXIT_KEY, null)) } catch (_: Exception) { null }
        val exits: List<ExitNote.Exit>? = if (android.os.Build.VERSION.SDK_INT >= 30) try {
            app.getSystemService(ActivityManager::class.java)?.getHistoricalProcessExitReasons(app.packageName, 0, ExitNote.MAX_EXITS)
                ?.map { ExitNote.Exit(it.reason, it.timestamp, ExitNote.mentionsPermission(it.description), !it.description.isNullOrBlank()) }
        } catch (_: Exception) { null } else null
        val notifNow = notifGranted() // 1.2.26 C61-B (fix89 BUG-A)
        val note = ExitNote.decide(marker, exits, now, notifNow)
        connLog(ExitNote.logLine2(marker, exits, note, now, notifNow))
        if (marker != null) try { exitPrefs.edit().remove(EXIT_KEY).apply() } catch (_: Exception) { }
        pendingExitNote = note
    }

    /** The note for the previous process's end (at most once per process; null when none or already taken). Main thread. */
    fun takeExitNote(): ExitNote.Note? {
        val n = pendingExitNote
        pendingExitNote = null
        return n
    }

    // ------------------------------------------------------------- 0.2 conn-fix, gap 9: staying alive in the background
    //
    // Evidence: on the Xiaomi 14 both Access sessions closed in the same millisecond ~120 s
    // after the screen went off / Consolu left the screen, and no reconnect reached the server until Consolu was opened
    // again — the process had been paused. A paused process with intact sockets keeps its session (test-bed check: client
    // SIGSTOPped 600 s → survived), so the sockets were destroyed while Android had Consolu frozen. Three parts:
    //  1. BackgroundHold: a timed partial wake lock while a session is live and Consolu is in the background
    //     (Settings → Background connections, default on; capped at 1 h per stretch).
    //  2. PauseDetector: a 5 s ticker that notices when the process did not run (frozen vs deep sleep) — shown in the
    //     session info line and the DEVICE CHECKS log.
    //  3. On coming back (a Consolu screen starts, or the ticker sees a pause end): registry.onResumed() — probe live
    //     sessions, retry reconnecting ones NOW, so a dead session is back before the user has typed anything.

    private val prefs = ConnPrefs.get(app)
    private val hold = BackgroundHold(WakeLockHold(app), { SystemClock.elapsedRealtime() })
    /** Process pauses seen while sessions were live (frozen / deep sleep). */
    val pauses = PauseDetector({ SystemClock.elapsedRealtime() }, { SystemClock.uptimeMillis() })
    private var ticker: ScheduledFuture<*>? = null
    private val startedActivities = HashSet<Int>()
    /** Before our callbacks saw any activity start: was a Consolu screen already up when this singleton was created? */
    private var seedVisible = processInForeground()
    @Volatile private var awayAtElapsed = -1L
    @Volatile var lastAwayMs = 0L
        private set

    private fun processInForeground(): Boolean = try {
        val i = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(i)
        i.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    } catch (_: RuntimeException) { true }

    private fun visibleNow(): Boolean = startedActivities.isNotEmpty() || seedVisible

    /** Main thread. */
    private fun onLiveCount(n: Int) {
        hold.update(liveCount = n)
        if (n > 0 && ticker == null) {
            pauses.reset()
            ticker = try {
                timers.scheduleWithFixedDelay({ onTick() }, pauses.intervalMs, pauses.intervalMs, TimeUnit.MILLISECONDS)
            } catch (_: RuntimeException) { null }
        } else if (n == 0 && ticker != null) {
            ticker?.cancel(false); ticker = null
            pauses.stop()
        }
    }

    /** NIT-2-10 (fix10-core): ticks that threw (caught: one throw would cancel every later tick). Shown in [health]. */
    @Volatile private var tickErrors = 0

    /** Timer thread (it is what Android pauses, so it is what notices). */
    private fun onTick() {
        try {
            val p = pauses.tick()
            if (p != null) {
                val online = isOnline()
                registry.logEvent("pause ${p.kind.name.lowercase()} paused=${p.pausedMs}ms awake=${p.awakeMs}ms online=$online")
                if (online) registry.onResumed("pause", p.pausedMs)
            }
        } catch (t: Throwable) {
            tickErrors++ // the ticker keeps running; pause detection resumes on the next tick
        }
        try { main.post { hold.tick() } } catch (t: Throwable) { tickErrors++ }
    }

    /** Main thread: a Consolu screen started / the last one stopped. */
    private fun onVisibility() {
        val v = visibleNow()
        if (v == hold.visible) return
        hold.update(visible = v)
        val now = SystemClock.elapsedRealtime()
        if (!v) {
            awayAtElapsed = now
            if (hadLive) registry.logEvent("screen away")
        } else if (awayAtElapsed > 0) {
            lastAwayMs = now - awayAtElapsed
            awayAtElapsed = -1
            val probe = lastAwayMs >= RESUME_PROBE_AWAY_MS && hadLive && isOnline()
            if (hadLive) registry.logEvent("screen back away=${lastAwayMs}ms probe=$probe")
            if (probe) registry.onResumed("screen", lastAwayMs)
        }
    }

    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(a: Activity) {
            seedVisible = false // from now on the set tracks every started screen
            startedActivities.add(System.identityHashCode(a)); onVisibility()
        }
        override fun onActivityStopped(a: Activity) {
            if (!startedActivities.remove(System.identityHashCode(a))) seedVisible = false // the one started before us
            onVisibility()
        }
        override fun onActivityCreated(a: Activity, b: Bundle?) {}
        override fun onActivityResumed(a: Activity) {}
        override fun onActivityPaused(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        override fun onActivityDestroyed(a: Activity) {}
    }

    /**
     * Health line for the session info sheet (UI REQUEST in conn-fix.md): the connection's own counters, then process
     * pauses and the background hold. null when the session has no live connection.
     */
    fun health(sessionId: String): String? {
        val c = registry.diagnostics(sessionId) ?: return null
        val p = pauses.last
        // fix12 (RC10-E01): `| drops=N probes=P/F last_drop=<trigger> <age>s` — how often this session dropped and why.
        val st = registry.connStats(sessionId)?.line(System.currentTimeMillis())
        return c + " | pauses=" + pauses.count + " frozen=" + pauses.frozenCount + (if (p != null) " last=" + p else "") +
            (if (tickErrors > 0) " tick_err=$tickErrors" else "") + " | " + hold + (if (st != null) " | $st" else "")
    }

    /**
     * 0.3 polish03 (UX N15): [health]'s data, structured for the Host info sheet's plain-words row (the raw [health] line
     * moves under its Diagnostics expander). Keep-alive as the registry connects with it (host override, else the
     * Settings default). null when the session has no live connection.
     */
    fun healthSummary(sessionId: String): ConnHealth? {
        val d = registry.diagnostics(sessionId) ?: return null
        val settings = AppStores.get(app).settings.get()
        val ka = registry.session(sessionId)?.host?.effectiveKeepAliveSec(settings) ?: settings.keepAliveSecDefault
        return ConnHealth.of(d, registry.connStats(sessionId), pauses.frozenCount, ka, System.currentTimeMillis())
    }

    init {
        try { exitCheck() } catch (_: Throwable) { } // 1.2.25 C60-B (fix88 item 1): before liveWatch can rewrite the marker
        registry.onFirst = { main.post { registerNetwork() } }
        registry.onEmpty = { main.post { unregisterNetwork(); SessionService.stop(app) } }
        registry.addListener(liveWatch)
        registry.addListener(forwardManager) // 0.4 net04: autoStart on connect, stop on session end
        (app as? Application)?.registerActivityLifecycleCallbacks(lifecycle)
        hold.update(enabled = prefs.backgroundConnections, visible = visibleNow())
        prefs.addListener { main.post { hold.update(enabled = prefs.backgroundConnections) } }
    }

    // ---------------------------------------------------------------------------------------------- API

    var promptHandler: PromptHandler?
        get() = registry.promptHandler
        set(v) { registry.promptHandler = v }

    fun addListener(l: SessionListener) = registry.addListener(l)
    fun removeListener(l: SessionListener) = registry.removeListener(l)

    fun sessions(): List<SessionInfo> = registry.sessions()

    /** 0.3 conn03 (RC12-X03): [hostId]'s recent drops, newest first (workspace Host info sheet → Recent drops). */
    fun drops(hostId: String): List<DropRecord> = registry.dropsForHost(hostId)
    fun session(id: String): SessionInfo? = registry.session(id)
    fun sessionForHost(hostId: String): SessionInfo? = registry.sessionForHost(hostId)
    fun transport(sessionId: String): TerminalTransport? = registry.transport(sessionId)
    fun pendingPrompts(): List<Prompt> = registry.pendingPrompts()

    /** One command (no PTY) on a CONNECTED session's connection; [done] on the main thread. See SessionRegistry.exec. */
    fun exec(sessionId: String, command: String, timeoutMs: Long = 30_000, done: (ExecOutput?, ConnectFailure?) -> Unit) =
        registry.exec(sessionId, command, timeoutMs, done)

    /**
     * 0.4 (net04, ui04-power R2-net): with an output cap. [maxOutputBytes] null = engine default (4 MiB, runs to the end);
     * non-null (snippets "Run as one-off": 256 KiB) = stop reading and close the channel once a stream passes it —
     * ExecOutput.truncated = true, exitCode null.
     */
    fun exec(sessionId: String, command: String, timeoutMs: Long, maxOutputBytes: Int?, done: (ExecOutput?, ConnectFailure?) -> Unit) =
        registry.exec(sessionId, command, timeoutMs, maxOutputBytes, done)

    /** 0.2 (conn-fix): a non-PTY channel (SFTP subsystem / exec) on a CONNECTED session; [done] on the main thread. See SessionRegistry.openRaw. */
    fun openRaw(sessionId: String, request: RawChannelRequest, done: (RawChannel?, ConnectFailure?) -> Unit) =
        registry.openRaw(sessionId, request, done)

    /** 0.2 (conn-fix, D6): keep [sessionId]'s connection up for Files while the shell is gone. See SessionRegistry.acquireLease. */
    fun acquireLease(sessionId: String, tag: String): SessionLease? = registry.acquireLease(sessionId, tag)

    /** Connect (or return the live session for this host). Call while an Activity is visible. */
    fun open(host: Host): SessionInfo {
        // Every open (not only the first): ended cards may still be in the registry while the service is stopped.
        startService()
        registerNetwork()
        return registry.open(host)
    }

    fun retry(sessionId: String) {
        startService() // a retry from a visible screen may need the service again
        registry.retry(sessionId)
    }

    fun close(sessionId: String) = registry.close(sessionId)
    fun closeAll() = registry.closeAll()
    fun clearEnded() = registry.clearEnded()

    /**
     * 0.4 (POWER_CONTRACT P-9, lane net04): true while the app lock is on — the ongoing notification then shows counts only
     * (sessions, reconnecting, port forwards), never a host name. Starts from Settings.appLock (so a service started or
     * restarted with no activity is already private); ui/lock/AppLock keeps it in step via [setNotificationPrivate]. A
     * settings read that fails counts as private (the safe side).
     */
    @Volatile var notificationPrivate: Boolean = try { AppStores.get(app).settings.get().appLock } catch (_: Exception) { true }
        private set

    /** P-9: called by AppLock at process start and whenever the lock setting changes. Re-posts the notification now. Any thread. */
    fun setNotificationPrivate(private: Boolean) {
        if (notificationPrivate == private) return
        notificationPrivate = private
        main.post { SessionService.refreshNow() }
    }

    // ------------------------------------------------------------------------------------------ plumbing

    private fun startService() {
        try {
            app.startForegroundService(Intent(app, SessionService::class.java))
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException (app in background, Android 12+): sessions still run while the
            // process lives; the service starts the next time the UI is visible (MainActivity.onResume → ensureService()).
            // 0.3 conn03 (RC11-X02): said in ConsoluConn, so a device soak sees a session that ran without the FGS.
            connLog("fgs start_denied ${e.javaClass.simpleName} visible=${visibleNow()}")
        }
    }

    /** 0.3 conn03 (RC11-X02): SessionService's foreground state changes into ConsoluConn (`fgs foreground` / `fgs stopped`). */
    internal fun fgsEvent(what: String) = connLog("fgs $what live=${registry.sessions().count { it.isLive }}")

    /** UI calls this from onResume so a service that couldn't start in the background starts now. */
    fun ensureService() {
        if (registry.sessions().any { it.isLive }) startService()
    }

    private fun registerNetwork() {
        if (networkCallbackRegistered) return
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        try {
            cm.registerNetworkCallback(
                NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), networkCallback,
            )
            networkCallbackRegistered = true
        } catch (_: RuntimeException) { /* too many callbacks / no permission: reconnect falls back to timers */ }
    }

    private fun unregisterNetwork() {
        if (!networkCallbackRegistered) return
        try {
            app.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(networkCallback)
        } catch (_: RuntimeException) {}
        networkCallbackRegistered = false
    }

    /** The Android side of [BackgroundHold.Lock]: one non-reference-counted, always-timed partial wake lock. */
    private class WakeLockHold(private val app: Context) : BackgroundHold.Lock {
        private var wl: PowerManager.WakeLock? = null
        override fun acquire(timeoutMs: Long): Boolean {
            return try {
                val w = wl ?: app.getSystemService(PowerManager::class.java)
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "consolu:sessions")
                    ?.apply { setReferenceCounted(false) }
                    ?.also { wl = it }
                if (w == null) false else { w.acquire(timeoutMs); true }
            } catch (_: RuntimeException) {
                false // SecurityException: WAKE_LOCK not in this build's manifest yet
            }
        }

        override fun release() {
            try { wl?.let { if (it.isHeld) it.release() } } catch (_: RuntimeException) {}
        }
    }

    companion object {
        /** Away at least this long before coming back triggers registry.onResumed() (not for a quick dialog / share sheet). */
        const val RESUME_PROBE_AWAY_MS = 3_000L

        /** 0.3 conn03: the drop records' file in the app's private files dir. */
        const val DROP_LOG_FILE = "conn_drops.tsv"

        /** fix12 (RC10-E01): logcat tag of the connection event log (SessionRegistry eventLog + network / screen / pause lines). */
        const val CONN_LOG_TAG = "ConsoluConn"

        /** 1.2.25 C60-B (fix88 item 1): the live-hosts marker (ExitNote), app-private, excluded from backup like all prefs. */
        const val EXIT_PREFS = "consolu_exit_note"
        const val EXIT_KEY = "live.v1"

        @Volatile private var instance: SessionManager? = null

        fun get(context: Context): SessionManager = instance ?: synchronized(this) {
            instance ?: SessionManager(context.applicationContext).also { instance = it }
        }

        /** Without creating it (the service's stop path). */
        internal fun peek(): SessionManager? = instance
    }
}
