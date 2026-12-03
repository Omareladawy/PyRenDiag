package io.github.omareladawy.pyrendiag.di

import android.content.Context
import io.github.omareladawy.pyrendiag.transport.ElmCommandClient
import io.github.omareladawy.pyrendiag.transport.ElmSessionExecutor
import io.github.omareladawy.pyrendiag.transport.HexLogSnapshot
import io.github.omareladawy.pyrendiag.transport.LoggingTransportWrapper
import io.github.omareladawy.pyrendiag.transport.MockByteTransport
import io.github.omareladawy.pyrendiag.transport.RawByteTransport
import io.github.omareladawy.pyrendiag.transport.RotatingHexLogger
import io.github.omareladawy.pyrendiag.transport.TransportCancelledException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong

enum class SessionMode {
    IDLE,
    RAW_TERMINAL,
    STANDARD_OBD,
}

sealed interface ConnectionStatus {
    data object Disconnected : ConnectionStatus
    data object Connecting : ConnectionStatus
    data class ConnectedVirtualDemo(
        val adapterBanner: String,
        val batteryVoltage: String,
    ) : ConnectionStatus
    data class Error(val message: String) : ConnectionStatus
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
    val activeMode: SessionMode = SessionMode.IDLE,
    val isBusy: Boolean = false,
    val logSnapshot: HexLogSnapshot = HexLogSnapshot(
        activeFileName = null,
        activeFileSizeBytes = 0L,
        totalFileCount = 0,
        totalSizeBytes = 0L,
    ),
    val transcript: List<TranscriptEntry> = emptyList(),
) {
    val isConnected: Boolean
        get() = connectionStatus is ConnectionStatus.ConnectedVirtualDemo
}

/**
 * Application-scoped dependency container surviving configuration changes.
 *
 * Owns the dedicated [ElmSessionExecutor], [RotatingHexLogger], active [RawByteTransport] +
 * [ElmCommandClient], and reactive [StateFlow] session state consumed by Compose screens.
 */
class AppContainer(appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val entryIdGenerator = AtomicLong(1L)

    val sessionExecutor = ElmSessionExecutor()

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

    init {
        _uiState.update { it.copy(logSnapshot = hexLogger.snapshot()) }
    }

    fun startVirtualDemo() {
        if (_uiState.value.isBusy || _uiState.value.isConnected) return

        _uiState.update {
            it.copy(
                connectionStatus = ConnectionStatus.Connecting,
                isBusy = true,
            )
        }

        scope.launch {
            try {
                val (banner, voltage) = sessionExecutor.execute { cancelFlag ->
                    activeTransport?.disconnect()

                    val mock = MockByteTransport(simulatedLatencyMs = 20L)
                    val wrapped = LoggingTransportWrapper(
                        delegate = mock,
                        logger = hexLogger,
                    )
                    wrapped.connect()

                    val client = ElmCommandClient(transport = wrapped)
                    activeTransport = wrapped
                    activeCommandClient = client

                    val resetBanner = client.sendCommand("ATZ", cancelFlag)
                    client.sendCommand("ATE0", cancelFlag)
                    client.sendCommand("ATL0", cancelFlag)
                    val detectedVoltage = client.sendCommand("ATRV", cancelFlag)
                    resetBanner to detectedVoltage
                }

                _uiState.update { state ->
                    state.copy(
                        connectionStatus = ConnectionStatus.ConnectedVirtualDemo(
                            adapterBanner = banner,
                            batteryVoltage = voltage,
                        ),
                        activeMode = SessionMode.IDLE,
                        isBusy = false,
                        logSnapshot = hexLogger.snapshot(),
                    )
                }
                appendTranscript(
                    kind = TranscriptEntryKind.SYSTEM,
                    text = "Connected to Virtual Demo Mode ($banner, $voltage).",
                )
            } catch (cancelled: TransportCancelledException) {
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
                            t.message ?: "Failed to initialize Virtual Demo session",
                        ),
                        activeMode = SessionMode.IDLE,
                        isBusy = false,
                    )
                }
            }
        }
    }

    fun enterMode(targetMode: SessionMode) {
        val currentState = _uiState.value
        if (!currentState.isConnected) return
        val previousMode = currentState.activeMode
        if (previousMode == targetMode) return

        if (previousMode == SessionMode.IDLE) {
            _uiState.update { it.copy(activeMode = targetMode) }
            return
        }

        // Enforce ATWS session reset boundary when switching between active diagnostic modes
        _uiState.update { it.copy(isBusy = true, activeMode = targetMode) }
        scope.launch {
            try {
                val banner = sessionExecutor.execute { cancelFlag ->
                    val client = activeCommandClient ?: return@execute null
                    client.resetSessionBoundary(
                        cancelFlag = cancelFlag,
                        warmStart = true,
                        configureEchoOff = targetMode != SessionMode.RAW_TERMINAL,
                    )
                }
                if (banner != null) {
                    appendTranscript(
                        kind = TranscriptEntryKind.SYSTEM,
                        text = "Session boundary reset (ATWS -> $banner) for $targetMode.",
                    )
                }
            } catch (t: Throwable) {
                appendTranscript(
                    kind = TranscriptEntryKind.ERROR,
                    text = "Mode reset error: ${t.message ?: t::class.simpleName}",
                )
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    fun sendTerminalCommand(rawCommand: String) {
        val command = rawCommand.trim()
        if (command.isEmpty()) return
        if (!_uiState.value.isConnected || _uiState.value.isBusy) return

        appendTranscript(kind = TranscriptEntryKind.TX, text = "> $command")
        _uiState.update { it.copy(isBusy = true, activeMode = SessionMode.RAW_TERMINAL) }

        scope.launch {
            try {
                val response = sessionExecutor.execute { cancelFlag ->
                    val client = activeCommandClient
                        ?: throw IllegalStateException("No active ELM327 command client")
                    client.sendCommand(command = command, cancelFlag = cancelFlag)
                }
                appendTranscript(
                    kind = TranscriptEntryKind.RX,
                    text = response.ifEmpty { "(empty response)" },
                )
            } catch (cancelled: TransportCancelledException) {
                appendTranscript(
                    kind = TranscriptEntryKind.SYSTEM,
                    text = "Command cancelled.",
                )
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

        appendTranscript(kind = TranscriptEntryKind.TX, text = "> ATZ")
        _uiState.update { it.copy(isBusy = true) }

        scope.launch {
            try {
                val banner = sessionExecutor.execute { cancelFlag ->
                    val client = activeCommandClient
                        ?: throw IllegalStateException("No active ELM327 command client")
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
        sessionExecutor.cancelCurrent()
    }

    fun disconnect() {
        sessionExecutor.cancelCurrent()
        val transportToClose = activeTransport
        activeTransport = null
        activeCommandClient = null
        transportToClose?.disconnect()

        appendTranscript(kind = TranscriptEntryKind.SYSTEM, text = "Disconnected.")
        _uiState.update {
            it.copy(
                connectionStatus = ConnectionStatus.Disconnected,
                activeMode = SessionMode.IDLE,
                isBusy = false,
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

    private fun cleanupTransportOnDisconnect() {
        val transport = activeTransport
        activeTransport = null
        activeCommandClient = null
        transport?.disconnect()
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
        private val TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneOffset.UTC)
    }
}
