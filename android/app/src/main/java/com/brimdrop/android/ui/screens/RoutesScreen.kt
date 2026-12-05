package com.brimdrop.android.ui.screens

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.brimdrop.android.R
import com.brimdrop.android.ui.RoutePolicyViewModel
import com.brimdrop.android.ui.theme.LocalBrimdropColors
import uniffi.brimdrop_ffi.FfiRouteKind
import uniffi.brimdrop_ffi.FfiRouteStatus
import uniffi.brimdrop_ffi.RouteRecord

/**
 * Advanced › Connection screen: plain-language connection priority, per-route permissions,
 * optional Tailscale address, connection test, and support info export.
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
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = "Connection order",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
            )

            Text(
                text = "Brimdrop tries these in order and switches automatically if your network changes. Tap a connection to choose what it can sync.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )

            if (state.routes.isEmpty()) {
                Text(
                    text = "Connect a Mac to customize connection order.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                )
            } else {
                state.routes.forEachIndexed { index, route ->
                    val statusSuffix = when (route.status) {
                        FfiRouteStatus.ACTIVE -> " · Active"
                        FfiRouteStatus.SKIPPED, FfiRouteStatus.FAILED -> " · Unavailable"
                        else -> ""
                    }
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                        leadingContent = {
                            Icon(
                                imageVector = routeIcon(route.kind),
                                contentDescription = null,
                                tint = if (route.status == FfiRouteStatus.ACTIVE) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        },
                        headlineContent = {
                            Text(text = plainRouteName(route.kind) + statusSuffix)
                        },
                        supportingContent = {
                            Text(
                                text = permissionSummary(route),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        routePolicyViewModel.moveRouteUp(route.routeId)
                                    },
                                    enabled = index > 0,
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.KeyboardArrowUp,
                                        contentDescription = "Move up",
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        routePolicyViewModel.moveRouteDown(route.routeId)
                                    },
                                    enabled = index < state.routes.lastIndex,
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.KeyboardArrowDown,
                                        contentDescription = "Move down",
                                    )
                                }
                            }
                        },
                        modifier = Modifier.clickable { permissionsRouteId = route.routeId },
                    )
                    HorizontalDivider(
                        color = semantics.hairline,
                        modifier = Modifier.padding(start = 56.dp),
                    )
                }

                ListItem(
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    },
                    headlineContent = {
                        Text(
                            text = "Add Tailscale address",
                            color = MaterialTheme.colorScheme.primary,
                        )
                    },
                    modifier = Modifier.clickable(enabled = state.deviceId != null) {
                        routePolicyViewModel.clearTailscaleError()
                        showTailscaleDialog = true
                    },
                )
            }

            HorizontalDivider(color = semantics.hairline)

            Text(
                text = "Troubleshooting",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
            )

            ListItem(
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                leadingContent = {
                    Icon(
                        imageVector = Icons.Outlined.NetworkCheck,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                headlineContent = { Text(if (isSelftestRunning) "Testing connection…" else "Test connection") },
                supportingContent = {
                    Text(
                        text = "Runs a quick local check of Brimdrop's sync engine.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                modifier = Modifier.clickable(enabled = !isSelftestRunning, onClick = onRunSelftest),
            )

            ListItem(
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                leadingContent = {
                    Icon(
                        imageVector = Icons.Outlined.BugReport,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                headlineContent = { Text("Send support info") },
                supportingContent = {
                    Text(
                        text = "Shares connection diagnostics without personal messages or files.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                modifier = Modifier.clickable { onShareDiagnostics(context) },
            )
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
