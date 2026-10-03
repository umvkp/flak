package dev.flak.ai.domain.connectors

import androidx.compose.runtime.Immutable
import java.time.Instant

/**
 * A user-managed connection to a third-party service (Google, GitHub, Notion, etc.).
 *
 * FLAK treats every connector as a small bag of OAuth tokens plus a per-service set of scopes.
 * The application code never holds raw credentials: tokens live in the encrypted
 * `ConnectorCredentials` store, and the rest of the app receives [ConnectorSession]s (a typed
 * scoped view) via the registry.
 */
@Immutable
sealed interface Connector {
    val id: String
    val displayName: String
    val services: List<ConnectorService>

    data class Google(
        override val services: List<ConnectorService> = listOf(
            ConnectorService.Drive,
            ConnectorService.Docs,
            ConnectorService.Sheets,
        ),
    ) : Connector {
        override val id: String = "google"
        override val displayName: String = "Google"
    }
}

/**
 * A discrete capability exposed by a connector. Drive / Docs / Sheets are three different
 * [ConnectorService]s from the same Google account — they have different scopes and different
 * browse UIs, so the model separates them even though they share tokens.
 */
enum class ConnectorService(val id: String) {
    Drive("drive"),
    Docs("docs"),
    Sheets("sheets");

    companion object {
        fun fromId(id: String): ConnectorService? = entries.firstOrNull { it.id == id }
    }
}

/** Live state of a single connector. The state is recomputed on every credentials change. */
sealed interface ConnectorStatus {
    data object NotConnected : ConnectorStatus
    data class Connecting(val since: Instant) : ConnectorStatus
    data class Connected(
        val accountEmail: String?,
        val accountName: String?,
        val avatarUrl: String?,
        val grantedScopes: Set<String>,
        val expiresAt: Instant?,
    ) : ConnectorStatus
    data class Expired(val since: Instant) : ConnectorStatus
    data class Error(val reason: String, val recoverable: Boolean) : ConnectorStatus
}

/** A typed scoped view of a connected service. Returned by [ConnectorRegistry.session]. */
sealed interface ConnectorSession {
    val accountEmail: String?

    data class GoogleDrive(override val accountEmail: String?, val grantedScopes: Set<String>) : ConnectorSession
    data class GoogleDocs(override val accountEmail: String?, val grantedScopes: Set<String>) : ConnectorSession
    data class GoogleSheets(override val accountEmail: String?, val grantedScopes: Set<String>) : ConnectorSession
}
