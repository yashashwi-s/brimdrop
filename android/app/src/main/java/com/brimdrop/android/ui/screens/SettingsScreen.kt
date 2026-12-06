package com.brimdrop.android.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.LaptopMac
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.brimdrop.android.BuildConfig
import com.brimdrop.android.R
import com.brimdrop.android.bridge.CoreUiState
import com.brimdrop.android.service.ClipboardQuickSettingsTile
import com.brimdrop.android.transfer.ReceivedFileExporter
import com.brimdrop.android.ui.components.BrimCardDivider
import com.brimdrop.android.ui.components.BrimCardGroup
import com.brimdrop.android.ui.components.BrimIconWell
import com.brimdrop.android.ui.components.BrimProgressBar
import com.brimdrop.android.ui.components.BrimPulseDot
import com.brimdrop.android.ui.components.BrimSectionHeader
import com.brimdrop.android.ui.components.BrimStatusPill
import com.brimdrop.android.ui.screens.onboarding.isSetupIncomplete
import com.brimdrop.android.ui.theme.LocalBrimdropColors
import com.brimdrop.android.ui.theme.tabular
import com.brimdrop.android.update.AppUpdateInfo
import com.brimdrop.android.update.InAppUpdater
import com.brimdrop.android.update.UpdateCheckResult
import kotlinx.coroutines.launch
import uniffi.brimdrop_ffi.FfiConnectionState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    coreState: CoreUiState,
    onBack: () -> Unit,
    onPairDifferentMac: () -> Unit,
    onForgetMac: (String) -> Unit,
    onToggleNotificationMirroring: (Boolean) -> Unit,
    onToggleAutoSyncClipboard: (Boolean) -> Unit,
    onToggleTrustedAutoAccept: (Boolean) -> Unit,
    onSyncRecentPhotos: () -> Unit,
    onShowMessage: (String) -> Unit,
    onOpenSetup: () -> Unit,
    onOpenAdvanced: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val semantics = LocalBrimdropColors.current
    val scope = rememberCoroutineScope()
    var showForgetConfirm by remember { mutableStateOf(false) }

    var setupIncomplete by remember { mutableStateOf(isSetupIncomplete(context)) }
    var qsTileAdded by remember { mutableStateOf(ClipboardQuickSettingsTile.isTileAdded(context)) }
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

    var saveFolderLabel by remember { mutableStateOf(ReceivedFileExporter.getCustomSaveFolderLabel(context)) }
    var hasCustomSaveFolder by remember { mutableStateOf(ReceivedFileExporter.hasCustomSaveFolder(context)) }
    val saveFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri != null) {
            saveFolderLabel = ReceivedFileExporter.setCustomSaveFolder(context, treeUri)
            hasCustomSaveFolder = true
        }
    }

    var availableUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var updateStatusText by remember { mutableStateOf<String?>(null) }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var isDownloadingUpdate by remember { mutableStateOf(false) }
    var updateDownloadProgress by remember { mutableFloatStateOf(0f) }

    val selectedDevice = coreState.pairedDevices.firstOrNull { it.deviceId == coreState.selectedDeviceId }
        ?: coreState.pairedDevices.firstOrNull()
    val isConnected = coreState.connectionStatus.state == FfiConnectionState.CONNECTED

    val mediaPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) onSyncRecentPhotos()
    }

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 28.dp),
        ) {
            // 1. Paired Mac Hero Card
            BrimSectionHeader(title = "Paired Mac")
            BrimCardGroup {
                if (selectedDevice != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(modifier = Modifier.size(46.dp)) {
                            BrimIconWell(
                                icon = Icons.Outlined.LaptopMac,
                                tint = MaterialTheme.colorScheme.onSurface,
                                containerColor = semantics.iconWell,
                                size = 44.dp,
                                iconSize = 22.dp,
                                cornerRadius = 12.dp,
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
                                    color = if (isConnected) semantics.success else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                    pulsing = isConnected,
                                    size = 8.dp,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = selectedDevice.deviceName,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val routeText = if (isConnected) {
                                "Connected · ${plainRouteDescription(coreState.connectionStatus.activeRouteKind)}"
                            } else {
                                "Not connected"
                            }
                            BrimStatusPill(
                                text = routeText,
                                contentColor = if (isConnected) semantics.success else MaterialTheme.colorScheme.onSurfaceVariant,
                                containerColor = if (isConnected) semantics.successSoft else semantics.iconWell,
                                leadingDot = true,
                                pulsingDot = isConnected,
                            )
                        }
                    }

                    BrimCardDivider(startIndent = 16.dp)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalButton(
                            onClick = onPairDifferentMac,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.QrCodeScanner,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Pair another Mac", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(
                            onClick = { showForgetConfirm = true },
                            colors = ButtonDefaults.textButtonColors(contentColor = semantics.danger),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Forget")
                        }
                    }
                } else {
                    SettingsActionRow(
                        icon = Icons.Outlined.QrCodeScanner,
                        iconTint = semantics.accentDisplay,
                        iconBg = semantics.accentSoft,
                        title = "Pair a Mac",
                        subtitle = "Scan the QR code from Brimdrop on your Mac",
                        onClick = onPairDifferentMac,
                    )
                }
            }

            // 2. Sync & Transfers Card Group
            BrimSectionHeader(title = "Sync & transfers")
            BrimCardGroup {
                SettingsSwitchRow(
                    icon = Icons.Outlined.Notifications,
                    iconTint = semantics.warning,
                    iconBg = semantics.warningSoft,
                    title = "Show notifications on Mac",
                    subtitle = "Verification codes are hidden automatically on-device.",
                    checked = coreState.notificationMirroringEnabled,
                    onCheckedChange = onToggleNotificationMirroring,
                )

                BrimCardDivider()

                // Auto-sync clipboard + API 33+ 1-tap Add Quick Settings tile button
                Column(modifier = Modifier.fillMaxWidth()) {
                    SettingsSwitchRow(
                        icon = Icons.Outlined.ContentPaste,
                        iconTint = Color(0xFF06B6D4),
                        iconBg = Color(0x1E06B6D4),
                        title = "Auto-sync clipboard",
                        subtitle = "Mac → phone is automatic. Phone → Mac syncs on open, via Quick Settings, or Share → Brimdrop.",
                        checked = coreState.autoSyncClipboard,
                        onCheckedChange = onToggleAutoSyncClipboard,
                    )
                    if (ClipboardQuickSettingsTile.supportsOneTapAdd()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 64.dp, end = 16.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            if (qsTileAdded) {
                                BrimStatusPill(
                                    text = "Quick Settings tile added",
                                    contentColor = semantics.success,
                                    containerColor = semantics.successSoft,
                                    icon = Icons.Outlined.Bolt,
                                )
                            } else {
                                FilledTonalButton(
                                    onClick = {
                                        ClipboardQuickSettingsTile.requestAddTile(context) { added, msg ->
                                            if (added) qsTileAdded = true
                                            onShowMessage(msg)
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier.height(34.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Bolt,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Add Quick Settings tile", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }

                BrimCardDivider()

                SettingsSwitchRow(
                    icon = Icons.Outlined.Download,
                    iconTint = semantics.success,
                    iconBg = semantics.successSoft,
                    title = "Accept files automatically",
                    subtitle = "Save files from this Mac straight to $saveFolderLabel without asking each time.",
                    checked = coreState.isTrustedAutoAccept,
                    onCheckedChange = onToggleTrustedAutoAccept,
                )

                BrimCardDivider()

                // Custom Save Folder Picker (preserved & elevated)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { saveFolderPicker.launch(null) }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BrimIconWell(
                        icon = Icons.Outlined.FolderOpen,
                        tint = semantics.accentDisplay,
                        containerColor = semantics.accentSoft,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "Save received files to",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Surface(
                            color = semantics.iconWell,
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text(
                                text = saveFolderLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (hasCustomSaveFolder) {
                            TextButton(
                                onClick = {
                                    ReceivedFileExporter.clearCustomSaveFolder(context)
                                    saveFolderLabel = ReceivedFileExporter.getCustomSaveFolderLabel(context)
                                    hasCustomSaveFolder = false
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Text("Reset")
                            }
                        }
                        TextButton(
                            onClick = { saveFolderPicker.launch(null) },
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) {
                            Text("Choose")
                        }
                    }
                }

                BrimCardDivider()

                SettingsActionRow(
                    icon = Icons.Outlined.PhotoLibrary,
                    iconTint = Color(0xFF06B6D4),
                    iconBg = Color(0x1E06B6D4),
                    title = "Sync recent photos",
                    subtitle = "Show your latest photos in the Mac menu bar.",
                    showChevron = false,
                    onClick = {
                        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            Manifest.permission.READ_MEDIA_IMAGES
                        } else {
                            Manifest.permission.READ_EXTERNAL_STORAGE
                        }
                        if (ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED) {
                            onSyncRecentPhotos()
                        } else {
                            mediaPermLauncher.launch(perm)
                        }
                    },
                )
            }

            // 3. Connection & Reliability Card Group
            BrimSectionHeader(title = "Connection & reliability")
            BrimCardGroup {
                SettingsActionRow(
                    icon = Icons.Outlined.BatteryChargingFull,
                    iconTint = if (setupIncomplete) semantics.warning else semantics.success,
                    iconBg = if (setupIncomplete) semantics.warningSoft else semantics.successSoft,
                    title = "Keep Brimdrop running",
                    subtitle = if (setupIncomplete) "Action needed · Permissions & battery settings" else "Permissions and battery settings",
                    trailingBadgeDotColor = if (setupIncomplete) semantics.warning else null,
                    onClick = onOpenSetup,
                )

                BrimCardDivider()

                SettingsActionRow(
                    icon = Icons.Outlined.Tune,
                    iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                    iconBg = semantics.iconWell,
                    title = "Advanced connection",
                    subtitle = "Route priority, Tailscale, and diagnostics",
                    onClick = onOpenAdvanced,
                )
            }

            // 4. About & In-App Updates Card Group (preserved cleanly)
            BrimSectionHeader(title = "About & updates")
            BrimCardGroup {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BrimIconWell(
                        icon = Icons.Outlined.SystemUpdate,
                        tint = if (availableUpdate != null) semantics.accentDisplay else MaterialTheme.colorScheme.onSurfaceVariant,
                        containerColor = if (availableUpdate != null) semantics.accentSoft else semantics.iconWell,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = availableUpdate?.let { "Update to v${it.versionName}" } ?: "App updates",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            BrimStatusPill(
                                text = "v${BuildConfig.VERSION_NAME}",
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                containerColor = semantics.iconWell,
                            )
                        }
                        val sub = when {
                            isDownloadingUpdate -> "Downloading & verifying SHA-256 · ${(updateDownloadProgress * 100).toInt()}%"
                            isCheckingUpdate -> "Checking for updates…"
                            updateStatusText != null -> updateStatusText!!
                            availableUpdate != null -> availableUpdate!!.notes.ifBlank { "Tap Update to install in-app." }
                            else -> "Check GitHub releases for new builds."
                        }
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (isDownloadingUpdate) {
                            Spacer(modifier = Modifier.height(4.dp))
                            BrimProgressBar(
                                progress = updateDownloadProgress,
                                color = semantics.accentDisplay,
                                height = 5.dp,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    if (availableUpdate != null && !isDownloadingUpdate) {
                        FilledTonalButton(
                            onClick = {
                                val target = availableUpdate ?: return@FilledTonalButton
                                if (!InAppUpdater.canInstallPackages(context)) {
                                    updateStatusText = "Allow Brimdrop to install updates once, then tap Update again."
                                    InAppUpdater.openInstallUnknownAppsSettings(context)
                                    return@FilledTonalButton
                                }
                                scope.launch {
                                    isDownloadingUpdate = true
                                    updateDownloadProgress = 0f
                                    updateStatusText = null
                                    InAppUpdater.downloadAndVerifyApk(context, target) { done, total ->
                                        if (total > 0L) {
                                            updateDownloadProgress = (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                        }
                                    }.onSuccess { apkFile ->
                                        isDownloadingUpdate = false
                                        InAppUpdater.launchApkInstaller(context, apkFile)
                                            .onFailure { err ->
                                                updateStatusText = err.message ?: "Could not open installer"
                                            }
                                    }.onFailure { err ->
                                        isDownloadingUpdate = false
                                        updateStatusText = err.message ?: "Update download failed"
                                    }
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("Update")
                        }
                    } else if (!isCheckingUpdate && !isDownloadingUpdate) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    isCheckingUpdate = true
                                    updateStatusText = null
                                    when (val res = InAppUpdater.checkForUpdate()) {
                                        is UpdateCheckResult.Available -> {
                                            availableUpdate = res.info
                                            updateStatusText = "v${res.info.versionName} is ready."
                                        }
                                        UpdateCheckResult.UpToDate -> {
                                            availableUpdate = null
                                            updateStatusText = "Up to date (v${BuildConfig.VERSION_NAME})."
                                        }
                                        is UpdateCheckResult.Failed -> {
                                            updateStatusText = res.message
                                        }
                                    }
                                    isCheckingUpdate = false
                                }
                            },
                        ) {
                            Text("Check")
                        }
                    }
                }
            }
        }
    }

    if (showForgetConfirm && selectedDevice != null) {
        AlertDialog(
            onDismissRequest = { showForgetConfirm = false },
            title = { Text("Forget ${selectedDevice.deviceName}?") },
            text = {
                Text("This disconnects your phone from this Mac. You can pair it again any time with a QR code.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showForgetConfirm = false
                        onForgetMac(selectedDevice.deviceId)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = semantics.danger),
                ) {
                    Text("Forget")
                }
            },
            dismissButton = {
                TextButton(onClick = { showForgetConfirm = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    iconTint: Color,
    iconBg: Color,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrimIconWell(icon = icon, tint = iconTint, containerColor = iconBg)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingsActionRow(
    icon: ImageVector,
    iconTint: Color,
    iconBg: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    showChevron: Boolean = true,
    trailingBadgeDotColor: Color? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrimIconWell(icon = icon, tint = iconTint, containerColor = iconBg)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (trailingBadgeDotColor != null) {
            Box(
                modifier = Modifier
                    .padding(end = 6.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(trailingBadgeDotColor),
            )
        }
        if (showChevron) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
