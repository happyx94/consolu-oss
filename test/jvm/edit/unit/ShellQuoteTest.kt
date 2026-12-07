package com.lulabs.consolu.edittest.unit

import com.lulabs.consolu.core.edit.CheckMode
import com.lulabs.consolu.core.edit.ValidatorSpec
import com.lulabs.consolu.core.edit.Validators
import com.lulabs.consolu.edittest.Metrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Real-shell proof of D-8 quoting: every case goes through each login shell found on the box exactly as sshd runs it
 * (`<shell> -c <command>`), with the command's bytes passed through a file (so the JVM's locale can't mangle 中文).
 * Shells absent on the box are reported as NUM edit.quote.shell.<name>=absent (fish/zsh/busybox are named gaps then).
 * The cases are also written to $edit.out/quote_cases.txt (base64 command \t base64 expected stdout) so tools/edit_it.sh
 * can replay them through the test bed's busybox sh and the login shell of a real SSH session.
 */
class ShellQuoteTest {
    companion object {
        val CASES: List<String> = listOf(
            "/tmp/a b", "it's", "say \"hi\"", "\$HOME", "\${HOME}", "\$(id -u)", "`id -u`", "back\\slash", "trailing\\",
            "\\'", "'", "''", "\"", "a'b\"c\\d\$e`f", "\\\\double", "中文 設定 檔.conf", "😀 emoji/路徑", "-n", "--", "-e x",
            " leading space", "trailing space ", "two  spaces", "tab\there", "semi;colon&amp|pipe>gt<lt", "(paren) [bracket] {a,b}",
            "*glob?", "~tilde", "!bang", "#hash", "caret^", "%percent%s", "x'\\''y", "fish\\'esc", "end'",
            // secfix03 (sec-0.3 NIT-1): `!` is written outside the quotes ('\!'), so csh/tcsh history expansion can't fire
            "!!", "!\$", "a!b!c", "!#:0", "!-1", "it's!", "!'!\"!", "end!", "!\\!", "中!文",
        )
        private val SHELL_NAMES = listOf("sh", "dash", "bash", "busybox", "zsh", "fish", "ksh", "mksh")

        fun which(n: String): String? = System.getenv("PATH").split(':').map { File(it, n) }.firstOrNull { it.canExecute() }?.path

        /** argv prefix for a login shell (busybox needs its applet name). */
        fun shells(): List<Pair<String, List<String>>> = SHELL_NAMES.mapNotNull { n ->
            val p = which(n) ?: run { Metrics.num("edit.quote.shell.$n", "absent"); null }
            p?.let { n to (if (n == "busybox") listOf(it, "sh") else listOf(it)) }
        }

        private val tmpDir: File by lazy { Files.createTempDirectory("edit-quote").toFile().also { it.deleteOnExit() } }

        /** Runs `<argv...> -c <command>` with the exact UTF-8 bytes of [command]. Returns (exit, stdout bytes, stderr). */
        fun runShell(argv: List<String>, command: String, cwd: File? = null): Triple<Int, ByteArray, String> {
            val f = File.createTempFile("cmd", ".txt", tmpDir)
            f.writeBytes(command.toByteArray(Charsets.UTF_8))
            try {
                // /bin/sh trampoline: "$(cat file)" hands the bytes over unchanged (no trailing newline in the file).
                val pb = ProcessBuilder(listOf("/bin/sh", "-c", "exec \"\$@\" -c \"\$(cat \"\$CMDFILE\")\"", "sh") + argv)
                pb.environment()["CMDFILE"] = f.path
                pb.environment()["HOME"] = "/nonexistent-home-for-test"
                if (cwd != null) pb.directory(cwd)
                val p = pb.start()
                p.outputStream.close()
                val out = p.inputStream.readBytes()
                val err = String(p.errorStream.readBytes(), Charsets.UTF_8)
                if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroyForcibly(); return Triple(-1, out, "timeout") }
                return Triple(p.exitValue(), out, err)
            } finally { f.delete() }
        }
    }

    private val replay = StringBuilder()
    private fun record(cmd: String, expected: String) {
        val e = Base64.getEncoder()
        replay.append(e.encodeToString(cmd.toByteArray(Charsets.UTF_8))).append('\t')
            .append(e.encodeToString(expected.toByteArray(Charsets.UTF_8))).append('\n')
    }

    @Test fun quoteAndWrapEveryShell() {
        val sh = shells()
        assumeTrue("no shells", sh.isNotEmpty())
        var checks = 0
        for (c in CASES) {
            val direct = "printf '[%s]\\n' " + Validators.quote(c)
            val wrapped = Validators.wrap(direct, false)
            val expected = "[$c]\n"
            record(direct, expected); record(wrapped, expected)
            for ((name, argv) in sh) {
                for (cmd in listOf(direct, wrapped)) {
                    val (rc, out, err) = runShell(argv, cmd)
                    assertEquals("$name rc for case #${CASES.indexOf(c)} ($err)", 0, rc)
                    assertEquals("$name output for case #${CASES.indexOf(c)}", expected, String(out, Charsets.UTF_8))
                    checks++
                }
            }
        }
        // three levels deep (sudo -n sh -c is the same shape: login shell → sh -c → script)
        val deep = Validators.wrap(Validators.wrap("printf '[%s]' " + Validators.quote("a'b\\c 中"), false), false)
        record(deep, "[a'b\\c 中]")
        for ((_, argv) in sh) { assertEquals("[a'b\\c 中]", String(runShell(argv, deep).second, Charsets.UTF_8)); checks++ }
        Metrics.num("edit.quote.shells", sh.joinToString("+") { it.first })
        Metrics.num("edit.quote.cases", CASES.size)
        Metrics.num("edit.quote.checks_passed", checks)
        val outDir = System.getProperty("edit.out")
        if (outDir != null) File(outDir, "quote_cases.txt").writeText(replay.toString())
    }

    @Test fun renderedTemplatesOnRealFiles() {
        val sh = shells().filter { it.first in setOf("sh", "dash", "bash") }
        assumeTrue(sh.isNotEmpty())
        val base = Files.createTempDirectory("edit-render").toFile()
        try {
            val dir = File(base, "it's 中文 dir \$x `y` \\z")
            assertTrue(dir.mkdirs())
            var checks = 0
            for (name in listOf("nginx.conf", "a b'c\".conf", "-dash.conf", "路徑 😀.conf", "back\\slash.conf")) {
                val f = File(dir, name)
                f.writeText("content of $name\n")
                val temp = File(dir, ".${name}.consolu-ab12cd.tmp").path
                val tpl = "cp {file} {temp} && test -s {temp} && cd {dir} && test -f {file} && rm -f {temp} && printf ok"
                val script = Validators.render(tpl, f.path, temp, dir.path)
                for ((n, argv) in sh) {
                    val (rc, out, err) = runShell(argv, Validators.wrap(script, false))
                    assertEquals("$n $name: $err", 0, rc); assertEquals("ok", String(out, Charsets.UTF_8))
                    assertTrue("$n temp left", !File(temp).exists())
                    checks++
                }
                // leading '-': relative names get ./ so `cat` never reads them as options
                if (name.startsWith("-")) {
                    val rel = Validators.render("cat {file}", name, null, ".")
                    assertEquals("cat './-dash.conf'", rel)
                    for ((n, argv) in sh) {
                        val (rc, out, _) = runShell(argv, Validators.wrap(rel, false), dir)
                        assertEquals(n, 0, rc); assertEquals("content of $name\n", String(out, Charsets.UTF_8)); checks++
                    }
                }
            }
            Metrics.num("edit.quote.render_checks_passed", checks)
        } finally { base.deleteRecursively() }
    }

    @Test fun checkScriptProbeAndExit() {
        val sh = shells().filter { it.first in setOf("sh", "dash", "bash") }
        assumeTrue(sh.isNotEmpty())
        val missing = ValidatorSpec("nope", "nope -t", CheckMode.POST_SAVE, null, "command -v consolu-no-such-tool-xyz", "consolu-no-such-tool-xyz -t", null)
        val present = ValidatorSpec("pf", "printf", CheckMode.POST_SAVE, null, "command -v printf", "printf '%s' {file}", null)
        val failing = ValidatorSpec("f", "false", CheckMode.POST_SAVE, null, "command -v sh", "sh -c 'echo bad >&2; exit 3'", null)
        for ((n, argv) in sh) {
            val (rc1, _, err1) = runShell(argv, Validators.wrap(Validators.checkScript(missing, missing.command, "/f", null, "/"), false))
            assertEquals(n, Validators.EXIT_NOT_AVAILABLE, rc1); assertTrue(err1.contains(Validators.MARK_NOT_AVAILABLE))
            val (rc2, out2, _) = runShell(argv, Validators.wrap(Validators.checkScript(present, present.command, "/x y/it's", null, "/x y"), false))
            assertEquals(0, rc2); assertEquals("/x y/it's", String(out2, Charsets.UTF_8))
            val (rc3, _, err3) = runShell(argv, Validators.wrap(Validators.checkScript(failing, failing.command, "/f", null, "/"), false))
            assertEquals(3, rc3); assertTrue(err3.contains("bad"))
            // PATH gains the sbin dirs
            val (_, out4, _) = runShell(argv, Validators.wrap(Validators.PATH_PREFIX + "printf '%s' \"\$PATH\"", false))
            assertTrue(String(out4).endsWith(":/usr/local/sbin:/usr/sbin:/sbin"))
        }
        assertEquals("sudo -n " + Validators.wrap("x 'y'", false), Validators.wrap("x 'y'", true))
    }

    // secfix03 (sec-0.3 NIT-1): the exact shape — every `!` leaves the single quotes as \!.
    @Test fun bangIsEscapedOutsideQuotes() {
        assertEquals("''\\!'x'", Validators.quote("!x"))
        assertEquals("'a'\\!''\\!'b'", Validators.quote("a!!b"))
        assertEquals("'it'\\''s'\\!''", Validators.quote("it's!"))
        for (c in CASES) assertEquals("no ! left inside quotes for #${CASES.indexOf(c)}", 0,
            Regex("'[^']*![^']*'").findAll(Validators.quote(c)).count { !it.value.startsWith("'\\!") })
        // the words a POSIX shell sees are the original string (POSIX quoting rules; this file is also in the IT build,
        // which doesn't compile FakeRemote.kt, so the tokenizer is local)
        for (c in CASES) assertEquals("POSIX words for #${CASES.indexOf(c)}", listOf(c), posixWords(Validators.quote(c)))
        Metrics.num("edit.quote.bang_cases", CASES.count { it.contains('!') })
    }

    /** POSIX words of [s]: single quotes, backslash outside quotes, blanks split (enough for quote()'s output). */
    private fun posixWords(s: String): List<String> {
        val out = ArrayList<String>(); val cur = StringBuilder(); var has = false; var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\'' -> { val j = s.indexOf('\'', i + 1); require(j > 0) { "unterminated '" }; cur.append(s, i + 1, j); has = true; i = j + 1 }
                c == '\\' -> { cur.append(s[i + 1]); has = true; i += 2 }
                c == ' ' || c == '\t' -> { if (has) { out.add(cur.toString()); cur.setLength(0); has = false }; i++ }
                else -> { cur.append(c); has = true; i++ }
            }
        }
        if (has) out.add(cur.toString())
        return out
    }
}
