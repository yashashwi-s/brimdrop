package com.brimdrop.android.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.brimdrop.android.bridge.CoreUiState
import com.brimdrop.android.ui.theme.LocalBrimdropColors
import com.brimdrop.android.ui.theme.BrimdropMotion
import com.brimdrop.android.ui.theme.brimdropCardBorder
import com.brimdrop.android.util.OemBatteryAdvisor

@Composable
fun OemSurvivalScreen(
    coreState: CoreUiState,
    onToggleNotificationMirroring: (Boolean) -> Unit,
    onShareDiagnostics: (Context) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val semantics = LocalBrimdropColors.current
    val guidance = remember { OemBatteryAdvisor.guidanceFor() }

    var postNotifGranted by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                true
            },
        )
    }
    var nlsEnabled by remember { mutableStateOf(OemBatteryAdvisor.isNotificationListenerEnabled(context)) }
    var batteryExempt by remember { mutableStateOf(OemBatteryAdvisor.isIgnoringBatteryOptimizations(context)) }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        postNotifGranted = granted
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Permissions & OEM Survival",
            style = MaterialTheme.typography.headlineSmall,
        )

        // Explicit OTP Drop Privacy Disclosure Card (Status Amber Privacy Shield)
        Card(
            colors = CardDefaults.cardColors(containerColor = semantics.amberContainer),
            border = BorderStroke(1.dp, semantics.amber.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "Privacy Guarantee: OTP & 2FA Codes Are Dropped",
                    style = MaterialTheme.typography.titleSmall,
                    color = semantics.onAmberContainer,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "For your security, Brimdrop never requests SMS or sensitive notification permissions and automatically drops 2FA / OTP verification codes on-device before forwarding notifications.",
                    style = MaterialTheme.typography.bodySmall,
                    color = semantics.onAmberContainer,
                )
            }
        }

        // Permission Checklist
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = brimdropCardBorder(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Required Permissions Checklist",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    OutlinedButton(
                        onClick = {
                            nlsEnabled = OemBatteryAdvisor.isNotificationListenerEnabled(context)
                            batteryExempt = OemBatteryAdvisor.isIgnoringBatteryOptimizations(context)
                            postNotifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                                    PackageManager.PERMISSION_GRANTED
                            } else {
                                true
                            }
                        },
                    ) {
                        Text("Refresh")
                    }
                }

                PermissionCheckRow(
                    title = "1. Persistent Sync Notifications",
                    subtitle = "Keeps Brimdrop's connectedDevice foreground service visible to Android.",
                    granted = postNotifGranted,
                    actionLabel = "Grant",
                    onAction = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                )

                PermissionCheckRow(
                    title = "2. Notification Listener Access",
                    subtitle = "Opt-in access to mirror non-OTP notifications to your paired Mac.",
                    granted = nlsEnabled,
                    actionLabel = "Open Settings",
                    onAction = {
                        context.startActivity(OemBatteryAdvisor.notificationListenerSettingsIntent())
                    },
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Mirror non-OTP notifications",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Switch(
                        checked = coreState.notificationMirroringEnabled,
                        onCheckedChange = onToggleNotificationMirroring,
                    )
                }

                PermissionCheckRow(
                    title = "3. Battery Optimization Exemption",
                    subtitle = "Prevents Android Doze from suspending QUIC keepalives overnight.",
                    granted = batteryExempt,
                    actionLabel = "Exempt",
                    onAction = {
                        runCatching {
                            context.startActivity(OemBatteryAdvisor.batteryOptimizationExemptionIntent(context))
                        }.onFailure {
                            context.startActivity(OemBatteryAdvisor.appDetailsIntent(context))
                        }
                    },
                )
            }
        }

        // OEM-Specific Survival Guide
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
                        text = guidance.oemDisplayName,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = semantics.amberContainer,
                        border = BorderStroke(1.dp, semantics.amber.copy(alpha = 0.5f)),
                    ) {
                        Text(
                            text = "Risk: ${guidance.aggressiveness.name}",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = semantics.onAmberContainer,
                        )
                    }
                }

                Text(
                    text = guidance.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                guidance.steps.forEachIndexed { idx, step ->
                    Text(
                        text = "${idx + 1}. $step",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                Button(
                    onClick = { OemBatteryAdvisor.launchBestOemSettings(context, guidance.family) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(guidance.primaryActionLabel)
                }
            }
        }

        // Zero-PII Beta Diagnostics Export for 14-day Play Closed Testing OEM Cohort
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = brimdropCardBorder(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Closed Testing OEM Diagnostics",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "Share zero-PII route, RTT, and reconnect latency telemetry (zero notification text, zero clipboard contents, zero file names).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = { onShareDiagnostics(context) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Share Zero-PII Diagnostics")
                }
            }
        }
    }
}

@Composable
private fun PermissionCheckRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    val semantics = LocalBrimdropColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = "$title — ${if (granted) "OK" else "Needed"}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (granted) semantics.emerald else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!granted) {
            OutlinedButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}
