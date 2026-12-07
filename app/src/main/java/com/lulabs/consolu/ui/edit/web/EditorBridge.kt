package com.lulabs.consolu.ui.edit.web

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import org.json.JSONObject

/*
 * Consolu 0.3 "Edit" (lane editor-host): the typed native side of bridge protocol v1 (EDITOR_CONTRACT §2, D-4).
 * One WebMessageChannel per page load: port 0 stays here, port 1 goes to the page in the handshake message
 * "consolu-bridge-v1" posted to the page's own origin (fallback "*" only if the WebView rejects the origin; which one was
 * used is logged, nothing else). Everything after the handshake is JSON strings with a `t`.
 *  - Messages that don't parse or carry an unknown `t` are dropped and counted ([dropped]); never echoed or logged.
 *  - Nothing here logs `text` / `original` or any other content.
 *  - Before the page says `ready`, outgoing messages queue (in order) and go out right after `init`.
 *  - tabs05 (0.5, bridge v1 rev 4, WORKSPACE_CONTRACT §4, additive): every outgoing message except the page-wide ones
 *    (setTheme / setWrap / setFont) carries `tab` = [currentTab] (the screen's tab in context); `tabSwitch` / `tabClose`
 *    manage the page's stored tabs (`init` with a `tab` opens and shows one). Every incoming event's `tab` is exposed as
 *    [eventTab] while its listener call runs (null = a rev-3 page / no tab); `tabState` reaches [Listener.onTabState]. A
 *    reply (`text` / `checked` / `selection`) whose `tab` isn't the one asked for is refused (the waiter hears null,
 *    counted in [dropped]), so one file's text can never be taken for another's.
 */
class EditorBridge {
    interface Listener {
        fun onReady(v: Int, bundle: String, cm: String)
        fun onChanged(c: Changed)
        fun onCursor(line: Int, col: Int, sel: Int)
        fun onSearch(matches: Int, current: Int)
        /** fix20-host (bridge rev 3, EDITOR_CONTRACT §8b): [timedOut] = the count stopped at the page's budget (matches so
         *  far); [complex] = the regex was refused before running (implies timedOut). Default: the plain call. */
        fun onSearchState(matches: Int, current: Int, timedOut: Boolean, complex: Boolean) = onSearch(matches, current)
        fun onFocus(focused: Boolean)
        fun onError(code: String, message: String)
        /** tabs05 (rev 4): a tab's state — shown after a switch ([TabState.active]), stored after markSaved / a background
         *  open, or [TabState.closed]. [TabState.changed] carries the same fields as `changed`. */
        fun onTabState(s: TabState) { }
        /** 1.2.22 C56-B (scope f): the page's answer to `cmd trimTrailing` — [lines] trimmed (0 = nothing changed), [cont] of
         *  them `\` continuations that work again, [scope] "all" | "sel". Default: ignored. */
        fun onTrimmed(lines: Int, cont: Int, scope: String) { }
        /** 1.2.24 C59-B (fix87): + [esc] = shell lines trimmed down to a kept `\ ` (escaped space, not a continuation). */
        fun onTrimmed(lines: Int, cont: Int, scope: String, esc: Int) { onTrimmed(lines, cont, scope) }
        /** 1.2.34 C69-F (rev-vc81 SHOULD-2): + [held] = lines that end in blanks but were kept (their blanks may matter). */
        fun onTrimmed(lines: Int, cont: Int, scope: String, esc: Int, held: Int) { onTrimmed(lines, cont, scope, esc) }
        /** 1.2.23 C57-B (scope i): the page's answer to `cmd deleteLines` — [lines] whole lines deleted (0 = nothing). */
        fun onDeleted(lines: Int) { }
        /** 1.2.37 C72-B (phone report 1.2.36 row 12): the page's selection event (`selLog`): offsets + gesture word only,
         *  never text ([none] = a double tap that found no word; [n] = changes this coalesced message stands for). */
        fun onSelLog(from: Int, to: Int, via: String, ro: Boolean, none: Boolean, n: Int) { }
    }

    /** fix20-host (RC19-P03): [lines] = the buffer's line count (page field `lines`; 0 = an older page without it). */
    /** ed10 (1.0): [changes] = separate places changed (page field `changes`; an older page without it → [changedLines]). */
    class Changed(val dirty: Boolean, val changedLines: Int, val firstLine: Int, val lastLine: Int, val canUndo: Boolean, val canRedo: Boolean,
                  val lines: Int = 0, val changes: Int = changedLines)
    class Checked(val ok: Boolean, val line: Int, val col: Int, val message: String)
    /** fix20-host (RC17-E01): the page's selection ([text] "" = nothing selected); [truncated] = cut at the page's cap. */
    class Selection(val text: String, val truncated: Boolean)
    /** tabs05 (rev 4): `tabState{tab, active, open, closed, …changed fields}`. [changed] is null for a closed tab. */
    class TabState(val tab: Int, val active: Boolean, val closed: Boolean, val open: Int, val changed: Changed?)

    /** Swappable (the screen hands the bridge to its next instance on a recreate). */
    var listener: Listener? = null
    /** Bad messages dropped (unparseable / unknown `t`). */
    var dropped = 0
        private set
    var ready = false
        private set
    /** Commands the page says it has (optional `cmds` array on `ready`; absent in bundle a4b2b7c0 = empty set). Lets native
     *  use a newer command only once the page lists it, so the page's `dropped` counter stays a clean QA signal. */
    var pageCmds: Set<String> = emptySet()
        private set
    fun supports(cmd: String) = cmd in pageCmds
    /** Which IME path the page's CodeMirror took (optional `input` on `ready`, contract §8): "editcontext",
     *  "contenteditable", or "?" (absent / anything else). Enum-only, never page content, so it is safe to log. */
    var pageInput: String = "?"
        private set
    /** "exact" or "*" (which target origin the handshake used); null before the handshake. */
    var origin: String? = null
        private set
    /** tabs05 (rev 4): the page's bridge revision and tab cap from `ready` (0 / 1 = a page without tabs). */
    var pageRev = 0
        private set
    var pageMaxTabs = 1
        private set
    /** tabs05: the tab the screen has in context (added as `tab` to outgoing messages); null = none (rev 3). */
    var currentTab: () -> Int? = { null }
    /** tabs05: the `tab` of the event being delivered (only valid inside a listener call); null = none given. */
    var eventTab: Int? = null
        private set

    private val main = Handler(Looper.getMainLooper())
    private var port: WebMessagePort? = null
    private val queue = ArrayList<String>()
    private var nextId = 1
    private val textWaits = HashMap<Int, (String?) -> Unit>()
    private val checkWaits = HashMap<Int, (Checked?) -> Unit>()
    private val selWaits = HashMap<Int, (Selection?) -> Unit>()
    /** tabs05: request id → the tab it asked about (the reply must name the same one). */
    private val waitTab = HashMap<Int, Int>()

    /** D-4 handshake on a freshly finished page. Returns false when no channel could be made (the screen shows an error). */
    fun connect(web: SealedWebView): Boolean {
        closePort()
        ready = false
        val ports = try { web.createWebMessageChannel() } catch (t: Throwable) { Log.i(SealedWebView.LOG_TAG, "bridge: no channel (${t.javaClass.simpleName})"); return false }
        val mine = ports[0]
        mine.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(p: WebMessagePort, message: WebMessage) { onIncoming(message.data) }
        }, main)
        port = mine
        val hello = WebMessage(HANDSHAKE, arrayOf(ports[1]))
        origin = try {
            web.postWebMessage(hello, Uri.parse(SealedWebView.ORIGIN)); "exact"
        } catch (_: IllegalArgumentException) {
            // Some WebView builds reject a target origin they consider non-standard; then (only then) the wildcard.
            try { web.postWebMessage(WebMessage(HANDSHAKE, arrayOf(ports[1])), Uri.parse("*")); "*" } catch (t: Throwable) {
                Log.i(SealedWebView.LOG_TAG, "bridge: handshake refused (${t.javaClass.simpleName})"); closePort(); return false
            }
        }
        Log.i(SealedWebView.LOG_TAG, "bridge: handshake origin=$origin")
        return true
    }

    // ------------------------------------------------------------------------------------------------ native → JS

    /** `init` goes first, then anything queued meanwhile. Rev 4: with a [currentTab] it opens (or replaces) and shows that tab. */
    fun init(text: String, lang: String, readOnly: Boolean, dark: Boolean, fontPx: Float, wrap: Boolean, tabSize: Int,
             insertSpaces: Boolean, original: String?, strings: Map<String, String>, caretLine: Int?, caretCol: Int?,
             caretLen: Int = 0) {
        val o = JSONObject().put("t", "init").put("text", text).put("lang", lang).put("readOnly", readOnly)
            .put("theme", if (dark) "dark" else "light").put("fontPx", fontPx.toDouble()).put("wrap", wrap).put("tabSize", tabSize)
            .put("insertSpaces", insertSpaces).put("strings", JSONObject(strings as Map<*, *>))
        if (original != null && original != text) o.put("original", original)
        // ed10 (ux05-N13): `len` > 0 selects that many chars from (line, col) — Find's match; the page clamps it to the line
        if (caretLine != null) o.put("caret", JSONObject().put("line", caretLine).put("col", caretCol ?: 1)
            .also { if (caretLen > 0) it.put("len", caretLen) })
        currentTab()?.let { o.put("tab", it) }
        post(o.toString())
        val q = ArrayList(queue); queue.clear()
        for (m in q) post(m)
    }

    fun setReadOnly(on: Boolean) = send(JSONObject().put("t", "setReadOnly").put("readOnly", on))
    // page-wide (rev 4: sent without `tab` — a tab still opening isn't known to the page yet)
    fun setTheme(dark: Boolean) = send(JSONObject().put("t", "setTheme").put("theme", if (dark) "dark" else "light"), tabbed = false)
    fun setWrap(on: Boolean) = send(JSONObject().put("t", "setWrap").put("wrap", on), tabbed = false)
    fun setFont(px: Float) = send(JSONObject().put("t", "setFont").put("fontPx", px.toDouble()), tabbed = false)
    fun insert(text: String) = send(JSONObject().put("t", "insert").put("text", text))
    fun markSaved(text: String) = send(JSONObject().put("t", "markSaved").put("text", text))
    /** 1.2.37 C72-B (rev-vc83 SHOULD-1): tab [tab]'s page words after an in-place language change (no reopen). */
    fun setStrings(tab: Int, strings: Map<String, String>) =
        send(JSONObject().put("t", "setStrings").put("strings", JSONObject(strings as Map<*, *>)).put("tab", tab))

    /** tabs05 (rev 4): show the stored tab [tab] (its text, undo, selection, scroll and search come back as they were). */
    fun tabSwitch(tab: Int) = send(JSONObject().put("t", "tabSwitch").put("tab", tab), tabbed = false)
    /** tabs05 (rev 4): forget the stored tab [tab] (its undo history goes with it). */
    fun tabClose(tab: Int) = send(JSONObject().put("t", "tabClose").put("tab", tab), tabbed = false)

    fun cmd(name: String, args: JSONObject? = null) {
        val o = JSONObject().put("t", "cmd").put("name", name)
        if (args != null) o.put("args", args)
        send(o)
    }

    /** ed10 (ux05-N13): [col] 1-based (UTF-16 units), [len] > 0 selects from there (Find's match); defaults = the line's start. */
    fun gotoLine(line: Int, col: Int = 1, len: Int = 0) = cmd("gotoLine", JSONObject().put("line", line).also {
        if (col > 1) it.put("col", col)
        if (len > 0) it.put("len", len)
    })

    fun search(op: String, query: String, replace: String?, caseSensitive: Boolean, regexp: Boolean, wholeWord: Boolean) {
        val a = JSONObject().put("query", query).put("caseSensitive", caseSensitive).put("regexp", regexp).put("wholeWord", wholeWord)
        if (replace != null) a.put("replace", replace)
        cmd(op, a)
    }

    /** The page's current text (LF only); null if the page is gone or didn't answer. Main thread. */
    fun getText(timeoutMs: Long = 8_000, cb: (String?) -> Unit) {
        if (port == null) { cb(null); return }
        val id = nextId++
        textWaits[id] = cb
        currentTab()?.let { waitTab[id] = it }
        val asked = currentTab()
        send(JSONObject().put("t", "getText").put("id", id))
        main.postDelayed({ waitTab.remove(id); textWaits.remove(id)?.let { cb -> around(asked) { cb(null) } } }, timeoutMs)
    }

    /** The bundle's JSON/YAML/TOML parse check; null if the page is gone or didn't answer. */
    fun check(format: String, timeoutMs: Long = 8_000, cb: (Checked?) -> Unit) {
        if (port == null) { cb(null); return }
        val id = nextId++
        checkWaits[id] = cb
        currentTab()?.let { waitTab[id] = it }
        val asked = currentTab()
        send(JSONObject().put("t", "check").put("id", id).put("format", format))
        main.postDelayed({ waitTab.remove(id); checkWaits.remove(id)?.let { cb -> around(asked) { cb(null) } } }, timeoutMs)
    }

    /**
     * fix20-host (RC17-E01): the page's current selection (`getSelection{id}` → `selection{id, text, truncated}`, lane
     * fix20-web); null if the page is gone or didn't answer (an older bundle drops the unknown `t`). Main thread. The
     * text is handed to [cb] only, never logged.
     */
    fun getSelection(timeoutMs: Long = 3_000, cb: (Selection?) -> Unit) {
        if (port == null) { cb(null); return }
        val id = nextId++
        selWaits[id] = cb
        currentTab()?.let { waitTab[id] = it }
        val asked = currentTab()
        send(JSONObject().put("t", "getSelection").put("id", id))
        main.postDelayed({ waitTab.remove(id); selWaits.remove(id)?.let { cb -> around(asked) { cb(null) } } }, timeoutMs)
    }

    private fun send(o: JSONObject, tabbed: Boolean = true) {
        if (tabbed) BridgeTabs.stamp(o.optString("t"), o.has("tab"), currentTab())?.let { o.put("tab", it) }
        val s = o.toString()
        if (!ready) { if (queue.size < MAX_QUEUE) queue.add(s); return }
        post(s)
    }

    private fun post(s: String) {
        val p = port ?: return
        try { p.postMessage(WebMessage(s)) } catch (t: Throwable) { Log.i(SealedWebView.LOG_TAG, "bridge: post failed (${t.javaClass.simpleName})") }
    }

    // ------------------------------------------------------------------------------------------------ JS → native

    private fun onIncoming(data: String?) {
        val o = try { if (data == null) null else JSONObject(data) } catch (_: Throwable) { null }
        if (o == null) { dropped++; return }
        val l = listener
        eventTab = BridgeTabs.eventTab(o.has("tab") && !o.isNull("tab"), o.optInt("tab", -1))
        val tab = eventTab
        try { around(tab) { eventTab = tab; dispatch(o, l) } } finally { eventTab = null }
    }

    /**
     * tabs05: runs a listener call / reply callback with the screen's tab [tab] in context (null = no tab named: the shown
     * one). The screen installs it; the default just runs.
     */
    var around: (Int?, () -> Unit) -> Unit = { _, b -> b() }

    /** tabs05: a reply answers request [id] only if it names the tab that was asked (or the page names none: rev 3). */
    private fun replyFits(asked: Int?, o: JSONObject): Boolean =
        BridgeTabs.replyFits(asked, BridgeTabs.eventTab(o.has("tab") && !o.isNull("tab"), o.optInt("tab", -1)))

    /** tabs05: a refused reply's waiter hears null with the tab it asked about in context (not the one the reply named). */
    private fun refuse(asked: Int?, cb: () -> Unit) { dropped++; around(asked) { cb() } }

    /**
     * tabs05: a fitting reply runs with the ASKED tab in context too. A rev-3 page names no tab, so its reply would
     * otherwise run in the shown tab's context — after a switch that is another file (the old tab's text would become
     * the new tab's mirror). Rev 4: asked == named, the nested call just runs.
     */
    private fun answer(asked: Int?, cb: () -> Unit) { if (asked != null) around(asked) { cb() } else cb() }

    private fun changedOf(o: JSONObject) = Changed(o.optBoolean("dirty"), o.optInt("changedLines"), o.optInt("firstLine"),
        o.optInt("lastLine"), o.optBoolean("canUndo"), o.optBoolean("canRedo"), o.optInt("lines", 0).coerceAtLeast(0),
        o.optInt("changes", o.optInt("changedLines")).coerceAtLeast(0))

    private fun dispatch(o: JSONObject, l: Listener?) {
        when (o.optString("t")) {
            "ready" -> {
                ready = true
                pageCmds = o.optJSONArray("cmds")?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).ifEmpty { null } }.toSet() } ?: emptySet()
                pageInput = when (val i = o.optString("input")) { "editcontext", "contenteditable" -> i; else -> "?" }
                pageRev = o.optInt("rev", 0).coerceAtLeast(0)
                pageMaxTabs = BridgeTabs.maxTabs(pageRev, if (o.has("maxTabs")) o.optInt("maxTabs", 1) else null)
                l?.onReady(o.optInt("v", 0), o.optString("bundle"), o.optString("cm"))
            }
            "changed" -> l?.onChanged(changedOf(o))
            "tabState" -> {
                val tab = eventTab
                if (tab == null) dropped++
                else {
                    val closed = o.optBoolean("closed", false)
                    l?.onTabState(TabState(tab, o.optBoolean("active", false), closed, o.optInt("open", 0), if (closed) null else changedOf(o)))
                }
            }
            "cursor" -> l?.onCursor(o.optInt("line", 1), o.optInt("col", 1), o.optInt("sel", 0))
            "text" -> {
                val id = o.optInt("id", -1)
                val cb = textWaits.remove(id)
                val asked = waitTab.remove(id)
                if (cb == null) dropped++
                else if (!replyFits(asked, o)) refuse(asked) { cb(null) }
                else { val text = if (o.has("text") && !o.isNull("text")) o.optString("text") else null; answer(asked) { cb(text) } }
            }
            "search" -> {
                // rev 3: `complex` implies `timedOut` (EDITOR_CONTRACT §8b); an older page sends neither (= false)
                val complex = o.optBoolean("complex", false)
                l?.onSearchState(o.optInt("matches"), o.optInt("current"), o.optBoolean("timedOut", false) || complex, complex)
            }
            "checked" -> {
                val id = o.optInt("id", -1)
                val cb = checkWaits.remove(id)
                val asked = waitTab.remove(id)
                if (cb == null) dropped++
                else if (!replyFits(asked, o)) refuse(asked) { cb(null) }
                else { val c = Checked(o.optBoolean("ok"), o.optInt("line"), o.optInt("col"), o.optString("message")); answer(asked) { cb(c) } }
            }
            "selection" -> {
                val id = o.optInt("id", -1)
                val cb = selWaits.remove(id)
                val asked = waitTab.remove(id)
                if (cb == null) dropped++
                else if (!replyFits(asked, o)) refuse(asked) { cb(null) }
                else { val s = Selection(if (o.has("text") && !o.isNull("text")) o.optString("text") else "", o.optBoolean("truncated")); answer(asked) { cb(s) } }
            }
            "focus" -> l?.onFocus(o.optBoolean("focused"))
            "error" -> l?.onError(o.optString("code"), o.optString("message"))
            "deleted" -> l?.onDeleted(o.optInt("lines", 0).coerceAtLeast(0))
            "selLog" -> l?.onSelLog(o.optInt("from", 0), o.optInt("to", 0), o.optString("via", "other"), o.optBoolean("ro", false),
                o.optBoolean("none", false), o.optInt("n", 1).coerceAtLeast(1)) // 1.2.37 C72-B
            "trimmed" -> l?.onTrimmed(o.optInt("lines", 0).coerceAtLeast(0), o.optInt("cont", 0).coerceAtLeast(0), o.optString("scope", "all"),
                o.optInt("esc", 0).coerceAtLeast(0), o.optInt("held", 0).coerceAtLeast(0)) // 1.2.24 C59-B (fix87): + the kept `\ ` count; 1.2.34 C69-F: + held
            else -> dropped++
        }
    }

    // ------------------------------------------------------------------------------------------------ lifecycle

    /** The page died (render process gone) or the screen closes: every waiter hears null (with the tab it asked about in context). */
    fun close() {
        closePort()
        ready = false
        queue.clear()
        val waiters = ArrayList<Pair<Int?, () -> Unit>>()
        for ((id, cb) in textWaits) waiters.add(waitTab[id] to { cb(null) })
        for ((id, cb) in checkWaits) waiters.add(waitTab[id] to { cb(null) })
        for ((id, cb) in selWaits) waiters.add(waitTab[id] to { cb(null) })
        textWaits.clear(); checkWaits.clear(); selWaits.clear()
        waitTab.clear()
        for ((tab, cb) in waiters) around(tab) { cb() }
        if (dropped > 0) Log.i(SealedWebView.LOG_TAG, "bridge: dropped=$dropped")
    }

    private fun closePort() {
        try { port?.close() } catch (_: Throwable) { }
        port = null
    }

    companion object {
        const val HANDSHAKE = "consolu-bridge-v1"
        private const val MAX_QUEUE = 64
    }
}
