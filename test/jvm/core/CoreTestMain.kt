package com.lulabs.consolu.coretest

import org.junit.runner.Description
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import kotlin.system.exitProcess

/** Runs the app-core JVM tests and prints per-class counts (tools/core_test.sh). */
object CoreTestMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val run = LinkedHashMap<String, IntArray>() // class -> [run, failed, ignored]
        val failures = ArrayList<Failure>()
        val core = JUnitCore()
        core.addListener(object : RunListener() {
            private fun c(d: Description) = run.getOrPut(d.className.substringAfterLast('.')) { IntArray(3) }
            override fun testFinished(d: Description) { c(d)[0]++ }
            override fun testFailure(f: Failure) { c(f.description)[1]++; failures.add(f) }
            override fun testAssumptionFailure(f: Failure) { c(f.description)[2]++ }
            override fun testIgnored(d: Description) { c(d)[2]++ }
        })
        val classes = args.map { Class.forName(it) }
        val t0 = System.currentTimeMillis()
        val result = core.run(Request.classes(*classes.toTypedArray()))
        println("== per class (run / failed / skipped)")
        for ((k, v) in run) println(String.format("   %-26s %4d %4d %4d", k, v[0], v[1], v[2]))
        for ((i, f) in failures.withIndex()) {
            println("FAIL ${i + 1}) ${f.testHeader}: ${f.message}")
            f.trace.lineSequence().filter { it.contains("com.lulabs") }.take(6).forEach { println("      $it") }
        }
        println("TOTAL run=${result.runCount} failed=${result.failureCount} ignored=${result.ignoreCount} time=${System.currentTimeMillis() - t0}ms")
        println(if (result.wasSuccessful()) "RESULT OK" else "RESULT FAILED")
        exitProcess(if (result.wasSuccessful()) 0 else 1)
    }
}
