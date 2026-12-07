package com.colink.android.ui.navigation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.colink.android.BuildConfig
import com.colink.android.domain.model.CloudStatus
import com.colink.android.domain.model.AppUpdate
import com.colink.android.domain.model.LanPairingRequest
import com.colink.android.domain.model.UpdateDownloadState
import com.colink.android.domain.repository.AuthRepository
import com.colink.android.domain.repository.UpdateRepository
import com.colink.android.data.local.datastore.SettingsDataStore
import com.colink.android.developer.DeveloperActiveItem
import com.colink.android.developer.DeveloperFaultManager
import com.colink.android.developer.DeveloperModeManager
import com.colink.android.network.ConnectionManager
import com.colink.android.network.lan.LanPairingCoordinator
import com.colink.android.util.CoLinkLog
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first

@HiltViewModel
class MainViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val settingsDataStore: SettingsDataStore,
    private val connectionManager: ConnectionManager,
    private val pairingCoordinator: LanPairingCoordinator,
    private val updateRepository: UpdateRepository,
    private val developerModeManager: DeveloperModeManager,
    private val developerFaultManager: DeveloperFaultManager,
) : ViewModel() {
    private val _bootstrapping = MutableStateFlow(true)
    val bootstrapping: StateFlow<Boolean> = _bootstrapping.asStateFlow()
    private val _onboardingCompleted = MutableStateFlow(false)
    val onboardingCompleted: StateFlow<Boolean> = _onboardingCompleted.asStateFlow()
    private val _availableUpdate = MutableStateFlow<AppUpdate?>(null)
    val availableUpdate: StateFlow<AppUpdate?> = _availableUpdate.asStateFlow()
    private val _updateDownloadState = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val updateDownloadState: StateFlow<UpdateDownloadState> = _updateDownloadState.asStateFlow()

    val authenticated: StateFlow<Boolean> =
        authRepository.session
            .map { it != null }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val accountName: StateFlow<String> =
        authRepository.session
            .map { session -> session?.username?.ifBlank { session.email.orEmpty() }.orEmpty() }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    val accountEmail: StateFlow<String> =
        authRepository.session
            .map { it?.email.orEmpty() }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    val serverUrl: StateFlow<String> =
        settingsDataStore.settings
            .map { it.serverUrl }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    val cloudStatus: StateFlow<CloudStatus> =
        connectionManager.cloudState
            .map { it.status }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CloudStatus.Disconnected)

    val pairingRequest: StateFlow<LanPairingRequest?> =
        pairingCoordinator.pendingRequest

    val trafficRecording: StateFlow<Boolean> =
        settingsDataStore.trafficRecordingEnabled
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val developerActiveItems: StateFlow<List<DeveloperActiveItem>> = combine(
        developerModeManager.activeItems,
        developerFaultManager.state,
    ) { routes, faults ->
        buildList {
            addAll(routes)
            fun item(transport: String, kind: String, value: String) {
                add(DeveloperActiveItem("$transport:$kind", value = value, fault = true))
            }
            listOf("lan" to faults.lanDataCut, "tunnel" to faults.tunnelDataCut).forEach { (transport, cut) ->
                if (cut.armed) item(transport, "cut", "cut:${cut.trigger.name}:${cut.threshold}:${cut.repeat.name}")
            }
            if (faults.lanSend.remaining > 0) item("lan", "send", "send:${faults.lanSend.remaining}")
            if (faults.cloudSend.remaining > 0) item("cloud", "send", "send:${faults.cloudSend.remaining}")
            if (faults.tunnelRest.remaining > 0) item("tunnel", "rest", "rest:${faults.tunnelRest.operation.name}:${faults.tunnelRest.error.name}:${faults.tunnelRest.remaining}")
            if (faults.tunnelNode.remaining > 0) item("tunnel", "node", "node:${faults.tunnelNode.mode.name}:${faults.tunnelNode.closeCode}:${faults.tunnelNode.remaining}")
            if (faults.serverApi.remaining > 0) item("server", "rest", "server:${faults.serverApi.error.name}:${faults.serverApi.remaining}")
            if (faults.lanBandwidthKbps > 0) item("lan", "bandwidth", "bandwidth:${faults.lanBandwidthKbps}")
            if (faults.tunnelBandwidthKbps > 0) item("tunnel", "bandwidth", "bandwidth:${faults.tunnelBandwidthKbps}")
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            settingsDataStore.onboardingCompleted.collect { completed ->
                _onboardingCompleted.value = completed
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            authRepository.bootstrap()
            _onboardingCompleted.value = settingsDataStore.onboardingCompleted.first()
            _bootstrapping.value = false
            launch { authRepository.refreshProfile() }
            if (!BuildConfig.DEV_BUILD) {
                checkForUpdates()
            }
        }
    }

    fun resetDeveloperBehavior() {
        developerModeManager.resetAll()
        developerFaultManager.resetAll()
    }

    fun logout() {
        viewModelScope.launch(Dispatchers.IO) {
            connectionManager.stopCloud()
            authRepository.logout()
        }
    }

    fun respondPairing(requestId: String, accepted: Boolean) {
        pairingCoordinator.respond(requestId, accepted)
    }

    fun clearPairing(requestId: String) {
        pairingCoordinator.clear(requestId)
    }

    fun cancelPairing(request: LanPairingRequest) {
        pairingCoordinator.cancel(request.requestId)
    }

    fun startUpdate() {
        val update = _availableUpdate.value ?: return
        if (_updateDownloadState.value is UpdateDownloadState.Downloading) {
            return
        }
        viewModelScope.launch {
            updateRepository.downloadAndInstall(update).collect { state ->
                _updateDownloadState.value = state
            }
        }
    }

    fun completeOnboarding() {
        viewModelScope.launch(Dispatchers.IO) {
            settingsDataStore.completeOnboarding()
        }
    }

    fun onInstallerReturned() {
        if (_updateDownloadState.value is UpdateDownloadState.Installing) {
            _updateDownloadState.value = UpdateDownloadState.Idle
        }
    }

    fun dismissUpdate() {
        if (_updateDownloadState.value is UpdateDownloadState.Downloading) {
            return
        }
        _availableUpdate.value = null
        _updateDownloadState.value = UpdateDownloadState.Idle
    }

    private suspend fun checkForUpdates() {
        updateRepository.checkForUpdate()
            .onSuccess { update ->
                _availableUpdate.value = update
                _updateDownloadState.value = UpdateDownloadState.Idle
            }
            .onFailure { error -> CoLinkLog.w("Update", "update check failed", error) }
    }
}
