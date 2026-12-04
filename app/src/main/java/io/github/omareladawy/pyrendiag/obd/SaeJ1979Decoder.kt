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

    private data class ParsedPayload(
        val messages: List<IntArray>,
        val isIsoTpMultiFrame: Boolean,
    )

    // --- Mode 01 Live PIDs ---

    /**
     * Decodes a 32-bit PID support bitmask (`0100`, `0120`, `0140`), returning supported PID
     * numbers (e.g., `0x04`, `0x05`, `0x0C`, `0x0D`, `0x0F`, `0x11`, `0x20`).
     */
    fun decodeSupportedPids(raw: String, basePid: Int = 0x00): Set<Int> {
        val bytes = findMode01Payload(raw, expectedPid = basePid, minDataBytes = 4) ?: return emptySet()
        val result = linkedSetOf<Int>()
        for (byteIndex in 0 until 4) {
            val value = bytes[byteIndex]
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
        val parsed = extractServicePayloads(raw)
        if (parsed.messages.isEmpty()) return emptyList()

        val collected = LinkedHashMap<String, DtcEntry>()
        for (msg in parsed.messages) {
            val sidIndex = msg.indexOfFirst { it == expectedResponseSid }
            if (sidIndex < 0) continue
            val afterSid = msg.copyOfRange(sidIndex + 1, msg.size)
            if (afterSid.isEmpty()) continue

            // ISO 15765-4 CAN includes a leading 1-byte DTC count immediately after 0x43 / 0x47:
            // - Always present on ISO-TP multi-frame CAN responses (`0: 43 <count> ...`)
            // - Present on single-frame CAN responses (`43 00`, `43 01 01 71`, `43 02 01 71 04 20`),
            //   where `afterSid.size` is odd (`1 + 2 * N`).
            // Legacy SAE J1850 / ISO 9141-2 / KWP2000 responses omit the count byte and carry
            // an even number of DTC bytes (`43 01 71 00 00 00 00` -> 6 bytes after 0x43).
            val hasCanCountByte = parsed.isIsoTpMultiFrame || (afterSid.size % 2 == 1)

            val pairStartIndex: Int
            val maxPairsToRead: Int
            if (hasCanCountByte) {
                val reportedCount = afterSid[0]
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
        val parsed = extractServicePayloads(raw)
        return parsed.messages.any { msg -> msg.isNotEmpty() && msg[0] == 0x44 }
    }

    // --- Mode 09 PID 02 VIN ---

    /**
     * Decodes a 17-character ASCII Vehicle Identification Number from Mode `09 02` (`49 02 ...`)
     * single- or ISO-TP multi-frame responses.
     */
    fun decodeVin(raw: String): String? {
        if (isNegativeOrNoData(raw)) return null
        val parsed = extractServicePayloads(raw)
        if (parsed.messages.isEmpty()) return null

        val asciiBytes = ArrayList<Byte>(20)
        for (msg in parsed.messages) {
            var idx = 0
            while (idx + 1 < msg.size) {
                if (msg[idx] == 0x49 && msg[idx + 1] == 0x02) {
                    // Skip 49 02 and the 1-byte message-count / item-index field (typically 0x01)
                    val dataStart = if (idx + 2 < msg.size && msg[idx + 2] in 0x00..0x05) {
                        idx + 3
                    } else {
                        idx + 2
                    }
                    for (k in dataStart until msg.size) {
                        val b = msg[k]
                        if (b in 0x20..0x7E) {
                            asciiBytes.add(b.toByte())
                        }
                    }
                    break
                }
                idx++
            }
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
    ): IntArray? {
        if (isNegativeOrNoData(raw)) return null
        val parsed = extractServicePayloads(raw)
        for (msg in parsed.messages) {
            for (i in 0 until (msg.size - 1)) {
                if (msg[i] == 0x41 && msg[i + 1] == expectedPid) {
                    val dataStart = i + 2
                    if (msg.size - dataStart >= minDataBytes) {
                        return msg.copyOfRange(dataStart, msg.size)
                    }
                }
            }
        }
        return null
    }

    private fun extractServicePayloads(raw: String): ParsedPayload {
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
            return ParsedPayload(emptyList(), isIsoTpMultiFrame = false)
        }

        // Case A: ELM327 ATH0 ISO-TP multi-frame (`014` optional length line + `0: ...`, `1: ...`)
        val indexedFrameLines = cleanedLines.filter { INDEXED_FRAME_REGEX.matches(it) }
        if (indexedFrameLines.isNotEmpty()) {
            val declaredLength: Int? = cleanedLines
                .firstOrNull { THREE_HEX_LEN_REGEX.matches(it) }
                ?.toIntOrNull(16)

            val reassembled = ArrayList<Int>(32)
            for (frameLine in indexedFrameLines) {
                val payloadHex = frameLine.substringAfter(':').trim()
                reassembled.addAll(parseHexBytes(payloadHex))
            }
            val trimmed = if (declaredLength != null && declaredLength in 1..reassembled.size) {
                reassembled.subList(0, declaredLength).toIntArray()
            } else {
                reassembled.toIntArray()
            }
            return ParsedPayload(
                messages = listOf(trimmed),
                isIsoTpMultiFrame = true,
            )
        }

        // Case B: CAN headers enabled (`ATH1`) ISO-TP multi-frame (`7E8 10 14 ...`, `7E8 21 ...`)
        val strippedHeaderFrames = cleanedLines.mapNotNull { stripOptionalCanHeader(it) }
        if (strippedHeaderFrames.any { it.hasCanHeader && it.bytes.isNotEmpty() && (it.bytes[0] and 0xF0) == 0x10 }) {
            val reassembled = ArrayList<Int>(32)
            var expectedTotalLen: Int? = null
            for (frame in strippedHeaderFrames) {
                if (frame.bytes.isEmpty()) continue
                val pciType = frame.bytes[0] and 0xF0
                when (pciType) {
                    0x10 -> {
                        if (frame.bytes.size >= 2) {
                            expectedTotalLen = ((frame.bytes[0] and 0x0F) shl 8) or frame.bytes[1]
                            for (i in 2 until frame.bytes.size) {
                                reassembled.add(frame.bytes[i])
                            }
                        }
                    }
                    0x20 -> {
                        for (i in 1 until frame.bytes.size) {
                            reassembled.add(frame.bytes[i])
                        }
                    }
                }
            }
            val totalLen = expectedTotalLen
            val finalBytes = if (totalLen != null && totalLen in 1..reassembled.size) {
                reassembled.subList(0, totalLen).toIntArray()
            } else {
                reassembled.toIntArray()
            }
            return ParsedPayload(
                messages = listOf(finalBytes),
                isIsoTpMultiFrame = true,
            )
        }

        // Case C: Single-frame lines (either `ATH0` raw service bytes or `ATH1` CAN single frames)
        val messages = ArrayList<IntArray>(strippedHeaderFrames.size)
        for (frame in strippedHeaderFrames) {
            if (frame.bytes.isEmpty()) continue
            val payload = if (frame.hasCanHeader && frame.bytes[0] in 1..7 && frame.bytes.size >= 1 + frame.bytes[0]) {
                val sfLen = frame.bytes[0]
                frame.bytes.copyOfRange(1, 1 + sfLen)
            } else {
                frame.bytes
            }
            if (payload.isNotEmpty() && payload[0] != 0x7F) {
                messages.add(payload)
            }
        }
        return ParsedPayload(
            messages = messages,
            isIsoTpMultiFrame = false,
        )
    }

    private class HeaderStrippedLine(
        val bytes: IntArray,
        val hasCanHeader: Boolean,
    )

    private fun stripOptionalCanHeader(line: String): HeaderStrippedLine? {
        val compact = line.replace(" ", "").uppercase(Locale.ROOT)
        if (compact.isEmpty() || !HEX_ONLY_REGEX.matches(compact)) {
            return null
        }

        // 11-bit CAN response header `7E8..7EF`: odd hex char count (`3 + 2*N`)
        if (compact.length >= 5 && compact.length % 2 == 1 && CAN_11BIT_RESP_PREFIX.matches(compact.substring(0, 3))) {
            val bytes = parseHexBytes(compact.substring(3))
            return HeaderStrippedLine(bytes = bytes.toIntArray(), hasCanHeader = true)
        }

        // 29-bit CAN response header `18DAF1xx`: `8 + 2*N` hex chars
        if (compact.length >= 10 && compact.length % 2 == 0 && compact.startsWith("18DAF1")) {
            val bytes = parseHexBytes(compact.substring(8))
            return HeaderStrippedLine(bytes = bytes.toIntArray(), hasCanHeader = true)
        }

        if (compact.length % 2 != 0) {
            return null
        }
        return HeaderStrippedLine(
            bytes = parseHexBytes(compact).toIntArray(),
            hasCanHeader = false,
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
