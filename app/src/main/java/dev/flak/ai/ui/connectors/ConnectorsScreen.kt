@file:OptIn(ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.connectors

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.flak.ai.R
import dev.flak.ai.domain.connectors.Connector
import dev.flak.ai.domain.connectors.ConnectorStatus
import dev.flak.ai.domain.connectors.ConnectorSnapshot
import dev.flak.ai.domain.connectors.ConnectorsRegistry
import dev.flak.ai.ui.adaptive.adaptivePadding
import dev.flak.ai.ui.components.SectionCard
import dev.flak.ai.ui.components.SectionRow
import dev.flak.ai.ui.components.StatusPill
import dev.flak.ai.ui.components.StatusState
import dev.flak.ai.ui.components.ScreenTopBar
import dev.flak.ai.ui.theme.Brand
import dev.flak.ai.ui.theme.Tokens
import javax.inject.Inject

@HiltViewModel
class ConnectorsViewModel @Inject constructor(
    private val registry: ConnectorsRegistry,
) : ViewModel() {
    val state = registry.state
    fun refresh() = registry.refresh()
}

@Composable
fun ConnectorsRoute(
    onBack: () -> Unit,
    openGoogle: () -> Unit,
    vm: ConnectorsViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    ConnectorsScreen(state = state, onBack = onBack, openGoogle = openGoogle)
}

@Composable
fun ConnectorsScreen(
    state: ConnectorSnapshot,
    onBack: () -> Unit,
    openGoogle: () -> Unit,
) {
    Scaffold(
        topBar = { ScreenTopBar(title = stringResource(R.string.connectors_title), onBack = onBack) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = adaptivePadding(max = 640.dp, top = Tokens.Spacing.sm, bottom = Tokens.Spacing.block),
        ) {
            item {
                Text(
                    stringResource(R.string.connectors_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Tokens.Spacing.lg, vertical = Tokens.Spacing.md),
                )
            }
            item { Spacer(Modifier.height(Tokens.Spacing.sm)) }
            item {
                SectionCard(modifier = Modifier.padding(horizontal = Tokens.Spacing.lg)) {
                    SectionRow(
                        icon = Icons.Outlined.AccountCircle,
                        title = stringResource(R.string.connectors_google_title),
                        subtitle = googleSubtitle(state.google),
                        onClick = openGoogle,
                        showDivider = false,
                        trailing = { googleStatus(state.google) },
                    )
                }
            }
            item {
                Spacer(Modifier.height(Tokens.Spacing.lg))
                Text(
                    stringResource(R.string.connectors_section_coming_soon),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Tokens.Spacing.lg + Tokens.Spacing.sm),
                )
            }
            item {
                SectionCard(modifier = Modifier.padding(horizontal = Tokens.Spacing.lg)) {
                    SectionRow(
                        icon = Icons.Outlined.AccountCircle,
                        title = stringResource(R.string.connectors_more_title),
                        subtitle = stringResource(R.string.connectors_more_subtitle),
                        enabled = false,
                        showDivider = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun googleSubtitle(status: ConnectorStatus): String = when (status) {
    is ConnectorStatus.Connected -> status.accountEmail ?: stringResource(R.string.connectors_google_connected)
    is ConnectorStatus.Connecting -> stringResource(R.string.connectors_connecting)
    is ConnectorStatus.Expired -> stringResource(R.string.connectors_expired)
    is ConnectorStatus.Error -> status.reason
    ConnectorStatus.NotConnected -> stringResource(R.string.connectors_not_connected)
}

@Composable
private fun googleStatus(status: ConnectorStatus) {
    when (status) {
        is ConnectorStatus.Connected -> StatusPill(
            text = stringResource(R.string.connectors_status_connected),
            state = StatusState.Connected,
        )
        is ConnectorStatus.Connecting -> StatusPill(
            text = stringResource(R.string.connectors_status_connecting),
            state = StatusState.Connecting,
        )
        is ConnectorStatus.Expired -> StatusPill(
            text = stringResource(R.string.connectors_status_expired),
            state = StatusState.Warning,
        )
        is ConnectorStatus.Error -> StatusPill(
            text = stringResource(R.string.connectors_status_error),
            state = StatusState.Error,
        )
        ConnectorStatus.NotConnected -> StatusPill(
            text = stringResource(R.string.connectors_status_off),
            state = StatusState.Disconnected,
        )
    }
}
