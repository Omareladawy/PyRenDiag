package io.github.omareladawy.pyrendiag.obd

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure Kotlin/JVM manager that persists timestamped human-readable JSON DTC snapshots into
 * `filesDir/backups/` BEFORE Mode `04` (Clear DTCs) is ever transmitted.
 *
 * Uses zero `android.*` or `org.json.*` dependencies so JVM unit tests run natively without stubs.
 */
class PreClearBackupManager(
    val backupDir: File,
    private val clock: () -> Instant = { Instant.now() },
) {

    @Throws(IOException::class)
    fun createSnapshot(
        vin: String?,
        batteryVoltageV: Double?,
        voltageSource: String,
        storedDtcs: List<DtcEntry>,
        pendingDtcs: List<DtcEntry>,
    ): PreClearBackupRecord {
        if (!backupDir.exists() && !backupDir.mkdirs()) {
            throw IOException("Failed to create pre-clear backup directory: ${backupDir.absolutePath}")
        }

        val instant = clock()
        val timestampUtc = ISO_UTC_FORMATTER.format(instant)
        val fileStamp = FILE_STAMP_FORMATTER.format(instant)
        val storedCodes = storedDtcs.map { it.code }
        val pendingCodes = pendingDtcs.map { it.code }

        var targetFile = File(backupDir, "dtc_backup_${fileStamp}.json")
        var collisionSuffix = 1
        while (targetFile.exists()) {
            targetFile = File(backupDir, "dtc_backup_${fileStamp}_$collisionSuffix.json")
            collisionSuffix++
        }

        val jsonText = formatJsonSnapshot(
            timestampUtc = timestampUtc,
            vin = vin,
            batteryVoltageV = batteryVoltageV,
            voltageSource = voltageSource,
            storedCodes = storedCodes,
            pendingCodes = pendingCodes,
        )
        val payloadBytes = jsonText.toByteArray(StandardCharsets.UTF_8)

        FileOutputStream(targetFile, false).use { out ->
            out.write(payloadBytes)
            out.flush()
            runCatching { out.fd.sync() }
        }

        if (!targetFile.exists() || targetFile.length() == 0L) {
            throw IOException("Pre-clear backup verification failed for ${targetFile.absolutePath}")
        }

        return PreClearBackupRecord(
            fileName = targetFile.name,
            filePath = targetFile.absolutePath,
            timestampUtc = timestampUtc,
            vin = vin,
            batteryVoltageV = batteryVoltageV,
            voltageSource = voltageSource,
            storedDtcs = storedCodes,
            pendingDtcs = pendingCodes,
            sizeBytes = targetFile.length(),
        )
    }

    fun listBackups(): List<PreClearBackupRecord> {
        if (!backupDir.exists() || !backupDir.isDirectory) return emptyList()
        val files = backupDir.listFiles { file ->
            file.isFile && file.name.startsWith("dtc_backup_") && file.name.endsWith(".json")
        } ?: return emptyList()

        return files
            .sortedByDescending { it.name }
            .mapNotNull { file ->
                runCatching { parseBackupFile(file) }.getOrNull()
            }
    }

    private fun formatJsonSnapshot(
        timestampUtc: String,
        vin: String?,
        batteryVoltageV: Double?,
        voltageSource: String,
        storedCodes: List<String>,
        pendingCodes: List<String>,
    ): String {
        val vinJson = if (vin != null) "\"${escapeJson(vin)}\"" else "null"
        val voltageJson = if (batteryVoltageV != null && batteryVoltageV.isFinite()) {
            String.format(Locale.US, "%.2f", batteryVoltageV)
        } else {
            "null"
        }
        val storedArray = storedCodes.joinToString(", ") { "\"${escapeJson(it)}\"" }
        val pendingArray = pendingCodes.joinToString(", ") { "\"${escapeJson(it)}\"" }

        return buildString {
            appendLine("{")
            appendLine("  \"timestampUtc\": \"${escapeJson(timestampUtc)}\",")
            appendLine("  \"vin\": $vinJson,")
            appendLine("  \"batteryVoltageV\": $voltageJson,")
            appendLine("  \"voltageSource\": \"${escapeJson(voltageSource)}\",")
            appendLine("  \"storedDtcs\": [$storedArray],")
            appendLine("  \"pendingDtcs\": [$pendingArray]")
            appendLine("}")
        }
    }

    private fun parseBackupFile(file: File): PreClearBackupRecord {
        val text = file.readText(StandardCharsets.UTF_8)
        val timestamp = extractStringField(text, "timestampUtc") ?: file.name
        val vin = if (VIN_NULL_REGEX.containsMatchIn(text)) null else extractStringField(text, "vin")
        val voltage = VOLTAGE_NUM_REGEX.find(text)?.groupValues?.get(1)?.toDoubleOrNull()
        val voltageSource = extractStringField(text, "voltageSource") ?: "—"
        val stored = extractStringArrayField(text, "storedDtcs")
        val pending = extractStringArrayField(text, "pendingDtcs")

        return PreClearBackupRecord(
            fileName = file.name,
            filePath = file.absolutePath,
            timestampUtc = timestamp,
            vin = vin,
            batteryVoltageV = voltage,
            voltageSource = voltageSource,
            storedDtcs = stored,
            pendingDtcs = pending,
            sizeBytes = file.length(),
        )
    }

    private fun extractStringField(json: String, key: String): String? {
        val regex = Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"")
        return regex.find(json)?.groupValues?.get(1)
    }

    private fun extractStringArrayField(json: String, key: String): List<String> {
        val regex = Regex("\"$key\"\\s*:\\s*\\[([^]]*)]")
        val inner = regex.find(json)?.groupValues?.get(1) ?: return emptyList()
        return QUOTED_ITEM_REGEX.findAll(inner).map { it.groupValues[1] }.toList()
    }

    private fun escapeJson(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    companion object {
        private val ISO_UTC_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
        private val FILE_STAMP_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS'Z'").withZone(ZoneOffset.UTC)
        private val VIN_NULL_REGEX = Regex("\"vin\"\\s*:\\s*null")
        private val VOLTAGE_NUM_REGEX = Regex("\"batteryVoltageV\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)")
        private val QUOTED_ITEM_REGEX = Regex("\"([^\"]+)\"")
    }
}
