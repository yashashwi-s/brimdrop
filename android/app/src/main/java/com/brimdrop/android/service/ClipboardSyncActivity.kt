package com.brimdrop.android.service

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.brimdrop.android.BrimdropApplication
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lightweight transparent trampoline Activity used by the notification "Send clipboard" action
 * and Quick Settings tile. Android 10+ only permits reading [android.content.ClipboardManager]
 * while an activity window has focus, so this activity briefly gains focus, reads and syncs
 * the clipboard through [ClipboardSyncHelper], displays a brief Toast, and finishes immediately.
 */
class ClipboardSyncActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val handled = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val safetyFinish = Runnable {
        if (handled.compareAndSet(false, true)) {
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mainHandler.postDelayed(safetyFinish, 1_500L)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !handled.compareAndSet(false, true)) return
        mainHandler.removeCallbacks(safetyFinish)

        val app = application as? BrimdropApplication
        if (app == null) {
            finish()
            return
        }

        scope.launch {
            val result = ClipboardSyncHelper.readAndSyncLocalClipboard(
                context = this@ClipboardSyncActivity,
                repository = app.repository,
                respectAutoSyncToggle = false,
            )
            val toastMsg = when (result) {
                ClipboardSyncResult.Sent -> "Clipboard sent to Mac"
                ClipboardSyncResult.PendingOffline -> "Will sync clipboard when Mac reconnects"
                ClipboardSyncResult.Unchanged -> "Clipboard already synced"
                ClipboardSyncResult.Empty -> "Clipboard is empty"
                ClipboardSyncResult.NoDevice -> "Pair a Mac first"
                is ClipboardSyncResult.Blocked -> "Sensitive clipboard item blocked"
                is ClipboardSyncResult.Failed -> result.message
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(applicationContext, toastMsg, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(safetyFinish)
        scope.cancel()
        super.onDestroy()
    }
}
