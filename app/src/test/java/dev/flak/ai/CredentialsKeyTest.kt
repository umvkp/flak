package dev.flak.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.data.Credentials
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.ProviderException
import java.security.SecureRandom
import java.security.Security
import java.security.UnrecoverableKeyException
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * DAT-04 (audit 9.5.0): every API key and token is encrypted with one key of the Android Keystore. Saving any of them while the
 * Keystore failed for a moment deleted that key, and all the others could never be read again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CredentialsKeyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        PhoneKeystore.reset()
        Security.removeProvider(NAME)
        Security.addProvider(PhoneKeystore.Jca())
        context.getSharedPreferences("credential_ciphertexts", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun tearDown() = Security.removeProvider(NAME)

    @Test fun aMomentaryKeystoreFailureWhileSavingKeepsEveryOtherKey() {
        val credentials = Credentials(context)
        credentials.put("openrouter", "first")
        PhoneKeystore.failures += ProviderException("keystore is busy")
        credentials.put("google", "second")
        assertEquals("first", credentials.get("openrouter"))
        assertEquals("second", credentials.get("google"))
    }

    @Test fun aLastingKeystoreFailureIsReportedAndDeletesNothing() {
        val credentials = Credentials(context)
        credentials.put("openrouter", "first")
        repeat(20) { PhoneKeystore.failures += ProviderException("keystore is down") }
        assertThrows(Exception::class.java) { credentials.put("google", "second") }
        PhoneKeystore.failures.clear()
        assertEquals("first", credentials.get("openrouter"))
    }

    /** A key Android itself declares lost is replaced: without it no key could ever be saved again. */
    @Test fun aKeyThatCanNeverBeReadIsReplaced() {
        val credentials = Credentials(context)
        credentials.put("openrouter", "first")
        PhoneKeystore.lost = true
        credentials.put("openrouter", "entered again")
        assertEquals("entered again", credentials.get("openrouter"))
    }

    object PhoneKeystore {
        val keys = mutableMapOf<String, SecretKey>()
        val failures = ArrayDeque<RuntimeException>()
        /** The stored key is unrecoverable until it is deleted. */
        var lost = false

        fun reset() { keys.clear(); failures.clear(); lost = false }

        class Jca : Provider(NAME, "1", "The Keystore of a phone, in memory") {
            init {
                put("KeyStore.AndroidKeyStore", Store::class.java.name)
                put("KeyGenerator.AES", Generator::class.java.name)
            }
        }

        class Generator : KeyGeneratorSpi() {
            override fun engineInit(random: SecureRandom?) = Unit
            override fun engineInit(params: AlgorithmParameterSpec?, random: SecureRandom?) = Unit
            override fun engineInit(keysize: Int, random: SecureRandom?) = Unit
            override fun engineGenerateKey(): SecretKey =
                SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES").also { keys[ALIAS] = it }
        }

        class Store : KeyStoreSpi() {
            override fun engineGetKey(alias: String, password: CharArray?): Key? {
                failures.removeFirstOrNull()?.let { throw it }
                if (lost && alias in keys) throw UnrecoverableKeyException("the key is gone")
                return keys[alias]
            }
            override fun engineDeleteEntry(alias: String) { keys.remove(alias); lost = false }
            override fun engineContainsAlias(alias: String) = alias in keys
            override fun engineIsKeyEntry(alias: String) = alias in keys
            override fun engineAliases(): Enumeration<String> = Collections.enumeration(keys.keys)
            override fun engineSize() = keys.size
            override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
            override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
            override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
            override fun engineGetCertificate(alias: String): Certificate? = null
            override fun engineGetCreationDate(alias: String): Date? = null
            override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<out Certificate>?) = Unit
            override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<out Certificate>?) = Unit
            override fun engineSetCertificateEntry(alias: String, cert: Certificate?) = Unit
            override fun engineIsCertificateEntry(alias: String) = false
            override fun engineGetCertificateAlias(cert: Certificate?): String? = null
        }
    }

    private companion object {
        const val NAME = "AndroidKeyStore"
        const val ALIAS = "luma.credentials.v1"
    }
}
