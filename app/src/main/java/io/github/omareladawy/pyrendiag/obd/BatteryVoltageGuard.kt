package io.github.omareladawy.pyrendiag.obd

import java.util.Locale

/**
 * Tiered vehicle battery supply voltage safety guard for Mode 04 (Clear DTCs).
 *
 * - Unreadable (`null` / `<= 0 V`): Hard block.
 * - `< 6.0 V` from `ATRV`: Uncalibrated adapter voltage divider warning requiring explicit user override.
 * - `6.0 V .. 11.19 V` (or `< 11.2 V` from `PID 0142`): Hard block.
 * - `11.2 V .. 11.99 V`: Prominent marginal voltage warning requiring explicit user override.
 * - `>= 12.0 V`: Safe normal confirmation.
 */
object BatteryVoltageGuard {

    const val UNCALIBRATED_SENSOR_BELOW_V: Double = 6.0
    const val HARD_BLOCK_BELOW_V: Double = 11.2
    const val SAFE_THRESHOLD_V: Double = 12.0

    fun evaluate(
        voltageV: Double?,
        source: String,
    ): VoltageCheckResult {
        if (voltageV == null || !voltageV.isFinite() || voltageV <= 0.0) {
            return VoltageCheckResult(
                voltageV = null,
                source = source,
                tier = VoltageSafetyTier.BLOCKED_LOW_VOLTAGE,
                message = "Unable to verify vehicle battery voltage. Clearing fault codes is blocked until a valid supply reading (>= 11.20 V) is available.",
            )
        }

        val formatted = String.format(Locale.US, "%.2f V", voltageV)
        val isAtrvSource = source.equals("ATRV", ignoreCase = true)
        return when {
            voltageV < UNCALIBRATED_SENSOR_BELOW_V && isAtrvSource -> VoltageCheckResult(
                voltageV = voltageV,
                source = source,
                tier = VoltageSafetyTier.UNCALIBRATED_SENSOR,
                message = "Adapter ATRV reported $formatted (below 6.00 V), which indicates an uncalibrated adapter voltage sensor rather than actual 12 V vehicle battery voltage. Verify your battery is healthy (ignition ON or engine idling) and confirm explicit override before clearing DTCs.",
            )

            voltageV < HARD_BLOCK_BELOW_V -> VoltageCheckResult(
                voltageV = voltageV,
                source = source,
                tier = VoltageSafetyTier.BLOCKED_LOW_VOLTAGE,
                message = "Battery voltage is critically low ($formatted via $source). Clearing DTCs is hard-blocked below 11.20 V to protect vehicle control modules.",
            )

            voltageV < SAFE_THRESHOLD_V -> VoltageCheckResult(
                voltageV = voltageV,
                source = source,
                tier = VoltageSafetyTier.WARNING_MARGINAL_VOLTAGE,
                message = "Battery voltage is marginal ($formatted via $source, below 12.00 V). Connect a charger or confirm explicit override before clearing DTCs.",
            )

            else -> VoltageCheckResult(
                voltageV = voltageV,
                source = source,
                tier = VoltageSafetyTier.NORMAL_SAFE_VOLTAGE,
                message = "Battery supply voltage is healthy ($formatted via $source).",
            )
        }
    }
}
