package com.brimdrop.android.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.brimdrop.android.R
import com.brimdrop.android.ui.RoutePolicyViewModel
import com.brimdrop.android.ui.components.BrimCardDivider
import com.brimdrop.android.ui.components.BrimCardGroup
import com.brimdrop.android.ui.components.BrimIconWell
import com.brimdrop.android.ui.components.BrimSectionHeader
import com.brimdrop.android.ui.components.BrimStatusPill
import com.brimdrop.android.ui.theme.LocalBrimdropColors
import com.brimdrop.android.ui.theme.tabular
import java.util.Locale
import uniffi.brimdrop_ffi.FfiRouteKind
import uniffi.brimdrop_ffi.FfiRouteStatus
import uniffi.brimdrop_ffi.RouteRecord

/**
 * Advanced › Connection screen: grouped route priority card with numbered rank pills, live RTT
 * readouts, per-route permissions bottom sheet, Tailscale HTTPS entry, and diagnostics card.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoutesScreen(
    routePolicyViewModel: RoutePolicyViewModel,
    isSelftestRunning: Boolean,
    onRunSelftest: () -> Unit,
    onShareDiagnostics: (Context) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state by routePolicyViewModel.uiState.collectAsState()
    val haptics = LocalHapticFeedback.current
    val semantics = LocalBrimdropColors.current

    var showTailscaleDialog by remember { mutableStateOf(false) }
    var tailscaleUrlDraft by remember { mutableStateOf("https://") }
    var permissionsRouteId by remember { mutableStateOf<String?>(null) }

    val activePermissionsRoute = state.routes.firstOrNull { it.routeId == permissionsRouteId }

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.advanced_connection_title)) },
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
                .verticalScroll(rememberScrollState())
                .padding(bottom = 28.dp),
        ) {
            BrimSectionHeader(title = "Connection priority")

            Text(
                text = "Brimdrop tries routes top-to-bottom and switches automatically on network changes. Tap a route to edit permissions.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
            )

            BrimCardGroup {
                if (state.routes.isEmpty()) {
                    Text(
                        text = "Connect a Mac to customize connection order.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                } else {
                    state.routes.forEachIndexed { index, route ->
                        val isActive = route.status == FfiRouteStatus.ACTIVE
                        val isUnavailable = route.status == FfiRouteStatus.SKIPPED || route.status == FfiRouteStatus.FAILED
                        val wellTint = when {
                            isActive -> semantics.success
                            isUnavailable -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                            else -> Color(0xFF06B6D4)
                        }
                        val wellBg = when {
                            isActive -> semantics.successSoft
                            isUnavailable -> semantics.iconWell
                            else -> Color(0x1E06B6D4)
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { permissionsRouteId = route.routeId }
                                .padding(start = 12.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Numbered rank badge
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(semantics.iconWell),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "${index + 1}",
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            BrimIconWell(
                                icon = routeIcon(route.kind),
                                tint = wellTint,
                                containerColor = wellBg,
                                size = 36.dp,
                                iconSize = 18.dp,
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = plainRouteName(route.kind),
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (isActive) {
                                        BrimStatusPill(
                                            text = "Active",
                                            contentColor = semantics.success,
                                            containerColor = semantics.successSoft,
                                        )
                                    } else if (isUnavailable) {
                                        BrimStatusPill(
                                            text = "Offline",
                                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            containerColor = semantics.iconWell,
                                        )
                                    }
                                    route.ewmaRttMs?.takeIf { it > 0.0 && !isUnavailable }?.let { rtt ->
                                        val rttText = if (rtt < 10.0) {
                                            String.format(Locale.US, "%.1f ms", rtt)
                                        } else {
                                            "${rtt.toInt()} ms"
                                        }
                                        BrimStatusPill(
                                            text = rttText,
                                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            containerColor = semantics.iconWell,
                                        )
                                    }
                                }
                                Text(
                                    text = permissionSummary(route),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        routePolicyViewModel.moveRouteUp(route.routeId)
                                    },
                                    enabled = index > 0,
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.KeyboardArrowUp,
                                        contentDescription = "Move up",
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        routePolicyViewModel.moveRouteDown(route.routeId)
                                    },
                                    enabled = index < state.routes.lastIndex,
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.KeyboardArrowDown,
                                        contentDescription = "Move down",
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }

                        BrimCardDivider(startIndent = 74.dp)
                    }

                    // Add Tailscale footer row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = state.deviceId != null) {
                                routePolicyViewModel.clearTailscaleError()
                                showTailscaleDialog = true
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BrimIconWell(
                            icon = Icons.Outlined.Add,
                            tint = MaterialTheme.colorScheme.primary,
                            containerColor = semantics.accentSoft,
                            size = 34.dp,
                            iconSize = 18.dp,
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "Add Tailscale HTTPS address",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            BrimSectionHeader(title = "Troubleshooting")
            BrimCardGroup {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !isSelftestRunning, onClick = onRunSelftest)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BrimIconWell(
                        icon = Icons.Outlined.NetworkCheck,
                        tint = Color(0xFF06B6D4),
                        containerColor = Color(0x1E06B6D4),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isSelftestRunning) "Testing connection…" else "Test connection",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = "Runs a quick local QUIC + SHA-256 verification check.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                BrimCardDivider()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onShareDiagnostics(context) }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BrimIconWell(
                        icon = Icons.Outlined.BugReport,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        containerColor = semantics.iconWell,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Send support info",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = "Shares zero-PII connection diagnostics without messages or files.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    if (activePermissionsRoute != null) {
        ModalBottomSheet(onDismissRequest = { permissionsRouteId = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 8.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Allowed on ${plainRouteName(activePermissionsRoute.kind)}",
                    style = MaterialTheme.typography.titleMedium,
                )

                PermissionSwitchRow(
                    label = "Notifications",
                    checked = activePermissionsRoute.permissions.notifications,
                    onCheckedChange = {
                        routePolicyViewModel.setPermissions(
                            activePermissionsRoute.routeId,
                            it,
                            activePermissionsRoute.permissions.clipboard,
                            activePermissionsRoute.permissions.files,
                        )
                    },
                )

                PermissionSwitchRow(
                    label = "Clipboard",
                    checked = activePermissionsRoute.permissions.clipboard,
                    onCheckedChange = {
                        routePolicyViewModel.setPermissions(
                            activePermissionsRoute.routeId,
                            activePermissionsRoute.permissions.notifications,
                            it,
                            activePermissionsRoute.permissions.files,
                        )
                    },
                )

                PermissionSwitchRow(
                    label = "Files and photos",
                    checked = activePermissionsRoute.permissions.files,
                    onCheckedChange = {
                        routePolicyViewModel.setPermissions(
                            activePermissionsRoute.routeId,
                            activePermissionsRoute.permissions.notifications,
                            activePermissionsRoute.permissions.clipboard,
                            it,
                        )
                    },
                )
            }
        }
    }

    if (showTailscaleDialog) {
        AlertDialog(
            onDismissRequest = { showTailscaleDialog = false },
            title = { Text("Add Tailscale address") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Enter your Mac's Tailscale HTTPS address.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                    Text("Add")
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
private fun PermissionSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun plainRouteName(kind: FfiRouteKind): String = when (kind) {
    FfiRouteKind.LAN_DIRECT -> "Same Wi-Fi"
    FfiRouteKind.TAILSCALE_HTTPS -> "Tailscale"
    FfiRouteKind.IROH_DIRECT -> "Internet"
    FfiRouteKind.IROH_RELAY -> "Relay"
}

private fun routeIcon(kind: FfiRouteKind): ImageVector = when (kind) {
    FfiRouteKind.LAN_DIRECT -> Icons.Outlined.Wifi
    FfiRouteKind.TAILSCALE_HTTPS -> Icons.Outlined.Shield
    FfiRouteKind.IROH_DIRECT -> Icons.Outlined.Public
    FfiRouteKind.IROH_RELAY -> Icons.Outlined.Cloud
}

private fun permissionSummary(route: RouteRecord): String {
    val enabled = buildList {
        if (route.permissions.notifications) add("Notifications")
        if (route.permissions.clipboard) add("Clipboard")
        if (route.permissions.files) add("Files")
    }
    return when {
        enabled.size == 3 -> "Notifications, clipboard, and files"
        enabled.isEmpty() -> "Nothing allowed on this connection"
        else -> enabled.joinToString(", ")
    }
}
