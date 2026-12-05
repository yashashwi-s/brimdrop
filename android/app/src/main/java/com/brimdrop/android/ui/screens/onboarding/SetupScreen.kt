package com.brimdrop.android.ui.screens.onboarding

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.brimdrop.android.R
import com.brimdrop.android.ui.theme.LocalBrimdropColors
import com.brimdrop.android.util.OemBatteryAdvisor

/**
 * Permission & background setup screen used both after pairing (onboarding)
 * and from Settings › Keep Brimdrop running. Automatically re-checks permissions on ON_RESUME.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(
    isOnboarding: Boolean,
    onDone: () -> Unit,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val semantics = LocalBrimdropColors.current
    val guidance = remember { OemBatteryAdvisor.guidanceFor() }

    var postNotifGranted by remember { mutableStateOf(checkPostNotifications(context)) }
    var nlsEnabled by remember { mutableStateOf(OemBatteryAdvisor.isNotificationListenerEnabled(context)) }
    var batteryExempt by remember { mutableStateOf(OemBatteryAdvisor.isIgnoringBatteryOptimizations(context)) }

    // Automatically re-check permission state whenever user returns from Android Settings.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                postNotifGranted = checkPostNotifications(context)
                nlsEnabled = OemBatteryAdvisor.isNotificationListenerEnabled(context)
                batteryExempt = OemBatteryAdvisor.isIgnoringBatteryOptimizations(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        postNotifGranted = granted
    }

    val allReady = postNotifGranted && nlsEnabled && batteryExempt

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.setup_title)) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                            )
                        }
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
                text = "Turn these on so notifications and file transfers keep working when your screen is off.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )

            SetupPermissionItem(
                icon = Icons.Outlined.Sync,
                title = "Background connection",
                subtitle = "Lets Brimdrop stay connected to your Mac.",
                granted = postNotifGranted,
                actionLabel = "Allow",
                onAction = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                },
            )

            HorizontalDivider(color = semantics.hairline, modifier = Modifier.padding(start = 56.dp))

            SetupPermissionItem(
                icon = Icons.Outlined.Notifications,
                title = "Show notifications on Mac",
                subtitle = "Verification codes are automatically hidden and never leave your phone.",
                granted = nlsEnabled,
                actionLabel = "Open",
                onAction = {
                    runCatching {
                        context.startActivity(OemBatteryAdvisor.notificationListenerSettingsIntent())
                    }.onFailure {
                        runCatching { context.startActivity(OemBatteryAdvisor.appDetailsIntent(context)) }
                    }
                },
            )

            HorizontalDivider(color = semantics.hairline, modifier = Modifier.padding(start = 56.dp))

            SetupPermissionItem(
                icon = Icons.Outlined.BatteryChargingFull,
                title = "Unrestricted battery",
                subtitle = "Prevents Android from pausing Brimdrop overnight.",
                granted = batteryExempt,
                actionLabel = "Allow",
                onAction = {
                    runCatching {
                        context.startActivity(OemBatteryAdvisor.batteryOptimizationExemptionIntent(context))
                    }.onFailure {
                        context.startActivity(OemBatteryAdvisor.appDetailsIntent(context))
                    }
                },
            )

            if (guidance.steps.isNotEmpty()) {
                HorizontalDivider(color = semantics.hairline, modifier = Modifier.padding(top = 8.dp))

                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = guidance.oemDisplayName,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    guidance.steps.forEachIndexed { idx, step ->
                        Text(
                            text = "${idx + 1}. $step",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    FilledTonalButton(
                        onClick = { OemBatteryAdvisor.launchBestOemSettings(context, guidance.family) },
                    ) {
                        Text(guidance.primaryActionLabel)
                    }
                }
            }

            if (isOnboarding) {
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onDone,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp)
                        .height(52.dp),
                ) {
                    Text(if (allReady) "Done" else "Continue")
                }
            }
        }
    }
}

@Composable
private fun SetupPermissionItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    ListItem(
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        leadingContent = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        headlineContent = {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
        },
        supportingContent = {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            if (granted) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = "Allowed",
                    tint = MaterialTheme.colorScheme.primary,
                )
            } else {
                FilledTonalButton(onClick = onAction) {
                    Text(actionLabel)
                }
            }
        },
    )
}

fun checkPostNotifications(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    } else {
        true
    }

fun isSetupIncomplete(context: Context): Boolean =
    !checkPostNotifications(context) ||
        !OemBatteryAdvisor.isNotificationListenerEnabled(context) ||
        !OemBatteryAdvisor.isIgnoringBatteryOptimizations(context)
