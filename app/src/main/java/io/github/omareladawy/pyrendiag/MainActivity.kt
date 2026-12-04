package io.github.omareladawy.pyrendiag

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.omareladawy.pyrendiag.di.AppContainer
import io.github.omareladawy.pyrendiag.di.PyRenDiagApp
import io.github.omareladawy.pyrendiag.di.SessionMode
import io.github.omareladawy.pyrendiag.ui.DashboardScreen
import io.github.omareladawy.pyrendiag.ui.FaultCodesScreen
import io.github.omareladawy.pyrendiag.ui.HomeScreen
import io.github.omareladawy.pyrendiag.ui.TerminalScreen
import io.github.omareladawy.pyrendiag.ui.theme.PyRenDiagTheme

private enum class AppScreen {
    HOME,
    DASHBOARD,
    FAULT_CODES,
    TERMINAL,
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        val container = (application as PyRenDiagApp).container

        setContent {
            val uiState by container.uiState.collectAsState()

            // Keep screen awake during active diagnostic sessions (ForegroundService deferred to v1.0)
            DisposableEffect(uiState.isConnected) {
                if (uiState.isConnected) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                onDispose {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            PyRenDiagTheme {
                PyRenDiagRoot(container = container)
            }
        }
    }
}

@Composable
private fun PyRenDiagRoot(container: AppContainer) {
    val uiState by container.uiState.collectAsState()
    var activeScreen by rememberSaveable { mutableStateOf(AppScreen.HOME) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Refresh paired Bluetooth devices automatically on ON_RESUME (e.g., returning from Bluetooth Settings)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                container.refreshBluetoothDevices()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Return safely to Home if the session disconnects while viewing an active diagnostic screen
    LaunchedEffect(uiState.isConnected, activeScreen) {
        if (!uiState.isConnected && activeScreen != AppScreen.HOME) {
            activeScreen = AppScreen.HOME
        }
    }

    when (activeScreen) {
        AppScreen.HOME -> {
            HomeScreen(
                uiState = uiState,
                onRefreshBluetooth = { container.refreshBluetoothDevices() },
                onConnectBluetooth = { address, name -> container.connectBluetooth(address, name) },
                onStartVirtualDemo = { container.startVirtualDemo() },
                onDisconnect = { container.disconnect() },
                onOpenDashboard = {
                    container.dismissObdMessages()
                    container.enterMode(SessionMode.STANDARD_OBD)
                    activeScreen = AppScreen.DASHBOARD
                    if (uiState.liveObd.updatedAtUtc == null && !uiState.isLivePolling) {
                        container.refreshSingleObdSnapshot()
                    }
                },
                onOpenFaultCodes = {
                    container.dismissObdMessages()
                    container.enterMode(SessionMode.STANDARD_OBD)
                    activeScreen = AppScreen.FAULT_CODES
                    if (uiState.faultCodes.lastReadUtc == null) {
                        container.readFaultCodes()
                    }
                },
                onOpenTerminal = {
                    container.dismissObdMessages()
                    container.enterMode(SessionMode.RAW_TERMINAL)
                    activeScreen = AppScreen.TERMINAL
                },
                onClearLogs = { container.clearLogs() },
            )
        }

        AppScreen.DASHBOARD -> {
            val navigateBackFromDashboard = {
                container.pauseLivePolling()
                activeScreen = AppScreen.HOME
            }
            BackHandler(onBack = navigateBackFromDashboard)
            DashboardScreen(
                uiState = uiState,
                onNavigateBack = navigateBackFromDashboard,
                onToggleLivePolling = { container.toggleLivePolling() },
                onSingleRefresh = { container.refreshSingleObdSnapshot() },
                onDisconnect = {
                    container.disconnect()
                    activeScreen = AppScreen.HOME
                },
            )
        }

        AppScreen.FAULT_CODES -> {
            BackHandler {
                container.dismissClearFaultCodesDialog()
                activeScreen = AppScreen.HOME
            }
            FaultCodesScreen(
                uiState = uiState,
                onNavigateBack = {
                    container.dismissClearFaultCodesDialog()
                    activeScreen = AppScreen.HOME
                },
                onReadFaultCodes = { container.readFaultCodes() },
                onRequestClearFaultCodes = { container.requestClearFaultCodesPrompt() },
                onConfirmClearFaultCodes = { override -> container.confirmClearFaultCodes(override) },
                onDismissClearDialog = { container.dismissClearFaultCodesDialog() },
                onDismissMessages = { container.dismissObdMessages() },
                onDisconnect = {
                    container.disconnect()
                    activeScreen = AppScreen.HOME
                },
            )
        }

        AppScreen.TERMINAL -> {
            BackHandler {
                activeScreen = AppScreen.HOME
            }
            TerminalScreen(
                uiState = uiState,
                onNavigateBack = { activeScreen = AppScreen.HOME },
                onSendCommand = { cmd -> container.sendTerminalCommand(cmd) },
                onResetAdapter = { container.resetAdapter() },
                onCancelCommand = { container.cancelActiveCommand() },
                onDisconnect = { container.disconnect() },
                onClearTranscript = { container.clearTerminalTranscript() },
            )
        }
    }
}
