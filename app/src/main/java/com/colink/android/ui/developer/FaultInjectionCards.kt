package com.colink.android.ui.developer

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Http
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colink.android.R
import com.colink.android.developer.DataCutFault
import com.colink.android.developer.DataCutTrigger
import com.colink.android.developer.DataRouteTarget
import com.colink.android.developer.DeveloperFaultState
import com.colink.android.developer.EnvelopeSendFault
import com.colink.android.developer.FaultRepeat
import com.colink.android.developer.NodeFaultMode
import com.colink.android.developer.ServerApiFault
import com.colink.android.developer.ServerFaultError
import com.colink.android.developer.TunnelNodeFault
import com.colink.android.developer.TunnelRestFault
import com.colink.android.developer.TunnelRestFaultError
import com.colink.android.developer.TunnelRestOperation
import com.colink.android.domain.model.Device
import com.colink.android.ui.components.BadgeChip
import com.colink.android.ui.components.CoLinkTextField
import com.colink.android.ui.components.ContentGroupItem
import com.colink.android.ui.components.ContentGroupSpacing

enum class DeveloperFaultTransport(val routeKey: String, val title: String) {
    Lan("lan", "LAN"),
    Cloud("cloud", "Cloud WS"),
    Tunnel("tunnel", "Tunnel"),
    Server("server", "Server API"),
    ;

    companion object {
        fun fromRoute(value: String?): DeveloperFaultTransport =
            entries.find { it.routeKey == value } ?: Lan
    }
}

private sealed interface ActiveFaultEditor {
    data object LanDisconnect : ActiveFaultEditor
    data class SendFailure(val lan: Boolean) : ActiveFaultEditor
    data class StreamCut(val target: DataRouteTarget) : ActiveFaultEditor
    data class BandwidthLimit(val target: DataRouteTarget) : ActiveFaultEditor
    data object TunnelRest : ActiveFaultEditor
    data object TunnelNode : ActiveFaultEditor
    data object ServerApi : ActiveFaultEditor
}

internal fun DeveloperFaultState.activeCountFor(transport: DeveloperFaultTransport): Int = when (transport) {
    DeveloperFaultTransport.Lan ->
        listOf(lanSend.remaining > 0, lanDataCut.armed, lanBandwidthKbps > 0).count { it }
    DeveloperFaultTransport.Cloud ->
        if (cloudSend.remaining > 0) 1 else 0
    DeveloperFaultTransport.Tunnel ->
        listOf(
            tunnelRest.remaining > 0,
            tunnelNode.remaining > 0,
            tunnelDataCut.armed,
            tunnelBandwidthKbps > 0,
        ).count { it }
    DeveloperFaultTransport.Server ->
        if (serverApi.remaining > 0) 1 else 0
}

@Composable
internal fun FaultHubRows(
    state: DeveloperFaultState,
    onOpenTransport: (String) -> Unit,
) {
    val entries = listOf(
        Triple(DeveloperFaultTransport.Lan, Icons.Default.Wifi, R.string.developer_fault_hub_lan_sub),
        Triple(DeveloperFaultTransport.Cloud, Icons.Default.CloudQueue, R.string.developer_fault_hub_cloud_sub),
        Triple(DeveloperFaultTransport.Tunnel, Icons.Default.Hub, R.string.developer_fault_hub_tunnel_sub),
        Triple(DeveloperFaultTransport.Server, Icons.Default.Dns, R.string.developer_fault_hub_server_sub),
    )

    entries.forEachIndexed { idx, (transport, icon, subtitleRes) ->
        val count = state.activeCountFor(transport)
        ContentGroupItem(
            isFirst = idx == 0,
            isLast = idx == entries.lastIndex,
        ) {
            DeveloperActionRow(
                icon = icon,
                title = transport.title,
                subtitle = stringResource(subtitleRes),
                iconTint = if (count > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                showChevron = true,
                trailing = {
                    BadgeChip(
                        text = if (count > 0) {
                            stringResource(R.string.developer_active_short, count)
                        } else {
                            stringResource(R.string.developer_fault_off)
                        },
                        containerColor = if (count > 0) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = if (count > 0) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                },
                onClick = { onOpenTransport(transport.routeKey) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeveloperFaultSubScreen(
    transport: DeveloperFaultTransport,
    onBack: () -> Unit,
    viewModel: DeveloperViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val faults by viewModel.faults.collectAsStateWithLifecycle()
    val devices by viewModel.devices.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    var activeEditor by remember { mutableStateOf<ActiveFaultEditor?>(null) }

    val activeCount = faults.activeCountFor(transport)

    LaunchedEffect(message) {
        val current = message ?: return@LaunchedEffect
        Toast.makeText(context, current, Toast.LENGTH_SHORT).show()
        viewModel.clearMessage()
    }

    val scopeRes = when (transport) {
        DeveloperFaultTransport.Lan -> R.string.developer_lan_desc
        DeveloperFaultTransport.Cloud -> R.string.developer_cloud_desc
        DeveloperFaultTransport.Tunnel -> R.string.developer_tunnel_desc
        DeveloperFaultTransport.Server -> R.string.developer_server_desc
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = transport.title,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (activeCount == 0) {
                                stringResource(R.string.developer_fault_all_off)
                            } else {
                                stringResource(R.string.developer_active_short, activeCount)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (activeCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back_desc),
                        )
                    }
                },
                actions = {
                    TextButton(
                        enabled = activeCount > 0,
                        onClick = { resetTransportFaults(transport, faults, viewModel) },
                    ) {
                        Text(stringResource(R.string.developer_reset_section))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .navigationBarsPadding(),
            ) {
                DeveloperScopeBanner(
                    description = stringResource(scopeRes),
                    modifier = Modifier.padding(top = 4.dp, bottom = ContentGroupSpacing),
                )

                DeveloperSectionHeader(title = stringResource(R.string.developer_fault_injection))

                when (transport) {
                    DeveloperFaultTransport.Lan -> LanFaultRows(
                        state = faults,
                        onOpenEditor = { activeEditor = it },
                    )
                    DeveloperFaultTransport.Cloud -> CloudFaultRows(
                        state = faults,
                        onDisconnect = { viewModel.disconnect(lan = false, deviceId = null) },
                        onOpenSendFault = { activeEditor = ActiveFaultEditor.SendFailure(lan = false) },
                    )
                    DeveloperFaultTransport.Tunnel -> TunnelFaultRows(
                        state = faults,
                        onOpenEditor = { activeEditor = it },
                    )
                    DeveloperFaultTransport.Server -> ServerFaultRows(
                        state = faults,
                        onOpenEditor = { activeEditor = ActiveFaultEditor.ServerApi },
                    )
                }

                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    }

    FaultEditorSheetHost(
        editor = activeEditor,
        state = faults,
        devices = devices,
        vm = viewModel,
        onDismiss = { activeEditor = null },
    )
}

private fun resetTransportFaults(
    transport: DeveloperFaultTransport,
    faults: DeveloperFaultState,
    vm: DeveloperViewModel,
) {
    when (transport) {
        DeveloperFaultTransport.Lan -> {
            vm.setSendFailure(true, EnvelopeSendFault())
            vm.setDataCutFault(
                DataRouteTarget.Lan,
                faults.lanDataCut.trigger,
                0L,
                faults.lanDataCut.repeat,
                false,
            )
            vm.setBandwidthKbps(DataRouteTarget.Lan, 0)
        }
        DeveloperFaultTransport.Cloud -> {
            vm.setSendFailure(false, EnvelopeSendFault())
        }
        DeveloperFaultTransport.Tunnel -> {
            vm.setTunnelRestFault(faults.tunnelRest.operation, faults.tunnelRest.error, 0)
            vm.setTunnelNode(TunnelNodeFault())
            vm.setDataCutFault(
                DataRouteTarget.Tunnel,
                faults.tunnelDataCut.trigger,
                0L,
                faults.tunnelDataCut.repeat,
                false,
            )
            vm.setBandwidthKbps(DataRouteTarget.Tunnel, 0)
        }
        DeveloperFaultTransport.Server -> {
            vm.setServerApi(ServerApiFault())
        }
    }
}

@Composable
private fun LanFaultRows(
    state: DeveloperFaultState,
    onOpenEditor: (ActiveFaultEditor) -> Unit,
) {
    ContentGroupItem(isFirst = true, isLast = false) {
        DeveloperActionRow(
            icon = Icons.Default.LinkOff,
            title = stringResource(R.string.developer_disconnect_now),
            subtitle = stringResource(R.string.developer_disconnect_lan_subtitle),
            showChevron = true,
            onClick = { onOpenEditor(ActiveFaultEditor.LanDisconnect) },
        )
    }
    ContentGroupItem(isFirst = false, isLast = false) {
        DeveloperActionRow(
            icon = Icons.Default.ErrorOutline,
            title = stringResource(R.string.developer_send_failure),
            subtitle = sendFaultSummary(state.lanSend),
            badge = {
                DeveloperFaultStatusChip(
                    armed = state.lanSend.remaining > 0,
                    fired = state.lanSend.fired,
                    remaining = state.lanSend.remaining,
                )
            },
            showChevron = true,
            iconTint = if (state.lanSend.remaining > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            onClick = { onOpenEditor(ActiveFaultEditor.SendFailure(lan = true)) },
        )
    }
    ContentGroupItem(isFirst = false, isLast = false) {
        val cut = state.cut(DataRouteTarget.Lan)
        DeveloperActionRow(
            icon = Icons.Default.ContentCut,
            title = stringResource(R.string.developer_stream_cut),
            subtitle = streamCutSummary(cut),
            badge = {
                DeveloperFaultStatusChip(
                    armed = cut.armed,
                    fired = cut.fired,
                )
            },
            showChevron = true,
            iconTint = if (cut.armed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            onClick = { onOpenEditor(ActiveFaultEditor.StreamCut(DataRouteTarget.Lan)) },
        )
    }
    ContentGroupItem(isFirst = false, isLast = true) {
        val kbps = state.lanBandwidthKbps
        DeveloperActionRow(
            icon = Icons.Default.Speed,
            title = stringResource(R.string.developer_fault_bandwidth),
            subtitle = stringResource(R.string.developer_fault_bandwidth_subtitle),
            badge = {
                DeveloperFaultStatusChip(
                    armed = kbps > 0,
                    fired = null,
                    activeLabel = if (kbps > 0) stringResource(R.string.developer_bandwidth_active, kbps) else null,
                )
            },
            showChevron = true,
            iconTint = if (kbps > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            onClick = { onOpenEditor(ActiveFaultEditor.BandwidthLimit(DataRouteTarget.Lan)) },
        )
    }
}

@Composable
private fun CloudFaultRows(
    state: DeveloperFaultState,
    onDisconnect: () -> Unit,
    onOpenSendFault: () -> Unit,
) {
    ContentGroupItem(isFirst = true, isLast = false) {
        DeveloperActionRow(
            icon = Icons.Default.CloudOff,
            title = stringResource(R.string.developer_disconnect_now),
            subtitle = stringResource(R.string.developer_disconnect_cloud_subtitle),
            onClick = onDisconnect,
        )
    }
    ContentGroupItem(isFirst = false, isLast = true) {
        DeveloperActionRow(
            icon = Icons.Default.ErrorOutline,
            title = stringResource(R.string.developer_send_failure),
            subtitle = sendFaultSummary(state.cloudSend),
            badge = {
                DeveloperFaultStatusChip(
                    armed = state.cloudSend.remaining > 0,
                    fired = state.cloudSend.fired,
                    remaining = state.cloudSend.remaining,
                )
            },
            showChevron = true,
            iconTint = if (state.cloudSend.remaining > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            onClick = onOpenSendFault,
        )
    }
}

@Composable
private fun TunnelFaultRows(
    state: DeveloperFaultState,
    onOpenEditor: (ActiveFaultEditor) -> Unit,
) {
    ContentGroupItem(isFirst = true, isLast = false) {
        DeveloperActionRow(
            icon = Icons.Default.Http,
            title = stringResource(R.string.developer_fault_tunnel_rest),
            subtitle = tunnelRestSummary(state.tunnelRest),
            badge = {
                DeveloperFaultStatusChip(
                    armed = state.tunnelRest.remaining > 0,
                    fired = state.tunnelRest.fired,
                    remaining = state.tunnelRest.remaining,
                )
            },
            showChevron = true,
            iconTint = if (state.tunnelRest.remaining > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            onClick = { onOpenEditor(ActiveFaultEditor.TunnelRest) },
        )
    }
    ContentGroupItem(isFirst = false, isLast = false) {
        DeveloperActionRow(
            icon = Icons.Default.Hub,
            title = stringResource(R.string.developer_node_fault),
            subtitle = tunnelNodeSummary(state.tunnelNode),
            badge = {
                DeveloperFaultStatusChip(
                    armed = state.tunnelNode.remaining > 0,
                    fired = state.tunnelNode.fired,
                    remaining = state.tunnelNode.remaining,
                )
            },
            showChevron = true,
            iconTint = if (state.tunnelNode.remaining > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            onClick = { onOpenEditor(ActiveFaultEditor.TunnelNode) },
        )
    }
    ContentGroupItem(isFirst = false, isLast = false) {
        val cut = state.cut(DataRouteTarget.Tunnel)
        DeveloperActionRow(
            icon = Icons.Default.ContentCut,
            title = stringResource(R.string.developer_stream_cut),
            subtitle = streamCutSummary(cut),
            badge = {
                DeveloperFaultStatusChip(
                    armed = cut.armed,
                    fired = cut.fired,
                )
            },
            showChevron = true,
            iconTint = if (cut.armed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            onClick = { onOpenEditor(ActiveFaultEditor.StreamCut(DataRouteTarget.Tunnel)) },
        )
    }
    ContentGroupItem(isFirst = false, isLast = true) {
        val kbps = state.tunnelBandwidthKbps
        DeveloperActionRow(
            icon = Icons.Default.Speed,
            title = stringResource(R.string.developer_fault_bandwidth),
            subtitle = stringResource(R.string.developer_fault_bandwidth_subtitle),
            badge = {
                DeveloperFaultStatusChip(
                    armed = kbps > 0,
                    fired = null,
                    activeLabel = if (kbps > 0) stringResource(R.string.developer_bandwidth_active, kbps) else null,
                )
            },
            showChevron = true,
            iconTint = if (kbps > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            onClick = { onOpenEditor(ActiveFaultEditor.BandwidthLimit(DataRouteTarget.Tunnel)) },
        )
    }
}

@Composable
private fun ServerFaultRows(
    state: DeveloperFaultState,
    onOpenEditor: () -> Unit,
) {
    ContentGroupItem(isFirst = true, isLast = true) {
        DeveloperActionRow(
            icon = Icons.Default.Dns,
            title = stringResource(R.string.developer_server_api_fault),
            subtitle = serverApiSummary(state.serverApi),
            badge = {
                DeveloperFaultStatusChip(
                    armed = state.serverApi.remaining > 0,
                    fired = state.serverApi.fired,
                    remaining = state.serverApi.remaining,
                )
            },
            showChevron = true,
            iconTint = if (state.serverApi.remaining > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            onClick = onOpenEditor,
        )
    }
}

@Composable
private fun FaultEditorSheetHost(
    editor: ActiveFaultEditor?,
    state: DeveloperFaultState,
    devices: List<Device>,
    vm: DeveloperViewModel,
    onDismiss: () -> Unit,
) {
    when (editor) {
        ActiveFaultEditor.LanDisconnect -> LanDisconnectDialog(
            devices = devices,
            onDisconnect = { deviceId ->
                vm.disconnect(lan = true, deviceId = deviceId)
                onDismiss()
            },
            onDismiss = onDismiss,
        )
        is ActiveFaultEditor.SendFailure -> SendFaultSheet(
            title = "${if (editor.lan) "LAN" else "Cloud WS"} · ${stringResource(R.string.developer_send_failure)}",
            fault = if (editor.lan) state.lanSend else state.cloudSend,
            onSave = { next ->
                vm.setSendFailure(editor.lan, next)
                onDismiss()
            },
            onDismiss = onDismiss,
        )
        is ActiveFaultEditor.StreamCut -> StreamCutFaultSheet(
            title = "${if (editor.target == DataRouteTarget.Lan) "LAN" else "Tunnel"} · ${stringResource(R.string.developer_stream_cut)}",
            fault = state.cut(editor.target),
            onEnable = { trigger, threshold, repeat ->
                vm.setDataCutFault(editor.target, trigger, threshold, repeat, true)
                onDismiss()
            },
            onDisable = { trigger, repeat ->
                vm.setDataCutFault(editor.target, trigger, 0L, repeat, false)
                onDismiss()
            },
            onDismiss = onDismiss,
        )
        is ActiveFaultEditor.BandwidthLimit -> BandwidthLimitDialog(
            title = "${if (editor.target == DataRouteTarget.Lan) "LAN" else "Tunnel"} · ${stringResource(R.string.developer_fault_bandwidth)}",
            currentKbps = state.bandwidth(editor.target),
            onSave = { kbps ->
                vm.setBandwidthKbps(editor.target, kbps)
                onDismiss()
            },
            onDismiss = onDismiss,
        )
        ActiveFaultEditor.TunnelRest -> TunnelRestFaultSheet(
            fault = state.tunnelRest,
            onSave = { op, err, count ->
                vm.setTunnelRestFault(op, err, count)
                onDismiss()
            },
            onDismiss = onDismiss,
        )
        ActiveFaultEditor.TunnelNode -> TunnelNodeFaultSheet(
            fault = state.tunnelNode,
            onSave = { next ->
                vm.setTunnelNode(next)
                onDismiss()
            },
            onDismiss = onDismiss,
        )
        ActiveFaultEditor.ServerApi -> ServerApiFaultSheet(
            fault = state.serverApi,
            onSave = { next ->
                vm.setServerApi(next)
                onDismiss()
            },
            onDismiss = onDismiss,
        )
        null -> Unit
    }
}

@Composable
private fun sendFaultSummary(fault: EnvelopeSendFault): String {
    if (fault.remaining <= 0 && fault.fired == 0) {
        return stringResource(R.string.developer_send_failure_subtitle)
    }
    val prefixLabel = fault.prefix.ifBlank { stringResource(R.string.developer_all_prefixes) }
    return stringResource(R.string.developer_send_failure_armed, prefixLabel, fault.remaining, fault.fired)
}

@Composable
private fun streamCutSummary(fault: DataCutFault): String {
    if (!fault.armed && fault.fired == 0) {
        return stringResource(R.string.developer_stream_cut_subtitle)
    }
    val repeat = faultRepeatLabel(fault.repeat)
    return if (fault.trigger == DataCutTrigger.Bytes) {
        stringResource(R.string.developer_stream_cut_bytes_summary, (fault.threshold / (1024L * 1024L)).toInt(), repeat, fault.fired)
    } else {
        stringResource(R.string.developer_stream_cut_seconds_summary, fault.threshold.toInt(), repeat, fault.fired)
    }
}

@Composable
private fun tunnelRestSummary(fault: TunnelRestFault): String {
    if (fault.remaining <= 0 && fault.fired == 0) {
        return stringResource(R.string.developer_tunnel_rest_subtitle)
    }
    return "${tunnelOperationLabel(fault.operation)} · ${restFaultLabel(fault.error)}"
}

@Composable
private fun tunnelNodeSummary(fault: TunnelNodeFault): String {
    if (fault.remaining <= 0 && fault.fired == 0) {
        return stringResource(R.string.developer_node_fault_subtitle)
    }
    val modeLabel = stringResource(if (fault.mode == NodeFaultMode.Connect) R.string.developer_node_connect else R.string.developer_node_close)
    return if (fault.mode == NodeFaultMode.CloseAfterPairing) "$modeLabel (${fault.closeCode})" else modeLabel
}

@Composable
private fun serverApiSummary(fault: ServerApiFault): String {
    if (fault.remaining <= 0 && fault.fired == 0) {
        return stringResource(R.string.developer_server_api_subtitle)
    }
    val err = if (fault.error == ServerFaultError.CoLinkCode) {
        "${serverErrorLabel(fault.error)} (${fault.code})"
    } else {
        serverErrorLabel(fault.error)
    }
    return "${fault.prefix.ifBlank { "/api/" }} · $err"
}

@Composable
private fun LanDisconnectDialog(
    devices: List<Device>,
    onDisconnect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedDeviceId by remember { mutableStateOf<String?>(null) }
    val options: List<String?> = listOf(null) + devices.map { it.deviceId }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        icon = {
            Icon(
                imageVector = Icons.Default.LinkOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = {
            Text(stringResource(R.string.developer_disconnect), style = MaterialTheme.typography.headlineSmall)
        },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp),
            ) {
                itemsIndexed(options) { index, deviceId ->
                    val label = if (deviceId == null) {
                        stringResource(R.string.developer_traffic_all_peers)
                    } else {
                        devices.find { it.deviceId == deviceId }?.name?.ifBlank { deviceId.take(8) } ?: deviceId.take(8)
                    }
                    DeveloperRadioOptionItem<String?>(
                        selected = selectedDeviceId == deviceId,
                        title = label,
                        isFirst = index == 0,
                        isLast = index == options.lastIndex,
                        onClick = { selectedDeviceId = deviceId },
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onDisconnect(selectedDeviceId) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Text(stringResource(R.string.developer_disconnect_now))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel_btn))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SendFaultSheet(
    title: String,
    fault: EnvelopeSendFault,
    onSave: (EnvelopeSendFault) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var prefix by remember(fault) { mutableStateOf(fault.prefix) }
    var countText by remember(fault) { mutableStateOf(fault.remaining.coerceAtLeast(1).toString()) }
    val prefixPresets = remember { listOf("", "message.v1.", "file.v4.", "terminal.v1.", "camera.v1.") }
    val countPresets = remember { listOf(1, 3, 5, 10) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            DeveloperFaultStatusChip(
                armed = fault.remaining > 0,
                fired = fault.fired,
                remaining = fault.remaining,
            )

            CoLinkTextField(
                value = prefix,
                onValueChange = { prefix = it },
                label = { Text(stringResource(R.string.developer_type_prefix)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            DeveloperPresetChips(
                options = prefixPresets,
                selected = prefixPresets.find { it == prefix },
                label = { if (it.isEmpty()) stringResource(R.string.developer_all_prefixes) else it },
                onSelect = { prefix = it },
            )

            CoLinkTextField(
                value = countText,
                onValueChange = { next -> if (next.all(Char::isDigit)) countText = next },
                label = { Text(stringResource(R.string.developer_fault_count)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            DeveloperPresetChips(
                options = countPresets,
                selected = countText.toIntOrNull()?.takeIf { it in countPresets },
                label = { it.toString() },
                onSelect = { countText = it.toString() },
            )

            DeveloperSheetActions(
                primaryLabel = stringResource(if (fault.remaining > 0) R.string.developer_fault_update else R.string.developer_fault_enable),
                showDisable = fault.remaining > 0 || fault.fired > 0,
                onDisable = { onSave(EnvelopeSendFault()) },
                onCancel = onDismiss,
                onPrimary = {
                    val count = countText.toIntOrNull()?.coerceAtLeast(1) ?: 1
                    onSave(EnvelopeSendFault(prefix.trim(), count))
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StreamCutFaultSheet(
    title: String,
    fault: DataCutFault,
    onEnable: (DataCutTrigger, Long, FaultRepeat) -> Unit,
    onDisable: (DataCutTrigger, FaultRepeat) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var trigger by remember(fault) { mutableStateOf(fault.trigger) }
    val initialThreshold = remember(fault) {
        if (fault.threshold > 0L) {
            if (fault.trigger == DataCutTrigger.Bytes) {
                (fault.threshold / (1024L * 1024L)).coerceAtLeast(1L).toString()
            } else {
                fault.threshold.toString()
            }
        } else {
            "5"
        }
    }
    var thresholdText by remember(fault) { mutableStateOf(initialThreshold) }
    var repeat by remember(fault) { mutableStateOf(fault.repeat) }
    val presets = remember { listOf(1, 5, 10, 30) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            DeveloperFaultStatusChip(armed = fault.armed, fired = fault.fired)

            Text(stringResource(R.string.developer_fault_trigger), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            DeveloperOptionStrip(
                options = DataCutTrigger.entries,
                selected = trigger,
                optionLabel = { dataCutTriggerLabel(it) },
                onSelect = { trigger = it },
                surfaceColor = MaterialTheme.colorScheme.surfaceContainer,
            )

            CoLinkTextField(
                value = thresholdText,
                onValueChange = { next -> if (next.all(Char::isDigit)) thresholdText = next },
                label = {
                    Text(
                        stringResource(
                            if (trigger == DataCutTrigger.Bytes) R.string.developer_fault_threshold_mb else R.string.developer_fault_threshold_seconds,
                        ),
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            DeveloperPresetChips(
                options = presets,
                selected = thresholdText.toIntOrNull()?.takeIf { it in presets },
                label = { if (trigger == DataCutTrigger.Bytes) "$it MB" else "${it}s" },
                onSelect = { thresholdText = it.toString() },
            )

            Text(stringResource(R.string.developer_fault_repeat), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            DeveloperOptionStrip(
                options = FaultRepeat.entries,
                selected = repeat,
                optionLabel = { faultRepeatLabel(it) },
                onSelect = { repeat = it },
                surfaceColor = MaterialTheme.colorScheme.surfaceContainer,
            )

            DeveloperSheetActions(
                primaryLabel = stringResource(if (fault.armed) R.string.developer_fault_update else R.string.developer_fault_enable),
                showDisable = fault.armed || fault.fired > 0,
                onDisable = { onDisable(trigger, repeat) },
                onCancel = onDismiss,
                onPrimary = {
                    val multiplier = if (trigger == DataCutTrigger.Bytes) 1024L * 1024L else 1L
                    val raw = thresholdText.toLongOrNull()?.coerceIn(1L, Long.MAX_VALUE / multiplier) ?: 5L
                    onEnable(trigger, raw * multiplier, repeat)
                },
            )
        }
    }
}

@Composable
private fun BandwidthLimitDialog(
    title: String,
    currentKbps: Int,
    onSave: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val presets = remember { listOf(0, 128, 1024, 10240) }
    var kbpsText by remember(currentKbps) { mutableStateOf(if (currentKbps > 0) currentKbps.toString() else "1024") }
    var useCustom by remember(currentKbps) { mutableStateOf(currentKbps !in presets) }
    var selectedPreset by remember(currentKbps) { mutableStateOf(currentKbps.takeIf { it in presets }) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        icon = {
            Icon(
                imageVector = Icons.Default.Speed,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
                Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)) {
                    presets.forEachIndexed { idx, preset ->
                        DeveloperRadioOptionItem<Int>(
                            selected = !useCustom && selectedPreset == preset,
                            title = if (preset == 0) {
                                stringResource(R.string.developer_bandwidth_unlimited)
                            } else {
                                stringResource(R.string.developer_bandwidth_active, preset)
                            },
                            isFirst = idx == 0,
                            isLast = false,
                            onClick = {
                                useCustom = false
                                selectedPreset = preset
                                kbpsText = preset.toString()
                            },
                        )
                    }
                    DeveloperRadioOptionItem<Boolean>(
                        selected = useCustom,
                        title = stringResource(R.string.developer_fault_custom),
                        isFirst = false,
                        isLast = true,
                        onClick = { useCustom = true },
                    )
                }
                if (useCustom) {
                    CoLinkTextField(
                        value = kbpsText,
                        onValueChange = { next -> if (next.all(Char::isDigit)) kbpsText = next },
                        label = { Text(stringResource(R.string.developer_fault_bandwidth_kbps)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val target = if (useCustom) {
                    kbpsText.toIntOrNull()?.coerceAtLeast(0) ?: 0
                } else {
                    selectedPreset ?: 0
                }
                onSave(target)
            }) {
                Text(stringResource(R.string.save_btn))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel_btn))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TunnelRestFaultSheet(
    fault: TunnelRestFault,
    onSave: (TunnelRestOperation, TunnelRestFaultError, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var operation by remember(fault) { mutableStateOf(fault.operation) }
    var error by remember(fault) { mutableStateOf(fault.error) }
    var countText by remember(fault) { mutableStateOf(fault.remaining.coerceAtLeast(1).toString()) }
    val countPresets = remember { listOf(1, 3, 5, 10) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "Tunnel · ${stringResource(R.string.developer_fault_tunnel_rest)}",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            DeveloperFaultStatusChip(
                armed = fault.remaining > 0,
                fired = fault.fired,
                remaining = fault.remaining,
            )

            Text(stringResource(R.string.developer_fault_operation), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            DeveloperPresetChips(
                options = TunnelRestOperation.entries,
                selected = operation,
                label = { tunnelOperationLabel(it) },
                onSelect = { operation = it },
            )

            Text(stringResource(R.string.developer_fault_error), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)) {
                TunnelRestFaultError.entries.forEachIndexed { idx, option ->
                    DeveloperRadioOptionItem<TunnelRestFaultError>(
                        selected = error == option,
                        title = restFaultLabel(option),
                        isFirst = idx == 0,
                        isLast = idx == TunnelRestFaultError.entries.lastIndex,
                        unselectedColor = MaterialTheme.colorScheme.surfaceContainer,
                        onClick = { error = option },
                    )
                }
            }

            CoLinkTextField(
                value = countText,
                onValueChange = { next -> if (next.all(Char::isDigit)) countText = next },
                label = { Text(stringResource(R.string.developer_fault_count)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            DeveloperPresetChips(
                options = countPresets,
                selected = countText.toIntOrNull()?.takeIf { it in countPresets },
                label = { it.toString() },
                onSelect = { countText = it.toString() },
            )

            DeveloperSheetActions(
                primaryLabel = stringResource(if (fault.remaining > 0) R.string.developer_fault_update else R.string.developer_fault_enable),
                showDisable = fault.remaining > 0 || fault.fired > 0,
                onDisable = { onSave(operation, error, 0) },
                onCancel = onDismiss,
                onPrimary = {
                    val count = countText.toIntOrNull()?.coerceAtLeast(1) ?: 1
                    onSave(operation, error, count)
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TunnelNodeFaultSheet(
    fault: TunnelNodeFault,
    onSave: (TunnelNodeFault) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var mode by remember(fault) { mutableStateOf(fault.mode) }
    var closeCode by remember(fault) { mutableStateOf(fault.closeCode) }
    var countText by remember(fault) { mutableStateOf(fault.remaining.coerceAtLeast(1).toString()) }
    val closeCodes = remember { listOf(1000, 1003, 1008, 1009) + (4001..4009).toList() }
    val countPresets = remember { listOf(1, 3, 5, 10) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "Tunnel · ${stringResource(R.string.developer_node_fault)}",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            DeveloperFaultStatusChip(
                armed = fault.remaining > 0,
                fired = fault.fired,
                remaining = fault.remaining,
            )

            Text(stringResource(R.string.developer_fault_error), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            DeveloperOptionStrip(
                options = NodeFaultMode.entries,
                selected = mode,
                optionLabel = {
                    stringResource(if (it == NodeFaultMode.Connect) R.string.developer_node_connect else R.string.developer_node_close)
                },
                onSelect = { mode = it },
                surfaceColor = MaterialTheme.colorScheme.surfaceContainer,
            )

            if (mode == NodeFaultMode.CloseAfterPairing) {
                Text(stringResource(R.string.developer_close_code), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                DeveloperPresetChips(
                    options = closeCodes,
                    selected = closeCode,
                    label = { it.toString() },
                    onSelect = { closeCode = it },
                )
            }

            CoLinkTextField(
                value = countText,
                onValueChange = { next -> if (next.all(Char::isDigit)) countText = next },
                label = { Text(stringResource(R.string.developer_fault_count)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            DeveloperPresetChips(
                options = countPresets,
                selected = countText.toIntOrNull()?.takeIf { it in countPresets },
                label = { it.toString() },
                onSelect = { countText = it.toString() },
            )

            DeveloperSheetActions(
                primaryLabel = stringResource(if (fault.remaining > 0) R.string.developer_fault_update else R.string.developer_fault_enable),
                showDisable = fault.remaining > 0 || fault.fired > 0,
                onDisable = { onSave(TunnelNodeFault()) },
                onCancel = onDismiss,
                onPrimary = {
                    val count = countText.toIntOrNull()?.coerceAtLeast(1) ?: 1
                    onSave(TunnelNodeFault(mode, closeCode, count))
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServerApiFaultSheet(
    fault: ServerApiFault,
    onSave: (ServerApiFault) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var prefix by remember(fault) { mutableStateOf(fault.prefix) }
    var error by remember(fault) { mutableStateOf(fault.error) }
    var codeText by remember(fault) { mutableStateOf(fault.code.toString()) }
    var countText by remember(fault) { mutableStateOf(fault.remaining.coerceAtLeast(1).toString()) }
    val pathPresets = remember { listOf("/api/", "/api/v1/auth", "/api/v1/devices", "/api/v1/notes", "/api/v1/update") }
    val countPresets = remember { listOf(1, 3, 5, 10) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "Server API · ${stringResource(R.string.developer_server_api_fault)}",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            DeveloperFaultStatusChip(
                armed = fault.remaining > 0,
                fired = fault.fired,
                remaining = fault.remaining,
            )

            CoLinkTextField(
                value = prefix,
                onValueChange = { prefix = it },
                label = { Text(stringResource(R.string.developer_path_prefix)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            DeveloperPresetChips(
                options = pathPresets,
                selected = pathPresets.find { it == prefix },
                label = { it },
                onSelect = { prefix = it },
            )

            Text(stringResource(R.string.developer_fault_error), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)) {
                ServerFaultError.entries.forEachIndexed { idx, option ->
                    DeveloperRadioOptionItem<ServerFaultError>(
                        selected = error == option,
                        title = serverErrorLabel(option),
                        isFirst = idx == 0,
                        isLast = idx == ServerFaultError.entries.lastIndex,
                        unselectedColor = MaterialTheme.colorScheme.surfaceContainer,
                        onClick = { error = option },
                    )
                }
            }

            if (error == ServerFaultError.CoLinkCode) {
                CoLinkTextField(
                    value = codeText,
                    onValueChange = { next -> if (next.all(Char::isDigit)) codeText = next },
                    label = { Text(stringResource(R.string.developer_fault_code_number)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            CoLinkTextField(
                value = countText,
                onValueChange = { next -> if (next.all(Char::isDigit)) countText = next },
                label = { Text(stringResource(R.string.developer_fault_count)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            DeveloperPresetChips(
                options = countPresets,
                selected = countText.toIntOrNull()?.takeIf { it in countPresets },
                label = { it.toString() },
                onSelect = { countText = it.toString() },
            )

            DeveloperSheetActions(
                primaryLabel = stringResource(if (fault.remaining > 0) R.string.developer_fault_update else R.string.developer_fault_enable),
                showDisable = fault.remaining > 0 || fault.fired > 0,
                onDisable = { onSave(ServerApiFault()) },
                onCancel = onDismiss,
                onPrimary = {
                    val safePrefix = prefix.trim().ifEmpty { "/api/" }
                    val safeCode = codeText.toIntOrNull() ?: 3001
                    val count = countText.toIntOrNull()?.coerceAtLeast(1) ?: 1
                    onSave(ServerApiFault(safePrefix, error, safeCode, count))
                },
            )
        }
    }
}
