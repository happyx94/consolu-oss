package com.lulabs.consolu.ui.importer

import com.lulabs.consolu.core.power.ImportWarning
import com.lulabs.consolu.core.power.SshConfigParser
import com.lulabs.consolu.core.power.SshIncludeResolver
import com.lulabs.consolu.core.power.SshIncludedFile
import com.lulabs.consolu.core.power.SshPatterns
import java.io.IOException

/*
 * Lane ui04-hosts (0.4): reading `~/.ssh/config` and its Include files from a server. Pure Kotlin (no android.*) over
 * the tiny [ConfigFs] seam, so it runs in JVM tests with a fake file system; the SFTP side is [SftpConfigFs].
 *
 * Rules (POWER_CONTRACT §4 + lane decision D4):
 *  - the main file and every included file are read only up to [SshConfigParser.MAX_BYTES] in all (256 KiB);
 *  - Include depth / file-count limits are the parser's (3 / 16); this resolver also stops reading after 16 files;
 *  - `~` / `~/x` = the remote home, an absolute path as is, a relative one under `~/.ssh/` (OpenSSH user config rule);
 *  - `*` / `?` globs only in the LAST path component (a glob in a directory → this Include fails, warned by the parser);
 *    matches sorted by name; hidden names only when the pattern itself starts with '.';
 *  - a name that looks like key material is never opened (id_*, *.pub, *.pem, *.key, *.ppk, authorized_keys*,
 *    known_hosts*, *.p12, *.pfx), even when an Include names it directly; they are counted in [ConfigIncludeResolver.skippedKeys];
 *  - secfix04 I-2: a file whose TEXT looks like a key (PEM / OpenSSH / PuTTY private key, public-key lines) is dropped
 *    right after reading — never parsed, never shown — and counted there too;
 *  - secfix04 I-5: a glob's folder listing stops after 1,000 names (INCLUDE_TOO_MANY).
 */

/** The four reads the importer needs. Blocking; called off the main thread. */
interface ConfigFs {
    /** Remote home directory, absolute, no trailing slash (except "/"). */
    fun home(): String

    /** Names in [dir] with "is a regular file (links followed)"; null = not a directory / can't be listed. */
    fun list(dir: String): List<Pair<String, Boolean>>?

    /**
     * At most [max] names of [dir] (secfix04 I-5): an implementation that can stop reading early does (SFTP stops the
     * READDIR loop), so a folder with 10^5 entries isn't listed in full. Default: [list], cut to [max].
     */
    fun list(dir: String, max: Int): List<Pair<String, Boolean>>? = list(dir)?.let { if (it.size > max) it.subList(0, max) else it }

    /** Size of the regular file at [path] (links followed); null = missing or not a regular file. */
    fun size(path: String): Long?

    /** The first [max] bytes of [path] as UTF-8 (malformed bytes replaced). */
    fun read(path: String, max: Int): String
}

object KeyPaths {
    private val PREFIX = listOf("id_", "authorized_keys", "known_hosts")
    private val SUFFIX = listOf(".pub", ".pem", ".key", ".ppk", ".p12", ".pfx")

    /** True for file names Consolu never opens during an import (private / public keys, known_hosts, authorized_keys). */
    fun looksLikeKey(name: String): Boolean {
        val n = name.substringAfterLast('/').lowercase()
        return PREFIX.any { n.startsWith(it) } || SUFFIX.any { n.endsWith(it) }
    }
}

object ConfigPaths {
    fun join(dir: String, name: String): String = if (dir.endsWith("/")) dir + name else "$dir/$name"

    /** `~/…`, absolute or relative-to-~/.ssh → absolute. */
    fun expand(pattern: String, home: String): String = when {
        pattern == "~" -> home
        pattern.startsWith("~/") -> join(home, pattern.substring(2))
        pattern.startsWith("/") -> pattern
        else -> join(join(home, ".ssh"), pattern)
    }

    fun parent(path: String): String {
        val i = path.trimEnd('/').lastIndexOf('/')
        return if (i <= 0) "/" else path.substring(0, i)
    }

    fun name(path: String): String = path.trimEnd('/').substringAfterLast('/')

    /** The user config the importer reads. */
    fun mainConfig(home: String): String = join(join(home, ".ssh"), "config")
}

/** What reading the main file found. */
sealed class MainConfig {
    class Ok(val path: String, val text: String) : MainConfig()
    class Missing(val path: String) : MainConfig()
    class TooBig(val path: String, val size: Long) : MainConfig()
}

object ConfigReader {
    /** `~/.ssh/config` (never a key file: the name is fixed). */
    fun readMain(fs: ConfigFs): MainConfig {
        val path = ConfigPaths.mainConfig(fs.home())
        val size = fs.size(path) ?: return MainConfig.Missing(path)
        if (size > SshConfigParser.MAX_BYTES) return MainConfig.TooBig(path, size)
        return MainConfig.Ok(path, fs.read(path, SshConfigParser.MAX_BYTES))
    }
}

/**
 * The parser's Include hook for SFTP mode. [budgetUsed] = bytes already read (the main file), so the 256 KiB cap is for
 * all files together. Stops (returns fewer files) once 16 files or the byte budget are used; the parser warns.
 */
class ConfigIncludeResolver(private val fs: ConfigFs, budgetUsed: Int = 0) : SshIncludeResolver {
    companion object {
        /** secfix04 I-5: names read from one Include glob's folder; a bigger folder → INCLUDE_TOO_MANY. */
        const val MAX_LIST_ENTRIES = 1000
    }

    private val home: String by lazy { fs.home() }
    var filesRead = 0
        private set
    var bytesRead = budgetUsed
        private set
    /** Include targets that looked like key material (by name, or by content after reading — secfix04 I-2) and were dropped. */
    var skippedKeys = 0
        private set
    private val pending = ArrayList<String>()

    override fun takeWarnings(): List<String> {
        if (pending.isEmpty()) return emptyList()
        val out = pending.toList()
        pending.clear()
        return out
    }

    override fun resolve(pattern: String, includingSource: String): List<SshIncludedFile> {
        val abs = ConfigPaths.expand(pattern.trim(), home)
        val dir = ConfigPaths.parent(abs)
        val leaf = ConfigPaths.name(abs)
        if (leaf.isEmpty()) return emptyList()
        if (SshPatterns.isWildcard(dir)) throw IOException("glob in a directory isn't followed")
        val paths: List<String> = if (SshPatterns.isWildcard(leaf)) {
            val listed = fs.list(dir, MAX_LIST_ENTRIES + 1) ?: return emptyList()
            val names = if (listed.size > MAX_LIST_ENTRIES) {
                pending.add(ImportWarning.INCLUDE_TOO_MANY)
                listed.subList(0, MAX_LIST_ENTRIES)
            } else listed
            val leafLower = leaf.lowercase()
            names.asSequence()
                .filter { (n, regular) -> regular && (leaf.startsWith(".") || !n.startsWith(".")) && SshPatterns.globLower(n.lowercase(), leafLower, null) }
                .map { it.first }.sorted().map { ConfigPaths.join(dir, it) }.toList()
        } else listOf(abs)
        val out = ArrayList<SshIncludedFile>()
        for (p in paths) {
            if (KeyPaths.looksLikeKey(p)) { skippedKeys++; continue }
            if (filesRead + keyReads >= SshConfigParser.MAX_INCLUDE_FILES) break
            val size = fs.size(p) ?: continue // a glob match that vanished / a directory: OpenSSH skips it too
            val left = SshConfigParser.MAX_BYTES - bytesRead
            if (size > left) {
                // Hand the parser something over the cap so it says TOO_BIG (it never sees more than left+1 bytes).
                out.add(SshIncludedFile(p, fs.read(p, left + 1)))
                break
            }
            val text = fs.read(p, size.toInt())
            bytesRead += text.toByteArray(Charsets.UTF_8).size
            // secfix04 I-2: a key whose NAME doesn't look like one (`github_deploy`, `work`): dropped here, never parsed
            // or shown — its lines would otherwise reach the preview as "ignored keywords". Not counted as an Include
            // file read (the preview's "also read N files"), but it still uses up the 16-file and byte budgets.
            if (SshConfigParser.looksLikeKeyMaterial(text)) { skippedKeys++; keyReads++; continue }
            filesRead++
            out.add(SshIncludedFile(p, text))
        }
        return out
    }

    /** Files read and then dropped as key material (they count against MAX_INCLUDE_FILES). */
    private var keyReads = 0
}
