package com.lulabs.consolu.core.sftp

import java.io.InputStream
import java.io.OutputStream

/*
 * Consolu core/sftp — 0.2 contract (coordinator C02, Nov 11, 2026). Pure Kotlin/JVM: no android.* imports.
 *
 * What the Files screen (lane files-ui) needs from a remote file system, and what lane sftp-core implements on top of
 * an SFTP v3 byte stream (core/ssh RawChannel: the "sftp" subsystem, or `sudo -n <sftp-server>` over exec for root).
 * Changing a signature here needs the coordinator (both lanes compile against it). Adding members with defaults is fine
 * for sftp-core; say so in its lane file.
 *
 * Threading: every call blocks; call from a worker thread, never Android's main thread. One [RemoteFs] is thread-safe:
 * calls from several threads are multiplexed by SFTP request id (browse while a transfer runs on the same client).
 * Paths are absolute POSIX strings ("/etc/nginx"); names are raw server bytes decoded as UTF-8 (invalid bytes → U+FFFD,
 * and [RemoteEntry.rawName] keeps the original for operations on that entry).
 */

enum class EntryType { FILE, DIRECTORY, SYMLINK, OTHER }

/** One directory entry or stat result. Times are epoch seconds (SFTP v3 granularity). */
data class RemoteEntry(
    val name: String,
    /** Absolute path of this entry (parent + "/" + name; "/" for the root). */
    val path: String,
    val type: EntryType,
    val size: Long,
    val mtimeSec: Long,
    /** Permission + type bits as the server sent them (e.g. 0o100644). [permissions] = the low 12 bits. */
    val mode: Int,
    val uid: Int,
    val gid: Int,
    /** From the READDIR longname when the server sends one ("root"); null when unknown (stat results). */
    val ownerName: String? = null,
    val groupName: String? = null,
    /** For [EntryType.SYMLINK]: the readlink() text, when resolved. */
    val linkTarget: String? = null,
    /** For [EntryType.SYMLINK]: the type of what it points to (DIRECTORY sorts with folders); null = dangling/unknown. */
    val linkTargetType: EntryType? = null,
    /** Original name bytes when they weren't valid UTF-8 (null otherwise). */
    val rawName: ByteArray? = null,
) {
    val permissions: Int get() = mode and 0xFFF
    val isDirectoryLike: Boolean get() = type == EntryType.DIRECTORY || (type == EntryType.SYMLINK && linkTargetType == EntryType.DIRECTORY)
    val isHidden: Boolean get() = name.startsWith(".")
    override fun equals(other: Any?) = other is RemoteEntry && other.path == path && other.type == type && other.size == size &&
        other.mtimeSec == mtimeSec && other.mode == mode && other.uid == uid && other.gid == gid && other.linkTarget == linkTarget
    override fun hashCode() = path.hashCode()
}

enum class FsError {
    NO_SUCH_FILE, PERMISSION_DENIED, ALREADY_EXISTS, NOT_EMPTY, NOT_A_DIRECTORY, IS_A_DIRECTORY,
    /** The server lacks an extension the operation needs (e.g. posix-rename) and no fallback applies. */
    UNSUPPORTED,
    /** The channel or the SSH connection ended mid-call. Retryable after reconnect. */
    CONNECTION_LOST,
    CANCELLED,
    /** Disk full / quota (SSH_FX_FAILURE with a matching message, or statvfs said so). */
    NO_SPACE,
    /** Root mode: `sudo -n` refused or no sftp-server binary found. */
    ROOT_UNAVAILABLE,
    /** Malformed reply / protocol error. */
    PROTOCOL,
    /** Any other SSH_FX_FAILURE. [FsException.message] carries the server's text. */
    FAILURE,
}

class FsException(val error: FsError, val path: String?, message: String, cause: Throwable? = null) :
    java.io.IOException(message, cause)

/** Cooperative cancel for long calls (recursive delete, transfers, big listings). */
class FsCancel {
    @Volatile
    var isCancelled: Boolean = false
        private set
    private val actions = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    fun cancel() {
        if (isCancelled) return
        isCancelled = true
        for (a in actions) try { a() } catch (_: RuntimeException) { }
    }
    /** Runs [a] on cancel (immediately if already cancelled). */
    fun onCancel(a: () -> Unit) {
        actions.add(a)
        if (isCancelled) try { a() } catch (_: RuntimeException) { }
    }
}

/** Progress callback: [done] of [total] units (bytes for transfers, entries for deletes; total -1 = unknown). Any thread. */
fun interface FsProgress {
    fun onProgress(done: Long, total: Long)
}

/** What to do when the target of an upload / copy / move already exists. */
enum class ConflictPolicy { FAIL, SKIP, REPLACE, KEEP_BOTH }

/** Outcome of an operation that honours a [ConflictPolicy]: the final path, or null when skipped. */
data class WriteResult(val finalPath: String?, val bytes: Long, val skipped: Boolean = false)

interface RemoteFs : java.io.Closeable {
    /** true when this client runs `sudo -n <sftp-server>` (the Files screen shows the "browsing as root" banner). */
    val isRoot: Boolean

    /** SFTP extensions the server announced (e.g. "posix-rename@openssh.com", "statvfs@openssh.com", "copy-data"). */
    val extensions: Set<String>

    val isOpen: Boolean

    /** Called once when the client ends (channel closed, connection lost or [close]). */
    fun setOnClosed(listener: ((FsError?) -> Unit)?)

    /** realpath("."): the login user's home directory (root mode: root's home, usually /root). */
    fun home(): String

    fun realpath(path: String): String

    /**
     * All entries of [path] except "." and "..", in server order (the UI sorts). Symlinks come back with
     * [RemoteEntry.linkTarget] and [RemoteEntry.linkTargetType] resolved. [onBatch] (optional) receives each READDIR
     * batch as it arrives, so a 5k-entry folder can render progressively.
     */
    fun list(path: String, cancel: FsCancel? = null, onBatch: ((List<RemoteEntry>) -> Unit)? = null): List<RemoteEntry>

    fun stat(path: String): RemoteEntry
    fun lstat(path: String): RemoteEntry
    fun readlink(path: String): String

    fun mkdir(path: String, mode: Int = 0x1ED /* 0755 */)

    /** Renames / moves within this server. [overwrite] = replace an existing target atomically (posix-rename). */
    fun rename(from: String, to: String, overwrite: Boolean = false)

    /** Removes a file or symlink (never follows it). */
    fun remove(path: String)

    /** Removes an empty directory. */
    fun rmdir(path: String)

    /** Recursive delete of [path] (file, link or directory tree); [progress] counts entries removed. Never follows symlinks. */
    fun removeTree(path: String, progress: FsProgress? = null, cancel: FsCancel? = null)

    /** chmod: [permissions] = low 12 bits (e.g. 0o644). */
    fun setPermissions(path: String, permissions: Int)

    /** chown by numeric ids (SFTP v3 has no names); -1 keeps the current value. */
    fun setOwner(path: String, uid: Int, gid: Int)

    /** Opens [path] for reading from [offset], with pipelined reads. Close the stream to release the handle. */
    fun openRead(path: String, offset: Long = 0): InputStream

    /**
     * Downloads [path] into [sink] from [offset] (resume: pass the bytes already written). Returns bytes written by
     * this call. The sink is not closed.
     */
    fun download(path: String, sink: OutputStream, offset: Long = 0, progress: FsProgress? = null, cancel: FsCancel? = null): Long

    /**
     * Uploads [source] ([size] bytes, -1 = unknown) to [path] atomically: write a temp file in the same directory,
     * then rename over the target, keeping the target's existing permissions (and owner when allowed). [policy]
     * decides what happens when [path] exists. The source is not closed.
     */
    fun upload(source: InputStream, size: Long, path: String, policy: ConflictPolicy, progress: FsProgress? = null, cancel: FsCancel? = null): WriteResult

    /** Server-side copy (copy-data extension when present, else streamed through the client). */
    fun copy(from: String, to: String, policy: ConflictPolicy, progress: FsProgress? = null, cancel: FsCancel? = null): WriteResult

    /**
     * Added (secfix03, sec-0.3 MUST-1): creates a NEW file [path] with open(WRITE|CREAT|EXCL), so ANY existing name
     * (a file, a symlink to a file, a dangling symlink, a symlink to /dev/null) is refused with
     * [FsError.ALREADY_EXISTS] and the bytes can never go through a link. Sets [permissions] on the handle (umask-proof),
     * writes [data] through that same handle, fsyncs when the server offers it, closes, and returns the handle's fstat
     * taken after the last write. Not atomic (scratch files only, e.g. the editor's pre-save check copy); the new file is
     * removed again on any failure after it was created. The default refuses (fail closed) for clients without it.
     */
    fun createExclusive(path: String, data: ByteArray, permissions: Int = 0x180 /* 0600 */): RemoteEntry =
        throw FsException(FsError.UNSUPPORTED, path, "This client can't create files exclusively")

    /**
     * Added (secfix03, sec-0.3 SHOULD-2): [upload] that never writes THROUGH a symlink at [path]: when [path] is a link,
     * it fails with [FsError.FAILURE] (a plain sentence) instead of replacing the link's target. Used by the editor, which
     * saves the already-resolved real path, so a link there appeared after the file was opened. The atomic temp + rename
     * never follows a link either, so a link planted after the check is replaced, not written through. The default
     * refuses (fail closed) for clients without it.
     */
    fun uploadNoFollow(source: InputStream, size: Long, path: String, policy: ConflictPolicy): WriteResult =
        throw FsException(FsError.UNSUPPORTED, path, "This client can't refuse links on upload")

    /** Free / total bytes of the file system holding [path] (statvfs@openssh.com), or null when unsupported. */
    fun freeSpace(path: String): Pair<Long, Long>? = null

    /** Closes the client and its channel; the SSH connection stays up. Idempotent. */
    override fun close()
}

/* ------------------------------------------------------------------------------------------------------------------
 * Transfers queue contract (lane sftp-core implements in core/sftp; lane files-ui shows it and supplies SAF adapters).
 * Jobs outlive the Files screen: the process-wide queue keeps running while SessionService keeps the process alive.
 * ---------------------------------------------------------------------------------------------------------------- */

/** Something to upload (Android: a SAF document). [open] may be called again with an offset to resume. */
interface ByteSource {
    val displayName: String
    /** Bytes, or -1 when unknown. */
    val size: Long
    fun open(offset: Long): InputStream
}

/** Where a download goes (Android: a SAF document or the app's cache for Share). */
interface ByteSink {
    val displayName: String
    /** Opens for writing; [append] = resume after [existingBytes]. */
    fun open(append: Boolean): OutputStream
    /** Bytes already present (for resume); 0 when new. */
    fun existingBytes(): Long
}

enum class TransferKind { DOWNLOAD, UPLOAD, COPY, MOVE, DELETE }

enum class TransferStatus { QUEUED, RUNNING, WAITING_FOR_CONNECTION, DONE, FAILED, CANCELLED, SKIPPED }

data class TransferState(
    val id: String,
    val kind: TransferKind,
    val sessionId: String,
    /** Short label for the row ("nginx.conf", "3 items"). */
    val label: String,
    val remotePath: String,
    val status: TransferStatus,
    val doneBytes: Long,
    /** -1 = unknown. */
    val totalBytes: Long,
    val error: FsError? = null,
    val message: String? = null,
    val finalPath: String? = null,
    val startedAtMs: Long? = null,
    val finishedAtMs: Long? = null,
) {
    val isActive: Boolean get() = status == TransferStatus.QUEUED || status == TransferStatus.RUNNING || status == TransferStatus.WAITING_FOR_CONNECTION
}

/** Description of a job to enqueue. Exactly the fields its [kind] needs are set. */
data class TransferJob(
    val kind: TransferKind,
    val sessionId: String,
    val label: String,
    /** DOWNLOAD/DELETE: the remote source; UPLOAD/COPY/MOVE: the remote target (COPY/MOVE source in [remoteFrom]). */
    val remotePath: String,
    val remoteFrom: String? = null,
    val source: ByteSource? = null,
    val sink: ByteSink? = null,
    val policy: ConflictPolicy = ConflictPolicy.FAIL,
)

interface TransferQueue {
    /** Adds a job; returns its id. Jobs run in order, a small number at a time per session. */
    fun enqueue(job: TransferJob): String
    fun cancel(id: String)
    /** Re-queues a FAILED / CANCELLED job (resumes downloads/uploads where the bytes allow). */
    fun retry(id: String)
    /** Removes finished jobs from [jobs]. */
    fun clearFinished()
    fun jobs(): List<TransferState>
    /** Called on every change with the full list (on an internal thread; the UI posts to its main thread). */
    fun addListener(l: (List<TransferState>) -> Unit)
    fun removeListener(l: (List<TransferState>) -> Unit)
}
