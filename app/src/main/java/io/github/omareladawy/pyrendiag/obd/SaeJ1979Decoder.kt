package io.github.omareladawy.pyrendiag.obd

import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure Kotlin/JVM SAE J1979 (OBD-II) response decoder.
 *
 * Handles standard ELM327 framing variations (`ATS0` / `ATS1`, `ATH0` / `ATH1`), ISO 15765-4
 * CAN single-frame & ISO-TP multi-frame reassembly (`014` + `0: ...` / `1: ...` as well as
 * `7E8 10 ...` / `7E8 21 ...`), and both CAN count-prefixed and legacy no-count-byte DTC frames.
 */
object SaeJ1979Decoder {

    private class ParsedMessage(
        val bytes: IntArray,
        val isIsoTpMultiFrame: Boolean,
    )

    // --- Mode 01 Live PIDs ---

    /**
     * Decodes a 32-bit PID support bitmask (`0100`, `0120`, `0140`), returning the bitwise-OR union
     * of supported PID numbers across ALL responding ECUs (e.g., Engine + TCM).
     */
    fun decodeSupportedPids(raw: String, basePid: Int = 0x00): Set<Int> {
        val payloads = findAllMode01Payloads(raw, expectedPid = basePid, minDataBytes = 4)
        if (payloads.isEmpty()) return emptySet()

        val mergedMask = IntArray(4)
        for (bytes in payloads) {
            for (byteIndex in 0 until 4) {
                mergedMask[byteIndex] = mergedMask[byteIndex] or (bytes[byteIndex] and 0xFF)
            }
        }

        val result = linkedSetOf<Int>()
        for (byteIndex in 0 until 4) {
            val value = mergedMask[byteIndex]
            for (bit in 7 downTo 0) {
                if ((value and (1 shl bit)) != 0) {
                    val pidOffset = (byteIndex * 8) + (8 - bit)
                    result.add(basePid + pidOffset)
                }
            }
        }
        return result
    }

    /** Mode `01 0C` — Engine RPM: `((A * 256) + B) / 4.0`. */
    fun decodeRpm(raw: String): Double? {
        val data = findMode01Payload(raw, expectedPid = 0x0C, minDataBytes = 2) ?: return null
        return ((data[0] * 256) + data[1]) / 4.0
    }

    /** Mode `01 05` — Engine Coolant Temperature (°C): `A - 40`. */
    fun decodeCoolantTempC(raw: String): Int? {
        val data = findMode01Payload(raw, expectedPid = 0x05, minDataBytes = 1) ?: return null
        return data[0] - 40
    }

    /** Mode `01 0D` — Vehicle Speed (km/h): `A`. */
    fun decodeSpeedKmh(raw: String): Int? {
        val data = findMode01Payload(raw, expectedPid = 0x0D, minDataBytes = 1) ?: return null
        return data[0]
    }

    /** Mode `01 42` — Control Module Voltage (V): `((A * 256) + B) / 1000.0`. */
    fun decodeControlModuleVoltageV(raw: String): Double? {
        val data = findMode01Payload(raw, expectedPid = 0x42, minDataBytes = 2) ?: return null
        return ((data[0] * 256) + data[1]) / 1000.0
    }

    /** Fallback ELM327 `ATRV` battery voltage parser (e.g., `"13.8V"` or `"12.45 V"`). */
    fun decodeAtRvVoltageV(raw: String): Double? {
        val match = ATRV_VOLTAGE_REGEX.find(raw) ?: return null
        return match.groupValues[1].toDoubleOrNull()
    }

    /** Mode `01 04` — Calculated Engine Load (%): `A * 100.0 / 255.0`. */
    fun decodeEngineLoadPercent(raw: String): Double? {
        val data = findMode01Payload(raw, expectedPid = 0x04, minDataBytes = 1) ?: return null
        return (data[0] * 100.0) / 255.0
    }

    /** Mode `01 0F` — Intake Air Temperature (°C): `A - 40`. */
    fun decodeIntakeAirTempC(raw: String): Int? {
        val data = findMode01Payload(raw, expectedPid = 0x0F, minDataBytes = 1) ?: return null
        return data[0] - 40
    }

    /** Mode `01 11` — Throttle Position (%): `A * 100.0 / 255.0`. */
    fun decodeThrottlePercent(raw: String): Double? {
        val data = findMode01Payload(raw, expectedPid = 0x11, minDataBytes = 1) ?: return null
        return (data[0] * 100.0) / 255.0
    }

    // --- Mode 03 & Mode 07 Diagnostic Trouble Codes ---

    /** Mode `03` (`0x43`) — Stored Diagnostic Trouble Codes. */
    fun decodeStoredDtcs(raw: String): List<DtcEntry> =
        decodeDtcsForService(raw = raw, expectedResponseSid = 0x43, isPending = false)

    /** Mode `07` (`0x47`) — Pending Diagnostic Trouble Codes. */
    fun decodePendingDtcs(raw: String): List<DtcEntry> =
        decodeDtcsForService(raw = raw, expectedResponseSid = 0x47, isPending = true)

    private fun decodeDtcsForService(
        raw: String,
        expectedResponseSid: Int,
        isPending: Boolean,
    ): List<DtcEntry> {
        if (isNegativeOrNoData(raw)) return emptyList()
        val messages = extractServicePayloads(raw)
        if (messages.isEmpty()) return emptyList()

        val collected = LinkedHashMap<String, DtcEntry>()
        for (msg in messages) {
            val bytes = msg.bytes
            val sidIndex = bytes.indexOfFirst { it == expectedResponseSid }
            if (sidIndex < 0) continue
            val afterSid = bytes.copyOfRange(sidIndex + 1, bytes.size)
            if (afterSid.isEmpty()) continue

            // ISO 15765-4 CAN includes a leading 1-byte DTC count immediately after 0x43 / 0x47:
            // - Always present on ISO-TP multi-frame CAN responses (`0: 43 <count> ...`)
            // - Present on single-frame CAN responses (`43 00`, `43 01 01 71`, `43 02 01 71 04 20`),
            //   where `afterSid.size` is odd (`1 + 2 * N`).
            // Legacy SAE J1850 / ISO 9141-2 / KWP2000 responses omit the count byte and carry
            // an even number of DTC bytes (`43 01 71 00 00 00 00` -> 6 bytes after 0x43).
            val hasCanCountByte = msg.isIsoTpMultiFrame || (afterSid.size % 2 == 1)

            val pairStartIndex: Int
            val maxPairsToRead: Int
            if (hasCanCountByte) {
                val reportedCount = afterSid[0] and 0xFF
                if (reportedCount == 0) continue
                pairStartIndex = 1
                val availablePairs = (afterSid.size - 1) / 2
                maxPairsToRead = minOf(reportedCount, availablePairs)
            } else {
                pairStartIndex = 0
                maxPairsToRead = afterSid.size / 2
            }

            for (pairIdx in 0 until maxPairsToRead) {
                val hi = afterSid[pairStartIndex + (pairIdx * 2)]
                val lo = afterSid[pairStartIndex + (pairIdx * 2) + 1]
                if (hi == 0x00 && lo == 0x00) {
                    continue
                }
                val dtc = decodeTwoByteDtc(hi = hi, lo = lo, isPending = isPending)
                collected.putIfAbsent(dtc.code, dtc)
            }
        }
        return collected.values.toList()
    }

    internal fun decodeTwoByteDtc(hi: Int, lo: Int, isPending: Boolean): DtcEntry {
        val category = when ((hi ushr 6) and 0x03) {
            0 -> DtcCategory.POWERTRAIN
            1 -> DtcCategory.CHASSIS
            2 -> DtcCategory.BODY
            else -> DtcCategory.NETWORK
        }
        val secondDigit = (hi ushr 4) and 0x03
        val thirdHex = HEX_UPPER[hi and 0x0F]
        val fourthHex = HEX_UPPER[(lo ushr 4) and 0x0F]
        val fifthHex = HEX_UPPER[lo and 0x0F]

        val code = "${category.prefix}$secondDigit$thirdHex$fourthHex$fifthHex"
        val rawHex = String.format(Locale.US, "%02X%02X", hi and 0xFF, lo and 0xFF)
        return DtcEntry(
            code = code,
            category = category,
            isPending = isPending,
            rawHex = rawHex,
        )
    }

    // --- Mode 04 Clear Confirmation ---

    fun isMode04Confirmed(raw: String): Boolean {
        if (isNegativeOrNoData(raw)) return false
        val messages = extractServicePayloads(raw)
        return messages.any { msg -> msg.bytes.isNotEmpty() && msg.bytes[0] == 0x44 }
    }

    // --- Mode 09 PID 02 VIN ---

    /**
     * Decodes a 17-character ASCII Vehicle Identification Number from Mode `09 02` (`49 02 ...`)
     * single- or ISO-TP multi-frame responses.
     */
    fun decodeVin(raw: String): String? {
        if (isNegativeOrNoData(raw)) return null
        val messages = extractServicePayloads(raw)
        if (messages.isEmpty()) return null

        val asciiBytes = ArrayList<Byte>(20)
        for (msg in messages) {
            val bytes = msg.bytes
            var idx = 0
            while (idx + 1 < bytes.size) {
                if (bytes[idx] == 0x49 && bytes[idx + 1] == 0x02) {
                    // Skip 49 02 and the 1-byte message-count / item-index field (typically 0x01)
                    val dataStart = if (idx + 2 < bytes.size && bytes[idx + 2] in 0x00..0x05) {
                        idx + 3
                    } else {
                        idx + 2
                    }
                    for (k in dataStart until bytes.size) {
                        val b = bytes[k]
                        if (b in 0x20..0x7E) {
                            asciiBytes.add(b.toByte())
                        }
                    }
                    break
                }
                idx++
            }
            if (asciiBytes.isNotEmpty()) break
        }

        if (asciiBytes.isEmpty()) return null
        val fullAscii = String(asciiBytes.toByteArray(), StandardCharsets.US_ASCII).trim()
        return if (fullAscii.length >= 17) {
            fullAscii.take(17)
        } else {
            fullAscii.takeIf { it.isNotEmpty() }
        }
    }

    // --- Frame Extraction & ISO-TP Reassembly ---

    private fun findMode01Payload(
        raw: String,
        expectedPid: Int,
        minDataBytes: Int,
    ): IntArray? = findAllMode01Payloads(raw, expectedPid, minDataBytes).firstOrNull()

    private fun findAllMode01Payloads(
        raw: String,
        expectedPid: Int,
        minDataBytes: Int,
    ): List<IntArray> {
        if (isNegativeOrNoData(raw)) return emptyList()
        val messages = extractServicePayloads(raw)
        if (messages.isEmpty()) return emptyList()

        val matched = ArrayList<IntArray>(messages.size)
        for (msg in messages) {
            val bytes = msg.bytes
            for (i in 0 until (bytes.size - 1)) {
                if (bytes[i] == 0x41 && bytes[i + 1] == expectedPid) {
                    val dataStart = i + 2
                    if (bytes.size - dataStart >= minDataBytes) {
                        matched.add(bytes.copyOfRange(dataStart, bytes.size))
                        break
                    }
                }
            }
        }
        return matched
    }

    private sealed interface AssemblySlot {
        data class Single(val message: ParsedMessage) : AssemblySlot
        data class IsoTp(val assembly: IsoTpAssembly) : AssemblySlot
    }

    private class IsoTpAssembly(
        val declaredLength: Int?,
        val buffer: ArrayList<Int> = ArrayList(32),
    ) {
        fun toParsedMessageOrNull(): ParsedMessage? {
            if (buffer.isEmpty()) return null
            val bytes = if (declaredLength != null && declaredLength in 1..buffer.size) {
                buffer.subList(0, declaredLength).toIntArray()
            } else {
                buffer.toIntArray()
            }
            if (bytes.isEmpty() || bytes[0] == 0x7F) return null
            return ParsedMessage(bytes = bytes, isIsoTpMultiFrame = true)
        }
    }

    private fun extractServicePayloads(raw: String): List<ParsedMessage> {
        val cleanedLines = raw
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .map { it.trim() }
            .filter { line ->
                line.isNotEmpty() &&
                    !line.equals("SEARCHING...", ignoreCase = true) &&
                    !line.startsWith("BUS INIT", ignoreCase = true)
            }

        if (cleanedLines.isEmpty()) {
            return emptyList()
        }

        val slots = ArrayList<AssemblySlot>(cleanedLines.size)
        val activeCanIsoTpByHeader = LinkedHashMap<String, IsoTpAssembly>()
        var pendingAth0DeclaredLength: Int? = null
        var currentAth0Assembly: IsoTpAssembly? = null

        fun flushAth0Assembly() {
            currentAth0Assembly = null
        }

        for (line in cleanedLines) {
            // Case A1: ELM327 ATH0 3-hex-char ISO-TP length line (e.g., `014`, `00A`)
            if (THREE_HEX_LEN_REGEX.matches(line)) {
                flushAth0Assembly()
                pendingAth0DeclaredLength = line.toIntOrNull(16)
                continue
            }

            // Case A2: ELM327 ATH0 indexed ISO-TP frame line (e.g., `0: 43 04 ...`, `1: ...`)
            if (INDEXED_FRAME_REGEX.matches(line)) {
                val frameIndex = line.substringBefore(':').trim().toIntOrNull(16)
                val frameBytes = parseHexBytes(line.substringAfter(':').trim())
                if (frameIndex == 0 || currentAth0Assembly == null) {
                    val assembly = IsoTpAssembly(declaredLength = pendingAth0DeclaredLength)
                    pendingAth0DeclaredLength = null
                    currentAth0Assembly = assembly
                    slots.add(AssemblySlot.IsoTp(assembly))
                }
                currentAth0Assembly?.buffer?.addAll(frameBytes)
                continue
            }

            // Any non-indexed line terminates an in-progress ATH0 indexed ISO-TP block
            flushAth0Assembly()
            pendingAth0DeclaredLength = null

            val frame = stripOptionalCanHeader(line) ?: continue
            if (frame.bytes.isEmpty()) continue

            if (frame.hasCanHeader) {
                // Case B: CAN headers enabled (`ATH1`) — supports per-ECU interleaved ISO-TP + single frames
                val headerKey = frame.header!!
                val pciType = frame.bytes[0] and 0xF0
                when (pciType) {
                    0x10 -> {
                        if (frame.bytes.size >= 2) {
                            val totalLen = ((frame.bytes[0] and 0x0F) shl 8) or frame.bytes[1]
                            val assembly = IsoTpAssembly(declaredLength = totalLen)
                            for (i in 2 until frame.bytes.size) {
                                assembly.buffer.add(frame.bytes[i])
                            }
                            activeCanIsoTpByHeader[headerKey] = assembly
                            slots.add(AssemblySlot.IsoTp(assembly))
                        }
                    }

                    0x20 -> {
                        val assembly = activeCanIsoTpByHeader[headerKey]
                        if (assembly != null) {
                            for (i in 1 until frame.bytes.size) {
                                assembly.buffer.add(frame.bytes[i])
                            }
                        }
                    }

                    0x00 -> {
                        activeCanIsoTpByHeader.remove(headerKey)
                        val sfLen = frame.bytes[0]
                        if (sfLen in 1..7 && frame.bytes.size >= 1 + sfLen) {
                            val payload = frame.bytes.copyOfRange(1, 1 + sfLen)
                            if (payload.isNotEmpty() && payload[0] != 0x7F) {
                                slots.add(
                                    AssemblySlot.Single(
                                        ParsedMessage(bytes = payload, isIsoTpMultiFrame = false),
                                    ),
                                )
                            }
                        }
                    }

                    else -> {
                        // Ignore Flow Control (0x30) or unknown PCI frames
                    }
                }
            } else {
                // Case C: Plain ATH0 single-frame hex line
                if (frame.bytes[0] != 0x7F) {
                    slots.add(
                        AssemblySlot.Single(
                            ParsedMessage(bytes = frame.bytes, isIsoTpMultiFrame = false),
                        ),
                    )
                }
            }
        }

        val out = ArrayList<ParsedMessage>(slots.size)
        for (slot in slots) {
            when (slot) {
                is AssemblySlot.Single -> out.add(slot.message)
                is AssemblySlot.IsoTp -> slot.assembly.toParsedMessageOrNull()?.let(out::add)
            }
        }
        return out
    }

    private class HeaderStrippedLine(
        val header: String?,
        val bytes: IntArray,
    ) {
        val hasCanHeader: Boolean
            get() = header != null
    }

    private fun stripOptionalCanHeader(line: String): HeaderStrippedLine? {
        val compact = line.replace(" ", "").uppercase(Locale.ROOT)
        if (compact.isEmpty() || !HEX_ONLY_REGEX.matches(compact)) {
            return null
        }

        // 11-bit CAN response header `7E8..7EF`: odd hex char count (`3 + 2*N`)
        if (compact.length >= 5 && compact.length % 2 == 1 && CAN_11BIT_RESP_PREFIX.matches(compact.substring(0, 3))) {
            val header = compact.substring(0, 3)
            val bytes = parseHexBytes(compact.substring(3))
            return HeaderStrippedLine(header = header, bytes = bytes.toIntArray())
        }

        // 29-bit CAN response header `18DAF1xx`: `8 + 2*N` hex chars
        if (compact.length >= 10 && compact.length % 2 == 0 && compact.startsWith("18DAF1")) {
            val header = compact.substring(0, 8)
            val bytes = parseHexBytes(compact.substring(8))
            return HeaderStrippedLine(header = header, bytes = bytes.toIntArray())
        }

        if (compact.length % 2 != 0) {
            return null
        }
        return HeaderStrippedLine(
            header = null,
            bytes = parseHexBytes(compact).toIntArray(),
        )
    }

    private fun parseHexBytes(text: String): List<Int> {
        val clean = text.replace(" ", "")
        if (clean.length < 2) return emptyList()
        val count = clean.length / 2
        val out = ArrayList<Int>(count)
        for (i in 0 until count) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return emptyList()
            out.add((hi shl 4) or lo)
        }
        return out
    }

    private fun isNegativeOrNoData(raw: String): Boolean {
        val upper = raw.trim().uppercase(Locale.ROOT)
        if (upper.isEmpty() || upper == "?" || upper.contains("NO DATA") ||
            upper.contains("UNABLE TO CONNECT") || upper.contains("CAN ERROR") ||
            upper.contains("BUS ERROR") || upper.contains("STOPPED") || upper.contains("ERROR")
        ) {
            return true
        }
        return false
    }

    private val HEX_UPPER = "0123456789ABCDEF".toCharArray()
    private val ATRV_VOLTAGE_REGEX = Regex("([0-9]{1,2}(?:\\.[0-9]{1,2})?)\\s*[Vv]?")
    private val INDEXED_FRAME_REGEX = Regex("^[0-9A-Fa-f]+\\s*:\\s*[0-9A-Fa-f ]+$")
    private val THREE_HEX_LEN_REGEX = Regex("^[0-9A-Fa-f]{3}$")
    private val HEX_ONLY_REGEX = Regex("^[0-9A-F]+$")
    private val CAN_11BIT_RESP_PREFIX = Regex("^7E[8-F]$")
}
