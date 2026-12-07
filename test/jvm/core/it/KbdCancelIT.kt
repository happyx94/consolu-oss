package com.lulabs.consolu.service

import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.model.Route
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Lane fix13-auth (Consolu 0.2 RC13), RC11-R02 live proof on the test bed (a build host, tools/core_it.sh): what the SERVER logs.
 * Cancelling the password sheet must cost 0 failed logins (JSch used to send an empty keyboard-interactive answer → sshd
 * logged `PAM: Authentication failure` + `Failed keyboard-interactive/pam`); a wrong answer must cost exactly 1.
 *
 * Each case is one NetSshConnector.connect as consolupw, run serially with quiet gaps; afterwards the test reads
 * `docker logs --timestamps` of consolu-testbed-sshd (same host clock) and attributes lines to a case by time window +
 * the docker-proxy port of the window's single "Connection from" line. A window with more than one connection (another
 * lane on the bed at the same second) is reported as CONTAMINATED and fails the run (re-run it) — never counted.
 *
 * FIX13_EXPECT=revert (tools/fix13_revert_proof.sh: Prompts reverted to the old `return null`) asserts the OLD count for
 * the cancel case (1 failure), proving this test sees the bug; the other cases are then only printed.
 * Passwords are read by path (Testbed.password()) and never printed; log lines are filtered to auth events for consolupw.
 */
class KbdCancelIT {
    private val noCancel = CancelCheck { false }
    private val revert = System.getenv("FIX13_EXPECT") == "revert"

    private class Case(val name: String, val expectFailed: Int, val expectAccepted: Int, val expectCause: FailureCause?,
                       val expectPwCalls: Int) {
        var t0 = 0L
        var t1 = 0L
        var outcome = ""
        var pwCalls = 0
        var problems = ArrayList<String>()
    }

    private fun accessPw(): Host = Host(
        id = "it-cf-pw", name = "", hostname = Testbed.CF_HOST, port = 22, username = "consolupw", auth = HostAuth.AskEveryTime,
        route = Route.CloudflareAccess(Testbed.CF_HOST, AccessAuth.ServiceToken("it-token")),
    )

    private fun run(c: Case, host: Host, cb: ScriptedCallbacks) {
        Thread.sleep(2_500) // quiet gap: keeps each case's log window apart
        c.t0 = System.currentTimeMillis()
        try {
            val conn = NetSshConnector.connect(ConnectRequest(host, KnownHost.idFor(host), keepAliveSec = 0), cb, noCancel)
            c.outcome = "CONNECTED"
            conn.close()
        } catch (e: ConnectFailure) {
            c.outcome = e.reason.name + " (" + (e.message ?: "") + ")"
            if (c.expectCause != e.reason) c.problems += "cause ${e.reason} (wanted ${c.expectCause}): ${e.message}"
        }
        c.t1 = System.currentTimeMillis()
        if (c.expectCause == null && c.outcome != "CONNECTED") c.problems += "wanted CONNECTED, got ${c.outcome}"
        c.pwCalls = cb.events.count { it.startsWith("password") }
        if (c.pwCalls != c.expectPwCalls) c.problems += "password callbacks ${c.pwCalls} (wanted ${c.expectPwCalls}): ${cb.events}"
    }

    @Test fun fix13CancelSendsNoAnswerAndAWrongAnswerCostsExactlyOneServerFailure() {
        val pw = { Testbed.password() }
        val wrong = { i: Int -> "consolu-it-wrong-$i".toCharArray() }
        val cases = listOf(
            // name, server "Failed …" lines, "Accepted …" lines, cause (null = connects), password callbacks
            Case("cancel_direct", expectFailed = if (revert) 1 else 0, expectAccepted = 0, FailureCause.AUTH_CANCELLED, 1),
            Case("wrong_once_then_right", 1, 1, null, 2),
            Case("wrong_then_cancel", if (revert) 2 else 1, 0, FailureCause.AUTH_CANCELLED, 2),
            Case("three_wrong_exhausted", if (revert) 4 else 3, 0, FailureCause.AUTH_FAILED, 3),
            Case("saved_wrong_then_cancel", if (revert) -1 else 1, 0, FailureCause.AUTH_CANCELLED, 2),
            Case("cancel_access", if (revert) 1 else 0, 0, FailureCause.AUTH_CANCELLED, 1),
        )
        val since = Instant.ofEpochMilli(System.currentTimeMillis() - 1_000).toString()
        run(cases[0], Testbed.direct("consolupw", HostAuth.AskEveryTime), ScriptedCallbacks(passwords = listOf(null)))
        run(cases[1], Testbed.direct("consolupw", HostAuth.AskEveryTime), ScriptedCallbacks(passwords = listOf(wrong(1), pw())))
        run(cases[2], Testbed.direct("consolupw", HostAuth.AskEveryTime), ScriptedCallbacks(passwords = listOf(wrong(2), null)))
        run(cases[3], Testbed.direct("consolupw", HostAuth.AskEveryTime), ScriptedCallbacks(passwords = List(5) { wrong(10 + it) }))
        // saved (wrong) password answered by JSch itself, then the retry sheet is cancelled
        run(cases[4], Testbed.direct("consolupw", HostAuth.Password("ref")), ScriptedCallbacks(passwords = listOf(wrong(20), null)))
        run(cases[5], accessPw(), ScriptedCallbacks(passwords = listOf(null), access = { Testbed.serviceToken() }))
        Thread.sleep(3_000) // let docker collect the last lines

        if (System.getenv("CONSOLU_IT_DOCKER_LOGS") != "1") {
            // 1.0 (C20): the build brief §9 forbids any docker command on the bed host, so the server-side log count is NOT RUN by
            // default (opt-in CONSOLU_IT_DOCKER_LOGS=1); the client-side checks (cause + password callbacks per case) still gate.
            for (c in cases) println("    NUM fix13.${c.name} outcome=${c.outcome.take(90)} pw_calls=${c.pwCalls} server_log=NOT RUN (no docker on the bed host in 1.0)")
            val clientProblems = cases.flatMap { c -> c.problems.map { "${c.name}: $it" } }
            println("    NUM fix13.server_log=NOT_RUN cases=${cases.size} client_problems=${clientProblems.size}")
            if (clientProblems.isNotEmpty()) fail(clientProblems.joinToString("\n"))
            return
        }
        val lines = bedLog(since)
        println("    bed log: ${lines.size} auth lines since $since (mode=${if (revert) "revert" else "fixed"})")
        val all = ArrayList<String>()
        for (c in cases) {
            val from = c.t0 - 300
            val to = c.t1 + 1_500
            val win = lines.filter { it.first in from..to }.map { it.second }
            val ports = win.mapNotNull { CONN.find(it)?.groupValues?.get(1) }.distinct()
            val failed = win.count { l -> FAILED.containsMatchIn(l) && !l.contains("Failed none") }
            val pam = win.count { it.contains("PAM: Authentication failure for consolupw") }
            val accepted = win.count { ACCEPTED.containsMatchIn(it) }
            val disc = win.firstOrNull { it.contains("Received disconnect") }?.substringAfter(":3: ")?.substringBefore(" [preauth]") ?: "-"
            println("    NUM fix13.${c.name} window=${Instant.ofEpochMilli(c.t0)}..${Instant.ofEpochMilli(c.t1)} conns=${ports.size} " +
                "failed=$failed pam_fail=$pam accepted=$accepted pw_calls=${c.pwCalls} outcome=${c.outcome.take(90)} disconnect='${disc.take(80)}'")
            for (l in win) println("      | ${l.take(200)}")
            if (ports.size != 1) c.problems += "CONTAMINATED/EMPTY window: ${ports.size} connections (wanted 1) — re-run"
            val enforce = !revert || c.name == "cancel_direct"
            if (enforce && c.expectFailed >= 0 && failed != c.expectFailed) c.problems += "server Failed lines $failed (wanted ${c.expectFailed})"
            if (enforce && c.expectFailed >= 0 && pam != c.expectFailed) c.problems += "server PAM failures $pam (wanted ${c.expectFailed})"
            if (enforce && accepted != c.expectAccepted) c.problems += "server Accepted lines $accepted (wanted ${c.expectAccepted})"
            if (!revert && c.expectCause == FailureCause.AUTH_CANCELLED && c.name.startsWith("cancel") && disc != "Auth cancel (keyboard-interactive)")
                c.problems += "disconnect text '$disc' (wanted our KbdAbort text)"
            if (revert && c.name != "cancel_direct") c.problems.removeAll { !it.startsWith("CONTAMINATED") && !it.startsWith("cause") }
            all += c.problems.map { "${c.name}: $it" }
        }
        val sumFailed = cases.sumOf { c -> lines.filter { it.first in (c.t0 - 300)..(c.t1 + 1_500) }.count { FAILED.containsMatchIn(it.second) && !it.second.contains("Failed none") } }
        println("    NUM fix13.total_server_failures=$sumFailed cases=${cases.size} problems=${all.size}")
        if (all.isNotEmpty()) fail(all.joinToString("\n"))
    }

    /** (epoch ms, text) of the bed sshd's auth lines for consolupw / connections since [sinceIso]. Never carries a secret. */
    private fun bedLog(sinceIso: String): List<Pair<Long, String>> {
        val p = ProcessBuilder("docker", "logs", "--timestamps", "--since", sinceIso, "consolu-testbed-sshd").redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readLines()
        if (!p.waitFor(30, TimeUnit.SECONDS)) { p.destroyForcibly(); throw AssertionError("docker logs timed out") }
        return out.mapNotNull { raw ->
            val sp = raw.indexOf(' ')
            if (sp <= 0) return@mapNotNull null
            val ts = try { Instant.parse(raw.substring(0, sp)).toEpochMilli() } catch (_: Exception) { return@mapNotNull null }
            val text = raw.substring(sp + 1)
            if (KEEP.containsMatchIn(text)) ts to text else null
        }
    }

    private companion object {
        val CONN = Regex("^Connection from \\S+ port (\\d+) on ")
        val FAILED = Regex("^Failed \\S+ for (invalid user )?consolupw ")
        val ACCEPTED = Regex("^Accepted \\S+ for consolupw ")
        val KEEP = Regex("^(Connection from|Failed |Accepted |PAM|Postponed|Received disconnect|Disconnected|Connection closed|error:)")
    }
}
