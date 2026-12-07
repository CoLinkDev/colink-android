package com.colink.android.ui.developer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Traffic
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.colink.android.R
import com.colink.android.data.local.db.entity.TrafficEventEntity
import com.colink.android.developer.TrafficFilter
import com.colink.android.developer.asJson
import com.colink.android.ui.components.BadgeChip
import com.colink.android.ui.components.CoLinkTextField
import com.colink.android.ui.components.ContentGroupItem
import com.colink.android.ui.components.EmptyState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val CATEGORY_FILTER_OPTIONS = listOf(null, "lan", "cloud", "tunnel", "server", "data", "other")
private val FEATURE_FILTER_OPTIONS = listOf(
    null,
    "message",
    "file",
    "fs",
    "terminal",
    "camera",
    "music",
    "sysinfo",
    "system-control",
    "/api/v1/auth",
    "/api/v1/devices",
    "/api/v1/notes",
    "/api/v1/update",
    "/api/v1/tunnels",
)
private val DIRECTION_FILTER_OPTIONS = listOf(null, "out", "in")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrafficLogScreen(
    onBack: () -> Unit,
    viewModel: DeveloperViewModel = hiltViewModel(),
) {
    val totalCount by viewModel.trafficCount.collectAsStateWithLifecycle(0)
    val recording by viewModel.trafficRecording.collectAsStateWithLifecycle()
    var actionsTrigger by remember { mutableStateOf(TrafficToolbarController()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.developer_traffic_monitor),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val recText = stringResource(
                            if (recording) R.string.developer_traffic_recording_badge
                            else R.string.developer_traffic_recording_off_badge,
                        )
                        Text(
                            text = "$recText · ${stringResource(R.string.developer_traffic_rows, totalCount)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (recording) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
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
                    IconButton(onClick = { actionsTrigger.onOpenSettings() }) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = stringResource(R.string.developer_traffic_capture_settings),
                        )
                    }
                    IconButton(onClick = { actionsTrigger.onTogglePause() }) {
                        Icon(
                            imageVector = if (actionsTrigger.paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = stringResource(
                                if (actionsTrigger.paused) R.string.developer_traffic_resume else R.string.developer_traffic_pause,
                            ),
                            tint = if (actionsTrigger.paused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    IconButton(onClick = { actionsTrigger.onRequestExport() }) {
                        Icon(
                            imageVector = Icons.Default.FileDownload,
                            contentDescription = stringResource(R.string.developer_traffic_export),
                        )
                    }
                    IconButton(
                        onClick = { actionsTrigger.onRequestClear() },
                        enabled = totalCount > 0,
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = stringResource(R.string.developer_traffic_clear),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { innerPadding ->
        TrafficMonitorContent(
            viewModel = viewModel,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            onBindToolbar = { controller -> actionsTrigger = controller },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrafficMonitorSheet(
    onDismiss: () -> Unit,
    viewModel: DeveloperViewModel = hiltViewModel(),
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val totalCount by viewModel.trafficCount.collectAsStateWithLifecycle(0)
    val recording by viewModel.trafficRecording.collectAsStateWithLifecycle()
    var actionsTrigger by remember { mutableStateOf(TrafficToolbarController()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.developer_traffic_monitor),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val recText = stringResource(
                        if (recording) R.string.developer_traffic_recording_badge
                        else R.string.developer_traffic_recording_off_badge,
                    )
                    Text(
                        text = "$recText · ${stringResource(R.string.developer_traffic_rows, totalCount)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (recording) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { actionsTrigger.onOpenSettings() }) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = stringResource(R.string.developer_traffic_capture_settings),
                    )
                }
                IconButton(onClick = { actionsTrigger.onTogglePause() }) {
                    Icon(
                        imageVector = if (actionsTrigger.paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                        contentDescription = stringResource(
                            if (actionsTrigger.paused) R.string.developer_traffic_resume else R.string.developer_traffic_pause,
                        ),
                        tint = if (actionsTrigger.paused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                }
                IconButton(onClick = { actionsTrigger.onRequestExport() }) {
                    Icon(
                        imageVector = Icons.Default.FileDownload,
                        contentDescription = stringResource(R.string.developer_traffic_export),
                    )
                }
                IconButton(
                    onClick = { actionsTrigger.onRequestClear() },
                    enabled = totalCount > 0,
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = stringResource(R.string.developer_traffic_clear),
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.cancel_btn),
                    )
                }
            }
            HorizontalDivider()
            TrafficMonitorContent(
                viewModel = viewModel,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                onBindToolbar = { controller -> actionsTrigger = controller },
            )
        }
    }
}

private data class TrafficToolbarController(
    val paused: Boolean = false,
    val onOpenSettings: () -> Unit = {},
    val onTogglePause: () -> Unit = {},
    val onRequestExport: () -> Unit = {},
    val onRequestClear: () -> Unit = {},
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrafficMonitorContent(
    viewModel: DeveloperViewModel,
    modifier: Modifier = Modifier,
    onBindToolbar: (TrafficToolbarController) -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val devices by viewModel.devices.collectAsStateWithLifecycle()
    val totalCount by viewModel.trafficCount.collectAsStateWithLifecycle(0)
    val dropped by viewModel.trafficDropped.collectAsStateWithLifecycle()
    val recording by viewModel.trafficRecording.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()

    var filter by remember { mutableStateOf(TrafficFilter()) }
    var rows by remember { mutableStateOf<List<TrafficEventEntity>>(emptyList()) }
    var paused by remember { mutableStateOf(false) }
    val pausedNow by rememberUpdatedState(paused)
    val filterNow by rememberUpdatedState(filter)
    var newRows by remember { mutableIntStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    var loadingOlder by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf<TrafficEventEntity?>(null) }
    var showCaptureSettings by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmExport by remember { mutableStateOf(false) }
    var exportFilter by remember { mutableStateOf(TrafficFilter()) }

    val clock = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()) }
    val fullDate = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()) }
    val prettyJson = remember { Json { prettyPrint = true } }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-ndjson"),
    ) { uri ->
        if (uri != null) viewModel.exportTraffic(uri, exportFilter)
    }

    LaunchedEffect(paused) {
        onBindToolbar(
            TrafficToolbarController(
                paused = paused,
                onOpenSettings = { showCaptureSettings = true },
                onTogglePause = {
                    paused = !paused
                    if (!paused) revision++
                },
                onRequestExport = { confirmExport = true },
                onRequestClear = { confirmClear = true },
            ),
        )
    }

    LaunchedEffect(message) {
        val current = message ?: return@LaunchedEffect
        Toast.makeText(context, current, Toast.LENGTH_SHORT).show()
        viewModel.clearMessage()
    }

    LaunchedEffect(filter, revision, lifecycle) {
        var after = 0L
        var initialized = false
        newRows = 0
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (!initialized) {
                val initial = viewModel.queryTraffic(filter)
                rows = initial
                hasMore = initial.size >= 200
                after = initial.firstOrNull()?.id ?: 0L
                initialized = true
            }
            while (true) {
                delay(1_000)
                val page = viewModel.queryTraffic(filter, afterId = after)
                if (page.isNotEmpty()) {
                    after = page.last().id
                    if (pausedNow) {
                        newRows += page.size
                    } else {
                        rows = (page.asReversed() + rows).distinctBy { it.id }.take(2_000)
                    }
                }
            }
        }
    }

    fun peerName(row: TrafficEventEntity): String =
        devices.find { it.deviceId == row.peerDeviceId }?.name?.takeIf { it.isNotBlank() }
            ?: row.peerName?.takeIf { it.isNotBlank() }
            ?: row.peerDeviceId?.take(8)
            ?: "—"

    val copiedMessage = stringResource(R.string.developer_traffic_copied)
    fun copyText(label: String, value: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(context, copiedMessage, Toast.LENGTH_SHORT).show()
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 820.dp)
                .fillMaxSize(),
        ) {
            // Search & Filters Header
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CoLinkTextField(
                    value = filter.search,
                    onValueChange = { filter = filter.copy(search = it) },
                    placeholder = { Text(stringResource(R.string.developer_traffic_search)) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = if (filter.search.isNotEmpty()) {
                        {
                            IconButton(onClick = { filter = filter.copy(search = "") }) {
                                Icon(Icons.Default.Clear, contentDescription = null)
                            }
                        }
                    } else {
                        null
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                val peerIds = remember(devices, rows) {
                    listOf(null) + (devices.map { it.deviceId } + rows.mapNotNull { it.peerDeviceId }).distinct()
                }

                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    item(key = "errors") {
                        FilterChip(
                            selected = filter.errorsOnly,
                            onClick = { filter = filter.copy(errorsOnly = !filter.errorsOnly) },
                            label = { Text(stringResource(R.string.developer_traffic_errors_only)) },
                        )
                    }
                    item(key = "category") {
                        TrafficDropdownFilterChip(
                            selected = filter.category != null,
                            label = filter.category?.let { trafficCategoryLabel(it) }
                                ?: stringResource(R.string.developer_traffic_all_categories),
                            options = CATEGORY_FILTER_OPTIONS,
                            optionLabel = {
                                if (it == null) stringResource(R.string.developer_traffic_all_categories)
                                else trafficCategoryLabel(it)
                            },
                            onSelected = { filter = filter.copy(category = it) },
                        )
                    }
                    item(key = "feature") {
                        TrafficDropdownFilterChip(
                            selected = filter.feature != null,
                            label = trafficFeatureFilterLabel(filter.feature),
                            options = FEATURE_FILTER_OPTIONS,
                            optionLabel = { trafficFeatureFilterLabel(it) },
                            onSelected = { filter = filter.copy(feature = it) },
                        )
                    }
                    item(key = "direction") {
                        TrafficDropdownFilterChip(
                            selected = filter.direction != null,
                            label = trafficDirectionLabel(filter.direction),
                            options = DIRECTION_FILTER_OPTIONS,
                            optionLabel = { trafficDirectionLabel(it) },
                            onSelected = { filter = filter.copy(direction = it) },
                        )
                    }
                    item(key = "peer") {
                        val selectedPeerLabel = filter.device?.let { id ->
                            devices.find { it.deviceId == id }?.name?.takeIf { it.isNotBlank() }
                                ?: rows.find { it.peerDeviceId == id }?.peerName
                                ?: id.take(8)
                        } ?: stringResource(R.string.developer_traffic_all_peers)

                        TrafficDropdownFilterChip(
                            selected = filter.device != null,
                            label = selectedPeerLabel,
                            options = peerIds,
                            optionLabel = { id ->
                                if (id == null) {
                                    stringResource(R.string.developer_traffic_all_peers)
                                } else {
                                    devices.find { it.deviceId == id }?.name?.takeIf { it.isNotBlank() }
                                        ?: rows.find { it.peerDeviceId == id }?.peerName
                                        ?: id.take(8)
                                }
                            },
                            onSelected = { filter = filter.copy(device = it) },
                        )
                    }
                    if (filter != TrafficFilter()) {
                        item(key = "reset") {
                            AssistChip(
                                onClick = { filter = TrafficFilter() },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                                label = { Text(stringResource(R.string.developer_traffic_clear_filters)) },
                            )
                        }
                    }
                }

                // Live status & dropped info bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.developer_traffic_matching, rows.size, totalCount),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (dropped > 0L) {
                        BadgeChip(
                            text = stringResource(R.string.developer_traffic_dropped, dropped.toInt()),
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }

                if (paused) {
                    Surface(
                        onClick = {
                            paused = false
                            revision++
                        },
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.developer_traffic_new_rows, newRows),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }
            }

            if (rows.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!recording && filter == TrafficFilter()) {
                        EmptyState(
                            icon = Icons.Default.Traffic,
                            title = stringResource(R.string.developer_traffic_recording_off_badge),
                            body = stringResource(R.string.developer_traffic_recording_off_empty),
                            action = {
                                Button(onClick = { viewModel.setTrafficRecording(true) }) {
                                    Text(stringResource(R.string.developer_traffic_turn_on_recording))
                                }
                            },
                        )
                    } else {
                        EmptyState(
                            icon = Icons.Default.SearchOff,
                            title = stringResource(R.string.developer_traffic_no_rows),
                            action = if (filter != TrafficFilter()) {
                                {
                                    TextButton(onClick = { filter = TrafficFilter() }) {
                                        Text(stringResource(R.string.developer_traffic_clear_filters))
                                    }
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(bottom = 28.dp),
                ) {
                    itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                        val isFirst = index == 0
                        val isLast = index == rows.lastIndex && !(hasMore && rows.size < 2_000)
                        ContentGroupItem(isFirst = isFirst, isLast = isLast) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = { selected = row },
                                        onLongClick = {
                                            Toast.makeText(
                                                context,
                                                fullDate.format(Date(row.createdAt)),
                                                Toast.LENGTH_LONG,
                                            ).show()
                                        },
                                    )
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val isOut = row.direction == "out"
                                    BadgeChip(
                                        text = trafficDirectionLabel(row.direction, short = true),
                                        icon = if (isOut) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                        containerColor = if (isOut) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.tertiaryContainer
                                        },
                                        contentColor = if (isOut) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onTertiaryContainer
                                        },
                                    )
                                    BadgeChip(
                                        text = trafficCategoryLabel(row.category),
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = trafficFeatureFilterLabel(trafficFeatureKeyForEvent(row)),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    BadgeChip(
                                        text = trafficStatusLabel(row.status),
                                        containerColor = if (row.isError) {
                                            MaterialTheme.colorScheme.errorContainer
                                        } else {
                                            MaterialTheme.colorScheme.secondaryContainer
                                        },
                                        contentColor = if (row.isError) {
                                            MaterialTheme.colorScheme.onErrorContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        },
                                    )
                                }

                                Text(
                                    text = row.kind,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val routePart = row.route?.let { " · ${trafficRouteLabel(it)}" }.orEmpty()
                                    Text(
                                        text = "${peerName(row)}$routePart",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                                    )
                                    Text(
                                        text = "${formatTrafficBytes(row.sizeBytes)} · ${row.durationMs} ms · ${clock.format(Date(row.createdAt))}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }

                    if (hasMore && rows.size < 2_000) {
                        item(key = "load_more") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                OutlinedButton(
                                    enabled = !loadingOlder,
                                    onClick = {
                                        val requestedFilter = filter
                                        val before = rows.lastOrNull()?.id
                                        loadingOlder = true
                                        scope.launch {
                                            try {
                                                val older = viewModel.queryTraffic(requestedFilter, beforeId = before)
                                                if (requestedFilter == filterNow) {
                                                    rows = (rows + older).distinctBy { it.id }.take(2_000)
                                                    hasMore = older.size >= 200
                                                }
                                            } finally {
                                                loadingOlder = false
                                            }
                                        }
                                    },
                                ) {
                                    Text(stringResource(R.string.developer_traffic_load_more))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selected?.let { row ->
        TrafficDetailBottomSheet(
            row = row,
            peerDisplayName = peerName(row),
            fullTimestamp = fullDate.format(Date(row.createdAt)),
            prettyJson = prettyJson,
            onCopy = ::copyText,
            onDismiss = { selected = null },
        )
    }

    if (showCaptureSettings) {
        TrafficCaptureSettingsSheet(
            recording = recording,
            totalCount = totalCount,
            dropped = dropped,
            onRecordingChange = viewModel::setTrafficRecording,
            onDismiss = { showCaptureSettings = false },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            icon = {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            },
            title = { Text(stringResource(R.string.developer_traffic_clear_confirm)) },
            text = { Text(stringResource(R.string.developer_traffic_clear_rows, totalCount)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClear = false
                        viewModel.clearTraffic {
                            rows = emptyList()
                            revision++
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text(stringResource(R.string.developer_traffic_clear))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.cancel_btn))
                }
            },
        )
    }

    if (confirmExport) {
        AlertDialog(
            onDismissRequest = { confirmExport = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            icon = {
                Icon(
                    imageVector = Icons.Default.FileDownload,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            title = { Text(stringResource(R.string.developer_traffic_export)) },
            text = { Text(stringResource(R.string.developer_traffic_export_warning)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmExport = false
                        exportFilter = filter
                        exportLauncher.launch("colink-traffic-${System.currentTimeMillis()}.jsonl")
                    },
                ) {
                    Text(stringResource(R.string.developer_traffic_export))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmExport = false }) {
                    Text(stringResource(R.string.cancel_btn))
                }
            },
        )
    }
}

@Composable
private fun TrafficDropdownFilterChip(
    selected: Boolean,
    label: String,
    options: List<String?>,
    optionLabel: @Composable (String?) -> String,
    onSelected: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selected,
            onClick = { expanded = true },
            label = {
                Text(
                    text = label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingIcon = {
                Icon(
                    imageVector = Icons.Default.ArrowDropDown,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(optionLabel(option)) },
                    onClick = {
                        expanded = false
                        onSelected(option)
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrafficCaptureSettingsSheet(
    recording: Boolean,
    totalCount: Int,
    dropped: Long,
    onRecordingChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.developer_traffic_capture_settings),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(onClick = onDismiss) {
                    Text(stringResource(android.R.string.ok))
                }
            }

            DeveloperScopeBanner(description = stringResource(R.string.developer_traffic_desc))

            Column {
                val baseSub = "${stringResource(R.string.developer_traffic_rows, totalCount)} · ${stringResource(R.string.developer_traffic_retention)}"
                ContentGroupItem(isFirst = true, isLast = true, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    DeveloperSwitchRow(
                        icon = Icons.Default.Traffic,
                        title = stringResource(R.string.developer_traffic_record),
                        subtitle = baseSub,
                        badge = if (dropped > 0L) {
                            {
                                BadgeChip(
                                    text = stringResource(R.string.developer_traffic_dropped, dropped.toInt()),
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        } else {
                            null
                        },
                        checked = recording,
                        onCheckedChange = onRecordingChange,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun TrafficDetailBottomSheet(
    row: TrafficEventEntity,
    peerDisplayName: String,
    fullTimestamp: String,
    prettyJson: Json,
    onCopy: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val fullRowJson = remember(row) { prettyJson.encodeToString(row.asJson()) }
    val parsedDetail = remember(row.detail) { parseTrafficDetail(row.detail, prettyJson) }
    val parsedBody = remember(row.body) { parseTrafficBody(row.body, prettyJson) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.developer_traffic_details),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                BadgeChip(
                    text = trafficStatusLabel(row.status),
                    containerColor = if (row.isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = if (row.isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = row.kind,
                        style = MaterialTheme.typography.titleSmall,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        BadgeChip(
                            text = trafficDirectionLabel(row.direction, short = false),
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        BadgeChip(
                            text = trafficCategoryLabel(row.category),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                        BadgeChip(
                            text = trafficFeatureFilterLabel(trafficFeatureKeyForEvent(row)),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            Column {
                val routeDisplay = listOfNotNull(
                    trafficCategoryLabel(row.category),
                    row.route?.let { trafficRouteLabel(it) },
                ).joinToString(" · ")
                val sizeDurationDisplay = "${formatTrafficBytes(row.sizeBytes)} · ${row.durationMs} ms"

                val fields = buildList {
                    add(Triple(stringResource(R.string.developer_traffic_field_time), fullTimestamp, null))
                    add(Triple(stringResource(R.string.developer_traffic_field_route), routeDisplay, null))
                    add(Triple(stringResource(R.string.developer_traffic_field_peer), peerDisplayName, null))
                    add(Triple(stringResource(R.string.developer_traffic_field_size_duration), sizeDurationDisplay, null))
                    row.attempt?.let {
                        add(Triple(stringResource(R.string.developer_traffic_field_attempt), it.toString(), null))
                    }
                    row.sessionId?.let {
                        add(Triple(stringResource(R.string.developer_traffic_field_session), it, it))
                    }
                    row.correlationId?.let {
                        add(Triple(stringResource(R.string.developer_traffic_field_correlation), it, it))
                    }
                }
                fields.forEachIndexed { idx, (label, value, copyValue) ->
                    ContentGroupItem(
                        isFirst = idx == 0,
                        isLast = idx == fields.lastIndex,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (copyValue != null) Modifier.clickable { onCopy(label, copyValue) }
                                    else Modifier,
                                )
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = value,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontFamily = if (copyValue != null) FontFamily.Monospace else FontFamily.Default,
                                )
                            }
                            if (copyValue != null) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = stringResource(R.string.developer_traffic_tap_to_copy),
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            parsedDetail.requestHeaders?.let { headers ->
                HeaderCodeBlock(
                    label = stringResource(R.string.developer_traffic_field_request_headers),
                    headers = headers,
                )
            }

            parsedBody.requestBody?.let { reqBody ->
                DetailCodeBlock(
                    label = stringResource(R.string.developer_traffic_field_request_body),
                    content = reqBody,
                )
            }

            parsedDetail.responseHeaders?.let { headers ->
                HeaderCodeBlock(
                    label = stringResource(R.string.developer_traffic_field_response_headers),
                    headers = headers,
                )
            }

            parsedBody.responseBody?.let { respBody ->
                DetailCodeBlock(
                    label = stringResource(R.string.developer_traffic_field_response_body),
                    content = respBody,
                )
            }

            parsedDetail.extraText?.takeIf { it.isNotBlank() && it != "{}" }?.let { extra ->
                DetailCodeBlock(
                    label = stringResource(R.string.developer_traffic_field_detail),
                    content = extra,
                )
            }

            parsedBody.fallbackBody?.takeIf { it.isNotBlank() }?.let { fallback ->
                DetailCodeBlock(
                    label = stringResource(R.string.developer_traffic_field_body),
                    content = fallback,
                )
            }

            Button(
                onClick = { onCopy("traffic", fullRowJson) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.developer_traffic_copy_json))
            }
        }
    }
}

@Composable
private fun HeaderCodeBlock(
    label: String,
    headers: List<Pair<String, String>>,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "$label (${headers.size})",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (headers.isEmpty()) {
                    Text(
                        text = "—",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    headers.forEach { (name, value) ->
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = name,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = value,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class ParsedTrafficDetail(
    val requestHeaders: List<Pair<String, String>>? = null,
    val responseHeaders: List<Pair<String, String>>? = null,
    val extraText: String? = null,
)

private data class ParsedTrafficBody(
    val requestBody: String? = null,
    val responseBody: String? = null,
    val fallbackBody: String? = null,
)

private fun parseHeaderList(element: JsonElement?): List<Pair<String, String>>? {
    val obj = element as? JsonObject ?: return null
    return obj.entries.map { (key, value) ->
        key to ((value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: value.toString())
    }
}

private fun parseTrafficDetail(raw: String, prettyJson: Json): ParsedTrafficDetail {
    val parsed = runCatching { prettyJson.parseToJsonElement(raw) }.getOrNull() as? JsonObject
        ?: return ParsedTrafficDetail(extraText = raw)
    val reqHeaders = parseHeaderList(parsed["requestHeaders"])
    val respHeaders = parseHeaderList(parsed["responseHeaders"])
    val extraEntries = parsed.filterKeys { it != "requestHeaders" && it != "responseHeaders" }
    val hasHeaders = reqHeaders != null || respHeaders != null
    val extraText = when {
        extraEntries.isNotEmpty() -> prettyJson.encodeToString(JsonObject(extraEntries))
        hasHeaders -> null
        else -> raw
    }
    return ParsedTrafficDetail(reqHeaders, respHeaders, extraText)
}

private fun formatBodyElement(element: JsonElement, prettyJson: Json): String =
    (element as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: prettyJson.encodeToString(element)

private fun parseTrafficBody(raw: String?, prettyJson: Json): ParsedTrafficBody {
    if (raw.isNullOrBlank()) return ParsedTrafficBody()
    val parsed = runCatching { prettyJson.parseToJsonElement(raw) }.getOrNull() as? JsonObject
    if (parsed != null && parsed.isNotEmpty() && parsed.keys.all { it == "requestBody" || it == "responseBody" }) {
        return ParsedTrafficBody(
            requestBody = parsed["requestBody"]?.let { formatBodyElement(it, prettyJson) },
            responseBody = parsed["responseBody"]?.let { formatBodyElement(it, prettyJson) },
        )
    }
    val formatted = parsed?.let { prettyJson.encodeToString(it) } ?: raw
    return ParsedTrafficBody(fallbackBody = formatted)
}

@Composable
private fun DetailCodeBlock(
    label: String,
    content: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = content,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(12.dp),
            )
        }
    }
}
