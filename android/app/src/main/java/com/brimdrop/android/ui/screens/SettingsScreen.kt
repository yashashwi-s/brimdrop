package com.brimdrop.android.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.LaptopMac
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.brimdrop.android.BuildConfig
import com.brimdrop.android.R
import com.brimdrop.android.bridge.CoreUiState
import com.brimdrop.android.ui.theme.LocalBrimdropColors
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
    var showForgetConfirm by remember { mutableStateOf(false) }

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
                        text = "Save files from this Mac straight to Downloads/Brimdrop without asking each time. Turn off to approve each file.",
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
                headlineContent = { Text("Brimdrop") },
                supportingContent = {
                    Text(
                        text = "Version ${BuildConfig.VERSION_NAME}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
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
