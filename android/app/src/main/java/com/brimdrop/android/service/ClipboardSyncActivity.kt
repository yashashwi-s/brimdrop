package com.brimdrop.android.service

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.brimdrop.android.BrimdropApplication
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.brimdrop_ffi.FfiConnectionState

/**
 * Lightweight transparent trampoline Activity used by the notification "Send clipboard" action
 * and Quick Settings tile. Android 10+ only permits reading [android.content.ClipboardManager]
 * while an activity window has focus, so this activity captures the clipboard immediately upon
 * gaining focus, initializes the repository on cold start, auto-connects (up to 2.5s) if needed,
 * pushes to the paired Mac, displays a crisp Toast, and finishes cleanly.
 */
class ClipboardSyncActivity : Activity() {

    companion object {
        private const val SAFETY_FINISH_TIMEOUT_MS = 3_000L
        private const val AUTO_CONNECT_TIMEOUT_MS = 2_500L
    }

    private val handled = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val safetyFinish = Runnable {
        if (handled.compareAndSet(false, true)) {
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mainHandler.postDelayed(safetyFinish, SAFETY_FINISH_TIMEOUT_MS)
    }

    override fun onResume() {
        super.onResume()
        if (hasWindowFocus()) {
            triggerSync()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            triggerSync()
        }
    }

    private fun triggerSync() {
        if (!handled.compareAndSet(false, true)) return
        mainHandler.removeCallbacks(safetyFinish)

        val app = application as? BrimdropApplication
        if (app == null) {
            finish()
            return
        }

        // Capture clipboard synchronously while window focus is guaranteed, BEFORE any network wait!
        val captured = ClipboardSyncHelper.captureLocalClipboard(this)
        val appContext = applicationContext

        // Dispatch on appScope so a brief auto-connect + Toast survives activity finish cleanly.
        app.appScope.launch {
            app.repository.initialize()
            val state = app.repository.uiState.value
            val deviceId = state.selectedDeviceId
                ?: state.connectionStatus.activeDeviceId
                ?: state.pairedDevices.firstOrNull()?.deviceId

            if (deviceId == null) {
                showToastAndFinish(appContext, "Pair a Mac in Brimdrop first")
                return@launch
            }

            if (!BrimdropForegroundService.isRunning) {
                runCatching { BrimdropForegroundService.startService(appContext) }
            }

            val macName = state.pairedDevices.firstOrNull { it.deviceId == deviceId }?.deviceName ?: "Mac"

            val hasPayload = captured is LocalClipboardCapture.Ready || captured is LocalClipboardCapture.ReadyImage
            if (hasPayload &&
                app.repository.uiState.value.connectionStatus.state != FfiConnectionState.CONNECTED
            ) {
                withTimeoutOrNull(AUTO_CONNECT_TIMEOUT_MS) {
                    app.repository.connectDevice(deviceId, silentOnFailure = true)
                }
            }

            val result = ClipboardSyncHelper.pushCapturedClipboard(
                repository = app.repository,
                deviceId = deviceId,
                captured = captured,
            )
            val isPhoto = captured is LocalClipboardCapture.ReadyImage
            val toastMsg = when (result) {
                ClipboardSyncResult.Sent -> if (isPhoto) "Photo sent to $macName" else "Clipboard sent to $macName"
                ClipboardSyncResult.PendingOffline ->
                    if (isPhoto) "Will sync photo when $macName reconnects" else "Will sync clipboard when $macName reconnects"
                ClipboardSyncResult.Unchanged -> "Clipboard already synced"
                ClipboardSyncResult.Empty -> "Clipboard is empty"
                ClipboardSyncResult.NoDevice -> "Pair a Mac in Brimdrop first"
                is ClipboardSyncResult.Blocked -> "Sensitive clipboard item blocked"
                is ClipboardSyncResult.Failed -> result.message
            }
            showToastAndFinish(appContext, toastMsg)
        }
    }

    private suspend fun showToastAndFinish(appContext: android.content.Context, message: String) {
        withContext(Dispatchers.Main) {
            Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
            if (!isFinishing && !isDestroyed) {
                finish()
            }
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(safetyFinish)
        super.onDestroy()
    }
}
