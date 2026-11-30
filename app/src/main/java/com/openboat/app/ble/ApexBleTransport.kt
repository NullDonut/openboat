package com.openboat.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import com.openboat.app.protocol.FrameReassembler
import com.openboat.app.protocol.OtaTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

/** Connection lifecycle reported by [ApexBleTransport]. */
sealed interface TransportState {
    data object Connecting : TransportState
    data object Connected : TransportState
    data class Disconnected(val reason: String?) : TransportState
    data class Failed(val message: String) : TransportState
}

/**
 * Minimal GATT transport for the Apex/FitCloud Pro OTA service.
 *
 * Only the `0x9900` service is used for watch-face uploads:
 *  - `0x9901` carries framed commands and OTA status notifications,
 *  - `0x9902` carries the raw watch-face stream.
 *
 * Writes are serialised and split into 20-byte chunks, matching
 * `EABleBluetoothOption.eastDo/eastIf` in the vendor SDK (both are fixed at
 * 20 bytes even after the MTU is raised).
 */
class ApexBleTransport(private val context: Context) : OtaTransport {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val frames = Channel<ByteArray>(Channel.UNLIMITED)
    private val reassembler = FrameReassembler()
    private val writeMutex = Mutex()

    private val _state = MutableStateFlow<TransportState>(TransportState.Connecting)
    val state: StateFlow<TransportState> = _state.asStateFlow()

    /** Optional sink for human-readable GATT diagnostics (called off the UI thread). */
    @Volatile
    var onDiagnostic: ((String) -> Unit)? = null

    private var refreshAttempted = false

    @Volatile
    private var gatt: BluetoothGatt? = null

    @Volatile
    private var controlChar: BluetoothGattCharacteristic? = null

    @Volatile
    private var dataChar: BluetoothGattCharacteristic? = null

    @Volatile
    private var ready: CompletableDeferred<Result<Unit>>? = null

    @Volatile
    private var pendingWrite: CompletableDeferred<Boolean>? = null

    @Volatile
    private var pendingDescriptor: CompletableDeferred<Boolean>? = null

    @Volatile
    private var closed = false

    /**
     * Connects, discovers the OTA service and enables notifications on
     * `0x9901`. Returns `true` once the control channel is usable.
     */
    @SuppressLint("MissingPermission")
    suspend fun connect(device: BluetoothDevice, timeoutMs: Long = 20_000): Boolean {
        if (closed) throw IllegalStateException("transport is closed")

        val deferred = CompletableDeferred<Result<Unit>>()
        ready = deferred
        _state.value = TransportState.Connecting

        val created = try {
            device.connectGatt(
                context,
                /* autoConnect = */ false,
                callback,
                BluetoothDevice.TRANSPORT_LE,
            )
        } catch (e: SecurityException) {
            _state.value = TransportState.Failed(e.message ?: "missing Bluetooth permission")
            return false
        }
        if (created == null) {
            _state.value = TransportState.Failed("could not create GATT client")
            return false
        }
        gatt = created

        val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
            ?: run {
                _state.value = TransportState.Failed("connection timed out")
                close()
                return false
            }
        if (result.isFailure) {
            val message = result.exceptionOrNull()?.message ?: "connection failed"
            _state.value = TransportState.Failed(message)
            close()
            return false
        }
        _state.value = TransportState.Connected
        return true
    }

    override suspend fun sendCommand(frame: ByteArray) {
        val characteristic = controlChar ?: throw IOException("OTA control channel is not ready")
        var offset = 0
        while (offset < frame.size) {
            val end = minOf(offset + CHUNK_SIZE, frame.size)
            write(characteristic, frame.copyOfRange(offset, end))
            offset = end
        }
    }

    override suspend fun sendData(bytes: ByteArray) {
        val characteristic = dataChar ?: throw IOException("OTA data channel is not ready")
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + CHUNK_SIZE, bytes.size)
            write(characteristic, bytes.copyOfRange(offset, end))
            offset = end
        }
    }

    override suspend fun receiveFrame(): ByteArray = frames.receive()

    /** Disconnects and releases GATT resources. Safe to call repeatedly. */
    @SuppressLint("MissingPermission")
    fun close() {
        if (closed) return
        closed = true
        ready?.cancel()
        ready = null
        frames.close()
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (_: SecurityException) {
            // Permission revoked while connected.
        } catch (_: Exception) {
            // Some stacks throw from close(); nothing useful to do.
        }
        gatt = null
        scope.cancel()
        if (_state.value !is TransportState.Failed) {
            _state.value = TransportState.Disconnected(null)
        }
    }

    private suspend fun write(
        characteristic: BluetoothGattCharacteristic,
        bytes: ByteArray,
    ) {
        writeMutex.withLock {
            val client = gatt ?: throw IOException("not connected")
            val withResponse =
                characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0

            if (!withResponse) {
                val ok = queueWrite(client, characteristic, bytes, withResponse = false)
                if (!ok) throw IOException("write failed")
                // No completion callback for WRITE_TYPE_NO_RESPONSE.
                delay(WRITE_PACING_MS)
                return@withLock
            }

            val deferred = CompletableDeferred<Boolean>()
            pendingWrite = deferred
            val ok = queueWrite(client, characteristic, bytes, withResponse = true)
            if (!ok) {
                pendingWrite = null
                throw IOException("write failed")
            }
            // Never wedge forever if a device forgets the write callback.
            withTimeoutOrNull(WRITE_TIMEOUT_MS) { deferred.await() }
            pendingWrite = null
        }
    }

    private fun queueWrite(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        bytes: ByteArray,
        withResponse: Boolean,
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val type = if (withResponse) {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            }
            gatt.writeCharacteristic(characteristic, bytes, type) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                characteristic.writeType = if (withResponse) {
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                } else {
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                }
                characteristic.value = bytes
                gatt.writeCharacteristic(characteristic)
            }
        }
    }

    private suspend fun enableNotifications(characteristic: BluetoothGattCharacteristic): Boolean {
        val client = gatt ?: return false
        val enabled = client.setCharacteristicNotification(characteristic, true)
        if (!enabled) return false

        val descriptor = characteristic.getDescriptor(CCCD) ?: return true
        val deferred = CompletableDeferred<Boolean>()
        pendingDescriptor = deferred
        val queued = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            client.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                client.writeDescriptor(descriptor)
            }
        }
        if (!queued) {
            pendingDescriptor = null
            return false
        }
        val result = withTimeoutOrNull(DESCRIPTOR_TIMEOUT_MS) { deferred.await() }
        pendingDescriptor = null
        return result ?: true
    }

    private fun handleNotification(uuid: UUID, value: ByteArray?) {
        if (uuid != OTA_CONTROL || value == null) return
        for (frame in reassembler.feed(value)) {
            frames.trySend(frame)
        }
    }

    private fun diagnostic(line: String) {
        onDiagnostic?.invoke(line)
    }

    @SuppressLint("MissingPermission")
    private fun dumpGatt(gatt: BluetoothGatt) {
        val services = gatt.services ?: emptyList()
        diagnostic("GATT: ${services.size} service(s)")
        for (service in services) {
            diagnostic("  svc ${shortUuid(service.uuid)}")
            for (characteristic in service.characteristics) {
                diagnostic(
                    "    chr ${shortUuid(characteristic.uuid)} " +
                        "[${describeProperties(characteristic.properties)}]",
                )
            }
        }
    }

    /**
     * Android caches GATT services across connections. If 0x9900 was not in
     * the cache (for example because another app connected first), try the
     * hidden cache-clear once and rediscover.
     */
    private fun retryAfterCacheRefresh(gatt: BluetoothGatt): Boolean {
        if (refreshAttempted) return false
        refreshAttempted = true
        val refreshed = try {
            val method = BluetoothGatt::class.java.getDeclaredMethod("refresh")
            method.isAccessible = true
            method.invoke(gatt) as? Boolean ?: false
        } catch (_: Throwable) {
            false
        }
        diagnostic("BluetoothGatt.refresh() -> $refreshed")
        if (!refreshed) return false

        scope.launch {
            delay(900)
            try {
                gatt.discoverServices()
            } catch (_: Exception) {
                // The retry path already reports failure via onServicesDiscovered.
            }
        }
        return true
    }

    private fun shortUuid(uuid: UUID): String {
        val text = uuid.toString()
        return if (text.startsWith("0000") && text.endsWith("-0000-1000-8000-00805f9b34fb")) {
            "0x" + text.substring(4, 8)
        } else {
            text
        }
    }

    /** Best-effort identification of the watch's protocol family. */
    private fun stackHint(gatt: BluetoothGatt): String {
        val shorts = gatt.services.orEmpty().map { shortUuid(it.uuid) }.toSet()
        return when {
            "0x9900" in shorts && "0x8800" in shorts ->
                "Stack: Apex/EastApex (supported)"
            "0x8800" in shorts ->
                "Stack: Apex control service present, but OTA 0x9900 is hidden"
            "0xffb1" in shorts || "0xffb2" in shorts ->
                "Stack: utesdk/YC (not supported by this build)"
            else ->
                "Stack: unrecognised (${shorts.sorted().joinToString(", ")})"
        }
    }

    private fun describeProperties(properties: Int): String = buildString {
        if (properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) append('R')
        if (properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) append('W')
        if (properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) append('w')
        if (properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) append('N')
        if (properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) append('I')
        if (isEmpty()) append('-')
    }

    private fun fail(message: String) {
        _state.value = TransportState.Failed(message)
        ready?.complete(Result.failure(IllegalStateException(message)))
    }

    private val callback = object : BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (this@ApexBleTransport.gatt !== gatt) return

            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("GATT error $status")
                return
            }

            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    val started = try {
                        gatt.discoverServices()
                    } catch (e: SecurityException) {
                        fail(e.message ?: "missing Bluetooth permission")
                        return
                    }
                    if (!started) {
                        fail("service discovery could not start")
                    }
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    _state.value = TransportState.Disconnected(null)
                    ready?.complete(Result.failure(IOException("disconnected")))
                    frames.close()
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (this@ApexBleTransport.gatt !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("service discovery failed ($status)")
                return
            }

            val service = gatt.getService(OTA_SERVICE)
            val control = service?.getCharacteristic(OTA_CONTROL)
            val data = service?.getCharacteristic(OTA_DATA)

            dumpGatt(gatt)
            diagnostic(stackHint(gatt))

            if (service == null || control == null || data == null) {
                diagnostic("OTA service 0x9900 is missing")
                if (retryAfterCacheRefresh(gatt)) {
                    diagnostic("Refreshing the GATT cache and retrying discovery\u2026")
                    return
                }
                fail("watch does not expose the OTA service")
                return
            }

            controlChar = control
            dataChar = data

            scope.launch {
                try {
                    if (!enableNotifications(control)) {
                        fail("could not enable OTA notifications")
                        return@launch
                    }
                    // The vendor SDK raises the MTU to 256 but keeps 20-byte
                    // writes; requesting it is still useful for other stacks.
                    gatt.requestMtu(256)
                    ready?.complete(Result.success(Unit))
                } catch (e: Exception) {
                    fail(e.message ?: "could not open the OTA channel")
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            // Chunks stay at 20 bytes regardless, matching the vendor SDK.
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            pendingWrite?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            if (descriptor.uuid == CCCD) {
                pendingDescriptor?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            handleNotification(characteristic.uuid, value)
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            // Only called on API < 33; the three-argument overload is used above.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                handleNotification(characteristic.uuid, characteristic.value)
            }
        }
    }

    companion object {
        val OTA_SERVICE: UUID = uuid(0x9900)
        val OTA_CONTROL: UUID = uuid(0x9901)
        val OTA_DATA: UUID = uuid(0x9902)
        val CCCD: UUID = uuid(0x2902)

        /** Fixed 20-byte writes, as used by the vendor SDK. */
        private const val CHUNK_SIZE = 20
        private const val WRITE_TIMEOUT_MS = 1_500L
        private const val DESCRIPTOR_TIMEOUT_MS = 3_000L
        private const val WRITE_PACING_MS = 12L

        fun uuid(short: Int): UUID =
            UUID.fromString(String.format("0000%04x-0000-1000-8000-00805f9b34fb", short))
    }
}