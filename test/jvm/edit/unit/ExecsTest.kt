package com.lulabs.consolu.edittest.unit

import com.lulabs.consolu.core.edit.ExecOutcome
import com.lulabs.consolu.core.edit.Execs
import com.lulabs.consolu.core.edit.Validators
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.Executors

class ExecsTest {
    @Test fun outcomeDecodesAndCaps() {
        val o = Execs.outcome("ok 中文\n".toByteArray(), byteArrayOf('e'.code.toByte(), 0xFF.toByte()), 0, false, false, 12)
        assertEquals("ok 中文\n", o.stdout); assertEquals("e\uFFFD", o.stderr); assertTrue(o.ok); assertFalse(o.truncated); assertEquals(12, o.ms)
        assertEquals("e\uFFFD\nok 中文", o.combined)
        val big = ByteArray(Validators.OUTPUT_CAP + 10) { 'x'.code.toByte() }
        val c = Execs.outcome(big, ByteArray(0), 1, false, false, 1)
        assertEquals(Validators.OUTPUT_CAP, c.stdout.length); assertTrue(c.truncated); assertFalse(c.ok)
        assertTrue(Execs.outcome(ByteArray(0), ByteArray(0), 0, false, true, 1).truncated)
        assertFalse(ExecOutcome(0, "", "", true, false, 1).ok)
        assertFalse(ExecOutcome(null, "", "", false, false, 1).ok)
    }

    @Test fun fromCallbackBlocksUntilDoneOnAnotherThread() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            var seenCmd: String? = null; var seenTimeout = 0L
            val ex = Execs.fromCallback { cmd, timeout, done ->
                seenCmd = cmd; seenTimeout = timeout
                pool.execute { Thread.sleep(50); done(Execs.outcome("hi".toByteArray(), ByteArray(0), 0, false, false, 50), null) }
            }
            val o = ex.run("sh -c 'echo hi'", 5000)
            assertEquals("hi", o.stdout); assertEquals("sh -c 'echo hi'", seenCmd); assertEquals(5000, seenTimeout)
            val failing = Execs.fromCallback { _, _, done -> pool.execute { done(null, IOException("Connection lost")) } }
            try { failing.run("x", 1000); fail() } catch (e: IOException) { assertEquals("Connection lost", e.message) }
            val other = Execs.fromCallback { _, _, done -> done(null, IllegalStateException("boom")) }
            try { other.run("x", 1000); fail() } catch (e: IOException) { assertEquals("boom", e.message) }
            val none = Execs.fromCallback { _, _, done -> done(null, null) }
            try { none.run("x", 1000); fail() } catch (e: IOException) { }
        } finally { pool.shutdownNow() }
    }
}
