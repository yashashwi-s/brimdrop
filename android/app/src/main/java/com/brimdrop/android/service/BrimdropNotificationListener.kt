package com.brimdrop.android.service

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.brimdrop.android.BrimdropApplication
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Opt-in [NotificationListenerService] forwarding eligible non-OTP notifications to the paired
 * Mac over the active E2E encrypted route when the route's `notifications` scope is enabled.
 *
 * Also supports Microsoft Phone Link-style inline Quick Reply (`RemoteInput`) and bi-directional
 * dismiss (`cancelNotification`) triggered from the Mac menu bar, while strictly dropping Android 15
 * sensitive notifications (`FLAG_SENSITIVE` / OS redaction) and OTP / 2FA codes before JNI/UniFFI.
 */
class BrimdropNotificationListener : NotificationListenerService() {

    companion object {
        private const val TAG = "BrimdropNotifListener"
        @Volatile
        private var activeInstance: BrimdropNotificationListener? = null
        private val activeKeys = ConcurrentHashMap<String, String>()
        private val replyActions = ConcurrentHashMap<String, Notification.Action>()

        /** Executes an inline Android [RemoteInput] reply for a previously forwarded notification. */
        fun performInlineReply(notificationKey: String, replyText: String): Boolean {
            val listener = activeInstance ?: return false
            val action = replyActions[notificationKey] ?: return false
            val remoteInputs = action.remoteInputs ?: return false
            if (remoteInputs.isEmpty()) return false
            return try {
                val fillIn = Intent()
                val bundle = Bundle()
                for (input in remoteInputs) {
                    bundle.putCharSequence(input.resultKey, replyText)
                }
                RemoteInput.addResultsToIntent(remoteInputs, fillIn, bundle)
                action.actionIntent.send(listener.applicationContext, 0, fillIn)
                true
            } catch (t: Throwable) {
                Log.w(TAG, "Inline reply failed for key=$notificationKey", t)
                false
            }
        }

        /** Dismisses a mirrored notification on Android when dismissed from the paired Mac. */
        fun dismissMirroredNotification(notificationKey: String): Boolean {
            val listener = activeInstance ?: return false
            val sbnKey = activeKeys.remove(notificationKey) ?: notificationKey
            replyActions.remove(notificationKey)
            return try {
                listener.cancelNotification(sbnKey)
                true
            } catch (t: Throwable) {
                Log.w(TAG, "Dismiss failed for key=$sbnKey", t)
                false
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = this
        (application as? BrimdropApplication)
            ?.repository
            ?.syncNotificationMirroringDefaultFromPermission(applicationContext)
    }

    override fun onListenerDisconnected() {
        if (activeInstance === this) activeInstance = null
        activeKeys.clear()
        replyActions.clear()
        super.onListenerDisconnected()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        activeKeys.remove(key)
        replyActions.remove(key)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == packageName) return

        val notification = sbn.notification ?: return
        // Skip ongoing persistent system notifications & group summaries to avoid noise
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val app = application as? BrimdropApplication ?: return
        val repo = app.repository
        val state = repo.uiState.value
        if (!state.notificationMirroringEnabled) return

        val targetDeviceId = state.selectedDeviceId ?: state.connectionStatus.activeDeviceId ?: return

        // Enforce per-route notifications permission locally before extracting payload
        val activeRoute = state.routes.firstOrNull { it.routeId == state.connectionStatus.activeRouteId }
            ?: state.routes.firstOrNull()
        if (activeRoute != null && !activeRoute.permissions.notifications) {
            return
        }

        // Layer 1 + Layer 2 OTP & Android 15 sensitive-notification drop guard
        val decision = OtpFilter.evaluateStatusBarNotification(sbn)
        if (decision.shouldDrop) {
            Log.i(TAG, "Dropped sensitive/OTP notification (reason=${decision.reason})")
            scope.launch {
                repo.forwardNotification(
                    deviceId = targetDeviceId,
                    packageName = sbn.packageName,
                    appName = resolveAppLabel(sbn.packageName),
                    title = "",
                    body = "",
                    isFlaggedSensitive = true,
                )
            }
            return
        }

        val extras = notification.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val body = (extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras?.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString()?.trim().orEmpty()
        if (title.isEmpty() && body.isEmpty()) return

        // Cache key + RemoteInput reply action so Mac inline reply / dismiss sync works natively
        activeKeys[sbn.key] = sbn.key
        notification.actions?.firstOrNull { action ->
            val inputs = action.remoteInputs
            inputs != null && inputs.isNotEmpty()
        }?.let { replyAction ->
            replyActions[sbn.key] = replyAction
        }

        val appLabel = resolveAppLabel(sbn.packageName)
        val notificationKey = sbn.key
        scope.launch {
            repo.forwardNotification(
                deviceId = targetDeviceId,
                packageName = sbn.packageName,
                appName = appLabel,
                title = title.ifEmpty { appLabel },
                body = body,
                isFlaggedSensitive = false,
                notificationId = notificationKey,
            )
        }
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        scope.cancel()
        super.onDestroy()
    }

    private fun resolveAppLabel(pkg: String): String =
        try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            pkg
        }
}
