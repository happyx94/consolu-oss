package com.lulabs.consolu.ui.edit.recent

import com.lulabs.consolu.core.edit.RecentFiles

// Lane fix17r (RC16-P02): pure-JVM test of RecentUndo (the Recent sheet's inline Undo rules) driving core/edit's
// RecentFiles through RecentRules.restore, the way RecentSheet does (remove → removed(); Undo → undo(token) →
// restore with the entry's own time; timer → expire(token); next action → end()). No JUnit: run by
// tools/fix17r_test.sh (main → "FIX17R JVM: N/N passed", exit 1 on any fail).

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private const val H = "h1"

/** The sheet's flow, minus the views. */
private class Sim(val r: RecentFiles = RecentFiles()) {
    val undo = RecentUndo()
    fun paths() = r.list(H).map { it.first }
    fun remove(path: String): RecentUndo.Pending {
        val at = r.list(H).first { it.first == path }.second
        r.remove(H, path)
        return undo.removed(path, at)
    }
    fun tapUndo(token: Int): Boolean {
        val q = undo.undo(token) ?: return false
        RecentRules.restore(r, H, q.path, q.atMillis)
        return true
    }
}

private fun five(now: Long): Sim {
    val s = Sim()
    for (i in 0 until 5) s.r.add(H, "/etc/f$i.conf", now - i * 60_000L) // f0 newest … f4 oldest
    s.r.add("h2", "/srv/x.yml", now - 500)
    return s
}

fun main() {
    val now = 1_763_000_000_000L
    val up = 5_000_000L // uptime clock for the guard

    // 1. remove the 3rd of 5 → Undo → same list, same time, same place; other host untouched
    run {
        val s = five(now); val before = s.r.list(H)
        val p = s.remove("/etc/f2.conf")
        check("u1_removed", s.paths() == listOf("/etc/f0.conf", "/etc/f1.conf", "/etc/f3.conf", "/etc/f4.conf")) { "${s.paths()}" }
        check("u1_pending_is_it", s.undo.pending?.path == "/etc/f2.conf" && s.undo.pending?.atMillis == now - 120_000L)
        check("u1_undo_ok", s.tapUndo(p.token))
        check("u1_back_in_place", s.r.list(H) == before) { "got=${s.r.list(H)} want=$before" }
        check("u1_nothing_pending", s.undo.pending == null)
        check("u1_other_host", s.r.list("h2") == listOf(Pair("/srv/x.yml", now - 500)))
        // 2. Undo works once: a second tap (double tap, TalkBack + finger) does nothing
        check("u2_undo_once", !s.tapUndo(p.token) && s.r.list(H) == before)
    }
    // 3. two removals: only the newest is undoable; the first stays removed
    run {
        val s = five(now)
        val a = s.remove("/etc/f1.conf"); val b = s.remove("/etc/f3.conf")
        check("u3_old_token_dead", !s.tapUndo(a.token) && "/etc/f1.conf" !in s.paths()) { "${s.paths()}" }
        check("u3_new_token_ok", s.tapUndo(b.token))
        check("u3_order", s.paths() == listOf("/etc/f0.conf", "/etc/f2.conf", "/etc/f3.conf", "/etc/f4.conf")) { "${s.paths()}" }
    }
    // 4. a stale timer (first removal's) never ends the newer removal's undo
    run {
        val s = five(now)
        val a = s.remove("/etc/f0.conf"); val b = s.remove("/etc/f4.conf")
        check("u4_stale_expire_false", !s.undo.expire(a.token, up))
        check("u4_still_pending_b", s.undo.pending?.token == b.token)
        check("u4_no_guard_from_stale", !s.undo.tapsBlocked(up))
        check("u4_b_undo_ok", s.tapUndo(b.token) && s.paths().last() == "/etc/f4.conf") { "${s.paths()}" }
    }
    // 5. timeout: expire → gone, Undo dead, taps guarded for 450 ms only
    run {
        val s = five(now)
        val p = s.remove("/etc/f2.conf")
        check("u5_expire_true", s.undo.expire(p.token, up))
        check("u5_expire_twice_false", !s.undo.expire(p.token, up + 10))
        check("u5_undo_after_timeout_dead", !s.tapUndo(p.token) && "/etc/f2.conf" !in s.paths())
        check("u5_guard_at_0", s.undo.tapsBlocked(up))
        check("u5_guard_at_449", s.undo.tapsBlocked(up + RecentUndo.TAP_GUARD_MS - 1))
        check("u5_guard_off_at_450", !s.undo.tapsBlocked(up + RecentUndo.TAP_GUARD_MS))
        check("u5_window_8s", RecentUndo.WINDOW_MS == 8_000L)
    }
    // 6. the next action (open a file, close the sheet) ends the undo, with no tap guard
    run {
        val s = five(now)
        val p = s.remove("/etc/f2.conf")
        s.undo.end()
        check("u6_end_kills_undo", !s.tapUndo(p.token) && s.undo.pending == null)
        check("u6_end_no_guard", !s.undo.tapsBlocked(up))
        check("u6_expire_after_end_false", !s.undo.expire(p.token, up))
    }
    // 7. "Clear the list" confirmed while an undo is pending: end + clear → empty, Undo dead
    run {
        val s = five(now)
        val p = s.remove("/etc/f2.conf")
        s.undo.end(); s.r.clear(H)
        check("u7_clear_empty", s.paths().isEmpty())
        check("u7_undo_dead", !s.tapUndo(p.token) && s.paths().isEmpty())
    }
    // 8. full list (20): remove the oldest, Undo → back at the end, still 20
    run {
        val s = Sim()
        for (i in 0 until 20) s.r.add(H, "/var/f$i", now - i * 1_000L)
        val before = s.r.list(H)
        val p = s.remove("/var/f19")
        check("u8_19", s.paths().size == 19)
        check("u8_undo_full", s.tapUndo(p.token) && s.r.list(H) == before) { "${s.paths()}" }
    }
    // 9. newest removed → Undo → top again
    run {
        val s = five(now); val before = s.r.list(H)
        val p = s.remove("/etc/f0.conf")
        check("u9_newest_back_on_top", s.tapUndo(p.token) && s.r.list(H) == before)
    }
    // 10. fresh state: nothing pending, nothing guarded, expire of an unknown token is false
    run {
        val u = RecentUndo()
        check("u10_fresh", u.pending == null && !u.tapsBlocked(Long.MIN_VALUE + 1) && !u.tapsBlocked(0) && !u.expire(1, up))
        check("u10_undo_unknown_null", u.undo(7) == null)
    }
    // 11. same file name in two folders: Undo restores the path that was removed, not the name
    run {
        val s = Sim()
        s.r.add(H, "/etc/nginx/nginx.conf", now - 1_000); s.r.add(H, "/opt/app/nginx.conf", now - 2_000); s.r.add(H, "/etc/hosts", now - 3_000)
        val before = s.r.list(H)
        s.remove("/etc/nginx/nginx.conf"); val b = s.remove("/opt/app/nginx.conf")
        check("u11_right_path", s.tapUndo(b.token) && s.paths() == listOf("/opt/app/nginx.conf", "/etc/hosts")) { "${s.paths()}" }
        check("u11_first_stays_removed", "/etc/nginx/nginx.conf" !in s.paths() && before.size == 3)
    }
    // 12. remove → Undo → remove the same entry again: a new token; the old one is dead, the new one works
    run {
        val s = five(now); val before = s.r.list(H)
        val p1 = s.remove("/etc/f3.conf"); s.tapUndo(p1.token)
        val p2 = s.remove("/etc/f3.conf")
        check("u12_new_token", p2.token != p1.token)
        check("u12_old_dead_new_ok", !s.tapUndo(p1.token) && s.tapUndo(p2.token) && s.r.list(H) == before)
    }
    // 13. a timeout guard from one removal doesn't stop the undo of the next one (Undo itself isn't guarded)
    run {
        val s = five(now)
        val p = s.remove("/etc/f1.conf"); s.undo.expire(p.token, up)
        val q = s.remove("/etc/f2.conf")
        check("u13_next_undo_ok", s.tapUndo(q.token) && "/etc/f2.conf" in s.paths() && "/etc/f1.conf" !in s.paths()) { "${s.paths()}" }
    }
    // 14. RecentFiles round trip after Undo (what RecentStore saves) keeps order and times
    run {
        val s = five(now)
        val p = s.remove("/etc/f2.conf"); s.tapUndo(p.token)
        val back = RecentFiles.decode(s.r.encode())
        check("u14_encode_roundtrip", back.list(H) == s.r.list(H) && back.list("h2") == s.r.list("h2"))
    }

    println("FIX17R JVM: $passed/${passed + failed} passed")
    if (failed > 0) System.exit(1)
}
