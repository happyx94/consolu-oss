package com.lulabs.consolu.fwdtest

/* Lu Labs (Consolu 0.4, lane net04): runs the fwd suite. Arg 1 = name filter ("-" = all). Exit 1 on any failure. */
fun main(args: Array<String>) {
    T.filter = args.getOrNull(0) ?: "-"
    val t0 = System.currentTimeMillis()
    val before = liveNames()
    val threads0 = Thread.activeCount()
    socks5Tests()
    forwarderTests()
    jumpChainTests()
    forwardManagerTests()
    val ms = System.currentTimeMillis() - t0
    // Threads that tests shut down (executor shutdownNow, closed sockets) may still be exiting: let them settle ≤ 3 s,
    // then name whatever is left beyond the start set, so "threads at end" is a measurement, not a race.
    val settleT0 = System.currentTimeMillis()
    while (Thread.activeCount() > threads0 && System.currentTimeMillis() - settleT0 < 3_000) Thread.sleep(50)
    val extra = liveNames() - before
    println("== fwd tests: pass=${T.pass} fail=${T.fail} total=${T.pass + T.fail} in $ms ms " +
        "(threads at start $threads0, at end ${Thread.activeCount()} after ${System.currentTimeMillis() - settleT0} ms settle, " +
        "consolu-fwd-* left ${threadsNamed("consolu-fwd-")})")
    if (extra.isNotEmpty()) println("   threads alive now that weren't at start: ${extra.sorted().joinToString(", ")}")
    if (T.fail > 0) println("FAILED: ${T.failures.joinToString(", ")}")
    System.exit(if (T.fail == 0 && T.pass > 0) 0 else 1)
}

/** Names of the live threads in this thread group (the ones Thread.activeCount() counts); "(d)" marks a daemon. */
private fun liveNames(): List<String> {
    val a = arrayOfNulls<Thread>(Thread.activeCount() + 16)
    val n = Thread.currentThread().threadGroup.enumerate(a)
    return (0 until n).mapNotNull { a[it] }.filter { it.isAlive }.map { "${it.name}${if (it.isDaemon) "(d)" else ""}" }
}
