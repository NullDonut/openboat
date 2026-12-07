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
import com.openboat.app.protocol.TouchGuiProtocol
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

/**
 * GATT transport for the TouchGUI SDK family (`com.touchgui.sdk`).
 *
 * The protocol uses two logical channels:
 *  - channel 2 (`0x27f1` write / `0x27f2` notify) for commands,
 *  - channel 1 (`0x27f6` write / `0x27f7` notify) for file transfer.
 *
 * Channels 3 and 4 (`0x2761`/`0x2763`) are enabled for notifications as well,
 * because some watches answer on them; packets are matched by their
 * `[command, subCommand]` prefix instead of the characteristic they arrive on.
 */
class TouchGuiTransport(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val notifications = Channel<ByteArray>(Channel.UNLIMITED)
    private val writeMutex = Mutex()

    private val _state = MutableStateFlow<TransportState>(TransportState.Connecting)
    val state: StateFlow<TransportState> = _state.asStateFlow()

    /** Optional sink for human-readable diagnostics (called off the UI thread). */
    @Volatile
    var onDiagnostic: ((String) -> Unit)? = null

    @Volatile
    private var gatt: BluetoothGatt? = null

    @Volatile
    private var commandChar: BluetoothGattCharacteristic? = null

    @Volatile
    private var fileChar: BluetoothGattCharacteristic? = null

    @Volatile
    private var pendingWrite: CompletableDeferred<Boolean>? = null

    @Volatile
    private var pendingDescriptor: CompletableDeferred<Boolean>? = null

    @Volatile
    private var ready: CompletableDeferred<Result<Unit>>? = null

    @Volatile
    private var mtuDeferred: CompletableDeferred<Int>? = null

    @Volatile
    private var mtu = 23

    @Volatile
    private var closed = false

    /** Negotiated protocol version, set by [initialize]. */
    @Volatile
    var protocolVersion: Int = 0
        private set

    /** Largest ATT payload the device accepted, capped the same way as the SDK. */
    val chunkSize: Int get() = (minOf(mtu, MAX_MTU) - 6).coerceAtLeast(1)

    // ------------------------------------------------------------ lifecycle

    @SuppressLint("MissingPermission")
    suspend fun connect(device: BluetoothDevice, timeoutMs: Long = 20_000): Boolean {
        if (closed) throw IllegalStateException("transport is closed")

        val deferred = CompletableDeferred<Result<Unit>>()
        ready = deferred
        _state.value = TransportState.Connecting

        val created = try {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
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

    @SuppressLint("MissingPermission")
    fun close() {
        if (closed) return
        closed = true
        ready?.cancel()
        ready = null
        notifications.close()
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (_: Exception) {
            // Nothing useful to do while tearing down.
        }
        gatt = null
        scope.cancel()
        if (_state.value !is TransportState.Failed) {
            _state.value = TransportState.Disconnected(null)
        }
    }

    // ------------------------------------------------------------- handshake

    /**
     * Reads the device block and completes the session handshake. Must be
     * called after [connect] returns `true` and before [uploadDial].
     */
    suspend fun initialize(): TouchGuiProtocol.DeviceInfo {
        val raw = request(
            characteristic = command(),
            frame = TouchGuiProtocol.buildDeviceInfoRequest(),
            command = TouchGuiProtocol.CMD_DEVICE_INFO,
            subCommand = TouchGuiProtocol.SUB_DEVICE_INFO,
            timeoutMs = 6_000,
        )
        val info = TouchGuiProtocol.parseDeviceInfo(raw)
            ?: throw IOException("watch returned a malformed device info block")
        protocolVersion = info.protocolVersion
        diagnostic(
            "Device: id=${info.id} platform=${info.platform} " +
                "protocol=${info.protocolVersion} ${info.screenWidth}x${info.screenHeight} " +
                "shape=${info.shape} battery=${info.energy}%",
        )

        val initSub = if (info.protocolVersion >= 777) {
            TouchGuiProtocol.SUB_INIT_MODERN
        } else {
            TouchGuiProtocol.SUB_INIT_LEGACY
        }
        request(
            characteristic = command(),
            frame = TouchGuiProtocol.buildInit(info.protocolVersion),
            command = TouchGuiProtocol.CMD_DEVICE_INFO,
            subCommand = initSub,
            timeoutMs = 6_000,
        )
        diagnostic("Handshake complete")

        if (info.pairFlag == 1) {
            try {
                val bind = request(
                    characteristic = command(),
                    frame = TouchGuiProtocol.buildBind(),
                    command = 0x04,
                    subCommand = 0x01,
                    timeoutMs = 4_000,
                )
                val result = if (bind.size > 2) bind[2].toInt() and 0xFF else -1
                diagnostic("Bind result=$result")
            } catch (e: Exception) {
                // Binding is not required for dial management on most firmware.
                diagnostic("Bind skipped: ${e.message}")
            }
        }
        return info
    }

    // ----------------------------------------------------------------- dials

    suspend fun listDials(): List<TouchGuiProtocol.DialEntry> {
        val raw = request(
            characteristic = command(),
            frame = TouchGuiProtocol.buildDialListRequest(),
            command = TouchGuiProtocol.CMD_DIAL_LIST,
            subCommand = TouchGuiProtocol.SUB_DIAL_LIST,
            timeoutMs = 5_000,
        )
        return TouchGuiProtocol.parseDialList(raw, protocolVersion)
    }

    suspend fun applyDial(dialId: Int) {
        request(
            characteristic = command(),
            frame = TouchGuiProtocol.buildApplyDial(dialId),
            command = TouchGuiProtocol.CMD_DIAL,
            subCommand = TouchGuiProtocol.SUB_DIAL_APPLY,
            timeoutMs = 5_000,
        )
    }

    suspend fun deleteDial(dialId: Int) {
        val raw = request(
            characteristic = command(),
            frame = TouchGuiProtocol.buildInstallDial(
                mode = TouchGuiProtocol.INSTALL_DELETE,
                dialId = dialId,
            ),
            command = TouchGuiProtocol.CMD_DIAL,
            subCommand = TouchGuiProtocol.SUB_DIAL_INSTALL,
            timeoutMs = 5_000,
        )
        checkInstallStatus(raw, "delete")
    }

    /**
     * Uploads a patched `.watch` file and finalises it with the install
     * command. [onProgress] receives 0..100.
     */
    suspend fun uploadDial(
        file: ByteArray,
        dialType: Int = TouchGuiProtocol.DIAL_TYPE_PHOTO,
        onProgress: (Int) -> Unit = {},
    ) {
        require(protocolVersion > 0) { "call initialize() before uploading a dial" }

        val start = request(
            characteristic = command(),
            frame = TouchGuiProtocol.buildInstallDial(
                mode = TouchGuiProtocol.INSTALL_START,
                dialId = 0,
                dialType = dialType,
                fileLength = file.size,
                protocolVersion = protocolVersion,
            ),
            command = TouchGuiProtocol.CMD_DIAL,
            subCommand = TouchGuiProtocol.SUB_DIAL_INSTALL,
            timeoutMs = 6_000,
        )
        checkInstallStatus(start, "start")
        diagnostic("Dial transfer accepted (${file.size} bytes)")

        val fileStart = request(
            characteristic = file(),
            frame = TouchGuiProtocol.buildFileStart(
                TouchGuiProtocol.FILE_TYPE_DIAL,
                file.size.toLong(),
                "cfg_res.watch",
            ),
            command = TouchGuiProtocol.CMD_FILE,
            subCommand = TouchGuiProtocol.SUB_FILE_START,
            timeoutMs = 6_000,
        )
        val fileStartStatus = if (fileStart.size > 2) fileStart[2].toInt() and 0xFF else -1
        if (fileStartStatus == 126) {
            diagnostic("Watch reports the file is already present")
        } else if (fileStartStatus != 0) {
            throw IOException("file start rejected (status $fileStartStatus)")
        } else {
            val batchRaw = request(
                characteristic = file(),
                frame = TouchGuiProtocol.buildFileBatchRequest(),
                command = TouchGuiProtocol.CMD_FILE,
                subCommand = TouchGuiProtocol.SUB_FILE_BATCH,
                timeoutMs = 6_000,
            )
            val batch = if (batchRaw.size > 2 && (batchRaw[2].toInt() and 0xFF) > 0) {
                batchRaw[2].toInt() and 0xFF
            } else {
                DEFAULT_BATCH
            }
            diagnostic("Transferring in batches of $batch, chunk ${chunkSize}")

            val outcome = transfer(file, batch, onProgress)

            if (outcome.needsEnd) {
                val end = request(
                    characteristic = file(),
                    frame = TouchGuiProtocol.buildFileEnd(
                        outcome.checksum,
                        TouchGuiProtocol.md5Hex(file),
                    ),
                    command = TouchGuiProtocol.CMD_FILE,
                    subCommand = TouchGuiProtocol.SUB_FILE_END,
                    timeoutMs = 10_000,
                )
                val endStatus = if (end.size > 2) end[2].toInt() and 0xFF else -1
                if (endStatus != 0) {
                    throw IOException("file transfer rejected (status $endStatus)")
                }
            } else {
                diagnostic("Watch confirmed the file without an end packet")
            }
        }

        val finish = request(
            characteristic = command(),
            frame = TouchGuiProtocol.buildInstallDial(
                mode = TouchGuiProtocol.INSTALL_FINISH,
                dialId = 0,
                dialType = dialType,
                fileLength = file.size,
                protocolVersion = protocolVersion,
            ),
            command = TouchGuiProtocol.CMD_DIAL,
            subCommand = TouchGuiProtocol.SUB_DIAL_INSTALL,
            timeoutMs = 12_000,
        )
        checkInstallStatus(finish, "finish")
        diagnostic("Dial installed")
    }

    private data class TransferOutcome(val checksum: Int, val needsEnd: Boolean)

    private suspend fun transfer(
        file: ByteArray,
        batch: Int,
        onProgress: (Int) -> Unit,
    ): TransferOutcome {
        var sent = 0
        var checksum = 0
        val total = file.size

        while (true) {
            var inBatch = 0
            while (inBatch < batch && sent < total) {
                val size = minOf(chunkSize, total - sent)
                val chunk = file.copyOfRange(sent, sent + size)
                writeRaw(file(), TouchGuiProtocol.buildFileData(chunk))
                checksum += TouchGuiProtocol.checksum(chunk)
                sent += size
                inBatch++
                onProgress((sent.toLong() * 100L / total).toInt())
            }
            if (inBatch == 0) break

            // The watch acknowledges once per batch; a few firmware revisions
            // acknowledge every packet, so drain responses until the reported
            // offset catches up with what we sent.
            var sawResponse = false
            var acknowledged = false
            var finished = false
            var resume = false
            while (!resume && !acknowledged && !finished) {
                val packet = awaitNotification(
                    TouchGuiProtocol.CMD_FILE,
                    TouchGuiProtocol.SUB_FILE_DATA,
                    timeoutMs = 8_000,
                    required = false,
                ) ?: break
                sawResponse = true
                val response = TouchGuiProtocol.parseFileResponse(packet) ?: break
                when (response.status) {
                    126 -> finished = true // file already complete; no end packet
                    127 -> {
                        sent = response.offset.coerceIn(0, total)
                        checksum = TouchGuiProtocol.checksum(file, 0, sent)
                        diagnostic("Watch requested resume at $sent")
                        val resumed = request(
                            characteristic = file(),
                            frame = TouchGuiProtocol.buildFileResume(checksum, sent),
                            command = TouchGuiProtocol.CMD_FILE,
                            subCommand = TouchGuiProtocol.SUB_FILE_RESUME,
                            timeoutMs = 6_000,
                        )
                        val resumeStatus = if (resumed.size > 2) resumed[2].toInt() and 0xFF else -1
                        if (resumeStatus != 0) {
                            throw IOException("watch refused resume (status $resumeStatus)")
                        }
                        resume = true
                    }
                    0 -> {
                        if (response.offset > sent) {
                            throw IOException(
                                "watch acknowledged ${response.offset} bytes but only $sent were sent",
                            )
                        }
                        if (response.offset == sent) {
                            if (response.checksum != checksum) {
                                throw IOException(
                                    "checksum mismatch (watch ${response.checksum}, app $checksum)",
                                )
                            }
                            acknowledged = true
                        }
                        // An intermediate acknowledgement; keep reading.
                    }
                    else -> throw IOException("file transfer failed (status ${response.status})")
                }
            }
            if (!sawResponse) {
                diagnostic("No batch acknowledgement; continuing")
            }
            if (finished) return TransferOutcome(checksum, needsEnd = false)
            if (resume) continue
            if (sent >= total) break
        }
        return TransferOutcome(checksum, needsEnd = true)
    }

    // ---------------------------------------------------------------- writes

    private fun command(): BluetoothGattCharacteristic =
        commandChar ?: throw IOException("command channel is not ready")

    private fun file(): BluetoothGattCharacteristic =
        fileChar ?: throw IOException("file channel is not ready")

    /**
     * Writes a command frame and waits for the matching response packet.
     * Unrelated queued notifications are discarded first.
     */
    private suspend fun request(
        characteristic: BluetoothGattCharacteristic,
        frame: ByteArray,
        command: Int,
        subCommand: Int,
        timeoutMs: Long,
    ): ByteArray = writeMutex.withLock {
        drainNotifications()
        writeRawLocked(characteristic, frame)
        withTimeoutOrNull(timeoutMs) {
            while (true) {
                val packet = notifications.receive()
                if (TouchGuiProtocol.matches(packet, command, subCommand)) {
                    return@withTimeoutOrNull packet
                }
            }
            @Suppress("UNREACHABLE_CODE")
            throw IOException("unreachable")
        } ?: throw IOException(
            "timed out waiting for 0x%02X/0x%02X".format(command, subCommand),
        )
    }

    private suspend fun writeRaw(
        characteristic: BluetoothGattCharacteristic,
        frame: ByteArray,
    ) {
        writeMutex.withLock { writeRawLocked(characteristic, frame) }
    }

    private suspend fun writeRawLocked(
        characteristic: BluetoothGattCharacteristic,
        frame: ByteArray,
    ) {
        val client = gatt ?: throw IOException("not connected")
        val withResponse =
            characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE == 0

        if (!withResponse) {
            if (!queueWrite(client, characteristic, frame, withResponse = false)) {
                throw IOException("BLE write was rejected")
            }
            // WRITE_TYPE_NO_RESPONSE does not reliably deliver a callback, so
            // pace the next write instead of waiting for one.
            delay(WRITE_PACING_MS)
            return
        }

        val deferred = CompletableDeferred<Boolean>()
        pendingWrite = deferred
        if (!queueWrite(client, characteristic, frame, withResponse = true)) {
            pendingWrite = null
            throw IOException("BLE write was rejected")
        }
        val result = withTimeoutOrNull(WRITE_TIMEOUT_MS) { deferred.await() }
        pendingWrite = null
        if (result == false) throw IOException("BLE write failed")
    }

    private suspend fun awaitNotification(
        command: Int,
        subCommand: Int,
        timeoutMs: Long,
        required: Boolean = true,
    ): ByteArray? {
        val packet = withTimeoutOrNull(timeoutMs) {
            while (true) {
                val next = notifications.receive()
                if (TouchGuiProtocol.matches(next, command, subCommand)) {
                    return@withTimeoutOrNull next
                }
            }
            @Suppress("UNREACHABLE_CODE")
            throw IOException("unreachable")
        }
        if (packet == null && required) {
            throw IOException("timed out waiting for 0x%02X/0x%02X".format(command, subCommand))
        }
        return packet
    }

    private fun drainNotifications() {
        while (notifications.tryReceive().isSuccess) {
            // Drop stale packets from an earlier command.
        }
    }

    private fun checkInstallStatus(packet: ByteArray, stage: String) {
        val status = if (packet.size > 2) packet[2].toInt() and 0xFF else -1
        if (status != 1) throw IOException("$stage rejected (status $status)")
    }

    private fun queueWrite(
        client: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        bytes: ByteArray,
        withResponse: Boolean,
    ): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val type = if (withResponse) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        client.writeCharacteristic(characteristic, bytes, type) == BluetoothStatusCodes.SUCCESS
    } else {
        @Suppress("DEPRECATION")
        run {
            characteristic.writeType = if (withResponse) {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            }
            characteristic.value = bytes
            client.writeCharacteristic(characteristic)
        }
    }

    private suspend fun enableNotifications(characteristic: BluetoothGattCharacteristic): Boolean {
        val client = gatt ?: return false
        if (!client.setCharacteristicNotification(characteristic, true)) return false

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
        val result = withTimeoutOrNull(2_000) { deferred.await() }
        pendingDescriptor = null
        return result ?: true
    }

    private fun diagnostic(line: String) {
        onDiagnostic?.invoke(line)
    }

    private fun fail(message: String) {
        _state.value = TransportState.Failed(message)
        ready?.complete(Result.failure(IllegalStateException(message)))
    }

    // -------------------------------------------------------------- callback

    private val callback = object : BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (this@TouchGuiTransport.gatt !== gatt) return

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
                    if (!started) fail("service discovery could not start")
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    _state.value = TransportState.Disconnected(null)
                    ready?.complete(Result.failure(IOException("disconnected")))
                    notifications.close()
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (this@TouchGuiTransport.gatt !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("service discovery failed ($status)")
                return
            }

            val services = gatt.services.orEmpty()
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

            val service27f0 = gatt.getService(SERVICE_27F0)
            val service0af0 = gatt.getService(SERVICE_0AF0)
            val service2760 = gatt.getService(SERVICE_2760)
            // Modern TouchGUI uses 0x27f1/0x27f6; older TouchElx firmware
            // reuses the 0x0af0 service with 0x0af1/0x0af6.
            val cmd = service27f0?.getCharacteristic(CHAR_27F1)
                ?: service0af0?.getCharacteristic(CHAR_0AF1)
                ?: service27f0?.getCharacteristic(CHAR_0AF1)
            val file = service27f0?.getCharacteristic(CHAR_27F6)
                ?: service0af0?.getCharacteristic(CHAR_0AF6)
                ?: service27f0?.getCharacteristic(CHAR_0AF6)
            if (cmd == null || file == null) {
                fail("watch does not expose the TouchGUI channels")
                return
            }
            commandChar = cmd
            fileChar = file

            // The vendor SDK subscribes to every NOTIFY characteristic in the
            // three TouchGUI services, so mirror that instead of guessing.
            val notifyChars = listOfNotNull(service0af0, service27f0, service2760)
                .flatMap { it.characteristics }
                .filter { characteristic ->
                    characteristic.properties and
                        (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                            BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                }

            scope.launch {
                try {
                    for (characteristic in notifyChars) {
                        if (!enableNotifications(characteristic)) {
                            diagnostic(
                                "Could not enable notifications on " +
                                    shortUuid(characteristic.uuid),
                            )
                        }
                    }
                    val mtuResult = CompletableDeferred<Int>()
                    mtuDeferred = mtuResult
                    if (!gatt.requestMtu(MAX_MTU)) {
                        diagnostic("MTU request was rejected")
                    }
                    val negotiated = withTimeoutOrNull(2_000) { mtuResult.await() }
                    if (negotiated != null) {
                        mtu = negotiated
                        diagnostic("MTU $negotiated")
                    } else {
                        diagnostic("Using the default MTU")
                    }
                    ready?.complete(Result.success(Unit))
                } catch (e: Exception) {
                    fail(e.message ?: "could not open the TouchGUI channels")
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (this@TouchGuiTransport.gatt !== gatt) return
            this@TouchGuiTransport.mtu = mtu
            mtuDeferred?.complete(mtu)
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (this@TouchGuiTransport.gatt !== gatt) return
            pendingWrite?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            if (this@TouchGuiTransport.gatt !== gatt) return
            if (descriptor.uuid == CCCD) {
                pendingDescriptor?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (this@TouchGuiTransport.gatt !== gatt) return
            notifications.trySend(value)
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                if (this@TouchGuiTransport.gatt !== gatt) return
                characteristic.value?.let { notifications.trySend(it) }
            }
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

    private fun shortUuid(uuid: UUID): String {
        val text = uuid.toString()
        return if (text.startsWith("0000") && text.endsWith("-0000-1000-8000-00805f9b34fb")) {
            "0x" + text.substring(4, 8)
        } else {
            text
        }
    }

    companion object {
        val SERVICE_27F0: UUID = uuid(0x27F0)
        val SERVICE_2760: UUID = uuid(0x2760)
        val SERVICE_0AF0: UUID = uuid(0x0AF0)
        val CHAR_27F1: UUID = uuid(0x27F1)
        val CHAR_27F2: UUID = uuid(0x27F2)
        val CHAR_27F6: UUID = uuid(0x27F6)
        val CHAR_27F7: UUID = uuid(0x27F7)
        val CHAR_0AF1: UUID = uuid(0x0AF1)
        val CHAR_0AF6: UUID = uuid(0x0AF6)
        val CHAR_2761: UUID = uuid(0x2761)
        val CHAR_2762: UUID = uuid(0x2762)
        val CHAR_2763: UUID = uuid(0x2763)
        val CHAR_2764: UUID = uuid(0x2764)
        val CCCD: UUID = uuid(0x2902)

        private const val MAX_MTU = 247
        private const val DEFAULT_BATCH = 10
        private const val WRITE_PACING_MS = 12L
        private const val WRITE_TIMEOUT_MS = 1_500L

        fun uuid(short: Int): UUID =
            UUID.fromString(String.format("0000%04x-0000-1000-8000-00805f9b34fb", short))
    }
}