package com.wayspan.android.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wayspan.android.ui.RoutePolicyViewModel
import uniffi.wayspan_ffi.FfiRouteKind
import uniffi.wayspan_ffi.FfiRouteStatus
import uniffi.wayspan_ffi.RouteRecord

@Composable
fun RoutesScreen(
    routePolicyViewModel: RoutePolicyViewModel,
    modifier: Modifier = Modifier,
) {
    val state by routePolicyViewModel.uiState.collectAsState()
    var showTailscaleDialog by remember { mutableStateOf(false) }
    var tailscaleUrlDraft by remember { mutableStateOf("https://") }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Route Priority & Scopes",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            OutlinedButton(
                onClick = {
                    routePolicyViewModel.clearTailscaleError()
                    showTailscaleDialog = true
                },
                enabled = state.deviceId != null,
            ) {
                Text("+ Tailscale")
            }
        }

        if (state.hasSkippedLanRetryLast) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "Unreachable LAN Skipped (Retry Last Active)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "${state.skippedLanRoutes.size} LAN route(s) skipped while off home Wi-Fi; deprioritized to retry last only if all other routes fail.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        if (state.routes.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "No routes configured. Pair a Mac or enable Demo Mode on Home to inspect and reorder routes.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            state.routes.forEachIndexed { index, route ->
                RouteCard(
                    index = index,
                    total = state.routes.size,
                    route = route,
                    onMoveUp = { routePolicyViewModel.moveRouteUp(route.routeId) },
                    onMoveDown = { routePolicyViewModel.moveRouteDown(route.routeId) },
                    onProbeReachable = { routePolicyViewModel.recordProbe(route.routeId, true, 4.2) },
                    onProbeUnreachable = { routePolicyViewModel.recordProbe(route.routeId, false, null) },
                    onPermissionsChanged = { n, c, f ->
                        routePolicyViewModel.setPermissions(route.routeId, n, c, f)
                    },
                )
            }
        }
    }

    if (showTailscaleDialog) {
        AlertDialog(
            onDismissRequest = { showTailscaleDialog = false },
            title = { Text("Add Optional Tailscale HTTPS Route") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Enter your Mac's Tailscale Serve HTTPS URL (https:// only; cleartext http:// is rejected).",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = tailscaleUrlDraft,
                        onValueChange = { tailscaleUrlDraft = it },
                        label = { Text("https://mac.tailnet.ts.net") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    state.tailscaleValidationError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        routePolicyViewModel.addTailscaleRoute(tailscaleUrlDraft) {
                            showTailscaleDialog = false
                            tailscaleUrlDraft = "https://"
                        }
                    },
                ) {
                    Text("Add Route")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTailscaleDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun RouteCard(
    index: Int,
    total: Int,
    route: RouteRecord,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onProbeReachable: () -> Unit,
    onProbeUnreachable: () -> Unit,
    onPermissionsChanged: (Boolean, Boolean, Boolean) -> Unit,
) {
    val badgeText = when {
        route.kind == FfiRouteKind.LAN_DIRECT && route.status == FfiRouteStatus.SKIPPED -> "SKIPPED • RETRY LAST"
        else -> route.status.name
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "#${index + 1} ${route.kind.name.replace('_', ' ')}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = route.endpoint,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                AssistChip(onClick = {}, label = { Text(badgeText, style = MaterialTheme.typography.labelSmall) })
            }

            val rttStr = route.ewmaRttMs?.let { "%.1f ms".format(it) } ?: "—"
            val tpStr = route.ewmaThroughputMbps?.let { "%.1f MB/s".format(it) } ?: "—"
            Text(
                text = "EWMA RTT: $rttStr  •  Throughput: $tpStr  •  Failures: ${route.consecutiveFailures}",
                style = MaterialTheme.typography.bodySmall,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onMoveUp, enabled = index > 0) {
                    Text("Move Up")
                }
                OutlinedButton(onClick = onMoveDown, enabled = index < total - 1) {
                    Text("Move Down")
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onProbeReachable) {
                    Text("Probe OK")
                }
                TextButton(onClick = onProbeUnreachable) {
                    Text(if (route.kind == FfiRouteKind.LAN_DIRECT) "Simulate LAN Unreachable" else "Probe Fail")
                }
            }

            HorizontalDivider()

            PermissionToggleRow(
                label = "Notifications",
                checked = route.permissions.notifications,
                onCheckedChange = { onPermissionsChanged(it, route.permissions.clipboard, route.permissions.files) },
            )
            PermissionToggleRow(
                label = "Clipboard",
                checked = route.permissions.clipboard,
                onCheckedChange = { onPermissionsChanged(route.permissions.notifications, it, route.permissions.files) },
            )
            PermissionToggleRow(
                label = "Files & Photos",
                checked = route.permissions.files,
                onCheckedChange = { onPermissionsChanged(route.permissions.notifications, route.permissions.clipboard, it) },
            )
        }
    }
}

@Composable
private fun PermissionToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
