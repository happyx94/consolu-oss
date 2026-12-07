// Lu Labs — Consolu 1.2.25 vc72, lane C60-B: fix88 `card` against the REAL service/SshConnector.kt (FIX88_CONN_SRC: the
// tree's, or the vc71 copy for the CONTROL). ErrorCards.shellRefused (1.2.25 only) is reached by REFLECTION, so the CONTROL
// compiles and its misses are counted fails.
//   phone report 1.2.24 NIT 1: after 4 refused shells (fix87 reg "giveup": failure = PROTOCOL, net channel_failed) the
//   card said 「Unexpected reply」 with the real reason only under Details. 1.2.25: Fmt.causeError asks ErrorCards.shellRefused
//   first → 「Couldn't open a shell」 + why. ErrorCards.pick itself is unchanged (the Test-route rows keep their card).
package com.lulabs.consolu.service

private var pass = 0
private var fail = 0
private fun check(name: String, ok: Boolean, detail: String = "") {
    if (ok) pass++ else { fail++; println("FAIL [card] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun shellRefused(cause: FailureCause?, net: String?): Boolean? = try {
    val m = ErrorCards::class.java.methods.firstOrNull { it.name == "shellRefused" && it.parameterTypes.size == 2 }
    m?.invoke(ErrorCards, cause, net) as Boolean?
} catch (_: Throwable) { null }

fun main() {
    check("ErrorCards.shellRefused exists", ErrorCards::class.java.methods.any { it.name == "shellRefused" })
    check("PROTOCOL + channel_failed (the 4th refusal's give-up) → true", shellRefused(FailureCause.PROTOCOL, "channel_failed") == true)
    check("no cause + channel_failed → true", shellRefused(null, "channel_failed") == true)
    for (c in FailureCause.values()) if (c != FailureCause.PROTOCOL)
        check("$c + channel_failed → false (another cause keeps its card)", shellRefused(c, "channel_failed") == false)
    for (n in listOf(null, "", "protocol", "channel_refused", "lost", "not_ssh", "kex"))
        check("PROTOCOL + ${n?.let { "\"$it\"" }} → false", shellRefused(FailureCause.PROTOCOL, n) == false)
    // pick unchanged: the same pair still maps to its old card (the Test-route rows use pick directly)
    val card = ErrorCards.pick(FailureCause.PROTOCOL, "channel_failed", false) { true }
    check("ErrorCards.pick(PROTOCOL, channel_failed) unchanged = UNEXPECTED_REPLY", card?.toString() == "UNEXPECTED_REPLY", "$card")
    println("FIX88 CARD: $pass pass, $fail fail")
    System.exit(if (fail == 0) 0 else 1)
}
