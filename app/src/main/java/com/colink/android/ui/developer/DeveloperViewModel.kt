package com.colink.android.ui.developer

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.colink.android.R
import com.colink.android.data.local.diagnostics.DiagnosticLogStore
import com.colink.android.data.local.datastore.SettingsDataStore
import com.colink.android.data.local.db.entity.TrafficEventEntity
import com.colink.android.developer.DataCutFault
import com.colink.android.developer.DataCutTrigger
import com.colink.android.developer.DataRouteTarget
import com.colink.android.developer.DeveloperFaultManager
import com.colink.android.developer.DeveloperFaultState
import com.colink.android.developer.DeveloperModeManager
import com.colink.android.developer.DeveloperRouteOverrides
import com.colink.android.developer.FaultRepeat
import com.colink.android.developer.FileV4RouteOverride
import com.colink.android.developer.MessageRouteOverride
import com.colink.android.developer.TunnelRestFault
import com.colink.android.developer.TunnelRestFaultError
import com.colink.android.developer.TunnelRestOperation
import com.colink.android.developer.TrafficMonitor
import com.colink.android.domain.model.Device
import com.colink.android.domain.repository.DeviceRepository
import com.colink.android.util.LocaleHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class DeveloperViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val developerModeManager: DeveloperModeManager,
    private val developerFaultManager: DeveloperFaultManager,
    private val trafficMonitor: TrafficMonitor,
    private val settingsDataStore: SettingsDataStore,
    private val diagnosticLogStore: DiagnosticLogStore,
    deviceRepository: DeviceRepository,
    private val connectionManager: com.colink.android.network.ConnectionManager,
) : ViewModel() {
    val enabled: StateFlow<Boolean> = developerModeManager.enabled.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        false,
    )

    private val localDeviceId = MutableStateFlow<String?>(null)

    val routes: StateFlow<DeveloperRouteOverrides> = developerModeManager.routes
    val faults: StateFlow<DeveloperFaultState> = developerFaultManager.state
    val devices: StateFlow<List<Device>> = combine(
        deviceRepository.devices,
        localDeviceId,
    ) { allDevices, selfId ->
        allDevices.filter { it.deviceId != selfId && !it.deviceSources.contains("local") }
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch(Dispatchers.IO) {
            localDeviceId.value = deviceRepository.localDeviceIdentity()?.deviceId
        }
    }
    val trafficEvents = trafficMonitor.events
    val trafficCount = trafficMonitor.count
    val trafficDropped = trafficMonitor.dropped
    val trafficRecording = settingsDataStore.trafficRecordingEnabled.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        false,
    )

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun setEnabled(enabled: Boolean) {
        developerModeManager.setEnabled(enabled)
    }

    fun setGlobalMessageRoute(value: MessageRouteOverride) = developerModeManager.setGlobalMessageRoute(value)

    fun setMessageRoute(device: Device, value: MessageRouteOverride?) =
        developerModeManager.setMessageRoute(device.deviceId, device.name, value)

    fun clearMessageDeviceOverrides() {
        developerModeManager.routes.value.messageDevices.keys.toList().forEach { deviceId ->
            developerModeManager.setMessageRoute(deviceId, "", null)
        }
    }

    fun setGlobalFileRoute(value: FileV4RouteOverride) = developerModeManager.setGlobalFileRoute(value)

    fun setFileRoute(device: Device, value: FileV4RouteOverride?) =
        developerModeManager.setFileRoute(device.deviceId, device.name, value)

    fun clearFileDeviceOverrides() {
        developerModeManager.routes.value.fileDevices.keys.toList().forEach { deviceId ->
            developerModeManager.setFileRoute(deviceId, "", null)
        }
    }

    fun setDataCutFault(
        target: DataRouteTarget,
        trigger: DataCutTrigger,
        threshold: Long,
        repeat: FaultRepeat,
        armed: Boolean,
    ) = developerFaultManager.setDataCut(DataCutFault(target, trigger, threshold, repeat, armed))

    fun setTunnelRestFault(
        operation: TunnelRestOperation,
        error: TunnelRestFaultError,
        count: Int,
    ) = developerFaultManager.setTunnelRest(TunnelRestFault(operation, error, count))

    fun setBandwidthKbps(target: DataRouteTarget, value: Int) = developerFaultManager.setBandwidthKbps(target, value)
    fun setSendFailure(lan: Boolean, value: com.colink.android.developer.EnvelopeSendFault) = developerFaultManager.setSendFailure(lan, value)
    fun setTunnelNode(value: com.colink.android.developer.TunnelNodeFault) = developerFaultManager.setTunnelNode(value)
    fun setServerApi(value: com.colink.android.developer.ServerApiFault) = developerFaultManager.setServerApi(value)
    fun resetAll() = developerModeManager.resetAll()
    val activeRoutes = developerModeManager.activeItems
    fun disconnect(lan: Boolean, deviceId: String?) {
        val success = if (lan) {
            val targets = deviceId?.let(::listOf) ?: devices.value.map { it.deviceId }
            targets.map { connectionManager.dropLanForDeveloper(it) }.any { it }
        } else connectionManager.dropCloudForDeveloper()
        _message.value = LocaleHelper.localized(context).getString(if (success) R.string.developer_disconnected else R.string.developer_no_connection)
    }

    fun setTrafficRecording(enabled: Boolean) {
        trafficMonitor.setRecording(enabled)
    }

    fun clearTraffic(onCleared: () -> Unit = {}) {
        viewModelScope.launch {
            trafficMonitor.clear().join()
            onCleared()
        }
    }

    suspend fun queryTraffic(
        filter: com.colink.android.developer.TrafficFilter,
        afterId: Long? = null,
        beforeId: Long? = null,
    ) = trafficMonitor.query(filter, afterId, beforeId)

    fun exportTraffic(uri: Uri, filter: com.colink.android.developer.TrafficFilter) {
        val localizedContext = LocaleHelper.localized(context)
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                checkNotNull(context.contentResolver.openOutputStream(uri)).use { output ->
                    trafficMonitor.exportJsonl(output, filter)
                }
            }
            _message.value = localizedContext.getString(
                if (result.isSuccess) R.string.developer_traffic_exported else R.string.developer_traffic_export_failed,
            )
        }
    }

    fun exportDiagnostics(uri: Uri, fromMillis: Long) {
        val localizedContext = LocaleHelper.localized(context)
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val outputStream = checkNotNull(context.contentResolver.openOutputStream(uri)) {
                    "Unable to open diagnostic export destination"
                }
                outputStream.use { diagnosticLogStore.export(fromMillis, System.currentTimeMillis(), it) }
            }
            _message.update {
                localizedContext.getString(
                    if (result.isSuccess) R.string.diagnostics_exported else R.string.diagnostics_export_failed,
                )
            }
        }
    }

    fun clearMessage() {
        _message.value = null
    }
}
