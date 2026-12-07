package com.lulabs.consolu.core.edit

import com.lulabs.consolu.core.sftp.ConflictPolicy
import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.FsError
import com.lulabs.consolu.core.sftp.FsException
import com.lulabs.consolu.core.sftp.RemoteEntry
import com.lulabs.consolu.core.sftp.RemoteFs
import com.lulabs.consolu.core.sftp.SftpPaths
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/*
 * Consolu core/edit — open / config-safe save / restore / reload / backups (D-7, D-9, D-10, D-11). Pure JVM; blocking:
 * call from one background thread (EditSession.io), never Android's main thread.
 *
 * Channels: [fs] is the client the editor was opened with (FilesHub client(asRoot)). [rootFs] (optional, added) lets
 * one engine serve both channels: open(viaRoot = true) uses rootFs, or fs when fs itself is the root client.
 * Opened.viaRoot records the channel actually used; save/restore/backups use the same channel.
 *
 * save() = D-10: CONFLICT → LOCAL_CHECK → PRE_CHECK → BACKUP → WRITE → POST_CHECK → VERIFY. The returned steps list
 * has one Step per StepId in that order (a check step per PRE/POST validator), up to the step that blocked.
 * Nothing here logs or prints file content.
 *
 * secfix03 (sec-0.3 MUST-1, SHOULD-2, NIT-4, NIT-5): nothing is written THROUGH a symlink that wasn't there at open
 * time. The PRE_CHECK temp copy is made by [RemoteFs.createExclusive] (SFTP open(CREAT|EXCL): any existing name, a
 * planted link included, is refused; the bytes go through that handle) and lstat-checked right before the check reads
 * it. CONFLICT lstats the real path (a link there = changed). WRITE first re-checks the real path against the CONFLICT
 * snapshot (type, owner, mode, and the bytes for files up to [REHASH_MAX]), then uses [RemoteFs.uploadNoFollow], so a
 * link that appeared at the real path is refused, never followed. Text with a lone UTF-16 surrogate is refused before
 * any server work. Restores read backups only through plain folders (no link in the chain).
 */
class SaveEngine(
    private val fs: RemoteFs,
    private val exec: Exec,
    private val home: String,
    private val loginUser: String,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Added: the root client (`sudo -n <sftp-server>`), when one is open. */
    private val rootFs: RemoteFs? = null,
    /** Added (secfix03, tests only): temp-name tags; null = 6 SecureRandom chars [a-z0-9], the only production value. */
    private val tempTags: (() -> String)? = null,
) {
    companion object {
        /** D-7: newest copies kept per file. */
        const val KEEP_BACKUPS = 10
        const val BACKUP_DIR = ".consolu/backups"
        const val ROOT_FALLBACK_DIR = "/var/backups/consolu"
        private val BAK_NAME = Regex("^(\\d{8}-\\d{6})-.+\\.bak$")
        /** Biggest file restore()/force-save backups will move through memory. */
        const val MAX_COPY_BYTES = 16 shl 20
        /** secfix03 (SHOULD-2): files up to this size are re-read and byte-compared right before WRITE (= the edit limit). */
        const val REHASH_MAX = TextCodec.EDIT_LIMIT
        private const val DIR_MODE = 0x1C0 // 0700
        private const val TEMP_MODE = 0x180 // 0600

        /** "<yyyyMMdd-HHmmss>" in UTC. */
        fun stamp(millis: Long): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(millis))

        /** Name-safe basename for backup dirs/files: letters/digits of any script and ._- kept, the rest '_', ≤ 80 chars. */
        fun sanitize(name: String): String {
            val sb = StringBuilder()
            var i = 0
            while (i < name.length && sb.length < 80) {
                val cp = name.codePointAt(i)
                val n = Character.charCount(cp)
                val ok = (cp !in 0xDC80..0xDCFF) && (Character.isLetterOrDigit(cp) || cp == '.'.code || cp == '_'.code || cp == '-'.code)
                if (ok) sb.appendCodePoint(cp) else sb.append('_')
                i += n
            }
            val s = sb.toString().trimStart('.')
            return if (s.isEmpty()) "file" else s
        }

        /** fix20-host (UX S10b): `<stamp>-<sanitised basename>.<origin tag>.bak` (BAK_NAME still matches it). */
        fun backupName(stamp: String, realPath: String, origin: BackupOrigin): String =
            "$stamp-${sanitize(SftpPaths.name(realPath))}.${origin.tag}.bak"

        /**
         * fix20-host (UX S10b): the origin tag of backup [name] of the file at [realPath]; null = an untagged (pre-0.4)
         * backup or not a backup name. Matched against this file's own sanitised basename, so a file that is itself named
         * `x.save` (old backup `<stamp>-x.save.bak`) is never read as a tagged backup of `x`.
         */
        fun originOf(name: String, realPath: String): BackupOrigin? {
            if (!BAK_NAME.matches(name) || name.length <= STAMP_PREFIX) return null
            val rest = name.substring(STAMP_PREFIX)
            val base = sanitize(SftpPaths.name(realPath))
            return BackupOrigin.values().firstOrNull { rest == "$base.${it.tag}.bak" }
        }

        /** "yyyyMMdd-HHmmss-" — the stamp and its dash at the start of every backup name. */
        private const val STAMP_PREFIX = 16

        /** "<first 12 hex of sha-256(real path)>-<sanitised basename>" (D-7). */
        fun backupKey(realPath: String): String =
            TextCodec.sha256(SftpPaths.encode(realPath)).substring(0, 12) + "-" + sanitize(SftpPaths.name(realPath))
    }

    private val rnd = SecureRandom()
    @Volatile private var loginUidCache: Int? = null
    @Volatile private var rootHomeCache: String? = null
    private val userNames = java.util.concurrent.ConcurrentHashMap<Int, String>()
    private val groupNames = java.util.concurrent.ConcurrentHashMap<Int, String>()

    private fun channel(viaRoot: Boolean): RemoteFs = when {
        !viaRoot -> fs
        rootFs != null -> rootFs
        fs.isRoot -> fs
        else -> throw FsException(FsError.ROOT_UNAVAILABLE, null, "No root channel is open")
    }

    /** uid of the login user = owner of its home dir (one stat; `id -u` as a fallback). */
    fun loginUid(): Int {
        loginUidCache?.let { return it }
        val uid = try { fs.stat(home).uid } catch (e: FsException) {
            if (e.error == FsError.CONNECTION_LOST) throw e
            val o = exec.run(Validators.wrap("id -u", false), 10_000)
            o.stdout.trim().toIntOrNull() ?: -1
        }
        if (uid >= 0) loginUidCache = uid
        return uid
    }

    /** "root" / the login user's name / "uid N" for an entry's owner (added, for the result checklist). */
    fun ownerLabel(e: RemoteEntry): String = when {
        e.ownerName != null -> e.ownerName
        e.uid == 0 -> "root"
        e.uid == loginUidCache -> loginUser
        else -> "uid ${e.uid}"
    }

    /** Can the login user save [path] on the user channel (dir writable for the temp + rename, file writable)? (added) */
    fun userCanWrite(path: String): Boolean {
        val dir = SftpPaths.parent(path)
        return try {
            val o = exec.run(Validators.wrap("test -w ${Validators.quote(dir)} && { test ! -e ${Validators.quote(path)} || test -w ${Validators.quote(path)}; }", false), 10_000)
            o.exit == 0
        } catch (e: IllegalArgumentException) { false }
    }

    // ------------------------------------------------------------------------------------------------ open
    fun open(path: String, viaRoot: Boolean, limit: Int = TextCodec.EDIT_LIMIT): Opened {
        val ch = channel(viaRoot)
        val l = ch.lstat(path)
        val real = if (l.type == EntryType.SYMLINK) ch.realpath(path) else path
        val st0 = if (l.type == EntryType.SYMLINK) ch.stat(real) else l
        if (st0.type == EntryType.DIRECTORY) throw FsException(FsError.IS_A_DIRECTORY, path, "Is a folder: $path")
        if (st0.type != EntryType.FILE) throw FsException(FsError.FAILURE, path, "Not a regular file: $path")
        val owner = st0.uid == loginUid()
        val st = named(ch, real, st0)
        if (st.size > limit) {
            return Opened(path, real, st, ByteArray(0), "",
                Decoded.Refused(Refusal.TOO_BIG, "The file is ${st.size} bytes; the editor opens files up to $limit bytes."), ch.isRoot, owner)
        }
        val bytes = readCapped(ch, real, limit + 1)
        return Opened(path, real, st, bytes, TextCodec.sha256(bytes), TextCodec.decode(bytes, limit), ch.isRoot, owner)
    }

    private fun readCapped(ch: RemoteFs, path: String, cap: Int): ByteArray {
        ch.openRead(path).use { ins ->
            val out = java.io.ByteArrayOutputStream(minOf(cap, 64 * 1024))
            val buf = ByteArray(32 * 1024)
            while (out.size() < cap) {
                val n = ins.read(buf, 0, minOf(buf.size, cap - out.size()))
                if (n < 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    private fun opened(ch: RemoteFs, path: String, real: String, st0: RemoteEntry, bytes: ByteArray): Opened {
        loginUidSafe()
        val st = named(ch, real, st0)
        return Opened(path, real, st, bytes, TextCodec.sha256(bytes), TextCodec.decode(bytes), ch.isRoot, st.uid == (loginUidCache ?: -2))
    }

    // ------------------------------------------------------------------------------------------------ 1.2.16 fix75
    /** One lstat of [opened]'s real path on the channel it was opened through (no read): null = no such file. */
    fun peek(opened: Opened): RemoteEntry? {
        val ch = channel(opened.viaRoot)
        return try { ch.lstat(opened.realPath) } catch (e: FsException) { if (e.error == FsError.NO_SUCH_FILE) null else throw e }
    }

    /** The banner's Compare: the server's bytes now (≤ [limit]) with the lstat they go with; null = not a regular file or too big. */
    fun readNow(opened: Opened, limit: Int = TextCodec.EDIT_LIMIT): Pair<RemoteEntry, ByteArray>? {
        val ch = channel(opened.viaRoot)
        val st = ch.lstat(opened.realPath)
        if (st.type != EntryType.FILE || st.size > limit) return null
        val b = readCapped(ch, opened.realPath, limit + 1)
        return if (b.size > limit) null else st to b
    }

    // ------------------------------------------------------------------------------------------------ save
    private fun ms(t0: Long) = (System.nanoTime() - t0) / 1_000_000

    fun save(opened: Opened, newText: String, options: SaveOptions, progress: (StepId) -> Unit = {}): SaveResult {
        val steps = ArrayList<Step>()
        val dec = opened.decoded as? Decoded.Text
            ?: return SaveResult.Blocked(steps, Block.WRITE_FAILED, null, "This file isn't editable text, so it can't be saved from the editor.")
        val ch = try { channel(opened.viaRoot) } catch (e: FsException) {
            return SaveResult.Blocked(steps, Block.PERMISSION_DENIED, null, "The root channel isn't open, so this file can't be saved with sudo right now.")
        }
        // secfix03 (sec-0.3 NIT-5): a lone UTF-16 surrogate (pasted / IME input) can't be written as UTF-8 — say where, before any server work.
        TextCodec.unpairedSurrogate(newText)?.let { (line, col) ->
            return SaveResult.Blocked(steps, Block.WRITE_FAILED, null,
                "Not saved — line $line, column $col has a broken character (half of an emoji or symbol) that can't be written as UTF-8. Delete it and save again.")
        }

        // 1. CONFLICT: re-stat + re-read, sha-256 against what was opened (and the link still pointing at the same file).
        progress(StepId.CONFLICT)
        var t0 = System.nanoTime()
        var theirs: ByteArray? = null
        var cur: RemoteEntry? = null
        var linkMoved = false
        try {
            if (opened.isLink) {
                val r = try { ch.realpath(opened.path) } catch (e: FsException) { if (e.error == FsError.NO_SUCH_FILE) null else throw e }
                linkMoved = r != opened.realPath
            }
            // lstat, not stat (secfix03): realPath is already resolved, so a link there appeared after open — never read through it.
            cur = try { ch.lstat(opened.realPath) } catch (e: FsException) { if (e.error == FsError.NO_SUCH_FILE) null else throw e }
            if (cur != null) theirs = if (cur.type == EntryType.FILE) readCapped(ch, opened.realPath, MAX_COPY_BYTES + 1) else null
        } catch (e: FsException) {
            return blockedFs(steps, StepId.CONFLICT, ms(t0), e, false)
        }
        val gone = cur == null || cur.type != EntryType.FILE
        val same = !gone && !linkMoved && theirs != null && TextCodec.sha256(theirs) == opened.sha256
        if (!same && !options.force) {
            val (why, kind) = when {
                cur?.type == EntryType.SYMLINK -> "The file was replaced by a link since you opened it." to ConflictKind.REPLACED_BY_LINK
                gone && cur != null -> "The file was replaced by something that isn't a regular file." to ConflictKind.NOT_A_FILE
                gone -> "The file is no longer on the server." to ConflictKind.REMOVED
                linkMoved -> "The link now points somewhere else." to ConflictKind.LINK_MOVED
                else -> "Changed on the server since you opened it." to ConflictKind.CHANGED
            }
            steps.add(Step(StepId.CONFLICT, StepStatus.FAILED, ms(t0), null, null, why))
            return SaveResult.Blocked(steps, Block.CONFLICT, theirs?.takeIf { it.size <= MAX_COPY_BYTES }, why, conflict = kind)
        }
        steps.add(Step(StepId.CONFLICT, StepStatus.OK, ms(t0), null, null,
            if (same) "Unchanged on the server since you opened it (sha-256 match)." else "Changed on the server; overwriting as you asked."))
        if (theirs != null && theirs.size > MAX_COPY_BYTES) theirs = null // too big to keep a copy of in memory (force only)

        // 2. LOCAL_CHECK: the bridge's JSON/YAML/TOML parse.
        progress(StepId.LOCAL_CHECK)
        val lc = options.localCheck
        val wantsLocal = options.checks.any { it.mode == CheckMode.LOCAL }
        if (lc != null) {
            val s = if (lc.id == StepId.LOCAL_CHECK) lc else Step(StepId.LOCAL_CHECK, lc.status, lc.ms, lc.command, lc.output, lc.detail, lc.validatorId, lc.truncated, lc.exit)
            steps.add(s)
            if (s.status == StepStatus.FAILED) {
                return SaveResult.Blocked(steps, Block.PRE_CHECK_FAILED, null, s.detail ?: "The editor's check found a problem.")
            }
        } else {
            steps.add(Step(StepId.LOCAL_CHECK, StepStatus.SKIPPED, 0, null, null,
                if (wantsLocal) "No result from the editor's parser." else "No in-app check for this file type."))
        }

        val newBytes = TextCodec.encode(newText, dec)
        if (theirs != null && newBytes.contentEquals(theirs) && !options.force) {
            // Nothing to write: the server already has exactly these bytes.
            steps.add(Step(StepId.PRE_CHECK, StepStatus.SKIPPED, 0, null, null, "Nothing changed."))
            steps.add(Step(StepId.BACKUP, StepStatus.SKIPPED, 0, null, null, "Nothing changed."))
            steps.add(Step(StepId.WRITE, StepStatus.SKIPPED, 0, null, null, "The file on the server already has this text."))
            steps.add(Step(StepId.POST_CHECK, StepStatus.SKIPPED, 0, null, null, "Nothing changed."))
            steps.add(Step(StepId.VERIFY, StepStatus.SKIPPED, 0, null, null, "Nothing changed."))
            return SaveResult.Saved(steps, opened(ch, opened.path, opened.realPath, cur!!, theirs), null, false, null, unchanged = true)
        }
        val dir = SftpPaths.parent(opened.realPath)

        // 3. PRE_CHECK on a temp copy (sshd, caddy, compose).
        progress(StepId.PRE_CHECK)
        val pre = options.checks.filter { it.mode == CheckMode.PRE_SAVE_TEMP }
        val serverOk = HashMap<String, Boolean>()
        if (pre.isEmpty()) steps.add(Step(StepId.PRE_CHECK, StepStatus.SKIPPED, 0, null, null, "No check before saving for this file."))
        for (spec in pre) {
            val s = try { preCheck(ch, spec, opened, newBytes, dir, options) } catch (e: IOException) {
                steps.add(Step(StepId.PRE_CHECK, StepStatus.FAILED, 0, null, null, "The connection dropped during the check.", spec.id))
                return SaveResult.Blocked(steps, Block.CONNECTION_LOST, null, "The connection dropped before saving. The file wasn't changed.")
            } catch (t: TempProblem) {
                // secfix03: a temp-copy problem isn't the tool's verdict, so it doesn't block as PRE_CHECK_FAILED ("<tool> found a problem").
                steps.add(t.step)
                return SaveResult.Blocked(steps, Block.WRITE_FAILED, null, t.step.detail ?: "Couldn't make the temp copy to check. The file wasn't changed.")
            }
            steps.add(s)
            serverOk[spec.id] = s.status == StepStatus.OK
            if (s.status == StepStatus.FAILED) {
                return SaveResult.Blocked(steps, Block.PRE_CHECK_FAILED, null, "Not saved — ${spec.label} found a problem.")
            }
        }

        // 4. BACKUP (outside the file's folder, D-7).
        progress(StepId.BACKUP)
        t0 = System.nanoTime()
        var backupPath: String? = null
        when {
            !options.backup -> steps.add(Step(StepId.BACKUP, StepStatus.SKIPPED, 0, null, null, "Backup turned off."))
            gone -> steps.add(Step(StepId.BACKUP, StepStatus.SKIPPED, 0, null, null, "Nothing to back up: the file wasn't on the server."))
            else -> try {
                // fix20-host (UX S10b): "before your save" vs "server version, before overwrite" (a forced save over a conflict)
                backupPath = writeBackup(ch, opened.realPath, cur!!, theirs, if (same) BackupOrigin.SAVE else BackupOrigin.OVERWRITE)
                steps.add(Step(StepId.BACKUP, StepStatus.OK, ms(t0), null, null, "Backup saved: ${SftpPaths.name(backupPath)}"))
            } catch (e: FsException) {
                steps.add(Step(StepId.BACKUP, StepStatus.FAILED, ms(t0), null, null, "Couldn't save a backup: ${e.message}"))
                if (e.error == FsError.CONNECTION_LOST) return SaveResult.Blocked(steps, Block.CONNECTION_LOST, null, "The connection dropped before saving. The file wasn't changed.")
                return SaveResult.Blocked(steps, Block.BACKUP_FAILED, null, "Not saved — couldn't keep a backup (${e.message}). Turn off \"Keep a backup\" to save anyway.")
            }
        }

        // 5. WRITE: atomic temp + rename next to the file (keeps mode, owner, the link).
        progress(StepId.WRITE)
        t0 = System.nanoTime()
        // secfix03 (sec-0.3 SHOULD-2): the file must still be what the CONFLICT step saw (the checks + backup take seconds).
        val drift = try { driftSince(ch, opened.realPath, cur, theirs) } catch (e: FsException) {
            return blockedFs(steps, StepId.WRITE, ms(t0), e, false)
        }
        if (drift != null) {
            steps.add(Step(StepId.WRITE, StepStatus.FAILED, ms(t0), null, null, "${drift.why} Nothing was written."))
            return SaveResult.Blocked(steps, Block.CONFLICT, drift.theirs, drift.why, conflict = drift.kind)
        }
        try {
            ch.uploadNoFollow(ByteArrayInputStream(newBytes), newBytes.size.toLong(), opened.realPath, ConflictPolicy.REPLACE)
        } catch (e: FsException) {
            val unknown = e.error == FsError.CONNECTION_LOST
            steps.add(Step(StepId.WRITE, StepStatus.FAILED, ms(t0), null, null, e.message))
            return when (e.error) {
                FsError.PERMISSION_DENIED -> SaveResult.Blocked(steps, Block.PERMISSION_DENIED, null,
                    if (ch.isRoot) "Permission denied, even as root: ${e.message}"
                    else "Permission denied. Saving needs write access to the file and its folder (Consolu writes a temp file next to it, then renames it) — try saving with sudo.")
                FsError.CONNECTION_LOST -> SaveResult.Blocked(steps, Block.CONNECTION_LOST, null,
                    "The connection dropped while saving. The file may or may not have been replaced — reopen it to check.", writeOutcomeUnknown = unknown)
                FsError.NO_SPACE -> SaveResult.Blocked(steps, Block.WRITE_FAILED, null, "No space left on the server. The file wasn't changed.")
                else -> SaveResult.Blocked(steps, Block.WRITE_FAILED, null, "Couldn't save: ${e.message}. The file wasn't changed.")
            }
        }
        steps.add(Step(StepId.WRITE, StepStatus.OK, ms(t0), null, null, "Written${if (ch.isRoot) " with sudo" else ""} (${newBytes.size} bytes)."))

        // 6. POST_CHECK on the saved file (nginx, sshd drop-ins, systemd).
        progress(StepId.POST_CHECK)
        var postFailed = false
        val post = options.checks.filter { it.mode == CheckMode.POST_SAVE }
        if (post.isEmpty()) steps.add(Step(StepId.POST_CHECK, StepStatus.SKIPPED, 0, null, null, "No check after saving for this file."))
        for (spec in post) {
            val s = try { runCheck(spec, opened.realPath, null, dir, options, StepId.POST_CHECK) } catch (e: IOException) {
                Step(StepId.POST_CHECK, StepStatus.FAILED, 0, null, null, "The connection dropped during the check; the file was saved.", spec.id)
            }
            steps.add(s)
            serverOk[spec.id] = s.status == StepStatus.OK
            if (s.status == StepStatus.FAILED) postFailed = true
        }

        // 7. VERIFY: re-stat size / mode / owner (and the link is still a link).
        progress(StepId.VERIFY)
        t0 = System.nanoTime()
        var after: RemoteEntry? = null
        val problems = ArrayList<String>()
        try {
            after = ch.stat(opened.realPath)
            if (after.size != newBytes.size.toLong()) problems.add("size is ${after.size} bytes, expected ${newBytes.size}")
            val c = cur
            if (c != null && !gone) {
                if (after.permissions != c.permissions) problems.add("mode changed from ${oct(c.permissions)} to ${oct(after.permissions)}")
                if (after.uid != c.uid || after.gid != c.gid) problems.add("owner changed from ${c.uid}:${c.gid} to ${after.uid}:${after.gid}" +
                    if (!ch.isRoot) " (only root can keep another user's owner)" else "")
            }
            if (opened.isLink && ch.lstat(opened.path).type != EntryType.SYMLINK) problems.add("the link was replaced by a file")
        } catch (e: FsException) {
            problems.add("couldn't re-read the file's details: ${e.message}")
        }
        val a = after?.let { named(ch, opened.realPath, it) }
        steps.add(Step(StepId.VERIFY, if (problems.isEmpty()) StepStatus.OK else StepStatus.FAILED, ms(t0), null, null,
            if (problems.isEmpty() && a != null) "Mode ${oct(a.permissions)} · owner ${ownerLabel(a)} · ${a.size} bytes." else problems.joinToString("; ")))
        // 1.2.17 fix78d (rev-vc63 NIT-6): VERIFY's stat failed → the server's time is unknown. Never keep the pre-save time
        // as the baseline (the next return would raise a false "Changed"): mark it unknown, so the drift check settles it
        // by the bytes (ServerDrift.needsBytes) instead of by size + time.
        val entry = a ?: (cur ?: opened.entry).copy(size = newBytes.size.toLong(), mtimeSec = ServerDrift.UNKNOWN_MTIME)
        val reopened = opened(ch, opened.path, opened.realPath, entry, newBytes)
        val reload = options.checks.firstOrNull { it.mode != CheckMode.LOCAL && serverOk[it.id] == true }?.reload
        return SaveResult.Saved(steps, reopened, backupPath, postFailed, if (postFailed) null else reload)
    }

    private fun blockedFs(steps: ArrayList<Step>, id: StepId, ms: Long, e: FsException, writeUnknown: Boolean): SaveResult.Blocked {
        steps.add(Step(id, StepStatus.FAILED, ms, null, null, e.message))
        return when (e.error) {
            FsError.CONNECTION_LOST, FsError.CANCELLED -> SaveResult.Blocked(steps, Block.CONNECTION_LOST, null, "The connection dropped before saving. The file wasn't changed.", writeUnknown)
            FsError.PERMISSION_DENIED -> SaveResult.Blocked(steps, Block.PERMISSION_DENIED, null, "Permission denied reading the file again before saving: ${e.message}")
            else -> SaveResult.Blocked(steps, Block.WRITE_FAILED, null, "Couldn't check the file before saving: ${e.message}")
        }
    }

    private fun oct(p: Int) = Integer.toOctalString(p and 0xFFF).padStart(3, '0')

    private fun rand6(): String {
        tempTags?.let { return it() }
        val a = "abcdefghijklmnopqrstuvwxyz0123456789"
        return String(CharArray(6) { a[rnd.nextInt(a.length)] })
    }

    /** secfix03 (SHOULD-2): why the file at [real] is no longer the CONFLICT step's snapshot, plus its current bytes. */
    private class Drift(val why: String, val theirs: ByteArray?, val kind: ConflictKind)

    /**
     * secfix03 (sec-0.3 SHOULD-2): null when [real] is still what the CONFLICT step saw ([cur] from lstat, [theirs] its
     * bytes). lstat (a link appearing there is a change); type, owner and mode; files up to [REHASH_MAX] are re-read and
     * byte-compared (catches a same-size, same-mtime edit), bigger ones compare size + mtime. The remaining window (this
     * check → the upload's own lstat → rename) is a few round trips, and the upload never follows a link.
     */
    private fun driftSince(ch: RemoteFs, real: String, cur: RemoteEntry?, theirs: ByteArray?): Drift? {
        val now = try { ch.lstat(real) } catch (e: FsException) { if (e.error == FsError.NO_SUCH_FILE) null else throw e }
        fun bytesOf(e: RemoteEntry): ByteArray? =
            if (e.type == EntryType.FILE && e.size <= MAX_COPY_BYTES) readCapped(ch, real, MAX_COPY_BYTES + 1).takeIf { it.size <= MAX_COPY_BYTES } else null
        if (now == null) return if (cur == null) null else Drift("The file was removed from the server while saving.", null, ConflictKind.REMOVED)
        if (cur == null) return Drift("A file appeared at this path on the server while saving.", bytesOf(now), ConflictKind.APPEARED)
        if (now.type != cur.type) return when (now.type) {
            EntryType.SYMLINK -> Drift("The file was replaced by a link while saving.", bytesOf(now), ConflictKind.REPLACED_BY_LINK)
            // a file replaced a non-file (forced save over a folder) → its bytes are new content; else it's no longer a file
            else -> Drift("The file was replaced on the server while saving.", bytesOf(now),
                if (now.type == EntryType.FILE) ConflictKind.CHANGED else ConflictKind.NOT_A_FILE)
        }
        if (now.type != EntryType.FILE) return null // a forced save over a non-file: uploadNoFollow decides (a link is refused)
        if (now.uid != cur.uid || now.gid != cur.gid || now.permissions != cur.permissions)
            return Drift("The file's owner or permissions changed on the server while saving.", bytesOf(now), ConflictKind.OWNER_MODE)
        if (theirs != null && now.size <= REHASH_MAX) {
            val b = readCapped(ch, real, REHASH_MAX + 1)
            return if (b.contentEquals(theirs)) null else Drift("The file changed on the server while saving.", b.takeIf { it.size <= REHASH_MAX }, ConflictKind.CHANGED)
        }
        if (now.size != cur.size || now.mtimeSec != cur.mtimeSec) return Drift("The file changed on the server while saving.", bytesOf(now), ConflictKind.CHANGED)
        return null
    }

    /** secfix03: a temp-copy problem — blocks as WRITE_FAILED (the file is untouched), never as "<tool> found a problem". */
    private class TempProblem(val step: Step) : Exception(step.detail)

    /**
     * PRE_SAVE_TEMP: a 0600 temp copy (same dir, /tmp when the dir can't take it), the check on it, then removed.
     * secfix03 (sec-0.3 MUST-1): made by [RemoteFs.createExclusive] — SFTP open(CREAT|EXCL) refuses any existing name (a
     * planted link included: no fallback then) and the bytes go through that same handle; no shell step creates or
     * writes it. Right before the check reads it, an lstat must show the same regular 0600 file (size, owner, mtime).
     * Temp problems throw [TempProblem]; the connection dropping throws IOException.
     */
    private fun preCheck(ch: RemoteFs, spec: ValidatorSpec, opened: Opened, newBytes: ByteArray, dir: String, options: SaveOptions): Step {
        val t0 = System.nanoTime()
        val pathIssue = pathIssue(opened.realPath)
        if (pathIssue != null) return Step(StepId.PRE_CHECK, StepStatus.NOT_AVAILABLE, 0, null, null, pathIssue, spec.id)
        val tn = SftpPaths.tempName(SftpPaths.name(opened.realPath), rand6())
        fun refuse(why: String): Nothing = throw TempProblem(Step(StepId.PRE_CHECK, StepStatus.FAILED, ms(t0), null, null, why, spec.id))
        fun lost(e: FsException) = e.error == FsError.CONNECTION_LOST || e.error == FsError.CANCELLED
        var temp = SftpPaths.join(dir, tn)
        val made: RemoteEntry = try { ch.createExclusive(temp, newBytes, TEMP_MODE) } catch (e: FsException) {
            if (lost(e)) throw IOException(e.message, e)
            if (e.error == FsError.ALREADY_EXISTS)
                refuse("Not saved — something already exists at the temp copy's name next to the file ($tn), so Consolu didn't write it or run the check. The file wasn't changed.")
            if (e.error == FsError.UNSUPPORTED) refuse("Not saved — this connection can't create the temp copy to check safely. The file wasn't changed.")
            temp = SftpPaths.join("/tmp", tn)
            try { ch.createExclusive(temp, newBytes, TEMP_MODE) } catch (e2: FsException) {
                if (lost(e2)) throw IOException(e2.message, e2)
                if (e2.error == FsError.ALREADY_EXISTS)
                    refuse("Not saved — something already exists at the temp copy's name in /tmp ($tn), so Consolu didn't write it or run the check. The file wasn't changed.")
                refuse("Not saved — couldn't create the temp copy to check, next to the file (${e.message}) or in /tmp (${e2.message}). The file wasn't changed.")
            }
        }
        try {
            val now = try { ch.lstat(temp) } catch (e: FsException) { if (lost(e)) throw IOException(e.message, e); null }
            if (now == null || now.type != EntryType.FILE || (now.permissions and 0x1FF) != TEMP_MODE || now.size != newBytes.size.toLong() ||
                now.uid != made.uid || now.mtimeSec != made.mtimeSec)
                refuse("Not saved — the temp copy to check ($temp) was changed or replaced before the check could read it, so the check didn't run. The file wasn't changed.")
            val s = runCheck(spec, opened.realPath, temp, dir, options, StepId.PRE_CHECK)
            return Step(s.id, s.status, ms(t0), s.command, s.output, s.detail, s.validatorId, s.truncated, s.exit)
        } finally {
            // Only reached once createExclusive made the temp; remove() unlinks whatever sits at the name (never follows a link).
            try { ch.remove(temp) } catch (_: FsException) { }
        }
    }

    private fun pathIssue(p: String): String? =
        if (p.any { it == '\n' || it == '\r' || it == '\u0000' } || SftpPaths.hasEscapes(p))
            "Can't run a check on this path (it has a line break or bytes that aren't UTF-8) — saved without a check." else null

    /** One check command (probe + command in one exec). IOException = the connection is gone. */
    private fun runCheck(spec: ValidatorSpec, file: String, temp: String?, dir: String, options: SaveOptions, id: StepId): Step {
        val t0 = System.nanoTime()
        pathIssue(file)?.let { return Step(id, StepStatus.NOT_AVAILABLE, 0, null, null, it, spec.id) }
        val template = options.commandOverrides[spec.id]?.takeIf { it.isNotBlank() } ?: spec.command
        val wrapped = try {
            Validators.wrap(Validators.checkScript(spec, template, file, temp, dir), options.sudoForChecks)
        } catch (e: IllegalArgumentException) {
            return Step(id, StepStatus.FAILED, 0, template, null, "The check command can't be used: ${e.message}.", spec.id)
        }
        val o = exec.run(wrapped, options.checkTimeoutMs)
        val (out, cut) = cap(o.combined.lineSequence().filter { it.trim() != Validators.MARK_NOT_AVAILABLE }.joinToString("\n"))
        val shown = Validators.render(template, file, temp, dir)
        return when {
            o.exit == Validators.EXIT_NOT_AVAILABLE && o.stderr.contains(Validators.MARK_NOT_AVAILABLE) ->
                Step(id, StepStatus.NOT_AVAILABLE, ms(t0), shown, null, "No ${spec.tool} on this server — saved without a check.", spec.id) // exit null: no tool command ran (120 = probe marker)
            options.sudoForChecks && o.exit == 1 && SUDO_REFUSED.containsMatchIn(o.stderr) ->
                Step(id, StepStatus.NOT_AVAILABLE, ms(t0), shown, out, "Couldn't run ${spec.label}: sudo needs a password on this account — saved without a check.", spec.id, cut || o.truncated, o.exit)
            o.timedOut -> Step(id, StepStatus.FAILED, ms(t0), shown, out, "${spec.label} didn't finish within ${options.checkTimeoutMs / 1000} s.", spec.id, cut || o.truncated, o.exit)
            o.exit == 0 -> Step(id, StepStatus.OK, ms(t0), shown, out, "${spec.label} passed.", spec.id, cut || o.truncated, 0)
            else -> Step(id, StepStatus.FAILED, ms(t0), shown, out, "${spec.label} found a problem${o.exit?.let { " (exit $it)" } ?: ""}.", spec.id, cut || o.truncated, o.exit)
        }
    }

    private val SUDO_REFUSED = Regex("sudo: (a password is required|a terminal is required|.*may not run sudo|.*is not in the sudoers)")

    private fun cap(s: String): Pair<String, Boolean> =
        if (s.length <= Validators.OUTPUT_CAP) Pair(s, false) else Pair(s.substring(0, Validators.OUTPUT_CAP), true)

    // ------------------------------------------------------------------------------------------------ backups
    private fun rootHome(ch: RemoteFs): String {
        rootHomeCache?.let { return it }
        val h = try { ch.home() } catch (e: FsException) { if (e.error == FsError.CONNECTION_LOST) throw e; "/root" }
        rootHomeCache = h
        return h
    }

    /** Candidate backup roots for a channel, the write target first. */
    private fun backupRoots(ch: RemoteFs): List<String> =
        if (ch.isRoot) listOf(SftpPaths.join(rootHome(ch), BACKUP_DIR), ROOT_FALLBACK_DIR, SftpPaths.join(home, BACKUP_DIR)).distinct()
        else listOf(SftpPaths.join(home, BACKUP_DIR))

    /** mkdir -p with 0700 for [path] below [base] (base must exist); refuses links and non-dirs. */
    private fun ensureDir(ch: RemoteFs, path: String) {
        val e = try { ch.lstat(path) } catch (x: FsException) { if (x.error != FsError.NO_SUCH_FILE) throw x; null }
        if (e != null) {
            if (e.type != EntryType.DIRECTORY) throw FsException(FsError.NOT_A_DIRECTORY, path, "Not a folder: $path")
            if (e.permissions != DIR_MODE) ch.setPermissions(path, DIR_MODE)
            return
        }
        try { ch.mkdir(path, DIR_MODE) } catch (x: FsException) { if (x.error != FsError.ALREADY_EXISTS) throw x }
        ch.setPermissions(path, DIR_MODE)
    }

    private fun ensureBackupDir(ch: RemoteFs, root: String, realPath: String): String {
        // root = <home>/.consolu/backups or /var/backups/consolu
        val parts = ArrayList<String>()
        if (root.endsWith("/$BACKUP_DIR")) {
            val h = root.removeSuffix("/$BACKUP_DIR")
            parts.add(SftpPaths.join(h, ".consolu")); parts.add(root)
        } else parts.add(root)
        for (p in parts) ensureDir(ch, p)
        val sub = SftpPaths.join(root, backupKey(realPath))
        ensureDir(ch, sub)
        return sub
    }

    /** Copies the current bytes ([bytes], or a server-side copy when null) into the backup dir; returns the copy's path.
     *  fix20-host (UX S10b): the name carries [origin]'s tag. */
    private fun writeBackup(ch: RemoteFs, realPath: String, cur: RemoteEntry, bytes: ByteArray?, origin: BackupOrigin): String {
        val roots = backupRoots(ch)
        var lastErr: FsException? = null
        for ((i, root) in roots.withIndex()) {
            if (ch.isRoot && i >= 2) break // the login user's home is only read on the root channel
            val sub = try { ensureBackupDir(ch, root, realPath) } catch (e: FsException) {
                if (e.error == FsError.CONNECTION_LOST) throw e
                lastErr = e; continue
            }
            // path.txt (the absolute path, so a person browsing the folder knows what it is)
            val pt = SftpPaths.join(sub, "path.txt")
            val want = SftpPaths.encode(realPath + "\n")
            val have = try { readCapped(ch, pt, 64 * 1024) } catch (e: FsException) { if (e.error == FsError.CONNECTION_LOST) throw e; null }
            if (have == null || !have.contentEquals(want)) {
                ch.upload(ByteArrayInputStream(want), want.size.toLong(), pt, ConflictPolicy.REPLACE)
                ch.setPermissions(pt, 0x180)
            }
            // <stamp>-<basename>.<origin>.bak; bump the stamp a second while taken — by ANY backup of this file with that
            // stamp (fix20-host: tagged and untagged names differ, the stamp alone orders them)
            val taken = try { ch.list(sub).mapTo(HashSet()) { it.name } } catch (e: FsException) {
                if (e.error == FsError.CONNECTION_LOST) throw e; HashSet<String>()
            }
            var t = clock()
            var name: String
            var tries = 0
            while (true) {
                val st = stamp(t)
                name = backupName(st, realPath, origin)
                val stampTaken = taken.any { it.startsWith("$st-") && BAK_NAME.matches(it) }
                val ex = if (stampTaken) true else try { ch.lstat(SftpPaths.join(sub, name)); true } catch (e: FsException) { if (e.error != FsError.NO_SUCH_FILE) throw e; false }
                if (!ex) break
                t += 1000; if (++tries > 120) throw FsException(FsError.ALREADY_EXISTS, sub, "No free backup name")
            }
            val dst = SftpPaths.join(sub, name)
            if (bytes != null) ch.upload(ByteArrayInputStream(bytes), bytes.size.toLong(), dst, ConflictPolicy.FAIL)
            else ch.copy(realPath, dst, ConflictPolicy.FAIL)
            ch.setPermissions(dst, cur.permissions)
            if (ch.isRoot && cur.uid >= 0 && cur.gid >= 0) ch.setOwner(dst, cur.uid, cur.gid)
            prune(ch, sub)
            return dst
        }
        throw lastErr ?: FsException(FsError.FAILURE, null, "No place for backups")
    }

    private fun prune(ch: RemoteFs, sub: String) {
        val baks = ch.list(sub).filter { it.type == EntryType.FILE && BAK_NAME.matches(it.name) }.sortedByDescending { it.name }
        for (old in baks.drop(KEEP_BACKUPS)) try { ch.remove(old.path) } catch (e: FsException) { if (e.error == FsError.CONNECTION_LOST) throw e }
    }

    /** Newest first. Looks in every backup root this channel can read. */
    fun backups(opened: Opened): List<BackupInfo> {
        val ch = channel(opened.viaRoot)
        val key = backupKey(opened.realPath)
        val out = ArrayList<BackupInfo>()
        for (root in backupRoots(ch)) {
            val sub = SftpPaths.join(root, key)
            // secfix03 (sec-0.3 NIT-4): root lists the login user's backups only through plain folders, and only files that user (or root) owns.
            val userRoot = userRootOnRoot(ch, root)
            if (userRoot && !plainDirs(ch, root, sub)) continue
            val l = try { ch.list(sub) } catch (e: FsException) { if (e.error == FsError.CONNECTION_LOST) throw e; continue }
            for (e in l) if (e.type == EntryType.FILE && BAK_NAME.matches(e.name) && (!userRoot || e.uid == 0 || e.uid == loginUid()))
                out.add(BackupInfo(e.path, e.mtimeSec * 1000, e.size, originOf(e.name, opened.realPath)))
        }
        return out.sortedWith(compareByDescending<BackupInfo> { SftpPaths.name(it.path).substring(0, 15) }.thenByDescending { it.savedAtMillis })
    }

    /**
     * Writes [backupPath]'s bytes over the file (atomic, keeps mode/owner/link) and returns the new baseline. The
     * current version is backed up first ([backupCurrent], added) so a restore can be undone.
     */
    fun restore(current: Opened, backupPath: String): Opened = restore(current, backupPath, true)

    fun restore(current: Opened, backupPath: String, backupCurrent: Boolean): Opened {
        val ch = channel(current.viaRoot)
        val root = backupRootOf(ch, current, backupPath)
        checkBackupChain(ch, root, backupPath)
        val bytes = readCapped(ch, backupPath, MAX_COPY_BYTES + 1)
        if (bytes.size > MAX_COPY_BYTES) throw FsException(FsError.FAILURE, backupPath, "The backup is too big to restore from the editor")
        if (backupCurrent) {
            // lstat (secfix03): a link at the real path is never read through; the upload below refuses it.
            val cur = try { ch.lstat(current.realPath) } catch (e: FsException) { if (e.error == FsError.NO_SUCH_FILE) null else throw e }
            if (cur != null && cur.type == EntryType.FILE) {
                val now = readCapped(ch, current.realPath, MAX_COPY_BYTES + 1)
                if (!now.contentEquals(bytes)) writeBackup(ch, current.realPath, cur, now.takeIf { it.size <= MAX_COPY_BYTES }, BackupOrigin.RESTORE)
            }
        }
        ch.uploadNoFollow(ByteArrayInputStream(bytes), bytes.size.toLong(), current.realPath, ConflictPolicy.REPLACE)
        val st = ch.stat(current.realPath)
        return opened(ch, current.path, current.realPath, st, bytes)
    }

    /** The backup root that holds [backupPath] as a backup of [current] (restore's gate); IllegalArgumentException otherwise. */
    private fun backupRootOf(ch: RemoteFs, current: Opened, backupPath: String): String {
        val key = backupKey(current.realPath)
        val root = backupRoots(ch).firstOrNull { backupPath.startsWith("${it.trimEnd('/')}/$key/") }
        require(root != null && BAK_NAME.matches(SftpPaths.name(backupPath)) && !backupPath.contains("/../") &&
            SftpPaths.parent(backupPath) == SftpPaths.join(root, key)) {
            "not a backup of this file"
        }
        return root
    }

    /**
     * Added (saveux03, vc17; ux-0.3 S10): the bytes of one backup of [current], for Backups → View and "Same as now".
     * Exactly [restore]'s gates (one of this file's backup folders, a backup name, plain folders down to a regular file,
     * on the root channel a backup in the login user's home only when that user or root owns it — secfix03 NIT-4);
     * reads at most [limit] + 1 bytes and writes nothing. null = bigger than [limit]. IllegalArgumentException = not a
     * backup of this file; FsException FAILURE = a link or non-file on the way.
     */
    fun readBackup(current: Opened, backupPath: String, limit: Int = MAX_COPY_BYTES): ByteArray? {
        val ch = channel(current.viaRoot)
        val root = backupRootOf(ch, current, backupPath)
        checkBackupChain(ch, root, backupPath)
        val bytes = readCapped(ch, backupPath, limit + 1)
        return if (bytes.size > limit) null else bytes
    }

    /**
     * Added (saveux03, vc17; ux-0.3 S5): runs the POST_SAVE checks in [options] on [opened]'s file as it is on the server
     * now — the same runCheck as save()'s POST_CHECK (commands and overrides, sudoForChecks, timeout, output cap,
     * not-available and sudo-refused handling); writes nothing. Used after "Restore previous" to check the restored file
     * again. IOException = the connection is gone.
     */
    fun check(opened: Opened, options: SaveOptions): List<Step> {
        val dir = SftpPaths.parent(opened.realPath)
        return options.checks.filter { it.mode == CheckMode.POST_SAVE }.map { runCheck(it, opened.realPath, null, dir, options, StepId.POST_CHECK) }
    }

    /** secfix03 (NIT-4): [root] is the login user's backup root, seen from the root channel (a different user's home). */
    private fun userRootOnRoot(ch: RemoteFs, root: String): Boolean =
        ch.isRoot && root == SftpPaths.join(home, BACKUP_DIR) && root != SftpPaths.join(rootHome(ch), BACKUP_DIR)

    /** secfix03 (NIT-4): `<home>/.consolu`, [root] and [sub] are all plain folders (lstat: no links). False = skip this root. */
    private fun plainDirs(ch: RemoteFs, root: String, sub: String): Boolean {
        val chain = ArrayList<String>()
        if (root.endsWith("/$BACKUP_DIR")) chain.add(SftpPaths.join(root.removeSuffix("/$BACKUP_DIR"), ".consolu"))
        chain.add(root); chain.add(sub)
        for (d in chain) {
            val e = try { ch.lstat(d) } catch (x: FsException) { if (x.error == FsError.CONNECTION_LOST) throw x; return false }
            if (e.type != EntryType.DIRECTORY) return false
        }
        return true
    }

    /**
     * secfix03 (sec-0.3 NIT-4): before a restore reads [file], every component from the backup root down must be a plain
     * folder and the backup a regular file (lstat: no links anywhere). On the root channel, a backup under the login
     * user's home must also be owned by that user or root, so nothing the user planted there (a link, a hard link to a
     * root-only file) makes a root restore read another file.
     */
    private fun checkBackupChain(ch: RemoteFs, root: String, file: String) {
        if (!plainDirs(ch, root, SftpPaths.parent(file)))
            throw FsException(FsError.FAILURE, file, "Not restoring: a folder on the way to this backup is a link or missing")
        val f = ch.lstat(file)
        if (f.type != EntryType.FILE) throw FsException(FsError.FAILURE, file, "Not restoring: this backup is a link or not a regular file")
        if (userRootOnRoot(ch, root) && f.uid != 0 && f.uid != loginUid())
            throw FsException(FsError.FAILURE, file, "Not restoring with sudo: this backup in your home folder belongs to another user")
    }

    /**
     * Added: fills [RemoteEntry.ownerName]/[RemoteEntry.groupName], which an SFTP v3 stat never carries (only a directory
     * listing's longname does), so the result checklist can say "644 · root:root". One `stat` exec per new uid/gid on
     * this engine (cached by number afterwards; open() usually pays it, save/restore then hit the cache). Best effort:
     * a failed exec, an unknown id ("UNKNOWN" / a bare number) or an unusable path leaves the name null, and the UI
     * falls back to [ownerLabel]. GNU/busybox `stat -c`, then BSD `stat -f`.
     */
    private fun named(ch: RemoteFs, real: String, st: RemoteEntry): RemoteEntry {
        if (st.uid < 0 || st.gid < 0) return st
        var u = st.ownerName ?: userNames[st.uid]
        var g = st.groupName ?: groupNames[st.gid]
        if (u == null || g == null) {
            if (pathIssue(real) != null) return st.copy(ownerName = u, groupName = g)
            val q = Validators.quote(real)
            val o = try {
                exec.run(Validators.wrap("stat -L -c '%u %U %g %G' -- $q 2>/dev/null || stat -L -f '%u %Su %g %Sg' -- $q", ch.isRoot), 10_000)
            } catch (e: Exception) { null } // IOException (connection gone) or a refused script: names stay unknown
            val t = o?.takeIf { it.exit == 0 }?.stdout?.trim()?.split(Regex("\\s+"))
            fun good(n: String) = n.isNotEmpty() && n != "UNKNOWN" && !n.all { it.isDigit() }
            if (t != null && t.size == 4 && t[0].toIntOrNull() == st.uid && t[2].toIntOrNull() == st.gid) {
                if (u == null && good(t[1])) { u = t[1]; userNames[st.uid] = t[1] }
                if (g == null && good(t[3])) { g = t[3]; groupNames[st.gid] = t[3] }
            }
        }
        return if (u == st.ownerName && g == st.groupName) st else st.copy(ownerName = u, groupName = g)
    }

    private fun loginUidSafe() { try { loginUid() } catch (_: IOException) { } }

    /** Runs the reload command (only on the user's tap). */
    fun reload(spec: ReloadSpec, opened: Opened, sudo: Boolean): ExecOutcome {
        val script = Validators.reloadScript(spec, opened.realPath, SftpPaths.parent(opened.realPath))
        return exec.run(Validators.wrap(script, sudo), Validators.DEFAULT_TIMEOUT_MS)
    }
}
