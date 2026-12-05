package com.brimdrop.android.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import com.brimdrop.android.bridge.CoreUiState
import com.brimdrop.android.service.BrimdropForegroundService
import com.brimdrop.android.ui.MainActionState
import com.brimdrop.android.ui.components.BrimdropMark
import com.brimdrop.android.ui.theme.LocalBrimdropColors
import com.brimdrop.android.ui.theme.BrimdropMotion
import com.brimdrop.android.ui.theme.tabular
import com.brimdrop.android.ui.theme.brimdropCardBorder
import com.brimdrop.android.util.PairingUriParser
import uniffi.brimdrop_ffi.FfiConnectionState

@Composable
fun HomeScreen(
    coreState: CoreUiState,
    actionState: MainActionState,
    onToggleDemoMode: (Boolean) -> Unit,
    onToggleTrustedAutoAccept: (Boolean) -> Unit,
    onConnectSelectedDevice: () -> Unit,
    onStopRinging: (Context) -> Unit,
    onShareDiagnostics: (Context) -> Unit,
    onSendClipboard: (String) -> Unit,
    onRunSelftest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val semantics = LocalBrimdropColors.current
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
        // Brand Header Row with bespoke BrimdropMark + Amber Demo pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BrimdropMark(size = 34.dp)
                Column {
                    Text(
                        text = "Brimdrop",
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        text = "Direct QUIC Companion",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            AnimatedVisibility(
                visible = coreState.isDemoMode,
                enter = fadeIn(BrimdropMotion.spatialSpring()) + expandVertically(BrimdropMotion.sizeSpring),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = semantics.amberContainer,
                    border = BorderStroke(1.dp, semantics.amber.copy(alpha = 0.5f)),
                ) {
                    Text(
                        text = "DEMO MODE",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = semantics.onAmberContainer,
                    )
                }
            }
        }

        // Live Stop Ringing Crimson Alert Banner
        AnimatedVisibility(
            visible = coreState.isRinging,
            enter = fadeIn(BrimdropMotion.spatialSpring()) + expandVertically(BrimdropMotion.sizeSpring),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = semantics.crimsonContainer),
                border = BorderStroke(1.dp, semantics.crimson),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Find My Phone Ringing",
                            style = MaterialTheme.typography.titleSmall,
                            color = semantics.onCrimsonContainer,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Triggered by your paired Mac over brimdrop/sync/1.",
                            style = MaterialTheme.typography.bodySmall,
                            color = semantics.onCrimsonContainer,
                        )
                    }
                    Button(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onStopRinging(context)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = semantics.crimson),
                    ) {
                        Text("Stop Ringing")
                    }
                }
            }
        }

        // Connection Status & Active Route Card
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
                    AnimatedContent(
                        targetState = status.state,
                        transitionSpec = { fadeIn(BrimdropMotion.spatialSpring()) togetherWith fadeOut() },
                        label = "linkState",
                    ) { linkState ->
                        val stateColor = when (linkState) {
                            FfiConnectionState.CONNECTED -> semantics.emerald
                            FfiConnectionState.CONNECTING, FfiConnectionState.RECONNECTING -> semantics.amber
                            FfiConnectionState.IDLE -> semantics.cyan
                            FfiConnectionState.STOPPED -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Text(
                            text = "Link: ${linkState.name}",
                            style = MaterialTheme.typography.titleMedium,
                            color = stateColor,
                        )
                    }

                    AnimatedContent(
                        targetState = status.activeRouteKind?.name?.replace('_', ' ') ?: "NO ROUTE",
                        transitionSpec = { fadeIn(BrimdropMotion.spatialSpring()) togetherWith fadeOut() },
                        label = "activeRoute",
                    ) { routeLabel ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, semantics.cyan.copy(alpha = 0.4f)),
                        ) {
                            Text(
                                text = routeLabel,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = semantics.cyan,
                            )
                        }
                    }
                }

                Text(
                    text = "Paired Mac: ${selectedMac?.deviceName ?: "None paired yet"} (${status.pairedDeviceCount} paired)",
                    style = MaterialTheme.typography.bodyMedium.tabular(),
                )

                if (status.localNodeId.isNotBlank()) {
                    Text(
                        text = "NodeId: ${PairingUriParser.fingerprint(status.localNodeId)}",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // Compact Live Telemetry Metrics Row (tabular figures)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    status.lastReconnectMs?.let { ms ->
                        Text(
                            text = "Reconnect: $ms ms",
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = semantics.emerald,
                        )
                    }
                    coreState.latestTelemetry?.let { t ->
                        Text(
                            text = "Battery: ${t.batteryPercent}%${if (t.isCharging) " ⚡" else ""} • ${t.networkType}",
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Text(
                    text = "OTPs dropped on-device: ${coreState.droppedOtpCount}",
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = semantics.amber,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (coreState.isServiceRunning) {
                                BrimdropForegroundService.stopService(context)
                            } else {
                                BrimdropForegroundService.startService(context)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (coreState.isServiceRunning) "Stop Sync" else "Start Sync")
                    }
                    OutlinedButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onConnectSelectedDevice()
                        },
                        enabled = coreState.selectedDeviceId != null,
                    ) {
                        Text("Reconnect")
                    }
                }

                HorizontalDivider(color = semantics.hairline)

                // Trusted Auto-Accept Toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Trusted Auto-Accept",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = "Save incoming SHA-256 verified files from this paired Mac automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = coreState.isTrustedAutoAccept,
                        enabled = coreState.selectedDeviceId != null,
                        onCheckedChange = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleTrustedAutoAccept(it)
                        },
                    )
                }
            }
        }

        // Demo Mode Switch Card (Precision Amber accent)
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = if (coreState.isDemoMode) {
                    semantics.amberContainer.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.surface
                },
            ),
            border = if (coreState.isDemoMode) {
                BorderStroke(1.dp, semantics.amber.copy(alpha = 0.5f))
            } else {
                brimdropCardBorder()
            },
        ) {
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
                    )
                    Text(
                        text = "Simulate a paired MacBook Pro, route priority, LAN skip-then-retry, and SHA-256 transfers offline.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = coreState.isDemoMode,
                    onCheckedChange = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleDemoMode(it)
                    },
                )
            }
        }

        // Quick Clipboard Sync Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = brimdropCardBorder(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Quick Clipboard Sync",
                    style = MaterialTheme.typography.titleMedium,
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

        // Embedded Rust + iroh QUIC Self-Test & Zero-PII Beta Diagnostics Card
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
                Text(
                    text = "QUIC Loopback Self-Test & Diagnostics",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "Runs a real local 16 MiB QUIC transfer with SHA-256 verification and corrupt-chunk rejection, or exports zero-PII beta telemetry.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onRunSelftest,
                        enabled = !actionState.isSelftestRunning,
                        modifier = Modifier.weight(1f),
                    ) {
                        if (actionState.isSelftestRunning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Text("Run Self-Test")
                        }
                    }
                    OutlinedButton(
                        onClick = { onShareDiagnostics(context) },
                    ) {
                        Text("Share Zero-PII Diagnostics")
                    }
                }
                coreState.lastSelftest?.let { report ->
                    HorizontalDivider(color = semantics.hairline)
                    Text(
                        text = if (report.passed) "SELFTEST PASS" else "SELFTEST FAIL",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (report.passed) semantics.emerald else semantics.crimson,
                    )
                    Text(
                        text = report.summary,
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }

        // Recent Events
        if (coreState.recentEvents.isNotEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = brimdropCardBorder(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Recent Core Events",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    coreState.recentEvents.take(6).forEach { ev ->
                        Text(
                            text = "• [${ev.kind.name}] ${ev.title.orEmpty()} ${ev.body?.let { "— $it" }.orEmpty()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
    }
}
