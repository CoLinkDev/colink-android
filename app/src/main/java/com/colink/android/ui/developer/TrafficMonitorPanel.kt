package com.colink.android.ui.developer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Traffic
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colink.android.R
import com.colink.android.ui.components.BadgeChip
import com.colink.android.ui.components.ContentGroupItem

@Composable
internal fun TrafficMonitorPanel(
    viewModel: DeveloperViewModel,
    onOpen: () -> Unit,
) {
    val count by viewModel.trafficCount.collectAsStateWithLifecycle(initialValue = 0)
    val dropped by viewModel.trafficDropped.collectAsStateWithLifecycle()
    val recording by viewModel.trafficRecording.collectAsStateWithLifecycle()

    Column(modifier = Modifier.fillMaxWidth()) {
        DeveloperSectionHeader(title = stringResource(R.string.developer_traffic_monitor))
        ContentGroupItem(isFirst = true, isLast = true) {
            val baseSub = "${stringResource(R.string.developer_traffic_rows, count)} · ${stringResource(R.string.developer_traffic_retention)}"
            val subtitle = if (dropped > 0L) {
                "$baseSub · ${stringResource(R.string.developer_traffic_dropped, dropped.toInt())}"
            } else {
                baseSub
            }
            DeveloperActionRow(
                icon = Icons.Default.Traffic,
                title = stringResource(R.string.developer_traffic_monitor),
                subtitle = subtitle,
                showChevron = true,
                trailing = {
                    BadgeChip(
                        text = stringResource(
                            if (recording) R.string.developer_traffic_recording_badge
                            else R.string.developer_traffic_recording_off_badge,
                        ),
                        containerColor = if (recording) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = if (recording) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                },
                onClick = onOpen,
            )
        }
    }
}
