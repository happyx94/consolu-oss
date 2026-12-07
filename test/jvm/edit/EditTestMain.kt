package com.lulabs.consolu.edittest

import org.junit.runner.Description
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import kotlin.system.exitProcess

/** Measured values printed at the end of a run (NUM lines; never file content or secrets). */
object Metrics {
    private val list = java.util.Collections.synchronizedList(ArrayList<String>())
    fun num(key: String, value: Any) { list.add("NUM $key=$value") }
    fun all(): List<String> = ArrayList(list)
}

/** Runs lane edit-core's JVM tests (tools/edit_test.sh, tools/edit_it.sh) and prints per-class counts + NUM lines. */
object EditTestMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val run = LinkedHashMap<String, IntArray>() // class -> [run, failed, skipped]
        val failures = ArrayList<Failure>()
        val core = JUnitCore()
        core.addListener(object : RunListener() {
            private fun c(d: Description) = run.getOrPut(d.className.substringAfterLast('.')) { IntArray(3) }
            override fun testStarted(d: Description) { println("-- ${d.className.substringAfterLast('.')}.${d.methodName}") }
            override fun testFinished(d: Description) { c(d)[0]++ }
            override fun testFailure(f: Failure) { c(f.description)[1]++; failures.add(f); println("   FAILED: ${f.message?.take(400)}") }
            override fun testAssumptionFailure(f: Failure) { c(f.description)[2]++; println("   SKIPPED: ${f.message}") }
            override fun testIgnored(d: Description) { c(d)[2]++ }
        })
        val filter = System.getProperty("edit.test.filter")
        val classes = args.map { Class.forName(it) }
        val t0 = System.currentTimeMillis()
        var req = Request.classes(*classes.toTypedArray())
        if (!filter.isNullOrBlank()) req = req.filterWith(object : org.junit.runner.manipulation.Filter() {
            override fun shouldRun(d: Description) = d.methodName == null || filter.split(',').any { f -> f.isNotBlank() && (d.methodName.contains(f.trim()) || d.className.contains(f.trim())) }
            override fun describe() = "filter $filter"
        })
        val result = core.run(req)
        println("== per class (run / failed / skipped)")
        for ((k, v) in run) println(String.format("   %-28s %4d %4d %4d", k, v[0], v[1], v[2]))
        for ((i, f) in failures.withIndex()) {
            println("FAIL ${i + 1}) ${f.testHeader}: ${f.message?.take(600)}")
            f.trace.lineSequence().filter { it.contains("com.lulabs") || it.contains("Exception") }.take(12).forEach { println("      $it") }
        }
        println("== NUM lines")
        Metrics.all().forEach { println("   $it") }
        println("TOTAL run=${result.runCount} failed=${result.failureCount} ignored=${result.ignoreCount} time=${System.currentTimeMillis() - t0}ms")
        println(if (result.wasSuccessful()) "RESULT OK" else "RESULT FAILED")
        exitProcess(if (result.wasSuccessful()) 0 else 1)
    }
}
