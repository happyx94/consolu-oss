package com.lulabs.consolu.power

import com.lulabs.consolu.core.power.SnippetTemplate
import com.lulabs.consolu.core.power.SnippetTemplate.Span
import com.lulabs.consolu.core.power.SnippetTemplate.Var
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** POWER_CONTRACT §3 / P-6: `{{name}}`, `{{name:default}}`, `\{{`, builtins, unclosed braces literal. */
class SnippetTemplateTest {
    private val none = emptyMap<String, String>()
    private fun r(body: String, values: Map<String, String> = none, builtins: Map<String, String> = none) =
        SnippetTemplate.render(body, values, builtins)

    @Test fun plainTextIsUnchanged() {
        for (s in listOf("", "ls -la", "echo \${HOME} {x} }} {", "awk '{print \$1}'", "a\nb\r\nc", "中文 ✓ \uD83D\uDE00")) {
            assertEquals(s, r(s))
            assertTrue(SnippetTemplate.spans(s).isEmpty())
        }
    }

    @Test fun valuesDefaultsAndEmpty() {
        assertEquals("echo x", r("echo {{name}}", mapOf("name" to "x")))
        assertEquals("tail -n 50 app.log", r("tail -n {{lines:50}} {{file:app.log}}"))
        assertEquals("tail -n 10 app.log", r("tail -n {{lines:50}} {{file:app.log}}", mapOf("lines" to "10")))
        assertEquals("echo ", r("echo {{missing}}"))
        assertEquals("a=1 a=1", r("a={{a}} a={{a}}", mapOf("a" to "1")))
        // An explicitly empty value wins over the default.
        assertEquals("[]", r("[{{x:def}}]", mapOf("x" to "")))
    }

    @Test fun valuesAreInsertedRawAndNotRescanned() {
        assertEquals("echo {{y}} \$(rm) 'q\"", r("echo {{x}}", mapOf("x" to "{{y}} \$(rm) 'q\"", "y" to "NO")))
    }

    @Test fun defaultsMayHoldColonsAndSingleBraces() {
        assertEquals("curl http://example.com:8080/x", r("curl {{url:http://example.com:8080/x}}"))
        assertEquals("x}y", r("{{a:x}y}}"))
        assertEquals("", r("{{a:}}"))
        assertEquals(listOf(Var("a", "")), SnippetTemplate.variables("{{a:}}"))
    }

    @Test fun escapes() {
        assertEquals("{{name}}", r("\\{{name}}", mapOf("name" to "x")))
        assertTrue(SnippetTemplate.spans("\\{{name}}").isEmpty())
        assertTrue(SnippetTemplate.variables("\\{{name}}").isEmpty())
        assertEquals("{{ x", r("\\{{ {{v}}", mapOf("v" to "x")))
        // A backslash elsewhere is kept.
        assertEquals("C:\\dir x", r("C:\\dir {{v}}", mapOf("v" to "x")))
        assertEquals("\\{{x}}", r("\\\\{{x}}")) // first backslash literal, second escapes
    }

    @Test fun invalidTokensStayLiteral() {
        val bodies = listOf(
            "awk '{{print}' x",      // closes with a single brace
            "{{ name }}",            // spaces
            "{{.Name}}",             // Go template
            "{{1abc}}",              // starts with a digit
            "{{a b}}",
            "{{}}",
            "{{name",                // unclosed
            "{{name:default",        // unclosed default
            "{{name:line\nbreak}}",  // default runs into a newline
            "{{name:line\rbreak}}",
            "{{" + "a".repeat(33) + "}}", // name too long
            "{{",
            "{",
            "{{a}",
        )
        for (b in bodies) {
            assertEquals(b, r(b, mapOf("name" to "X", "a" to "X", "1abc" to "X")))
            assertTrue(b, SnippetTemplate.spans(b).isEmpty())
        }
        // A 32-char name is fine.
        val n32 = "a".repeat(32)
        assertEquals("ok", r("{{$n32}}", mapOf(n32 to "ok")))
    }

    @Test fun longDefaultIsLiteral() {
        val long = "x".repeat(SnippetTemplate.MAX_DEFAULT + 1)
        assertEquals("{{a:$long}}", r("{{a:$long}}"))
        val ok = "x".repeat(SnippetTemplate.MAX_DEFAULT)
        assertEquals(ok, r("{{a:$ok}}"))
    }

    @Test fun tripleBraceMatchesInside() {
        assertEquals("{1", r("{{{x}}", mapOf("x" to "1")))
        assertEquals("{1}", r("{{{x}}}", mapOf("x" to "1")))
    }

    @Test fun builtins() {
        // ux-0.4 S2 (ux04fix): callers pass the bare host name as host.address (SnippetSheets.builtins → Host.hostname).
        val b = SnippetTemplate.builtinsFor("web", "web.example.com", "alice", 2222)
        assertEquals(
            mapOf("host.name" to "web", "host.address" to "web.example.com", "host.user" to "alice", "host.port" to "2222"), b,
        )
        assertEquals("ssh -p 2222 alice@web.example.com # web", r("ssh -p {{host.port}} {{host.user}}@{{host.address}} # {{host.name}}", builtins = b))
        assertEquals("curl http://web.example.com/", r("curl http://{{host.address}}/", builtins = b))
        // Builtins are never asked for.
        assertEquals(listOf(Var("dir", "/tmp")), SnippetTemplate.variables("cd {{dir:/tmp}} && echo {{host.name}}"))
        // A builtin the caller didn't supply falls back to a value, then to its default.
        assertEquals("d", r("{{host.user:d}}"))
        assertEquals("v", r("{{host.user:d}}", mapOf("host.user" to "v")))
        assertEquals("b", r("{{host.user:d}}", mapOf("host.user" to "v"), mapOf("host.user" to "b")))
        assertEquals(setOf("host.name", "host.address", "host.user", "host.port"), SnippetTemplate.BUILTINS)
    }

    @Test fun variablesOrderAndFirstDefault() {
        assertEquals(listOf(Var("a", "1"), Var("b", "2")), SnippetTemplate.variables("{{a}} {{b:2}} {{a:1}} {{a:3}}"))
        assertEquals(listOf(Var("z", null), Var("y", "q")), SnippetTemplate.variables("{{z}}{{y:q}}{{z}}{{y:r}}"))
        assertTrue(SnippetTemplate.variables("no vars").isEmpty())
        // Names are case-sensitive.
        assertEquals(listOf(Var("A", null), Var("a", null)), SnippetTemplate.variables("{{A}}{{a}}"))
    }

    @Test fun spansForHighlighting() {
        assertEquals(listOf(Span(2, 7, "a", null, false)), SnippetTemplate.spans("x {{a}} y"))
        val s = SnippetTemplate.spans("{{host.port}}-{{p:22}}")
        assertEquals(listOf(Span(0, 13, "host.port", null, true), Span(14, 22, "p", "22", false)), s)
    }

    @Test fun names() {
        for (n in listOf("a", "_x", "a.b-c_1", "Z9", "a".repeat(32))) assertTrue(n, SnippetTemplate.isValidName(n))
        for (n in listOf("", "1a", "a b", "a:b", ".a", "-a", "a/b", "a".repeat(33), "ü")) assertFalse(n, SnippetTemplate.isValidName(n))
    }

    @Test fun lineCount() {
        assertEquals(0, SnippetTemplate.lineCount(""))
        assertEquals(1, SnippetTemplate.lineCount("ls"))
        assertEquals(1, SnippetTemplate.lineCount("ls\n"))
        assertEquals(2, SnippetTemplate.lineCount("cd /\nls"))
        assertEquals(2, SnippetTemplate.lineCount("cd /\nls\n"))
        assertEquals(3, SnippetTemplate.lineCount("a\n\nb"))
    }

    @Test fun multiLineRender() {
        val body = "cd {{dir}}\nsudo systemctl restart {{svc:nginx}}\n"
        val out = r(body, mapOf("dir" to "/etc/nginx"))
        assertEquals("cd /etc/nginx\nsudo systemctl restart nginx\n", out)
        assertEquals(2, SnippetTemplate.lineCount(out))
    }
}
