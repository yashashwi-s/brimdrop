package com.brimdrop.android.ui.screens

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.brimdrop.android.bridge.ActiveTransferProgress
import com.brimdrop.android.bridge.CoreUiState
import com.brimdrop.android.bridge.IncomingFileOfferItem
import com.brimdrop.android.bridge.TransferHistoryItem
import com.brimdrop.android.transfer.FileTransferManager
import com.brimdrop.android.ui.MainActionState
import com.brimdrop.android.ui.screens.onboarding.isSetupIncomplete
import com.brimdrop.android.ui.theme.LocalBrimdropColors
import uniffi.brimdrop_ffi.FfiClipboardState
import uniffi.brimdrop_ffi.FfiConnectionState
import uniffi.brimdrop_ffi.FfiRouteKind

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    coreState: CoreUiState,
    actionState: MainActionState,
    onConnectSelectedDevice: () -> Unit,
    onStopRinging: (Context) -> Unit,
    onSyncClipboardNow: () -> Unit,
    onSendSingleFile: (Uri) -> Unit,
    onSendPhotoBatch: (List<Uri>) -> Unit,
    onCancelTransfer: (String) -> Unit,
    onRespondToFileOffer: (String, Boolean) -> Unit,
    onOpenReceivedFile: (TransferHistoryItem) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSetup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val semantics = LocalBrimdropColors.current

    var setupIncomplete by remember { mutableStateOf(isSetupIncomplete(context)) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                setupIncomplete = isSetupIncomplete(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val singleFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onSendSingleFile(uri)
    }

    val safePhotoPickerMax = remember {
        val systemMax = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { MediaStore.getPickImagesMaxLimit() }.getOrDefault(100)
        } else {
            100
        }
        FileTransferManager.MAX_PHOTO_BATCH_SIZE.coerceAtMost(systemMax).coerceAtLeast(2)
    }

    val photoBatchPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(safePhotoPickerMax),
    ) { uris ->
        if (uris.isNotEmpty()) onSendPhotoBatch(uris)
    }

    val selectedDevice = coreState.pairedDevices.firstOrNull { it.deviceId == coreState.selectedDeviceId }
        ?: coreState.pairedDevices.firstOrNull()
    val macName = selectedDevice?.deviceName ?: "your Mac"
    val isConnected = coreState.connectionStatus.state == FfiConnectionState.CONNECTED
    val isConnecting = coreState.connectionStatus.state == FfiConnectionState.CONNECTING ||
        coreState.connectionStatus.state == FfiConnectionState.RECONNECTING

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Brimdrop") },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = "Settings",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            // 1. Ringing alert banner (only while Mac is ringing this phone)
            if (coreState.isRinging) {
                item(key = "ringing") {
                    Surface(
                        color = semantics.dangerContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.NotificationsActive,
                                    contentDescription = null,
                                    tint = semantics.danger,
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = "Your Mac is ringing this phone",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = semantics.onDangerContainer,
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Button(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onStopRinging(context)
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = semantics.danger,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                            ) {
                                Text("Stop")
                            }
                        }
                    }
                }
            }

            // 1b. Pending incoming file offers (when auto-accept is OFF)
            if (coreState.pendingFileOffers.isNotEmpty()) {
                items(coreState.pendingFileOffers, key = { "offer-${it.transferId}" }) { offer ->
                    IncomingFileOfferCard(
                        offer = offer,
                        macName = macName,
                        onAccept = { onRespondToFileOffer(offer.transferId, true) },
                        onDecline = { onRespondToFileOffer(offer.transferId, false) },
                    )
                }
            }

            // 2. Borderless status header
            item(key = "status") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                isConnected -> "Connected to $macName"
                                isConnecting -> "Connecting to $macName…"
                                else -> "Not connected to $macName"
                            },
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = when {
                                isConnected -> plainRouteDescription(coreState.connectionStatus.activeRouteKind)
                                isConnecting -> "Looking for your Mac…"
                                else -> "Make sure Brimdrop is open on your Mac."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (!isConnected && !isConnecting && selectedDevice != null) {
                        Spacer(modifier = Modifier.width(12.dp))
                        FilledTonalButton(onClick = onConnectSelectedDevice) {
                            Text("Reconnect")
                        }
                    }
                }
            }

            // 3. Unfinished setup prompt (quiet tonal row)
            if (setupIncomplete) {
                item(key = "setup_prompt") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .clickable(onClick = onOpenSetup),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Finish setup",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = "Keep Brimdrop connected in the background",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }

            // 4. Send action row: Photos, Files (require active connection — A9)
            item(key = "send_actions") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SendActionTile(
                        icon = Icons.Outlined.PhotoLibrary,
                        label = "Photos",
                        enabled = isConnected && !actionState.isTransferBusy && selectedDevice != null,
                        onClick = {
                            photoBatchPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                            )
                        },
                        modifier = Modifier.weight(1f),
                    )
                    SendActionTile(
                        icon = Icons.Outlined.UploadFile,
                        label = "Files",
                        enabled = isConnected && !actionState.isTransferBusy && selectedDevice != null,
                        onClick = { singleFilePicker.launch(arrayOf("*/*")) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // 4b. Clipboard sync status row + one-tap "Sync now" (A3)
            item(key = "clipboard_status") {
                ClipboardStatusRow(
                    autoSyncEnabled = coreState.autoSyncClipboard,
                    clipboardState = coreState.clipboardState,
                    isConnected = isConnected,
                    macName = macName,
                    enabled = selectedDevice != null,
                    onSyncNow = onSyncClipboardNow,
                )
            }

            // 5. Live active transfers (both Sending and Receiving with real % and MB/s)
            if (coreState.activeTransfers.isNotEmpty()) {
                items(coreState.activeTransfers, key = { "active-${it.id}" }) { transfer ->
                    ActiveTransferRow(
                        transfer = transfer,
                        onCancel = { onCancelTransfer(transfer.id) },
                    )
                }
            } else if (actionState.isTransferBusy) {
                item(key = "active_transfer_fallback") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = actionState.transferStatusMessage ?: "Sending…",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = semantics.accentDisplay,
                        )
                    }
                }
            }

            // 6. Activity section
            item(key = "activity_header") {
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = semantics.hairline)
                Text(
                    text = "Activity",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                )
            }

            if (coreState.transferHistory.isEmpty()) {
                item(key = "activity_empty") {
                    Text(
                        text = "Files and photos you send or receive appear here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            } else {
                items(coreState.transferHistory, key = { it.id }) { item ->
                    ActivityTransferRow(
                        item = item,
                        onOpen = { onOpenReceivedFile(item) },
                    )
                    HorizontalDivider(
                        color = semantics.hairline,
                        modifier = Modifier.padding(start = 56.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun IncomingFileOfferCard(
    offer: IncomingFileOfferItem,
    macName: String,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    val context = LocalContext.current
    val sizeText = Formatter.formatShortFileSize(context, offer.fileSize)
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.Download,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Incoming file from $macName",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        text = offer.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "$sizeText · Save to Downloads/Brimdrop",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                OutlinedButton(onClick = onDecline) {
                    Text("Decline")
                }
                Button(onClick = onAccept) {
                    Text("Accept")
                }
            }
        }
    }
}

@Composable
private fun ClipboardStatusRow(
    autoSyncEnabled: Boolean,
    clipboardState: FfiClipboardState?,
    isConnected: Boolean,
    macName: String,
    enabled: Boolean,
    onSyncNow: () -> Unit,
) {
    val statusLine = remember(autoSyncEnabled, clipboardState, isConnected, macName) {
        formatClipboardStatusLine(
            autoSyncEnabled = autoSyncEnabled,
            state = clipboardState,
            isConnected = isConnected,
            macName = macName,
        )
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentPaste,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Clipboard",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        text = statusLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            TextButton(
                onClick = onSyncNow,
                enabled = enabled,
            ) {
                Text("Sync now")
            }
        }
    }
}

private fun formatClipboardStatusLine(
    autoSyncEnabled: Boolean,
    state: FfiClipboardState?,
    isConnected: Boolean,
    macName: String,
): String {
    if (!autoSyncEnabled && state == null) return "Auto-sync off"
    if (state == null) {
        return if (isConnected) "Ready to sync with $macName" else "Waiting for $macName…"
    }
    if (!state.peerInSync) {
        return "Waiting for $macName…"
    }
    val preview = state.preview.replace('\n', ' ').trim()
    val relTime = formatRelativeMillis(state.lastSyncedAtMs ?: state.updatedAtMs)
    return if (preview.isNotEmpty()) {
        val clipped = if (preview.length > 28) "${preview.take(28)}…" else preview
        "Synced · '$clipped' · $relTime"
    } else {
        "Synced · $relTime"
    }
}

private fun formatRelativeMillis(timestampMs: Long): String {
    val diffMs = (System.currentTimeMillis() - timestampMs).coerceAtLeast(0L)
    val secs = diffMs / 1000L
    return when {
        secs < 45L -> "just now"
        secs < 3600L -> "${(secs / 60L).coerceAtLeast(1L)}m ago"
        secs < 86_400L -> "${secs / 3600L}h ago"
        else -> "${secs / 86_400L}d ago"
    }
}

@Composable
private fun SendActionTile(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 14.dp),
        modifier = modifier,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ActiveTransferRow(
    transfer: ActiveTransferProgress,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val semantics = LocalBrimdropColors.current
    val verb = when {
        transfer.isPreparing -> "Preparing"
        transfer.isInbound -> "Receiving"
        else -> "Sending"
    }
    val doneStr = Formatter.formatShortFileSize(context, transfer.bytesTransferred)
    val totalStr = Formatter.formatShortFileSize(context, transfer.totalBytes)
    val speedStr = if (!transfer.isPreparing && transfer.throughputMbps >= 0.1) {
        " · %.1f MB/s".format(transfer.throughputMbps)
    } else {
        ""
    }
    val detail = if (transfer.totalBytes > 0L) {
        "$verb · $doneStr of $totalStr · ${transfer.percent}%$speedStr"
    } else {
        "$verb…"
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = transfer.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!transfer.isPreparing && !transfer.isInbound) {
                    IconButton(onClick = onCancel) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Cancel",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (transfer.totalBytes > 0L) {
                LinearProgressIndicator(
                    progress = { transfer.progress },
                    modifier = Modifier.fillMaxWidth(),
                    color = semantics.accentDisplay,
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = semantics.accentDisplay,
                )
            }
        }
    }
}

@Composable
private fun ActivityTransferRow(
    item: TransferHistoryItem,
    onOpen: () -> Unit,
) {
    val context = LocalContext.current
    val sizeText = Formatter.formatShortFileSize(context, item.totalBytes)
    val directionText = if (item.isInbound) "Received" else "Sent"
    val canOpen = item.isInbound && (!item.exportedUri.isNullOrBlank() || !item.savedPath.isNullOrBlank())
    val supporting = when {
        item.deduplicated && !item.isInbound -> "Already on Mac · 0 B sent"
        item.deduplicated && item.isInbound -> "Already on phone · 0 B sent"
        item.isBatch && item.totalFiles > 1 -> "$directionText · ${item.deliveredFiles} items · $sizeText"
        canOpen -> "$directionText · $sizeText · Tap to open"
        else -> "$directionText · $sizeText"
    }

    ListItem(
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        leadingContent = {
            Icon(
                imageVector = if (item.isInbound) Icons.Outlined.ArrowDownward else Icons.Outlined.ArrowUpward,
                contentDescription = directionText,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        headlineContent = {
            Text(
                text = item.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            Text(
                text = supporting,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = if (canOpen) {
            {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Open file",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            null
        },
        modifier = if (canOpen) Modifier.clickable(onClick = onOpen) else Modifier,
    )
}

fun plainRouteDescription(kind: FfiRouteKind?): String = when (kind) {
    FfiRouteKind.LAN_DIRECT -> "Same Wi-Fi"
    FfiRouteKind.TAILSCALE_HTTPS -> "Tailscale"
    FfiRouteKind.IROH_DIRECT -> "Over the internet"
    FfiRouteKind.IROH_RELAY -> "Relay"
    null -> "Ready"
}
