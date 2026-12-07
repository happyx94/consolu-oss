package com.lulabs.consolu.core.edit

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.MalformedInputException

/*
 * Consolu core/edit — bytes ⇄ editor text (D-5, D-6). Pure JVM.
 *
 * decode: ≤ [EDIT_LIMIT] bytes of strict UTF-8 (optionally with a BOM) become LF-only text + [TextMeta] that remembers
 * every line's own ending (LF / CRLF / CR / none on the last line). Anything else is refused (never a lossy edit):
 * NUL in the first 8 KiB = BINARY, malformed UTF-8 = NOT_UTF8, bigger than the limit = TOO_BIG.
 *
 * encode: the edited LF text back to bytes. Lines are matched to the opened lines with [LineDiff]'s Myers alignment:
 *   - an unchanged line keeps its own original ending byte-for-byte;
 *   - a changed line that replaces an old line (k-th removed ↔ k-th added in the same change block) keeps that old
 *     line's ending (matters only in mixed files);
 *   - any other new line takes meta.dominant;
 *   - the last line ends with a line ending exactly when the text ends with "\n" (the text carries the final-newline
 *     state; an edit that adds/removes it shows in the diff as DiffResult.finalNewlineChanged);
 *   - the BOM is kept.
 * So unchanged text ⇒ the original bytes, byte-identical (fast path: equal text returns a copy of the rebuilt bytes,
 * which equal the original by construction — property-tested).
 */
object TextCodec {
    const val EDIT_LIMIT = 1 shl 20
    /** NUL anywhere in the first BINARY_SNIFF bytes ⇒ BINARY. */
    const val BINARY_SNIFF = 8 * 1024

    private val BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    private const val NONE: Byte = 0
    private const val E_LF: Byte = 1
    private const val E_CRLF: Byte = 2
    private const val E_CR: Byte = 3

    fun decode(bytes: ByteArray, limit: Int = EDIT_LIMIT): Decoded {
        if (bytes.size > limit) return Decoded.Refused(Refusal.TOO_BIG, "The file is ${bytes.size} bytes; the editor opens files up to $limit bytes.")
        val sniff = minOf(bytes.size, BINARY_SNIFF)
        for (i in 0 until sniff) if (bytes[i].toInt() == 0) {
            return Decoded.Refused(Refusal.BINARY, "The file has a NUL byte at offset $i, so it looks binary.")
        }
        val hasBom = bytes.size >= 3 && bytes[0] == BOM[0] && bytes[1] == BOM[1] && bytes[2] == BOM[2]
        val start = if (hasBom) 3 else 0
        val raw: String = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, start, bytes.size - start)).toString()
        } catch (e: MalformedInputException) {
            return Decoded.Refused(Refusal.NOT_UTF8, "The file isn't valid UTF-8 (first bad byte near offset ${firstBadOffset(bytes, start)}).")
        } catch (e: CharacterCodingException) {
            return Decoded.Refused(Refusal.NOT_UTF8, "The file isn't valid UTF-8.")
        }
        // Split into lines; record each line's ending.
        val sb = StringBuilder(raw.length)
        val eols = ByteArrayBuilder(maxOf(16, raw.length / 32))
        var i = 0
        val n = raw.length
        var lineHasContent = false
        while (i < n) {
            val c = raw[i]
            when (c) {
                '\n' -> { sb.append('\n'); eols.add(E_LF); lineHasContent = false; i++ }
                '\r' -> {
                    sb.append('\n')
                    if (i + 1 < n && raw[i + 1] == '\n') { eols.add(E_CRLF); i += 2 } else { eols.add(E_CR); i++ }
                    lineHasContent = false
                }
                else -> { sb.append(c); lineHasContent = true; i++ }
            }
        }
        val finalNewline = n > 0 && !lineHasContent
        if (lineHasContent) eols.add(NONE)
        val e = eols.toArray()
        val meta = metaOf(if (hasBom) Encoding.UTF8_BOM else Encoding.UTF8, e)
        return Decoded.Text(sb.toString(), meta, e.size)
    }

    private fun metaOf(enc: Encoding, e: ByteArray): TextMeta {
        var lf = 0; var crlf = 0; var cr = 0
        for (b in e) when (b) { E_LF -> lf++; E_CRLF -> crlf++; E_CR -> cr++ }
        val kinds = (if (lf > 0) 1 else 0) + (if (crlf > 0) 1 else 0) + (if (cr > 0) 1 else 0)
        // Most common wins; ties: LF, then CRLF, then CR.
        val dominant = when {
            lf >= crlf && lf >= cr -> Eol.LF
            crlf >= cr -> Eol.CRLF
            else -> Eol.CR
        }
        val finalNewline = e.isNotEmpty() && e[e.size - 1] != NONE
        return TextMeta(enc, if (lf + crlf + cr == 0) Eol.LF else dominant, kinds > 1, finalNewline, e)
    }

    /** Offset (in the whole file) of the first byte the strict decoder rejects. */
    private fun firstBadOffset(bytes: ByteArray, start: Int): Int {
        val dec = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val inBuf = ByteBuffer.wrap(bytes, start, bytes.size - start)
        val out = CharBuffer.allocate(4096)
        while (true) {
            val r = dec.decode(inBuf, out, true)
            if (r.isError) return inBuf.position()
            if (r.isOverflow) { out.clear(); continue }
            return inBuf.position()
        }
    }

    /** Splits LF text into lines; returns (lines, endsWithNewline). "" → ([], false); "a\n" → (["a"], true). CR is normalised first. */
    internal fun splitLf(text: String): Pair<List<String>, Boolean> {
        val t = if (text.indexOf('\r') >= 0) normalizeEol(text) else text
        if (t.isEmpty()) return Pair(emptyList(), false)
        val out = ArrayList<String>(maxOf(16, t.length / 32))
        var s = 0
        while (true) {
            val j = t.indexOf('\n', s)
            if (j < 0) { out.add(t.substring(s)); return Pair(out, false) }
            out.add(t.substring(s, j))
            s = j + 1
            if (s == t.length) return Pair(out, true)
        }
    }

    /** CRLF and lone CR → LF (text pasted into the editor could carry them; the bridge should never send CR). */
    fun normalizeEol(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n')

    /** Unchanged lines keep their own original ending byte-for-byte; new lines take meta.dominant; BOM + final-newline kept. */
    fun encode(newText: String, opened: Decoded.Text): ByteArray {
        val meta = opened.meta
        val (oldLines, _) = splitLf(opened.text)
        val (newLines, newFinal) = splitLf(newText)
        val oldE = meta.eols
        val newE = ByteArray(newLines.size)
        val dom: Byte = when (meta.dominant) { Eol.LF -> E_LF; Eol.CRLF -> E_CRLF; Eol.CR -> E_CR }
        if (oldLines == newLines) {
            for (j in newLines.indices) newE[j] = oldE[j]
        } else {
            // Myers alignment of the content lines: SAME pairs keep the old ending, replaced lines inherit positionally.
            val ops = LineDiff.align(oldLines, newLines)
            var i = 0; var j = 0
            var k = 0
            while (k < ops.size) {
                if (ops[k] == LineDiff.OP_SAME) { newE[j] = oldE[i]; i++; j++; k++; continue }
                // One change block (any order of DEL/ADD until the next SAME): the a-th added line inherits the a-th
                // removed line's ending; added lines beyond the removed ones take the dominant ending.
                val delStart = i; val addStart = j
                var dels = 0; var adds = 0
                while (k < ops.size && ops[k] != LineDiff.OP_SAME) {
                    if (ops[k] == LineDiff.OP_DEL) dels++ else adds++
                    k++
                }
                for (a in 0 until adds) newE[addStart + a] = if (a < dels) oldE[delStart + a] else dom
                i += dels; j += adds
            }
        }
        // Endings: a line that isn't last must end with something; the last line ends iff the text ends with "\n".
        // secfix03 (sec-0.3 NIT-5): the whole text is encoded once with a REPORT encoder, so a lone UTF-16 surrogate
        // (pasted / IME input) throws instead of silently becoming '?' (String.toByteArray's replacement).
        val sb = StringBuilder(newText.length + newLines.size + 8)
        for (j in newLines.indices) {
            sb.append(newLines[j])
            val last = j == newLines.size - 1
            var e = newE[j]
            if (last && !newFinal) e = NONE
            else if (e == NONE) e = dom
            when (e) { E_LF -> sb.append('\n'); E_CRLF -> sb.append("\r\n"); E_CR -> sb.append('\r') }
        }
        val bb = try {
            Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(sb))
        } catch (e: CharacterCodingException) {
            val at = unpairedSurrogate(newText)
            throw IllegalArgumentException(if (at != null) "unpaired UTF-16 surrogate at line ${at.first}, column ${at.second}" else "text can't be encoded as UTF-8", e)
        }
        val bom = meta.encoding == Encoding.UTF8_BOM
        val out = ByteArray((if (bom) 3 else 0) + bb.remaining())
        if (bom) System.arraycopy(BOM, 0, out, 0, 3)
        bb.get(out, if (bom) 3 else 0, bb.remaining())
        return out
    }

    /**
     * Added (secfix03, NIT-5): 1-based (line, column) of the first lone UTF-16 surrogate in [text] (a char that UTF-8
     * can't encode), or null when there is none. Lines split at "\n"; the column counts UTF-16 chars.
     */
    fun unpairedSurrogate(text: String): Pair<Int, Int>? {
        var line = 1; var col = 1
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < n && Character.isLowSurrogate(text[i + 1])) { i += 2; col += 2; continue }
                return Pair(line, col)
            }
            if (Character.isLowSurrogate(c)) return Pair(line, col)
            if (c == '\n') { line++; col = 1 } else col++
            i++
        }
        return null
    }

    /** Lower-case hex sha-256. */
    fun sha256(b: ByteArray): String {
        val d = java.security.MessageDigest.getInstance("SHA-256").digest(b)
        val sb = StringBuilder(64)
        for (x in d) { val v = x.toInt() and 0xFF; sb.append(HEX[v ushr 4]); sb.append(HEX[v and 15]) }
        return sb.toString()
    }

    private val HEX = "0123456789abcdef".toCharArray()

    /** Small growable byte list. */
    private class ByteArrayBuilder(cap: Int) {
        private var a = ByteArray(cap)
        private var n = 0
        fun add(b: Byte) { if (n == a.size) a = a.copyOf(a.size * 2); a[n++] = b }
        fun toArray(): ByteArray = a.copyOf(n)
    }
}
