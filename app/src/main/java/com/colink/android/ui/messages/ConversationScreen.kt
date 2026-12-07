package com.colink.android.ui.messages

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.FileCopy
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LaptopMac
import androidx.compose.material.icons.filled.PhoneIphone
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colink.android.R
import com.colink.android.domain.model.Device
import com.colink.android.domain.model.FileTransfer
import com.colink.android.domain.model.FileTransferDirection
import com.colink.android.domain.model.MessageDirection
import com.colink.android.domain.model.MessageDeliveryStatus
import com.colink.android.domain.model.TextMessage
import com.colink.android.ui.components.BadgeChip
import com.colink.android.ui.components.DestinationDeviceDialog
import com.colink.android.ui.components.EmptyState
import com.colink.android.ui.transfers.TransfersViewModel
import com.colink.android.ui.transfers.TransferContentKind
import com.colink.android.ui.transfers.contentPresentation
import com.colink.android.ui.transfers.displayTitle
import com.colink.android.ui.transfers.shouldShowTransferRoute
import com.colink.android.ui.transfers.openTransferFile
import android.widget.Toast
import java.text.DateFormat
import com.colink.android.util.TransferSpeedTracker
import com.colink.android.util.formatFileSize
import java.util.Date

private val openDocumentMimeTypes = arrayOf("*/*")



@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationScreen(
    deviceId: String,
    modifier: Modifier = Modifier,
    onBrowseDeviceFiles: (String) -> Unit = {},
    onBack: () -> Unit = {},
    viewModel: MessagesViewModel = hiltViewModel(),
    transferViewModel: TransfersViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val targetDevices by viewModel.targetDevices.collectAsStateWithLifecycle()
    val selectedDevice by viewModel.selectedDevice.collectAsStateWithLifecycle()
    val timelineItems by viewModel.timelineItems.collectAsStateWithLifecycle()
    val selectedDeviceId by viewModel.selectedDeviceId.collectAsStateWithLifecycle()
    val messageUiState by viewModel.uiState.collectAsStateWithLifecycle()
    val transferUiState by transferViewModel.uiState.collectAsStateWithLifecycle()

    var detailTransfer by remember { mutableStateOf<FileTransfer?>(null) }

    var draft by rememberSaveable(selectedDeviceId) { mutableStateOf("") }
    var pendingFileUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var pendingFileTargetDeviceId by remember { mutableStateOf<String?>(null) }
    var pendingFolderUri by remember { mutableStateOf<Uri?>(null) }



    LaunchedEffect(deviceId) {
        viewModel.selectDevice(deviceId)
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) {
            pendingFileTargetDeviceId = null
            return@rememberLauncherForActivityResult
        }
        uris.forEach { uri ->
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
        val targetDeviceId = pendingFileTargetDeviceId
        if (targetDeviceId == null) {
            pendingFileUris = uris
        } else {
            pendingFileUris = uris
        }
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) {
            pendingFileTargetDeviceId = null
            return@rememberLauncherForActivityResult
        }
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        pendingFolderUri = uri
    }

    LaunchedEffect(messageUiState.message) {
        val msg = messageUiState.message
        if (!msg.isNullOrBlank()) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.clearMessage()
        }
    }
    LaunchedEffect(transferUiState.message) {
        val msg = transferUiState.message
        if (!msg.isNullOrBlank()) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            transferViewModel.clearMessage()
        }
    }

    Scaffold(
            modifier = modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    title = {
                        val device = selectedDevice
                        if (device != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .background(
                                            color = if (device.online || device.lanAvailable) {
                                                MaterialTheme.colorScheme.primaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.surfaceVariant
                                            },
                                            shape = CircleShape,
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = deviceTypeIcon(device.type),
                                        contentDescription = null,
                                        tint = if (device.online || device.lanAvailable) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Column {
                                    Text(
                                        text = device.name.ifBlank { stringResource(R.string.unnamed_device) },
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (device.lanAvailable || device.online) {
                                            if (device.lanAvailable) {
                                                BadgeChip(
                                                    text = stringResource(R.string.route_lan),
                                                    icon = Icons.Default.Wifi,
                                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                                )
                                            }
                                            if (device.online) {
                                                BadgeChip(
                                                    text = stringResource(R.string.device_tag_cloud),
                                                    icon = Icons.Default.Cloud,
                                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                                )
                                            }
                                        } else {
                                            BadgeChip(
                                                text = stringResource(R.string.device_tag_offline),
                                                icon = Icons.Default.CloudOff,
                                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            Text(stringResource(R.string.device_not_found))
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
                        val device = selectedDevice
                        if (device != null) {
                            val interactionEnabled = device.online || device.lanAvailable
                            IconButton(
                                onClick = { onBrowseDeviceFiles(device.deviceId) },
                                enabled = interactionEnabled
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FolderOpen,
                                    contentDescription = stringResource(R.string.browse_device_files_desc),
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                    )
                )
            }
        ) { innerPadding ->
            val device = selectedDevice
            if (device != null) {
                ConversationContent(
                    device = device,
                    timelineItems = timelineItems,
                    isSendingMessage = messageUiState.sending,
                    draft = draft,
                    onDraftChange = { draft = it },
                    onSendText = {
                        val text = draft
                        viewModel.send(deviceId, text)
                        if (text.isNotBlank()) {
                            draft = ""
                        }
                    },
                    onPickFile = {
                        pendingFileTargetDeviceId = deviceId
                        filePicker.launch(openDocumentMimeTypes)
                    },
                    onPickFolder = {
                        pendingFileTargetDeviceId = deviceId
                        folderPicker.launch(null)
                    },
                    onAcceptTransfer = transferViewModel::accept,
                    onRejectTransfer = transferViewModel::reject,
                    onCancelTransfer = transferViewModel::cancel,
                    onTransferClick = { detailTransfer = it },
                    modifier = Modifier.padding(
                        top = innerPadding.calculateTopPadding(),
                    ),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center
                ) {
                    EmptyState(
                        icon = Icons.AutoMirrored.Filled.Chat,
                        title = stringResource(R.string.device_not_found),
                        body = stringResource(R.string.refresh_body),
                    )
                }
            }
    }

    val pendingUris = pendingFileUris
    val pendingTarget = pendingFileTargetDeviceId
    if (pendingUris.isNotEmpty() && pendingTarget != null) {
        AlertDialog(
            onDismissRequest = {
                pendingFileUris = emptyList()
                pendingFileTargetDeviceId = null
            },
            icon = {
                Icon(
                    imageVector = Icons.Default.UploadFile,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            title = { Text(stringResource(R.string.file_v4_confirm_title)) },
            text = {
                Text(stringResource(R.string.file_v4_confirm_files, pendingUris.size, selectedDevice?.name ?: pendingTarget))
            },
            confirmButton = {
                Button(onClick = {
                    transferViewModel.sendBatch(context.contentResolver, pendingTarget, pendingUris)
                    pendingFileUris = emptyList()
                    pendingFileTargetDeviceId = null
                }) { Text(stringResource(R.string.send_btn)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingFileUris = emptyList()
                    pendingFileTargetDeviceId = null
                }) { Text(stringResource(R.string.cancel_btn)) }
            },
        )
    } else if (pendingUris.isNotEmpty()) {
        DestinationDeviceDialog(
            devices = targetDevices,
            initialDeviceId = deviceId,
            onDismiss = {
                pendingFileUris = emptyList()
                pendingFileTargetDeviceId = null
            },
            onSelect = { selectedTarget ->
                transferViewModel.sendBatch(context.contentResolver, selectedTarget, pendingUris)
                pendingFileUris = emptyList()
                pendingFileTargetDeviceId = null
            },
        )
    }

    pendingFolderUri?.let { folderUri ->
        val target = pendingFileTargetDeviceId
        if (target != null) {
            AlertDialog(
                onDismissRequest = {
                    pendingFolderUri = null
                    pendingFileTargetDeviceId = null
                },
                icon = {
                    Icon(
                        imageVector = Icons.Default.CreateNewFolder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
                title = { Text(stringResource(R.string.file_v4_confirm_title)) },
                text = { Text(stringResource(R.string.file_v4_confirm_folder, selectedDevice?.name ?: target)) },
                confirmButton = {
                    Button(onClick = {
                        transferViewModel.sendTree(target, folderUri)
                        pendingFolderUri = null
                        pendingFileTargetDeviceId = null
                    }) { Text(stringResource(R.string.send_btn)) }
                },
                dismissButton = {
                    TextButton(onClick = {
                        pendingFolderUri = null
                        pendingFileTargetDeviceId = null
                    }) { Text(stringResource(R.string.cancel_btn)) }
                },
            )
        }
    }

    detailTransfer?.let { transfer ->
        TransferDetailSheet(
            transfer = transfer,
            deviceName = selectedDevice?.name,
            onOpen = { openTransferFile(context, transfer) },
            onDismiss = { detailTransfer = null },
        )
    }
}

@Composable
private fun ConversationContent(
    device: Device,
    timelineItems: List<TimelineItem>,
    isSendingMessage: Boolean,
    draft: String,
    onDraftChange: (String) -> Unit,
    onSendText: () -> Unit,
    onPickFile: () -> Unit,
    onPickFolder: () -> Unit,
    onAcceptTransfer: (String) -> Unit,
    onRejectTransfer: (String) -> Unit,
    onCancelTransfer: (String) -> Unit,
    onTransferClick: (FileTransfer) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sendEnabled = device.online || device.lanAvailable

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        ConversationThread(
            timelineItems = timelineItems,
            onAcceptTransfer = onAcceptTransfer,
            onRejectTransfer = onRejectTransfer,
            onCancelTransfer = onCancelTransfer,
            onTransferClick = onTransferClick,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )

        ChatInputBar(
            draft = draft,
            onDraftChange = onDraftChange,
            onSendText = onSendText,
            onSendFile = onPickFile,
            onSendFolder = onPickFolder,
            interactionEnabled = sendEnabled,
            sendEnabled = draft.isNotBlank() && !isSendingMessage && sendEnabled,
            placeholderText = stringResource(R.string.message_placeholder),
        )
    }
}

@Composable
private fun ChatInputBar(
    draft: String,
    onDraftChange: (String) -> Unit,
    onSendText: () -> Unit,
    onSendFile: () -> Unit,
    onSendFolder: () -> Unit,
    interactionEnabled: Boolean,
    sendEnabled: Boolean,
    placeholderText: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilledTonalIconButton(
                onClick = onSendFile,
                enabled = interactionEnabled,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.AttachFile,
                    contentDescription = stringResource(R.string.send_file_desc),
                    modifier = Modifier.size(20.dp),
                )
            }

            FilledTonalIconButton(
                onClick = onSendFolder,
                enabled = interactionEnabled,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.CreateNewFolder,
                    contentDescription = stringResource(R.string.send_folder_desc),
                    modifier = Modifier.size(20.dp),
                )
            }

            var isFocused by remember { mutableStateOf(false) }
            val focusRequester = remember { FocusRequester() }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .background(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(26.dp)
                    )
                    .border(
                        width = if (isFocused) 2.dp else 1.dp,
                        color = if (isFocused) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                        },
                        shape = RoundedCornerShape(26.dp)
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        focusRequester.requestFocus()
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (draft.isEmpty()) {
                    Text(
                        text = placeholderText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                    )
                }
                BasicTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    enabled = interactionEnabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .onFocusChanged { isFocused = it.isFocused },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    maxLines = 4,
                )
            }

            FilledIconButton(
                enabled = sendEnabled,
                onClick = onSendText,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = stringResource(R.string.send_message_desc),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun ConversationThread(
    timelineItems: List<TimelineItem>,
    onAcceptTransfer: (String) -> Unit,
    onRejectTransfer: (String) -> Unit,
    onCancelTransfer: (String) -> Unit,
    onTransferClick: (FileTransfer) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()

    LaunchedEffect(timelineItems.size) {
        if (timelineItems.isNotEmpty()) {
            listState.animateScrollToItem(0)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier,
        reverseLayout = true,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (timelineItems.isEmpty()) {
            item(contentType = "empty") {
                EmptyState(
                    icon = Icons.AutoMirrored.Filled.Chat,
                    title = stringResource(R.string.no_messages_title),
                    body = stringResource(R.string.no_messages_body),
                )
            }
        } else {
            items(
                items = timelineItems,
                key = { it.id },
            ) { item ->
                when (item) {
                    is TimelineItem.Message -> {
                        MessageBubble(message = item.message)
                    }
                    is TimelineItem.Transfer -> {
                        TransferBubble(
                            transfer = item.transfer,
                            onAccept = { onAcceptTransfer(item.transfer.sessionId) },
                            onReject = { onRejectTransfer(item.transfer.sessionId) },
                            onCancel = { onCancelTransfer(item.transfer.sessionId) },
                            onClick = { onTransferClick(item.transfer) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(message: TextMessage, modifier: Modifier = Modifier) {
    val outgoing = message.direction == MessageDirection.Outgoing
    val timeText = remember(message.createdAt) {
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(message.createdAt))
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = if (outgoing) Alignment.End else Alignment.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (outgoing) 16.dp else 4.dp,
                bottomEnd = if (outgoing) 4.dp else 16.dp,
            ),
            color = if (outgoing) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            contentColor = if (outgoing) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier.widthIn(min = 40.dp, max = 320.dp),
        ) {
            SelectionContainer {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }

        val isFailed = message.route == "failed"
        val isSending = message.deliveryStatus == MessageDeliveryStatus.Sending
        val routeName = when (message.route) {
            "lan" -> stringResource(R.string.route_lan)
            "cloud" -> stringResource(R.string.route_cloud)
            "sending" -> stringResource(R.string.route_sending)
            "failed" -> stringResource(R.string.route_failed)
            else -> message.route
        }
        val textColor = when {
            isFailed -> MaterialTheme.colorScheme.error
            isSending -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 2.dp, start = 6.dp, end = 6.dp),
        ) {
            Text(
                text = timeText,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = textColor,
            )
            Spacer(modifier = Modifier.width(6.dp))
            if (outgoing && !isFailed) {
                Icon(
                    imageVector = when (message.deliveryStatus) {
                        MessageDeliveryStatus.Sending -> Icons.Default.Schedule
                        MessageDeliveryStatus.Sent -> Icons.Default.Check
                        MessageDeliveryStatus.ReceiptReceived -> Icons.Default.DoneAll
                    },
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(13.dp),
                )
            }
            Text(
                text = routeName,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = textColor,
            )
        }
    }
}

@Composable
private fun TransferBubble(
    transfer: FileTransfer,
    onAccept: () -> Unit,
    onReject: () -> Unit,
    onCancel: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val outgoing = transfer.direction == FileTransferDirection.Outgoing
    val content = transfer.contentPresentation()
    val title = transfer.displayTitle(LocalContext.current.resources)
    val timeText = remember(transfer.updatedAt) {
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(transfer.updatedAt))
    }
    val sizeText = remember(transfer.fileSize) {
        formatFileSize(transfer.fileSize)
    }
    val progressText = remember(transfer.status, transfer.transferredBytes, transfer.fileSize, transfer.sessionId) {
        if (transfer.status == "sending" || transfer.status == "receiving") {
            val percent = if (transfer.fileSize <= 0) 0 else ((transfer.transferredBytes * 100) / transfer.fileSize).coerceIn(0, 100).toInt()
            val speed = TransferSpeedTracker.getSpeed(transfer.sessionId, transfer.transferredBytes)
            val speedText = TransferSpeedTracker.formatSpeed(speed)
            val transferredText = TransferSpeedTracker.formatBytes(transfer.transferredBytes)
            val totalText = TransferSpeedTracker.formatBytes(transfer.fileSize)
            "$percent% · $speedText · $transferredText / $totalText"
        } else {
            null
        }
    }

    val bubbleShape = RoundedCornerShape(
        topStart = 16.dp,
        topEnd = 16.dp,
        bottomStart = if (outgoing) 16.dp else 4.dp,
        bottomEnd = if (outgoing) 4.dp else 16.dp,
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = if (outgoing) Alignment.End else Alignment.Start,
    ) {
        Surface(
            shape = bubbleShape,
            color = if (outgoing) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            contentColor = if (outgoing) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier
                .widthIn(min = 200.dp, max = 320.dp)
                .clip(bubbleShape)
                .clickable(onClick = onClick),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .background(
                                color = if (outgoing) {
                                    MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.1f)
                                } else {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                                },
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = when (content.kind) {
                                TransferContentKind.Folder -> Icons.Default.Folder
                                TransferContentKind.MultipleItems -> Icons.Default.FileCopy
                                TransferContentKind.File -> if (outgoing) Icons.Default.UploadFile else Icons.Default.FileUpload
                            },
                            contentDescription = null,
                            tint = if (outgoing) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = progressText ?: sizeText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (outgoing) {
                                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
                if (transfer.fileSize > 0 && transfer.status in setOf("receiving", "sending", "verifying")) {
                    val progress = (transfer.transferredBytes.toFloat() / transfer.fileSize.coerceAtLeast(1)).coerceIn(0f, 1f)
                    if (transfer.status == "verifying") {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = if (outgoing) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            trackColor = if (outgoing) {
                                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.2f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                        )
                    } else {
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth(),
                            color = if (outgoing) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            trackColor = if (outgoing) {
                                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.2f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val statusText = statusLabel(transfer.status)
                    BadgeChip(
                        text = statusText,
                        containerColor = if (transfer.status == "completed") {
                            if (outgoing) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.15f) else MaterialTheme.colorScheme.primaryContainer
                        } else {
                            if (outgoing) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.1f) else MaterialTheme.colorScheme.surfaceVariant
                        },
                        contentColor = if (transfer.status == "completed") {
                            if (outgoing) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            if (outgoing) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )

                    if (
                        transfer.direction == FileTransferDirection.Incoming &&
                        transfer.status == "offered"
                    ) {
                        Spacer(modifier = Modifier.weight(1f))
                        TextButton(
                            onClick = onReject,
                            colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)
                        ) {
                            Text(stringResource(R.string.reject_btn))
                        }
                        Button(
                            onClick = onAccept,
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)
                        ) {
                            Text(stringResource(R.string.accept_btn))
                        }
                    }

                    if (transfer.status in setOf("sending", "receiving", "verifying")) {
                        Spacer(modifier = Modifier.weight(1f))
                        TextButton(
                            onClick = onCancel,
                            colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
                        ) {
                            Text(stringResource(R.string.cancel_btn))
                        }
                    }
                }

                transfer.error?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        text = com.colink.android.util.ProtocolReasonFormatter.format(LocalContext.current, it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        val routeName = if (shouldShowTransferRoute(transfer.route, transfer.status)) transferRouteLabel(transfer.route) else null
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 2.dp, start = 6.dp, end = 6.dp),
        ) {
            Text(
                text = timeText,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
            )
            Spacer(modifier = Modifier.width(6.dp))
            if (outgoing && transfer.status in setOf("completed", "offered", "sending", "receiving", "verifying")) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    modifier = Modifier.size(13.dp),
                )
            }
            if (routeName != null) {
                Text(
                    text = routeName,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TransferDetailSheet(
    transfer: FileTransfer,
    deviceName: String?,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val canOpen = transfer.status == "completed" && !transfer.localUri.isNullOrBlank()
    val timeText = remember(transfer.createdAt) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(transfer.createdAt))
    }
    val sizeText = remember(transfer.fileSize) { formatFileSize(transfer.fileSize) }
    val localLocationText = transfer.localUri
        ?.takeIf { it.isNotBlank() }
        ?.let { raw ->
            val uri = Uri.parse(raw)
            if (uri.scheme == "file") uri.path.orEmpty() else raw
        }
        ?: stringResource(R.string.transfer_hash_none)
    val algorithm = transfer.checksum.substringBefore(':', missingDelimiterValue = "").lowercase()
    val algorithmText = when (algorithm) {
        "blake3" -> "BLAKE3"
        "sha256" -> "SHA-256"
        "none" -> stringResource(R.string.transfer_hash_none)
        else -> algorithm.ifBlank { "?" }
    }
    val hashText = if (algorithm == "none") {
        stringResource(R.string.transfer_hash_none)
    } else {
        transfer.checksum.substringAfter(':', "")
    }
    val directionText = if (transfer.direction == FileTransferDirection.Incoming) {
        stringResource(R.string.transfer_direction_incoming)
    } else {
        stringResource(R.string.transfer_direction_outgoing)
    }
    val routeText = if (shouldShowTransferRoute(transfer.route, transfer.status)) transferRouteLabel(transfer.route) else null
    val deviceText = deviceName?.takeIf { it.isNotBlank() } ?: transfer.deviceId

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = transfer.displayTitle(LocalContext.current.resources),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )

            Button(
                onClick = onOpen,
                enabled = canOpen,
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.open_file_btn))
            }

            TransferDetailRow(stringResource(R.string.transfer_detail_status)) {
                BadgeChip(
                    text = statusLabel(transfer.status),
                    containerColor = if (transfer.status == "completed") {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = if (transfer.status == "completed") {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            transfer.error?.takeIf { it.isNotBlank() }?.let { error ->
                Text(
                    text = com.colink.android.util.ProtocolReasonFormatter.format(context, error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            TransferDetailRow(stringResource(R.string.transfer_detail_time), timeText)
            TransferDetailRow(stringResource(R.string.transfer_detail_file_size), sizeText)
            TransferDetailRow(stringResource(R.string.transfer_detail_local_location)) {
                Text(
                    text = localLocationText,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                )
            }
            TransferDetailRow(stringResource(R.string.transfer_detail_hash_algorithm), algorithmText)
            TransferDetailRow(stringResource(R.string.transfer_detail_hash)) {
                Text(
                    text = hashText,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                )
            }
            TransferDetailRow(stringResource(R.string.transfer_detail_direction), directionText)
            if (routeText != null) TransferDetailRow(stringResource(R.string.transfer_detail_route), routeText)
            TransferDetailRow(stringResource(R.string.transfer_detail_device), deviceText)
        }
    }
}

@Composable
private fun TransferDetailRow(
    label: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        content()
    }
}

@Composable
private fun TransferDetailRow(
    label: String,
    value: String,
) {
    TransferDetailRow(label) {
        Text(text = value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun transferRouteLabel(route: String): String =
    when (route) {
        "lan" -> stringResource(R.string.route_lan)
        "cloud" -> stringResource(R.string.route_cloud)
        "tunnel" -> stringResource(R.string.route_tunnel)
        "pending" -> stringResource(R.string.route_pending)
        else -> stringResource(R.string.route_unknown)
    }

@Composable
private fun statusLabel(status: String): String =
    when (status) {
        "completed" -> stringResource(R.string.status_completed)
        "unconfirmed" -> stringResource(R.string.status_unconfirmed)
        "receiving" -> stringResource(R.string.status_receiving)
        "sending" -> stringResource(R.string.status_sending)
        "verifying" -> stringResource(R.string.status_verifying)
        "offered" -> stringResource(R.string.status_offered)
        "computing" -> stringResource(R.string.status_computing)
        "connecting" -> stringResource(R.string.status_connecting)
        "failed" -> stringResource(R.string.status_failed)
        "rejected" -> stringResource(R.string.status_rejected)
        "cancelled" -> stringResource(R.string.status_cancelled)
        else -> status.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }

private fun deviceTypeIcon(type: String) =
    when (type.lowercase()) {
        "windows" -> Icons.Default.DesktopWindows
        "macos" -> Icons.Default.LaptopMac
        "linux" -> Icons.Default.Terminal
        "android" -> Icons.Default.Android
        "ios" -> Icons.Default.PhoneIphone
        else -> Icons.Default.Devices
    }
