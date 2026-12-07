package com.lulabs.consolu.ui.connect

import com.lulabs.consolu.core.model.Route
import java.util.Locale

/**
 * 0.2 (lane conn-fix, OBS-RC7-1): the connect prompts a screen shows, ONE sheet at a time, in arrival order.
 *
 * Two sessions to the same server reconnecting together used to stack two identical password sheets, so one tap
 * couldn't tell them apart and both ran into the server's login grace time. Now the first prompt shows, the rest wait
 * here; when it ends (answered, cancelled, timed out, superseded) the next live one shows.
 *
 * Pure JVM (no android.*), tested by `test/jvm/core/PromptQueueTest.kt`. [isDone] reads the prompt's own state, so a
 * prompt that ended while it waited is skipped, never shown.
 */
class PromptQueue<P : Any>(private val isDone: (P) -> Boolean) {
    private val waiting = ArrayList<P>()

    /** The prompt whose sheet is on screen, or null. */
    var current: P? = null
        private set

    /**
     * A prompt arrived (or was re-sent on resume). true = show it now (it is [current]); false = it waits, or is
     * already current / waiting / done.
     */
    fun offer(p: P): Boolean {
        if (isDone(p) || p == current || waiting.contains(p)) return false
        if (current == null || isDone(current!!)) {
            current = p
            return true
        }
        waiting.add(p)
        return false
    }

    /** [current] ended (its sheet closed). Returns the next live prompt to show (now [current]), or null. */
    fun advance(): P? {
        current = null
        while (waiting.isNotEmpty()) {
            val n = waiting.removeAt(0)
            if (!isDone(n)) { current = n; return n }
        }
        return null
    }

    /** Takes [p] out of the queue (answered together with another, see [PromptTargets]). Not for [current]. */
    fun remove(p: P): Boolean = waiting.remove(p)

    /** Live prompts behind [current], arrival order. */
    fun waiting(): List<P> = waiting.filter { !isDone(it) }

    /** Drops waiting prompts that ended. */
    fun prune() { waiting.removeAll { isDone(it) } }

    /** Screen left: forget the waiting prompts, and [current] too unless [keepCurrent] (the Access sheet survives its own Custom Tab). */
    fun clear(keepCurrent: Boolean = false) {
        waiting.clear()
        if (!keepCurrent) current = null
    }

    val size: Int get() = (if (current != null) 1 else 0) + waiting.size
}

/**
 * OBS-RC7-1: which waiting password prompts one typed password may answer too ("Use for N waiting sessions of
 * user@host"). Same server + same user + the same kind of question — never a one-time code (reusing it can't work
 * and would burn the user's tries).
 *
 * fix10-core (security-0.2 SHOULD-2-06): "same server" includes the ROUTE, which is what actually picks the server:
 * [Route.Direct] connects to host:port; a [Route.CloudflareAccess] host reaches whatever its Access hostname's tunnel
 * points at (its hostname/port are informational). Two hosts that both read deploy@localhost:22 behind two Access
 * hostnames, or a Direct 10.0.0.5 and an Access host whose inner name is 10.0.0.5, never share one password.
 */
object PromptTargets {
    /** [route] = [routeKey]: "direct" or "access:<access hostname>". Not shown ([toString] is the switch's label). */
    data class Target(val user: String, val host: String, val port: Int, val route: String = DIRECT) {
        override fun toString() = "$user@$host" + if (port != 22) ":$port" else ""
    }

    const val DIRECT = "direct"

    fun target(user: String, hostname: String, port: Int, route: String = DIRECT) =
        Target(user, normHost(hostname), port, route)

    /** The server-deciding part of a host's route (see the object doc). */
    fun routeKey(r: Route): String = when (r) {
        is Route.Direct -> DIRECT
        is Route.CloudflareAccess -> "access:" + normHost(r.accessHostname)
        // 0.4 (net04, P-5): a jump target's hostname is resolved by its last hop, so the hop chain (saved host ids, in
        // order) picks the server: the same user@10.0.0.5 behind two different bastions never shares one password.
        is Route.Jump -> "jump:" + r.via.joinToString(",")
    }

    private fun normHost(h: String) = h.trim().trimEnd('.').lowercase(Locale.ROOT)

    private val ONE_TIME = Regex(
        "(?i)(code|otp|token|one[- ]?time|verif|2fa|mfa|totp|passcode|\\bpin\\b|驗證|验证|動態|动态|一次性)",
    )

    /** Normalized question: "Password:" == "password" == "consolupw@host's password: ". */
    fun question(text: String?): String {
        val t = text?.trim()?.trimEnd(':')?.trim()?.lowercase(Locale.ROOT) ?: return "password"
        if (t.isEmpty() || t == "password" || t.endsWith("'s password") || t.endsWith("’s password")) return "password"
        return t
    }

    /** A question whose answer can be typed once and used for several sessions. */
    fun reusable(text: String?): Boolean = !ONE_TIME.containsMatchIn(text ?: "")

    /**
     * The waiting prompts [current] may answer as well: same [Target], same [question], reusable. [targetOf] and
     * [textOf] read a prompt; [others] is usually [PromptQueue.waiting].
     */
    fun <P> shareable(current: P, others: List<P>, targetOf: (P) -> Target?, textOf: (P) -> String?): List<P> {
        val t = targetOf(current) ?: return emptyList()
        val q = textOf(current)
        if (!reusable(q)) return emptyList()
        val qn = question(q)
        return others.filter { o -> o !== current && targetOf(o) == t && reusable(textOf(o)) && question(textOf(o)) == qn }
    }
}
