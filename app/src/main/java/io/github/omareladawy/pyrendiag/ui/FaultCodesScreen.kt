package io.github.omareladawy.pyrendiag.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.omareladawy.pyrendiag.di.ClearDtcDialogState
import io.github.omareladawy.pyrendiag.di.SessionUiState
import io.github.omareladawy.pyrendiag.obd.DtcEntry
import io.github.omareladawy.pyrendiag.obd.PreClearBackupRecord
import io.github.omareladawy.pyrendiag.obd.VoltageSafetyTier
import io.github.omareladawy.pyrendiag.ui.theme.AmberTertiary
import io.github.omareladawy.pyrendiag.ui.theme.AmberTertiaryContainer
import io.github.omareladawy.pyrendiag.ui.theme.OnAmberTertiaryContainer
import io.github.omareladawy.pyrendiag.ui.theme.StatusConnectedGreen
import io.github.omareladawy.pyrendiag.ui.theme.TerminalErrorColor
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FaultCodesScreen(
    uiState: SessionUiState,
    onNavigateBack: () -> Unit,
    onReadFaultCodes: () -> Unit,
    onRequestClearFaultCodes: () -> Unit,
    onConfirmClearFaultCodes: (allowMarginalVoltageOverride: Boolean) -> Unit,
    onDismissClearDialog: () -> Unit,
    onDismissMessages: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val faultState = uiState.faultCodes

    ClearDtcSafetyDialog(
        dialogState = uiState.clearDtcDialog,
        onConfirmClear = onConfirmClearFaultCodes,
        onDismiss = onDismissClearDialog,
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
                        text = "Fault Codes (DTCs)",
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
            Column(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Controls & Voltage Summary Card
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
                        val voltageLabel = faultState.voltageCheck?.voltageV?.let {
                            String.format(Locale.US, "%.2f V (%s)", it, faultState.voltageCheck.source)
                        } ?: "—"

                        Text(
                            text = "Supply: $voltageLabel  •  Last Read: ${faultState.lastReadUtc ?: "Not read yet"}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = onReadFaultCodes,
                                enabled = uiState.isConnected && !uiState.isBusy,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Read DTCs")
                            }
                            FilledTonalButton(
                                onClick = onRequestClearFaultCodes,
                                enabled = uiState.isConnected && !uiState.isBusy,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Clear DTCs")
                            }
                        }
                    }
                }

                // Status / Error Banner
                if (!uiState.obdStatusMessage.isNullOrBlank()) {
                    BannerNoticeCard(
                        text = uiState.obdStatusMessage,
                        accentColor = StatusConnectedGreen,
                        onDismiss = onDismissMessages,
                    )
                }
                if (!uiState.obdErrorMessage.isNullOrBlank()) {
                    BannerNoticeCard(
                        text = uiState.obdErrorMessage,
                        accentColor = TerminalErrorColor,
                        onDismiss = onDismissMessages,
                    )
                }

                // Stored DTCs (Mode 03)
                DtcGroupCard(
                    title = "Stored Fault Codes (Mode 03)",
                    subtitle = "Confirmed emissions-related trouble codes illuminating MIL",
                    entries = faultState.storedDtcs,
                    hasReadOnce = faultState.lastReadUtc != null,
                    emptyReadMessage = "No stored fault codes reported (Mode 03 clean).",
                )

                // Pending DTCs (Mode 07)
                DtcGroupCard(
                    title = "Pending Fault Codes (Mode 07)",
                    subtitle = "Unconfirmed faults detected during current or last drive cycle",
                    entries = faultState.pendingDtcs,
                    hasReadOnce = faultState.lastReadUtc != null,
                    emptyReadMessage = "No pending fault codes reported (Mode 07 clean).",
                )

                // Saved Pre-Clear Backups
                SavedBackupsCard(backups = uiState.savedBackups)
            }
        }
    }
}

@Composable
private fun BannerNoticeCard(
    text: String,
    accentColor: androidx.compose.ui.graphics.Color,
    onDismiss: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = accentColor,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss) {
                Text("Dismiss")
            }
        }
    }
}

@Composable
private fun DtcGroupCard(
    title: String,
    subtitle: String,
    entries: List<DtcEntry>,
    hasReadOnce: Boolean,
    emptyReadMessage: String,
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (entries.isEmpty()) {
                        MaterialTheme.colorScheme.surfaceVariant
                    } else {
                        AmberTertiaryContainer
                    },
                ) {
                    Text(
                        text = entries.size.toString(),
                        style = MaterialTheme.typography.labelLarge,
                        fontFamily = FontFamily.Monospace,
                        color = if (entries.isEmpty()) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            AmberTertiary
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            when {
                !hasReadOnce -> {
                    Text(
                        text = "Tap 'Read DTCs' to query vehicle control modules.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                entries.isEmpty() -> {
                    Text(
                        text = emptyReadMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = StatusConnectedGreen,
                    )
                }

                else -> {
                    entries.forEachIndexed { index, dtc ->
                        if (index > 0) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                            )
                        }
                        DtcRow(dtc = dtc)
                    }
                }
            }
        }
    }
}

@Composable
private fun DtcRow(dtc: DtcEntry) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = dtc.code,
                style = MaterialTheme.typography.titleMedium,
                fontFamily = FontFamily.Monospace,
                color = AmberTertiary,
            )
            Text(
                text = "${dtc.category.label}  •  Raw 0x${dtc.rawHex}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Text(
                text = if (dtc.isPending) "PENDING" else "STORED",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun SavedBackupsCard(backups: List<PreClearBackupRecord>) {
    var selectedBackupPath by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedBackup = backups.firstOrNull { it.filePath == selectedBackupPath }

    if (selectedBackup != null) {
        BackupJsonDialog(
            record = selectedBackup,
            onDismiss = { selectedBackupPath = null },
        )
    }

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
                text = "Pre-Clear DTC Snapshot Backups",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Before transmitting Mode 04 (Clear DTCs), PyRenDiag automatically saves a timestamped JSON snapshot of VIN, battery voltage, and stored/pending codes in files/backups/.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (backups.isEmpty()) {
                Text(
                    text = "No pre-clear backups saved yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                backups.forEachIndexed { index, record ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                    }
                    BackupRecordRow(
                        record = record,
                        onClick = { selectedBackupPath = record.filePath },
                    )
                }
            }
        }
    }
}

@Composable
private fun BackupRecordRow(
    record: PreClearBackupRecord,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = record.fileName,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface,
        )
        val voltagePart = record.batteryVoltageV?.let {
            String.format(Locale.US, "%.2f V", it)
        } ?: "—"
        Text(
            text = "UTC: ${record.timestampUtc}  •  VIN: ${record.vin ?: "—"}  •  $voltagePart",
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val storedText = record.storedDtcs.ifEmpty { listOf("None") }.joinToString(", ")
        val pendingText = record.pendingDtcs.ifEmpty { listOf("None") }.joinToString(", ")
        Text(
            text = "Stored: [$storedText]  •  Pending: [$pendingText]  (${formatByteSize(record.sizeBytes)})",
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "Tap to view full snapshot",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun BackupJsonDialog(
    record: PreClearBackupRecord,
    onDismiss: () -> Unit,
) {
    val jsonText by produceState<String?>(initialValue = null, record.filePath) {
        value = withContext(Dispatchers.IO) {
            runCatching { File(record.filePath).readText(Charsets.UTF_8) }
                .getOrElse { "Unable to read snapshot file: ${it.message ?: "unknown error"}" }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = record.fileName,
                style = MaterialTheme.typography.titleSmall,
                fontFamily = FontFamily.Monospace,
            )
        },
        text = {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
            ) {
                val text = jsonText
                if (text == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                } else {
                    SelectionContainer {
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface,
                            softWrap = false,
                            modifier = Modifier
                                .verticalScroll(rememberScrollState())
                                .horizontalScroll(rememberScrollState())
                                .padding(12.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        },
    )
}

@Composable
private fun ClearDtcSafetyDialog(
    dialogState: ClearDtcDialogState,
    onConfirmClear: (allowMarginalVoltageOverride: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    when (dialogState) {
        ClearDtcDialogState.Hidden -> Unit

        ClearDtcDialogState.CheckingVoltage -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Checking Battery Supply...") },
                text = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator()
                        Text("Verifying supply voltage and reading current fault codes before clearing...")
                    }
                },
                confirmButton = {},
            )
        }

        ClearDtcDialogState.Clearing -> {
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Saving Snapshot & Clearing...") },
                text = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator()
                        Text("Writing pre-clear backup to files/backups/ and sending SAE J1979 Mode 04...")
                    }
                },
                confirmButton = {},
            )
        }

        is ClearDtcDialogState.Ready -> {
            val vc = dialogState.voltageCheck
            var overrideChecked by rememberSaveable(vc.voltageV, vc.tier) { mutableStateOf(false) }

            val title = when (vc.tier) {
                VoltageSafetyTier.BLOCKED_LOW_VOLTAGE -> "Clear DTCs Blocked (Low Voltage)"
                VoltageSafetyTier.UNCALIBRATED_SENSOR -> "Uncalibrated Adapter Voltage Sensor"
                VoltageSafetyTier.WARNING_MARGINAL_VOLTAGE -> "Marginal Battery Voltage Warning"
                VoltageSafetyTier.NORMAL_SAFE_VOLTAGE -> "Confirm Clear Fault Codes (Mode 04)"
            }

            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = when (vc.tier) {
                                VoltageSafetyTier.BLOCKED_LOW_VOLTAGE -> TerminalErrorColor.copy(alpha = 0.16f)
                                VoltageSafetyTier.UNCALIBRATED_SENSOR,
                                VoltageSafetyTier.WARNING_MARGINAL_VOLTAGE,
                                -> AmberTertiaryContainer
                                VoltageSafetyTier.NORMAL_SAFE_VOLTAGE -> StatusConnectedGreen.copy(alpha = 0.16f)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = vc.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = when (vc.tier) {
                                    VoltageSafetyTier.BLOCKED_LOW_VOLTAGE -> TerminalErrorColor
                                    VoltageSafetyTier.UNCALIBRATED_SENSOR,
                                    VoltageSafetyTier.WARNING_MARGINAL_VOLTAGE,
                                    -> OnAmberTertiaryContainer
                                    VoltageSafetyTier.NORMAL_SAFE_VOLTAGE -> StatusConnectedGreen
                                },
                                modifier = Modifier.padding(10.dp),
                            )
                        }

                        if (!vc.isBlocked) {
                            Text(
                                text = "Current codes (${dialogState.storedCount} stored, ${dialogState.pendingCount} pending), VIN, and battery voltage will be backed up automatically to files/backups/ BEFORE Mode 04 is transmitted. Mode 04 also resets emissions readiness monitors and freeze-frame data.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        if (vc.requiresExplicitOverride) {
                            val overrideLabel = when (vc.tier) {
                                VoltageSafetyTier.UNCALIBRATED_SENSOR ->
                                    "I acknowledge the adapter's ATRV voltage sensor appears uncalibrated and confirm my vehicle battery is healthy."
                                else ->
                                    "I acknowledge the marginal voltage (11.20–11.99 V) and confirm override."
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { overrideChecked = !overrideChecked }
                                    .padding(vertical = 4.dp),
                            ) {
                                Checkbox(
                                    checked = overrideChecked,
                                    onCheckedChange = { overrideChecked = it },
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = overrideLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    if (vc.isBlocked) {
                        Button(onClick = onDismiss) {
                            Text("Close")
                        }
                    } else {
                        val canConfirm = !vc.requiresExplicitOverride || overrideChecked
                        Button(
                            onClick = { onConfirmClear(vc.requiresExplicitOverride && overrideChecked) },
                            enabled = canConfirm,
                        ) {
                            Text("Backup & Clear DTCs")
                        }
                    }
                },
                dismissButton = {
                    if (!vc.isBlocked) {
                        OutlinedButton(onClick = onDismiss) {
                            Text("Cancel")
                        }
                    }
                },
            )
        }
    }
}
