package com.brimdrop.android.ui.screens.onboarding

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.brimdrop.android.R
import com.brimdrop.android.service.ClipboardQuickSettingsTile
import com.brimdrop.android.ui.components.BrimCardDivider
import com.brimdrop.android.ui.components.BrimCardGroup
import com.brimdrop.android.ui.components.BrimIconWell
import com.brimdrop.android.ui.components.BrimSectionHeader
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
    var qsTileAdded by remember { mutableStateOf(ClipboardQuickSettingsTile.isTileAdded(context)) }

    // Automatically re-check permission state whenever user returns from Android Settings.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                postNotifGranted = checkPostNotifications(context)
                nlsEnabled = OemBatteryAdvisor.isNotificationListenerEnabled(context)
                batteryExempt = OemBatteryAdvisor.isIgnoringBatteryOptimizations(context)
                qsTileAdded = ClipboardQuickSettingsTile.isTileAdded(context)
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
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = "Turn these on so notifications, clipboard, and file transfers keep working smoothly in the background.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            )

            BrimSectionHeader(title = "Permissions & shortcuts")
            BrimCardGroup {
                SetupPermissionItem(
                    icon = Icons.Outlined.Sync,
                    iconTint = Color(0xFF06B6D4),
                    iconBg = Color(0x1E06B6D4),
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

                BrimCardDivider()

                SetupPermissionItem(
                    icon = Icons.Outlined.Notifications,
                    iconTint = semantics.warning,
                    iconBg = semantics.warningSoft,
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

                BrimCardDivider()

                SetupPermissionItem(
                    icon = Icons.Outlined.BatteryChargingFull,
                    iconTint = semantics.success,
                    iconBg = semantics.successSoft,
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

                if (ClipboardQuickSettingsTile.supportsOneTapAdd()) {
                    BrimCardDivider()

                    SetupPermissionItem(
                        icon = Icons.Outlined.Bolt,
                        iconTint = semantics.accentDisplay,
                        iconBg = semantics.accentSoft,
                        title = "Quick clipboard tile",
                        subtitle = "Swipe down from any app to send your clipboard to Mac in 1 tap.",
                        granted = qsTileAdded,
                        actionLabel = "Add",
                        onAction = {
                            ClipboardQuickSettingsTile.requestAddTile(context) { added, msg ->
                                if (added) qsTileAdded = true
                                Toast.makeText(context.applicationContext, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                    )
                }
            }

            if (guidance.steps.isNotEmpty()) {
                BrimSectionHeader(title = "${guidance.oemDisplayName} battery guide")
                BrimCardGroup(
                    containerColor = semantics.warningSoft,
                    borderColor = semantics.warning.copy(alpha = 0.32f),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        guidance.steps.forEachIndexed { idx, step ->
                            Text(
                                text = "${idx + 1}. $step",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        FilledTonalButton(
                            onClick = { OemBatteryAdvisor.launchBestOemSettings(context, guidance.family) },
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(guidance.primaryActionLabel)
                        }
                    }
                }
            }

            if (isOnboarding) {
                Spacer(modifier = Modifier.height(20.dp))
                Button(
                    onClick = onDone,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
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
    iconTint: Color,
    iconBg: Color,
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    val semantics = LocalBrimdropColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrimIconWell(
            icon = icon,
            tint = if (granted) semantics.success else iconTint,
            containerColor = if (granted) semantics.successSoft else iconBg,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        if (granted) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = "Enabled",
                tint = semantics.success,
                modifier = Modifier.size(24.dp),
            )
        } else {
            FilledTonalButton(
                onClick = onAction,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier.height(36.dp),
            ) {
                Text(actionLabel)
            }
        }
    }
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
