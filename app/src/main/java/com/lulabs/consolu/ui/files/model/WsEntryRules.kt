package com.lulabs.consolu.ui.files.model

import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry

/*
 * Consolu 0.5 "Workspace" (lane files05, WORKSPACE_CONTRACT §5 "Files"): which Files entries show the workspace tools —
 * folder ⋮ Find in folder / Git status, file sheet Follow log. Pure Kotlin, JVM-tested (test/jvm/files/Files05Test.kt).
 * Nothing here talks to a server; the commands themselves are built by core/ws (W-2).
 */
object WsEntryRules {
    /** core/ws refuses longer path arguments (WsQuote.checkArg: 4,096 UTF-8 bytes). */
    const val MAX_ARG_BYTES = 4096

    /**
     * A path the core/ws builders can take as one argument: absolute, no NUL / CR / LF (refused in every argument, W-2),
     * at most [MAX_ARG_BYTES] UTF-8 bytes, valid UTF-16 (no lone surrogate). An entry that fails this gets no tool entry
     * at all rather than a button that can only fail.
     */
    fun argOk(path: String): Boolean {
        if (!path.startsWith("/")) return false
        var i = 0
        while (i < path.length) {
            val c = path[i]
            if (c == '\u0000' || c == '\r' || c == '\n') return false
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= path.length || !Character.isLowSurrogate(path[i + 1])) return false
                i += 2; continue
            }
            if (Character.isLowSurrogate(c)) return false
            i++
        }
        return path.toByteArray(Charsets.UTF_8).size <= MAX_ARG_BYTES
    }

    // ---------------------------------------------------------------------------------------------------- Find in folder

    /** Folder ⋮ "Find in folder": any listable folder whose path core/ws can take. */
    fun canFind(dir: String): Boolean = dir.isNotEmpty() && argOk(dir)

    // ---------------------------------------------------------------------------------------------------- Git status

    /**
     * The listing holds a `.git` entry git itself would use: a folder (normal repo), a file (the "gitdir:" file of a
     * worktree or submodule) or a symlink to either. A dangling `.git` link and odd types (fifo, socket) don't count.
     */
    fun hasGitEntry(listing: List<RemoteEntry>): Boolean = listing.any { e ->
        e.name == ".git" && when (e.type) {
            EntryType.DIRECTORY, EntryType.FILE -> true
            EntryType.SYMLINK -> e.linkTargetType == EntryType.DIRECTORY || e.linkTargetType == EntryType.FILE
            EntryType.OTHER -> false
        }
    }

    /**
     * Folder ⋮ "Git status" for [dir]: the finished listing of [dir] has a `.git` entry ([listingHasGit]), or [dir] is a
     * pinned project — or lies inside one — that is already known to be a repo. Known = [known] (the Projects card's git
     * probe, or an earlier listing of that pin with `.git`, see [RepoHints]); the deepest pin holding [dir] with a known
     * answer decides (a pin the probe called "not a repo" hides it even under a shallower repo pin). Unknown pins never
     * show it: no guessing (W-13).
     */
    fun showGitStatus(dir: String, listingHasGit: Boolean, pins: List<String>, known: (String) -> Boolean?): Boolean {
        if (!canFind(dir)) return false
        if (listingHasGit) return true
        val holding = pins.map { FsPath.normalize(it) }.distinct().filter { FsPath.isWithin(dir, it) }.sortedByDescending { it.length }
        for (p in holding) known(p)?.let { return it }
        return false
    }

    // ---------------------------------------------------------------------------------------------------- Follow log

    /** Compressed / archived logs: `tail -F` would show bytes, not lines. */
    private val COMPRESSED = listOf(".gz", ".xz", ".bz2", ".zst", ".lz4", ".lzma", ".lz", ".z", ".zip", ".7z", ".tar", ".tgz")

    /** Binary login records under /var/log (and their rotations, e.g. wtmp.1): not text. */
    private val BINARY_NAMES = setOf("wtmp", "btmp", "utmp", "lastlog", "faillog", "tallylog")

    /** Plain-text log endings (case-insensitive): name.log, name.out, name.err, and numbered rotations name.log.1 … */
    private val LOG_NAME = Regex("^.+\\.(log|out|err)(\\.[0-9]{1,4})?$", RegexOption.IGNORE_CASE)

    const val VAR_LOG = "/var/log"

    /**
     * File sheet "Follow log": a regular file (or a symlink to one) that is under /var/log at any depth, or whose name is
     * `*.log`, `*.out`, `*.err` (also numbered rotations `*.log.1`). Never folders, broken links, fifos / sockets /
     * devices, compressed rotations (`.gz`, `.xz`, `.zst`, …), systemd's binary `*.journal` files, the binary login records
     * (wtmp, btmp, lastlog, …), names that weren't valid UTF-8 (the shown name isn't the real one) or paths core/ws
     * can't take ([argOk]).
     */
    fun followable(e: RemoteEntry): Boolean {
        val isFile = e.type == EntryType.FILE || (e.type == EntryType.SYMLINK && e.linkTargetType == EntryType.FILE)
        if (!isFile) return false
        if (e.rawName != null) return false
        if (!argOk(e.path)) return false
        val lower = e.name.lowercase(java.util.Locale.ROOT)
        if (COMPRESSED.any { lower.endsWith(it) }) return false
        if (lower.endsWith(".journal") || lower.endsWith(".journal~")) return false
        val stem = lower.substringBefore('.')
        val logName = LOG_NAME.matches(e.name)
        if (!logName && (stem in BINARY_NAMES || lower.substringBefore('-') in BINARY_NAMES)) return false
        return underVarLog(e.path) || logName
    }

    /** /var/log itself excluded (it's a folder); "/var/logs/x" or "/var/log2/x" are not under it. */
    fun underVarLog(path: String): Boolean = path.startsWith("$VAR_LOG/") && FsPath.normalize(path) == path

    // ---------------------------------------------------------------------------------------------------- sudo (W-3)

    /** What Follow log does after the readability check (SFTP open as the login user, never as root). */
    enum class FollowStep {
        /** The login user can read it: follow without sudo. */
        FOLLOW,
        /** Permission denied, and `sudo -n true` already works (FilesHub's root probe): offer "Follow log with sudo". */
        OFFER_SUDO,
        /** Permission denied, and sudo -n doesn't work: plain words, no sudo. */
        EXPLAIN_DENIED,
        /** Permission denied, root probe still running: ask it first, then decide again. */
        PROBE_ROOT,
        /** Anything else (gone, connection lost, …): the error text. */
        FAILED,
        /**
         * 1.2.24 C59-B (fix87 item 9a, rev-vc70 SHOULD-1 Files side): permission denied and the sudo check didn't answer
         * (hang / timeout / signal / failed exec): say so and offer Try again — never "no sudo".
         */
        NO_ANSWER,
    }

    /**
     * W-3: sudo only for a file the login user can't read AND only when the root probe already said `sudo -n` works.
     * [denied] = the SFTP open failed with PERMISSION_DENIED; [readable] = it opened; [rootProbe] = FilesHub.Conn.rootProbe.
     */
    fun followStep(readable: Boolean, denied: Boolean, rootProbe: Boolean?): FollowStep = when {
        readable -> FollowStep.FOLLOW
        !denied -> FollowStep.FAILED
        rootProbe == true -> FollowStep.OFFER_SUDO
        rootProbe == false -> FollowStep.EXPLAIN_DENIED
        else -> FollowStep.PROBE_ROOT
    }

    /**
     * 1.2.24 C59-B (fix87 item 9a): the step after FilesHub.probeRoot answered a PROBE_ROOT. [ok] = the callback's value,
     * [probeNow] = Conn.rootProbe right then (the hub stores only a real answer). Before, a timed-out check (ok = false,
     * nothing stored) read as EXPLAIN_DENIED — "sudo doesn't work" for a server that never replied.
     */
    fun followAfterProbe(ok: Boolean, probeNow: Boolean?): FollowStep = when {
        ok -> FollowStep.OFFER_SUDO
        probeNow == false -> FollowStep.EXPLAIN_DENIED
        else -> FollowStep.NO_ANSWER
    }
}
