package com.lulabs.consolu.core.edit

import com.lulabs.consolu.core.ssh.SshSession
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/*
 * Consolu core/edit — ready Exec adapters (pure JVM; no android.*).
 *
 *   Execs.of(session)                          SshSession.exec on the same login (tests, or a host holding an SshSession)
 *   Execs.fromCallback { cmd, timeout, done -> sm.exec(sessionId, cmd, timeout) { out, fail -> done(out?.let {
 *       Execs.outcome(it.stdout, it.stderr, it.exitCode, it.timedOut, it.truncated, ms) }, fail) } }
 *                                              any callback API (SessionManager.exec posts `done` on the main thread:
 *                                              then the blocking caller MUST be a background thread, never main)
 * Output is decoded as UTF-8 (bad bytes → U+FFFD) and capped at Validators.OUTPUT_CAP chars per stream (truncated = true).
 */
object Execs {
    fun outcome(stdout: ByteArray, stderr: ByteArray, exit: Int?, timedOut: Boolean, truncated: Boolean, ms: Long): ExecOutcome {
        val cap = Validators.OUTPUT_CAP
        var cut = truncated
        fun text(b: ByteArray): String {
            val s = String(b, Charsets.UTF_8)
            if (s.length <= cap) return s
            cut = true
            return s.substring(0, cap)
        }
        val o = text(stdout); val e = text(stderr)
        return ExecOutcome(exit, o, e, timedOut, cut, ms)
    }

    /** SshSession.exec (no PTY, same login); ConnectError (an IOException) passes through. */
    fun of(session: SshSession): Exec = Exec { command, timeoutMs ->
        val t0 = System.nanoTime()
        val r = session.exec(command, timeoutMs, Validators.OUTPUT_CAP + 1024)
        outcome(r.stdout, r.stderr, r.exitCode, r.timedOut, r.truncated, (System.nanoTime() - t0) / 1_000_000)
    }

    /**
     * Blocks on a callback-style exec. [submit] must call `done` exactly once (outcome, or null + the failure). A failure
     * becomes an IOException (CONNECTION_LOST in SaveEngine); no answer within timeout + 15 s also does.
     */
    fun fromCallback(submit: (command: String, timeoutMs: Long, done: (ExecOutcome?, Throwable?) -> Unit) -> Unit): Exec =
        Exec { command, timeoutMs ->
            val latch = CountDownLatch(1)
            val res = AtomicReference<ExecOutcome?>(null)
            val err = AtomicReference<Throwable?>(null)
            submit(command, timeoutMs) { o, f -> res.set(o); err.set(f); latch.countDown() }
            if (!latch.await(timeoutMs + 15_000, TimeUnit.MILLISECONDS)) throw IOException("The command didn't answer in time")
            res.get() ?: throw (err.get() as? IOException ?: IOException(err.get()?.message ?: "The command couldn't run", err.get()))
        }
}

/** The adapter the brief names: SshSession.exec as an [Exec] (same as Execs.of). */
fun execOf(session: SshSession): Exec = Execs.of(session)
