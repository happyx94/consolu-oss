// Lu Labs — Consolu 1.1.1, lane fix50 (coordinator C30): JVM tests for E45-1 (Add host can't pick a saved service token).
// Pure rules (no android.*; tools/fix50_test.sh gates that): ui/hosts/HostTokenChoice.kt, run against the REAL HostStore /
// CfIdentityStore / Vault (data/StoreBase.kt, Vault.kt, Stores.kt) with a throwaway in-test cipher and made-up test tokens.
// [editorSave] mirrors HostEditActivity.save()'s token steps line for line (the source-shape group checks the activity calls
// the same HostTokenChoice rules). Also reads the activity + string resources by path:
//   -Dfix50.src=app/src/main/java  -Dfix50.res=app/src/main/res  -Dfix50.test=test/jvm
// Groups: rules · stores · shape · strings · fixtures; fix51 (1.1.1 review follow-ups, same runner): rules51 · stores51 · shape51 · strings51
package com.lulabs.consolu.fix50

import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.CfIdentity
import com.lulabs.consolu.core.model.CfIdentityKind
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.data.CfIdentityStore
import com.lulabs.consolu.data.HostStore
import com.lulabs.consolu.data.Notifier
import com.lulabs.consolu.data.Sealed
import com.lulabs.consolu.data.ServiceTokenSave
import com.lulabs.consolu.data.SharedSecretChoice
import com.lulabs.consolu.data.Vault
import com.lulabs.consolu.data.VaultCipher
import com.lulabs.consolu.ui.hosts.HostTokenChoice
import com.lulabs.consolu.ui.hosts.HostTokenChoice.Fields
import java.io.File
import java.nio.file.Files

private var pass = 0
private var fail = 0
private val failures = ArrayList<String>()
private val groups = LinkedHashMap<String, IntArray>()
private var group = "?"

private fun check(name: String, ok: Boolean, detail: String = "") {
    val g = groups.getOrPut(group) { IntArray(2) }
    if (ok) { pass++; g[0]++ } else { fail++; g[1]++; failures.add("[$group] $name${if (detail.isNotEmpty()) " — $detail" else ""}") }
}

private fun eq(name: String, got: Any?, want: Any?) = check(name, got == want, "got <$got> want <$want>")

/** Throwaway test cipher (XOR + a marker byte): the stores only need seal/open to round-trip. Not crypto. */
private class TestCipher : VaultCipher {
    override val keyAlias = "fix50_test_key"
    override fun seal(plain: ByteArray, aad: ByteArray): Sealed = Sealed(ByteArray(12) { 7 }, ByteArray(plain.size) { (plain[it].toInt() xor 0x5a).toByte() })
    override fun open(sealed: Sealed, aad: ByteArray): ByteArray = ByteArray(sealed.ciphertext.size) { (sealed.ciphertext[it].toInt() xor 0x5a).toByte() }
    override fun destroyKey() {}
}

private class Env(dir: File) {
    val direct = Notifier { it.run() }
    var now = 2_000_000L
    val clock = { now++ }
    val vault = Vault(File(dir, "vault.json"), TestCipher(), direct, clock)
    val hosts = HostStore(File(dir, "hosts.json"), direct, clock)
    val cfs = CfIdentityStore(File(dir, "cf_identities.json"), direct, vault, clock)
}

private fun tokRef(h: Host?): String? = ((h?.route as? Route.CloudflareAccess)?.auth as? AccessAuth.ServiceToken)?.tokenRef

private const val PENDING = "pending"

/**
 * HostEditActivity.save()'s token path (validation + commit's Bg block), with the editor's state as arguments:
 * [choice] = tokenChoice (a saved identity id, or null = New), [typedId]/[typedKey] = the Client ID / secret fields.
 * Returns the saved host, or null when validation would stop the save (an inline field error).
 */
private fun editorSave(e: Env, original: Host?, draft: Host, access: String, choice: String?, typedId: String?, typedKey: String?): Host? {
    val origTokRef = tokRef(original)
    val hasSecret = { c: CfIdentity -> e.vault.contains(c.vaultRef) }
    // fix51 (dropVanishedPick, sec NIT-3/4): a pick that can't be used any more stops the save (the editor resets to New).
    val res0 = HostTokenChoice.resolve(choice, e.cfs.serviceTokens())
    if (HostTokenChoice.vanished(choice, res0, HostTokenChoice.fields(res0?.id, origTokRef), hasSecret)) return null
    val existing = HostTokenChoice.resolve(choice, e.cfs.serviceTokens())
    val mode = HostTokenChoice.fields(existing?.id, origTokRef)
    if (HostTokenChoice.needsTyped(mode) && (typedId.isNullOrBlank() || typedKey.isNullOrBlank())) return null
    var route: Route = Route.CloudflareAccess(access, AccessAuth.ServiceToken(HostTokenChoice.routeRef(existing?.id, PENDING)))
    val tokenTyped = HostTokenChoice.tokenTyped(mode, !typedId.isNullOrBlank(), !typedKey.isNullOrBlank())
    val old = existing
    if (tokenTyped) {
        val users = { c: CfIdentity -> e.hosts.usingServiceToken(c.id).filter { it.id != draft.id }.map { it.displayName } }
        val r = e.cfs.saveServiceToken(draft.displayName, access, typedId?.takeIf { it.isNotBlank() }?.toCharArray(),
            typedKey?.takeIf { it.isNotBlank() }?.toCharArray(), keep = old, otherHosts = users, choice = SharedSecretChoice.ASK)
        val c = (r as? ServiceTokenSave.Saved)?.identity ?: return null
        route = (route as Route.CloudflareAccess).copy(auth = AccessAuth.ServiceToken(c.id))
        // fix51 (SHOULD-1): no in-step delete of the host's old token.
    }
    // fix51 (SHOULD-1): no orphan cleanup after the save either — the editor never deletes a service token.
    return e.hosts.save(draft.copy(route = route))
}

private fun secretBytes(e: Env, c: CfIdentity): ByteArray = e.cfs.useSecret(c) { it.copyOf() }

// ------------------------------------------------------------------------------------------------ rules (pure)
private fun ident(id: String, label: String, host: String = "bed.example.test", kind: CfIdentityKind = CfIdentityKind.SERVICE_TOKEN) =
    CfIdentity(id = id, accessHostname = host, kind = kind, label = label, vaultRef = "v_$id")

private fun ruleCases() {
    group = "rules"
    val br = ident("b1", "", "z.example.test", CfIdentityKind.BROWSER)
    val x = ident("x", "zeta host"); val y = ident("y", "E42 bed"); val w = ident("w", "", "alpha.example.test")
    val all = listOf(br, x, y, w)
    eq("options: service tokens only, by display name", HostTokenChoice.options(all).map { it.id }, listOf("w", "y", "x"))
    check("showChooser: false with only a browser sign-in", !HostTokenChoice.showChooser(listOf(br)))
    check("showChooser: false with an empty Vault", !HostTokenChoice.showChooser(emptyList()))
    check("showChooser: true with ≥1 saved token", HostTokenChoice.showChooser(listOf(br, y)))
    eq("title = label (VaultTab.cfTitle)", HostTokenChoice.title(y), "E42 bed")
    eq("title falls back to the Access hostname", HostTokenChoice.title(w), "alpha.example.test")
    eq("initial: host's own token preselected", HostTokenChoice.initial("x", all), "x")
    eq("initial: new host → New (null)", HostTokenChoice.initial(null, all), null)
    eq("initial: own token removed meanwhile → New", HostTokenChoice.initial("gone", all), null)
    eq("resolve: a browser identity is never a token pick", HostTokenChoice.resolve("b1", all), null)
    eq("fields: no pick → NEW", HostTokenChoice.fields(null, "x"), Fields.NEW)
    eq("fields: own token → OWN (today's rotate behaviour)", HostTokenChoice.fields("x", "x"), Fields.OWN)
    eq("fields: another saved token → LOCKED", HostTokenChoice.fields("y", "x"), Fields.LOCKED)
    eq("fields: new host picks a saved token → LOCKED", HostTokenChoice.fields("y", null), Fields.LOCKED)
    check("needsTyped: only NEW", HostTokenChoice.needsTyped(Fields.NEW) && !HostTokenChoice.needsTyped(Fields.OWN) && !HostTokenChoice.needsTyped(Fields.LOCKED))
    check("tokenTyped: LOCKED never sends typed values", !HostTokenChoice.tokenTyped(Fields.LOCKED, true, true))
    check("tokenTyped: OWN with a typed secret = rotate", HostTokenChoice.tokenTyped(Fields.OWN, false, true))
    check("tokenTyped: nothing typed = nothing sent", !HostTokenChoice.tokenTyped(Fields.NEW, false, false) && !HostTokenChoice.tokenTyped(Fields.OWN, false, false))
    eq("routeRef: picked id", HostTokenChoice.routeRef("y", PENDING), "y")
    eq("routeRef: New → pending", HostTokenChoice.routeRef(null, PENDING), PENDING)

    // fix51: rules added by the review follow-ups (the fix50 orphan / dropKeptNow rules are gone: SHOULD-1).
    group = "rules51"
    val noSecret = { c: CfIdentity -> c.id != "y" } // Y's Vault secret is missing
    eq("NIT-4 options: a token without its Vault secret isn't offered", HostTokenChoice.options(all, noSecret).map { it.id }, listOf("w", "x"))
    eq("NIT-4 options: …unless it is the current choice", HostTokenChoice.options(all, noSecret, "y").map { it.id }, listOf("w", "y", "x"))
    check("NIT-4 showChooser: false when the only token has no secret", !HostTokenChoice.showChooser(listOf(br, y), noSecret))
    check("NIT-4 default hasSecret keeps fix50's behaviour", HostTokenChoice.options(all).size == 3 && HostTokenChoice.showChooser(listOf(br, y)))
    check("NIT-3 vanished: removed pick", HostTokenChoice.vanished("gone", null, Fields.NEW) { true })
    check("NIT-4 vanished: LOCKED pick whose secret is missing", HostTokenChoice.vanished("y", y, Fields.LOCKED, noSecret))
    check("NIT-4 vanished: OWN with a missing secret is not reset (fix50 / pre-fix50 rule)", !HostTokenChoice.vanished("y", y, Fields.OWN, noSecret))
    check("vanished: New is never vanished", !HostTokenChoice.vanished(null, null, Fields.NEW) { false })
    check("vanished: usable LOCKED pick", !HostTokenChoice.vanished("x", x, Fields.LOCKED) { true })
    check("SHOULD-2 ownTokenGone: own token removed + nothing picked", HostTokenChoice.ownTokenGone("gone", null, all))
    check("SHOULD-2 ownTokenGone: false once another token is picked", !HostTokenChoice.ownTokenGone("gone", "x", all))
    check("SHOULD-2 ownTokenGone: false while the own token exists", !HostTokenChoice.ownTokenGone("x", null, all) && !HostTokenChoice.ownTokenGone("x", "x", all))
    check("SHOULD-2 ownTokenGone: false for a host with no token", !HostTokenChoice.ownTokenGone(null, null, all))
    eq("NIT-2 restore: a still-usable pick comes back", HostTokenChoice.restore("x", null, all) { true }, "x")
    eq("NIT-2 restore: New stays New", HostTokenChoice.restore(null, "x", all) { true }, null)
    eq("NIT-2 restore: a removed pick → New", HostTokenChoice.restore("gone", null, all) { true }, null)
    eq("NIT-2 restore: another host's token without its secret → New", HostTokenChoice.restore("y", "x", all, noSecret), null)
    eq("NIT-2 restore: own token kept even without a secret (OWN rule)", HostTokenChoice.restore("y", "y", all, noSecret), "y")
    eq("NIT-2 restore: a browser identity id never restores", HostTokenChoice.restore("b1", null, all) { true }, null)
    group = "rules"
}

// ------------------------------------------------------------------------------------------------ stores (real data layer)
private fun host(id: String, name: String, ref: String?) = Host(id = id, name = name, hostname = "$id.example.test", username = "ops",
    route = if (ref == null) Route.Direct else Route.CloudflareAccess("bed.example.test", AccessAuth.ServiceToken(ref)))

private fun storeCases(dir: File) {
    group = "stores"
    val e = Env(dir)
    val access = "bed.example.test"
    // Throwaway made-up test values (not real tokens).
    val x = e.cfs.addServiceToken("shared X", access, "fx50-x-id.access".toCharArray(), "fx50-x-secret-0001".toCharArray())
    val y = e.cfs.addServiceToken("E42 bed", access, "fx50-y-id.access".toCharArray(), "fx50-y-secret-0002".toCharArray())
    val ySecret0 = secretBytes(e, y)
    e.hosts.save(host("A", "host A", x.id)); e.hosts.save(host("B", "host B", x.id))
    eq("setup: 2 tokens, X used by A+B, Y unused", listOf(e.cfs.serviceTokens().size, e.hosts.usingServiceToken(x.id).size, e.hosts.usingServiceToken(y.id).size), listOf(2, 2, 0))

    // S1 (the brief): switch host A from X to the shared Y while host B still uses X.
    val a0 = e.hosts.get("A")!!
    eq("S1 editing A preselects its own token X", HostTokenChoice.initial(tokRef(a0), e.cfs.serviceTokens()), x.id)
    val a1 = editorSave(e, a0, a0, access, choice = y.id, typedId = null, typedKey = null)
    check("S1 save without typed secrets succeeds", a1 != null)
    eq("S1 A's route references Y's id (no copy)", tokRef(e.hosts.get("A")), y.id)
    check("S1 X kept: host B still uses it", e.cfs.get(x.id) != null && e.vault.contains(x.vaultRef))
    check("S1 Y (the chosen token) not deleted", e.cfs.get(y.id) != null && e.vault.contains(y.vaultRef))
    eq("S1 still exactly 2 tokens (no duplicate identity)", e.cfs.serviceTokens().size, 2)
    check("S1 Y's saved secret unchanged", secretBytes(e, e.cfs.get(y.id)!!).contentEquals(ySecret0))
    eq("S1 B still on X", tokRef(e.hosts.get("B")), x.id)

    // S1b: a LOCKED pick ignores anything left in the (hidden) fields — the shared token is never rotated from here.
    val b0 = e.hosts.get("B")!!
    val b1 = editorSave(e, b0, b0, access, choice = y.id, typedId = null, typedKey = "fx50-other-secret-9")  // gitleaks:allow (synthetic test value / parser string)
    check("S1b B → Y with a stray typed secret: saved", b1 != null)
    check("S1b Y's secret still unchanged", secretBytes(e, e.cfs.get(y.id)!!).contentEquals(ySecret0))
    // B moved off X and no host uses X now. fix51 (SHOULD-1): X is KEPT in Vault, shown as unused; never Y either.
    check("S2 X kept after B's save (unused, still in Vault with its secret)", e.cfs.get(x.id) != null && e.vault.contains(x.vaultRef) &&
        e.hosts.usingServiceToken(x.id).isEmpty())
    check("S2 X's secret is intact (Vault row can still be re-used)", runCatching { secretBytes(e, e.cfs.get(x.id)!!).isNotEmpty() }.getOrDefault(false))
    check("S2 Y kept (A + B use it)", e.cfs.get(y.id) != null && e.hosts.usingServiceToken(y.id).map { it.id }.sorted() == listOf("A", "B"))

    // S3: a NEW host picks Y: validates with nothing typed, references Y, adds no identity.
    val c0 = host("C", "host C", null)
    eq("S3 new host starts on New", HostTokenChoice.initial(null, e.cfs.serviceTokens()), null)
    eq("S3 New with empty fields is refused (field errors)", editorSave(e, null, c0, access, choice = null, typedId = null, typedKey = null), null)
    val c1 = editorSave(e, null, c0, access, choice = y.id, typedId = null, typedKey = null)
    eq("S3 C saved on Y", tokRef(c1), y.id)
    eq("S3 still 2 tokens (X unused + Y; no new identity)", e.cfs.serviceTokens().size, 2)

    // S4: re-open A (on Y), keep the preselected token, type nothing → unchanged, nothing deleted.
    val a2 = e.hosts.get("A")!!
    editorSave(e, a2, a2, access, choice = HostTokenChoice.initial(tokRef(a2), e.cfs.serviceTokens()), typedId = null, typedKey = null)
    check("S4 OWN + nothing typed: A on Y, Y kept, 2 tokens", tokRef(e.hosts.get("A")) == y.id && e.cfs.get(y.id) != null && e.cfs.serviceTokens().size == 2)

    // S5: A picks New and types a fresh token → a new identity Z; Y stays (B and C use it).
    val a3 = e.hosts.get("A")!!
    val a4 = editorSave(e, a3, a3, access, choice = null, typedId = "fx50-z-id.access", typedKey = "fx50-z-secret-0003")
    val z = tokRef(a4)
    check("S5 A on a new identity Z ≠ Y", z != null && z != y.id && e.cfs.get(z) != null)
    check("S5 Y kept (B, C)", e.cfs.get(y.id) != null && e.hosts.usingServiceToken(y.id).size == 2)

    // S6: A (alone on Z) switches to Y → fix51 (SHOULD-1): Z stays in Vault, unused; Y never touched.
    val a5 = e.hosts.get("A")!!
    editorSave(e, a5, a5, access, choice = y.id, typedId = null, typedKey = null)
    check("S6 Z kept (unused, in Vault), Y kept, A on Y", e.cfs.get(z!!) != null && e.vault.contains(e.cfs.get(z)!!.vaultRef) &&
        e.hosts.usingServiceToken(z).isEmpty() && e.cfs.get(y.id) != null && tokRef(e.hosts.get("A")) == y.id)
    eq("S6 tokens now X, Y, Z (no auto-delete)", e.cfs.serviceTokens().size, 3)
    // S6b: A can go back to Z (the fix50 A→Y→back-to-X failure is gone).
    val a6 = e.hosts.get("A")!!
    editorSave(e, a6, a6, access, choice = z, typedId = null, typedKey = null)
    eq("S6b A back on Z with nothing typed", tokRef(e.hosts.get("A")), z)

    // S7: OWN rotation with only the secret typed (today's behaviour) on a token nobody else uses.
    val solo = e.cfs.addServiceToken("solo", access, "fx50-s-id.access".toCharArray(), "fx50-s-secret-0004".toCharArray())
    e.hosts.save(host("D", "host D", solo.id))
    val d0 = e.hosts.get("D")!!
    val sBefore = secretBytes(e, solo)
    editorSave(e, d0, d0, access, choice = solo.id, typedId = null, typedKey = "fx50-s-secret-0005")
    check("S7 OWN rotate: same identity, secret replaced", tokRef(e.hosts.get("D")) == solo.id && !secretBytes(e, e.cfs.get(solo.id)!!).contentEquals(sBefore))

    // S8: the chosen token disappears from the Vault before save → the editor falls back to New (fields required).
    eq("S8 removed pick resolves to New", HostTokenChoice.fields(HostTokenChoice.resolve("removed-id", e.cfs.serviceTokens())?.id, null), Fields.NEW)

    group = "stores51"
    // S9 (SHOULD-1, typed path): D (alone on `solo`) types a NEW Client ID + secret → a new identity; `solo` stays in Vault, unused.
    val d1 = e.hosts.get("D")!!
    val d2 = editorSave(e, d1, d1, access, choice = solo.id, typedId = "fx51-n-id.access", typedKey = "fx51-n-secret-0006")  // gitleaks:allow (synthetic test value / parser string)
    val n = tokRef(d2)
    check("S9 D on a new identity N", n != null && n != solo.id && e.cfs.get(n) != null)
    check("S9 the old own token is kept (unused, secret still in Vault)", e.cfs.get(solo.id) != null && e.vault.contains(solo.vaultRef) &&
        e.hosts.usingServiceToken(solo.id).isEmpty())
    check("S9 the token just chosen (N) is never deleted", e.cfs.get(n!!) != null && e.vault.contains(e.cfs.get(n)!!.vaultRef))

    // S10 (sec NIT-4): another host's token whose Vault secret is missing can't be picked or saved.
    val bad = e.cfs.addServiceToken("no secret", access, "fx51-b-id.access".toCharArray(), "fx51-b-secret-0007".toCharArray())
    e.vault.delete(bad.vaultRef)
    val hs = { c: CfIdentity -> e.vault.contains(c.vaultRef) }
    check("S10 the sheet doesn't offer it", HostTokenChoice.options(e.cfs.all(), hs).none { it.id == bad.id })
    val c2 = e.hosts.get("C")!!
    eq("S10 a stale LOCKED pick of it stops the save", editorSave(e, c2, c2, access, choice = bad.id, typedId = null, typedKey = null), null)
    eq("S10 C stays on Y", tokRef(e.hosts.get("C")), y.id)
    eq("S10 restore after re-create → New", HostTokenChoice.restore(bad.id, tokRef(c2), e.cfs.serviceTokens(), hs), null)

    // S11 (rotation dialog unchanged): B types only a new secret on its shared Y (C also on it) → NeedsChoice (ask),
    // nothing written, nothing deleted.
    val b2 = e.hosts.get("B")!!
    val tokensBefore = e.cfs.serviceTokens().map { it.id }.sorted()
    eq("S11 OWN secret-only edit of a shared token asks (no save yet)", editorSave(e, b2, b2, access, choice = y.id, typedId = null, typedKey = "fx51-y-rotate-0008"), null)  // gitleaks:allow (synthetic test value / parser string)
    check("S11 Y's secret unchanged, no token added or removed", secretBytes(e, e.cfs.get(y.id)!!).contentEquals(ySecret0) &&
        e.cfs.serviceTokens().map { it.id }.sorted() == tokensBefore)
    val ask = e.cfs.saveServiceToken("host B", access, null, "fx51-y-rotate-0008".toCharArray(), keep = e.cfs.get(y.id),
        otherHosts = { c -> e.hosts.usingServiceToken(c.id).filter { it.id != "B" }.map { it.displayName } })
    check("S11 the store's answer is NeedsChoice naming the other host (C)", ask is ServiceTokenSave.NeedsChoice && ask.otherHosts == listOf("host C"))

    // S12 (SHOULD-2): a host whose own token was removed from Vault opens on New with the caption.
    val gone = e.cfs.addServiceToken("gone soon", access, "fx51-g-id.access".toCharArray(), "fx51-g-secret-0009".toCharArray())
    e.hosts.save(host("E", "host E", gone.id))
    e.cfs.delete(gone.id)
    val eh = e.hosts.get("E")!!
    val init = HostTokenChoice.initial(tokRef(eh), e.cfs.serviceTokens())
    check("S12 opens on New + ownTokenGone caption", init == null && HostTokenChoice.ownTokenGone(tokRef(eh), init, e.cfs.serviceTokens()))
    group = "stores"
}

// ------------------------------------------------------------------------------------------------ shape (the activity calls these rules)
private fun code(text: String): String = text.lines().filterNot {
    val t = it.trim(); t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
}.joinToString("\n") { it.substringBefore(" // ") }

private fun fnBody(text: String, header: String): String {
    val i = text.indexOf(header); if (i < 0) return ""
    var depth = 0; var j = text.indexOf('{', i); if (j < 0) return ""
    val start = j
    while (j < text.length) { when (text[j]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) return text.substring(start, j + 1) } }; j++ }
    return text.substring(start)
}

private fun shapeCases(src: File) {
    group = "shape"
    val act = code(File(src, "com/lulabs/consolu/ui/hosts/HostEditActivity.kt").readText())
    val helper = File(src, "com/lulabs/consolu/ui/hosts/HostTokenChoice.kt").readText()
    check("helper has no android.* import", !Regex("(?m)^import android\\.").containsMatchIn(helper))
    check("existingToken resolves tokenChoice (not only the original route)", act.contains("HostTokenChoice.resolve(tokenChoice, stores.cfIdentities.serviceTokens())"))
    check("load preselects the host's own token", act.contains("tokenChoice = HostTokenChoice.initial(originalTokenRef(), stores.cfIdentities.serviceTokens())"))
    check("draft route uses routeRef(existingToken()?.id, PENDING_REF)", act.contains("AccessAuth.ServiceToken(HostTokenChoice.routeRef(existingToken()?.id, PENDING_REF))"))
    check("save validation via needsTyped", act.contains("HostTokenChoice.needsTyped(HostTokenChoice.fields(existing?.id, originalTokenRef()))"))
    check("tokenTyped via HostTokenChoice.tokenTyped(tokenFields(), …)", act.contains("HostTokenChoice.tokenTyped(tokenFields(), cfId.value.isNotBlank(), cfSecret.value.isNotBlank())"))
    eq("old unguarded deletes gone", listOf(act.contains("stores.hosts.usingServiceToken(oldTok).isEmpty()"),
        act.contains("old.id != c.id && stores.hosts.usingServiceToken(old.id).all")), listOf(false, false))
    val sheet = fnBody(act, "private fun tokenSheet()")
    check("tokenSheet lists HostTokenChoice.options + a New row", sheet.contains("HostTokenChoice.options(") && sheet.contains("R.string.fx50_token_new"))
    check("tokenSheet clears typed fields on a change", sheet.contains("cfId.edit.setText(\"\"); cfSecret.edit.setText(\"\")"))
    check("tokenSheet: no logging / secret reads", !Regex("Log\\.|println|useSecret|vault\\.use").containsMatchIn(sheet))
    val pick = fnBody(act, "private fun renderTokenPick()")
    check("picker row has a TalkBack label", pick.contains("contentDescription = getString(R.string.fx50_token_pick_a11y"))
    val rc = fnBody(act, "private fun renderCf()")
    check("renderCf hides the fields for a LOCKED pick + shows the note", rc.contains("mode != HostTokenChoice.Fields.LOCKED") && rc.contains("tokenLocked.visibility"))
    check("renderCf shows the picker only with saved tokens", rc.contains("HostTokenChoice.showChooser(all"))
    val rt = fnBody(act, "private fun runTest()")
    check("Test route sends no typed values for a LOCKED pick", rt.contains("tokenFields() != HostTokenChoice.Fields.LOCKED"))

    group = "shape51"
    val sv = fnBody(act, "private fun save(connect: Boolean = false)")
    check("SHOULD-1 save() deletes no service token (no cfIdentities.delete)", sv.isNotEmpty() && !sv.contains("cfIdentities.delete"))
    check("SHOULD-1 no orphan / dropKeptNow cleanup anywhere in the activity", !act.contains("orphanAfterSave") && !act.contains("dropKeptNow") &&
        !act.contains("cfIdentities.delete"))
    check("SHOULD-1 helper has no delete rule left", !helper.contains("fun orphanAfterSave") && !helper.contains("fun dropKeptNow"))
    check("SHOULD-1 rotation dialog kept (askSharedSecret + NeedsChoice)", sv.contains("askSharedSecret(ask.otherHosts") && sv.contains("is ServiceTokenSave.NeedsChoice -> ask = r"))
    check("MUST-1 Token chip wraps (maxLines = 4 on that chip only)", pick.contains("PickerRow.keyChip(this, text, R.drawable.ic_cl_cloud, R.color.cl_access).apply { maxLines = 4"))
    val fields = File(src, "com/lulabs/consolu/ui/kit/Fields.kt").readText()
    check("MUST-1 kit keyChip unchanged (one line elsewhere)", fields.contains("maxLines = 1; ellipsize = TextUtils.TruncateAt.END"))
    check("SHOULD-2 renderCf shows tokenGone via ownTokenGone", rc.contains("tokenGone.visibility") && rc.contains("HostTokenChoice.ownTokenGone(originalTokenRef(), tokenChoice, all)"))
    check("SHOULD-2 caption is muted CAPTION with fx51_token_gone", act.contains("Ui.text(this, getString(R.string.fx51_token_gone), Type.CAPTION, R.color.cl_muted)"))
    check("NIT-1 tokenSheet guarded while saving", sheet.trimStart('{').trim().startsWith("if (saving) return"))
    check("NIT-1 pick() guarded while saving", sheet.contains("if (saving) { sh.dismiss(); return }"))
    val ss = fnBody(act, "override fun onSaveInstanceState(")
    val rs = fnBody(act, "override fun onRestoreInstanceState(")
    check("NIT-2 pick saved (id only) in onSaveInstanceState", ss.contains("outState.putString(STATE_TOKEN, tokenChoice)") && !Regex("cfSecret|cfId").containsMatchIn(ss))
    check("NIT-2 restored via HostTokenChoice.restore + re-rendered", rs.contains("HostTokenChoice.restore(saved, originalTokenRef(), stores.cfIdentities.serviceTokens(), ::hasSecret)") &&
        rs.contains("renderCf(); updateDirty()"))
    val dv = fnBody(act, "private fun dropVanishedPick()")
    check("NIT-3 dropVanishedPick re-renders, invalidates and snacks", dv.contains("renderCf(); invalidateTest(); updateDirty()") && dv.contains("R.string.fx51_token_vanished"))
    check("NIT-3 Test and Save check it first", rt.contains("if (dropVanishedPick())") && sv.contains("if (dropVanishedPick())"))
    check("NIT-3 renderCf's reset also invalidates the test", rc.contains("if (pickVanished(all)) { tokenChoice = null; invalidateTest() }"))
    check("NIT-4 sheet offers only tokens with a Vault secret", sheet.contains("HostTokenChoice.options(stores.cfIdentities.all(), ::hasSecret, tokenChoice)") &&
        act.contains("private fun hasSecret(c: CfIdentity): Boolean = stores.vault.contains(c.vaultRef)"))
    check("UX NIT-1 announce after a pick", sheet.contains("VaultUi.announce(tokenPick, tokenPick.contentDescription"))
    check("UX NIT-4 sheet Client-ID hint is monospace", sheet.contains("Ui.monoText(this, getString(R.string.cl_cf_token_row, it), 12.5f, R.color.cl_muted)"))
    check("UX NIT-6 no Client-ID auto-focus on the Service-token tap while the picker shows",
        act.contains("if (tokenPickBox.visibility != View.VISIBLE && tokenFields() != HostTokenChoice.Fields.LOCKED) cfId.edit.post"))
    check("UX NIT-6 explicit New pick still focuses", sheet.contains("if (id == null) cfId.edit.post { cfId.focus() }"))
    group = "shape"
}

// ------------------------------------------------------------------------------------------------ strings
private fun strings(res: File, d: String, prefix: String = "fx50_"): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (f in File(res, d).listFiles()!!.filter { it.name.endsWith(".xml") })
        for (m in Regex("""<string name="(${prefix}[a-z0-9_]+)">([^<]*)</string>""").findAll(f.readText())) out[m.groupValues[1]] = m.groupValues[2]
    return out
}

private fun stringCases(res: File) {
    group = "strings"
    val en = strings(res, "values"); val zh = strings(res, "values-zh-rTW")
    val want = listOf("fx50_token_pick", "fx50_token_pick_a11y", "fx50_token_new", "fx50_token_new_desc", "fx50_token_sheet_title",
        "fx50_token_sheet_desc", "fx50_token_locked")
    eq("EN has the 7 fx50 keys", en.keys.sorted(), want.sorted())
    eq("zh-TW has the same keys", zh.keys.sorted(), want.sorted())
    val fmt = Regex("%(\\d+\\$)?[sd]")
    eq("format specifiers match per key", want.filter { fmt.findAll(en[it] ?: "").count() != fmt.findAll(zh[it] ?: "").count() }, emptyList<String>())
    check("zh-TW uses Taiwan terms (權杖 / 保管庫 / 用戶端), no 令牌 / 客户端", zh.values.none { it.contains("令牌") || it.contains("客户端") || it.contains("密钥") } &&
        zh.getValue("fx50_token_new").contains("權杖"))
    check("no secret / ID prefix in any string", (en.values + zh.values).none { it.contains(".access") && it != "xxxx.access" })

    group = "strings51"
    val en51 = strings(res, "values", "fx51_"); val zh51 = strings(res, "values-zh-rTW", "fx51_")
    val want51 = listOf("fx51_token_gone", "fx51_token_vanished")
    eq("EN has the 2 fx51 keys", en51.keys.sorted(), want51)
    eq("zh-TW has the same fx51 keys", zh51.keys.sorted(), want51)
    eq("SHOULD-2 EN caption (C30's wording)", en51["fx51_token_gone"], "The token this host used was removed from Vault. Pick another one, or add a new one.")
    check("SHOULD-2 zh caption follows cl_err_key_missing_b (這台主機使用的…已從保管庫刪除，請改選其他…)",
        zh51.getValue("fx51_token_gone").startsWith("這台主機使用的權杖已從保管庫刪除，請改選其他權杖"))
    eq("UX NIT-1 a11y EN 'Token: %s'", en["fx50_token_pick_a11y"], "Token: %s")
    eq("UX NIT-1 a11y zh 「權杖：%s」", zh["fx50_token_pick_a11y"], "權杖：%s")
    check("UX NIT-2 zh sheet desc says 用戶端密碼", zh.getValue("fx50_token_sheet_desc").contains("用戶端密碼") && !zh.getValue("fx50_token_sheet_desc").contains("，密碼"))
    eq("UX NIT-3 zh locked caption wording", zh["fx50_token_locked"], "使用保管庫裡已儲存的用戶端 ID 和用戶端密碼，這裡不用輸入。")
    check("fx51 zh-TW Taiwan terms, no 令牌 / 客户端 / 删除", zh51.values.none { it.contains("令牌") || it.contains("客户端") || it.contains("删除") })
    eq("fx51 no format specifiers (EN = zh)", (en51.values + zh51.values).count { it.contains("%") }, 0)
    group = "strings"
}

fun main() {
    val src = File(System.getProperty("fix50.src") ?: "app/src/main/java")
    val res = File(System.getProperty("fix50.res") ?: "app/src/main/res")
    val test = File(System.getProperty("fix50.test") ?: "test/jvm")
    ruleCases()
    val dir = Files.createTempDirectory("consolu-fix50").toFile()
    try { storeCases(dir) } catch (t: Throwable) { group = "stores"; check("store scenarios ran without an exception", false, t.javaClass.name + ": " + (t.message ?: "") + " @ " +
        t.stackTrace.firstOrNull { it.className.contains("fix50") }?.lineNumber) } finally { dir.deleteRecursively() }
    shapeCases(src)
    stringCases(res)
    group = "fixtures"
    val nm = Regex("(?i)\\b(example-" + "owner|example-" + "assistant)\\b")
    val left = File(test, "fix50").walkTopDown().filter { it.isFile }.flatMap { f ->
        f.readLines().mapIndexedNotNull { i, l -> if (nm.containsMatchIn(l)) "${f.name}:${i + 1}" else null } }.toList()
    eq("no personal / agent name in test/jvm/fix50", left, emptyList<String>())
    for ((g, n) in groups) println("  $g: ${n[0]} pass, ${n[1]} fail")
    for (f in failures) println("FAIL $f")
    println("Fix50Test: $pass passed, $fail failed")
    if (fail > 0) System.exit(1)
}
