package com.brimdrop.android.ui.screens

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.brimdrop.android.ui.RoutePolicyViewModel
import com.brimdrop.android.ui.theme.LocalBrimdropColors
import com.brimdrop.android.ui.theme.BrimdropMotion
import com.brimdrop.android.ui.theme.tabular
import com.brimdrop.android.ui.theme.brimdropCardBorder
import uniffi.brimdrop_ffi.FfiRouteKind
import uniffi.brimdrop_ffi.FfiRouteStatus
import uniffi.brimdrop_ffi.RouteRecord

@Composable
fun RoutesScreen(
    routePolicyViewModel: RoutePolicyViewModel,
    modifier: Modifier = Modifier,
) {
    val state by routePolicyViewModel.uiState.collectAsState()
    val haptics = LocalHapticFeedback.current
    val semantics = LocalBrimdropColors.current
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

        AnimatedVisibility(
            visible = state.hasSkippedLanRetryLast,
            enter = fadeIn(BrimdropMotion.spatialSpring()) + expandVertically(BrimdropMotion.sizeSpring),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = semantics.amberContainer),
                border = BorderStroke(1.dp, semantics.amber.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "Unreachable LAN Skipped (Retry Last Active)",
                        style = MaterialTheme.typography.titleSmall,
                        color = semantics.onAmberContainer,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "${state.skippedLanRoutes.size} LAN route(s) skipped while off home Wi-Fi; deprioritized to retry last only if all other routes fail.",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = semantics.onAmberContainer,
                    )
                }
            }
        }

        if (state.routes.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = brimdropCardBorder(),
            ) {
                Text(
                    text = "No routes configured. Pair a Mac or enable Demo Mode on Home to inspect and reorder routes.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            state.routes.forEachIndexed { index, route ->
                RouteCard(
                    index = index,
                    total = state.routes.size,
                    route = route,
                    onMoveUp = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        routePolicyViewModel.moveRouteUp(route.routeId)
                    },
                    onMoveDown = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        routePolicyViewModel.moveRouteDown(route.routeId)
                    },
                    onProbeReachable = { routePolicyViewModel.recordProbe(route.routeId, true, 4.2) },
                    onProbeUnreachable = { routePolicyViewModel.recordProbe(route.routeId, false, null) },
                    onPermissionsChanged = { n, c, f ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                            color = semantics.crimson,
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
    val semantics = LocalBrimdropColors.current
    val badgeText = when {
        route.kind == FfiRouteKind.LAN_DIRECT && route.status == FfiRouteStatus.SKIPPED -> "SKIPPED • RETRY LAST"
        else -> route.status.name
    }
    val badgeColor = when (route.status) {
        FfiRouteStatus.ACTIVE -> semantics.emerald
        FfiRouteStatus.REACHABLE -> semantics.cyan
        FfiRouteStatus.SKIPPED, FfiRouteStatus.DEGRADED -> semantics.amber
        FfiRouteStatus.FAILED -> semantics.crimson
        FfiRouteStatus.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = BrimdropMotion.sizeSpring),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = if (route.status == FfiRouteStatus.ACTIVE) {
            BorderStroke(1.dp, semantics.cobalt.copy(alpha = 0.65f))
        } else {
            brimdropCardBorder()
        },
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "#${index + 1} ${route.kind.name.replace('_', ' ')}",
                        style = MaterialTheme.typography.titleSmall.tabular(),
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = route.endpoint,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                AnimatedContent(
                    targetState = badgeText,
                    transitionSpec = { fadeIn(BrimdropMotion.spatialSpring()) togetherWith fadeOut() },
                    label = "routeBadge",
                ) { label ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = badgeColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.5f)),
                    ) {
                        Text(
                            text = label,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeColor,
                        )
                    }
                }
            }

            val rttStr = route.ewmaRttMs?.let { "%.1f ms".format(it) } ?: "—"
            val tpStr = route.ewmaThroughputMbps?.let { "%.1f MB/s".format(it) } ?: "—"
            Text(
                text = "EWMA RTT: $rttStr  •  Throughput: $tpStr  •  Failures: ${route.consecutiveFailures}",
                style = MaterialTheme.typography.bodySmall.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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

            HorizontalDivider(color = semantics.hairline)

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
