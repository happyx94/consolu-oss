package com.lulabs.consolu.ui.files

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.lulabs.consolu.core.sftp.ByteSink
import com.lulabs.consolu.core.sftp.ByteSource
import com.lulabs.consolu.ui.files.model.FileKind
import com.lulabs.consolu.ui.files.model.CappedOutputStream
import com.lulabs.consolu.ui.files.model.FileKinds
import com.lulabs.consolu.ui.files.model.Names
import com.lulabs.consolu.ui.files.model.SavedOpen
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom

/*
 * Consolu 0.2 Files (lane files-ui): the phone side of transfers. SAF documents as ByteSource / ByteSink (streamed,
 * no temp copies), the Share cache (the only on-device copy: app cache, swept), and URI-permission bookkeeping so a
 * transfer that outlives the screen can still read / write its document.
 */

/** A document picked with ACTION_OPEN_DOCUMENT. [open] with an offset skips to it (resume). */
class SafSource(ctx: Context, val uri: Uri) : ByteSource {
    private val cr: ContentResolver = ctx.applicationContext.contentResolver
    override val displayName: String
    override val size: Long

    init {
        var n: String? = null; var s = -1L
        try {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0 && !c.isNull(ni)) n = c.getString(ni)
                    if (si >= 0 && !c.isNull(si)) s = c.getLong(si)
                }
            }
        } catch (_: RuntimeException) { }
        displayName = SafNames.clean(n ?: uri.lastPathSegment?.substringAfterLast('/') ?: "upload")
        size = s
    }

    override fun open(offset: Long): InputStream {
        val s = cr.openInputStream(uri) ?: throw IOException("The document can't be opened")
        var left = offset
        while (left > 0) {
            val k = s.skip(left)
            if (k <= 0) { if (s.read() < 0) { s.close(); throw IOException("The document is shorter than expected") }; left-- } else left -= k
        }
        return s
    }
}

/**
 * A document created with ACTION_CREATE_DOCUMENT (or inside a picked tree). Always rewritten from the start ("wt"):
 * not every provider supports append mode, so a retried download restarts instead of corrupting the file.
 */
class SafSink(ctx: Context, val uri: Uri, override val displayName: String) : ByteSink {
    private val cr: ContentResolver = ctx.applicationContext.contentResolver
    override fun open(append: Boolean): OutputStream =
        cr.openOutputStream(uri, "wt") ?: throw IOException("The document can't be written")
    override fun existingBytes(): Long = 0
}

/**
 * Share's cache copy: a plain file, so resume works. fix10 SHOULD-2-04: the stream itself stops at [limit] bytes
 * (counting what a resumed copy already holds), so a link to a huge file, a device or a FIFO can't fill the phone.
 */
class CacheSink(val file: File, override val displayName: String, private val limit: Long = ShareCache.MAX_BYTES) : ByteSink {
    override fun open(append: Boolean): OutputStream {
        file.parentFile?.mkdirs()
        val resume = append && file.exists()
        return CappedOutputStream(FileOutputStream(file, resume), limit, if (resume) file.length() else 0).also { last = it }
    }
    override fun existingBytes(): Long = if (file.isFile) file.length() else 0
    @Volatile private var last: CappedOutputStream? = null
    /** The last copy stopped at the cap (Share then says "up to 50 MB" instead of a write error). */
    val capHit: Boolean get() = last?.exceeded == true
}

object SafNames {
    /**
     * A display name safe as a single file name on the phone: no separators, control, bidi or zero-width characters,
     * ≤ 200 UTF-8 bytes cut on code points (fix10 NIT-2-01 / NIT-2-02; pure rule + tests in [Names.localFileName]).
     */
    fun clean(name: String): String = Names.localFileName(name)

    fun mime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        val m = if (ext.isNotEmpty()) MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) else null
        if (m != null) return m
        return when (FileKinds.classifyName(name)) {
            FileKind.CONFIG, FileKind.CODE, FileKind.TEXT, FileKind.LOG, FileKind.BACKUP -> "text/plain"
            else -> "application/octet-stream"
        }
    }
}

/** Persisted URI grants for documents a queued job still needs; released when the job is done or cleared. */
object SafGrants {
    private class Hold(val uri: Uri, val flags: Int)
    private val holds = HashMap<String, Hold>()

    fun hold(ctx: Context, jobId: String, uri: Uri, write: Boolean) {
        val flags = if (write) Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            else Intent.FLAG_GRANT_READ_URI_PERMISSION
        try {
            ctx.contentResolver.takePersistableUriPermission(uri, flags)
            synchronized(holds) { holds[jobId] = Hold(uri, flags) }
        } catch (_: SecurityException) {
            // Not persistable (some providers): the temporary grant still covers this process while it lives.
        }
    }

    /**
     * fix10 NIT-2-05: at process start (FilesHub.init) no job can still need a grant: the queue lives in memory, so a
     * crash or process death mid-download left its grant persisted for good. Release every persisted grant no live
     * hold covers. Files is the app's only user of persisted URI grants (grep takePersistableUriPermission).
     */
    fun releaseOrphans(ctx: Context) {
        val held = synchronized(holds) { holds.values.map { it.uri }.toSet() }
        val cr = ctx.contentResolver
        val perms = try { cr.persistedUriPermissions } catch (_: RuntimeException) { return }
        for (p in perms) {
            if (p.uri in held) continue
            val flags = (if (p.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                (if (p.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            if (flags != 0) try { cr.releasePersistableUriPermission(p.uri, flags) } catch (_: SecurityException) { }
        }
    }

    /** Releases grants of jobs that are finished for good ([keep] = ids still retryable or running). */
    fun releaseExcept(ctx: Context, keep: Set<String>) {
        val gone = synchronized(holds) { holds.keys.filter { it !in keep }.map { it to holds.remove(it)!! } }
        for ((_, h) in gone) {
            // A tree grant can cover several jobs: release only when no remaining job holds the same URI.
            val shared = synchronized(holds) { holds.values.any { it.uri == h.uri } }
            if (!shared) try { ctx.contentResolver.releasePersistableUriPermission(h.uri, h.flags) } catch (_: SecurityException) { }
        }
    }
}

/**
 * fix11 N11: the phone document each single-file download (ACTION_CREATE_DOCUMENT) was saved to, by job id, so the
 * finished row and the 「saved」 snack can Open it. Folder downloads (OPEN_DOCUMENT_TREE) are never registered. In
 * memory like the queue; an entry goes when its job leaves the queue ([retain]). While an entry lives, Files keeps the
 * job's persisted URI grant (FilesActivity.onTransfers), so the viewer can still be granted read access.
 */
object SavedDocs {
    class Doc(val uri: Uri, val name: String)
    private val docs = HashMap<String, Doc>()

    fun remember(jobId: String, uri: Uri, name: String) { synchronized(docs) { docs[jobId] = Doc(uri, name) } }
    fun of(jobId: String): Doc? = synchronized(docs) { docs[jobId] }
    fun ids(): Set<String> = synchronized(docs) { docs.keys.toHashSet() }
    /** Forgets jobs that left the queue (Clear finished). */
    fun retain(live: Set<String>) { synchronized(docs) { docs.keys.retainAll(live) } }

    /** ACTION_VIEW with a read grant and the type guessed from the name (the any-type wildcard when unknown). */
    fun viewIntent(d: Doc): Intent {
        val ext = d.name.substringAfterLast('.', "").lowercase()
        val m = if (ext.isNotEmpty()) MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) else null
        return Intent(Intent.ACTION_VIEW).setDataAndType(d.uri, SavedOpen.viewMime(d.name, m))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** The Share cache under cacheDir/fl_share/<token>/<name>, served read-only by [FilesShareProvider]. */
object ShareCache {
    const val DIR = "fl_share"
    const val AUTHORITY = "com.lulabs.consolu.files.share"
    /** Share downloads into the cache, so it's capped (the rest = Download). */
    const val MAX_BYTES = 50L shl 20
    private val rnd = SecureRandom()

    fun newFile(ctx: Context, name: String): File {
        val token = ByteArray(9).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val dir = File(File(ctx.cacheDir, DIR), token)
        dir.mkdirs()
        return File(dir, SafNames.clean(name))
    }

    fun uriFor(file: File): Uri = Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT).authority(AUTHORITY)
        .appendPath(file.parentFile!!.name).appendPath(file.name).build()

    /** Deletes share copies older than [maxAgeMs] (blocking; call off the main thread). */
    fun sweep(ctx: Context, maxAgeMs: Long) {
        val base = File(ctx.cacheDir, DIR)
        val now = System.currentTimeMillis()
        base.listFiles()?.forEach { d ->
            val newest = (d.listFiles()?.maxOfOrNull { it.lastModified() } ?: d.lastModified())
            if (now - newest > maxAgeMs) d.deleteRecursively()
        }
    }

    fun discard(file: File) { file.parentFile?.deleteRecursively() }
}

/** Creates a document for one download inside a picked tree (provider renames on a clash, e.g. "nginx (1).conf"). */
object SafTree {
    fun create(ctx: Context, tree: Uri, name: String): Uri? = try {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        DocumentsContract.createDocument(ctx.contentResolver, parent, SafNames.mime(name), SafNames.clean(name))
    } catch (_: Exception) { null }
}
