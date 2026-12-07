// Lu Labs — Consolu 1.0, round-8 lane fix46 (coordinator C22): JVM tests for the review-ux-vc43 + review-sec-vc43 fixes
// (→ 1.0.0 vc44). Pure JVM (no android.*; tools/fix46_test.sh gates that), compiled with:
//   - ui/kit/HeaderRules.kt (+ FitRules.kt): stacking rule (sideRoom / stackWords, UX43-1 / -3 / -6 / audit H),
//   - ui/glance/GlanceCaption.kt (UX43-8), ui/hosts/HostSearch.kt (UX43-2 keyConnects) + core/model/*.kt,
//   - ui/sessions/SessionCardRules.kt (ConnFields, the reference rule for SEC43-1) and the REAL `object PasswordSaveBack`,
//     extracted by tools/fix46_test.sh from service/SessionRegistry.kt (it stays there).
// The registry behaviour of SEC43-1 (a real SessionRegistry + fakes) is Fix46RegistryTest.kt (JUnit, same script, phase 2).
// Reads the tree by path:  -Dfix46.src=app/src/main/java   -Dfix46.test=test/jvm   -Dfix46.tools=tools
// Groups: 1 stack · 2 flip (UX43-6 arithmetic) · 3 glance · 4 keykey (UX43-2) · 5 saveback (SEC43-1 rule)
//         6 kit-src · 7 hosts-src · 8 files-src · 9 glance-src · 10 registry-src · 11 fixtures
// Lane fix46b (replacement, same suite): + 12 recent / recent-src (O43c-2), switchedToKey cases in 5 + 10 (A6 tightening),
//         + 13 tiles (N43-1) · 14 nameline (F43b-1) · 15 quickpeek (F43b-2) · 16 kit46b-src (items 9–12 call sites, item 10
//         PairRow sites).txt (same method as headersim46).
package com.lulabs.consolu.fix46

import com.lulabs.consolu.core.edit.RecentFiles
import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.ForwardKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.service.PasswordSaveBack
import com.lulabs.consolu.ui.glance.GlanceCaption
import com.lulabs.consolu.ui.hosts.HostSearch
import com.lulabs.consolu.ui.hosts.QuickRowRules
import com.lulabs.consolu.ui.kit.HeaderRules
import com.lulabs.consolu.ui.kit.NameLine
import com.lulabs.consolu.ui.kit.TileRules
import com.lulabs.consolu.ui.edit.recent.RecentRules
import com.lulabs.consolu.ui.sessions.SessionCardRules
import java.io.File

private var pass = 0
private var fail = 0
private val failures = ArrayList<String>()
private val groups = LinkedHashMap<String, IntArray>()
private var group = "?"

private fun check(name: String, ok: Boolean, detail: String = "") {
    val g = groups.getOrPut(group) { IntArray(2) }
    if (ok) { pass++; g[0]++ } else { fail++; g[1]++; failures.add("[$group] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun eq(name: String, got: Any?, want: Any?) = check(name, got == want, "got <$got> want <$want>")

private fun read(src: File, rel: String): String = File(src, "com/lulabs/consolu/$rel").readText()

private fun count(hay: String, needle: String): Int {
    var n = 0; var i = hay.indexOf(needle)
    while (i >= 0) { n++; i = hay.indexOf(needle, i + needle.length) }
    return n
}

/** The text of the block whose header line contains [header] (its braces, balanced). */
private fun fnBody(text: String, header: String): String {
    val i = text.indexOf(header)
    if (i < 0) return ""
    var depth = 0; var j = text.indexOf('{', i); if (j < 0) return ""
    val start = j
    while (j < text.length) {
        when (text[j]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) return text.substring(start, j + 1) } }
        j++
    }
    return text.substring(start)
}

/** [a] occurs, then [b] after it. */
private fun before(text: String, a: String, b: String): Boolean {
    val i = text.indexOf(a); val j = text.indexOf(b)
    return i >= 0 && j > i
}

// ------------------------------------------------------------------------------------------------ 1 stack
// Widths in dp from the QA captures (Noto stand-ins, conservative = Noto ×1.0), Largest: nl = API 34+ non-linear
// 2.0 table, linear = API 31–33 2.0×; "room" = the text column beside the action; "widest" = the widest word that must
// show whole (Transfers: the title; quick row: 「Connect to」 + the sub-line's words; root banner: the sentence's words).
private fun stackCases() {
    group = "stack"
    // A — Transfers 「Transfers」 + 「Clear finished」 (UX43-1).
    check("A EN 360 nl: 123.9 < 158.9 → stacks", HeaderRules.stackWords(true, 123.9f, listOf(158.9f)))
    check("A EN 360 linear: 117.0 < 193.4 → stacks", HeaderRules.stackWords(true, 117.0f, listOf(193.4f)))
    check("A EN 393 nl: 156.9 < 158.9 → stacks (borderline, review)", HeaderRules.stackWords(true, 156.9f, listOf(158.9f)))
    check("A EN 393 linear: 150.0 < 193.4 → stacks", HeaderRules.stackWords(true, 150.0f, listOf(193.4f)))
    check("A EN 360 default: 206.5 ≥ 96.7 → side by side (unchanged)", !HeaderRules.stackWords(true, 206.5f, listOf(96.7f)))
    check("A EN 393 default: 239.5 ≥ 96.7 → side by side", !HeaderRules.stackWords(true, 239.5f, listOf(96.7f)))
    check("A zh 360 nl: 171.0 ≥ 「傳輸」 68.7 → side by side (zh unchanged)", !HeaderRules.stackWords(true, 171.0f, listOf(68.7f)))
    check("A zh 360 linear: 166.0 ≥ 83.6 → side by side", !HeaderRules.stackWords(true, 166.0f, listOf(83.6f)))
    check("A zh 393 linear: 199.0 ≥ 83.6 → side by side", !HeaderRules.stackWords(true, 199.0f, listOf(83.6f)))
    check("A zh default: 231.0 ≥ 41.8 → side by side", !HeaderRules.stackWords(true, 231.0f, listOf(41.8f)))
    for ((label, room) in listOf("360" to 320f, "393" to 353f)) {
        check("A stacked $label: 「Transfers」 linear 193.4 whole", !HeaderRules.cut(193.4f, room))
        check("A stacked $label: 「Clear finished」 linear 203.0 whole on its line", !HeaderRules.cut(203.0f, room))
    }
    // E — quick-connect row + 「Save as host」 (UX43-3).
    check("E EN 360 nl: 82.4 < 106.6 → stacks", HeaderRules.stackWords(true, 82.4f, listOf(58.3f, 106.6f)))
    check("E EN 360 linear: 76.3 < 116.6 → stacks", HeaderRules.stackWords(true, 76.3f, listOf(116.6f)))
    check("E EN 393 nl: 115.4 ≥ 106.6 → side by side", !HeaderRules.stackWords(true, 115.4f, listOf(106.6f)))
    check("E EN 393 linear: 109.3 < 116.6 → stacks", HeaderRules.stackWords(true, 109.3f, listOf(116.6f)))
    check("E zh 360 nl: 111.0 < 「快速連線・」 122.5 → stacks", HeaderRules.stackWords(true, 111.0f, listOf(122.5f)))
    check("E zh 393 nl: 144.0 ≥ 122.5 → side by side", !HeaderRules.stackWords(true, 144.0f, listOf(122.5f)))
    check("E EN default 360: 156.1 ≥ 58.3 → side by side (unchanged)", !HeaderRules.stackWords(true, 156.1f, listOf(58.3f)))
    check("E EN default 393: 189.1 ≥ 58.3 → side by side", !HeaderRules.stackWords(true, 189.1f, listOf(58.3f)))
    for ((label, room) in listOf("360" to 260f, "393" to 293f)) check("E stacked $label: 116.6 whole", !HeaderRules.cut(116.6f, room))
    // H — Files root banner + 「Leave root」 (audit H; the line cap is gone, so this only moves the button).
    check("H EN 360 linear: 122.6 < 122.9 → stacks", HeaderRules.stackWords(true, 122.6f, listOf(122.9f)))
    check("H EN 393 nl: 160.9 ≥ 116.1 → side by side", !HeaderRules.stackWords(true, 160.9f, listOf(116.1f)))
    check("H EN 360 default: 191.3 ≥ 61.5 → side by side", !HeaderRules.stackWords(true, 191.3f, listOf(61.5f)))
    // Rule edges.
    check("no action showing → never stacks", !HeaderRules.stackWords(false, 10f, listOf(500f)))
    check("no room at all → stacks", HeaderRules.stackWords(true, 0f, emptyList()))
    check("negative room → stacks", HeaderRules.stackWords(true, -4f, listOf(1f)))
    check("no words, room → side by side", !HeaderRules.stackWords(true, 50f, emptyList()))
    check("a word exactly the room's width fits", !HeaderRules.stackWords(true, 100f, listOf(100f)))
    check("stackWords = stackActions with the title as one more word",
        listOf(50f, 100f, 158.9f, 300f).all { r -> HeaderRules.stackWords(true, r, listOf(158.9f, 40f)) == HeaderRules.stackActions(true, r, 158.9f, listOf(40f)) })
}

// ------------------------------------------------------------------------------------------------ 2 flip (UX43-6)
/** One measure pass of the flip-only rule: the decision from the CURRENT arrangement (the stacked column is wider by [w]). */
private fun decide(stacked: Boolean, sideRoom: Float, w: Float, words: List<Float>): Boolean {
    val colRoom = if (stacked) sideRoom + w else sideRoom
    return HeaderRules.stackWords(true, HeaderRules.sideRoom(colRoom, stacked, w), words)
}

private fun flipCases() {
    group = "flip"
    eq("sideRoom side by side = the column", HeaderRules.sideRoom(123.9f, false, 196.1f), 123.9f)
    check("sideRoom stacked = the column − the action (320 − 196.1)", Math.abs(HeaderRules.sideRoom(320f, true, 196.1f) - 123.9f) < 0.01f)
    // The same decision from both arrangements, for every room (no oscillation, no trial re-parent).
    var stable = true
    var r = 0f
    while (r <= 400f) {
        for (words in listOf(listOf(158.9f), listOf(15f, 101f, 59f), listOf(106.6f, 40f))) {
            if (decide(false, r, 199f, words) != decide(true, r, 199f, words)) stable = false
        }
        r += 0.5f
    }
    check("decision is the same side by side and stacked for rooms 0–400 dp", stable)
    // Sessions header (fix45 N-3 numbers): 2 → 3 → 2 sessions while stacked: the decision never flips → no re-parent.
    var stacked = true; var moves = 0
    for (sub in listOf(listOf(15f, 101f, 59f), listOf(15f, 101f, 59f), listOf(15f, 101f, 59f))) {
        val want = decide(stacked, 81f, 199f, listOf(159.8f) + sub)
        if (want != stacked) { stacked = want; moves++ }
    }
    eq("session-count changes at 360 Largest: 0 moves of 「Disconnect all」", moves, 0)
    // A real flip (the window widens enough): exactly one move each way.
    stacked = false; moves = 0
    for (room in listOf(81f, 81f, 400f, 400f, 81f)) {
        val want = decide(stacked, room, 199f, listOf(159.8f))
        if (want != stacked) { stacked = want; moves++ }
    }
    eq("81 → 81 → 400 → 400 → 81 dp: 3 moves (stack, unstack, stack)", moves, 3)
}

// ------------------------------------------------------------------------------------------------ 3 glance (UX43-8)
private fun ends(text: String, vararg lines: String): IntArray {
    check("fixture lines join to the text ($text)", lines.joinToString("") == text)
    var at = 0
    return IntArray(lines.size) { i -> at += lines[i].length; at }
}

private fun glanceCases() {
    group = "glance"
    eq("separators", GlanceCaption.SEPARATORS, ".-_:@/\\")
    check("fits on one line → ok", GlanceCaption.twoLines("nginx", ends("nginx", "nginx")))
    check("demo-api. / service (after '.') → 2 lines", GlanceCaption.twoLines("demo-api.service", ends("demo-api.service", "demo-api.", "service")))
    check("demo-api.ser / vice (mid-token) → 1 line + middle ellipsis", !GlanceCaption.twoLines("demo-api.service", ends("demo-api.service", "demo-api.ser", "vice")))
    check("nginx:1.30- / alpine (after '-') → 2 lines", GlanceCaption.twoLines("nginx:1.30-alpine", ends("nginx:1.30-alpine", "nginx:1.30-", "alpine")))
    check("nginx:1.30-a / lpine → 1 line", !GlanceCaption.twoLines("nginx:1.30-alpine", ends("nginx:1.30-alpine", "nginx:1.30-a", "lpine")))
    check("nginx: / 1.30 (after ':') → 2 lines", GlanceCaption.twoLines("nginx:1.30", ends("nginx:1.30", "nginx:", "1.30")))
    check("worker_ / queue (after '_') → 2 lines", GlanceCaption.twoLines("worker_queue", ends("worker_queue", "worker_", "queue")))
    check("ghcr.io/org/ / app (after '/') → 2 lines", GlanceCaption.twoLines("ghcr.io/org/app", ends("ghcr.io/org/app", "ghcr.io/org/", "app")))
    check("user@ / host (after '@') → 2 lines", GlanceCaption.twoLines("user@host", ends("user@host", "user@", "host")))
    check("C:\\ / temp (after '\\') → 2 lines", GlanceCaption.twoLines("C:\\temp", ends("C:\\temp", "C:\\", "temp")))
    check("my  / app (whitespace) → 2 lines", GlanceCaption.twoLines("my app", ends("my app", "my ", "app")))
    check("three lines → 1 line", !GlanceCaption.twoLines("a.b.c", ends("a.b.c", "a.", "b.", "c")))
    check("no lines → 1 line", !GlanceCaption.twoLines("abc", IntArray(0)))
    check("layout that doesn't reach the end → 1 line", !GlanceCaption.twoLines("abc.def", intArrayOf(4, 6)))
    check("breakOk at 0 / at the end is false", !GlanceCaption.breakOk("a.b", 0) && !GlanceCaption.breakOk("a.b", 3))
    check("a CJK container name broken mid-run → 1 line", !GlanceCaption.twoLines("網頁伺服器", ends("網頁伺服器", "網頁伺", "服器")))
}

// ------------------------------------------------------------------------------------------------ 4 keykey (UX43-2)
private fun keyCases() {
    group = "keykey"
    val web = Host(id = "h1", name = "web", hostname = "192.168.1.10", username = "ubuntu")
    val db = Host(id = "h2", name = "db", hostname = "db.example.com", username = "root", group = "prod", pinned = true)
    val all = listOf(web, db)
    check("「192.168」 filters to web → the key only hides the keyboard", !HostSearch.keyConnects(all, "192.168"))
    check("「192.168.1.99」 matches no saved host → the key connects", HostSearch.keyConnects(all, "192.168.1.99"))
    check("「root@db.example.com」 = db's user@host → no connect (it's in the list)", !HostSearch.keyConnects(all, "root@db.example.com"))
    check("「db.example.com」 → no connect", !HostSearch.keyConnects(all, "db.example.com"))
    check("「admin@new.example」 → connects", HostSearch.keyConnects(all, "admin@new.example"))
    check("full-width 「１９２.１６８」 folds and matches web → no connect", !HostSearch.keyConnects(all, "１９２.１６８"))
    check("upper case 「DB.EXAMPLE.COM」 → no connect", !HostSearch.keyConnects(all, "DB.EXAMPLE.COM"))
    check("a blank query matches every host → no connect", !HostSearch.keyConnects(all, "  "))
    check("no saved hosts → connects", HostSearch.keyConnects(emptyList(), "db.example.com"))
    // The list's own chip filter: a host the list doesn't show doesn't hold the key back (only shown rows count).
    check("chip 「pinned」 hides web: 「192.168」 → connects", HostSearch.keyConnects(all, "192.168") { it.pinned })
    check("chip 「pinned」 shows db: 「db.example」 → no connect", !HostSearch.keyConnects(all, "db.example") { it.pinned })
    check("keyConnects = no shown host matches (the list's rows)", listOf("web", "1.10", "x.y", "root@", "prod").all { q ->
        HostSearch.keyConnects(all, q) == all.none { HostSearch.matches(it, q) } })
}

// ------------------------------------------------------------------------------------------------ 5 saveback (SEC43-1 rule)
private fun conn(h: Host) = SessionCardRules.ConnFields(h.hostname, h.port, h.username, h.route, null)

private fun saveBackCases() {
    group = "saveback"
    val a = Host(id = "h1", name = "box", hostname = "box.example", username = "ubuntu")
    check("no stored entry (quick connect's own host) → not moved", !PasswordSaveBack.moved(a, null))
    check("unchanged → not moved", !PasswordSaveBack.moved(a, a))
    val same = listOf(
        "name" to a.copy(name = "renamed"), "group" to a.copy(group = "prod"), "tags" to a.copy(tags = listOf("x")),
        "pinned" to a.copy(pinned = true), "notes" to a.copy(notes = "n"), "tmux" to a.copy(tmuxAutoAttach = true),
        "keep-alive" to a.copy(keepAliveSec = 30), "forwards" to a.copy(forwards = listOf(ForwardSpec(id = "f1", kind = ForwardKind.LOCAL, bindPort = 8080, destHost = "localhost", destPort = 80))),
        "auth (the editor's own password)" to a.copy(auth = HostAuth.Password("vault-ref-2")),
        "auth (key)" to a.copy(auth = HostAuth.Key("key-1")))
    for ((what, b) in same) check("edited $what only → not moved (the save keeps it: stored.copy(auth))", !PasswordSaveBack.moved(a, b))
    val moved = listOf(
        "user" to a.copy(username = "admin"), "address" to a.copy(hostname = "box2.example"), "port" to a.copy(port = 2222),
        "route → Access" to a.copy(route = Route.CloudflareAccess("ssh.box.example", AccessAuth.BrowserSignIn)),
        "route → jump" to a.copy(route = Route.Jump(listOf("j1"))))
    for ((what, b) in moved) check("edited $what → moved (not saved; used once)", PasswordSaveBack.moved(a, b))
    val acc = a.copy(route = Route.CloudflareAccess("ssh.box.example", AccessAuth.BrowserSignIn))
    check("Access route: its sign-in changed → moved", PasswordSaveBack.moved(acc, acc.copy(route = Route.CloudflareAccess("ssh.box.example", AccessAuth.ServiceToken("t1")))))
    check("Access route: its hostname changed → moved", PasswordSaveBack.moved(acc, acc.copy(route = Route.CloudflareAccess("ssh2.box.example", AccessAuth.BrowserSignIn))))
    val jump = a.copy(route = Route.Jump(listOf("j1")))
    check("jump route re-pointed j1 → j2 → moved", PasswordSaveBack.moved(jump, jump.copy(route = Route.Jump(listOf("j2")))))
    // Hop re-pointed A → B (the jump host's own entry): moved, so B never gets A's password.
    val hopA = Host(id = "j1", name = "jump", hostname = "a.example", username = "hop")
    check("hop entry re-pointed a.example → b.example → moved", PasswordSaveBack.moved(hopA, hopA.copy(hostname = "b.example")))
    // The rule IS SessionCardRules.ConnFields with auth nulled on both sides (the review's fix shape).
    val all = same.map { it.second } + moved.map { it.second } + listOf(a, acc, jump, hopA)
    var agree = true
    for (x in all) for (y in all) if (PasswordSaveBack.moved(x, y) != SessionCardRules.connectionChanged(conn(x), conn(y))) agree = false
    check("moved(x, y) == ConnFields(auth = null) changed, over ${all.size}² pairs", agree)
    // lane fix46b (A6 tightening): switched to a key while the sheet was open → not saved; everything else as before.
    val key = HostAuth.Key("key-1"); val pw = HostAuth.Password("vault-ref-1")
    check("switchedToKey: no stored entry → false", !PasswordSaveBack.switchedToKey(a, null))
    check("switchedToKey: Ask every time → key → true", PasswordSaveBack.switchedToKey(a, a.copy(auth = key)))
    check("switchedToKey: saved password → key → true", PasswordSaveBack.switchedToKey(a.copy(auth = pw), a.copy(auth = key)))
    check("switchedToKey: unchanged Ask → false", !PasswordSaveBack.switchedToKey(a, a))
    check("switchedToKey: Ask → saved password (editor) → false", !PasswordSaveBack.switchedToKey(a, a.copy(auth = pw)))
    check("switchedToKey: password → Ask → false", !PasswordSaveBack.switchedToKey(a.copy(auth = pw), a))
    check("switchedToKey: key host's password fallback (key → key) → false (saved as before)",
        !PasswordSaveBack.switchedToKey(a.copy(auth = key), a.copy(auth = key)))
    check("switchedToKey: key → another key → false", !PasswordSaveBack.switchedToKey(a.copy(auth = key), a.copy(auth = HostAuth.Key("key-2"))))
    check("switchedToKey: a hop's retry after its first save (snapshot key, stored password) → false",
        !PasswordSaveBack.switchedToKey(hopA.copy(auth = key), hopA.copy(auth = pw)))
}

// ------------------------------------------------------------------------------------------------ 6 kit-src
private fun kitSrcCases(src: File) {
    group = "kit-src"
    val row = read(src, "ui/kit/StackRow.kt")
    check("StackRow: no android.* outside the view layer it is (imports only android.view / widget / content)",
        Regex("^import android\\.(?!view\\.|widget\\.|content\\.)", RegexOption.MULTILINE).find(row) == null)
    check("StackRow: decides with HeaderRules.stackWords", row.contains("HeaderRules.stackWords("))
    check("StackRow: side room from the current arrangement (HeaderRules.sideRoom)", row.contains("HeaderRules.sideRoom("))
    check("StackRow: re-parents only when the decision flips", row.contains("if (want != stacked) arrange(want)") && !row.contains("arrange(false)"))
    check("StackRow: decided once per key", row.contains("if (k != key)") && row.contains("key = k"))
    check("StackRow: stacked start padding 0, restored side by side",
        row.contains("a.setPaddingRelative(0, a.paddingTop, a.paddingEnd, a.paddingBottom)") && row.contains("a.setPaddingRelative(padStart, a.paddingTop, a.paddingEnd, a.paddingBottom)"))
    check("StackRow: the same view moves (no copy, no new click)", !row.contains("setOnClickListener") && row.contains("b.addView(a, lp(WRAP, WRAP))"))
    check("StackRow: plain row (HORIZONTAL + CENTER_VERTICAL) until an action is added",
        row.contains("init { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }") && row.contains("if (a != null && c != null && below != null"))
    val stage = read(src, "ui/kit/Stage.kt")
    // fix46b (F43b-1): + subName (the name kept whole / middle-ellipsized in the sub-line)
    val header = fnBody(stage, "fun header(title: CharSequence, sub: CharSequence? = null, tile: View? = null, subName: String? = null): StackRow")
    check("Sheet.header returns a StackRow", header.length > 200 && header.contains("val row = StackRow(ctx)") && !header.contains("Ui.hbox(ctx)"))
    check("Sheet.header: the column stays the row's last child before any action (TabsSheet reads it)",
        before(header, "row.addView(col, lp(0, WRAP, 1f))", "row.texts(col, t") && count(header, "row.addView(") == 2)
    check("Sheet.header: same paddings / heading / sub-line as before",
        header.contains("Ui.pad(row, 20, 2, 20, 14)") && header.contains("isAccessibilityHeading = true") && header.contains("setLineSpacing(0f, 1.2f)"))
    val nav = read(src, "ui/kit/Nav.kt")
    val big = fnBody(nav, "class BigHeader(")
    check("BigHeader: flip-only (UX43-6)", big.contains("if (want != stacked) arrange(want)") && !big.contains("arrange(false)") && !big.contains("arrange(true)"))
    check("BigHeader: side room via HeaderRules.sideRoom", big.contains("HeaderRules.sideRoom(colRoom, stacked, shownPx)"))
    check("BigHeader: still HeaderRules.stackActions + words(sub)", big.contains("HeaderRules.stackActions(") && big.contains("HeaderRules.words(sub)"))
    check("BigHeader: stacked start padding 0 (restored)", big.contains("v.setPaddingRelative(if (stack) 0 else padStarts[k], v.paddingTop, v.paddingEnd, v.paddingBottom)"))
    check("BigHeader: padStarts recorded with each stackable", big.contains("padStarts.add(v.paddingStart)"))
    check("BigHeader: decided once per key", big.contains("if (key != stackKey)") && big.contains("stackKey = key"))
    val fields = read(src, "ui/kit/Fields.kt")
    val bar = fnBody(fields, "class SearchBar(")
    check("SearchBar: imeConnects hook (default true)", bar.contains("var imeConnects: ((String) -> Boolean) = { true }"))
    eq("SearchBar: imeConnects used only on the keyboard ACT path (decl + 1)", count(bar, "imeConnects"), 2)
    check("SearchBar: ACT = connectable && imeConnects, else hide the keyboard",
        bar.contains("EnterGate.Verdict.ACT -> { if ((go || enter) && connectable && imeConnects(query())) onConnect?.invoke(query()) else hideIme(); true }"))
    check("SearchBar: the pill still connects ungated", bar.contains("pill.setOnClickListener { Haptics.tap(it); onConnect?.invoke(query()) }"))
    check("SearchBar: no restartInput, imeOptions set once (fix45 N-4 kept)", !bar.contains("restartInput") && count(bar, "edit.imeOptions =") == 1 &&
        bar.contains("edit.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI"))
    check("SearchBar: still the one FieldEnter gate", bar.contains("FieldEnter.shared.verdict(") && !bar.contains("EnterGate("))
    val rules = read(src, "ui/kit/HeaderRules.kt")
    check("HeaderRules stays pure (no android reference)", !Regex("android\\.[a-z]+\\.[A-Za-z]").containsMatchIn(rules))
}

// ------------------------------------------------------------------------------------------------ 7 hosts-src
private fun hostsSrcCases(src: File) {
    group = "hosts-src"
    val hosts = read(src, "ui/hosts/HostsTab.kt")
    check("keyboard key wired to HostSearch.keyConnects with the list's chip filter",
        hosts.contains("search.imeConnects = { q -> HostSearch.keyConnects(stores.hosts.all(), q) { h -> HostFilters.matches(h, filter) } }"))
    check("the list uses the same filter (HostFilters.matches(h, filter) && matches(h, query))",
        hosts.contains("val shown = all.filter { h -> HostFilters.matches(h, filter) && matches(h, query) }") && hosts.contains("HostSearch.matches(h, q)"))
    check("onConnect unchanged: ConnectFlow.quickConnect only (SEC41-1 guard path)",
        Regex("""search\.onConnect = \{ q ->\s+if \(!act\.flow\.quickConnect\(q\)\)""").containsMatchIn(hosts) && !fnBody(hosts, "search.onConnect = {").contains("hosts.save("))
    val quick = fnBody(hosts, "private fun quickRow(q: String): View")
    check("quickRow found", quick.length > 400)
    check("quickRow on a StackRow", quick.contains("val r = StackRow(act)") && !quick.contains("Ui.hbox(act)"))
    // fix46b (F43b-2): the whole part is now the title with the target's first characters + '…' (QuickRowRules.peek)
    check("quickRow: 「Connect to」 + a peek of the target whole + sub-line words decide",
        quick.contains("r.texts(t, subV).whole(titleV to act.getString(R.string.cl_quick_connect_row, QuickRowRules.peek(label)))"))
    check("quickRow: Save as host is the stackable action, same target",
        quick.contains("r.stackable(Controls.textButton(act, act.getString(R.string.cl_quick_connect_save), R.color.cl_accent_text, Type.BUTTON_SM)") &&
            quick.contains("HostEditActivity.prefill(act, target?.username, target?.hostname, target?.port)"))
    check("quickRow: the card still connects through quickConnect", quick.contains("card.setOnClickListener { act.flow.quickConnect(q); search.hideIme() }"))
    // 1.1 fix47 (UX44-1, deliberate pin update): one line at Default sizes, 2 at Largest (titleV.maxLines after Ui.oneLine).
    check("quickRow: title one line (2 at Largest, fix47 UX44-1), a11y label kept",
        quick.contains("Ui.oneLine(Ui.text(act, act.getString(R.string.cl_quick_connect_row, label), Type.ROW_TITLE))") &&
            quick.contains("titleV.maxLines = if (Ui.hugeText(act)) 2 else 1") && quick.contains("R.string.cl_quick_connect_a11y, label"))
    val open = fnBody(hosts, "private fun renderOpenNow(")
    check("renderOpenNow found", open.length > 400)
    check("OPEN NOW tile: one when — ENDED muted on surface2",
        open.contains("look == com.lulabs.consolu.ui.sessions.EndedShell.Look.ENDED -> R.color.cl_muted to R.color.cl_surface2"))
    check("OPEN NOW tile: lit ok / else (FORWARDING, reconnecting) accent",
        open.contains("lit -> R.color.cl_tile_ok to R.color.cl_tile_term") && open.contains("else -> R.color.cl_tile_accent to R.color.cl_tile_term"))
    check("OPEN NOW tile: built from the when", open.contains("Controls.tile(act, R.drawable.ic_cl_terminal, tileFg, tileBg, 36, 12f, 20)") &&
        !open.contains("if (lit) R.color.cl_tile_ok else R.color.cl_tile_accent"))
    check("OPEN NOW: fix44 lines kept", open.contains("val lit = ok && !com.lulabs.consolu.ui.sessions.EndedShell.muted(look)") && open.contains("append(forwardsMark(fwdN))"))
    val search = read(src, "ui/hosts/HostSearch.kt")
    check("HostSearch.keyConnects = none shown matches", search.contains("hosts.none { shown(it) && matches(it, query) }"))
    check("HostSearch stays pure", !Regex("^import android\\.", RegexOption.MULTILINE).containsMatchIn(search))
}

// ------------------------------------------------------------------------------------------------ 8 files-src
private fun filesSrcCases(src: File) {
    group = "files-src"
    val tr = read(src, "ui/files/TransfersSheet.kt")
    check("Transfers: Clear finished is the header's stackable action", tr.contains("head.stackable(clear)") && !tr.contains("head.addView(clear"))
    check("Transfers: same label, colour, size, action",
        tr.contains("clear = Controls.textButton(a, a.getString(R.string.fl_tr_clear), R.color.cl_accent_text, Type.BUTTON_SM)") &&
            tr.contains("val before = FilesHub.transfers.clearFinished(sessionId)"))
    check("Transfers: shown only with finished jobs (unchanged)", tr.contains("clear.visibility = if (list.any { !it.isActive }) View.VISIBLE else View.GONE"))
    val fa = read(src, "ui/files/FilesActivity.kt")
    val i = fa.indexOf("val banner = StackRow(this)")
    val j = fa.indexOf("col.addView(rootBanner", i)
    check("root banner block found", i >= 0 && j > i)
    val blk = if (i >= 0 && j > i) fa.substring(i, j) else ""
    check("root banner: no line cap on the warning", !blk.contains("maxLines"))
    check("root banner: Leave root is the stackable action, same click",
        blk.contains("banner.stackable(Controls.textButton(this, getString(R.string.fl_root_leave), R.color.cl_access, Type.BUTTON_SM) { leaveRoot() })"))
    check("root banner: text column + polite live region kept", blk.contains("banner.texts(bannerCol, bannerText)") &&
        blk.contains("rootBanner.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE"))
    check("root banner: shown / hidden as before", fa.contains("rootBanner.visibility = if (asRoot && !dead) View.VISIBLE else View.GONE"))
}

// ------------------------------------------------------------------------------------------------ 9 glance-src
private fun glanceSrcCases(src: File) {
    group = "glance-src"
    val ga = read(src, "ui/glance/GlanceActivity.kt")
    val gn = fnBody(ga, "private fun glanceName(tv: TextView): TextView")
    check("glanceName found", gn.length > 300)
    check("glanceName: unchanged below 1.5×", gn.contains("if (!Ui.hugeText(this@GlanceActivity)) return@apply"))
    check("glanceName: GlanceCaption.twoLines decides on the real layout", gn.contains("GlanceCaption.twoLines(t, lineEnds(this, t, w))"))
    check("glanceName: else 1 line + MIDDLE ellipsis", gn.contains("android.text.TextUtils.TruncateAt.MIDDLE") && gn.contains("val lines = if (two) 2 else 1"))
    check("glanceName: re-decided only when width / text change", gn.contains("if (w > 0 && key != seen)"))
    val le = fnBody(ga, "private fun lineEnds(tv: TextView, t: CharSequence, w: Int): IntArray")
    check("lineEnds: the TextView's own break settings", le.contains("setBreakStrategy(tv.breakStrategy)") && le.contains("setHyphenationFrequency(tv.hyphenationFrequency)"))
    val cap = read(src, "ui/glance/GlanceCaption.kt")
    for ((f, s) in listOf("GlanceActivity.kt" to ga, "GlanceCaption.kt" to cap)) {
        check("$f: no zero-width / hidden break characters (SEC41-3)", listOf('\u200B', '\u200C', '\u200D', '\u2060', '\uFEFF', '\u00AD').none { s.indexOf(it) >= 0 } &&
            !s.contains("\\u200B") && !s.contains("\\u200b") && !s.contains("\\u2060"))
    }
    check("names still shown through Names.visible (SEC41-3)", ga.contains("private fun shown(s: String): String = Names.visible(s)") &&
        ga.contains("Controls.row(this, shown(unit), null)") && ga.contains("Controls.row(this, shown(c.name), null).sub(shown(c.image), mono = true)"))
    check("unit rows keep the full name in the TalkBack label", ga.contains("r.contentDescription = getString(R.string.p5g_unit_a11y, shown(unit))"))
    check("GlanceCaption stays pure", !Regex("^import android\\.", RegexOption.MULTILINE).containsMatchIn(cap))
}

// ------------------------------------------------------------------------------------------------ 10 registry-src (SEC43-1)
private fun registrySrcCases(src: File) {
    group = "registry-src"
    val reg = read(src, "service/SessionRegistry.kt")
    val pf = fnBody(reg, "fun passwordFor(")
    check("passwordFor found", pf.length > 1500)
    val f43 = "if (HostGoneGuard.isHeld(host.id) && hosts.get(host.id) == null) return answer"
    val f44 = "if (!HostGoneGuard.maySaveBack(host.id, saved = hosts.get(host.id) != null)) return answer"
    val cur = "val current = hosts.get(host.id)"
    // fix46b: the moved skip also skips a host switched to a key meanwhile (A6 tightening) — one `if`, one `return answer`.
    val mv = "if (PasswordSaveBack.moved(answeredFor = host, stored = current) ||"
    val sk = "PasswordSaveBack.switchedToKey(answeredFor = host, stored = current)) return answer"
    val put = "val ref = vault.putChars(VaultKind.PASSWORD, answer, label = host.displayName)"
    check("order: fix43 → fix44 → read once → moved / switched-to-key skip → vault entry",
        before(pf, f43, f44) && before(pf, f44, cur) && before(pf, cur, mv) && before(pf, mv, sk) && before(pf, sk, put))
    eq("one moved skip", count(pf, mv), 1)
    eq("one switched-to-key skip", count(pf, sk), 1)
    check("main branch: the stored entry (or the quick host) + the new sign-in",
        pf.contains("val base = current ?: host") && pf.contains("hosts.save(base.copy(auth = HostAuth.Password(ref)))"))
    check("main branch: the session snapshot gets the new sign-in only",
        pf.contains("synchronized(lock) { live.info = live.info.copy(host = live.info.host.copy(auth = HostAuth.Password(ref))) }"))
    check("main branch: the snapshot is no longer written back", !pf.contains("val updated = host.copy(") && !pf.contains("hosts.save(host.copy("))
    check("main branch: old = the stored entry's secret", pf.contains("old = (base.auth as? HostAuth.Password)?.secretRef"))
    check("hop branch (fix44) verbatim: re-read + drop", pf.contains("val stored = hosts.get(host.id)") &&
        pf.contains("if (stored == null) { vault.delete(ref); return answer }") && pf.contains("hosts.save(stored.copy(auth = HostAuth.Password(ref)))"))
    check("hop branch: old = the stored hop entry's secret", pf.contains("old = (stored.auth as? HostAuth.Password)?.secretRef"))
    check("the replaced secret is deleted (no orphan)", pf.contains("if (old != null && old != ref) vault.delete(old)") && pf.contains("val old: String?"))
    eq("return answer exits (fix43, fix44, fix46 moved, hop gone, end)", count(pf, "return answer"), 5)
    check("no `?: host` fallback on the hop (SEC42-1)", !pf.contains("(hosts.get(host.id) ?: host)"))
    val obj = fnBody(reg, "object PasswordSaveBack {")
    check("PasswordSaveBack: top level, outside HostGoneGuard", reg.indexOf("\nobject PasswordSaveBack {") in 0 until reg.indexOf("\nobject HostGoneGuard {"))
    // fix46b: `moved` itself still leaves the sign-in out (the auth check is switchedToKey's, below it).
    val mvFn = obj.substringAfter("fun moved(", "").substringBefore("/**")
    check("PasswordSaveBack: hostname, port, username, route", mvFn.contains("stored.hostname != answeredFor.hostname") && mvFn.contains("stored.port != answeredFor.port") &&
        mvFn.contains("stored.username != answeredFor.username") && mvFn.contains("stored.route != answeredFor.route") && !mvFn.contains("auth"))
    val skFn = obj.substringAfter("fun switchedToKey(", "")
    check("PasswordSaveBack.switchedToKey: stored is Key and the answered-for copy was not",
        skFn.contains("stored.auth is com.lulabs.consolu.core.model.HostAuth.Key") && skFn.contains("answeredFor.auth !is com.lulabs.consolu.core.model.HostAuth.Key"))
}

// ------------------------------------------------------------------------------------------------ 12 recent (fix46b, O43c-2)
private fun recentCases() {
    group = "recent"
    fun files(): RecentFiles {
        val r = RecentFiles()
        r.add("h-keep", "/etc/nginx/nginx.conf", 1_000L)
        r.add("h-gone", "/srv/app/.env.example", 2_000L, true)
        r.add("h-gone", "/home/u/notes.txt", 3_000L)
        r.add("quick-u@box.example", "/tmp/a.txt", 4_000L)
        r.add("h-undo", "/var/log/syslog", 5_000L)
        return r
    }
    val known = setOf("h-keep", "h-other")
    val held = { id: String -> id == "h-undo" }
    eq("orphans: only the deleted host (quick connect + Undo window kept)", RecentRules.orphans(files().hosts(), known, held), setOf("h-gone"))
    val r = files()
    check("prune: something dropped → true (caller saves)", RecentRules.prune(r, known, held))
    eq("prune: hosts left", r.hosts(), setOf("h-keep", "quick-u@box.example", "h-undo"))
    eq("prune: the deleted host's paths are gone from storage", r.encode().contains("/srv/app/.env.example") || r.encode().contains("notes.txt"), false)
    eq("prune: kept entries unchanged (root mode too)", r.entries("h-keep"), files().entries("h-keep"))
    check("prune: nothing to drop → false", !RecentRules.prune(r, known, held))
    val r2 = files()
    check("prune: host list unreadable (null) → nothing dropped", !RecentRules.prune(r2, null, held) && r2.hosts().size == 4)
    val r3 = files()
    check("prune: Undo window over (no longer held) → that host goes too", RecentRules.prune(r3, known) { false } && "h-undo" !in r3.hosts())
    val r4 = files()
    // 1.2.19 C53-B (rev-vc65b NIT-2): an empty host list prunes nothing now (the process after a damaged hosts.json was set
    // aside reads an empty list); a deleted last host's entries still go through HostUndo.finalize (checked below).
    check("prune: no saved hosts left (empty list) → nothing dropped (C53-B, rev-vc65b NIT-2)",
        !RecentRules.prune(r4, emptySet()) { false } && r4.hosts().size == 4)
    val rt = RecentFiles.decode(files().also { RecentRules.prune(it, known, held) }.encode())
    eq("prune survives encode/decode", rt.hosts(), setOf("h-keep", "quick-u@box.example", "h-undo"))
    eq("QUICK_PREFIX matches the registry's", RecentRules.QUICK_PREFIX, "quick-")
}

private fun recentSrcCases(src: File) {
    group = "recent-src"
    val hu = read(src, "ui/hosts/HostUndo.kt")
    val fin = fnBody(hu, "private fun finalize(id: String)")
    val clr = "com.lulabs.consolu.ui.edit.recent.RecentStore(act).clear(h.id)"
    check("HostUndo.finalize clears the host's Recent files", fin.contains(clr))
    check("…after the restored-meanwhile return and the release (the commit, not the Undo window)",
        before(fin, "if (Backend.stores(act).hosts.get(h.id) != null) { HostGoneGuard.release(h.id); return }", clr) &&
            before(fin, "HostGoneGuard.release(h.id) // after the sessions end", clr))
    val close = fnBody(hu, "private fun close(id: String)")
    check("HostUndo.close (Undo used) erases nothing", close.isNotEmpty() && !close.contains("RecentStore") && !close.contains("vault") && !close.contains("forget"))
    val rs = read(src, "ui/edit/recent/RecentStore.kt")
    val load = fnBody(rs, "private fun load(): RecentFiles")
    check("RecentStore.load prunes with the saved hosts + the Undo hold, and saves when it dropped something",
        load.contains("if (RecentRules.prune(r, knownHostIds(app), setAside, cleanRead, HostGoneGuard::isHeld)) save(r)")) // C53-B
    val kh = fnBody(rs, "fun knownHostIds(ctx: Context): Set<String>?")
    check("knownHostIds: null on a damaged / newer hosts file", kh.contains("hs.lastLoadProblem != null || hs.readOnlyReason != null) null"))
    val reg = read(src, "service/SessionRegistry.kt")
    check("HostGoneGuard.QUICK_PREFIX is \"quick-\" (RecentRules' copy)", reg.contains("const val QUICK_PREFIX = \"quick-\""))
    val bio = read(src, "data/BackupIo.kt")
    check("encrypted backups don't carry Recent files (finding, pinned)", !bio.contains("RecentStore") && !bio.contains("recent.v1") && !bio.contains("consolu_edit"))
}

// ------------------------------------------------------------------------------------------------ 13 tiles (N43-1)
// A monospace stand-in for the TextView line breaker (TextLines.ends on the device): a line may end after a space, between
// CJK characters, after '-' or '/'; a token wider than the line is broken between characters (as Android does). Character
// widths approximate the QA captures (Noto, 12.5 sp SemiBold label): Largest (24.5 dp) Latin 13.5, CJK 24.5, space
// 6.4 (「Terminal」 108 ≈ 105.1, 「Download」 108 ≈ 120.5, 「在此開終端機」 147); Default (12.5 dp) Latin 6.8, CJK 12.5, space 3.2.
private class Font(val latin: Float, val cjk: Float, val space: Float)
private val LARGEST = Font(13.5f, 24.5f, 6.4f)
private val DEFAULT = Font(6.8f, 12.5f, 3.2f)

private fun cw(c: Char, f: Font) = when { c == ' ' -> f.space; TileRules.cjk(c) -> f.cjk; else -> f.latin }

private fun wrapEnds(text: String, room: Float, f: Font): IntArray {
    val toks = ArrayList<IntArray>(); var s = 0
    for (i in text.indices) {
        val c = text[i]; val n = text.getOrNull(i + 1)
        val brk = n == null || c == ' ' || c == '-' || c == '/' || (n != ' ' && (TileRules.cjk(c) || TileRules.cjk(n)))
        if (brk) { toks.add(intArrayOf(s, i + 1)); s = i + 1 }
    }
    fun w(a: Int, b: Int, trim: Boolean): Float {
        var e = b; if (trim) while (e > a && text[e - 1] == ' ') e--
        var x = 0f; for (k in a until e) x += cw(text[k], f); return x
    }
    val ends = ArrayList<Int>(); var line = 0f
    for (tk in toks) {
        val tw = w(tk[0], tk[1], true)
        if (line > 0f && line + tw > room) { ends.add(tk[0]); line = 0f }
        if (tw > room) {
            var x = 0f
            for (k in tk[0] until tk[1]) { val c = cw(text[k], f); if (x > 0f && x + c > room && text[k] != ' ') { ends.add(k); x = 0f }; x += c }
            line = x
        } else line += w(tk[0], tk[1], false)
    }
    ends.add(text.length)
    return ends.toIntArray()
}

private val EN_TILES = listOf("Edit", "View", "Terminal here", "Download")
private val ZH_TILES = listOf("編輯", "檢視", "在此開終端機", "下載")

/** FileSheet: grid padding 12 + 12, tile padding 2 + 2 → label room (W − 24) / cols − 4. */
private fun tileCols(labels: List<String>, widthDp: Int, f: Font): Int =
    TileRules.pick(labels.size) { c -> labels.all { TileRules.whole(it, wrapEnds(it, (widthDp - 24f) / c - 4f, f)) } }

private fun tileCases() {
    group = "tiles"
    eq("MAX_LINES", TileRules.MAX_LINES, 3)
    eq("choices(4)", TileRules.choices(4), listOf(4, 2, 1))
    eq("choices(3)", TileRules.choices(3), listOf(3, 2, 1))
    eq("choices(2)", TileRules.choices(2), listOf(2, 1))
    eq("choices(1)", TileRules.choices(1), listOf(1))
    eq("choices(0)", TileRules.choices(0), listOf(1))
    eq("pick: none fits → 1", TileRules.pick(4) { false }, 1)
    eq("pick: first that fits (≤ 2)", TileRules.pick(4) { it <= 2 }, 2)
    eq("pick: all fit → all in one row", TileRules.pick(4) { true }, 4)
    eq("rows(4, 2)", TileRules.rows(4, 2), listOf(0..1, 2..3))
    eq("rows(3, 2): short last row", TileRules.rows(3, 2), listOf(0..1, 2..2))
    eq("rows(4, 4)", TileRules.rows(4, 4), listOf(0..3))
    eq("rows(4, 1)", TileRules.rows(4, 1).size, 4)
    eq("rows(4, 0) treated as 1 column", TileRules.rows(4, 0).size, 4)
    check("breakOk after a space", TileRules.breakOk("Terminal here", 9))
    check("breakOk mid-word is false (Term|inal)", !TileRules.breakOk("Terminal here", 4))
    check("breakOk between CJK characters (在此開 / 終端機)", TileRules.breakOk("在此開終端機", 3))
    check("breakOk after a hyphen", TileRules.breakOk("Save-as", 5))
    check("breakOk at 0 / at the end is false", !TileRules.breakOk("abc", 0) && !TileRules.breakOk("abc", 3))
    check("whole: Terminal / here", TileRules.whole("Terminal here", ends("Terminal here", "Terminal ", "here")))
    check("whole: Term / inal here is not", !TileRules.whole("Terminal here", ends("Terminal here", "Term", "inal here")))
    check("whole: Downl / oad is not", !TileRules.whole("Download", ends("Download", "Downl", "oad")))
    check("whole: 在此開 / 終端機 (CJK) is", TileRules.whole("在此開終端機", ends("在此開終端機", "在此開", "終端機")))
    check("whole: 4 lines > MAX_LINES is not", !TileRules.whole("a b c d", ends("a b c d", "a ", "b ", "c ", "d")))
    check("whole: a layout that stops short (dropped words) is not", !TileRules.whole("Terminal here", intArrayOf(9)))
    check("whole: empty text, no lines", TileRules.whole("", IntArray(0)) && !TileRules.whole("x", IntArray(0)))
    // vc43 (4 columns, 2 lines) reproduced: the mid-word breaks of the report
    val t4 = wrapEnds("Terminal here", 80f, LARGEST)
    check("vc43 EN Largest 360: 「Terminal here」 breaks inside 「Terminal」", t4.size >= 2 && t4[0] in 1..7, t4.joinToString())
    check("vc43 EN Largest 360: not whole at 2 lines", !TileRules.whole("Terminal here", t4, 2))
    check("vc43 EN Largest 360: 「Download」 breaks mid-word", !TileRules.whole("Download", wrapEnds("Download", 80f, LARGEST)))
    // fix46b decisions (sim46b: EN Largest → 2 columns at 360 and 393; Default and zh → 4)
    eq("EN Largest 360 → 2 columns", tileCols(EN_TILES, 360, LARGEST), 2)
    eq("EN Largest 393 → 2 columns", tileCols(EN_TILES, 393, LARGEST), 2)
    eq("EN Default 360 → 4 columns (as before)", tileCols(EN_TILES, 360, DEFAULT), 4)
    eq("EN Default 393 → 4 columns", tileCols(EN_TILES, 393, DEFAULT), 4)
    eq("zh Largest 360 → 4 columns (CJK may break between characters)", tileCols(ZH_TILES, 360, LARGEST), 4)
    eq("zh Largest 393 → 4 columns", tileCols(ZH_TILES, 393, LARGEST), 4)
    eq("zh Default 360 → 4 columns", tileCols(ZH_TILES, 360, DEFAULT), 4)
    val e2 = wrapEnds("Terminal here", (360 - 24f) / 2 - 4f, LARGEST)
    check("EN Largest 360, 2 columns: 「Terminal / here」 whole (≤ 3 lines, word breaks)", TileRules.whole("Terminal here", e2) && e2.size <= 2, e2.joinToString())
    val z4 = wrapEnds("在此開終端機", 80f, LARGEST)
    check("zh Largest 360, 4 columns: 「在此開終端機」 on 2 lines (the row's tiles are made equally tall)", z4.size == 2 && TileRules.whole("在此開終端機", z4), z4.joinToString())
    check("a word wider than one full row still yields 1 column (no crash)", tileCols(listOf("Supercalifragilistic"), 120, LARGEST) == 1)
}

// ------------------------------------------------------------------------------------------------ 14 nameline (F43b-1)
private fun nameCases() {
    group = "nameline"
    eq("separators = GlanceCaption's", NameLine.SEPARATORS, GlanceCaption.SEPARATORS)
    val b = NameLine.BUDGETS
    check("budgets start at the full width and shrink", b.isNotEmpty() && b[0] == 1f && (1 until b.size).all { b[it] < b[it - 1] } && b.all { it > 0f })
    val name = "consolu-very-long-config-name-sample.cnf"
    val zh = "$name・最新的在前"
    check("phone repro: 「…-confi / g-name…」 is not ok", !NameLine.ok(zh, 0, name.length, ends(zh, "consolu-very-long-confi", "g-name-sample.cnf・最新的在前")))
    check("a break right after '-' inside the name is ok", NameLine.ok(zh, 0, name.length, ends(zh, "consolu-very-long-", "config-name-sample.cnf・最新的在前")))
    check("a break after '.' inside the name is ok", NameLine.ok(zh, 0, name.length, ends(zh, "consolu-very-long-config-name-sample.", "cnf・最新的在前")))
    check("breaks outside the name are free (after 「・」, between CJK)", NameLine.ok("nginx.conf・最新的在前", 0, 10, ends("nginx.conf・最新的在前", "nginx.conf・最新", "的在前")))
    val en = "$name · newest first"
    check("EN: break at the name's end / after the space is ok", NameLine.ok(en, 0, name.length, ends(en, "$name ", "· newest first")))
    check("EN: two breaks inside, one mid-token → not ok", !NameLine.ok(en, 0, name.length, ends(en, "consolu-very-", "long-conf", "ig-name-sample.cnf · newest first")))
    check("one line is ok", NameLine.ok("nginx.conf · newest first", 0, 10, intArrayOf(25)))
    check("a layout that stops short is not ok", !NameLine.ok(zh, 0, name.length, intArrayOf(10)))
    check("no lines is not ok", !NameLine.ok(zh, 0, name.length, IntArray(0)))
    check("a name later in the text: mid-token break inside it is caught", !NameLine.ok("Backups of a.conf", 11, 17, ends("Backups of a.conf", "Backups of a.c", "onf")))
    val short = "consolu-ve\u2026mple.cnf"
    val cand = NameLine.replaceName(zh, 0, name.length, short)
    eq("replaceName", cand, "$short・最新的在前")
    check("middle-ellipsized name on line 1, the rest on line 2 → ok", NameLine.ok(cand, 0, short.length, ends(cand, "$short・", "最新的在前")))
    check("middle-ellipsized name broken after '…' → not ok (next budget)", !NameLine.ok(cand, 0, short.length, ends(cand, "consolu-ve\u2026", "mple.cnf・最新的在前")))
    check("breakOk at 0 / at the end is false", !NameLine.breakOk("a.b", 0) && !NameLine.breakOk("a.b", 3))
    check("no zero-width spaces in the rule", !NameLine.SEPARATORS.contains('\u200B'))
}

// ------------------------------------------------------------------------------------------------ 15 quickpeek (F43b-2)
private fun quickPeekCases() {
    group = "quickpeek"
    eq("PEEK", QuickRowRules.PEEK, 4)
    eq("peek(192.168.1.20)", QuickRowRules.peek("192.168.1.20"), "192.\u2026")
    eq("peek: short target whole", QuickRowRules.peek("abc"), "abc")
    eq("peek: exactly 4 whole", QuickRowRules.peek("abcd"), "abcd")
    eq("peek: 5 → 4 + …", QuickRowRules.peek("abcde"), "abcd\u2026")
    eq("peek: a surrogate pair is not split", QuickRowRules.peek("abc\uD83D\uDE00x"), "abc\uD83D\uDE00\u2026")
    eq("peek: a surrogate pair at the end stays whole", QuickRowRules.peek("abc\uD83D\uDE00"), "abc\uD83D\uDE00")
    eq("peek(n = 0)", QuickRowRules.peek("abc", 0), "\u2026")
    // sim46b, EN Largest 393 nl (typical Roboto): side-by-side text room 130.8 dp; 「Connect to」 126.4 dp; 「Connect to 192.…」 200.0
    check("fix46 (「Connect to」 only) stayed side by side → 「Connect …」 (the F43b-2 report)", !HeaderRules.stackWords(true, 130.8f, listOf(126.4f)))
    check("fix46b (peek) stacks there → the title gets the whole column", HeaderRules.stackWords(true, 130.8f, listOf(200.0f)))
    // zh Largest 393 nl: room 144.0; 「連線到」 79.5 (side: 「連線到 19…」); 「連線到 192.…」 161.3
    check("zh 393: fix46 side by side (「連線到 19…」)", !HeaderRules.stackWords(true, 144.0f, listOf(79.5f)))
    check("zh 393: fix46b stacks", HeaderRules.stackWords(true, 144.0f, listOf(161.3f)))
    // stacked, the peek fits the full column (360: W − 100 = 260 dp); the widest 「Connect to xxxx…」 over all 72 sim46b rows
    // (3 targets × EN/zh × 360/393 × 3 modes × 2 widths) is 256.9 dp
    check("stacked, the peek fits the 360 dp column (worst 256.9 ≤ 260)", 256.9f <= 360f - 100f)
}

// ------------------------------------------------------------------------------------------------ 16 kit46b-src (items 9–12)
private fun kit46bSrcCases(src: File) {
    group = "kit46b-src"
    val fs = read(src, "ui/files/FileSheet.kt")
    check("FileSheet: tiles in a TileGrid", fs.contains("val tiles = TileGrid(ctx)") && !fs.contains("val tiles = Ui.hbox(ctx)"))
    eq("FileSheet: the 4 tiles go through TileGrid.add", count(fs, "tiles.add(actionTile("), 4)
    check("FileSheet: no fixed-width tile params left", !fs.contains("tiles.addView("))
    check("FileSheet: label up to TileRules.MAX_LINES + END ellipsis (no 2-line cap)",
        fs.contains("maxLines = TileRules.MAX_LINES; ellipsize = android.text.TextUtils.TruncateAt.END") && !fs.contains("gravity = Gravity.CENTER; maxLines = 2"))
    check("FileSheet: actionTile returns the tile and its label", fs.contains("): Pair<View, TextView> {") && fs.contains("return box to labelV"))
    val tg = read(src, "ui/kit/TileGrid.kt")
    check("TileGrid: columns from TileRules.pick + TileRules.whole on TextLines.ends",
        tg.contains("TileRules.pick(cells.size)") && tg.contains("TileRules.whole(t, TextLines.ends(label, t, w))"))
    check("TileGrid: equal heights (tiles + filler cells MATCH_PARENT high, weight 1)",
        count(tg, "LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)") == 2 && tg.contains("Space(context)"))
    check("TileGrid: decided once per key, re-arranged only when the count changes", tg.contains("if (inner > 0 && k != key)") && tg.contains("if (n != cols) arrange(n)"))
    check("TileGrid: rows from TileRules.rows (reading order)", tg.contains("for (r in TileRules.rows(cells.size, n))"))
    val tl = read(src, "ui/kit/TextLines.kt")
    check("TextLines: the view's own paint / break strategy / hyphenation / spacing",
        tl.contains("tv.paint") && tl.contains("setBreakStrategy(tv.breakStrategy)") && tl.contains("setHyphenationFrequency(tv.hyphenationFrequency)") &&
            tl.contains("setLineSpacing(tv.lineSpacingExtra, tv.lineSpacingMultiplier)"))
    val tr = read(src, "ui/kit/TileRules.kt"); val nl = read(src, "ui/kit/NameLine.kt"); val qr = read(src, "ui/hosts/QuickRowRules.kt")
    for ((n, s) in listOf("TileRules" to tr, "NameLine" to nl, "QuickRowRules" to qr))
        check("$n stays pure (no android reference)", !Regex("android\\.[a-z]+\\.[A-Za-z]").containsMatchIn(s) && !Regex("^import android\\.", RegexOption.MULTILINE).containsMatchIn(s))
    val nf = read(src, "ui/kit/NameFit.kt")
    check("NameFit: full text first, then the name MIDDLE-ellipsized per budget, judged by NameLine.ok",
        nf.contains("if (NameLine.ok(full, at, at + name.length, TextLines.ends(tv, full, w))) return full") &&
            nf.contains("TextUtils.ellipsize(name, tv.paint, w * b, TextUtils.TruncateAt.MIDDLE)") && nf.contains("for (b in NameLine.BUDGETS)"))
    check("NameFit: TalkBack gets the full text", nf.contains("tv.contentDescription = full"))
    check("NameFit: re-decided per width only, text swapped (post) only when it differs",
        nf.contains("if (w > 0 && w != seen)") && nf.contains("if (tv.text?.toString() != pick) tv.post { tv.text = pick }"))
    check("no zero-width spaces in NameFit / NameLine", !nf.contains("\\u200B") && !nl.contains("\\u200B") && !nf.contains("\u200B") && !nl.contains("\u200B"))
    val stage = read(src, "ui/kit/Stage.kt")
    val header = fnBody(stage, "fun header(title: CharSequence, sub: CharSequence? = null, tile: View? = null, subName: String? = null): StackRow")
    check("Sheet.header: subName → NameFit.keep on the sub-line", header.contains("if (subV != null && sub != null && subName != null) NameFit.keep(subV, sub.toString(), subName)"))
    val bs = read(src, "ui/edit/save/BackupsSheet.kt")
    check("BackupsSheet: the name through Names.visible, passed as subName",
        bs.contains("val name = com.lulabs.consolu.ui.files.model.Names.visible(SaveRules.basename(opened.path))") && bs.contains("52, 18f, 26), subName = name)"))
    val hosts = read(src, "ui/hosts/HostsTab.kt")
    check("quickRow: QuickRowRules.peek(label) is the whole part", hosts.contains("whole(titleV to act.getString(R.string.cl_quick_connect_row, QuickRowRules.peek(label)))"))
    // item 10: the BAD pill rows (sim46b) use PairRow; the OK ones are untouched
    val pr = read(src, "ui/kit/PairRow.kt")
    check("PairRow: stacks on a mid-word break (FitRules.wordBreaksOnly) or an ellipsis",
        pr.contains("l.getEllipsisCount(n - 1) == 0 && FitRules.wordBreaksOnly(t, IntArray(n) { l.getLineEnd(it) })"))
    check("PairRow: never re-parents (no removeView / addView)", !pr.contains("removeView") && !pr.contains("addView("))
    check("PairRow: decided once per key; side-by-side params restored", pr.contains("if (k != key)") && pr.contains("lp.setMargins(s[1], s[2], s[3], s[4])"))
    val sn = read(src, "ui/snippets/SnippetSheets.kt")
    check("SnippetSheets: output footer (Copy output | Run again) is a PairRow", sn.contains("val row = com.lulabs.consolu.ui.kit.PairRow(c)\n        row.addView(copy, lp(0, WRAP, 1f).m(c, 0, 0, 8, 0))"))
    check("SnippetSheets: the fill footer (Insert | Run, math ok) is unchanged", sn.contains("val row = Ui.hbox(c)\n            row.addView(Controls.ghost(c, c.getString(R.string.p4p_insert))"))
    check("SelfTestSheet: Test again | Copy report is a PairRow", read(src, "ui/settings/SelfTestSheet.kt").contains("val btns = com.lulabs.consolu.ui.kit.PairRow(act)"))
    check("FilesActivity: pick bar is a PairRow", read(src, "ui/files/FilesActivity.kt").contains("pickActions = com.lulabs.consolu.ui.kit.PairRow(this).apply { visibility = View.GONE }"))
    val imp = read(src, "ui/importer/ImportFlow.kt")
    check("ImportFlow: Paste from clipboard | Preview in a PairRow in the footer",
        imp.contains("val pair = com.lulabs.consolu.ui.kit.PairRow(c)") && imp.contains("page.footer.addView(pair, lp(MATCH, WRAP))") && !imp.contains("page.footer.addView(pasteBtn"))
}

fun main() {
    val src = File(System.getProperty("fix46.src") ?: "app/src/main/java")
    val test = File(System.getProperty("fix46.test") ?: "test/jvm")
    stackCases()
    flipCases()
    glanceCases()
    keyCases()
    saveBackCases()
    kitSrcCases(src)
    hostsSrcCases(src)
    filesSrcCases(src)
    glanceSrcCases(src)
    registrySrcCases(src)
    recentCases()
    recentSrcCases(src)
    tileCases()
    nameCases()
    quickPeekCases()
    kit46bSrcCases(src)
    group = "fixtures"
    val nm = Regex("(?i)\\b(example-" + "owner|example-" + "assistant)\\b")
    val left = File(test, "fix46").walkTopDown().filter { it.isFile }.flatMap { f ->
        f.readLines().mapIndexedNotNull { i, l -> if (nm.containsMatchIn(l)) "${f.name}:${i + 1}" else null } }.toList()
    eq("no personal / agent name in test/jvm/fix46", left, emptyList<String>())
    for ((g, n) in groups) println("  $g: ${n[0]} pass, ${n[1]} fail")
    for (f in failures) println("FAIL $f")
    println("Fix46Test: $pass passed, $fail failed")
    if (fail > 0) System.exit(1)
}
