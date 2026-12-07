package com.lulabs.consolu.files10test

import com.lulabs.consolu.core.sftp.EntryType
import com.lulabs.consolu.core.sftp.RemoteEntry

/*
 * files10 (Consolu 1.0 P-3): deterministic synthetic folder listings (no randomness between runs: fixed seed). The mix
 * is what a big server folder looks like: rotated logs (access.log.1 … .gz), numbered configs (f2 / f10 / f010), dotfiles,
 * case variants, multi-dot archives, zh / NBSP names, ~8 % folders, ~3 % symlinks (some dangling).
 */
object Synth {
    private val stems = listOf("access", "error", "nginx", "app", "Backup", "README", "data", "photo", "report", "env", "config",
        "id_rsa", "notes", "dump", "site", "worker", "cron", "日誌", "設定", "v2", "file", "x")
    private val exts = listOf(".log", ".conf", ".yml", ".json", ".tar.gz", ".gz", ".bak", ".sh", ".py", ".txt", ".md", ".png",
        ".JPG", ".db", ".pem", ".conf.default", "", ".log.1", ".log.2.gz", ".swp", "~")

    class Rnd(seed: Long) {
        private var s = seed
        fun next(n: Int): Int { s = s * 6364136223846793005L + 1442695040888963407L; return ((s ushr 33) % n).toInt() }
    }

    fun name(r: Rnd, i: Int): String {
        val sb = StringBuilder()
        if (r.next(12) == 0) sb.append('.')
        sb.append(stems[r.next(stems.size)])
        when (r.next(4)) {
            0 -> sb.append(i)
            1 -> sb.append('-').append(r.next(1000))
            2 -> sb.append('_').append(String.format("%03d", r.next(120)))
            else -> {}
        }
        if (r.next(40) == 0) sb.append('\u00A0').append("copy")
        sb.append(exts[r.next(exts.size)])
        return sb.toString()
    }

    /** [n] entries in [dir], unique names, deterministic. */
    fun listing(n: Int, dir: String = "/srv/big", seed: Long = 0xF11E5L): List<RemoteEntry> {
        val r = Rnd(seed)
        val seen = HashSet<String>()
        val out = ArrayList<RemoteEntry>(n)
        var i = 0
        while (out.size < n) {
            var nm = name(r, i++)
            while (!seen.add(nm)) nm = "$nm.$i"
            val k = r.next(100)
            val mtime = 1_700_000_000L + r.next(40_000_000)
            val e = when {
                k < 8 -> RemoteEntry(nm.substringBefore('.').ifEmpty { "d$i" } + "_d$i", "$dir/${nm.substringBefore('.').ifEmpty { "d$i" }}_d$i",
                    EntryType.DIRECTORY, 4096, mtime, 0x4000 or 0x1ED, 0, 0, "root", "root")
                k < 11 -> RemoteEntry(nm, "$dir/$nm", EntryType.SYMLINK, 12, mtime, 0xA000 or 0x1FF, 1000, 1000, "demo", "demo",
                    linkTarget = "/etc/$nm", linkTargetType = when (r.next(3)) { 0 -> EntryType.DIRECTORY; 1 -> null; else -> EntryType.FILE })
                else -> RemoteEntry(nm, "$dir/$nm", EntryType.FILE, r.next(5_000_000).toLong(), mtime, 0x8000 or 0x1A4, 0, 4, "root", "adm")
            }
            out.add(e)
        }
        // de-duplicate folder names created above (paths stay unique)
        return out.distinctBy { it.path }.let { if (it.size == n) it else it + listing(n - it.size, "$dir/more", seed + 1) }
    }
}
