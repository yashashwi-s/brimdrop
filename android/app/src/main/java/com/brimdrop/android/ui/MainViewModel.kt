package com.brimdrop.android.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.brimdrop.android.bridge.CoreRepository
import com.brimdrop.android.bridge.CoreUiState
import com.brimdrop.android.bridge.TransferHistoryItem
import com.brimdrop.android.service.ClipboardSyncHelper
import com.brimdrop.android.service.ClipboardSyncResult
import com.brimdrop.android.transfer.FileTransferManager
import com.brimdrop.android.transfer.RecentMediaScanner
import com.brimdrop.android.transfer.ReceivedFileExporter
import com.brimdrop.android.util.PairingUriParser
import com.brimdrop.android.util.PairingUriValidationResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import uniffi.brimdrop_ffi.FfiConnectionState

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

    companion object {
        private const val WAKE_COOLDOWN_MS = 30_000L
    }

    val coreState: StateFlow<CoreUiState> = repository.uiState
    val routePolicyViewModel: RoutePolicyViewModel = RoutePolicyViewModel(repository, viewModelScope)

    private val _actionState = MutableStateFlow(MainActionState())
    val actionState: StateFlow<MainActionState> = _actionState.asStateFlow()

    @Volatile
    private var lastWakeElapsedMs: Long = 0L

    init {
        viewModelScope.launch {
            repository.initialize()
        }
    }

    fun setNotificationMirroringEnabled(enabled: Boolean) {
        repository.setNotificationMirroringEnabled(enabled)
    }

    fun setAutoSyncClipboard(enabled: Boolean) {
        repository.setAutoSyncClipboard(enabled)
        postBanner(if (enabled) "Auto-sync clipboard enabled" else "Auto-sync clipboard paused")
    }

    fun toggleTrustedAutoAccept(enabled: Boolean) {
        val deviceId = coreState.value.selectedDeviceId ?: run {
            postBanner("Connect to your Mac first.")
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
            postBanner("Connect to your Mac first.")
            return
        }
        viewModelScope.launch {
            repository.connectDevice(deviceId)
                .onSuccess { postBanner("Connected") }
                .onFailure { err -> postBanner("Couldn't connect: ${err.message}") }
        }
    }

    fun stopRinging(context: Context) {
        repository.stopRinging(context, reason = "stopped_on_phone")
        postBanner("Ringer stopped")
    }

    fun respondToFileOffer(transferId: String, accept: Boolean) {
        viewModelScope.launch {
            repository.respondToFileOffer(transferId, accept)
                .onSuccess {
                    postBanner(if (accept) "Accepting file…" else "File declined")
                }
                .onFailure { err ->
                    postBanner(err.message ?: "Couldn't respond to file offer.")
                }
        }
    }

    fun openReceivedFile(context: Context, item: TransferHistoryItem) {
        val opened = ReceivedFileExporter.openReceivedFile(
            context = context,
            uriString = item.exportedUri,
            fallbackPath = item.savedPath,
            fileName = item.label,
        )
        if (!opened) {
            postBanner("Couldn't open ${item.label}")
        }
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
            postBanner("Connect to your Mac first.")
            return
        }
        val scanner = recentMediaScanner ?: return
        viewModelScope.launch {
            scanner.scanAndPublish(deviceId, force = true)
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

    fun syncClipboardAuto(context: Context) {
        if (!coreState.value.autoSyncClipboard) return
        if (coreState.value.selectedDeviceId == null && coreState.value.connectionStatus.activeDeviceId == null) return
        viewModelScope.launch {
            ClipboardSyncHelper.readAndSyncLocalClipboard(
                context = context,
                repository = repository,
                respectAutoSyncToggle = true,
            )
        }
    }

    fun syncClipboardNow(context: Context) {
        val macName = selectedMacName()
        viewModelScope.launch {
            when (
                val result = ClipboardSyncHelper.readAndSyncLocalClipboard(
                    context = context,
                    repository = repository,
                    respectAutoSyncToggle = false,
                )
            ) {
                ClipboardSyncResult.Sent -> postBanner("Clipboard synced")
                ClipboardSyncResult.PendingOffline -> postBanner("Will sync when $macName reconnects")
                ClipboardSyncResult.Unchanged -> postBanner("Clipboard already synced")
                ClipboardSyncResult.Empty -> postBanner("Your clipboard is empty.")
                ClipboardSyncResult.NoDevice -> postBanner("Connect to your Mac first.")
                is ClipboardSyncResult.Blocked -> postBanner("Sensitive clipboard blocked (${result.reason})")
                is ClipboardSyncResult.Failed -> postBanner(result.message)
            }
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
                .onFailure { postBanner("Couldn't disconnect: ${errMessage(it)}") }
        }
    }

    fun selectDevice(deviceId: String) {
        viewModelScope.launch {
            repository.selectDevice(deviceId)
        }
    }

    fun cancelTransfer(transferId: String) {
        viewModelScope.launch {
            if (repository.cancelTransfer(transferId)) {
                postBanner("Transfer cancelled")
            }
        }
    }

    fun sendSingleFile(uri: Uri) {
        val state = coreState.value
        val deviceId = state.selectedDeviceId
        if (deviceId == null || state.connectionStatus.state != FfiConnectionState.CONNECTED) {
            postBanner("Connect to your Mac first.")
            return
        }
        viewModelScope.launch {
            _actionState.update { it.copy(isTransferBusy = true, transferStatusMessage = "Sending file…") }
            transferManager.sendSingleUri(deviceId, uri)
                .onSuccess { receipt ->
                    postBanner("Sent ${receipt.fileName}")
                }
                .onFailure { err ->
                    postBanner(errMessage(err))
                }
            _actionState.update { it.copy(isTransferBusy = false, transferStatusMessage = null) }
        }
    }

    fun sendMultipleFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (uris.size == 1) {
            sendSingleFile(uris.first())
            return
        }
        val state = coreState.value
        val deviceId = state.selectedDeviceId
        if (deviceId == null || state.connectionStatus.state != FfiConnectionState.CONNECTED) {
            postBanner("Connect to your Mac first.")
            return
        }
        viewModelScope.launch {
            val count = uris.size.coerceAtMost(FileTransferManager.MAX_PHOTO_BATCH_SIZE)
            _actionState.update {
                it.copy(isTransferBusy = true, transferStatusMessage = "Sending $count files…")
            }
            transferManager.sendMultipleUris(deviceId, uris)
                .onSuccess { receipt ->
                    postBanner("Sent ${receipt.deliveredFiles} of ${receipt.totalFiles} files")
                }
                .onFailure { err ->
                    postBanner(errMessage(err))
                }
            _actionState.update { it.copy(isTransferBusy = false, transferStatusMessage = null) }
        }
    }

    fun sendFolder(treeUri: Uri) {
        val state = coreState.value
        val deviceId = state.selectedDeviceId
        if (deviceId == null || state.connectionStatus.state != FfiConnectionState.CONNECTED) {
            postBanner("Connect to your Mac first.")
            return
        }
        viewModelScope.launch {
            _actionState.update { it.copy(isTransferBusy = true, transferStatusMessage = "Preparing folder…") }
            transferManager.sendFolderTreeUri(deviceId, treeUri)
                .onSuccess { receipt ->
                    val noun = if (receipt.deliveredFiles == 1u) "file" else "files"
                    postBanner("Sent folder (${receipt.deliveredFiles} $noun)")
                }
                .onFailure { err ->
                    postBanner(errMessage(err))
                }
            _actionState.update { it.copy(isTransferBusy = false, transferStatusMessage = null) }
        }
    }

    fun postStatusBanner(message: String) {
        postBanner(message)
    }

    fun sendPhotoBatch(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val state = coreState.value
        val deviceId = state.selectedDeviceId
        if (deviceId == null || state.connectionStatus.state != FfiConnectionState.CONNECTED) {
            postBanner("Connect to your Mac first.")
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
                    postBanner(errMessage(err))
                }
            _actionState.update { it.copy(isTransferBusy = false, transferStatusMessage = null) }
        }
    }

    /**
     * Guarded wake recovery (P-A6): never triggers redundant `network_change` / `routes.json`
     * writes when already CONNECTED or within a 30s cooldown window (e.g., returning from a
     * file picker or switching apps briefly).
     */
    fun notifyWake() {
        val state = coreState.value
        if (!state.isSyncEnabled) return
        if (state.connectionStatus.state == FfiConnectionState.CONNECTED) return
        val now = SystemClock.elapsedRealtime()
        if (lastWakeElapsedMs > 0L && now - lastWakeElapsedMs < WAKE_COOLDOWN_MS) return
        lastWakeElapsedMs = now
        viewModelScope.launch {
            repository.notifySystemWake()
        }
    }

    fun clearBanner() {
        _actionState.update { it.copy(bannerMessage = null) }
        repository.clearError()
    }

    private fun selectedMacName(): String {
        val state = coreState.value
        return state.pairedDevices.firstOrNull { it.deviceId == state.selectedDeviceId }?.deviceName
            ?: state.pairedDevices.firstOrNull()?.deviceName
            ?: "your Mac"
    }

    private fun errMessage(err: Throwable): String =
        if (err is uniffi.brimdrop_ffi.FfiException.NotConnected) {
            "Connect to your Mac first."
        } else {
            err.message ?: "Transfer failed."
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
