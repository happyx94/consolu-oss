package com.lulabs.consolu.ui.files.model

import com.lulabs.consolu.core.sftp.TransferKind
import com.lulabs.consolu.core.sftp.TransferState
import com.lulabs.consolu.core.sftp.TransferStatus

/*
 * Consolu 0.2 fix round 2 (lane fix10b-files): small pure rules for the Files screen. No android.* (JVM-tested in
 * test/jvm/files/ModelTest.kt, FormatTest.fix10b*: tools/files_test.sh runs a fixed class list).
 */

/**
 * fix10b RC9-E10: a menu row's note is either a short tag (「On」, 「Soon」, 「已開啟」) drawn as a trailing badge, or a
 * sentence (「Uses sudo on the server. No password is sent.」) drawn as a subtitle under the label. A sentence in the
 * badge slot squeezed 「Browse as root」 to 「B / r」 (26 px wide) on a 393 dp phone.
 */
object MenuNotes {
    /** Widest note (in [width] cells) that still reads as a tag. */
    const val BADGE_MAX = 12

    /** Display width: CJK / full-width characters count 2, everything else 1. */
    fun width(s: CharSequence): Int {
        var w = 0
        var i = 0
        val str = s.toString()
        while (i < str.length) {
            val cp = str.codePointAt(i)
            w += if (wide(cp)) 2 else 1
            i += Character.charCount(cp)
        }
        return w
    }

    fun isBadge(note: CharSequence?): Boolean = note != null && note.isNotBlank() && width(note.trim()) <= BADGE_MAX

    private fun wide(cp: Int): Boolean =
        cp in 0x1100..0x115F || cp in 0x2E80..0xA4CF || cp in 0xAC00..0xD7A3 || cp in 0xF900..0xFAFF ||
            cp in 0xFE30..0xFE4F || cp in 0xFF00..0xFF60 || cp in 0xFFE0..0xFFE6 || cp >= 0x20000
}

/**
 * fix10b RC9-E19 / RC9-E23: which parts of the Files screen show. FilesActivity maps FilesHub.Phase onto [Phase].
 * A session that ENDED, or whose SFTP channel FAILED to open, has no folder to show: only its state card stays (with the
 * host chip and the transfers button); the stale list, breadcrumb, quick chips, sort row, search, view toggle, ⋮ and the
 * + button go. RC9-E23: the top bar is back · host chip · search · list/grid · (transfers) · ⋮, each icon 48 dp; when the
 * chip's slot would drop under [MIN_CHIP_SLOT_DP] (360 dp with the transfers button: 104 dp, 「EMU9 B key」 → 「EM…」) the
 * list/grid toggle moves into ⋮ and the chip gets its 48 dp.
 */
object ScreenChrome {
    enum class Phase { OPENING, OPEN, LOST, ENDED, FAILED }

    /** Bar padding (4 + 4) + chip slot margins (4 + 4). */
    const val BAR_FIXED_DP = 16
    const val ICON_DP = 48
    /** Narrowest chip slot that keeps the list/grid toggle in the bar (label ≈ slot − 62 dp of dot/padding/chevron). */
    const val MIN_CHIP_SLOT_DP = 150

    /** Width (dp) left for the host chip with back · search · list/grid · [transfersShown] · ⋮ in the bar. */
    fun chipSlotDp(widthDp: Int, transfersShown: Boolean): Int =
        widthDp - BAR_FIXED_DP - ICON_DP * (if (transfersShown) 5 else 4)

    data class Vis(
        val list: Boolean, val pathBar: Boolean, val fab: Boolean, val search: Boolean,
        val viewToggleInBar: Boolean, val viewToggleInMenu: Boolean, val more: Boolean,
    )

    fun dead(p: Phase?): Boolean = p == Phase.ENDED || p == Phase.FAILED

    /** [hasRows] = the folder has something to list (rows, or rows hidden only by the filter). */
    fun vis(p: Phase?, hasRows: Boolean, widthDp: Int, transfersShown: Boolean = false): Vis {
        val d = dead(p)
        val wide = chipSlotDp(widthDp, transfersShown) >= MIN_CHIP_SLOT_DP
        return Vis(list = !d && hasRows, pathBar = !d, fab = !d, search = !d,
            viewToggleInBar = !d && wide, viewToggleInMenu = !d && !wide, more = !d)
    }
}

/**
 * fix10b RC9-E24: a finished transfer row says how much and how fast, not just 「Done · 2:36 AM」: size (null for a
 * delete or when unknown), duration (null under 1 s) and average speed.
 * fix12-ui RC10-E02: a Move is a server-side rename — no bytes go anywhere, so no size or speed: [Parts.moved] turns
 * 「Done · 0 B」 into 「Moved」. The average needs at least [AVG_MIN_BYTES] and 1 s (a 16 B copy read 「1 s · avg 14 B/s」).
 */
object DoneLine {
    /** fix12-ui RC10-E02: under this many bytes an average speed is noise. */
    const val AVG_MIN_BYTES = 64L * 1024
    data class Parts(val size: String?, val tookSec: Long?, val avgBytesPerSec: Long?, val moved: Boolean = false)
    data class Took(val hours: Long, val minutes: Long, val seconds: Long)

    fun parts(s: TransferState): Parts {
        if (s.kind == TransferKind.DELETE) return Parts(null, null, null)
        if (s.kind == TransferKind.MOVE) return Parts(null, null, null, moved = true)
        val bytes = maxOf(s.totalBytes, s.doneBytes)
        val size = if (bytes >= 0) Fmt.size(bytes) else null
        val st = s.startedAtMs
        val fin = s.finishedAtMs
        val ms = if (st != null && fin != null && fin >= st) fin - st else null
        if (ms == null || ms < 1000) return Parts(size, null, null)
        val avg = if (bytes >= AVG_MIN_BYTES) bytes * 1000 / ms else null
        return Parts(size, (ms + 500) / 1000, avg)
    }

    /** "37 s", "2 min 5 s", "1 h 4 min" (rounded to the minute from an hour up). */
    fun took(sec: Long): Took {
        val s = sec.coerceAtLeast(0)
        if (s >= 3600) { val m = (s + 30) / 60; return Took(m / 60, m % 60, 0) }
        return Took(0, s / 60, s % 60)
    }
}

/**
 * fix11 N11: a finished single-file download (saved with ACTION_CREATE_DOCUMENT and registered by Files) can be opened
 * from its Transfers row and from the 「saved」 snack. Folder downloads (OPEN_DOCUMENT_TREE) and Share's cache copies are
 * never registered, so they get no Open.
 */
object SavedOpen {
    fun canOpen(s: TransferState, registered: Boolean): Boolean =
        registered && s.kind == TransferKind.DOWNLOAD && s.status == TransferStatus.DONE

    /**
     * MIME for ACTION_VIEW: Android's type for the extension ([extMime], from MimeTypeMap) when it knows a real one;
     * text/plain for config / code / log / backup names (nginx.conf, Dockerfile, app.log.1, x.bak) and extensionless
     * text (README); else the any-type wildcard (star-slash-star), so every viewer may offer — an unknown extension
     * (blob.xyz) is not claimed to be text.
     */
    fun viewMime(name: String, extMime: String?): String {
        val m = extMime?.trim()?.lowercase()
        if (!m.isNullOrEmpty() && m != "application/octet-stream" && '/' in m) return m
        return when (FileKinds.classifyName(name)) {
            FileKind.CONFIG, FileKind.CODE, FileKind.LOG, FileKind.BACKUP -> "text/plain"
            FileKind.TEXT -> if (Listing.extension(name).isEmpty()) "text/plain" else "*/*"
            else -> "*/*"
        }
    }
}

/**
 * fix11 N18d: the viewer's hanging indent. With wrap on, a long line's continuation rows start under the line's own
 * text (its leading whitespace) plus [EXTRA] columns, never at column 0 — e.g. `octet-stream;` sits 2 columns right of
 * the indented `default_type`, so a wrapped row never lines up with a real next line at the same indent.
 * Tabs count to the next multiple of [TAB] columns (the viewer draws tab stops at the same columns).
 * C06 0.3 (wrap03 REQUEST): the same rule as the editor page (editor-src/src/hang.js HANG_EXTRA / HANG_MAX_FRAC), so
 * View, Edit and the Review diff wrap a line identically: +2 columns, a line with a tab rounds up to a tab stop,
 * capped at [MAX_FRAC] of the row (rounded down to a tab stop for tab lines), whitespace-only lines don't hang.
 */
object HangIndent {
    const val TAB = 4
    /** Extra columns a continuation row sits right of the line's own text (editor-src/src/hang.js HANG_EXTRA). */
    const val EXTRA = 2
    /** The hang never takes more than this share of a row, so deep nesting can't leave a one-word column. */
    const val MAX_FRAC = 0.4

    /** Display columns of [line]'s leading whitespace (space 1, tab → next multiple of [tab]); 0 for a blank line. */
    fun leadingCols(line: CharSequence, tab: Int = TAB): Int {
        var c = 0
        for (ch in line) when (ch) {
            ' ' -> c++
            '\t' -> c = (c / tab + 1) * tab
            else -> return c
        }
        return 0 // whitespace only: nothing wraps under it
    }

    /** Continuation-row indent in columns for a text column [rowCols] wide (0 when the width is unknown or the line
     *  is blank / whitespace only). Same result as editor-src/src/hang.js hangCols. */
    fun hangCols(line: CharSequence, rowCols: Int, tab: Int = TAB, maxFrac: Double = MAX_FRAC, extra: Int = EXTRA): Int {
        if (rowCols <= 0 || line.all { it == ' ' || it == '\t' }) return 0 // "" too: nothing wraps under it
        val lead = leadingCols(line, tab)
        val max = (rowCols * maxFrac).toInt()
        if (line.indexOf('\t') >= 0) return minOf((lead + extra + tab - 1) / tab * tab, max / tab * tab)
        return minOf(lead + extra, max)
    }

    /** How many tab stops (every [tab] columns) cover [line] once its tabs are expanded; 0 = no tab in it. */
    fun tabStops(line: CharSequence, tab: Int = TAB, max: Int = 256): Int {
        var c = 0
        var any = false
        for (ch in line) if (ch == '\t') { any = true; c = (c / tab + 1) * tab } else c++
        return if (!any) 0 else minOf(max, c / tab + 1)
    }
}

/**
 * fix11 N8: Properties on several items whose modes differ. The grid starts from [seed] (the first item Apply would
 * really change — links are skipped by chmod, so their 777 never seeds the grid), and a note under it says what Apply
 * does: 「3 different modes. Apply sets all to 644」. Only the permission bits (Perms.MASK) count.
 */
object ModeMix {
    class Item(val mode: Int, val isLink: Boolean)

    private fun real(items: List<Item>) = items.filter { !it.isLink }.ifEmpty { items }

    fun seed(items: List<Item>): Int = (real(items).firstOrNull()?.mode ?: 0) and Perms.MASK
    /** Distinct modes among the items Apply changes (all items when every one is a link). */
    fun distinct(items: List<Item>): Int = real(items).map { it.mode and Perms.MASK }.toSet().size
    fun mixed(items: List<Item>): Boolean = distinct(items) > 1
}
