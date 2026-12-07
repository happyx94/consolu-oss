package com.lulabs.consolu.ui.git.model

import com.lulabs.consolu.core.edit.DiffResult
import com.lulabs.consolu.core.ws.GitArea
import com.lulabs.consolu.core.ws.GitCommit
import com.lulabs.consolu.core.ws.GitEntry
import com.lulabs.consolu.core.ws.GitFilePatch
import com.lulabs.consolu.core.ws.GitParser
import com.lulabs.consolu.core.ws.GitRelTime
import com.lulabs.consolu.core.ws.GitRepo
import com.lulabs.consolu.core.ws.GitShow
import com.lulabs.consolu.core.ws.GitStatus

/*
 * Consolu 0.5 "Workspace" — Git view (W-9), lane tools05: the screen's pure logic. No android.* (tests:
 * test/jvm/tools05/GitModelTest.kt).
 *  - [GitBadges]: a porcelain code → a text badge kind (never colour only).
 *  - [GitSections]: Conflicts · Staged · Changes · Untracked with counts, collapsible, as list rows; the status cap note.
 *  - [GitHeaderModel]: repo name, branch / detached HEAD, ahead/behind, last commit.
 *  - [GitOpen]: where "Open in editor" goes (absolute path + first changed line), and whether it can.
 *  - [GitShowModel]: `git show` → stat lines + per-file parsed patches (collapsible).
 */

enum class GitBadge { MODIFIED, ADDED, DELETED, RENAMED, COPIED, TYPE_CHANGED, CONFLICT, UNTRACKED, OTHER }

/** The two sides of a merge conflict ('u' records: XY = UU, AA, DD, AU, UA, DU, UD). */
enum class ConflictKind { BOTH_MODIFIED, BOTH_ADDED, BOTH_DELETED, ADDED_BY_US, ADDED_BY_THEM, DELETED_BY_US, DELETED_BY_THEM, OTHER }

object GitBadges {
    fun of(e: GitEntry): GitBadge = when (e.area) {
        GitArea.CONFLICT -> GitBadge.CONFLICT
        GitArea.UNTRACKED -> GitBadge.UNTRACKED
        else -> when (e.code) {
            "M" -> GitBadge.MODIFIED
            "A" -> GitBadge.ADDED
            "D" -> GitBadge.DELETED
            "R" -> GitBadge.RENAMED
            "C" -> GitBadge.COPIED
            "T" -> GitBadge.TYPE_CHANGED
            "U" -> GitBadge.CONFLICT
            else -> GitBadge.OTHER
        }
    }

    /** The one-letter text of the badge (shown with its word for TalkBack): M A D R C T ! ? · */
    fun letter(b: GitBadge): String = when (b) {
        GitBadge.MODIFIED -> "M"; GitBadge.ADDED -> "A"; GitBadge.DELETED -> "D"; GitBadge.RENAMED -> "R"
        GitBadge.COPIED -> "C"; GitBadge.TYPE_CHANGED -> "T"; GitBadge.CONFLICT -> "!"; GitBadge.UNTRACKED -> "?"
        GitBadge.OTHER -> "•"
    }

    fun conflict(code: String): ConflictKind = when (code) {
        "UU" -> ConflictKind.BOTH_MODIFIED; "AA" -> ConflictKind.BOTH_ADDED; "DD" -> ConflictKind.BOTH_DELETED
        "AU" -> ConflictKind.ADDED_BY_US; "UA" -> ConflictKind.ADDED_BY_THEM
        "DU" -> ConflictKind.DELETED_BY_US; "UD" -> ConflictKind.DELETED_BY_THEM
        else -> ConflictKind.OTHER
    }
}

object GitSections {
    val ORDER = listOf(GitArea.CONFLICT, GitArea.STAGED, GitArea.CHANGED, GitArea.UNTRACKED)

    sealed class Row {
        data class Head(val area: GitArea, val count: Int, val collapsed: Boolean) : Row()
        data class File(val entry: GitEntry, val badge: GitBadge, val name: String, val dir: String) : Row()
        /** "Showing 5,000 of N changes" (W-9 status cap). */
        data class Capped(val shown: Int, val total: Int) : Row()
    }

    /** Entries per area in [ORDER]; empty areas left out. */
    fun groups(s: GitStatus): List<Pair<GitArea, List<GitEntry>>> =
        ORDER.mapNotNull { a -> s.entries.filter { it.area == a }.takeIf { it.isNotEmpty() }?.let { a to it } }

    fun count(s: GitStatus, a: GitArea): Int = s.entries.count { it.area == a }

    /** Section headers with counts + file rows; a collapsed area keeps its header only; the cap note goes last. */
    fun rows(s: GitStatus, collapsed: Set<GitArea> = emptySet()): List<Row> {
        val out = ArrayList<Row>(s.entries.size + 5)
        for ((a, es) in groups(s)) {
            val c = a in collapsed
            out.add(Row.Head(a, es.size, c))
            if (!c) for (e in es) {
                val (n, d) = split(e.path)
                out.add(Row.File(e, GitBadges.of(e), n, d))
            }
        }
        if (s.total > s.entries.size) out.add(Row.Capped(s.entries.size, s.total))
        return out
    }

    /** Nothing to commit (and, with untracked shown, nothing new). */
    fun clean(s: GitStatus): Boolean = s.total == 0

    fun split(path: String): Pair<String, String> {
        val p = path.trimEnd('/')
        val i = p.lastIndexOf('/')
        return if (i < 0) p to "" else p.substring(i + 1) to p.substring(0, i)
    }
}

/** What the header shows. [rel] = parsed relative time (null = unknown: the raw text is shown). */
data class GitHeader(val name: String, val top: String, val branch: String?, val detachedAt: String?, val upstream: String?,
                     val ahead: Int?, val behind: Int?, val upstreamGone: Boolean, val subject: String?, val rel: GitRelTime?,
                     val relRaw: String?)

object GitHeaderModel {
    fun of(r: GitRepo): GitHeader {
        val top = r.top.trimEnd('/').ifEmpty { "/" }
        val name = top.substringAfterLast('/').ifEmpty { top }
        val gone = r.upstream != null && r.ahead == null && r.behind == null
        return GitHeader(name, top, r.branch, r.detachedAt, r.upstream, r.ahead, r.behind, gone, r.lastSubject,
            r.lastRelTime?.let { GitParser.relTime(it) }, r.lastRelTime)
    }

    /** In sync with its upstream (0 ahead, 0 behind). */
    fun inSync(h: GitHeader): Boolean = h.upstream != null && h.ahead == 0 && h.behind == 0
}

/**
 * WORKSPACE_CONTRACT §9 rev 3, R2: the status / worktree-diff builders refuse a repo whose Git filter driver can't be blanked
 * safely ("fatal: unsafe filter driver name", exit 3). The screen shows plain words for it instead of the raw git text.
 */
object GitFilterGuard {
    const val MARK = "fatal: unsafe filter driver name"
    fun refused(text: String?): Boolean = text != null && text.contains(MARK)
}

/**
 * C15 F1 (emulator vc32, big-diff.log): what a diff / show page does with one exec result. The cap is checked FIRST: a
 * capped stream ends git on the cut pipe (exit ≠ 0), and GitParser.failure() would then return the raw diff text as an
 * "error". A refusal or a real git error is short and never fills the cap.
 */
object GitCap {
    enum class Outcome { TOO_LARGE, CUT_ERROR, FAILURE, PARSE }

    /**
     * review-sec-vc33 NIT 1: the exec's capped stream fills to exactly the cap before it is cut, so only a full stdout
     * means "too large". The exec's truncated flag is set when EITHER stream passes the cap.
     */
    fun capped(size: Int, cap: Int): Boolean = size >= cap

    /** Truncated with a short stdout = stderr passed the cap: a git error too long to show, never "too large". */
    fun stderrCut(truncated: Boolean, size: Int, cap: Int): Boolean = truncated && !capped(size, cap)

    fun outcome(truncated: Boolean, size: Int, cap: Int, failed: Boolean): Outcome = when {
        capped(size, cap) -> Outcome.TOO_LARGE
        stderrCut(truncated, size, cap) -> Outcome.CUT_ERROR
        failed -> Outcome.FAILURE
        else -> Outcome.PARSE
    }
}

object GitOpen {
    /** Absolute path of a status entry ([top] = the repo's top folder; porcelain paths are relative to it). */
    fun abs(top: String, path: String): String {
        if (path.startsWith("/")) return path
        val t = top.trimEnd('/')
        return if (t.isEmpty()) "/$path" else "$t/$path"
    }

    /** "Open in editor" is offered for a file that exists in the work tree (not a deletion, not a both-deleted conflict). */
    fun canOpen(e: GitEntry): Boolean = when (e.area) {
        GitArea.CONFLICT -> e.code != "DD" && e.code != "DU"
        GitArea.STAGED, GitArea.CHANGED -> e.code != "D"
        GitArea.UNTRACKED -> true
    }

    /** The line "Open in editor" goes to: the first changed line of [d] in the new numbering, else 1. */
    fun line(d: DiffResult?): Int = d?.firstNewLine?.takeIf { it > 0 } ?: 1

    /** M9 (1.0): a conflict's first `<<<<<<<` line when the combined diff shows one, else [line]. */
    fun line(p: ParsedDiff): Int = if (p.firstConflictLine > 0) p.firstConflictLine else line(p.diff)

    /**
     * M9 (1.0): the conflict page never says "No text changes": an unmerged path whose diff has no hunks (git printed only
     * "* Unmerged path", or a both-deleted entry) gets the plain "not merged yet" words instead.
     */
    fun unmergedNoDiff(e: GitEntry, p: ParsedDiff): Boolean = e.area == GitArea.CONFLICT && p.diff.hunks.isEmpty()

    /** Which diff a status entry shows: staged = `git diff --cached`, changed / conflict = work tree, untracked = file. */
    enum class Source { STAGED, WORKTREE, UNTRACKED }

    fun source(e: GitEntry): Source = when (e.area) {
        GitArea.STAGED -> Source.STAGED
        GitArea.UNTRACKED -> Source.UNTRACKED
        else -> Source.WORKTREE
    }
}

/** `git show` for the commit page: the stat block's lines + one parsed patch per file (each collapsible). */
data class ShowFile(val path: String, val parsed: ParsedDiff)

data class ShowPage(val commit: GitCommit?, val stat: List<String>, val files: List<ShowFile>, val cut: Boolean)

object GitShowModel {
    /** [cut] = the exec cap (1 MiB) cut the output: the last file may be partial. */
    fun of(out: String, cut: Boolean): ShowPage {
        val s: GitShow = try { GitParser.show(out) } catch (e: Throwable) { GitShow(null, "", "", emptyList()) }
        val stat = s.stat.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        val files = s.files.mapIndexed { i, f: GitFilePatch -> ShowFile(f.path, UnifiedDiff.parse(f.patch, cut && i == s.files.lastIndex)) }
        return ShowPage(s.commit, stat, files, cut)
    }
}

/** History rows: the last ≤ 50 commits (W-9). */
object GitHistory {
    const val N = 50
    fun rel(c: GitCommit): GitRelTime? = GitParser.relTime(c.relTime)
}

/**
 * N-1 (1.0, contract rev 5, tools10): an untracked symbolic link's target as the page shows it. The target is the server's
 * raw link text (any bytes but NUL), so it is cleaned for display only: C0/C1 controls and DEL, bidi controls
 * (sec-0.5 N-3's set) and the invisible / line-breaking characters (sec-vc32 NIT 2's set) each become U+FFFD, so a target
 * can't reorder, hide or break the line it sits on. Capped at [MAX] chars (PATH_MAX is 4,096 bytes) with "…".
 */
object GitLink {
    const val MAX = 4096

    fun shown(target: String): String {
        val sb = StringBuilder(minOf(target.length, MAX) + 1)
        var i = 0
        while (i < target.length && sb.length < MAX) {
            val c = target.codePointAt(i)
            i += Character.charCount(c)
            sb.appendCodePoint(if (hidden(c)) 0xFFFD else c)
        }
        if (i < target.length) sb.append('…')
        return sb.toString()
    }

    /** N11: git's stderr for the error box — the same cleaning, but newlines and tabs stay (it is multi-line text). */
    fun shownMultiline(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text.codePointAt(i)
            i += Character.charCount(c)
            if (c == '\r'.code) continue
            sb.appendCodePoint(if (c == '\n'.code || c == '\t'.code) c else if (hidden(c)) 0xFFFD else c)
        }
        return sb.toString()
    }

    internal fun hidden(c: Int): Boolean = c < 0x20 || c == 0x7F || c in 0x80..0x9F ||
        c in 0x202A..0x202E || c in 0x2066..0x2069 || c == 0x200E || c == 0x200F || c == 0x061C ||
        c == 0x2028 || c == 0x2029 || c == 0x200B || c == 0x2060 || c == 0xFEFF

    /** "Open in editor" is never offered for a link (the editor would open what it points to). */
    fun canOpen(): Boolean = false
}
