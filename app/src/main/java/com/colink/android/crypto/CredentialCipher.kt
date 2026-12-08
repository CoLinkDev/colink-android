package com.colink.android.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

interface CredentialCipher {
    fun encrypt(serverUrl: String, password: String): String
    fun decrypt(serverUrl: String, encryptedPassword: String): String
}

/** The provider supplies a non-exportable AndroidKeyStore key in production. */
internal class AesGcmCredentialCipher(private val keyProvider: () -> SecretKey) : CredentialCipher {
    override fun encrypt(serverUrl: String, password: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
        cipher.updateAAD(serverUrl.toByteArray(Charsets.UTF_8))
        check(cipher.iv.size == 12)
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(password.toByteArray(Charsets.UTF_8)))
    }

    override fun decrypt(serverUrl: String, encryptedPassword: String): String {
        val payload = Base64.getDecoder().decode(encryptedPassword)
        require(payload.size >= 12 + 16)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(128, payload.copyOfRange(0, 12)))
        cipher.updateAAD(serverUrl.toByteArray(Charsets.UTF_8))
        return String(cipher.doFinal(payload.copyOfRange(12, payload.size)), Charsets.UTF_8)
    }
}

@Singleton
class AndroidKeyStoreCredentialCipher @Inject constructor() : CredentialCipher {
    private val cipher = AesGcmCredentialCipher(::getOrCreateKey)

    override fun encrypt(serverUrl: String, password: String): String = cipher.encrypt(serverUrl, password)

    override fun decrypt(serverUrl: String, encryptedPassword: String): String = cipher.decrypt(serverUrl, encryptedPassword)

    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
        }.generateKey()
    }

    private companion object {
        const val KEY_ALIAS = "colink.saved_credentials.v1"
    }
}
