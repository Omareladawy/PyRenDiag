package io.github.omareladawy.pyrendiag.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.omareladawy.pyrendiag.di.SessionUiState
import io.github.omareladawy.pyrendiag.obd.BatteryVoltageGuard
import io.github.omareladawy.pyrendiag.obd.VoltageSafetyTier
import io.github.omareladawy.pyrendiag.ui.theme.AmberTertiary
import io.github.omareladawy.pyrendiag.ui.theme.StatusConnectedGreen
import io.github.omareladawy.pyrendiag.ui.theme.TerminalErrorColor
import java.util.Locale

private data class GaugeMetricItem(
    val title: String,
    val pidLabel: String,
    val valueText: String,
    val unitText: String,
    val progress: Float?,
    val accentColor: Color? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    uiState: SessionUiState,
    onNavigateBack: () -> Unit,
    onToggleLivePolling: () -> Unit,
    onSingleRefresh: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val live = uiState.liveObd
    val voltageColor = if (live.batteryVoltageV == null) {
        null
    } else {
        when (BatteryVoltageGuard.evaluate(live.batteryVoltageV, live.voltageSource).tier) {
            VoltageSafetyTier.BLOCKED_LOW_VOLTAGE -> TerminalErrorColor
            VoltageSafetyTier.UNCALIBRATED_SENSOR,
            VoltageSafetyTier.WARNING_MARGINAL_VOLTAGE,
            -> AmberTertiary
            VoltageSafetyTier.NORMAL_SAFE_VOLTAGE -> StatusConnectedGreen
        }
    }

    val metrics = listOf(
        GaugeMetricItem(
            title = "Engine Speed",
            pidLabel = "PID 010C",
            valueText = live.rpm?.let { String.format(Locale.US, "%.0f", it) } ?: "—",
            unitText = "RPM",
            progress = live.rpm?.let { (it / 6000.0).toFloat().coerceIn(0f, 1f) },
        ),
        GaugeMetricItem(
            title = "Coolant Temp",
            pidLabel = "PID 0105",
            valueText = live.coolantTempC?.toString() ?: "—",
            unitText = "°C",
            progress = live.coolantTempC?.let { ((it + 40f) / 170f).coerceIn(0f, 1f) },
        ),
        GaugeMetricItem(
            title = "Vehicle Speed",
            pidLabel = "PID 010D",
            valueText = live.speedKmh?.toString() ?: "—",
            unitText = "km/h",
            progress = live.speedKmh?.let { (it / 200f).coerceIn(0f, 1f) },
        ),
        GaugeMetricItem(
            title = "Battery Supply",
            pidLabel = live.voltageSource,
            valueText = live.batteryVoltageV?.let { String.format(Locale.US, "%.2f", it) } ?: "—",
            unitText = "V",
            progress = live.batteryVoltageV?.let { ((it - 9.0) / 6.5).toFloat().coerceIn(0f, 1f) },
            accentColor = voltageColor,
        ),
        GaugeMetricItem(
            title = "Engine Load",
            pidLabel = "PID 0104",
            valueText = live.engineLoadPercent?.let { String.format(Locale.US, "%.1f", it) } ?: "—",
            unitText = "%",
            progress = live.engineLoadPercent?.let { (it / 100.0).toFloat().coerceIn(0f, 1f) },
        ),
        GaugeMetricItem(
            title = "Intake Air Temp",
            pidLabel = "PID 010F",
            valueText = live.intakeAirTempC?.toString() ?: "—",
            unitText = "°C",
            progress = live.intakeAirTempC?.let { ((it + 40f) / 140f).coerceIn(0f, 1f) },
        ),
        GaugeMetricItem(
            title = "Throttle Position",
            pidLabel = "PID 0111",
            valueText = live.throttlePercent?.let { String.format(Locale.US, "%.1f", it) } ?: "—",
            unitText = "%",
            progress = live.throttlePercent?.let { (it / 100.0).toFloat().coerceIn(0f, 1f) },
        ),
    )

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    TextButton(
                        onClick = onNavigateBack,
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Text("← Back", maxLines = 1)
                    }
                },
                title = {
                    Text(
                        text = "OBD-II Dashboard",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    TextButton(
                        onClick = onDisconnect,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                    ) {
                        Text(
                            text = "Disconnect",
                            color = TerminalErrorColor,
                            maxLines = 1,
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
            BoxWithConstraints(
                modifier = Modifier
                    .widthIn(max = 920.dp)
                    .fillMaxSize(),
            ) {
                val columns = when {
                    maxWidth >= 720.dp -> 3
                    maxWidth >= 340.dp -> 2
                    else -> 1
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // VIN + Live Polling Controls Card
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
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Vehicle Identification (Mode 09)",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = live.vin ?: "Not reported",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }

                            Text(
                                text = buildString {
                                    append("Supported PIDs: ${live.supportedPids.size}")
                                    append("  •  ")
                                    append("Updated: ${live.updatedAtUtc ?: "—"}")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (uiState.isLivePolling) {
                                    OutlinedButton(
                                        onClick = onToggleLivePolling,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Pause Live Polling")
                                    }
                                } else {
                                    Button(
                                        onClick = onToggleLivePolling,
                                        enabled = uiState.isConnected && !uiState.isBusy,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Start Live Polling")
                                    }
                                }

                                FilledTonalButton(
                                    onClick = onSingleRefresh,
                                    enabled = uiState.isConnected && !uiState.isBusy && !uiState.isLivePolling,
                                ) {
                                    Text("Read Once")
                                }
                            }
                        }
                    }

                    if (!uiState.obdErrorMessage.isNullOrBlank()) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
                        ) {
                            Text(
                                text = uiState.obdErrorMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = TerminalErrorColor,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }

                    // Responsive Live Gauges / Readout Cards
                    val chunkedRows = metrics.chunked(columns)
                    for (rowItems in chunkedRows) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            for (metric in rowItems) {
                                GaugeReadoutCard(
                                    metric = metric,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat(columns - rowItems.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GaugeReadoutCard(
    metric: GaugeMetricItem,
    modifier: Modifier = Modifier,
) {
    val primaryColor = metric.accentColor ?: MaterialTheme.colorScheme.primary
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = metric.title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = metric.pidLabel,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = metric.valueText,
                    style = MaterialTheme.typography.headlineMedium,
                    fontFamily = FontFamily.Monospace,
                    color = metric.accentColor ?: MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                Text(
                    text = metric.unitText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { metric.progress ?: 0f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
                color = primaryColor,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        }
    }
}
