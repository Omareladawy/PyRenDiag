package io.github.omareladawy.pyrendiag.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.omareladawy.pyrendiag.di.ConnectionStatus
import io.github.omareladawy.pyrendiag.di.SessionUiState
import io.github.omareladawy.pyrendiag.ui.theme.StatusConnectedGreen
import io.github.omareladawy.pyrendiag.ui.theme.TerminalErrorColor
import io.github.omareladawy.pyrendiag.ui.theme.TerminalSystemColor
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    uiState: SessionUiState,
    onStartVirtualDemo: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenTerminal: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "PyRenDiag",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "OBD-II & ELM327 Diagnostics",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                ConnectionStatusCard(
                    uiState = uiState,
                    onStartVirtualDemo = onStartVirtualDemo,
                    onDisconnect = onDisconnect,
                    onOpenTerminal = onOpenTerminal,
                )

                HexLogCard(
                    activeFileName = uiState.logSnapshot.activeFileName,
                    activeFileSizeBytes = uiState.logSnapshot.activeFileSizeBytes,
                    totalFileCount = uiState.logSnapshot.totalFileCount,
                    totalSizeBytes = uiState.logSnapshot.totalSizeBytes,
                    onClearLogs = onClearLogs,
                )

                AboutDisclaimerCard()
            }
        }
    }
}

@Composable
private fun ConnectionStatusCard(
    uiState: SessionUiState,
    onStartVirtualDemo: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenTerminal: () -> Unit,
) {
    val status = uiState.connectionStatus
    val indicatorColor = when (status) {
        is ConnectionStatus.ConnectedVirtualDemo -> StatusConnectedGreen
        is ConnectionStatus.Connecting -> TerminalSystemColor
        is ConnectionStatus.Error -> TerminalErrorColor
        ConnectionStatus.Disconnected -> MaterialTheme.colorScheme.outline
    }
    val statusTitle = when (status) {
        is ConnectionStatus.ConnectedVirtualDemo -> "Connected — Virtual Demo Mode"
        ConnectionStatus.Connecting -> "Connecting to Virtual ELM327..."
        is ConnectionStatus.Error -> "Connection Error"
        ConnectionStatus.Disconnected -> "Disconnected"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(indicatorColor),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = statusTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            when (status) {
                is ConnectionStatus.ConnectedVirtualDemo -> {
                    Text(
                        text = "Adapter: ${status.adapterBanner}  •  Supply: ${status.batteryVoltage}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onOpenTerminal,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Open Raw ELM327 Terminal")
                    }
                    OutlinedButton(
                        onClick = onDisconnect,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Disconnect Session")
                    }
                }

                ConnectionStatus.Connecting -> {
                    Text(
                        text = "Initializing virtual adapter (ATZ, ATE0, ATL0, ATRV)...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                is ConnectionStatus.Error -> {
                    Text(
                        text = status.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TerminalErrorColor,
                    )
                    Button(
                        onClick = onStartVirtualDemo,
                        enabled = !uiState.isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Try Virtual Demo Mode")
                    }
                }

                ConnectionStatus.Disconnected -> {
                    Text(
                        text = "Test SAE J1979 OBD-II PIDs, DTC modes, and ELM327 AT commands safely without vehicle hardware.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onStartVirtualDemo,
                        enabled = !uiState.isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Try Virtual Demo Mode")
                    }
                }
            }
        }
    }
}

@Composable
private fun HexLogCard(
    activeFileName: String?,
    activeFileSizeBytes: Long,
    totalFileCount: Int,
    totalSizeBytes: Long,
    onClearLogs: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Session TX/RX Hex Logger",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = if (activeFileName != null) {
                    "Active file: $activeFileName (${formatByteSize(activeFileSizeBytes)})"
                } else {
                    "Active file: None (0 B)"
                },
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Rolling retention: $totalFileCount / 5 files (${formatByteSize(totalSizeBytes)} total, max 2 MB per file)",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(4.dp))
            FilledTonalButton(
                onClick = onClearLogs,
                enabled = totalFileCount > 0,
                modifier = Modifier.align(Alignment.End),
            ) {
                Text("Clear Logs")
            }
        }
    }
}

@Composable
private fun AboutDisclaimerCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "About & Open-Source Notice",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Licensed under GNU GPLv3. Independent open-source OBD-II diagnostic tool; not affiliated with, endorsed by, or sponsored by any vehicle manufacturer or OEM diagnostic tool vendor.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal fun formatByteSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    return String.format(Locale.US, "%.2f MB", mb)
}
