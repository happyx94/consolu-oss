package com.lulabs.consolu.ui.edit.fix20

import com.lulabs.consolu.ui.edit.EditorBack
import com.lulabs.consolu.ui.edit.OpenRetry
import com.lulabs.consolu.ui.edit.web.BundleCheck
import com.lulabs.consolu.ui.files.model.FilesFollow
import com.lulabs.consolu.ui.files.model.FilesFollow.Phase as P
import java.io.File

// Lane fix20-host (Consolu 0.4): pure-JVM tests (no JUnit; run by tools/editux03_test.sh: main → "FIX20 JVM: N/N passed",
// exit 1 on failure).
//   - EditorBack.gotoClosesIme / gotoQuietFocus (RC19-P02, vc24 second fix by C08), gotoMax (RC19-P03), menuHidesIme (RC18-E02), copyResult / charCount
//     (RC17-E01), endedWithChanges (RC19-P05)
//   - FilesFollow.target(Phase, …) (fix19 R-2: follow from FAILED onto a different live session only) and
//     FilesFollow.refreshAfterSave (RC19-P01)
//   - BundleCheck (review-sec NIT-2): synthetic pages + the APK's own asset when the tree has it
//   - fix20-host-r: OpenRetry (drops04 F1, e2.open_during_reconnect: a fake hub + clock driving the same wiring as
//     EditorActivity.startOpen / onConn / openRetryTick) and the §8b find-bar count / Replace rules + their strings

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

// ------------------------------------------------------------------------------------------------ editor rules
private fun editor() {
    // RC19-P02 (vc24, C08): Go to line closes the keyboard only while editing with it up, and always focuses quietly
    check("goto_close_edit_ime", EditorBack.gotoClosesIme(editing = true, imeUp = true))
    check("goto_close_edit_noime", !EditorBack.gotoClosesIme(editing = true, imeUp = false))
    check("goto_close_ro_ime", !EditorBack.gotoClosesIme(editing = false, imeUp = true))
    check("goto_close_ro_noime", !EditorBack.gotoClosesIme(editing = false, imeUp = false))
    check("goto_quiet_edit", EditorBack.gotoQuietFocus(editing = true))
    check("goto_quiet_ro_none", !EditorBack.gotoQuietFocus(editing = false))
    run {
        // the page's focus event answering the goto's focus cmd (~ms later) must not re-open the keyboard …
        val t = 500_000L
        val quiet: Long? = if (EditorBack.gotoQuietFocus(true)) t else null
        check("goto_focus_event_no_reopen", !EditorBack.showImeOnFocus(true, true, quiet, t + 35))
        check("goto_focus_event_late_no_reopen", !EditorBack.showImeOnFocus(true, true, quiet, t + EditorBack.QUIET_FOCUS_MS))
        // … and a later focus (after a tap the WebView opens the keyboard itself; a re-focus after the window) is normal
        check("goto_later_focus_shows", EditorBack.showImeOnFocus(true, true, quiet, t + EditorBack.QUIET_FOCUS_MS + 1))
        check("goto_ro_focus_never", !EditorBack.showImeOnFocus(true, false, null, t + 35))
    }

    // RC19-P03: the range follows the page's count; dirty without it = no bound (0); clean = the opened count
    check("goto_max_page_lines", EditorBack.gotoMax(9, dirty = true, pageLines = true) == 9)
    check("goto_max_page_lines_clean", EditorBack.gotoMax(12, dirty = false, pageLines = true) == 12)
    check("goto_max_dirty_unknown_unbounded", EditorBack.gotoMax(7, dirty = true, pageLines = false) == 0)
    check("goto_max_clean_open_count", EditorBack.gotoMax(7, dirty = false, pageLines = false) == 7)
    check("goto_max_never_negative", EditorBack.gotoMax(-3, dirty = false, pageLines = false) == 0 &&
        EditorBack.gotoMax(-3, dirty = true, pageLines = true) == 0)
    // the test phone case (dev-phone-final RC19-P03): opened with 7 lines, 9 in the buffer → 9 is accepted once `lines` arrives
    val before = EditorBack.gotoMax(7, dirty = true, pageLines = false)
    val after = EditorBack.gotoMax(9, dirty = true, pageLines = true)
    check("goto_phone_9_of_9", (before == 0 || 9 <= before) && 9 <= after) { "before=$before after=$after" }

    // RC18-E02
    check("menu_hides_ime_up", EditorBack.menuHidesIme(true))
    check("menu_no_hide_down", !EditorBack.menuHidesIme(false))
    check("menu_wait_bounded", EditorBack.MENU_IME_WAIT_MS in 200L..600L) { "${EditorBack.MENU_IME_WAIT_MS}" }

    // RC17-E01
    check("copy_no_answer", EditorBack.copyResult(null, false) == EditorBack.Copy.FAILED)
    check("copy_no_answer_truncated_flag", EditorBack.copyResult(null, true) == EditorBack.Copy.FAILED)
    check("copy_empty", EditorBack.copyResult("", false) == EditorBack.Copy.EMPTY)
    check("copy_text", EditorBack.copyResult("listen 443;", false) == EditorBack.Copy.COPIED)
    check("copy_cut", EditorBack.copyResult("x".repeat(10), true) == EditorBack.Copy.COPIED_CUT)
    check("chars_ascii", EditorBack.charCount("server_name") == 11)
    check("chars_cjk", EditorBack.charCount("設定檔") == 3)
    check("chars_emoji_one", EditorBack.charCount("a😀b") == 3) { "${EditorBack.charCount("a😀b")}" }
    check("chars_newlines", EditorBack.charCount("a\nb\n") == 4)

    // RC19-P05
    check("ended_dirty", EditorBack.endedWithChanges(dirty = true, hasMirror = false))
    check("ended_mirror", EditorBack.endedWithChanges(dirty = false, hasMirror = true))
    check("ended_clean", !EditorBack.endedWithChanges(dirty = false, hasMirror = false))
}

// ------------------------------------------------------------------------------------------------ Files follow / refresh
private fun files() {
    fun s(id: String, h: String, c: Boolean) = FilesFollow.S(id, h, c)
    val ff = FilesFollow
    val live2 = listOf(s("s1", "h", true), s("s2", "h", true))
    // FAILED: never the same id (its channel just failed), a different live session of the host yes
    check("failed_follows_other", ff.target(P.FAILED, "h", "s1", live2) == "s2")
    check("failed_never_same_id", ff.target(P.FAILED, "h", "s1", listOf(s("s1", "h", true))) == null)
    check("failed_newest_other", ff.target(P.FAILED, "h", "s1", listOf(s("s2", "h", true), s("s1", "h", true), s("s3", "h", true))) == "s3")
    check("failed_other_host_never", ff.target(P.FAILED, "h", "s1", listOf(s("s1", "h", true), s("s9", "g", true))) == null)
    check("failed_not_connected_never", ff.target(P.FAILED, "h", "s1", listOf(s("s2", "h", false))) == null)
    check("failed_no_sftp_never", ff.target(P.FAILED, "h", "s1", live2, noSftp = true) == null)
    check("failed_unknown_host_never", ff.target(P.FAILED, null, "s1", live2) == null)
    // LIVE never moves; ENDED = the fix19 rule (same id revived preferred)
    check("live_never", ff.target(P.LIVE, "h", "s1", live2) == null)
    check("ended_same_id_preferred", ff.target(P.ENDED, "h", "s1", live2) == "s1")
    check("ended_matches_fix19", ff.target(P.ENDED, "h", "s1", listOf(s("s1", "h", false), s("s2", "h", true))) ==
        ff.target(true, "h", "s1", listOf(s("s1", "h", false), s("s2", "h", true))))
    // the 5 s guard still stops a FAILED → follow → FAILED loop on one target
    val g = FilesFollow.Guard()
    val v = listOf(g.allow("s2", 0), g.allow("s2", 4_000), g.allow("s2", 5_000))
    check("failed_loop_guard", v == listOf(true, false, true)) { "$v" }

    // RC19-P01: reload only the folder that holds the saved file, same host
    check("saved_same_folder", ff.refreshAfterSave("h", "/etc/nginx/sites-available", "h", listOf("/etc/nginx/sites-available/api.conf")))
    check("saved_folder_trailing_slash", ff.refreshAfterSave("h", "/etc/nginx/", "h", listOf("/etc/nginx/nginx.conf")))
    check("saved_other_folder", !ff.refreshAfterSave("h", "/etc", "h", listOf("/etc/nginx/nginx.conf")))
    check("saved_other_host", !ff.refreshAfterSave("g", "/etc/nginx", "h", listOf("/etc/nginx/nginx.conf")))
    check("saved_unknown_host", !ff.refreshAfterSave(null, "/etc/nginx", "h", listOf("/etc/nginx/nginx.conf")))
    check("saved_root_folder", ff.refreshAfterSave("h", "/", "h", listOf("/x.conf")))
    check("saved_link_target_folder", ff.refreshAfterSave("h", "/etc/nginx/sites-available", "h",
        listOf("/etc/nginx/sites-enabled/api.conf", "/etc/nginx/sites-available/api.conf")))
    check("saved_link_folder", ff.refreshAfterSave("h", "/etc/nginx/sites-enabled", "h",
        listOf("/etc/nginx/sites-enabled/api.conf", "/etc/nginx/sites-available/api.conf")))
    check("saved_empty_folder_never", !ff.refreshAfterSave("h", "", "h", listOf("/x")))
    check("saved_prefix_not_parent", !ff.refreshAfterSave("h", "/etc/ngin", "h", listOf("/etc/nginx/a.conf")))
}

// ------------------------------------------------------------------------------------------------ bundle check (NIT-2)
private fun page(script: String, metaHex: String) =
    "<!doctype html><html><head><meta charset=\"utf-8\">\n<meta name=\"consolu-bundle\" content=\"$metaHex\">\n" +
        "<style>body{}</style></head><body><div id=\"ed\"></div><script>$script</script></body></html>"

private fun bundle() {
    val js = "(()=>{const a='設定';console.log(a)})();"
    val sha = BundleCheck.sha256Hex(js.toByteArray(Charsets.UTF_8))
    val html = page(js, sha).toByteArray(Charsets.UTF_8)
    val fileLine = BundleCheck.sha256Hex(html) + "  editor.html\n"
    check("sha256_known_vector", BundleCheck.sha256Hex("abc".toByteArray()) == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
    check("meta_parsed", BundleCheck.metaOf(String(html, Charsets.UTF_8)) == sha)
    check("script_extracted", BundleCheck.inlineScript(String(html, Charsets.UTF_8)) == js)
    check("sha_file_parsed", BundleCheck.shaFileHex(fileLine) == BundleCheck.sha256Hex(html))
    check("sha_file_garbage", BundleCheck.shaFileHex("not a hash") == null && BundleCheck.shaFileHex(null) == null)

    val ok = BundleCheck.check(sha, html, fileLine)
    check("all_match", ok.page == true && ok.script == true && ok.file == true && !ok.anyMismatch) { "$ok" }
    check("ready_uppercase_ok", BundleCheck.check(sha.uppercase(), html, fileLine).page == true)
    val other = "0".repeat(64)
    check("page_mismatch", BundleCheck.check(other, html, fileLine).let { it.page == false && it.anyMismatch })
    val tampered = page(js.replace("設定", "x"), sha).toByteArray(Charsets.UTF_8)
    check("script_mismatch", BundleCheck.check(sha, tampered, BundleCheck.sha256Hex(tampered) + "  editor.html").let {
        it.page == true && it.script == false && it.file == true && it.anyMismatch })
    check("file_mismatch", BundleCheck.check(sha, html, other + "  editor.html").let { it.file == false && it.script == true })
    // the mistaken comparison the NIT literally suggested (ready.bundle vs the whole-file hash) would always flag
    check("bundle_ne_file_hash", sha != BundleCheck.shaFileHex(fileLine))
    val none = BundleCheck.check(null, null, null)
    check("missing_inputs_not_compared", none.page == null && none.script == null && none.file == null && !none.anyMismatch)
    check("log_has_no_hash", !ok.log().contains(sha) && ok.log() == "bundle page=match script=match file=match") { ok.log() }

    // the APK's own asset, when this tree has it (runs from the source root)
    val a = File("app/src/main/assets/editor/editor.html")
    val f = File("app/src/main/assets/editor/editor.html.sha256")
    if (a.isFile && f.isFile) {
        val bytes = a.readBytes()
        val meta = BundleCheck.metaOf(String(bytes, Charsets.UTF_8))
        val r = BundleCheck.check(meta, bytes, f.readText())
        check("asset_consistent (${bytes.size} B)", r.page == true && r.script == true && r.file == true) { r.log() }
    } else println("[SKIP] asset_consistent: no app/src/main/assets/editor in ${File(".").absolutePath}")
}

// ------------------------------------------------------------------------------------------------ F1: open survives a reconnect
/**
 * Mirrors EditorActivity's drops04 F1 wiring over [OpenRetry]: startOpen() records the hub client it runs on; the
 * engine's answer comes later ([answer]); FilesHub phase changes arrive as [hub] (newClient = reopen after
 * onReconnected); the deadline runnable is [tick]. Same guards as the activity (no open while one is in flight, the
 * plain "hub OPEN and nothing opened" path only while no error shows).
 */
private class FakeEditor {
    val retry = OpenRetry()
    var now = 0L
    var hubOpen = true
    var client: Any = Any()
    var opens = 0
    var inFlight = false
    private var inFlightFs: Any? = null
    private var waitFs: Any? = null
    var opened = false
    var error: String? = null
    val log = ArrayList<String>()

    fun start() { opens++; inFlight = true; inFlightFs = client; log += "open#$opens" }

    /** [fail] null = opened; "lost" = FsError.CONNECTION_LOST; anything else = another error. */
    fun answer(fail: String?, at: Long = now) {
        now = at
        require(inFlight); inFlight = false
        if (fail == null) { opened = true; retry.reset(); waitFs = null; log += "opened"; return }
        val lost = fail == "lost"
        val fresh = lost && hubOpen && client !== inFlightFs
        when (retry.onFailure(lost, hubOpen, now, reconnected = fresh)) {
            OpenRetry.Step.RETRY_NOW -> { log += "retry-now"; if (!opened && !inFlight && error == null) start() }
            OpenRetry.Step.WAIT -> { waitFs = inFlightFs; log += "wait" }
            OpenRetry.Step.ERROR -> { error = fail; log += "error" }
        }
    }

    fun hub(open: Boolean, newClient: Boolean = false, at: Long = now) {
        tick(at)
        if (newClient) client = Any()
        hubOpen = open
        if (retry.waiting) {
            if (retry.onHub(open, reconnected = open && client !== waitFs) && !opened && !inFlight) { log += "retry"; start() }
        } else if (open && !opened && !inFlight && error == null) start()
    }

    fun tick(to: Long) {
        now = to
        if (opened || inFlight) return
        // 1.2.21 C55-B (BUG-1): as onOpenRetryTick — OPEN on a new client = open now; down = the wait is renewed
        if (retry.waiting && hubOpen && client !== waitFs && retry.onHub(true, reconnected = true)) { log += "retry"; start(); return }
        if (retry.expired(now, down = !hubOpen)) { error = "lost"; log += "expired" }
    }
}

private fun openRetry() {
    // e2.open_during_reconnect (drops04 F1): CONNECTION_LOST on the first open, the hub OPEN again 2 s later →
    // the file opens (once), no error shown
    FakeEditor().apply {
        start(); hub(false, at = 100); answer("lost", at = 150)
        check("e2.open_during_reconnect.waits", retry.waiting && error == null && !opened) { "$log" }
        hub(true, newClient = true, at = 2_000); answer(null, at = 2_300)
        check("e2.open_during_reconnect", opened && error == null && opens == 2 && log == listOf("open#1", "wait", "retry", "open#2", "opened")) { "$log" }
    }
    // 1.2.21 C55-B (BUG-1; was e2.open_during_reconnect.no_open_15s_error + e2.no_open_behind_error): the hub still down
    // after 15 s → no error, the wait goes on; the session back at 20 s → the file opens by itself
    FakeEditor().apply {
        start(); hub(false, at = 100); answer("lost", at = 150)
        tick(15_150); tick(30_150)
        check("e2.down_keeps_waiting_past_15s", error == null && retry.waiting && !opened) { "$log" }
        hub(true, newClient = true, at = 40_000); answer(null, at = 40_200)
        check("e2.opens_when_back_after_long_drop", opened && opens == 2 && error == null) { "$log" }
    }
    // the hub stayed OPEN on the very client the open failed on for 15 s (nothing will wake the wait) → the error
    FakeEditor().apply {
        start(); answer("lost", at = 50)
        tick(15_049); val quiet = error == null; tick(15_050)
        check("e2.hub_open_same_client_15s_error", quiet && error == "lost" && !opened) { "quiet=$quiet $log" }
        hub(true, newClient = true, at = 20_000)
        check("e2.no_open_behind_error", opens == 1 && !opened) { "$log" }
    }
    // the hub still said OPEN when the open failed (it learns of the drop on its next write), then LOST, then OPEN
    FakeEditor().apply {
        start(); answer("lost", at = 50)
        hub(false, at = 500); hub(true, newClient = true, at = 2_500); answer(null, at = 2_700)
        check("e2.hub_open_at_failure_then_down_up", opened && error == null && opens == 2) { "$log" }
    }
    // the hub reconnected before the failed open's answer came back (no phase change will follow) → retry at once
    FakeEditor().apply {
        start(); hub(false, at = 100); hub(true, newClient = true, at = 1_200); answer("lost", at = 1_300)
        check("e2.fast_reconnect_retry_now", log == listOf("open#1", "retry-now", "open#2") && !retry.waiting) { "$log" }
        answer(null, at = 1_500)
        check("e2.fast_reconnect_opened", opened && error == null && opens == 2) { "$log" }
    }
    // a reconnect that never reports LOST: OPEN again, but on a new client → retry
    FakeEditor().apply {
        start(); answer("lost", at = 50); hub(true, newClient = true, at = 1_500); answer(null, at = 1_600)
        check("e2.reopen_without_lost", opened && opens == 2 && error == null) { "$log" }
    }
    // the same client notified again while waiting is not a reconnect (no retry that would fail at once)
    FakeEditor().apply {
        start(); answer("lost", at = 50); hub(true, at = 300)
        check("e2.same_client_no_retry", opens == 1 && retry.waiting && error == null) { "$log" }
    }
    // 1.2.21 C55-B (BUG-1; was e2.second_lost_error): a second CONNECTION_LOST waits again — the open goes on the next reconnect
    FakeEditor().apply {
        start(); hub(false, at = 100); answer("lost", at = 150); hub(true, newClient = true, at = 2_000); answer("lost", at = 2_100)
        check("e2.second_lost_waits_again", error == null && opens == 2 && retry.waiting) { "$log" }
        hub(false, at = 2_200); hub(true, newClient = true, at = 3_000); answer(null, at = 3_100)
        check("e2.second_lost_then_opened", opened && error == null && opens == 3) { "$log" }
    }
    // any other error shows at once (no wait), and doesn't use up the retry
    FakeEditor().apply {
        start(); answer("denied", at = 80)
        check("e2.other_error_at_once", error == "denied" && !retry.waiting && !retry.used && opens == 1) { "$log" }
    }
    // OpenRetry directly
    val r = OpenRetry()
    check("retry.window_15s", OpenRetry.WINDOW_MS == 15_000L)
    check("retry.wait_when_down", OpenRetry().let { it.onFailure(true, false, 1_000) == OpenRetry.Step.WAIT && it.waiting })
    // 1.2.21 C55-B: the deadline pins run with the hub OPEN at the failure (a hub that went down renews the wait)
    check("retry.wait_when_open", r.onFailure(true, true, 1_000) == OpenRetry.Step.WAIT && r.waiting)
    check("retry.remaining_after_recreate", r.remainingMs(6_000) == 10_000L && r.remainingMs(20_000) == 0L) { "${r.remainingMs(6_000)}" }
    check("retry.not_before_deadline", !r.expired(15_999) && r.waiting)
    check("retry.expires_once", r.expired(16_000) && !r.expired(16_001) && !r.waiting)
    check("retry.lost_again_waits", r.onFailure(true, false, 17_000) == OpenRetry.Step.WAIT) // 1.2.21 C55-B: was used_then_error
    check("retry.down_renews", !r.expired(32_000, down = true) && r.waiting && r.remainingMs(32_000) == 15_000L) { "${r.remainingMs(32_000)}" }
    r.reset()
    check("retry.reset_gives_wait_again", r.onFailure(true, false, 18_000) == OpenRetry.Step.WAIT)
    check("retry.hub_down_then_up", !r.onHub(false) && r.onHub(true) && !r.waiting)
    check("retry.hub_ignored_when_not_waiting", !r.onHub(true) && !r.onHub(true, reconnected = true))
    val r2 = OpenRetry()
    check("retry.retry_now_needs_hub_open", r2.onFailure(true, hubOpen = false, nowMs = 0, reconnected = true) == OpenRetry.Step.WAIT)
    val r3 = OpenRetry()
    check("retry.retry_now", r3.onFailure(true, hubOpen = true, nowMs = 0, reconnected = true) == OpenRetry.Step.RETRY_NOW && !r3.waiting && r3.used)
    // 1.2.21 C55-B (was retry.after_retry_now_error): RETRY_NOW up to MAX_FAST in a row, then it waits for the hub
    check("retry.retry_now_max_fast", r3.onFailure(true, true, 10, reconnected = true) == OpenRetry.Step.RETRY_NOW &&
        r3.onFailure(true, true, 20, reconnected = true) == OpenRetry.Step.RETRY_NOW &&
        r3.onFailure(true, true, 30, reconnected = true) == OpenRetry.Step.WAIT && OpenRetry.MAX_FAST == 3)
    check("retry.other_error_still_error", r3.onFailure(false, true, 40) == OpenRetry.Step.ERROR)
}

// ------------------------------------------------------------------------------------------------ §8b find bar
private fun strings(path: String): Map<String, String>? {
    val f = File(path)
    if (!f.isFile) return null
    val m = HashMap<String, String>()
    Regex("""<string name="([a-z0-9_]+)">(.*?)</string>""").findAll(f.readText()).forEach { m[it.groupValues[1]] = it.groupValues[2] }
    return m
}

private fun findBar() {
    fun fc(empty: Boolean, m: Int, t: Boolean, c: Boolean): String = EditorBack.findCount(empty, m, t, c).name
    check("find.empty", fc(true, 5, true, true) == "EMPTY")
    check("find.complex", fc(false, 0, true, true) == "COMPLEX")
    check("find.complex_wins", fc(false, 3, true, true) == "COMPLEX")
    check("find.partial", fc(false, 1_234, true, false) == "PARTIAL")
    check("find.slow_none_yet", fc(false, 0, true, false) == "SLOW") // never "No matches" unchecked
    check("find.none", fc(false, 0, false, false) == "NONE")
    check("find.count", fc(false, 7, false, false) == "COUNT")
    check("find.replace_all_on", EditorBack.replaceAllEnabled(false, false))
    check("find.replace_all_off_timed_out", !EditorBack.replaceAllEnabled(true, false))
    check("find.replace_all_off_complex", !EditorBack.replaceAllEnabled(true, true) && !EditorBack.replaceAllEnabled(false, true))
    check("find.replace_one_on_timed_out", EditorBack.replaceOneEnabled(false))
    check("find.replace_one_off_complex", !EditorBack.replaceOneEnabled(true))
    // the contract's words (EDITOR_CONTRACT §8b), EN and zh-TW, from the tree's res files
    val en = strings("app/src/main/res/values/ed_editor_strings.xml")
    val zh = strings("app/src/main/res/values-zh-rTW/ed_editor_strings.xml")
    if (en == null || zh == null) { println("[SKIP] find.strings: no res in ${File(".").absolutePath}"); return }
    check("find.str_complex_en", en["ed_find_complex"] == "Pattern too complex") { "${en["ed_find_complex"]}" }
    check("find.str_complex_zh", zh["ed_find_complex"] == "規則運算式太複雜") { "${zh["ed_find_complex"]}" }
    check("find.str_partial_en", en["ed_find_partial"] == "%1\$d+ matches" && String.format(en["ed_find_partial"]!!, 1000) == "1000+ matches") { "${en["ed_find_partial"]}" }
    check("find.str_partial_zh", zh["ed_find_partial"] == "%1\$d+ 個相符") { "${zh["ed_find_partial"]}" }
    check("find.str_slow_both", !en["ed_find_slow"].isNullOrEmpty() && !zh["ed_find_slow"].isNullOrEmpty())
    check("f1.str_lost_opening_both", en["ed_lost_opening"]?.contains("%1\$s") == true && en["ed_lost_opening"]?.contains("%2\$s") == true &&
        zh["ed_lost_opening"]?.contains("%1\$s") == true && zh["ed_lost_opening"]?.contains("%2\$s") == true)
}

fun main() {
    editor(); files(); bundle(); openRetry(); findBar()
    val total = passed + failed
    println("FIX20 JVM: $passed/$total passed")
    if (failed > 0) System.exit(1)
}
