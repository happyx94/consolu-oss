package com.lulabs.consolu.ui.edit

import com.lulabs.consolu.ui.edit.web.BridgeTabs

// Lane tabs05 (0.5 "Workspace", WORKSPACE_CONTRACT W-10 / §4 / §5): pure-JVM test of TabRules (room / LRU, 8 MiB, labels,
// dirty-leave text, open-existing → switch, next after close, close others / saved, ids, UTF-8 bytes) and BridgeTabs
// (rev-3 compatibility of bridge v1 rev 4). No JUnit: run by tools/tabs05_test.sh (main → "TABS05 JVM: N/N passed", exit 1
// on a failure).

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private const val MIB = 1L shl 20

private fun info(id: Int, path: String, dirty: Boolean = false, bytes: Long = 1000, used: Long = id.toLong(), host: String = "h1",
                 label: String = host) = TabRules.Info(id, host, path, dirty, bytes, used, label)

fun main() {
    // ---------------------------------------------------------------- open an open file → its tab (switch, no new tab)
    val open = listOf(info(1, "/etc/nginx/nginx.conf"), info(2, "/etc/hosts"), info(3, "/etc/hosts", host = "h2"))
    check("find_same_host_path", TabRules.find(open, "h1", "/etc/hosts")?.id == 2)
    check("find_other_host_same_path", TabRules.find(open, "h2", "/etc/hosts")?.id == 3)
    check("find_trailing_slash_same", TabRules.find(open, "h1", "/etc/hosts/")?.id == 2)
    check("find_none", TabRules.find(open, "h1", "/etc/passwd") == null)
    check("find_root_mode_not_a_key", TabRules.find(open, "h1", "/etc/nginx/nginx.conf")?.id == 1) // asRoot isn't in Info

    // ---------------------------------------------------------------- room: count (8 tabs)
    val seven = (1..7).map { info(it, "/f$it") }
    check("room_7_fits", TabRules.room(seven, 0L) is TabRules.Room.Fits)
    val eight = (1..8).map { info(it, "/f$it", used = (10 - it).toLong()) } // tab 8 = least recently used
    val r8 = TabRules.room(eight, 0L)
    check("room_9th_closes_one", r8 is TabRules.Room.Close && r8.tabs.size == 1) { "$r8" }
    check("room_9th_closes_lru_clean", (r8 as? TabRules.Room.Close)?.tabs?.first()?.id == 8) { "$r8" }
    // the LRU one is dirty → the least recently used CLEAN one goes instead
    val eightLruDirty = eight.map { if (it.id == 8) info(8, "/f8", dirty = true, used = 2) else it }
    val r8b = TabRules.room(eightLruDirty, 0L)
    check("room_lru_dirty_skipped", (r8b as? TabRules.Room.Close)?.tabs?.map { it.id } == listOf(7)) { "$r8b" }
    // all dirty → ask about the least recently used one
    val allDirty = eight.map { info(it.id, it.path, dirty = true, used = it.lastUsed) }
    val r8c = TabRules.room(allDirty, 0L)
    check("room_all_dirty_asks", r8c is TabRules.Room.Ask && r8c.lru.id == 8 && r8c.clean.isEmpty()) { "$r8c" }
    // equal lastUsed → lower id first (stable)
    val tie = (1..8).map { info(it, "/t$it", used = 5) }
    check("room_tie_lower_id", (TabRules.room(tie, 0L) as? TabRules.Room.Close)?.tabs?.first()?.id == 1)
    check("room_keep_never_closed", (TabRules.room(tie, 0L, keep = setOf(1)) as? TabRules.Room.Close)?.tabs?.first()?.id == 2)

    // ---------------------------------------------------------------- room: 8 MiB of text
    val big = (1..7).map { info(it, "/b$it", bytes = MIB, used = it.toLong()) } // 7 MiB open
    check("bytes_8mib_exact_fits", TabRules.room(big, MIB) is TabRules.Room.Fits)
    val rb = TabRules.room(big, MIB + 1)
    check("bytes_over_closes_lru", (rb as? TabRules.Room.Close)?.tabs?.map { it.id } == listOf(1)) { "$rb" }
    val big2 = big.map { if (it.id <= 2) info(it.id, it.path, bytes = MIB, used = it.lastUsed) else it }
    check("bytes_two_needed", (TabRules.room(big2, 2 * MIB + 5) as? TabRules.Room.Close)?.tabs?.map { it.id } == listOf(1, 2))
    val bigDirty = big.map { info(it.id, it.path, dirty = true, bytes = MIB, used = it.lastUsed) }
    val rbd = TabRules.room(bigDirty, MIB + 1)
    check("bytes_all_dirty_asks", rbd is TabRules.Room.Ask && rbd.lru.id == 1) { "$rbd" }
    check("bytes_alone_over_never", TabRules.room(emptyList(), TabRules.MAX_TEXT_BYTES + 1) is TabRules.Room.Never)
    check("bytes_8_x_1mib_ok", TabRules.room((1..7).map { info(it, "/m$it", bytes = MIB) }, MIB) is TabRules.Room.Fits)
    check("max_text_is_8mib", TabRules.MAX_TEXT_BYTES == 8 * MIB && TabRules.MAX_TABS == 8)
    // the opening tab is already counted once (its own bytes are newBytes, the rest are the others)
    val withNew = (1..7).map { info(it, "/w$it", bytes = MIB, used = it.toLong()) }
    check("bytes_check_after_open_fits", TabRules.room(withNew, MIB, keep = setOf(99)) is TabRules.Room.Fits)

    // ---------------------------------------------------------------- utf-8 bytes (mirror text counts as the page holds it)
    check("utf8_ascii", TabRules.utf8Bytes("abc") == 3L)
    check("utf8_cjk", TabRules.utf8Bytes("分頁") == 6L)
    check("utf8_2byte", TabRules.utf8Bytes("é") == 2L)
    check("utf8_emoji_pair", TabRules.utf8Bytes("😀") == 4L) { "${TabRules.utf8Bytes("😀")}" }
    check("utf8_lone_surrogate", TabRules.utf8Bytes("\uD800") == 3L)
    check("utf8_matches_encoder", TabRules.utf8Bytes("a分😀é\n") == "a分😀é\n".toByteArray(Charsets.UTF_8).size.toLong())

    // ---------------------------------------------------------------- labels (same base names get the parent folder)
    val lab = TabRules.labels(listOf(
        info(1, "/etc/nginx/sites-available/nginx.conf"), info(2, "/etc/nginx/nginx.conf"), info(3, "/etc/hosts")))
    check("label_parent_folder", lab[0] == "nginx.conf · sites-available") { lab.toString() }
    check("label_other_parent", lab[1] == "nginx.conf · nginx") { lab.toString() }
    check("label_unique_base", lab[2] == "hosts") { lab.toString() }
    val lab2 = TabRules.labels(listOf(info(1, "/a/x/conf/app.yml"), info(2, "/b/x/conf/app.yml")))
    check("label_more_folders_when_parent_same", lab2 == listOf("app.yml · a/x/conf", "app.yml · b/x/conf")) { lab2.toString() }
    val lab3 = TabRules.labels(listOf(info(1, "/etc/hosts", label = "web-1"), info(2, "/etc/hosts", host = "h2", label = "db-1")))
    check("label_same_path_other_host", lab3 == listOf("hosts · web-1", "hosts · db-1")) { lab3.toString() }
    val lab4 = TabRules.labels(listOf(info(1, "/x.conf"), info(2, "/etc/x.conf")))
    check("label_root_folder", lab4[1] == "x.conf · etc" && lab4[0].startsWith("x.conf")) { lab4.toString() }
    check("label_sep_is_middot", TabRules.SEP == " · ")

    // ---------------------------------------------------------------- dirty-leave text (count + first names, MRU first)
    val lt = TabRules.leaveText(listOf(info(1, "/a.conf", dirty = true, used = 5), info(2, "/b.conf", used = 9),
        info(3, "/c.conf", dirty = true, used = 7), info(4, "/d.conf", dirty = true, used = 1)))
    check("leave_count", lt.count == 3)
    check("leave_names_mru_first", lt.names == listOf("c.conf", "a.conf")) { lt.names.toString() }
    check("leave_more", lt.more == 1)
    val lt1 = TabRules.leaveText(listOf(info(1, "/etc/nginx/nginx.conf", dirty = true), info(2, "/srv/nginx.conf")))
    check("leave_one_uses_label", lt1.count == 1 && lt1.names == listOf("nginx.conf · nginx") && lt1.more == 0) { lt1.names.toString() }
    check("leave_none", TabRules.leaveText(listOf(info(1, "/a"))).count == 0)

    // ---------------------------------------------------------------- after closing the shown tab: most recently used
    val nc = listOf(info(1, "/a", used = 3), info(2, "/b", used = 9), info(3, "/c", used = 6))
    check("next_after_close_mru", TabRules.nextAfterClose(nc, 2)?.id == 3)
    check("next_after_close_last_none", TabRules.nextAfterClose(listOf(info(1, "/a")), 1) == null)

    // ---------------------------------------------------------------- close others / close saved never close dirty tabs
    val mix = listOf(info(1, "/a"), info(2, "/b", dirty = true), info(3, "/c"), info(4, "/d"))
    check("close_others", TabRules.closeOthers(mix, 3) == listOf(1, 4))
    check("close_saved", TabRules.closeSaved(mix) == listOf(1, 3, 4))

    // ---------------------------------------------------------------- tab ids
    check("next_id_first", TabRules.nextId(emptyList(), 0) == 1)
    check("next_id_never_reused", TabRules.nextId(listOf(1, 2), 5) == 6)
    check("next_id_skips_used", TabRules.nextId(listOf(3, 4), 2) == 5)

    // ---------------------------------------------------------------- bridge rev 4 ⇄ rev 3 (BridgeTabs)
    check("stamp_rev4_tab", BridgeTabs.stamp("getText", false, 3) == 3)
    check("stamp_rev3_screen_none", BridgeTabs.stamp("getText", false, null) == null)
    check("stamp_page_wide_theme", BridgeTabs.stamp("setTheme", false, 3) == null)
    check("stamp_page_wide_wrap_font", BridgeTabs.stamp("setWrap", false, 3) == null && BridgeTabs.stamp("setFont", false, 3) == null)
    check("stamp_tab_commands_own_tab", BridgeTabs.stamp("tabSwitch", true, 3) == null && BridgeTabs.stamp("tabClose", false, 3) == null)
    check("stamp_already_has", BridgeTabs.stamp("init", true, 3) == null)
    check("event_no_tab_is_shown", BridgeTabs.eventTab(false, -1) == null)
    check("event_tab", BridgeTabs.eventTab(true, 4) == 4)
    check("event_bad_tab", BridgeTabs.eventTab(true, -1) == null)
    check("reply_rev3_page_fits", BridgeTabs.replyFits(2, null))
    check("reply_rev3_screen_fits", BridgeTabs.replyFits(null, 5))
    check("reply_same_tab_fits", BridgeTabs.replyFits(2, 2))
    check("reply_other_tab_refused", !BridgeTabs.replyFits(2, 3))
    check("max_tabs_rev3_one", BridgeTabs.maxTabs(3, 8) == 1 && BridgeTabs.maxTabs(0, null) == 1)
    check("max_tabs_rev4", BridgeTabs.maxTabs(4, 8) == 8 && BridgeTabs.maxTabs(4, null) == 1 && BridgeTabs.maxTabs(4, 999) == 64)

    // ---------------------------------------------------------------- D-2: find flags reachable in every state (FindFlags)
    for (room in listOf(true, false)) for (forced in listOf(true, false))
        check("d2_reachable_room=${room}_forced=$forced", FindFlags.shown(room, forced).reachable) { "${FindFlags.shown(room, forced)}" }
    check("d2_room_plain_row", FindFlags.shown(true, false).let { it.row && !it.opener && it.searchIcon })
    check("d2_no_room_opener", FindFlags.shown(false, false).let { !it.row && it.opener && !it.searchIcon })
    check("d2_no_room_forced_row_and_opener", FindFlags.shown(false, true).let { it.row && it.opener })
    check("d2_tap_opens_then_closes", FindFlags.forcedAfterTap(false, false) && !FindFlags.forcedAfterTap(false, true))
    check("d2_room_back_clears_forced", !FindFlags.forcedAfterRoom(true, true) && FindFlags.forcedAfterRoom(false, true))
    check("d2_tap_with_room_noop", !FindFlags.forcedAfterTap(true, false))

    // ---------------------------------------------------------------- a 9th-file walk-through (open 9, all clean)
    var tabs = ArrayList<TabRules.Info>()
    var clock = 100L
    var closedNames = ArrayList<String>()
    for (n in 1..9) {
        val room = TabRules.room(tabs, 0L)
        if (room is TabRules.Room.Close) { closedNames.addAll(room.tabs.map { TabRules.baseName(it.path) }); tabs.removeAll(room.tabs.toSet()) }
        tabs.add(info(n, "/srv/f$n.conf", used = clock++))
        if (n == 5) tabs = ArrayList(tabs.map { if (it.id == 1) info(1, it.path, used = clock++) else it }) // tab 1 shown again
    }
    check("walk_9_files_8_tabs", tabs.size == 8)
    check("walk_lru_was_2_not_1", closedNames == listOf("f2.conf")) { closedNames.toString() }

    println("TABS05 JVM: $passed/${passed + failed} passed")
    if (failed > 0) System.exit(1)
}
