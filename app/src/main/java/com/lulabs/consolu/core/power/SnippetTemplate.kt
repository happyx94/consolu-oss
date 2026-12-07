package com.lulabs.consolu.core.power

/**
 * Snippet bodies with variables (0.4 lane data04, POWER_CONTRACT §3 / P-6). Pure Kotlin.
 *
 *  - `{{name}}` asks for a value; `{{name:default}}` pre-fills it. name = `[A-Za-z_][A-Za-z0-9_.-]{0,31}`.
 *  - Builtins ([BUILTINS]: host.name, host.address, host.user, host.port) are filled by the caller, never asked.
 *  - `\{{` is a literal `{{` (the backslash is dropped). An unclosed `{{`, an invalid name, or a default that runs into
 *    a line break stays literal text, so ordinary shell/awk/Go-template text survives untouched.
 *  - Values are inserted exactly as typed (no shell quoting): the variables sheet shows the live preview before Insert/Run.
 */
object SnippetTemplate {
    data class Var(val name: String, val default: String?)

    /** A recognised `{{…}}` in a body: [start] inclusive, [end] exclusive (for the editor's highlighting). */
    data class Span(val start: Int, val end: Int, val name: String, val default: String?, val builtin: Boolean)

    const val HOST_NAME = "host.name"
    const val HOST_ADDRESS = "host.address"
    const val HOST_USER = "host.user"
    const val HOST_PORT = "host.port"
    val BUILTINS: Set<String> = linkedSetOf(HOST_NAME, HOST_ADDRESS, HOST_USER, HOST_PORT)

    private const val MAX_NAME = 32
    /** A default longer than this makes the token literal (guards against a stray `{{` swallowing a long body). */
    const val MAX_DEFAULT = 1024

    fun isValidName(n: String): Boolean {
        if (n.isEmpty() || n.length > MAX_NAME) return false
        val c0 = n[0]
        if (!(c0 in 'A'..'Z' || c0 in 'a'..'z' || c0 == '_')) return false
        for (i in 1 until n.length) {
            val c = n[i]
            if (!(c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '.' || c == '-')) return false
        }
        return true
    }

    /** Variables the sheet asks for: distinct by name, in order of first use; the first default given wins. Builtins excluded. */
    fun variables(body: String): List<Var> {
        val order = LinkedHashMap<String, String?>()
        for (s in spans(body)) {
            if (s.builtin) continue
            if (!order.containsKey(s.name)) order[s.name] = s.default
            else if (order[s.name] == null && s.default != null) order[s.name] = s.default
        }
        return order.map { (k, v) -> Var(k, v) }
    }

    /** Every recognised variable token (builtins included), in body order. Escaped `\{{` is not a token. */
    fun spans(body: String): List<Span> {
        val out = ArrayList<Span>()
        scan(body) { span -> out.add(span) }
        return out
    }

    /**
     * Renders [body]: each `{{name}}` / `{{name:default}}` becomes [builtins]`[name]` for builtin names, else
     * [values]`[name]`, else the token's default, else "". `\{{` becomes `{{`. Everything else is copied unchanged.
     */
    fun render(body: String, values: Map<String, String>, builtins: Map<String, String>): String {
        val sb = StringBuilder(body.length + 16)
        scan(body, literal = { from, to -> sb.append(body, from, to) }, escape = { sb.append("{{") }) { s ->
            val v = if (s.builtin) builtins[s.name] ?: values[s.name] else values[s.name]
            sb.append(v ?: s.default ?: "")
        }
        return sb.toString()
    }

    /**
     * Builtins for a host: name (display name), address (the bare host name / IP the host connects to — ux-0.4 S2,
     * ux04fix: it was user@host[:port], which broke `curl http://{{host.address}}/`), user, port.
     */
    fun builtinsFor(name: String, address: String, user: String, port: Int): Map<String, String> =
        linkedMapOf(HOST_NAME to name, HOST_ADDRESS to address, HOST_USER to user, HOST_PORT to port.toString())

    /** Lines a rendered snippet sends (the sheet's "N lines will run" when bracketed paste is off). A trailing newline adds none. */
    fun lineCount(rendered: String): Int {
        if (rendered.isEmpty()) return 0
        var n = 1
        for (i in rendered.indices) if (rendered[i] == '\n' && i != rendered.length - 1) n++
        return n
    }

    // ---------------------------------------------------------------- scanner

    private inline fun scan(
        body: String,
        literal: (Int, Int) -> Unit = { _, _ -> },
        escape: () -> Unit = {},
        token: (Span) -> Unit,
    ) {
        var i = 0
        var litStart = 0
        val n = body.length
        while (i < n) {
            val c = body[i]
            if (c == '\\' && body.startsWith("{{", i + 1)) {
                literal(litStart, i)
                escape()
                i += 3
                litStart = i
                continue
            }
            if (c == '{' && i + 1 < n && body[i + 1] == '{') {
                val span = tokenAt(body, i)
                if (span != null) {
                    literal(litStart, i)
                    token(span)
                    i = span.end
                    litStart = i
                    continue
                }
                // Not a token: keep both braces literal and move past the first one only, so "{{{x}}" can still match at +1.
                i += 1
                continue
            }
            i++
        }
        literal(litStart, n)
    }

    /** The token starting at [at] (`{{`), or null when it isn't a valid one. */
    private fun tokenAt(body: String, at: Int): Span? {
        var j = at + 2
        val n = body.length
        val nameStart = j
        while (j < n && j - nameStart <= MAX_NAME) {
            val c = body[j]
            if (c == ':' || c == '}') break
            j++
        }
        if (j >= n) return null
        val name = body.substring(nameStart, j)
        if (!isValidName(name)) return null
        var default: String? = null
        if (body[j] == ':') {
            val dStart = j + 1
            var k = dStart
            while (k < n) {
                val c = body[k]
                if (c == '\n' || c == '\r') return null
                if (c == '}' && k + 1 < n && body[k + 1] == '}') break
                if (k - dStart >= MAX_DEFAULT) return null
                k++
            }
            if (k >= n) return null
            default = body.substring(dStart, k)
            j = k
        }
        if (!(j + 1 < n && body[j] == '}' && body[j + 1] == '}')) return null
        return Span(at, j + 2, name, default, name in BUILTINS)
    }
}
