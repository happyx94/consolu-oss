package com.lulabs.consolu.ui.files

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.RemoteFs
import com.lulabs.consolu.core.sftp.SftpClient
import com.lulabs.consolu.core.sftp.SftpRoot
import com.lulabs.consolu.core.sftp.TransferJob
import com.lulabs.consolu.core.sftp.TransferState
import com.lulabs.consolu.core.sftp.TransferStatus
import com.lulabs.consolu.core.sftp.Transfers
import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.service.FailureCause
import com.lulabs.consolu.service.LeaseListener
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionLease
import com.lulabs.consolu.service.SessionManager
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.common.Bg
import com.lulabs.consolu.ui.files.model.HostPrefs
import com.lulabs.consolu.ui.files.model.RootProbe
import com.lulabs.consolu.ui.files.model.SpeedMeter
import com.lulabs.consolu.ui.port.Backend
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/*
 * Consolu 0.2 Files (lane files-ui): the process-wide hub behind every Files screen. It outlives activities:
 *  - one [Conn] per session: a [SessionLease] ("files") that keeps the SSH connection while Files or a transfer needs
 *    it, the SFTP client (subsystem "sftp" over SessionManager.openRaw) and, when asked, the root client
 *    (`sudo -n sftp-server` via SftpRoot). Reconnect (LeaseListener.onReconnected) re-opens both and tells the queue.
 *  - the one [Transfers] queue (lane sftp-core). Root jobs run under "<sessionId>#root" so they use the root client.
 *  - per-host view prefs (pins, hidden, sort, grid, last folder) and the Share cache.
 * Everything here runs on the main thread except the blocking SFTP calls, which go through [Bg].
 */
object FilesHub {
    enum class Phase { OPENING, OPEN, LOST, ENDED, FAILED }

    /** Main-thread callbacks for one screen. */
    fun interface ConnListener { fun onConn(c: Conn) }

    class Conn internal constructor(val sessionId: String) {
        @Volatile var phase = Phase.OPENING; internal set
        @Volatile internal var fs: SftpClient? = null
        @Volatile internal var root: SftpClient? = null
        /** Plain reason for FAILED (server text), and whether the server refused the sftp subsystem. */
        var failure: String? = null; internal set
        var noSftp = false; internal set
        /** `sudo -n true` result for this connection (null = not asked yet). */
        var rootProbe: Boolean? = null; internal set
        /**
         * 1.2.23 C57-B (scope b): the last root probe on THIS connection got no answer (exec timeout / signal: a hung
         * sudo). Not a "no": the row stays enabled (NO_ANSWER) and Files doesn't re-probe by itself on every change.
         */
        var rootNoAnswer = false; internal set
        /** 1.2.23 C57-B (rev-vc69 NIT-1): the probe in flight (its callbacks) and the generation it started at. */
        internal var probeWaiters: ArrayList<(Boolean) -> Unit>? = null
        internal var probeGen = -1
        /** 1.2.23 C57-B (rev-vc69 NIT-1): the root open in flight (its callbacks) and the generation it started at. */
        internal var rootOpenWaiters: ArrayList<(String?) -> Unit>? = null
        internal var rootOpenGen = -1
        var home: String? = null; internal set
        /** The user chose "Browse as root" and the root client should be (re)opened. */
        var rootWanted = false; internal set
        internal var lease: SessionLease? = null
        internal val listeners = ArrayList<ConnListener>()
        internal var opening = false
        /**
         * 1.2.19 C53-B (phone F1, 1.2.18): the open generation. [reopen] / [lost] / [end] bump it (and clear [opening]);
         * every SFTP / root open and root probe remembers the value it started with, and an answer from an older one (it
         * ran on a connection that has since dropped) closes its own channel / client and changes nothing here. Before,
         * such a late failure called lost() after the newer open had set OPEN: the good client closed, the phase stayed
         * LOST with no reconnect to come, and editor + Files showed "Reconnecting…" until the screen re-attached.
         */
        internal var openGen = 0
        internal var reopenTries = 0
        /** 1.2.20 C54-B (rev-vc66b NIT-2): when the current SFTP client finished opening (SystemClock.elapsedRealtime). */
        internal var openedAtMs = 0L
        /**
         * 1.2.21 C55-B (BUG-1): the connection epoch (SessionLease.epoch) the current SFTP client was opened on. A close
         * counts toward the quiet re-open cap only when the session is still CONNECTED on this same epoch once the close
         * settled (FilesOpenGen.closeVerdict) — a dropped connection never does, however many drops come.
         */
        internal var openedEpoch = -1
        /** 1.2.21 C55-B (scope e): quiet re-opens of this Conn so far (log counter only; never reset). */
        internal var quietReopens = 0
        /**
         * 1.2.20 C54-B (scope g): the session as the registry last described it when it ended (onEnded's info), kept here so
         * the editor can still say why a Reconnect failed after the registry dropped the session.
         */
        var endedInfo: SessionInfo? = null; internal set
        internal var releaseQueued: Runnable? = null

        fun client(asRoot: Boolean): RemoteFs? = (if (asRoot) root else fs)?.takeIf { it.isOpen }
        val rootOpen: Boolean get() = root?.isOpen == true
        val isOpen: Boolean get() = phase == Phase.OPEN && fs?.isOpen == true
    }

    private val main = Handler(Looper.getMainLooper())
    private val conns = ConcurrentHashMap<String, Conn>()
    private lateinit var app: Context
    private val sm: SessionManager get() = Backend.sessions(app)

    const val ROOT_SUFFIX = "#root"
    fun queueId(sessionId: String, asRoot: Boolean) = if (asRoot) sessionId + ROOT_SUFFIX else sessionId
    fun baseId(queueId: String) = queueId.removeSuffix(ROOT_SUFFIX)

    /** The queue (lane sftp-core). A null / closed client = WAITING_FOR_CONNECTION until [Transfers.connectionAvailable]. */
    val transfers: Transfers by lazy {
        Transfers(clientFor = { id ->
            val c = conns[baseId(id)]
            if (c == null) null else if (id.endsWith(ROOT_SUFFIX)) c.root?.takeIf { it.isOpen } else c.fs?.takeIf { it.isOpen }
        }).also { q -> q.addListener { list -> main.post { onTransfers(list) } } }
    }

    // ------------------------------------------------------------------------------------------------ sessions
    fun init(ctx: Context) {
        if (!::app.isInitialized) {
            app = ctx.applicationContext
            Backend.init(app)
            Bg.run({ ShareCache.sweep(app, maxAgeMs = 24L * 3600_000) }) { }
            // fix10 NIT-2-05: a crash / process death mid-transfer left its document grant persisted; no job of this
            // (new) process can need one yet, so release them all (SafGrants holds nothing at this point).
            Bg.run({ SafGrants.releaseOrphans(app) }) { }
        }
    }

    fun session(ctx: Context, sessionId: String): SessionInfo? { init(ctx); return sm.session(sessionId) }
    fun liveSessions(ctx: Context): List<SessionInfo> { init(ctx); return sm.sessions().filter { it.isLive } }

    /** Attach a screen to [sessionId]: starts (or reuses) the connection's SFTP client; [l] hears every change. */
    fun attach(ctx: Context, sessionId: String, l: ConnListener): Conn {
        init(ctx)
        // fix19 (RC18-E04): ENDED is final for a Conn. When the same session id is CONNECTED again (a Retry on the
        // terminal's failed / disconnected card reuses the id), a screen attaching now gets a fresh Conn instead of the
        // dead one; screens still holding the old one keep it until they detach (releaseIfIdle removes only its own entry).
        conns[sessionId]?.let { old ->
            if (old.phase == Phase.ENDED && sm.session(sessionId)?.state == SessionState.CONNECTED) conns.remove(sessionId, old)
        }
        val c = conns.getOrPut(sessionId) { Conn(sessionId) }
        c.releaseQueued?.let { main.removeCallbacks(it) }; c.releaseQueued = null
        if (l !in c.listeners) c.listeners.add(l)
        ensure(c)
        return c
    }

    fun detach(c: Conn, l: ConnListener) {
        c.listeners.remove(l)
        queueRelease(c)
    }

    /**
     * files10 (1.0, dev-emu-vc34): files open in the editor right now. Only Files screens (FilesActivity) and editor
     * tabs (one listener each, ui/edit EditorActivity / EditSession) attach here, so every other listener is an open
     * editor tab. The file sheet shows 「Open in new tab」 when this is > 0. Main thread.
     */
    fun editorTabsOpen(): Int = conns.values.sumOf { c -> c.listeners.count { it !is FilesActivity } }

    /** Pull-to-refresh / "Try again" after FAILED or a dead client. */
    fun retry(c: Conn) {
        if (c.phase == Phase.ENDED) return
        c.reopenTries = 0
        if (c.phase == Phase.FAILED) { c.phase = Phase.OPENING; c.failure = null; c.noSftp = false; notify(c) }
        ensure(c)
    }

    private fun ensure(c: Conn) {
        if (c.phase == Phase.ENDED) return
        if (c.lease?.isActive != true) {
            val lease = sm.acquireLease(c.sessionId, "files")
            if (lease == null) { end(c); return }
            c.lease = lease
            lease.setListener(object : LeaseListener {
                override fun onReconnected(sessionId: String, epoch: Int) { reopen(c) }
                override fun onConnectionLost(sessionId: String) { lost(c) }
                override fun onEnded(sessionId: String, info: SessionInfo?) {
                    // C54-B (scope g): keep the reason before the registry may forget the session
                    c.endedInfo = info ?: sm.session(c.sessionId)
                    end(c)
                }
            })
        }
        if (c.fs?.isOpen == true) { if (c.phase != Phase.OPEN) { c.phase = Phase.OPEN; notify(c) }; return }
        val s = sm.session(c.sessionId)
        when {
            s == null || !s.isLive -> end(c)
            s.state == SessionState.CONNECTED -> openFs(c)
            else -> { if (c.phase != Phase.LOST) { c.phase = Phase.LOST; notify(c) } } // CONNECTING / RECONNECTING: onReconnected opens
        }
    }

    private fun openFs(c: Conn) {
        if (c.opening || c.phase == Phase.ENDED) return
        c.opening = true
        val gen = c.openGen // C53-B (F1): this open's generation; a newer reopen / lost / end makes its answer stale
        val ep = c.lease?.epoch ?: -1 // C55-B (BUG-1): the connection this open runs on
        if (c.phase != Phase.OPEN) { c.phase = Phase.OPENING; notify(c) }
        sm.openRaw(c.sessionId, RawChannelRequest.Subsystem("sftp")) { raw, fail ->
            if (FilesOpenGen.stale(gen, c.openGen)) { try { raw?.close() } catch (_: Exception) { }; return@openRaw }
            if (raw == null) {
                c.opening = false
                when {
                    c.phase == Phase.ENDED -> {}
                    fail?.reason == FailureCause.CONNECTION_DROPPED -> lost(c)
                    // C55-B (BUG-1): an open that failed while the connection dropped (any reason) is a drop, not FAILED
                    droppedSince(c, ep) -> lost(c)
                    else -> {
                        c.phase = Phase.FAILED
                        // RC9-E16: a refused open (MaxSessions used up) is not "no SFTP on this server"
                        c.noSftp = fail?.netCode == "channel_failed"
                        c.failure = failText(fail)
                        notify(c)
                    }
                }
                return@openRaw
            }
            Bg.run({
                val cl = SftpClient.start(raw)
                val home = try { cl.home() } catch (e: FsException) { null }
                cl to home
            }) { r ->
                if (FilesOpenGen.stale(gen, c.openGen)) { // C53-B (F1): superseded while the client started
                    r.getOrNull()?.first?.let { try { it.close() } catch (_: Exception) { } }
                    try { raw.close() } catch (_: Exception) { }
                    return@run
                }
                c.opening = false
                val v = r.getOrNull()
                if (v == null) {
                    try { raw.close() } catch (_: Exception) { }
                    if (c.phase == Phase.ENDED) return@run
                    val e = r.exceptionOrNull()
                    if (e is FsException && e.error == FsError.CONNECTION_LOST) { lost(c); return@run }
                    if (droppedSince(c, ep)) { lost(c); return@run } // C55-B (BUG-1): the start died with its connection
                    c.phase = Phase.FAILED; c.failure = e?.message; notify(c)
                    return@run
                }
                val (cl, home) = v
                if (c.phase == Phase.ENDED) { cl.close(); return@run }
                c.fs = cl
                if (home != null) c.home = home
                // C54-B (rev-vc66b NIT-2): the quiet re-open count is NOT reset here any more — only once a client stayed
                // open FilesOpenGen.STABLE_MS (clientClosed), on a reconnect (reopen) or on Try again (retry)
                c.openedAtMs = SystemClock.elapsedRealtime()
                c.openedEpoch = ep
                cl.setOnClosed { err -> main.post { clientClosed(c, cl, err) } }
                // C55-B (BUG-1): a client whose channel already ended (its connection lived ~0.1 s) is never announced as
                // OPEN — an editor would start its open on it and fail at once; the posted clientClosed decides what follows
                if (!cl.isOpen) return@run
                c.phase = Phase.OPEN
                transfers.connectionAvailable(c.sessionId)
                if (c.rootWanted && !c.rootOpen) openRoot(c) { }
                notify(c)
            }
        }
    }

    private fun clientClosed(c: Conn, cl: SftpClient, err: FsError?) {
        if (c.fs !== cl) return
        c.fs = null
        if (c.phase == Phase.ENDED || err == null) return
        // 1.2.21 C55-B (BUG-1): the close is NOT judged now. The SFTP channel of a dropped connection ends a moment BEFORE
        // the registry says RECONNECTING (it records the drop first), so a drop used to read as "sftp-server exited while
        // SSH is fine" and count toward the cap. The verdict waits FilesOpenGen.CLOSE_SETTLE_MS (the old 400 ms re-open
        // delay): a drop has bumped the generation by then (lost / reopen / end → IGNORE, never counted), or the session is
        // no longer CONNECTED (→ LOST) or is on another connection (→ re-open, not counted). Only a close on the SAME,
        // still-CONNECTED connection counts: the 3rd quick one is a real sftp-server crash loop → FAILED (keeps closing).
        val livedMs = SystemClock.elapsedRealtime() - c.openedAtMs
        val ep = c.openedEpoch
        val gen = c.openGen
        c.phase = Phase.OPENING; notify(c)
        main.postDelayed({ closeSettled(c, gen, ep, livedMs) }, FilesOpenGen.CLOSE_SETTLE_MS)
    }

    /** C55-B (BUG-1): the delayed verdict of [clientClosed] (main thread). */
    private fun closeSettled(c: Conn, gen: Int, ep: Int, livedMs: Long) {
        val s = sm.session(c.sessionId)
        // C53-B2 (rev-vc66 NIT-1): a reconnect / re-attach that opened a client meanwhile owns the channel (clientHeld)
        val tries = FilesOpenGen.triesAfterClose(c.reopenTries, livedMs)
        val stale = FilesOpenGen.stale(gen, c.openGen); val ended = c.phase == Phase.ENDED
        val clientHeld = c.fs?.isOpen == true || c.opening; val connected = s?.state == SessionState.CONNECTED
        val same = FilesOpenGen.sameConnection(ep, c.lease?.epoch)
        val v = FilesOpenGen.closeVerdict(stale = stale, ended = ended, clientHeld = clientHeld, connected = connected, sameEpoch = same, triesAfter = tries)
        when (v) {
            // 1.2.22 C56-B (NIT-3): the reason word (ended / drop / stale / held), not "drop" for every ignored close
            FilesOpenGen.CloseVerdict.IGNORE -> connLog("files close s=${c.sessionId} verdict=${FilesOpenGen.ignoreWord(stale, ended, clientHeld, connected, same)}")
            FilesOpenGen.CloseVerdict.LOST -> { connLog("files close s=${c.sessionId} verdict=lost"); lost(c) }
            FilesOpenGen.CloseVerdict.REOPEN_UNCOUNTED -> {
                c.quietReopens++
                connLog("files reopen s=${c.sessionId} n=${c.quietReopens} counted=no tries=${c.reopenTries}")
                openFs(c)
            }
            FilesOpenGen.CloseVerdict.REOPEN -> {
                // The sftp-server ended on its own (or the channel failed) while SSH is fine: one quiet re-open.
                c.reopenTries = tries + 1
                c.quietReopens++
                connLog("files reopen s=${c.sessionId} n=${c.quietReopens} counted=yes tries=${c.reopenTries}")
                openFs(c)
            }
            FilesOpenGen.CloseVerdict.FAILED -> {
                // FAILED with the Files card's Try again (retry() resets the count) instead of re-opening every ~400 ms forever
                c.reopenTries = tries
                connLog("files keeps-closing s=${c.sessionId} tries=$tries reopens=${c.quietReopens}")
                c.openGen++; c.opening = false
                c.phase = Phase.FAILED; c.noSftp = false; c.failure = keepsClosingText(); notify(c)
            }
        }
    }

    /** C55-B (BUG-1): the session is no longer CONNECTED, or no longer on connection [ep] (an open on it died with it). */
    private fun droppedSince(c: Conn, ep: Int): Boolean {
        return sm.session(c.sessionId)?.state != SessionState.CONNECTED || !FilesOpenGen.sameConnection(ep, c.lease?.epoch)
    }

    private fun lost(c: Conn) {
        if (c.phase == Phase.ENDED) return
        c.openGen++; c.opening = false // C53-B (F1): an open in flight ran on the dropped connection
        c.fs?.let { try { it.close() } catch (_: Exception) { } }; c.fs = null
        c.root?.let { try { it.close() } catch (_: Exception) { } }; c.root = null
        c.phase = Phase.LOST
        notify(c)
    }

    private fun reopen(c: Conn) {
        if (c.phase == Phase.ENDED) return
        c.fs?.let { try { it.close() } catch (_: Exception) { } }; c.fs = null
        c.root?.let { try { it.close() } catch (_: Exception) { } }; c.root = null
        c.rootProbe = null
        c.rootNoAnswer = false // C57-B (scope b): a new connection gets a fresh probe
        c.openGen++; c.opening = false // C53-B (F1): the open in flight (if any) belongs to the old connection
        c.reopenTries = 0
        connLog("files reconnect s=${c.sessionId} reopens=${c.quietReopens}")
        openFs(c)
    }

    private fun end(c: Conn) {
        if (c.phase == Phase.ENDED) return
        c.phase = Phase.ENDED
        c.openGen++; c.opening = false // C53-B (F1)
        c.fs?.let { try { it.close() } catch (_: Exception) { } }; c.fs = null
        c.root?.let { try { it.close() } catch (_: Exception) { } }; c.root = null
        c.lease?.let { it.setListener(null); it.release() }; c.lease = null
        transfers.sessionClosed(c.sessionId)
        transfers.sessionClosed(c.sessionId + ROOT_SUFFIX)
        notify(c)
        if (c.listeners.isEmpty()) conns.remove(c.sessionId, c)
    }

    private fun notify(c: Conn) { for (l in ArrayList(c.listeners)) l.onConn(c) }

    /** 1.2.21 C55-B (scope e): one ConsoluConn line per quiet re-open / close verdict — session id + counters only (no host, user or path). */
    private fun connLog(msg: String) { try { Log.i(SessionManager.CONN_LOG_TAG, msg) } catch (_: Throwable) { } }

    /** No screen and no live job for this session: let the lease go (after a grace period, so rotation is free). */
    private fun queueRelease(c: Conn) {
        if (c.listeners.isNotEmpty()) return
        c.releaseQueued?.let { main.removeCallbacks(it) }
        val r = Runnable { c.releaseQueued = null; releaseIfIdle(c) }
        c.releaseQueued = r
        main.postDelayed(r, 20_000)
    }

    private fun releaseIfIdle(c: Conn) {
        if (c.listeners.isNotEmpty()) return
        val busy = transfers.jobs().any { it.isActive && baseId(it.sessionId) == c.sessionId }
        if (busy) return // re-checked when the queue goes idle ([onTransfers])
        c.fs?.let { try { it.close() } catch (_: Exception) { } }; c.fs = null
        c.root?.let { try { it.close() } catch (_: Exception) { } }; c.root = null
        c.lease?.let { it.setListener(null); it.release() }; c.lease = null
        conns.remove(c.sessionId, c)
    }

    /**
     * RC9-E16 (lane fix10b-core): the text a failed channel open shows (Files' failure card, "Couldn't browse as root: …").
     * A refused open (SshError.ChannelRefused, netCode "channel_refused": the server's MaxSessions is used up on this
     * connection) gets the plain, localized cn_err_channel_refused; anything else keeps the engine's message.
     */
    /** C54-B (rev-vc66b NIT-2): the Files failure text after the sftp-server closed right after start too many times. */
    private fun keepsClosingText(): String = com.lulabs.consolu.ui.settings.AppText.get(app, com.lulabs.consolu.R.string.fl_sftp_keeps_closing)

    private fun failText(fail: com.lulabs.consolu.service.ConnectFailure?): String? =
        if (fail?.netCode == "channel_refused") com.lulabs.consolu.ui.settings.AppText.get(app, com.lulabs.consolu.R.string.cn_err_channel_refused) else fail?.message

    // ------------------------------------------------------------------------------------------------ root
    /** Asks the server once per connection whether `sudo -n` works ("Browse as root" shows only then). */
    fun probeRoot(c: Conn, done: (Boolean) -> Unit) {
        c.rootProbe?.let { done(it); return }
        val gen = c.openGen // C53-B (F1 audit): a probe answered on the old connection isn't this connection's answer
        // 1.2.23 C57-B (rev-vc69 NIT-1): one probe per connection at a time — a second ask while it runs waits for the
        // same answer instead of starting another exec (a CHECKING tap used to start a second probe → two root opens)
        c.probeWaiters?.let { if (c.probeGen == gen) { it.add(done); return } }
        val waiters = arrayListOf(done)
        c.probeWaiters = waiters; c.probeGen = gen
        c.rootNoAnswer = false
        sm.exec(c.sessionId, RootProbe.COMMAND, 10_000) { out, _ ->
            // 1.2.24 C59-B (rev-vc70b NIT-1): a settling answer keeps its waiters until it is delivered, so a probeRoot in
            // the 400 ms window joins it instead of starting a second exec that the late block could mark "no answer"
            val settling = FilesOpenGen.probeSettles(out == null, out?.exitCode, out?.timedOut == true)
            if (!settling && c.probeWaiters === waiters) { c.probeWaiters = null; c.probeGen = -1 }
            // 1.2.23 C57-B (scope b): only a command that finished is an answer; a timeout (hung sudo) or a signal is
            // "no answer" — never stored as "no", which showed "needs passwordless sudo" for a server that never replied
            val answer = if (out == null) null else FilesOpenGen.probeAnswer(out.exitCode, out.timedOut, RootProbe.ok(out.exitCode, out.stdoutText()))
            val ok = answer == true // (answer != null → ok == answer)
            if (answer != null && !FilesOpenGen.stale(gen, c.openGen)) c.rootProbe = ok
            if (answer != null && !FilesOpenGen.stale(gen, c.openGen)) c.rootNoAnswer = false // 1.2.24 C59-B: a real answer wins
            // 1.2.23 C57-B2 (rev-vc70 NIT-1): a channel that closed with no exit code and no timeout (JSch closes the
            // channels of a dropping session before the session reads disconnected) settles like an outright failure
            val settle = FilesOpenGen.probeSettles(out == null, out?.exitCode, out?.timedOut == true)
            if (!settle && out != null && answer == null && !FilesOpenGen.stale(gen, c.openGen)) c.rootNoAnswer = true
            // 1.2.23 C57-B (scope f, rev-vc69 NIT-2 iii): an exec that failed outright (no output at all) is answered
            // CLOSE_SETTLE_MS later: a failure caused by a drop the registry hadn't recorded yet then reads as the drop
            // (C57-B2: + the closed-channel case; it is "no answer" only if the session is still CONNECTED by then)
            if (settle) main.postDelayed({
                if (c.probeWaiters === waiters) { c.probeWaiters = null; c.probeGen = -1 }
                if (out != null && answer == null && c.rootProbe == null && !FilesOpenGen.stale(gen, c.openGen) && sessionConnected(c)) c.rootNoAnswer = true
                for (w in ArrayList(waiters)) w(ok)
            }, FilesOpenGen.CLOSE_SETTLE_MS)
            else for (w in ArrayList(waiters)) w(ok)
        }
    }

    /** 1.2.23 C57-B (rev-vc69 NIT-2 iii): the SSH session under [c] is CONNECTED right now. */
    fun sessionConnected(c: Conn): Boolean {
        return sm.session(c.sessionId)?.state == SessionState.CONNECTED
    }

    /** Opens the root client; [done] gets null on success or the plain reason. */
    fun openRoot(c: Conn, then: (String?) -> Unit) {
        if (c.rootOpen) { c.rootWanted = true; then(null); return }
        val gen = c.openGen // C53-B (F1 audit): a root client from a dropped connection is never kept
        // 1.2.23 C57-B (rev-vc69 NIT-1): one root open per connection at a time — a second ask while it runs gets the same
        // answer (before: a second openRoot opened a second client and `c.root = cl` overwrote the first without closing it)
        c.rootOpenWaiters?.let { if (c.rootOpenGen == gen) { it.add(then); return } }
        val waiters = arrayListOf(then)
        c.rootOpenWaiters = waiters; c.rootOpenGen = gen
        val done: (String?) -> Unit = { err -> // every waiter gets the one answer
            if (c.rootOpenWaiters === waiters) { c.rootOpenWaiters = null; c.rootOpenGen = -1 }
            for (w in ArrayList(waiters)) w(err)
        }
        sm.openRaw(c.sessionId, SftpRoot.request()) { raw, fail ->
            if (raw == null) { done(failText(fail) ?: ""); return@openRaw }
            Bg.run({ SftpRoot.start(raw) }) { r ->
                if (FilesOpenGen.stale(gen, c.openGen)) {
                    r.getOrNull()?.let { try { it.close() } catch (_: Exception) { } }
                    try { raw.close() } catch (_: Exception) { }
                    // C54-B (rev-vc66 NIT-2): a distinct answer — callers retry quietly once the connection is OPEN again,
                    // instead of showing "Couldn't open the root channel: sudo -n" and stopping the editor's auto open
                    done(FilesOpenGen.ROOT_SUPERSEDED); notify(c) // the caller's state clears first; screens then see the current phase again
                    return@run
                }
                val cl = r.getOrNull()
                if (cl == null) {
                    try { raw.close() } catch (_: Exception) { }
                    c.rootWanted = false
                    notify(c)
                    done(r.exceptionOrNull()?.message ?: "")
                    return@run
                }
                if (c.phase == Phase.ENDED) { cl.close(); done(""); return@run }
                // 1.2.23 C57-B (rev-vc69 NIT-1): a live root client is never overwritten — an extra one is closed
                val held = c.root
                if (held != null && held !== cl && held.isOpen) {
                    try { cl.close() } catch (_: Exception) { }
                    try { raw.close() } catch (_: Exception) { }
                    c.rootWanted = true
                    done(null)
                    return@run
                }
                c.root = cl
                c.rootWanted = true
                cl.setOnClosed { _ -> main.post { if (c.root === cl) { c.root = null; rootClosed(c); notify(c) } } }
                transfers.connectionAvailable(c.sessionId + ROOT_SUFFIX)
                notify(c)
                done(null)
            }
        }
    }

    /**
     * fix10 NIT-2-08: the root sftp-server went away (sudo timeout, server exit, connection drop). When root mode is no
     * longer wanted nothing will reopen it, so its waiting root jobs fail now with a reason (retry after re-entering
     * root) instead of waiting silently forever. In root mode they keep waiting: the screen reopens root.
     */
    private fun rootClosed(c: Conn) {
        if (c.rootWanted) return
        val q = c.sessionId + ROOT_SUFFIX
        if (transfers.jobs().any { it.sessionId == q && it.isActive }) transfers.sessionClosed(q)
    }

    /** A short read-only helper command on the session (Docker chip). [done] gets stdout on success, null otherwise. */
    fun exec(c: Conn, command: String, timeoutMs: Long = 10_000, done: (String?) -> Unit) {
        sm.exec(c.sessionId, command, timeoutMs) { out, _ -> done(if (out != null && out.exitCode == 0) out.stdoutText() else null) }
    }

    /**
     * 0.3 editor (lane editor-host, additive): one command with the whole result (exit status, stdout, stderr, timeout and
     * truncation flags) for the save engine's checks; [done] on the main thread. Nothing here logs the output.
     */
    fun execFull(c: Conn, command: String, timeoutMs: Long,
                 done: (com.lulabs.consolu.service.ExecOutput?, com.lulabs.consolu.service.ConnectFailure?) -> Unit) {
        sm.exec(c.sessionId, command, timeoutMs, done)
    }

    /** Back to the login user. The root client stays only while root jobs still run. */
    fun leaveRoot(c: Conn) {
        c.rootWanted = false
        val busy = transfers.jobs().any { it.isActive && it.sessionId == c.sessionId + ROOT_SUFFIX }
        if (!busy) { c.root?.let { try { it.close() } catch (_: Exception) { } }; c.root = null }
        notify(c)
    }

    // ------------------------------------------------------------------------------------------------ transfers
    /**
     * fix20-host (RC19-P01): the editor reports a save / backup restore (main thread) so Files screens of the same host
     * reload the folder that holds the file (row + sheet show the new size and time). Rule: FilesFollow.refreshAfterSave.
     * Paths only — never content.
     */
    private val savedObservers = ArrayList<(hostId: String, paths: List<String>) -> Unit>()

    fun observeSaved(cb: (hostId: String, paths: List<String>) -> Unit): () -> Unit {
        savedObservers.add(cb)
        return { savedObservers.remove(cb) }
    }

    fun notifySaved(hostId: String, paths: List<String>) {
        for (cb in ArrayList(savedObservers)) cb(hostId, paths)
    }

    private val meters = HashMap<String, SpeedMeter>()
    private val observers = ArrayList<(List<TransferState>) -> Unit>()
    var lastTransfers: List<TransferState> = emptyList(); private set

    fun enqueue(jobs: List<TransferJob>): List<String> = transfers.enqueueAll(jobs)

    /** Main-thread observer; returns the unsubscribe call. Called at once with the current list. */
    fun observeTransfers(cb: (List<TransferState>) -> Unit): () -> Unit {
        observers.add(cb)
        val now = transfers.jobs()
        lastTransfers = now
        cb(now)
        return { observers.remove(cb) }
    }

    fun speed(id: String): SpeedMeter? = meters[id]

    private fun onTransfers(list: List<TransferState>) {
        lastTransfers = list
        val now = System.currentTimeMillis()
        val ids = HashSet<String>()
        for (s in list) {
            ids.add(s.id)
            if (s.status == TransferStatus.RUNNING) meters.getOrPut(s.id) { SpeedMeter() }.sample(now, s.doneBytes)
        }
        meters.keys.retainAll(ids)
        for (o in ArrayList(observers)) o(list)
        // A screen-less session whose last job just ended can let its lease go now.
        for (c in conns.values) if (c.listeners.isEmpty() && c.releaseQueued == null) releaseIfIdle(c)
        // A root client kept only for its jobs closes once they are done.
        for (c in conns.values) if (!c.rootWanted && c.root != null &&
            list.none { it.isActive && it.sessionId == c.sessionId + ROOT_SUFFIX }) {
            c.root?.let { try { it.close() } catch (_: Exception) { } }; c.root = null
        }
    }

    // ------------------------------------------------------------------------------------------------ prefs
    private const val PREFS = "consolu_files"

    fun prefs(ctx: Context, hostId: String): HostPrefs =
        HostPrefs.decode(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(prefsKey(hostId), null))

    fun savePrefs(ctx: Context, hostId: String, p: HostPrefs) {
        // 1.2.18 C52-B (rev-vc64 NIT-2): a Files screen left open for a deleted host (its Undo window over, forgetPrefs
        // done) never writes `host.<id>` back on its next onPause; saved, held (Undo window) and quick-connect hosts do.
        // C52-B2: a quick connect = HostGoneGuard.isQuick (a saved host's id can start with "quick-").
        if (!FilesPrefsRules.maySave(hostId, com.lulabs.consolu.ui.edit.recent.RecentStore.knownHostIds(ctx),
                com.lulabs.consolu.service.HostGoneGuard::isHeld, com.lulabs.consolu.service.HostGoneGuard::isQuick)) return
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(prefsKey(hostId), p.encode()).apply()
    }

    @Volatile private var swept = false

    /**
     * 1.2.18 C52-B (fix78e open item): once per process at app start (Backend's init hooks), the Files settings of hosts
     * that no longer exist go — a process killed inside a delete's Undo window, or keys 1.2.17 and older wrote back after
     * a delete. Nothing goes while the hosts file can't be read reliably (knownHostIds null), and never a quick connect's
     * or a held host's key ([FilesPrefsRules.orphanIds]).
     * C52-B2 (rev-vc65 NIT-2): nor while the host list is empty, a `hosts.json.corrupt-*` copy exists (the process after
     * a damaged file was set aside sees no file → an empty list), or the hosts file wasn't a clean read.
     */
    fun sweepOrphans(ctx: Context) {
        if (swept) return
        swept = true
        try {
            val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val known = com.lulabs.consolu.ui.edit.recent.RecentStore.knownHostIds(ctx)
            val hs = com.lulabs.consolu.ui.port.Backend.stores(ctx).hosts
            val hostsFile = hs.file
            val setAside = FilesPrefsRules.hasSetAside(hostsFile.parentFile?.list()?.toList() ?: emptyList(), hostsFile.name)
            val cleanRead = hs.lastLoadProblem == null && hs.readOnlyReason == null && hostsFile.isFile
            val gone = FilesPrefsRules.orphanIds(sp.all.keys, known,
                com.lulabs.consolu.service.HostGoneGuard::isHeld, setAside = setAside, cleanRead = cleanRead)
            if (gone.isEmpty()) return
            val e = sp.edit()
            for (id in gone) e.remove(prefsKey(id))
            e.apply()
        } catch (_: Throwable) { }
    }

    /**
     * 1.2.17 fix78e: a deleted host's Files settings (show hidden files, sort, list/grid, last folder, pins + labels) go
     * with it — called from HostUndo.finalize once its Undo window ends unused (Undo keeps them).
     */
    fun forgetPrefs(ctx: Context, hostId: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(prefsKey(hostId)).apply()
    }

    /** The per-host key in [PREFS] (one place for prefs / savePrefs / forgetPrefs). */
    internal fun prefsKey(hostId: String): String = "host.$hostId"

    fun shareDir(ctx: Context): File = File(ctx.cacheDir, ShareCache.DIR)
}
