package com.lulabs.consolu.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import com.lulabs.consolu.R
import com.lulabs.consolu.term.FgsGate
import com.lulabs.consolu.ui.common.Fmt

/**
 * Foreground service (type `specialUse`) that keeps SSH sessions alive while
 * the user switches apps. It owns no connections itself: [SessionManager] does; this service only holds the process
 * in the foreground and shows the ongoing notification ("N sessions open" + host names, actions Open /
 * Disconnect all). It stops itself when the last session is gone.
 *
 * Started only by SessionManager when the first session opens from the visible UI (Android 12+ forbids starting
 * an FGS from the background); notification actions are allowed exemptions.
 */
class SessionService : Service() {
    companion object {
        const val CHANNEL_ID = "consolu_sessions"
        const val NOTIFICATION_ID = 0x5E55
        const val ACTION_DISCONNECT_ALL = "com.lulabs.consolu.action.DISCONNECT_ALL"

        /** Extra on the launcher intent from the notification: open the Sessions screen. */
        const val EXTRA_OPEN_SESSIONS = "com.lulabs.consolu.extra.OPEN_SESSIONS"

        @Volatile private var running: SessionService? = null

        private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

        /**
         * The registry emptied or its last live session ended (SessionManager, main thread). A running instance stops
         * through its gate (after the post dwell); with no instance, any notification still carrying the id is stale
         * (RC3-01) and is cancelled now and once more after [FgsGate.SWEEP_MS].
         */
        fun stop(context: Context) {
            val s = running
            if (s != null) s.requestStop() else sweep(context.applicationContext, now = true)
        }

        /** Cancels the id when nothing is live and no instance is foreground (an app can't cancel a live FGS one anyway). */
        internal fun sweep(app: Context, now: Boolean) {
            val r = Runnable {
                val live = SessionManager.peek()?.sessions()?.count { it.isLive } ?: 0
                if (FgsGate.sweepAllowed(live, running?.gate?.isForeground == true))
                    app.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
            }
            if (now) r.run()
            mainHandler.postDelayed(r, FgsGate.SWEEP_MS)
        }

        /** 0.3 conn03 (RC11-X02): true = the running instance is in the foreground state, false = not, null = no instance. */
        internal fun foregroundNow(): Boolean? = running?.gate?.isForeground

        /** 0.4 (P-9, net04): re-post the running instance's notification now (privacy mode changed). Main thread. */
        internal fun refreshNow() { running?.refresh(force = true) }

        /** The launcher activity's class (lane ui owns it; resolved by name so this file doesn't depend on ui/). */
        private const val LAUNCHER = "com.lulabs.consolu.ui.MainActivity"
    }

    /** RC3-01: what this instance may do with the notification (pure Java, tested in FgsGateTest). */
    internal val gate = FgsGate()
    private var lastStartId = 0
    private var listening = false
    private val stopRunnable = Runnable { stopIfIdle() }

    /** 1.2.24 C59-B (fix87 item 5): ≤ 1 update per NotifyThrottle.MIN_GAP_MS; the trailing one posts the newest state. */
    private val throttle = NotifyThrottle()
    private val trailingRefresh = Runnable { throttle.onTrailingDone(); refresh() }
    /** 1.2.25 C60-B (fix88 item 10): logs the last storm's count once no update has been folded for QUIET_MS. */
    private val quietFlush = object : Runnable {
        override fun run() {
            if (running !== this@SessionService) return
            val now = SystemClock.uptimeMillis()
            val line = throttle.quietFlush(now)
            if (line != null) SessionManager.peek()?.fgsEvent(line)
            else throttle.quietDelayMs(now)?.let { mainHandler.postDelayed(this, it) }
        }
    }

    /**
     * 1.2.24 C59-B (fix87 item 6, phone report 1.2.23 note 6): notifications turned on (app or channel unblocked) while
     * Consolu is in the background → re-post the ongoing notification now, not at the next session change.
     */
    private var blockReceiver: android.content.BroadcastReceiver? = null

    /** Sender permission for the block-state receiver on API 31-32 (see watchBlockState): system image only. */
    private val BLOCK_STATE_SENDER_PERMISSION = android.Manifest.permission.STATUS_BAR

    private fun watchBlockState(on: Boolean) {
        if (on && blockReceiver == null) {
            val r = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    val blocked = i.getBooleanExtra(NotificationManager.EXTRA_BLOCKED_STATE, true)
                    if (NotifyRules.repostOnBlockChange(i.action == NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED,
                            i.action == NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED, blocked,
                            i.getStringExtra(NotificationManager.EXTRA_NOTIFICATION_CHANNEL_ID), CHANNEL_ID))
                        mainHandler.post { if (running === this@SessionService) refresh(force = true) }
                }
            }
            val f = android.content.IntentFilter().apply {
                addAction(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
                addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
            }
            try {
                // 1.2.24 C59-B2 (rev-vc71 NIT-6): never exported. 33+: RECEIVER_NOT_EXPORTED. 31-32 (minSdk 31) has no such
                // flag, so the receiver requires a sender permission no store app can hold (STATUS_BAR: signature|privileged,
                // system image only). Similar in effect to androidx ContextCompat's 31-32 path, which uses its own
                // signature permission <pkg>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION instead (C59-B3, rev-vc71b NIT-3).
                // system_server (uid 1000, the sender of these two actions) passes every permission check, so delivery is
                // expected unchanged. Not device-verified, 31-32 only: if a toggle from an OEM settings app is sent without
                // the system identity it won't arrive, and the next session change re-posts, as before.
                if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED)
                else registerReceiver(r, f, BLOCK_STATE_SENDER_PERMISSION, null)
                blockReceiver = r
            } catch (_: Exception) { } // no receiver: the next session change re-posts, as before
        } else if (!on) {
            blockReceiver?.let { try { unregisterReceiver(it) } catch (_: Exception) { } }
            blockReceiver = null
        }
    }

    /** 0.4 (P-9): Settings.appLock as read in onCreate; the manager's [SessionManager.notificationPrivate] wins once it exists. */
    private var startPrivate = true

    /** 0.4 (net04): a forward started / stopped changes the notification's forward count (main thread). */
    private val forwardListener: (String) -> Unit = { refresh() }

    private val listener = object : SessionListener {
        // The snapshot argument is ignored on purpose: refresh() reads the registry now, so a snapshot delivered late
        // (published on a worker before a newer one from the main thread) can never re-post a finished session.
        override fun onSessionsChanged(sessions: List<SessionInfo>) = refresh()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = this
        // 0.4 (P-9, net04): a service (re)started with no activity follows Settings.appLock before its first post, so a
        // locked app's notification never shows a host name (SessionManager starts from the same setting).
        startPrivate = try { com.lulabs.consolu.data.AppStores.get(this).settings.get().appLock } catch (_: Exception) { true }
        // rev-vc58 NIT-4 (C44-C): the channel is (re)created by goForeground itself, first thing, in the current language.
        // startForeground right away: a stop that races the start must never find a started-but-not-foreground FGS.
        goForeground()
        listen(true)
        watchBlockState(true) // 1.2.24 C59-B (fix87 item 6)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // Every startForegroundService needs a startForeground, even if the session already failed (fast NXDOMAIN).
        goForeground()
        listen(true)
        if (intent?.action == ACTION_DISCONNECT_ALL) SessionManager.get(this).closeAll()
        refresh()
        // Not sticky: if the process dies the sessions are gone too; nothing to restore without the UI.
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // specialUse has no time limit today; if a future Android adds one, end cleanly instead of crashing.
        SessionManager.get(this).closeAll()
        stopIfIdle(force = true)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(stopRunnable)
        mainHandler.removeCallbacks(trailingRefresh); throttle.onTrailingDone() // 1.2.24 C59-B (fix87 item 5)
        mainHandler.removeCallbacks(quietFlush) // 1.2.25 C60-B (fix88 item 10): the stop's own flush below says it
        throttle.flush(SystemClock.uptimeMillis())?.let { SessionManager.peek()?.fgsEvent(it) } // C59-B2 (rev-vc71 NIT-4)
        watchBlockState(false)
        listen(false)
        if (gate.onDestroy(liveCount())) nm()?.cancel(NOTIFICATION_ID)
        if (running === this) running = null
        super.onDestroy()
    }

    private fun nm(): NotificationManager? = getSystemService(NotificationManager::class.java)

    private fun sessionsNow(): List<SessionInfo> = SessionManager.get(this).sessions()

    private fun liveCount(): Int = SessionManager.peek()?.sessions()?.count { it.isLive } ?: 0

    private fun listen(on: Boolean) {
        if (on == listening) return
        listening = on
        if (on) {
            val m = SessionManager.get(this)
            m.addListener(listener)
            m.forwards.addListener(forwardListener)
        } else {
            SessionManager.peek()?.let { m -> m.removeListener(listener); m.forwards.removeListener(forwardListener) }
        }
    }

    /** Re-post with the sessions as they are NOW, or schedule the stop when none is live. Main thread. */
    internal fun refresh(force: Boolean = false) {
        val all = sessionsNow()
        when (gate.onChange(all.count { it.isLive })) {
            FgsGate.Action.UPDATE -> {
                mainHandler.removeCallbacks(stopRunnable)
                // 1.2.24 C59-B (fix87 item 5): a drop storm asked for more than Android's 5 updates / s (its "Shedding
                // notify … rate limit" lines) — sooner asks fold into one trailing re-post of the newest state
                val now = SystemClock.uptimeMillis()
                throttle.summary(now)?.let { SessionManager.peek()?.fgsEvent(it) }
                val d = throttle.ask(now, force)
                when (d) {
                    NotifyThrottle.Decision.POST -> {
                        if (throttle.trailingPending) { mainHandler.removeCallbacks(trailingRefresh); throttle.onTrailingDone() }
                        nm()?.notify(NOTIFICATION_ID, build(all))
                        throttle.onPosted(now)
                        gate.onPosted(now)
                    }
                    NotifyThrottle.Decision.DEFER -> mainHandler.postDelayed(trailingRefresh, throttle.delayMs(now))
                    NotifyThrottle.Decision.JOINED -> {}
                }
                // 1.2.25 C60-B (fix88 item 10): a folded update (re)arms the storm-over flush (QUIET_MS after the last one)
                if (d != NotifyThrottle.Decision.POST) { mainHandler.removeCallbacks(quietFlush); mainHandler.postDelayed(quietFlush, NotifyThrottle.QUIET_MS) }
            }
            FgsGate.Action.STOP -> scheduleStop()
            FgsGate.Action.NONE -> {}
        }
    }

    internal fun requestStop() {
        if (gate.onStopRequested(liveCount()) == FgsGate.Action.STOP) scheduleStop()
    }

    private fun scheduleStop() {
        mainHandler.removeCallbacks(stopRunnable)
        mainHandler.postDelayed(stopRunnable, gate.stopDelayMs(SystemClock.uptimeMillis()))
    }

    /**
     * The (delayed) stop: if a session went live during the dwell, stay and re-post instead. Otherwise leave the
     * foreground with REMOVE, cancel the id ourselves too (RC3-01: some builds keep a just-posted FGS notification),
     * stop listening (no plain notify() may follow) and stop this start id; the manager sweeps once more later.
     */
    private fun stopIfIdle(force: Boolean = false) {
        mainHandler.removeCallbacks(stopRunnable)
        if (!force && !gate.shouldStopNow(liveCount())) { refresh(); return }
        gate.onStopped()
        mainHandler.removeCallbacks(trailingRefresh); throttle.onTrailingDone() // 1.2.24 C59-B: no update after the stop
        mainHandler.removeCallbacks(quietFlush) // 1.2.25 C60-B (fix88 item 10)
        throttle.flush(SystemClock.uptimeMillis())?.let { SessionManager.peek()?.fgsEvent(it) } // C59-B2 (rev-vc71 NIT-4)
        listen(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        SessionManager.peek()?.fgsEvent(if (force) "stopped forced" else "stopped") // 0.3 conn03 (RC11-X02)
        nm()?.cancel(NOTIFICATION_ID)
        // A newer start (e.g. a new session opened meanwhile) keeps the service: its onStartCommand re-enters the foreground.
        // F4-NIT-10 (fix4-rf): no start id yet (0) = between onCreate and the first onStartCommand; a bare stopSelf() there
        // would tear the service down with a startForegroundService() start still pending (the "did not then call
        // Service.startForeground()" crash). Do nothing: that onStartCommand goes foreground, refreshes and stops through
        // the gate itself.
        if (lastStartId != 0) stopSelfResult(lastStartId)
        sweep(applicationContext, now = false)
    }

    private fun goForeground() {
        createChannel() // rev-vc58 NIT-4: before the gate (onCreate relied on it running first), same as before
        if (!gate.onStart()) return
        startForeground(NOTIFICATION_ID, build(sessionsNow()), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        gate.onPosted(SystemClock.uptimeMillis())
        SessionManager.peek()?.fgsEvent("foreground") // 0.3 conn03 (RC11-X02): ConsoluConn shows the FGS really started
    }

    /**
     * rev-vc58 NIT-4 (C44-C): called on every goForeground, not just once. createNotificationChannel with an existing id
     * is allowed and updates the channel's NAME and DESCRIPTION; on an update the system ignores the app's importance
     * (it may only be lowered, and only if the user hasn't set it), sound, vibration and badge, so whatever the user chose
     * there stays. So the name in system settings follows the current app language from the next connection / foreground
     * start (every onStartCommand) on. Before, it returned early once the channel existed: the name stayed in the first
     * run's language forever. (Wording per rev-vc58b NIT-B, 1.2.12 C45-B.)
     */
    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val t = com.lulabs.consolu.ui.settings.AppText.context(this)
        val ch = NotificationChannel(CHANNEL_ID, t.getString(R.string.core_channel_sessions), NotificationManager.IMPORTANCE_LOW).apply {
            description = t.getString(R.string.core_channel_sessions_desc)
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(ch)
    }

    /**
     * 1.2.11 fix67 (C44-B): the notification's text in the app's CURRENT language at the moment it is (re)built
     * ([com.lulabs.consolu.ui.settings.AppText]). API 33+ already gave the service the per-app language; on API 31–32
     * the service's own resources stayed in the system language (the documented LanguagePrefs limitation, now gone for
     * the notification's text; the channel's name follows from the next foreground start, see [createChannel]).
     * rev-vc58 NIT-3a (C44-C): looked up ONCE per rebuild — build() sets it first thing and stateLabel reads the same
     * one (main thread only: refresh / goForeground), so one notification can never mix two languages and a rebuild
     * costs one LocaleManager call instead of ~10–15.
     */
    private var tx: android.content.Context = this

    private fun build(all: List<SessionInfo>): Notification {
        tx = com.lulabs.consolu.ui.settings.AppText.context(this)
        val sessions = all.filter { it.isLive }
        val n = sessions.size
        // 1.0 fix44 (review-ux-vc42 UX42-2 / fix43 R4): after `exit` a lease (Files, a transfer, a listening forward) can keep
        // the connection — the title says the shell ended, and still that a connection is open (EndedShell.title).
        val ended = sessions.count { it.state == SessionState.CONNECTED && it.shellEnded }
        val sessionsTitle = if (n == 1) tx.getString(R.string.core_notif_title_one) else tx.getString(R.string.core_notif_title_many, n)
        // RC3-01: never claim "1 session" when none is live (the mandatory startForeground of a start that came late).
        val title = when (com.lulabs.consolu.ui.sessions.EndedShell.title(n, ended)) {
            com.lulabs.consolu.ui.sessions.EndedShell.Title.NONE -> tx.getString(R.string.term_notif_none)
            com.lulabs.consolu.ui.sessions.EndedShell.Title.SESSIONS -> sessionsTitle
            com.lulabs.consolu.ui.sessions.EndedShell.Title.CONNECTIONS_ENDED -> Fmt.plural(tx, R.plurals.p10x_notif_title_ended, n, n)
            com.lulabs.consolu.ui.sessions.EndedShell.Title.SESSIONS_SOME_ENDED ->
                sessionsTitle + tx.getString(R.string.cl_sep) + Fmt.plural(tx, R.plurals.p10x_notif_title_some_ended, ended, ended)
        }
        val reconnecting = sessions.firstOrNull { it.state == SessionState.RECONNECTING }
        // 0.4 (P-9, net04): while the app lock is on, counts only — no host name in the title, text or expanded list.
        val countsOnly = SessionManager.peek()?.notificationPrivate ?: startPrivate
        val forwards = SessionManager.peek()?.forwardCount() ?: 0
        val fwdText = if (forwards > 0) Fmt.plural(tx, R.plurals.cn_notif_forwards, forwards, forwards) else null
        val sep = tx.getString(R.string.cl_sep)
        val text: String
        val big: String
        if (countsOnly) {
            val nRe = sessions.count { it.state == SessionState.RECONNECTING }
            text = listOfNotNull(
                if (nRe > 0) Fmt.plural(tx, R.plurals.cn_notif_reconnecting_n, nRe, nRe) else null, fwdText,
            ).joinToString(sep)
            big = text
        } else {
            val names = if (reconnecting != null) tx.getString(R.string.core_notif_reconnecting, reconnecting.host.displayName)
                else sessions.joinToString(sep) { it.host.displayName }
            text = listOfNotNull(names.ifEmpty { null }, fwdText).joinToString(sep)
            big = (sessions.map { it.host.displayName + "  " + stateLabel(it) } + listOfNotNull(fwdText)).joinToString("\n")
        }

        // fix6 / RC4-04 (MainActivity is singleTop now, no longer singleTask): CLEAR_TOP | SINGLE_TOP reuses the one Hosts
        // screen (onNewIntent → Sessions tab, or the workspace when exactly one session is live) instead of stacking a
        // second one on top of the workspace; ACTION_MAIN + CATEGORY_LAUNCHER make it the launcher's intent, so a task
        // that this tap created (after the task was swiped away) is still the one the launcher icon brings back.
        // 0.3 C06 (nav03 REQUEST 1): NEW_TASK only, no CLEAR_TOP. A live task comes back to the front exactly as it was
        // left (like the launcher icon), so an editor with unsaved changes above the workspace is never finished
        // without its discard question. Only a fresh task (the old one was swiped away) starts Hosts, which then reads
        // EXTRA_OPEN_SESSIONS (Sessions tab, or the workspace when exactly one session is live).
        val open = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(this, LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_OPEN_SESSIONS, true)
        val openPi = PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val discPi = PendingIntent.getService(
            this, 2, Intent(this, SessionService::class.java).setAction(ACTION_DISCONNECT_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val icon = Icon.createWithResource(this, R.drawable.core_ic_stat_session)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.core_ic_stat_session)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(big))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(icon, tx.getString(R.string.core_notif_action_open), openPi).build())
            .addAction(Notification.Action.Builder(icon, tx.getString(R.string.core_notif_action_disconnect_all), discPi).build())
            .build()
    }

    private fun stateLabel(s: SessionInfo): String = when (s.state) {
        // fix44 (UX42-2 / SEC42-2): an ended shell's row says so — ○ when nothing but the lease is left, ● while one of
        // its forwards still listens (EndedShell.dotOff); the list's forwards line (cn_notif_forwards) stays as it was.
        SessionState.CONNECTED -> if (!s.shellEnded) "●" else {
            val listening = try {
                SessionManager.peek()?.forwards?.list(s.id)?.count { it.state == com.lulabs.consolu.core.fwd.ForwardState.LISTENING } ?: 0
            } catch (e: RuntimeException) { 0 }
            val look = com.lulabs.consolu.ui.sessions.EndedShell.look(true, true, listening)
            (if (com.lulabs.consolu.ui.sessions.EndedShell.dotOff(look)) "○" else "●") + " " + tx.getString(R.string.p10x_notif_row_shell_ended)
        }
        SessionState.CONNECTING, SessionState.RECONNECTING -> "…"
        SessionState.DISCONNECTED, SessionState.FAILED -> "○" // filtered out above; kept for exhaustiveness
    }
}
