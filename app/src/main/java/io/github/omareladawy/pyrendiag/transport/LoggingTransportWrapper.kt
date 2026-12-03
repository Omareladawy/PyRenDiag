package io.github.omareladawy.pyrendiag.transport

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Immutable snapshot of the rotating TX/RX hex logger directory state.
 */
data class HexLogSnapshot(
    val activeFileName: String?,
    val activeFileSizeBytes: Long,
    val totalFileCount: Int,
    val totalSizeBytes: Long,
)

/**
 * Pure JVM rotating TX/RX hex + ASCII frame logger.
 *
 * Maintains up to [maxFiles] rolling files (`elm_txrx_0.log` .. `elm_txrx_{maxFiles-1}.log`)
 * inside [logDir], rotating whenever appending the next entry to `elm_txrx_0.log` would exceed
 * [maxFileBytes] (default: 5 files, 2 MB each).
 */
class RotatingHexLogger(
    val logDir: File,
    val maxFiles: Int = DEFAULT_MAX_FILES,
    val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    private val clock: () -> Instant = { Instant.now() },
    private val onSnapshotChanged: ((HexLogSnapshot) -> Unit)? = null,
) {
    init {
        require(maxFiles >= 1) { "maxFiles must be >= 1" }
        require(maxFileBytes > 0L) { "maxFileBytes must be > 0" }
    }

    private val lock = Any()

    fun logTx(bytes: ByteArray) {
        if (bytes.isNotEmpty()) {
            appendFrame("TX", bytes)
        }
    }

    fun logRx(bytes: ByteArray) {
        if (bytes.isNotEmpty()) {
            appendFrame("RX", bytes)
        }
    }

    fun snapshot(): HexLogSnapshot = synchronized(lock) {
        computeSnapshotLocked()
    }

    fun clearLogs(): HexLogSnapshot = synchronized(lock) {
        for (file in listLogFilesLocked()) {
            file.delete()
        }
        val updated = computeSnapshotLocked()
        onSnapshotChanged?.invoke(updated)
        updated
    }

    private fun appendFrame(direction: String, bytes: ByteArray) {
        val timestamp = UTC_FORMATTER.format(clock())
        val hexPart = bytes.joinToString(" ") { b ->
            val v = b.toInt() and 0xFF
            HEX_CHARS[v ushr 4].toString() + HEX_CHARS[v and 0x0F].toString()
        }
        val asciiPart = buildString(bytes.size) {
            for (b in bytes) {
                val c = b.toInt() and 0xFF
                append(if (c in 0x20..0x7E) c.toChar() else '.')
            }
        }
        val line = "$timestamp | $direction | ${bytes.size.toString().padStart(4)} B | $hexPart | $asciiPart\n"
        val entryBytes = line.toByteArray(StandardCharsets.UTF_8)

        val updatedSnapshot = synchronized(lock) {
            if (!logDir.exists() && !logDir.mkdirs()) {
                return
            }
            val activeFile = logFileForIndex(0)
            if (activeFile.exists() && activeFile.length() > 0L &&
                activeFile.length() + entryBytes.size > maxFileBytes
            ) {
                rotateLocked()
            }
            FileOutputStream(activeFile, true).use { out ->
                out.write(entryBytes)
            }
            computeSnapshotLocked()
        }
        onSnapshotChanged?.invoke(updatedSnapshot)
    }

    private fun rotateLocked() {
        val oldest = logFileForIndex(maxFiles - 1)
        if (oldest.exists()) {
            oldest.delete()
        }
        for (idx in (maxFiles - 2) downTo 0) {
            val src = logFileForIndex(idx)
            if (src.exists()) {
                val dst = logFileForIndex(idx + 1)
                if (dst.exists()) {
                    dst.delete()
                }
                src.renameTo(dst)
            }
        }
    }

    private fun logFileForIndex(index: Int): File = File(logDir, "${FILE_PREFIX}$index$FILE_SUFFIX")

    private fun listLogFilesLocked(): List<File> {
        if (!logDir.exists()) return emptyList()
        return (0 until maxFiles)
            .map { logFileForIndex(it) }
            .filter { it.exists() && it.isFile }
    }

    private fun computeSnapshotLocked(): HexLogSnapshot {
        val files = listLogFilesLocked()
        val activeFile = logFileForIndex(0).takeIf { it.exists() && it.isFile }
        return HexLogSnapshot(
            activeFileName = activeFile?.name,
            activeFileSizeBytes = activeFile?.length() ?: 0L,
            totalFileCount = files.size,
            totalSizeBytes = files.sumOf { it.length() },
        )
    }

    companion object {
        const val DEFAULT_MAX_FILES: Int = 5
        const val DEFAULT_MAX_FILE_BYTES: Long = 2L * 1024L * 1024L
        private const val FILE_PREFIX = "elm_txrx_"
        private const val FILE_SUFFIX = ".log"
        private val HEX_CHARS = "0123456789ABCDEF".toCharArray()
        private val UTC_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
    }
}

/**
 * Transparent [RawByteTransport] decorator that records every raw TX/RX byte chunk to a
 * [RotatingHexLogger].
 */
class LoggingTransportWrapper(
    private val delegate: RawByteTransport,
    val logger: RotatingHexLogger,
) : RawByteTransport {

    constructor(
        delegate: RawByteTransport,
        logDir: File,
        maxFiles: Int = RotatingHexLogger.DEFAULT_MAX_FILES,
        maxFileBytes: Long = RotatingHexLogger.DEFAULT_MAX_FILE_BYTES,
        onSnapshotChanged: ((HexLogSnapshot) -> Unit)? = null,
    ) : this(
        delegate = delegate,
        logger = RotatingHexLogger(
            logDir = logDir,
            maxFiles = maxFiles,
            maxFileBytes = maxFileBytes,
            onSnapshotChanged = onSnapshotChanged,
        ),
    )

    override val isConnected: Boolean
        get() = delegate.isConnected

    override fun connect() {
        delegate.connect()
    }

    override fun disconnect() {
        delegate.disconnect()
    }

    override fun write(bytes: ByteArray) {
        logger.logTx(bytes)
        delegate.write(bytes)
    }

    override fun read(maxBytes: Int, timeoutMs: Long, cancelFlag: AtomicBoolean): ByteArray {
        val bytes = delegate.read(maxBytes, timeoutMs, cancelFlag)
        if (bytes.isNotEmpty()) {
            logger.logRx(bytes)
        }
        return bytes
    }

    override fun availableBytes(): Int = delegate.availableBytes()

    override fun clearInputBuffer() {
        delegate.clearInputBuffer()
    }
}
