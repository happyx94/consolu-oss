package com.lulabs.consolu.core.edit

import com.lulabs.consolu.core.sftp.RemoteEntry

/*
 * Consolu core/edit — shared types (lane edit-core, 0.3 "Edit", Nov 12, 2026). Pure Kotlin/JVM: no android.* imports.
 * The API is fixed by the design notes §3; members added here (with defaults) are listed in the design notes.
 * Nothing in core/edit ever logs file content (text, bytes, diff lines).
 */

enum class Encoding { UTF8, UTF8_BOM }

enum class Eol(val seq: String) { LF("\n"), CRLF("\r\n"), CR("\r") }

/**
 * How the opened bytes were laid out. [dominant] = the most common line ending (LF when the file has none);
 * [mixed] = more than one kind of ending; [finalNewline] = the last line ends with a line ending.
 * [eols] (internal) = the ending of every line in order: 0 none (only the last line can have none), 1 LF, 2 CRLF, 3 CR.
 */
class TextMeta(
    val encoding: Encoding,
    val dominant: Eol,
    val mixed: Boolean,
    val finalNewline: Boolean,
    internal val eols: ByteArray = ByteArray(0),
) {
    /** Lines ending in LF / CRLF / CR (added member). */
    val lfCount: Int get() = eols.count { it.toInt() == 1 }
    val crlfCount: Int get() = eols.count { it.toInt() == 2 }
    val crCount: Int get() = eols.count { it.toInt() == 3 }
    override fun toString() = "TextMeta($encoding, dominant=$dominant, mixed=$mixed, finalNewline=$finalNewline, lines=${eols.size})"
}

enum class Refusal { BINARY, NOT_UTF8, TOO_BIG }

sealed class Decoded {
    /** [text] uses "\n" only (never CR). [lineCount] = number of lines (0 for an empty file; "a\n" = 1; "a\nb" = 2). */
    class Text(val text: String, val meta: TextMeta, val lineCount: Int) : Decoded()

    /** [detail] = one plain English sentence (no file content); the UI localises by [reason]. */
    class Refused(val reason: Refusal, val detail: String) : Decoded()
}

class ExecOutcome(
    /** null = no exit status (signal / timeout / connection gone). */
    val exit: Int?,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
    /** true when output beyond the cap (D-8: 64 KiB per stream) was dropped; the UI says so. */
    val truncated: Boolean,
    val ms: Long,
) {
    val ok: Boolean get() = exit == 0 && !timedOut
    /** stdout + stderr for the result box (stderr first when both: tools like nginx -t write there). */
    val combined: String get() = listOf(stderr.trimEnd(), stdout.trimEnd()).filter { it.isNotEmpty() }.joinToString("\n")
    override fun toString() = "ExecOutcome(exit=$exit, out=${stdout.length}ch, err=${stderr.length}ch, timedOut=$timedOut, truncated=$truncated, ms=$ms)"
}

/**
 * Runs one non-PTY command on the server and waits for it (blocking; call off the main thread). [command] is already
 * wrapped by [Validators.wrap]. Throws java.io.IOException when the connection is gone (SaveEngine maps that to
 * CONNECTION_LOST). Adapters: [Execs].
 */
fun interface Exec {
    fun run(command: String, timeoutMs: Long): ExecOutcome
}

class Opened(
    /** The path the user opened (may be a symlink). */
    val path: String,
    /** What [path] resolves to; reads, writes and backups use this, the link itself is kept. */
    val realPath: String,
    /** stat of [realPath] at open time. */
    val entry: RemoteEntry,
    /** The exact bytes read (empty for a TOO_BIG refusal, which reads nothing). */
    val bytes: ByteArray,
    /** Lower-case hex sha-256 of [bytes] ("" when nothing was read). */
    val sha256: String,
    val decoded: Decoded,
    /** Opened (and saved) through the root channel (`sudo -n <sftp-server>`). */
    val viaRoot: Boolean,
    /** The file's uid is the login user's uid. */
    val ownerIsLoginUser: Boolean,
) {
    /** Added: [path] is a symlink (the editor edits [realPath] and keeps the link). */
    val isLink: Boolean get() = path != realPath
    val text: String? get() = (decoded as? Decoded.Text)?.text
    val editable: Boolean get() = decoded is Decoded.Text
}

enum class StepId { CONFLICT, LOCAL_CHECK, PRE_CHECK, BACKUP, WRITE, POST_CHECK, VERIFY }

enum class StepStatus { OK, FAILED, SKIPPED, NOT_AVAILABLE }

/**
 * One row of the save checklist. [command] = the check command as it ran, paths quoted (shown without the PATH/probe/sudo
 * wrapper; safe to show, no secrets; null when no check command ran);
 * [output] = the tool's output (stderr + stdout, capped at 64 KiB: [Step.truncated]); [detail] = one plain English sentence.
 */
class Step(
    val id: StepId,
    val status: StepStatus,
    val ms: Long,
    val command: String?,
    val output: String?,
    val detail: String?,
    /** Added: which validator (ValidatorSpec.id) a check row belongs to; null for non-check rows. */
    val validatorId: String? = null,
    /** Added: the output was cut at the cap. */
    val truncated: Boolean = false,
    /** Added: the exit status of a check command; null when no tool command ran (tool missing, path unusable, temp copy not
     *  writable, connection dropped) or a timed-out command was killed without one. */
    val exit: Int? = null,
) {
    override fun toString() = "Step($id $status ${ms}ms${validatorId?.let { " $it" } ?: ""}${exit?.let { " exit=$it" } ?: ""}: ${detail ?: ""})"
}

class SaveOptions(
    val backup: Boolean = true,
    /** Usually Validators.pick(...) as the user left it in Review (an empty list = "Check the config" off). */
    val checks: List<ValidatorSpec> = emptyList(),
    /** Edited command templates by ValidatorSpec.id (same {file} {temp} {dir} placeholders). */
    val commandOverrides: Map<String, String> = emptyMap(),
    /** The bridge's JSON/YAML/TOML result as a Step (id LOCAL_CHECK); FAILED blocks the save. null = none. */
    val localCheck: Step? = null,
    /** Run the server checks with `sudo -n` (Validators.needsRoot). */
    val sudoForChecks: Boolean = false,
    /** Write even when the file changed on the server since it was opened (D-12 Overwrite). */
    val force: Boolean = false,
    /** Added: per-command timeout (D-8: 20 s). */
    val checkTimeoutMs: Long = Validators.DEFAULT_TIMEOUT_MS,
)

enum class Block { CONFLICT, PRE_CHECK_FAILED, BACKUP_FAILED, WRITE_FAILED, PERMISSION_DENIED, CONNECTION_LOST }

/**
 * Added (saveux03, vc17; ux-0.3 S8): why a save was blocked as [Block.CONFLICT], so the UI never parses [SaveResult.Blocked.message].
 * Set at every CONFLICT site: the CONFLICT step (file changed / removed / replaced by a link / not a regular file / the
 * opened link points elsewhere) and the WRITE step's drift check (secfix03 SHOULD-2: changed / removed / appeared /
 * replaced by a link / replaced by a non-file or by a file / owner or permissions changed).
 */
enum class ConflictKind {
    /** The bytes differ from what was opened (or, in a drift, a file replaced a non-file). [SaveResult.Blocked.theirs] = the server's bytes when within the cap. */
    CHANGED,
    /** A file appeared at the path while a forced save re-created a removed one. */
    APPEARED,
    /** The file is gone from the server. */
    REMOVED,
    /** A symlink now sits at the real path (never written or read through). */
    REPLACED_BY_LINK,
    /** Something that isn't a regular file (a folder, a device…) now sits at the path. */
    NOT_A_FILE,
    /** The link the user opened now resolves to a different file. */
    LINK_MOVED,
    /** Only the owner, group or mode changed while saving; [SaveResult.Blocked.theirs] = the (unchanged) bytes. */
    OWNER_MODE,
}

sealed class SaveResult {
    abstract val steps: List<Step>

    /**
     * Written. [reopened] = the new baseline (bytes as written, fresh stat). [postCheckFailed] = a POST_SAVE check said no
     * (make "Restore previous" primary). [reload] = the offer for the server check that passed (null = none).
     */
    class Saved(
        override val steps: List<Step>,
        val reopened: Opened,
        val backupPath: String?,
        val postCheckFailed: Boolean,
        val reload: ReloadSpec?,
        /** Added: the new text equals the file on the server, so nothing was written (WRITE = SKIPPED). */
        val unchanged: Boolean = false,
    ) : SaveResult()

    /**
     * Not written (file untouched), except [Block.CONNECTION_LOST] during WRITE where the outcome is unknown: then
     * [message] says so and [writeOutcomeUnknown] is true. [theirs] = the server's current bytes for CONFLICT (null when
     * the file is gone).
     */
    class Blocked(
        override val steps: List<Step>,
        val reason: Block,
        val theirs: ByteArray?,
        val message: String,
        /** Added: see above. */
        val writeOutcomeUnknown: Boolean = false,
        /** Added (saveux03, vc17): the kind of conflict when [reason] is [Block.CONFLICT]; null otherwise. */
        val conflict: ConflictKind? = null,
    ) : SaveResult()
}

/** A backup copy (D-7). [savedAtMillis] = its mtime (epoch ms, second granularity). [origin] = fix20-host (UX S10b): what
 *  made it, from the name's tag; null = a backup made before tags (vc19 and older), still listed, restored and pruned. */
class BackupInfo(val path: String, val savedAtMillis: Long, val size: Long, val origin: BackupOrigin? = null) {
    override fun toString() = if (origin == null) "BackupInfo($path, $savedAtMillis, $size)" else "BackupInfo($path, $savedAtMillis, $size, ${origin.tag})"
}

/**
 * fix20-host (UX S10b): where a backup came from — the name is `<stamp>-<basename>.<tag>.bak`:
 * [SAVE] = the server version before your save; [RESTORE] = the version a backup restore replaced;
 * [OVERWRITE] = the server version (someone else's changes) before you overwrote it after a conflict.
 */
enum class BackupOrigin(val tag: String) { SAVE("save"), RESTORE("restore"), OVERWRITE("overwrite") }
