package com.colink.android.ui.transfers

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.content.Context
import com.colink.android.R
import com.colink.android.domain.model.FileTransfer
import com.colink.android.domain.repository.DeviceRepository
import com.colink.android.domain.repository.FileTransferRepository
import com.colink.android.network.ConnectionManager
import com.colink.android.network.filev4.FileV4Selection
import com.colink.android.util.LocaleHelper
import com.colink.android.network.transfer.buildFileOffer
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TransfersUiState(
    val message: String? = null,
    val localDeviceId: String? = null,
)

@HiltViewModel
class TransfersViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    fileTransferRepository: FileTransferRepository,
    private val deviceRepository: DeviceRepository,
    private val connectionManager: ConnectionManager,
) : ViewModel() {
    val transfers: StateFlow<List<FileTransfer>> =
        fileTransferRepository.transfers.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            emptyList(),
        )
    val devices = deviceRepository.devices.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        emptyList(),
    )

    private val _uiState = MutableStateFlow(TransfersUiState())
    val uiState: StateFlow<TransfersUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val identity = deviceRepository.localDeviceIdentity()
                ?: deviceRepository.ensureLocalDeviceIdentity().getOrNull()
            _uiState.update { it.copy(localDeviceId = identity?.deviceId) }
        }
    }

    fun accept(sessionId: String) {
        val localizedContext = LocaleHelper.localized(context)
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(message = null) }
            val result = connectionManager.acceptFileOffer(sessionId)
            _uiState.update {
                it.copy(
                    message = result.exceptionOrNull()?.message ?: localizedContext.getString(R.string.toast_transfer_accepted),
                )
            }
        }
    }

    fun reject(sessionId: String) {
        val localizedContext = LocaleHelper.localized(context)
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(message = null) }
            val result = connectionManager.rejectFileOffer(sessionId)
            _uiState.update {
                it.copy(
                    message = result.exceptionOrNull()?.message ?: localizedContext.getString(R.string.toast_transfer_rejected),
                )
            }
        }
    }

    fun cancel(sessionId: String) {
        val localizedContext = LocaleHelper.localized(context)
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(message = null) }
            val result = connectionManager.cancelTransfer(sessionId)
            _uiState.update {
                it.copy(
                    message = result.exceptionOrNull()?.message ?: localizedContext.getString(R.string.toast_transfer_cancelled),
                )
            }
        }
    }

    fun send(contentResolver: ContentResolver, targetDeviceId: String?, uri: Uri?) {
        sendBatch(contentResolver, targetDeviceId, uri?.let(::listOf).orEmpty())
    }

    fun sendBatch(contentResolver: ContentResolver, targetDeviceId: String?, uris: List<Uri>) {
        val localizedContext = LocaleHelper.localized(context)
        viewModelScope.launch(Dispatchers.IO) {
            if (targetDeviceId == null || uris.isEmpty()) {
                _uiState.update {
                    it.copy(message = localizedContext.getString(R.string.toast_select_device_and_file))
                }
                return@launch
            }
            _uiState.update { it.copy(message = null) }
            when (connectionManager.selectFileTransfer(targetDeviceId)) {
                FileV4Selection.V4 -> {
                    val result = connectionManager.sendFileV4(targetDeviceId, uris)
                    _uiState.update { state -> state.copy(message = result.exceptionOrNull()?.message) }
                    return@launch
                }
                FileV4Selection.RouteUnavailable -> {
                    _uiState.update { state ->
                        state.copy(message = localizedContext.getString(R.string.file_v4_route_unavailable))
                    }
                    return@launch
                }
                FileV4Selection.Legacy -> Unit
            }
            if (uris.size != 1) {
                _uiState.update { state ->
                    state.copy(message = localizedContext.getString(R.string.file_v4_multiple_unsupported))
                }
                return@launch
            }
            sendLegacy(contentResolver, targetDeviceId, uris.single(), localizedContext)
        }
    }

    fun sendTree(targetDeviceId: String?, treeUri: Uri?) {
        val localizedContext = LocaleHelper.localized(context)
        viewModelScope.launch(Dispatchers.IO) {
            if (targetDeviceId == null || treeUri == null) {
                _uiState.update { it.copy(message = localizedContext.getString(R.string.toast_select_device_and_file)) }
                return@launch
            }
            _uiState.update { it.copy(message = null) }
            val result = connectionManager.sendFileV4Tree(targetDeviceId, treeUri)
            _uiState.update { state -> state.copy(message = result.exceptionOrNull()?.message) }
        }
    }

    private suspend fun sendLegacy(
        contentResolver: ContentResolver,
        targetDeviceId: String,
        uri: Uri,
        localizedContext: Context,
    ) {

        val prepared = connectionManager
            .beginOutgoingTransfer(contentResolver, targetDeviceId, uri)
            .getOrElse {
                _uiState.update { state -> state.copy(message = it.message) }
                return
            }
        val offer = runCatching {
            buildFileOffer(
                contentResolver,
                uri,
                prepared.algorithm,
                prepared.sessionId,
            )
        }.getOrElse {
            connectionManager.failOutgoingTransfer(prepared.sessionId, it.message)
            _uiState.update { state -> state.copy(message = it.message) }
            return
        }
        val result = connectionManager.sendFileOffer(targetDeviceId, offer)
        _uiState.update { state -> state.copy(message = result.exceptionOrNull()?.message) }
    }

    fun clearMessage() {
        _uiState.update { it.copy(message = null) }
    }
}
