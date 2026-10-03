@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.flak.ai.ui.connectors

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.flak.ai.R
import dev.flak.ai.domain.connectors.*
import dev.flak.ai.ui.components.ScreenTopBar
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class GoogleConnectorViewModel @Inject constructor(
    private val auth: GoogleAuth,
    private val registry: ConnectorsRegistry,
) : ViewModel() {
    val registryState = registry.state
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    init { registry.refresh() }
    fun connect() {
        if (busy.value) return
        viewModelScope.launch {
            busy.value = true; error.value = null
            try { auth.authorize() }
            catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (failure: Exception) { error.value = failure.message ?: failure.javaClass.simpleName }
            finally { busy.value = false; registry.refresh() }
        }
    }
    fun disconnect() = viewModelScope.launch {
        busy.value = true
        try { auth.disconnect() } finally { registry.refresh(); busy.value = false }
    }
}

@Composable
fun GoogleConnectorRoute(onBack: () -> Unit, openDrive: () -> Unit, openDocs: () -> Unit, openSheets: () -> Unit,
                         vm: GoogleConnectorViewModel = hiltViewModel()) {
    val snapshot by vm.registryState.collectAsState()
    val busy by vm.busy.collectAsState()
    val error by vm.error.collectAsState()
    val connected = snapshot.google is ConnectorStatus.Connected
    Scaffold(topBar = { ScreenTopBar(stringResource(R.string.connectors_google_title), onBack) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(if (connected) R.string.connectors_google_connected else R.string.connectors_google_not_connected), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.connectors_android_setup))
            Text(stringResource(R.string.connectors_help_body))
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("google-auth-error")) }
            Button(vm::connect, enabled = !busy, modifier = Modifier.testTag("google-connect")) {
                Text(stringResource(if (connected) R.string.connectors_reconnect else R.string.connectors_connect))
            }
            if (busy) CircularProgressIndicator()
            if (connected) {
                OutlinedButton(openDrive) { Text(stringResource(R.string.connectors_service_drive)) }
                OutlinedButton(openDocs) { Text(stringResource(R.string.connectors_service_docs)) }
                OutlinedButton(openSheets) { Text(stringResource(R.string.connectors_service_sheets)) }
                TextButton({ vm.disconnect() }, enabled = !busy) { Text(stringResource(R.string.connectors_disconnect)) }
            }
        }
    }
}
