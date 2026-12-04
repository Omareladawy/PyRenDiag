package io.github.omareladawy.pyrendiag.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

class MockByteTransportTest {

    @Test
    fun `mock transport obeys strict RawByteTransport partial-read timeout and cancel contract`() {
        val mock = MockByteTransport()
        mock.connect()
        val flag = AtomicBoolean(false)

        // Empty read times out and returns 0-byte array without throwing
        val empty = mock.read(maxBytes = 64, timeoutMs = 30L, cancelFlag = flag)
        assertEquals(0, empty.size)

        // Write ATI -> fewer bytes than 1024; read(1024) must return immediately without blocking
        mock.write("ATI\r".toByteArray(StandardCharsets.US_ASCII))
        assertTrue(mock.availableBytes() > 0)
        val firstSlice = mock.read(maxBytes = 4, timeoutMs = 1_000L, cancelFlag = flag)
        assertEquals(4, firstSlice.size)
        val remainder = mock.read(maxBytes = 1024, timeoutMs = 1_000L, cancelFlag = flag)
        assertTrue(remainder.isNotEmpty())
        assertTrue(remainder.last() == '>'.code.toByte())

        // Cancelled flag throws TransportCancelledException
        try {
            mock.read(maxBytes = 16, timeoutMs = 100L, cancelFlag = AtomicBoolean(true))
            fail("Expected TransportCancelledException")
        } catch (expected: TransportCancelledException) {
            // Expected
        }

        // Disconnected read throws TransportDisconnectedException
        mock.disconnect()
        try {
            mock.read(maxBytes = 16, timeoutMs = 100L, cancelFlag = flag)
            fail("Expected TransportDisconnectedException")
        } catch (expected: TransportDisconnectedException) {
            // Expected
        }
    }

    @Test
    fun `echo state toggles with ATE0 and ATE1 and resets ON after ATZ and ATWS`() {
        val mock = MockByteTransport()
        mock.connect()
        val flag = AtomicBoolean(false)

        assertTrue(mock.isEchoEnabled)

        // Disable echo via ATE0
        sendRaw(mock, "ATE0", flag)
        assertFalse(mock.isEchoEnabled)

        val rawWithoutEcho = sendRaw(mock, "ATI", flag)
        assertFalse("Expected no ATI echo in '$rawWithoutEcho'", rawWithoutEcho.startsWith("ATI"))
        assertTrue(rawWithoutEcho.endsWith(">"))

        // ATZ must restore echo ON
        sendRaw(mock, "ATZ", flag)
        assertTrue(mock.isEchoEnabled)
        val rawAfterAtz = sendRaw(mock, "ATI", flag)
        assertTrue("Expected ATI echo after ATZ in '$rawAfterAtz'", rawAfterAtz.startsWith("ATI\r"))

        // Disable echo again, then verify ATWS also restores echo ON
        sendRaw(mock, "ATE0", flag)
        assertFalse(mock.isEchoEnabled)
        sendRaw(mock, "ATWS", flag)
        assertTrue(mock.isEchoEnabled)

        mock.disconnect()
    }

    @Test
    fun `responds realistically to all required AT, SAE J1979 OBD-II, and clone-probe commands`() {
        val mock = MockByteTransport()
        mock.connect()
        val client = ElmCommandClient(transport = mock)
        val flag = AtomicBoolean(false)

        assertEquals("ELM327 v2.3", client.sendCommand("ATZ", flag))
        assertEquals("ELM327 v2.3", client.sendCommand("ATWS", flag))
        assertEquals("ELM327 v2.3", client.sendCommand("ATI", flag))
        assertEquals("OK", client.sendCommand("ATE0", flag))
        assertEquals("OK", client.sendCommand("ATL0", flag))
        assertEquals("OK", client.sendCommand("ATS0", flag))
        assertEquals("OK", client.sendCommand("ATH0", flag))
        assertEquals("OK", client.sendCommand("ATS1", flag)) // re-enable spaces for readable assertions
        assertEquals("OK", client.sendCommand("ATE1", flag))
        assertEquals("OK", client.sendCommand("ATE0", flag))
        assertEquals("13.8V", client.sendCommand("ATRV", flag))

        // SAE J1979 Mode 01
        assertEquals("41 00 BE 3E A8 13", client.sendCommand("0100", flag))
        assertEquals("41 0C 0D 48", client.sendCommand("010C", flag))
        assertEquals("41 05 80", client.sendCommand("0105", flag))
        assertEquals("41 0D 00", client.sendCommand("010D", flag))
        assertEquals("41 42 35 FC", client.sendCommand("0142", flag))
        assertEquals("41 04 33", client.sendCommand("0104", flag))
        assertEquals("41 0F 48", client.sendCommand("010F", flag))
        assertEquals("41 11 22", client.sendCommand("0111", flag))

        // Modes 03, 07, 04, and post-clear verification (survives ATWS mid-session, resets on new connect)
        assertEquals("43 01 01 71", client.sendCommand("03", flag))
        assertEquals("47 01 04 20", client.sendCommand("07", flag))
        assertEquals("44", client.sendCommand("04", flag))
        assertEquals("43 00", client.sendCommand("03", flag))
        assertEquals("47 00", client.sendCommand("07", flag))
        client.sendCommand("ATWS", flag)
        client.sendCommand("ATE0", flag)
        assertEquals("43 00", client.sendCommand("03", flag))

        // Mode 09 PID 02 (VIN)
        val vinResponse = client.sendCommand("0902", flag)
        assertTrue(vinResponse.contains("49 02 01"))
        assertTrue(vinResponse.lines().size >= 3)

        // Clone-check AT commands
        assertEquals("OK", client.sendCommand("ATAL", flag))
        assertEquals("OK", client.sendCommand("ATSP 6", flag))
        assertEquals("OK", client.sendCommand("ATSH 7E0", flag))
        assertEquals("OK", client.sendCommand("ATFCSH 7E0", flag))
        assertEquals("OK", client.sendCommand("ATFCSD 300000", flag))
        assertEquals("OK", client.sendCommand("ATFCSM 1", flag))
        assertEquals("OK", client.sendCommand("ATCF 7E8", flag))
        assertEquals("OK", client.sendCommand("ATCM 7FF", flag))

        mock.disconnect()

        // Fresh Demo session restores sample DTCs
        mock.connect()
        client.sendCommand("ATE0", flag)
        assertEquals("43 01 01 71", client.sendCommand("03", flag))
        mock.disconnect()
    }

    @Test
    fun `varyLiveData mode produces moving live PID ticks for Virtual Demo Mode`() {
        val mock = MockByteTransport(varyLiveData = true)
        mock.connect()
        val client = ElmCommandClient(transport = mock)
        val flag = AtomicBoolean(false)
        client.sendCommand("ATE0", flag)

        val rpmResponses = (1..4).map { client.sendCommand("010C", flag) }.toSet()
        assertTrue("Expected varying RPM frames across ticks, got $rpmResponses", rpmResponses.size > 1)
        mock.disconnect()
    }

    private fun sendRaw(
        transport: MockByteTransport,
        command: String,
        cancelFlag: AtomicBoolean,
    ): String {
        transport.write("$command\r".toByteArray(StandardCharsets.US_ASCII))
        val out = StringBuilder()
        while (!out.endsWith(">")) {
            val bytes = transport.read(maxBytes = 128, timeoutMs = 500L, cancelFlag = cancelFlag)
            if (bytes.isEmpty()) fail("Timed out reading raw response for $command")
            out.append(String(bytes, StandardCharsets.US_ASCII))
        }
        return out.toString()
    }
}
