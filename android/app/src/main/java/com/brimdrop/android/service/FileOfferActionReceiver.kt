package com.brimdrop.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.brimdrop.android.BrimdropApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles Accept / Decline action taps on incoming file offer notifications without needing
 * to open [com.brimdrop.android.MainActivity].
 */
class FileOfferActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_ACCEPT = "com.brimdrop.android.action.ACCEPT_FILE_OFFER"
        const val ACTION_DECLINE = "com.brimdrop.android.action.DECLINE_FILE_OFFER"
        const val EXTRA_TRANSFER_ID = "extra_transfer_id"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val accept = when (action) {
            ACTION_ACCEPT -> true
            ACTION_DECLINE -> false
            else -> return
        }
        val transferId = intent.getStringExtra(EXTRA_TRANSFER_ID)?.takeIf { it.isNotBlank() } ?: return
        val app = context.applicationContext as? BrimdropApplication ?: return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                app.repository.respondToFileOffer(transferId, accept)
                BrimdropForegroundService.dismissIncomingFileOfferNotification(context.applicationContext, transferId)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
