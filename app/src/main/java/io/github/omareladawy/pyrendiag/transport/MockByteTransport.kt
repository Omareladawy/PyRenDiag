package io.github.omareladawy.pyrendiag.transport

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Pure JVM [RawByteTransport] simulator for Virtual Demo Mode and deterministic unit testing.
 *
 * Emulates a genuine ELM327 v2.3 byte stream terminated with `'\r'` and `'>'`, tracking echo
 * (`ATE0` / `ATE1`, resetting echo ON after `ATZ` / `ATWS`), linefeed (`ATL0` / `ATL1`), space
 * (`ATS0` / `ATS1`), header (`ATH0` / `ATH1`), and CAN filter/flow-control states alongside
 * realistic SAE J1979 OBD-II responses.
 */
class MockByteTransport(
    private val simulatedLatencyMs: Long = 0L,
    private val varyLiveData: Boolean = false,
) : RawByteTransport {

    private val lock = ReentrantLock()
    private val dataAvailable = lock.newCondition()
    private val txLineBuffer = ByteArrayOutputStream(64)
    private val rxQueue = ArrayDeque<Byte>(256)

    @Volatile
    private var connected: Boolean = false

    var isEchoEnabled: Boolean = true
        private set
    private var linefeedsEnabled: Boolean = false
    private var spacesEnabled: Boolean = true
    private var headersEnabled: Boolean = false
    private var dtcsCleared: Boolean = false
    private var liveTickCounter: Int = 0
    private var lastNonEmptyCommand: String = ""

    override val isConnected: Boolean
        get() = connected

    override fun connect() {
        lock.withLock {
            connected = true
            txLineBuffer.reset()
            rxQueue.clear()
            resetAdapterDefaultsLocked()
            dtcsCleared = false
            liveTickCounter = 0
            lastNonEmptyCommand = ""
            dataAvailable.signalAll()
        }
    }

    override fun disconnect() {
        lock.withLock {
            connected = false
            txLineBuffer.reset()
            rxQueue.clear()
            dataAvailable.signalAll()
        }
    }

    override fun write(bytes: ByteArray) {
        lock.withLock {
            if (!connected) {
                throw TransportDisconnectedException("MockByteTransport is disconnected")
            }
            for (b in bytes) {
                when (b) {
                    '\r'.code.toByte() -> {
                        val rawCmd = txLineBuffer.toString(StandardCharsets.US_ASCII.name())
                        txLineBuffer.reset()
                        handleRawCommandLocked(rawCmd)
                    }
                    '\n'.code.toByte() -> {
                        // Ignore stray LF following CR
                    }
                    else -> {
                        txLineBuffer.write(b.toInt())
                    }
                }
            }
            dataAvailable.signalAll()
        }
    }

    override fun read(maxBytes: Int, timeoutMs: Long, cancelFlag: AtomicBoolean): ByteArray {
        require(maxBytes > 0) { "maxBytes must be > 0" }
        require(timeoutMs >= 0L) { "timeoutMs must be >= 0" }

        if (simulatedLatencyMs > 0L) {
            sleepCooperatively(simulatedLatencyMs, cancelFlag)
        }

        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)

        lock.withLock {
            while (true) {
                if (cancelFlag.get()) {
                    throw TransportCancelledException()
                }
                if (!connected) {
                    throw TransportDisconnectedException("MockByteTransport disconnected during read")
                }
                if (rxQueue.isNotEmpty()) {
                    val count = minOf(maxBytes, rxQueue.size)
                    val result = ByteArray(count)
                    for (i in 0 until count) {
                        result[i] = rxQueue.removeFirst()
                    }
                    return result
                }

                val remainingNanos = deadlineNanos - System.nanoTime()
                if (remainingNanos <= 0L) {
                    return ByteArray(0)
                }
                val sliceNanos = minOf(POLL_SLICE_NANOS, remainingNanos)
                try {
                    dataAvailable.awaitNanos(sliceNanos)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    if (cancelFlag.get()) {
                        throw TransportCancelledException(cause = interrupted)
                    }
                    throw TransportDisconnectedException("Interrupted while reading", interrupted)
                }
            }
        }
    }

    override fun availableBytes(): Int = lock.withLock {
        if (!connected) {
            throw TransportDisconnectedException("MockByteTransport is disconnected")
        }
        rxQueue.size
    }

    override fun clearInputBuffer() {
        lock.withLock {
            if (!connected) {
                throw TransportDisconnectedException("MockByteTransport is disconnected")
            }
            rxQueue.clear()
        }
    }

    private fun sleepCooperatively(durationMs: Long, cancelFlag: AtomicBoolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(durationMs)
        lock.withLock {
            while (true) {
                if (cancelFlag.get()) throw TransportCancelledException()
                if (!connected) throw TransportDisconnectedException()
                val remNanos = deadline - System.nanoTime()
                if (remNanos <= 0L) return
                val sliceNanos = minOf(POLL_SLICE_NANOS, remNanos)
                try {
                    dataAvailable.awaitNanos(sliceNanos)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    if (cancelFlag.get()) throw TransportCancelledException(cause = interrupted)
                    throw TransportDisconnectedException("Interrupted", interrupted)
                }
            }
        }
    }

    private fun resetAdapterDefaultsLocked() {
        isEchoEnabled = true
        linefeedsEnabled = false
        spacesEnabled = true
        headersEnabled = false
    }

    private fun handleRawCommandLocked(rawInput: String) {
        val trimmedInput = rawInput.trim()
        val effectiveInput = if (trimmedInput.isEmpty() && lastNonEmptyCommand.isNotEmpty()) {
            lastNonEmptyCommand
        } else {
            if (trimmedInput.isNotEmpty()) {
                lastNonEmptyCommand = trimmedInput
            }
            trimmedInput
        }

        // Real ELM327 echoes typed bytes using the echo setting active when the command arrives.
        val echoForCurrentCommand = isEchoEnabled
        val eolBeforeCommand = if (linefeedsEnabled) "\r\n" else "\r"

        if (effectiveInput.isEmpty()) {
            enqueueAsciiLocked("${eolBeforeCommand}>")
            return
        }

        val normalized = effectiveInput
            .uppercase(Locale.ROOT)
            .replace(" ", "")

        val responseLines: List<String> = when {
            normalized == "ATZ" || normalized == "ATWS" -> {
                resetAdapterDefaultsLocked()
                listOf(ELM_BANNER)
            }
            normalized == "ATI" -> listOf(ELM_BANNER)
            normalized == "ATE0" -> {
                isEchoEnabled = false
                listOf("OK")
            }
            normalized == "ATE1" -> {
                isEchoEnabled = true
                listOf("OK")
            }
            normalized == "ATL0" -> {
                linefeedsEnabled = false
                listOf("OK")
            }
            normalized == "ATL1" -> {
                linefeedsEnabled = true
                listOf("OK")
            }
            normalized == "ATS0" -> {
                spacesEnabled = false
                listOf("OK")
            }
            normalized == "ATS1" -> {
                spacesEnabled = true
                listOf("OK")
            }
            normalized == "ATH0" -> {
                headersEnabled = false
                listOf("OK")
            }
            normalized == "ATH1" -> {
                headersEnabled = true
                listOf("OK")
            }
            normalized == "ATRV" -> {
                if (varyLiveData) {
                    val mv = 1380 + ((liveTickCounter % 5) - 2) * 2
                    listOf(String.format(Locale.US, "%.2fV", mv / 100.0))
                } else {
                    listOf("13.8V")
                }
            }

            // Clone-check & ISO 15765-4 CAN configuration AT commands
            normalized == "ATAL" -> listOf("OK")
            normalized == "ATD" -> {
                resetAdapterDefaultsLocked()
                listOf("OK")
            }
            normalized == "ATDP" -> listOf("ISO 15765-4 (CAN 11/500)")
            normalized == "ATDPN" -> listOf("6")
            normalized.matches(ATSP_REGEX) -> listOf("OK")
            normalized.matches(ATSH_REGEX) -> listOf("OK")
            normalized.matches(ATFCSH_REGEX) -> listOf("OK")
            normalized.matches(ATFCSD_REGEX) -> listOf("OK")
            normalized.matches(ATFCSM_REGEX) -> listOf("OK")
            normalized.matches(ATCF_REGEX) -> listOf("OK")
            normalized.matches(ATCM_REGEX) -> listOf("OK")
            normalized.matches(ATAT_REGEX) -> listOf("OK")
            normalized.matches(ATST_REGEX) -> listOf("OK")
            normalized.matches(ATCRA_REGEX) -> listOf("OK")

            // SAE J1979 Mode 01 (Current Data)
            normalized == "0100" -> listOf(formatCanSingleFrame("41 00 BE 3E A8 13"))
            normalized == "0120" -> listOf(formatCanSingleFrame("41 20 80 00 00 01"))
            normalized == "0140" -> listOf(formatCanSingleFrame("41 40 40 00 00 00"))
            normalized == "010C" -> {
                if (varyLiveData) {
                    liveTickCounter++
                    val rpmQuarter = (850 * 4) + ((liveTickCounter % 7) - 3) * 44
                    val hi = (rpmQuarter ushr 8) and 0xFF
                    val lo = rpmQuarter and 0xFF
                    listOf(formatCanSingleFrame(String.format(Locale.US, "41 0C %02X %02X", hi, lo)))
                } else {
                    listOf(formatCanSingleFrame("41 0C 0D 48")) // 850 RPM
                }
            }
            normalized == "0105" -> {
                if (varyLiveData) {
                    val tempByte = (88 + 40) + ((liveTickCounter / 2) % 3)
                    listOf(formatCanSingleFrame(String.format(Locale.US, "41 05 %02X", tempByte)))
                } else {
                    listOf(formatCanSingleFrame("41 05 80")) // 88 C
                }
            }
            normalized == "010D" -> {
                if (varyLiveData) {
                    val speed = if (liveTickCounter % 6 >= 3) (liveTickCounter % 5) else 0
                    listOf(formatCanSingleFrame(String.format(Locale.US, "41 0D %02X", speed)))
                } else {
                    listOf(formatCanSingleFrame("41 0D 00")) // 0 km/h
                }
            }
            normalized == "0142" -> {
                if (varyLiveData) {
                    val mv = 13_820 + ((liveTickCounter % 5) - 2) * 15
                    val hi = (mv ushr 8) and 0xFF
                    val lo = mv and 0xFF
                    listOf(formatCanSingleFrame(String.format(Locale.US, "41 42 %02X %02X", hi, lo)))
                } else {
                    listOf(formatCanSingleFrame("41 42 35 FC")) // 13.82 V
                }
            }
            normalized == "0104" -> {
                val loadByte = if (varyLiveData) 48 + ((liveTickCounter * 3) % 14) else 51 // ~20.0%
                listOf(formatCanSingleFrame(String.format(Locale.US, "41 04 %02X", loadByte)))
            }
            normalized == "010F" -> {
                val intakeByte = if (varyLiveData) (32 + 40) + (liveTickCounter % 3) else (32 + 40) // 32 C
                listOf(formatCanSingleFrame(String.format(Locale.US, "41 0F %02X", intakeByte)))
            }
            normalized == "0111" -> {
                val throttleByte = if (varyLiveData) 32 + ((liveTickCounter * 2) % 8) else 34 // ~13.3%
                listOf(formatCanSingleFrame(String.format(Locale.US, "41 11 %02X", throttleByte)))
            }

            // SAE J1979 Mode 03 (Stored DTCs)
            normalized == "03" -> {
                if (dtcsCleared) {
                    listOf(formatCanSingleFrame("43 00"))
                } else {
                    listOf(formatCanSingleFrame("43 01 01 71")) // P0171
                }
            }

            // SAE J1979 Mode 04 (Clear DTCs & Freeze Data)
            normalized == "04" -> {
                dtcsCleared = true
                listOf(formatCanSingleFrame("44"))
            }

            // SAE J1979 Mode 07 (Pending DTCs)
            normalized == "07" -> {
                if (dtcsCleared) {
                    listOf(formatCanSingleFrame("47 00"))
                } else {
                    listOf(formatCanSingleFrame("47 01 04 20")) // P0420
                }
            }

            // SAE J1979 Mode 09 PID 02 (VIN: 10BD2DEM000123456 — 17 neutral ASCII bytes)
            normalized == "0902" -> formatVinResponse()

            else -> listOf("?")
        }

        val eolAfterCommand = if (linefeedsEnabled) "\r\n" else "\r"
        val wireText = buildString {
            if (echoForCurrentCommand) {
                append(rawInput.trim())
                append(eolBeforeCommand)
            }
            for (line in responseLines) {
                append(line)
                append(eolAfterCommand)
            }
            append(eolAfterCommand)
            append('>')
        }
        enqueueAsciiLocked(wireText)
    }

    private fun formatCanSingleFrame(hexBytesWithSpaces: String): String {
        val bytes = hexBytesWithSpaces.split(' ').filter { it.isNotEmpty() }
        val payload = if (spacesEnabled) bytes.joinToString(" ") else bytes.joinToString("")
        return if (headersEnabled) {
            val pci = bytes.size.toString(16).uppercase(Locale.ROOT).padStart(2, '0')
            if (spacesEnabled) "7E8 $pci $payload" else "7E8$pci$payload"
        } else {
            payload
        }
    }

    private fun formatVinResponse(): List<String> {
        // 17-char neutral OBD-II demo VIN: "10BD2DEM000123456"
        // Hex: 31 30 42 44 32 44 45 4D 30 30 30 31 32 33 34 35 36
        return if (headersEnabled) {
            listOf(
                formatHexTokens("7E8 10 14 49 02 01 31 30 42"),
                formatHexTokens("7E8 21 44 32 44 45 4D 30 30"),
                formatHexTokens("7E8 22 30 31 32 33 34 35 36"),
            )
        } else {
            listOf(
                "014",
                "0: " + formatHexTokens("49 02 01 31 30 42"),
                "1: " + formatHexTokens("44 32 44 45 4D 30 30"),
                "2: " + formatHexTokens("30 31 32 33 34 35 36"),
            )
        }
    }

    private fun formatHexTokens(tokens: String): String =
        if (spacesEnabled) tokens else tokens.replace(" ", "")

    private fun enqueueAsciiLocked(text: String) {
        val bytes = text.toByteArray(StandardCharsets.US_ASCII)
        for (b in bytes) {
            rxQueue.addLast(b)
        }
    }

    companion object {
        const val ELM_BANNER: String = "ELM327 v2.3"
        private val POLL_SLICE_NANOS: Long = TimeUnit.MILLISECONDS.toNanos(15L)

        private val ATSP_REGEX = Regex("^ATSPA?[0-9A-C]$")
        private val ATSH_REGEX = Regex("^ATSH([0-9A-F]{3}|[0-9A-F]{6}|[0-9A-F]{8})$")
        private val ATFCSH_REGEX = Regex("^ATFCSH([0-9A-F]{3}|[0-9A-F]{8})$")
        private val ATFCSD_REGEX = Regex("^ATFCSD([0-9A-F]{2}){1,5}$")
        private val ATFCSM_REGEX = Regex("^ATFCSM[0-2]$")
        private val ATCF_REGEX = Regex("^ATCF([0-9A-F]{3}|[0-9A-F]{8})$")
        private val ATCM_REGEX = Regex("^ATCM([0-9A-F]{3}|[0-9A-F]{8})$")
        private val ATAT_REGEX = Regex("^ATAT[0-2]$")
        private val ATST_REGEX = Regex("^ATST[0-9A-F]{2}$")
        private val ATCRA_REGEX = Regex("^ATCRA([0-9A-F]{3}|[0-9A-F]{8})?$")
    }
}
