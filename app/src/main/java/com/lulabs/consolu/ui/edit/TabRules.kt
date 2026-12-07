package com.lulabs.consolu.ui.edit

/*
 * Consolu 0.5 "Workspace" (lane tabs05, WORKSPACE_CONTRACT W-10 / §5): the editor's tab rules, pure Kotlin (no android.*;
 * JVM-tested by tools/tabs05_test.sh). The screen (EditorActivity) holds the tabs; this decides:
 *  - [find]: opening a file that is already open switches to its tab (same host + same path; the root mode doesn't make a
 *    second tab — Edit's D-11 check still picks the write channel for that one tab);
 *  - [room]: whether one more file fits (≤ [MAX_TABS] tabs, ≤ [MAX_TEXT_BYTES] of text) as is, after closing the
 *    least-recently-used CLEAN tabs, or only after the user agrees to drop a dirty one (all dirty → [Room.Ask]);
 *  - [labels]: chip names — the base name, plus the parent folder when two tabs share a base name
 *    ("nginx.conf · sites-available"), more folders while they still collide, the host when the path is the same;
 *  - [leaveText]: the dirty-leave question's names (count + the first names, most recently used first);
 *  - [nextAfterClose]: which tab shows after the shown one closes (the most recently used of the rest).
 */
internal object TabRules {
    const val MAX_TABS = 8
    /** W-10: total open text. 8 × the editor's 1 MiB file limit (TextCodec.EDIT_LIMIT), so it binds once text grows. */
    const val MAX_TEXT_BYTES = 8L shl 20
    /** How many names the dirty-leave question lists before "and N more". */
    const val LEAVE_NAMES = 2

    /** One tab as the rules see it. [bytes] = its text now (the opened file, or the unsaved text when longer). */
    class Info(val id: Int, val hostId: String, val path: String, val dirty: Boolean, val bytes: Long, val lastUsed: Long,
               val hostLabel: String = hostId)

    fun find(tabs: List<Info>, hostId: String, path: String): Info? =
        tabs.firstOrNull { it.hostId == hostId && normal(it.path) == normal(path) }

    /**
     * 1.2.39 C74-B (fix101 item 4, rev-vc85 NIT-3): an Open as root (Files viewer failure screen) of a file whose tab is
     * already open: [find] still switches to that one tab (no second tab), and when the tab's own open failed with the root
     * offer up ([rootOffered], not opened yet) it goes on through the root channel at once — before, it showed the same
     * failure again and the user had to tap Open as root a second time.
     */
    fun rootUpgrade(wantRoot: Boolean, rootOffered: Boolean, opened: Boolean): Boolean = wantRoot && rootOffered && !opened

    /**
     * 1.2.44 C79-B (phone report 1.2.43 R5): a new editor opened for a file that was a tab of the host's kept set (Back to
     * Hosts / ← Back closed the editor, Files › Edit opens it again). [keptRoot] = that kept tab's root mode (null = not in
     * the set). A kept ROOT tab re-opens as root, as a switch to its tab in a running editor does ([find]): before, the
     * login-user ask from a Files screen not in root mode failed with "permission denied", so the file never reached
     * Recent. The user's own root ask ([wantRoot]) always stays root; a kept login-user tab doesn't change the ask.
     */
    fun launchAsRoot(wantRoot: Boolean, keptRoot: Boolean?): Boolean = wantRoot || keptRoot == true

    sealed class Room {
        /** Fits as is. */
        object Fits : Room() { override fun toString() = "Fits" }
        /** Fits once these clean tabs close (least recently used first); the screen names each one in a snack. */
        class Close(val tabs: List<Info>) : Room() { override fun toString() = "Close(${tabs.map { it.id }})" }
        /** Every tab that would have to go has unsaved changes: ask before dropping [lru] (the least recently used dirty one). */
        class Ask(val lru: Info, val clean: List<Info>) : Room() { override fun toString() = "Ask(${lru.id}, clean=${clean.map { it.id }})" }
        /** Can never fit (the new text alone is over the total). */
        object Never : Room() { override fun toString() = "Never" }
    }

    /**
     * Room for one more file of [newBytes] next to [tabs] (the new one not among them; [keep] = ids never closed for it,
     * e.g. the tab being opened). Clean tabs go first, least recently used first; dirty ones are never closed here.
     */
    fun room(tabs: List<Info>, newBytes: Long, keep: Set<Int> = emptySet(), maxTabs: Int = MAX_TABS,
             maxBytes: Long = MAX_TEXT_BYTES): Room {
        if (newBytes > maxBytes) return Room.Never
        fun fits(left: List<Info>) = left.size + 1 <= maxTabs && left.sumOf { it.bytes } + newBytes <= maxBytes
        if (fits(tabs)) return Room.Fits
        val left = ArrayList(tabs)
        val closed = ArrayList<Info>()
        for (t in tabs.filter { !it.dirty && it.id !in keep }.sortedWith(compareBy<Info>({ it.lastUsed }, { it.id }))) {
            left.remove(t); closed.add(t)
            if (fits(left)) return Room.Close(closed)
        }
        val lru = left.filter { it.id !in keep }.minWithOrNull(compareBy<Info>({ it.lastUsed }, { it.id })) ?: return Room.Never
        return Room.Ask(lru, closed)
    }

    /** Chip names, in [tabs] order. */
    fun labels(tabs: List<Info>): List<String> = tabs.map { t ->
        val base = baseName(t.path)
        val same = tabs.filter { it !== t && baseName(it.path) == base }
        if (same.isEmpty()) return@map base
        val dirs = dirParts(t.path)
        // the shortest folder suffix that tells this tab apart from every other one with the same name
        for (n in 1..dirs.size) {
            val mine = dirs.takeLast(n)
            if (same.none { dirParts(it.path).takeLast(n) == mine }) {
                return@map base + SEP + mine.joinToString("/")
            }
        }
        // same path (another host), or a folder chain that is a suffix of the other's: the host tells them apart
        val folder = if (dirs.isEmpty()) "/" else dirs.joinToString("/")
        val samePath = same.any { normal(it.path) == normal(t.path) }
        if (samePath) base + SEP + t.hostLabel else base + SEP + folder
    }

    /** Dirty tabs' names for the leave question: most recently used first, at most [LEAVE_NAMES], and how many more. */
    class LeaveText(val count: Int, val names: List<String>, val more: Int)

    fun leaveText(tabs: List<Info>, labels: List<String> = labels(tabs), max: Int = LEAVE_NAMES): LeaveText {
        val dirty = tabs.indices.filter { tabs[it].dirty }.sortedWith(compareByDescending<Int> { tabs[it].lastUsed }.thenBy { it })
        val names = dirty.take(max).map { labels[it] }
        return LeaveText(dirty.size, names, (dirty.size - names.size).coerceAtLeast(0))
    }

    /** After the shown tab [closedId] closes: the most recently used of the rest (null = none left). */
    fun nextAfterClose(tabs: List<Info>, closedId: Int): Info? =
        tabs.filter { it.id != closedId }.maxWithOrNull(compareBy<Info>({ it.lastUsed }, { -it.id }))

    /** Close others / Close saved (the long-press menu): which ids close. Dirty tabs never close from here. */
    fun closeOthers(tabs: List<Info>, keepId: Int): List<Int> = tabs.filter { it.id != keepId && !it.dirty }.map { it.id }

    fun closeSaved(tabs: List<Info>): List<Int> = tabs.filter { !it.dirty }.map { it.id }

    /**
     * 1.0 fix42 (review-sec-vc40 SEC40-3): of one host's [tabs], those on the same endpoint as the most recently used one
     * (it included; ties on [lastUsed] keep the first). Empty in, empty out. Pure: the caller passes each tab's endpoint.
     */
    fun <T> onEndpointOfLatest(tabs: List<T>, lastUsed: (T) -> Long, endpoint: (T) -> String?): List<T> {
        val latest = tabs.maxByOrNull(lastUsed) ?: return emptyList()
        val ep = endpoint(latest)
        return tabs.filter { it === latest || endpoint(it) == ep }
    }

    /**
     * 1.0 fix43 (review-sec-vc41 SEC41-2): of [tabs], those whose text was opened on [bound] — the endpoint the kept set is
     * bound to ([origin] = the endpoint recorded when the tab's text was opened, null = never opened / unknown). An unknown
     * [bound] keeps nothing; strip order is kept.
     */
    fun <T> fromOrigin(tabs: List<T>, bound: String?, origin: (T) -> String?): List<T> =
        if (bound == null) emptyList() else tabs.filter { origin(it) == bound }

    /**
     * 1.0 fix43 (dev-emu-vc40c N-3): a kept set's [paths] (strip order) coming back next to the tabs already open, when only
     * [room] more fit: the most recently used come back and the least recently used go, as [room] closes them for a 9th
     * file — [active] (the set's most recent tab) first, then [recent] (most recently used first); a path missing from
     * [recent] counts as older than every listed one, and among those the later in the strip the newer. Returns the indices
     * of the paths that come back, in strip order.
     */
    fun keepForRestore(paths: List<String>, room: Int, recent: List<String>, active: String?): List<Int> {
        if (room <= 0) return emptyList()
        if (paths.size <= room) return paths.indices.toList()
        val rank = HashMap<String, Int>()
        recent.forEachIndexed { i, p -> val k = normal(p); if (!rank.containsKey(k)) rank[k] = i }
        val act = active?.let { normal(it) }
        val order = paths.indices.sortedWith(compareBy<Int>(
            { if (act != null && normal(paths[it]) == act) 0 else 1 },
            { rank[normal(paths[it])] ?: Int.MAX_VALUE },
            { -it }))
        return order.take(room).sorted()
    }

    /** fix43 (N-3): [tabs]' paths, most recently used first (ties: the higher id, i.e. the later opened, first). */
    fun recentFirst(tabs: List<Info>): List<String> =
        tabs.sortedWith(compareByDescending<Info> { it.lastUsed }.thenByDescending { it.id }).map { it.path }

    /** The next free tab id (page ids are small non-negative ints; never reused while the page lives). */
    fun nextId(used: Collection<Int>, last: Int): Int {
        var n = maxOf(last + 1, 1)
        while (n in used) n++
        return n
    }

    const val SEP = " · "

    /** UTF-8 length of [s] (an unpaired surrogate counts 3 bytes, as U+FFFD — what the page's TextEncoder writes). */
    fun utf8Bytes(s: CharSequence): Long {
        var n = 0L
        var i = 0
        while (i < s.length) {
            val c = s[i]
            n += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { i++; 4 }
                else -> 3
            }
            i++
        }
        return n
    }

    fun baseName(p: String): String = p.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }

    private fun normal(p: String): String = if (p.length > 1) p.trimEnd('/') else p

    private fun dirParts(p: String): List<String> = normal(p).substringBeforeLast('/', "").split('/').filter { it.isNotEmpty() }
}
