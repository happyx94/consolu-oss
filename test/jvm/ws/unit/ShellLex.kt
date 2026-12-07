package com.lulabs.consolu.wstest.unit

/**
 * A small POSIX-sh lexer + command analyser for the allow-list test (lane ws-core05). It decodes quoting exactly like sh
 * ('…' literal; "…" with \$ \` \" \\ escapes; \x outside quotes = x; ' and \ handled as WsQuote.q emits them) and marks
 * every expansion, so a test can compare the token "shape" of a command built from an adversarial argument with the same
 * command built from a benign one. Anything this lexer doesn't understand is recorded in [Lexed.errors] (the test fails).
 * Decoded word text keeps expansions as  U+0001 raw U+0001  so "$t" (expansion) never equals '$t' (literal).
 */
object ShellLex {
    const val EXP = '\u0001'

    sealed class Tok {
        data class Word(val text: String, val exp: Boolean, val assign: Boolean, val glob: Boolean, val tilde: Boolean,
                        val quoted: Boolean, val subs: List<Lexed>) : Tok()
        data class Op(val op: String) : Tok()
        data class Redir(val op: String, val target: String) : Tok()
    }

    class Lexed(val toks: List<Tok>, val errors: List<String>)

    private const val OPCH = ";&|()<>\n"

    fun lex(s: String): Lexed {
        val toks = ArrayList<Tok>()
        val errors = ArrayList<String>()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == ' ' || c == '\t') { i++; continue }
            if (c == '\n') { toks.add(Tok.Op(";")); i++; continue }
            if (c == ';') { if (s.startsWith(";;", i)) errors.add("';;' at $i"); toks.add(Tok.Op(";")); i++; continue }
            if (c == '&') { if (s.startsWith("&&", i)) { toks.add(Tok.Op("&&")); i += 2 } else { toks.add(Tok.Op("&")); i++ }; continue }
            if (c == '|') { if (s.startsWith("||", i)) { toks.add(Tok.Op("||")); i += 2 } else { toks.add(Tok.Op("|")); i++ }; continue }
            if (c == '(' || c == ')') { toks.add(Tok.Op(c.toString())); i++; continue }
            if (c == '#') { errors.add("comment at $i"); while (i < s.length && s[i] != '\n') i++; continue }
            // redirect: [digits](> >> >& < <& <> >|)
            var j = i
            while (j < s.length && s[j].isDigit()) j++
            if (j < s.length && (s[j] == '<' || s[j] == '>')) {
                val fd = s.substring(i, j)
                var k = j
                val op = when {
                    s.startsWith(">>", k) -> ">>"; s.startsWith(">&", k) -> ">&"; s.startsWith(">|", k) -> ">|"
                    s.startsWith("<&", k) -> "<&"; s.startsWith("<>", k) -> "<>"; s.startsWith("<<", k) -> "<<"
                    else -> s[k].toString()
                }
                k += op.length
                while (k < s.length && (s[k] == ' ' || s[k] == '\t')) k++
                val w = readWord(s, k, errors)
                if (w == null) { errors.add("redirect without target at $i"); i = k; continue }
                toks.add(Tok.Redir(fd + op, w.first.text)); i = w.second; continue
            }
            val w = readWord(s, i, errors)
            if (w == null) { errors.add("unexpected '${s[i]}' at $i"); i++; continue }
            toks.add(w.first); i = w.second
        }
        return Lexed(toks, errors)
    }

    /** Reads one word starting at [start]; returns it and the index after it, or null when no word starts there. */
    private fun readWord(s: String, start: Int, errors: MutableList<String>): Pair<Tok.Word, Int>? {
        var i = start
        val sb = StringBuilder()
        var exp = false; var glob = false; var quoted = false
        val tilde = start < s.length && s[start] == '~'
        val subs = ArrayList<Lexed>()
        var assignPossible = true  // NAME= with NAME unquoted [A-Za-z_][A-Za-z0-9_]*
        var assign = false
        var nameLen = 0
        while (i < s.length) {
            val c = s[i]
            if (c == ' ' || c == '\t' || OPCH.indexOf(c) >= 0) break
            when (c) {
                '\'' -> {
                    val e = s.indexOf('\'', i + 1)
                    if (e < 0) { errors.add("unterminated ' at $i"); return Tok.Word(sb.toString(), exp, false, glob, tilde, true, subs) to s.length }
                    sb.append(s, i + 1, e); i = e + 1; quoted = true; assignPossible = false
                }
                '"' -> {
                    quoted = true; assignPossible = false
                    i++
                    var closed = false
                    while (i < s.length) {
                        val d = s[i]
                        if (d == '"') { closed = true; i++; break }
                        if (d == '\\' && i + 1 < s.length && "\$`\"\\\n".indexOf(s[i + 1]) >= 0) {
                            if (s[i + 1] != '\n') sb.append(s[i + 1]); i += 2; continue
                        }
                        if (d == '`') { errors.add("backtick at $i"); exp = true; i++; continue }
                        if (d == '$') { val r = dollar(s, i, errors, subs); if (r != null) { sb.append(EXP).append(s, i, r).append(EXP); exp = true; i = r; continue } }
                        sb.append(d); i++
                    }
                    if (!closed) errors.add("unterminated \" at $start")
                }
                '\\' -> {
                    assignPossible = false
                    if (i + 1 >= s.length) { errors.add("trailing backslash"); i++ }
                    else { if (s[i + 1] != '\n') sb.append(s[i + 1]); i += 2; quoted = true }
                }
                '`' -> { errors.add("backtick at $i"); exp = true; i++ }
                '$' -> {
                    val r = dollar(s, i, errors, subs)
                    if (r != null) { sb.append(EXP).append(s, i, r).append(EXP); exp = true; i = r; assignPossible = false }
                    else { sb.append('$'); i++ }
                }
                else -> {
                    if (c == '*' || c == '?' || c == '[') glob = true
                    if (assignPossible && !assign) {
                        if (c == '=' && nameLen > 0) { assign = true }
                        else if (c == '_' || c.isLetter() && c.code < 128 || (c.isDigit() && c.code < 128 && nameLen > 0)) nameLen++
                        else assignPossible = false
                    }
                    sb.append(c); i++
                }
            }
        }
        if (i == start) return null
        // `[` alone is the test command, not a glob
        if (sb.toString() == "[") glob = false
        return Tok.Word(sb.toString(), exp, assign, glob, tilde, quoted, subs) to i
    }

    /** Parses a $-expansion at [i] (s[i] == '$'); returns the end index, or null when '$' is literal. */
    private fun dollar(s: String, i: Int, errors: MutableList<String>, subs: MutableList<Lexed>): Int? {
        if (i + 1 >= s.length) return null
        val n = s[i + 1]
        return when {
            n == '(' && i + 2 < s.length && s[i + 2] == '(' -> { errors.add("arithmetic at $i"); val e = closeParen(s, i + 2, errors); e + 2 }
            n == '(' -> {
                val e = closeParen(s, i + 1, errors)
                subs.add(lex(s.substring(i + 2, e)))
                e + 1
            }
            n == '{' -> { val e = s.indexOf('}', i + 2); if (e < 0) { errors.add("unterminated \${ at $i"); s.length } else e + 1 }
            n == '_' || n.isLetter() && n.code < 128 -> { var e = i + 2; while (e < s.length && (s[e] == '_' || s[e].isLetterOrDigit() && s[e].code < 128)) e++; e }
            "?#\$!@*-0123456789".indexOf(n) >= 0 -> i + 2
            else -> null
        }
    }

    /** Index of the ')' matching the '(' at [open], skipping quotes and nested parens. */
    private fun closeParen(s: String, open: Int, errors: MutableList<String>): Int {
        var depth = 0
        var i = open
        while (i < s.length) {
            when (s[i]) {
                '(' -> depth++
                ')' -> { depth--; if (depth == 0) return i }
                '\'' -> { val e = s.indexOf('\'', i + 1); if (e < 0) { errors.add("unterminated ' in \$( at $i"); return s.length - 1 }; i = e }
                '"' -> {
                    i++
                    while (i < s.length && s[i] != '"') { if (s[i] == '\\') i++; i++ }
                }
                '\\' -> i++
            }
            i++
        }
        errors.add("unterminated \$( at $open")
        return s.length - 1
    }

    // ---------------------------------------------------------------------------------------------------------------
    // analysis

    data class Call(val words: List<String>, val viaT: Boolean)

    class Analysis(val calls: List<Call>, val redirs: List<Tok.Redir>, val words: List<Tok.Word>, val ops: List<String>, val errors: List<String>)

    private val RESERVED = setOf("if", "then", "elif", "else", "fi", "do", "done", "while", "until", "for", "in", "case", "esac", "{", "}", "!")

    /** Splits [l] into simple commands (recursing into $(…)) and resolves each one's executed words (exec/env/timeout/$t). */
    fun analyse(l: Lexed): Analysis {
        val calls = ArrayList<Call>(); val redirs = ArrayList<Tok.Redir>(); val words = ArrayList<Tok.Word>()
        val ops = ArrayList<String>(); val errors = ArrayList<String>(l.errors)
        fun walk(x: Lexed) {
            errors.addAll(x.errors.filter { it !in errors })
            var cur = ArrayList<Tok.Word>()
            fun flush() { if (cur.isNotEmpty()) calls.addAll(resolve(cur, errors)); cur = ArrayList() }
            for (t in x.toks) when (t) {
                is Tok.Op -> { ops.add(t.op); flush() }
                is Tok.Redir -> redirs.add(t)
                is Tok.Word -> { words.add(t); cur.add(t); t.subs.forEach { walk(it) } }
            }
            flush()
        }
        walk(l)
        return Analysis(calls, redirs, words, ops, errors)
    }

    private fun resolve(ws: List<Tok.Word>, errors: MutableList<String>): List<Call> {
        var i = 0
        // `for NAME in WORDS` header: reported whole as one pseudo-call "for" (the test checks its exact words)
        if (ws.isNotEmpty() && !ws[0].quoted && !ws[0].exp && ws[0].text == "for") return listOf(Call(ws.map { it.text }, false))
        while (i < ws.size && !ws[i].quoted && !ws[i].exp && ws[i].text in RESERVED) i++
        while (i < ws.size && ws[i].assign) i++
        if (i >= ws.size) return emptyList()
        val out = ArrayList<Call>()
        var viaT = false
        loop@ while (i < ws.size) {
            val w = ws[i]
            if (w.exp && w.text == "${EXP}\$t$EXP" && !w.quoted) { viaT = true; out.add(Call(listOf("timeout"), true)); i++; continue }
            if (w.exp) { errors.add("command word is an expansion: ${w.text}"); return out }
            if (w.glob) errors.add("command word has a glob: ${w.text}")
            val name = w.text
            when (name) {
                "exec" -> { out.add(Call(listOf("exec"), false)); i++; continue@loop }
                "env" -> {
                    out.add(Call(listOf("env") + ws.subList(i + 1, ws.size).takeWhile { it.assign }.map { it.text }, false))
                    i++; while (i < ws.size && ws[i].assign) i++; continue@loop
                }
                "timeout" -> {
                    val start = i; i++
                    while (i < ws.size && ws[i].text.startsWith("-")) { if (ws[i].text == "-s" || ws[i].text == "-k") i++; i++ }
                    i++ // duration
                    out.add(Call(ws.subList(start, minOf(i, ws.size)).map { it.text }, false)); continue@loop
                }
            }
            out.add(Call(ws.subList(i, ws.size).map { it.text }, viaT))
            break
        }
        return out
    }
}
