package com.wayspan.android.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.wayspan.android.bridge.CoreRepository
import com.wayspan.android.bridge.CoreUiState
import com.wayspan.android.transfer.FileTransferManager
import com.wayspan.android.util.PairingUriParser
import com.wayspan.android.util.PairingUriValidationResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MainActionState(
    val pairingUriDraft: String = "",
    val pairingValidation: PairingUriValidationResult? = null,
    val isPairingBusy: Boolean = false,
    val isSelftestRunning: Boolean = false,
    val isTransferBusy: Boolean = false,
    val transferStatusMessage: String? = null,
    val bannerMessage: String? = null,
)

class MainViewModel(
    val repository: CoreRepository,
    private val transferManager: FileTransferManager,
) : ViewModel() {

    val coreState: StateFlow<CoreUiState> = repository.uiState
    val routePolicyViewModel: RoutePolicyViewModel = RoutePolicyViewModel(repository, viewModelScope)

    private val _actionState = MutableStateFlow(MainActionState())
    val actionState: StateFlow<MainActionState> = _actionState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.initialize()
        }
    }

    fun toggleDemoMode(enabled: Boolean) {
        viewModelScope.launch {
            repository.setDemoMode(enabled)
                .onSuccess {
                    postBanner(if (enabled) "Demo Mode enabled (offline simulation active)" else "Switched to live Rust + iroh engine")
                }
                .onFailure { err ->
                    postBanner(err.message ?: "Failed to toggle Demo Mode")
                }
        }
    }

    fun setNotificationMirroringEnabled(enabled: Boolean) {
        repository.setNotificationMirroringEnabled(enabled)
    }

    fun sendClipboardText(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            postBanner("Enter or copy text before syncing clipboard.")
            return
        }
        val deviceId = coreState.value.selectedDeviceId
            ?: coreState.value.connectionStatus.activeDeviceId
            ?: run {
                postBanner("Pair a Mac (or enable Demo Mode) before syncing clipboard.")
                return
            }
        viewModelScope.launch {
            repository.sendClipboard(deviceId, trimmed)
                .onSuccess { postBanner("Clipboard synced over active route.") }
                .onFailure { postBanner(it.message ?: "Clipboard sync failed.") }
        }
    }

    fun runLoopbackSelftest() {
        if (_actionState.value.isSelftestRunning) return
        viewModelScope.launch {
            _actionState.update { it.copy(isSelftestRunning = true) }
            repository.runLocalLoopbackSelftest()
                .onSuccess { report ->
                    postBanner(report.summary)
                }
                .onFailure { err ->
                    postBanner("Loopback self-test failed: ${err.message}")
                }
            _actionState.update { it.copy(isSelftestRunning = false) }
        }
    }

    fun onPairingUriChanged(rawUri: String) {
        val validation = if (rawUri.isBlank()) null else PairingUriParser.parse(rawUri)
        _actionState.update {
            it.copy(
                pairingUriDraft = rawUri,
                pairingValidation = validation,
            )
        }
    }

    fun redeemCurrentPairingUri(customLabel: String = "") {
        val raw = _actionState.value.pairingUriDraft.trim()
        val parsed = PairingUriParser.parse(raw)
        _actionState.update { it.copy(pairingValidation = parsed) }
        if (parsed is PairingUriValidationResult.Invalid) {
            postBanner(parsed.reason)
            return
        }
        viewModelScope.launch {
            _actionState.update { it.copy(isPairingBusy = true) }
            repository.redeemPairingUri(raw, customLabel)
                .onSuccess { device ->
                    _actionState.update {
                        it.copy(
                            pairingUriDraft = "",
                            pairingValidation = null,
                            isPairingBusy = false,
                        )
                    }
                    postBanner("Paired with ${device.deviceName}")
                }
                .onFailure { err ->
                    _actionState.update { it.copy(isPairingBusy = false) }
                    postBanner("Pairing failed: ${err.message}")
                }
        }
    }

    fun revokeDevice(deviceId: String) {
        viewModelScope.launch {
            repository.revokeDevice(deviceId)
                .onSuccess { postBanner("Device revoked and session terminated.") }
                .onFailure { postBanner("Revoke failed: ${it.message}") }
        }
    }

    fun selectDevice(deviceId: String) {
        viewModelScope.launch {
            repository.selectDevice(deviceId)
        }
    }

    fun sendSingleFile(uri: Uri) {
        val deviceId = coreState.value.selectedDeviceId ?: run {
            postBanner("Pair a Mac (or enable Demo Mode) before sending files.")
            return
        }
        viewModelScope.launch {
            _actionState.update { it.copy(isTransferBusy = true, transferStatusMessage = "Hashing & transferring file…") }
            transferManager.sendSingleUri(deviceId, uri)
                .onSuccess { receipt ->
                    postBanner("Verified ${receipt.fileName} (SHA-256 ${receipt.sha256Hex.take(12)}…)")
                }
                .onFailure { err ->
                    postBanner("File transfer failed: ${err.message}")
                }
            _actionState.update { it.copy(isTransferBusy = false, transferStatusMessage = null) }
        }
    }

    fun sendPhotoBatch(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val deviceId = coreState.value.selectedDeviceId ?: run {
            postBanner("Pair a Mac (or enable Demo Mode) before sending photos.")
            return
        }
        viewModelScope.launch {
            _actionState.update {
                it.copy(
                    isTransferBusy = true,
                    transferStatusMessage = "Staging & verifying ${uris.size.coerceAtMost(FileTransferManager.MAX_PHOTO_BATCH_SIZE)} photos…",
                )
            }
            transferManager.sendPhotoBatchUris(deviceId, uris)
                .onSuccess { receipt ->
                    postBanner(
                        "Batch ${receipt.batchId}: ${receipt.deliveredFiles}/${receipt.totalFiles} verified (${receipt.corruptFiles} corrupt)",
                    )
                }
                .onFailure { err ->
                    postBanner("Photo batch failed: ${err.message}")
                }
            _actionState.update { it.copy(isTransferBusy = false, transferStatusMessage = null) }
        }
    }

    fun notifyWake() {
        if (!coreState.value.isSyncEnabled && !coreState.value.isDemoMode) return
        viewModelScope.launch {
            repository.notifySystemWake()
        }
    }

    fun clearBanner() {
        _actionState.update { it.copy(bannerMessage = null) }
        repository.clearError()
    }

    private fun postBanner(message: String) {
        _actionState.update { it.copy(bannerMessage = message) }
    }

    class Factory(
        private val repository: CoreRepository,
        private val transferManager: FileTransferManager,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            MainViewModel(repository, transferManager) as T
    }
}
