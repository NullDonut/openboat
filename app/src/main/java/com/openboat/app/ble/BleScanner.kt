package com.openboat.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import kotlinx.coroutines.delay

/** A watch found while scanning. */
data class FoundDevice(
    val name: String?,
    val address: String,
    val rssi: Int,
    val result: ScanResult,
    val advertisedServices: List<String>,
    val manufacturerIds: List<Int>,
)

/**
 * Small wrapper around [android.bluetooth.le.BluetoothLeScanner] that scans
 * for a fixed amount of time and returns deduplicated results sorted by RSSI.
 */
class BleScanner(private val context: Context) {

    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    val isEnabled: Boolean
        get() = adapter?.isEnabled == true

    /**
     * Scans for [timeoutMs] and returns every device seen, strongest first.
     * [onFound] is invoked (from a BLE callback thread) for each new device.
     */
    @SuppressLint("MissingPermission")
    suspend fun scan(
        timeoutMs: Long = 12_000,
        onFound: (FoundDevice) -> Unit = {},
    ): List<FoundDevice> {
        val scanner = adapter?.bluetoothLeScanner ?: return emptyList()
        val found = LinkedHashMap<String, FoundDevice>()
        val lock = Any()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device ?: return
                val name = try {
                    device.name
                } catch (_: SecurityException) {
                    null
                }
                val record = result.scanRecord
                val advertised = record?.serviceUuids
                    ?.mapNotNull { it?.uuid?.toString() }
                    ?.distinct()
                    ?: emptyList()
                val manufacturerIds = record?.manufacturerSpecificData
                    ?.let { data ->
                        (0 until data.size()).map { data.keyAt(it) }
                    }
                    ?: emptyList()
                val item = FoundDevice(
                    name = name,
                    address = device.address,
                    rssi = result.rssi,
                    result = result,
                    advertisedServices = advertised,
                    manufacturerIds = manufacturerIds,
                )
                val isNew = synchronized(lock) {
                    val previous = found[device.address]
                    if (previous == null || result.rssi > previous.rssi) {
                        found[device.address] = item
                    }
                    previous == null
                }
                if (isNew) onFound(item)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, it) }
            }

            override fun onScanFailed(errorCode: Int) {
                // The scan simply ends; the caller shows the empty state.
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .build()

        try {
            scanner.startScan(null, settings, callback)
        } catch (_: SecurityException) {
            return emptyList()
        } catch (_: IllegalStateException) {
            return emptyList()
        }

        try {
            delay(timeoutMs)
        } finally {
            try {
                scanner.stopScan(callback)
            } catch (_: SecurityException) {
                // Permission revoked; nothing to stop.
            } catch (_: IllegalStateException) {
                // Adapter turned off.
            }
        }

        return synchronized(lock) {
            found.values.sortedByDescending { it.rssi }
        }
    }
}