package com.wayspan.android.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import com.wayspan.android.bridge.CoreUiState
import com.wayspan.android.service.WayspanForegroundService
import com.wayspan.android.ui.MainActionState
import com.wayspan.android.util.PairingUriParser

@Composable
fun HomeScreen(
    coreState: CoreUiState,
    actionState: MainActionState,
    onToggleDemoMode: (Boolean) -> Unit,
    onSendClipboard: (String) -> Unit,
    onRunSelftest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var clipboardDraft by remember { mutableStateOf("") }
    val status = coreState.connectionStatus
    val selectedMac = coreState.pairedDevices.firstOrNull { it.deviceId == coreState.selectedDeviceId }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Wayspan Companion",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )

        // Connection Status & Active Route Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Link Status: ${status.state.name}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    AssistChip(
                        onClick = {},
                        label = {
                            Text(
                                text = status.activeRouteKind?.name?.replace('_', ' ') ?: "NO ROUTE",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                    )
                }

                Text(
                    text = "Paired Mac: ${selectedMac?.deviceName ?: "None paired yet"} (${status.pairedDeviceCount} paired)",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (status.localNodeId.isNotBlank()) {
                    Text(
                        text = "Local NodeId: ${PairingUriParser.fingerprint(status.localNodeId)}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                status.lastReconnectMs?.let { ms ->
                    Text(
                        text = "Last reconnect recovery: $ms ms (gate < 3000 ms)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
                Text(
                    text = "OTPs dropped on-device: ${coreState.droppedOtpCount}",
                    style = MaterialTheme.typography.bodySmall,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            if (coreState.isServiceRunning) {
                                WayspanForegroundService.stopService(context)
                            } else {
                                WayspanForegroundService.startService(context)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (coreState.isServiceRunning) "Stop Sync Service" else "Start Sync Service")
                    }
                }
            }
        }

        // Demo Mode Switch
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Demo Mode",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Simulate a paired MacBook Pro, route priority, LAN skip-then-retry, and SHA-256 transfers offline.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = coreState.isDemoMode,
                    onCheckedChange = onToggleDemoMode,
                )
            }
        }

        // Quick Clipboard Sync Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Quick Clipboard Sync",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                OutlinedTextField(
                    value = clipboardDraft,
                    onValueChange = { clipboardDraft = it },
                    label = { Text("Text to send to Mac clipboard") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = false,
                    maxLines = 3,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            onSendClipboard(clipboardDraft)
                            clipboardDraft = ""
                        },
                        enabled = clipboardDraft.isNotBlank(),
                    ) {
                        Text("Send to Mac")
                    }
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            if (clip.isNotBlank()) {
                                clipboardDraft = clip
                                onSendClipboard(clip)
                            }
                        },
                    ) {
                        Text("Paste & Send")
                    }
                }
                coreState.lastClipboardText?.let { last ->
                    Text(
                        text = "Last synced: $last",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Embedded iroh QUIC Loopback Self-Test Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Embedded Rust + iroh QUIC Self-Test",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Runs a real local 16 MiB QUIC transfer with SHA-256 verification, corrupted-chunk rejection, and reconnect timing.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(
                    onClick = onRunSelftest,
                    enabled = !actionState.isSelftestRunning,
                ) {
                    if (actionState.isSelftestRunning) {
                        CircularProgressIndicator(modifier = Modifier.height(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Run Local Loopback Self-Test")
                    }
                }
                coreState.lastSelftest?.let { report ->
                    HorizontalDivider()
                    Text(
                        text = if (report.passed) "SELFTEST PASS" else "SELFTEST FAIL",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (report.passed) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                    )
                    Text(
                        text = report.summary,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }

        // Recent Events
        if (coreState.recentEvents.isNotEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Recent Core Events",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    coreState.recentEvents.take(6).forEach { ev ->
                        Text(
                            text = "• [${ev.kind.name}] ${ev.title.orEmpty()} ${ev.body?.let { "— $it" }.orEmpty()}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
    }
}
