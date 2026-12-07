package com.lulabs.consolu.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Vault encryption with a non-exportable AES-256 key in the AndroidKeyStore (hardware-backed TEE on every
 * supported phone). AES/GCM/NoPadding, 128-bit tag; the Keystore generates a random 12-byte IV per seal
 * (setRandomizedEncryptionRequired = true, so the app can't supply its own and reuse one).
 *
 * [DEFAULT_ALIAS] `consolu_vault_v1` = 0.1's key: usable without a lock-screen prompt (the device must just be
 * unlocked once since boot — setUnlockedDeviceRequired is NOT set because sessions reconnect in the background
 * with the screen off).
 * [authBound] = the 0.4 biometric-lock variant (`consolu_vault_auth_v1`): requires a strong biometric or the device
 * credential within [authValiditySec] seconds and is invalidated by new biometric enrollment. Prepared, not used
 * in 0.1 (switching = re-sealing every item under the new alias after a successful BiometricPrompt).
 */
class KeystoreVaultCipher(
    override val keyAlias: String = DEFAULT_ALIAS,
    private val userAuthRequired: Boolean = false,
    private val authValiditySec: Int = 300,
) : VaultCipher {
    companion object {
        const val DEFAULT_ALIAS = "consolu_vault_v1"
        const val AUTH_ALIAS = "consolu_vault_auth_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128

        fun authBound(validitySec: Int = 300) = KeystoreVaultCipher(AUTH_ALIAS, userAuthRequired = true, authValiditySec = validitySec)
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized
    private fun key(): SecretKey {
        (keyStore().getKey(keyAlias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .apply {
                if (userAuthRequired) {
                    setUserAuthenticationRequired(true)
                    setUserAuthenticationParameters(authValiditySec, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                    setInvalidatedByBiometricEnrollment(true)
                }
            }
            .build()
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(spec)
        return gen.generateKey()
    }

    override fun seal(plain: ByteArray, aad: ByteArray): Sealed {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.ENCRYPT_MODE, key())
        c.updateAAD(aad)
        val ct = c.doFinal(plain)
        val iv = c.iv
        check(iv != null && iv.size == 12) { "Keystore returned a ${iv?.size}-byte GCM IV" }
        return Sealed(iv, ct)
    }

    override fun open(sealed: Sealed, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed.iv))
        c.updateAAD(aad)
        return c.doFinal(sealed.ciphertext)
    }

    override fun destroyKey() {
        val ks = keyStore()
        if (ks.containsAlias(keyAlias)) ks.deleteEntry(keyAlias)
    }
}
