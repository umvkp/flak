package dev.flak.ai.domain.connectors

import android.content.Context
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.data.ConnectorCredentials
import dev.flak.ai.data.ConnectorTokenSet
import dev.flak.ai.data.StoredConnector
import dev.flak.ai.domain.android.ActivityBridge
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Google Play services owns consent and refresh. No Android custom URI redirect or client secret. */
data class GoogleConnectorConfig(val enabledServices: List<String> = listOf("drive", "docs", "sheets")) {
    companion object {
        const val SHEETS_WRITE = "https://www.googleapis.com/auth/spreadsheets"
        /** Read and write Google Docs (block D, 2026-10-19); it includes reading. Connections made before hold `documents.readonly`. */
        const val DOCS_WRITE = "https://www.googleapis.com/auth/documents"
        val serviceScopes = mapOf(
            ConnectorService.Drive to listOf("https://www.googleapis.com/auth/drive.readonly"),
            ConnectorService.Docs to listOf(DOCS_WRITE),
            ConnectorService.Sheets to listOf(SHEETS_WRITE),
        )
        fun defaultScope(): String = serviceScopes.values.flatten().joinToString(" ")
    }
}

/** A Google authorization that did not go through, with Google's own status code and what it means (GOOGLE-01). */
class GoogleAuthException(val status: Int, message: String) : IllegalStateException(message)

/** RESULT_CANCELED with no status of Google's: the user closed Google's screen. */
private const val CANCELLED = 12501
/** FlaK's own mark for Google's INTERNAL_ERROR that means «no Android OAuth client in Google Cloud» (GOOGLE-01). */
private const val UNREGISTERED = -8

@Singleton
class GoogleAuth @Inject constructor(
    @ApplicationContext private val context: Context,
    private val credentials: ConnectorCredentials,
    private val bridge: ActivityBridge,
) {
    private val client get() = Identity.getAuthorizationClient(context)
    fun config() = GoogleConnectorConfig()

    /**
     * [scopes]: what to ask for. Settings → Connectors asks for every scope FlaK uses (consent shown); a background call
     * asks only for what the user already granted, so a scope FlaK added later (Docs write) never takes away the Google
     * tools of a connection made before it — they keep working until the user connects again.
     */
    suspend fun authorize(allowConsent: Boolean = true, scopes: List<String> = GoogleConnectorConfig.defaultScope().split(' ')): AuthorizationResult {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(scopes.map(::Scope))
            .build()
        val result = try {
            suspendCancellableCoroutine<AuthorizationResult> { continuation ->
                client.authorize(request)
                    .addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
                    .addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
            }
        } catch (failure: com.google.android.gms.common.api.ApiException) { throw failure(failure.statusCode, failure.status.statusMessage) }
        val granted = if (result.hasResolution()) {
            check(allowConsent) { "Google consent required. Reconnect in Settings → Connectors." }
            val pending = result.pendingIntent ?: error("Google did not provide consent resolution")
            val activityResult = bridge.launch(ActivityResultContracts.StartIntentSenderForResult(), IntentSenderRequest.Builder(pending).build())
                ?: error("Open FlaK to authorize Google")
            // GOOGLE-01: Google closes its screen with RESULT_CANCELED for a setup it refuses as well as for the user's «Cancel»;
            // its own status is in the result. «Google authorization cancelled» hid an Android OAuth client missing in Google
            // Cloud (DEVELOPER_ERROR, 10) behind «the user cancelled» (the user, 2026-10-23).
            try { client.getAuthorizationResultFromIntent(activityResult.data) }
            catch (failure: com.google.android.gms.common.api.ApiException) { throw failure(failure.statusCode, failure.status.statusMessage) }
            catch (_: Exception) { throw failure(if (activityResult.resultCode == android.app.Activity.RESULT_OK) -1 else CANCELLED) }
        } else result
        check(!granted.accessToken.isNullOrBlank()) { "Google returned no access token" }
        check(granted.grantedScopes.containsAll(scopes)) { "Required Google scopes were not granted" }
        // Expiry is SDK-managed (0 = no locally inferred expiry). Never invent a refresh token.
        credentials.saveTokens(Connector.Google().id, ConnectorTokenSet(granted.accessToken!!, null, granted.grantedScopes.joinToString(" "), expiresAt = 0))
        credentials.saveAccount(Connector.Google().id, StoredConnector(Connector.Google().id, null, granted.grantedScopes, System.currentTimeMillis()))
        return granted
    }

    /**
     * What Google's status means for the user, with what to set up (GOOGLE-01). [detail]: Google's own status text, if any.
     * An INTERNAL_ERROR (8) after the account is chosen is Google's answer for an app with no Android OAuth client in Google
     * Cloud (Pixel 10, 8.0.1, 2026-10-23: logcat «[8] Unknown error [status=UNREGISTERED_ON_API_CONSOLE]»); a code 8 whose
     * text names another cause is told as Google's code.
     */
    internal fun failure(status: Int, detail: String? = null): GoogleAuthException {
        val text = { id: Int, args: Array<Any> -> dev.flak.ai.data.AppLanguageSettings.text(context, id, *args) }
        val unregistered = status == com.google.android.gms.common.api.CommonStatusCodes.INTERNAL_ERROR &&
            (detail.isNullOrBlank() || detail.contains("UNREGISTERED", ignoreCase = true) || detail.contains("Unknown error", ignoreCase = true))
        return GoogleAuthException(status, when (if (unregistered) UNREGISTERED else status) {
            com.google.android.gms.common.api.CommonStatusCodes.DEVELOPER_ERROR ->
                text(dev.flak.ai.R.string.google_auth_not_configured, arrayOf(context.packageName, signingSha1()))
            CANCELLED, com.google.android.gms.common.api.CommonStatusCodes.CANCELED ->
                text(dev.flak.ai.R.string.google_auth_cancelled, arrayOf(context.packageName, signingSha1()))
            com.google.android.gms.common.api.CommonStatusCodes.NETWORK_ERROR -> text(dev.flak.ai.R.string.google_auth_network, arrayOf())
            com.google.android.gms.common.api.CommonStatusCodes.SIGN_IN_REQUIRED -> text(dev.flak.ai.R.string.google_auth_no_account, arrayOf())
            UNREGISTERED -> text(dev.flak.ai.R.string.google_auth_unregistered, arrayOf(context.packageName, signingSha1()))
            else -> text(dev.flak.ai.R.string.google_auth_failed, arrayOf(status))
        })
    }

    /** The SHA-1 of the certificate this build is signed with: what Google Cloud's Android OAuth client must name. */
    fun signingSha1(): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
        val cert = info.signingInfo!!.apkContentsSigners.first().toByteArray()
        java.security.MessageDigest.getInstance("SHA-1").digest(cert).joinToString(":") { "%02X".format(it) }
    }.getOrDefault("?")

    fun hasSheetsGrant(): Boolean = hasScope(GoogleConnectorConfig.SHEETS_WRITE)

    fun hasScope(scope: String): Boolean = credentials.account(Connector.Google().id)?.scopes?.contains(scope) == true

    suspend fun validAccessToken(): String? {
        val account = credentials.account(Connector.Google().id) ?: return null
        // Reacquire using the supported SDK. No invisible consent UI from a background job, and only the scopes granted.
        val held = account.scopes.filter { it.startsWith("https://www.googleapis.com/auth/") }.ifEmpty { GoogleConnectorConfig.defaultScope().split(' ') }
        return try { authorize(allowConsent = false, scopes = held).accessToken }
        catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (_: Exception) { null }
    }

    suspend fun disconnect() {
        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                client.revokeAccess(com.google.android.gms.auth.api.identity.RevokeAccessRequest.builder()
                    .setScopes(GoogleConnectorConfig.defaultScope().split(' ').map(::Scope)).build())
                    .addOnSuccessListener { if (continuation.isActive) continuation.resume(Unit) }
                    .addOnFailureListener { if (continuation.isActive) continuation.resume(Unit) }
            }
        } finally {
            credentials.clearTokens(Connector.Google().id)
            credentials.clearAccount(Connector.Google().id)
        }
    }
}
