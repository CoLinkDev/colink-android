package com.colink.android.ui.developer

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.colink.android.R
import com.colink.android.data.local.db.entity.TrafficEventEntity
import com.colink.android.developer.DataCutTrigger
import com.colink.android.developer.FaultRepeat
import com.colink.android.developer.FileV4RouteOverride
import com.colink.android.developer.MessageRouteOverride
import com.colink.android.developer.ServerFaultError
import com.colink.android.developer.TunnelRestFaultError
import com.colink.android.developer.TunnelRestOperation
import java.util.Locale

@Composable
internal fun messageRouteLabel(value: MessageRouteOverride): String = stringResource(
    when (value) {
        MessageRouteOverride.Auto -> R.string.developer_route_auto
        MessageRouteOverride.LanOnly -> R.string.developer_route_lan_only
        MessageRouteOverride.RelayOnly -> R.string.developer_route_relay_only
    },
)

@Composable
internal fun fileRouteLabel(value: FileV4RouteOverride): String = stringResource(
    when (value) {
        FileV4RouteOverride.Auto -> R.string.developer_route_auto
        FileV4RouteOverride.LanOnly -> R.string.developer_route_lan_only
        FileV4RouteOverride.TunnelOnly -> R.string.developer_route_tunnel_only
    },
)

@Composable
internal fun dataCutTriggerLabel(value: DataCutTrigger): String = stringResource(
    if (value == DataCutTrigger.Bytes) R.string.developer_fault_after_bytes else R.string.developer_fault_after_seconds,
)

@Composable
internal fun faultRepeatLabel(value: FaultRepeat): String = stringResource(
    if (value == FaultRepeat.Once) R.string.developer_fault_once else R.string.developer_fault_every_attempt,
)

@Composable
internal fun tunnelOperationLabel(value: TunnelRestOperation): String = stringResource(
    when (value) {
        TunnelRestOperation.Availability -> R.string.developer_fault_availability
        TunnelRestOperation.Allocate -> R.string.developer_fault_allocate
        TunnelRestOperation.Ticket -> R.string.developer_fault_ticket
        TunnelRestOperation.Any -> R.string.developer_fault_any
        TunnelRestOperation.Cancel -> R.string.developer_fault_cancel
    },
)

@Composable
internal fun restFaultLabel(error: TunnelRestFaultError): String = stringResource(
    when (error) {
        TunnelRestFaultError.Code7001 -> R.string.developer_rest_7001
        TunnelRestFaultError.Code7003 -> R.string.developer_rest_7003
        TunnelRestFaultError.Code7005 -> R.string.developer_rest_7005
        TunnelRestFaultError.Code7006 -> R.string.developer_rest_7006
        TunnelRestFaultError.Code7007 -> R.string.developer_rest_7007
        TunnelRestFaultError.Code7008 -> R.string.developer_rest_7008
        TunnelRestFaultError.Code2020 -> R.string.developer_rest_2020
        TunnelRestFaultError.Code2021 -> R.string.developer_rest_2021
        TunnelRestFaultError.Code2022 -> R.string.developer_rest_2022
        TunnelRestFaultError.Http503 -> R.string.developer_rest_503
        TunnelRestFaultError.Bare404 -> R.string.developer_rest_404
        TunnelRestFaultError.InvalidResponse -> R.string.developer_rest_invalid
    },
)

@Composable
internal fun serverErrorLabel(error: ServerFaultError): String = when (error) {
    ServerFaultError.Http401 -> "HTTP 401"
    ServerFaultError.Http503 -> "HTTP 503"
    ServerFaultError.Timeout -> stringResource(R.string.developer_timeout)
    ServerFaultError.InvalidResponse -> stringResource(R.string.developer_fault_invalid_response)
    ServerFaultError.CoLinkCode -> stringResource(R.string.developer_fault_code)
}

@Composable
internal fun trafficCategoryLabel(category: String): String = stringResource(
    when (category) {
        "lan" -> R.string.developer_traffic_cat_lan
        "cloud" -> R.string.developer_traffic_cat_cloud
        "tunnel" -> R.string.developer_traffic_cat_tunnel
        "server" -> R.string.developer_traffic_cat_server
        "data" -> R.string.developer_traffic_cat_data
        else -> R.string.developer_traffic_cat_other
    },
)

internal fun trafficFeatureKeyForEvent(event: TrafficEventEntity): String = when {
    event.category == "data" -> "file"
    event.kind.startsWith("message.") -> "message"
    event.kind.startsWith("file.") -> "file"
    event.kind.startsWith("fs.") -> "fs"
    event.kind.startsWith("terminal.") -> "terminal"
    event.kind.startsWith("camera.") -> "camera"
    event.kind.startsWith("music.") -> "music"
    event.kind.startsWith("sysinfo.") -> "sysinfo"
    event.kind.startsWith("system-control.") -> "system-control"
    event.kind.contains("/api/v1/auth") -> "/api/v1/auth"
    event.kind.contains("/api/v1/devices") -> "/api/v1/devices"
    event.kind.contains("/api/v1/notes") -> "/api/v1/notes"
    event.kind.contains("/api/v1/update") -> "/api/v1/update"
    event.kind.contains("/api/v1/tunnels") || event.category == "tunnel" -> "/api/v1/tunnels"
    else -> "other"
}

@Composable
internal fun trafficFeatureFilterLabel(key: String?): String = when (key) {
    null -> stringResource(R.string.developer_traffic_feature)
    "message" -> stringResource(R.string.developer_traffic_feat_message)
    "file" -> stringResource(R.string.developer_traffic_feat_file)
    "fs" -> stringResource(R.string.developer_traffic_feat_fs)
    "terminal" -> stringResource(R.string.developer_traffic_feat_terminal)
    "camera" -> stringResource(R.string.developer_traffic_feat_camera)
    "music" -> stringResource(R.string.developer_traffic_feat_music)
    "sysinfo" -> stringResource(R.string.developer_traffic_feat_sysinfo)
    "system-control" -> stringResource(R.string.developer_traffic_feat_system_control)
    "/api/v1/auth" -> stringResource(R.string.developer_traffic_feat_auth)
    "/api/v1/devices" -> stringResource(R.string.developer_traffic_feat_devices)
    "/api/v1/notes" -> stringResource(R.string.developer_traffic_feat_notes)
    "/api/v1/update" -> stringResource(R.string.developer_traffic_feat_update)
    "/api/v1/tunnels" -> stringResource(R.string.developer_traffic_feat_tunnel)
    else -> stringResource(R.string.developer_traffic_feat_other)
}

@Composable
internal fun trafficDirectionLabel(direction: String?, short: Boolean = false): String = when (direction) {
    null -> stringResource(R.string.developer_traffic_all_directions)
    "in" -> stringResource(if (short) R.string.developer_traffic_dir_in_short else R.string.developer_traffic_dir_in)
    "out" -> stringResource(if (short) R.string.developer_traffic_dir_out_short else R.string.developer_traffic_dir_out)
    else -> direction
}

@Composable
internal fun trafficRouteLabel(route: String?): String = when (route) {
    "lan" -> stringResource(R.string.developer_traffic_route_lan)
    "relay", "cloud" -> stringResource(R.string.developer_traffic_route_relay)
    "server" -> stringResource(R.string.developer_traffic_route_server)
    "tunnel" -> stringResource(R.string.developer_traffic_route_tunnel)
    "none" -> stringResource(R.string.developer_traffic_route_none)
    else -> route ?: "—"
}

@Composable
internal fun trafficStatusLabel(status: String): String = when (status) {
    "ok" -> stringResource(R.string.developer_traffic_status_ok)
    "failed" -> stringResource(R.string.developer_traffic_status_failed)
    "aborted" -> stringResource(R.string.developer_traffic_status_aborted)
    "closed" -> stringResource(R.string.developer_traffic_status_closed)
    "error" -> stringResource(R.string.developer_traffic_status_error)
    else -> status
}

internal fun formatTrafficBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe < 1024L -> "$safe B"
        safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
        safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f MB", safe / (1024.0 * 1024.0))
        else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
    }
}
