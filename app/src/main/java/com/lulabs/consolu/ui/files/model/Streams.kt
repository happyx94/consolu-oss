package com.lulabs.consolu.ui.files.model

import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream

/*
 * Consolu 0.2 Files (fix10, security SHOULD-2-04): a byte cap that holds wherever the size came from. Share copies a
 * remote file into the app cache; the listing's size is the lstat size, so a symlink to a 20 GB log, /dev/zero or a
 * FIFO would otherwise copy without end. Pure Kotlin (java.io only), JVM-tested in test/jvm/files.
 */

/** Thrown when a write would pass the cap; nothing past [limit] is written. */
class CapExceededException(val limit: Long) : IOException("Larger than the ${limit shr 20} MB limit")

/**
 * Passes writes to [out] until [limit] bytes in total; [already] = bytes already in the destination (a resumed
 * download appends). A write that would cross the cap throws [CapExceededException] without writing any of it.
 */
class CappedOutputStream(out: OutputStream, private val limit: Long, already: Long = 0) : FilterOutputStream(out) {
    var written: Long = already.coerceAtLeast(0); private set
    /** true once a write hit the cap (the copy is incomplete and should be discarded). */
    @Volatile var exceeded: Boolean = false; private set

    private fun room(n: Int) { if (n > 0 && written + n > limit) { exceeded = true; throw CapExceededException(limit) } }

    override fun write(b: Int) { room(1); out.write(b); written++ }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len <= 0) return
        room(len); out.write(b, off, len); written += len
    }

    override fun write(b: ByteArray) = write(b, 0, b.size)
}
