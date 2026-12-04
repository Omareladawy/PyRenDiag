package io.github.omareladawy.pyrendiag.di

import android.content.Context
import io.github.omareladawy.pyrendiag.bluetooth.BluetoothByteTransport
import io.github.omareladawy.pyrendiag.bluetooth.BluetoothDeviceRepository
import io.github.omareladawy.pyrendiag.bluetooth.BluetoothDevicesState
import io.github.omareladawy.pyrendiag.obd.ClearDtcOutcome
import io.github.omareladawy.pyrendiag.obd.CloneProbeResult
import io.github.omareladawy.pyrendiag.obd.FaultCodesSnapshot
import io.github.omareladawy.pyrendiag.obd.LiveObdSnapshot
import io.github.omareladawy.pyrendiag.obd.ObdEngine
import io.github.omareladawy.pyrendiag.obd.PreClearBackupManager
import io.github.omareladawy.pyrendiag.obd.PreClearBackupRecord
import io.github.omareladawy.pyrendiag.obd.VoltageCheckResult
import io.github.omareladawy.pyrendiag.transport.ElmCommandClient
import io.github.omareladawy.pyrendiag.transport.ElmSessionExecutor
import io.github.omareladawy.pyrendiag.transport.HexLogSnapshot
import io.github.omareladawy.pyrendiag.transport.LoggingTransportWrapper
import io.github.omareladawy.pyrendiag.transport.MockByteTransport
import io.github.omareladawy.pyrendiag.transport.RawByteTransport
import io.github.omareladawy.pyrendiag.transport.RotatingHexLogger
import io.github.omareladawy.pyrendiag.transport.TransportCancelledException
import io.github.omareladawy.pyrendiag.transport.TransportDisconnectedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

enum class SessionMode {
    IDLE,
    RAW_TERMINAL,
    STANDARD_OBD,
}

sealed interface ConnectionStatus {
    data object Disconnected : ConnectionStatus

    data class Connecting(
        val targetLabel: String,
    ) : ConnectionStatus

    data class Connected(
        val connectionLabel: String,
        val isVirtualDemo: Boolean,
        val adapterBanner: String,
        val batteryVoltage: String,
        val cloneProbeResult: CloneProbeResult,
    ) : ConnectionStatus

    data class Error(val message: String) : ConnectionStatus
}

sealed interface ClearDtcDialogState {
    data object Hidden : ClearDtcDialogState
    data object CheckingVoltage : ClearDtcDialogState
    data class Ready(
        val voltageCheck: VoltageCheckResult,
        val storedCount: Int,
        val pendingCount: Int,
    ) : ClearDtcDialogState
    data object Clearing : ClearDtcDialogState
}

enum class TranscriptEntryKind {
    TX,
    RX,
    SYSTEM,
    ERROR,
}

data class TranscriptEntry(
    val id: Long,
    val timestampUtc: String,
    val kind: TranscriptEntryKind,
    val text: String,
)

data class SessionUiState(
    val connectionStatus: ConnectionStatus = ConnectionStatus.Disconnected,
    val bluetoothState: BluetoothDevicesState = BluetoothDevicesState(),
    val activeMode: SessionMode = SessionMode.IDLE,
    val isBusy: Boolean = false,
    val isLivePolling: Boolean = false,
    val liveObd: LiveObdSnapshot = LiveObdSnapshot(),
    val faultCodes: FaultCodesSnapshot = FaultCodesSnapshot(),
    val clearDtcDialog: ClearDtcDialogState = ClearDtcDialogState.Hidden,
    val savedBackups: List<PreClearBackupRecord> = emptyList(),
    val obdStatusMessage: String? = null,
    val obdErrorMessage: String? = null,
    val logSnapshot: HexLogSnapshot = HexLogSnapshot(
        activeFileName = null,
        activeFileSizeBytes = 0L,
        totalFileCount = 0,
        totalSizeBytes = 0L,
    ),
    val transcript: List<TranscriptEntry> = emptyList(),
) {
    val isConnected: Boolean
        get() = connectionStatus is ConnectionStatus.Connected
}

/**
 * Application-scoped dependency container surviving configuration changes.
 *
 * Owns the dedicated [ElmSessionExecutor], [RotatingHexLogger], [PreClearBackupManager],
 * [BluetoothDeviceRepository], active [RawByteTransport] + [ElmCommandClient] + [ObdEngine],
 * discrete single-tick live PID polling, and reactive [StateFlow] session state.
 */
class AppContainer(appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val entryIdGenerator = AtomicLong(1L)

    val sessionExecutor = ElmSessionExecutor()
    val bluetoothRepository = BluetoothDeviceRepository(appContext)
    val backupManager = PreClearBackupManager(
        backupDir = File(appContext.filesDir, "backups"),
    )

    private val _uiState = MutableStateFlow(SessionUiState())
    val uiState: StateFlow<SessionUiState> = _uiState.asStateFlow()

    val hexLogger: RotatingHexLogger = RotatingHexLogger(
        logDir = File(appContext.filesDir, "logs"),
        onSnapshotChanged = { snapshot ->
            _uiState.update { it.copy(logSnapshot = snapshot) }
        },
    )

    @Volatile
    private var activeTransport: RawByteTransport? = null

    @Volatile
    private var activeCommandClient: ElmCommandClient? = null

    @Volatile
    private var activeObdEngine: ObdEngine? = null

    private var livePollingJob: Job? = null

    init {
        _uiState.update {
            it.copy(
                bluetoothState = bluetoothRepository.queryState(),
                logSnapshot = hexLogger.snapshot(),
            )
        }
        refreshSavedBackups()
    }

    fun refreshBluetoothDevices() {
        val state = bluetoothRepository.queryState()
        _uiState.update { it.copy(bluetoothState = state) }
    }

    fun refreshSavedBackups() {
        scope.launch(Dispatchers.IO) {
            val backups = backupManager.listBackups()
            _uiState.update { it.copy(savedBackups = backups) }
        }
    }

    fun dismissObdMessages() {
        _uiState.update { it.copy(obdStatusMessage = null, obdErrorMessage = null) }
    }

    fun startVirtualDemo() {
        if (_uiState.value.isBusy || _uiState.value.isConnected) return
        val mock = MockByteTransport(
            simulatedLatencyMs = 20L,
            varyLiveData = true,
        )
        establishSession(
            rawTransport = mock,
            connectionLabel = "Virtual Demo Mode",
            isVirtualDemo = true,
        )
    }

    fun connectBluetooth(address: String, displayName: String) {
        if (_uiState.value.isBusy || _uiState.value.isConnected) return
        refreshBluetoothDevices()

        val btDevice = bluetoothRepository.resolveBondedDevice(address)
        if (btDevice == null) {
            _uiState.update {
                it.copy(
                    connectionStatus = ConnectionStatus.Error(
                        "Adapter '$displayName' ($address) is not paired or Bluetooth permission is missing.",
                    ),
                )
            }
            return
        }

        establishSession(
            rawTransport = BluetoothByteTransport(device = btDevice),
            connectionLabel = "$displayName ($address)",
            isVirtualDemo = false,
        )
    }

    private fun establishSession(
        rawTransport: RawByteTransport,
        connectionLabel: String,
        isVirtualDemo: Boolean,
    ) {
        stopLivePollingInternal(cancelInFlight = false)
        _uiState.update {
            it.copy(
                connectionStatus = ConnectionStatus.Connecting(targetLabel = connectionLabel),
                isBusy = true,
                obdStatusMessage = null,
                obdErrorMessage = null,
            )
        }

        scope.launch {
            try {
                data class InitBundle(
                    val banner: String,
                    val cloneResult: CloneProbeResult,
                    val voltageResult: VoltageCheckResult,
                    val vin: String?,
                    val supportedPids: Set<Int>,
                )

                val bundle = sessionExecutor.execute { cancelFlag ->
                    activeTransport?.disconnect()

                    val wrapped = LoggingTransportWrapper(
                        delegate = rawTransport,
                        logger = hexLogger,
                    )
                    wrapped.connect()

                    val client = ElmCommandClient(transport = wrapped)
                    val engine = ObdEngine(
                        client = client,
                        backupManager = backupManager,
                    )
                    activeTransport = wrapped
                    activeCommandClient = client
                    activeObdEngine = engine

                    val resetBanner = engine.initializeAdapter(cancelFlag)
                    val cloneProbe = engine.runCloneProbe(cancelFlag)
                    val voltage = engine.readBatteryVoltage(cancelFlag)
                    val supportedPids = engine.readSupportedPids(cancelFlag)
                    val vin = engine.readVin(cancelFlag)

                    InitBundle(
                        banner = resetBanner,
                        cloneResult = cloneProbe,
                        voltageResult = voltage,
                        vin = vin,
                        supportedPids = supportedPids,
                    )
                }

                val formattedVoltage = formatVoltageLabel(bundle.voltageResult)
                _uiState.update { state ->
                    state.copy(
                        connectionStatus = ConnectionStatus.Connected(
                            connectionLabel = connectionLabel,
                            isVirtualDemo = isVirtualDemo,
                            adapterBanner = bundle.banner,
                            batteryVoltage = formattedVoltage,
                            cloneProbeResult = bundle.cloneResult,
                        ),
                        activeMode = SessionMode.STANDARD_OBD,
                        isBusy = false,
                        isLivePolling = false,
                        liveObd = LiveObdSnapshot(
                            vin = bundle.vin,
                            supportedPids = bundle.supportedPids,
                            batteryVoltageV = bundle.voltageResult.voltageV,
                            voltageSource = bundle.voltageResult.source,
                        ),
                        faultCodes = FaultCodesSnapshot(
                            vin = bundle.vin,
                            voltageCheck = bundle.voltageResult,
                        ),
                        clearDtcDialog = ClearDtcDialogState.Hidden,
                        logSnapshot = hexLogger.snapshot(),
                    )
                }
                appendTranscript(
                    kind = TranscriptEntryKind.SYSTEM,
                    text = "Connected to $connectionLabel (${bundle.banner}, $formattedVoltage). ${bundle.cloneResult.summary}",
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: TransportCancelledException) {
                cleanupTransportOnDisconnect()
                _uiState.update {
                    it.copy(
                        connectionStatus = ConnectionStatus.Disconnected,
                        activeMode = SessionMode.IDLE,
                        isBusy = false,
                    )
                }
            } catch (t: Throwable) {
                cleanupTransportOnDisconnect()
                _uiState.update {
                    it.copy(
                        connectionStatus = ConnectionStatus.Error(
                            t.message ?: "Failed to connect to $connectionLabel",
                        ),
                        activeMode = SessionMode.IDLE,
                        isBusy = false,
                        logSnapshot = hexLogger.snapshot(),
                    )
                }
            }
        }
    }

    /**
     * Enforces an `ATWS` session reset boundary whenever switching between `STANDARD_OBD` and
     * `RAW_TERMINAL` over an active connection.
     */
    fun enterMode(targetMode: SessionMode) {
        val currentState = _uiState.value
        if (!currentState.isConnected) return
        if (targetMode != SessionMode.STANDARD_OBD) {
            stopLivePollingInternal(cancelInFlight = true)
        }

        val previousMode = currentState.activeMode
        if (previousMode == targetMode) return

        if (previousMode == SessionMode.IDLE) {
            _uiState.update { it.copy(activeMode = targetMode) }
            return
        }

        _uiState.update { it.copy(isBusy = true, activeMode = targetMode) }
        scope.launch {
            try {
                val banner = sessionExecutor.execute { cancelFlag ->
                    val client = activeCommandClient ?: return@execute null
                    val engine = activeObdEngine
                    val resetBanner = client.resetSessionBoundary(
                        cancelFlag = cancelFlag,
                        warmStart = true,
                        configureEchoOff = false,
                    )
                    if (targetMode == SessionMode.STANDARD_OBD && engine != null) {
                        engine.applyStandardObdFraming(cancelFlag)
                    }
                    resetBanner
                }
                if (banner != null) {
                    appendTranscript(
                        kind = TranscriptEntryKind.SYSTEM,
                        text = "Session boundary reset (ATWS -> $banner) for $targetMode.",
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: TransportCancelledException) {
                // Cancelled
            } catch (disconnected: TransportDisconnectedException) {
                handleUnexpectedDisconnect(disconnected.message)
                return@launch
            } catch (t: Throwable) {
                appendTranscript(
                    kind = TranscriptEntryKind.ERROR,
                    text = "Mode reset error: ${t.message ?: t::class.simpleName}",
                )
            } finally {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        logSnapshot = hexLogger.snapshot(),
                    )
                }
            }
        }
    }

    // --- Live OBD-II Dashboard Single-Tick Polling ---

    fun toggleLivePolling() {
        if (_uiState.value.isLivePolling) {
            pauseLivePolling()
        } else {
            startLivePolling()
        }
    }

    fun startLivePolling() {
        val state = _uiState.value
        if (!state.isConnected || state.isLivePolling) return

        livePollingJob?.cancel()
        _uiState.update {
            it.copy(
                isLivePolling = true,
                obdErrorMessage = null,
            )
        }

        livePollingJob = scope.launch {
            // Ensure standard OBD framing if previously in Raw Terminal
            if (_uiState.value.activeMode != SessionMode.STANDARD_OBD) {
                try {
                    sessionExecutor.execute { cancelFlag ->
                        val client = activeCommandClient ?: return@execute
                        val engine = activeObdEngine ?: return@execute
                        client.resetSessionBoundary(
                            cancelFlag = cancelFlag,
                            warmStart = true,
                            configureEchoOff = false,
                        )
                        engine.applyStandardObdFraming(cancelFlag)
                    }
                    _uiState.update { it.copy(activeMode = SessionMode.STANDARD_OBD) }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: TransportCancelledException) {
                    _uiState.update { it.copy(isLivePolling = false) }
                    return@launch
                } catch (disconnected: TransportDisconnectedException) {
                    handleUnexpectedDisconnect(disconnected.message)
                    return@launch
                } catch (t: Throwable) {
                    _uiState.update {
                        it.copy(
                            isLivePolling = false,
                            obdErrorMessage = t.message ?: "Failed to initialize OBD-II mode",
                        )
                    }
                    return@launch
                }
            }

            // Discrete single-tick scheduling: each iteration submits ONE short poll job, then yields/delays
            while (isActive && _uiState.value.isConnected && _uiState.value.isLivePolling) {
                try {
                    val prevLive = _uiState.value.liveObd
                    val nextSnapshot = sessionExecutor.execute { cancelFlag ->
                        val engine = activeObdEngine
                            ?: throw TransportDisconnectedException("No active OBD-II engine")
                        engine.pollLiveTick(
                            cancelFlag = cancelFlag,
                            cachedVin = prevLive.vin,
                            cachedSupportedPids = prevLive.supportedPids,
                        )
                    }
                    applyLiveSnapshotUpdate(nextSnapshot)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: TransportCancelledException) {
                    _uiState.update { it.copy(isLivePolling = false) }
                    break
                } catch (disconnected: TransportDisconnectedException) {
                    handleUnexpectedDisconnect(disconnected.message)
                    return@launch
                } catch (t: Throwable) {
                    _uiState.update {
                        it.copy(
                            isLivePolling = false,
                            obdErrorMessage = t.message ?: "Live polling stopped due to adapter error",
                            logSnapshot = hexLogger.snapshot(),
                        )
                    }
                    return@launch
                }

                delay(LIVE_POLL_DELAY_MS)
            }
        }
    }

    fun pauseLivePolling() {
        stopLivePollingInternal(cancelInFlight = true)
    }

    fun refreshSingleObdSnapshot() {
        val state = _uiState.value
        if (!state.isConnected || state.isBusy || state.isLivePolling) return

        _uiState.update { it.copy(isBusy = true, obdErrorMessage = null) }
        scope.launch {
            try {
                val prevLive = _uiState.value.liveObd
                val needReset = _uiState.value.activeMode != SessionMode.STANDARD_OBD
                val snapshot = sessionExecutor.execute { cancelFlag ->
                    val client = activeCommandClient
                        ?: throw TransportDisconnectedException("No active command client")
                    val engine = activeObdEngine
                        ?: throw TransportDisconnectedException("No active OBD-II engine")
                    if (needReset) {
                        client.resetSessionBoundary(cancelFlag, warmStart = true, configureEchoOff = false)
                        engine.applyStandardObdFraming(cancelFlag)
                    }
                    engine.pollLiveTick(
                        cancelFlag = cancelFlag,
                        cachedVin = prevLive.vin,
                        cachedSupportedPids = prevLive.supportedPids,
                    )
                }
                _uiState.update { it.copy(activeMode = SessionMode.STANDARD_OBD) }
                applyLiveSnapshotUpdate(snapshot)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: TransportCancelledException) {
                // User cancelled
            } catch (disconnected: TransportDisconnectedException) {
                handleUnexpectedDisconnect(disconnected.message)
                return@launch
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(obdErrorMessage = t.message ?: "Failed to read OBD-II PIDs")
                }
            } finally {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        logSnapshot = hexLogger.snapshot(),
                    )
                }
            }
        }
    }

    private fun applyLiveSnapshotUpdate(snapshot: LiveObdSnapshot) {
        _uiState.update { current ->
            val updatedStatus = when (val conn = current.connectionStatus) {
                is ConnectionStatus.Connected -> {
                    if (snapshot.batteryVoltageV != null) {
                        conn.copy(
                            batteryVoltage = String.format(
                                Locale.US,
                                "%.2f V (%s)",
                                snapshot.batteryVoltageV,
                                snapshot.voltageSource,
                            ),
                        )
                    } else {
                        conn
                    }
                }
                else -> conn
            }
            current.copy(
                connectionStatus = updatedStatus,
                liveObd = snapshot,
                logSnapshot = hexLogger.snapshot(),
            )
        }
    }

    private fun stopLivePollingInternal(cancelInFlight: Boolean) {
        val wasPolling = _uiState.value.isLivePolling || livePollingJob?.isActive == true
        livePollingJob?.cancel()
        livePollingJob = null
        if (wasPolling) {
            _uiState.update { it.copy(isLivePolling = false) }
            if (cancelInFlight) {
                sessionExecutor.cancelCurrent()
            }
        }
    }

    // --- Fault Codes (Mode 03 / Mode 07 / Safety-Gated Mode 04) ---

    fun readFaultCodes() {
        val state = _uiState.value
        if (!state.isConnected || state.isBusy) return
        stopLivePollingInternal(cancelInFlight = true)

        _uiState.update {
            it.copy(
                isBusy = true,
                obdStatusMessage = null,
                obdErrorMessage = null,
            )
        }

        scope.launch {
            try {
                val needReset = _uiState.value.activeMode != SessionMode.STANDARD_OBD
                val cachedVin = _uiState.value.liveObd.vin ?: _uiState.value.faultCodes.vin
                val snapshot = sessionExecutor.execute { cancelFlag ->
                    val client = activeCommandClient
                        ?: throw TransportDisconnectedException("No active command client")
                    val engine = activeObdEngine
                        ?: throw TransportDisconnectedException("No active OBD-II engine")
                    if (needReset) {
                        client.resetSessionBoundary(cancelFlag, warmStart = true, configureEchoOff = false)
                        engine.applyStandardObdFraming(cancelFlag)
                    }
                    engine.readFaultCodes(cancelFlag = cancelFlag, cachedVin = cachedVin)
                }

                _uiState.update { current ->
                    val updatedConn = when (val conn = current.connectionStatus) {
                        is ConnectionStatus.Connected -> {
                            val vc = snapshot.voltageCheck
                            if (vc?.voltageV != null) {
                                conn.copy(batteryVoltage = formatVoltageLabel(vc))
                            } else {
                                conn
                            }
                        }
                        else -> current.connectionStatus
                    }
                    current.copy(
                        connectionStatus = updatedConn,
                        activeMode = SessionMode.STANDARD_OBD,
                        faultCodes = snapshot,
                        liveObd = if (snapshot.vin != null && current.liveObd.vin == null) {
                            current.liveObd.copy(vin = snapshot.vin)
                        } else {
                            current.liveObd
                        },
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: TransportCancelledException) {
                // Cancelled
            } catch (disconnected: TransportDisconnectedException) {
                handleUnexpectedDisconnect(disconnected.message)
                return@launch
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(obdErrorMessage = t.message ?: "Failed to read fault codes")
                }
            } finally {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        logSnapshot = hexLogger.snapshot(),
                    )
                }
            }
        }
    }

    fun requestClearFaultCodesPrompt() {
        val state = _uiState.value
        if (!state.isConnected || state.isBusy) return
        stopLivePollingInternal(cancelInFlight = true)

        _uiState.update {
            it.copy(
                isBusy = true,
                clearDtcDialog = ClearDtcDialogState.CheckingVoltage,
                obdStatusMessage = null,
                obdErrorMessage = null,
            )
        }

        scope.launch {
            try {
                val needReset = _uiState.value.activeMode != SessionMode.STANDARD_OBD
                val cachedVin = _uiState.value.liveObd.vin ?: _uiState.value.faultCodes.vin
                val snapshot = sessionExecutor.execute { cancelFlag ->
                    val client = activeCommandClient
                        ?: throw TransportDisconnectedException("No active command client")
                    val engine = activeObdEngine
                        ?: throw TransportDisconnectedException("No active OBD-II engine")
                    if (needReset) {
                        client.resetSessionBoundary(cancelFlag, warmStart = true, configureEchoOff = false)
                        engine.applyStandardObdFraming(cancelFlag)
                    }
                    engine.readFaultCodes(cancelFlag = cancelFlag, cachedVin = cachedVin)
                }

                val voltageCheck = snapshot.voltageCheck
                    ?: throw IllegalStateException("Voltage check unavailable")

                _uiState.update { current ->
                    current.copy(
                        activeMode = SessionMode.STANDARD_OBD,
                        faultCodes = snapshot,
                        clearDtcDialog = ClearDtcDialogState.Ready(
                            voltageCheck = voltageCheck,
                            storedCount = snapshot.storedDtcs.size,
                            pendingCount = snapshot.pendingDtcs.size,
                        ),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: TransportCancelledException) {
                _uiState.update { it.copy(clearDtcDialog = ClearDtcDialogState.Hidden) }
            } catch (disconnected: TransportDisconnectedException) {
                handleUnexpectedDisconnect(disconnected.message)
                return@launch
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        clearDtcDialog = ClearDtcDialogState.Hidden,
                        obdErrorMessage = t.message ?: "Unable to check battery voltage",
                    )
                }
            } finally {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        logSnapshot = hexLogger.snapshot(),
                    )
                }
            }
        }
    }

    fun dismissClearFaultCodesDialog() {
        if (_uiState.value.clearDtcDialog is ClearDtcDialogState.Clearing) return
        _uiState.update { it.copy(clearDtcDialog = ClearDtcDialogState.Hidden) }
    }

    fun confirmClearFaultCodes(allowMarginalVoltageOverride: Boolean) {
        val state = _uiState.value
        if (!state.isConnected || state.isBusy) return
        stopLivePollingInternal(cancelInFlight = true)

        _uiState.update {
            it.copy(
                isBusy = true,
                clearDtcDialog = ClearDtcDialogState.Clearing,
                obdStatusMessage = null,
                obdErrorMessage = null,
            )
        }

        scope.launch {
            try {
                val cachedVin = _uiState.value.liveObd.vin ?: _uiState.value.faultCodes.vin
                val outcome = sessionExecutor.execute { cancelFlag ->
                    val engine = activeObdEngine
                        ?: throw TransportDisconnectedException("No active OBD-II engine")
                    engine.clearFaultCodes(
                        allowMarginalVoltageOverride = allowMarginalVoltageOverride,
                        cancelFlag = cancelFlag,
                        cachedVin = cachedVin,
                    )
                }

                val updatedBackups = withContext(Dispatchers.IO) {
                    backupManager.listBackups()
                }

                when (outcome) {
                    is ClearDtcOutcome.Cleared -> {
                        appendTranscript(
                            kind = TranscriptEntryKind.SYSTEM,
                            text = "Pre-clear DTC backup saved (${outcome.backup.fileName}) and Mode 04 Clear DTC completed.",
                        )
                        _uiState.update { current ->
                            current.copy(
                                clearDtcDialog = ClearDtcDialogState.Hidden,
                                savedBackups = updatedBackups,
                                faultCodes = current.faultCodes.copy(
                                    storedDtcs = outcome.remainingStoredDtcs,
                                    pendingDtcs = outcome.remainingPendingDtcs,
                                    voltageCheck = outcome.voltageCheck,
                                    lastReadUtc = TIME_SHORT_UTC.format(Instant.now()),
                                ),
                                obdStatusMessage = "Backup saved (${outcome.backup.fileName}) and fault codes cleared.",
                            )
                        }
                    }

                    is ClearDtcOutcome.BlockedByVoltage -> {
                        _uiState.update { current ->
                            current.copy(
                                clearDtcDialog = ClearDtcDialogState.Ready(
                                    voltageCheck = outcome.voltageCheck,
                                    storedCount = current.faultCodes.storedDtcs.size,
                                    pendingCount = current.faultCodes.pendingDtcs.size,
                                ),
                                obdErrorMessage = outcome.voltageCheck.message,
                            )
                        }
                    }

                    is ClearDtcOutcome.OverrideRequired -> {
                        _uiState.update { current ->
                            current.copy(
                                clearDtcDialog = ClearDtcDialogState.Ready(
                                    voltageCheck = outcome.voltageCheck,
                                    storedCount = current.faultCodes.storedDtcs.size,
                                    pendingCount = current.faultCodes.pendingDtcs.size,
                                ),
                            )
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: TransportCancelledException) {
                _uiState.update { it.copy(clearDtcDialog = ClearDtcDialogState.Hidden) }
            } catch (disconnected: TransportDisconnectedException) {
                handleUnexpectedDisconnect(disconnected.message)
                return@launch
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        clearDtcDialog = ClearDtcDialogState.Hidden,
                        obdErrorMessage = t.message ?: "Clear DTC operation failed",
                    )
                }
            } finally {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        logSnapshot = hexLogger.snapshot(),
                    )
                }
            }
        }
    }

    // --- Raw ELM327 Terminal ---

    fun sendTerminalCommand(rawCommand: String) {
        val command = rawCommand.trim()
        if (command.isEmpty()) return
        if (!_uiState.value.isConnected || _uiState.value.isBusy) return
        stopLivePollingInternal(cancelInFlight = true)

        appendTranscript(kind = TranscriptEntryKind.TX, text = "> $command")
        _uiState.update { it.copy(isBusy = true, activeMode = SessionMode.RAW_TERMINAL) }

        scope.launch {
            try {
                val response = sessionExecutor.execute { cancelFlag ->
                    val client = activeCommandClient
                        ?: throw TransportDisconnectedException("No active ELM327 command client")
                    client.sendCommand(command = command, cancelFlag = cancelFlag)
                }
                appendTranscript(
                    kind = TranscriptEntryKind.RX,
                    text = response.ifEmpty { "(empty response)" },
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: TransportCancelledException) {
                appendTranscript(
                    kind = TranscriptEntryKind.SYSTEM,
                    text = "Command cancelled.",
                )
            } catch (disconnected: TransportDisconnectedException) {
                handleUnexpectedDisconnect(disconnected.message)
                return@launch
            } catch (t: Throwable) {
                appendTranscript(
                    kind = TranscriptEntryKind.ERROR,
                    text = t.message ?: "Command failed",
                )
            } finally {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        logSnapshot = hexLogger.snapshot(),
                    )
                }
            }
        }
    }

    fun resetAdapter() {
        if (!_uiState.value.isConnected || _uiState.value.isBusy) return
        stopLivePollingInternal(cancelInFlight = true)

        appendTranscript(kind = TranscriptEntryKind.TX, text = "> ATZ")
        _uiState.update { it.copy(isBusy = true) }

        scope.launch {
            try {
                val banner = sessionExecutor.execute { cancelFlag ->
                    val client = activeCommandClient
                        ?: throw TransportDisconnectedException("No active ELM327 command client")
                    client.resetSessionBoundary(
                        cancelFlag = cancelFlag,
                        warmStart = false,
                        configureEchoOff = false,
                    )
                }
                appendTranscript(kind = TranscriptEntryKind.RX, text = banner)
                appendTranscript(
                    kind = TranscriptEntryKind.SYSTEM,
                    text = "Adapter reset complete (ATZ). Echo restored to default.",
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: TransportCancelledException) {
                appendTranscript(
                    kind = TranscriptEntryKind.SYSTEM,
                    text = "Reset cancelled.",
                )
            } catch (disconnected: TransportDisconnectedException) {
                handleUnexpectedDisconnect(disconnected.message)
                return@launch
            } catch (t: Throwable) {
                appendTranscript(
                    kind = TranscriptEntryKind.ERROR,
                    text = t.message ?: "Reset failed",
                )
            } finally {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        logSnapshot = hexLogger.snapshot(),
                    )
                }
            }
        }
    }

    fun cancelActiveCommand() {
        stopLivePollingInternal(cancelInFlight = true)
        sessionExecutor.cancelCurrent()
    }

    fun disconnect() {
        stopLivePollingInternal(cancelInFlight = true)
        sessionExecutor.cancelCurrent()
        cleanupTransportOnDisconnect()

        appendTranscript(kind = TranscriptEntryKind.SYSTEM, text = "Disconnected.")
        _uiState.update {
            it.copy(
                connectionStatus = ConnectionStatus.Disconnected,
                activeMode = SessionMode.IDLE,
                isBusy = false,
                isLivePolling = false,
                clearDtcDialog = ClearDtcDialogState.Hidden,
                obdStatusMessage = null,
                obdErrorMessage = null,
                logSnapshot = hexLogger.snapshot(),
            )
        }
    }

    fun clearTerminalTranscript() {
        _uiState.update { it.copy(transcript = emptyList()) }
    }

    fun clearLogs() {
        scope.launch(Dispatchers.IO) {
            val updated = hexLogger.clearLogs()
            _uiState.update { it.copy(logSnapshot = updated) }
        }
    }

    private fun handleUnexpectedDisconnect(reason: String?) {
        stopLivePollingInternal(cancelInFlight = false)
        cleanupTransportOnDisconnect()
        val msg = reason ?: "Adapter connection lost"
        appendTranscript(kind = TranscriptEntryKind.ERROR, text = "Disconnected: $msg")
        _uiState.update {
            it.copy(
                connectionStatus = ConnectionStatus.Error(msg),
                activeMode = SessionMode.IDLE,
                isBusy = false,
                isLivePolling = false,
                clearDtcDialog = ClearDtcDialogState.Hidden,
                logSnapshot = hexLogger.snapshot(),
            )
        }
    }

    private fun cleanupTransportOnDisconnect() {
        val transport = activeTransport
        activeTransport = null
        activeCommandClient = null
        activeObdEngine = null
        transport?.disconnect()
    }

    private fun formatVoltageLabel(vc: VoltageCheckResult): String {
        val v = vc.voltageV
        return if (v != null) {
            String.format(Locale.US, "%.2f V (%s)", v, vc.source)
        } else {
            "Unavailable"
        }
    }

    private fun appendTranscript(kind: TranscriptEntryKind, text: String) {
        val entry = TranscriptEntry(
            id = entryIdGenerator.getAndIncrement(),
            timestampUtc = TIME_FORMATTER.format(Instant.now()),
            kind = kind,
            text = text,
        )
        _uiState.update { current ->
            val updated = (current.transcript + entry).takeLast(MAX_TRANSCRIPT_ENTRIES)
            current.copy(transcript = updated)
        }
    }

    companion object {
        private const val MAX_TRANSCRIPT_ENTRIES = 500
        private const val LIVE_POLL_DELAY_MS = 280L
        private val TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneOffset.UTC)
        private val TIME_SHORT_UTC: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC)
    }
}
