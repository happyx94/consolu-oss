package com.lulabs.consolu.ui.importer

import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.FsCancel
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.RemoteFs
import java.io.ByteArrayOutputStream

/**
 * Lane ui04-hosts (0.4): [ConfigFs] over a session's SFTP client (pure, no android.*). stat follows links, so a
 * symlinked config or include works; a symlink in a listing counts as a candidate and [size] decides (null = not a
 * regular file). Never reads more than asked: openRead is closed after `max` bytes.
 */
class SftpConfigFs(private val fs: RemoteFs) : ConfigFs {
    private val homeDir: String by lazy { fs.home().let { if (it.length > 1) it.trimEnd('/') else it } }

    override fun home(): String = homeDir

    override fun list(dir: String): List<Pair<String, Boolean>>? = list(dir, Int.MAX_VALUE)

    /** secfix04 I-5: stops the READDIR loop (cooperative cancel) once [max] names are in. */
    override fun list(dir: String, max: Int): List<Pair<String, Boolean>>? {
        val cancel = FsCancel()
        val out = ArrayList<Pair<String, Boolean>>()
        try {
            fs.list(dir, cancel) { batch ->
                for (e in batch) {
                    if (out.size >= max) break
                    out.add(e.name to (e.type == EntryType.FILE || e.type == EntryType.SYMLINK))
                }
                if (out.size >= max) cancel.cancel()
            }
        } catch (e: FsException) {
            if (e.error == FsError.CANCELLED && cancel.isCancelled && out.size >= max) return out // our own stop
            if (e.error == FsError.CONNECTION_LOST || e.error == FsError.CANCELLED) throw e
            return null
        }
        return out
    }

    override fun size(path: String): Long? = try {
        val e = fs.stat(path)
        if (e.type == EntryType.FILE) e.size.coerceAtLeast(0) else null
    } catch (e: FsException) {
        if (e.error == FsError.CONNECTION_LOST || e.error == FsError.CANCELLED) throw e
        null
    }

    override fun read(path: String, max: Int): String {
        if (max <= 0) return ""
        val out = ByteArrayOutputStream(minOf(max, 64 * 1024))
        fs.openRead(path).use { inp ->
            val buf = ByteArray(16 * 1024)
            while (out.size() < max) {
                val n = inp.read(buf, 0, minOf(buf.size, max - out.size()))
                if (n < 0) break
                out.write(buf, 0, n)
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}
