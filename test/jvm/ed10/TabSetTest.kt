package com.lulabs.consolu.core.edit

// Lane ed10 (Consolu 1.0, dev-emu-vc36 O1): pure-JVM test of core/edit/TabSet (the tab set Back to Hosts keeps per host):
// normalize (absolute paths, one per path, ≤ 8, one active), encode/decode round trip (paths with tabs, newlines and
// backslashes), damaged values and old sets read as none, and around() (the strip keeps its saved order around the launched
// file). No JUnit: run by tools/ed10_test.sh (main → "ED10 JVM: N/N passed", exit 1 on a failure).

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private fun e(p: String, active: Boolean = false, root: Boolean = false, line: Int = 1, col: Int = 1) = TabSet.Entry(p, root, line, col, active)

fun main() {
    val now = 1_800_000_000_000L
    // ---------------------------------------------------------------- normalize
    val n = TabSet.normalize(listOf(e("/a"), e("rel/b"), e("/a/"), e("/c", active = true), e("/d", active = true), e("/a", root = true)))
    check("normalize_absolute_one_per_path", n.map { it.path } == listOf("/a", "/c", "/d")) { n.toString() }
    check("normalize_first_active_wins", n.count { it.active } == 1 && n[1].active) { n.toString() }
    val none = TabSet.normalize(listOf(e("/x"), e("/y")))
    check("normalize_no_active_first", none[0].active && !none[1].active)
    val ten = TabSet.normalize((1..10).map { e("/f$it") })
    check("normalize_cap_8", ten.size == 8 && ten.last().path == "/f8") { ten.size.toString() }
    val clamp = TabSet.normalize(listOf(e("/z", line = 0, col = -3)))
    check("normalize_line_col_at_least_1", clamp[0].line == 1 && clamp[0].col == 1)
    check("normalize_empty", TabSet.normalize(listOf(e("x"))).isEmpty())

    // ---------------------------------------------------------------- encode / decode
    val odd = listOf(e("/etc/nginx/sites-enabled/app.conf", line = 120, col = 9), e("/srv/we\tird\nname\\x", active = true, root = true, line = 4000, col = 33),
        e("/home/u/中文 檔名.yml", line = 7))
    val s = TabSet.encode(odd, now - 1000)
    val back = TabSet.decode(s, now)
    check("roundtrip_equal", back == TabSet.normalize(odd)) { "$back" }
    check("roundtrip_one_line_per_tab", s.split('\n').size == 4) { s }
    check("roundtrip_no_raw_tab_in_path", s.split('\n')[2].split('\t').size == 5) { s.split('\n')[2] }
    check("decode_null_empty", TabSet.decode(null, now).isEmpty() && TabSet.decode("", now).isEmpty())
    check("decode_bad_head", TabSet.decode("ts9\t1\n0\t1\t1\t1\t/a", now).isEmpty())
    check("decode_bad_field", TabSet.decode("ts1\t$now\n0\tx\t1\t1\t/a", now).isEmpty())
    check("decode_bad_escape", TabSet.decode("ts1\t$now\n0\t1\t1\t1\t/a\\q", now).isEmpty())
    check("decode_trailing_backslash", TabSet.decode("ts1\t$now\n0\t1\t1\t1\t/a\\", now).isEmpty())
    check("decode_bad_flag", TabSet.decode("ts1\t$now\n2\t1\t1\t1\t/a", now).isEmpty())
    check("decode_too_old", TabSet.decode(TabSet.encode(odd, now - TabSet.MAX_AGE_MS - 1), now).isEmpty())
    check("decode_just_fresh", TabSet.decode(TabSet.encode(odd, now - TabSet.MAX_AGE_MS), now).size == 3)
    check("decode_clock_back_fresh", TabSet.decode(TabSet.encode(odd, now + 60_000), now).size == 3)
    check("decode_head_only_empty_set", TabSet.decode("ts1\t$now", now).isEmpty())

    // ---------------------------------------------------------------- around (strip order)
    val set = TabSet.normalize(listOf(e("/1"), e("/2"), e("/3", active = true), e("/4")))
    val (b1, l1, a1) = TabSet.around(set, "/3", false)
    check("around_middle", b1.map { it.path } == listOf("/1", "/2") && l1?.path == "/3" && a1.map { it.path } == listOf("/4"))
    val (b2, l2, a2) = TabSet.around(set, "/3/", true)
    check("around_root_and_slash_same_tab", l2?.path == "/3" && b2.size == 2 && a2.size == 1)
    val (b3, l3, a3) = TabSet.around(set, "/new", false)
    check("around_not_in_set_all_before", l3 == null && b3.size == 4 && a3.isEmpty())
    val (b4, l4, a4) = TabSet.around(set, "/1", false)
    check("around_first", b4.isEmpty() && l4?.path == "/1" && a4.size == 3)
    check("around_launched_keeps_line", TabSet.around(TabSet.normalize(listOf(e("/q", line = 88, col = 4))), "/q", false).second?.line == 88)

    println("ED10 JVM: $passed/${passed + failed} passed")
    if (failed > 0) System.exit(1)
}
