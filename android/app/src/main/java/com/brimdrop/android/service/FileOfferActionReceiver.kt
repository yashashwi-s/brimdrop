package com.brimdrop.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.brimdrop.android.BrimdropApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Handles Accept / Decline action taps on incoming file offer notifications without needing
 * to open [com.brimdrop.android.MainActivity], giving immediate Toast confirmation.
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
        val appContext = context.applicationContext
        val app = appContext as? BrimdropApplication ?: return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val res = app.repository.respondToFileOffer(transferId, accept)
                BrimdropForegroundService.dismissIncomingFileOfferNotification(appContext, transferId)
                val toastText = when {
                    res.getOrNull() == true -> if (accept) "Accepting file…" else "File declined"
                    res.isSuccess -> "File offer expired"
                    else -> "Couldn't respond to file offer"
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(appContext, toastText, Toast.LENGTH_SHORT).show()
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
