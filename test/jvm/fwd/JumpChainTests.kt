package com.lulabs.consolu.fwdtest

import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.core.net.ConnectError
import com.lulabs.consolu.core.ssh.HopTransport
import com.lulabs.consolu.core.ssh.SshError
import com.lulabs.consolu.service.ConnectFailure
import com.lulabs.consolu.service.FailureCause
import com.lulabs.consolu.service.JumpChain

/* Lu Labs (Consolu 0.4, lane net04): jump-chain planning / validation (P-5) and the per-leg error mapping. */

private fun h(id: String, route: Route = Route.Direct, hostname: String = "$id.example") =
    Host(id = id, name = id, hostname = hostname, username = "u", route = route)

private fun planErr(target: Host, all: List<Host>): ConnectFailure =
    expectThrows<ConnectFailure>("plan ${target.id}") { JumpChain.plan(target, { id -> all.firstOrNull { it.id == id } }) }

fun jumpChainTests() {
    T.check("jump.plan(order, ids, known-host ids)") {
        val bastion = h("bastion", Route.CloudflareAccess("ssh.example", com.lulabs.consolu.core.model.AccessAuth.BrowserSignIn), "bastion.internal")
        val inner = h("inner", hostname = "inner.lan")
        val target = h("db", Route.Jump(listOf("bastion", "inner")), "db.lan")
        val all = listOf(bastion, inner, target)
        val hops = JumpChain.plan(target) { id -> all.firstOrNull { it.id == id } }
        expectEq(listOf(1, 2), hops.map { it.index }, "index"); expectEq(listOf(2, 2), hops.map { it.count }, "count")
        expectEq(listOf("bastion", "inner"), hops.map { it.host.id }, "order")
        expectEq(KnownHost.idFor(bastion), hops[0].knownHostId, "hop 1 keeps its own route's known-host id")
        expectEq("inner.lan:22", hops[1].knownHostId, "later hops: hostname:port as seen through the chain")
        expectEq(emptyList<String>(), hops[0].viaIds, "hop 1 via nothing"); expectEq(listOf("bastion"), hops[1].viaIds, "hop 2 via hop 1")
        expectEq("bastion → inner", JumpChain.describe(hops), "describe")
        expect(!hops[0].toString().contains("bastion")) { "HopInfo.toString leaks a name: ${hops[0]}" }
        expectEq(emptyList<Any>(), JumpChain.plan(h("plain")) { null }, "non-jump = no hops")
    }
    T.check("jump.validation(netCodes)") {
        val a = h("a"); val b = h("b"); val c = h("c"); val d = h("d")
        val j = h("j", Route.Jump(listOf("a")))
        val all = listOf(a, b, c, d, j)
        val cases = listOf(
            h("t1", Route.Jump(emptyList())) to "jump_no_hops",
            h("t2", Route.Jump(listOf("a", "b", "c", "d"))) to "jump_too_many",
            h("t3", Route.Jump(listOf("a", "t3"))) to "jump_self",
            h("t4", Route.Jump(listOf("a", "a"))) to "jump_duplicate",
            h("t5", Route.Jump(listOf("gone"))) to "jump_unknown_hop",
            h("t6", Route.Jump(listOf("j"))) to "jump_hop_is_jump",
        )
        for ((t, code) in cases) {
            val f = planErr(t, all + t)
            expectEq(FailureCause.JUMP_INVALID, f.reason, "$code cause"); expectEq(code, f.netCode, "${t.id} netCode")
            expectEq(FailureCause.JUMP_INVALID, ConnectFailure.causeForNetCode(code, false), "$code mapped")
        }
        expectEq("j", planErr(h("t6", Route.Jump(listOf("j"))), all).hop?.host?.id, "jump_hop_is_jump names the hop")
        expectEq(3, JumpChain.plan(h("t7", Route.Jump(listOf("a", "b", "c")))) { id -> all.firstOrNull { it.id == id } }.size, "3 hops allowed")
        expectEq(FailureCause.UNREACHABLE, ConnectFailure.causeForNetCode("jump_unreachable", false), "unreachable is retryable")
        expect(FailureCause.UNREACHABLE.retryable && !FailureCause.JUMP_INVALID.retryable) { "retry flags" }
    }
    T.check("jump.legError(refusal → jump wording)") {
        val r1: ConnectError = HopTransport.legError(SshError.ChannelRefused("forwarded connection", 1))
        expect(r1 is SshError.JumpProhibited) { "reason 1 → JumpProhibited: $r1" }
        expectEq("jump_prohibited", r1.code, "code")
        val r2 = HopTransport.legError(SshError.ChannelRefused("forwarded connection", 2))
        expect(r2 is SshError.JumpUnreachable && r2.reason == 2) { "reason 2 → JumpUnreachable(2): $r2" }
        val f = HopTransport.legError(SshError.ChannelFailed("forwarded connection"))
        expect(f is SshError.JumpUnreachable && f.reason == 0) { "channel failed → JumpUnreachable(0)" }
        val nc = SshError.NotConnected()
        expect(HopTransport.legError(nc) === nc) { "the hop's own end passes through" }
    }
    T.check("jump.onHop(attribution kept once)") {
        val hop = JumpChain.plan(h("t", Route.Jump(listOf("a")))) { h("a") }.single()
        val f = ConnectFailure(FailureCause.AUTH_FAILED, "denied", null, netCode = "auth_failed").onHop(hop)
        expectEq(hop, f.hop, "hop set"); expectEq(FailureCause.AUTH_FAILED, f.reason, "cause kept"); expectEq("auth_failed", f.netCode, "netCode kept")
        expect(f.message!!.startsWith("Jump host 1/1")) { "message: ${f.message}" }
        val other = JumpChain.plan(h("t2", Route.Jump(listOf("b", "c")))) { id -> h(id) }[1]
        expect(f.onHop(other) === f) { "first attribution wins" }
    }
}
