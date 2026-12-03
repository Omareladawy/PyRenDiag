package io.github.omareladawy.pyrendiag.transport

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

class ElmCommandClientTest {

    @Test
    fun `sendCommand appends CR and assembles chunked bytes until prompt`() {
        val scripted = ScriptedChunkTransport(
            rxChunks = listOf(
                "010".toByteArray(StandardCharsets.US_ASCII),
                "C\r41 0C ".toByteArray(StandardCharsets.US_ASCII),
                "0D 48\r\r>".toByteArray(StandardCharsets.US_ASCII),
            ),
        )
        scripted.connect()
        val client = ElmCommandClient(transport = scripted)

        val response = client.sendCommand("  010C  ", cancelFlag = AtomicBoolean(false))
        assertArrayEquals(
            "010C\r".toByteArray(StandardCharsets.US_ASCII),
            scripted.lastWrittenBytes,
        )
        assertTrue(scripted.clearInputCalled)
        assertEquals("41 0C 0D 48", response)
    }

    @Test
    fun `sendCommand strips echoed commands under ATE1 and preserves clean output under ATE0`() {
        val mock = MockByteTransport()
        mock.connect()
        val client = ElmCommandClient(transport = mock)
        val flag = AtomicBoolean(false)

        // Default after connect is ATE1 (echo ON)
        assertTrue(mock.isEchoEnabled)
        assertEquals("ELM327 v2.3", client.sendCommand("ATI", flag))

        // Switch to ATE0 (echo OFF)
        assertEquals("OK", client.sendCommand("ATE0", flag))
        assertEquals("13.8V", client.sendCommand("ATRV", flag))
        assertEquals("41 0C 0D 48", client.sendCommand("010C", flag))

        // Switch back to ATE1 (echo ON)
        assertEquals("OK", client.sendCommand("ATE1", flag))
        assertEquals("13.8V", client.sendCommand("ATRV", flag))

        mock.disconnect()
    }

    @Test
    fun `sendCommand throws TransportTimeoutException when prompt never arrives`() {
        val noPromptTransport = ScriptedChunkTransport(
            rxChunks = listOf("SEARCHING...\r".toByteArray(StandardCharsets.US_ASCII)),
        )
        noPromptTransport.connect()
        val client = ElmCommandClient(transport = noPromptTransport)

        try {
            client.sendCommand("0100", cancelFlag = AtomicBoolean(false), timeoutMs = 80L)
            fail("Expected TransportTimeoutException")
        } catch (expected: TransportTimeoutException) {
            assertTrue(expected.message!!.contains("0100"))
        }
    }

    @Test
    fun `sendCommand propagates TransportDisconnectedException on stream EOF`() {
        val eofTransport = object : RawByteTransport {
            override var isConnected: Boolean = true
            override fun connect() { isConnected = true }
            override fun disconnect() { isConnected = false }
            override fun write(bytes: ByteArray) = Unit
            override fun read(maxBytes: Int, timeoutMs: Long, cancelFlag: AtomicBoolean): ByteArray {
                isConnected = false
                throw TransportDisconnectedException("Bluetooth RFCOMM stream returned -1 (EOF)")
            }
            override fun availableBytes(): Int = 0
            override fun clearInputBuffer() = Unit
        }
        val client = ElmCommandClient(transport = eofTransport)

        try {
            client.sendCommand("ATI", cancelFlag = AtomicBoolean(false))
            fail("Expected TransportDisconnectedException")
        } catch (expected: TransportDisconnectedException) {
            assertTrue(expected.message!!.contains("EOF"))
        }
    }

    @Test
    fun `resetSessionBoundary sends ATWS or ATZ with cooperative cancelFlag`() {
        val mock = MockByteTransport()
        mock.connect()
        val client = ElmCommandClient(transport = mock)
        val flag = AtomicBoolean(false)

        val warmBanner = client.resetSessionBoundary(
            cancelFlag = flag,
            warmStart = true,
            configureEchoOff = true,
        )
        assertEquals("ELM327 v2.3", warmBanner)

        // Pre-cancelled flag must fail immediately
        val cancelledFlag = AtomicBoolean(true)
        try {
            client.resetSessionBoundary(cancelFlag = cancelledFlag, warmStart = false)
            fail("Expected TransportCancelledException")
        } catch (expected: TransportCancelledException) {
            // Expected
        }
        mock.disconnect()
    }

    private class ScriptedChunkTransport(
        rxChunks: List<ByteArray>,
    ) : RawByteTransport {
        private val chunks = ArrayDeque(rxChunks)
        override var isConnected: Boolean = false
        var lastWrittenBytes: ByteArray = ByteArray(0)
        var clearInputCalled: Boolean = false

        override fun connect() {
            isConnected = true
        }

        override fun disconnect() {
            isConnected = false
        }

        override fun write(bytes: ByteArray) {
            if (!isConnected) throw TransportDisconnectedException()
            lastWrittenBytes = bytes.copyOf()
        }

        override fun read(maxBytes: Int, timeoutMs: Long, cancelFlag: AtomicBoolean): ByteArray {
            if (cancelFlag.get()) throw TransportCancelledException()
            if (!isConnected) throw TransportDisconnectedException()
            if (chunks.isNotEmpty()) {
                return chunks.removeFirst()
            }
            Thread.sleep(minOf(timeoutMs, 25L))
            return ByteArray(0)
        }

        override fun availableBytes(): Int = chunks.sumOf { it.size }

        override fun clearInputBuffer() {
            clearInputCalled = true
        }
    }
}
