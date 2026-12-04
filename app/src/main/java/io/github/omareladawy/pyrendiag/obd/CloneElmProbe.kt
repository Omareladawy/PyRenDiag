package io.github.omareladawy.pyrendiag.obd

import io.github.omareladawy.pyrendiag.transport.ElmCommandClient
import io.github.omareladawy.pyrendiag.transport.TransportCancelledException
import io.github.omareladawy.pyrendiag.transport.TransportDisconnectedException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Non-blocking compatibility probe for genuine vs. clone ELM327 adapters.
 *
 * Tests ISO 15765-4 CAN addressing, filter/mask, and ISO-TP flow-control AT commands required
 * for multi-frame diagnostics, then resets custom headers/filters/flow-control via `ATD` BEFORE
 * restoring clean standard OBD-II framing (`ATE0`, `ATL0`, `ATS0`, `ATH0`, `ATSP 0`).
 */
object CloneElmProbe {

    val PROBE_COMMANDS: List<String> = listOf(
        "ATAL",
        "ATSP 6",
        "ATSH 7E0",
        "ATFCSH 7E0",
        "ATFCSD 30 00 00",
        "ATFCSM 1",
        "ATCF 7E8",
        "ATCM 7FF",
    )

    fun runProbeAndRestoreStandardObd(
        client: ElmCommandClient,
        cancelFlag: AtomicBoolean,
    ): CloneProbeResult {
        val supported = mutableListOf<String>()
        val failed = mutableListOf<String>()

        try {
            for (cmd in PROBE_COMMANDS) {
                if (cancelFlag.get()) throw TransportCancelledException()
                val ok = try {
                    val resp = client.sendCommand(cmd, cancelFlag)
                    isOkResponse(resp)
                } catch (cancelled: TransportCancelledException) {
                    throw cancelled
                } catch (disconnected: TransportDisconnectedException) {
                    throw disconnected
                } catch (_: Throwable) {
                    false
                }

                if (ok) {
                    supported.add(cmd)
                } else {
                    failed.add(cmd)
                }
            }
        } finally {
            // Always clear custom headers/filters/flow-control (ATSH, ATCF, ATCM, ATFCSM)
            // BEFORE restoring standard J1979 OBD-II framing.
            if (!cancelFlag.get()) {
                restoreStandardObdState(client, cancelFlag)
            }
        }

        return if (failed.isEmpty()) {
            CloneProbeResult(
                verdict = CloneProbeVerdict.FULL_ISO_TP_READY,
                supportedCommands = supported,
                failedCommands = emptyList(),
                summary = "Full ISO-TP Ready (${supported.size}/${PROBE_COMMANDS.size} CAN & flow-control commands supported)",
            )
        } else {
            CloneProbeResult(
                verdict = CloneProbeVerdict.LIMITED_CLONE_WARNING,
                supportedCommands = supported,
                failedCommands = failed,
                summary = "Limited / Clone Adapter Warning — unsupported commands: ${failed.joinToString(", ")}. Standard OBD-II remains available.",
            )
        }
    }

    internal fun restoreStandardObdState(
        client: ElmCommandClient,
        cancelFlag: AtomicBoolean,
    ) {
        val atdResp = runCatching { client.sendCommand("ATD", cancelFlag) }.getOrNull()
        if (atdResp == null || !isOkResponse(atdResp)) {
            // Fallback to warm start if a clone rejects ATD
            runCatching { client.sendCommand("ATWS", cancelFlag) }
        }
        client.sendCommand("ATE0", cancelFlag)
        client.sendCommand("ATL0", cancelFlag)
        client.sendCommand("ATS0", cancelFlag)
        client.sendCommand("ATH0", cancelFlag)
        client.sendCommand("ATSP 0", cancelFlag)
    }

    private fun isOkResponse(response: String): Boolean {
        val normalized = response.trim().uppercase(Locale.ROOT)
        if (normalized.isEmpty() || normalized.contains("?")) return false
        return normalized.lines().any { it.trim() == "OK" }
    }
}
