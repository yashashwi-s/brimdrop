package com.brimdrop.android.service

import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import androidx.core.content.ContextCompat
import com.brimdrop.android.BrimdropApplication
import com.brimdrop.android.R
import uniffi.brimdrop_ffi.FfiConnectionState

/**
 * Quick Settings tile ("Send clipboard to Mac") that launches [ClipboardSyncActivity] so
 * Android 10+ grants transient window focus to read and sync the clipboard in one tap.
 * Reflects live Mac connection state + device subtitle, tracks installation state via
 * [onTileAdded]/[onTileRemoved], and provides a 1-tap [requestAddTile] helper on Android 13+.
 */
class ClipboardQuickSettingsTile : TileService() {

    companion object {
        private const val TAG = "BrimdropTile"
        private const val PREFS_NAME = "brimdrop_user_prefs"
        private const val KEY_QS_TILE_ADDED = "qs_clipboard_tile_added"
        private const val KEY_QS_TILE_PROMO_DISMISSED = "qs_clipboard_tile_promo_dismissed"

        fun supportsOneTapAdd(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        fun isTileAdded(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_QS_TILE_ADDED, false)

        fun setTileAdded(context: Context, added: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_QS_TILE_ADDED, added)
                .apply()
        }

        fun isPromoDismissed(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_QS_TILE_PROMO_DISMISSED, false)

        fun dismissPromo(context: Context) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_QS_TILE_PROMO_DISMISSED, true)
                .apply()
        }

        /**
         * Prompts the user with the native Android 13+ system dialog to add the Quick Settings
         * tile in one tap without hunting through the QS shade editor.
         */
        fun requestAddTile(
            context: Context,
            onResult: (added: Boolean, message: String) -> Unit,
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                onResult(false, "Open Quick Settings editor to add the Brimdrop tile")
                return
            }
            val sbm = context.getSystemService(StatusBarManager::class.java)
            if (sbm == null) {
                onResult(false, "Quick Settings unavailable on this device")
                return
            }
            val component = ComponentName(context, ClipboardQuickSettingsTile::class.java)
            val label = context.getString(R.string.qs_clipboard_tile_label)
            val icon = Icon.createWithResource(context, R.drawable.ic_stat_brimdrop)
            try {
                sbm.requestAddTileService(
                    component,
                    label,
                    icon,
                    ContextCompat.getMainExecutor(context),
                ) { resultCode ->
                    when (resultCode) {
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> {
                            setTileAdded(context, true)
                            onResult(true, "Quick Settings tile added")
                        }
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> {
                            setTileAdded(context, true)
                            onResult(true, "Tile is already in Quick Settings")
                        }
                        else -> {
                            onResult(false, "Quick Settings tile not added")
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "requestAddTileService failed: ${t.message}")
                onResult(false, "Couldn't open Quick Settings prompt")
            }
        }
    }

    override fun onTileAdded() {
        super.onTileAdded()
        setTileAdded(applicationContext, true)
    }

    override fun onTileRemoved() {
        super.onTileRemoved()
        setTileAdded(applicationContext, false)
    }

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val state = (application as? BrimdropApplication)?.repository?.uiState?.value
        val isConnected = state?.connectionStatus?.state == FfiConnectionState.CONNECTED
        val selectedMac = state?.pairedDevices
            ?.firstOrNull { it.deviceId == state.selectedDeviceId }
            ?: state?.pairedDevices?.firstOrNull()

        tile.state = if (isConnected) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                isConnected && selectedMac != null -> selectedMac.deviceName
                selectedMac != null -> "Tap to send"
                else -> "Pair a Mac"
            }
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, ClipboardSyncActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    305,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                startActivityAndCollapse(pendingIntent)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to launch ClipboardSyncActivity: ${t.message}")
        }
    }
}
