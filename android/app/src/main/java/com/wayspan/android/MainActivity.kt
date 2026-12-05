package com.wayspan.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Route
import androidx.compose.material3.Icon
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
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.wayspan.android.ui.MainViewModel
import com.wayspan.android.ui.screens.HomeScreen
import com.wayspan.android.ui.screens.OemSurvivalScreen
import com.wayspan.android.ui.screens.PairingScreen
import com.wayspan.android.ui.screens.RoutesScreen
import com.wayspan.android.ui.screens.TransfersScreen
import com.wayspan.android.ui.theme.WayspanTheme

private enum class WayspanTab(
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
        val app = application as WayspanApplication
        MainViewModel.Factory(app.repository, app.transferManager)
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
            WayspanTheme {
                WayspanAppShell(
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
        return if (data.scheme.equals("wayspan", ignoreCase = true) &&
            data.host.equals("pair", ignoreCase = true)
        ) {
            data.toString()
        } else {
            null
        }
    }
}

@Composable
private fun WayspanAppShell(
    viewModel: MainViewModel,
    startOnPairing: Boolean,
) {
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val coreState by viewModel.coreState.collectAsState()
    val actionState by viewModel.actionState.collectAsState()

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
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                WayspanTab.entries.forEach { tab ->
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
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = if (startOnPairing) WayspanTab.PAIR.route else WayspanTab.HOME.route,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(WayspanTab.HOME.route) {
                HomeScreen(
                    coreState = coreState,
                    actionState = actionState,
                    onToggleDemoMode = viewModel::toggleDemoMode,
                    onSendClipboard = viewModel::sendClipboardText,
                    onRunSelftest = viewModel::runLoopbackSelftest,
                )
            }
            composable(WayspanTab.PAIR.route) {
                PairingScreen(
                    coreState = coreState,
                    actionState = actionState,
                    onUriChanged = viewModel::onPairingUriChanged,
                    onRedeemPairing = viewModel::redeemCurrentPairingUri,
                    onSelectDevice = viewModel::selectDevice,
                    onRevokeDevice = viewModel::revokeDevice,
                )
            }
            composable(WayspanTab.ROUTES.route) {
                RoutesScreen(routePolicyViewModel = viewModel.routePolicyViewModel)
            }
            composable(WayspanTab.TRANSFERS.route) {
                TransfersScreen(
                    coreState = coreState,
                    actionState = actionState,
                    onSendSingleFile = viewModel::sendSingleFile,
                    onSendPhotoBatch = viewModel::sendPhotoBatch,
                )
            }
            composable(WayspanTab.SURVIVAL.route) {
                OemSurvivalScreen(
                    coreState = coreState,
                    onToggleNotificationMirroring = viewModel::setNotificationMirroringEnabled,
                )
            }
        }
    }
}
