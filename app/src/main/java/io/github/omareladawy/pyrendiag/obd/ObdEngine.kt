package io.github.omareladawy.pyrendiag.obd

import io.github.omareladawy.pyrendiag.transport.ElmCommandClient
import io.github.omareladawy.pyrendiag.transport.TransportCancelledException
import io.github.omareladawy.pyrendiag.transport.TransportDisconnectedException
import io.github.omareladawy.pyrendiag.transport.TransportException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure Kotlin/JVM Standard SAE J1979 OBD-II coordinator over [ElmCommandClient].
 *
 * Enforces adapter framing (`ATZ`, `ATE0`, `ATL0`, `ATS0`, `ATH0`, `ATSP 0`), non-blocking clone
 * ELM327 detection, discrete single-tick live PID reads, Mode 03/07 DTC decoding, tiered battery
 * voltage safety checks (`0142` preferred with `ATRV` fallback), and mandatory pre-clear DTC
 * snapshot persistence prior to Mode `04`.
 */
class ObdEngine(
    private val client: ElmCommandClient,
    private val backupManager: PreClearBackupManager,
    private val clock: () -> Instant = { Instant.now() },
) {

    /**
     * Runs the standard ELM327 initialization sequence (`ATZ`, `ATE0`, `ATL0`, `ATS0`, `ATH0`,
     * `ATSP 0`) and returns the adapter reset banner.
     */
    @Throws(TransportException::class)
    fun initializeAdapter(cancelFlag: AtomicBoolean): String {
        val banner = client.sendCommand(
            command = "ATZ",
            cancelFlag = cancelFlag,
            timeoutMs = ElmCommandClient.DEFAULT_RESET_TIMEOUT_MS,
        )
        applyStandardObdFraming(cancelFlag)
        return banner
    }

    /**
     * Re-applies clean standard OBD-II framing (`ATE0`, `ATL0`, `ATS0`, `ATH0`, `ATSP 0`) after
     * `ATZ` or `ATWS`.
     */
    @Throws(TransportException::class)
    fun applyStandardObdFraming(cancelFlag: AtomicBoolean) {
        client.sendCommand("ATE0", cancelFlag)
        client.sendCommand("ATL0", cancelFlag)
        client.sendCommand("ATS0", cancelFlag)
        client.sendCommand("ATH0", cancelFlag)
        client.sendCommand("ATSP 0", cancelFlag)
    }

    /**
     * Runs the clone ELM327 compatibility probe and restores standard OBD-II state (`ATD` ->
     * `ATE0`, `ATL0`, `ATS0`, `ATH0`, `ATSP 0`).
     */
    @Throws(TransportException::class)
    fun runCloneProbe(cancelFlag: AtomicBoolean): CloneProbeResult =
        CloneElmProbe.runProbeAndRestoreStandardObd(client, cancelFlag)

    /**
     * Reads battery supply voltage, preferring SAE J1979 Mode `01 42` (Control Module Voltage)
     * and falling back to ELM327 `ATRV` if `0142` is unsupported or returns `NO DATA`.
     */
    @Throws(TransportException::class)
    fun readBatteryVoltage(cancelFlag: AtomicBoolean): VoltageCheckResult {
        val cmvRaw = querySafe("0142", cancelFlag)
        val cmv = cmvRaw?.let { SaeJ1979Decoder.decodeControlModuleVoltageV(it) }
        if (cmv != null && cmv > 0.5) {
            return BatteryVoltageGuard.evaluate(voltageV = cmv, source = "PID 0142")
        }

        val atrvRaw = querySafe("ATRV", cancelFlag)
        val atrv = atrvRaw?.let { SaeJ1979Decoder.decodeAtRvVoltageV(it) }
        return BatteryVoltageGuard.evaluate(voltageV = atrv, source = "ATRV")
    }

    @Throws(TransportException::class)
    fun readVin(cancelFlag: AtomicBoolean): String? {
        val raw = querySafe("0902", cancelFlag, timeoutMs = VIN_TIMEOUT_MS) ?: return null
        return SaeJ1979Decoder.decodeVin(raw)
    }

    @Throws(TransportException::class)
    fun readSupportedPids(cancelFlag: AtomicBoolean): Set<Int> {
        val pids = linkedSetOf<Int>()
        val raw00 = querySafe("0100", cancelFlag, timeoutMs = PROTOCOL_SEARCH_TIMEOUT_MS)
            ?: return emptySet()
        val block00 = SaeJ1979Decoder.decodeSupportedPids(raw00, basePid = 0x00)
        pids.addAll(block00)

        if (0x20 in block00) {
            val raw20 = querySafe("0120", cancelFlag)
            if (raw20 != null) {
                val block20 = SaeJ1979Decoder.decodeSupportedPids(raw20, basePid = 0x20)
                pids.addAll(block20)
                if (0x40 in block20) {
                    val raw40 = querySafe("0140", cancelFlag)
                    if (raw40 != null) {
                        pids.addAll(SaeJ1979Decoder.decodeSupportedPids(raw40, basePid = 0x40))
                    }
                }
            }
        }
        return pids
    }

    /**
     * Executes a single discrete live OBD-II polling tick (never loops internally).
     */
    @Throws(TransportException::class)
    fun pollLiveTick(
        cancelFlag: AtomicBoolean,
        cachedVin: String? = null,
        cachedSupportedPids: Set<Int> = emptySet(),
    ): LiveObdSnapshot {
        checkCancelled(cancelFlag)
        val supportedPids = cachedSupportedPids.ifEmpty { readSupportedPids(cancelFlag) }
        val vin = cachedVin ?: readVin(cancelFlag)

        fun shouldQuery(pid: Int): Boolean = supportedPids.isEmpty() || pid in supportedPids

        val rpm = if (shouldQuery(0x0C)) {
            querySafe("010C", cancelFlag)?.let(SaeJ1979Decoder::decodeRpm)
        } else {
            null
        }
        val coolant = if (shouldQuery(0x05)) {
            querySafe("0105", cancelFlag)?.let(SaeJ1979Decoder::decodeCoolantTempC)
        } else {
            null
        }
        val speed = if (shouldQuery(0x0D)) {
            querySafe("010D", cancelFlag)?.let(SaeJ1979Decoder::decodeSpeedKmh)
        } else {
            null
        }
        val voltageResult = readBatteryVoltage(cancelFlag)
        val load = if (shouldQuery(0x04)) {
            querySafe("0104", cancelFlag)?.let(SaeJ1979Decoder::decodeEngineLoadPercent)
        } else {
            null
        }
        val intakeTemp = if (shouldQuery(0x0F)) {
            querySafe("010F", cancelFlag)?.let(SaeJ1979Decoder::decodeIntakeAirTempC)
        } else {
            null
        }
        val throttle = if (shouldQuery(0x11)) {
            querySafe("0111", cancelFlag)?.let(SaeJ1979Decoder::decodeThrottlePercent)
        } else {
            null
        }

        return LiveObdSnapshot(
            vin = vin,
            supportedPids = supportedPids,
            rpm = rpm,
            coolantTempC = coolant,
            speedKmh = speed,
            batteryVoltageV = voltageResult.voltageV,
            voltageSource = voltageResult.source,
            engineLoadPercent = load,
            intakeAirTempC = intakeTemp,
            throttlePercent = throttle,
            updatedAtUtc = TIME_UTC_FORMATTER.format(clock()),
        )
    }

    /**
     * Reads Stored (Mode `03`) and Pending (Mode `07`) DTCs along with VIN and current voltage.
     */
    @Throws(TransportException::class)
    fun readFaultCodes(
        cancelFlag: AtomicBoolean,
        cachedVin: String? = null,
    ): FaultCodesSnapshot {
        checkCancelled(cancelFlag)
        val storedRaw = querySafe("03", cancelFlag, timeoutMs = PROTOCOL_SEARCH_TIMEOUT_MS).orEmpty()
        val pendingRaw = querySafe("07", cancelFlag, timeoutMs = PROTOCOL_SEARCH_TIMEOUT_MS).orEmpty()
        val vin = cachedVin ?: readVin(cancelFlag)
        val voltageCheck = readBatteryVoltage(cancelFlag)

        return FaultCodesSnapshot(
            storedDtcs = SaeJ1979Decoder.decodeStoredDtcs(storedRaw),
            pendingDtcs = SaeJ1979Decoder.decodePendingDtcs(pendingRaw),
            vin = vin,
            voltageCheck = voltageCheck,
            lastReadUtc = TIME_UTC_FORMATTER.format(clock()),
        )
    }

    /**
     * Clears DTCs (Mode `04`) strictly gated by:
     * 1. Tiered battery voltage check (`< 11.2V` hard-blocked; `11.2–11.99V` requires explicit override).
     * 2. Automatic Pre-Clear DTC Snapshot Backup saved to `filesDir/backups/` BEFORE `04` is sent.
     */
    @Throws(TransportException::class)
    fun clearFaultCodes(
        allowMarginalVoltageOverride: Boolean,
        cancelFlag: AtomicBoolean,
        cachedVin: String? = null,
    ): ClearDtcOutcome {
        checkCancelled(cancelFlag)
        val voltageCheck = readBatteryVoltage(cancelFlag)
        if (voltageCheck.isBlocked) {
            return ClearDtcOutcome.BlockedByVoltage(voltageCheck)
        }
        if (voltageCheck.requiresExplicitOverride && !allowMarginalVoltageOverride) {
            return ClearDtcOutcome.OverrideRequired(voltageCheck)
        }

        // Snapshot current VIN + Stored (03) + Pending (07) DTCs BEFORE sending Mode 04
        val storedBefore = querySafe("03", cancelFlag, timeoutMs = PROTOCOL_SEARCH_TIMEOUT_MS)
            ?.let(SaeJ1979Decoder::decodeStoredDtcs)
            .orEmpty()
        val pendingBefore = querySafe("07", cancelFlag, timeoutMs = PROTOCOL_SEARCH_TIMEOUT_MS)
            ?.let(SaeJ1979Decoder::decodePendingDtcs)
            .orEmpty()
        val vin = cachedVin ?: readVin(cancelFlag)

        val backupRecord = try {
            backupManager.createSnapshot(
                vin = vin,
                batteryVoltageV = voltageCheck.voltageV,
                voltageSource = voltageCheck.source,
                storedDtcs = storedBefore,
                pendingDtcs = pendingBefore,
            )
        } catch (ioe: Exception) {
            throw TransportException(
                "Aborted Clear DTC: failed to write pre-clear backup (${ioe.message})",
                ioe,
            )
        }

        checkCancelled(cancelFlag)
        val clearResponse = client.sendCommand(
            command = "04",
            cancelFlag = cancelFlag,
            timeoutMs = PROTOCOL_SEARCH_TIMEOUT_MS,
        )
        if (!SaeJ1979Decoder.isMode04Confirmed(clearResponse)) {
            throw TransportException("Adapter did not confirm Mode 04 Clear DTC (response: '$clearResponse')")
        }

        val storedAfter = querySafe("03", cancelFlag)?.let(SaeJ1979Decoder::decodeStoredDtcs).orEmpty()
        val pendingAfter = querySafe("07", cancelFlag)?.let(SaeJ1979Decoder::decodePendingDtcs).orEmpty()

        return ClearDtcOutcome.Cleared(
            backup = backupRecord,
            remainingStoredDtcs = storedAfter,
            remainingPendingDtcs = pendingAfter,
            voltageCheck = voltageCheck,
        )
    }

    private fun querySafe(
        command: String,
        cancelFlag: AtomicBoolean,
        timeoutMs: Long = ElmCommandClient.DEFAULT_COMMAND_TIMEOUT_MS,
    ): String? {
        checkCancelled(cancelFlag)
        return try {
            client.sendCommand(command = command, cancelFlag = cancelFlag, timeoutMs = timeoutMs)
        } catch (cancelled: TransportCancelledException) {
            throw cancelled
        } catch (disconnected: TransportDisconnectedException) {
            throw disconnected
        } catch (_: TransportException) {
            null
        }
    }

    private fun checkCancelled(cancelFlag: AtomicBoolean) {
        if (cancelFlag.get()) {
            throw TransportCancelledException()
        }
    }

    companion object {
        private const val PROTOCOL_SEARCH_TIMEOUT_MS: Long = 5_000L
        private const val VIN_TIMEOUT_MS: Long = 5_000L
        private val TIME_UTC_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC)
    }
}
