package com.colink.android.ui.developer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colink.android.R
import com.colink.android.developer.DeveloperRouteOverrides
import com.colink.android.developer.DeveloperRoutePlane
import com.colink.android.developer.FileV4RouteOverride
import com.colink.android.developer.MessageRouteOverride
import com.colink.android.domain.model.Device
import com.colink.android.ui.components.BadgeChip
import com.colink.android.ui.components.ContentGroupItem
import com.colink.android.ui.components.ContentGroupSpacing
import com.colink.android.ui.components.EmptyState

@Composable
internal fun RoutingHubRows(
    routes: DeveloperRouteOverrides,
    onOpenPlane: (DeveloperRoutePlane) -> Unit,
) {
    val msgOverrideCount = routes.messageDevices.size
    val msgHasChange = routes.globalMessages != MessageRouteOverride.Auto || msgOverrideCount > 0
    val msgDefaultLabel = messageRouteLabel(routes.globalMessages)
    ContentGroupItem(isFirst = true, isLast = false) {
        DeveloperActionRow(
            icon = Icons.AutoMirrored.Filled.CompareArrows,
            title = stringResource(R.string.developer_envelopes_title),
            subtitle = if (msgOverrideCount > 0) {
                stringResource(R.string.developer_route_summary_with_overrides, msgDefaultLabel, msgOverrideCount)
            } else {
                stringResource(R.string.developer_route_summary_default, msgDefaultLabel)
            },
            showChevron = true,
            trailing = {
                BadgeChip(
                    text = msgDefaultLabel,
                    containerColor = if (msgHasChange) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = if (msgHasChange) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            onClick = { onOpenPlane(DeveloperRoutePlane.Messages) },
        )
    }

    val fileOverrideCount = routes.fileDevices.size
    val fileHasChange = routes.globalFiles != FileV4RouteOverride.Auto || fileOverrideCount > 0
    val fileDefaultLabel = fileRouteLabel(routes.globalFiles)
    ContentGroupItem(isFirst = false, isLast = true) {
        DeveloperActionRow(
            icon = Icons.Default.FolderOpen,
            title = stringResource(R.string.developer_file_data_title),
            subtitle = if (fileOverrideCount > 0) {
                stringResource(R.string.developer_route_summary_with_overrides, fileDefaultLabel, fileOverrideCount)
            } else {
                stringResource(R.string.developer_route_summary_default, fileDefaultLabel)
            },
            showChevron = true,
            trailing = {
                BadgeChip(
                    text = fileDefaultLabel,
                    containerColor = if (fileHasChange) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = if (fileHasChange) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            onClick = { onOpenPlane(DeveloperRoutePlane.Files) },
        )
    }
}

@Composable
fun DeveloperRoutingSubScreen(
    plane: DeveloperRoutePlane,
    onBack: () -> Unit,
    viewModel: DeveloperViewModel = hiltViewModel(),
) {
    val routes by viewModel.routes.collectAsStateWithLifecycle()
    val devices by viewModel.devices.collectAsStateWithLifecycle()

    if (plane == DeveloperRoutePlane.Messages) {
        val isModified = routes.globalMessages != MessageRouteOverride.Auto || routes.messageDevices.isNotEmpty()
        RoutingSubScreenContent(
            title = stringResource(R.string.developer_envelopes_title),
            scopeDescription = stringResource(R.string.developer_envelopes_desc),
            icon = Icons.AutoMirrored.Filled.CompareArrows,
            selectedDefault = routes.globalMessages,
            isModified = isModified,
            options = MessageRouteOverride.entries,
            optionLabel = { messageRouteLabel(it) },
            onSelectDefault = viewModel::setGlobalMessageRoute,
            explanation = stringResource(
                when (routes.globalMessages) {
                    MessageRouteOverride.Auto -> R.string.developer_envelopes_auto
                    MessageRouteOverride.LanOnly -> R.string.developer_envelopes_lan
                    MessageRouteOverride.RelayOnly -> R.string.developer_envelopes_relay
                },
            ),
            devices = devices,
            overrideCount = routes.messageDevices.size,
            currentOverride = { device -> routes.messageDevices[device.deviceId] },
            effectiveRoute = { device -> routes.messages(device.deviceId) },
            onSelectDevice = viewModel::setMessageRoute,
            onClearOverrides = viewModel::clearMessageDeviceOverrides,
            onResetSection = {
                viewModel.setGlobalMessageRoute(MessageRouteOverride.Auto)
                viewModel.clearMessageDeviceOverrides()
            },
            onBack = onBack,
        )
    } else {
        val isModified = routes.globalFiles != FileV4RouteOverride.Auto || routes.fileDevices.isNotEmpty()
        RoutingSubScreenContent(
            title = stringResource(R.string.developer_file_data_title),
            scopeDescription = stringResource(R.string.developer_file_data_desc),
            icon = Icons.Default.FolderOpen,
            selectedDefault = routes.globalFiles,
            isModified = isModified,
            options = FileV4RouteOverride.entries,
            optionLabel = { fileRouteLabel(it) },
            onSelectDefault = viewModel::setGlobalFileRoute,
            explanation = stringResource(
                when (routes.globalFiles) {
                    FileV4RouteOverride.Auto -> R.string.developer_file_auto
                    FileV4RouteOverride.LanOnly -> R.string.developer_file_lan
                    FileV4RouteOverride.TunnelOnly -> R.string.developer_file_tunnel
                },
            ),
            devices = devices,
            overrideCount = routes.fileDevices.size,
            currentOverride = { device -> routes.fileDevices[device.deviceId] },
            effectiveRoute = { device -> routes.files(device.deviceId) },
            onSelectDevice = viewModel::setFileRoute,
            onClearOverrides = viewModel::clearFileDeviceOverrides,
            onResetSection = {
                viewModel.setGlobalFileRoute(FileV4RouteOverride.Auto)
                viewModel.clearFileDeviceOverrides()
            },
            onBack = onBack,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> RoutingSubScreenContent(
    title: String,
    scopeDescription: String,
    icon: ImageVector,
    selectedDefault: T,
    isModified: Boolean,
    options: List<T>,
    optionLabel: @Composable (T) -> String,
    onSelectDefault: (T) -> Unit,
    explanation: String,
    devices: List<Device>,
    overrideCount: Int,
    currentOverride: (Device) -> T?,
    effectiveRoute: (Device) -> T,
    onSelectDevice: (Device, T?) -> Unit,
    onClearOverrides: () -> Unit,
    onResetSection: () -> Unit,
    onBack: () -> Unit,
) {
    var editingDevice by remember { mutableStateOf<Device?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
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
                        onClick = onResetSection,
                        enabled = isModified,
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
                    description = scopeDescription,
                    modifier = Modifier.padding(top = 4.dp, bottom = ContentGroupSpacing),
                )

                DeveloperSectionHeader(title = stringResource(R.string.developer_default))
                ContentGroupItem(isFirst = true, isLast = true) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = stringResource(R.string.developer_default),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                            )
                            BadgeChip(
                                text = optionLabel(selectedDefault),
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                        DeveloperOptionStrip(
                            options = options,
                            selected = selectedDefault,
                            optionLabel = optionLabel,
                            onSelect = onSelectDefault,
                        )
                        Text(
                            text = explanation,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(ContentGroupSpacing))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.developer_device_overrides, overrideCount),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (overrideCount > 0) {
                        TextButton(onClick = onClearOverrides) {
                            Text(stringResource(R.string.developer_clear_overrides))
                        }
                    }
                }

                if (devices.isEmpty()) {
                    ContentGroupItem(isFirst = true, isLast = true) {
                        EmptyState(
                            icon = Icons.Default.Devices,
                            title = stringResource(R.string.developer_device_overrides_empty),
                        )
                    }
                } else {
                    devices.forEachIndexed { index, device ->
                        val overrideValue = currentOverride(device)
                        val effectiveLabel = optionLabel(effectiveRoute(device))
                        ContentGroupItem(
                            isFirst = index == 0,
                            isLast = index == devices.lastIndex,
                        ) {
                            DeveloperActionRow(
                                icon = Icons.Default.Devices,
                                title = device.name.ifBlank { device.deviceId.take(8) },
                                subtitle = stringResource(R.string.developer_effective, effectiveLabel),
                                showChevron = true,
                                trailing = {
                                    BadgeChip(
                                        text = if (overrideValue == null) {
                                            stringResource(R.string.developer_follow_default)
                                        } else {
                                            optionLabel(overrideValue)
                                        },
                                        containerColor = if (overrideValue != null) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerHigh
                                        },
                                        contentColor = if (overrideValue != null) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                },
                                onClick = { editingDevice = device },
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    }

    editingDevice?.let { device ->
        var selectedOption by remember(device.deviceId) { mutableStateOf(currentOverride(device)) }
        val allOptions: List<T?> = listOf(null) + options

        AlertDialog(
            onDismissRequest = { editingDevice = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            icon = {
                Icon(
                    imageVector = Icons.Default.Devices,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            title = {
                Text(
                    text = device.name.ifBlank { device.deviceId.take(8) },
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    allOptions.forEachIndexed { idx, option ->
                        DeveloperRadioOptionItem<T?>(
                            selected = selectedOption == option,
                            title = if (option == null) {
                                stringResource(R.string.developer_follow_default)
                            } else {
                                optionLabel(option)
                            },
                            isFirst = idx == 0,
                            isLast = idx == allOptions.lastIndex,
                            onClick = { selectedOption = option },
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    onSelectDevice(device, selectedOption)
                    editingDevice = null
                }) {
                    Text(stringResource(R.string.save_btn))
                }
            },
            dismissButton = {
                TextButton(onClick = { editingDevice = null }) {
                    Text(stringResource(R.string.cancel_btn))
                }
            },
        )
    }
}
