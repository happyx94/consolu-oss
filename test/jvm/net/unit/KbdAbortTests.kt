package com.lulabs.consolu.nettest

import com.jcraft.jsch.JSchException
import com.lulabs.consolu.core.net.RouteStep
import com.lulabs.consolu.core.net.TransportFactory
import com.lulabs.consolu.core.ssh.AuthMethod
import com.lulabs.consolu.core.ssh.CancelSignal
import com.lulabs.consolu.core.ssh.ConnectSpec
import com.lulabs.consolu.core.ssh.HostKeyDecision
import com.lulabs.consolu.core.ssh.KbdAbort
import com.lulabs.consolu.core.ssh.KbdPrompter
import com.lulabs.consolu.core.ssh.Prompts
import com.lulabs.consolu.core.ssh.SessionLog
import com.lulabs.consolu.core.ssh.SshError
import com.lulabs.consolu.core.ssh.SshSession
import com.lulabs.consolu.core.ssh.TrackedInput
import com.lulabs.consolu.core.ssh.VerifyingHostKeys
import com.lulabs.consolu.core.ssh.kbdAbort

/*
 * Lane fix13-auth (Consolu 0.2 RC13), RC11-R02 — a cancelled / exhausted / unanswerable keyboard-interactive prompt must not
 * send JSch's empty INFO_RESPONSE (one failed login on the server per cancel). Prompts now throws KbdAbort instead of
 * returning null; SshSession.mapConnectFailure maps it before any message check. No server here: the live proof (0 server
 * failures for a cancel, exactly 1 for a wrong answer) is core_it's KbdCancelIT on the test bed.
 */
fun kbdAbortTests() {
    val pwPrompt = arrayOf("Password: ")
    val noEcho = booleanArrayOf(false)
    fun ask(p: Prompts, prompt: Array<String> = pwPrompt, echo: BooleanArray = noEcho) =
        p.promptKeyboardInteractive("u@h", "", "", prompt, echo)

    T.check("ssh.fix13 Prompts: the user's cancel throws KbdAbort (never null → no empty answer is sent)") {
        val p = Prompts(hasPassword = false, prompter = KbdPrompter { _, _, _ -> null })
        val e = expectThrows<KbdAbort> { ask(p) }
        expect(!e.noPrompter) { "a cancel is not 'no prompter'" }
        expect(p.userCancelled) { "userCancelled set" }
        expect(e is RuntimeException) { "must be a RuntimeException: JSch's Session.connect rethrows those as-is" }
        expectEq("Auth cancel (keyboard-interactive)", e.toString(), "server-visible DISCONNECT text (toString)")
    }

    T.check("ssh.fix13 Prompts: tries exhausted (NetSshConnector's 4th ask returns null) throws too") {
        var asks = 0
        val cap = 3
        val p = Prompts(hasPassword = false, prompter = KbdPrompter { _, _, ps -> if (++asks > cap) null else ps.map { "wrong-$asks" } })
        for (i in 1..cap) {
            val a = ask(p)
            expectEq(listOf("wrong-$i"), a?.toList(), "ask $i returns the typed answer")
            expect(!p.userCancelled) { "not cancelled after ask $i" }
        }
        expectThrows<KbdAbort> { ask(p) }
        expect(p.userCancelled) { "userCancelled after the cap" }
        expectEq(cap + 1, asks, "prompter asked")
    }

    T.check("ssh.fix13 Prompts: a prompter exception (prompt abandoned / UI died) throws KbdAbort, not null") {
        val p = Prompts(hasPassword = false, prompter = KbdPrompter { _, _, _ -> throw IllegalStateException("sheet gone") })
        val e = expectThrows<KbdAbort> { ask(p) }
        expect(!e.noPrompter && p.userCancelled) { "cancel semantics" }
    }

    T.check("ssh.fix13 Prompts: a (wrong) answer is returned unchanged; multi-prompt + echo pass through") {
        val seen = ArrayList<String>()
        val p = Prompts(hasPassword = false, prompter = KbdPrompter { name, instr, ps ->
            seen += "$name|$instr|" + ps.joinToString(",") { "${it.text}/${it.echo}" }
            ps.mapIndexed { i, _ -> "a$i" }
        })
        expectEq(listOf("a0"), ask(p)?.toList(), "one answer")
        val two = p.promptKeyboardInteractive("u@h", "OTP", "Enter both", arrayOf("Password: ", "Code: "), booleanArrayOf(false, true))
        expectEq(listOf("a0", "a1"), two?.toList(), "two answers")
        expectEq(listOf("||Password: /false", "OTP|Enter both|Password: /false,Code: /true"), seen.toList(), "prompts seen")
        expect(!p.userCancelled) { "answers are not a cancel" }
    }

    T.check("ssh.fix13 Prompts: no prompter → KbdAbort(noPrompter) for a real prompt; info-only round → empty answer") {
        val p = Prompts(hasPassword = true, prompter = null)
        val e = expectThrows<KbdAbort> { ask(p) }
        expect(e.noPrompter) { "noPrompter" }
        expect(!p.userCancelled) { "not the user's cancel" }
        expectEq(0, p.promptKeyboardInteractive("u@h", "", "Last login: …", arrayOf(), booleanArrayOf())?.size, "zero prompts → empty array")
        expectEq(0, p.promptKeyboardInteractive("u@h", "", "", null, null)?.size, "null prompts → empty array")
        // a prompter with zero prompts is still consulted (NetSshConnector's Attempt answers emptyList without UI)
        var called = 0
        val q = Prompts(hasPassword = false, prompter = KbdPrompter { _, _, ps -> called++; emptyList<String>().also { expectEq(0, ps.size) } })
        expectEq(0, q.promptKeyboardInteractive("u@h", "", "info", arrayOf(), booleanArrayOf())?.size, "info round")
        expectEq(1, called, "prompter called once")
    }

    // --- mapConnectFailure: KbdAbort before every message check -------------------------------------------------------------
    val spec = ConnectSpec("bed.example", 22, "consolupw", TransportFactory { _, _ -> throw AssertionFailed("no dial") },
        listOf(AuthMethod.KeyboardInteractive(KbdPrompter { _, _, _ -> null })), { HostKeyDecision.ACCEPT })
    fun map(e: Exception, ui: Prompts, cancel: CancelSignal? = null): com.lulabs.consolu.core.net.ConnectError {
        val log = SessionLog(null)
        return SshSession.mapConnectFailure(e, spec, log, VerifyingHostKeys(spec, log), ui, TrackedInput(java.io.ByteArrayInputStream(ByteArray(0))), cancel)
    }

    T.check("ssh.fix13 mapConnectFailure: the cancel's KbdAbort → SshError.Cancelled(AUTH) (→ AUTH_CANCELLED)") {
        val ui = Prompts(false, KbdPrompter { _, _, _ -> null })
        val thrown = runCatching { ask(ui) }.exceptionOrNull() as KbdAbort
        val err = map(thrown, ui)
        expect(err is SshError.Cancelled) { "got ${err.javaClass.simpleName}: ${err.message}" }
        expectEq(RouteStep.AUTH, err.step, "step")
        expectEq("cancelled", err.code, "net code (ConnectFailure.causeForNetCode → AUTH_CANCELLED)")
        // the chain walk: wrapped anywhere (JSch rethrows as-is today; a future wrapper must not turn it into Protocol)
        val wrapped = map(JSchException("Session.connect: $thrown", thrown), Prompts(false, null))
        expect(wrapped is SshError.Cancelled) { "wrapped → ${wrapped.javaClass.simpleName}" }
        expectEq(thrown, JSchException("x", RuntimeException("y", thrown)).kbdAbort(), "kbdAbort() finds it 2 deep")
    }

    T.check("ssh.fix13 mapConnectFailure: no-prompter KbdAbort → AuthFailed (nobody cancelled)") {
        val ui = Prompts(true, null)
        val thrown = runCatching { ask(ui) }.exceptionOrNull() as KbdAbort
        val err = map(thrown, ui)
        expect(err is SshError.AuthFailed) { "got ${err.javaClass.simpleName}" }
        err as SshError.AuthFailed
        expectEq("consolupw", err.user, "user")
        expectEq("auth_failed", err.code, "code")
    }

    T.check("ssh.fix13 mapConnectFailure: an explicit cancel signal still wins; old JSch messages still map as before") {
        val c = CancelSignal(); c.cancel()
        expect(map(KbdAbort(false), Prompts(false, null), c) is SshError.Cancelled) { "cancel signal" }
        val ui = Prompts(false, KbdPrompter { _, _, _ -> listOf("x") })
        val fail = map(JSchException("Auth fail for methods 'password,keyboard-interactive'"), ui)
        expect(fail is SshError.AuthFailed) { "Auth fail → ${fail.javaClass.simpleName}" }
        expectEq(listOf("password", "keyboard-interactive"), (fail as SshError.AuthFailed).serverAllows, "serverAllows parsed")
        val cancelled = Prompts(false, KbdPrompter { _, _, _ -> null })
        runCatching { ask(cancelled) }
        expect(map(JSchException("Auth cancel for methods 'password'"), cancelled) is SshError.Cancelled) { "userCancelled flag alone" }
    }
}
