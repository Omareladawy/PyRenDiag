package io.github.omareladawy.pyrendiag

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import io.github.omareladawy.pyrendiag.di.AppContainer
import io.github.omareladawy.pyrendiag.di.PyRenDiagApp
import io.github.omareladawy.pyrendiag.di.SessionMode
import io.github.omareladawy.pyrendiag.ui.HomeScreen
import io.github.omareladawy.pyrendiag.ui.TerminalScreen
import io.github.omareladawy.pyrendiag.ui.theme.PyRenDiagTheme

private enum class AppScreen {
    HOME,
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

    // Return safely to Home if the session disconnects while viewing the terminal
    LaunchedEffect(uiState.isConnected, activeScreen) {
        if (!uiState.isConnected && activeScreen == AppScreen.TERMINAL) {
            activeScreen = AppScreen.HOME
        }
    }

    when (activeScreen) {
        AppScreen.HOME -> {
            HomeScreen(
                uiState = uiState,
                onStartVirtualDemo = { container.startVirtualDemo() },
                onDisconnect = { container.disconnect() },
                onOpenTerminal = {
                    container.enterMode(SessionMode.RAW_TERMINAL)
                    activeScreen = AppScreen.TERMINAL
                },
                onClearLogs = { container.clearLogs() },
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
