package com.lulabs.consolu.core.sftp

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/*
 * Consolu core/sftp — the transfers queue (lane sftp-core, Nov 11, 2026). Pure JVM; implements the TransferQueue
 * contract in RemoteFs.kt.
 *
 * - Per session, jobs run in enqueue order, at most [perSessionConcurrency] at a time (default 2), each on its own
 *   daemon thread.
 * - [clientFor] supplies the session's RemoteFs. null / closed → the job waits (WAITING_FOR_CONNECTION); a job that
 *   loses its connection mid-way (FsError.CONNECTION_LOST) waits too. [connectionAvailable] (call it once the session
 *   is CONNECTED again and its client re-opened) puts every waiting job of that session back in line.
 * - Resume: downloads continue from the sink's existingBytes() when the remote size + mtime are unchanged and the file
 *   is at least [resumeMinBytes] (else from 0: NIT-2-09, a same-size rewrite within the same second can't be seen, and
 *   restarting a small file costs little); uploads restart into a fresh temp file (the atomic upload never leaves a
 *   partial target).
 * - A job attempt never takes the app down: anything it throws (an Error too, NIT-2-07) ends it FAILED.
 * - Progress reaches listeners at most every [progressIntervalMs] per job (≤ 10/s by default); status changes always.
 * - [clock] is injectable for tests.
 */
class Transfers(
    private val clientFor: (sessionId: String) -> RemoteFs?,
    private val perSessionConcurrency: Int = 2,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val progressIntervalMs: Long = 100,
    /** Runs one job attempt; default = a new daemon thread. Tests may run inline. */
    private val runner: (String, Runnable) -> Unit = { name, r -> Thread(r, name).apply { isDaemon = true }.start() },
    /** Smallest download that resumes from the bytes already present (NIT-2-09); smaller ones restart from 0. */
    private val resumeMinBytes: Long = 4L shl 20,
) : TransferQueue {

    private inner class Job(val id: String, val spec: TransferJob, var state: TransferState) {
        var cancel: FsCancel? = null
        var userCancelled = false
        var lastEmitMs = Long.MIN_VALUE
        /** Remote size + mtime seen by the first download attempt (resume only when unchanged). */
        var remoteSize = -1L
        var remoteMtime = -1L
        var attempts = 0
    }

    private val lock = Any()
    private val jobs = LinkedHashMap<String, Job>()
    private val running = HashMap<String, Int>()
    private val listeners = CopyOnWriteArrayList<(List<TransferState>) -> Unit>()
    private val notifyLock = Any()
    private val seq = AtomicLong(0)
    @Volatile private var shutDown = false

    override fun enqueue(job: TransferJob): String {
        validate(job)
        val id = "t" + seq.incrementAndGet() + "-" + java.lang.Long.toString(clock() and 0xFFFFFFFL, 36)
        synchronized(lock) {
            jobs[id] = Job(id, job, TransferState(id, job.kind, job.sessionId, job.label, job.remotePath, TransferStatus.QUEUED,
                0, job.source?.size ?: -1))
        }
        emit()
        schedule()
        return id
    }

    /** Enqueues several jobs in order (multi-select); returns their ids. */
    fun enqueueAll(list: List<TransferJob>): List<String> = list.map { enqueue(it) }

    private fun validate(j: TransferJob) {
        when (j.kind) {
            TransferKind.DOWNLOAD -> require(j.sink != null) { "DOWNLOAD needs a sink" }
            TransferKind.UPLOAD -> require(j.source != null) { "UPLOAD needs a source" }
            TransferKind.COPY, TransferKind.MOVE -> require(j.remoteFrom != null) { "${j.kind} needs remoteFrom" }
            TransferKind.DELETE -> Unit
        }
    }

    override fun cancel(id: String) {
        var c: FsCancel? = null
        synchronized(lock) {
            val j = jobs[id] ?: return
            when (j.state.status) {
                TransferStatus.QUEUED, TransferStatus.WAITING_FOR_CONNECTION -> {
                    j.userCancelled = true
                    j.state = j.state.copy(status = TransferStatus.CANCELLED, finishedAtMs = clock(), error = FsError.CANCELLED)
                }
                TransferStatus.RUNNING -> { j.userCancelled = true; c = j.cancel }
                else -> return
            }
        }
        c?.cancel()
        emit()
        schedule()
    }

    override fun retry(id: String) {
        synchronized(lock) {
            val j = jobs[id] ?: return
            if (j.state.status != TransferStatus.FAILED && j.state.status != TransferStatus.CANCELLED) return
            j.userCancelled = false
            j.state = j.state.copy(status = TransferStatus.QUEUED, error = null, message = null, finishedAtMs = null)
            // keep the job's place: move it to the end so ordering among new jobs stays FIFO
            jobs.remove(id); jobs[id] = j
        }
        emit()
        schedule()
    }

    override fun clearFinished() {
        synchronized(lock) { jobs.values.removeAll { !it.state.isActive } }
        emit()
    }

    /**
     * fix11 N10: removes the finished jobs of ONE session only — its own queue [sessionBase] and its sub-queues
     * (`"<sessionBase>#…"`, e.g. Files' root queue `"<id>#root"`); other sessions' finished jobs stay. Returns how many
     * were removed (the caller's "N removed" snack uses it, so the count always matches what went).
     */
    fun clearFinished(sessionBase: String): Int =
        clearFinishedWhere { it == sessionBase || it.startsWith("$sessionBase#") }

    /** Removes the finished jobs whose sessionId matches [sessionMatch]; returns the count (no event when 0). */
    fun clearFinishedWhere(sessionMatch: (sessionId: String) -> Boolean): Int {
        var n = 0
        synchronized(lock) {
            val it = jobs.values.iterator()
            while (it.hasNext()) { val j = it.next(); if (!j.state.isActive && sessionMatch(j.spec.sessionId)) { it.remove(); n++ } }
        }
        if (n > 0) emit()
        return n
    }

    override fun jobs(): List<TransferState> = synchronized(lock) { jobs.values.map { it.state } }

    override fun addListener(l: (List<TransferState>) -> Unit) { listeners.add(l) }
    override fun removeListener(l: (List<TransferState>) -> Unit) { listeners.remove(l) }

    /** The session is CONNECTED again (and [clientFor] returns a live client): its waiting jobs go back in line. */
    fun connectionAvailable(sessionId: String) {
        var any = false
        synchronized(lock) {
            for (j in jobs.values) if (j.spec.sessionId == sessionId && j.state.status == TransferStatus.WAITING_FOR_CONNECTION) {
                j.state = j.state.copy(status = TransferStatus.QUEUED, message = null); any = true
            }
        }
        if (any) { emit(); schedule() }
    }

    /** The session is gone for good (closed by the user): its waiting / queued jobs fail with CONNECTION_LOST. */
    fun sessionClosed(sessionId: String) {
        val toCancel = ArrayList<FsCancel>()
        synchronized(lock) {
            for (j in jobs.values) if (j.spec.sessionId == sessionId) when (j.state.status) {
                TransferStatus.QUEUED, TransferStatus.WAITING_FOR_CONNECTION ->
                    j.state = j.state.copy(status = TransferStatus.FAILED, error = FsError.CONNECTION_LOST, message = "Session closed", finishedAtMs = clock())
                TransferStatus.RUNNING -> j.cancel?.let { toCancel.add(it) }
                else -> Unit
            }
        }
        toCancel.forEach { it.cancel() }
        emit()
    }

    fun shutdown() {
        shutDown = true
        val cs = synchronized(lock) { jobs.values.mapNotNull { it.cancel } }
        cs.forEach { it.cancel() }
    }

    // --------------------------------------------------------------------------------------------------------------

    private fun schedule() {
        if (shutDown) return
        val start = ArrayList<Pair<Job, RemoteFs?>>()
        synchronized(lock) {
            for (j in jobs.values) {
                if (j.state.status != TransferStatus.QUEUED) continue
                val sid = j.spec.sessionId
                if ((running[sid] ?: 0) >= perSessionConcurrency.coerceAtLeast(1)) continue
                val fs = try { clientFor(sid) } catch (_: RuntimeException) { null }
                if (fs == null || !fs.isOpen) {
                    j.state = j.state.copy(status = TransferStatus.WAITING_FOR_CONNECTION, message = "Waiting for the connection")
                    continue
                }
                running[sid] = (running[sid] ?: 0) + 1
                val c = FsCancel()
                j.cancel = c
                j.attempts++
                j.state = j.state.copy(status = TransferStatus.RUNNING, startedAtMs = j.state.startedAtMs ?: clock(), message = null, error = null)
                start.add(j to fs)
            }
        }
        if (start.isNotEmpty()) emit()
        for ((j, fs) in start) runner("transfer-${j.id}") { run(j, fs!!) }
    }

    private fun run(j: Job, fs: RemoteFs) {
        val c = j.cancel!!
        var result: WriteResult? = null
        var err: FsException? = null
        try {
            result = when (j.spec.kind) {
                TransferKind.DOWNLOAD -> download(j, fs, c)
                TransferKind.UPLOAD -> upload(j, fs, c)
                TransferKind.COPY -> fs.copy(j.spec.remoteFrom!!, j.spec.remotePath, j.spec.policy, progressFor(j), c)
                TransferKind.MOVE -> move(j, fs, c)
                TransferKind.DELETE -> { fs.removeTree(j.spec.remotePath, progressFor(j), c); WriteResult(null, 0) }
            }
        } catch (e: FsException) {
            err = e
        } catch (e: IOException) {
            err = FsException(FsError.FAILURE, j.spec.remotePath, e.message ?: "I/O error", e)
        } catch (e: RuntimeException) {
            err = FsException(FsError.FAILURE, j.spec.remotePath, e.message ?: e.javaClass.simpleName, e)
        } catch (e: Throwable) { // NIT-2-07: OutOfMemoryError / StackOverflowError: FAILED, never an app crash or a stuck RUNNING
            err = FsException(FsError.FAILURE, j.spec.remotePath, "Internal error (${e.javaClass.simpleName})", e)
        }
        synchronized(lock) {
            val sid = j.spec.sessionId
            running[sid] = ((running[sid] ?: 1) - 1).coerceAtLeast(0)
            j.cancel = null
            val now = clock()
            j.state = when {
                err == null && result?.skipped == true -> j.state.copy(status = TransferStatus.SKIPPED, finishedAtMs = now)
                err == null -> j.state.copy(status = TransferStatus.DONE, finishedAtMs = now, finalPath = result?.finalPath ?: j.state.finalPath,
                    doneBytes = if (j.spec.kind == TransferKind.DELETE) j.state.doneBytes else maxOf(j.state.doneBytes, result?.bytes ?: 0))
                j.userCancelled || err.error == FsError.CANCELLED ->
                    j.state.copy(status = TransferStatus.CANCELLED, error = FsError.CANCELLED, message = null, finishedAtMs = now)
                err.error == FsError.CONNECTION_LOST && !shutDown ->
                    j.state.copy(status = TransferStatus.WAITING_FOR_CONNECTION, error = null, message = "Waiting for the connection")
                else -> j.state.copy(status = TransferStatus.FAILED, error = err.error, message = err.message, finishedAtMs = now)
            }
        }
        emit()
        schedule()
    }

    private fun progressFor(j: Job): FsProgress = FsProgress { done, total ->
        val now = clock()
        var fire = false
        synchronized(lock) {
            j.state = j.state.copy(doneBytes = done, totalBytes = total)
            if (j.lastEmitMs == Long.MIN_VALUE || now - j.lastEmitMs >= progressIntervalMs) { j.lastEmitMs = now; fire = true }
        }
        if (fire) emit()
    }

    private fun download(j: Job, fs: RemoteFs, c: FsCancel): WriteResult {
        val sink = j.spec.sink!!
        val st = fs.stat(j.spec.remotePath)
        if (st.type == EntryType.DIRECTORY) throw FsException(FsError.IS_A_DIRECTORY, j.spec.remotePath, "Is a folder: ${j.spec.remotePath}")
        var offset = try { sink.existingBytes() } catch (e: IOException) { 0L }
        val same = j.remoteSize == st.size && j.remoteMtime == st.mtimeSec
        // the remote file changed (or we never saw it), or it's small (NIT-2-09): start over
        if (offset > 0 && (!same || offset > st.size || st.size < resumeMinBytes)) offset = 0
        j.remoteSize = st.size; j.remoteMtime = st.mtimeSec
        synchronized(lock) { j.state = j.state.copy(totalBytes = st.size, doneBytes = offset) }
        val out = try { sink.open(offset > 0) } catch (e: IOException) {
            throw FsException(FsError.FAILURE, j.spec.remotePath, "Couldn't open the local file: ${e.message}", e)
        }
        val n = try {
            fs.download(j.spec.remotePath, out, offset, progressFor(j), c)
        } finally {
            try { out.close() } catch (_: IOException) { }
        }
        return WriteResult(null, offset + n)
    }

    private fun upload(j: Job, fs: RemoteFs, c: FsCancel): WriteResult {
        val src = j.spec.source!!
        val ins = try { src.open(0) } catch (e: IOException) {
            throw FsException(FsError.FAILURE, j.spec.remotePath, "Couldn't open the local file: ${e.message}", e)
        }
        try {
            val tag = j.id.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }.takeLast(12)
            return if (fs is SftpClient) fs.upload(ins, src.size, j.spec.remotePath, j.spec.policy, progressFor(j), c, tag)
            else fs.upload(ins, src.size, j.spec.remotePath, j.spec.policy, progressFor(j), c)
        } finally {
            try { ins.close() } catch (_: IOException) { }
        }
    }

    private fun move(j: Job, fs: RemoteFs, c: FsCancel): WriteResult {
        val from = j.spec.remoteFrom!!
        var to = j.spec.remotePath
        if (from == to) return WriteResult(to, 0, skipped = true)
        val fromN = from.trimEnd('/')
        if (to.startsWith("$fromN/")) throw FsException(FsError.FAILURE, to, "Can't move a folder into itself: $to")
        val existing = try { fs.lstat(to) } catch (e: FsException) { if (e.error == FsError.NO_SUCH_FILE) null else throw e }
        if (c.isCancelled) throw FsException(FsError.CANCELLED, from, "Canceled")
        if (existing != null) when (j.spec.policy) {
            ConflictPolicy.FAIL -> throw FsException(FsError.ALREADY_EXISTS, to, "Already exists: $to")
            ConflictPolicy.SKIP -> return WriteResult(null, 0, skipped = true)
            ConflictPolicy.KEEP_BOTH -> to = freeName(fs, to, try { fs.lstat(from).type == EntryType.DIRECTORY } catch (_: FsException) { false })
            ConflictPolicy.REPLACE -> {
                // fix10-core (security-0.2 SHOULD-2-05): Move never replaces an existing FOLDER (lstat: a link to one is
                // just a link). Without posix-rename that meant deleting its whole tree; choose Keep both or Skip.
                if (existing.type == EntryType.DIRECTORY)
                    throw FsException(FsError.ALREADY_EXISTS, to, "A folder with this name is already there: $to")
                fs.rename(from, to, overwrite = true); return WriteResult(to, 0)
            }
        }
        fs.rename(from, to, overwrite = false)
        return WriteResult(to, 0)
    }

    private fun freeName(fs: RemoteFs, path: String, isDir: Boolean): String {
        val dir = SftpPaths.parent(path)
        val name = SftpPaths.name(path)
        for (n in 1..9999) {
            val cand = SftpPaths.join(dir, SftpPaths.keepBothName(name, n, isDir))
            try { fs.lstat(cand) } catch (e: FsException) { if (e.error == FsError.NO_SUCH_FILE) return cand; throw e }
        }
        throw FsException(FsError.ALREADY_EXISTS, path, "No free name for $path")
    }

    private fun emit() {
        if (listeners.isEmpty()) return
        synchronized(notifyLock) {
            val snap = jobs()
            for (l in listeners) try { l(snap) } catch (_: RuntimeException) { }
        }
    }
}
