package dev.flak.ai.domain.connectors

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.flak.ai.data.ConnectorCredentials
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Central registry: the only place the rest of the app asks for connector state.
 *
 * It exposes a [StateFlow] of [ConnectorSnapshot]s, which lists every known connector (we ship one
 * today: Google). The UI listens to this single flow rather than asking each connector
 * individually; that keeps the status panel reactive when *any* connector's state changes.
 *
 * Snapshots are computed lazily on demand — they re-read encrypted credentials each time. That's
 * a few hundred microseconds per connector, and the [Refresh] tick is human-driven, so this is
 * not a hot path.
 */
@Singleton
class ConnectorsRegistry @Inject constructor(
    private val credentials: ConnectorCredentials,
    private val googleAuth: GoogleAuth,
) {
    private val _state = MutableStateFlow(snapshot())
    val state: StateFlow<ConnectorSnapshot> = _state.asStateFlow()

    /** Force a recompute — used after connect/disconnect/refresh. */
    fun refresh() {
        _state.value = snapshot()
    }

    private fun snapshot(): ConnectorSnapshot = ConnectorSnapshot(
        google = googleSnapshot(),
    )

    private fun googleSnapshot(): ConnectorStatus {
        val account = credentials.account(Connector.Google().id) ?: return ConnectorStatus.NotConnected
        val tokens = credentials.tokensFor(Connector.Google().id) ?: return ConnectorStatus.Expired(java.time.Instant.now())
        val now = System.currentTimeMillis()
        return if (tokens.expiresAt != 0L && tokens.expiresAt <= now) {
            ConnectorStatus.Expired(java.time.Instant.ofEpochMilli(now))
        } else {
            ConnectorStatus.Connected(
                accountEmail = account.account?.email,
                accountName = account.account?.name,
                avatarUrl = account.account?.picture,
                grantedScopes = account.scopes.toSet(),
                expiresAt = tokens.expiresAt.takeIf { it != 0L }?.let(java.time.Instant::ofEpochMilli),
            )
        }
    }
}

/** The full list of installed connectors, as the UI sees it. */
data class ConnectorSnapshot(
    val google: ConnectorStatus,
)

@Module
@InstallIn(SingletonComponent::class)
object ConnectorsModule {
    @Provides
    @Singleton
    fun provideConnectorsRegistry(creds: ConnectorCredentials, google: GoogleAuth): ConnectorsRegistry =
        ConnectorsRegistry(creds, google)
}
