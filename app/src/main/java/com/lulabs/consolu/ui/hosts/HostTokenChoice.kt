package com.lulabs.consolu.ui.hosts

import com.lulabs.consolu.core.model.CfIdentity
import com.lulabs.consolu.core.model.CfIdentityKind

/**
 * 1.1.1 fix50 (E45-1): which service token the Add / Edit host screen's "Service token" option uses. Pure rules (no
 * android.*; test/jvm/fix50 runs them against the real HostStore / CfIdentityStore / Vault).
 *
 * The choice is a saved service-token identity's id, or null = "New service token" (type a Client ID + secret).
 *  - [Fields.NEW]: no saved token chosen → both fields are typed (required on save / test).
 *  - [Fields.OWN]: the token this host already uses → today's behaviour: fields shown, each "leave empty to keep" (rotate).
 *  - [Fields.LOCKED]: another saved token (shared, or saved and unused) → the fields are hidden; the route just references
 *    that identity (no copy, no secret re-entry, nothing typed can change it from here).
 *
 * 1.1.1 fix51 (sec-vc46 SHOULD-1 / ux-vc46 SHOULD-1): the editor NEVER deletes a service token. A token a host moves off
 * (picked another one, typed a new one, Browser sign-in) stays in Vault, where it shows as "Not used by any host" and
 * goes only through Vault → Remove (confirmed) — the same as deleting a host. The token just chosen is never touched.
 */
object HostTokenChoice {
    enum class Fields { NEW, OWN, LOCKED }

    /**
     * The saved service tokens a host can pick, in the Vault tab's order (by display name, case-insensitive).
     * fix51 (sec NIT-4): a token whose Vault secret is missing ([hasSecret] false) isn't offered, except the [current]
     * choice (so the sheet's check mark stays truthful).
     */
    fun options(all: List<CfIdentity>, hasSecret: (CfIdentity) -> Boolean = { true }, current: String? = null, keep: String? = null): List<CfIdentity> =
        all.filter { it.kind == CfIdentityKind.SERVICE_TOKEN && (it.id == current || (keep != null && it.id == keep) || hasSecret(it)) }
            .sortedBy { title(it).lowercase() }

    /**
     * The chooser row shows only when there is at least one saved token to pick.
     * 1.2 host12 (rev-vc46b NIT-3): [keep] = the host's own token (originalRef): it stays offered even when its secret is
     * missing (A-3: an OWN token without a secret is kept as it is), so moving off it and back doesn't need a discard.
     */
    fun showChooser(all: List<CfIdentity>, hasSecret: (CfIdentity) -> Boolean = { true }, current: String? = null, keep: String? = null): Boolean =
        options(all, hasSecret, current, keep).isNotEmpty()

    /** 1.2 host12 (NIT-3): [list] plus the host's own token [own] when it still exists (same result as options(…, keep = own)). */
    fun withOwn(list: List<CfIdentity>, all: List<CfIdentity>, own: String?): List<CfIdentity> {
        if (own == null || list.any { it.id == own }) return list
        val o = resolve(own, all) ?: return list
        return (list + o).sortedBy { title(it).lowercase() }
    }

    /**
     * 1.2 host12 (ux-vc46 recommendation / PLAN_1.2 host12-5): the token to pick for the user when Service token is chosen.
     * Rule — ALL of: the host has no token of its own ([originalRef] null); nothing is picked yet ([choice] null); nothing is
     * typed in Client ID / secret; the Access hostname is known; and EXACTLY ONE saved service token is unused by every host
     * ([usersOf] 0), has its Vault secret, and was saved for the same Access hostname (compared in ASCII/punycode,
     * case-insensitive). Two or more candidates, or none → null (stay on New; never guess between tokens).
     */
    fun preselect(originalRef: String?, choice: String?, typed: Boolean, accessHost: String, all: List<CfIdentity>,
                  hasSecret: (CfIdentity) -> Boolean, usersOf: (String) -> Int): String? {
        if (originalRef != null || choice != null || typed) return null
        val want = hostKey(accessHost) ?: return null
        val c = all.filter { it.kind == CfIdentityKind.SERVICE_TOKEN && hasSecret(it) && usersOf(it.id) == 0 && hostKey(it.accessHostname) == want }
        return c.singleOrNull()?.id
    }

    private fun hostKey(h: String): String? {
        val t = h.trim().trimEnd('.')
        if (t.isEmpty()) return null
        // 1.2 fix52 (sec-vc47 MUST-1): a Unicode name QuickConnect refuses (IDN deviation character …) matches nothing.
        return (com.lulabs.consolu.core.model.QuickConnect.toAsciiHost(t) ?: t.takeIf { s -> s.all { it.code < 128 } })?.lowercase()
    }

    /**
     * 1.2 fix52 (sec-vc47 SHOULD-2): the auto-picked token ([autoPicked], still the [choice]) no longer fits the Access
     * hostname being edited ([draftHost]: the Access hostname field, else the address): its saved hostname
     * ([tokenAccessHost]; null = the token is gone) compares differently in ASCII/punycode, or either side is no usable
     * name. The editor then drops the pick back to New — it is never sent to the new host. A token the user picked
     * themselves (choice ≠ autoPicked) is never touched by this rule.
     */
    fun autoPickStale(autoPicked: String?, choice: String?, tokenAccessHost: String?, draftHost: String): Boolean {
        if (autoPicked == null || choice != autoPicked) return false
        val want = hostKey(draftHost) ?: return true
        val have = tokenAccessHost?.let { hostKey(it) } ?: return true
        return want != have
    }

    /**
     * 1.2 fix52 (ux-vc47 UX47-3): the host's own token ([Fields.OWN]) whose Client ID + secret are gone from Vault (one
     * Vault entry holds both): "leave empty to keep" would keep nothing, so both must be typed again.
     */
    fun secretMissing(f: Fields, resolved: CfIdentity?, hasSecret: (CfIdentity) -> Boolean): Boolean =
        f == Fields.OWN && resolved != null && !hasSecret(resolved)

    /** VaultTab.cfTitle for a service token: its label, else the Access hostname it was added for. */
    fun title(c: CfIdentity): String = c.label.ifBlank { c.accessHostname }

    /** First open: the token the host already uses (preselected) when it still exists; otherwise "New service token". */
    fun initial(originalRef: String?, all: List<CfIdentity>): String? = resolve(originalRef, all)?.id

    /** The chosen identity, or null when the choice is "New" or the identity no longer exists (removed meanwhile). */
    fun resolve(choice: String?, all: List<CfIdentity>): CfIdentity? =
        choice?.let { c -> all.firstOrNull { it.id == c && it.kind == CfIdentityKind.SERVICE_TOKEN } }

    fun fields(resolvedId: String?, originalRef: String?): Fields = when {
        resolvedId == null -> Fields.NEW
        resolvedId == originalRef -> Fields.OWN
        else -> Fields.LOCKED
    }

    /**
     * Save / Test need a typed Client ID and secret for a new token — and, 1.2 fix52 (UX47-3), for the host's own token
     * when its Vault entry is missing ([secretMissing]).
     */
    fun needsTyped(f: Fields, secretMissing: Boolean = false): Boolean = f == Fields.NEW || (f == Fields.OWN && secretMissing)

    /** Whether the typed fields go to saveServiceToken: never for a LOCKED pick (its fields are hidden and cleared). */
    fun tokenTyped(f: Fields, idTyped: Boolean, keyTyped: Boolean): Boolean = f != Fields.LOCKED && (idTyped || keyTyped)

    /**
     * 1.2 host12 (ux-vc46 NIT-5): a pick change empties the typed Client ID / secret (nothing typed carries across tokens);
     * when something WAS typed the editor says so with an Undo (values held in memory only, for the snack's life).
     */
    fun clearsTyped(old: String?, new: String?, idTyped: Boolean, keyTyped: Boolean): Boolean = old != new && (idTyped || keyTyped)

    /** 1.2 host12 (rev-vc46b NIT-4): announce the new value only for a saved token; a New pick focuses Client ID (its own speech). */
    fun announcePick(id: String?): Boolean = id != null

    /** The token ref the draft route carries: the chosen identity, else [pending] until saveServiceToken makes one. */
    fun routeRef(resolvedId: String?, pending: String): String = resolvedId ?: pending

    /**
     * fix51 (sec NIT-3 / NIT-4): a picked token that can no longer be used — it left the Vault, or (another host's token,
     * LOCKED) its Vault secret is missing. The editor then falls back to New, re-renders the section and says why.
     */
    fun vanished(choice: String?, resolved: CfIdentity?, mode: Fields, hasSecret: (CfIdentity) -> Boolean): Boolean =
        choice != null && (resolved == null || (mode == Fields.LOCKED && !hasSecret(resolved)))

    /** fix51 (ux SHOULD-2): this host had its own token, it was removed from Vault, and nothing else is picked yet. */
    fun ownTokenGone(originalRef: String?, choice: String?, all: List<CfIdentity>): Boolean =
        originalRef != null && choice == null && resolve(originalRef, all) == null

    /**
     * fix51 (sec NIT-2): the pick saved across an activity re-create (an identity id, never a secret), re-checked against
     * the Vault: kept while it still resolves (and, for another host's token, its secret is there); otherwise New (null).
     */
    fun restore(saved: String?, originalRef: String?, all: List<CfIdentity>, hasSecret: (CfIdentity) -> Boolean): String? {
        val c = resolve(saved, all) ?: return null
        return if (fields(c.id, originalRef) == Fields.LOCKED && !hasSecret(c)) null else c.id
    }
}
