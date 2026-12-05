package com.wayspan.android.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.wayspan.android.bridge.CoreUiState
import com.wayspan.android.ui.MainActionState
import com.wayspan.android.ui.components.QrScannerView
import com.wayspan.android.util.PairingUriParser
import com.wayspan.android.util.PairingUriValidationResult

@Composable
fun PairingScreen(
    coreState: CoreUiState,
    actionState: MainActionState,
    onUriChanged: (String) -> Unit,
    onRedeemPairing: (String) -> Unit,
    onSelectDevice: (String) -> Unit,
    onRevokeDevice: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var showCameraScanner by remember { mutableStateOf(false) }
    var customMacLabel by remember { mutableStateOf("") }
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
        if (granted) showCameraScanner = true
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Pair a Mac",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Scan or Paste Pairing QR",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    OutlinedButton(
                        onClick = {
                            if (showCameraScanner) {
                                showCameraScanner = false
                            } else if (hasCameraPermission) {
                                showCameraScanner = true
                            } else {
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            }
                        },
                    ) {
                        Text(if (showCameraScanner) "Close Camera" else "Scan QR")
                    }
                }

                if (showCameraScanner && hasCameraPermission) {
                    QrScannerView(
                        onQrDetected = { scannedUri ->
                            showCameraScanner = false
                            onUriChanged(scannedUri)
                        },
                    )
                }

                OutlinedTextField(
                    value = actionState.pairingUriDraft,
                    onValueChange = onUriChanged,
                    label = { Text("wayspan://pair?v=1&node=...&token=...&exp=...") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 4,
                )

                OutlinedTextField(
                    value = customMacLabel,
                    onValueChange = { customMacLabel = it },
                    label = { Text("Optional Mac label override") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )

                when (val validation = actionState.pairingValidation) {
                    is PairingUriValidationResult.Valid -> {
                        val p = validation.payload
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "Verify Host Identity Before Pairing",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text("Host: ${p.deviceName}", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    text = "NodeId: ${p.nodeFingerprint()}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                )
                                Text(
                                    text = "LAN hints: ${if (p.lanAddrs.isEmpty()) "None" else p.lanAddrs.joinToString()}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                p.tailscaleUrl?.let { ts ->
                                    Text("Tailscale HTTPS: $ts", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    is PairingUriValidationResult.Invalid -> {
                        Text(
                            text = validation.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    null -> Unit
                }

                Button(
                    onClick = { onRedeemPairing(customMacLabel) },
                    enabled = actionState.pairingValidation is PairingUriValidationResult.Valid && !actionState.isPairingBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (actionState.isPairingBusy) "Pairing…" else "Confirm & Redeem One-Time Token")
                }
            }
        }

        // Paired Macs List
        Text(
            text = "Paired Macs (${coreState.pairedDevices.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )

        if (coreState.pairedDevices.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "No paired Macs yet. Scan a QR code from the macOS menu bar or enable Demo Mode on Home.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            coreState.pairedDevices.forEach { device ->
                val isSelected = device.deviceId == coreState.selectedDeviceId
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = if (isSelected) {
                        CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                    } else {
                        CardDefaults.cardColors()
                    },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = device.deviceName + if (isSelected) " (Active)" else "",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Node: ${PairingUriParser.fingerprint(device.nodeId)}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        Row {
                            if (!isSelected) {
                                TextButton(onClick = { onSelectDevice(device.deviceId) }) {
                                    Text("Select")
                                }
                            }
                            TextButton(onClick = { onRevokeDevice(device.deviceId) }) {
                                Text("Revoke", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
}
