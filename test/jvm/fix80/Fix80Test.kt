// Lu Labs — Consolu 1.2.18 vc65, lane C52-B: fix80. Compiled with the four new pure files (ui/files/FilesPrefsRules.kt,
// ui/edit/{EditorBannerRules,BannerFit,ErrorJump}.kt) from the CURRENT tree (behaviour), while every shape check reads
// -Dfix80.src / -Dfix80.res (FIX80_SRC = the vc64 copy → the wiring and the pure files are absent → fail as counts).
// Groups:
//   prefs   — rev-vc64 NIT-2 + fix78e: a deleted host's `host.<id>` Files settings are never written back (FilesHub.savePrefs
//             → FilesPrefsRules.maySave: saved / held (Undo window) / quick connect / unreadable hosts file only) and the
//             startup sweep's orphan rule (never quick-, never held, nothing while the hosts file can't be read).
//   pshape  — the guard sits in FilesHub.savePrefs before the write (persistLast + Projects.save both go through it);
//             FilesHub.sweepOrphans once per process from Backend's init hooks.
//   banner  — EditorBannerRules.pick = the vc64 `when` on every one of the 5 × 2^9 inputs, except NIT-3 (FAILED with the
//             failure page up → no second Try again); the 3 buttons the test server can't raise (Reconnect not ready,
//             Try again on FAILED, Terminal here on a no-sudo block) by input.
//   bshape  — renderChrome maps every Pick to its showBanner call with the NAMED onAction (fix77) and the Phase → Conn
//             mapping; failState's Try again also retries a FAILED connection (NIT-3).
//   fit     — BannerFit.pieces + place with the widths tools/fix80_bannerfit.py measured (360 dp, 1.0× and 2.0×, EN + zh-TW).
//   fshape  — showBanner places through BannerFit (bannerTop2 first in row 2, row 2 vertical when stacked).
//   jump    — ErrorJump.at / outcome (Check syntax + Review & save's Go to line N).
//   jshape  — the Check syntax menu item (JSON/YAML/TOML only), no save/server call in it; Review page + blocked sheet wire
//             Go to line N; strings EN + zh-TW with matching formats.
package com.lulabs.consolu.fix80

import com.lulabs.consolu.ui.edit.BannerFit
import com.lulabs.consolu.ui.edit.EditorBannerRules
import com.lulabs.consolu.ui.edit.EditorBannerRules.Conn
import com.lulabs.consolu.ui.edit.EditorBannerRules.Pick
import com.lulabs.consolu.ui.edit.ErrorJump
import com.lulabs.consolu.ui.files.FilesPrefsRules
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

private fun read(src: File, rel: String): String = File(src, rel).let { if (it.isFile) it.readText() else "" }

private fun fnBody(text: String, sig: String): String {
    val s = text.indexOf(sig); if (s < 0) return ""
    val open = text.indexOf('{', s); if (open < 0) return ""
    var depth = 0; var i = open
    while (i < text.length) {
        val ch = text[i]
        if (ch == '{') depth++ else if (ch == '}' && --depth == 0) return text.substring(s, i + 1)
        i++
    }
    return text.substring(s)
}

private fun order(body: String, a: String, b: String): Boolean { val i = body.indexOf(a); val j = body.indexOf(b); return i >= 0 && j > i }

// ------------------------------------------------------------------------------------------------ prefs
private fun prefs() {
    group = "prefs"
    val known = setOf("h-1", "h-2")
    val held = { id: String -> id == "h-held" }
    // C52-B2: quick = HostGoneGuard.isQuick (only ids ConnectFlow.quickConnect marked), not the "quick-" prefix.
    val quick = { id: String -> id == "quick-abc" }
    check("a saved host may save", FilesPrefsRules.maySave("h-1", known, held, quick))
    check("a deleted host (Undo over) may NOT save — the persistLast-on-onPause path", !FilesPrefsRules.maySave("h-gone", known, held, quick))
    check("a host in its Undo window may save (Undo brings it back)", FilesPrefsRules.maySave("h-held", known, held, quick))
    check("a quick connect's host may save (never in the store)", FilesPrefsRules.maySave("quick-abc", known, held, quick))
    check("hosts file unreadable (known null) → never refused", FilesPrefsRules.maySave("h-gone", null, held, quick))
    check("B2: a DELETED saved host whose id starts with quick- (not marked quick) may NOT save", !FilesPrefsRules.maySave("quick-saved1", known, held, quick))
    check("B2: a SAVED host whose id starts with quick- may save (as a saved host)", FilesPrefsRules.maySave("quick-saved1", known + "quick-saved1", held, quick))
    check("B2: a held quick-… saved host may save (Undo window)", FilesPrefsRules.maySave("quick-saved1", known, { it == "quick-saved1" }, quick))
    val keys = listOf("host.h-1", "host.h-gone", "host.quick-x", "host.h-held", "host.", "other.key", "host.h-gone2", "lastTab")
    check("orphans = deleted hosts' keys only", FilesPrefsRules.orphanIds(keys, known, held) == listOf("h-gone", "h-gone2"),
        FilesPrefsRules.orphanIds(keys, known, held).toString())
    check("orphans with clean read + no set-aside copy passed explicitly = the same", FilesPrefsRules.orphanIds(keys, known, held, setAside = false, cleanRead = true) == listOf("h-gone", "h-gone2"))
    check("no sweep while the hosts file can't be read", FilesPrefsRules.orphanIds(keys, null, held).isEmpty())
    // C52-B2 (rev-vc65 NIT-2): replaces vc65-pre-b2's "empty store: every non-quick, non-held key is an orphan".
    check("B2: empty host list (the start after a damaged hosts.json was set aside) → nothing swept", FilesPrefsRules.orphanIds(keys, emptySet(), held).isEmpty(),
        FilesPrefsRules.orphanIds(keys, emptySet(), held).toString())
    check("B2: a hosts.json.corrupt-* copy exists → nothing swept (even with hosts re-added)", FilesPrefsRules.orphanIds(keys, known, held, setAside = true, cleanRead = true).isEmpty())
    check("B2: not a clean read → nothing swept", FilesPrefsRules.orphanIds(keys, known, held, setAside = false, cleanRead = false).isEmpty())
    check("B2: maySweep truth table (8 rows + null)", FilesPrefsRules.maySweep(known, false, true) &&
        !FilesPrefsRules.maySweep(known, true, true) && !FilesPrefsRules.maySweep(known, false, false) && !FilesPrefsRules.maySweep(known, true, false) &&
        !FilesPrefsRules.maySweep(emptySet(), false, true) && !FilesPrefsRules.maySweep(emptySet(), true, true) &&
        !FilesPrefsRules.maySweep(emptySet(), false, false) && !FilesPrefsRules.maySweep(emptySet(), true, false) && !FilesPrefsRules.maySweep(null, false, true))
    check("B2: hasSetAside finds hosts.json.corrupt-<millis>", FilesPrefsRules.hasSetAside(listOf("keys.json", "hosts.json.corrupt-1763700000000", "hosts.json"), "hosts.json"))
    check("B2: hasSetAside ignores other files' set-aside copies + the live file", !FilesPrefsRules.hasSetAside(listOf("keys.json.corrupt-1", "hosts.json", "hosts.json.tmp", "xhosts.json.corrupt-1"), "hosts.json"))
    check("B2: hasSetAside on an empty folder", !FilesPrefsRules.hasSetAside(emptyList(), "hosts.json"))
    check("B2: set-aside infix = StoreBase's", FilesPrefsRules.CORRUPT_INFIX == ".corrupt-")
    check("key prefix = FilesHub.prefsKey's", FilesPrefsRules.KEY_PREFIX == "host.")
    check("quick prefix = the app's", FilesPrefsRules.QUICK_PREFIX == "quick-")
}

private fun pshape(src: File) {
    group = "pshape"
    check("FilesPrefsRules.kt present", read(src, "com/lulabs/consolu/ui/files/FilesPrefsRules.kt").isNotEmpty())
    val fh = read(src, "com/lulabs/consolu/ui/files/FilesHub.kt")
    val sp = fnBody(fh, "fun savePrefs(ctx: Context, hostId: String, p: HostPrefs)")
    check("savePrefs: guarded by maySave", sp.contains("FilesPrefsRules.maySave(hostId, com.lulabs.consolu.ui.edit.recent.RecentStore.knownHostIds(ctx)"))
    check("savePrefs: … with HostGoneGuard.isHeld + (B2) HostGoneGuard.isQuick", sp.contains("com.lulabs.consolu.service.HostGoneGuard::isHeld, com.lulabs.consolu.service.HostGoneGuard::isQuick)) return"))
    check("B2: savePrefs has no bare quick- prefix test", !sp.contains("startsWith(") && !sp.contains("QUICK_PREFIX"))
    val rules = read(src, "com/lulabs/consolu/ui/files/FilesPrefsRules.kt")
    check("B2: maySave takes quick as a parameter, no prefix test", rules.substringAfter("fun maySave(", "").substringBefore("fun hasSetAside(").let { it.contains("quick: (String) -> Boolean") && it.contains("known == null || quick(hostId) ||") && !it.contains("startsWith") })
    check("savePrefs: the guard before the write", order(sp, "FilesPrefsRules.maySave(", ".putString(prefsKey(hostId), p.encode())"))
    val sw = fnBody(fh, "fun sweepOrphans(ctx: Context)")
    check("sweepOrphans exists", sw.isNotEmpty())
    check("sweepOrphans: once per process", order(sw, "if (swept) return", "swept = true") && order(sw, "swept = true", "getSharedPreferences(PREFS"))
    check("sweepOrphans: the orphan rule + reliable host ids + held", sw.contains("FilesPrefsRules.orphanIds(sp.all.keys, known,") &&
        sw.contains("val known = com.lulabs.consolu.ui.edit.recent.RecentStore.knownHostIds(ctx)") &&
        sw.contains("HostGoneGuard::isHeld"))
    check("B2: sweepOrphans passes setAside + cleanRead", sw.contains("setAside = setAside, cleanRead = cleanRead)"))
    check("B2: setAside = a hosts.json.corrupt-* copy in the hosts file's folder", sw.contains("FilesPrefsRules.hasSetAside(hostsFile.parentFile?.list()?.toList() ?: emptyList(), hostsFile.name)") &&
        sw.contains("val hostsFile = hs.file") && sw.contains("val hs = com.lulabs.consolu.ui.port.Backend.stores(ctx).hosts"))
    check("B2: cleanRead = no load problem, not read-only, the file is there", sw.contains("val cleanRead = hs.lastLoadProblem == null && hs.readOnlyReason == null && hostsFile.isFile"))
    check("B2: known read before the store's flags (the load happens in knownHostIds)", order(sw, "val known = ", "val cleanRead = "))
    check("B2: the rule refuses an empty list (maySweep)", fnBody(rules, "fun maySweep(").contains("known != null && known.isNotEmpty() && !setAside && cleanRead") &&
        fnBody(rules, "fun orphanIds(").contains("if (known == null || !maySweep(known, setAside, cleanRead)) return emptyList()"))
    check("B2: StoreBase still sets aside as <name>.corrupt-<millis>", read(src, "com/lulabs/consolu/data/StoreBase.kt").contains("File(file.parentFile, file.name + \".corrupt-\" + System.currentTimeMillis())"))
    check("B2: AppStores' hosts file is hosts.json", read(src, "com/lulabs/consolu/data/AppStores.kt").contains("val hosts = HostStore(File(dir, \"hosts.json\"), notifier)"))
    check("sweepOrphans: removes exactly prefsKey(id)", sw.contains("for (id in gone) e.remove(prefsKey(id))"))
    check("sweepOrphans: never throws", sw.contains("} catch (_: Throwable) { }"))
    val be = read(src, "com/lulabs/consolu/ui/port/Backend.kt")
    check("Backend init: sweep after the drafts sweep", order(be, "Drafts.sweepAtStart(app!!)", "com.lulabs.consolu.ui.files.FilesHub.sweepOrphans(app!!)"))
    val fa = read(src, "com/lulabs/consolu/ui/files/FilesActivity.kt")
    check("persistLast still writes through FilesHub.savePrefs (so the guard covers onPause)", fnBody(fa, "private fun persistLast()").contains("FilesHub.savePrefs(this, id, prefs)"))
    check("onPause → persistLast", fa.contains("override fun onPause() { super.onPause(); lifecycleResumed = false; persistLast() }"))
    check("Projects.save writes through FilesHub.savePrefs", read(src, "com/lulabs/consolu/ui/files/Projects.kt").contains("FilesHub.savePrefs(ctx, hostId, p)"))
    check("no other SharedPreferences write of host.<id>", Regex("""putString\(\s*"host\.""").find(fh) == null)
    check("knownHostIds = null when the hosts file is unreliable", read(src, "com/lulabs/consolu/ui/edit/recent/RecentStore.kt")
        .contains("if (hs.lastLoadProblem != null || hs.readOnlyReason != null) null else all.mapTo(HashSet()) { it.id }"))
    // C52-B2 (D04_ROOT4 recommendation): reopenShell logs ConsoluConn events (behaviour pinned in core SessionLeaseTest).
    val ro = fnBody(read(src, "com/lulabs/consolu/service/SessionRegistry.kt"), "private fun reopenShell(live: Live)")
    check("B2: reopenShell logs start / failed / dropped / ok", order(ro, "event(live, \"shell reopen start\")", "conn.openShell(") &&
        ro.contains("event(live, \"shell reopen failed \${e.javaClass.simpleName}\")") && ro.contains("event(live, \"shell reopen dropped (session moved on)\")") &&
        order(ro, "event(live, \"shell reopen ok\")", "notifier.post(Runnable { for (l in listeners) l.onShellReady(sid, t) })"))
}

// ------------------------------------------------------------------------------------------------ banner
/** The vc64 renderChrome `when`, transcribed condition by condition (EditorActivity.kt vc64 :2281-2322). */
private fun legacy(i: EditorBannerRules.In): Pick = when {
    i.opened && i.conn == Conn.LOST -> Pick.LOST
    i.opened && (i.conn == Conn.ENDED || i.conn == Conn.NONE) -> if (i.inited) Pick.ENDED else Pick.ENDED_NOT_READY
    i.opened && i.conn != Conn.NONE && i.conn == Conn.FAILED -> Pick.FAILED
    i.opened && i.editable && i.inited && i.drift -> Pick.DRIFT
    i.opened && i.editable && i.inited && i.draft -> Pick.DRAFT
    i.opened && i.lossy -> Pick.LOSSY
    i.opened && i.editable && !i.editing && i.writeBlock -> Pick.WRITE_BLOCK
    else -> Pick.NONE
}

private fun inp(opened: Boolean = true, conn: Conn = Conn.OTHER, inited: Boolean = true, editable: Boolean = true, editing: Boolean = false,
                drift: Boolean = false, draft: Boolean = false, lossy: Boolean = false, writeBlock: Boolean = false, openError: Boolean = false) =
    EditorBannerRules.In(opened, conn, inited, editable, editing, drift, draft, lossy, writeBlock, openError)

private fun banner() {
    group = "banner"
    // the 3 buttons the bed can't raise, by input
    val nr = EditorBannerRules.pick(inp(conn = Conn.ENDED, inited = false))
    check("ended before the page is ready → Reconnect alone", nr == Pick.ENDED_NOT_READY && nr.buttons == listOf(EditorBannerRules.Btn.RECONNECT), "$nr")
    check("no connection object + not ready → Reconnect alone", EditorBannerRules.pick(inp(conn = Conn.NONE, inited = false)) == Pick.ENDED_NOT_READY)
    check("ended, page ready → Reconnect + Copy all", EditorBannerRules.pick(inp(conn = Conn.ENDED)).buttons == listOf(EditorBannerRules.Btn.RECONNECT, EditorBannerRules.Btn.COPY_ALL))
    val f = EditorBannerRules.pick(inp(conn = Conn.FAILED))
    check("FAILED → Try again", f == Pick.FAILED && f.buttons == listOf(EditorBannerRules.Btn.RETRY), "$f")
    check("FAILED while still opening the page (not inited) → Try again too", EditorBannerRules.pick(inp(conn = Conn.FAILED, inited = false)) == Pick.FAILED)
    val n3 = EditorBannerRules.pick(inp(conn = Conn.FAILED, openError = true))
    check("NIT-3: FAILED + the failure page up → the reason, no second Try again", n3 == Pick.FAILED_NO_BUTTON && n3.buttons.isEmpty(), "$n3")
    val wb = EditorBannerRules.pick(inp(writeBlock = true))
    check("no-sudo write block (read-only view) → Terminal here", wb == Pick.WRITE_BLOCK && wb.buttons == listOf(EditorBannerRules.Btn.TERMINAL_HERE), "$wb")
    check("write block while editing → no banner", EditorBannerRules.pick(inp(writeBlock = true, editing = true)) == Pick.NONE)
    check("write block on a read-only file (not editable) → no banner", EditorBannerRules.pick(inp(writeBlock = true, editable = false)) == Pick.NONE)
    // order
    check("LOST beats everything", EditorBannerRules.pick(inp(conn = Conn.LOST, drift = true, draft = true, lossy = true, writeBlock = true, openError = true)) == Pick.LOST)
    check("FAILED beats drift / draft", EditorBannerRules.pick(inp(conn = Conn.FAILED, drift = true, draft = true)) == Pick.FAILED)
    check("drift beats a kept draft", EditorBannerRules.pick(inp(drift = true, draft = true)) == Pick.DRIFT)
    check("draft beats lossy / write block", EditorBannerRules.pick(inp(draft = true, lossy = true, writeBlock = true)) == Pick.DRAFT)
    check("not opened → never a banner", Conn.values().all { c -> EditorBannerRules.pick(inp(opened = false, conn = c, writeBlock = true, drift = true)) == Pick.NONE })
    // exhaustive vs the vc64 `when`: identical except NIT-3
    var same = 0; var nit3 = 0; val diff = ArrayList<String>()
    for (c in Conn.values()) for (m in 0 until 512) {
        val b = { k: Int -> (m shr k) and 1 == 1 }
        val i = inp(b(0), c, b(1), b(2), b(3), b(4), b(5), b(6), b(7), b(8))
        val now = EditorBannerRules.pick(i); val old = legacy(i)
        when {
            now == old -> same++
            old == Pick.FAILED && now == Pick.FAILED_NO_BUTTON && i.openError -> nit3++
            else -> if (diff.size < 5) diff += "$c/$m old=$old now=$now"
        }
    }
    check("exhaustive: 2560 inputs = the vc64 order except NIT-3", same + nit3 == 2560 && diff.isEmpty(), "same $same nit3 $nit3 diff $diff")
    check("exhaustive: NIT-3 changes exactly the FAILED + open-error inputs (2^7 = 128)", nit3 == 128, "nit3 $nit3")
    check("every Pick reachable", Pick.values().all { p -> Conn.values().any { c -> (0 until 512).any { m ->
        val b = { k: Int -> (m shr k) and 1 == 1 }; EditorBannerRules.pick(inp(b(0), c, b(1), b(2), b(3), b(4), b(5), b(6), b(7), b(8))) == p } } })
}

private fun branch(chrome: String, p: Pick): String {
    val key = "EditorBannerRules.Pick.${p.name} ->"
    val i = chrome.indexOf(key); if (i < 0) return ""
    val j = chrome.indexOf("EditorBannerRules.Pick.", i + key.length).let { if (it < 0) chrome.length else it }
    return chrome.substring(i, j)
}

private fun bshape(src: File) {
    group = "bshape"
    val ea = read(src, "com/lulabs/consolu/ui/edit/EditorActivity.kt")
    check("EditorBannerRules.kt present", read(src, "com/lulabs/consolu/ui/edit/EditorBannerRules.kt").isNotEmpty())
    val chrome = fnBody(ea, "private fun renderChrome()")
    check("renderChrome asks EditorBannerRules.pick", chrome.contains("val pick = EditorBannerRules.pick(EditorBannerRules.In(opened = opened, conn = conn,"))
    check("Phase → Conn: null / LOST / ENDED / FAILED / other", chrome.contains("c == null -> EditorBannerRules.Conn.NONE") &&
        chrome.contains("c.phase == FilesHub.Phase.LOST -> EditorBannerRules.Conn.LOST") && chrome.contains("c.phase == FilesHub.Phase.ENDED -> EditorBannerRules.Conn.ENDED") &&
        chrome.contains("c.phase == FilesHub.Phase.FAILED -> EditorBannerRules.Conn.FAILED") && chrome.contains("else -> EditorBannerRules.Conn.OTHER"))
    check("inputs: the screen's state", chrome.contains("drift = ui.drift != null, draft = draftBanner != DraftBanner.HIDDEN, lossy = ui.lossy") &&
        chrome.contains("writeBlock = ui.writeBlock != null, openError = ui.openError != null"))
    check("every Pick has its branch (exhaustive mapping)", Pick.values().all { branch(chrome, it).isNotEmpty() }, Pick.values().filter { branch(chrome, it).isEmpty() }.toString())
    check("ENDED_NOT_READY: Reconnect as onAction", branch(chrome, Pick.ENDED_NOT_READY).contains("action = getString(R.string.cl_reconnect), onAction = { reconnect() })"))
    check("ENDED: Reconnect + Copy all named", branch(chrome, Pick.ENDED).contains("action = getString(R.string.cl_reconnect), onAction = { reconnect() },") &&
        branch(chrome, Pick.ENDED).contains("alt = getString(R.string.ed_copy_all), onAlt = { copyAll() })"))
    check("FAILED: Try again → FilesHub.retry(c) as onAction", branch(chrome, Pick.FAILED).contains("action = getString(R.string.cl_retry), onAction = { FilesHub.retry(c) })"))
    check("FAILED_NO_BUTTON: no action", branch(chrome, Pick.FAILED_NO_BUTTON).let { it.contains("showBanner(") && !it.contains("action =") })
    check("WRITE_BLOCK: Terminal here as onAction", branch(chrome, Pick.WRITE_BLOCK).contains("action = getString(R.string.ed_terminal_here), onAction = { WorkspaceEntry.openTerminalAt(this, session.sessionId, dirName(session.path)) })"))
    check("DRIFT → showDriftBanner", branch(chrome, Pick.DRIFT).contains("showDriftBanner(ui.drift!!)"))
    check("NONE hides the banner", branch(chrome, Pick.NONE).contains("banner.visibility = View.GONE"))
    check("no trailing-lambda showBanner in renderChrome", Regex("""showBanner\([^()]*(\([^()]*\)[^()]*)*\)\s*\{""").find(chrome) == null)
    val fs = fnBody(ea, "private fun failState(msg: String)").ifEmpty { ea.substringAfter("private fun failState(msg: String)", "").take(900) }
    check("NIT-3: failState's Try again also retries a FAILED connection", fs.contains("if (c.phase == FilesHub.Phase.FAILED) FilesHub.retry(c)"))
}

// ------------------------------------------------------------------------------------------------ fit
private class Fx(val id: String, val lang: String, val scale: String, val widest: Float, val top: Float, val row2: List<Float>)

/** dp widths from tools/fix80_bannerfit.py (Noto Sans / Noto Sans CJK TC, BODY_SM 13.5 sp, BUTTON_SM 13 sp bold + 24 dp). */
private val FX = listOf(
    Fx("drift-changed", "en", "1.0", 57.0f, 92.6f, listOf(82.8f, 68.4f)),
    Fx("drift-changed", "en", "2.0", 114.0f, 161.1f, listOf(141.5f, 112.7f)),
    Fx("drift-changed", "zh-TW", "1.0", 13.5f, 76.0f, listOf(50.0f, 76.0f)),
    Fx("drift-changed", "zh-TW", "2.0", 27.0f, 128.0f, listOf(76.0f, 128.0f)),
    Fx("drift-removed", "en", "2.0", 86.6f, 161.1f, listOf()),
    Fx("drift-removed", "zh-TW", "2.0", 27.0f, 128.0f, listOf()),
    Fx("ended-ready", "en", "2.0", 127.0f, 0f, listOf(126.2f, 160.2f)),
    Fx("ended-notready", "en", "1.0", 63.5f, 92.1f, listOf()),
    Fx("ended-notready", "en", "2.0", 127.0f, 160.2f, listOf()),
    Fx("ended-notready", "zh-TW", "2.0", 92.6f, 128.0f, listOf()),
    Fx("failed", "en", "1.0", 73.6f, 84.6f, listOf()),
    Fx("failed", "en", "2.0", 147.2f, 145.3f, listOf()),
    Fx("failed", "zh-TW", "2.0", 27.0f, 128.0f, listOf()),
    Fx("nosudo-root", "en", "1.0", 65.1f, 115.4f, listOf()),
    Fx("nosudo-root", "en", "2.0", 130.2f, 206.8f, listOf()),
    Fx("nosudo-root", "zh-TW", "1.0", 31.3f, 102.0f, listOf()),
    Fx("nosudo-root", "zh-TW", "2.0", 62.6f, 180.0f, listOf()),
    Fx("draft-found", "en", "2.0", 110.1f, 0f, listOf(121.4f, 124.0f)),
)

private fun fit() {
    group = "fit"
    check("pieces: English words", BannerFit.pieces("Changed on the  server.") == listOf("Changed", "on", "the", "server."))
    check("pieces: each CJK char on its own", BannerFit.pieces("伺服器上") == listOf("伺", "服", "器", "上"))
    check("pieces: mixed", BannerFit.pieces("與 web-01 的工作") == listOf("與", "web-01", "的", "工", "作"))
    check("pieces: CJK punctuation splits", BannerFit.pieces("root，而") == listOf("root", "，", "而"))
    val avail = 360f - 38f; val lead = 28f
    fun p(f: Fx) = BannerFit.place(avail, lead, f.widest, f.top, f.row2)
    // default text size: nothing moves (the vc64 layout)
    for (f in FX.filter { it.scale == "1.0" }) check("1.0× ${f.id} ${f.lang}: row-1 button stays, row 2 side by side", p(f).let { it.topOnRow1 && !it.row2Stacked }, "${p(f)}")
    // the vc64 broken-word case and the tight ones move down at 2.0×
    check("2.0× no-sudo EN: Terminal here moves to row 2 (vc64 left the text 87 dp for a 130 dp word)", !p(FX.first { it.id == "nosudo-root" && it.lang == "en" && it.scale == "2.0" }).topOnRow1)
    check("2.0× failed EN: Try again moves (vc64: 149 dp column for a 147 dp word)", !p(FX.first { it.id == "failed" && it.lang == "en" && it.scale == "2.0" }).topOnRow1)
    check("2.0× not-ready EN: Reconnect moves", !p(FX.first { it.id == "ended-notready" && it.lang == "en" && it.scale == "2.0" }).topOnRow1)
    val dc = p(FX.first { it.id == "drift-changed" && it.lang == "en" && it.scale == "2.0" })
    check("2.0× drift EN: Keep mine moves and the 3 buttons stack (161 + 142 + 113 > 322)", !dc.topOnRow1 && dc.row2Stacked, "$dc")
    check("2.0× drift zh-TW: 保留我的 stays beside the text, row 2 side by side", p(FX.first { it.id == "drift-changed" && it.lang == "zh-TW" && it.scale == "2.0" }).let { it.topOnRow1 && !it.row2Stacked })
    check("2.0× no-sudo zh-TW: 在此開終端機 moves (text would keep 114 dp < 161 dp)", !p(FX.first { it.id == "nosudo-root" && it.lang == "zh-TW" && it.scale == "2.0" }).topOnRow1)
    check("2.0× ended EN (Copy all + Reconnect = 286 dp ≤ 322) side by side", !p(FX.first { it.id == "ended-ready" && it.scale == "2.0" }).row2Stacked)
    // invariants over every fixture and a grid
    for (f in FX) {
        val pl = p(f)
        val col = avail - lead - (if (pl.topOnRow1) f.top else 0f)
        check("${f.scale} ${f.id} ${f.lang}: no broken word (column ${col.toInt()} ≥ widest ${f.widest.toInt()})", col >= f.widest)
        val row = if (pl.topOnRow1) f.row2 else listOf(f.top) + f.row2
        check("${f.scale} ${f.id} ${f.lang}: row 2 fits (side ≤ row, or stacked)", pl.row2Stacked || row.sum() <= avail)
    }
    var grid = 0; var bad = 0
    for (w in listOf(200f, 280f, 322f, 373f, 500f)) for (wd in 0..200 step 20) for (t in 0..260 step 20) for (a in 0..200 step 50) {
        val pl = BannerFit.place(w, lead, wd.toFloat(), t.toFloat(), if (a == 0) emptyList() else listOf(a.toFloat(), (a + 10).toFloat()))
        grid++
        if (pl.topOnRow1 && t > 0 && w - lead - t < maxOf(wd.toFloat(), w * BannerFit.MIN_TEXT_SHARE)) bad++
    }
    check("grid ($grid cases): a row-1 button never leaves the text < max(widest, half the row)", bad == 0, "bad $bad")
}

private fun fshape(src: File) {
    group = "fshape"
    val ea = read(src, "com/lulabs/consolu/ui/edit/EditorActivity.kt")
    check("BannerFit.kt present", read(src, "com/lulabs/consolu/ui/edit/BannerFit.kt").isNotEmpty())
    val sb = fnBody(ea, "private fun showBanner(")
    check("showBanner places through bannerPlace (BannerFit)", sb.contains("val fit = bannerPlace(text, busy || icon != 0, topLabel,"))
    check("the row-1 button only when it fits", sb.contains("if (topLabel != null && topClick != null && fit.topOnRow1)"))
    check("… else first in row 2 (bannerTop2)", sb.contains("if (topLabel != null && topClick != null && !fit.topOnRow1)") && sb.contains("bannerTop2.setOnClickListener { topClick() }"))
    check("row 2 stacks vertically when it doesn't fit", sb.contains("bannerRow2.orientation = if (fit.row2Stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL"))
    check("the one-button branch still needs action + onAction", sb.contains("else if (action != null && onAction != null) action else null"))
    val bp = fnBody(ea, "private fun bannerPlace(")
    check("bannerPlace: measured with the TextViews' own paints", bp.contains("bannerText.paint.measureText(it)") && bp.contains("tv.paint.measureText(s) + tv.paddingLeft + tv.paddingRight"))
    check("bannerPlace: the banner's content width (margins 10 + 10, its padding)", bp.contains("dp(this, 10 + 10) - banner.paddingLeft - banner.paddingRight"))
    check("bannerTop2 is row 2's first child", order(ea, "bannerRow2.addView(bannerTop2, lp(WRAP, WRAP))", "bannerRow2.addView(bannerAlt, lp(WRAP, WRAP))"))
}

// ------------------------------------------------------------------------------------------------ jump
private fun jump() {
    group = "jump"
    check("passed → no jump", ErrorJump.at(true, 5, 3, 10) == null)
    check("didn't run → no jump", ErrorJump.at(null, 5, 3, 10) == null)
    check("no line → no jump", ErrorJump.at(false, 0, 0, 10) == null)
    check("line + column", ErrorJump.at(false, 12, 4, 20) == ErrorJump.At(12, 4))
    check("unknown column → 1", ErrorJump.at(false, 12, 0, 20) == ErrorJump.At(12, 1))
    check("past the last line → the last line, column 1", ErrorJump.at(false, 30, 4, 20) == ErrorJump.At(20, 1))
    check("unknown line count → as given (the page clamps)", ErrorJump.at(false, 7, 2, 0) == ErrorJump.At(7, 2))
    check("outcome: not run / ok / at a line / no line", ErrorJump.outcome(null, 0) == ErrorJump.Outcome.NOT_RUN && ErrorJump.outcome(true, 3) == ErrorJump.Outcome.OK &&
        ErrorJump.outcome(false, 3) == ErrorJump.Outcome.FAILED_AT && ErrorJump.outcome(false, 0) == ErrorJump.Outcome.FAILED)
}

private fun jshape(src: File, res: File) {
    group = "jshape"
    val ea = read(src, "com/lulabs/consolu/ui/edit/EditorActivity.kt")
    check("ErrorJump.kt present", read(src, "com/lulabs/consolu/ui/edit/ErrorJump.kt").isNotEmpty())
    val menu = fnBody(ea, "private fun showMenu()")
    check("menu: Check syntax only for JSON / YAML / TOML text", menu.contains("if (opened && session.opened.decoded is Decoded.Text && localFormat(\"\") != null)") &&
        order(menu, "localFormat(\"\") != null)", "getString(R.string.ed_check_syntax), enabled = ui.pageReady) { checkSyntax() }"))
    val cs = fnBody(ea, "private fun checkSyntax()")
    check("checkSyntax: the bundle's own parser on the current text", order(cs, "bridge.getText {", "bridge.check(fmt.name.lowercase())"))
    check("checkSyntax: nothing saved, nothing sent to the server", cs.isNotEmpty() && !cs.contains(".io(") && !cs.contains("engine") && !cs.contains("SaveFlow") && !cs.contains(".save("))
    check("checkSyntax: drops a late answer for another tab", cs.contains("if (isDestroyed || t !== active) return@check"))
    check("checkSyntax: Go to line on a failure with a line", cs.contains("stage.snack(msg, getString(R.string.ed_goto), durationMs = CHECK_SNACK_MS, onAction = { inTab(t) { goToError(at) } })"))
    check("checkSyntax: the YAML tab message as in Review", cs.contains("YamlTabs.explains(fmt, r.ok, r.line, text)"))
    val gt = fnBody(ea, "private fun goToError(at: ErrorJump.At)")
    check("goToError: line + column, only on the shown, ready tab", gt.contains("if (isDestroyed || cur !== active || !ui.inited || !pageReady) return") && gt.contains("bridge.gotoLine(at.line, at.col)"))
    check("goToError: edit mode keeps Go to line's quiet focus (RC19-P02)", order(gt, "EditorBack.gotoQuietFocus(ui.editing)", "bridge.cmd(\"focus\")") && !gt.contains("showIme()"))
    val rv = fnBody(ea, "private fun review()")
    check("review: the failed parse's place", rv.contains("val at = ErrorJump.at(r?.ok, r?.line ?: 0, r?.col ?: 0, EditorBack.gotoMax(ui.lineCount, ui.dirty, ui.linesLive))") && rv.contains("openReview(text, step, at)"))
    check("openReview → SaveFlow.review with errorAt + onGoTo", ea.contains("SaveFlow.review(session, text, localCheck, errorAt = errorAt, onGoTo = { at -> inTab(t) { goToError(at) } },"))
    val sf = read(src, "com/lulabs/consolu/ui/edit/save/SaveFlow.kt")
    check("Review.goToError: once, closes the page, then jumps", fnBody(sf, "fun goToError(): Boolean").let { order(it, "if (end != End.OPEN) return false", "end = End.KEEP_EDITING; page.close(); go(at)") })
    check("Review.goToLabel: only for a FAILED local check with a line", fnBody(sf, "fun goToLabel()").isNotEmpty() && sf.contains("localCheck?.status == StepStatus.FAILED)") && sf.contains("ctx.getString(R.string.ed_check_goto, errorAt.line)"))
    check("review page: Go to line N under the failed note", sf.contains("if (!ok) goToLabel()?.let { label ->") && sf.contains("Controls.textButton(ctx, label, style = Type.BUTTON_SM) { goToError() }"))
    val ss = read(src, "com/lulabs/consolu/ui/edit/save/SaveSheet.kt")
    check("blocked sheet: Go to line N replaces Keep editing for a local failure", ss.contains("val goTo = if (pre == null && local != null) rv.goToLabel() else null") &&
        ss.contains("if (goTo != null) Controls.primary(ctx, goTo) { dismiss(); if (!rv.goToError()) rv.backToEditor() }"))
    val keys = mapOf("ed_check_syntax" to 0, "ed_check_ok" to 1, "ed_check_not_run" to 1, "ed_check_failed" to 2, "ed_check_goto" to 1)
    // C52-B2 (rev-vc65 NIT-3): "nothing saved" reads as done, not "not saved yet".
    val zhAll = File(res, "values-zh-rTW").listFiles { f -> f.name.endsWith(".xml") }?.joinToString("\n") { it.readText() } ?: ""
    check("B2: zh-TW ed_check_ok wording (NIT-3)", zhAll.contains("<string name=\"ed_check_ok\">沒有發現 %1\$s 語法錯誤（未儲存任何內容）。</string>") && !zhAll.contains("尚未儲存任何內容"))
    for (dir in listOf("values", "values-zh-rTW")) {
        val all = File(res, dir).listFiles { f -> f.name.endsWith(".xml") }?.joinToString("\n") { it.readText() } ?: ""
        for ((k, n) in keys) {
            val m = Regex("<string name=\"$k\">(.*?)</string>").find(all)
            check("$dir/$k present with $n argument(s)", m != null && Regex("%\\d\\$[sd]").findAll(m.groupValues[1]).count() == n, m?.groupValues?.get(1) ?: "absent")
        }
    }
}

fun main() {
    val src = File(System.getProperty("fix80.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix80.res") ?: "app/src/main/res")
    group = "setup"; check("sources found", read(src, "com/lulabs/consolu/ui/edit/EditorActivity.kt").isNotEmpty())
    try { prefs() } catch (t: Throwable) { group = "prefs"; check("prefs ran", false, t.toString()) }
    pshape(src)
    try { banner() } catch (t: Throwable) { group = "banner"; check("banner ran", false, t.toString()) }
    bshape(src)
    try { fit() } catch (t: Throwable) { group = "fit"; check("fit ran", false, t.toString()) }
    fshape(src)
    try { jump() } catch (t: Throwable) { group = "jump"; check("jump ran", false, t.toString()) }
    jshape(src, res)
    for ((g, c) in groups) println("  $g: ${c[0]} pass, ${c[1]} fail")
    for (f in failures) println("FAIL $f")
    println("FIX80 TEST: $pass pass, $fail fail")
    if (fail > 0) System.exit(1)
}
