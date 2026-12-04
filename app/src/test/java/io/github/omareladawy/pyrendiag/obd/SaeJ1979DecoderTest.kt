package io.github.omareladawy.pyrendiag.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SaeJ1979DecoderTest {

    @Test
    fun `decodes Mode 01 live PIDs with spaces, ATS0 compact hex, and ATH1 CAN headers`() {
        // Supported PIDs bitmask: 41 00 BE 3E A8 13
        val supported = SaeJ1979Decoder.decodeSupportedPids("41 00 BE 3E A8 13")
        assertTrue(0x04 in supported)
        assertTrue(0x05 in supported)
        assertTrue(0x0C in supported)
        assertTrue(0x0D in supported)
        assertTrue(0x0F in supported)
        assertTrue(0x11 in supported)
        assertTrue(0x20 in supported)

        // 010C RPM: ((0x0D * 256) + 0x48) / 4 = 3400 / 4 = 850.0 RPM
        assertEquals(850.0, SaeJ1979Decoder.decodeRpm("41 0C 0D 48")!!, 0.01)
        assertEquals(2150.5, SaeJ1979Decoder.decodeRpm("410C219A")!!, 0.01)
        assertEquals(850.0, SaeJ1979Decoder.decodeRpm("7E8 04 41 0C 0D 48")!!, 0.01)

        // 0105 Coolant Temp: A - 40 (0x80 -> 88 C, 0x1E -> -10 C)
        assertEquals(88, SaeJ1979Decoder.decodeCoolantTempC("41 05 80"))
        assertEquals(-10, SaeJ1979Decoder.decodeCoolantTempC("41051E"))

        // 010D Speed km/h
        assertEquals(0, SaeJ1979Decoder.decodeSpeedKmh("41 0D 00"))
        assertEquals(112, SaeJ1979Decoder.decodeSpeedKmh("410D70"))

        // 0142 Control Module Voltage & ATRV fallback
        assertEquals(13.82, SaeJ1979Decoder.decodeControlModuleVoltageV("41 42 35 FC")!!, 0.001)
        assertEquals(12.45, SaeJ1979Decoder.decodeAtRvVoltageV("12.45V")!!, 0.001)
        assertEquals(13.8, SaeJ1979Decoder.decodeAtRvVoltageV("13.8 V")!!, 0.001)

        // 0104 Engine Load %, 010F Intake Air Temp C, 0111 Throttle %
        assertEquals(20.0, SaeJ1979Decoder.decodeEngineLoadPercent("41 04 33")!!, 0.05)
        assertEquals(32, SaeJ1979Decoder.decodeIntakeAirTempC("41 0F 48"))
        assertEquals(13.33, SaeJ1979Decoder.decodeThrottlePercent("41 11 22")!!, 0.05)

        // Negative / NO DATA responses return null safely
        assertNull(SaeJ1979Decoder.decodeRpm("NO DATA"))
        assertNull(SaeJ1979Decoder.decodeControlModuleVoltageV("7F 01 12"))
    }

    @Test
    fun `decodes Mode 09 PID 02 multi-frame VIN in both ATH0 and ATH1 formats`() {
        val ath0Vin = """
            014
            0: 49 02 01 31 30 42
            1: 44 32 44 45 4D 30 30
            2: 30 31 32 33 34 35 36
        """.trimIndent()
        assertEquals("10BD2DEM000123456", SaeJ1979Decoder.decodeVin(ath0Vin))

        val ath0Compact = "014\r0:490201313042\r1:443244454D3030\r2:30313233343536"
        assertEquals("10BD2DEM000123456", SaeJ1979Decoder.decodeVin(ath0Compact))

        val ath1Vin = """
            7E8 10 14 49 02 01 31 30 42
            7E8 21 44 32 44 45 4D 30 30
            7E8 22 30 31 32 33 34 35 36
        """.trimIndent()
        assertEquals("10BD2DEM000123456", SaeJ1979Decoder.decodeVin(ath1Vin))
    }

    @Test
    fun `decodes ISO 15765-4 CAN Mode 03 and Mode 07 DTCs with leading count byte`() {
        // Zero codes on CAN
        assertTrue(SaeJ1979Decoder.decodeStoredDtcs("43 00").isEmpty())
        assertTrue(SaeJ1979Decoder.decodePendingDtcs("47 00").isEmpty())
        assertTrue(SaeJ1979Decoder.decodeStoredDtcs("4300").isEmpty())

        // Single CAN stored DTC: 43 <count=01> 01 71 -> P0171 (NOT P0101)
        val storedSingle = SaeJ1979Decoder.decodeStoredDtcs("43 01 01 71")
        assertEquals(1, storedSingle.size)
        assertEquals("P0171", storedSingle[0].code)
        assertEquals(DtcCategory.POWERTRAIN, storedSingle[0].category)
        assertEquals(false, storedSingle[0].isPending)

        // Single CAN pending DTC with ATH1 header & trailing CAN frame zero padding
        val pendingAth1 = SaeJ1979Decoder.decodePendingDtcs("7E8 04 47 01 04 20 00 00 00")
        assertEquals(1, pendingAth1.size)
        assertEquals("P0420", pendingAth1[0].code)
        assertTrue(pendingAth1[0].isPending)

        // Multi-frame ISO-TP CAN response covering P, C, B, U categories (count = 4, total len = 0x0A = 10 bytes)
        val multiFrameCan = """
            00A
            0: 43 04 01 71 43 00
            1: 81 23 C1 00 00 00 00
        """.trimIndent()
        val multiDecoded = SaeJ1979Decoder.decodeStoredDtcs(multiFrameCan)
        assertEquals(
            listOf("P0171", "C0300", "B0123", "U0100"),
            multiDecoded.map { it.code },
        )
        assertEquals(
            listOf(
                DtcCategory.POWERTRAIN,
                DtcCategory.CHASSIS,
                DtcCategory.BODY,
                DtcCategory.NETWORK,
            ),
            multiDecoded.map { it.category },
        )

        // Multi-frame ISO-TP CAN without 3-hex length prefix (padded 2nd frame)
        val multiFrameNoLen = """
            0: 43 03 03 01 41 20
            1: D0 15 00 00 00 00 00
        """.trimIndent()
        assertEquals(
            listOf("P0301", "C0120", "U1015"),
            SaeJ1979Decoder.decodeStoredDtcs(multiFrameNoLen).map { it.code },
        )
    }

    @Test
    fun `decodes legacy no-count-byte Mode 03 and Mode 07 responses`() {
        // Legacy ISO 9141-2 / KWP2000 / SAE J1850 6-byte DTC payload (no count byte)
        val legacySingle = SaeJ1979Decoder.decodeStoredDtcs("43 01 71 00 00 00 00")
        assertEquals(listOf("P0171"), legacySingle.map { it.code })

        val legacyMultiLine = """
            43 01 71 04 20 81 05
            43 C1 00 00 00 00 00
        """.trimIndent()
        val decoded = SaeJ1979Decoder.decodeStoredDtcs(legacyMultiLine)
        assertNotNull(decoded)
        assertEquals(listOf("P0171", "P0420", "B0105", "U0100"), decoded.map { it.code })
    }
}
