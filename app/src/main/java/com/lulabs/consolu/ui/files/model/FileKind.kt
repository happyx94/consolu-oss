package com.lulabs.consolu.ui.files.model

import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry

/*
 * Consolu 0.2 Files (lane files-ui): what a row is (icon + tone), and whether the 0.2 viewer may open it. Pure Kotlin.
 * Config-first: this app's main job is editing server configs, so anything that looks like one (by extension, by a
 * well-known name, or because it sits under /etc) is CONFIG and gets the blue "code" tone of mock 04.
 */
enum class FileKind { FOLDER, FOLDER_LINK, CONFIG, CODE, TEXT, LOG, BACKUP, ARCHIVE, IMAGE, KEY, BINARY, SPECIAL, LINK_BROKEN }

/** Visual tone of the 42 dp row tile (mock 04): accent = folders, info = config/code, neutral = text, dim = backups. */
enum class Tone { ACCENT, INFO, NEUTRAL, DIM, ACCESS, OK }

object FileKinds {
    const val VIEW_LIMIT = 1L shl 20 // 1 MiB: the 0.2 read-only viewer

    private val CONFIG_EXT = setOf("conf", "cfg", "cnf", "ini", "yml", "yaml", "toml", "json", "json5", "env", "properties",
        "service", "timer", "socket", "mount", "target", "path", "network", "netdev", "rules", "xml", "plist", "list",
        "sources", "repo", "htaccess", "conf.d", "tf", "tfvars", "hcl", "nix", "lock", "editorconfig", "desktop")
    private val CONFIG_NAMES = setOf("dockerfile", "containerfile", "caddyfile", "crontab", "hosts", "hostname", "fstab",
        "sshd_config", "ssh_config", "config", "sudoers", "resolv.conf", "passwd", "group", "shadow", "environment",
        "authorized_keys", "known_hosts", ".bashrc", ".bash_profile", ".profile", ".zshrc", ".zprofile", ".vimrc",
        ".gitconfig", ".gitignore", ".dockerignore", ".npmrc", ".tmux.conf", ".inputrc", ".env", "procfile",
        "docker-compose.yml", "docker-compose.yaml", "compose.yml", "compose.yaml", "interfaces", "exports", "motd",
        "issue", "os-release", "timezone", "locale.gen", "nginx.conf", "httpd.conf", "my.cnf", "php.ini", "jail.local")
    private val CODE_EXT = setOf("sh", "bash", "zsh", "fish", "py", "js", "mjs", "cjs", "ts", "tsx", "jsx", "go", "rs", "rb",
        "php", "java", "kt", "kts", "c", "h", "cc", "cpp", "hpp", "cs", "swift", "lua", "pl", "pm", "sql", "r", "scala",
        "groovy", "gradle", "vue", "svelte", "css", "scss", "less", "html", "htm", "ps1", "awk", "sed", "vim", "el", "ex",
        "exs", "erl", "hs", "dart", "zig", "nim", "mk", "cmake", "proto", "graphql")
    private val CODE_NAMES = setOf("makefile", "gnumakefile", "justfile", "rakefile", "gemfile", "vagrantfile", "jenkinsfile")
    private val TEXT_EXT = setOf("txt", "md", "markdown", "rst", "adoc", "csv", "tsv", "text", "nfo", "diff", "patch", "pem.txt")
    private val TEXT_NAMES = setOf("readme", "license", "licence", "copying", "authors", "changelog", "news", "todo", "notice")
    private val LOG_EXT = setOf("log", "out", "err", "journal")
    private val BACKUP_EXT = setOf("bak", "old", "orig", "save", "swp", "swo", "tmp", "backup", "dpkg-old", "dpkg-dist",
        "dpkg-new", "dpkg-bak", "rpmnew", "rpmsave", "ucf-old", "ucf-dist", "prev")
    private val ARCHIVE_EXT = setOf("tar", "gz", "tgz", "zip", "xz", "bz2", "zst", "7z", "rar", "deb", "rpm", "apk", "jar",
        "war", "lz4", "lzma", "iso", "img", "tar.gz", "tar.bz2", "tar.xz", "tar.zst", "tar.lz4", "tar.lzma", "whl", "snap")
    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "bmp", "tif", "tiff", "heic", "avif")
    private val KEY_EXT = setOf("pem", "key", "crt", "cer", "csr", "der", "p12", "pfx", "pub", "gpg", "asc", "jks", "keystore")
    private val KEY_NAMES = setOf("id_rsa", "id_ed25519", "id_ecdsa", "id_dsa", "id_ed25519_sk", "id_ecdsa_sk")
    private val BINARY_EXT = setOf("so", "o", "a", "bin", "exe", "dll", "class", "pyc", "db", "sqlite", "sqlite3", "mdb",
        "pdf", "mp3", "mp4", "mkv", "mov", "wav", "flac", "ogg", "woff", "woff2", "ttf", "otf", "dat", "pack", "idx")

    private val TEMPLATE_EXT = setOf("example", "sample", "default", "dist", "template", "tpl", "j2", "jinja", "in", "tmpl")
    private val BACKUP_NAME = Regex(".*\\.(bak|old|orig|save|backup)([.-]?[0-9][0-9A-Za-z_.:-]*)?$", RegexOption.IGNORE_CASE)
    private val ROTATED_LOG = Regex(".*\\.log\\.[0-9]+(\\.(gz|xz|bz2|zst))?$", RegexOption.IGNORE_CASE)

    fun classify(e: RemoteEntry): FileKind {
        when (e.type) {
            EntryType.DIRECTORY -> return FileKind.FOLDER
            EntryType.SYMLINK -> when (e.linkTargetType) {
                EntryType.DIRECTORY -> return FileKind.FOLDER_LINK
                null -> return FileKind.LINK_BROKEN
                EntryType.OTHER -> return FileKind.SPECIAL
                else -> {}
            }
            EntryType.OTHER -> return FileKind.SPECIAL
            EntryType.FILE -> {}
        }
        return classifyName(e.name, e.path)
    }

    fun classifyName(name: String, path: String = ""): FileKind {
        val lower = name.lowercase()
        if (lower.endsWith("~") || BACKUP_NAME.matches(lower)) return FileKind.BACKUP
        if (ROTATED_LOG.matches(lower)) return FileKind.LOG
        if (lower in KEY_NAMES) return FileKind.KEY
        if (lower in CONFIG_NAMES) return FileKind.CONFIG
        if (lower in CODE_NAMES) return FileKind.CODE
        if (lower.startsWith(".env.") || lower.startsWith("env.")) return FileKind.CONFIG
        val ext = Listing.extension(name)
        val lastExt = lower.substringAfterLast('.', "")
        // "nginx.conf.default", "app.yml.example", "config.json.j2": the real kind is the stem's
        if (lastExt in TEMPLATE_EXT && lower.length > lastExt.length + 1) {
            val stem = name.substring(0, name.length - lastExt.length - 1)
            if (stem.contains('.') || stem.lowercase() in CONFIG_NAMES) return classifyName(stem, path)
        }
        return when {
            ext in BACKUP_EXT || lastExt in BACKUP_EXT -> FileKind.BACKUP
            ext in ARCHIVE_EXT -> FileKind.ARCHIVE
            ext in KEY_EXT -> FileKind.KEY
            ext in CONFIG_EXT -> FileKind.CONFIG
            ext in CODE_EXT -> FileKind.CODE
            ext in LOG_EXT -> FileKind.LOG
            ext in TEXT_EXT -> FileKind.TEXT
            ext in IMAGE_EXT -> FileKind.IMAGE
            ext in BINARY_EXT -> FileKind.BINARY
            lower.substringBefore('.') in TEXT_NAMES -> FileKind.TEXT
            lower.startsWith(".") && ext.isEmpty() -> FileKind.CONFIG // dotfiles: rc files
            ext.isEmpty() && FsPath.isUnderEtc(path) -> FileKind.CONFIG // /etc/hostname, /etc/sudoers.d/90-x
            ext.isEmpty() -> FileKind.TEXT // extensionless: usually text on a server (scripts, notes); viewer sniffs
            else -> FileKind.TEXT
        }
    }

    fun tone(k: FileKind): Tone = when (k) {
        FileKind.FOLDER, FileKind.FOLDER_LINK -> Tone.ACCENT
        FileKind.CONFIG, FileKind.CODE -> Tone.INFO
        FileKind.TEXT, FileKind.LOG -> Tone.NEUTRAL
        FileKind.BACKUP, FileKind.BINARY, FileKind.SPECIAL, FileKind.LINK_BROKEN -> Tone.DIM
        FileKind.ARCHIVE, FileKind.KEY -> Tone.ACCESS
        FileKind.IMAGE -> Tone.OK
    }

    /** The 0.2 viewer: regular files (or links to files) ≤ 1 MiB that aren't archives/images/binaries by name. */
    fun canView(e: RemoteEntry): Boolean {
        val fileLike = e.type == EntryType.FILE || (e.type == EntryType.SYMLINK && e.linkTargetType == EntryType.FILE)
        if (!fileLike || e.size > VIEW_LIMIT) return false
        return when (classify(e)) {
            FileKind.ARCHIVE, FileKind.IMAGE, FileKind.BINARY -> false
            FileKind.KEY -> !e.name.lowercase().let { it.endsWith(".p12") || it.endsWith(".pfx") || it.endsWith(".der") || it.endsWith(".jks") || it.endsWith(".keystore") }
            else -> true
        }
    }

    /** Binary sniff of the first bytes (NUL byte, or > 10 % control chars other than \t \n \r \f \b ESC). */
    fun looksBinary(b: ByteArray, len: Int = b.size): Boolean {
        val n = minOf(len, b.size, 8192)
        if (n == 0) return false
        // UTF-16 BOMs: text, but the viewer would show garbage; call it binary for 0.2.
        if (n >= 2 && ((b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) || (b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()))) return true
        var ctl = 0
        for (i in 0 until n) {
            val c = b[i].toInt() and 0xFF
            if (c == 0) return true
            if (c < 0x20 && c != 9 && c != 10 && c != 13 && c != 12 && c != 8 && c != 27) ctl++
            if (c == 0x7F) ctl++
        }
        return ctl * 10 > n
    }

    /** UTF-8 decode for the viewer (BOM dropped, malformed bytes -> U+FFFD), CRLF kept as-is for the line counter. */
    fun decode(b: ByteArray, len: Int = b.size): String {
        var off = 0
        if (len >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) off = 3
        return String(b, off, len - off, Charsets.UTF_8)
    }

    /** Lines for the viewer (\n, \r\n and lone \r), trailing newline doesn't add an empty last line. */
    fun lines(text: String): List<String> {
        if (text.isEmpty()) return listOf("")
        val out = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\n' || c == '\r') {
                out.add(text.substring(start, i))
                if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                start = i + 1
            }
            i++
        }
        if (start < text.length) out.add(text.substring(start))
        return out
    }
}
