package com.brimdrop.android

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.brimdrop.android.service.BrimdropForegroundService
import com.brimdrop.android.ui.MainViewModel
import com.brimdrop.android.ui.screens.HomeScreen
import com.brimdrop.android.ui.screens.RoutesScreen
import com.brimdrop.android.ui.screens.SettingsScreen
import com.brimdrop.android.ui.screens.onboarding.ConfirmPairScreen
import com.brimdrop.android.ui.screens.onboarding.ScanScreen
import com.brimdrop.android.ui.screens.onboarding.SetupScreen
import com.brimdrop.android.ui.screens.onboarding.WelcomeScreen
import com.brimdrop.android.ui.screens.onboarding.isSetupIncomplete
import com.brimdrop.android.ui.theme.BrimdropTheme

private object Routes {
    const val WELCOME = "welcome"
    const val SCAN = "scan"
    const val CONFIRM = "confirm"
    const val CONFIRM_MANUAL = "confirm_manual"
    const val SETUP_ONBOARDING = "setup_onboarding"
    const val HOME = "home"
    const val SETTINGS = "settings"
    const val SETUP_SETTINGS = "setup_settings"
    const val ADVANCED = "advanced"
}

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val app = application as BrimdropApplication
        MainViewModel.Factory(app.repository, app.transferManager, app.recentMediaScanner)
    }

    private var pendingDeepLinkPairUri by mutableStateOf<String?>(null)
    private var clipboardManager: ClipboardManager? = null
    private val clipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        viewModel.syncClipboardAuto(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val initialPairUri = extractPairingUri(intent)
        if (initialPairUri != null) {
            // Security invariant: prefill confirmation screen for explicit user tap — never auto-redeem!
            viewModel.onPairingUriChanged(initialPairUri)
            pendingDeepLinkPairUri = initialPairUri
        }

        setContent {
            BrimdropTheme {
                BrimdropAppShell(
                    viewModel = viewModel,
                    pendingDeepLinkPairUri = pendingDeepLinkPairUri,
                    onConsumeDeepLink = { pendingDeepLinkPairUri = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        extractPairingUri(intent)?.let { uri ->
            viewModel.onPairingUriChanged(uri)
            pendingDeepLinkPairUri = uri
        }
    }

    override fun onStart() {
        super.onStart()
        runCatching { clipboardManager?.addPrimaryClipChangedListener(clipChangedListener) }
    }

    override fun onStop() {
        runCatching { clipboardManager?.removePrimaryClipChangedListener(clipChangedListener) }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        viewModel.notifyWake()
        viewModel.syncClipboardAuto(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            viewModel.syncClipboardAuto(this)
        }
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
    pendingDeepLinkPairUri: String?,
    onConsumeDeepLink: () -> Unit,
) {
    val context = LocalContext.current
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

    // Route brimdrop://pair deep links straight to explicit confirmation.
    LaunchedEffect(pendingDeepLinkPairUri) {
        if (!pendingDeepLinkPairUri.isNullOrBlank()) {
            navController.navigate(Routes.CONFIRM) {
                launchSingleTop = true
            }
            onConsumeDeepLink()
        }
    }

    // Auto-start sync service whenever a Mac is paired, and keep navigation in sync with paired state.
    LaunchedEffect(coreState.pairedDevices.isNotEmpty()) {
        val current = navController.currentDestination?.route
        if (coreState.pairedDevices.isNotEmpty()) {
            if (!BrimdropForegroundService.isRunning) {
                runCatching { BrimdropForegroundService.startService(context) }
            }
            if (current == Routes.WELCOME) {
                navController.navigate(Routes.HOME) {
                    popUpTo(Routes.WELCOME) { inclusive = true }
                    launchSingleTop = true
                }
            }
        } else {
            if (BrimdropForegroundService.isRunning) {
                runCatching { BrimdropForegroundService.stopService(context) }
            }
            if (current == Routes.HOME || current == Routes.SETTINGS) {
                navController.navigate(Routes.WELCOME) {
                    popUpTo(0) { inclusive = true }
                    launchSingleTop = true
                }
            }
        }
    }

    val initialDestination = remember {
        when {
            !pendingDeepLinkPairUri.isNullOrBlank() -> Routes.CONFIRM
            coreState.pairedDevices.isNotEmpty() -> Routes.HOME
            else -> Routes.WELCOME
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = initialDestination,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(Routes.WELCOME) {
                WelcomeScreen(
                    onScanQr = { navController.navigate(Routes.SCAN) },
                    onEnterManually = {
                        viewModel.onPairingUriChanged("")
                        navController.navigate(Routes.CONFIRM_MANUAL)
                    },
                )
            }

            composable(Routes.SCAN) {
                ScanScreen(
                    onBack = { navController.popBackStack() },
                    onQrScanned = { scannedUri ->
                        viewModel.onPairingUriChanged(scannedUri)
                        navController.navigate(Routes.CONFIRM)
                    },
                    onEnterManually = {
                        viewModel.onPairingUriChanged("")
                        navController.navigate(Routes.CONFIRM_MANUAL)
                    },
                )
            }

            composable(Routes.CONFIRM) {
                ConfirmPairScreen(
                    actionState = actionState,
                    showManualField = false,
                    onUriChanged = viewModel::onPairingUriChanged,
                    onConfirmPair = {
                        viewModel.redeemCurrentPairingUri {
                            runCatching { BrimdropForegroundService.startService(context) }
                            val next = if (isSetupIncomplete(context)) Routes.SETUP_ONBOARDING else Routes.HOME
                            navController.navigate(next) {
                                popUpTo(0) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    },
                    onCancel = {
                        viewModel.onPairingUriChanged("")
                        if (!navController.popBackStack()) {
                            val fallback = if (coreState.pairedDevices.isNotEmpty()) Routes.HOME else Routes.WELCOME
                            navController.navigate(fallback) {
                                popUpTo(0) { inclusive = true }
                            }
                        }
                    },
                )
            }

            composable(Routes.CONFIRM_MANUAL) {
                ConfirmPairScreen(
                    actionState = actionState,
                    showManualField = true,
                    onUriChanged = viewModel::onPairingUriChanged,
                    onConfirmPair = {
                        viewModel.redeemCurrentPairingUri {
                            runCatching { BrimdropForegroundService.startService(context) }
                            val next = if (isSetupIncomplete(context)) Routes.SETUP_ONBOARDING else Routes.HOME
                            navController.navigate(next) {
                                popUpTo(0) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    },
                    onCancel = {
                        viewModel.onPairingUriChanged("")
                        navController.popBackStack()
                    },
                )
            }

            composable(Routes.SETUP_ONBOARDING) {
                SetupScreen(
                    isOnboarding = true,
                    onDone = {
                        navController.navigate(Routes.HOME) {
                            popUpTo(0) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                )
            }

            composable(Routes.HOME) {
                HomeScreen(
                    coreState = coreState,
                    actionState = actionState,
                    onConnectSelectedDevice = {
                        if (!BrimdropForegroundService.isRunning) {
                            runCatching { BrimdropForegroundService.startService(context) }
                        }
                        viewModel.connectSelectedDevice()
                    },
                    onStopRinging = viewModel::stopRinging,
                    onSyncClipboardNow = { viewModel.syncClipboardNow(context) },
                    onSendMultipleFiles = viewModel::sendMultipleFiles,
                    onSendFolder = viewModel::sendFolder,
                    onSendPhotoBatch = viewModel::sendPhotoBatch,
                    onCancelTransfer = viewModel::cancelTransfer,
                    onRespondToFileOffer = viewModel::respondToFileOffer,
                    onOpenReceivedFile = { item -> viewModel.openReceivedFile(context, item) },
                    onShowMessage = viewModel::postStatusBanner,
                    onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                    onOpenSetup = { navController.navigate(Routes.SETUP_SETTINGS) },
                )
            }

            composable(Routes.SETTINGS) {
                SettingsScreen(
                    coreState = coreState,
                    onBack = { navController.popBackStack() },
                    onPairDifferentMac = { navController.navigate(Routes.SCAN) },
                    onForgetMac = { deviceId ->
                        viewModel.revokeDevice(deviceId)
                    },
                    onToggleNotificationMirroring = viewModel::setNotificationMirroringEnabled,
                    onToggleAutoSyncClipboard = viewModel::setAutoSyncClipboard,
                    onToggleTrustedAutoAccept = viewModel::toggleTrustedAutoAccept,
                    onSyncRecentPhotos = viewModel::syncRecentPhotosNow,
                    onShowMessage = viewModel::postStatusBanner,
                    onOpenSetup = { navController.navigate(Routes.SETUP_SETTINGS) },
                    onOpenAdvanced = { navController.navigate(Routes.ADVANCED) },
                )
            }

            composable(Routes.SETUP_SETTINGS) {
                SetupScreen(
                    isOnboarding = false,
                    onDone = { navController.popBackStack() },
                    onBack = { navController.popBackStack() },
                )
            }

            composable(Routes.ADVANCED) {
                RoutesScreen(
                    routePolicyViewModel = viewModel.routePolicyViewModel,
                    isSelftestRunning = actionState.isSelftestRunning,
                    onRunSelftest = viewModel::runLoopbackSelftest,
                    onShareDiagnostics = viewModel::shareZeroPiiDiagnostics,
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }
}
