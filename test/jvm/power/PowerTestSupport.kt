package com.lulabs.consolu.power

import com.lulabs.consolu.data.BackupIo
import com.lulabs.consolu.data.CfIdentityStore
import com.lulabs.consolu.data.HostStore
import com.lulabs.consolu.data.KnownHostsStore
import com.lulabs.consolu.data.Notifier
import com.lulabs.consolu.data.ProjectsPort
import com.lulabs.consolu.data.Sealed
import com.lulabs.consolu.data.SettingsStore
import com.lulabs.consolu.data.SnippetStore
import com.lulabs.consolu.data.SshKeyStore
import com.lulabs.consolu.data.Vault
import com.lulabs.consolu.data.VaultCipher
import org.junit.After
import org.junit.Before
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/*
 * Shared helpers for the 0.4 power suite (tools/power_test.sh). Self-contained: no dependency on test/jvm/core, so the
 * suite compiles even while other lanes' files are mid-change.
 */

/** JVM stand-in for KeystoreVaultCipher (AES-256-GCM, random 12-byte IV, AAD), like StoresTest's, under its own name. */
class PowerVaultCipher : VaultCipher {
    override val keyAlias = "power_test_key"
    private var key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    override fun seal(plain: ByteArray, aad: ByteArray): Sealed {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        c.updateAAD(aad)
        return Sealed(iv, c.doFinal(plain))
    }

    override fun open(sealed: Sealed, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed.iv))
        c.updateAAD(aad)
        return c.doFinal(sealed.ciphertext)
    }

    override fun destroyKey() { key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
}

abstract class PowerTempDir {
    lateinit var dir: File
    val direct = Notifier { it.run() }

    @Before fun mkTemp() { dir = Files.createTempDirectory("consolu-power").toFile() }
    @After fun rmTemp() { dir.deleteRecursively() }
}

/**
 * One "phone": every store AppStores has, in [dir], with a JVM Vault cipher; [io] = the BackupIo AppStores would build.
 * 0.5 (backup05, W-11): [projects] = an optional Files pins port (a fake; the app's is ui/files/ProjectsBackup).
 */
class PowerStores(
    val dir: File, notifier: Notifier, cipher: VaultCipher = PowerVaultCipher(), appVersion: String = "0.4.0-test",
    val projects: ProjectsPort? = null,
) {
    init { dir.mkdirs() }
    val vault = Vault(File(dir, "vault.json"), cipher, notifier)
    val hosts = HostStore(File(dir, "hosts.json"), notifier)
    val keys = SshKeyStore(File(dir, "keys.json"), notifier, vault)
    val knownHosts = KnownHostsStore(File(dir, "known_hosts.json"), notifier)
    val settings = SettingsStore(File(dir, "settings.json"), notifier)
    val cfIdentities = CfIdentityStore(File(dir, "cf_identities.json"), notifier, vault)
    val snippets = SnippetStore(File(dir, "snippets.json"), notifier)
    val io = BackupIo(
        hosts = hosts, keys = keys, knownHosts = knownHosts, settings = settings, cfIdentities = cfIdentities,
        snippets = snippets, vault = vault, appVersion = appVersion, projects = projects,
    )
}

object PowerFixtures {
    /** test/fixtures/power, found from the working dir (tools/power_test.sh runs from the repo root) or -Dconsolu.fixtures. */
    val root: File by lazy {
        val prop = System.getProperty("consolu.fixtures")
        val candidates = listOfNotNull(prop?.let(::File), File("test/fixtures/power"), File("../test/fixtures/power"))
        candidates.firstOrNull { it.isDirectory } ?: error("fixtures not found (tried ${candidates.map { it.absolutePath }})")
    }

    fun sshConfig(name: String): String = File(root, "ssh_config/$name").readText(Charsets.UTF_8)

    fun sshConfigNames(): List<String> = File(root, "ssh_config").list()?.filter { it.endsWith(".conf") }?.sorted() ?: emptyList()

    /** Deterministic ids for plan tests: id1, id2, … */
    fun counter(): () -> String {
        var n = 0
        return { "id" + (++n) }
    }
}
