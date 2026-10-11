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
import dev.flak.ai.ui.components.SettingsGroup
import dev.flak.ai.ui.components.SettingsRow
import androidx.compose.foundation.layout.Arrangement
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
        // The settings design system (SettingsKit): the same groups, rows and edges as Settings.
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = dev.flak.ai.ui.adaptive.adaptivePadding(dev.flak.ai.ui.adaptive.ContentWidth.Form, top = Tokens.Spacing.xs, bottom = Tokens.Spacing.block),
            verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm),
        ) {
            item {
                SettingsGroup(footer = stringResource(R.string.connectors_subtitle)) {
                    SettingsRow(
                        stringResource(R.string.connectors_google_title),
                        googleSubtitle(state.google),
                        icon = dev.flak.ai.ui.components.FlakIcons.person,
                        trailing = { googleStatus(state.google) },
                        onClick = openGoogle,
                    )
                }
            }
            item {
                SettingsGroup(stringResource(R.string.connectors_section_coming_soon)) {
                    SettingsRow(
                        stringResource(R.string.connectors_more_title),
                        stringResource(R.string.connectors_more_subtitle),
                        icon = dev.flak.ai.ui.components.FlakIcons.connectors,
                        enabled = false,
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
