package com.lulabs.consolu.core.sftp

import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.RawChannelEnd
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/*
 * Consolu core/sftp — SFTP v3 client over a RawChannel (lane sftp-core, Nov 11, 2026). Pure JVM.
 *
 * Threads: one daemon reader thread per client parses replies and hands each to the waiting request by id, so any
 * number of threads may call in at once (browse while a transfer runs). Writes are serialized per packet.
 * Pipelining: downloads keep [SftpOptions.readDepth] READs of [SftpOptions.readChunk] bytes in flight, uploads
 * [SftpOptions.writeDepth] WRITEs, while [SftpClient.terminalShared] (a shell rides the same connection: bytes in flight
 * delay its echo); [SftpOptions.bulkDepth] × [SftpOptions.bulkChunk] when not. Switchable mid-transfer. Chunk sizes are
 * capped by the server's limits@openssh.com reply.
 * Status mapping: OpenSSH sends fixed texts ("Failure") for most errno values, so mkdir / rmdir / remove / rename /
 * opendir failures are refined with one extra lstat / listing (ALREADY_EXISTS, NOT_EMPTY, IS_A_DIRECTORY,
 * NOT_A_DIRECTORY), and write failures with statvfs (NO_SPACE).
 */

/**
 * Tuning. Transfer defaults from lane sftp-spike's RECOMMENDATION: with a terminal on
 * the same connection keep 8 × 32 KiB = 256 KiB in flight (echo p50 6.0 ms Direct vs 56.0 ms at 2 MiB; Access throughput
 * already saturates at 256 KiB), without one 32 × 64 KiB = 2 MiB (Direct 254–298 Mbit/s).
 */
data class SftpOptions(
    /** READ size / READs in flight while a terminal shares the connection ([SftpClient.terminalShared]). */
    val readChunk: Int = 32 * 1024,
    val readDepth: Int = 8,
    /** WRITE size / WRITEs in flight while a terminal shares the connection. */
    val writeChunk: Int = 32 * 1024,
    val writeDepth: Int = 8,
    /** Chunk size and requests in flight (reads and writes) when no terminal shares the connection. */
    val bulkChunk: Int = 64 * 1024,
    val bulkDepth: Int = 32,
    /** Initial [SftpClient.terminalShared]. Consolu's Files normally rides the terminal's connection, so true. */
    val terminalShared: Boolean = true,
    /** Read-ahead of [RemoteFs.openRead] streams (chunks in flight). */
    val streamDepth: Int = 8,
    /** READDIR requests in flight per listing (OpenSSH answers them in order). 16: lane sftp-spike item 2, Access 5k list 1,640 → 217 ms. */
    val readdirDepth: Int = 16,
    /** REMOVEs in flight in removeTree. (A listing's symlink lookups all go out with their batch; see listInto.) */
    val metaDepth: Int = 32,
    /** copy-data request size (one STATUS per chunk gives progress + cancel points). */
    val copyChunk: Long = 8L shl 20,
    /** Test hook: ignore limits@openssh.com (lets tests force short reads). */
    val respectServerLimits: Boolean = true,
    val handshakeTimeoutMs: Long = 15_000,
    /** Largest reply accepted (OpenSSH caps its messages at 256 KiB). */
    val maxPacket: Int = 4 shl 20,
    /** Test hook: act as if the server hadn't announced these extensions (exercises the fallbacks). */
    val disabledExtensions: Set<String> = emptySet(),
)

class SftpClient private constructor(
    private val raw: RawChannel,
    override val isRoot: Boolean,
    val options: SftpOptions,
    /** Protocol version the server answered (3 for OpenSSH). */
    val serverVersion: Int,
    private val extData: Map<String, ByteArray>,
    private val stderrTail: StderrTail?,
) : RemoteFs {

    override val extensions: Set<String> = extData.keys

    private val out: OutputStream = raw.output
    private val inp: InputStream = raw.input
    private val writeLock = Any()
    private val ids = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, Pending>()
    private val ended = AtomicBoolean(false)
    @Volatile private var endError: FsError? = null
    @Volatile private var closedByUser = false
    @Volatile private var onClosed: ((FsError?) -> Unit)? = null
    private val onClosedFired = AtomicBoolean(false)
    private val rnd = SecureRandom()
    @Volatile private var homeCache: String? = null

    /** Effective sizes after limits@openssh.com. */
    var maxRead: Int = 32 * 1024; private set
    var maxWrite: Int = 32 * 1024; private set
    /** limits@openssh.com max-open-handles (0 = unknown). */
    var maxOpenHandles: Long = 0; private set

    private val isOpenSsh = Fxp.EXT_POSIX_RENAME in extData || extData.keys.any { it.endsWith("@openssh.com") }

    override val isOpen: Boolean get() = !ended.get()

    /** Requests sent so far (tests / bench). */
    val requestsSent: Int get() = ids.get() - 1

    private val reader = Thread({ readLoop() }, "sftp-reader").apply { isDaemon = true }

    // ------------------------------------------------------------------------------------------------------------
    // lifecycle

    /** Called once on the reader thread when the client ends, after every pending call has already failed (so a call may
     *  throw CONNECTION_LOST a moment before this runs). [isOpen] is false before either happens. */
    override fun setOnClosed(listener: ((FsError?) -> Unit)?) {
        onClosed = listener
        if (listener != null && ended.get() && onClosedFired.compareAndSet(false, true)) listener(endError)
    }

    override fun close() {
        if (ended.get()) return
        closedByUser = true
        end(null)
        try { raw.close() } catch (_: Exception) { }
    }

    private fun end(err: FsError?) {
        if (!ended.compareAndSet(false, true)) return
        endError = err
        val ex = FsException(err ?: FsError.CONNECTION_LOST, null, if (err == null) "SFTP client closed" else "Connection lost")
        // ArrayList(…) = one toArray() snapshot. NOT keys.toList(): at size 1 Kotlin's toList() calls first(), and the reader
        // thread removing that entry in between threw NoSuchElementException here (sftp_test 40c1, tearDown → close).
        for (k in ArrayList(pending.keys)) pending.remove(k)?.fail(ex)
        val l = onClosed
        if (l != null && onClosedFired.compareAndSet(false, true)) try { l(err) } catch (_: RuntimeException) { }
    }

    private fun readLoop() {
        val hdr = ByteArray(4)
        try {
            while (!ended.get()) {
                if (!readFully(inp, hdr, 4)) break
                val len = be32(hdr, 0)
                if (len < 5 || len > options.maxPacket) throw FsException(FsError.PROTOCOL, null, "Bad SFTP packet length $len")
                val a = ByteArray(len)
                if (!readFully(inp, a, len)) break
                val type = a[0].toInt() and 0xFF
                val id = be32(a, 1)
                val p = pending.remove(id) ?: continue // cancelled / fire-and-forget
                p.complete(type, a, 5, len)
            }
        } catch (_: IOException) {
        } catch (_: RuntimeException) {
        }
        end(if (closedByUser) null else FsError.CONNECTION_LOST)
    }

    // ------------------------------------------------------------------------------------------------------------
    // request plumbing

    internal class Reply(val type: Int, val rd: Rd)

    internal class Pending {
        private val latch = java.util.concurrent.CountDownLatch(1)
        private val done = AtomicBoolean(false)
        @Volatile private var type = 0
        @Volatile private var a: ByteArray? = null
        @Volatile private var off = 0
        @Volatile private var end = 0
        @Volatile private var err: FsException? = null
        /** Caller data (the file offset of a READ). */
        @Volatile var tag: Long = 0
        /** Caller data (the length of a READ / WRITE). */
        @Volatile var tag2: Int = 0
        /** Reply (or failure) is in; [await] won't block. */
        val isDone: Boolean get() = done.get()

        fun complete(t: Int, b: ByteArray, o: Int, e: Int) {
            if (!done.compareAndSet(false, true)) return
            type = t; a = b; off = o; end = e
            latch.countDown()
        }
        fun fail(e: FsException) {
            if (!done.compareAndSet(false, true)) return
            err = e
            latch.countDown()
        }
        /** Waits for the reply; on cancel the request is forgotten (the reader drops its reply). */
        fun await(cancel: FsCancel?, path: String?): Reply {
            while (true) {
                if (latch.await(if (cancel != null) 50L else 1000L, java.util.concurrent.TimeUnit.MILLISECONDS)) break
                if (cancel != null && cancel.isCancelled) fail(FsException(FsError.CANCELLED, path, "Canceled"))
            }
            err?.let { throw FsException(it.error, it.path ?: path, it.message ?: it.error.name, it) }
            return Reply(type, Rd(a!!, off, end))
        }
    }

    private fun checkOpen(path: String?) {
        if (ended.get()) throw FsException(endError ?: FsError.CONNECTION_LOST, path, if (endError == null && closedByUser) "SFTP client closed" else "Connection lost")
    }

    /** Sends one request built into [b] (begin(type,id) … finish() is done here), optionally followed by [data]. */
    private fun submit(type: Int, path: String?, flush: Boolean = true, data: ByteArray? = null, dOff: Int = 0, dLen: Int = 0,
                       body: Buf.() -> Unit): Pending {
        checkOpen(path)
        val id = ids.getAndIncrement()
        val b = Buf(if (data != null) 64 else 128)
        b.begin(type, id)
        b.body()
        if (data != null) b.u32(dLen)
        // length covers the trailing data too
        val total = b.n - 4 + (if (data != null) dLen else 0)
        b.a[0] = (total ushr 24).toByte(); b.a[1] = (total ushr 16).toByte(); b.a[2] = (total ushr 8).toByte(); b.a[3] = total.toByte()
        val p = Pending()
        pending[id] = p
        try {
            synchronized(writeLock) {
                out.write(b.a, 0, b.n)
                if (data != null && dLen > 0) out.write(data, dOff, dLen)
                if (flush) out.flush()
            }
        } catch (e: IOException) {
            pending.remove(id)
            end(FsError.CONNECTION_LOST)
            throw FsException(FsError.CONNECTION_LOST, path, "Connection lost", e)
        }
        if (ended.get()) pending.remove(id)?.fail(FsException(endError ?: FsError.CONNECTION_LOST, path, "Connection lost"))
        return p
    }

    private fun flushOut() {
        try { synchronized(writeLock) { out.flush() } } catch (e: IOException) {
            end(FsError.CONNECTION_LOST); throw FsException(FsError.CONNECTION_LOST, null, "Connection lost", e)
        }
    }

    private fun rpc(type: Int, path: String?, cancel: FsCancel? = null, body: Buf.() -> Unit): Reply =
        submit(type, path, body = body).await(cancel, path)

    /** Sends a request and forgets it (CLOSE on an abandoned handle). */
    private fun fireAndForget(type: Int, body: Buf.() -> Unit) {
        if (ended.get()) return
        try { submit(type, null, body = body) } catch (_: FsException) { }
    }

    private fun ext(name: String, path: String?, cancel: FsCancel? = null, body: Buf.() -> Unit = {}): Reply =
        rpc(Fxp.EXTENDED, path, cancel) { str(name); body() }

    // ------------------------------------------------------------------------------------------------------------
    // reply decoding

    private class Status(val code: Int, val msg: String)

    private fun statusOf(r: Reply): Status {
        val code = r.rd.u32()
        val msg = if (r.rd.left() >= 4) try { r.rd.str() } catch (_: FsException) { "" } else ""
        return Status(code, msg)
    }

    private fun mapStatus(code: Int, msg: String, path: String?): FsException {
        val m = msg.lowercase()
        val e = when (code) {
            Fxp.NO_SUCH_FILE -> FsError.NO_SUCH_FILE
            Fxp.PERMISSION_DENIED -> FsError.PERMISSION_DENIED
            Fxp.NO_CONNECTION, Fxp.CONNECTION_LOST -> FsError.CONNECTION_LOST
            Fxp.OP_UNSUPPORTED -> FsError.UNSUPPORTED
            Fxp.EOF -> FsError.PROTOCOL
            else -> when {
                "no space" in m || "quota" in m || "disk full" in m -> FsError.NO_SPACE
                "file exists" in m || "already exists" in m -> FsError.ALREADY_EXISTS
                "not empty" in m -> FsError.NOT_EMPTY
                "not a directory" in m -> FsError.NOT_A_DIRECTORY
                "is a directory" in m -> FsError.IS_A_DIRECTORY
                "permission denied" in m || "operation not permitted" in m -> FsError.PERMISSION_DENIED
                else -> FsError.FAILURE
            }
        }
        val text = msg.ifEmpty { e.name.lowercase().replace('_', ' ') }
        return FsException(e, path, if (path != null) "$text: $path" else text)
    }

    private fun expectOk(r: Reply, path: String?) {
        if (r.type != Fxp.STATUS) throw unexpected(r, path)
        val s = statusOf(r)
        if (s.code != Fxp.OK) throw mapStatus(s.code, s.msg, path)
    }

    private fun expectHandle(r: Reply, path: String?): ByteArray {
        if (r.type == Fxp.HANDLE) return r.rd.bytes()
        if (r.type == Fxp.STATUS) { val s = statusOf(r); throw mapStatus(s.code, s.msg, path) }
        throw unexpected(r, path)
    }

    private fun expectAttrs(r: Reply, path: String?): Attrs {
        if (r.type == Fxp.ATTRS) return r.rd.attrs()
        if (r.type == Fxp.STATUS) { val s = statusOf(r); throw mapStatus(s.code, s.msg, path) }
        throw unexpected(r, path)
    }

    /** First name of a NAME reply (realpath / readlink / expand-path). */
    private fun expectName1(r: Reply, path: String?): String {
        if (r.type == Fxp.NAME) {
            val c = r.rd.u32()
            if (c < 1) throw FsException(FsError.PROTOCOL, path, "Empty NAME reply")
            return r.rd.str()
        }
        if (r.type == Fxp.STATUS) { val s = statusOf(r); throw mapStatus(s.code, s.msg, path) }
        throw unexpected(r, path)
    }

    private fun unexpected(r: Reply, path: String?) =
        FsException(FsError.PROTOCOL, path, "Unexpected SFTP reply ${Fxp.typeName(r.type)}")

    // ------------------------------------------------------------------------------------------------------------
    // entries

    private fun entry(path: String, name: String, a: Attrs, longname: String? = null, rawName: ByteArray? = null): RemoteEntry {
        var owner: String? = null
        var group: String? = null
        if (longname != null) {
            // files10 (1.0 P-3): hand-split, no Regex per entry (SftpLongname; same fields as the old split)
            SftpLongname.ownerGroup(longname)?.let { owner = it.owner; group = it.group }
        }
        return RemoteEntry(
            name = SftpPaths.display(name), path = path, type = a.type,
            size = if (a.size >= 0) a.size else 0L, mtimeSec = if (a.mtime >= 0) a.mtime else 0L,
            mode = if (a.permissions >= 0) a.permissions else 0, uid = a.uid, gid = a.gid,
            ownerName = owner, groupName = group, rawName = rawName,
        )
    }

    /** readlink + stat of one symlink, both in flight. */
    private class LinkJob(val index: Int, val readlink: Pending, val stat: Pending)

    /** A listing batch whose symlink lookups are in flight; delivered (in order) once they are answered. */
    private class Staged(val batch: MutableList<RemoteEntry>, val jobs: List<LinkJob>) {
        val ready: Boolean get() = jobs.all { it.readlink.isDone && it.stat.isDone }
    }

    /** Sends readlink + stat for every symlink in [batch] without waiting (one round trip for the whole batch). */
    private fun submitLinks(batch: MutableList<RemoteEntry>): List<LinkJob> {
        val out = ArrayList<LinkJob>()
        for (i in batch.indices) {
            if (batch[i].type != EntryType.SYMLINK) continue
            val p = batch[i].path
            out.add(LinkJob(i, submit(Fxp.READLINK, p, flush = false) { str(p) }, submit(Fxp.STAT, p, flush = false) { str(p) }))
        }
        if (out.isNotEmpty()) flushOut()
        return out
    }

    /** Fills linkTarget / linkTargetType from answered (or awaited) lookups; a dangling or looping link gets null types. */
    private fun finishLinks(st: Staged, cancel: FsCancel?) {
        for (j in st.jobs) {
            val e = st.batch[j.index]
            val target = try { expectName1(j.readlink.await(cancel, e.path), e.path) } catch (x: FsException) {
                if (x.error == FsError.CANCELLED || x.error == FsError.CONNECTION_LOST) throw x; null
            }
            val tt = try { expectAttrs(j.stat.await(cancel, e.path), e.path).type } catch (x: FsException) {
                if (x.error == FsError.CANCELLED || x.error == FsError.CONNECTION_LOST) throw x; null
            }
            st.batch[j.index] = e.copy(linkTarget = target, linkTargetType = tt?.takeIf { it != EntryType.SYMLINK })
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // RemoteFs: paths + metadata

    override fun home(): String {
        homeCache?.let { return it }
        var h: String? = null
        if (isRoot) {
            // The root channel starts in the login user's directory, and sftp-server's "~" means its start directory,
            // so ask for root's own home by name (passwd lookup on the server); else "/root" if it exists.
            if (Fxp.EXT_HOME_DIR in extData) h = try { expectName1(ext(Fxp.EXT_HOME_DIR, "root") { str("root") }, "~root") } catch (_: FsException) { null }
            if (h == null && Fxp.EXT_EXPAND_PATH in extData) h = try { expectName1(ext(Fxp.EXT_EXPAND_PATH, "~root") { str("~root") }, "~root") } catch (_: FsException) { null }
            if (h == null) h = try { realpath("/root").takeIf { statRawOrNull(it)?.type == EntryType.DIRECTORY } } catch (_: FsException) { null }
        }
        if (h == null) h = realpath(".")
        homeCache = h
        return h
    }

    override fun realpath(path: String): String = expectName1(rpc(Fxp.REALPATH, path) { str(path) }, path)

    override fun stat(path: String): RemoteEntry {
        val a = expectAttrs(rpc(Fxp.STAT, path) { str(path) }, path)
        return entry(path, SftpPaths.name(path), a)
    }

    override fun lstat(path: String): RemoteEntry {
        val a = expectAttrs(rpc(Fxp.LSTAT, path) { str(path) }, path)
        val e = entry(path, SftpPaths.name(path), a)
        if (e.type != EntryType.SYMLINK) return e
        val batch = mutableListOf(e)
        finishLinks(Staged(batch, submitLinks(batch)), null)
        return batch[0]
    }

    /** lstat without link resolution; null when the path doesn't exist. */
    private fun lstatRawOrNull(path: String, cancel: FsCancel? = null): Attrs? = try {
        expectAttrs(rpc(Fxp.LSTAT, path, cancel) { str(path) }, path)
    } catch (e: FsException) {
        if (e.error == FsError.NO_SUCH_FILE) null else throw e
    }

    private fun statRawOrNull(path: String): Attrs? = try {
        expectAttrs(rpc(Fxp.STAT, path) { str(path) }, path)
    } catch (e: FsException) {
        if (e.error == FsError.NO_SUCH_FILE) null else throw e
    }

    override fun readlink(path: String): String = expectName1(rpc(Fxp.READLINK, path) { str(path) }, path)

    // ------------------------------------------------------------------------------------------------------------
    // listing

    override fun list(path: String, cancel: FsCancel?, onBatch: ((List<RemoteEntry>) -> Unit)?): List<RemoteEntry> {
        val all = ArrayList<RemoteEntry>()
        listInto(path, cancel, resolve = true) { batch ->
            all.addAll(batch)
            onBatch?.invoke(batch)
        }
        return all
    }

    private fun openDir(path: String, cancel: FsCancel?): ByteArray = try {
        expectHandle(rpc(Fxp.OPENDIR, path, cancel) { str(path) }, path)
    } catch (e: FsException) {
        if (e.error == FsError.NO_SUCH_FILE || e.error == FsError.FAILURE) {
            val a = try { statRawOrNull(path) } catch (_: FsException) { null }
            if (a != null && a.type != EntryType.DIRECTORY) throw FsException(FsError.NOT_A_DIRECTORY, path, "Not a folder: $path")
        }
        throw e
    }

    /**
     * NIT-2-04 (fix10-core): LSTAT + OPENDIR sent back to back (the server answers in order, so the type check runs just
     * before the open, in one round trip). (dir attrs, handle) when [path] is still a real directory; (attrs, null) when
     * it is something else now (a link, a file: never listed through); (null, null) when it is gone.
     */
    private fun openDirIfStillDir(path: String, cancel: FsCancel?): Pair<Attrs?, ByteArray?> {
        val ls = submit(Fxp.LSTAT, path, flush = false) { str(path) }
        val od = submit(Fxp.OPENDIR, path) { str(path) }
        val a = try { expectAttrs(ls.await(cancel, path), path) } catch (e: FsException) {
            dropOpened(od, path)
            if (e.error == FsError.NO_SUCH_FILE) return null to null
            throw e
        }
        if (a.type != EntryType.DIRECTORY) { dropOpened(od, path); return a to null }
        return a to expectHandle(od.await(cancel, path), path)
    }

    /** Closes the handle an abandoned OPENDIR may have opened (an error reply needs nothing). */
    private fun dropOpened(p: Pending, path: String) {
        val h = try { expectHandle(p.await(null, path), path) } catch (_: FsException) { return }
        closeHandle(h, path, wait = false)
    }

    private fun closeHandle(h: ByteArray, path: String?, wait: Boolean) {
        if (!wait) { fireAndForget(Fxp.CLOSE) { bytes(h) }; return }
        expectOk(rpc(Fxp.CLOSE, path) { bytes(h) }, path)
    }

    /**
     * OPENDIR / READDIR* / CLOSE; [sink] gets each batch in server order (links resolved when [resolve]).
     * [SftpOptions.readdirDepth] READDIRs stay in flight, and each batch's symlink lookups are sent as soon as it arrives
     * without waiting, so a folder costs ≈ batches ÷ depth round trips instead of one (or two) per batch. A batch is
     * handed to [sink] once its lookups are answered; at most [LINK_JOBS_MAX] lookups are outstanding.
     */
    private fun listInto(path: String, cancel: FsCancel?, resolve: Boolean, opened: ByteArray? = null, sink: (MutableList<RemoteEntry>) -> Unit) {
        val h = opened ?: openDir(path, cancel)
        try {
            val q = ArrayDeque<Pending>()
            val staged = ArrayDeque<Staged>()
            var linkJobs = 0
            var eof = false
            fun deliverHead() {
                val st = staged.removeFirst()
                linkJobs -= st.jobs.size
                finishLinks(st, cancel)
                sink(st.batch)
                if (cancel?.isCancelled == true) throw FsException(FsError.CANCELLED, path, "Canceled")
            }
            while (true) {
                while (!eof && q.size < options.readdirDepth.coerceAtLeast(1)) q.add(submit(Fxp.READDIR, path) { bytes(h) })
                if (q.isEmpty()) break
                val r = q.removeFirst().await(cancel, path)
                if (r.type == Fxp.STATUS) {
                    val s = statusOf(r)
                    if (s.code == Fxp.EOF) { eof = true; continue }
                    throw mapStatus(s.code, s.msg, path)
                }
                if (r.type != Fxp.NAME) throw unexpected(r, path)
                val c = r.rd.u32()
                if (c < 0 || c > 1_000_000) throw FsException(FsError.PROTOCOL, path, "Bad READDIR count")
                val batch = ArrayList<RemoteEntry>(c)
                repeat(c) {
                    val nb = r.rd.bytes()
                    val lb = r.rd.bytes()
                    val a = r.rd.attrs()
                    val name = SftpPaths.decode(nb)
                    if (!SftpPaths.isSafeEntryName(name)) return@repeat
                    val raw = if (SftpPaths.hasEscapes(name)) nb else null
                    batch.add(entry(SftpPaths.join(path, name), name, a, SftpPaths.decode(lb), raw))
                }
                if (batch.isEmpty()) continue
                if (!resolve) {
                    sink(batch)
                    if (cancel?.isCancelled == true) throw FsException(FsError.CANCELLED, path, "Canceled")
                    continue
                }
                val jobs = submitLinks(batch)
                staged.addLast(Staged(batch, jobs)); linkJobs += jobs.size
                while (staged.isNotEmpty() && (staged.first().ready || linkJobs > LINK_JOBS_MAX)) deliverHead()
            }
            while (staged.isNotEmpty()) deliverHead()
        } finally {
            closeHandle(h, path, wait = false) // fire-and-forget; replies to abandoned requests are dropped by the reader
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // changes

    override fun mkdir(path: String, mode: Int) {
        try {
            expectOk(rpc(Fxp.MKDIR, path) { str(path); attrs(perm = mode and 0xFFF) }, path)
        } catch (e: FsException) {
            if (e.error == FsError.FAILURE && lstatRawOrNull(path) != null) throw FsException(FsError.ALREADY_EXISTS, path, "Already exists: $path")
            throw e
        }
    }

    override fun rename(from: String, to: String, overwrite: Boolean) {
        if (overwrite && Fxp.EXT_POSIX_RENAME in extData) {
            expectOk(ext(Fxp.EXT_POSIX_RENAME, from) { str(from); str(to) }, from)
            return
        }
        try {
            plainRename(from, to)
        } catch (e: FsException) {
            if (e.error != FsError.ALREADY_EXISTS || !overwrite) throw e
            // fix10-core (security-0.2 SHOULD-2-05): never replace an existing FOLDER here. rename(2) itself refuses a
            // non-empty one (posix-rename above); the aside dance below would delete its whole tree with one tap.
            val ex = lstatRawOrNull(to)
            if (ex?.type == EntryType.DIRECTORY) throw FsException(FsError.ALREADY_EXISTS, to, "A folder with this name is already there: $to")
            // No posix-rename: move the target (a file or a link) aside, rename, then drop the old target (restore it on failure).
            val aside = SftpPaths.join(SftpPaths.parent(to), SftpPaths.tempName(SftpPaths.name(to), randHex()).removeSuffix(".tmp") + ".old")
            plainRename(to, aside)
            try {
                plainRename(from, to)
            } catch (e2: FsException) {
                try { plainRename(aside, to) } catch (_: FsException) { }
                throw e2
            }
            // REMOVE only (never a recursive delete): if the target turned into a folder meanwhile, the aside copy stays.
            try { remove(aside) } catch (_: FsException) { }
        }
    }

    /** SSH_FXP_RENAME (OpenSSH: never replaces an existing target). */
    private fun plainRename(from: String, to: String) {
        try {
            expectOk(rpc(Fxp.RENAME, from) { str(from); str(to) }, from)
        } catch (e: FsException) {
            if (e.error == FsError.FAILURE || e.error == FsError.PERMISSION_DENIED) {
                if (lstatRawOrNull(from) != null && lstatRawOrNull(to) != null) throw FsException(FsError.ALREADY_EXISTS, to, "Already exists: $to")
            }
            throw e
        }
    }

    override fun remove(path: String) {
        try {
            expectOk(rpc(Fxp.REMOVE, path) { str(path) }, path)
        } catch (e: FsException) {
            if (e.error == FsError.FAILURE || e.error == FsError.PERMISSION_DENIED) {
                val a = try { lstatRawOrNull(path) } catch (_: FsException) { null }
                if (a?.type == EntryType.DIRECTORY) throw FsException(FsError.IS_A_DIRECTORY, path, "Is a folder: $path")
            }
            throw e
        }
    }

    override fun rmdir(path: String) {
        try {
            expectOk(rpc(Fxp.RMDIR, path) { str(path) }, path)
        } catch (e: FsException) {
            if (e.error == FsError.FAILURE || e.error == FsError.NO_SUCH_FILE) {
                val a = try { lstatRawOrNull(path) } catch (_: FsException) { null }
                if (a != null && a.type != EntryType.DIRECTORY) throw FsException(FsError.NOT_A_DIRECTORY, path, "Not a folder: $path")
                if (a != null && e.error == FsError.FAILURE) {
                    var any = false
                    try { listInto(path, null, resolve = false) { if (it.isNotEmpty()) any = true } } catch (_: FsException) { }
                    if (any) throw FsException(FsError.NOT_EMPTY, path, "Folder not empty: $path")
                }
            }
            throw e
        }
    }

    override fun removeTree(path: String, progress: FsProgress?, cancel: FsCancel?) {
        val top = lstatRawOrNull(path, cancel) ?: throw FsException(FsError.NO_SUCH_FILE, path, "No such file: $path")
        var count = 0L
        fun tick() { count++; progress?.onProgress(count, -1) }
        if (top.type != EntryType.DIRECTORY) { remove(path); tick(); return }
        class Frame(val path: String) { var listed = false }
        val stack = ArrayDeque<Frame>()
        stack.push(Frame(path))
        while (stack.isNotEmpty()) {
            if (cancel?.isCancelled == true) throw FsException(FsError.CANCELLED, path, "Canceled")
            val f = stack.peek()
            if (f.listed) {
                stack.pop()
                rmdir(f.path)
                tick()
                continue
            }
            f.listed = true
            // NIT-2-04 (fix10-core): READDIR's lstat type may be stale; check again right before opening (one round trip).
            val (now, h) = openDirIfStillDir(f.path, cancel)
            if (h == null) {
                stack.pop()
                if (now != null) { remove(f.path); tick() } // swapped for a link or a file: remove that entry, never descend
                continue
            }
            val files = ArrayList<String>()
            listInto(f.path, cancel, resolve = false, opened = h) { batch ->
                for (e in batch) {
                    if (e.type == EntryType.DIRECTORY) stack.push(Frame(e.path)) else files.add(e.path)
                }
            }
            // REMOVE the non-directories, metaDepth in flight
            val q = ArrayDeque<Pair<String, Pending>>()
            var i = 0
            var first: FsException? = null
            while (i < files.size || q.isNotEmpty()) {
                while (first == null && i < files.size && q.size < options.metaDepth.coerceAtLeast(1)) {
                    val p = files[i++]
                    q.add(p to submit(Fxp.REMOVE, p, flush = false) { str(p) })
                }
                if (q.isEmpty()) break
                flushOut()
                val (p, pend) = q.removeFirst()
                try { expectOk(pend.await(cancel, p), p); tick() } catch (e: FsException) {
                    if (e.error == FsError.CANCELLED || e.error == FsError.CONNECTION_LOST) throw e
                    if (first == null) first = e
                }
            }
            first?.let { throw it }
        }
    }

    override fun setPermissions(path: String, permissions: Int) {
        expectOk(rpc(Fxp.SETSTAT, path) { str(path); attrs(perm = permissions and 0xFFF) }, path)
    }

    override fun setOwner(path: String, uid: Int, gid: Int) {
        var u = uid
        var g = gid
        if (u < 0 || g < 0) {
            val a = expectAttrs(rpc(Fxp.STAT, path) { str(path) }, path)
            if (u < 0) u = a.uid
            if (g < 0) g = a.gid
        }
        expectOk(rpc(Fxp.SETSTAT, path) { str(path); attrs(uid = u, gid = g) }, path)
    }

    /** Creates symlink [linkPath] → [target] (OpenSSH takes the two paths in reverse spec order). */
    fun symlink(target: String, linkPath: String) {
        expectOk(rpc(Fxp.SYMLINK, linkPath) {
            if (isOpenSsh) { str(target); str(linkPath) } else { str(linkPath); str(target) }
        }, linkPath)
    }

    /** users-groups-by-id@openssh.com: names for numeric ids (null entries = unknown); null when unsupported. */
    fun idNames(uids: List<Int>, gids: List<Int>): Pair<List<String?>, List<String?>>? {
        if (Fxp.EXT_USERS_GROUPS !in extData) return null
        val r = ext(Fxp.EXT_USERS_GROUPS, null) {
            val ub = Buf(4 * uids.size + 4); ub.n = 0; for (u in uids) ub.u32(u)
            val gb = Buf(4 * gids.size + 4); gb.n = 0; for (g in gids) gb.u32(g)
            bytes(ub.a, 0, ub.n); bytes(gb.a, 0, gb.n)
        }
        if (r.type != Fxp.EXTENDED_REPLY) { if (r.type == Fxp.STATUS) return null; throw unexpected(r, null) }
        fun names(b: ByteArray, n: Int): List<String?> {
            val rd = Rd(b, 0, b.size)
            return List(n) { if (rd.left() >= 4) rd.str().ifEmpty { null } else null }
        }
        val ub = r.rd.bytes(); val gb = r.rd.bytes()
        return names(ub, uids.size) to names(gb, gids.size)
    }

    override fun freeSpace(path: String): Pair<Long, Long>? {
        if (Fxp.EXT_STATVFS !in extData) return null
        val r = ext(Fxp.EXT_STATVFS, path) { str(path) }
        if (r.type == Fxp.STATUS) { val s = statusOf(r); throw mapStatus(s.code, s.msg, path) }
        if (r.type != Fxp.EXTENDED_REPLY) throw unexpected(r, path)
        r.rd.u64() // bsize
        val frsize = r.rd.u64()
        val blocks = r.rd.u64()
        r.rd.u64() // bfree
        val bavail = r.rd.u64()
        return (bavail * frsize) to (blocks * frsize)
    }

    // ------------------------------------------------------------------------------------------------------------
    // reading

    private fun openHandle(path: String, pflags: Int, perm: Int = -1, cancel: FsCancel? = null): ByteArray =
        expectHandle(rpc(Fxp.OPEN, path, cancel) { str(path); u32(pflags); attrs(perm = perm) }, path)

    private fun fstat(h: ByteArray, path: String): Attrs = expectAttrs(rpc(Fxp.FSTAT, path) { bytes(h) }, path)

    /**
     * READ pipeline over an open handle: [next] returns chunks in file order. Keeps up to [depth] READs of [chunk]
     * bytes in flight, but no more than one past [knownSize] (so a 1 KiB config costs 2 requests, not 32). Short
     * DATA replies re-request the missing tail first, so the order is kept.
     */
    internal inner class ReadPipe(
        private val h: ByteArray, private val path: String, start: Long, private val depth: () -> Int, private val chunk: () -> Int,
        private val knownSize: Long, private val cancel: FsCancel?,
    ) {
        private val q = ArrayDeque<Pending>()
        private var nextOff = start
        var eof = false; private set

        private fun issue(off: Long, len: Int, front: Boolean) {
            val p = submit(Fxp.READ, path, flush = false) { bytes(h); u64(off); u32(len) }
            p.tag = off; p.tag2 = len
            if (front) q.addFirst(p) else q.addLast(p)
        }

        private fun refill() {
            var sent = false
            val d = depth(); val c = chunk()
            while (!eof && q.size < d && (knownSize < 0 || nextOff < knownSize || q.isEmpty())) {
                issue(nextOff, c, false); nextOff += c; sent = true
            }
            if (sent) flushOut()
        }

        /** Next chunk: (array, offset in array, length, file offset), or null at EOF. */
        fun next(): Chunk? {
            while (true) {
                refill()
                if (q.isEmpty()) return null
                val p = q.removeFirst()
                val r = p.await(cancel, path)
                if (r.type == Fxp.STATUS) {
                    val s = statusOf(r)
                    if (s.code == Fxp.EOF) { eof = true; q.clear(); return null }
                    throw mapStatus(s.code, s.msg, path)
                }
                if (r.type != Fxp.DATA) throw unexpected(r, path)
                val sp = r.rd.span()
                val n = sp[1]
                if (n <= 0) { eof = true; q.clear(); return null }
                if (n > p.tag2) throw FsException(FsError.PROTOCOL, path, "Server sent more data than asked")
                if (n < p.tag2) { // short read: ask for the rest of this range before anything later
                    issue(p.tag + n, p.tag2 - n, true)
                    flushOut()
                }
                return Chunk(r.rd.a, sp[0], n, p.tag)
            }
        }

        /** Drops what's in flight (replies are discarded by the reader). */
        fun abandon() { q.clear() }
    }

    internal class Chunk(val a: ByteArray, val off: Int, val len: Int, val fileOffset: Long)

    override fun openRead(path: String, offset: Long): InputStream {
        val h = openHandle(path, Fxp.READ_F)
        val size = try {
            val a = fstat(h, path)
            if (a.type == EntryType.DIRECTORY) throw FsException(FsError.IS_A_DIRECTORY, path, "Is a folder: $path")
            a.size
        } catch (e: FsException) { closeHandle(h, path, wait = false); throw e }
        val pipe = ReadPipe(h, path, offset, { options.streamDepth.coerceAtLeast(1) }, { readChunkSize() }, size, null)
        return object : InputStream() {
            private var cur: Chunk? = null
            private var pos = 0
            private var closed = false
            private fun fill(): Boolean {
                val c = cur
                if (c != null && pos < c.len) return true
                if (closed || pipe.eof) return false
                cur = pipe.next(); pos = 0
                return cur != null
            }
            override fun read(): Int {
                if (!fill()) return -1
                val c = cur!!
                return c.a[c.off + pos++].toInt() and 0xFF
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                if (!fill()) return -1
                val c = cur!!
                val n = minOf(len, c.len - pos)
                System.arraycopy(c.a, c.off + pos, b, off, n)
                pos += n
                return n
            }
            override fun close() {
                if (closed) return
                closed = true
                pipe.abandon()
                closeHandle(h, path, wait = false)
            }
        }
    }

    /**
     * True while a shell channel shares this SSH connection: transfers then keep fewer bytes in flight so terminal echo stays
     * quick ([SftpOptions]). The owner (session hub) sets it as shells open and close; running transfers adapt at their
     * next request.
     */
    @Volatile var terminalShared: Boolean = options.terminalShared

    private fun capRead(n: Int) = if (options.respectServerLimits) minOf(n, maxRead) else n
    private fun capWrite(n: Int) = if (options.respectServerLimits) minOf(n, maxWrite) else n
    private fun readChunkSize() = capRead(if (terminalShared) options.readChunk else options.bulkChunk).coerceAtLeast(512)
    private fun readDepthNow() = (if (terminalShared) options.readDepth else options.bulkDepth).coerceAtLeast(1)
    private fun writeChunkSize() = capWrite(if (terminalShared) options.writeChunk else options.bulkChunk).coerceAtLeast(512)
    private fun writeDepthNow() = (if (terminalShared) options.writeDepth else options.bulkDepth).coerceAtLeast(1)
    private fun maxWriteChunk() = capWrite(maxOf(options.writeChunk, options.bulkChunk)).coerceAtLeast(512)

    override fun download(path: String, sink: OutputStream, offset: Long, progress: FsProgress?, cancel: FsCancel?): Long {
        val h = openHandle(path, Fxp.READ_F, cancel = cancel)
        var written = 0L
        try {
            val a = fstat(h, path)
            if (a.type == EntryType.DIRECTORY) throw FsException(FsError.IS_A_DIRECTORY, path, "Is a folder: $path")
            val total = a.size
            val pipe = ReadPipe(h, path, offset, { readDepthNow() }, { readChunkSize() }, total, cancel)
            progress?.onProgress(offset, total)
            try {
                while (true) {
                    if (cancel?.isCancelled == true) throw FsException(FsError.CANCELLED, path, "Canceled")
                    val c = pipe.next() ?: break
                    try {
                        sink.write(c.a, c.off, c.len)
                    } catch (e: IOException) {
                        throw FsException(FsError.FAILURE, path, "Couldn't write the local copy: ${e.message}", e)
                    }
                    written += c.len
                    progress?.onProgress(offset + written, maxOf(total, offset + written))
                }
            } finally {
                pipe.abandon()
            }
        } finally {
            closeHandle(h, path, wait = false)
        }
        return written
    }

    // ------------------------------------------------------------------------------------------------------------
    // writing

    private fun randHex(): String {
        val b = ByteArray(4); rnd.nextBytes(b)
        return b.joinToString("") { String.format("%02x", it.toInt() and 0xFF) }
    }

    /** First "name (n).ext" in [path]'s folder that doesn't exist. */
    private fun freeName(path: String, isDir: Boolean, cancel: FsCancel?): String {
        val dir = SftpPaths.parent(path)
        val name = SftpPaths.name(path)
        for (n in 1..9999) {
            val c = SftpPaths.join(dir, SftpPaths.keepBothName(name, n, isDir))
            if (lstatRawOrNull(c, cancel) == null) return c
        }
        throw FsException(FsError.ALREADY_EXISTS, path, "No free name for $path")
    }

    /** Where a write to [path] lands under [policy]: the final path + the attrs of what it replaces (null = new). */
    private class Target(val path: String, val replaced: Attrs?, val skipped: Boolean = false)

    /**
     * [followLinks] (fix10-core, security-0.2 SHOULD-2-03): only a top-level Replace of one file the user picked (an
     * upload, a single copy, an editor save) writes through an existing symlink. Inside a merged folder copy the user
     * never saw those links: false there, so the new file replaces the LINK itself and nothing outside the tree changes.
     */
    private fun resolveTarget(path: String, policy: ConflictPolicy, cancel: FsCancel?, sourceIsDir: Boolean = false,
                              followLinks: Boolean = true, refuseLinks: Boolean = false): Target {
        val ex = lstatRawOrNull(path, cancel) ?: return Target(path, null)
        return when (policy) {
            ConflictPolicy.FAIL -> throw FsException(FsError.ALREADY_EXISTS, path, "Already exists: $path")
            ConflictPolicy.SKIP -> Target(path, ex, skipped = true)
            ConflictPolicy.KEEP_BOTH -> Target(freeName(path, sourceIsDir, cancel), null)
            ConflictPolicy.REPLACE -> {
                if (ex.type == EntryType.SYMLINK && refuseLinks) {
                    // secfix03 (sec-0.3 SHOULD-2): uploadNoFollow — never through, never over a link the caller didn't expect.
                    throw FsException(FsError.FAILURE, path, "$path is a symbolic link now, and Consolu doesn't write through a link that appeared after the file was opened")
                } else if (ex.type == EntryType.SYMLINK && !followLinks) {
                    // The link itself is replaced (new file, the source's mode; rename over the link never follows it).
                    Target(path, null)
                } else if (ex.type == EntryType.SYMLINK) {
                    // Replace what the link points at and keep the link (editing /etc/nginx/sites-enabled/x keeps it a link).
                    val real = try { realpath(path) } catch (_: FsException) { null }
                    val ra = real?.let { try { statRawOrNull(it) } catch (_: FsException) { null } }
                    when {
                        // dangling: the new file replaces the link itself, with the new file's own mode (never the link's 0777)
                        ra == null -> Target(path, null)
                        ra.type == EntryType.DIRECTORY && !sourceIsDir -> throw FsException(FsError.IS_A_DIRECTORY, path, "Is a folder: $path")
                        else -> Target(real, ra)
                    }
                } else {
                    if (ex.type == EntryType.DIRECTORY && !sourceIsDir) throw FsException(FsError.IS_A_DIRECTORY, path, "Is a folder: $path")
                    Target(path, ex)
                }
            }
        }
    }

    /** Pipelined WRITEs of [src] into [h] from offset 0; returns bytes written. */
    private fun writeAll(h: ByteArray, path: String, src: InputStream, size: Long, progress: FsProgress?, cancel: FsCancel?, base: Long = 0): Long {
        val buf = ByteArray(maxWriteChunk())
        val q = ArrayDeque<Pending>()
        var off = 0L
        var acked = 0L
        try {
            while (true) {
                if (cancel?.isCancelled == true) throw FsException(FsError.CANCELLED, path, "Canceled")
                val n = try { readUpTo(src, buf, writeChunkSize()) } catch (e: IOException) {
                    throw FsException(FsError.FAILURE, path, "Couldn't read the local file: ${e.message}", e)
                }
                if (n <= 0) break
                val p = submit(Fxp.WRITE, path, flush = true, data = buf, dOff = 0, dLen = n) { bytes(h); u64(off) }
                p.tag2 = n
                q.add(p)
                off += n
                while (q.size >= writeDepthNow()) {
                    val w = q.removeFirst(); writeAck(w, path, cancel); acked += w.tag2
                    progress?.onProgress(base + acked, size)
                }
            }
            while (q.isNotEmpty()) {
                val w = q.removeFirst(); writeAck(w, path, cancel); acked += w.tag2
                progress?.onProgress(base + acked, size)
            }
        } finally {
            q.clear()
        }
        return off
    }

    private fun writeAck(p: Pending, path: String, cancel: FsCancel?) {
        try {
            expectOk(p.await(cancel, path), path)
        } catch (e: FsException) {
            if (e.error == FsError.FAILURE) throw refineNoSpace(e, path)
            throw e
        }
    }

    private fun refineNoSpace(e: FsException, path: String): FsException {
        val fs = try { freeSpace(SftpPaths.parent(path)) } catch (_: FsException) { null }
        return if (fs != null && fs.first < (1L shl 20)) FsException(FsError.NO_SPACE, path, "No space left on the server: $path", e) else e
    }

    private fun readUpTo(src: InputStream, b: ByteArray, len: Int): Int {
        var n = 0
        while (n < len) {
            val r = src.read(b, n, len - n)
            if (r < 0) break
            n += r
        }
        return if (n == 0 && len > 0) -1 else n
    }

    /**
     * Writes a temp file next to [t] via [fill], applies kept attributes, fsyncs, closes and renames it over [t].
     * The temp file is removed on any failure or cancel.
     */
    private fun atomicWrite(t: Target, policy: ConflictPolicy, newFilePerm: Int, cancel: FsCancel?, tempTag: String? = null,
                            fill: (ByteArray, String) -> Long): WriteResult {
        var target = t.path
        val dir = SftpPaths.parent(target)
        val tmp = SftpPaths.join(dir, SftpPaths.tempName(SftpPaths.name(target), tempTag ?: randHex()))
        if (tempTag != null) removeQuietly(tmp) // our own leftover from an attempt that lost its connection
        // Replacing: create private (0600) and set the kept mode after the bytes are in; new file: default mode (umask applies).
        val createPerm = if (t.replaced != null) 0x180 else newFilePerm
        val h = try {
            openHandle(tmp, Fxp.WRITE_F or Fxp.CREAT_F or Fxp.EXCL_F or Fxp.TRUNC_F, createPerm, cancel)
        } catch (e: FsException) {
            if (e.error == FsError.FAILURE) throw refineNoSpace(e, tmp)
            throw e
        }
        var handleOpen = true
        var renamed = false
        try {
            val n = fill(h, tmp)
            val r = t.replaced
            if (r != null) {
                if (r.uid >= 0 && r.gid >= 0) {
                    val cur = try { fstat(h, tmp) } catch (_: FsException) { null }
                    if (cur == null || cur.uid != r.uid || cur.gid != r.gid) {
                        try { expectOk(rpc(Fxp.FSETSTAT, tmp) { bytes(h); attrs(uid = r.uid, gid = r.gid) }, tmp) } catch (e: FsException) {
                            if (e.error == FsError.CONNECTION_LOST || e.error == FsError.CANCELLED) throw e // EPERM: keep our owner
                        }
                    }
                }
                if (r.permissions >= 0) expectOk(rpc(Fxp.FSETSTAT, tmp) { bytes(h); attrs(perm = r.permissions and 0xFFF) }, tmp)
            }
            if (Fxp.EXT_FSYNC in extData) {
                try { expectOk(ext(Fxp.EXT_FSYNC, tmp) { bytes(h) }, tmp) } catch (e: FsException) {
                    if (e.error == FsError.CONNECTION_LOST || e.error == FsError.CANCELLED) throw e
                }
            }
            handleOpen = false
            try { closeHandle(h, tmp, wait = true) } catch (e: FsException) {
                if (e.error == FsError.FAILURE) throw refineNoSpace(e, tmp)
                throw e
            }
            if (cancel?.isCancelled == true) throw FsException(FsError.CANCELLED, target, "Canceled")
            if (r != null) {
                rename(tmp, target, overwrite = true)
            } else {
                var attempt = 0
                while (true) {
                    try { plainRename(tmp, target); break } catch (e: FsException) {
                        if (e.error != FsError.ALREADY_EXISTS) throw e
                        when (policy) { // the target appeared while we were writing
                            ConflictPolicy.KEEP_BOTH -> if (++attempt < 5) target = freeName(target, false, cancel) else throw e
                            ConflictPolicy.REPLACE -> { rename(tmp, target, overwrite = true); break }
                            ConflictPolicy.SKIP -> { removeQuietly(tmp); return WriteResult(null, 0, skipped = true) }
                            ConflictPolicy.FAIL -> throw e
                        }
                    }
                }
            }
            renamed = true
            return WriteResult(target, n)
        } finally {
            if (handleOpen) closeHandle(h, tmp, wait = false)
            if (!renamed) removeQuietly(tmp)
        }
    }

    private fun removeQuietly(path: String) {
        if (ended.get()) return
        try { expectOk(rpc(Fxp.REMOVE, path) { str(path) }, path) } catch (_: FsException) { }
    }

    override fun upload(source: InputStream, size: Long, path: String, policy: ConflictPolicy, progress: FsProgress?, cancel: FsCancel?): WriteResult =
        upload(source, size, path, policy, progress, cancel, null)

    /**
     * [upload] with a stable temp-name tag (Transfers passes one per job, [a-z0-9] only): a retry after a dropped
     * connection first removes the earlier attempt's ".<name>.consolu-<tag>.tmp", then writes a fresh one.
     */
    fun upload(source: InputStream, size: Long, path: String, policy: ConflictPolicy, progress: FsProgress?, cancel: FsCancel?, tempTag: String?): WriteResult {
        require(tempTag == null || tempTag.all { it in 'a'..'z' || it in '0'..'9' }) { "bad temp tag" }
        val t = resolveTarget(path, policy, cancel)
        if (t.skipped) return WriteResult(null, 0, skipped = true)
        progress?.onProgress(0, size)
        return atomicWrite(t, policy, 0x1A4 /* 0644 */, cancel, tempTag) { h, tmp -> writeAll(h, tmp, source, size, progress, cancel) }
    }

    /** secfix03: see [RemoteFs.uploadNoFollow] — a symlink at [path] is refused instead of written through. */
    override fun uploadNoFollow(source: InputStream, size: Long, path: String, policy: ConflictPolicy): WriteResult {
        val t = resolveTarget(path, policy, null, followLinks = false, refuseLinks = true)
        if (t.skipped) return WriteResult(null, 0, skipped = true)
        return atomicWrite(t, policy, 0x1A4 /* 0644 */, null) { h, tmp -> writeAll(h, tmp, source, size, null, null) }
    }

    /**
     * secfix03 (sec-0.3 MUST-1): see [RemoteFs.createExclusive]. OpenSSH maps open(O_CREAT|O_EXCL) = EEXIST to a bare
     * SSH_FX_FAILURE, so a FAILURE with something now at [path] is reported as ALREADY_EXISTS.
     */
    override fun createExclusive(path: String, data: ByteArray, permissions: Int): RemoteEntry {
        val perm = permissions and 0xFFF
        val h = try {
            openHandle(path, Fxp.WRITE_F or Fxp.CREAT_F or Fxp.EXCL_F, perm)
        } catch (e: FsException) {
            if (e.error == FsError.FAILURE || e.error == FsError.ALREADY_EXISTS) {
                val there = try { lstatRawOrNull(path) } catch (x: FsException) {
                    if (x.error == FsError.CONNECTION_LOST || x.error == FsError.CANCELLED) throw x
                    null
                }
                if (there != null) throw FsException(FsError.ALREADY_EXISTS, path, "Something already exists at $path", e)
                throw refineNoSpace(e, path)
            }
            throw e
        }
        var handleOpen = true
        var ok = false
        try {
            expectOk(rpc(Fxp.FSETSTAT, path) { bytes(h); attrs(perm = perm) }, path)
            writeAll(h, path, ByteArrayInputStream(data), data.size.toLong(), null, null)
            if (Fxp.EXT_FSYNC in extData) {
                try { expectOk(ext(Fxp.EXT_FSYNC, path) { bytes(h) }, path) } catch (e: FsException) {
                    if (e.error == FsError.CONNECTION_LOST || e.error == FsError.CANCELLED) throw e
                }
            }
            val a = fstat(h, path)
            handleOpen = false
            try { closeHandle(h, path, wait = true) } catch (e: FsException) {
                if (e.error == FsError.FAILURE) throw refineNoSpace(e, path)
                throw e
            }
            ok = true
            return entry(path, SftpPaths.name(path), a)
        } finally {
            if (handleOpen) closeHandle(h, path, wait = false)
            if (!ok) removeQuietly(path)
        }
    }

    override fun copy(from: String, to: String, policy: ConflictPolicy, progress: FsProgress?, cancel: FsCancel?): WriteResult {
        val src = lstatRawOrNull(from, cancel) ?: throw FsException(FsError.NO_SUCH_FILE, from, "No such file: $from")
        val counter = LongArray(1)
        return copyEntry(from, src, to, policy, progress, cancel, counter)
    }

    /** [top] = the entry the user picked (false for the children of a folder copy: see [resolveTarget] followLinks). */
    private fun copyEntry(from: String, src: Attrs, to: String, policy: ConflictPolicy, progress: FsProgress?, cancel: FsCancel?, counter: LongArray,
                          top: Boolean = true): WriteResult {
        if (cancel?.isCancelled == true) throw FsException(FsError.CANCELLED, from, "Canceled")
        when (src.type) {
            EntryType.DIRECTORY -> {
                val fromN = from.trimEnd('/')
                if (to == fromN || to.startsWith("$fromN/")) throw FsException(FsError.FAILURE, to, "Can't copy a folder into itself: $to")
                val ex = lstatRawOrNull(to, cancel)
                var target = to
                if (ex != null) {
                    when (policy) {
                        ConflictPolicy.FAIL -> throw FsException(FsError.ALREADY_EXISTS, to, "Already exists: $to")
                        ConflictPolicy.SKIP -> return WriteResult(null, 0, skipped = true)
                        ConflictPolicy.KEEP_BOTH -> target = freeName(to, true, cancel)
                        ConflictPolicy.REPLACE -> when {
                            ex.type == EntryType.DIRECTORY -> Unit // merge
                            // SHOULD-2-03: a link inside a merged tree is replaced by the folder, never merged through
                            !top && ex.type == EntryType.SYMLINK -> remove(to)
                            else -> throw FsException(FsError.NOT_A_DIRECTORY, to, "Not a folder: $to")
                        }
                    }
                }
                if (ex == null || target != to || ex.type != EntryType.DIRECTORY) mkdir(target, if (src.permissions >= 0) src.permissions and 0xFFF else 0x1ED)
                val children = ArrayList<RemoteEntry>()
                listInto(from, cancel, resolve = false) { children.addAll(it) }
                for (c in children) {
                    val ca = Attrs(permissions = c.mode, size = c.size, uid = c.uid, gid = c.gid)
                    copyEntry(c.path, ca, SftpPaths.join(target, SftpPaths.name(c.path)), ConflictPolicy.REPLACE, progress, cancel, counter, top = false)
                }
                return WriteResult(target, counter[0])
            }
            EntryType.SYMLINK -> {
                val link = readlink(from)
                val ex = lstatRawOrNull(to, cancel)
                var target = to
                if (ex != null) {
                    when (policy) {
                        ConflictPolicy.FAIL -> throw FsException(FsError.ALREADY_EXISTS, to, "Already exists: $to")
                        ConflictPolicy.SKIP -> return WriteResult(null, 0, skipped = true)
                        ConflictPolicy.KEEP_BOTH -> target = freeName(to, false, cancel)
                        ConflictPolicy.REPLACE -> if (ex.type == EntryType.DIRECTORY) throw FsException(FsError.IS_A_DIRECTORY, to, "Is a folder: $to") else remove(to)
                    }
                }
                symlink(link, target)
                return WriteResult(target, 0)
            }
            else -> {
                val t = resolveTarget(to, policy, cancel, followLinks = top)
                if (t.skipped) return WriteResult(null, 0, skipped = true)
                val sh = openHandle(from, Fxp.READ_F, cancel = cancel)
                try {
                    val sa = fstat(sh, from)
                    val size = sa.size
                    val perm = if (sa.permissions >= 0) sa.permissions and 0xFFF else 0x1A4
                    val base = counter[0]
                    val r = atomicWrite(t, policy, perm, cancel, null) { th, tmp ->
                        var done = -1L
                        if (Fxp.EXT_COPY_DATA in extData && size >= 0) done = copyData(sh, th, tmp, size, progress, cancel, base)
                        if (done < 0) {
                            val pipe = ReadPipe(sh, from, 0, { readDepthNow() }, { readChunkSize() }, size, cancel)
                            val ins = object : InputStream() {
                                var c: Chunk? = null; var pos = 0
                                override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF }
                                override fun read(b: ByteArray, off: Int, len: Int): Int {
                                    var cc = c
                                    if (cc == null || pos >= cc.len) { cc = pipe.next() ?: return -1; c = cc; pos = 0 }
                                    val n = minOf(len, cc.len - pos); System.arraycopy(cc.a, cc.off + pos, b, off, n); pos += n; return n
                                }
                            }
                            try { done = writeAll(th, tmp, ins, size, progress, cancel, base) } finally { pipe.abandon() }
                        }
                        done
                    }
                    counter[0] += r.bytes
                    return WriteResult(r.finalPath, counter[0] - base, r.skipped)
                } finally {
                    closeHandle(sh, from, wait = false)
                }
            }
        }
    }

    /** copy-data in [SftpOptions.copyChunk] steps; -1 when the server refuses the extension (caller streams). */
    private fun copyData(sh: ByteArray, th: ByteArray, tmp: String, size: Long, progress: FsProgress?, cancel: FsCancel?, base: Long): Long {
        var off = 0L
        if (size == 0L) return 0
        while (off < size) {
            if (cancel?.isCancelled == true) throw FsException(FsError.CANCELLED, tmp, "Canceled")
            val len = minOf(options.copyChunk, size - off)
            val r = ext(Fxp.EXT_COPY_DATA, tmp, cancel) { bytes(sh); u64(off); u64(len); bytes(th); u64(off) }
            if (r.type != Fxp.STATUS) throw unexpected(r, tmp)
            val s = statusOf(r)
            if (s.code == Fxp.OP_UNSUPPORTED && off == 0L) return -1
            if (s.code != Fxp.OK) {
                val e = mapStatus(s.code, s.msg, tmp)
                throw if (e.error == FsError.FAILURE) refineNoSpace(e, tmp) else e
            }
            off += len
            progress?.onProgress(base + off, -1)
        }
        return off
    }

    override fun toString() = "SftpClient(v$serverVersion, root=$isRoot, open=$isOpen, ext=${extensions.size})"

    // ------------------------------------------------------------------------------------------------------------

    internal class StderrTail(private val s: InputStream) {
        private val buf = java.io.ByteArrayOutputStream()
        private val t = Thread({
            val b = ByteArray(1024)
            try {
                while (true) {
                    val n = s.read(b); if (n < 0) break
                    synchronized(buf) { if (buf.size() < 4096) buf.write(b, 0, minOf(n, 4096 - buf.size())) }
                }
            } catch (_: Exception) { }
        }, "sftp-stderr").apply { isDaemon = true; start() }
        fun text(waitMs: Long = 0): String {
            if (waitMs > 0) try { t.join(waitMs) } catch (_: InterruptedException) { }
            return synchronized(buf) { String(buf.toByteArray(), Charsets.UTF_8) }.trim()
        }
    }

    companion object {
        /** Symlink lookups (readlink + stat pairs) a listing keeps outstanding before it waits on the oldest batch. */
        private const val LINK_JOBS_MAX = 256

        internal fun be32(a: ByteArray, o: Int): Int = ((a[o].toInt() and 0xFF) shl 24) or ((a[o + 1].toInt() and 0xFF) shl 16) or
            ((a[o + 2].toInt() and 0xFF) shl 8) or (a[o + 3].toInt() and 0xFF)

        internal fun readFully(s: InputStream, b: ByteArray, len: Int): Boolean {
            var n = 0
            while (n < len) {
                val r = s.read(b, n, len - n)
                if (r < 0) {
                    if (n == 0) return false
                    throw IOException("EOF inside an SFTP packet")
                }
                n += r
            }
            return true
        }

        /**
         * Starts SFTP on [raw] (an "sftp" subsystem channel, or an exec channel running an sftp-server): INIT v3 →
         * VERSION + extensions, then limits@openssh.com. On failure the channel is closed and FsException is thrown:
         * CONNECTION_LOST (channel ended before VERSION), PROTOCOL (not SFTP: e.g. a shell rc file printed text first),
         * ROOT_UNAVAILABLE (only via [SftpRoot.start]).
         */
        fun start(raw: RawChannel, isRoot: Boolean = false, options: SftpOptions = SftpOptions()): SftpClient =
            startInternal(raw, isRoot, options, null)

        internal fun startInternal(raw: RawChannel, isRoot: Boolean, options: SftpOptions, tail: StderrTail?): SftpClient {
            val stderr = tail ?: StderrTail(raw.stderr)
            val exts = LinkedHashMap<String, ByteArray>()
            // INIT → VERSION on its own thread; the caller waits at most handshakeTimeoutMs. Closing a channel doesn't
            // always unblock a read at once (e.g. a child process still holds the pipe), so the caller never depends on it.
            val result = AtomicReference<Any?>(null) // Int (version) or Throwable
            val latch = CountDownLatch(1)
            Thread({
                try {
                    val init = Buf(16).begin(Fxp.INIT).u32(3).finish()
                    raw.output.write(init.a, 0, init.n)
                    raw.output.flush()
                    val hdr = ByteArray(4)
                    if (!readFully(raw.input, hdr, 4)) throw FsException(FsError.CONNECTION_LOST, null, endText("The server closed the SFTP channel", stderr))
                    val len = be32(hdr, 0)
                    if (len < 5 || len > 256 * 1024) {
                        val txt = String(hdr, Charsets.ISO_8859_1).filter { it in ' '..'~' }
                        throw FsException(FsError.PROTOCOL, null,
                            "The server didn't answer with SFTP (it sent text starting \"$txt\"; a shell startup file may print output)")
                    }
                    val a = ByteArray(len)
                    if (!readFully(raw.input, a, len)) throw FsException(FsError.CONNECTION_LOST, null, endText("The server closed the SFTP channel", stderr))
                    if ((a[0].toInt() and 0xFF) != Fxp.VERSION) throw FsException(FsError.PROTOCOL, null, "Expected SFTP VERSION, got type ${a[0].toInt() and 0xFF}")
                    val rd = Rd(a, 1, len)
                    val v = rd.u32()
                    while (rd.left() >= 8) {
                        val n = String(rd.bytes(), Charsets.UTF_8)
                        exts[n] = rd.bytes()
                    }
                    result.set(v)
                } catch (e: FsException) {
                    result.set(e)
                } catch (e: IOException) {
                    // Read the server's last words (e.g. "sftp-server: not found") before closing tears the streams down.
                    result.set(FsException(FsError.CONNECTION_LOST, null, endText("The SFTP channel failed", stderr), e))
                } catch (e: RuntimeException) {
                    result.set(FsException(FsError.PROTOCOL, null, "Bad SFTP VERSION packet", e))
                } finally {
                    latch.countDown()
                }
            }, "sftp-handshake").apply { isDaemon = true; start() }
            val inTime = try { latch.await(options.handshakeTimeoutMs, TimeUnit.MILLISECONDS) } catch (e: InterruptedException) {
                try { raw.close() } catch (_: Exception) { }
                Thread.currentThread().interrupt()
                throw FsException(FsError.CANCELLED, null, "Canceled", e)
            }
            val r = result.get()
            if (!inTime || r !is Int) {
                try { raw.close() } catch (_: Exception) { }
                if (r is FsException) throw r
                throw FsException(FsError.PROTOCOL, null, "No SFTP answer within ${options.handshakeTimeoutMs / 1000.0} s")
            }
            val ver: Int = r
            for (x in options.disabledExtensions) exts.remove(x)
            if (ver < 3) { try { raw.close() } catch (_: Exception) { }; throw FsException(FsError.PROTOCOL, null, "SFTP version $ver isn't supported") }
            val c = SftpClient(raw, isRoot, options, ver, exts, stderr)
            raw.setOnClosed { end: RawChannelEnd -> c.onRawEnd(end) }
            c.reader.start()
            if (Fxp.EXT_LIMITS in exts) {
                try {
                    val r = c.ext(Fxp.EXT_LIMITS, null)
                    if (r.type == Fxp.EXTENDED_REPLY) {
                        r.rd.u64() // max packet
                        val mr = r.rd.u64(); val mw = r.rd.u64(); val mh = r.rd.u64()
                        if (mr > 0) c.maxRead = minOf(mr, 4L shl 20).toInt()
                        if (mw > 0) c.maxWrite = minOf(mw, 4L shl 20).toInt()
                        c.maxOpenHandles = mh
                    }
                } catch (e: FsException) {
                    if (e.error == FsError.CONNECTION_LOST) throw e
                }
            } else {
                c.maxRead = 32 * 1024; c.maxWrite = 32 * 1024
            }
            return c
        }

        private fun endText(base: String, t: StderrTail?): String {
            val s = t?.text(300)?.lineSequence()?.firstOrNull { it.isNotBlank() }?.take(200)
            return if (s.isNullOrBlank()) base else "$base: $s"
        }
    }

    private fun onRawEnd(@Suppress("UNUSED_PARAMETER") e: RawChannelEnd) {
        end(if (closedByUser) null else FsError.CONNECTION_LOST)
    }

    /** First stderr line of the channel (exec / root mode), for error details. */
    fun stderrText(): String = stderrTail?.text() ?: ""
}
