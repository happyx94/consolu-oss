// Lu Labs — Consolu 1.2.19 vc66, lane C53-B: fakes for the REAL FilesHub state machine (tools/fix81_extract.py copies it into
// package com.lulabs.consolu.fix81h). Same simple names and call shapes as the app's types; nothing here is app code.
// The world: one session, an SSH connection with an epoch (+1 per reconnect), raw channel opens and SFTP client starts that
// the TEST answers one by one (so it picks the order a phone's threads would), and a main-thread queue like Handler.
package com.lulabs.consolu.fix81h

enum class SessionState { CONNECTING, CONNECTED, RECONNECTING, FAILED, DISCONNECTED }

class SessionInfo(val id: String, val state: SessionState) {
    val isLive: Boolean get() = state == SessionState.CONNECTING || state == SessionState.CONNECTED || state == SessionState.RECONNECTING
}

enum class FailureCause { CONNECTION_DROPPED, PROTOCOL, UNKNOWN }

class ConnectFailure(val reason: FailureCause, override val message: String?, val netCode: String? = null) : Exception(message)

enum class FsError { CONNECTION_LOST, IO, PERMISSION_DENIED }

class FsException(val error: FsError, msg: String = error.name) : Exception(msg)

interface RemoteFs { val isOpen: Boolean }

class RawChannel(val epoch: Int, val root: Boolean) {
    var closed = false
    fun close() { closed = true }
}

sealed class RawChannelRequest {
    class Subsystem(val name: String) : RawChannelRequest()
    object Root : RawChannelRequest()
}

// 1.2.23 C57-B (fix86): exitCode nullable + timedOut, as the app's ExecOutput (a timeout / signal has no exit status);
// the old two-argument form still builds a finished command.
class ExecOutput(val exitCode: Int?, private val out: String, val timedOut: Boolean = false) { fun stdoutText() = out }

/** An SFTP client on one connection epoch. kill() = its channel ended under it (onClosed with an error). */
class SftpClient(val epoch: Int, val root: Boolean) : RemoteFs {
    val id = ++World.clientSeq
    private var closedFlag = false
    private var onClosed: ((FsError?) -> Unit)? = null
    override val isOpen: Boolean get() = !closedFlag
    fun setOnClosed(cb: (FsError?) -> Unit) { onClosed = cb }
    fun close() { if (!closedFlag) { closedFlag = true; onClosed?.invoke(null) } }
    fun kill() { if (!closedFlag) { closedFlag = true; onClosed?.invoke(FsError.CONNECTION_LOST) } }
    fun home(): String = "/home/u"
    override fun toString() = "client#$id(e$epoch${if (root) ",root" else ""})"

    companion object {
        /** Like the real start: the subsystem handshake needs the connection it was opened on to still be up. */
        fun start(raw: RawChannel): SftpClient = World.startClient(raw)
    }
}

object SftpRoot {
    fun request(): RawChannelRequest = RawChannelRequest.Root
    fun start(raw: RawChannel): SftpClient = World.startClient(raw)
}

object RootProbe {
    const val COMMAND = "sudo -n true && echo ok"
    fun ok(exit: Int?, out: String) = exit == 0 && out.trim() == "ok"
}

/**
 * 1.2.20 C54-B (fix83): android.os.SystemClock for the real FilesHub (back-off cap). Default: every read moves the clock
 * on by [autoStepMs] (60 s), so to the older suites every SFTP client "stayed open long enough" and they see the 1.2.19
 * quiet re-open unchanged; fix83 sets autoStepMs = 0 and moves [now] itself.
 */
object SystemClock {
    var now = 1_000_000L
    var autoStepMs = 60_000L
    fun elapsedRealtime(): Long { now += autoStepMs; return now }
}

/** Handler(Looper.getMainLooper()) — a FIFO the test pumps. Delays are ignored (order kept). */
object Main {
    val q = ArrayDeque<() -> Unit>()
    /** C53-B2 (fix82): when set, postDelayed runnables wait in [delayed] until the test fires them (fireDelayed). */
    var holdDelayed = false
    val delayed = ArrayList<() -> Unit>()
    fun post(r: () -> Unit) { q.addLast(r) }
    fun postDelayed(r: () -> Unit, ms: Long) { if (holdDelayed) delayed.add(r) else q.addLast(r) }
    fun fireDelayed() { val d = ArrayList(delayed); delayed.clear(); for (r in d) q.addLast(r) }
    fun removeCallbacks(r: Runnable) {}
    fun pump(): Int { var n = 0; while (q.isNotEmpty()) { q.removeFirst()(); n++; if (n > 100_000) error("main loop runaway") }; return n }
}

/** Bg.run: work + done held until the test runs them (work runs at delivery, like a thread that got there late). */
object Bg {
    class Task(val label: String, val go: () -> Unit)
    val q = ArrayList<Task>()
    fun <T> run(work: () -> T, done: (Result<T>) -> Unit) {
        q.add(Task("bg") { val r = try { Result.success(work()) } catch (t: Throwable) { Result.failure<T>(t) }; Main.post { done(r) } })
    }
}

interface LeaseListener {
    fun onReconnected(sessionId: String, epoch: Int) {}
    fun onConnectionLost(sessionId: String) {}
    fun onEnded(sessionId: String, info: SessionInfo?) {}
}

class SessionLease {
    var isActive = true; private set
    /** 1.2.21 C55-B (fix84): SessionLease.epoch — the live connection's epoch (the real one reads live.epoch). */
    val epoch: Int get() = World.epoch
    var listener: LeaseListener? = null; private set
    fun setListener(l: LeaseListener?) { listener = l }
    fun release() { isActive = false }
}

class Job(val sessionId: String, val isActive: Boolean)

object FakeTransfers {
    val available = ArrayList<String>()
    fun connectionAvailable(id: String) { available.add(id) }
    fun sessionClosed(id: String) {}
    fun jobs(): List<Job> = emptyList()
}

object FakeSm {
    class PendingRaw(val epoch: Int, val root: Boolean, val done: (RawChannel?, ConnectFailure?) -> Unit)
    class PendingExec(val epoch: Int, val done: (ExecOutput?, ConnectFailure?) -> Unit)
    val raws = ArrayList<PendingRaw>()
    val execs = ArrayList<PendingExec>()

    fun session(id: String): SessionInfo? = if (id == World.SID) SessionInfo(id, World.state) else null

    fun acquireLease(id: String, tag: String): SessionLease? {
        if (id != World.SID || !SessionInfo(id, World.state).isLive) return null
        return SessionLease().also { World.leases.add(it) }
    }

    /** As SessionRegistry.openRaw: not CONNECTED → CONNECTION_DROPPED posted at once; else the open runs on THIS epoch's connection (answered later). */
    fun openRaw(id: String, req: RawChannelRequest, done: (RawChannel?, ConnectFailure?) -> Unit) {
        if (World.state != SessionState.CONNECTED) {
            Main.post { done(null, ConnectFailure(FailureCause.CONNECTION_DROPPED, "The session isn't connected")) }; return
        }
        raws.add(PendingRaw(World.epoch, req is RawChannelRequest.Root, done))
    }

    fun exec(id: String, cmd: String, timeoutMs: Long, done: (ExecOutput?, ConnectFailure?) -> Unit) {
        execs.add(PendingExec(World.epoch, done))
    }
}

object World {
    const val SID = "s1-test"
    var state = SessionState.CONNECTED
    var epoch = 1
    var clientSeq = 0
    /** A start that "succeeds" on a dropped connection (its channel then ends right away) — the late-success shape. */
    var lateStartSucceeds = false
    /** A start that fails with another error (not CONNECTION_LOST) on a dropped connection. */
    var lateStartOtherError = false
    val clients = ArrayList<SftpClient>()
    val leases = ArrayList<SessionLease>()

    fun reset() {
        state = SessionState.CONNECTED; epoch = 1; clientSeq = 0; lateStartSucceeds = false; lateStartOtherError = false
        clients.clear(); leases.clear(); Main.q.clear(); Main.delayed.clear(); Main.holdDelayed = false; Bg.q.clear(); FakeSm.raws.clear(); FakeSm.execs.clear()
        FakeTransfers.available.clear(); FilesHub.conns.clear()
        SystemClock.now = 1_000_000L; SystemClock.autoStepMs = 60_000L
    }

    private fun up(e: Int) = state == SessionState.CONNECTED && e == epoch

    fun startClient(raw: RawChannel): SftpClient {
        if (!up(raw.epoch)) {
            if (lateStartOtherError) throw FsException(FsError.IO, "server said no")
            if (!lateStartSucceeds) throw FsException(FsError.CONNECTION_LOST)
            val c = SftpClient(raw.epoch, raw.root); clients.add(c)
            Main.post { c.kill() } // its connection is gone: the channel ends at once
            return c
        }
        return SftpClient(raw.epoch, raw.root).also { clients.add(it) }
    }

    /** The connection drops: its channels end, leases hear onConnectionLost (all on the main queue, like the notifier). */
    fun drop() {
        state = SessionState.RECONNECTING
        val e = epoch
        for (c in ArrayList(clients)) if (c.epoch == e && c.isOpen) Main.post { c.kill() }
        val ls = leases.filter { it.isActive }
        Main.post { for (l in ls) if (l.isActive) l.listener?.onConnectionLost(SID) }
    }

    /**
     * 1.2.21 C55-B (fix84): a drop as the real registry orders it — the dying connection's channels end FIRST (closeQuietly,
     * main.post'ed clientClosed) while the session still reads CONNECTED; only after recordDrop does scheduleReconnect set
     * RECONNECTING and the leases hear onConnectionLost.
     */
    fun dropRacy() {
        val e = epoch
        for (c in ArrayList(clients)) if (c.epoch == e && c.isOpen) Main.post { c.kill() }
        val ls = leases.filter { it.isActive }
        Main.post {
            if (epoch == e && state == SessionState.CONNECTED) { // (a reconnect queued meanwhile already moved on)
                state = SessionState.RECONNECTING
                for (l in ls) if (l.isActive) l.listener?.onConnectionLost(SID)
            }
        }
    }

    fun reconnect() {
        state = SessionState.CONNECTED; epoch++
        val ep = epoch
        val ls = leases.filter { it.isActive }
        Main.post { for (l in ls) if (l.isActive) l.listener?.onReconnected(SID, ep) }
    }

    fun endSession() {
        state = SessionState.FAILED
        val ls = leases.filter { it.isActive }
        Main.post { for (l in ls) if (l.isActive) l.listener?.onEnded(SID, SessionInfo(SID, state)) }
    }

    /** Answer the oldest (or [i]-th) pending raw open: success only if its connection epoch is still the live one. */
    fun answerRaw(i: Int = 0) {
        val p = FakeSm.raws.removeAt(i)
        val ok = up(p.epoch)
        Main.post { if (ok) p.done(RawChannel(p.epoch, p.root), null) else p.done(null, ConnectFailure(FailureCause.CONNECTION_DROPPED, "connection dropped")) }
    }

    fun answerBg(i: Int = 0) { Bg.q.removeAt(i).go() }

    /** [forceOk]: the command finished on its (old) connection just as it changed — the answer arrives after the reconnect. */
    fun answerExec(i: Int = 0, forceOk: Boolean = false) {
        val p = FakeSm.execs.removeAt(i)
        val ok = forceOk || up(p.epoch)
        Main.post { if (ok) p.done(ExecOutput(0, "ok"), null) else p.done(null, ConnectFailure(FailureCause.CONNECTION_DROPPED, "dropped")) }
    }

    /** Everything pending, oldest first, until nothing is left. */
    fun drainAll() {
        var guard = 0
        while (true) {
            Main.pump()
            when {
                FakeSm.raws.isNotEmpty() -> answerRaw()
                Bg.q.isNotEmpty() -> answerBg()
                FakeSm.execs.isNotEmpty() -> answerExec()
                else -> { if (Main.q.isEmpty()) return }
            }
            if (++guard > 10_000) error("drain runaway")
        }
    }

    /** Open clients nobody holds (FilesHub's Conn.fs / Conn.root): a leaked SFTP channel. */
    fun leaked(c: FilesHub.Conn): List<SftpClient> = clients.filter { it.isOpen && it !== c.fs && it !== c.root }
}
