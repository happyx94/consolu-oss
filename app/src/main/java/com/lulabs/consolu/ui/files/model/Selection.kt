package com.lulabs.consolu.ui.files.model

import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry

/*
 * Consolu 0.2 Files (lane files-ui): multi-select state, the delete-confirm rule, copy/move target checks and the
 * back-stack. Pure Kotlin.
 */
class Selection {
    private val paths = LinkedHashSet<String>()
    var active = false; private set

    val count: Int get() = paths.size
    fun contains(path: String) = path in paths
    fun paths(): List<String> = paths.toList()

    /** Long-press: enter selection mode with [path] selected. */
    fun start(path: String) { active = true; paths.add(path) }
    /** Tap in selection mode. Leaving the last one selected ends selection mode (CX / One UI behaviour). */
    fun toggle(path: String) {
        if (!paths.remove(path)) paths.add(path)
        if (paths.isEmpty()) active = false
    }
    fun selectAll(visible: List<String>) { active = true; paths.addAll(visible) }
    /** Select-all button: all when not all visible are selected, else none (and stay in selection mode). */
    fun toggleAll(visible: List<String>) {
        if (visible.isNotEmpty() && visible.all { it in paths }) paths.removeAll(visible.toSet()) else paths.addAll(visible)
        active = true
    }
    fun allSelected(visible: List<String>) = visible.isNotEmpty() && visible.all { it in paths }
    fun clear() { paths.clear(); active = false }
    /** After a refresh: drop paths that are gone; ends selection mode when nothing is left. */
    fun retain(existing: Collection<String>) {
        val keep = existing.toHashSet()
        paths.retainAll(keep)
        if (paths.isEmpty()) active = false
    }
    /** Selected entries in the given (visible) order. */
    fun pick(list: List<RemoteEntry>): List<RemoteEntry> = list.filter { it.path in paths }
}

/** What the delete confirmation must ask. */
data class DeletePlan(
    val count: Int,
    /** Any real directory in the set (symlinks to folders only remove the link): removeTree. */
    val recursive: Boolean,
    val underEtc: Boolean,
    val asRoot: Boolean,
    /** Typed confirmation needed: anything under /etc or any recursive delete. */
    val typed: Boolean,
    /** What to type: the item's name (one item), else the count as digits (no IME switch needed in any language). */
    val typedTarget: String,
    /** Never allowed ("/", or the folder you're standing in from its own listing can't happen; "/" can). */
    val blocked: Boolean,
)

object DeleteRule {
    fun plan(items: List<RemoteEntry>, asRoot: Boolean): DeletePlan {
        val recursive = items.any { it.type == EntryType.DIRECTORY }
        val etc = items.any { FsPath.isUnderEtc(it.path) }
        val blocked = items.any { FsPath.normalize(it.path) == "/" }
        val typed = recursive || etc
        // fix10 NIT-2-01: a name with invisible / bidi characters can't be typed back, so one such item asks for "1".
        val target = if (items.size == 1 && !Names.hasHidden(items[0].name)) items[0].name else items.size.toString()
        return DeletePlan(items.size, recursive, etc, asRoot, typed, target, blocked)
    }

    /** Typed input matches: exact (case-sensitive, a config name is case-sensitive), surrounding spaces ignored. */
    fun matches(plan: DeletePlan, typed: String): Boolean = !plan.blocked && (!plan.typed || typed.trim() == plan.typedTarget)
}

/** Copy / Move target checks for the folder-picker mode. */
object TransferPlan {
    enum class Problem { SAME_FOLDER, INTO_ITSELF, NOTHING }

    fun check(sources: List<String>, targetDir: String, move: Boolean): Problem? {
        if (sources.isEmpty()) return Problem.NOTHING
        val t = FsPath.normalize(targetDir)
        if (sources.any { FsPath.isSelfOrDescendant(t, FsPath.normalize(it)) }) return Problem.INTO_ITSELF
        // moving into the folder they're already in does nothing; copying there makes "name (1)" copies (allowed)
        if (move && sources.all { FsPath.parent(FsPath.normalize(it)) == t }) return Problem.SAME_FOLDER
        return null
    }

    /**
     * fix10 RC9-E05: the picker's "Copy/Move N items here" state for the open folder. NOTHING (button off) until the
     * folder's listing has completed ([listed]); the screen re-runs this whenever a listing completes or fails.
     */
    fun pickProblem(sources: List<String>, targetDir: String, move: Boolean, listed: Boolean): Problem? =
        if (targetDir.isEmpty() || !listed) Problem.NOTHING else check(sources, targetDir, move)

    /**
     * fix10 SHOULD-2-05: Move + Replace onto an existing real FOLDER is refused (a server without posix-rename would
     * delete that folder tree with one tap). [clashTargets] = the entries already in the target folder that the
     * moved items collide with (lstat types). A link to a folder is fine: Replace swaps only the link.
     */
    fun replaceRefused(move: Boolean, clashTargets: List<RemoteEntry>): Boolean =
        move && clashTargets.any { it.type == EntryType.DIRECTORY }

    /** Destination path for [source] in [targetDir]; KEEP_BOTH-style when it's a copy into its own folder. */
    fun destination(source: String, targetDir: String, existing: Set<String>, copyHere: Boolean): String {
        val name = FsPath.name(source)
        val n = if (copyHere) Names.keepBoth(name, existing + name) else name
        return FsPath.join(FsPath.normalize(targetDir), n)
    }
}

/**
 * Folder history. System back walks it (previous folder, then leave the screen); breadcrumb / Up push. Each entry
 * remembers the list's scroll anchor (first visible path + pixel offset) so going back lands where you were.
 */
class NavStack(private val max: Int = 64) {
    data class Frame(val path: String, val anchorPath: String? = null, val anchorOffset: Int = 0)

    private val frames = ArrayList<Frame>()
    val depth: Int get() = frames.size
    fun current(): Frame? = frames.lastOrNull()

    /** Go to [path]. [leaving] = the scroll anchor of the folder being left. Same path = no new frame. */
    fun push(path: String, leaving: Frame? = null) {
        if (leaving != null && frames.isNotEmpty() && frames.last().path == leaving.path) frames[frames.size - 1] = leaving
        if (frames.lastOrNull()?.path == path) return
        frames.add(Frame(path))
        while (frames.size > max) frames.removeAt(0)
    }

    /**
     * files10 (1.0, dev-emu-vc35 N8): a jump (a ★ / quick chip, Home, a link's target, Show in Files) collapses the
     * history, so Back after it is never 10+ presses. [keepOrigin] (what Files uses for every jump) keeps the folder
     * being left, with its scroll anchor: history = [origin, path], Back → origin → leave. keepOrigin = false keeps only
     * [path]. Same path as the current folder = [push] (nothing collapses). Folder taps, the breadcrumb and Up keep
     * using [push] (normal folder Back).
     */
    fun jump(path: String, leaving: Frame? = null, keepOrigin: Boolean = true) {
        val cur = frames.lastOrNull()
        if (cur?.path == path) { push(path, leaving); return }
        val origin = if (leaving != null && cur != null && cur.path == leaving.path) leaving else cur
        frames.clear()
        if (keepOrigin && origin != null) frames.add(origin)
        frames.add(Frame(path))
    }

    /** Back: the previous frame (with its scroll anchor), or null when this is the first folder. */
    fun pop(): Frame? {
        if (frames.size <= 1) return null
        frames.removeAt(frames.size - 1)
        return frames.last()
    }

    fun updateAnchor(anchorPath: String?, offset: Int) {
        if (frames.isEmpty()) return
        frames[frames.size - 1] = frames.last().copy(anchorPath = anchorPath, anchorOffset = offset)
    }

    /** Serialised for onSaveInstanceState: one frame per line, fields tab-separated + escaped. */
    fun encode(): String = frames.joinToString("\n") { listOf(it.path, it.anchorPath ?: "", it.anchorOffset.toString()).joinToString("\t") { s -> Esc.enc(s) } }

    fun restore(s: String?) {
        frames.clear()
        if (s.isNullOrEmpty()) return
        for (line in s.split('\n')) {
            val f = line.split('\t').map { Esc.dec(it) }
            if (f.isEmpty() || !f[0].startsWith("/")) continue
            frames.add(Frame(f[0], f.getOrNull(1)?.ifEmpty { null }, f.getOrNull(2)?.toIntOrNull() ?: 0))
        }
    }
}

/** Escapes \ \n \t \r = for the line formats in this package. */
object Esc {
    fun enc(s: String): String {
        val sb = StringBuilder(s.length + 4)
        for (c in s) when (c) {
            '\\' -> sb.append("\\\\")
            '\n' -> sb.append("\\n")
            '\t' -> sb.append("\\t")
            '\r' -> sb.append("\\r")
            '=' -> sb.append("\\e")
            else -> sb.append(c)
        }
        return sb.toString()
    }

    fun dec(s: String): String {
        if (!s.contains('\\')) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    '\\' -> sb.append('\\')
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    'e' -> sb.append('=')
                    else -> { sb.append(c); sb.append(s[i + 1]) }
                }
                i += 2
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }
}
