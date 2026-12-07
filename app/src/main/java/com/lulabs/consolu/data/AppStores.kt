package com.lulabs.consolu.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.lulabs.consolu.ui.files.ProjectsBackup
import com.lulabs.consolu.ui.settings.TextSizeBackup
import java.io.File

/**
 * Process-wide store instances (Android wiring). Files live in `noBackupFilesDir/consolu/` (app-private, never
 * backed up — the data-extraction rules exclude everything as well). Listener callbacks run on the main thread.
 *
 *   val s = AppStores.get(context)
 *   s.hosts.sorted(); s.settings.get(); s.vault.use(ref) { … }; s.snippets.forHost(hostId)
 *   val io = BackupIo(s)   // 0.4 encrypted backup payloads (data/BackupIo.kt)
 */
class AppStores private constructor(
    val dir: File, notifier: Notifier, cipher: VaultCipher, val appVersion: String,
    /** 0.5 (lane backup05, W-11): Files' pins + labels for the backup (ui/files/ProjectsBackup); `BackupIo(stores)` passes it on. */
    internal val projects: ProjectsPort? = null,
    /** 1.0 (settings10, P-1): the Text size choice for the backup's settings block (ui/settings/TextSizeBackup). */
    internal val display: DisplayPrefsPort? = null,
) {
    val vault = Vault(File(dir, "vault.json"), cipher, notifier)
    val hosts = HostStore(File(dir, "hosts.json"), notifier)
    val keys = SshKeyStore(File(dir, "keys.json"), notifier, vault)
    val knownHosts = KnownHostsStore(File(dir, "known_hosts.json"), notifier)
    val settings = SettingsStore(File(dir, "settings.json"), notifier)
    val cfIdentities = CfIdentityStore(File(dir, "cf_identities.json"), notifier, vault)
    /** 0.4: saved snippets (`snippets.json`). */
    val snippets = SnippetStore(File(dir, "snippets.json"), notifier)

    /** Load problems to surface once in the UI (corrupt file moved aside / newer schema). Empty normally. */
    fun loadProblems(): List<String> {
        // Touch each store so lazy loads run, then collect.
        hosts.all(); keys.all(); knownHosts.all(); settings.get(); cfIdentities.all(); snippets.all(); vault.list()
        return listOfNotNull(
            hosts.lastLoadProblem, keys.lastLoadProblem, knownHosts.lastLoadProblem, settings.lastLoadProblem,
            cfIdentities.lastLoadProblem, snippets.lastLoadProblem, vault.lastLoadProblem,
        )
    }

    /** Settings → "Erase all data": every store file + the Vault key. */
    fun eraseAll() {
        vault.wipe()
        hosts.replaceAll(emptyList())
        keys.replaceAll(emptyList())
        knownHosts.replaceAll(emptyList())
        cfIdentities.replaceAll(emptyList())
        snippets.replaceAll(emptyList())
        settings.update { com.lulabs.consolu.core.model.Settings() }
    }

    companion object {
        @Volatile private var instance: AppStores? = null

        fun get(context: Context): AppStores = instance ?: synchronized(this) {
            instance ?: run {
                val app = context.applicationContext
                val dir = File(app.noBackupFilesDir, "consolu").apply { mkdirs() }
                val main = Handler(Looper.getMainLooper())
                val version = try {
                    app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "?"
                } catch (e: Exception) {
                    "?"
                }
                AppStores(dir, Notifier { r -> if (Looper.myLooper() == Looper.getMainLooper()) r.run() else main.post(r) }, KeystoreVaultCipher(), version,
                    ProjectsBackup.bind(app), TextSizeBackup.bind(app))
                    .also { instance = it }
            }
        }
    }
}

/**
 * 0.4: `BackupIo(AppStores.get(ctx))` (POWER_CONTRACT §3). The class itself (data/BackupIo.kt) takes the individual
 * stores so it runs on the JVM test runners without android.*. 0.5 (backup05, W-11): plus Files' pins + labels
 * (the optional "projects" payload field) through the app's ProjectsPort.
 */
fun BackupIo(stores: AppStores): BackupIo = BackupIo(
    hosts = stores.hosts, keys = stores.keys, knownHosts = stores.knownHosts, settings = stores.settings,
    cfIdentities = stores.cfIdentities, snippets = stores.snippets, vault = stores.vault, appVersion = stores.appVersion,
    projects = stores.projects, display = stores.display,
)
