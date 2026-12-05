package com.wayspan.android.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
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
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.wayspan.android.bridge.CoreUiState
import com.wayspan.android.util.OemBatteryAdvisor

@Composable
fun OemSurvivalScreen(
    coreState: CoreUiState,
    onToggleNotificationMirroring: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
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
            fontWeight = FontWeight.Bold,
        )

        // Explicit OTP Drop Privacy Disclosure Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "Privacy Guarantee: OTP & 2FA Codes Are Dropped",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "For your security, Wayspan never requests SMS or sensitive notification permissions and automatically drops 2FA / OTP verification codes on-device before forwarding notifications.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        // Permission Checklist
        Card(modifier = Modifier.fillMaxWidth()) {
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
                        fontWeight = FontWeight.SemiBold,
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
                    subtitle = "Keeps Wayspan's connectedDevice foreground service visible to Android.",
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
                        text = guidance.oemDisplayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    AssistChip(
                        onClick = {},
                        label = { Text("Kill Risk: ${guidance.aggressiveness.name}") },
                    )
                }

                Text(text = guidance.summary, style = MaterialTheme.typography.bodySmall)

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
                color = if (granted) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface,
            )
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall)
        }
        if (!granted) {
            OutlinedButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}
