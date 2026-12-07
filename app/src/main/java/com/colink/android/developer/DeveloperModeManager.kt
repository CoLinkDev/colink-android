package com.colink.android.developer

import com.colink.android.data.local.datastore.SettingsDataStore
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class MessageRouteOverride { Auto, LanOnly, RelayOnly }
enum class FileV4RouteOverride { Auto, LanOnly, TunnelOnly }
enum class DeveloperRoutePlane { Messages, Files }

fun FileV4RouteOverride.allowsLan(): Boolean = this != FileV4RouteOverride.TunnelOnly
fun FileV4RouteOverride.allowsTunnel(): Boolean = this != FileV4RouteOverride.LanOnly

fun availableFileV4Routes(
    override: FileV4RouteOverride,
    lanAvailable: Boolean,
    tunnelAvailable: Boolean,
): List<String> = buildList {
    if (override.allowsLan() && lanAvailable) add("lan")
    if (override.allowsTunnel() && tunnelAvailable) add("tunnel")
}

data class DeveloperActiveItem(
    val id: String,
    val plane: DeveloperRoutePlane? = null,
    val deviceName: String? = null,
    val value: String,
    val fault: Boolean = false,
)

data class DeveloperRouteOverrides(
    val globalMessages: MessageRouteOverride = MessageRouteOverride.Auto,
    val messageDevices: Map<String, MessageRouteOverride> = emptyMap(),
    val globalFiles: FileV4RouteOverride = FileV4RouteOverride.Auto,
    val fileDevices: Map<String, FileV4RouteOverride> = emptyMap(),
) {
    fun messages(deviceId: String): MessageRouteOverride = messageDevices[deviceId] ?: globalMessages
    fun files(deviceId: String): FileV4RouteOverride = fileDevices[deviceId] ?: globalFiles
}

@Singleton
class DeveloperModeManager @Inject constructor(
    private val settingsDataStore: SettingsDataStore,
    private val faultManager: DeveloperFaultManager? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _routes = MutableStateFlow(DeveloperRouteOverrides())
    val routes: StateFlow<DeveloperRouteOverrides> = _routes.asStateFlow()

    private val _deviceNames = MutableStateFlow<Map<String, String>>(emptyMap())
    private val _activeItems = MutableStateFlow<List<DeveloperActiveItem>>(emptyList())
    val activeItems: StateFlow<List<DeveloperActiveItem>> = _activeItems.asStateFlow()

    val enabled = settingsDataStore.developerModeEnabled

    fun messageRoute(deviceId: String): MessageRouteOverride = _routes.value.messages(deviceId)
    fun fileRoute(deviceId: String): FileV4RouteOverride = _routes.value.files(deviceId)

    fun setGlobalMessageRoute(value: MessageRouteOverride) {
        _routes.value = _routes.value.copy(globalMessages = value)
        refreshActiveItems()
    }

    fun setMessageRoute(deviceId: String, deviceName: String, value: MessageRouteOverride?) {
        _deviceNames.value += (deviceId to deviceName)
        _routes.value = _routes.value.copy(
            messageDevices = _routes.value.messageDevices.toMutableMap().apply {
                if (value == null) remove(deviceId) else put(deviceId, value)
            },
        )
        refreshActiveItems()
    }

    fun setGlobalFileRoute(value: FileV4RouteOverride) {
        _routes.value = _routes.value.copy(globalFiles = value)
        refreshActiveItems()
    }

    fun setFileRoute(deviceId: String, deviceName: String, value: FileV4RouteOverride?) {
        _deviceNames.value += (deviceId to deviceName)
        _routes.value = _routes.value.copy(
            fileDevices = _routes.value.fileDevices.toMutableMap().apply {
                if (value == null) remove(deviceId) else put(deviceId, value)
            },
        )
        refreshActiveItems()
    }

    fun setEnabled(enabled: Boolean) {
        if (!enabled) resetAll()
        scope.launch { settingsDataStore.setDeveloperModeEnabled(enabled) }
    }

    fun resetAll() {
        _routes.value = DeveloperRouteOverrides()
        _deviceNames.value = emptyMap()
        _activeItems.value = emptyList()
        faultManager?.resetAll()
        scope.launch { settingsDataStore.disableDeveloperBehavior() }
    }

    private fun refreshActiveItems() {
        val state = _routes.value
        val names = _deviceNames.value
        _activeItems.value = buildList {
            if (state.globalMessages != MessageRouteOverride.Auto) {
                add(DeveloperActiveItem("messages:global", DeveloperRoutePlane.Messages, null, state.globalMessages.name))
            }
            state.messageDevices.forEach { (deviceId, value) ->
                add(DeveloperActiveItem("messages:$deviceId", DeveloperRoutePlane.Messages, names[deviceId] ?: deviceId.take(8), value.name))
            }
            if (state.globalFiles != FileV4RouteOverride.Auto) {
                add(DeveloperActiveItem("files:global", DeveloperRoutePlane.Files, null, state.globalFiles.name))
            }
            state.fileDevices.forEach { (deviceId, value) ->
                add(DeveloperActiveItem("files:$deviceId", DeveloperRoutePlane.Files, names[deviceId] ?: deviceId.take(8), value.name))
            }
        }
    }
}
