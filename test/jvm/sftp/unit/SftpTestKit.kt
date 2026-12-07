package com.lulabs.consolu.sftptest

import com.lulabs.consolu.core.sftp.SftpClient
import com.lulabs.consolu.core.sftp.SftpOptions
import com.lulabs.consolu.core.ssh.RawChannel
import com.lulabs.consolu.core.ssh.RawChannelEnd
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/*
 * Lane sftp-core test kit (test-only, never shipped): a RawChannel over a local OpenSSH sftp-server process
 * (ProcessBuilder pipes), a channel that "loses the connection" after N bytes, deterministic data streams and
 * hashing sinks.
 */

const val SFTP_SERVER = "/usr/lib/openssh/sftp-server"

object Metrics {
    private val lines = java.util.Collections.synchronizedList(ArrayList<String>())
    fun num(key: String, value: Any) { val l = "NUM $key=$value"; lines.add(l); println(l) }
    fun all(): List<String> = lines.toList()
}

fun testRoot(): File {
    val p = System.getProperty("sftp.test.root") ?: (System.getProperty("java.io.tmpdir") + "/sftp-core-test")
    return File(p).apply { mkdirs() }
}

/** A fresh empty dir under the test root. */
fun freshDir(name: String): File {
    val d = File(testRoot(), name)
    if (d.exists()) sh("chmod -R u+rwx '${d.absolutePath}' 2>/dev/null; rm -rf '${d.absolutePath}'")
    d.mkdirs()
    return d
}

/** Runs a local shell line (test setup only); returns stdout; throws on non-zero exit. */
fun sh(cmd: String): String {
    val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
    val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
    if (!p.waitFor(120, TimeUnit.SECONDS)) { p.destroyForcibly(); error("timeout: $cmd") }
    if (p.exitValue() != 0) error("sh rc=${p.exitValue()}: $cmd\n$out")
    return out
}

class ProcessRawChannel(cmd: List<String>, dir: File? = null) : RawChannel {
    val proc: Process = ProcessBuilder(cmd).apply { if (dir != null) directory(dir) }.start()
    override val input: InputStream = proc.inputStream
    override val output: OutputStream = proc.outputStream
    override val stderr: InputStream = proc.errorStream
    private val closed = AtomicBoolean(false)
    @Volatile private var listener: ((RawChannelEnd) -> Unit)? = null
    private val fired = AtomicBoolean(false)
    @Volatile private var end: RawChannelEnd? = null
    init {
        Thread({
            val rc = try { proc.waitFor() } catch (_: InterruptedException) { -1 }
            end = RawChannelEnd(rc, null, connectionLost = false)
            fire()
        }, "proc-watch").apply { isDaemon = true; start() }
    }
    private fun fire() {
        val l = listener ?: return
        val e = end ?: return
        if (fired.compareAndSet(false, true)) l(e)
    }
    override val exitStatus: Int? get() = if (proc.isAlive) null else proc.exitValue()
    override val isOpen: Boolean get() = proc.isAlive && !closed.get()
    override fun setOnClosed(listener: ((RawChannelEnd) -> Unit)?) { this.listener = listener; fire() }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try { output.close() } catch (_: Exception) { }
        proc.descendants().forEach { it.destroyForcibly() } // like a channel close: the remote command's children go too
        proc.destroy()
        if (!proc.waitFor(2, TimeUnit.SECONDS)) proc.destroyForcibly()
    }
}

/** Wraps a channel; after [dropAfter] bytes of server→client data it kills the channel (a lost connection). */
class DroppingChannel(private val inner: RawChannel, @Volatile var dropAfter: Long) : RawChannel {
    val seen = AtomicLong()
    val dropped = AtomicBoolean(false)
    override val input: InputStream = object : InputStream() {
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (dropped.get()) return -1
            val left = dropAfter - seen.get()
            if (left <= 0) { drop(); return -1 }
            val n = inner.input.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) seen.addAndGet(n.toLong())
            return n
        }
    }
    override val output: OutputStream get() = inner.output
    override val stderr: InputStream get() = inner.stderr
    override val exitStatus: Int? get() = inner.exitStatus
    override val isOpen: Boolean get() = !dropped.get() && inner.isOpen
    @Volatile private var l: ((RawChannelEnd) -> Unit)? = null
    fun drop() {
        if (dropped.compareAndSet(false, true)) {
            inner.close()
            l?.invoke(RawChannelEnd(null, null, connectionLost = true))
        }
    }
    override fun setOnClosed(listener: ((RawChannelEnd) -> Unit)?) { l = listener; inner.setOnClosed { e -> if (!dropped.get()) listener?.invoke(e) } }
    override fun close() { inner.close() }
}

fun serverChannel(dir: File): ProcessRawChannel = ProcessRawChannel(listOf(SFTP_SERVER, "-d", dir.absolutePath), dir)

fun client(dir: File, opts: SftpOptions = SftpOptions()): SftpClient = SftpClient.start(serverChannel(dir), options = opts)

/** Deterministic pseudo-random bytes (xorshift64*), [size] long. */
class PrngStream(private val size: Long, seed: Long = 0x5EEDL) : InputStream() {
    private var x = seed or 1L
    private var pos = 0L
    private var word = 0L
    private var wpos = 8
    private fun nextByte(): Int {
        if (wpos == 8) { x = x xor (x ushr 12); x = x xor (x shl 25); x = x xor (x ushr 27); word = x * 2685821657736338717L; wpos = 0 }
        val b = ((word ushr (8 * wpos)) and 0xFF).toInt(); wpos++; return b
    }
    override fun read(): Int { if (pos >= size) return -1; pos++; return nextByte() }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (pos >= size) return -1
        val n = minOf(len.toLong(), size - pos).toInt()
        for (i in 0 until n) b[off + i] = nextByte().toByte()
        pos += n
        return n
    }
}

fun sha256(s: InputStream): String {
    val md = MessageDigest.getInstance("SHA-256")
    val b = ByteArray(1 shl 16)
    while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) }
    return md.digest().joinToString("") { String.format("%02x", it.toInt() and 0xFF) }
}

fun sha256(f: File): String = f.inputStream().use { sha256(it) }

class HashSink : OutputStream() {
    private val md = MessageDigest.getInstance("SHA-256")
    var count = 0L; private set
    override fun write(b: Int) { md.update(b.toByte()); count++ }
    override fun write(b: ByteArray, off: Int, len: Int) { md.update(b, off, len); count += len }
    fun hex(): String = md.digest().joinToString("") { String.format("%02x", it.toInt() and 0xFF) }
}

fun mbps(bytes: Long, ms: Long): String = String.format("%.1f", bytes * 8.0 / 1e6 / (ms.coerceAtLeast(1) / 1000.0))

fun modeOf(f: File): Int = sh("stat -c %a '${f.absolutePath}'").trim().toInt(8)
fun oct(s: String): Int = s.toInt(8)

class FileSink(val f: File) : com.lulabs.consolu.core.sftp.ByteSink {
    override val displayName: String get() = f.name
    val opens = java.util.concurrent.CopyOnWriteArrayList<Pair<Boolean, Long>>() // (append, existingBytes at open)
    override fun open(append: Boolean): java.io.OutputStream { opens.add(append to existingBytes()); return java.io.FileOutputStream(f, append) }
    override fun existingBytes(): Long = if (f.exists()) f.length() else 0
}

class FileSource(val f: File) : com.lulabs.consolu.core.sftp.ByteSource {
    override val displayName: String get() = f.name
    override val size: Long get() = f.length()
    override fun open(offset: Long): java.io.InputStream = java.io.FileInputStream(f).apply { skip(offset) }
}

