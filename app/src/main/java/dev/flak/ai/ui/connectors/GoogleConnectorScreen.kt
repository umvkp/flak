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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.flak.ai.R
import dev.flak.ai.ui.components.SettingsAction
import dev.flak.ai.ui.components.SettingsFooter
import dev.flak.ai.ui.components.SettingsGroup
import dev.flak.ai.ui.components.SettingsRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.foundation.layout.size
import dev.flak.ai.domain.connectors.*
import dev.flak.ai.ui.components.ScreenTopBar
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class GoogleConnectorViewModel @Inject constructor(
    private val auth: GoogleAuth,
    private val registry: ConnectorsRegistry,
    private val prefs: dev.flak.ai.data.Preferences,
) : ViewModel() {
    /** CONFIRM-01: a new Doc or spreadsheet is previewed before it is created (default on); changes to existing ones always are. */
    val confirmNew = prefs.values.map { it[GoogleSheetsTools.CONFIRM_NEW_KEY] != "false" }.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, true)
    fun setConfirmNew(on: Boolean) = viewModelScope.launch { prefs.set(GoogleSheetsTools.CONFIRM_NEW_KEY, on.toString()) }
    val registryState = registry.state
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    /** What Google Cloud's Android OAuth client must name, read from this build (GOOGLE-01). */
    val setupIds = auth.signingSha1()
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
    val snapshot by vm.registryState.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val confirmNew by vm.confirmNew.collectAsStateWithLifecycle()
    val connected = snapshot.google is ConnectorStatus.Connected
    Scaffold(topBar = { ScreenTopBar(stringResource(R.string.connectors_google_title), onBack) }) { padding ->
        // The settings design system (SettingsKit): status and commands as rows in groups.
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(dev.flak.ai.ui.adaptive.adaptivePadding(dev.flak.ai.ui.adaptive.ContentWidth.Form, top = 4.dp, bottom = 24.dp)),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsGroup(footer = stringResource(R.string.connectors_android_setup)) {
                SettingsRow(stringResource(R.string.connectors_google_title), stringResource(if (connected) R.string.connectors_google_connected else R.string.connectors_google_not_connected),
                    icon = dev.flak.ai.ui.components.FlakIcons.person, trailing = { if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) })
                SettingsAction(stringResource(if (connected) R.string.connectors_reconnect else R.string.connectors_connect), dev.flak.ai.ui.components.FlakIcons.link, enabled = !busy, modifier = Modifier.testTag("google-connect"), onClick = vm::connect)
                if (connected) SettingsAction(stringResource(R.string.connectors_disconnect), dev.flak.ai.ui.components.FlakIcons.unlink, destructive = true, enabled = !busy) { vm.disconnect() }
            }
            error?.let { SettingsFooter(it, Modifier.testTag("google-auth-error"), color = MaterialTheme.colorScheme.error) }
            androidx.compose.foundation.text.selection.SelectionContainer {
                SettingsFooter(stringResource(R.string.connectors_setup_ids, androidx.compose.ui.platform.LocalContext.current.packageName, vm.setupIds), Modifier.testTag("google-setup-ids"))
            }
            if (connected)
                SettingsGroup(stringResource(R.string.connectors_services)) {
                    SettingsRow(stringResource(R.string.connectors_service_drive), icon = dev.flak.ai.ui.components.FlakIcons.folder, onClick = openDrive)
                    SettingsRow(stringResource(R.string.connectors_service_docs), icon = dev.flak.ai.ui.components.FlakIcons.document, onClick = openDocs)
                    SettingsRow(stringResource(R.string.connectors_service_sheets), icon = dev.flak.ai.ui.components.FlakIcons.table, onClick = openSheets)
                }
            if (connected)
                SettingsGroup(footer = stringResource(R.string.connectors_confirm_new_hint)) {
                    dev.flak.ai.ui.components.SettingsSwitch(stringResource(R.string.connectors_confirm_new), checked = confirmNew, modifier = Modifier.testTag("google-confirm-new")) { vm.setConfirmNew(it) }
                }
            SettingsFooter(stringResource(R.string.connectors_help_body))
        }
    }
}
