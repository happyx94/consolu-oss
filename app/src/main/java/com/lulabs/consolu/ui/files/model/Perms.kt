package com.lulabs.consolu.ui.files.model

import com.lulabs.consolu.core.sftp.EntryType

/*
 * Consolu 0.2 Files (lane files-ui): POSIX permission bits <-> "rwxr-xr-x" <-> octal, incl. setuid / setgid / sticky.
 * Pure Kotlin. [perms] is always mode & 0xFFF (RemoteEntry.permissions).
 */
object Perms {
    const val SETUID = 0x800 // 04000
    const val SETGID = 0x400 // 02000
    const val STICKY = 0x200 // 01000
    const val MASK = 0xFFF

    enum class Who(val shift: Int) { USER(6), GROUP(3), OTHER(0) }
    enum class Bit(val v: Int) { READ(4), WRITE(2), EXEC(1) }

    fun has(perms: Int, who: Who, bit: Bit): Boolean = perms and (bit.v shl who.shift) != 0
    fun with(perms: Int, who: Who, bit: Bit, on: Boolean): Int {
        val m = bit.v shl who.shift
        return if (on) perms or m else perms and m.inv() and MASK
    }
    fun withSpecial(perms: Int, special: Int, on: Boolean): Int = if (on) perms or special else perms and special.inv() and MASK

    /** "rw-r--r--" (9 chars; s/S t/T for the special bits, as ls -l). */
    fun rwx(perms: Int): String {
        val sb = StringBuilder(9)
        for (who in Who.values()) {
            sb.append(if (has(perms, who, Bit.READ)) 'r' else '-')
            sb.append(if (has(perms, who, Bit.WRITE)) 'w' else '-')
            val x = has(perms, who, Bit.EXEC)
            val special = when (who) {
                Who.USER -> perms and SETUID != 0
                Who.GROUP -> perms and SETGID != 0
                Who.OTHER -> perms and STICKY != 0
            }
            val c = when {
                special && who == Who.OTHER -> if (x) 't' else 'T'
                special -> if (x) 's' else 'S'
                else -> if (x) 'x' else '-'
            }
            sb.append(c)
        }
        return sb.toString()
    }

    /** ls -l type char + rwx: "drwxr-xr-x", "lrwxrwxrwx", "-rw-r--r--". */
    fun lsMode(type: EntryType, perms: Int): String = typeChar(type) + rwx(perms)

    fun typeChar(type: EntryType): Char = when (type) {
        EntryType.DIRECTORY -> 'd'
        EntryType.SYMLINK -> 'l'
        EntryType.FILE -> '-'
        EntryType.OTHER -> '?'
    }

    /** "644", or 4 digits ("4755") when a special bit is set. */
    fun octal(perms: Int): String {
        val p = perms and MASK
        return if (p and 0xE00 != 0) String.format("%04o", p) else String.format("%03o", p)
    }

    /** Accepts 3 or 4 octal digits ("644", "0644", "2775"); anything else = null (incl. "" and "8"). */
    fun parseOctal(s: String): Int? {
        val t = s.trim()
        if (t.length !in 3..4) return null
        if (t.any { it !in '0'..'7' }) return null
        return t.toInt(8) and MASK
    }

    /** Parses "rwxr-x---" (9 chars, s/S/t/T accepted) back to bits; null when malformed. */
    fun parseRwx(s: String): Int? {
        if (s.length != 9) return null
        var p = 0
        val whos = Who.values()
        for (i in 0 until 3) {
            val who = whos[i]
            val r = s[i * 3]; val w = s[i * 3 + 1]; val x = s[i * 3 + 2]
            p = when (r) { 'r' -> p or (4 shl who.shift); '-' -> p; else -> return null }
            p = when (w) { 'w' -> p or (2 shl who.shift); '-' -> p; else -> return null }
            val specialBit = when (who) { Who.USER -> SETUID; Who.GROUP -> SETGID; Who.OTHER -> STICKY }
            val specialLower = if (who == Who.OTHER) 't' else 's'
            val specialUpper = if (who == Who.OTHER) 'T' else 'S'
            p = when (x) {
                'x' -> p or (1 shl who.shift)
                '-' -> p
                specialLower -> p or (1 shl who.shift) or specialBit
                specialUpper -> p or specialBit
                else -> return null
            }
        }
        return p
    }

    /**
     * Properties "Apply" guard: what the change does that deserves a second look. Pure, tested.
     * - [WORLD_WRITABLE]: other-write turned on (not on a sticky dir like /tmp).
     * - [LOSES_OWNER_READ]: user-read turned off (you can lock yourself out of a config).
     * - [SPECIAL_BITS]: setuid/setgid newly set on a file.
     */
    enum class Warning { WORLD_WRITABLE, LOSES_OWNER_READ, SPECIAL_BITS }

    fun warnings(before: Int, after: Int, isDir: Boolean): List<Warning> {
        val out = ArrayList<Warning>()
        val ow = Bit.WRITE.v shl Who.OTHER.shift
        if (after and ow != 0 && before and ow == 0 && !(isDir && after and STICKY != 0)) out.add(Warning.WORLD_WRITABLE)
        val ur = Bit.READ.v shl Who.USER.shift
        if (before and ur != 0 && after and ur == 0) out.add(Warning.LOSES_OWNER_READ)
        if (!isDir && (after and (SETUID or SETGID)) and (before and (SETUID or SETGID)).inv() != 0) out.add(Warning.SPECIAL_BITS)
        return out
    }
}
