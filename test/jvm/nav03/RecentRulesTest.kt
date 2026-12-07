package com.lulabs.consolu.ui.edit.recent

import com.lulabs.consolu.core.edit.RecentFiles

// Lane nav03 (RC14-E03): pure-JVM test of RecentRules (the Recent sheet's "Just now" rule and Undo-restores-in-place)
// against core/edit's RecentFiles. No JUnit: run by tools/nav03_test.sh (main → "NAV03 JVM: N/N passed", exit 1 on fail).

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

fun main() {
    val now = 1_763_000_000_000L
    // ---- Just now
    check("just_now_0s", RecentRules.isJustNow(now, now))
    check("just_now_59s", RecentRules.isJustNow(now - 59_999, now))
    check("not_just_now_60s", !RecentRules.isJustNow(now - 60_000, now))
    check("not_just_now_5min", !RecentRules.isJustNow(now - 5 * 60_000, now))
    check("just_now_future_clock_back", RecentRules.isJustNow(now + 3_600_000, now))

    // ---- Undo restores the entry in its old place with its old time
    val r = RecentFiles()
    r.add("h1", "/etc/a.conf", now - 1_000)      // newest
    r.add("h1", "/etc/b.conf", now - 60_000)
    r.add("h1", "/etc/c.conf", now - 3_600_000)  // oldest
    r.add("h2", "/srv/x.yml", now - 500)
    val before = r.list("h1")
    val (path, at) = before[1]
    r.remove("h1", path)
    check("removed", r.list("h1").map { it.first } == listOf("/etc/a.conf", "/etc/c.conf")) { "${r.list("h1")}" }
    RecentRules.restore(r, "h1", path, at)
    check("undo_same_order", r.list("h1") == before) { "got=${r.list("h1")} want=$before" }
    check("undo_keeps_time", r.list("h1")[1].second == now - 60_000) { "${r.list("h1")[1]}" }
    check("other_host_untouched", r.list("h2") == listOf(Pair("/srv/x.yml", now - 500)))

    // oldest entry removed + undone → back at the end; newest → back on top
    val first = r.list("h1")[0]; val last = r.list("h1")[2]
    r.remove("h1", last.first); RecentRules.restore(r, "h1", last.first, last.second)
    r.remove("h1", first.first); RecentRules.restore(r, "h1", first.first, first.second)
    check("undo_ends", r.list("h1") == before) { "got=${r.list("h1")}" }

    // the old behaviour (add with a fresh time) would have put it on top: the test can tell them apart
    val r2 = RecentFiles.decode(r.encode())
    r2.remove("h1", "/etc/c.conf"); r2.add("h1", "/etc/c.conf", now)
    check("fresh_add_goes_on_top (old bug shape)", r2.list("h1")[0].first == "/etc/c.conf")

    // a full list (20): remove + undo gives the same 20 back, in order
    val full = RecentFiles()
    for (i in 0 until 20) full.add("h", "/f$i", now - i * 1_000L)
    val fb = full.list("h")
    val (p7, t7) = fb[7]
    full.remove("h", p7); RecentRules.restore(full, "h", p7, t7)
    check("full_list_undo (20)", full.list("h") == fb && full.list("h").size == 20) { "size=${full.list("h").size}" }

    // survives the prefs round trip (RecentStore saves encode())
    val back = RecentFiles.decode(full.encode())
    check("encode_roundtrip_order", back.list("h") == fb)

    // ---- fix20-host (RC18-E05): each entry's root mode — reopened in it, kept by Undo; "Open as root" offer rule
    check("e05_open_root_entry_as_root", RecentRules.openAsRoot(true))
    check("e05_open_user_entry_as_user", !RecentRules.openAsRoot(false))
    check("e05_offer_root_denied_sudo_ok", RecentRules.offerRoot(viaRoot = false, permissionDenied = true, rootProbe = true))
    check("e05_no_offer_already_root", !RecentRules.offerRoot(true, true, true))
    check("e05_no_offer_other_error", !RecentRules.offerRoot(false, false, true))
    check("e05_no_offer_sudo_unknown", !RecentRules.offerRoot(false, true, null))
    check("e05_no_offer_no_sudo", !RecentRules.offerRoot(false, true, false))
    val rr = RecentFiles()
    rr.add("h", "/etc/a", now - 3_000); rr.add("h", "/root/secret.conf", now - 2_000, true); rr.add("h", "/etc/c", now - 1_000)
    val beforeRoot = rr.entries("h")
    rr.remove("h", "/root/secret.conf"); RecentRules.restore(rr, "h", "/root/secret.conf", now - 2_000, true)
    check("e05_undo_keeps_root_and_place", rr.entries("h") == beforeRoot && rr.isRoot("h", "/root/secret.conf")) { "${rr.entries("h")}" }
    check("e05_root_survives_prefs", RecentFiles.decode(rr.encode()).isRoot("h", "/root/secret.conf"))

    // ---- fix20-host (RC19-P04): the list cap keeps the panel under the Sheet's cap, so the footer always fits
    fun px(dp: Int, d: Float) = (dp * d + 0.5f).toInt()
    for ((label, w) in listOf("393x872@2.75" to Triple(872, 34, 2.75f), "360x640@2.0" to Triple(640, 24, 2.0f), "360x640@3.0" to Triple(640, 24, 3.0f))) {
        val (hDp, topDp, d) = w
        val stageH = px(hDp, d); val top = px(topDp, d); val capMargin = px(24, d)
        val navPad = px(48 + 10, d) // 3-button nav (the taller case) + Sheet's 10dp
        val chrome = px(22, d) + px(56, d) + px(6, d) + navPad + px(16, d)
        val reserve = px(64, d) + px(52, d) // Undo row (2 lines at 1.0 font scale) + Clear
        val list = RecentRules.listMaxPx(stageH, top, capMargin, chrome, reserve, px(108, d))
        val panel = px(22, d) + px(56, d) + list + px(6, d) + reserve + navPad
        val cap = stageH - top - capMargin
        check("p04_panel_under_cap_$label", panel <= cap && list >= px(108, d)) { "panel=$panel cap=$cap list=$list" }
        println("  p04 $label: list cap ${(list / d).toInt()} dp, panel ${(panel / d).toInt()} dp ≤ Sheet cap ${(cap / d).toInt()} dp")
    }
    check("p04_tiny_window_min", RecentRules.listMaxPx(500, 50, 60, 400, 300, 270) == 270)
    check("p04_never_negative", RecentRules.listMaxPx(0, 0, 0, 100, 100, 0) == 0)

    println("NAV03 JVM: $passed/${passed + failed} passed")
    if (failed > 0) System.exit(1)
}
