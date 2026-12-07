package com.lulabs.consolu.ui.common

import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/**
 * Off-main work for ui screens (lane ui-wire, security review SHOULD-04): SAF document reads, Keystore AES-GCM seals
 * and fsync'd store writes must not run on the main thread (a cloud document provider or a first-use Keystore key can
 * block for seconds → ANR). Same pattern as CoreBinding's pool: cached daemon threads, the result posted back to main.
 */
object Bg {
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "consolu-ui-bg").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    /** Runs [work] off the main thread, then [done] on the main thread with its value or the exception it threw. */
    fun <T> run(work: () -> T, done: (Result<T>) -> Unit) {
        pool.execute {
            val r = try { Result.success(work()) } catch (t: Throwable) { Result.failure(t) }
            main.post { done(r) }
        }
    }
}
