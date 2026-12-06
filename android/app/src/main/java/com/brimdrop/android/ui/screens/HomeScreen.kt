package com.brimdrop.android.ui.screens

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.LaptopMac
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.brimdrop.android.bridge.ActiveTransferProgress
import com.brimdrop.android.bridge.CoreUiState
import com.brimdrop.android.bridge.IncomingFileOfferItem
import com.brimdrop.android.bridge.TransferHistoryItem
import com.brimdrop.android.bridge.TransferPhase
import com.brimdrop.android.service.ClipboardQuickSettingsTile
import com.brimdrop.android.transfer.FileTransferManager
import com.brimdrop.android.transfer.ReceivedFileExporter
import com.brimdrop.android.ui.MainActionState
import com.brimdrop.android.ui.components.BrimCardDivider
import com.brimdrop.android.ui.components.BrimCardGroup
import com.brimdrop.android.ui.components.BrimIconWell
import com.brimdrop.android.ui.components.BrimProgressBar
import com.brimdrop.android.ui.components.BrimPulseDot
import com.brimdrop.android.ui.components.BrimSectionHeader
import com.brimdrop.android.ui.components.BrimStatusPill
import com.brimdrop.android.ui.components.BrimdropMark
import com.brimdrop.android.ui.screens.onboarding.isSetupIncomplete
import com.brimdrop.android.ui.theme.LocalBrimdropColors
import com.brimdrop.android.ui.theme.tabular
import java.util.Locale
import kotlinx.coroutines.delay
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
    onSendMultipleFiles: (List<Uri>) -> Unit,
    onSendFolder: (Uri) -> Unit,
    onSendPhotoBatch: (List<Uri>) -> Unit,
    onCancelTransfer: (String) -> Unit,
    onRespondToFileOffer: (String, Boolean) -> Unit,
    onOpenReceivedFile: (TransferHistoryItem) -> Unit,
    onShowMessage: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSetup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val semantics = LocalBrimdropColors.current

    var setupIncomplete by remember { mutableStateOf(isSetupIncomplete(context)) }
    var qsTileAdded by remember { mutableStateOf(ClipboardQuickSettingsTile.isTileAdded(context)) }
    var qsTilePromoDismissed by remember { mutableStateOf(ClipboardQuickSettingsTile.isPromoDismissed(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                setupIncomplete = isSetupIncomplete(context)
                qsTileAdded = ClipboardQuickSettingsTile.isTileAdded(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val multiFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) onSendMultipleFiles(uris)
    }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri != null) onSendFolder(treeUri)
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
    val activeRoute = coreState.routes.firstOrNull { it.routeId == coreState.connectionStatus.activeRouteId }
    val activeRouteRttMs = activeRoute?.ewmaRttMs
    val canSendFiles = isConnected && !actionState.isTransferBusy && selectedDevice != null

    val clipboardSubtitle = remember(
        coreState.autoSyncClipboard,
        coreState.clipboardState,
        isConnected,
        macName,
    ) {
        formatCompactClipboardSubtitle(
            autoSyncEnabled = coreState.autoSyncClipboard,
            state = coreState.clipboardState,
            isConnected = isConnected,
        )
    }
    val clipboardInSync = coreState.clipboardState?.peerInSync == true

    val showQsPromo = ClipboardQuickSettingsTile.supportsOneTapAdd() &&
        !qsTileAdded &&
        !qsTilePromoDismissed &&
        selectedDevice != null

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        BrimdropMark(size = 28.dp)
                        Text(
                            text = "Brimdrop",
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = "Settings",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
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
                .padding(innerPadding)
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                ),
            contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp),
        ) {
            // 1. Ringing alert banner (highest urgency when Mac is ringing this phone)
            if (coreState.isRinging) {
                item(key = "ringing") {
                    Surface(
                        color = semantics.dangerContainer,
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.25.dp, semantics.danger.copy(alpha = 0.65f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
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
                                BrimIconWell(
                                    icon = Icons.Outlined.NotificationsActive,
                                    tint = semantics.danger,
                                    containerColor = semantics.danger.copy(alpha = 0.16f),
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = "Ringing this phone",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = semantics.onDangerContainer,
                                    )
                                    Text(
                                        text = "Triggered from $macName",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = semantics.onDangerContainer.copy(alpha = 0.8f),
                                    )
                                }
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

            // 2. Unmistakable top-priority Incoming File Offer Card(s)
            if (coreState.pendingFileOffers.isNotEmpty()) {
                items(coreState.pendingFileOffers, key = { "offer-${it.transferId}" }) { offer ->
                    AnimatedVisibility(
                        visible = true,
                        enter = fadeIn() + expandVertically(
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioLowBouncy,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                        ),
                        exit = fadeOut() + shrinkVertically(),
                    ) {
                        IncomingFileOfferCard(
                            offer = offer,
                            onAccept = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                onRespondToFileOffer(offer.transferId, true)
                            },
                            onDecline = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onRespondToFileOffer(offer.transferId, false)
                            },
                        )
                    }
                }
            }

            // 3. Hero Connection Card
            item(key = "hero_connection") {
                HeroConnectionCard(
                    macName = macName,
                    isConnected = isConnected,
                    isConnecting = isConnecting,
                    routeKind = coreState.connectionStatus.activeRouteKind,
                    rttMs = activeRouteRttMs,
                    canReconnect = !isConnected && !isConnecting && selectedDevice != null,
                    onReconnect = onConnectSelectedDevice,
                )
            }

            // 4. Compact Finish Setup pill (only when background permissions incomplete)
            if (setupIncomplete) {
                item(key = "setup_prompt") {
                    Spacer(modifier = Modifier.height(10.dp))
                    BrimCardGroup(
                        containerColor = semantics.warningSoft,
                        borderColor = semantics.warning.copy(alpha = 0.35f),
                        cornerRadius = 16.dp,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onOpenSetup)
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f),
                            ) {
                                BrimIconWell(
                                    icon = Icons.Outlined.Tune,
                                    tint = semantics.warning,
                                    containerColor = semantics.warning.copy(alpha = 0.16f),
                                    size = 34.dp,
                                    iconSize = 18.dp,
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Finish background setup",
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    Text(
                                        text = "Keep Brimdrop connected when screen is off",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = "Open setup",
                                tint = semantics.warning,
                            )
                        }
                    }
                }
            }

            // 5. Tactile 2×2 Action Grid (Files · Folder · Photos · Clipboard)
            item(key = "send_grid") {
                BrimSectionHeader(title = "Send to $macName")
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        ActionGridTile(
                            icon = Icons.Outlined.Description,
                            iconTint = semantics.accentDisplay,
                            iconBg = semantics.accentSoft,
                            title = "Files",
                            subtitle = "Any document",
                            enabled = canSendFiles,
                            onClick = { multiFilePicker.launch(arrayOf("*/*")) },
                            modifier = Modifier.weight(1f),
                        )
                        ActionGridTile(
                            icon = Icons.Outlined.Folder,
                            iconTint = semantics.warning,
                            iconBg = semantics.warningSoft,
                            title = "Folder",
                            subtitle = "Keep subfolders",
                            enabled = canSendFiles,
                            onClick = { folderPicker.launch(null) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        ActionGridTile(
                            icon = Icons.Outlined.PhotoLibrary,
                            iconTint = Color(0xFF06B6D4),
                            iconBg = Color(0x2006B6D4),
                            title = "Photos",
                            subtitle = "Up to $safePhotoPickerMax items",
                            enabled = canSendFiles,
                            onClick = {
                                photoBatchPicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                                )
                            },
                            modifier = Modifier.weight(1f),
                        )
                        ActionGridTile(
                            icon = Icons.Outlined.ContentPaste,
                            iconTint = semantics.success,
                            iconBg = semantics.successSoft,
                            title = "Clipboard",
                            subtitle = clipboardSubtitle,
                            enabled = selectedDevice != null,
                            statusDotColor = if (clipboardInSync) semantics.success else null,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSyncClipboardNow()
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // 5b. Dismissible 1-tap "Add Quick Settings tile" strip (API 33+)
            if (showQsPromo) {
                item(key = "qs_tile_promo") {
                    Spacer(modifier = Modifier.height(10.dp))
                    BrimCardGroup(cornerRadius = 16.dp) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BrimIconWell(
                                icon = Icons.Outlined.Bolt,
                                tint = semantics.accentDisplay,
                                containerColor = semantics.accentSoft,
                                size = 32.dp,
                                iconSize = 18.dp,
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Add Quick Settings tile",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = "Swipe down from any app to send clipboard",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            FilledTonalButton(
                                onClick = {
                                    ClipboardQuickSettingsTile.requestAddTile(context) { added, msg ->
                                        if (added) qsTileAdded = true
                                        onShowMessage(msg)
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.height(34.dp),
                            ) {
                                Text("Add", style = MaterialTheme.typography.labelLarge)
                            }
                            IconButton(
                                onClick = {
                                    ClipboardQuickSettingsTile.dismissPromo(context)
                                    qsTilePromoDismissed = true
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Dismiss",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }

            // 6. Live Active Transfers (4-phase rich progress cards)
            if (coreState.activeTransfers.isNotEmpty()) {
                item(key = "transfers_header") {
                    BrimSectionHeader(title = "Transfers")
                }
                items(coreState.activeTransfers, key = { "active-${it.id}" }) { transfer ->
                    ActiveTransferRow(
                        transfer = transfer,
                        macName = macName,
                        onCancel = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onCancelTransfer(transfer.id)
                        },
                    )
                }
            } else if (actionState.isTransferBusy) {
                item(key = "active_transfer_fallback") {
                    BrimSectionHeader(title = "Transfers")
                    BrimCardGroup(cornerRadius = 16.dp) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = actionState.transferStatusMessage ?: "Preparing transfer…",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            BrimProgressBar(
                                progress = null,
                                color = semantics.accentDisplay,
                            )
                        }
                    }
                }
            }

            // 7. Recent Activity grouped surface card
            item(key = "activity_header") {
                BrimSectionHeader(title = "Recent activity")
            }

            if (coreState.transferHistory.isEmpty()) {
                item(key = "activity_empty") {
                    BrimCardGroup {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            BrimIconWell(
                                icon = Icons.Outlined.Share,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                containerColor = semantics.iconWell,
                                size = 44.dp,
                                iconSize = 22.dp,
                                cornerRadius = 12.dp,
                            )
                            Text(
                                text = "No transfers yet",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = "Tip: Share photos, files, or links from any app → Brimdrop",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            } else {
                item(key = "activity_card") {
                    BrimCardGroup {
                        coreState.transferHistory.forEachIndexed { idx, item ->
                            ActivityTransferRow(
                                item = item,
                                onOpen = { onOpenReceivedFile(item) },
                            )
                            if (idx < coreState.transferHistory.lastIndex) {
                                BrimCardDivider(startIndent = 64.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroConnectionCard(
    macName: String,
    isConnected: Boolean,
    isConnecting: Boolean,
    routeKind: FfiRouteKind?,
    rttMs: Double?,
    canReconnect: Boolean,
    onReconnect: () -> Unit,
) {
    val semantics = LocalBrimdropColors.current
    val dotColor = when {
        isConnected -> semantics.success
        isConnecting -> semantics.warning
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    }
    val routeLabel = when {
        isConnected -> buildString {
            append(plainRouteDescription(routeKind))
            if (rttMs != null && rttMs > 0.0) {
                append(" · ")
                append(formatRtt(rttMs))
            }
        }
        isConnecting -> "Looking for your Mac…"
        else -> "Offline · Open Brimdrop on Mac"
    }
    val pillFg = when {
        isConnected -> semantics.success
        isConnecting -> semantics.warning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val pillBg = when {
        isConnected -> semantics.successSoft
        isConnecting -> semantics.warningSoft
        else -> semantics.iconWell
    }

    BrimCardGroup(
        cornerRadius = 20.dp,
        modifier = Modifier.padding(top = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                // Laptop icon well with overlaid live breathing dot
                Box(modifier = Modifier.size(46.dp)) {
                    BrimIconWell(
                        icon = Icons.Outlined.LaptopMac,
                        tint = if (isConnected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        containerColor = semantics.iconWell,
                        size = 44.dp,
                        iconSize = 22.dp,
                        cornerRadius = 13.dp,
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(semantics.surfaceCard)
                            .padding(2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BrimPulseDot(
                            color = dotColor,
                            pulsing = isConnected || isConnecting,
                            size = 8.dp,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = macName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    BrimStatusPill(
                        text = routeLabel,
                        contentColor = pillFg,
                        containerColor = pillBg,
                        icon = if (isConnected) routeGlyph(routeKind) else null,
                        leadingDot = !isConnected,
                        pulsingDot = isConnecting,
                    )
                }
            }

            if (canReconnect) {
                Spacer(modifier = Modifier.width(10.dp))
                FilledTonalButton(
                    onClick = onReconnect,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text("Reconnect")
                }
            }
        }
    }
}

@Composable
private fun IncomingFileOfferCard(
    offer: IncomingFileOfferItem,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    val context = LocalContext.current
    val semantics = LocalBrimdropColors.current
    val sizeText = Formatter.formatShortFileSize(context, offer.fileSize)
    val saveFolderLabel = remember(context) { ReceivedFileExporter.getCustomSaveFolderLabel(context) }

    var nowMs by remember(offer.transferId) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(offer.transferId, offer.expiresAtMs) {
        while (nowMs < offer.expiresAtMs) {
            delay(1_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val totalDurationMs = (offer.expiresAtMs - offer.createdAtMs).coerceAtLeast(1_000L)
    val remainingMs = (offer.expiresAtMs - nowMs).coerceAtLeast(0L)
    val remainingSecs = ((remainingMs + 500L) / 1_000L).toInt()
    val progress = (remainingMs.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)

    Surface(
        color = semantics.surfaceCardElevated,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.5.dp, semantics.accentDisplay),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Top urgency strip: pulsing orange dot + sender label + live tabular countdown pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    BrimPulseDot(color = semantics.accentDisplay, pulsing = true, size = 8.dp)
                    Text(
                        text = "INCOMING FROM ${offer.senderName.uppercase(Locale.getDefault())}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                BrimStatusPill(
                    text = "${remainingSecs}s",
                    contentColor = MaterialTheme.colorScheme.primary,
                    containerColor = semantics.accentSoft,
                )
            }

            // File identity row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BrimIconWell(
                    icon = Icons.Outlined.Download,
                    tint = semantics.accentDisplay,
                    containerColor = semantics.accentSoft,
                    size = 42.dp,
                    iconSize = 22.dp,
                    cornerRadius = 12.dp,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = offer.fileName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "$sizeText · Saves to $saveFolderLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Live 1s countdown bar
            BrimProgressBar(
                progress = progress,
                color = semantics.accentDisplay,
                height = 4.dp,
            )

            // Equal-width Decline / Accept CTAs
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDecline,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Decline")
                }
                Button(
                    onClick = onAccept,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Check,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Accept")
                }
            }
        }
    }
}

@Composable
private fun ActionGridTile(
    icon: ImageVector,
    iconTint: Color,
    iconBg: Color,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    statusDotColor: Color? = null,
) {
    val semantics = LocalBrimdropColors.current
    Surface(
        color = semantics.surfaceCard,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, semantics.cardBorder),
        modifier = modifier
            .heightIn(min = 96.dp)
            .alpha(if (enabled) 1f else 0.48f)
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                BrimIconWell(
                    icon = icon,
                    tint = iconTint,
                    containerColor = iconBg,
                    size = 36.dp,
                    iconSize = 20.dp,
                    cornerRadius = 10.dp,
                )
                if (statusDotColor != null) {
                    Box(
                        modifier = Modifier
                            .padding(top = 4.dp, end = 2.dp)
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusDotColor),
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ActiveTransferRow(
    transfer: ActiveTransferProgress,
    macName: String,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val semantics = LocalBrimdropColors.current

    val doneStr = Formatter.formatShortFileSize(context, transfer.bytesTransferred)
    val totalStr = Formatter.formatShortFileSize(context, transfer.totalBytes)
    val speedStr = if (transfer.phase == TransferPhase.TRANSFERRING && transfer.throughputMbps >= 0.1) {
        " · %.1f MB/s".format(Locale.US, transfer.throughputMbps)
    } else {
        ""
    }

    val barColor = when (transfer.phase) {
        TransferPhase.WAITING_FOR_ACCEPT -> semantics.warning
        TransferPhase.VERIFYING -> semantics.success
        TransferPhase.PREPARING, TransferPhase.TRANSFERRING -> semantics.accentDisplay
    }
    val wellIcon = when (transfer.phase) {
        TransferPhase.WAITING_FOR_ACCEPT -> Icons.Outlined.HourglassEmpty
        else -> if (transfer.isInbound) Icons.Outlined.ArrowDownward else Icons.Outlined.ArrowUpward
    }
    val wellTint = when (transfer.phase) {
        TransferPhase.WAITING_FOR_ACCEPT -> semantics.warning
        TransferPhase.VERIFYING -> semantics.success
        else -> semantics.accentDisplay
    }
    val wellBg = when (transfer.phase) {
        TransferPhase.WAITING_FOR_ACCEPT -> semantics.warningSoft
        TransferPhase.VERIFYING -> semantics.successSoft
        else -> semantics.accentSoft
    }

    val detailText = when (transfer.phase) {
        TransferPhase.WAITING_FOR_ACCEPT ->
            transfer.statusBody ?: "Waiting for $macName to accept…"
        TransferPhase.PREPARING ->
            if (transfer.totalBytes > 0L) "Preparing · $doneStr of $totalStr" else "Preparing transfer…"
        TransferPhase.VERIFYING ->
            "Verifying SHA-256 integrity…"
        TransferPhase.TRANSFERRING -> {
            val verb = if (transfer.isInbound) "Receiving" else "Sending"
            if (transfer.totalBytes > 0L) "$verb · $doneStr of $totalStr$speedStr" else "$verb…"
        }
    }
    val detailColor = if (transfer.phase == TransferPhase.WAITING_FOR_ACCEPT) {
        semantics.warning
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    val progressFraction: Float? = when (transfer.phase) {
        TransferPhase.WAITING_FOR_ACCEPT, TransferPhase.VERIFYING -> null
        TransferPhase.PREPARING, TransferPhase.TRANSFERRING ->
            if (transfer.totalBytes > 0L) transfer.progress else null
    }
    val canCancel = !transfer.isInbound && !transfer.isPreparing && !transfer.isVerifying

    BrimCardGroup(
        cornerRadius = 16.dp,
        borderColor = if (transfer.phase == TransferPhase.WAITING_FOR_ACCEPT) {
            semantics.warning.copy(alpha = 0.45f)
        } else {
            semantics.cardBorder
        },
        modifier = Modifier.padding(bottom = 8.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BrimIconWell(
                    icon = wellIcon,
                    tint = wellTint,
                    containerColor = wellBg,
                    size = 36.dp,
                    iconSize = 18.dp,
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = transfer.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = detailText,
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = detailColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (transfer.phase == TransferPhase.TRANSFERRING && transfer.totalBytes > 0L) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "${transfer.percent}%",
                        style = MaterialTheme.typography.labelLarge.tabular(),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (canCancel) {
                    IconButton(
                        onClick = onCancel,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Cancel transfer",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            BrimProgressBar(
                progress = progressFraction,
                color = barColor,
                height = 6.dp,
            )
        }
    }
}

@Composable
private fun ActivityTransferRow(
    item: TransferHistoryItem,
    onOpen: () -> Unit,
) {
    val context = LocalContext.current
    val semantics = LocalBrimdropColors.current
    val sizeText = Formatter.formatShortFileSize(context, item.totalBytes)
    val directionText = if (item.isInbound) "Received" else "Sent"
    val canOpen = item.isInbound && (!item.exportedUri.isNullOrBlank() || !item.savedPath.isNullOrBlank())
    val parentSubpath = remember(item.relativePath) {
        val dirs = ReceivedFileExporter.sanitizeRelativeSubdirs(item.relativePath)
        if (dirs.isEmpty()) null else dirs.joinToString("/")
    }

    val wellIcon = when {
        item.isBatch -> Icons.Outlined.Folder
        item.isInbound -> Icons.Outlined.ArrowDownward
        else -> Icons.Outlined.ArrowUpward
    }
    val wellTint = when {
        item.deduplicated -> semantics.success
        item.isBatch -> semantics.warning
        item.isInbound -> Color(0xFF06B6D4)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val wellBg = when {
        item.deduplicated -> semantics.successSoft
        item.isBatch -> semantics.warningSoft
        item.isInbound -> Color(0x1E06B6D4)
        else -> semantics.iconWell
    }

    val supporting = when {
        item.isBatch && item.totalFiles > 1 -> "$directionText · ${item.deliveredFiles} items · $sizeText"
        parentSubpath != null && canOpen -> "$directionText · $sizeText · $parentSubpath"
        parentSubpath != null -> "$directionText · $sizeText · $parentSubpath"
        canOpen -> "$directionText · $sizeText · Tap to open"
        else -> "$directionText · $sizeText"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (canOpen) Modifier.clickable(onClick = onOpen) else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrimIconWell(
            icon = wellIcon,
            tint = wellTint,
            containerColor = wellBg,
            size = 38.dp,
            iconSize = 19.dp,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = item.label,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.deduplicated) {
                BrimStatusPill(
                    text = if (item.isInbound) "Already on phone · 0 B sent" else "Already on Mac · 0 B sent",
                    contentColor = semantics.success,
                    containerColor = semantics.successSoft,
                )
            } else {
                Text(
                    text = supporting,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (canOpen) {
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "Open file",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun formatCompactClipboardSubtitle(
    autoSyncEnabled: Boolean,
    state: FfiClipboardState?,
    isConnected: Boolean,
): String {
    if (!autoSyncEnabled && state == null) return "Tap to send"
    if (state == null) return if (isConnected) "Send to Mac" else "Queue offline"
    if (!state.peerInSync) return "Queued for Mac"
    val preview = state.preview.replace('\n', ' ').trim()
    val relTime = formatRelativeMillis(state.lastSyncedAtMs ?: state.updatedAtMs)
    return if (preview.isNotEmpty()) {
        val clipped = if (preview.length > 14) "${preview.take(14)}…" else preview
        "'$clipped' · $relTime"
    } else {
        "Synced $relTime"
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

private fun formatRtt(rttMs: Double): String =
    if (rttMs < 10.0) String.format(Locale.US, "%.1f ms", rttMs)
    else "${rttMs.toInt()} ms"

private fun routeGlyph(kind: FfiRouteKind?): ImageVector = when (kind) {
    FfiRouteKind.LAN_DIRECT -> Icons.Outlined.Wifi
    FfiRouteKind.TAILSCALE_HTTPS -> Icons.Outlined.Shield
    FfiRouteKind.IROH_DIRECT -> Icons.Outlined.Public
    FfiRouteKind.IROH_RELAY -> Icons.Outlined.Cloud
    null -> Icons.Outlined.Wifi
}

fun plainRouteDescription(kind: FfiRouteKind?): String = when (kind) {
    FfiRouteKind.LAN_DIRECT -> "Same Wi-Fi"
    FfiRouteKind.TAILSCALE_HTTPS -> "Tailscale"
    FfiRouteKind.IROH_DIRECT -> "Over the internet"
    FfiRouteKind.IROH_RELAY -> "Relay"
    null -> "Ready"
}
