package io.github.omareladawy.pyrendiag.obd

import io.github.omareladawy.pyrendiag.transport.ElmCommandClient
import io.github.omareladawy.pyrendiag.transport.RawByteTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class ObdSafetyAndClearDtcTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `tiered battery voltage guard distinguishes uncalibrated ATRV below 6V from real low voltage 6V to 11_19V`() {
        val unreadable = BatteryVoltageGuard.evaluate(null, "ATRV")
        assertEquals(VoltageSafetyTier.BLOCKED_LOW_VOLTAGE, unreadable.tier)
        assertTrue(unreadable.isBlocked)
        assertFalse(unreadable.requiresExplicitOverride)

        val zeroVolts = BatteryVoltageGuard.evaluate(0.0, "ATRV")
        assertEquals(VoltageSafetyTier.BLOCKED_LOW_VOLTAGE, zeroVolts.tier)
        assertTrue(zeroVolts.isBlocked)

        // < 6.0V from ATRV -> UNCALIBRATED_SENSOR amber warning with explicit override
        for (reading in listOf(2.90, 3.35, 5.99)) {
            val uncalibrated = BatteryVoltageGuard.evaluate(reading, "ATRV")
            assertEquals(VoltageSafetyTier.UNCALIBRATED_SENSOR, uncalibrated.tier)
            assertFalse(uncalibrated.isBlocked)
            assertTrue(uncalibrated.requiresExplicitOverride)
        }

        // < 6.0V from PID 0142 (ECU-reported, not ATRV divider) stays hard-blocked
        val lowPid0142 = BatteryVoltageGuard.evaluate(5.50, "PID 0142")
        assertEquals(VoltageSafetyTier.BLOCKED_LOW_VOLTAGE, lowPid0142.tier)
        assertTrue(lowPid0142.isBlocked)
        assertFalse(lowPid0142.requiresExplicitOverride)

        // 6.00V .. 11.19V -> Hard block for both ATRV and PID 0142
        for ((v, src) in listOf(6.00 to "ATRV", 10.80 to "ATRV", 11.19 to "ATRV", 11.19 to "PID 0142")) {
            val criticalLow = BatteryVoltageGuard.evaluate(v, src)
            assertEquals(VoltageSafetyTier.BLOCKED_LOW_VOLTAGE, criticalLow.tier)
            assertTrue(criticalLow.isBlocked)
            assertFalse(criticalLow.requiresExplicitOverride)
        }

        val lowerWarnBoundary = BatteryVoltageGuard.evaluate(11.20, "PID 0142")
        assertEquals(VoltageSafetyTier.WARNING_MARGINAL_VOLTAGE, lowerWarnBoundary.tier)
        assertFalse(lowerWarnBoundary.isBlocked)
        assertTrue(lowerWarnBoundary.requiresExplicitOverride)

        val upperWarnBoundary = BatteryVoltageGuard.evaluate(11.99, "ATRV")
        assertEquals(VoltageSafetyTier.WARNING_MARGINAL_VOLTAGE, upperWarnBoundary.tier)
        assertTrue(upperWarnBoundary.requiresExplicitOverride)

        val safeBoundary = BatteryVoltageGuard.evaluate(12.00, "PID 0142")
        assertEquals(VoltageSafetyTier.NORMAL_SAFE_VOLTAGE, safeBoundary.tier)
        assertFalse(safeBoundary.isBlocked)
        assertFalse(safeBoundary.requiresExplicitOverride)
    }

    @Test
    fun `readBatteryVoltage prefers PID 0142 and falls back to ATRV when 0142 returns NO DATA`() {
        val backupDir = tempFolder.newFolder("backups_fallback")
        val transport = ConfigurableObdTransport(
            pid0142Hex = null, // returns NO DATA
            atrvText = "12.65V",
        )
        transport.connect()
        val engine = ObdEngine(
            client = ElmCommandClient(transport),
            backupManager = PreClearBackupManager(backupDir),
        )
        val result = engine.readBatteryVoltage(AtomicBoolean(false))
        assertEquals("ATRV", result.source)
        assertEquals(12.65, result.voltageV!!, 0.001)
        assertEquals(VoltageSafetyTier.NORMAL_SAFE_VOLTAGE, result.tier)
        transport.disconnect()
    }

    @Test
    fun `clearFaultCodes hard-blocks real low voltage (6_0-11_19V) and never transmits Mode 04`() {
        val backupDir = tempFolder.newFolder("backups_blocked")
        val transport = ConfigurableObdTransport(
            pid0142Hex = null, // fallback to ATRV
            atrvText = "10.8V",
        )
        transport.connect()
        val engine = ObdEngine(
            client = ElmCommandClient(transport),
            backupManager = PreClearBackupManager(backupDir),
        )

        val outcome = engine.clearFaultCodes(
            allowMarginalVoltageOverride = true, // even with override true, 6.0-11.19V must block
            cancelFlag = AtomicBoolean(false),
        )

        assertTrue(outcome is ClearDtcOutcome.BlockedByVoltage)
        assertEquals(
            VoltageSafetyTier.BLOCKED_LOW_VOLTAGE,
            (outcome as ClearDtcOutcome.BlockedByVoltage).voltageCheck.tier,
        )
        assertFalse("Mode 04 must never be sent below 11.2V", transport.mode04Transmitted)
        assertTrue(backupDir.listFiles().orEmpty().isEmpty())
        transport.disconnect()
    }

    @Test
    fun `clearFaultCodes allows explicit override for uncalibrated ATRV below 6V and writes backup BEFORE Mode 04`() {
        val backupDir = tempFolder.newFolder("backups_uncalibrated_atrv")
        var backupFileCountAtMomentOfMode04 = 0

        val transport = ConfigurableObdTransport(
            pid0142Hex = null, // falls back to ATRV
            atrvText = "3.3V",
            onBeforeMode04 = {
                val existing = backupDir.listFiles { f: File ->
                    f.isFile && f.length() > 0L && f.name.endsWith(".json")
                }
                backupFileCountAtMomentOfMode04 = existing?.size ?: 0
            },
        )
        transport.connect()
        val backupManager = PreClearBackupManager(
            backupDir = backupDir,
            clock = { Instant.parse("2026-12-04T02:15:00Z") },
        )
        val engine = ObdEngine(
            client = ElmCommandClient(transport),
            backupManager = backupManager,
        )
        val flag = AtomicBoolean(false)

        // 1. Without explicit override -> OverrideRequired (UNCALIBRATED_SENSOR), Mode 04 NOT sent
        val firstAttempt = engine.clearFaultCodes(
            allowMarginalVoltageOverride = false,
            cancelFlag = flag,
        )
        assertTrue(firstAttempt is ClearDtcOutcome.OverrideRequired)
        assertEquals(
            VoltageSafetyTier.UNCALIBRATED_SENSOR,
            (firstAttempt as ClearDtcOutcome.OverrideRequired).voltageCheck.tier,
        )
        assertFalse(transport.mode04Transmitted)

        // 2. With explicit override -> Pre-clear JSON backup written BEFORE Mode 04 is transmitted
        val secondAttempt = engine.clearFaultCodes(
            allowMarginalVoltageOverride = true,
            cancelFlag = flag,
        )
        assertTrue(secondAttempt is ClearDtcOutcome.Cleared)
        val cleared = secondAttempt as ClearDtcOutcome.Cleared

        assertEquals(
            "Pre-clear backup MUST exist on disk before Mode 04 is transmitted",
            1,
            backupFileCountAtMomentOfMode04,
        )
        assertTrue(transport.mode04Transmitted)
        assertEquals(VoltageSafetyTier.UNCALIBRATED_SENSOR, cleared.voltageCheck.tier)
        assertEquals(3.3, cleared.backup.batteryVoltageV!!, 0.01)
        assertEquals("ATRV", cleared.backup.voltageSource)
        assertEquals(listOf("P0171"), cleared.backup.storedDtcs)
        assertEquals(listOf("P0420"), cleared.backup.pendingDtcs)
        assertTrue(cleared.remainingStoredDtcs.isEmpty())
        assertTrue(cleared.remainingPendingDtcs.isEmpty())

        transport.disconnect()
    }

    @Test
    fun `pollLiveTick discovers Engine PIDs 0104 010F 0111 when TCM replies first to 0100`() {
        val backupDir = tempFolder.newFolder("backups_multi_ecu_poll")
        val transport = ConfigurableObdTransport(
            pid0142Hex = null,
            atrvText = "3.4V",
            pid0100Response = "410088180000\r4100BE3EA813",
        )
        transport.connect()
        val engine = ObdEngine(
            client = ElmCommandClient(transport),
            backupManager = PreClearBackupManager(backupDir),
        )

        val snapshot = engine.pollLiveTick(AtomicBoolean(false))

        assertTrue(0x04 in snapshot.supportedPids)
        assertTrue(0x0F in snapshot.supportedPids)
        assertTrue(0x11 in snapshot.supportedPids)
        assertEquals(850.0, snapshot.rpm!!, 0.01)
        assertEquals(88, snapshot.coolantTempC)
        assertEquals(20.0, snapshot.engineLoadPercent!!, 0.05)
        assertEquals(32, snapshot.intakeAirTempC)
        assertEquals(13.33, snapshot.throttlePercent!!, 0.05)

        transport.disconnect()
    }

    @Test
    fun `clearFaultCodes requires explicit override for 11_2-11_99V and writes backup BEFORE Mode 04`() {
        val backupDir = tempFolder.newFolder("backups_marginal")
        var backupFileCountAtMomentOfMode04 = 0

        val transport = ConfigurableObdTransport(
            pid0142Hex = "41 42 2D 50", // 11600 mV = 11.60 V
            atrvText = "11.6V",
            onBeforeMode04 = {
                val existing = backupDir.listFiles { f: File ->
                    f.isFile && f.length() > 0L && f.name.endsWith(".json")
                }
                backupFileCountAtMomentOfMode04 = existing?.size ?: 0
            },
        )
        transport.connect()
        val backupManager = PreClearBackupManager(
            backupDir = backupDir,
            clock = { Instant.parse("2026-12-04T02:00:00Z") },
        )
        val engine = ObdEngine(
            client = ElmCommandClient(transport),
            backupManager = backupManager,
        )
        val flag = AtomicBoolean(false)

        // 1. Without explicit override -> OverrideRequired, Mode 04 NOT sent
        val firstAttempt = engine.clearFaultCodes(
            allowMarginalVoltageOverride = false,
            cancelFlag = flag,
        )
        assertTrue(firstAttempt is ClearDtcOutcome.OverrideRequired)
        assertFalse(transport.mode04Transmitted)

        // 2. With explicit override -> Pre-clear JSON backup written BEFORE Mode 04 is sent
        val secondAttempt = engine.clearFaultCodes(
            allowMarginalVoltageOverride = true,
            cancelFlag = flag,
        )
        assertTrue(secondAttempt is ClearDtcOutcome.Cleared)
        val cleared = secondAttempt as ClearDtcOutcome.Cleared

        assertEquals(
            "Pre-clear backup MUST exist on disk before Mode 04 is transmitted",
            1,
            backupFileCountAtMomentOfMode04,
        )
        assertTrue(transport.mode04Transmitted)
        assertEquals("10BD2DEM000123456", cleared.backup.vin)
        assertEquals(11.60, cleared.backup.batteryVoltageV!!, 0.01)
        assertEquals(listOf("P0171"), cleared.backup.storedDtcs)
        assertEquals(listOf("P0420"), cleared.backup.pendingDtcs)
        assertTrue(cleared.remainingStoredDtcs.isEmpty())
        assertTrue(cleared.remainingPendingDtcs.isEmpty())

        val listed = backupManager.listBackups()
        assertEquals(1, listed.size)
        assertEquals(cleared.backup.fileName, listed[0].fileName)
        assertEquals(listOf("P0171"), listed[0].storedDtcs)
        assertEquals(listOf("P0420"), listed[0].pendingDtcs)

        transport.disconnect()
    }

    private class ConfigurableObdTransport(
        private val pid0142Hex: String?,
        private val atrvText: String,
        private val pid0100Response: String = "41 00 BE 3E A8 13",
        private val onBeforeMode04: (() -> Unit)? = null,
    ) : RawByteTransport {
        private val rxBuffer = ArrayDeque<Byte>()
        private var cleared = false
        var mode04Transmitted: Boolean = false
            private set

        override var isConnected: Boolean = false
            private set

        override fun connect() {
            isConnected = true
            cleared = false
            mode04Transmitted = false
            rxBuffer.clear()
        }

        override fun disconnect() {
            isConnected = false
            rxBuffer.clear()
        }

        override fun write(bytes: ByteArray) {
            val cmd = String(bytes, StandardCharsets.US_ASCII).trim().uppercase(Locale.ROOT)
            val response = when (cmd) {
                "0100" -> pid0100Response
                "0120" -> "41 20 80 00 00 00"
                "0104" -> "41 04 33"
                "0105" -> "41 05 80"
                "010C" -> "41 0C 0D 48\r41 0C 0D 50"
                "010D" -> "41 0D 00"
                "010F" -> "41 0F 48"
                "0111" -> "41 11 22"
                "0142" -> pid0142Hex ?: "NO DATA"
                "ATRV" -> atrvText
                "03" -> if (cleared) "43 00" else "43 01 01 71"
                "07" -> if (cleared) "47 00" else "47 01 04 20"
                "0902" -> "014\r0: 49 02 01 31 30 42\r1: 44 32 44 45 4D 30 30\r2: 30 31 32 33 34 35 36"
                "04" -> {
                    onBeforeMode04?.invoke()
                    mode04Transmitted = true
                    cleared = true
                    "44"
                }
                else -> "OK"
            }
            val wire = "$response\r>"
            for (b in wire.toByteArray(StandardCharsets.US_ASCII)) {
                rxBuffer.addLast(b)
            }
        }

        override fun read(maxBytes: Int, timeoutMs: Long, cancelFlag: AtomicBoolean): ByteArray {
            val count = minOf(maxBytes, rxBuffer.size)
            val out = ByteArray(count)
            for (i in 0 until count) {
                out[i] = rxBuffer.removeFirst()
            }
            return out
        }

        override fun availableBytes(): Int = rxBuffer.size

        override fun clearInputBuffer() {
            rxBuffer.clear()
        }
    }
}
