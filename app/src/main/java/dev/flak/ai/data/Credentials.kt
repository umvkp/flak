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
    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (store.containsAlias(ALIAS)) throw java.security.UnrecoverableKeyException("Unreadable credential key")
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                            ALIAS,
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
            store.deleteEntry(ALIAS)
        }
    }

    @android.annotation.SuppressLint("UseKtx")
    @Synchronized
    open fun put(id: String, secret: String) {
        val encoded = encryptKeepingTheKey(id, secret)
        check(prefs.edit().putString(id, encoded).commit()) { "Credential storage failed" }
    }

    /**
     * One key encrypts every stored secret, so replacing it loses them all. The Keystore fails for a moment now and then: it is asked
     * again, and the key is replaced only when Android says it is gone for good, or when there is no other secret to lose (DAT-04).
     */
    private fun encryptKeepingTheKey(id: String, secret: String): String {
        var failure: Exception? = null
        for (pause in RETRY_PAUSES_MS) {
            if (pause > 0) Thread.sleep(pause)
            try {
                return encrypt(id, secret)
            } catch (e: java.security.GeneralSecurityException) {
                failure = e
            } catch (e: java.security.ProviderException) {
                failure = e
            }
        }
        if (!isGone(failure) && prefs.all.keys.any { it != id }) throw IllegalStateException("Android Keystore is unavailable, try again", failure)
        android.util.Log.w("Credentials", "Replacing the lost KeyStore key on put($id)", failure)
        resetKey()
        return encrypt(id, secret)
    }

    private fun isGone(e: Exception?): Boolean =
        e is android.security.keystore.KeyPermanentlyInvalidatedException ||
            e is java.security.UnrecoverableKeyException && !isTransient(e.cause)

    private fun isTransient(cause: Throwable?): Boolean =
        android.os.Build.VERSION.SDK_INT >= 33 && cause is android.security.KeyStoreException && cause.isTransientFailure

    private fun encrypt(id: String, secret: String): String {
        val c =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, secretKey())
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
                    init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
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

    private companion object {
        const val ALIAS = "luma.credentials.v1"
        val RETRY_PAUSES_MS = longArrayOf(0, 50, 200)
    }
}
