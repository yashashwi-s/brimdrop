package com.brimdrop.android.service

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent

/**
 * Executes phone-side companion actions triggered from the paired Mac over `brimdrop/sync/1`:
 * - Alarm-volume Find My Phone ringer (`USAGE_ALARM`) with automatic timeout & instant Stop
 * - Strict `https://` / `http://` URL handoff (rejects `javascript:`, `file:`, `data:`, `intent:`)
 * - System media playback & volume controls via [AudioManager]
 * - Live battery / charging / network / free-storage telemetry snapshot
 */
object PhoneActionsExecutor {

    private const val TAG = "BrimdropPhoneActions"

    @Volatile
    private var activeRingtone: Ringtone? = null
    @Volatile
    var isRinging: Boolean = false
        private set
    private val mainHandler = Handler(Looper.getMainLooper())
    private var stopRunnable: Runnable? = null
    @Volatile
    private var onStoppedCallback: ((String) -> Unit)? = null

    data class TelemetrySnapshot(
        val batteryPercent: Int,
        val isCharging: Boolean,
        val networkType: String,
        val freeStorageMb: Long,
        val updatedAtUnix: Long,
    )

    fun isSafeHandoffUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.length > 4096) return false
        if (trimmed.any { it.isISOControl() }) return false
        val lower = trimmed.lowercase()
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) return false
        val afterScheme = trimmed.substringAfter("://")
        val hostPart = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        if (hostPart.isEmpty() || hostPart.contains('@')) return false
        return true
    }

    fun openSafeUrl(context: Context, rawUrl: String): Boolean {
        if (!isSafeHandoffUrl(rawUrl)) {
            Log.w(TAG, "Blocked unsafe OpenUrl payload")
            return false
        }
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(rawUrl.trim())).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to open URL", t)
            false
        }
    }

    fun ringPhone(
        context: Context,
        durationSecs: Int,
        stop: Boolean,
        onStopped: ((String) -> Unit)? = null,
    ): Boolean {
        if (stop) {
            stopRinging(reason = "stopped_from_mac")
            return true
        }
        val clampedSecs = durationSecs.coerceIn(1, 120)
        return try {
            // Silence any previous ringtone without invoking stale callback before starting a fresh ring.
            stopRunnable?.let { mainHandler.removeCallbacks(it) }
            stopRunnable = null
            onStoppedCallback = null
            runCatching { activeRingtone?.stop() }
            activeRingtone = null

            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val ringtone = RingtoneManager.getRingtone(context.applicationContext, uri)
            ringtone?.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                ringtone?.isLooping = true
            }
            activeRingtone = ringtone
            onStoppedCallback = onStopped
            isRinging = true
            ringtone?.play()
            val task = Runnable { stopRinging(reason = "timeout") }
            stopRunnable = task
            mainHandler.postDelayed(task, clampedSecs * 1000L)
            true
        } catch (t: Throwable) {
            isRinging = false
            onStoppedCallback = null
            Log.e(TAG, "Failed to ring phone", t)
            false
        }
    }

    fun stopRinging(reason: String = "stopped_on_phone") {
        stopRunnable?.let { mainHandler.removeCallbacks(it) }
        stopRunnable = null
        try {
            activeRingtone?.stop()
        } catch (_: Throwable) {
        }
        activeRingtone = null
        val wasRinging = isRinging
        isRinging = false
        val cb = onStoppedCallback
        onStoppedCallback = null
        if (wasRinging) {
            cb?.invoke(reason)
        }
    }

    fun dispatchMediaAction(context: Context, action: String): Boolean {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val now = SystemClock.uptimeMillis()
        return when (action.lowercase()) {
            "play_pause", "playpause" -> {
                audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0))
                audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0))
                true
            }
            "next" -> {
                audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, 0))
                audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_NEXT, 0))
                true
            }
            "previous" -> {
                audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS, 0))
                audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS, 0))
                true
            }
            "volume_up", "volumeup" -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                true
            }
            "volume_down", "volumedown" -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                true
            }
            "mute" -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
                true
            }
            else -> false
        }
    }

    fun readTelemetry(context: Context): TelemetrySnapshot {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) ((level * 100) / scale).coerceIn(0, 100) else 0
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        val networkType = when {
            caps == null -> "Offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "Online"
        }

        val freeMb = try {
            val stat = StatFs(Environment.getDataDirectory().path)
            stat.availableBytes / (1024L * 1024L)
        } catch (_: Throwable) {
            0L
        }

        return TelemetrySnapshot(
            batteryPercent = pct,
            isCharging = charging,
            networkType = networkType,
            freeStorageMb = freeMb,
            updatedAtUnix = System.currentTimeMillis() / 1000L,
        )
    }
}
