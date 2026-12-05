package com.brimdrop.android.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.brimdrop.android.bridge.CoreRepository
import com.brimdrop.android.bridge.CoreUiState
import com.brimdrop.android.transfer.FileTransferManager
import com.brimdrop.android.transfer.RecentMediaScanner
import com.brimdrop.android.util.PairingUriParser
import com.brimdrop.android.util.PairingUriValidationResult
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
    private val recentMediaScanner: RecentMediaScanner? = null,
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

    fun setNotificationMirroringEnabled(enabled: Boolean) {
        repository.setNotificationMirroringEnabled(enabled)
    }

    fun toggleTrustedAutoAccept(enabled: Boolean) {
        val deviceId = coreState.value.selectedDeviceId ?: run {
            postBanner("Connect your Mac first.")
            return
        }
        viewModelScope.launch {
            repository.setTrustedAutoAccept(deviceId, enabled)
                .onSuccess {
                    postBanner(if (enabled) "Accepting files automatically" else "Ask before saving files")
                }
                .onFailure { postBanner(it.message ?: "Couldn't update setting.") }
        }
    }

    fun connectSelectedDevice() {
        val deviceId = coreState.value.selectedDeviceId ?: run {
            postBanner("Connect your Mac first.")
            return
        }
        viewModelScope.launch {
            repository.connectDevice(deviceId)
                .onSuccess { postBanner("Connected") }
                .onFailure { err -> postBanner("Couldn't connect: ${err.message}") }
        }
    }

    fun stopRinging(context: Context) {
        repository.stopRinging(context)
        postBanner("Ringer stopped")
    }

    fun shareZeroPiiDiagnostics(context: Context) {
        viewModelScope.launch {
            val json = repository.exportDiagnosticsJson()
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Brimdrop Support Info")
                putExtra(Intent.EXTRA_TEXT, json)
            }
            val chooser = Intent.createChooser(sendIntent, "Send support info").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(chooser) }
                .onFailure { postBanner("Couldn't open share sheet: ${it.message}") }
        }
    }

    fun syncRecentPhotosNow() {
        val deviceId = coreState.value.selectedDeviceId ?: run {
            postBanner("Connect your Mac first.")
            return
        }
        val scanner = recentMediaScanner ?: return
        viewModelScope.launch {
            scanner.scanAndPublish(deviceId)
                .onSuccess { count ->
                    if (count > 0) {
                        postBanner("Synced $count recent photos")
                    } else {
                        postBanner("No recent photos found")
                    }
                }
                .onFailure { err -> postBanner("Couldn't sync recent photos: ${err.message}") }
        }
    }

    fun sendClipboardText(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            postBanner("Your clipboard is empty.")
            return
        }
        val deviceId = coreState.value.selectedDeviceId
            ?: coreState.value.connectionStatus.activeDeviceId
            ?: run {
                postBanner("Connect your Mac first.")
                return
            }
        viewModelScope.launch {
            repository.sendClipboard(deviceId, trimmed)
                .onSuccess { postBanner("Clipboard sent") }
                .onFailure { postBanner(it.message ?: "Couldn't send clipboard.") }
        }
    }

    fun runLoopbackSelftest() {
        if (_actionState.value.isSelftestRunning) return
        viewModelScope.launch {
            _actionState.update { it.copy(isSelftestRunning = true) }
            repository.runLocalLoopbackSelftest()
                .onSuccess { report ->
                    postBanner(if (report.passed) "Connection test passed" else "Connection test failed")
                }
                .onFailure { err -> postBanner("Connection test failed: ${err.message}") }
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

    fun redeemCurrentPairingUri(customLabel: String = "", onPaired: () -> Unit = {}) {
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
                    onPaired()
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
                .onSuccess { postBanner("Disconnected from Mac") }
                .onFailure { postBanner("Couldn't disconnect: ${it.message}") }
        }
    }

    fun selectDevice(deviceId: String) {
        viewModelScope.launch {
            repository.selectDevice(deviceId)
        }
    }

    fun sendSingleFile(uri: Uri) {
        val deviceId = coreState.value.selectedDeviceId ?: run {
            postBanner("Connect your Mac first.")
            return
        }
        viewModelScope.launch {
            _actionState.update { it.copy(isTransferBusy = true, transferStatusMessage = "Sending file…") }
            transferManager.sendSingleUri(deviceId, uri)
                .onSuccess { receipt ->
                    postBanner("Sent ${receipt.fileName}")
                }
                .onFailure { err ->
                    postBanner("Couldn't send file: ${err.message}")
                }
            _actionState.update { it.copy(isTransferBusy = false, transferStatusMessage = null) }
        }
    }

    fun sendPhotoBatch(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val deviceId = coreState.value.selectedDeviceId ?: run {
            postBanner("Connect your Mac first.")
            return
        }
        viewModelScope.launch {
            val count = uris.size.coerceAtMost(FileTransferManager.MAX_PHOTO_BATCH_SIZE)
            _actionState.update {
                it.copy(
                    isTransferBusy = true,
                    transferStatusMessage = if (count == 1) "Sending photo…" else "Sending $count photos…",
                )
            }
            transferManager.sendPhotoBatchUris(deviceId, uris)
                .onSuccess { receipt ->
                    postBanner(
                        if (receipt.deliveredFiles == 1u) {
                            "Sent 1 photo"
                        } else {
                            "Sent ${receipt.deliveredFiles} of ${receipt.totalFiles} photos"
                        },
                    )
                }
                .onFailure { err ->
                    postBanner("Couldn't send photos: ${err.message}")
                }
            _actionState.update { it.copy(isTransferBusy = false, transferStatusMessage = null) }
        }
    }

    fun notifyWake() {
        if (!coreState.value.isSyncEnabled) return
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
        private val recentMediaScanner: RecentMediaScanner,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            MainViewModel(repository, transferManager, recentMediaScanner) as T
    }
}
