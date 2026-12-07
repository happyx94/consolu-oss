package com.lulabs.consolu.core.sftp

/*
 * Consolu core/sftp — SFTP v3 wire format (draft-ietf-secsh-filexfer-02 + OpenSSH extensions). Pure JVM.
 * Lane sftp-core, Nov 11, 2026.
 */

internal object Fxp {
    const val INIT = 1
    const val VERSION = 2
    const val OPEN = 3
    const val CLOSE = 4
    const val READ = 5
    const val WRITE = 6
    const val LSTAT = 7
    const val FSTAT = 8
    const val SETSTAT = 9
    const val FSETSTAT = 10
    const val OPENDIR = 11
    const val READDIR = 12
    const val REMOVE = 13
    const val MKDIR = 14
    const val RMDIR = 15
    const val REALPATH = 16
    const val STAT = 17
    const val RENAME = 18
    const val READLINK = 19
    const val SYMLINK = 20
    const val STATUS = 101
    const val HANDLE = 102
    const val DATA = 103
    const val NAME = 104
    const val ATTRS = 105
    const val EXTENDED = 200
    const val EXTENDED_REPLY = 201

    // status codes
    const val OK = 0
    const val EOF = 1
    const val NO_SUCH_FILE = 2
    const val PERMISSION_DENIED = 3
    const val FAILURE = 4
    const val BAD_MESSAGE = 5
    const val NO_CONNECTION = 6
    const val CONNECTION_LOST = 7
    const val OP_UNSUPPORTED = 8

    // open pflags
    const val READ_F = 0x01
    const val WRITE_F = 0x02
    const val APPEND_F = 0x04
    const val CREAT_F = 0x08
    const val TRUNC_F = 0x10
    const val EXCL_F = 0x20

    // attr flags
    const val A_SIZE = 0x1
    const val A_UIDGID = 0x2
    const val A_PERMISSIONS = 0x4
    const val A_ACMODTIME = 0x8
    const val A_EXTENDED = 0x80000000.toInt()

    // file type bits (S_IFMT)
    const val S_IFMT = 0xF000
    const val S_IFDIR = 0x4000
    const val S_IFREG = 0x8000
    const val S_IFLNK = 0xA000

    const val EXT_POSIX_RENAME = "posix-rename@openssh.com"
    const val EXT_STATVFS = "statvfs@openssh.com"
    const val EXT_FSYNC = "fsync@openssh.com"
    const val EXT_LIMITS = "limits@openssh.com"
    const val EXT_EXPAND_PATH = "expand-path@openssh.com"
    const val EXT_HOME_DIR = "home-directory"
    const val EXT_COPY_DATA = "copy-data"
    const val EXT_LSETSTAT = "lsetstat@openssh.com"
    const val EXT_USERS_GROUPS = "users-groups-by-id@openssh.com"

    fun typeName(t: Int): String = when (t) {
        STATUS -> "STATUS"; HANDLE -> "HANDLE"; DATA -> "DATA"; NAME -> "NAME"; ATTRS -> "ATTRS"
        EXTENDED_REPLY -> "EXTENDED_REPLY"; VERSION -> "VERSION"; else -> "type $t"
    }
}

/** File attributes as sent by the server (SFTP v3 ATTRS). Absent fields are -1 / null. */
internal class Attrs(
    val flags: Int = 0,
    val size: Long = -1,
    val uid: Int = -1,
    val gid: Int = -1,
    val permissions: Int = -1,
    val atime: Long = -1,
    val mtime: Long = -1,
) {
    val type: EntryType
        get() {
            if (permissions < 0) return EntryType.OTHER
            return when (permissions and Fxp.S_IFMT) {
                Fxp.S_IFDIR -> EntryType.DIRECTORY
                Fxp.S_IFREG -> EntryType.FILE
                Fxp.S_IFLNK -> EntryType.SYMLINK
                else -> EntryType.OTHER
            }
        }
}

/** Growable big-endian packet writer. [begin] reserves the 4-byte length; [finish] fills it in. */
internal class Buf(initial: Int = 256) {
    var a = ByteArray(initial)
    var n = 0
    private fun need(k: Int) {
        if (n + k > a.size) a = a.copyOf(maxOf(a.size * 2, n + k))
    }
    fun byte(v: Int): Buf { need(1); a[n++] = v.toByte(); return this }
    fun u32(v: Int): Buf {
        need(4)
        a[n] = (v ushr 24).toByte(); a[n + 1] = (v ushr 16).toByte(); a[n + 2] = (v ushr 8).toByte(); a[n + 3] = v.toByte()
        n += 4; return this
    }
    fun u64(v: Long): Buf { u32((v ushr 32).toInt()); u32(v.toInt()); return this }
    fun bytes(b: ByteArray, off: Int = 0, len: Int = b.size): Buf { u32(len); raw(b, off, len); return this }
    fun raw(b: ByteArray, off: Int, len: Int): Buf { need(len); System.arraycopy(b, off, a, n, len); n += len; return this }
    fun str(s: String): Buf = bytes(SftpPaths.encode(s))
    fun attrs(perm: Int = -1, uid: Int = -1, gid: Int = -1, size: Long = -1, atime: Long = -1, mtime: Long = -1): Buf {
        var f = 0
        if (size >= 0) f = f or Fxp.A_SIZE
        if (uid >= 0 && gid >= 0) f = f or Fxp.A_UIDGID
        if (perm >= 0) f = f or Fxp.A_PERMISSIONS
        if (atime >= 0 && mtime >= 0) f = f or Fxp.A_ACMODTIME
        u32(f)
        if (size >= 0) u64(size)
        if (uid >= 0 && gid >= 0) { u32(uid); u32(gid) }
        if (perm >= 0) u32(perm)
        if (atime >= 0 && mtime >= 0) { u32(atime.toInt()); u32(mtime.toInt()) }
        return this
    }
    /** Starts a packet: length placeholder + type (+ request id when [id] >= 0). */
    fun begin(type: Int, id: Int = -1): Buf { n = 0; u32(0); byte(type); if (id >= 0) u32(id); return this }
    fun finish(): Buf {
        val len = n - 4
        a[0] = (len ushr 24).toByte(); a[1] = (len ushr 16).toByte(); a[2] = (len ushr 8).toByte(); a[3] = len.toByte()
        return this
    }
}

/** Packet reader over one received payload (type byte already consumed by the dispatcher). */
internal class Rd(val a: ByteArray, var p: Int, val end: Int) {
    fun left() = end - p
    private fun need(k: Int) {
        if (k < 0 || p + k > end) throw FsException(FsError.PROTOCOL, null, "Malformed SFTP reply (truncated)")
    }
    fun byte(): Int { need(1); return a[p++].toInt() and 0xFF }
    fun u32(): Int {
        need(4)
        val v = ((a[p].toInt() and 0xFF) shl 24) or ((a[p + 1].toInt() and 0xFF) shl 16) or
            ((a[p + 2].toInt() and 0xFF) shl 8) or (a[p + 3].toInt() and 0xFF)
        p += 4; return v
    }
    fun u32L(): Long = u32().toLong() and 0xFFFFFFFFL
    fun u64(): Long = (u32L() shl 32) or u32L()
    fun bytes(): ByteArray {
        val len = u32()
        need(len)
        val r = a.copyOfRange(p, p + len); p += len; return r
    }
    /** Returns the [off, len] of a string field in [a] without copying. */
    fun span(): IntArray {
        val len = u32(); need(len)
        val r = intArrayOf(p, len); p += len; return r
    }
    fun str(): String = SftpPaths.decode(bytes())
    fun attrs(): Attrs {
        val f = u32()
        val size = if (f and Fxp.A_SIZE != 0) u64() else -1L
        var uid = -1; var gid = -1
        if (f and Fxp.A_UIDGID != 0) { uid = u32(); gid = u32() }
        val perm = if (f and Fxp.A_PERMISSIONS != 0) u32() else -1
        var at = -1L; var mt = -1L
        if (f and Fxp.A_ACMODTIME != 0) { at = u32L(); mt = u32L() }
        if (f and Fxp.A_EXTENDED != 0) {
            val c = u32()
            if (c < 0 || c > 10_000) throw FsException(FsError.PROTOCOL, null, "Malformed SFTP attrs (extended count $c)")
            repeat(c) { span(); span() }
        }
        return Attrs(f, size, uid, gid, perm, at, mt)
    }
}
