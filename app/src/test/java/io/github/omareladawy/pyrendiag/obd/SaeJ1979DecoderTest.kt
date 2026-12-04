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

    @Test
    fun `merges supported PID bitmasks across multiple ECUs via bitwise OR regardless of reply order`() {
        // TCM-like subset: PIDs 0x01, 0x05, 0x0C, 0x0D (0x88 0x18 0x00 0x00 -> 4 PIDs, missing 0x04, 0x0F, 0x11, 0x20)
        // Engine-like set: 41 00 BE 3E A8 13 (includes 0x04, 0x05, 0x0C, 0x0D, 0x0F, 0x11, 0x20)
        val tcmFirstAth0 = """
            410088180000
            4100BE3EA813
        """.trimIndent()
        val engineFirstAth0 = """
            41 00 BE 3E A8 13
            41 00 88 18 00 00
        """.trimIndent()
        val tcmFirstAth1 = """
            7E9 06 41 00 88 18 00 00
            7E8 06 41 00 BE 3E A8 13
        """.trimIndent()

        // Also test disjoint PIDs unique to TCM (e.g., PID 0x08 -> bit 0 of byte 0 = 0x01) + Engine (0xBE 3E A8 13)
        val disjointUnion = SaeJ1979Decoder.decodeSupportedPids(
            """
                41 00 01 00 00 00
                41 00 BE 3E A8 13
            """.trimIndent(),
            basePid = 0x00,
        )
        assertTrue(0x08 in disjointUnion)
        assertTrue(0x04 in disjointUnion)
        assertTrue(0x0F in disjointUnion)
        assertTrue(0x11 in disjointUnion)
        assertTrue(0x20 in disjointUnion)

        val expectedUnion = SaeJ1979Decoder.decodeSupportedPids("41 00 BE 3E A8 13", basePid = 0x00)
        assertEquals(expectedUnion, SaeJ1979Decoder.decodeSupportedPids(tcmFirstAth0, basePid = 0x00))
        assertEquals(expectedUnion, SaeJ1979Decoder.decodeSupportedPids(engineFirstAth0, basePid = 0x00))
        assertEquals(expectedUnion, SaeJ1979Decoder.decodeSupportedPids(tcmFirstAth1, basePid = 0x00))

        // Verify 0120 and 0140 multi-ECU bitmask union with non-zero basePid
        val block20Union = SaeJ1979Decoder.decodeSupportedPids(
            """
                41 20 80 00 00 00
                41 20 00 00 00 01
            """.trimIndent(),
            basePid = 0x20,
        )
        assertEquals(setOf(0x21, 0x40), block20Union)

        val block40Union = SaeJ1979Decoder.decodeSupportedPids(
            """
                41 40 40 00 00 00
                41 40 00 00 80 00
            """.trimIndent(),
            basePid = 0x40,
        )
        assertEquals(setOf(0x42, 0x51), block40Union)
    }

    @Test
    fun `handles multi-ECU Mode 01 scalar PIDs and combines deduplicated Mode 03 and Mode 07 DTCs`() {
        // Multi-ECU Mode 01 0C: takes first valid matching ECU response
        val multiEcuRpm = """
            41 0C 0D 48
            41 0C 0D 50
        """.trimIndent()
        assertEquals(850.0, SaeJ1979Decoder.decodeRpm(multiEcuRpm)!!, 0.01)

        // First ECU replies negative (7F 01 12), second ECU replies valid 41 0C
        val negativeThenValid = """
            7E9 03 7F 01 12
            7E8 04 41 0C 0D 48
        """.trimIndent()
        assertEquals(850.0, SaeJ1979Decoder.decodeRpm(negativeThenValid)!!, 0.01)

        // Multi-ECU Mode 03 single-frame CAN: combine + deduplicate across Engine and TCM
        val multiEcuSingleFrameDtcs = """
            43 02 01 71 04 20
            43 02 01 71 07 00
        """.trimIndent()
        assertEquals(
            listOf("P0171", "P0420", "P0700"),
            SaeJ1979Decoder.decodeStoredDtcs(multiEcuSingleFrameDtcs).map { it.code },
        )

        // One ECU clean (43 00) + second ECU with fault + trailing non-zero padding bytes beyond count
        val cleanAndFaultedWithPadding = """
            43 00
            43 01 07 00 55 55
        """.trimIndent()
        assertEquals(
            listOf("P0700"),
            SaeJ1979Decoder.decodeStoredDtcs(cleanAndFaultedWithPadding).map { it.code },
        )

        // Mixed ATH0 ISO-TP multi-frame (Engine, count=3 with AA padding) + single-frame (TCM, count=1)
        val mixedAth0MultiAndSingle = """
            0: 43 03 01 71 04 20
            1: 03 01 AA AA AA AA AA
            43 01 07 00
        """.trimIndent()
        assertEquals(
            listOf("P0171", "P0420", "P0301", "P0700"),
            SaeJ1979Decoder.decodeStoredDtcs(mixedAth0MultiAndSingle).map { it.code },
        )

        // Interleaved ATH1 ISO-TP multi-frame (7E8) + single-frame (7E9) for Mode 07 pending DTCs
        val mixedAth1Pending = """
            7E8 10 08 47 03 01 71 04 20
            7E9 04 47 01 07 00 55 55 55
            7E8 21 01 71 AA AA AA AA AA
        """.trimIndent()
        assertEquals(
            listOf("P0171", "P0420", "P0700"),
            SaeJ1979Decoder.decodePendingDtcs(mixedAth1Pending).map { it.code },
        )
    }
}
