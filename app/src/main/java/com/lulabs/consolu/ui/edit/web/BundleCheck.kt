package com.lulabs.consolu.ui.edit.web

import java.security.MessageDigest

/*
 * fix20-host (review-sec NIT-2): a runtime integrity flag for the sealed editor page. Pure Kotlin (no android.*), JVM-tested
 * in test/jvm/editux03/Fix20Test.kt.
 *
 * Two different hashes exist (editor-src/build.mjs): `ready.bundle` = the page's `<meta name="consolu-bundle">` = sha-256
 * (hex) of the INLINE SCRIPT; `editor/editor.html.sha256` = sha-256 of the WHOLE html file. They never equal each other,
 * so comparing ready.bundle with the .sha256 file would flag every build. The check therefore compares like with like:
 *  - page   : ready.bundle == the meta in the html this APK loaded (the page that answered is the one we sent);
 *  - script : sha-256 of the html's inline script == that meta (the script wasn't changed without its hash);
 *  - file   : sha-256 of the html bytes == the hex in editor.html.sha256 (the asset pair in the APK is consistent).
 * A mismatch is a logcat FLAG only (no content, no blocking: the page's CSP hash already refuses a changed script).
 */
object BundleCheck {
    private val META = Regex("""<meta\s+name="consolu-bundle"\s+content="([0-9a-fA-F]{64})"\s*/?>""")
    private val HEX64 = Regex("[0-9a-f]{64}")

    /** null = not compared (input missing / unparseable). */
    data class Result(val page: Boolean?, val script: Boolean?, val file: Boolean?) {
        val anyMismatch: Boolean get() = page == false || script == false || file == false
        /** Log form: booleans only, never hashes or content. */
        fun log(): String = "bundle page=${v(page)} script=${v(script)} file=${v(file)}"
        private fun v(b: Boolean?) = when (b) { null -> "n/a"; true -> "match"; false -> "MISMATCH" }
    }

    fun metaOf(html: String): String? = META.find(html)?.groupValues?.get(1)?.lowercase()

    /** The inline script body: between the LAST `<script>` and the `</script>` after it (template: one script, at the end). */
    fun inlineScript(html: String): String? {
        val open = html.lastIndexOf("<script>")
        if (open < 0) return null
        val start = open + "<script>".length
        val end = html.indexOf("</script>", start)
        return if (end < 0) null else html.substring(start, end)
    }

    /** The hex of a `sha256sum`-style line ("<hex>  editor.html"), or null. */
    fun shaFileHex(s: String?): String? = s?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.lowercase()?.takeIf { HEX64.matches(it) }

    fun sha256Hex(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /**
     * @param readyBundle the page's `ready.bundle`
     * @param htmlBytes   the asset bytes the APK loads (null = unreadable)
     * @param shaFile     the text of editor.html.sha256 (null = missing)
     */
    fun check(readyBundle: String?, htmlBytes: ByteArray?, shaFile: String?): Result {
        val html = htmlBytes?.let { String(it, Charsets.UTF_8) }
        val meta = html?.let { metaOf(it) }
        val rb = readyBundle?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val page = if (rb == null || meta == null) null else rb == meta
        val script = if (meta == null) null else inlineScript(html)?.let { sha256Hex(it.toByteArray(Charsets.UTF_8)) == meta }
        val want = shaFileHex(shaFile)
        val file = if (htmlBytes == null || want == null) null else sha256Hex(htmlBytes) == want
        return Result(page, script, file)
    }
}
