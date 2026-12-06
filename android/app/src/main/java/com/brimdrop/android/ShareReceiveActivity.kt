package com.brimdrop.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import com.brimdrop.android.service.BrimdropForegroundService
import com.brimdrop.android.transfer.FileTransferManager
import com.brimdrop.android.ui.components.BrimIconWell
import com.brimdrop.android.ui.components.BrimProgressBar
import com.brimdrop.android.ui.components.BrimStatusPill
import com.brimdrop.android.ui.components.BrimdropMark
import com.brimdrop.android.ui.screens.plainRouteDescription
import com.brimdrop.android.ui.theme.BrimdropTheme
import com.brimdrop.android.ui.theme.LocalBrimdropColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.brimdrop_ffi.FfiClipboardSyncOutcome
import uniffi.brimdrop_ffi.FfiConnectionState

sealed interface SharePayload<out T : Any> {
    data class Text(val text: String) : SharePayload<Nothing>
    data class SingleFile<T : Any>(val uri: T) : SharePayload<T>
    data class MultipleFiles<T : Any>(val uris: List<T>) : SharePayload<T>
}

/**
 * Handles Android system Share Sheet intents (`ACTION_SEND` and `ACTION_SEND_MULTIPLE`) so users
 * can send photos, files, or copied links/text to their Mac from ANY app without opening Brimdrop:
 *
 * - `text/plain` without a stream URI pushes directly to the Mac clipboard on `appScope`, displays
 *   a crisp Toast, and calls `finish()` immediately.
 * - Single or multiple files/photos open a sleek compact bottom sheet, auto-connect if needed,
 *   acquire `ParcelFileDescriptor`s (or stage non-seekable URIs) BEFORE calling `finish()` so
 *   Android never revokes `FLAG_GRANT_READ_URI_PERMISSION`, hand off the transfer to
 *   [BrimdropApplication.appScope] + live FGS progress notification, and close cleanly.
 */
class ShareReceiveActivity : ComponentActivity() {

    companion object {
        private const val TEXT_CONNECT_TIMEOUT_MS = 3_000L
        private const val FILE_CONNECT_TIMEOUT_MS = 5_000L

        internal fun <T : Any> resolveSharePayload(
            action: String?,
            streamUri: T?,
            streamUris: List<T>?,
            extraText: String?,
        ): SharePayload<T>? = when (action) {
            Intent.ACTION_SEND -> when {
                streamUri != null -> SharePayload.SingleFile(streamUri)
                !extraText.isNullOrBlank() -> SharePayload.Text(extraText)
                else -> null
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val clean = streamUris.orEmpty().take(FileTransferManager.MAX_PHOTO_BATCH_SIZE)
                when {
                    clean.size == 1 -> SharePayload.SingleFile(clean.first())
                    clean.size > 1 -> SharePayload.MultipleFiles(clean)
                    !extraText.isNullOrBlank() -> SharePayload.Text(extraText)
                    else -> null
                }
            }
            else -> null
        }

        fun extractSharePayload(intent: Intent?): SharePayload<Uri>? {
            if (intent == null) return null
            val singleUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            val multiUris = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            return resolveSharePayload(
                action = intent.action,
                streamUri = singleUri,
                streamUris = multiUris,
                extraText = text,
            )
        }
    }

    private var activePayload by mutableStateOf<SharePayload<Uri>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val app = application as? BrimdropApplication
        val payload = extractSharePayload(intent)
        if (app == null || payload == null) {
            Toast.makeText(applicationContext, "Nothing to send via Brimdrop", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        if (payload is SharePayload.Text) {
            dispatchTextToMacClipboard(app, payload.text)
            finish()
            return
        }

        activePayload = payload
        setContent {
            BrimdropTheme {
                val currentPayload = activePayload ?: return@BrimdropTheme
                ShareSheetContent(
                    app = app,
                    payload = currentPayload,
                    onOpenBrimdrop = {
                        startActivity(
                            Intent(this, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                        )
                        finish()
                    },
                    onDoneAndClose = { finish() },
                )
            }
        }
    }

    private fun dispatchTextToMacClipboard(app: BrimdropApplication, text: String) {
        val appContext = applicationContext
        app.appScope.launch {
            app.repository.initialize()
            val state = app.repository.uiState.value
            val deviceId = state.selectedDeviceId
                ?: state.connectionStatus.activeDeviceId
                ?: state.pairedDevices.firstOrNull()?.deviceId
            if (deviceId == null) {
                showToast(appContext, "Pair a Mac in Brimdrop first")
                return@launch
            }
            if (!BrimdropForegroundService.isRunning) {
                runCatching { BrimdropForegroundService.startService(appContext) }
            }
            val macName = state.pairedDevices.firstOrNull { it.deviceId == deviceId }?.deviceName ?: "Mac"
            if (app.repository.uiState.value.connectionStatus.state != FfiConnectionState.CONNECTED) {
                withTimeoutOrNull(TEXT_CONNECT_TIMEOUT_MS) {
                    app.repository.connectDevice(deviceId, silentOnFailure = true)
                }
            }
            val result = app.repository.setLocalClipboard(
                deviceId = deviceId,
                text = text,
                updatedAtMs = System.currentTimeMillis(),
                clipLabel = "Shared text",
                isSensitiveExtra = false,
            )
            val msg = result.fold(
                onSuccess = { outcome ->
                    when (outcome) {
                        FfiClipboardSyncOutcome.SENT -> "Sent to $macName clipboard"
                        FfiClipboardSyncOutcome.PENDING_OFFLINE -> "Will sync clipboard when $macName reconnects"
                        FfiClipboardSyncOutcome.UNCHANGED -> "Already on $macName clipboard"
                    }
                },
                onFailure = { err ->
                    if (err is SecurityException) {
                        "Sensitive clipboard item blocked"
                    } else {
                        err.message ?: "Couldn't send clipboard to $macName"
                    }
                },
            )
            showToast(appContext, msg)
        }
    }

    private suspend fun showToast(appContext: android.content.Context, text: String) {
        withContext(Dispatchers.Main) {
            Toast.makeText(appContext, text, Toast.LENGTH_SHORT).show()
        }
    }

    private sealed interface SheetPhase {
        data object Connecting : SheetPhase
        data class Preparing(val message: String) : SheetPhase
        data object NoPairedMac : SheetPhase
        data class Error(val message: String) : SheetPhase
    }

    @Composable
    private fun ShareSheetContent(
        app: BrimdropApplication,
        payload: SharePayload<Uri>,
        onOpenBrimdrop: () -> Unit,
        onDoneAndClose: () -> Unit,
    ) {
        val context = LocalContext.current
        val semantics = LocalBrimdropColors.current
        val coreState by app.repository.uiState.collectAsState()

        var phase by remember(payload) { mutableStateOf<SheetPhase>(SheetPhase.Connecting) }
        var retryTick by remember(payload) { mutableIntStateOf(0) }
        var summaryTitle by remember(payload) { mutableStateOf("Preparing item…") }
        var summarySubtitle by remember(payload) { mutableStateOf("") }

        val selectedDevice = coreState.pairedDevices.firstOrNull { it.deviceId == coreState.selectedDeviceId }
            ?: coreState.pairedDevices.firstOrNull()
        val macName = selectedDevice?.deviceName ?: "your Mac"
        val isConnected = coreState.connectionStatus.state == FfiConnectionState.CONNECTED

        // Inspect URI metadata off main thread for the summary pill.
        LaunchedEffect(payload) {
            val (title, subtitle) = withContext(Dispatchers.IO) {
                when (payload) {
                    is SharePayload.SingleFile -> {
                        val (name, size) = app.transferManager.inspectUri(payload.uri)
                        val sizeStr = if (size > 0L) Formatter.formatShortFileSize(context, size) else "Ready to send"
                        name to sizeStr
                    }
                    is SharePayload.MultipleFiles -> {
                        var total = 0L
                        payload.uris.forEach { uri ->
                            val (_, size) = app.transferManager.inspectUri(uri)
                            total += size.coerceAtLeast(0L)
                        }
                        val sizeStr = if (total > 0L) " · ${Formatter.formatShortFileSize(context, total)}" else ""
                        "${payload.uris.size} items" to "${payload.uris.size} files$sizeStr"
                    }
                    is SharePayload.Text -> "Shared text" to ""
                }
            }
            summaryTitle = title
            summarySubtitle = subtitle
        }

        // Auto-initialize, connect, acquire safe handles BEFORE finishing, then hand off to appScope.
        LaunchedEffect(payload, retryTick) {
            phase = SheetPhase.Connecting
            app.repository.initialize()
            val state = app.repository.uiState.value
            val deviceId = state.selectedDeviceId
                ?: state.connectionStatus.activeDeviceId
                ?: state.pairedDevices.firstOrNull()?.deviceId
            if (deviceId == null) {
                phase = SheetPhase.NoPairedMac
                return@LaunchedEffect
            }
            val targetName = state.pairedDevices.firstOrNull { it.deviceId == deviceId }?.deviceName ?: "your Mac"

            if (!BrimdropForegroundService.isRunning) {
                runCatching { BrimdropForegroundService.startService(context.applicationContext) }
            }

            if (app.repository.uiState.value.connectionStatus.state != FfiConnectionState.CONNECTED) {
                withTimeoutOrNull(FILE_CONNECT_TIMEOUT_MS) {
                    app.repository.connectDevice(deviceId, silentOnFailure = true)
                }
            }

            if (app.repository.uiState.value.connectionStatus.state != FfiConnectionState.CONNECTED) {
                phase = SheetPhase.Error("Couldn't reach $targetName. Make sure Brimdrop is open on your Mac.")
                return@LaunchedEffect
            }

            when (payload) {
                is SharePayload.SingleFile -> {
                    phase = SheetPhase.Preparing("Preparing $summaryTitle…")
                    val preparedRes = app.transferManager.prepareSingleShare(payload.uri)
                    preparedRes.onSuccess { prepared ->
                        app.appScope.launch {
                            val sendRes = app.transferManager.sendPreparedSingleShare(deviceId, prepared)
                            sendRes.onFailure { err ->
                                showToast(context.applicationContext, err.message ?: "Transfer failed")
                            }
                        }
                        Toast.makeText(
                            context.applicationContext,
                            "Sending ${prepared.displayName} to $targetName…",
                            Toast.LENGTH_SHORT,
                        ).show()
                        onDoneAndClose()
                    }.onFailure { err ->
                        phase = SheetPhase.Error(err.message ?: "Unable to read shared file.")
                    }
                }
                is SharePayload.MultipleFiles -> {
                    phase = SheetPhase.Preparing("Preparing ${payload.uris.size} items…")
                    val preparedRes = app.transferManager.prepareMultipleShare(payload.uris)
                    preparedRes.onSuccess { prepared ->
                        app.appScope.launch {
                            val sendRes = app.transferManager.sendPreparedMultiShare(deviceId, prepared)
                            sendRes.onFailure { err ->
                                showToast(context.applicationContext, err.message ?: "Transfer failed")
                            }
                        }
                        Toast.makeText(
                            context.applicationContext,
                            "Sending ${payload.uris.size} items to $targetName…",
                            Toast.LENGTH_SHORT,
                        ).show()
                        onDoneAndClose()
                    }.onFailure { err ->
                        phase = SheetPhase.Error(err.message ?: "Unable to read shared files.")
                    }
                }
                is SharePayload.Text -> onDoneAndClose()
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDoneAndClose,
                ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Surface(
                color = semantics.surfaceCardElevated,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                border = BorderStroke(1.dp, semantics.cardBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // Header row: BrimdropMark + "Send to <Mac>" + live connection pill
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f),
                        ) {
                            BrimdropMark(size = 28.dp)
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = if (selectedDevice != null) "Send to $macName" else "Brimdrop",
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        val (pillText, pillFg, pillBg, pulse) = when {
                            isConnected -> Quadruple(
                                plainRouteDescription(coreState.connectionStatus.activeRouteKind),
                                semantics.success,
                                semantics.successSoft,
                                true,
                            )
                            phase is SheetPhase.Connecting -> Quadruple(
                                "Connecting…",
                                semantics.warning,
                                semantics.warningSoft,
                                true,
                            )
                            else -> Quadruple(
                                "Offline",
                                MaterialTheme.colorScheme.onSurfaceVariant,
                                semantics.iconWell,
                                false,
                            )
                        }
                        BrimStatusPill(
                            text = pillText,
                            contentColor = pillFg,
                            containerColor = pillBg,
                            leadingDot = true,
                            pulsingDot = pulse,
                        )
                    }

                    // Payload summary card
                    Surface(
                        color = semantics.surfaceCard,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, semantics.cardBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BrimIconWell(
                                icon = if (payload is SharePayload.MultipleFiles) {
                                    Icons.Outlined.PhotoLibrary
                                } else {
                                    Icons.Outlined.Description
                                },
                                tint = semantics.accentDisplay,
                                containerColor = semantics.accentSoft,
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = summaryTitle,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (summarySubtitle.isNotEmpty()) {
                                    Text(
                                        text = summarySubtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    // Live phase state / action buttons
                    when (val current = phase) {
                        SheetPhase.Connecting -> {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "Connecting to $macName…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                BrimProgressBar(
                                    progress = null,
                                    color = semantics.accentDisplay,
                                )
                            }
                        }
                        is SheetPhase.Preparing -> {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = current.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                BrimProgressBar(
                                    progress = null,
                                    color = semantics.accentDisplay,
                                )
                            }
                        }
                        SheetPhase.NoPairedMac -> {
                            Text(
                                text = "No paired Mac yet. Open Brimdrop to pair your Mac with a QR code.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = onDoneAndClose,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(46.dp),
                                ) {
                                    Text("Close")
                                }
                                Button(
                                    onClick = onOpenBrimdrop,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(46.dp),
                                ) {
                                    Text("Open Brimdrop")
                                }
                            }
                        }
                        is SheetPhase.Error -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                BrimIconWell(
                                    icon = Icons.Outlined.ErrorOutline,
                                    tint = semantics.danger,
                                    containerColor = semantics.dangerContainer,
                                    size = 32.dp,
                                    iconSize = 18.dp,
                                )
                                Text(
                                    text = current.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = onDoneAndClose,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(46.dp),
                                ) {
                                    Text("Close")
                                }
                                Button(
                                    onClick = { retryTick++ },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(46.dp),
                                ) {
                                    Text("Retry")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}
