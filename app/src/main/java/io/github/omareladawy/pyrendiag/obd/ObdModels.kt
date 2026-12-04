package io.github.omareladawy.pyrendiag.obd

enum class CloneProbeVerdict {
    FULL_ISO_TP_READY,
    LIMITED_CLONE_WARNING,
}

data class CloneProbeResult(
    val verdict: CloneProbeVerdict,
    val supportedCommands: List<String>,
    val failedCommands: List<String>,
    val summary: String,
) {
    val isFullIsoTpReady: Boolean
        get() = verdict == CloneProbeVerdict.FULL_ISO_TP_READY
}

enum class DtcCategory(val prefix: Char, val label: String) {
    POWERTRAIN('P', "Powertrain"),
    CHASSIS('C', "Chassis"),
    BODY('B', "Body"),
    NETWORK('U', "Network / Bus"),
}

data class DtcEntry(
    val code: String,
    val category: DtcCategory,
    val isPending: Boolean,
    val rawHex: String,
)

enum class VoltageSafetyTier {
    BLOCKED_LOW_VOLTAGE,
    UNCALIBRATED_SENSOR,
    WARNING_MARGINAL_VOLTAGE,
    NORMAL_SAFE_VOLTAGE,
}

data class VoltageCheckResult(
    val voltageV: Double?,
    val source: String,
    val tier: VoltageSafetyTier,
    val message: String,
) {
    val isBlocked: Boolean
        get() = tier == VoltageSafetyTier.BLOCKED_LOW_VOLTAGE

    val requiresExplicitOverride: Boolean
        get() = tier == VoltageSafetyTier.WARNING_MARGINAL_VOLTAGE ||
            tier == VoltageSafetyTier.UNCALIBRATED_SENSOR
}

data class LiveObdSnapshot(
    val vin: String? = null,
    val supportedPids: Set<Int> = emptySet(),
    val rpm: Double? = null,
    val coolantTempC: Int? = null,
    val speedKmh: Int? = null,
    val batteryVoltageV: Double? = null,
    val voltageSource: String = "—",
    val engineLoadPercent: Double? = null,
    val intakeAirTempC: Int? = null,
    val throttlePercent: Double? = null,
    val updatedAtUtc: String? = null,
)

data class FaultCodesSnapshot(
    val storedDtcs: List<DtcEntry> = emptyList(),
    val pendingDtcs: List<DtcEntry> = emptyList(),
    val vin: String? = null,
    val voltageCheck: VoltageCheckResult? = null,
    val lastReadUtc: String? = null,
)

data class PreClearBackupRecord(
    val fileName: String,
    val filePath: String,
    val timestampUtc: String,
    val vin: String?,
    val batteryVoltageV: Double?,
    val voltageSource: String,
    val storedDtcs: List<String>,
    val pendingDtcs: List<String>,
    val sizeBytes: Long,
)

sealed interface ClearDtcOutcome {
    data class Cleared(
        val backup: PreClearBackupRecord,
        val remainingStoredDtcs: List<DtcEntry>,
        val remainingPendingDtcs: List<DtcEntry>,
        val voltageCheck: VoltageCheckResult,
    ) : ClearDtcOutcome

    data class BlockedByVoltage(
        val voltageCheck: VoltageCheckResult,
    ) : ClearDtcOutcome

    data class OverrideRequired(
        val voltageCheck: VoltageCheckResult,
    ) : ClearDtcOutcome
}
