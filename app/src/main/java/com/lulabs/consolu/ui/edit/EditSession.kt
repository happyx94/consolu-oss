package com.lulabs.consolu.ui.edit

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.lulabs.consolu.core.edit.Exec
import com.lulabs.consolu.core.edit.ExecOutcome
import com.lulabs.consolu.core.edit.Execs
import com.lulabs.consolu.core.edit.Opened
import com.lulabs.consolu.core.edit.SaveEngine
import com.lulabs.consolu.core.sftp.RemoteFs
import com.lulabs.consolu.ui.files.FilesHub
import com.lulabs.consolu.ui.kit.Stage
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/*
 * Consolu 0.3 "Edit" (lane editor-host): one open file on one live session — the seam editor-save builds on
 * (the design notes §7). The screen ([EditorActivity]) owns the views; this owns the connection, the save engine
 * and the background executor. Nothing here logs file content.
 *
 *  - [engine] is rebuilt whenever the RemoteFs changes (a reconnect re-opens the SFTP client) or the channel switches
 *    (user ↔ root, D-11). Reading it with no open client throws IOException (SaveEngine maps that to CONNECTION_LOST).
 *  - [io] = ONE background thread per open file, so an open, a save and a restore never race each other. Results are
 *    posted on the main thread; after [close] they are dropped.
 *  - [opened] = the current baseline; [onBaseline] replaces it (after Saved / restore / reload-from-server) and tells
 *    the screen, which sends `markSaved` and refreshes its chips.
 *
 * Config changes recreate the activity (theme / language), so the mutable part lives in [EditState], which the screen
 * hands from the old instance to the new one ([EditorActivity] retains it with the WebView). A recreate never closes the
 * session; only a real finish does.
 */
class EditSession internal constructor(
    val act: Activity,
    val stage: Stage,
    val sessionId: String,
    val hostId: String,
    val hostLabel: String,
    val path: String,
    asRootInitial: Boolean,
    internal val state: EditState,
) {
    /** Public seam constructor (§7). */
    constructor(act: Activity, stage: Stage, sessionId: String, hostId: String, hostLabel: String, path: String, asRoot: Boolean) :
        this(act, stage, sessionId, hostId, hostLabel, path, asRoot, EditState(sessionId))

    init { if (state.asRoot == null) state.asRoot = asRootInitial }

    /** The root channel writes (Files "Browse as root", or D-11 picked it because the login user can't write). */
    var asRoot: Boolean
        get() = state.asRoot == true
        set(v) { state.asRoot = v }

    /**
     * The save engine over the live clients: the login user's client plus the root client when it is open (SaveEngine
     * picks the channel per call from Opened.viaRoot / open(viaRoot)). Reading it with no open client throws IOException.
     */
    val engine: SaveEngine
        get() {
            val c = state.conn ?: throw IOException("Not connected")
            val fs = c.client(false) ?: throw IOException("Not connected")
            val root = c.client(true)
            synchronized(state) {
                val cached = state.engine
                if (cached != null && state.engineFs === fs && state.engineRoot === root) return cached
                val e = SaveEngine(fs, state.exec, state.home ?: "", state.loginUser, rootFs = root)
                state.engine = e; state.engineFs = fs; state.engineRoot = root
                return e
            }
        }

    /** Current baseline. Valid once the file has opened ([isOpened]). */
    var opened: Opened
        get() = state.opened ?: throw IllegalStateException("not opened yet")
        set(v) { state.opened = v }

    val isOpened: Boolean get() = state.opened != null

    /** "nginx", "YAML", … (shown as the language chip and in Review's hunk headers). */
    val langLabel: String get() = state.lang.label

    /** Runs [work] on this file's single background thread, then [done] on the main thread; no-op after [close]. */
    fun <T> io(work: () -> T, done: (Result<T>) -> Unit) {
        if (state.closed) return
        try {
            state.executor.execute {
                val r = try { Result.success(work()) } catch (t: Throwable) { Result.failure(t) }
                MAIN.post { if (!state.closed) { val a = around; if (a != null) a { done(r) } else done(r) } }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { /* closed meanwhile */ }
    }

    /** tabs05: the editor screen runs this file's answers with its tab in context (several files share one screen). */
    internal var around: ((() -> Unit) -> Unit)? = null

    /** New baseline (editor-save after a save / restore): the screen sends `markSaved` and refreshes its chips. */
    fun onBaseline(o: Opened) {
        state.opened = o
        state.listener?.onBaseline(o)
        // fix20-host (RC19-P01): every baseline change follows a change on the server (save, our own write found after a
        // drop, backup restore, reload after someone else's write): Files screens of this host showing its folder reload
        // (paths only).
        FilesHub.notifySaved(hostId, listOf(o.path, o.realPath).distinct())
    }

    /** Ends this file's work (real finish only, never a config-change recreate). */
    internal fun close() {
        if (state.closed) return
        state.closed = true
        state.executor.shutdown()
        state.conn?.let { c -> state.connListener?.let { FilesHub.detach(c, it) } }
        state.conn = null; state.connListener = null; state.listener = null
        state.engine = null; state.engineFs = null; state.engineRoot = null
    }

    companion object {
        internal val MAIN = Handler(Looper.getMainLooper())
    }
}

/** What the screen hears from its session (main thread). */
internal interface EditListener {
    fun onBaseline(o: Opened)
}

/**
 * The part of an [EditSession] that survives an activity recreate (theme / language switch): connection, channel,
 * baseline, the background thread, the engine cache. Plain fields; touched on the main thread except [engine*] (locked).
 */
internal class EditState(val sessionId: String) {
    @Volatile var conn: FilesHub.Conn? = null
    var connListener: FilesHub.ConnListener? = null
    @Volatile var asRoot: Boolean? = null
    @Volatile var opened: Opened? = null
    @Volatile var home: String? = null
    @Volatile var loginUser: String = ""
    var lang: EditLang.Lang = EditLang.PLAIN
    var listener: EditListener? = null
    @Volatile var closed = false
    val executor: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "consolu-edit-io").apply { isDaemon = true } }
    val exec: Exec = HubExec { conn }
    var engine: SaveEngine? = null
    var engineFs: RemoteFs? = null
    var engineRoot: RemoteFs? = null
}

/**
 * [Exec] over the session's SSH connection (SessionManager.exec via [FilesHub.execFull]), built on core/edit's
 * [Execs.fromCallback] + [Execs.outcome] (64 KiB per stream, D-8). Blocking: only ever called on the session's background
 * thread (guarded). A gone connection throws IOException (the engine maps it to CONNECTION_LOST). Never logs output.
 */
internal class HubExec(private val connOf: () -> FilesHub.Conn?) : Exec {
    private val inner: Exec = Execs.fromCallback { command, timeoutMs, done ->
        val c = connOf()
        if (c == null) { done(null, IOException("Not connected")); return@fromCallback }
        val t0 = SystemClock.elapsedRealtime()
        EditSession.MAIN.post {
            FilesHub.execFull(c, command, timeoutMs) { out, fail ->
                if (out == null) done(null, IOException(fail?.message ?: "The connection is gone", fail))
                else done(Execs.outcome(out.stdout, out.stderr, if (out.timedOut) null else out.exitCode, out.timedOut, out.truncated,
                    SystemClock.elapsedRealtime() - t0), null)
            }
        }
    }

    override fun run(command: String, timeoutMs: Long): ExecOutcome {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Exec.run blocks; call it off the main thread" }
        return inner.run(command, timeoutMs)
    }
}
