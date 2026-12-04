package io.github.omareladawy.pyrendiag.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.util.Locale

data class BondedBluetoothDevice(
    val name: String,
    val address: String,
)

data class BluetoothDevicesState(
    val isHardwareSupported: Boolean = false,
    val isAdapterEnabled: Boolean = false,
    val hasConnectPermission: Boolean = false,
    val bondedDevices: List<BondedBluetoothDevice> = emptyList(),
)

/**
 * Queries bonded (paired) Classic Bluetooth devices without ever invoking discovery
 * (`startDiscovery` or `cancelDiscovery`), avoiding `BLUETOOTH_SCAN` and Location permissions.
 */
class BluetoothDeviceRepository(
    private val appContext: Context,
) {
    private val bluetoothManager: BluetoothManager? =
        appContext.getSystemService(BluetoothManager::class.java)

    private val bluetoothAdapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    fun queryState(): BluetoothDevicesState {
        val adapter = bluetoothAdapter
            ?: return BluetoothDevicesState(
                isHardwareSupported = false,
                isAdapterEnabled = false,
                hasConnectPermission = hasConnectPermission(),
                bondedDevices = emptyList(),
            )

        val granted = hasConnectPermission()
        val enabled = try {
            adapter.isEnabled
        } catch (_: SecurityException) {
            false
        }

        if (!granted || !enabled) {
            return BluetoothDevicesState(
                isHardwareSupported = true,
                isAdapterEnabled = enabled,
                hasConnectPermission = granted,
                bondedDevices = emptyList(),
            )
        }

        val devices = try {
            adapter.bondedDevices
                ?.mapNotNull { device ->
                    val address = device.address ?: return@mapNotNull null
                    val safeName = try {
                        device.name?.takeIf { it.isNotBlank() }
                    } catch (_: SecurityException) {
                        null
                    } ?: "Paired Adapter ($address)"
                    BondedBluetoothDevice(
                        name = safeName,
                        address = address,
                    )
                }
                ?.sortedWith(
                    compareByDescending<BondedBluetoothDevice> { isLikelyObdAdapter(it.name) }
                        .thenBy { it.name.lowercase(Locale.ROOT) }
                        .thenBy { it.address },
                )
                .orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        }

        return BluetoothDevicesState(
            isHardwareSupported = true,
            isAdapterEnabled = true,
            hasConnectPermission = true,
            bondedDevices = devices,
        )
    }

    @SuppressLint("MissingPermission")
    fun resolveBondedDevice(address: String): BluetoothDevice? {
        if (!hasConnectPermission()) return null
        val adapter = bluetoothAdapter ?: return null
        return try {
            adapter.bondedDevices?.firstOrNull {
                it.address.equals(address, ignoreCase = true)
            }
        } catch (_: SecurityException) {
            null
        }
    }

    private fun isLikelyObdAdapter(name: String): Boolean {
        val upper = name.uppercase(Locale.ROOT)
        return OBD_NAME_HINTS.any { hint -> upper.contains(hint) }
    }

    companion object {
        private val OBD_NAME_HINTS = listOf(
            "OBD",
            "ELM",
            "VGATE",
            "V-LINK",
            "VLINKER",
            "ICAR",
            "KONNWEI",
            "VEEPEAK",
            "BAFX",
            "SCAN",
            "CHX",
        )
    }
}
