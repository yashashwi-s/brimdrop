package com.brimdrop.android.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.brimdrop.android.bridge.CoreUiState
import com.brimdrop.android.ui.MainActionState
import com.brimdrop.android.ui.components.QrScannerView
import com.brimdrop.android.ui.components.BrimdropMark
import com.brimdrop.android.ui.theme.LocalBrimdropColors
import com.brimdrop.android.ui.theme.BrimdropMotion
import com.brimdrop.android.ui.theme.tabular
import com.brimdrop.android.ui.theme.brimdropCardBorder
import com.brimdrop.android.util.PairingUriParser
import com.brimdrop.android.util.PairingUriValidationResult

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
    val haptics = LocalHapticFeedback.current
    val semantics = LocalBrimdropColors.current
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
        )

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(animationSpec = BrimdropMotion.sizeSpring),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = brimdropCardBorder(),
        ) {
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

                AnimatedVisibility(
                    visible = showCameraScanner && hasCameraPermission,
                    enter = fadeIn(BrimdropMotion.spatialSpring()) + expandVertically(BrimdropMotion.sizeSpring),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    QrScannerView(
                        onQrDetected = { scannedUri ->
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            showCameraScanner = false
                            onUriChanged(scannedUri)
                        },
                    )
                }

                OutlinedTextField(
                    value = actionState.pairingUriDraft,
                    onValueChange = onUriChanged,
                    label = { Text("brimdrop://pair?v=1&node=...&token=...&exp=...") },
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
                            colors = CardDefaults.cardColors(containerColor = semantics.emeraldContainer),
                            border = BorderStroke(1.dp, semantics.emerald.copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "Verify Host Identity Before Pairing",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = semantics.onEmeraldContainer,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = "Host: ${p.deviceName}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = semantics.onEmeraldContainer,
                                )
                                Text(
                                    text = "NodeId: ${p.nodeFingerprint()}",
                                    style = MaterialTheme.typography.bodySmall.tabular(),
                                    fontFamily = FontFamily.Monospace,
                                    color = semantics.onEmeraldContainer,
                                )
                                Text(
                                    text = "LAN hints: ${if (p.lanAddrs.isEmpty()) "None" else p.lanAddrs.joinToString()}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = semantics.onEmeraldContainer,
                                )
                                p.tailscaleUrl?.let { ts ->
                                    Text(
                                        text = "Tailscale HTTPS: $ts",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = semantics.onEmeraldContainer,
                                    )
                                }
                            }
                        }
                    }
                    is PairingUriValidationResult.Invalid -> {
                        Text(
                            text = validation.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = semantics.crimson,
                        )
                    }
                    null -> Unit
                }

                Button(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onRedeemPairing(customMacLabel)
                    },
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
            style = MaterialTheme.typography.titleMedium.tabular(),
        )

        if (coreState.pairedDevices.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = brimdropCardBorder(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BrimdropMark(size = 48.dp)
                    Text(
                        text = "No Paired Macs Yet",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "Open Brimdrop in your Mac menu bar, click Pair Phone, and scan the 5-minute single-use QR code above — or enable Demo Mode on Home.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            coreState.pairedDevices.forEach { device ->
                val isSelected = device.deviceId == coreState.selectedDeviceId
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                    ),
                    border = if (isSelected) {
                        BorderStroke(1.dp, semantics.cobalt.copy(alpha = 0.6f))
                    } else {
                        brimdropCardBorder()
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
                            )
                            Text(
                                text = "Node: ${PairingUriParser.fingerprint(device.nodeId)}",
                                style = MaterialTheme.typography.bodySmall.tabular(),
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row {
                            if (!isSelected) {
                                TextButton(onClick = { onSelectDevice(device.deviceId) }) {
                                    Text("Select")
                                }
                            }
                            TextButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onRevokeDevice(device.deviceId)
                                },
                            ) {
                                Text("Revoke", color = semantics.crimson)
                            }
                        }
                    }
                }
            }
        }
    }
}
