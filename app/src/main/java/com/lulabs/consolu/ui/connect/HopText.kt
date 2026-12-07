package com.lulabs.consolu.ui.connect

import android.content.Context
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.service.HopInfo
import com.lulabs.consolu.service.SessionInfo

/**
 * Lu Labs (Consolu) 0.4 (lane net04, POWER_CONTRACT P-5): the words for jump hosts, shared by the prompt sheets
 * (ConnectFlow), the connecting / failure cards (workspace, hosts list) and the error card (Fmt.error). Strings live in
 * conn_strings.xml (cn_hop_*, cn_err_jump_*), EN = zh-TW.
 */
object HopText {
    /** "via bastion (1/2)" while [hop] connects (SessionInfo.hop of a CONNECTING / RECONNECTING session), else null. */
    fun stage(ctx: Context, hop: HopInfo?): String? =
        hop?.let { ctx.getString(R.string.cn_hop_stage, it.label, it.index, it.count) }

    /** The stage line of [s] while it connects through a hop; null when it is on the target (or not connecting). */
    fun stage(ctx: Context, s: SessionInfo): String? = stage(ctx, s.hop)

    /** "Jump host 1 of 2 · on the way to web" — the line a hop's prompt sheet shows under its title. */
    fun prompt(ctx: Context, hop: HopInfo, target: String): String =
        ctx.getString(R.string.cn_hop_prompt, hop.index, hop.count, target)

    /** "On jump host 1 of 2 · bastion" for a failure card (SessionInfo.hop of a FAILED session), else null. */
    fun failedOn(ctx: Context, hop: HopInfo?): String? =
        hop?.let { ctx.getString(R.string.cn_hop_failed_on, it.index, it.count, it.label) }

    /**
     * The body of the jump-host error card for [netCode] (FailureCause.JUMP_INVALID and "jump_unreachable"); [hop] names
     * the jump host for the codes that are about one of them. Null for any other code (the caller's usual text).
     */
    fun errorBody(ctx: Context, netCode: String?, hop: HopInfo?, next: String? = null): String? {
        val name = hop?.label ?: ctx.getString(R.string.cn_err_jump_title)
        return when (netCode) {
            "jump_no_hops" -> ctx.getString(R.string.cn_err_jump_no_hops)
            "jump_too_many" -> ctx.getString(R.string.cn_err_jump_too_many)
            "jump_self" -> ctx.getString(R.string.cn_err_jump_self)
            "jump_duplicate" -> ctx.getString(R.string.cn_err_jump_duplicate)
            "jump_unknown_hop" -> ctx.getString(R.string.cn_err_jump_unknown_hop)
            "jump_hop_is_jump" -> ctx.getString(R.string.cn_err_jump_hop_is_jump, name)
            "jump_unsupported" -> ctx.getString(R.string.cn_err_jump_unsupported)
            "jump_prohibited" -> ctx.getString(R.string.cn_err_jump_prohibited, name)
            // ux-0.4 N15 (ux04fix): name the server the hop couldn't reach when we know it ([nextName]).
            "jump_unreachable" -> if (next != null) ctx.getString(R.string.cn_err_jump_unreachable_to, name, next)
                else ctx.getString(R.string.cn_err_jump_unreachable, name)
            else -> null
        }
    }

    /**
     * ux-0.4 N15: the server after [hop] on the way to [target] — the next saved jump host (Route.Jump.via, HopInfo.index
     * is 1-based) or the target itself after the last hop. Null when the chain no longer matches the saved host.
     */
    fun nextName(hop: HopInfo, target: Host, nameOf: (String) -> String?): String? {
        val via = (target.route as? Route.Jump)?.via ?: return null
        if (hop.count != via.size || hop.index < 1 || hop.index > via.size) return null
        return if (hop.index == via.size) target.displayName else nameOf(via[hop.index])
    }

    /** True for the netCodes [errorBody] explains. */
    fun isJumpCode(netCode: String?): Boolean = netCode != null && netCode.startsWith("jump_")
}
