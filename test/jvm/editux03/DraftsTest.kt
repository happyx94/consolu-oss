package com.lulabs.consolu.ui.edit.drafts

// Lane editux03 (UX S12): pure-JVM tests of the encrypted drafts (DraftRules + DraftStore) with a software AES-256-GCM
// cipher standing in for the AndroidKeyStore one. No JUnit; run by tools/editux03_test.sh:
// main → "EDITUX03 DRAFTS JVM: N/N passed", exit 1 on any failure.
// drafts03 (review-r3 NIT-1/2/3): unreadable-now vs never-readable, the UTF-8 byte cap, host-keyed names + forgetHost.

import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private var passed = 0
private var failed = 0

private fun check(name: String, ok: Boolean, detail: () -> String = { "" }) {
    if (ok) { passed++; println("[PASS] $name") } else { failed++; println("[FAIL] $name ${detail()}") }
}

/** Software AES-256-GCM, random 12-byte IV per seal (what the Keystore key does on the phone). */
private class SoftCipher(private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()) : DraftCipher {
    private val rnd = SecureRandom()
    override fun seal(plain: ByteArray, aad: ByteArray): Pair<ByteArray, ByteArray> {
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)); c.updateAAD(aad)
        return Pair(iv, c.doFinal(plain))
    }
    override fun open(iv: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)); c.updateAAD(aad)
        return c.doFinal(ciphertext)
    }
}

/** drafts03: a cipher whose open() can be made to fail the way a Keystore hiccup or a lost key would. */
private class FlakyCipher(private val inner: SoftCipher) : DraftCipher {
    var failWith: (() -> Exception)? = null
    override fun seal(plain: ByteArray, aad: ByteArray) = inner.seal(plain, aad)
    override fun open(iv: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray {
        failWith?.let { throw it() }
        return inner.open(iv, ciphertext, aad)
    }
}

private fun contains(hay: ByteArray, needle: ByteArray): Boolean {
    if (needle.isEmpty() || hay.size < needle.size) return false
    outer@ for (i in 0..hay.size - needle.size) { for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer; return true }
    return false
}

private const val H = "host-1b2c"
private const val P = "/etc/nginx/sites-available/default"
private const val SHA = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
private const val DAY = 24L * 3600_000

private fun rules() {
    val n = DraftRules.name(H, P)
    check("name_shape", Regex("^[0-9a-f]{48}\\.draft$").matches(n)) { n }
    // drafts03 (NIT-3): host-keyed prefix
    check("name_host_prefix", n.startsWith(DraftRules.hostPrefix(H)) && DraftRules.hostPrefix(H).length == 16)
    check("name_same_host_same_prefix", DraftRules.name(H, "/etc/hosts").take(16) == n.take(16))
    check("name_other_host_other_prefix", DraftRules.name("host-other", P).take(16) != n.take(16))
    check("is_name_current", DraftRules.isName(n))
    check("is_name_vc17_shape_no", !DraftRules.isName("0123456789abcdef0123456789abcdef.draft"))
    check("owned_by_host", DraftRules.ownedBy(n, H) && DraftRules.ownedBy("$n.tmp", H))
    check("owned_by_other_no", !DraftRules.ownedBy(n, "host-other") && !DraftRules.ownedBy("x$n", H))
    // drafts03 (NIT-2): the cap is the text's UTF-8 bytes (what decodePlain bounds)
    check("cap_bytes_at_max_ok", !DraftRules.tooBig(DraftRules.MAX_TEXT_BYTES))
    check("cap_bytes_over_max", DraftRules.tooBig(DraftRules.MAX_TEXT_BYTES + 1))
    check("name_stable", n == DraftRules.name(H, P))
    check("name_no_path_text", !n.contains("nginx") && !n.contains("/"))
    check("name_by_host", n != DraftRules.name("host-other", P))
    check("name_by_path", n != DraftRules.name(H, "$P.bak"))
    check("name_no_join_collision", DraftRules.name("a", "b/c") != DraftRules.name("a\u0000b", "/c"))
    // 7-day expiry, clock-back guard
    val t0 = 1_763_000_000_000L
    check("expired_no_at_7d", !DraftRules.expired(t0, t0 + 7 * DAY))
    check("expired_yes_after_7d", DraftRules.expired(t0, t0 + 7 * DAY + 1))
    check("expired_future_23h_no", !DraftRules.expired(t0 + 23 * 3600_000L, t0))
    check("expired_future_25h_yes", DraftRules.expired(t0 + 25 * 3600_000L, t0))
    // ≤ 1 write per 5 s
    check("delay_first_0", DraftRules.writeDelay(null, 10_000L) == 0L)
    check("delay_2s_after_3s", DraftRules.writeDelay(1_000L, 3_000L) == 3_000L) { "${DraftRules.writeDelay(1_000L, 3_000L)}" }
    check("delay_at_5s_0", DraftRules.writeDelay(1_000L, 6_000L) == 0L)
    check("delay_late_0", DraftRules.writeDelay(1_000L, 60_000L) == 0L)
    // plaintext framing
    val d = Draft(t0, SHA, "server {\n  listen 80; # 中文・註解\n}\n")
    val back = DraftRules.decodePlain(DraftRules.encodePlain(d))
    check("plain_roundtrip", back != null && back.savedAt == t0 && back.baseSha == SHA && back.text == d.text)
    val bad = DraftRules.encodePlain(d).also { it[0] = 2 }
    check("plain_other_version_refused", DraftRules.decodePlain(bad) == null)
    val trunc = DraftRules.encodePlain(d).let { it.copyOf(it.size - 3) }
    check("plain_truncated_refused", DraftRules.decodePlain(trunc) == null)
    val extra = DraftRules.encodePlain(d) + byteArrayOf(1)
    check("plain_trailing_refused", DraftRules.decodePlain(extra) == null)
    check("plain_empty_text_ok", DraftRules.decodePlain(DraftRules.encodePlain(Draft(t0, SHA, "")))?.text == "")
    check("file_frame_garbage_refused", DraftRules.decodeFile(byteArrayOf(1, 2, 3)) == null)
    // drafts03 (NIT-1): the frame must hold a 12-byte GCM IV and more than a tag
    val frame = DraftRules.encodeFile(ByteArray(12) { 7 }, ByteArray(40) { 9 })
    check("file_frame_roundtrip", DraftRules.decodeFile(frame)?.let { it.first.size == 12 && it.second.size == 40 } == true)
    val iv16 = frame.copyOf().also { it[5] = 16 }
    check("file_frame_iv_len_refused", DraftRules.decodeFile(iv16) == null)
    val tagOnly = DraftRules.encodeFile(ByteArray(12), ByteArray(16))
    check("file_frame_tag_only_refused", DraftRules.decodeFile(tagOnly) == null)
}

private fun store() {
    val dir = Files.createTempDirectory("editux03-drafts").toFile()
    val dd = File(dir, "drafts") // created by the first save
    val cipher = SoftCipher()
    val s = DraftStore(dd, cipher)
    val t0 = 1_763_000_000_000L
    val text = "user www-data;\nworker_processes auto; # SECRET-MARKER-42 ・ 中文\n"
    check("load_none_before", s.load(H, P, t0) === DraftLoad.None)
    check("save_ok", s.save(H, P, SHA, text, t0))
    val f = File(dd, DraftRules.name(H, P))
    check("file_written", f.isFile)
    check("no_tmp_left", dd.listFiles()!!.none { it.name.endsWith(".tmp") })
    val raw = f.readBytes()
    check("encrypted_no_plain_marker", !contains(raw, "SECRET-MARKER-42".toByteArray()))
    check("encrypted_no_plain_sha", !contains(raw, SHA.toByteArray()))
    val r = s.load(H, P, t0 + 1000)
    check("load_found", r is DraftLoad.Found && r.draft.text == text && r.draft.baseSha == SHA && r.draft.savedAt == t0)
    // overwrite = latest wins
    check("save_again_ok", s.save(H, P, SHA, text + "x", t0 + 6000))
    check("load_latest", (s.load(H, P, t0 + 7000) as? DraftLoad.Found)?.draft?.text == text + "x")
    // other file's name unaffected
    check("other_file_none", s.load(H, "/etc/hosts", t0) === DraftLoad.None)
    // expiry removes it
    check("load_expired_none", s.load(H, P, t0 + 6000 + 7 * DAY + 1) === DraftLoad.None)
    check("expired_file_removed", !f.exists())
    // tamper: one flipped ciphertext byte → Bad + removed
    s.save(H, P, SHA, text, t0)
    val tb = f.readBytes(); tb[tb.size - 5] = (tb[tb.size - 5].toInt() xor 0x01).toByte(); f.writeBytes(tb)
    check("tampered_bad", s.load(H, P, t0) === DraftLoad.Bad)
    check("tampered_removed", !f.exists())
    // swap: file A's bytes under file B's name → Bad (AAD binds the name)
    s.save(H, P, SHA, text, t0)
    val fb = File(dd, DraftRules.name(H, "/etc/hosts"))
    f.copyTo(fb, overwrite = true)
    check("swapped_bad", s.load(H, "/etc/hosts", t0) === DraftLoad.Bad)
    check("original_still_ok", s.load(H, P, t0) is DraftLoad.Found)
    // key gone (Keystore reset): a new key can't read it → Bad + removed
    val s2 = DraftStore(dd, SoftCipher())
    check("new_key_bad", s2.load(H, P, t0) === DraftLoad.Bad)
    check("new_key_removed", !f.exists())
    // delete
    s.save(H, P, SHA, text, t0)
    s.delete(H, P)
    check("deleted_none", s.load(H, P, t0) === DraftLoad.None)
    // too big: not kept. drafts03 (NIT-2): an older draft of the same file is left as it was (still restorable;
    // vc17 removed it, and measured the cap on the encoded plaintext instead of the text's bytes)
    s.save(H, P, SHA, text, t0)
    val big = "a".repeat(DraftRules.MAX_TEXT_BYTES + 1024)
    check("too_big_not_kept", !s.save(H, P, SHA, big, t0 + 1))
    check("too_big_old_kept", (s.load(H, P, t0 + 2) as? DraftLoad.Found)?.draft?.text == text)
    val atMax = "a".repeat(DraftRules.MAX_TEXT_BYTES)
    check("cap_exact_max_saved", s.save(H, P, SHA, atMax, t0 + 3))
    check("cap_exact_max_found", (s.load(H, P, t0 + 4) as? DraftLoad.Found)?.draft?.text?.length == DraftRules.MAX_TEXT_BYTES)
    s.save(H, P, SHA, text, t0)
    check("cap_max_plus_1_not_kept", !s.save(H, P, SHA, "a".repeat(DraftRules.MAX_TEXT_BYTES + 1), t0 + 5))
    check("cap_max_plus_1_old_intact", (s.load(H, P, t0 + 6) as? DraftLoad.Found)?.draft?.text == text)
    val cjk = "中".repeat(DraftRules.MAX_TEXT_BYTES / 3 + 1) // fewer chars than the cap, more UTF-8 bytes
    check("cap_multibyte_not_kept", cjk.length < DraftRules.MAX_TEXT_BYTES && !s.save(H, P, SHA, cjk, t0 + 7))
    check("cap_multibyte_old_intact", (s.load(H, P, t0 + 8) as? DraftLoad.Found)?.draft?.text == text)
    // 1 MiB (the editor's open limit) round trip
    val mib = buildString { while (length < (1 shl 20)) append("line ").append(length).append('\n') }
    val tw = System.nanoTime()
    check("mib_save_ok", s.save(H, P, SHA, mib, t0))
    val ms = (System.nanoTime() - tw) / 1_000_000
    check("mib_roundtrip", (s.load(H, P, t0) as? DraftLoad.Found)?.draft?.text == mib)
    println("  1 MiB draft save: $ms ms (software AES-GCM on this host)")
    // sweep: temp leftovers + files older than 7 days by mtime
    File(dd, "deadbeef.draft.tmp").writeBytes(byteArrayOf(1, 2))
    val old = File(dd, DraftRules.name(H, "/old")); s.save(H, "/old", SHA, "x", t0); old.setLastModified(t0 - 8 * DAY)
    val swept = s.sweep(t0)
    check("sweep_count_2", swept == 2) { "$swept" }
    check("sweep_kept_fresh", f.exists())
    check("sweep_removed_old", !old.exists())
    // drafts03 (NIT-3): vc17-named orphans (32 hex, no host prefix) go by age only
    val vc17Old = File(dd, "0123456789abcdef0123456789abcdef.draft").apply { writeBytes(byteArrayOf(1)); setLastModified(t0 - 8 * DAY) }
    val vc17New = File(dd, "fedcba9876543210fedcba9876543210.draft").apply { writeBytes(byteArrayOf(1)) }
    check("sweep_vc17_old_count", s.sweep(t0) == 1)
    check("sweep_vc17_old_removed", !vc17Old.exists() && vc17New.exists())
    vc17New.delete()
    dir.deleteRecursively()
}

/** drafts03 (NIT-1): a draft that can't be read RIGHT NOW is kept; only a never-readable one is removed. */
private fun unavailable() {
    val dir = Files.createTempDirectory("drafts03-unavail").toFile()
    val dd = File(dir, "drafts")
    val c = FlakyCipher(SoftCipher())
    val s = DraftStore(dd, c)
    val t0 = 1_763_000_000_000L
    val text = "listen 443 ssl; # 中文\n"
    check("u_save_ok", s.save(H, P, SHA, text, t0))
    val f = File(dd, DraftRules.name(H, P))
    val bytes = f.readBytes()
    c.failWith = { IllegalStateException("keystore busy") }
    check("u_transient_unavailable", s.load(H, P, t0) === DraftLoad.Unavailable)
    check("u_transient_file_kept", f.isFile && f.readBytes().contentEquals(bytes))
    c.failWith = { java.security.ProviderException("keystore2 error") }
    check("u_provider_unavailable", s.load(H, P, t0) === DraftLoad.Unavailable && f.isFile)
    c.failWith = null
    check("u_after_hiccup_found", (s.load(H, P, t0) as? DraftLoad.Found)?.draft?.text == text)
    c.failWith = { AEADBadTagException() }
    check("u_bad_tag_bad", s.load(H, P, t0) === DraftLoad.Bad)
    check("u_bad_tag_removed", !f.exists())
    c.failWith = null
    s.save(H, P, SHA, text, t0)
    c.failWith = { DraftKeyGone() }
    check("u_key_gone_bad", s.load(H, P, t0) === DraftLoad.Bad)
    check("u_key_gone_removed", !f.exists())
    c.failWith = null
    // a bad frame (not this format) is never readable: removed
    dd.mkdirs(); f.writeBytes(byteArrayOf(0x43, 0x44, 0x46, 0x54, 9, 9))
    check("u_bad_frame_bad", s.load(H, P, t0) === DraftLoad.Bad && !f.exists())
    dir.deleteRecursively()
}

/** drafts03 (NIT-3): removing a host removes its drafts and temp files, nobody else's. */
private fun forgetHost() {
    val dir = Files.createTempDirectory("drafts03-forget").toFile()
    val dd = File(dir, "drafts")
    val s = DraftStore(dd, SoftCipher())
    val t0 = 1_763_000_000_000L
    s.save(H, P, SHA, "a", t0)
    s.save(H, "/etc/hosts", SHA, "b", t0)
    File(dd, DraftRules.name(H, "/etc/fstab") + ".tmp").writeBytes(byteArrayOf(1))
    s.save("host-other", P, SHA, "c", t0)
    val vc17 = File(dd, "0123456789abcdef0123456789abcdef.draft").apply { writeBytes(byteArrayOf(1)) }
    check("forget_count_3", s.forgetHost(H) == 3)
    check("forget_host_none", s.load(H, P, t0) === DraftLoad.None && s.load(H, "/etc/hosts", t0) === DraftLoad.None)
    check("forget_other_host_kept", (s.load("host-other", P, t0) as? DraftLoad.Found)?.draft?.text == "c")
    check("forget_vc17_left_to_sweep", vc17.exists())
    check("forget_again_0", s.forgetHost(H) == 0)
    check("forget_no_dir_0", DraftStore(File(dir, "nope"), SoftCipher()).forgetHost(H) == 0)
    dir.deleteRecursively()
}

fun main() {
    rules()
    store()
    unavailable()
    forgetHost()
    val total = passed + failed
    println("EDITUX03 DRAFTS JVM: $passed/$total passed")
    if (failed > 0) System.exit(1)
}
