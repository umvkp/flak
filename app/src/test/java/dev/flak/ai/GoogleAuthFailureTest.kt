package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.common.api.CommonStatusCodes
import dev.flak.ai.data.AppLanguage
import dev.flak.ai.data.AppLanguageSettings
import dev.flak.ai.data.ConnectorCredentials
import dev.flak.ai.domain.android.ActivityBridge
import dev.flak.ai.domain.connectors.GoogleAuth
import dev.flak.ai.testing.FakeCredentials
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * GOOGLE-01 (the user, 2026-10-23: «Google authorization cancelled», Drive/Docs/Sheets do not connect). Google closes its consent
 * screen with RESULT_CANCELED for a setup it refuses as well as for the user's Cancel; FlaK reads Google's own status and says what
 * it means, naming the package and the SHA-1 Google Cloud's Android OAuth client must have.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GoogleAuthFailureTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val auth by lazy { GoogleAuth(context, ConnectorCredentials(context, FakeCredentials(context)), ActivityBridge(context)) }

    @Before fun ukrainian() = AppLanguageSettings.set(context, AppLanguage.UKRAINIAN)
    @After fun system() = AppLanguageSettings.set(context, AppLanguage.SYSTEM)

    @Test fun aSetupGoogleRefusesNamesThePackageAndTheCertificateToRegister() {
        val failure = auth.failure(CommonStatusCodes.DEVELOPER_ERROR)
        assertEquals(CommonStatusCodes.DEVELOPER_ERROR, failure.status)
        assertTrue(failure.message!!, failure.message!!.contains("DEVELOPER_ERROR"))
        assertTrue("the package: ${failure.message}", failure.message!!.contains(context.packageName))
        assertTrue("the certificate's SHA-1: ${failure.message}", failure.message!!.contains(auth.signingSha1()))
        assertFalse("never «cancelled»", failure.message!!.contains("cancelled", ignoreCase = true))
    }

    @Test fun aClosedScreenSaysWhatToCheckBeyondTheUsersCancel() {
        val failure = auth.failure(CommonStatusCodes.CANCELED)
        assertTrue(failure.message!!, failure.message!!.contains("Test users"))
        assertTrue(failure.message!!, failure.message!!.contains(context.packageName))
    }

    /** Pixel 10, 8.0.1: the account chosen, then «Google відхилив авторизацію (код 8)»; logcat: «[8] Unknown error [status=UNREGISTERED_ON_API_CONSOLE]». */
    @Test fun anUnregisteredAppNamesWhatGoogleCloudMustRegister() {
        for (detail in listOf(null, "Unknown error", "UNREGISTERED_ON_API_CONSOLE")) {
            val failure = auth.failure(CommonStatusCodes.INTERNAL_ERROR, detail)
            assertEquals(CommonStatusCodes.INTERNAL_ERROR, failure.status)
            assertTrue(failure.message!!, failure.message!!.contains("UNREGISTERED_ON_API_CONSOLE"))
            assertTrue("the package: ${failure.message}", failure.message!!.contains(context.packageName))
            assertTrue("the certificate's SHA-1: ${failure.message}", failure.message!!.contains(auth.signingSha1()))
        }
    }

    @Test fun networkAndUnknownStatusesAreToldAsTheyAre() {
        assertTrue(auth.failure(CommonStatusCodes.NETWORK_ERROR).message!!.contains("мереж"))
        assertTrue(auth.failure(CommonStatusCodes.SIGN_IN_REQUIRED).message!!.contains("облікового запису Google"))
        val other = auth.failure(CommonStatusCodes.INTERNAL_ERROR, "Server busy").message!!
        assertTrue(other, other.contains("8") && !other.contains("UNREGISTERED"))
        assertTrue(auth.failure(13).message!!.contains("13"))
    }
}
