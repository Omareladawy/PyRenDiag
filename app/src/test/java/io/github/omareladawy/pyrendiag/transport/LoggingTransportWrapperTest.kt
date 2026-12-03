package io.github.omareladawy.pyrendiag.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

class LoggingTransportWrapperTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `logger creates log directory and formats UTC TX and RX hex plus ASCII preview`() {
        val logDir = File(tempFolder.root, "logs")
        val fixedInstant = Instant.parse("2026-12-04T01:30:00.125Z")
        val logger = RotatingHexLogger(
            logDir = logDir,
            clock = { fixedInstant },
        )
        val mock = MockByteTransport()
        val wrapper = LoggingTransportWrapper(delegate = mock, logger = logger)

        wrapper.connect()
        wrapper.write("ATZ\r".toByteArray(StandardCharsets.US_ASCII))
        val rx = wrapper.read(maxBytes = 128, timeoutMs = 500L, cancelFlag = AtomicBoolean(false))
        assertTrue(rx.isNotEmpty())

        val snapshot = logger.snapshot()
        assertEquals("elm_txrx_0.log", snapshot.activeFileName)
        assertEquals(1, snapshot.totalFileCount)
        assertTrue(snapshot.activeFileSizeBytes > 0L)

        val logContent = File(logDir, "elm_txrx_0.log").readText(StandardCharsets.UTF_8)
        val lines = logContent.lines().filter { it.isNotBlank() }
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("2026-12-04T01:30:00.125Z | TX |"))
        assertTrue(lines[0].contains("| 41 54 5A 0D | ATZ."))
        assertTrue(lines[1].startsWith("2026-12-04T01:30:00.125Z | RX |"))
        assertTrue(lines[1].contains("ELM327 v2.3"))

        wrapper.disconnect()
    }

    @Test
    fun `logger enforces max 5 files and per-file size rollover bounds`() {
        val logDir = File(tempFolder.root, "rollover_logs")
        val maxFileBytes = 240L
        val maxFiles = 5
        var latestCallbackSnapshot: HexLogSnapshot? = null

        val logger = RotatingHexLogger(
            logDir = logDir,
            maxFiles = maxFiles,
            maxFileBytes = maxFileBytes,
            onSnapshotChanged = { latestCallbackSnapshot = it },
        )

        val payload = "010C\r".toByteArray(StandardCharsets.US_ASCII)
        repeat(40) {
            logger.logTx(payload)
        }

        val filesOnDisk = logDir.listFiles()?.filter { it.isFile } ?: emptyList()
        assertEquals(maxFiles, filesOnDisk.size)
        for (file in filesOnDisk) {
            assertTrue(
                "Expected ${file.name} (${file.length()} B) <= $maxFileBytes B",
                file.length() <= maxFileBytes,
            )
        }

        val snapshot = logger.snapshot()
        assertNotNull(latestCallbackSnapshot)
        assertEquals(snapshot, latestCallbackSnapshot)
        assertEquals(maxFiles, snapshot.totalFileCount)
        assertTrue(snapshot.totalSizeBytes <= maxFiles * maxFileBytes)

        val cleared = logger.clearLogs()
        assertNull(cleared.activeFileName)
        assertEquals(0L, cleared.activeFileSizeBytes)
        assertEquals(0, cleared.totalFileCount)
        assertEquals(0L, cleared.totalSizeBytes)
        assertTrue((logDir.listFiles()?.filter { it.isFile } ?: emptyList()).isEmpty())
    }
}
