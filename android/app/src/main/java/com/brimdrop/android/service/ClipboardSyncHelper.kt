package com.brimdrop.android.service

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.brimdrop.android.bridge.CoreRepository
import java.security.MessageDigest
import uniffi.brimdrop_ffi.FfiClipboardSyncOutcome

sealed class ClipboardSyncResult {
    data object Sent : ClipboardSyncResult()
    data object PendingOffline : ClipboardSyncResult()
    data object Unchanged : ClipboardSyncResult()
    data object Empty : ClipboardSyncResult()
    data object NoDevice : ClipboardSyncResult()
    data class Blocked(val reason: String) : ClipboardSyncResult()
    data class Failed(val message: String) : ClipboardSyncResult()
}

/**
 * Coordinates Android system [ClipboardManager] reads/writes with echo suppression,
 * [ClipboardPrivacyGuard] filtering, and persisted user preference.
 */
object ClipboardSyncHelper {
    private const val TAG = "BrimdropClipboard"
    private const val PREFS_NAME = "brimdrop_user_prefs"
    private const val KEY_AUTO_SYNC_CLIPBOARD = "auto_sync_clipboard"
    private const val ECHO_SUPPRESS_WINDOW_MS = 10_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val echoLock = Any()
    private var lastAppliedRemoteSha256: String? = null
    private var lastAppliedRemoteElapsedMs: Long = 0L

    fun isAutoSyncEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_SYNC_CLIPBOARD, true)

    fun setAutoSyncEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_SYNC_CLIPBOARD, enabled)
            .apply()
    }

    fun computeSha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(text.toByteArray(Charsets.UTF_8))
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Writes an incoming Mac clipboard clip to Android's system [ClipboardManager].
     * Allowed in the background on Android 10+; records its digest so our local clip listener
     * never echoes it back.
     */
    fun applyRemoteClipboard(
        context: Context,
        text: String?,
        sha256Hex: String? = null,
    ): Boolean {
        if (!isAutoSyncEnabled(context)) return false
        if (text.isNullOrEmpty()) return false
        val digest = computeSha256Hex(text)
        synchronized(echoLock) {
            lastAppliedRemoteSha256 = digest
            lastAppliedRemoteElapsedMs = SystemClock.elapsedRealtime()
        }
        val appContext = context.applicationContext
        val writeAction = Runnable {
            try {
                val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Brimdrop", text))
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to write remote clipboard: ${t.message}")
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            writeAction.run()
        } else {
            mainHandler.post(writeAction)
        }
        return true
    }

    fun isRecentlyAppliedRemote(text: String): Boolean {
        val digest = computeSha256Hex(text)
        synchronized(echoLock) {
            val recent = lastAppliedRemoteSha256
            if (recent != null && recent == digest) {
                val elapsed = SystemClock.elapsedRealtime() - lastAppliedRemoteElapsedMs
                if (elapsed in 0L..ECHO_SUPPRESS_WINDOW_MS) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Reads Android's primary clip (must be called while a window has focus on Android 10+),
     * applies [ClipboardPrivacyGuard.evaluateClip], suppresses echoes, and pushes to [repository].
     */
    suspend fun readAndSyncLocalClipboard(
        context: Context,
        repository: CoreRepository,
        respectAutoSyncToggle: Boolean = false,
    ): ClipboardSyncResult {
        if (respectAutoSyncToggle && !isAutoSyncEnabled(context)) {
            return ClipboardSyncResult.Unchanged
        }
        val state = repository.uiState.value
        val deviceId = state.selectedDeviceId ?: state.connectionStatus.activeDeviceId
            ?: return ClipboardSyncResult.NoDevice

        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return ClipboardSyncResult.Empty
        val clip = runCatching { cm.primaryClip }.getOrNull()
            ?: return ClipboardSyncResult.Empty
        if (clip.itemCount <= 0) return ClipboardSyncResult.Empty

        val decision = ClipboardPrivacyGuard.evaluateClip(clip)
        if (decision.shouldBlock) {
            return ClipboardSyncResult.Blocked(decision.reason ?: "sensitive")
        }

        val text = clip.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        if (text.isEmpty()) return ClipboardSyncResult.Empty

        if (isRecentlyAppliedRemote(text)) {
            return ClipboardSyncResult.Unchanged
        }

        val updatedAtMs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            clip.description?.timestamp?.takeIf { it > 0L } ?: System.currentTimeMillis()
        } else {
            System.currentTimeMillis()
        }

        val label = clip.description?.label?.toString()
        val result = repository.setLocalClipboard(
            deviceId = deviceId,
            text = text,
            updatedAtMs = updatedAtMs,
            clipLabel = label,
            isSensitiveExtra = false,
        )
        return result.fold(
            onSuccess = { outcome ->
                when (outcome) {
                    FfiClipboardSyncOutcome.SENT -> ClipboardSyncResult.Sent
                    FfiClipboardSyncOutcome.PENDING_OFFLINE -> ClipboardSyncResult.PendingOffline
                    FfiClipboardSyncOutcome.UNCHANGED -> ClipboardSyncResult.Unchanged
                }
            },
            onFailure = { err ->
                ClipboardSyncResult.Failed(err.message ?: "Couldn't sync clipboard")
            },
        )
    }
}
