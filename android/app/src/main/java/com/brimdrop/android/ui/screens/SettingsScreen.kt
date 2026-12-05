package com.brimdrop.android.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.LaptopMac
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.brimdrop.android.BuildConfig
import com.brimdrop.android.R
import com.brimdrop.android.bridge.CoreUiState
import com.brimdrop.android.transfer.ReceivedFileExporter
import com.brimdrop.android.ui.theme.LocalBrimdropColors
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
    onOpenSetup: () -> Unit,
    onOpenAdvanced: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val semantics = LocalBrimdropColors.current
    val scope = rememberCoroutineScope()
    var showForgetConfirm by remember { mutableStateOf(false) }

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
                .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader("Mac")

            if (selectedDevice != null) {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Outlined.LaptopMac,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    headlineContent = { Text(selectedDevice.deviceName) },
                    supportingContent = {
                        Text(
                            text = if (isConnected) "Connected" else "Not connected",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }

            ListItem(
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                leadingContent = {
                    Icon(
                        imageVector = Icons.Outlined.QrCodeScanner,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                headlineContent = { Text("Pair a different Mac") },
                modifier = Modifier.clickable(onClick = onPairDifferentMac),
            )

            if (selectedDevice != null) {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                    headlineContent = {
                        Text(
                            text = "Forget this Mac",
                            color = semantics.danger,
                        )
                    },
                    modifier = Modifier.clickable { showForgetConfirm = true },
                )
            }

            HorizontalDivider(color = semantics.hairline)
            SectionHeader("Sync")

            ListItem(
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                headlineContent = { Text("Show notifications on Mac") },
                supportingContent = {
                    Text(
                        text = "Verification codes are hidden automatically.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                trailingContent = {
                    Switch(
                        checked = coreState.notificationMirroringEnabled,
                        onCheckedChange = onToggleNotificationMirroring,
                    )
                },
            )

            ListItem(
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                headlineContent = { Text("Auto-sync clipboard") },
                supportingContent = {
                    Text(
                        text = "Mac → phone is automatic. Phone → Mac syncs when Brimdrop is open, on reconnect, or via quick sync (Android limits background clipboard reads).",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                trailingContent = {
                    Switch(
                        checked = coreState.autoSyncClipboard,
                        onCheckedChange = onToggleAutoSyncClipboard,
                    )
                },
            )

            ListItem(
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                headlineContent = { Text("Accept files automatically") },
                supportingContent = {
                    Text(
                        text = "Save files from this Mac straight to $saveFolderLabel without asking each time. Turn off to approve each file.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                trailingContent = {
                    Switch(
                        checked = coreState.isTrustedAutoAccept,
                        onCheckedChange = onToggleTrustedAutoAccept,
                    )
                },
            )

            ListItem(
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                leadingContent = {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                headlineContent = { Text("Save received files to") },
                supportingContent = {
                    Text(
                        text = saveFolderLabel,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                trailingContent = {
                    Row {
                        if (hasCustomSaveFolder) {
                            TextButton(
                                onClick = {
                                    ReceivedFileExporter.clearCustomSaveFolder(context)
                                    saveFolderLabel = ReceivedFileExporter.getCustomSaveFolderLabel(context)
                                    hasCustomSaveFolder = false
                                },
                            ) {
                                Text("Reset")
                            }
                        }
                        TextButton(onClick = { saveFolderPicker.launch(null) }) {
                            Text("Choose")
                        }
                    }
                },
                modifier = Modifier.clickable { saveFolderPicker.launch(null) },
            )

            ListItem(
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                leadingContent = {
                    Icon(
                        imageVector = Icons.Outlined.PhotoLibrary,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                headlineContent = { Text("Sync recent photos") },
                supportingContent = {
                    Text(
                        text = "Show your latest photos in the Mac menu bar.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                modifier = Modifier.clickable {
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

            HorizontalDivider(color = semantics.hairline)
            SectionHeader("Connection & reliability")

            ListItem(
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                leadingContent = {
                    Icon(
                        imageVector = Icons.Outlined.BatteryChargingFull,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                headlineContent = { Text("Keep Brimdrop running") },
                supportingContent = {
                    Text(
                        text = "Permissions and battery settings",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                trailingContent = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                modifier = Modifier.clickable(onClick = onOpenSetup),
            )

            ListItem(
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                leadingContent = {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                headlineContent = { Text("Advanced") },
                supportingContent = {
                    Text(
                        text = "Connection order, Tailscale, and troubleshooting",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                trailingContent = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                modifier = Modifier.clickable(onClick = onOpenAdvanced),
            )

            HorizontalDivider(color = semantics.hairline)
            SectionHeader("About")

            ListItem(
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                leadingContent = {
                    Icon(
                        imageVector = Icons.Outlined.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                headlineContent = {
                    Text(
                        text = availableUpdate?.let { "Update to v${it.versionName}" } ?: "App updates",
                    )
                },
                supportingContent = {
                    Column {
                        val sub = when {
                            isDownloadingUpdate -> "Downloading & verifying SHA-256 · ${(updateDownloadProgress * 100).toInt()}%"
                            isCheckingUpdate -> "Checking for updates…"
                            updateStatusText != null -> updateStatusText!!
                            availableUpdate != null -> availableUpdate!!.notes.ifBlank { "Tap Update to install in-app." }
                            else -> "Version ${BuildConfig.VERSION_NAME}"
                        }
                        Text(
                            text = sub,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (isDownloadingUpdate) {
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { updateDownloadProgress },
                                modifier = Modifier.fillMaxWidth(),
                                color = semantics.accentDisplay,
                            )
                        }
                    }
                },
                trailingContent = {
                    if (availableUpdate != null && !isDownloadingUpdate) {
                        TextButton(
                            onClick = {
                                val target = availableUpdate ?: return@TextButton
                                if (!InAppUpdater.canInstallPackages(context)) {
                                    updateStatusText = "Allow Brimdrop to install updates once, then tap Update again."
                                    InAppUpdater.openInstallUnknownAppsSettings(context)
                                    return@TextButton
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
                },
            )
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
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}
