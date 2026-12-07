package com.lulabs.consolu.ui.snippets

import com.lulabs.consolu.core.model.Snippet
import com.lulabs.consolu.core.power.SnippetTemplate

// Lane ui04-power (0.4 "Power", POWER_CONTRACT P-6 / §3 / §4): pure-JVM test of ui/snippets/SnippetText.kt.
// No JUnit: run by tools/ui04power_test.sh (main → "UI04POWER SnippetText: N/N passed", exit 1 on any failure).

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

private fun sn(id: String, name: String, body: String, hosts: List<String> = emptyList(), used: Long? = null, enter: Boolean = false) =
    Snippet(id = id, name = name, body = body, hostIds = hosts, sendEnter = enter, lastUsedAt = used)

fun main() {
    // normalize / lines / first line
    check("normalize_crlf_and_cr", SnippetText.normalize("a\r\nb\rc") == "a\nb\nc")
    check("strip_trailing_newlines", SnippetText.stripTrailingNewlines("ls\n\n\r\n") == "ls")
    check("lines_empty_0", SnippetText.lineCount("") == 0)
    check("lines_one_trailing_nl", SnippetText.lineCount("ls -la\n") == 1)
    check("lines_three", SnippetText.lineCount("a\nb\r\nc\n") == 3) { "got ${SnippetText.lineCount("a\nb\r\nc\n")}" }
    check("first_line_skips_blank", SnippetText.firstLine("\n   \n\tdocker ps  \nx") == " docker ps") {
        "got '${SnippetText.firstLine("\n   \n\tdocker ps  \nx")}'" }
    check("first_line_empty", SnippetText.firstLine("\n \n") == "")

    // Snippets tab filter: scope + query, by name
    val a = sn("1", "Restart nginx", "sudo systemctl restart nginx", listOf("h1"))
    val b = sn("2", "disk", "df -h")
    val c = sn("3", "Logs", "journalctl -u {{unit:nginx}} -n 50", listOf("h2"))
    val all = listOf(a, b, c)
    check("filter_all_by_name", SnippetText.filter(all, "", SnippetText.Scope.ALL, null).map { it.id } == listOf("2", "3", "1"))
    check("filter_global", SnippetText.filter(all, "", SnippetText.Scope.GLOBAL, null).map { it.id } == listOf("2"))
    check("filter_host", SnippetText.filter(all, "", SnippetText.Scope.HOST, "h1").map { it.id } == listOf("1"))
    check("filter_host_null_empty", SnippetText.filter(all, "", SnippetText.Scope.HOST, null).isEmpty())
    check("filter_query_body_ci", SnippetText.filter(all, "  NGINX ", SnippetText.Scope.ALL, null).map { it.id } == listOf("3", "1"))

    // Picker: this host's then global, keeping the store's order, never another host's
    val ordered = listOf(c, a, b) // as SnippetStore.forHost would order them
    val (own, global) = SnippetText.forPicker(ordered, "h1", "")
    check("picker_own_first", own.map { it.id } == listOf("1")) { "own=${own.map { it.id }}" }
    check("picker_global_after", global.map { it.id } == listOf("2"))
    check("picker_query", SnippetText.forPicker(ordered, "h2", "journal").first.map { it.id } == listOf("3"))

    // needsSheet / chipable
    check("sheet_for_variables", SnippetText.needsSheet(c, bracketedPaste = true))
    check("no_sheet_plain", !SnippetText.needsSheet(b, bracketedPaste = false))
    check("no_sheet_builtin_only", !SnippetText.needsSheet(sn("4", "who", "echo {{host.user}}@{{host.name}}"), false))
    check("sheet_multiline_no_bracketed", SnippetText.needsSheet(sn("5", "m", "cd /tmp\nls"), bracketedPaste = false))
    check("no_sheet_multiline_bracketed", !SnippetText.needsSheet(sn("5", "m", "cd /tmp\nls"), bracketedPaste = true))
    check("chip_plain_one_line", SnippetText.chipable(b))
    check("chip_not_variables", !SnippetText.chipable(c))
    check("chip_not_builtin", !SnippetText.chipable(sn("4", "who", "echo {{host.user}}")))
    check("chip_not_multiline", !SnippetText.chipable(sn("5", "m", "a\nb")))
    check("chip_not_escape", !SnippetText.chipable(sn("6", "e", "echo \\{{x}}")))

    // plan: Insert never has Enter; multi-line pasted; runsEachLine only without bracketed paste
    run {
        val p = SnippetText.plan("ls -la\n\n", bracketedPaste = false)
        check("plan_one_line", p.text == "ls -la" && p.lines == 1 && !p.paste && !p.runsEachLine)
        val m = SnippetText.plan("cd /srv\r\ngit pull\n", bracketedPaste = false)
        check("plan_multi_runs_each", m.text == "cd /srv\ngit pull" && m.lines == 2 && m.paste && m.runsEachLine) { "${m.text}|${m.lines}" }
        val mb = SnippetText.plan("cd /srv\ngit pull", bracketedPaste = true)
        check("plan_multi_bracketed", mb.paste && !mb.runsEachLine)
        check("plan_no_trailing_enter", !p.text.endsWith("\n") && !m.text.endsWith("\n") && !p.text.contains('\r'))
        check("plan_empty", SnippetText.plan("\n", false).text.isEmpty() && SnippetText.plan("\n", false).lines == 0)
    }

    // sec-0.4 SN-1: a chip only types — never a trailing \n / \r\n / lone \r, and the editor saves without them
    run {
        val nl = sn("c1", "restart", "sudo systemctl restart nginx\n")
        check("sn1_chip_trailing_nl_typed_without", SnippetText.chipable(nl) && SnippetText.chipText(nl.body) == "sudo systemctl restart nginx") {
            "chipable=${SnippetText.chipable(nl)} text='${SnippetText.chipText(nl.body)}'" }
        val crlf = sn("c2", "up", "uptime\r\n")
        check("sn1_chip_crlf", SnippetText.chipable(crlf) && SnippetText.chipText(crlf.body) == "uptime")
        val cr = sn("c3", "up", "uptime\r")
        check("sn1_chip_lone_cr", SnippetText.chipable(cr) && SnippetText.chipText(cr.body) == "uptime") {
            "text='${SnippetText.chipText(cr.body).replace("\r", "\\r")}'" }
        check("sn1_chip_inner_cr_not_chip", !SnippetText.chipable(sn("c4", "x", "echo a\recho b")))
        check("sn1_chip_blank_not_chip", !SnippetText.chipable(sn("c5", "x", "\r\n\n")))
        val bodies = listOf("ls\n", "ls\r\n", "ls\r", "ls\n\r\n\r", "df -h", "echo é\n")
        check("sn1_chip_text_never_cr_lf", bodies.all { b -> !SnippetText.chipText(b).contains('\n') && !SnippetText.chipText(b).contains('\r') })
        check("sn1_body_for_save", SnippetText.bodyForSave("x\r\n") == "x" && SnippetText.bodyForSave("x\r") == "x" &&
            SnippetText.bodyForSave("a\r\nb\n\n") == "a\nb" && SnippetText.bodyForSave("  ls  ") == "  ls  ")
    }

    // sec-0.4 SN-2: builtins go in as one shell word; user-typed values stay exactly as typed (P-6)
    run {
        check("sn2_quote_apostrophe", SnippetText.shellBuiltin("Lab's NAS") == "'Lab'\\''s NAS'") { "got ${SnippetText.shellBuiltin("Lab's NAS")}" }
        check("sn2_quote_semicolon", SnippetText.shellBuiltin("nas;reboot") == "'nas;reboot'")
        check("sn2_quote_subshell", SnippetText.shellBuiltin("web\$(id)") == "'web\$(id)'")
        check("sn2_quote_space_empty", SnippetText.shellBuiltin("a b") == "'a b'" && SnippetText.shellBuiltin("") == "''")
        check("sn2_safe_as_is", listOf("nas.local", "admin@10.0.0.5:22", "2222", "my-host_1", "fd00::1", "a+b/c").all { SnippetText.shellBuiltin(it) == it })
        val q = SnippetText.quoteBuiltins(SnippetTemplate.builtinsFor("Lab's NAS", "nas.local", "admin", 22))
        val r1 = SnippetTemplate.render("echo deploying to {{host.name}}", emptyMap(), q)
        check("sn2_render_name_quoted", r1 == "echo deploying to 'Lab'\\''s NAS'") { "got $r1" }
        val q2 = SnippetText.quoteBuiltins(SnippetTemplate.builtinsFor("nas;reboot", "nas.local", "admin", 22))
        val r2 = SnippetTemplate.render("echo {{host.user}}@{{host.name}} port {{host.port}}", emptyMap(), q2)
        check("sn2_render_builtin_only_one_word", r2 == "echo admin@'nas;reboot' port 22") { "got $r2" }
        val r3 = SnippetTemplate.render("ping {{target}} # {{host.name}}", mapOf("target" to "a;b \$(x)"), q2)
        check("sn2_user_value_as_typed", r3 == "ping a;b \$(x) # 'nas;reboot'") { "got $r3" }
    }

    // sec-0.4 SN-3: ask again when each line would run now but the user was told it pastes as one block
    run {
        val multi = "cd /srv\ngit pull"
        val toldAtOpen = SnippetText.plan(multi, bracketedPaste = true).runsEachLine // sheet opened with bracketed paste on
        check("sn3_reask_when_mode_turned_off", SnippetText.needsReask(SnippetText.plan(multi, false), toldAtOpen))
        check("sn3_no_reask_when_told", !SnippetText.needsReask(SnippetText.plan(multi, false), promisedRunsEachLine = true))
        check("sn3_no_reask_still_bracketed", !SnippetText.needsReask(SnippetText.plan(multi, true), toldAtOpen))
        check("sn3_no_reask_one_line", !SnippetText.needsReask(SnippetText.plan("uptime", false), false))
    }

    // sec-0.4 SN-4: what goes to the terminal has no C0 (but tab / line breaks), ESC, DEL or C1
    run {
        check("sn4_strip_esc", SnippetText.plan("echo \u001B[201~hi", false).text == "echo [201~hi")
        check("sn4_strip_ctrl_c_d", SnippetText.plan("a\u0003b\u0004c", false).text == "abc")
        check("sn4_strip_c1", SnippetText.plan("x\u009By\u0085z", false).text == "xyz")
        check("sn4_strip_del_nul", SnippetText.plan("a\u007Fb\u0000c", false).text == "abc")
        check("sn4_keep_tab_cjk", SnippetText.plan("a\tb 中文", false).text == "a\tb 中文")
        val m = SnippetText.plan("a\u001B\r\nb", true)
        check("sn4_multi_keeps_lines", m.text == "a\nb" && m.lines == 2) { "'${m.text}' ${m.lines}" }
        check("sn4_chip_text_sanitized", SnippetText.chipText("ls\u001B[2J\u0007") == "ls[2J")
        val clean = "ls -la 中文"
        check("sn4_clean_untouched", SnippetText.sanitize(clean) === clean)
    }

    // 256 KiB cap on a UTF-8 boundary
    run {
        val cap = SnippetText.OUTPUT_CAP
        check("cap_is_256k", cap == 262144)
        val small = "ok".toByteArray()
        val (s1, cut1) = SnippetText.cap(small, cap)
        check("cap_small_untouched", s1.contentEquals(small) && !cut1)
        // "é" = C3 A9: a cut at 3 inside the second é must back off to 2
        val e = "éé".toByteArray(Charsets.UTF_8)
        val (s2, cut2) = SnippetText.cap(e, 3)
        check("cap_utf8_boundary", s2.size == 2 && cut2 && String(s2, Charsets.UTF_8) == "é") { "size=${s2.size}" }
        val big = ByteArray(cap + 10) { 'a'.code.toByte() }
        val (o, er, cut3) = SnippetText.capBoth(big, "err".toByteArray())
        check("capboth_total", o.size == cap && er.isEmpty() && cut3) { "o=${o.size} e=${er.size}" }
        val (o2, e2, cut4) = SnippetText.capBoth("out".toByteArray(), "err".toByteArray())
        check("capboth_small", String(o2) == "out" && String(e2) == "err" && !cut4)
    }

    // exec output → plain text
    check("plain_strips_ansi", SnippetText.plainOutput("\u001B[1;32mOK\u001B[0m\r\n") == "OK\n") {
        "got '${SnippetText.plainOutput("\u001B[1;32mOK\u001B[0m\r\n")}'" }
    check("plain_strips_osc", SnippetText.plainOutput("\u001B]0;title\u0007x") == "x")
    check("plain_keeps_tab_cjk", SnippetText.plainOutput("a\tb 中文") == "a\tb 中文")
    check("plain_drops_c0_c1", SnippetText.plainOutput("a\u0000b\u0085c\u007Fd") == "abcd")
    check("short_command", SnippetText.shortCommand("x".repeat(50), 10) == "x".repeat(9) + "…")
    check("short_command_first_line", SnippetText.shortCommand("ls\nrm -rf /tmp/x") == "ls")
    check("body_bytes_utf8", SnippetText.bodyBytes("中") == 3)

    // sec-0.4 SN-1 (review 16:46, C08 RC21 fix): a control AFTER the trailing newline must not leave a hidden Enter.
    val sn1 = listOf("cmd\n\u0007", "cmd\n\u001B", "cmd\n\u007F", "cmd\n\u0085", "cmd\r", "cmd\n\r\u0007",
        "cmd\u0007\n", "cmd\n\u0000\n", "cmd\t\n\u009B")
    for ((i, s) in sn1.withIndex()) {
        val p = SnippetText.plan(s, bracketedPaste = false)
        check("sn1_plan_no_trailing_enter_$i", !p.text.endsWith("\n") && !p.text.endsWith("\r") && p.lines == 1 && !p.paste) {
            "in=${s.map { it.code }} out=${p.text.map { it.code }} lines=${p.lines}" }
        val c = SnippetText.chipText(s)
        check("sn1_chip_no_trailing_enter_$i", !c.endsWith("\n") && !c.endsWith("\r")) { "out=${c.map { it.code }}" }
    }
    check("sn1_chipable_after_clean", SnippetText.chipable(sn("7", "bel", "uptime\n\u0007")))
    check("sn1_lone_cr_still_line_break", SnippetText.plan("a\rb", bracketedPaste = true).lines == 2)
    SnippetText.plan("cmd\r\n\u001B[201~", bracketedPaste = true).let { p ->
        check("sn1_paste_end_marker_defused", p.text == "cmd\n[201~" && p.lines == 2 && p.paste && !p.text.endsWith("\n")) { p.text }
    }

    println("UI04POWER SnippetText: $passed/${passed + failed} passed")
    if (failed > 0) kotlin.system.exitProcess(1)
}
