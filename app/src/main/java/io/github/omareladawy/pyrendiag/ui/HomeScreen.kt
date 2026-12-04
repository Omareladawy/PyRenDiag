package io.github.omareladawy.pyrendiag.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.omareladawy.pyrendiag.bluetooth.BluetoothDevicesState
import io.github.omareladawy.pyrendiag.bluetooth.BondedBluetoothDevice
import io.github.omareladawy.pyrendiag.di.ConnectionStatus
import io.github.omareladawy.pyrendiag.di.SessionUiState
import io.github.omareladawy.pyrendiag.obd.CloneProbeVerdict
import io.github.omareladawy.pyrendiag.ui.theme.AmberTertiary
import io.github.omareladawy.pyrendiag.ui.theme.AmberTertiaryContainer
import io.github.omareladawy.pyrendiag.ui.theme.OnAmberTertiaryContainer
import io.github.omareladawy.pyrendiag.ui.theme.StatusConnectedGreen
import io.github.omareladawy.pyrendiag.ui.theme.TerminalErrorColor
import io.github.omareladawy.pyrendiag.ui.theme.TerminalSystemColor
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    uiState: SessionUiState,
    onRefreshBluetooth: () -> Unit,
    onConnectBluetooth: (address: String, name: String) -> Unit,
    onStartVirtualDemo: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenDashboard: () -> Unit,
    onOpenFaultCodes: () -> Unit,
    onOpenTerminal: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val bluetoothPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        onRefreshBluetooth()
    }

    val openBluetoothSettings = {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
        Unit
    }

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
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "OBD-II & ELM327 Diagnostics",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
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
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (val status = uiState.connectionStatus) {
                    is ConnectionStatus.Connected -> {
                        ConnectedSessionCard(
                            status = status,
                            vin = uiState.liveObd.vin,
                            isBusy = uiState.isBusy,
                            onOpenDashboard = onOpenDashboard,
                            onOpenFaultCodes = onOpenFaultCodes,
                            onOpenTerminal = onOpenTerminal,
                            onDisconnect = onDisconnect,
                        )
                    }

                    is ConnectionStatus.Connecting -> {
                        ConnectingBannerCard(targetLabel = status.targetLabel)
                    }

                    is ConnectionStatus.Error -> {
                        ConnectionErrorBannerCard(message = status.message)
                        BluetoothConnectionCard(
                            bluetoothState = uiState.bluetoothState,
                            isBusy = uiState.isBusy,
                            onRequestPermission = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                                } else {
                                    onRefreshBluetooth()
                                }
                            },
                            onRefresh = onRefreshBluetooth,
                            onOpenBluetoothSettings = openBluetoothSettings,
                            onConnectDevice = onConnectBluetooth,
                        )
                        VirtualDemoCard(
                            isBusy = uiState.isBusy,
                            onStartVirtualDemo = onStartVirtualDemo,
                        )
                    }

                    ConnectionStatus.Disconnected -> {
                        BluetoothConnectionCard(
                            bluetoothState = uiState.bluetoothState,
                            isBusy = uiState.isBusy,
                            onRequestPermission = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                                } else {
                                    onRefreshBluetooth()
                                }
                            },
                            onRefresh = onRefreshBluetooth,
                            onOpenBluetoothSettings = openBluetoothSettings,
                            onConnectDevice = onConnectBluetooth,
                        )
                        VirtualDemoCard(
                            isBusy = uiState.isBusy,
                            onStartVirtualDemo = onStartVirtualDemo,
                        )
                    }
                }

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
private fun ConnectingBannerCard(targetLabel: String) {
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
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(TerminalSystemColor),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Connecting to $targetLabel...",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = "Running adapter reset, ISO-TP compatibility probe, voltage check, and SAE J1979 initialization...",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ConnectionErrorBannerCard(message: String) {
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
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(TerminalErrorColor),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Connection Error",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = TerminalErrorColor,
            )
        }
    }
}

@Composable
private fun ConnectedSessionCard(
    status: ConnectionStatus.Connected,
    vin: String?,
    isBusy: Boolean,
    onOpenDashboard: () -> Unit,
    onOpenFaultCodes: () -> Unit,
    onOpenTerminal: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val probe = status.cloneProbeResult
    val isReady = probe.verdict == CloneProbeVerdict.FULL_ISO_TP_READY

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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(StatusConnectedGreen),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Connected — ${status.connectionLabel}",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Adapter: ${status.adapterBanner}  •  Supply: ${status.batteryVoltage}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!vin.isNullOrBlank()) {
                    Text(
                        text = "VIN: $vin",
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Clone ELM327 compatibility badge
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (isReady) {
                    StatusConnectedGreen.copy(alpha = 0.16f)
                } else {
                    AmberTertiaryContainer
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = if (isReady) {
                            "Adapter Probe: Full ISO-TP Ready"
                        } else {
                            "Adapter Probe: Limited / Clone Adapter Warning"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isReady) StatusConnectedGreen else AmberTertiary,
                    )
                    Text(
                        text = probe.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isReady) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            OnAmberTertiaryContainer
                        },
                    )
                }
            }

            Button(
                onClick = onOpenDashboard,
                enabled = !isBusy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Live OBD-II Dashboard")
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FilledTonalButton(
                    onClick = onOpenFaultCodes,
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Fault Codes (DTCs)")
                }
                FilledTonalButton(
                    onClick = onOpenTerminal,
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("ELM327 Terminal")
                }
            }

            OutlinedButton(
                onClick = onDisconnect,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Disconnect Session")
            }
        }
    }
}

@Composable
private fun BluetoothConnectionCard(
    bluetoothState: BluetoothDevicesState,
    isBusy: Boolean,
    onRequestPermission: () -> Unit,
    onRefresh: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onConnectDevice: (address: String, name: String) -> Unit,
) {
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
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Connect Bluetooth Adapter",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (bluetoothState.isHardwareSupported && bluetoothState.hasConnectPermission) {
                    TextButton(
                        onClick = onRefresh,
                        enabled = !isBusy,
                    ) {
                        Text("Refresh")
                    }
                }
            }

            when {
                !bluetoothState.isHardwareSupported -> {
                    Text(
                        text = "Bluetooth hardware is not available on this device. Use Virtual Demo Mode below to explore features.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                !bluetoothState.hasConnectPermission -> {
                    Text(
                        text = "Connect to an already-paired Bluetooth Classic (SPP) ELM327 adapter. Nearby device permission is required to read your paired adapters—no Location permission is used.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onRequestPermission,
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Allow Paired Bluetooth Access")
                    }
                    OutlinedButton(
                        onClick = onOpenBluetoothSettings,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Open System Bluetooth Settings")
                    }
                }

                !bluetoothState.isAdapterEnabled -> {
                    Text(
                        text = "Bluetooth is currently turned off. Enable Bluetooth in system settings to select a paired OBD-II adapter.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onOpenBluetoothSettings,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Bluetooth Settings")
                        }
                        OutlinedButton(
                            onClick = onRefresh,
                            enabled = !isBusy,
                        ) {
                            Text("Refresh")
                        }
                    }
                }

                bluetoothState.bondedDevices.isEmpty() -> {
                    Text(
                        text = "No paired Bluetooth devices found. Pair your ELM327 OBD-II adapter in Android Bluetooth Settings first, then return here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onOpenBluetoothSettings,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Pair Adapter in Bluetooth Settings")
                    }
                }

                else -> {
                    Text(
                        text = "Select a paired Bluetooth Classic (RFCOMM) OBD-II adapter:",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        bluetoothState.bondedDevices.forEachIndexed { index, device ->
                            if (index > 0) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
                                )
                            }
                            PairedDeviceRow(
                                device = device,
                                enabled = !isBusy,
                                onConnect = { onConnectDevice(device.address, device.name) },
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onOpenBluetoothSettings,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Pair New Adapter in Bluetooth Settings")
                    }
                }
            }
        }
    }
}

@Composable
private fun PairedDeviceRow(
    device: BondedBluetoothDevice,
    enabled: Boolean,
    onConnect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        ) {
            Text(
                text = device.name,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = device.address,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FilledTonalButton(
            onClick = onConnect,
            enabled = enabled,
        ) {
            Text("Connect")
        }
    }
}

@Composable
private fun VirtualDemoCard(
    isBusy: Boolean,
    onStartVirtualDemo: () -> Unit,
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
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Virtual Demo Mode",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Simulate a live ELM327 v2.3 adapter with moving SAE J1979 OBD-II gauges, stored & pending fault codes, pre-clear backups, and raw AT terminal responses without hardware.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FilledTonalButton(
                onClick = onStartVirtualDemo,
                enabled = !isBusy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Try Virtual Demo Mode")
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
