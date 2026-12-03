package io.github.omareladawy.pyrendiag.transport

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ASCII command/response client sitting directly above [RawByteTransport].
 *
 * Handles `'\r'` (CR) command termination, reading until the ELM327 `'>'` prompt within a
 * per-command timeout, stripping echoed commands (`ATE1` / `ATE0`) and control characters,
 * cooperative [AtomicBoolean] cancellation, and `ATWS` / `ATZ` mode-switch reset boundaries.
 */
class ElmCommandClient(
    private val transport: RawByteTransport,
    private val defaultTimeoutMs: Long = DEFAULT_COMMAND_TIMEOUT_MS,
) {

    /**
     * Sends a single ASCII ELM327 / OBD-II [command] terminated with `'\r'`, reads until the
     * `'>'` prompt arrives, and returns the cleaned response text.
     */
    @Throws(TransportException::class)
    fun sendCommand(
        command: String,
        cancelFlag: AtomicBoolean,
        timeoutMs: Long = defaultTimeoutMs,
    ): String {
        require(timeoutMs > 0L) { "timeoutMs must be > 0" }
        if (cancelFlag.get()) {
            throw TransportCancelledException()
        }
        if (!transport.isConnected) {
            throw TransportDisconnectedException("Transport is not connected")
        }

        val trimmedCommand = command.trim()
        transport.clearInputBuffer()

        val wireBytes = "$trimmedCommand\r".toByteArray(StandardCharsets.US_ASCII)
        transport.write(wireBytes)

        val rawResponse = readUntilPrompt(
            commandLabel = trimmedCommand,
            timeoutMs = timeoutMs,
            cancelFlag = cancelFlag,
        )
        return stripPromptAndEcho(sentCommand = trimmedCommand, raw = rawResponse)
    }

    /**
     * Enforces an `ATWS` (warm start) or `ATZ` (full reset) session boundary when switching modes
     * over an active connection, followed by standard clean framing (`ATE0`, `ATL0`).
     */
    @Throws(TransportException::class)
    fun resetSessionBoundary(
        cancelFlag: AtomicBoolean,
        warmStart: Boolean = true,
        configureEchoOff: Boolean = false,
        timeoutMs: Long = DEFAULT_RESET_TIMEOUT_MS,
    ): String {
        val resetCommand = if (warmStart) "ATWS" else "ATZ"
        val banner = sendCommand(
            command = resetCommand,
            cancelFlag = cancelFlag,
            timeoutMs = timeoutMs,
        )
        if (configureEchoOff) {
            sendCommand(command = "ATE0", cancelFlag = cancelFlag, timeoutMs = defaultTimeoutMs)
            sendCommand(command = "ATL0", cancelFlag = cancelFlag, timeoutMs = defaultTimeoutMs)
        }
        return banner
    }

    private fun readUntilPrompt(
        commandLabel: String,
        timeoutMs: Long,
        cancelFlag: AtomicBoolean,
    ): String {
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        val buffer = ByteArrayOutputStream(128)

        while (true) {
            if (cancelFlag.get()) {
                throw TransportCancelledException()
            }
            val remainingNanos = deadlineNanos - System.nanoTime()
            if (remainingNanos <= 0L) {
                throw TransportTimeoutException(
                    "Timed out after ${timeoutMs}ms waiting for '>' prompt (command: '$commandLabel')",
                )
            }
            val remainingMs = maxOf(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos))
            val chunk = transport.read(
                maxBytes = READ_CHUNK_SIZE,
                timeoutMs = remainingMs,
                cancelFlag = cancelFlag,
            )
            if (chunk.isEmpty()) {
                if (System.nanoTime() >= deadlineNanos) {
                    throw TransportTimeoutException(
                        "Timed out after ${timeoutMs}ms waiting for '>' prompt (command: '$commandLabel')",
                    )
                }
                continue
            }

            buffer.write(chunk)
            if (chunk.any { it == PROMPT_BYTE }) {
                break
            }
        }

        return buffer.toString(StandardCharsets.ISO_8859_1.name())
    }

    internal fun stripPromptAndEcho(sentCommand: String, raw: String): String {
        val beforePrompt = raw.substringBeforeLast('>')
            .replace("\u0000", "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')

        val nonEmptyLines = beforePrompt
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableList()

        if (sentCommand.isNotEmpty() && nonEmptyLines.isNotEmpty()) {
            val firstLine = nonEmptyLines.first()
            if (firstLine.equals(sentCommand, ignoreCase = true)) {
                nonEmptyLines.removeAt(0)
            } else if (firstLine.startsWith(sentCommand, ignoreCase = true)) {
                // Some clone adapters omit CR between echoed command and response
                val remainder = firstLine.substring(sentCommand.length).trim()
                if (remainder.isEmpty()) {
                    nonEmptyLines.removeAt(0)
                } else {
                    nonEmptyLines[0] = remainder
                }
            }
        }

        return nonEmptyLines.joinToString("\n")
    }

    companion object {
        const val DEFAULT_COMMAND_TIMEOUT_MS: Long = 3_000L
        const val DEFAULT_RESET_TIMEOUT_MS: Long = 5_000L
        private const val READ_CHUNK_SIZE: Int = 256
        private const val PROMPT_BYTE: Byte = '>'.code.toByte()
    }
}
