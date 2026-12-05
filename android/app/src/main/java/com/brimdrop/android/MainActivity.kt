package com.brimdrop.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Route
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.brimdrop.android.ui.MainViewModel
import com.brimdrop.android.ui.screens.HomeScreen
import com.brimdrop.android.ui.screens.OemSurvivalScreen
import com.brimdrop.android.ui.screens.PairingScreen
import com.brimdrop.android.ui.screens.RoutesScreen
import com.brimdrop.android.ui.screens.TransfersScreen
import com.brimdrop.android.ui.theme.LocalBrimdropColors
import com.brimdrop.android.ui.theme.BrimdropTheme

private enum class BrimdropTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
) {
    HOME("home", "Home", Icons.Default.Home),
    PAIR("pair", "Pair", Icons.Default.QrCodeScanner),
    ROUTES("routes", "Routes", Icons.Default.Route),
    TRANSFERS("transfers", "Files", Icons.Default.CloudUpload),
    SURVIVAL("survival", "Survival", Icons.Default.BatteryChargingFull),
}

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val app = application as BrimdropApplication
        MainViewModel.Factory(app.repository, app.transferManager, app.recentMediaScanner)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initialPairUri = extractPairingUri(intent)
        if (initialPairUri != null) {
            // Security invariant: prefill PairingScreen for explicit user confirmation — never auto-redeem!
            viewModel.onPairingUriChanged(initialPairUri)
        }

        setContent {
            BrimdropTheme {
                BrimdropAppShell(
                    viewModel = viewModel,
                    startOnPairing = initialPairUri != null,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        extractPairingUri(intent)?.let { uri ->
            viewModel.onPairingUriChanged(uri)
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.notifyWake()
    }

    private fun extractPairingUri(intent: Intent?): String? {
        val data = intent?.data ?: return null
        return if (data.scheme.equals("brimdrop", ignoreCase = true) &&
            data.host.equals("pair", ignoreCase = true)
        ) {
            data.toString()
        } else {
            null
        }
    }
}

@Composable
private fun BrimdropAppShell(
    viewModel: MainViewModel,
    startOnPairing: Boolean,
) {
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val coreState by viewModel.coreState.collectAsState()
    val actionState by viewModel.actionState.collectAsState()
    val semantics = LocalBrimdropColors.current

    val currentMessage = actionState.bannerMessage ?: coreState.lastError
    LaunchedEffect(currentMessage) {
        if (!currentMessage.isNullOrBlank()) {
            snackbarHostState.showSnackbar(currentMessage)
            viewModel.clearBanner()
        }
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            Column {
                HorizontalDivider(thickness = 1.dp, color = semantics.hairline)
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp,
                ) {
                    BrimdropTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = currentRoute == tab.route,
                            onClick = {
                                navController.navigate(tab.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = if (startOnPairing) BrimdropTab.PAIR.route else BrimdropTab.HOME.route,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(BrimdropTab.HOME.route) {
                HomeScreen(
                    coreState = coreState,
                    actionState = actionState,
                    onToggleDemoMode = viewModel::toggleDemoMode,
                    onToggleTrustedAutoAccept = viewModel::toggleTrustedAutoAccept,
                    onConnectSelectedDevice = viewModel::connectSelectedDevice,
                    onStopRinging = viewModel::stopRinging,
                    onShareDiagnostics = viewModel::shareZeroPiiDiagnostics,
                    onSendClipboard = viewModel::sendClipboardText,
                    onRunSelftest = viewModel::runLoopbackSelftest,
                )
            }
            composable(BrimdropTab.PAIR.route) {
                PairingScreen(
                    coreState = coreState,
                    actionState = actionState,
                    onUriChanged = viewModel::onPairingUriChanged,
                    onRedeemPairing = viewModel::redeemCurrentPairingUri,
                    onSelectDevice = viewModel::selectDevice,
                    onRevokeDevice = viewModel::revokeDevice,
                )
            }
            composable(BrimdropTab.ROUTES.route) {
                RoutesScreen(routePolicyViewModel = viewModel.routePolicyViewModel)
            }
            composable(BrimdropTab.TRANSFERS.route) {
                TransfersScreen(
                    coreState = coreState,
                    actionState = actionState,
                    onSendSingleFile = viewModel::sendSingleFile,
                    onSendPhotoBatch = viewModel::sendPhotoBatch,
                    onSyncRecentPhotos = viewModel::syncRecentPhotosNow,
                )
            }
            composable(BrimdropTab.SURVIVAL.route) {
                OemSurvivalScreen(
                    coreState = coreState,
                    onToggleNotificationMirroring = viewModel::setNotificationMirroringEnabled,
                    onShareDiagnostics = viewModel::shareZeroPiiDiagnostics,
                )
            }
        }
    }
}
