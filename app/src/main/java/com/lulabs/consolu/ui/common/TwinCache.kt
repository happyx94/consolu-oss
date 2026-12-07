package com.lulabs.consolu.ui.common

/**
 * 1.2.15 fix71 (C48-B, rev-vc61 NIT-3 + NIT-4): the one cache behind Fmt's language twin (Fmt.textContext for the relative-time
 * words, fix69, and Fmt.pluralRes for every quantity string, fix70 — before 1.2.15 two separate mechanisms).
 *  - At most [cap] made values, keyed by language tag; full → cleared (a phone uses one or two text languages).
 *  - A [make] that returns null or throws a RuntimeException is remembered too (at most [cap] failed tags), so a failing
 *    createConfigurationContext isn't retried on every plural call; the caller then keeps the screen's own Resources.
 *  - Never holds null; every read and write under one lock (plural calls also come from the session service thread).
 * Pure (no android.*): JVM-tested by tools/fix71_test.sh.
 */
class TwinCache<T : Any>(private val cap: Int = 4) {
    private val made = HashMap<String, T>()
    private val failed = HashSet<String>()

    fun get(tag: String, make: () -> T?): T? = synchronized(this) {
        made[tag]?.let { return it }
        if (tag in failed) return null
        val v = try { make() } catch (_: RuntimeException) { null }
        if (v == null) {
            if (failed.size >= cap) failed.clear()
            failed.add(tag)
        } else {
            if (made.size >= cap) made.clear()
            made[tag] = v
        }
        v
    }

    /** For tests: how many made / failed tags are held now. */
    fun sizes(): Pair<Int, Int> = synchronized(this) { made.size to failed.size }
}
