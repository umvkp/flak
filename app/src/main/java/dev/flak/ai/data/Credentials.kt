package dev.flak.ai.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
open class Credentials @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("credential_ciphertexts", Context.MODE_PRIVATE)
    private val key: SecretKey by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("luma.credentials.v1", null) as? SecretKey)
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                .apply {
                    init(
                        KeyGenParameterSpec.Builder(
                                "luma.credentials.v1",
                                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                            )
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .build()
                    )
                }
                .generateKey()
    }

    @Synchronized
    open fun put(id: String, secret: String) {
        val c =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, key)
                updateAAD(id.toByteArray())
            }
        val encoded = Base64.encodeToString(c.iv + c.doFinal(secret.toByteArray()), Base64.NO_WRAP)
        check(prefs.edit().putString(id, encoded).commit()) { "Credential storage failed" }
    }

    @Synchronized
    open fun remove(id: String) {
        check(prefs.edit().remove(id).commit()) { "Credential storage failed" }
    }

    @Synchronized
    open fun get(id: String): String {
        val encoded = prefs.getString(id, null) ?: return ""
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        val c =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
                updateAAD(id.toByteArray())
            }
        return String(c.doFinal(bytes.copyOfRange(12, bytes.size)))
    }
}
