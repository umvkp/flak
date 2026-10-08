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
        val serviceScopes = mapOf(
            ConnectorService.Drive to listOf("https://www.googleapis.com/auth/drive.readonly"),
            ConnectorService.Docs to listOf("https://www.googleapis.com/auth/documents.readonly"),
            ConnectorService.Sheets to listOf(SHEETS_WRITE),
        )
        fun defaultScope(): String = serviceScopes.values.flatten().joinToString(" ")
    }
}

@Singleton
class GoogleAuth @Inject constructor(
    @ApplicationContext private val context: Context,
    private val credentials: ConnectorCredentials,
    private val bridge: ActivityBridge,
) {
    private val client get() = Identity.getAuthorizationClient(context)
    fun config() = GoogleConnectorConfig()

    suspend fun authorize(allowConsent: Boolean = true): AuthorizationResult {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(GoogleConnectorConfig.defaultScope().split(' ').map(::Scope))
            .build()
        val result = suspendCancellableCoroutine<AuthorizationResult> { continuation ->
            client.authorize(request)
                .addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
                .addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
        }
        val granted = if (result.hasResolution()) {
            check(allowConsent) { "Google consent required. Reconnect in Settings → Connectors." }
            val pending = result.pendingIntent ?: error("Google did not provide consent resolution")
            val activityResult = bridge.launch(ActivityResultContracts.StartIntentSenderForResult(), IntentSenderRequest.Builder(pending).build())
                ?: error("Open FlaK to authorize Google")
            check(activityResult.resultCode == android.app.Activity.RESULT_OK) { "Google authorization cancelled" }
            client.getAuthorizationResultFromIntent(activityResult.data ?: error("Missing Google result"))
        } else result
        check(!granted.accessToken.isNullOrBlank()) { "Google returned no access token" }
        check(granted.grantedScopes.containsAll(GoogleConnectorConfig.defaultScope().split(' '))) { "Required Google scopes were not granted" }
        // Expiry is SDK-managed (0 = no locally inferred expiry). Never invent a refresh token.
        credentials.saveTokens(Connector.Google().id, ConnectorTokenSet(granted.accessToken!!, null, granted.grantedScopes.joinToString(" "), expiresAt = 0))
        credentials.saveAccount(Connector.Google().id, StoredConnector(Connector.Google().id, null, granted.grantedScopes, System.currentTimeMillis()))
        return granted
    }

    fun hasSheetsGrant(): Boolean = hasScope(GoogleConnectorConfig.SHEETS_WRITE)

    fun hasScope(scope: String): Boolean = credentials.account(Connector.Google().id)?.scopes?.contains(scope) == true

    suspend fun validAccessToken(): String? {
        if (credentials.account(Connector.Google().id) == null) return null
        // Reacquire using the supported SDK. No invisible consent UI from a background job.
        return try { authorize(allowConsent = false).accessToken }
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
