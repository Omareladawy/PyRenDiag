package io.github.omareladawy.pyrendiag.obd

import io.github.omareladawy.pyrendiag.transport.ElmCommandClient
import io.github.omareladawy.pyrendiag.transport.MockByteTransport
import io.github.omareladawy.pyrendiag.transport.RawByteTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class CloneElmProbeTest {

    @Test
    fun `genuine adapter passes all ISO-TP probe commands and restores standard OBD state via ATD`() {
        val sentCommands = mutableListOf<String>()
        val delegate = MockByteTransport()
        val recordingTransport = object : RawByteTransport by delegate {
            override fun write(bytes: ByteArray) {
                val cmd = String(bytes, StandardCharsets.US_ASCII).trim()
                if (cmd.isNotEmpty()) sentCommands.add(cmd)
                delegate.write(bytes)
            }
        }
        recordingTransport.connect()
        val client = ElmCommandClient(recordingTransport)
        val flag = AtomicBoolean(false)

        client.sendCommand("ATZ", flag)
        client.sendCommand("ATE0", flag)
        sentCommands.clear()

        val result = CloneElmProbe.runProbeAndRestoreStandardObd(client, flag)

        assertEquals(CloneProbeVerdict.FULL_ISO_TP_READY, result.verdict)
        assertTrue(result.isFullIsoTpReady)
        assertEquals(CloneElmProbe.PROBE_COMMANDS, result.supportedCommands)
        assertTrue(result.failedCommands.isEmpty())

        // Verify ATD is sent AFTER the probe commands and BEFORE ATE0, ATL0, ATS0, ATH0, ATSP 0
        val atdIndex = sentCommands.indexOf("ATD")
        val ate0Index = sentCommands.lastIndexOf("ATE0")
        val atsp0Index = sentCommands.lastIndexOf("ATSP 0")
        assertTrue("Expected ATD in $sentCommands", atdIndex >= CloneElmProbe.PROBE_COMMANDS.size)
        assertTrue("Expected ATD before ATE0 ($sentCommands)", atdIndex < ate0Index)
        assertTrue("Expected ATE0 before ATSP 0 ($sentCommands)", ate0Index < atsp0Index)

        recordingTransport.disconnect()
    }

    @Test
    fun `clone adapter failing flow-control commands returns LIMITED_CLONE_WARNING without throwing`() {
        val rejectedFlowControl = setOf("ATFCSH7E0", "ATFCSD300000", "ATFCSM1")
        val cloneTransport = ScriptedElmTransport { cmd ->
            val normalized = cmd.uppercase(Locale.ROOT).replace(" ", "")
            if (normalized in rejectedFlowControl) "?" else "OK"
        }
        cloneTransport.connect()
        val client = ElmCommandClient(cloneTransport)
        val flag = AtomicBoolean(false)

        val result = CloneElmProbe.runProbeAndRestoreStandardObd(client, flag)

        assertEquals(CloneProbeVerdict.LIMITED_CLONE_WARNING, result.verdict)
        assertFalse(result.isFullIsoTpReady)
        assertEquals(
            listOf("ATFCSH 7E0", "ATFCSD 30 00 00", "ATFCSM 1"),
            result.failedCommands,
        )
        assertTrue(result.supportedCommands.contains("ATAL"))
        assertTrue(result.supportedCommands.contains("ATSP 6"))

        // Confirm ATD + standard OBD restore still ran after clone failures
        val tail = cloneTransport.sentCommands.takeLast(6)
        assertEquals(listOf("ATD", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP 0"), tail)
        cloneTransport.disconnect()
    }

    private class ScriptedElmTransport(
        private val responder: (String) -> String,
    ) : RawByteTransport {
        val sentCommands = mutableListOf<String>()
        private val rxBuffer = ArrayDeque<Byte>()
        override var isConnected: Boolean = false
            private set

        override fun connect() {
            isConnected = true
            rxBuffer.clear()
        }

        override fun disconnect() {
            isConnected = false
            rxBuffer.clear()
        }

        override fun write(bytes: ByteArray) {
            val cmd = String(bytes, StandardCharsets.US_ASCII).trim()
            sentCommands.add(cmd)
            val reply = "${responder(cmd)}\r>"
            for (b in reply.toByteArray(StandardCharsets.US_ASCII)) {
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
