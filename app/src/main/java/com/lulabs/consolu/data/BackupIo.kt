package com.lulabs.consolu.data

import com.lulabs.consolu.core.keys.SshKeys
import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.CfIdentity
import com.lulabs.consolu.core.model.CfIdentityKind
import com.lulabs.consolu.core.model.ForwardSpec
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.HostField
import com.lulabs.consolu.core.model.HostFieldError
import com.lulabs.consolu.core.model.Json
import com.lulabs.consolu.core.model.JsonObj
import com.lulabs.consolu.core.model.KeyEntry
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.model.ModelJson
import com.lulabs.consolu.core.model.ParseErrorCode
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.core.model.Settings
import com.lulabs.consolu.core.model.Snippet
import java.security.SecureRandom
import java.util.Base64

/*
 * 0.4 encrypted backup payloads (lane data04, POWER_CONTRACT §3 / P-8). Pure JVM (no android.*): `BackupIo(AppStores.get(ctx))`
 * comes from the factory function in AppStores.kt. Encryption is core/power/BackupCodec's job; this file only builds and
 * reads the payload JSON. Returns / takes BYTES only: no plaintext file is ever written (the UI writes the ENCRYPTED bytes
 * through the system picker). Call off the main thread (Vault decrypts, store writes).
 *
 * Payload v1 (UTF-8 JSON):
 *   {"v":1,"kind":"consolu.backup","created":<epoch s>,"app":"<versionName>","secrets":<bool>,
 *    "hosts":[<host>],                                    // ModelJson.hostToJson, forwards + jump routes included
 *    "keys":[{"entry":<key>,"private_openssh_b64":"…"}],  // secrets only
 *    "passwords":[{"ref":"…","label":"…","secret_b64":"…"}], // secrets only; saved host passwords
 *    "service_tokens":[{"identity":<cf>,"client_id_b64":"…","client_secret_b64":"…"}], // secrets only
 *    "known_hosts":[<known host>],"snippets":[<snippet>],"settings":{…},   // 1.0: + "text_size" (DisplayPrefsPort)
 *    "projects":[{"host_id":"…","path":"/abs","label":"…"}]}   // 0.5, optional (below)
 * 0.5 (lane backup05, WORKSPACE_CONTRACT W-11): "projects" = Files' pinned project folders + their labels, per exported host,
 * pin order, ≤ BackupProjects.MAX_PINS per host, "label" left out when none. ADDITIVE: v stays 1 — a 0.4 reader looks fields
 * up by name and ignores it; a 0.5 reader on a 0.4 file finds none and changes no pins. Written and read only when a
 * [ProjectsPort] is wired (the app's is ui/files/ProjectsBackup); without one the payload is byte-identical to 0.4's. The
 * field lives only inside the encrypted payload (never in BackupCodec's plain header); paths and labels are never logged.
 * Browser sign-in tokens (CfIdentityKind.BROWSER, the Access JWTs) are NEVER exported: short-lived, sign in again.
 * Secret values are base64 of the raw bytes. They are spliced into / cut out of the JSON as bytes so no String ever
 * holds one; every intermediate copy is zeroed. The caller zeroes the payload it gets from [export] after encrypting.
 */

/** Record kinds in a backup payload. */
enum class BackupRecordKind { HOST, KEY, PASSWORD, SERVICE_TOKEN, KNOWN_HOST, SNIPPET, SETTINGS }

/** Why a backup record collides with something already on this phone. */
enum class BackupConflictReason {
    /** Same record id (hosts, keys, snippets, service tokens). */
    SAME_ID,
    /**
     * Already on this phone under another id: a key with the same fingerprint, or a service token with the same
     * Client ID. The existing one is reused (hosts are pointed at it); nothing is duplicated.
     */
    SAME_FINGERPRINT,
    /** Known host: the same host id with a DIFFERENT server key. */
    DIFFERENT_HOST_KEY,
}

class BackupConflict(
    val kind: BackupRecordKind,
    /** The record's id in the backup. */
    val id: String,
    /** Display name (host name, key name, snippet name, known-host label / id). */
    val label: String,
    val reason: BackupConflictReason,
    /** The id of the record already on this phone. */
    val existingId: String,
) {
    override fun toString() = "BackupConflict($kind $id '$label' $reason existing=$existingId)"
}

/** Counts of what a payload holds (export confirmation, import preview). */
class BackupSummary(
    val hosts: Int,
    val keys: Int,
    val passwords: Int,
    val serviceTokens: Int,
    val knownHosts: Int,
    val snippets: Int,
    val hasSettings: Boolean,
    /** true when private keys / saved passwords / service-token secrets are inside. */
    val includesSecrets: Boolean,
    /** Hosts whose key / saved password / service token is NOT available (they fall back on import). */
    val hostsWithoutSecret: Int,
    /** 0.5 (W-11): pinned project folders in the payload (0 without a [ProjectsPort] or in a 0.4 file). */
    val projects: Int = 0,
) {
    override fun toString() = "BackupSummary(hosts=$hosts keys=$keys passwords=$passwords tokens=$serviceTokens known=$knownHosts " +
        "snippets=$snippets settings=$hasSettings secrets=$includesSecrets withoutSecret=$hostsWithoutSecret projects=$projects)"
}

class BackupPreview(
    /** Payload "created" (epoch seconds) and "app" (versionName) as written by the exporting phone. */
    val created: Long,
    val app: String,
    val summary: BackupSummary,
    val conflicts: List<BackupConflict>,
)

/** Why a host's auth changed on import (its secret wasn't in the backup or on this phone). */
enum class SecretFallback {
    /** Key auth, key not in the backup → HostAuth.AskEveryTime. */
    KEY_MISSING,
    /** Saved password not in the backup → HostAuth.AskEveryTime. */
    PASSWORD_MISSING,
    /** Service token not in the backup → Access route switched to browser sign-in. */
    SERVICE_TOKEN_MISSING,
}

class BackupApplied(
    val added: Map<BackupRecordKind, Int>,
    val replaced: Map<BackupRecordKind, Int>,
    val skipped: Map<BackupRecordKind, Int>,
    /** host id → why its auth / route fell back (flag for the UI: "N hosts need their key / password again"). */
    val hostFallbacks: Map<String, SecretFallback>,
    val settingsApplied: Boolean,
    /**
     * secfix04 B-1: known hosts whose server key on this phone differs from the backup's — always kept, even with
     * replaceExisting (the next connect shows the normal "server key changed" prompt). Also counted in [skipped].
     */
    val serverKeysKept: Int = 0,
    /** secfix04 B-5: records that failed validation (Host.validate, Snippet.validate) and weren't restored. */
    val invalid: Map<BackupRecordKind, Int> = emptyMap(),
    /** secfix04 B-5: port forwards dropped from restored hosts (invalid, duplicate bind port or over 16). */
    val forwardsDropped: Int = 0,
    /**
     * 0.5 (W-11): pinned project folders handed to the [ProjectsPort] (replace or merge; on a merge the port adds only
     * the pins this phone lacks, up to the cap). 0 for a 0.4 file or without a port.
     */
    val projects: Int = 0,
    /** 0.5 (W-11): "projects" entries left out on read: malformed, not an absolute path, unknown host, duplicate or over the cap. */
    val projectsDropped: Int = 0,
    /** 0.5 (W-11): hosts whose pins couldn't be saved (the port threw); everything else was restored. */
    val projectsFailed: Int = 0,
    /**
     * 1.2.10 fix66 (rev-vc56b NIT-2): restored hosts (added or replaced) whose user name has a hidden text-direction mark
     * ([BackupIo.hasUserHiddenMark]). They are restored exactly as stored; the result says so, so the editor refusing
     * the next Save isn't the first sign.
     */
    val hiddenMarkUsers: Int = 0,
    /**
     * 1.2.10 rev-vc57 NIT-3: the display names of those hosts (same set and order as [hiddenMarkUsers] counts), so a
     * single one can be named in the note. Not in [toString] (no host names in logs).
     */
    val hiddenMarkNames: List<String> = emptyList(),
) {
    fun added(k: BackupRecordKind) = added[k] ?: 0
    fun replaced(k: BackupRecordKind) = replaced[k] ?: 0
    fun skipped(k: BackupRecordKind) = skipped[k] ?: 0
    fun invalid(k: BackupRecordKind) = invalid[k] ?: 0
    val invalidTotal: Int get() = invalid.values.sum()

    override fun toString() = "BackupApplied(added=$added replaced=$replaced skipped=$skipped fallbacks=$hostFallbacks " +
        "settings=$settingsApplied keysKept=$serverKeysKept invalid=$invalid fwdDropped=$forwardsDropped " +
        "projects=$projects projectsDropped=$projectsDropped projectsFailed=$projectsFailed hiddenMarkUsers=$hiddenMarkUsers)"
}

/**
 * 0.5 (lane backup05, WORKSPACE_CONTRACT W-11): one of Files' pinned project folders as a backup carries it. [path] =
 * normalized absolute remote path; [label] = the user's label (≤ [BackupProjects.LABEL_MAX] code points), null = none.
 * toString never shows the path or the label (they're the user's server layout; never logged).
 */
data class BackupProject(val path: String, val label: String?) {
    override fun toString() = "BackupProject(path=${path.length} chars, label=${if (label == null) "none" else "set"})"
}

/**
 * 0.5 (W-11): Files' per-host pins + labels for [BackupIo]. Files keeps them in Android SharedPreferences (the app's port
 * is `ui/files/ProjectsBackup`); this interface keeps BackupIo pure JVM (tests pass a fake). Called off the main thread.
 */
interface ProjectsPort {
    /** Host id → that host's pinned project folders, pin order (= the ★ chip order). Hosts without pins may be left out. */
    fun all(): Map<String, List<BackupProject>>

    /**
     * Restores [list] (already checked with [BackupProjects.sanitize]: absolute normalized paths, clean labels, no
     * duplicates, ≤ cap) for [hostId]. [replace] = true: the host's pins + labels become exactly [list] (empty = no pins);
     * false: merge ([BackupProjects.merge]) — pins this phone lacks are added at the end up to the cap, pins it already
     * has keep their local label. Files' other per-host prefs (sort, hidden files, grid, last folder) are never touched.
     */
    fun restore(hostId: String, list: List<BackupProject>, replace: Boolean)
}

/**
 * 1.0 (lane settings10, P-1): the app's **Text size** choice (Settings › Appearance; kit10's ui/common/TextSizePrefs) for
 * [BackupIo]. It rides in the existing "settings" object as `"text_size": "FOLLOW" | "LARGE" | "LARGEST"` — ADDITIVE like
 * "projects": v stays 1, a 0.4/0.5 reader ignores the unknown key (ModelJson.settingsFromJson reads fields by name), and a
 * 1.0 reader on an older file finds no key and changes nothing. Written and read only when a port is wired (the app's is
 * ui/settings/TextSizeBackup); without one the payload is byte-identical to 0.5's. Applied only when the rest of the
 * settings block is (replaceExisting, or this phone's settings are untouched). Called off the main thread.
 */
interface DisplayPrefsPort {
    /** The saved choice's stable name (one of [BackupIo.TEXT_SIZES]). */
    fun textSize(): String

    /** Applies a choice read from a backup (already checked against [BackupIo.TEXT_SIZES]). */
    fun setTextSize(name: String)
}

/**
 * 0.5 (W-11): the backup's checks for project entries. Pure-JVM mirrors of the Files rules, which live in ui/files/model
 * (not compiled into the pure data layer): [cleanPath] = HostPrefs.decode's pin rule (absolute, then FsPath.normalize)
 * plus a NUL / lone-surrogate / > [PATH_MAX_BYTES] guard, [cleanLabel] = ProjectLabel.clean (ProjectLabel.check with
 * Names.isHiddenChar), [MAX_PINS] = HostPrefs.MAX_PINS. The app's port saves through HostPrefs (togglePin / withLabel),
 * so the Files rules always have the last word on the phone; a drift could only drop an entry, never add one.
 */
object BackupProjects {
    /** = ui/files/model/HostPrefs.MAX_PINS. */
    const val MAX_PINS = 12
    /** = ui/files/model/ProjectLabel.MAX (code points, after trimming). */
    const val LABEL_MAX = 32
    /** Longest path kept (UTF-8 bytes after normalizing; Linux PATH_MAX). */
    const val PATH_MAX_BYTES = 4096
    private const val RAW_PATH_MAX_CHARS = 65_536

    /** [raw] normalized ("/a//b/./c/../d/" → "/a/b/d"), or null when it isn't an absolute path the phone could pin. */
    fun cleanPath(raw: String?): String? {
        if (raw == null || !raw.startsWith("/") || raw.length > RAW_PATH_MAX_CHARS) return null
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\u0000') return null
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= raw.length || !Character.isLowSurrogate(raw[i + 1])) return null
                i += 2; continue
            }
            if (Character.isLowSurrogate(c)) return null
            i++
        }
        val out = ArrayList<String>()
        for (seg in raw.split('/')) {
            when (seg) {
                "", "." -> {}
                ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
                else -> out.add(seg)
            }
        }
        val n = "/" + out.joinToString("/")
        return if (n.toByteArray(Charsets.UTF_8).size <= PATH_MAX_BYTES) n else null
    }

    /** The trimmed label, or null when [raw] is empty, longer than [LABEL_MAX] code points or holds a hidden character. */
    fun cleanLabel(raw: String?): String? {
        val t = (raw ?: "").trim()
        if (t.isEmpty()) return null
        var i = 0
        var n = 0
        while (i < t.length) {
            val c = t[i]
            if (Character.isHighSurrogate(c) && (i + 1 >= t.length || !Character.isLowSurrogate(t[i + 1]))) return null
            if (Character.isLowSurrogate(c)) return null
            val cp = t.codePointAt(i)
            if (isHiddenChar(cp)) return null
            n++
            i += Character.charCount(cp)
        }
        return if (n > LABEL_MAX) null else t
    }

    /** = ui/files/model/Names.isHiddenChar: C0/C1 controls, DEL, bidi embeddings / overrides / isolates / marks, ZWSP, WJ, BOM, LS, PS. */
    internal fun isHiddenChar(cp: Int): Boolean = cp < 0x20 || cp in 0x7F..0x9F || cp in 0x202A..0x202E || cp in 0x2066..0x2069 ||
        cp == 0x200E || cp == 0x200F || cp == 0x061C || cp == 0x200B || cp == 0x2060 || cp == 0xFEFF || cp == 0x2028 || cp == 0x2029

    /** [list] checked: bad paths dropped, bad labels → no label, duplicates (same normalized path) after the first dropped, ≤ [max]. */
    fun sanitize(list: List<BackupProject>, max: Int = MAX_PINS): List<BackupProject> {
        val out = ArrayList<BackupProject>(minOf(list.size, max))
        val seen = HashSet<String>()
        for (e in list) {
            if (out.size >= max) break
            val p = cleanPath(e.path) ?: continue
            if (!seen.add(p)) continue
            out.add(BackupProject(p, cleanLabel(e.label)))
        }
        return out
    }

    /**
     * The merge rule ([ProjectsPort.restore] with replace = false): [local] unchanged and in its order (labels included),
     * then each [incoming] pin whose path isn't pinned here yet, in backup order with its backup label, while the host
     * has fewer than [max] pins.
     */
    fun merge(local: List<BackupProject>, incoming: List<BackupProject>, max: Int = MAX_PINS): List<BackupProject> {
        val out = ArrayList(local)
        val have = local.mapTo(HashSet()) { it.path }
        for (e in incoming) {
            if (out.size >= max) break
            if (have.add(e.path)) out.add(e)
        }
        return out
    }
}

/** A payload that decrypted fine but isn't a Consolu backup payload this build can read. [newer] = made by a newer app. */
class BackupPayloadException(message: String, cause: Throwable? = null, val newer: Boolean = false) : Exception(message, cause)

/**
 * Builds and reads backup payloads (JSON, the caller encrypts with core/power/BackupCodec). Returns BYTES only: no
 * plaintext file is ever written; the UI writes the ENCRYPTED bytes through the system picker.
 */
class BackupIo(
    private val hosts: HostStore,
    private val keys: SshKeyStore,
    private val knownHosts: KnownHostsStore,
    private val settings: SettingsStore,
    private val cfIdentities: CfIdentityStore,
    private val snippets: SnippetStore,
    private val vault: Vault,
    private val appVersion: String = "?",
    private val clock: () -> Long = System::currentTimeMillis,
    private val rnd: SecureRandom = SecureRandom(),
    /** 0.5 (W-11): Files' pins + labels; null = the "projects" field is neither written nor read (0.4 behaviour). */
    private val projects: ProjectsPort? = null,
    /** 1.0 (settings10, P-1): the Text size choice; null = "text_size" is neither written nor read (0.5 behaviour). */
    private val display: DisplayPrefsPort? = null,
) {
    companion object {
        /** 1.0 (settings10): the "text_size" values a backup may carry = TextSizePrefs.Size names (anything else is ignored). */
        val TEXT_SIZES = listOf("FOLLOW", "LARGE", "LARGEST")

        const val PAYLOAD_VERSION = 1
        const val PAYLOAD_KIND = "consolu.backup"
        /** Same bound as BackupCodec.MAX_PAYLOAD_BYTES. */
        const val MAX_PAYLOAD_BYTES = 64 * 1024 * 1024
        internal val SECRET_FIELDS = listOf("private_openssh_b64", "secret_b64", "client_id_b64", "client_secret_b64")

        /**
         * P-9: the phone's own security settings — app lock, lock delay, "Hide content in Recents" (FLAG_SECURE) — never come
         * from a backup, even with replaceExisting: [restored] with those three fields taken from [device].
         */
        fun keepDeviceSecurity(restored: Settings, device: Settings): Settings =
            restored.copy(appLock = device.appLock, lockAfterSec = device.lockAfterSec, hideInRecents = device.hideInRecents)

        /** secfix04 B-5: the first record per id wins; later ones with the same id are dropped before anything is counted. */
        internal fun <T> firstPerId(items: List<T>, id: (T) -> String): List<T> {
            val seen = HashSet<String>()
            return items.filter { seen.add(id(it)) }
        }

        /**
         * secfix04 B-5: a restored host with its forwards checked (ForwardSpec.validate, unique id + bind port, ≤ 16):
         * bad forwards are dropped and counted; first = null when the host itself fails Host.validate (fix65: except a
         * hidden mark in its user name, [restoreProblems]).
         */
        internal fun sanitizeHost(h: Host): Pair<Host?, Int> {
            val ports = HashSet<Int>()
            val ids = HashSet<String>()
            val kept = ArrayList<ForwardSpec>()
            var dropped = 0
            for (f in h.forwards) {
                if (f.validate().isNotEmpty() || kept.size >= ForwardSpec.MAX_PER_HOST || f.bindPort in ports || f.id in ids) { dropped++; continue }
                ports.add(f.bindPort); ids.add(f.id); kept.add(f)
            }
            val clean = if (dropped == 0) h else h.copy(forwards = kept)
            return (if (restoreProblems(clean).isEmpty()) clean else null) to dropped
        }

        /**
         * 1.2.9 fix65 (rev-vc56 MUST-1): [Host.validate] minus a USERNAME error whose code is USER_HIDDEN_MARK. A host
         * saved before fix64 (or remembered from Quick Connect up to 1.2.8) may carry a hidden text-direction mark in its
         * user name; a restore keeps such a host exactly as stored (user name unchanged), so its pinned projects and any
         * Jump host that uses it as a hop come back too. The editor still refuses the mark on the next Save and offers the
         * one-tap fix. Every other problem (including BAD_USER / USER_TOO_LONG, which win over the mark) still drops it.
         */
        internal fun restoreProblems(h: Host): List<HostFieldError> =
            h.validate().filterNot { it.field == HostField.USERNAME && it.error.code == ParseErrorCode.USER_HIDDEN_MARK }

        /** 1.2.10 fix66 (rev-vc56b NIT-2): [h]'s user name has a hidden text-direction mark (the error the editor shows). */
        internal fun hasUserHiddenMark(h: Host): Boolean =
            h.validate().any { it.field == HostField.USERNAME && it.error.code == ParseErrorCode.USER_HIDDEN_MARK }
    }

    /** Secrets [export] couldn't read from the Vault last time (left out; their hosts fall back on import). */
    @Volatile var lastExportUnreadable: Int = 0
        private set

    /** secfix04 B-2: counts of what the last [export] actually wrote (null before the first export). */
    @Volatile var lastExportWritten: BackupSummary? = null
        private set

    /** Counts for the export sheet (no Vault decrypts). */
    fun summary(includeSecrets: Boolean): BackupSummary {
        val hs = hosts.all()
        val ks = keys.all()
        val tokens = cfIdentities.serviceTokens()
        val pwRefs = passwordRefs(hs).filter { vault.info(it)?.kind == VaultKind.PASSWORD }
        val without = hs.count { h ->
            if (!includeSecrets) needsSecret(h) else fallbackOf(h, { id -> ks.any { it.id == id } }, { it in pwRefs }, { id -> tokens.any { it.id == id } }) != null
        }
        val nKeys = if (includeSecrets) ks.size else 0
        val nPw = if (includeSecrets) pwRefs.size else 0
        val nTok = if (includeSecrets) tokens.size else 0
        return BackupSummary(
            hosts = hs.size, keys = nKeys, passwords = nPw, serviceTokens = nTok, knownHosts = knownHosts.all().size,
            snippets = snippets.all().size, hasSettings = true, includesSecrets = includeSecrets && nKeys + nPw + nTok > 0,
            hostsWithoutSecret = without, projects = projectsOut(hs)?.size ?: 0,
        )
    }

    /** Payload JSON bytes (UTF-8). Holds secrets when [includeSecrets]: encrypt it, then zero it (`fill(0)`). */
    fun export(includeSecrets: Boolean): ByteArray {
        val secrets = ArrayList<ByteArray>()
        val tagBytes = ByteArray(12).also { rnd.nextBytes(it) }
        val tag = tagBytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val prefix = "consolu-secret-$tag-"
        fun placeholder(b64: ByteArray): String {
            secrets.add(b64)
            return prefix + (secrets.size - 1)
        }
        var unreadable = 0
        val keyIds = HashSet<String>()
        val pwRefs = HashSet<String>()
        val tokIds = HashSet<String>()
        try {
            val hs = hosts.all()
            val keyList = ArrayList<Map<String, Any?>>()
            val pwList = ArrayList<Map<String, Any?>>()
            val tokList = ArrayList<Map<String, Any?>>()
            if (includeSecrets) {
                val enc = Base64.getEncoder()
                for (k in keys.all()) {
                    val b64 = readSecret(k.vaultRef) { enc.encode(it) }
                    if (b64 == null) { unreadable++; continue }
                    keyList.add(linkedMapOf("entry" to ModelJson.keyToJson(k), "private_openssh_b64" to placeholder(b64)))
                    keyIds.add(k.id)
                }
                for (ref in passwordRefs(hs)) {
                    val info = vault.info(ref)
                    if (info == null || info.kind != VaultKind.PASSWORD) continue
                    val b64 = readSecret(ref) { enc.encode(it) }
                    if (b64 == null) { unreadable++; continue }
                    pwList.add(linkedMapOf("ref" to ref, "label" to info.label, "secret_b64" to placeholder(b64)))
                    pwRefs.add(ref)
                }
                for (c in cfIdentities.serviceTokens()) {
                    val pair = readSecret(c.vaultRef) { blob ->
                        val id = tokenField(blob, "client_id")
                        val sec = tokenField(blob, "client_secret")
                        try {
                            if (id == null || sec == null || id.isEmpty() || sec.isEmpty()) null else enc.encode(id) to enc.encode(sec)
                        } finally {
                            id?.fill(0)
                            sec?.fill(0)
                        }
                    }
                    if (pair == null) { unreadable++; continue }
                    tokList.add(linkedMapOf(
                        "identity" to ModelJson.cfToJson(c), "client_id_b64" to placeholder(pair.first),
                        "client_secret_b64" to placeholder(pair.second),
                    ))
                    tokIds.add(c.id)
                }
            }
            val doc = linkedMapOf<String, Any?>(
                "v" to PAYLOAD_VERSION.toLong(), "kind" to PAYLOAD_KIND, "created" to clock() / 1000, "app" to appVersion,
                "secrets" to (includeSecrets && secrets.isNotEmpty()),
                "hosts" to hs.map(ModelJson::hostToJson),
                "keys" to keyList, "passwords" to pwList, "service_tokens" to tokList,
                "known_hosts" to knownHosts.all().map(ModelJson::knownToJson),
                "snippets" to snippets.all().map(ModelJson::snippetToJson),
                "settings" to settingsOut(),
            )
            // 0.5 (W-11): only with a port (without one the payload stays byte-identical to 0.4's); written even when empty,
            // so a restore with replaceExisting can tell "this phone had no pins" from a 0.4 file (which changes no pins).
            val projectList = projectsOut(hs)
            if (projectList != null) doc["projects"] = projectList
            val skeleton = Json.write(doc).toByteArray(Charsets.UTF_8)
            lastExportUnreadable = unreadable
            // secfix04 B-2: what was actually written (an unreadable Vault item is left out, so its host falls back).
            lastExportWritten = BackupSummary(
                hosts = hs.size, keys = keyList.size, passwords = pwList.size, serviceTokens = tokList.size,
                knownHosts = (doc["known_hosts"] as List<*>).size, snippets = (doc["snippets"] as List<*>).size, hasSettings = true,
                includesSecrets = includeSecrets && secrets.isNotEmpty(),
                hostsWithoutSecret = hs.count { h ->
                    if (!includeSecrets) needsSecret(h) else fallbackOf(h, { it in keyIds }, { it in pwRefs }, { it in tokIds }) != null
                },
                projects = projectList?.size ?: 0,
            )
            return splice(skeleton, prefix.toByteArray(Charsets.US_ASCII), secrets)
        } finally {
            for (s in secrets) s.fill(0)
        }
    }

    fun preview(payload: ByteArray): BackupPreview {
        val p = read(payload)
        try {
            val conflicts = ArrayList<BackupConflict>()
            for (h in p.hosts) hosts.get(h.id)?.let { conflicts.add(BackupConflict(BackupRecordKind.HOST, h.id, h.name, BackupConflictReason.SAME_ID, it.id)) }
            for (k in p.keys) {
                if (k.secret == null) continue
                val byFp = keys.byFingerprint(k.entry.fingerprint)
                if (byFp != null) conflicts.add(BackupConflict(BackupRecordKind.KEY, k.entry.id, k.entry.name, BackupConflictReason.SAME_FINGERPRINT, byFp.id))
                else keys.get(k.entry.id)?.let { conflicts.add(BackupConflict(BackupRecordKind.KEY, k.entry.id, k.entry.name, BackupConflictReason.SAME_ID, it.id)) }
            }
            for (t in p.tokens) {
                if (t.clientId == null || t.clientSecret == null) continue
                val same = cfIdentities.get(t.identity.id)
                if (same != null) conflicts.add(BackupConflict(BackupRecordKind.SERVICE_TOKEN, t.identity.id, t.identity.label, BackupConflictReason.SAME_ID, same.id))
                else findTokenByClientId(t.clientId)?.let {
                    conflicts.add(BackupConflict(BackupRecordKind.SERVICE_TOKEN, t.identity.id, t.identity.label, BackupConflictReason.SAME_FINGERPRINT, it.id))
                }
            }
            for (k in p.knownHosts) {
                val local = knownHosts.get(k.id) ?: continue
                if (!sameServerKey(local, k)) conflicts.add(BackupConflict(BackupRecordKind.KNOWN_HOST, k.id, k.label.ifEmpty { k.id }, BackupConflictReason.DIFFERENT_HOST_KEY, local.id))
            }
            for (s in p.snippets) snippets.get(s.id)?.let { conflicts.add(BackupConflict(BackupRecordKind.SNIPPET, s.id, s.name, BackupConflictReason.SAME_ID, it.id)) }

            val keyIds = p.keys.filter { it.secret != null }.map { it.entry.id }.toSet()
            val pwRefs = p.passwords.filter { it.secret != null }.map { it.ref }.toSet()
            val tokIds = p.tokens.filter { it.clientId != null && it.clientSecret != null }.map { it.identity.id }.toSet()
            val without = p.hosts.count { h ->
                fallbackOf(h,
                    { id -> id in keyIds || keys.get(id) != null },
                    { ref -> ref in pwRefs || vault.info(ref)?.kind == VaultKind.PASSWORD },
                    { id -> id in tokIds || cfIdentities.get(id)?.kind == CfIdentityKind.SERVICE_TOKEN }) != null
            }
            val summary = BackupSummary(
                hosts = p.hosts.size, keys = keyIds.size, passwords = pwRefs.size, serviceTokens = tokIds.size,
                knownHosts = p.knownHosts.size, snippets = p.snippets.size, hasSettings = p.settings != null,
                includesSecrets = keyIds.size + pwRefs.size + tokIds.size > 0, hostsWithoutSecret = without,
                projects = p.projects?.values?.sumOf { it.size } ?: 0,
            )
            return BackupPreview(p.created, p.app, summary, conflicts)
        } finally {
            p.wipe()
        }
    }

    /**
     * Restores [payload]. [replaceExisting] = records with the same id are overwritten; otherwise they are kept as they
     * are and the backup's copy is skipped. Vault items are written before the records that point at them; on failure
     * the Vault items this call wrote and nothing references are deleted again, then the error is rethrown.
     */
    fun apply(payload: ByteArray, replaceExisting: Boolean): BackupApplied {
        val p = read(payload)
        val added = HashMap<BackupRecordKind, Int>()
        val replaced = HashMap<BackupRecordKind, Int>()
        val skipped = HashMap<BackupRecordKind, Int>()
        fun inc(m: MutableMap<BackupRecordKind, Int>, k: BackupRecordKind) { m[k] = (m[k] ?: 0) + 1 }
        val newRefs = ArrayList<String>()
        val oldRefs = ArrayList<String>()
        try {
            // 1. Which hosts are written.
            val hostsToWrite = ArrayList<Host>()
            for (h in p.hosts) {
                val local = hosts.get(h.id)
                if (local != null && !replaceExisting) { inc(skipped, BackupRecordKind.HOST); continue }
                hostsToWrite.add(h)
            }

            // 2. Keys → Vault, entries staged.
            val keyMap = HashMap<String, String>()
            val keyEntries = ArrayList<KeyEntry>()
            for (k in p.keys) {
                val secret = k.secret
                if (secret == null) { inc(skipped, BackupRecordKind.KEY); continue }
                val byFp = keys.byFingerprint(k.entry.fingerprint)
                if (byFp != null) { keyMap[k.entry.id] = byFp.id; inc(skipped, BackupRecordKind.KEY); continue }
                if (!keyMatches(secret, k.entry.fingerprint)) { inc(skipped, BackupRecordKind.KEY); continue }
                val ref = vault.put(VaultKind.PRIVATE_KEY, secret, label = k.entry.name)
                newRefs.add(ref)
                val same = keys.get(k.entry.id)
                when {
                    same == null -> { keyEntries.add(k.entry.copy(vaultRef = ref)); keyMap[k.entry.id] = k.entry.id; inc(added, BackupRecordKind.KEY) }
                    replaceExisting -> { keyEntries.add(k.entry.copy(vaultRef = ref)); keyMap[k.entry.id] = k.entry.id; oldRefs.add(same.vaultRef); inc(replaced, BackupRecordKind.KEY) }
                    else -> { val nid = newId(); keyEntries.add(k.entry.copy(id = nid, vaultRef = ref)); keyMap[k.entry.id] = nid; inc(added, BackupRecordKind.KEY) }
                }
            }

            // 3. Service tokens → Vault, identities staged.
            val tokenMap = HashMap<String, String>()
            val tokenEntries = ArrayList<CfIdentity>()
            for (t in p.tokens) {
                val id = t.clientId
                val sec = t.clientSecret
                if (id == null || sec == null || !tokenBytesOk(id) || !tokenBytesOk(sec)) { inc(skipped, BackupRecordKind.SERVICE_TOKEN); continue }
                val same = cfIdentities.get(t.identity.id)
                if (same != null && (!replaceExisting || same.kind != CfIdentityKind.SERVICE_TOKEN)) {
                    if (same.kind == CfIdentityKind.SERVICE_TOKEN) tokenMap[t.identity.id] = same.id
                    inc(skipped, BackupRecordKind.SERVICE_TOKEN); continue
                }
                if (same == null) {
                    val byClient = findTokenByClientId(id)
                    if (byClient != null) { tokenMap[t.identity.id] = byClient.id; inc(skipped, BackupRecordKind.SERVICE_TOKEN); continue }
                }
                val blob = tokenJson(id, sec)
                val ref = try {
                    vault.put(VaultKind.SERVICE_TOKEN, blob, label = t.identity.label)
                } finally {
                    blob.fill(0)
                }
                newRefs.add(ref)
                val now = clock()
                tokenEntries.add(t.identity.copy(vaultRef = ref, updatedAt = now))
                tokenMap[t.identity.id] = t.identity.id
                if (same == null) inc(added, BackupRecordKind.SERVICE_TOKEN) else { oldRefs.add(same.vaultRef); inc(replaced, BackupRecordKind.SERVICE_TOKEN) }
            }

            // 4. Saved passwords of the hosts being written → Vault (always new refs).
            val neededPw = passwordRefs(hostsToWrite).toSet()
            val pwMap = HashMap<String, String>()
            for (pw in p.passwords) {
                val secret = pw.secret
                if (secret == null || pw.ref !in neededPw || pw.ref in pwMap) { inc(skipped, BackupRecordKind.PASSWORD); continue }
                val ref = vault.put(VaultKind.PASSWORD, secret, label = pw.label)
                newRefs.add(ref)
                pwMap[pw.ref] = ref
                inc(added, BackupRecordKind.PASSWORD)
            }

            // 5. Hosts: point auth / routes at what exists now; fall back (and flag) where the secret is missing.
            val fallbacks = LinkedHashMap<String, SecretFallback>()
            val finalHosts = hostsToWrite.map { h ->
                var auth = h.auth
                var route = h.route
                when (val a = h.auth) {
                    is HostAuth.Key -> {
                        val k = keyMap[a.keyId] ?: a.keyId.takeIf { keys.get(it) != null }
                        if (k != null) auth = HostAuth.Key(k) else { auth = HostAuth.AskEveryTime; fallbacks[h.id] = SecretFallback.KEY_MISSING }
                    }
                    is HostAuth.Password -> {
                        val r = pwMap[a.secretRef] ?: a.secretRef.takeIf { vault.info(it)?.kind == VaultKind.PASSWORD }
                        if (r != null) auth = HostAuth.Password(r) else { auth = HostAuth.AskEveryTime; fallbacks[h.id] = SecretFallback.PASSWORD_MISSING }
                    }
                    is HostAuth.AskEveryTime -> Unit
                }
                val r = h.route
                if (r is Route.CloudflareAccess) {
                    val sa = r.auth
                    if (sa is AccessAuth.ServiceToken) {
                        val t = tokenMap[sa.tokenRef] ?: sa.tokenRef.takeIf { cfIdentities.get(it)?.kind == CfIdentityKind.SERVICE_TOKEN }
                        route = if (t != null) Route.CloudflareAccess(r.accessHostname, AccessAuth.ServiceToken(t)) else {
                            fallbacks.putIfAbsent(h.id, SecretFallback.SERVICE_TOKEN_MISSING)
                            Route.CloudflareAccess(r.accessHostname, AccessAuth.BrowserSignIn)
                        }
                    }
                }
                val local = hosts.get(h.id)
                val oldPw = (local?.auth as? HostAuth.Password)?.secretRef
                if (oldPw != null && oldPw != (auth as? HostAuth.Password)?.secretRef) oldRefs.add(oldPw)
                if (local == null) inc(added, BackupRecordKind.HOST) else inc(replaced, BackupRecordKind.HOST)
                h.copy(auth = auth, route = route)
            }

            // 6. Records (one write per store).
            keys.upsertAll(keyEntries)
            cfIdentities.upsertAll(tokenEntries)
            hosts.upsertAll(finalHosts)

            val khWrite = ArrayList<KnownHost>()
            var keysKept = 0
            for (k in p.knownHosts) {
                val local = knownHosts.get(k.id)
                when {
                    local == null -> { khWrite.add(k); inc(added, BackupRecordKind.KNOWN_HOST) }
                    sameServerKey(local, k) -> inc(skipped, BackupRecordKind.KNOWN_HOST)
                    // secfix04 B-1: a server key this phone already trusts is never replaced by a backup's, even with
                    // replaceExisting — a backup must not be able to pre-approve a different (possibly hostile) server.
                    else -> { inc(skipped, BackupRecordKind.KNOWN_HOST); keysKept++ }
                }
            }
            knownHosts.upsertAll(khWrite)

            val snWrite = ArrayList<Snippet>()
            for (s in p.snippets) {
                val local = snippets.get(s.id)
                when {
                    local == null -> { snWrite.add(s); inc(added, BackupRecordKind.SNIPPET) }
                    replaceExisting -> { snWrite.add(s); inc(replaced, BackupRecordKind.SNIPPET) }
                    else -> inc(skipped, BackupRecordKind.SNIPPET)
                }
            }
            snippets.upsertAll(snWrite)

            var settingsApplied = false
            val ps = p.settings
            if (ps != null) {
                // "Untouched" ignores the device-local security fields (they are never restored, P-9).
                val cur = settings.get()
                if (replaceExisting || keepDeviceSecurity(cur, Settings()) == Settings()) {
                    settings.update { device -> keepDeviceSecurity(ps, device) }
                    settingsApplied = true
                    inc(replaced, BackupRecordKind.SETTINGS)
                    // 1.0 (settings10): the Text size goes with the rest of the settings block — on a merge only while this
                    // phone's own choice is still the default (a size someone picked to read the app is never shrunk by a
                    // restore they didn't ask to replace). A port failure costs only the Text size.
                    val ts = p.textSize
                    val port = display
                    if (ts != null && port != null) try {
                        if (replaceExisting || port.textSize() == TEXT_SIZES[0]) port.setTextSize(ts)
                    } catch (e: Exception) { }
                } else inc(skipped, BackupRecordKind.SETTINGS)
            }

            // 6b. 0.5 (W-11): Files' pins + labels, only when this build has a port AND the backup carries the field (a 0.4
            // file never touches pins). Hosts keep their ids, so a pin list goes to the same host id. A written host (new, or
            // replaceExisting) → restore(replace = replaceExisting); a kept host (exists, !replaceExisting) → merge. A port
            // failure costs only that host's pins: everything above is already saved, so it is counted, not thrown.
            var projectsHanded = 0
            var projectsFailed = 0
            val port = projects
            val pp = p.projects
            if (port != null && pp != null) {
                val written = hostsToWrite.mapTo(HashSet()) { it.id }
                for (h in p.hosts) {
                    val list = pp[h.id].orEmpty()
                    val replace = h.id in written && replaceExisting
                    if (list.isEmpty() && !replace) continue // a merge of nothing changes nothing
                    try {
                        port.restore(h.id, list, replace)
                        projectsHanded += list.size
                    } catch (e: Exception) {
                        projectsFailed++
                    }
                }
            }

            // 7. Vault items nothing points at any more (replaced keys / tokens / passwords).
            val live = referencedRefs()
            for (ref in oldRefs.distinct()) if (ref !in live) vault.delete(ref)
            return BackupApplied(added, replaced, skipped, fallbacks, settingsApplied, keysKept, p.invalid, p.forwardsDropped,
                projects = projectsHanded, projectsDropped = p.projectsDropped, projectsFailed = projectsFailed,
                hiddenMarkUsers = finalHosts.count { hasUserHiddenMark(it) }, // fix66 (NIT-2): only hosts this restore wrote
                hiddenMarkNames = finalHosts.filter { hasUserHiddenMark(it) }.map { it.displayName }) // rev-vc57 NIT-3
        } catch (e: Exception) {
            try {
                val live = referencedRefs()
                for (ref in newRefs) if (ref !in live) vault.delete(ref)
            } catch (cleanup: Exception) {
                e.addSuppressed(cleanup)
            }
            throw e
        } finally {
            p.wipe()
        }
    }

    // ---------------------------------------------------------------------------------------------- payload reading

    private class PKey(val entry: KeyEntry, val secret: ByteArray?)
    private class PPassword(val ref: String, val label: String, val secret: ByteArray?)
    private class PToken(val identity: CfIdentity, val clientId: ByteArray?, val clientSecret: ByteArray?)

    private class Payload(
        val created: Long, val app: String, val hosts: List<Host>, val keys: List<PKey>, val passwords: List<PPassword>,
        val tokens: List<PToken>, val knownHosts: List<KnownHost>, val snippets: List<Snippet>, val settings: Settings?,
        private val secrets: List<ByteArray>,
        /** secfix04 B-5: records left out by [read] because they failed validation. */
        val invalid: Map<BackupRecordKind, Int> = emptyMap(),
        val forwardsDropped: Int = 0,
        /** 0.5 (W-11): host id → checked pins; null = no port, or the payload has no usable "projects" field (0.4 file). */
        val projects: Map<String, List<BackupProject>>? = null,
        val projectsDropped: Int = 0,
        /** 1.0 (settings10): the backup's Text size (a [TEXT_SIZES] name); null = no port, no key or an unknown value. */
        val textSize: String? = null,
    ) {
        fun wipe() { for (s in secrets) s.fill(0) }
    }

    private fun read(payload: ByteArray): Payload {
        if (payload.size > MAX_PAYLOAD_BYTES) throw BackupPayloadException("Backup payload too big")
        val secrets = ArrayList<ByteArray>()
        try {
            val scrubbed = scrub(payload, secrets)
            val o = try {
                JsonObj(Json.parseObject(String(scrubbed, Charsets.UTF_8)))
            } catch (e: Exception) {
                throw BackupPayloadException("Backup payload isn't valid JSON", e)
            }
            try {
                val v = o.int("v")
                if (v > PAYLOAD_VERSION) throw BackupPayloadException("Backup payload v$v is newer than this app", newer = true)
                if (v < 1 || o.str("kind") != PAYLOAD_KIND) throw BackupPayloadException("Not a Consolu backup payload")
                fun secret(obj: JsonObj, key: String): ByteArray? {
                    val s = obj.strOrNull(key) ?: return null
                    if (!s.startsWith("#")) throw BackupPayloadException("Bad secret field $key")
                    return secrets.getOrNull(s.substring(1).toIntOrNull() ?: -1) ?: throw BackupPayloadException("Bad secret field $key")
                }
                val hostsRaw = firstPerId(o.objList("hosts").map(ModelJson::hostFromJson)) { it.id }
                val hostsIn = ArrayList<Host>(hostsRaw.size)
                var invalidHosts = 0
                var fwdDropped = 0
                for (h in hostsRaw) {
                    val (clean, dropped) = sanitizeHost(h)
                    if (clean == null) invalidHosts++ else { hostsIn.add(clean); fwdDropped += dropped }
                }
                val keysIn = firstPerId(o.objList("keys").map { PKey(ModelJson.keyFromJson(it.obj("entry")), secret(it, "private_openssh_b64")) }) { it.entry.id }
                val pwIn = firstPerId(o.objList("passwords").map { PPassword(it.str("ref"), it.str("label", ""), secret(it, "secret_b64")) }) { it.ref }
                val tokIn = firstPerId(o.objList("service_tokens").mapNotNull {
                    val ident = ModelJson.cfFromJson(it.obj("identity"))
                    // Never import browser sign-in identities, even if a hand-made payload has one.
                    if (ident.kind != CfIdentityKind.SERVICE_TOKEN) null
                    else PToken(ident, secret(it, "client_id_b64"), secret(it, "client_secret_b64"))
                }) { it.identity.id }
                val khIn = firstPerId(o.objList("known_hosts").map(ModelJson::knownFromJson)) { it.id }
                val snRaw = firstPerId(o.objList("snippets").map(ModelJson::snippetFromJson)) { it.id }
                val snIn = snRaw.filter { it.validate().isEmpty() }
                val invalid = HashMap<BackupRecordKind, Int>()
                if (invalidHosts > 0) invalid[BackupRecordKind.HOST] = invalidHosts
                if (snRaw.size > snIn.size) invalid[BackupRecordKind.SNIPPET] = snRaw.size - snIn.size
                val st = o.objOrNull("settings")?.let { ModelJson.settingsFromJson(it).normalized() }
                val (projIn, projDropped) = if (projects != null) readProjects(o, hostsIn) else (null to 0)
                // 1.0 (settings10): "text_size" inside "settings", only with a port; an unknown value — or a non-string one —
                // is ignored (it never makes the rest of the backup unreadable).
                val textSize = if (display == null) null
                    else try { o.objOrNull("settings")?.strOrNull("text_size")?.takeIf { it in TEXT_SIZES } } catch (e: Exception) { null }
                return Payload(o.long("created"), o.str("app", "?"), hostsIn, keysIn, pwIn, tokIn, khIn, snIn, st, secrets, invalid, fwdDropped,
                    projIn, projDropped, textSize = textSize)
            } catch (e: BackupPayloadException) {
                throw e
            } catch (e: Exception) {
                throw BackupPayloadException("Backup payload couldn't be read (${e.javaClass.simpleName})", e)
            }
        } catch (e: Exception) {
            for (s in secrets) s.fill(0)
            throw e
        }
    }

    /**
     * The "settings" object: ModelJson's fields, plus 1.0's "text_size" when a [DisplayPrefsPort] is wired (without one it is
     * exactly ModelJson.settingsToJson, so the payload stays byte-identical to 0.5's). A port that throws leaves it out.
     */
    private fun settingsOut(): Map<String, Any?> {
        val base = ModelJson.settingsToJson(settings.get())
        val port = display ?: return base
        val ts = try { port.textSize() } catch (e: Exception) { null }
        if (ts == null || ts !in TEXT_SIZES) return base
        return LinkedHashMap(base).apply { put("text_size", ts) }
    }

    /**
     * 0.5 (W-11): the "projects" entries for the exported hosts [hs] (host order, then pin order), checked with
     * [BackupProjects.sanitize]; null without a port. Hosts that aren't exported (none today: every host is) never appear.
     */
    private fun projectsOut(hs: List<Host>): List<Map<String, Any?>>? {
        val port = projects ?: return null
        val all = port.all()
        val out = ArrayList<Map<String, Any?>>()
        for (h in hs) {
            for (pr in BackupProjects.sanitize(all[h.id].orEmpty())) {
                val e = linkedMapOf<String, Any?>("host_id" to h.id, "path" to pr.path)
                pr.label?.let { e["label"] = it }
                out.add(e)
            }
        }
        return out
    }

    /**
     * 0.5 (W-11): the "projects" field, read leniently (an optional field never makes a backup unreadable). Absent or null
     * → (null, 0) = no pin changes; not an array → (null, 1). An entry needs a string "host_id" naming a host this backup
     * restores (unknown ids, and hosts left out as invalid, are dropped) and a string "path" that [BackupProjects.cleanPath]
     * accepts; "label" goes through [BackupProjects.cleanLabel] (bad, or not a string → no label; the pin stays). Per host
     * the first entry per path wins and at most [BackupProjects.MAX_PINS] are kept. Returns the map + the dropped count.
     */
    @Suppress("UNCHECKED_CAST")
    private fun readProjects(o: JsonObj, hostsIn: List<Host>): Pair<Map<String, List<BackupProject>>?, Int> {
        val raw = o.map["projects"] ?: return null to 0
        if (raw !is List<*>) return null to 1
        val ids = hostsIn.mapTo(HashSet()) { it.id }
        val out = LinkedHashMap<String, MutableList<BackupProject>>()
        var dropped = 0
        for (e in raw) {
            val m = e as? Map<String, Any?>
            val hostId = m?.get("host_id") as? String
            val path = BackupProjects.cleanPath(m?.get("path") as? String)
            if (m == null || hostId == null || path == null || hostId !in ids) { dropped++; continue }
            val list = out.getOrPut(hostId) { ArrayList() }
            if (list.size >= BackupProjects.MAX_PINS || list.any { it.path == path }) { dropped++; continue }
            list.add(BackupProject(path, BackupProjects.cleanLabel(m["label"] as? String)))
        }
        return out to dropped
    }

    /**
     * Copies [payload] with the value of every secret field ([SECRET_FIELDS]) replaced by `"#<n>"`; the decoded secret
     * bytes go to [out] (index n). A tiny JSON-aware scan (strings and escapes tracked), so a host name that merely
     * contains the text `secret_b64` is left alone.
     */
    internal fun scrub(payload: ByteArray, out: MutableList<ByteArray>): ByteArray {
        val names = SECRET_FIELDS.map { it.toByteArray(Charsets.US_ASCII) }
        val res = java.io.ByteArrayOutputStream(payload.size)
        val n = payload.size
        var i = 0
        fun ws(at: Int): Int {
            var j = at
            while (j < n && (payload[j] == ' '.code.toByte() || payload[j] == '\n'.code.toByte() || payload[j] == '\r'.code.toByte() || payload[j] == '\t'.code.toByte())) j++
            return j
        }
        while (i < n) {
            val b = payload[i]
            if (b != '"'.code.toByte()) { res.write(b.toInt()); i++; continue }
            val start = i
            i++
            while (i < n && payload[i] != '"'.code.toByte()) i += if (payload[i] == '\\'.code.toByte()) 2 else 1
            if (i >= n) throw BackupPayloadException("Unterminated string in payload")
            i++ // past the closing quote
            res.write(payload, start, i - start)
            val len = i - start - 2
            val isSecretKey = names.any { nm -> nm.size == len && (0 until len).all { payload[start + 1 + it] == nm[it] } }
            if (!isSecretKey) continue
            val colon = ws(i)
            if (colon >= n || payload[colon] != ':'.code.toByte()) continue
            val vStart = ws(colon + 1)
            if (vStart >= n || payload[vStart] != '"'.code.toByte()) continue
            res.write(payload, i, vStart - i) // whitespace + colon + whitespace
            var j = vStart + 1
            var count = 0
            while (j < n && payload[j] != '"'.code.toByte()) {
                val c = payload[j].toInt()
                val ok = c in 'A'.code..'Z'.code || c in 'a'.code..'z'.code || c in '0'.code..'9'.code || c == '+'.code || c == '/'.code || c == '='.code
                if (c == '\\'.code && j + 1 < n && payload[j + 1] == '/'.code.toByte()) { j += 2; count++; continue }
                if (!ok) throw BackupPayloadException("Bad secret value in payload")
                j++; count++
            }
            if (j >= n) throw BackupPayloadException("Unterminated secret in payload")
            val raw = ByteArray(count)
            var k = 0
            var q = vStart + 1
            while (q < j) {
                if (payload[q] == '\\'.code.toByte()) q++
                raw[k++] = payload[q++]
            }
            try {
                out.add(Base64.getDecoder().decode(raw))
            } catch (e: IllegalArgumentException) {
                throw BackupPayloadException("Bad secret value in payload")
            } finally {
                raw.fill(0)
            }
            res.write(("\"#" + (out.size - 1) + "\"").toByteArray(Charsets.US_ASCII))
            i = j + 1
        }
        return res.toByteArray()
    }

    // ---------------------------------------------------------------------------------------------- helpers

    /** [skeleton] with each `<prefix><n>` (inside its quotes) replaced by secrets[n]; one exact-size allocation. */
    internal fun splice(skeleton: ByteArray, prefix: ByteArray, secrets: List<ByteArray>): ByteArray {
        if (secrets.isEmpty()) return skeleton
        class Hit(val at: Int, val end: Int, val idx: Int)
        val hits = ArrayList<Hit>()
        var i = 0
        outer@ while (i <= skeleton.size - prefix.size) {
            for (k in prefix.indices) if (skeleton[i + k] != prefix[k]) { i++; continue@outer }
            var j = i + prefix.size
            var idx = 0
            val digitsStart = j
            while (j < skeleton.size && skeleton[j].toInt() in 48..57) { idx = idx * 10 + (skeleton[j].toInt() - 48); j++ }
            if (j == digitsStart || idx >= secrets.size) { i++; continue }
            hits.add(Hit(i, j, idx))
            i = j
        }
        check(hits.size == secrets.size) { "secret placeholders: ${hits.size} != ${secrets.size}" }
        var size = skeleton.size
        for (h in hits) size += secrets[h.idx].size - (h.end - h.at)
        val out = ByteArray(size)
        var src = 0
        var dst = 0
        for (h in hits) {
            System.arraycopy(skeleton, src, out, dst, h.at - src); dst += h.at - src
            val s = secrets[h.idx]
            System.arraycopy(s, 0, out, dst, s.size); dst += s.size
            src = h.end
        }
        System.arraycopy(skeleton, src, out, dst, skeleton.size - src)
        return out
    }

    private fun <R> readSecret(ref: String, block: (ByteArray) -> R?): R? = try {
        vault.use(ref, block)
    } catch (e: VaultUnreadableException) {
        null
    } catch (e: NoSuchElementException) {
        null
    }

    /** `{"client_id":"…","client_secret":"…"}` (the Vault's service-token format) → a copy of one value's bytes. */
    internal fun tokenField(blob: ByteArray, name: String): ByteArray? {
        val pat = "\"$name\":\"".toByteArray(Charsets.US_ASCII)
        var i = 0
        outer@ while (i <= blob.size - pat.size) {
            for (k in pat.indices) if (blob[i + k] != pat[k]) { i++; continue@outer }
            val s = i + pat.size
            var e = s
            while (e < blob.size && blob[e] != '"'.code.toByte()) e++
            if (e >= blob.size) return null
            return blob.copyOfRange(s, e)
        }
        return null
    }

    private fun tokenBytesOk(b: ByteArray) = b.isNotEmpty() && b.size <= 4096 && b.all {
        val c = it.toInt()
        c in 'A'.code..'Z'.code || c in 'a'.code..'z'.code || c in '0'.code..'9'.code ||
            c == '.'.code || c == '-'.code || c == '_'.code || c == '='.code || c == '+'.code || c == '/'.code
    }

    private fun tokenJson(id: ByteArray, sec: ByteArray): ByteArray {
        val a = "{\"client_id\":\"".toByteArray(Charsets.US_ASCII)
        val b = "\",\"client_secret\":\"".toByteArray(Charsets.US_ASCII)
        val c = "\"}".toByteArray(Charsets.US_ASCII)
        val out = ByteArray(a.size + id.size + b.size + sec.size + c.size)
        var p = 0
        for (part in listOf(a, id, b, sec, c)) { System.arraycopy(part, 0, out, p, part.size); p += part.size }
        return out
    }

    private fun findTokenByClientId(clientId: ByteArray): CfIdentity? {
        if (!tokenBytesOk(clientId)) return null
        val chars = CharArray(clientId.size) { clientId[it].toInt().toChar() }
        try {
            return cfIdentities.findServiceToken(chars)
        } catch (e: Exception) {
            return null
        } finally {
            chars.fill('\u0000')
        }
    }

    private fun keyMatches(privateOpenSsh: ByteArray, fingerprint: String): Boolean = try {
        SshKeys.fingerprint(SshKeys.publicBlobOfStored(privateOpenSsh)) == fingerprint
    } catch (e: Exception) {
        false
    }

    private fun sameServerKey(a: KnownHost, b: KnownHost) = a.fingerprint == b.fingerprint && a.publicKeyBase64 == b.publicKeyBase64

    private fun passwordRefs(hs: List<Host>): List<String> = hs.mapNotNull { (it.auth as? HostAuth.Password)?.secretRef }.distinct()

    private fun needsSecret(h: Host): Boolean =
        h.auth is HostAuth.Key || h.auth is HostAuth.Password || ((h.route as? Route.CloudflareAccess)?.auth is AccessAuth.ServiceToken)

    private fun fallbackOf(h: Host, hasKey: (String) -> Boolean, hasPw: (String) -> Boolean, hasToken: (String) -> Boolean): SecretFallback? {
        when (val a = h.auth) {
            is HostAuth.Key -> if (!hasKey(a.keyId)) return SecretFallback.KEY_MISSING
            is HostAuth.Password -> if (!hasPw(a.secretRef)) return SecretFallback.PASSWORD_MISSING
            is HostAuth.AskEveryTime -> Unit
        }
        val sa = (h.route as? Route.CloudflareAccess)?.auth
        if (sa is AccessAuth.ServiceToken && !hasToken(sa.tokenRef)) return SecretFallback.SERVICE_TOKEN_MISSING
        return null
    }

    private fun referencedRefs(): Set<String> {
        val s = HashSet<String>()
        keys.all().forEach { s.add(it.vaultRef) }
        cfIdentities.all().forEach { s.add(it.vaultRef) }
        hosts.all().forEach { h -> (h.auth as? HostAuth.Password)?.let { s.add(it.secretRef) } }
        return s
    }
}
