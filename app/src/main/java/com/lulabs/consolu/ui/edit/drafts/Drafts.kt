package com.lulabs.consolu.ui.edit.drafts

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.lulabs.consolu.data.KeystoreVaultCipher
import com.lulabs.consolu.data.Sealed
import java.io.File
import java.util.concurrent.Executors

/**
 * UX S12, Android side of [DraftStore]: the AndroidKeyStore cipher and one background thread for every draft read and
 * write, in order. Key `consolu_drafts_v1`: AES-256-GCM, non-exportable, Keystore-generated IV per write, no
 * lock-screen prompt (same settings as the vault's 0.1 key, its own alias so a vault reset and drafts stay apart).
 * Files: filesDir/drafts/ only (app-private, never external storage or cache; excluded from backup and transfer).
 * Logs say what happened, never a host, path or any text.
 *
 * drafts03: [sweepAtStart] (app start, review-r3 NIT-3) and [forgetHost] (host removed for good) run on the same thread,
 * so a sweep never removes a temp file a save is still writing. Neither touches the Keystore key.
 */
object Drafts {
    const val KEY_ALIAS = "consolu_drafts_v1"
    private const val TAG = "ConsoluDrafts"
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "consolu-drafts").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var store: DraftStore? = null
    @Volatile private var swept = false

    private fun store(ctx: Context): DraftStore = store ?: synchronized(this) {
        // KeystoreVaultCipher touches the Keystore only on seal/open (its key() is lazy)
        store ?: DraftStore(File(ctx.applicationContext.filesDir, "drafts"), KeystoreDraftCipher()).also { store = it }
    }

    /** On the drafts thread: once per process, expired drafts and leftover temp files go. */
    private fun sweepOnce(s: DraftStore) {
        if (swept) return
        swept = true
        try { val n = s.sweep(System.currentTimeMillis()); if (n > 0) Log.i(TAG, "drafts swept: $n") }
        catch (t: Throwable) { Log.w(TAG, "drafts sweep: ${t.javaClass.simpleName}") }
    }

    /**
     * drafts03 (NIT-3): call once from app start (any screen's first onCreate; idempotent). Before, the sweep ran only
     * when an editor first loaded a draft, so a phone that never opened the editor again kept expired drafts.
     */
    fun sweepAtStart(ctx: Context) {
        if (swept) return
        val s = store(ctx)
        io.execute { sweepOnce(s) }
    }

    fun save(ctx: Context, hostId: String, path: String, baseSha: String, text: String) {
        val s = store(ctx)
        io.execute {
            sweepOnce(s)
            try {
                val kept = s.save(hostId, path, baseSha, text, System.currentTimeMillis())
                Log.i(TAG, if (kept) "draft kept" else "draft too big, not kept (an older one stays)")
            } catch (t: Throwable) { Log.w(TAG, "draft not kept: ${t.javaClass.simpleName}") }
        }
    }

    fun delete(ctx: Context, hostId: String, path: String) {
        val s = store(ctx)
        io.execute { try { s.delete(hostId, path) } catch (t: Throwable) { Log.w(TAG, "draft not removed: ${t.javaClass.simpleName}") } }
    }

    /** drafts03 (NIT-3): the host was removed for good (its Undo snack ended unused): its drafts go too. */
    fun forgetHost(ctx: Context, hostId: String) {
        com.lulabs.consolu.ui.edit.TabSetStore.forget(ctx, hostId) // ed10 (1.0, O1): the host's kept tab set goes with it
        val s = store(ctx)
        io.execute {
            sweepOnce(s)
            try { val n = s.forgetHost(hostId); if (n > 0) Log.i(TAG, "host removed, drafts removed: $n") }
            catch (t: Throwable) { Log.w(TAG, "host drafts not removed: ${t.javaClass.simpleName}") }
        }
    }

    /** 1.2.25 C60-B (fix88 item 1): [cb] (main thread) gets how many kept drafts [hostIds] have (0 on any error);
     *  C60-B2 (rev-vc72 N9): only drafts written at or after [since]. */
    fun countFor(ctx: Context, hostIds: Collection<String>, since: Long, cb: (Int) -> Unit) {
        val s = store(ctx)
        io.execute {
            val n = try { s.countFor(hostIds, since) } catch (t: Throwable) { 0 }
            main.post { cb(n) }
        }
    }

    /**
     * [cb] runs on the main thread. drafts03 (NIT-1): anything thrown while reading (out of memory included) =
     * [DraftLoad.Unavailable] with the file kept; only [DraftStore.load]'s Bad removed one.
     */
    fun load(ctx: Context, hostId: String, path: String, cb: (DraftLoad) -> Unit) {
        val s = store(ctx)
        io.execute {
            sweepOnce(s)
            val r = try { s.load(hostId, path, System.currentTimeMillis()) }
            catch (t: Throwable) { Log.w(TAG, "draft load: ${t.javaClass.simpleName}"); DraftLoad.Unavailable }
            when (r) {
                DraftLoad.Bad -> Log.i(TAG, "draft unreadable, removed")
                DraftLoad.Unavailable -> Log.i(TAG, "draft not readable right now, kept")
                else -> { }
            }
            main.post { cb(r) }
        }
    }
}

private class KeystoreDraftCipher : DraftCipher {
    private val k = KeystoreVaultCipher(Drafts.KEY_ALIAS)
    override fun seal(plain: ByteArray, aad: ByteArray): Pair<ByteArray, ByteArray> = k.seal(plain, aad).let { Pair(it.iv, it.ciphertext) }
    override fun open(iv: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray = try {
        k.open(Sealed(iv, ciphertext), aad)
    } catch (e: android.security.keystore.KeyPermanentlyInvalidatedException) {
        throw DraftKeyGone(e) // never for this key (no user-auth binding), but if it ever happens the draft is unreadable for good
    }
}
