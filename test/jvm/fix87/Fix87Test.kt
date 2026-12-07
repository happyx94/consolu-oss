// Lu Labs — Consolu 1.2.24 vc71, lane C59-B: fix87 `rules` + `strings` + `shape`.
//   Compiled against the pure files the script passes (the tree's, or the vc70 copies for the CONTROL). Every 1.2.24 API is
//   reached by REFLECTION, so the CONTROL compiles and its misses are counted fails, not compile errors.
//   edit    : EditLines.editButton (item 2), deniedNote / withNote (item 8), endedBody (item 3)
//   goto    : EditLines.gotoTarget (item 9g: line, line:column, a pasted error place)
//   drift   : ServerDrift.POLL_MS / pollWanted / reloadFirst (item 4)
//   notify  : NotifyThrottle (item 5) — a simulated 10 s drop storm (1 ask / 10 ms) stays under Android's 5 posts / s,
//             the newest state lands, one summary line per window; NotifyRules.repostOnBlockChange (item 6)
//   files   : FilesOpenGen.ROOT_EXPIRED_SNACK_MS (item 7), ROOT_REASK_MAX / reask (item 9c), WsEntryRules NO_ANSWER +
//             followAfterProbe (item 9a)
//   trim    : TrimRules.escShown (item 9b)
//   strings : fx87 EN = zh-TW exact texts, fl_root_expired EN + zh exact (item 7 desk capture), no leaks
//   shape   : the app code uses them (SessionRegistry, EditorActivity, FilesActivity, FilesHub, SessionService, EditorBridge,
//             main.js, trim.js)
package com.lulabs.consolu.fix87

import java.io.File

private var pass = 0
private var fail = 0
private val groups = LinkedHashMap<String, IntArray>()
private fun check(g: String, name: String, ok: Boolean, detail: String = "") {
    val a = groups.getOrPut(g) { IntArray(2) }
    if (ok) { pass++; a[0]++ } else { fail++; a[1]++; println("FAIL [$g] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun fnBody(src: String, header: String): String {
    val i = src.indexOf(header); if (i < 0) return ""
    var j = src.indexOf('{', i); if (j < 0) return ""
    var d = 0; val st = j
    while (j < src.length) { when (src[j]) { '{' -> d++; '}' -> { d--; if (d == 0) return src.substring(st, j + 1) } }; j++ }
    return ""
}

private fun obj(cls: String): Pair<Class<*>, Any?>? = try {
    val c = Class.forName(cls); c to (try { c.getField("INSTANCE").get(null) } catch (_: Throwable) { null })
} catch (_: Throwable) { null }

private val lines = obj("com.lulabs.consolu.ui.edit.EditLines")
private val trim = obj("com.lulabs.consolu.ui.edit.TrimRules")
private val gen = obj("com.lulabs.consolu.ui.files.FilesOpenGen")
private val drift = obj("com.lulabs.consolu.core.edit.ServerDrift")
private val ws = obj("com.lulabs.consolu.ui.files.model.WsEntryRules")
private val rules = obj("com.lulabs.consolu.service.NotifyRules")

private fun call(o: Pair<Class<*>, Any?>?, name: String, vararg args: Any?): Any? {
    if (o == null) return null
    val m = o.first.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size } ?: return null
    return try { m.invoke(o.second, *args) } catch (_: Throwable) { null }
}
private fun const(o: Pair<Class<*>, Any?>?, n: String): Any? = try { o?.first?.getField(n)?.get(null) } catch (_: Throwable) { null }
private fun name(v: Any?): String? = (v as? Enum<*>)?.name
private fun enumOf(cls: String, n: String): Any? = try { Class.forName(cls).enumConstants?.firstOrNull { (it as Enum<*>).name == n } } catch (_: Throwable) { null }

/** NotifyThrottle by reflection: null when the class is absent (CONTROL). */
private class Throttle(gapMs: Long) {
    val o: Any? = try { Class.forName("com.lulabs.consolu.service.NotifyThrottle").getConstructor(java.lang.Long.TYPE).newInstance(gapMs) } catch (_: Throwable) { null }
    private fun m(n: String, k: Int) = o?.javaClass?.methods?.firstOrNull { it.name == n && it.parameterTypes.size == k }
    fun ask(now: Long, force: Boolean = false): String? = name(m("ask", 2)?.invoke(o, now, force))
    fun delay(now: Long): Long? = m("delayMs", 1)?.invoke(o, now) as Long?
    fun posted(now: Long) { m("onPosted", 1)?.invoke(o, now) }
    fun trailingDone() { m("onTrailingDone", 0)?.invoke(o) }
    fun summary(now: Long): String? = m("summary", 1)?.invoke(o, now) as String?
    fun flush(now: Long): String? = m("flush", 1)?.invoke(o, now) as String?
    val trailing: Boolean? get() = m("getTrailingPending", 0)?.invoke(o) as Boolean?
}

fun main() {
    val src = File(System.getProperty("fix87.src") ?: error("-Dfix87.src"))
    val res = File(System.getProperty("fix87.res") ?: error("-Dfix87.res"))
    val web = File(System.getProperty("fix87.web") ?: error("-Dfix87.web"))
    fun rd(rel: String): String = File(src, rel).let { if (it.isFile) it.readText() else "" }

    // ------------------------------------------------------------------ edit (items 2, 3, 8)
    var g = "edit"
    val ebc = "com.lulabs.consolu.ui.edit.EditLines\$EditButton"
    for (blocked in listOf(true, false)) for (checking in listOf(true, false)) for (known in listOf(true, false)) for (live in listOf(true, false)) {
        val want = when { blocked || checking -> "HIDDEN"; known && live -> "ENABLED"; else -> "DISABLED" }
        val got = name(call(lines, "editButton", blocked, checking, known, live))
        check(g, "editButton(blocked=$blocked, checking=$checking, known=$known, live=$live) = $want", got == want, "$got")
    }
    check(g, "a running sudo re-check never shows Edit (the test phone's 5–12 s tappable-but-dead button)",
        name(call(lines, "editButton", false, true, true, true)) == "HIDDEN" && enumOf(ebc, "HIDDEN") != null)
    val sc = "com.lulabs.consolu.ui.edit.EditLines\$SudoCheck"
    for ((check0, want) in listOf("YES" to "NONE", "NO" to "NO_SUDO", "NO_ANSWER" to "NO_ANSWER")) {
        val got = name(call(lines, "deniedNote", enumOf(sc, check0)))
        check(g, "deniedNote($check0) = $want", got == want, "$got")
    }
    check(g, "withNote appends under a blank line", call(lines, "withNote", "permission denied", "N") == "permission denied\n\nN")
    check(g, "withNote doesn't stack the same note (Try again failing the same way)", call(lines, "withNote", "permission denied\n\nN", "N") == "permission denied\n\nN")
    check(g, "withNote with an empty note = the error", call(lines, "withNote", "e", "") == "e")
    for (asked in listOf(true, false)) for (r in listOf<String?>(null, "", " ", "Sign-in refused")) {
        val want = if (asked && !r.isNullOrBlank()) "REASON" else "PLAIN"
        val got = name(call(lines, "endedBody", asked, r))
        check(g, "endedBody(asked=$asked, reason=${r?.let { "\"$it\"" }}) = $want", got == want, "$got")
    }

    // ------------------------------------------------------------------ goto (item 9g)
    g = "goto"
    fun gt(s: String?): Pair<Int, Int>? {
        val r = call(lines, "gotoTarget", s) ?: return null
        val l = r.javaClass.methods.firstOrNull { it.name == "getLine" }?.invoke(r) as Int?
        val c = r.javaClass.methods.firstOrNull { it.name == "getCol" }?.invoke(r) as Int?
        return if (l == null || c == null) null else l to c
    }
    val hasGoto = lines?.first?.methods?.any { it.name == "gotoTarget" } == true
    check(g, "EditLines.gotoTarget exists", hasGoto)
    for ((inp, want) in listOf<Pair<String?, Pair<Int, Int>?>>(
        "42" to (42 to 1), " 42 " to (42 to 1), "42:7" to (42 to 7), "42,7" to (42 to 7), "42 : 7" to (42 to 7), "42.3" to (42 to 3),
        "nginx.conf:42" to (42 to 1), "/etc/nginx/nginx.conf:42" to (42 to 1), "/etc/x.yaml:12:5" to (12 to 5),
        "nginx: [emerg] unknown directive \"lisen\" in /etc/nginx/sites-enabled/app.conf:17" to (17 to 1),
        "line 12" to (12 to 1), "Line 12, column 3" to (12 to 3), "yaml: line 8: mapping values are not allowed" to (8 to 1),
        "/etc/ssh/sshd_config line 9: Bad configuration option" to (9 to 1), "第 12 行" to (12 to 1), "第12行第3欄" to (12 to 3),
        "0" to null, "" to null, null to null, "abc" to null, "-3" to null, "x:0" to null, "42:0" to (42 to 1),
        // C59-B2 (rev-vc71 SHOULD-1): yamllint standard rows, first path-like place, timestamps never a place
        "  12:5   error   wrong indentation (indentation)" to (12 to 5), "3:1   error   syntax error: expected <block end>" to (3 to 1),
        "main.c:12:5: error: expected ';' at a:3" to (12 to 5), "x.yaml:12:5: [error] wrong indentation (indentation)" to (12 to 5),
        "2026/11/22 21:31:57 [emerg] 1234#1234: unknown directive \"lisen\" in /etc/nginx/sites-enabled/app.conf:17" to (17 to 1),
        "File \"/x.py\", line 12" to (12 to 1), "Makefile:12: *** missing separator" to (12 to 1), "21:31:57 boom" to null,
        // C59-B3 (rev-vc71b SHOULD-1, NIT-1, NIT-2): `/` token beats a quoted host:port, `12:5:` is a place, a path beats a
        // leading time; the token-not-all-digits rule's own rows
        "nginx: [emerg] host not found in upstream \"app.internal:8080\" in /etc/nginx/conf.d/default.conf:12" to (12 to 1),
        "nginx: [emerg] invalid port in \"10.0.0.5:80x\" of the \"listen\" directive in /etc/nginx/app.conf:17" to (17 to 1),
        "12:5:" to (12 to 5), "  12:5: error" to (12 to 5), "10:00 foo.conf:7" to (7 to 1), "21:31:57" to null,
        "syslog.1:5" to (5 to 1), "file2:10" to (10 to 1), "path:42" to (42 to 1))) {
        val got = gt(inp)
        check(g, "gotoTarget(${inp?.let { "\"$it\"" }}) = $want", hasGoto && got == want, "$got")
    }

    // ------------------------------------------------------------------ drift (item 4)
    g = "drift"
    check(g, "ServerDrift.POLL_MS = 30 000", const(drift, "POLL_MS") == 30_000L, "${const(drift, "POLL_MS")}")
    check(g, "POLL_MS ≥ MIN_GAP_MS (the gate never eats a poll)", ((const(drift, "POLL_MS") as Long?) ?: 0L) >= ((const(drift, "MIN_GAP_MS") as Long?) ?: Long.MAX_VALUE))
    for (st in listOf(true, false)) for (op in listOf(true, false)) for (ed in listOf(true, false)) for (sh in listOf(true, false)) {
        val want = st && op && !ed && !sh
        check(g, "pollWanted(started=$st, opened=$op, editing=$ed, shown=$sh) = $want", call(drift, "pollWanted", st, op, ed, sh) == want)
    }
    for (ed in listOf(true, false)) for (dirty in listOf(true, false))
        check(g, "reloadFirst(editing=$ed, dirty=$dirty) = ${!ed && !dirty}", call(drift, "reloadFirst", ed, dirty) == (!ed && !dirty))

    // ------------------------------------------------------------------ notify (items 5, 6)
    g = "notify"
    run {
        val t = Throttle(500L)
        check(g, "NotifyThrottle(500) exists", t.o != null)
        // simulated main looper: asks every 10 ms for 10 s (a drop storm), trailing re-posts run at their time
        val posts = ArrayList<Long>()
        var trailingAt = -1L
        var lastAsk = 0L
        val lines0 = ArrayList<String>()
        fun runTrailing(upTo: Long) {
            if (trailingAt in 0..upTo) {
                val at = trailingAt; trailingAt = -1L
                t.trailingDone()
                // refresh(): ask again at `at`
                when (t.ask(at)) { "POST" -> { posts.add(at); t.posted(at) }; "DEFER" -> trailingAt = at + (t.delay(at) ?: 1L); else -> {} }
            }
        }
        var asks = 0
        var now = 1_000_000L
        while (now <= 1_010_000L) {
            runTrailing(now)
            t.summary(now)?.let { lines0.add(it) }
            asks++; lastAsk = now
            when (t.ask(now)) {
                "POST" -> { if (t.trailing == true) { trailingAt = -1L; t.trailingDone() }; posts.add(now); t.posted(now) }
                "DEFER" -> trailingAt = now + (t.delay(now) ?: 1L)
                else -> {}
            }
            now += 10
        }
        runTrailing(Long.MAX_VALUE)
        var worst = 0
        for (p in posts) worst = maxOf(worst, posts.count { it >= p && it < p + 1000 })
        println("notify sim: asks=$asks posts=${posts.size} worst 1 s window=$worst summary lines=${lines0.size}")
        check(g, "storm: ≤ 2 posts in any 1 s window (Android sheds above 5 / s)", t.o != null && worst in 1..2, "worst=$worst")
        check(g, "storm: posts ≤ asks / 4 (most asks folded)", t.o != null && posts.size * 4 <= asks, "posts=${posts.size} asks=$asks")
        check(g, "storm: the newest state lands (a post at or after the last ask)", t.o != null && posts.isNotEmpty() && posts.last() >= lastAsk, "last post=${posts.lastOrNull()} last ask=$lastAsk")
        check(g, "storm: gaps between posts ≥ 500 ms", t.o != null && posts.zipWithNext().all { (a, b) -> b - a >= 500 }, posts.zipWithNext().map { (a, b) -> b - a }.filter { it < 500 }.toString())
        check(g, "summary: one line per 10 s window, with the folded count", lines0.size == 1 && lines0[0].startsWith("notify throttled: ") && lines0[0].contains("folded in 10.0 s"), "$lines0")
    }
    // C59-B2 (rev-vc71 NIT-4): the line names the real window length; a stop flushes the open window's count
    run {
        val t = Throttle(500L)
        t.summary(0L); t.ask(0L); t.posted(0L); t.ask(100L); t.ask(200L)
        val late = t.summary(37_400L)
        check(g, "summary after a 37.4 s window says 37.4 s (not 10 s)", late == "notify throttled: 2 update(s) folded in 37.4 s", "$late")
        t.posted(37_400L); t.trailingDone(); t.ask(37_500L)
        val fl = t.flush(39_000L)
        check(g, "flush on stop logs the open window's count (1 folded, 1.6 s)", fl == "notify throttled: 1 update(s) folded in 1.6 s", "$fl")
        check(g, "flush with nothing folded = null", t.flush(40_000L) == null && Throttle(500L).flush(5L) == null)
    }
    run {
        val t = Throttle(500L)
        check(g, "first ask posts", t.ask(0L) == "POST"); t.posted(0L)
        check(g, "an ask 100 ms later defers", t.ask(100L) == "DEFER")
        check(g, "… delay = the rest of the gap (400 ms)", t.delay(100L) == 400L, "${t.delay(100L)}")
        check(g, "a third ask joins the scheduled trailing post", t.ask(200L) == "JOINED")
        check(g, "a forced ask posts at once (permission just granted)", t.ask(250L, true) == "POST")
        t.posted(250L); t.trailingDone()
        check(g, "after the gap: POST again", t.ask(800L) == "POST")
        check(g, "a clock that went back never blocks a post", t.ask(10L) == "POST")
    }
    for (app in listOf(true, false)) for (chb in listOf(true, false)) for (blocked in listOf(true, false)) for (ch in listOf<String?>("consolu_sessions", "other", null)) {
        val want = !blocked && (app || (chb && ch == "consolu_sessions"))
        val got = call(rules, "repostOnBlockChange", app, chb, blocked, ch, "consolu_sessions")
        check(g, "repostOnBlockChange(app=$app, channel=$chb, blocked=$blocked, id=$ch) = $want", got == want, "$got")
    }

    // ------------------------------------------------------------------ files (items 7, 9a, 9c)
    g = "files"
    check(g, "ROOT_EXPIRED_SNACK_MS = 8 000 (was Stage's 3.2 s default)", const(gen, "ROOT_EXPIRED_SNACK_MS") == 8_000L, "${const(gen, "ROOT_EXPIRED_SNACK_MS")}")
    check(g, "ROOT_REASK_MAX = 3", const(gen, "ROOT_REASK_MAX") == 3, "${const(gen, "ROOT_REASK_MAX")}")
    for (open in listOf(true, false)) for (n in 0..4) {
        val want = if (open && n < 3) "NOW" else "WAIT_OPEN"
        check(g, "reask(open=$open, soFar=$n) = $want", name(call(gen, "reask", open, n)) == want)
    }
    // the cap bounds the loop: at most ROOT_REASK_MAX immediate re-asks in a row, then the request waits for OPEN
    run {
        var n = 0; var now = 0
        while (name(call(gen, "reask", true, n)) == "NOW" && now < 100) { n++; now++ }
        check(g, "an OPEN-but-dropping Conn re-asks at most 3 times in a row (was unbounded every ~400 ms)", n == 3, "n=$n")
    }
    // C59-B2 (rev-vc71 NIT-8): the capped request's expiry is never silent
    for (resumed in listOf(true, false)) for (open in listOf(true, false)) for (capped in listOf(true, false)) {
        val want = resumed && (!open || capped)
        check(g, "expirySnack(resumed=$resumed, open=$open, cappedOpen=$capped) = $want", call(gen, "expirySnack", resumed, open, capped) == want)
    }
    val fsNames = obj("com.lulabs.consolu.ui.files.model.WsEntryRules\$FollowStep")?.first?.enumConstants?.map { (it as Enum<*>).name }.orEmpty()
    check(g, "FollowStep has NO_ANSWER", "NO_ANSWER" in fsNames, "$fsNames")
    for ((ok, probe, want) in listOf(Triple(true, true, "OFFER_SUDO"), Triple(true, null, "OFFER_SUDO"), Triple(false, false, "EXPLAIN_DENIED"),
        Triple(false, null, "NO_ANSWER"), Triple(false, true, "NO_ANSWER")))
        check(g, "followAfterProbe(ok=$ok, probeNow=$probe) = $want", name(call(ws, "followAfterProbe", ok, probe)) == want)
    check(g, "followStep 3-arg unchanged (denied + null → PROBE_ROOT; + false → EXPLAIN_DENIED)",
        name(call(ws, "followStep", false, true, null)) == "PROBE_ROOT" && name(call(ws, "followStep", false, true, false)) == "EXPLAIN_DENIED")

    // ------------------------------------------------------------------ trim (item 9b)
    g = "trim"
    for (l in listOf(0, 1, 3)) for (e in listOf(0, 1, 2, 5)) {
        val want = if (l <= 0 || e <= 0) 0 else minOf(e, l)
        check(g, "escShown(lines=$l, esc=$e) = $want", call(trim, "escShown", l, e) == want)
    }

    // ------------------------------------------------------------------ strings
    g = "strings"
    fun strs(rel: String): Map<String, String> {
        val f = File(res, rel); if (!f.isFile) return emptyMap()
        val t = f.readText()
        val m = LinkedHashMap<String, String>()
        Regex("""<string name="([a-z0-9_]+)">(.*?)</string>""").findAll(t).forEach { m[it.groupValues[1]] = it.groupValues[2] }
        Regex("""<plurals name="([a-z0-9_]+)">(.*?)</plurals>""", RegexOption.DOT_MATCHES_ALL).findAll(t).forEach { m["plurals:" + it.groupValues[1]] = it.groupValues[2].trim() }
        return m
    }
    val en = strs("values/fx87_strings.xml"); val zh = strs("values-zh-rTW/fx87_strings.xml")
    // 1.2.26 C61-B: ed_goto_col_hint / ed_goto_col_hint_alone were removed (unused since 1.2.25) — absent counts as fine
    val gotoGone = setOf("ed_goto_col_hint", "ed_goto_col_hint_alone")
    check(g, "fx87: same keys EN = zh-TW (5 strings + 1 plural; 3 + 1 after 1.2.26 removed the 2 unused goto helpers)",
        en.keys == zh.keys && (en.size == 6 || (en.size == 4 && gotoGone.none { it in en })), "${en.keys} / ${zh.keys}")
    val wantEn = mapOf(
        "ed_sudo_checking" to "Checking sudo again…",
        "ed_reconnect_failed_clean" to "Couldn\\'t reconnect to %1\$s: %2\$s.",
        "ed_open_denied_no_sudo" to "This account can\\'t read this file and can\\'t use sudo without a password.",
        "ed_goto_col_hint" to "or line:column, e.g. 42:7", "ed_goto_col_hint_alone" to "Line, or line:column, e.g. 42:7")
    val wantZh = mapOf(
        "ed_sudo_checking" to "正在重新檢查 sudo…",
        "ed_reconnect_failed_clean" to "無法重新連線到 %1\$s：%2\$s。",
        "ed_open_denied_no_sudo" to "這個帳號無法讀取這個檔案，也無法免密碼使用 sudo。",
        "ed_goto_col_hint" to "或 行:欄，例如 42:7", "ed_goto_col_hint_alone" to "行號，或 行:欄，例如 42:7")
    for ((k, v) in wantEn) check(g, "EN $k = \"$v\"", en[k] == v || (k in gotoGone && k !in en), "${en[k]}")
    for ((k, v) in wantZh) check(g, "zh $k = 「$v」", zh[k] == v || (k in gotoGone && k !in zh), "${zh[k]}")
    check(g, "EN plural ed_trimmed_esc one + other with %d and the escaped space",
        en["plurals:ed_trimmed_esc"]?.let { it.contains("quantity=\"one\">%d line keeps an escaped space (\\\\ )<") && it.contains("quantity=\"other\">%d lines keep an escaped space (\\\\ )<") } == true,
        "${en["plurals:ed_trimmed_esc"]}")
    check(g, "zh plural ed_trimmed_esc other 「其中 %d 行保留跳脫的空格（\\ ）」",
        zh["plurals:ed_trimmed_esc"]?.contains("quantity=\"other\">其中 %d 行保留跳脫的空格（\\\\ ）<") == true, "${zh["plurals:ed_trimmed_esc"]}")
    // item 3: the zh path names the reason like EN (the test phone card said only 「與 test phone bed 2 的工作階段已結束」)
    check(g, "item 3: zh clean-reconnect text carries the reason (%2\$s) like EN", zh["ed_reconnect_failed_clean"]?.contains("%2\$s") == true && en["ed_reconnect_failed_clean"]?.contains("%2\$s") == true)
    // item 8: the no-sudo note says read + passwordless sudo, styled like ed_no_sudo_other
    check(g, "item 8: EN note names reading + sudo without a password", en["ed_open_denied_no_sudo"]?.let { it.contains("read") && it.contains("sudo without a password") } == true)
    check(g, "item 8: zh note names 讀取 + 免密碼使用 sudo", zh["ed_open_denied_no_sudo"]?.let { it.contains("讀取") && it.contains("免密碼使用 sudo") } == true)
    // item 7: desk capture of the expiry text (EN + zh), exact
    val en85 = strs("values/fx85_strings.xml"); val zh85 = strs("values-zh-rTW/fx85_strings.xml")
    val expEn = "Still not connected, so Browse as root was cancelled. Tap it again once connected."
    val expZh = "仍未連線，已取消以 root 身分瀏覽。連線後請再點一次。"
    println("item 7 desk capture: EN fl_root_expired = \"${en85["fl_root_expired"]}\"")
    println("item 7 desk capture: zh fl_root_expired = 「${zh85["fl_root_expired"]}」")
    check(g, "item 7: EN fl_root_expired exact", en85["fl_root_expired"] == expEn, "${en85["fl_root_expired"]}")
    check(g, "item 7: zh fl_root_expired exact", zh85["fl_root_expired"] == expZh, "${zh85["fl_root_expired"]}")
    val needles = listOf("emanrus-elpmaxe", "renwo-elpmaxe", "eldnah-elpmaxe", "b-niamod-elpmaxe", "a-niamod-elpmaxe", "c-niamod-elpmaxe", "tnatsissa-elpmaxe").map { it.reversed() }
    val all = (en.values + zh.values).joinToString("\n")
    check(g, "fx87: no public-name / host leaks (${needles.size} needles)", needles.none { all.contains(it, true) } && needles.size == 7)

    // ------------------------------------------------------------------ shape
    g = "shape"
    val reg = rd("com/lulabs/consolu/service/SessionRegistry.kt")
    check(g, "SessionRegistry: the shell-open catch passes shellOpen = true", reg.contains("(e as? ConnectFailure)?.netCode, shellOpen = true)"))
    check(g, "SessionRegistry: onAttemptFailed's first branch is the bounded shell-refusal retry, PROTOCOL only (C59-B2 NIT-3)",
        fnBody(reg, "private fun onAttemptFailed(").let { it.contains("cause == FailureCause.PROTOCOL && shellRefusalRetries(reconnecting, shellOpen, netCode, live.shellRefusals.get(), attempt)") &&
            it.indexOf("shellRefusalRetries(") in 0 until it.indexOf("cause.retryable && reconnecting && !network.isOnline()") })
    check(g, "SessionRegistry: refusal budget reset on a shell + on the user's retry", reg.contains("if (transport != null) live.shellRefusals.set(0)") &&
        fnBody(reg, "fun retry(sessionId: String)").contains("live.shellRefusals.set(0)"))
    val ea = rd("com/lulabs/consolu/ui/edit/EditorActivity.kt")
    check(g, "EditorActivity.retrySudoCheck sets sudoChecking", fnBody(ea, "private fun retrySudoCheck(").contains("ui.sudoChecking = true"))
    check(g, "EditorActivity.checkRoot clears sudoChecking", fnBody(ea, "private fun checkRoot(").contains("ui.sudoChecking = false"))
    val ch = fnBody(ea, "private fun renderChrome()")
    check(g, "renderChrome: Edit via EditLines.editButton + busy banner ed_sudo_checking",
        ch.contains("EditLines.editButton(ui.writeBlock != null, ui.sudoChecking, ui.accessKnown, live)") && ch.contains("getString(R.string.ed_sudo_checking), busy = true"))
    check(g, "beginEdit ignores a tap while the re-check runs", fnBody(ea, "private fun beginEdit(").contains("if (ui.sudoChecking) return"))
    check(g, "ENDED panel for a not-open tab: endedBodyText() (item 3)", ea.contains("endedBodyText(), retry = { reconnect() }") &&
        fnBody(ea, "private fun endedBodyText()").contains("R.string.ed_reconnect_failed_clean"))
    check(g, "open-denied NO → ed_open_denied_no_sudo via EditLines.withNote (item 8)",
        ea.contains("EditLines.deniedNote(EditLines.sudoCheck(ok, c.rootProbe)) == EditLines.DeniedNote.NO_SUDO") && ea.contains("getString(R.string.ed_open_denied_no_sudo)"))
    check(g, "drift poll armed in onStart, removed in onStop (item 4)",
        fnBody(ea, "override fun onStart()").contains("main.postDelayed(driftPoll, ServerDrift.POLL_MS)") && fnBody(ea, "override fun onStop()").contains("main.removeCallbacks(driftPoll)") &&
            ea.contains("ServerDrift.pollWanted(driftStarted, session.isOpened, ui.editing, ui.drift != null)"))
    check(g, "showDriftBanner: Read-only clean → Reload + Keep mine", fnBody(ea, "private fun showDriftBanner(").contains("ServerDrift.reloadFirst(ui.editing, ui.dirty)"))
    // 1.2.25 C60-B (fix88 item 9): the label says line:column now, so the no-count helper is fx88_goto_eg (fix88 pins it)
    check(g, "gotoLine: unknown line count → ed_goto_col_hint_alone (NIT-2 i) / fx88_goto_eg (1.2.25)", fnBody(ea, "private fun gotoLine()").let {
        it.contains("else getString(R.string.ed_goto_col_hint_alone))") || it.contains("else getString(R.string.fx88_goto_eg))") })
    check(g, "gotoLine uses EditLines.gotoTarget + passes the column", fnBody(ea, "private fun gotoLine()").let { it.contains("EditLines.gotoTarget(f.value)") && it.contains("bridge.gotoLine(n, at.col)") && !it.contains(".number()") })
    check(g, "onTrimmed 4-arg says the kept escaped spaces (ed_trimmed_esc)", fnBody(ea, "override fun onTrimmed(lines: Int, cont: Int, scope: String, esc: Int").contains("R.plurals.ed_trimmed_esc")) // 1.2.34 C69-F: header prefix (the override is 5-arg + held now)
    val br = rd("com/lulabs/consolu/ui/edit/web/EditorBridge.kt")
    check(g, "EditorBridge passes esc", br.contains("o.optInt(\"esc\", 0)") && br.contains("fun onTrimmed(lines: Int, cont: Int, scope: String, esc: Int)"))
    val fa = rd("com/lulabs/consolu/ui/files/FilesActivity.kt")
    check(g, "FilesActivity.rootExpiredSnack: 8 s + a ConsoluConn line (item 7)", fnBody(fa, "private fun rootExpiredSnack(").let { it.contains("durationMs = FilesOpenGen.ROOT_EXPIRED_SNACK_MS") && it.contains("R.string.fl_root_expired") && it.contains("files root request expired") })
    check(g, "both expiry paths use it (timer + onConn)", fa.contains("rootExpiredSnack(\"timer\")") && fa.contains("rootExpiredSnack(\"open\")") && !fa.contains("stage.snack(getString(R.string.fl_root_expired))"))
    check(g, "follow log: followAfterProbe + a NO_ANSWER dialog with Try again (item 9a)",
        fa.contains("WsEntryRules.followAfterProbe(ok, c.rootProbe)") && fa.contains("WsEntryRules.FollowStep.NO_ANSWER ->") && fa.contains("R.string.cl_retry), primary = true) { followLog(e) }"))
    check(g, "capped re-ask marks rootCappedOpen; rootExpiry snacks via FilesOpenGen.expirySnack (NIT-8)",
        fnBody(fa, "internal fun enterRoot()").contains("FilesOpenGen.Reask.WAIT_OPEN -> { val open = c.phase == FilesHub.Phase.OPEN; rootReasks = 0; pendingRoot = true; rootCappedOpen = open }") &&
            fnBody(fa, "private val rootExpiry = Runnable").let { it.contains("val capped = rootCappedOpen") && it.indexOf("val capped = rootCappedOpen") < it.indexOf("pendingRoot = false") &&
                it.contains("FilesOpenGen.expirySnack(lifecycleResumed, conn?.phase == FilesHub.Phase.OPEN, capped)) rootExpiredSnack(\"timer\")") })
    check(g, "enterRoot: re-ask capped via FilesOpenGen.reask (item 9c)", fnBody(fa, "internal fun enterRoot()").contains("FilesOpenGen.reask(c.phase == FilesHub.Phase.OPEN, rootReasks)"))
    val hub = rd("com/lulabs/consolu/ui/files/FilesHub.kt")
    val pr = fnBody(hub, "fun probeRoot(")
    check(g, "FilesHub.probeRoot: waiters kept until a settling answer is delivered (item 9d)",
        pr.contains("if (!settling && c.probeWaiters === waiters)") && pr.contains("if (settle) main.postDelayed({\n                if (c.probeWaiters === waiters) { c.probeWaiters = null; c.probeGen = -1 }"))
    check(g, "FilesHub.probeRoot: the late block needs rootProbe == null; a real answer clears no-answer",
        pr.contains("answer == null && c.rootProbe == null && !FilesOpenGen.stale(gen, c.openGen) && sessionConnected(c)) c.rootNoAnswer = true") && pr.contains("c.rootNoAnswer = false // 1.2.24"))
    val svc = rd("com/lulabs/consolu/service/SessionService.kt")
    val rf = fnBody(svc, "internal fun refresh(force: Boolean = false)")
    check(g, "SessionService.refresh: NotifyThrottle.ask decides POST / DEFER / JOINED (item 5)",
        rf.contains("throttle.ask(now, force)") && rf.contains("NotifyThrottle.Decision.DEFER -> mainHandler.postDelayed(trailingRefresh, throttle.delayMs(now))") && rf.contains("throttle.summary(now)"))
    check(g, "SessionService: stopIfIdle + onDestroy flush the throttle's open window (NIT-4)",
        fnBody(svc, "private fun stopIfIdle(").contains("throttle.flush(SystemClock.uptimeMillis())?.let { SessionManager.peek()?.fgsEvent(it) }") &&
            fnBody(svc, "override fun onDestroy()").contains("throttle.flush(SystemClock.uptimeMillis())?.let { SessionManager.peek()?.fgsEvent(it) }"))
    check(g, "SessionService: no trailing post after a stop / destroy", fnBody(svc, "private fun stopIfIdle(").contains("mainHandler.removeCallbacks(trailingRefresh)") &&
        fnBody(svc, "override fun onDestroy()").contains("mainHandler.removeCallbacks(trailingRefresh)"))
    check(g, "SessionService: block-state receiver registered in onCreate, removed in onDestroy (item 6)",
        fnBody(svc, "override fun onCreate()").contains("watchBlockState(true)") && fnBody(svc, "override fun onDestroy()").contains("watchBlockState(false)") &&
            svc.contains("NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED") && svc.contains("NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED") &&
            svc.contains("Context.RECEIVER_NOT_EXPORTED") && svc.contains("refresh(force = true)"))
    // C59-B2 (rev-vc71 NIT-6): no unflagged registerReceiver(r, f) left; 31-32 needs the platform-signature sender permission
    check(g, "SessionService: block-state receiver never exported (33+: NOT_EXPORTED; 31-32: signature sender permission)",
        fnBody(svc, "private fun watchBlockState(").let { it.contains("registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED)") &&
            it.contains("registerReceiver(r, f, BLOCK_STATE_SENDER_PERMISSION, null)") && !it.contains("else registerReceiver(r, f)\n") } &&
            svc.contains("BLOCK_STATE_SENDER_PERMISSION = android.Manifest.permission.STATUS_BAR"))
    val mj = File(web, "main.js").let { if (it.isFile) it.readText() else "" }
    val tj = File(web, "trim.js").let { if (it.isFile) it.readText() else "" }
    check(g, "main.js posts esc; trim.js has codeOf + dockerfile heredocs + esc",
        mj.contains("esc: plan.esc || 0") && tj.contains("export function codeOf(") && tj.contains("lang === \"shell\" || lang === \"dockerfile\"") && tj.contains("esc++"))

    val gs = groups.entries.joinToString(", ") { "${it.key} ${it.value[0]}/${it.value[1]}" }
    println("groups: $gs")
    println("FIX87 RULES+SHAPE: $pass pass, $fail fail")
    System.exit(if (fail == 0) 0 else 1)
}
