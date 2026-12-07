package com.lulabs.consolu.ui.connect

import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.2 lane conn-fix, OBS-RC7-1: one prompt sheet at a time (PromptQueue) and which waiting password prompts one typed
 * password may also answer (PromptTargets). Pure JVM; the sheets themselves live in ConnectFlow.
 */
class PromptQueueTest {
    /** Stand-in for service.Prompt: done flag + the bits ConnectFlow reads. */
    class P(val name: String, val user: String = "consolupw", val host: String = "ssh.example.test", val port: Int = 22,
            val text: String? = "Password: ", var done: Boolean = false, val route: Route = Route.Direct) {
        override fun toString() = name
    }

    private fun q() = PromptQueue<P> { it.done }
    private fun tgt(p: P) = PromptTargets.target(p.user, p.host, p.port, PromptTargets.routeKey(p.route))

    @Test fun firstShowsRestWaitInArrivalOrder() {
        val q = q(); val a = P("a"); val b = P("b"); val c = P("c")
        assertTrue(q.offer(a)); assertFalse(q.offer(b)); assertFalse(q.offer(c))
        assertSame(a, q.current); assertEquals(listOf(b, c), q.waiting()); assertEquals(3, q.size)
        assertSame(b, q.advance()); assertSame(c, q.advance()); assertNull(q.advance()); assertNull(q.current)
    }

    @Test fun duplicateOffersAreIgnored() { // onResume re-sends every pending prompt
        val q = q(); val a = P("a"); val b = P("b")
        assertTrue(q.offer(a)); assertFalse(q.offer(a)); assertFalse(q.offer(b)); assertFalse(q.offer(b))
        assertEquals(listOf(b), q.waiting()); assertEquals(2, q.size)
    }

    @Test fun donePromptsAreNeverShown() {
        val q = q(); val a = P("a"); val b = P("b"); val c = P("c")
        q.offer(a); q.offer(b); q.offer(c)
        b.done = true // timed out (LoginGraceTime) while it waited
        assertSame(c, q.advance())
        assertFalse(q.offer(P("d", done = true)))
    }

    @Test fun aDoneCurrentIsReplacedByTheNextOffer() { // answered while paused: no sheet left to close
        val q = q(); val a = P("a"); q.offer(a); a.done = true
        val b = P("b"); assertTrue(q.offer(b)); assertSame(b, q.current)
    }

    @Test fun pruneAndRemove() {
        val q = q(); val a = P("a"); val b = P("b"); val c = P("c")
        q.offer(a); q.offer(b); q.offer(c)
        assertTrue(q.remove(c)); assertFalse(q.remove(a)) // remove() is for waiting prompts only
        b.done = true; q.prune(); assertEquals(emptyList<P>(), q.waiting()); assertSame(a, q.current)
    }

    @Test fun clearKeepsTheAccessSheetOnlyWhenAsked() {
        val q = q(); val a = P("a"); val b = P("b")
        q.offer(a); q.offer(b); q.clear(keepCurrent = true)
        assertSame(a, q.current); assertEquals(0, q.waiting().size)
        q.clear(); assertNull(q.current); assertEquals(0, q.size)
    }

    @Test fun shareableSameUserHostPortAndQuestion() {
        val a = P("a"); val b = P("b"); val c = P("c", text = "consolupw@ssh.example.test's password: ")
        val otherUser = P("u", user = "root"); val otherPort = P("p", port = 2222); val otherHost = P("h", host = "other.test")
        val caseHost = P("H", host = "SSH.Example.Test.")
        val got = PromptTargets.shareable(a, listOf(b, c, otherUser, otherPort, otherHost, caseHost), ::tgt) { it.text }
        assertEquals(listOf(b, c, caseHost), got)
    }

    @Test fun neverShareOneTimeCodes() {
        val otp = P("o", text = "Verification code: "); val otp2 = P("o2", text = "Verification code: ")
        assertEquals(emptyList<P>(), PromptTargets.shareable(otp, listOf(otp2), ::tgt) { it.text })
        val pw = P("a")
        for (t in listOf("OTP:", "One-time password:", "Token code:", "PIN:", "驗證碼：", "TOTP:")) {
            assertFalse(t, PromptTargets.reusable(t))
            assertEquals(t, emptyList<P>(), PromptTargets.shareable(pw, listOf(P("x", text = t)), ::tgt) { it.text })
        }
        assertTrue(PromptTargets.reusable("Password: ")); assertTrue(PromptTargets.reusable(null))
        assertTrue(PromptTargets.reusable("Spinning up password:")) // "pin" inside a word is not a PIN
    }

    @Test fun differentQuestionsAreNotShared() {
        val a = P("a"); val b = P("b", text = "Passphrase for vault: ")
        assertEquals(emptyList<P>(), PromptTargets.shareable(a, listOf(b), ::tgt) { it.text })
    }

    @Test fun currentIsNeverInItsOwnShareList() {
        val a = P("a")
        assertEquals(emptyList<P>(), PromptTargets.shareable(a, listOf(a), ::tgt) { it.text })
    }

    @Test fun targetLabel() {
        assertEquals("consolupw@ssh.example.test", PromptTargets.target("consolupw", "ssh.example.test", 22).toString())
        assertEquals("root@h.test:2222", PromptTargets.target("root", "H.TEST", 2222).toString())
    }

    /**
     * fix10-core, security-0.2 SHOULD-2-06: the route decides the server. Two Access hosts that both read
     * deploy@localhost:22 behind different Access hostnames, or a Direct host and an Access host with the same inner
     * name, never share one password; the same Access hostname (any case, trailing dot, any token) still does.
     */
    @Test fun shareOnlyOverTheSameRoute() {
        fun access(h: String, auth: AccessAuth = AccessAuth.BrowserSignIn) = Route.CloudflareAccess(h, auth)
        val a = P("a", user = "deploy", host = "localhost", route = access("ssh-a.example.test"))
        val sameAccess = P("a2", user = "deploy", host = "localhost", route = access("SSH-A.example.test.", AccessAuth.ServiceToken("tok1")))
        val otherAccess = P("b", user = "deploy", host = "localhost", route = access("ssh-b.example.test"))
        val direct = P("d", user = "deploy", host = "localhost")
        assertEquals(listOf(sameAccess), PromptTargets.shareable(a, listOf(sameAccess, otherAccess, direct), ::tgt) { it.text })
        assertEquals(emptyList<P>(), PromptTargets.shareable(direct, listOf(a, otherAccess), ::tgt) { it.text })
        val d10 = P("d10", user = "deploy", host = "10.0.0.5"); val a10 = P("a10", user = "deploy", host = "10.0.0.5", route = access("ssh.example.test"))
        assertEquals(emptyList<P>(), PromptTargets.shareable(d10, listOf(a10), ::tgt) { it.text })
        assertEquals("direct", PromptTargets.routeKey(Route.Direct))
        assertEquals("access:ssh-a.example.test", PromptTargets.routeKey(access(" SSH-A.Example.Test. ")))
        // the switch label stays user@host[:port]
        assertEquals("deploy@localhost", tgt(a).toString())
    }

    /** The two-sessions case from device-qa-rc7: both reconnect at once; one sheet, one password, both answered. */
    @Test fun rc7TwoSessionsOneSheet() {
        val q = q(); val a = P("RC7 A pw"); val b = P("RC7 A pw copy")
        assertTrue(q.offer(a)); assertFalse(q.offer(b))
        val share = PromptTargets.shareable(q.current!!, q.waiting(), ::tgt) { it.text }
        assertEquals(listOf(b), share)
        // ConnectFlow: submit current, then each shared one, remove them from the queue, advance.
        a.done = true; for (o in share) { o.done = true; q.remove(o) }
        assertNull(q.advance()) // nothing left: no second sheet
    }
}
