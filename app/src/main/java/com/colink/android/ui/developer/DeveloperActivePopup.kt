package com.colink.android.ui.developer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Traffic
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.colink.android.R
import com.colink.android.developer.DeveloperActiveItem
import com.colink.android.developer.DeveloperRoutePlane
import com.colink.android.developer.ServerFaultError
import com.colink.android.developer.TunnelRestFaultError
import com.colink.android.developer.TunnelRestOperation
import com.colink.android.ui.components.BadgeChip
import com.colink.android.ui.components.ContentGroupItem

private class PopupLayoutBounds {
    var minX: Int = 0
    var maxX: Int = 0
    var minY: Int = 0
    var maxY: Int = 0
}

private val CollapsedBubbleSize = 40.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeveloperActivePopup(
    items: List<DeveloperActiveItem>,
    trafficRecording: Boolean = false,
    onResetAll: () -> Unit,
    onOpenDeveloper: (String?) -> Unit,
    onOpenTraffic: () -> Unit = {},
    defaultBottomPadding: Dp = 0.dp,
    dragFractionX: Float? = null,
    dragFractionY: Float? = null,
    onDragFractionChange: ((Float, Float) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty() && !trafficRecording) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    var internalFractionX by rememberSaveable { mutableStateOf<Float?>(null) }
    var internalFractionY by rememberSaveable { mutableStateOf<Float?>(null) }
    val activeFractionX = dragFractionX ?: internalFractionX
    val activeFractionY = dragFractionY ?: internalFractionY
    val updateFraction: (Float, Float) -> Unit = { fx, fy ->
        if (onDragFractionChange != null) {
            onDragFractionChange(fx, fy)
        } else {
            internalFractionX = fx
            internalFractionY = fy
        }
    }

    val density = LocalDensity.current
    val horizontalMarginPx = with(density) { 12.dp.roundToPx() }
    val verticalMarginPx = with(density) { 8.dp.roundToPx() }
    val defaultBottomPaddingPx = with(density) { defaultBottomPadding.roundToPx() }
    val layoutBounds = remember { PopupLayoutBounds() }
    var overlayCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var cardCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    Layout(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding()
            .imePadding()
            .onGloballyPositioned { overlayCoords = it },
        content = {
            Card(
                modifier = Modifier
                    .onGloballyPositioned { cardCoords = it }
                    .draggableInOverlay(
                        overlayCoordsProvider = { overlayCoords },
                        cardCoordsProvider = { cardCoords },
                        bounds = layoutBounds,
                        fractionX = activeFractionX,
                        fractionY = activeFractionY,
                        onFractionChange = updateFraction,
                    ),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
            ) {
                AnimatedContent(
                    targetState = expanded,
                    contentAlignment = Alignment.Center,
                    transitionSpec = {
                        (fadeIn(tween(durationMillis = 180, delayMillis = 50)) +
                            scaleIn(initialScale = 0.96f, animationSpec = tween(200)))
                            .togetherWith(fadeOut(tween(durationMillis = 110)))
                            .using(
                                SizeTransform(
                                    clip = true,
                                    sizeAnimationSpec = { _, _ ->
                                        tween(durationMillis = 240, easing = FastOutSlowInEasing)
                                    },
                                ),
                            )
                    },
                    label = "developerPopupContent",
                ) { isExpanded ->
                    if (!isExpanded) {
                        Box(
                            modifier = Modifier
                                .size(CollapsedBubbleSize)
                                .clickable { expanded = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.BugReport,
                                contentDescription = stringResource(R.string.developer_expand),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .widthIn(max = 520.dp)
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { expanded = false }
                                    .padding(start = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.BugReport,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = if (items.isNotEmpty()) {
                                        stringResource(R.string.developer_active_count, items.size)
                                    } else {
                                        stringResource(R.string.developer_popup_title_default)
                                    },
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (trafficRecording) {
                                    BadgeChip(
                                        text = stringResource(R.string.developer_traffic_recording_badge),
                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                                IconButton(
                                    onClick = { expanded = false },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ExpandMore,
                                        contentDescription = stringResource(R.string.developer_collapse),
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }

                            if (items.isNotEmpty()) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    items.forEachIndexed { idx, item ->
                                        ContentGroupItem(
                                            isFirst = idx == 0,
                                            isLast = idx == items.lastIndex,
                                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                        ) {
                                            Text(
                                                text = activeItemLabel(item),
                                                style = MaterialTheme.typography.bodySmall,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        expanded = false
                                                        onOpenDeveloper(item.id.substringBefore(':'))
                                                    }
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }

                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                            ) {
                                TextButton(
                                    onClick = {
                                        expanded = false
                                        onOpenTraffic()
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Traffic,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(stringResource(R.string.developer_popup_traffic), maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = {
                                        expanded = false
                                        onOpenDeveloper(null)
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Settings,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(stringResource(R.string.developer_popup_settings), maxLines = 1)
                                }
                                if (items.isNotEmpty()) {
                                    Button(
                                        onClick = onResetAll,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.error,
                                            contentColor = MaterialTheme.colorScheme.onError,
                                        ),
                                    ) {
                                        Text(stringResource(R.string.developer_reset_all), maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
    ) { measurables, constraints ->
        val maxChildWidth = (constraints.maxWidth - horizontalMarginPx * 2).coerceAtLeast(0)
        val maxChildHeight = (constraints.maxHeight - verticalMarginPx * 2).coerceAtLeast(0)
        val childConstraints = constraints.copy(
            minWidth = 0,
            minHeight = 0,
            maxWidth = maxChildWidth,
            maxHeight = maxChildHeight,
        )
        val placeable = measurables.first().measure(childConstraints)
        val containerW = constraints.maxWidth
        val containerH = constraints.maxHeight
        val minX = horizontalMarginPx
        val maxX = (containerW - horizontalMarginPx - placeable.width).coerceAtLeast(minX)
        val minY = verticalMarginPx
        val maxY = (containerH - verticalMarginPx - placeable.height).coerceAtLeast(minY)
        layoutBounds.minX = minX
        layoutBounds.maxX = maxX
        layoutBounds.minY = minY
        layoutBounds.maxY = maxY

        val fx = activeFractionX
        val fy = activeFractionY
        val x = if (fx != null) {
            (minX + fx.coerceIn(0f, 1f) * (maxX - minX)).roundToInt().coerceIn(minX, maxX)
        } else {
            ((minX + maxX) / 2f).roundToInt().coerceIn(minX, maxX)
        }
        val y = if (fy != null) {
            (minY + fy.coerceIn(0f, 1f) * (maxY - minY)).roundToInt().coerceIn(minY, maxY)
        } else {
            (containerH - defaultBottomPaddingPx - placeable.height).coerceIn(minY, maxY)
        }
        layout(containerW, containerH) {
            placeable.place(x, y)
        }
    }
}

/**
 * Enables dragging the popup anywhere inside the overlay bounds using stationary overlay coordinates
 * so moving the card never causes pointer-delta oscillation.
 */
@Composable
private fun Modifier.draggableInOverlay(
    overlayCoordsProvider: () -> LayoutCoordinates?,
    cardCoordsProvider: () -> LayoutCoordinates?,
    bounds: PopupLayoutBounds,
    fractionX: Float?,
    fractionY: Float?,
    onFractionChange: (Float, Float) -> Unit,
): Modifier {
    val currentFractionX by rememberUpdatedState(fractionX)
    val currentFractionY by rememberUpdatedState(fractionY)
    val currentOnFractionChange by rememberUpdatedState(onFractionChange)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(
                requireUnconsumed = false,
                pass = PointerEventPass.Initial,
            )
            val overlay = overlayCoordsProvider()
            val card = cardCoordsProvider()
            if (overlay == null || card == null || !overlay.isAttached || !card.isAttached) {
                return@awaitEachGesture
            }

            val downPos = overlay.localPositionOf(card, down.position)
            var lastPos = downPos
            var isDragging = false
            var dragFracX = currentFractionX ?: 0.5f
            var dragFracY = currentFractionY ?: 1f

            while (true) {
                val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break

                val currentOverlay = overlayCoordsProvider()
                val currentCard = cardCoordsProvider()
                if (currentOverlay == null || currentCard == null || !currentOverlay.isAttached || !currentCard.isAttached) {
                    break
                }
                val currentPos = currentOverlay.localPositionOf(currentCard, change.position)
                val delta = if (!isDragging) {
                    val totalMove = currentPos - downPos
                    if (totalMove.getDistance() <= viewConfiguration.touchSlop) {
                        continue
                    }
                    isDragging = true
                    val cardTopLeft = currentOverlay.localPositionOf(currentCard, Offset.Zero)
                    val spanX = (bounds.maxX - bounds.minX).toFloat()
                    val spanY = (bounds.maxY - bounds.minY).toFloat()
                    dragFracX = if (spanX > 0f) {
                        ((cardTopLeft.x - bounds.minX) / spanX).coerceIn(0f, 1f)
                    } else {
                        currentFractionX ?: 0.5f
                    }
                    dragFracY = if (spanY > 0f) {
                        ((cardTopLeft.y - bounds.minY) / spanY).coerceIn(0f, 1f)
                    } else {
                        currentFractionY ?: 1f
                    }
                    totalMove
                } else {
                    currentPos - lastPos
                }
                lastPos = currentPos

                change.consume()
                val spanX = (bounds.maxX - bounds.minX).toFloat()
                val spanY = (bounds.maxY - bounds.minY).toFloat()
                if (spanX > 0f) {
                    val curX = bounds.minX + dragFracX * spanX
                    val nextX = (curX + delta.x).coerceIn(bounds.minX.toFloat(), bounds.maxX.toFloat())
                    dragFracX = ((nextX - bounds.minX) / spanX).coerceIn(0f, 1f)
                }
                if (spanY > 0f) {
                    val curY = bounds.minY + dragFracY * spanY
                    val nextY = (curY + delta.y).coerceIn(bounds.minY.toFloat(), bounds.maxY.toFloat())
                    dragFracY = ((nextY - bounds.minY) / spanY).coerceIn(0f, 1f)
                }
                currentOnFractionChange(dragFracX, dragFracY)
            }
        }
    }
}

@Composable
private fun activeItemLabel(item: DeveloperActiveItem): String {
    if (item.fault) {
        val parts = item.value.split(':')
        val transport = when (item.id.substringBefore(':')) {
            "lan" -> "LAN"
            "cloud" -> "Cloud WS"
            "tunnel" -> "Tunnel"
            else -> "Server API"
        }
        val detail = when (parts.first()) {
            "cut" -> {
                val bytes = parts.getOrNull(1) == "Bytes"
                val amount = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                val trigger = stringResource(if (bytes) R.string.developer_fault_threshold_mb else R.string.developer_fault_threshold_seconds)
                val repeat = stringResource(if (parts.getOrNull(3) == "Once") R.string.developer_fault_once else R.string.developer_fault_every_attempt)
                "${stringResource(R.string.developer_stream_cut)} · $trigger: ${if (bytes) amount / 1024L / 1024L else amount} · $repeat"
            }
            "rest" -> {
                val op = runCatching { TunnelRestOperation.valueOf(parts.getOrElse(1) { "Any" }) }.getOrDefault(TunnelRestOperation.Any)
                val err = runCatching { TunnelRestFaultError.valueOf(parts.getOrElse(2) { "Http503" }) }.getOrDefault(TunnelRestFaultError.Http503)
                val rem = parts.getOrElse(3) { "0" }.toIntOrNull() ?: 0
                "${tunnelOperationLabel(op)} · ${restFaultLabel(err)} · ${stringResource(R.string.developer_fault_remaining, rem)}"
            }
            "send" -> {
                val rem = parts.getOrElse(1) { "0" }.toIntOrNull() ?: 0
                "${stringResource(R.string.developer_send_failure)} · ${stringResource(R.string.developer_fault_remaining, rem)}"
            }
            "bandwidth" -> "${stringResource(R.string.developer_fault_bandwidth)} · ${parts.getOrElse(1) { "0" }} KB/s"
            "node" -> {
                val connect = parts.getOrNull(1) == "Connect"
                val code = parts.getOrElse(2) { "" }
                val rem = parts.getOrElse(3) { "0" }.toIntOrNull() ?: 0
                val modeStr = stringResource(if (connect) R.string.developer_node_connect else R.string.developer_node_close)
                val codePart = if (!connect && code.isNotBlank()) " ($code)" else ""
                "$modeStr$codePart · ${stringResource(R.string.developer_fault_remaining, rem)}"
            }
            "server" -> {
                val err = runCatching { ServerFaultError.valueOf(parts.getOrElse(1) { "Http503" }) }.getOrDefault(ServerFaultError.Http503)
                val rem = parts.getOrElse(2) { "0" }.toIntOrNull() ?: 0
                "${serverErrorLabel(err)} · ${stringResource(R.string.developer_fault_remaining, rem)}"
            }
            else -> stringResource(R.string.developer_fault_injection)
        }
        return "$transport: $detail"
    }
    val plane = stringResource(
        if (item.plane == DeveloperRoutePlane.Messages) R.string.developer_envelopes_title else R.string.developer_file_data_title,
    )
    val route = stringResource(
        when (item.value) {
            "LanOnly" -> R.string.developer_route_lan_only
            "RelayOnly" -> R.string.developer_route_relay_only
            "TunnelOnly" -> R.string.developer_route_tunnel_only
            else -> R.string.developer_route_auto
        },
    )
    return if (item.deviceName == null) {
        stringResource(R.string.developer_active_global_route, plane, route)
    } else {
        stringResource(R.string.developer_active_device_route, plane, item.deviceName, route)
    }
}
