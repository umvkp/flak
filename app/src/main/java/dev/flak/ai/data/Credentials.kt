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
    @Synchronized
    private fun secretKey(allowReset: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = try {
            store.getKey("luma.credentials.v1", null) as? SecretKey
        } catch (e: java.security.GeneralSecurityException) {
            if (!allowReset) throw e
            runCatching { store.deleteEntry("luma.credentials.v1") }
            null
        } catch (e: java.security.ProviderException) {
            if (!allowReset) throw e
            runCatching { store.deleteEntry("luma.credentials.v1") }
            null
        }
        if (existing != null) return existing
        if (!allowReset && store.containsAlias("luma.credentials.v1")) {
            throw java.security.KeyStoreException("Unreadable credential key")
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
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

    private fun resetKey() {
        runCatching {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            store.deleteEntry("luma.credentials.v1")
        }
    }

    @android.annotation.SuppressLint("UseKtx")
    @Synchronized
    open fun put(id: String, secret: String) {
        val encoded = try {
            encrypt(id, secret, allowReset = true)
        } catch (e: java.security.GeneralSecurityException) {
            android.util.Log.w("Credentials", "Resetting invalidated KeyStore key on put($id)", e)
            resetKey()
            encrypt(id, secret, allowReset = true)
        } catch (e: java.security.ProviderException) {
            android.util.Log.w("Credentials", "Resetting KeyStore key on provider error during put($id)", e)
            resetKey()
            encrypt(id, secret, allowReset = true)
        }
        check(prefs.edit().putString(id, encoded).commit()) { "Credential storage failed" }
    }

    private fun encrypt(id: String, secret: String, allowReset: Boolean): String {
        val c =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, secretKey(allowReset))
                updateAAD(id.toByteArray())
            }
        return Base64.encodeToString(c.iv + c.doFinal(secret.toByteArray()), Base64.NO_WRAP)
    }

    @android.annotation.SuppressLint("UseKtx")
    @Synchronized
    open fun remove(id: String) {
        check(prefs.edit().remove(id).commit()) { "Credential storage failed" }
    }

    @Synchronized
    open fun get(id: String): String {
        val encoded = prefs.getString(id, null) ?: return ""
        return try {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            require(bytes.size > 12) { "Truncated credential payload" }
            val c =
                Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(Cipher.DECRYPT_MODE, secretKey(allowReset = false), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
                    updateAAD(id.toByteArray())
                }
            String(c.doFinal(bytes.copyOfRange(12, bytes.size)))
        } catch (e: java.security.GeneralSecurityException) {
            android.util.Log.w("Credentials", "Corrupt or invalidated credential for $id", e)
            ""
        } catch (e: java.security.ProviderException) {
            android.util.Log.w("Credentials", "KeyStore provider failure for $id", e)
            ""
        } catch (e: IllegalArgumentException) {
            android.util.Log.w("Credentials", "Malformed credential encoding for $id", e)
            ""
        }
    }
}
