package dev.flak.ai.data

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A single OAuth token set for a connector. Stored as JSON inside the existing AES/GCM-encrypted
 * [Credentials] blob so that the rest of the app never has to deal with raw bytes.
 */
data class ConnectorTokenSet(
    val accessToken: String,
    val refreshToken: String?,
    val scope: String,
    val tokenType: String = "Bearer",
    val expiresAt: Long,
) {
    fun toJson(): String = JSONObject().apply {
        put("access", accessToken)
        put("refresh", refreshToken ?: JSONObject.NULL)
        put("scope", scope)
        put("token_type", tokenType)
        put("expires_at", expiresAt)
    }.toString()

    companion object {
        fun fromJson(raw: String): ConnectorTokenSet? = runCatching {
            val o = JSONObject(raw)
            ConnectorTokenSet(
                accessToken = o.getString("access"),
                refreshToken = if (o.isNull("refresh")) null else o.optString("refresh").takeIf { it.isNotBlank() && it != "null" },
                scope = o.optString("scope", ""),
                tokenType = o.optString("token_type", "Bearer"),
                expiresAt = o.optLong("expires_at", 0L),
            )
        }.getOrNull()
    }
}

/** Per-account identity returned by the userinfo endpoint; cached so the UI shows it offline. */
data class ConnectorAccount(
    val email: String?,
    val name: String?,
    val picture: String?,
) {
    fun toJson(): String = JSONObject().apply {
        put("email", email ?: JSONObject.NULL)
        put("name", name ?: JSONObject.NULL)
        put("picture", picture ?: JSONObject.NULL)
    }.toString()

    companion object {
        fun fromJson(raw: String): ConnectorAccount? = runCatching {
            val o = JSONObject(raw)
            ConnectorAccount(
                email = if (o.isNull("email")) null else o.optString("email").takeIf { it.isNotBlank() && it != "null" },
                name = if (o.isNull("name")) null else o.optString("name").takeIf { it.isNotBlank() && it != "null" },
                picture = if (o.isNull("picture")) null else o.optString("picture").takeIf { it.isNotBlank() && it != "null" },
            )
        }.getOrNull()
    }
}

/** Per-connector metadata. Public — no secrets, lives in plain SharedPreferences. */
data class StoredConnector(
    val connectorId: String,
    val account: ConnectorAccount?,
    val scopes: List<String>,
    val connectedAt: Long,
) {
    fun toJson(): String = JSONObject().apply {
        put("connectorId", connectorId)
        put("account", account?.toJson() ?: JSONObject.NULL)
        put("scopes", org.json.JSONArray(scopes))
        put("connectedAt", connectedAt)
    }.toString()

    companion object {
        fun fromJson(raw: String): StoredConnector? = runCatching {
            val o = JSONObject(raw)
            val account = if (o.isNull("account")) null else o.optString("account").takeIf { it.isNotBlank() && it != "null" }?.let(ConnectorAccount::fromJson)
            val scopesJson = o.optJSONArray("scopes")
            val scopes = if (scopesJson == null) emptyList() else (0 until scopesJson.length()).mapNotNull { i -> scopesJson.optString(i, null) }
            StoredConnector(
                connectorId = o.getString("connectorId"),
                account = account,
                scopes = scopes,
                connectedAt = o.optLong("connectedAt", 0L),
            )
        }.getOrNull()
    }
}

/**
 * Secrets holder + account index. The registry asks this class for the live tokens; all callers
 * go through the registry so that refresh-on-expiry is centralized in one place.
 */
@Singleton
class ConnectorCredentials @Inject constructor(
    @ApplicationContext private val context: Context,
    private val credentials: Credentials,
) {
    private val prefs = context.getSharedPreferences("connector_accounts", Context.MODE_PRIVATE)
    private fun tokenKey(id: String) = "connector:token:$id"

    fun tokensFor(connectorId: String): ConnectorTokenSet? {
        val raw = credentials.get(tokenKey(connectorId)).ifBlank { return null }
        return ConnectorTokenSet.fromJson(raw)
    }

    fun saveTokens(connectorId: String, tokens: ConnectorTokenSet) {
        credentials.put(tokenKey(connectorId), tokens.toJson())
    }

    fun clearTokens(connectorId: String) {
        credentials.remove(tokenKey(connectorId))
    }

    fun account(connectorId: String): StoredConnector? {
        val raw = prefs.getString(connectorId, null) ?: return null
        return StoredConnector.fromJson(raw)
    }

    fun saveAccount(connectorId: String, account: StoredConnector) {
        prefs.edit(commit = true) { putString(connectorId, account.toJson()) }
    }

    fun clearAccount(connectorId: String) {
        prefs.edit(commit = true) { remove(connectorId) }
    }

    fun list(): List<StoredConnector> = prefs.all.mapNotNull { (_, v) ->
        runCatching { StoredConnector.fromJson(v as String) }.getOrNull()
    }
}
