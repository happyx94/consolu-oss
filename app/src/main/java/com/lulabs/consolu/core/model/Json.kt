package com.lulabs.consolu.core.model

/**
 * Tiny self-contained JSON codec (RFC 8259) so the model + stores run unchanged on the JVM (the remote test runners) and
 * on Android (no org.json dependency). Values: null, Boolean, Long (integral numbers that fit), Double (others),
 * String, List<Any?>, Map<String, Any?> (insertion-ordered: output is deterministic).
 *
 * Strict parser: no comments, no trailing commas, no leading zeros, no NaN/Infinity, surrogate pairs combined,
 * depth limited to [MAX_DEPTH] (a hostile file can't blow the stack), trailing garbage rejected.
 */
object Json {
    const val MAX_DEPTH = 64

    class ParseException(message: String, val offset: Int) : Exception("$message at offset $offset")

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.ws()
        val v = p.value(0)
        p.ws()
        if (p.i != text.length) throw ParseException("Trailing characters", p.i)
        return v
    }

    /** Parse and require a top-level object. */
    fun parseObject(text: String): Map<String, Any?> =
        parse(text) as? Map<String, Any?> ?: throw ParseException("Top level is not an object", 0)

    fun write(value: Any?, pretty: Boolean = false): String {
        val sb = StringBuilder()
        writeTo(sb, value, if (pretty) 0 else -1)
        return sb.toString()
    }

    private fun writeTo(sb: StringBuilder, v: Any?, indent: Int) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (v) "true" else "false")
            is Int, is Long, is Short, is Byte -> sb.append(v.toString())
            is Double -> {
                require(!v.isNaN() && !v.isInfinite()) { "JSON can't hold $v" }
                if (v == Math.floor(v) && Math.abs(v) < 1e15) sb.append(v.toLong().toString()) else sb.append(v.toString())
            }
            is Float -> writeTo(sb, v.toDouble(), indent)
            is CharSequence -> quote(sb, v.toString())
            is Map<*, *> -> {
                if (v.isEmpty()) { sb.append("{}"); return }
                sb.append('{')
                var first = true
                for ((k, value) in v) {
                    if (!first) sb.append(',')
                    first = false
                    nl(sb, if (indent >= 0) indent + 1 else -1)
                    quote(sb, k as? String ?: throw IllegalArgumentException("JSON object keys must be strings"))
                    sb.append(if (indent >= 0) ": " else ":")
                    writeTo(sb, value, if (indent >= 0) indent + 1 else -1)
                }
                nl(sb, indent)
                sb.append('}')
            }
            is Iterable<*> -> {
                val list = v.toList()
                if (list.isEmpty()) { sb.append("[]"); return }
                sb.append('[')
                list.forEachIndexed { idx, item ->
                    if (idx > 0) sb.append(',')
                    nl(sb, if (indent >= 0) indent + 1 else -1)
                    writeTo(sb, item, if (indent >= 0) indent + 1 else -1)
                }
                nl(sb, indent)
                sb.append(']')
            }
            is Array<*> -> writeTo(sb, v.toList(), indent)
            else -> throw IllegalArgumentException("Not a JSON value: ${v::class.java.name}")
        }
    }

    private fun nl(sb: StringBuilder, indent: Int) {
        if (indent < 0) return
        sb.append('\n')
        repeat(indent) { sb.append("  ") }
    }

    private fun quote(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ' || c == '\u2028' || c == '\u2029') {
                    sb.append("\\u").append(String.format("%04x", c.code))
                } else sb.append(c)
            }
        }
        sb.append('"')
    }

    private class Parser(val s: String) {
        var i = 0

        fun ws() {
            while (i < s.length) {
                val c = s[i]
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++ else break
            }
        }

        fun fail(msg: String): Nothing = throw ParseException(msg, i)

        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail("Nesting deeper than $MAX_DEPTH")
            if (i >= s.length) fail("Unexpected end of input")
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> if (c == '-' || c in '0'..'9') num() else fail("Unexpected character '${printable(c)}'")
            }
        }

        private fun printable(c: Char) = if (c < ' ') "\\u%04x".format(c.code) else c.toString()

        private fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) fail("Invalid literal")
            i += word.length
            return v
        }

        private fun obj(depth: Int): Map<String, Any?> {
            i++ // {
            val m = LinkedHashMap<String, Any?>()
            ws()
            if (i < s.length && s[i] == '}') { i++; return m }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') fail("Expected a string key")
                val k = str()
                ws()
                if (i >= s.length || s[i] != ':') fail("Expected ':'")
                i++
                ws()
                if (m.containsKey(k)) fail("Duplicate key \"$k\"")
                m[k] = value(depth + 1)
                ws()
                if (i >= s.length) fail("Unterminated object")
                when (s[i]) {
                    ',' -> i++
                    '}' -> { i++; return m }
                    else -> fail("Expected ',' or '}'")
                }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            i++ // [
            val l = ArrayList<Any?>()
            ws()
            if (i < s.length && s[i] == ']') { i++; return l }
            while (true) {
                ws()
                l.add(value(depth + 1))
                ws()
                if (i >= s.length) fail("Unterminated array")
                when (s[i]) {
                    ',' -> i++
                    ']' -> { i++; return l }
                    else -> fail("Expected ',' or ']'")
                }
            }
        }

        private fun str(): String {
            i++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) fail("Unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (i >= s.length) fail("Unterminated escape")
                        when (val e = s[i++]) {
                            '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000C'); 'n' -> sb.append('\n')
                            'r' -> sb.append('\r'); 't' -> sb.append('\t')
                            'u' -> {
                                val cp = hex4()
                                if (Character.isHighSurrogate(cp)) {
                                    if (i + 6 <= s.length && s[i] == '\\' && s[i + 1] == 'u') {
                                        i += 2
                                        val lo = hex4()
                                        if (!Character.isLowSurrogate(lo)) fail("Invalid surrogate pair")
                                        sb.append(cp).append(lo)
                                    } else fail("Lone high surrogate")
                                } else if (Character.isLowSurrogate(cp)) fail("Lone low surrogate")
                                else sb.append(cp)
                            }
                            else -> fail("Invalid escape '\\$e'")
                        }
                    }
                    c < ' ' -> { i--; fail("Control character in string") }
                    else -> sb.append(c)
                }
            }
        }

        private fun hex4(): Char {
            if (i + 4 > s.length) fail("Short \\u escape")
            var v = 0
            for (k in 0 until 4) {
                val d = Character.digit(s[i + k], 16)
                if (d < 0) fail("Bad hex digit in \\u escape")
                v = v * 16 + d
            }
            i += 4
            return v.toChar()
        }

        private fun num(): Any {
            val start = i
            if (s[i] == '-') i++
            if (i >= s.length) fail("Bad number")
            if (s[i] == '0') {
                i++
                if (i < s.length && s[i] in '0'..'9') fail("Leading zero")
            } else if (s[i] in '1'..'9') {
                while (i < s.length && s[i] in '0'..'9') i++
            } else fail("Bad number")
            var integral = true
            if (i < s.length && s[i] == '.') {
                integral = false
                i++
                if (i >= s.length || s[i] !in '0'..'9') fail("Bad fraction")
                while (i < s.length && s[i] in '0'..'9') i++
            }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                integral = false
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                if (i >= s.length || s[i] !in '0'..'9') fail("Bad exponent")
                while (i < s.length && s[i] in '0'..'9') i++
            }
            val t = s.substring(start, i)
            if (integral) t.toLongOrNull()?.let { return it }
            return t.toDouble()
        }
    }
}

/** Typed reads from a parsed JSON object, with clear errors (used by the model codecs). */
class JsonObj(val map: Map<String, Any?>, private val where: String = "") {
    class SchemaException(message: String) : Exception(message)

    private fun err(key: String, want: String): Nothing =
        throw SchemaException("${if (where.isEmpty()) "" else "$where."}$key: expected $want")

    fun has(key: String) = map.containsKey(key) && map[key] != null
    fun str(key: String): String = map[key] as? String ?: err(key, "string")
    fun strOrNull(key: String): String? = map[key]?.let { it as? String ?: err(key, "string") }
    fun str(key: String, def: String): String = strOrNull(key) ?: def
    fun long(key: String): Long = (map[key] as? Number)?.let { toLongExact(key, it) } ?: err(key, "number")
    fun longOrNull(key: String): Long? = map[key]?.let { (it as? Number)?.let { n -> toLongExact(key, n) } ?: err(key, "number") }
    fun int(key: String): Int = long(key).let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else err(key, "int") }
    fun intOrNull(key: String): Int? = longOrNull(key)?.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else err(key, "int") }
    fun int(key: String, def: Int): Int = intOrNull(key) ?: def
    fun bool(key: String, def: Boolean): Boolean = map[key]?.let { it as? Boolean ?: err(key, "boolean") } ?: def
    fun boolOrNull(key: String): Boolean? = map[key]?.let { it as? Boolean ?: err(key, "boolean") }
    fun obj(key: String): JsonObj = JsonObj(map[key] as? Map<String, Any?> ?: err(key, "object"), qualify(key))
    fun objOrNull(key: String): JsonObj? = map[key]?.let { JsonObj(it as? Map<String, Any?> ?: err(key, "object"), qualify(key)) }
    fun list(key: String): List<Any?> = map[key]?.let { it as? List<Any?> ?: err(key, "array") } ?: emptyList()
    fun objList(key: String): List<JsonObj> = list(key).mapIndexed { idx, v ->
        JsonObj(v as? Map<String, Any?> ?: err("$key[$idx]", "object"), qualify("$key[$idx]"))
    }
    fun double(key: String, def: Double): Double = map[key]?.let { (it as? Number)?.toDouble() ?: err(key, "number") } ?: def
    fun strList(key: String): List<String> = list(key).mapIndexed { idx, v -> v as? String ?: err("$key[$idx]", "string") }

    private fun qualify(key: String) = if (where.isEmpty()) key else "$where.$key"
    private fun toLongExact(key: String, n: Number): Long = when (n) {
        is Long -> n
        is Int -> n.toLong()
        is Double -> if (n == Math.floor(n) && Math.abs(n) < 9.0E15) n.toLong() else err(key, "integer")
        else -> n.toLong()
    }
}
