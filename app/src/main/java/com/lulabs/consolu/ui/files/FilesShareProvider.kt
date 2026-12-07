package com.lulabs.consolu.ui.files

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/*
 * Consolu 0.2 Files (lane files-ui): framework-only stand-in for AndroidX FileProvider, for "Share to…". Serves exactly
 * the files under cacheDir/fl_share/<token>/<name> (ShareCache), read-only, to apps the share Intent grants
 * (exported=false + grantUriPermissions=true in the manifest). Nothing else is reachable: the path is canonicalised
 * and must sit exactly two levels under the share directory.
 */
class FilesShareProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun fileFor(uri: Uri): File? {
        val ctx = context ?: return null
        val segs = uri.pathSegments
        if (segs.size != 2 || segs.any { it.isEmpty() || it == "." || it == ".." || '/' in it }) return null
        val base = File(ctx.cacheDir, ShareCache.DIR).canonicalFile
        val f = File(File(base, segs[0]), segs[1]).canonicalFile
        if (f.parentFile?.parentFile != base || !f.isFile) return null
        return f
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
                       sortOrder: String?): Cursor? {
        val f = fileFor(uri) ?: return null
        val cols = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            .filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }.toTypedArray()
        val c = MatrixCursor(cols, 1)
        c.addRow(cols.map { if (it == OpenableColumns.DISPLAY_NAME) f.name else f.length() })
        return c
    }

    override fun getType(uri: Uri): String? = fileFor(uri)?.let { SafNames.mime(it.name) }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read-only")
        val f = fileFor(uri) ?: throw FileNotFoundException(uri.lastPathSegment ?: "")
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("read-only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
