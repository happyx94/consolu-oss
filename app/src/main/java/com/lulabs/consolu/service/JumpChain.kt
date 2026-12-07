package com.lulabs.consolu.service

import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.KnownHost
import com.lulabs.consolu.core.model.Route

/**
 * Lu Labs (Consolu) 0.4 (lane net04, POWER_CONTRACT P-5): plans a [Route.Jump] target's hop chain before any network
 * traffic. Pure Kotlin, JVM-tested (test/jvm/fwd JumpChainTests).
 *
 * Rules (the same as Host.validate's, re-checked at every attempt because hops can be edited or deleted after the target
 * was saved): 1..[Route.Jump.MAX_HOPS] hops; neither the target nor any hop twice in the chain; every hop is a saved host
 * whose own route is Direct or Cloudflare Access (no Jump hop: no recursion).
 *
 * Known-host ids (P-5): hop 1 is reached over ITS route, so its key is trusted under [KnownHost.idFor] (an Access hop:
 * "cf:<access hostname>"); hops 2..n are reached by direct-tcpip to their hostname:port, so their keys (whatever their own
 * saved route says) are trusted under [KnownHost.idForDirect]. The target's id is KnownHost.idFor(target), which for a
 * Jump target is idForDirect(hostname, port) too.
 */
object JumpChain {
    /** The hops of [target] in order, or throws [ConnectFailure] with reason [FailureCause.JUMP_INVALID]. */
    @Throws(ConnectFailure::class)
    fun plan(target: Host, lookup: ((String) -> Host?)?): List<HopInfo> {
        val route = target.route as? Route.Jump ?: return emptyList()
        val via = route.via
        if (via.isEmpty()) throw invalid("jump_no_hops", "No jump hosts are set for ${target.displayName}")
        if (via.size > Route.Jump.MAX_HOPS) {
            throw invalid("jump_too_many", "${target.displayName} goes through ${via.size} jump hosts; Consolu allows ${Route.Jump.MAX_HOPS}")
        }
        if (target.id in via) throw invalid("jump_self", "${target.displayName} is set as its own jump host")
        if (via.toSet().size != via.size) throw invalid("jump_duplicate", "The same jump host is in the chain of ${target.displayName} twice")
        val hops = ArrayList<HopInfo>(via.size)
        for ((i, id) in via.withIndex()) {
            val hop = lookup?.invoke(id)
                ?: throw invalid("jump_unknown_hop", "Jump host ${i + 1} of ${target.displayName} was deleted")
            if (hop.route is Route.Jump) {
                throw invalid("jump_hop_is_jump", "Jump host ${hop.displayName} goes through jump hosts itself", hopOf(i, via, hop))
            }
            hops += hopOf(i, via, hop)
        }
        return hops
    }

    private fun hopOf(i: Int, via: List<String>, hop: Host) = HopInfo(
        index = i + 1,
        count = via.size,
        host = hop,
        knownHostId = if (i == 0) KnownHost.idFor(hop) else KnownHost.idForDirect(hop.hostname, hop.port),
        viaIds = via.subList(0, i).toList(),
    )

    private fun invalid(code: String, message: String, hop: HopInfo? = null) =
        ConnectFailure(FailureCause.JUMP_INVALID, message, null, netCode = code, hop = hop)

    /** "bastion → inner" (names in order), for [ServerInfoKeys.JUMP_VIA]. */
    fun describe(hops: List<HopInfo>): String = hops.joinToString(" → ") { it.label }
}
