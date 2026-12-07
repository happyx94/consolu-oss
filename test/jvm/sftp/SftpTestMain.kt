package com.lulabs.consolu.sftptest

import org.junit.runner.Description
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import kotlin.system.exitProcess

/** Runs lane sftp-core's JVM tests and prints per-class counts + NUM lines (tools/sftp_test.sh, tools/sftp_it.sh). */
object SftpTestMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val run = LinkedHashMap<String, IntArray>() // class -> [run, failed, skipped]
        val failures = ArrayList<Failure>()
        val core = JUnitCore()
        core.addListener(object : RunListener() {
            private fun c(d: Description) = run.getOrPut(d.className.substringAfterLast('.')) { IntArray(3) }
            override fun testStarted(d: Description) { println("-- ${d.className.substringAfterLast('.')}.${d.methodName}") }
            override fun testFinished(d: Description) { c(d)[0]++ }
            override fun testFailure(f: Failure) { c(f.description)[1]++; failures.add(f); println("   FAILED: ${f.message}") }
            override fun testAssumptionFailure(f: Failure) { c(f.description)[2]++; println("   SKIPPED: ${f.message}") }
            override fun testIgnored(d: Description) { c(d)[2]++ }
        })
        val filter = System.getProperty("sftp.test.filter")
        val classes = args.map { Class.forName(it) }
        val t0 = System.currentTimeMillis()
        var req = Request.classes(*classes.toTypedArray())
        if (!filter.isNullOrBlank()) req = req.filterWith(object : org.junit.runner.manipulation.Filter() {
            // comma-separated substrings of the method or class name
            override fun shouldRun(d: Description) = d.methodName == null || filter.split(',').any { f -> f.isNotBlank() && (d.methodName.contains(f.trim()) || d.className.contains(f.trim())) }
            override fun describe() = "filter $filter"
        })
        val result = core.run(req)
        println("== per class (run / failed / skipped)")
        for ((k, v) in run) println(String.format("   %-28s %4d %4d %4d", k, v[0], v[1], v[2]))
        for ((i, f) in failures.withIndex()) {
            println("FAIL ${i + 1}) ${f.testHeader}: ${f.message}")
            f.trace.lineSequence().filter { it.contains("com.lulabs") || it.contains("Exception") }.take(10).forEach { println("      $it") }
        }
        println("== NUM lines")
        Metrics.all().forEach { println("   $it") }
        println("TOTAL run=${result.runCount} failed=${result.failureCount} ignored=${result.ignoreCount} time=${System.currentTimeMillis() - t0}ms")
        println(if (result.wasSuccessful()) "RESULT OK" else "RESULT FAILED")
        exitProcess(if (result.wasSuccessful()) 0 else 1)
    }
}
