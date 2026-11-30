package com.openboat.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.openboat.app.ble.ApexBleTransport
import com.openboat.app.ble.BleScanner
import com.openboat.app.ble.FoundDevice
import com.openboat.app.ble.TransportState
import com.openboat.app.databinding.ActivityMainBinding
import com.openboat.app.face.FaceComposer
import com.openboat.app.protocol.Crc16
import com.openboat.app.protocol.DialBuilder
import com.openboat.app.protocol.OtaResult
import com.openboat.app.protocol.OtaSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val scanner by lazy { BleScanner(this) }

    private var transport: ApexBleTransport? = null
    private var selectedBitmap: Bitmap? = null
    private var scanJob: Job? = null
    private var uploading = false

    private val logBuilder = StringBuilder()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        if (grants.values.all { it } || hasBlePermissions()) {
            ensurePermissionsThenScan()
        } else {
            toast(getString(R.string.bluetooth_required))
        }
    }

    private val enableBluetoothLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        if (scanner.isEnabled) startScan() else toast(getString(R.string.enable_bluetooth))
    }

    private val imageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) loadImage(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val labels = ArrayAdapter.createFromResource(
            this,
            R.array.pixel_type_labels,
            android.R.layout.simple_spinner_item,
        )
        labels.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spPixelType.adapter = labels

        loadPrefs()

        binding.btnScan.setOnClickListener { ensurePermissionsThenScan() }
        binding.btnPickImage.setOnClickListener { imageLauncher.launch("image/*") }
        binding.btnUpload.setOnClickListener { startUpload() }
        binding.btnCopyLog.setOnClickListener { copyLog() }

        log("OpenBoat ready")
    }

    override fun onDestroy() {
        scanJob?.cancel()
        transport?.close()
        transport = null
        selectedBitmap?.recycle()
        selectedBitmap = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- scanning

    private fun ensurePermissionsThenScan() {
        if (!hasBlePermissions()) {
            permissionLauncher.launch(requiredPermissions())
            return
        }
        if (!scanner.isEnabled) {
            requestEnableBluetooth()
            return
        }
        startScan()
    }

    private fun requestEnableBluetooth() {
        toast(getString(R.string.enable_bluetooth))
        try {
            enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } catch (_: Exception) {
            // Some builds disallow the prompt; the user can enable it manually.
        }
    }

    private fun startScan() {
        if (scanJob?.isActive == true) return

        binding.txtStatus.text = getString(R.string.scanning)
        binding.deviceList.removeAllViews()

        scanJob = lifecycleScope.launch {
            val results = try {
                scanner.scan(SCAN_TIMEOUT_MS) { found ->
                    if (isRelevant(found)) {
                        runOnUiThread { addDeviceButton(found) }
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }

            if (isFinishing || isDestroyed) return@launch

            val visible = results.filter { isRelevant(it) }
            binding.deviceList.removeAllViews()
            visible.forEach { addDeviceButton(it) }
            binding.txtStatus.text = if (visible.isEmpty()) {
                getString(R.string.no_watches)
            } else {
                getString(R.string.scan_done, visible.size)
            }
        }
    }

    /**
     * Keeps the scan list useful: named devices, plus anything advertising a
     * service or manufacturer data (a watch without a name still shows up).
     */
    private fun isRelevant(found: FoundDevice): Boolean =
        !found.name.isNullOrBlank() ||
            found.manufacturerIds.isNotEmpty() ||
            found.advertisedServices.isNotEmpty()

    private fun addDeviceButton(found: FoundDevice) {
        val label = found.name ?: getString(R.string.unnamed_device)
        val button = MaterialButton(
            this,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle,
        )
        button.text = "$label\n${found.address} \u00B7 ${found.rssi} dBm" +
            describeAdvertisement(found)
        button.isAllCaps = false
        button.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        button.setOnClickListener {
            log("Selected $label (${found.address})")
            log(describeAdvertisement(found).trim().ifEmpty { "No advertised services" })
            connectTo(found)
        }

        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(4) }
        binding.deviceList.addView(button, params)
    }

    // -------------------------------------------------------------- connection

    private fun connectTo(found: FoundDevice) {
        if (uploading) return

        transport?.close()
        val connection = ApexBleTransport(this)
        transport = connection
        connection.onDiagnostic = { line -> runOnUiThread { log(line) } }
        binding.txtStatus.text = getString(R.string.connecting)
        binding.btnUpload.isEnabled = false
        log("Connecting to ${found.name ?: found.address} (${found.address})")

        lifecycleScope.launch {
            val connected = withContext(Dispatchers.IO) {
                connection.connect(found.result.device)
            }

            if (isFinishing || isDestroyed) {
                connection.close()
                return@launch
            }

            if (connected) {
                binding.txtStatus.text =
                    getString(R.string.connected_to, found.name ?: found.address)
                binding.btnUpload.isEnabled = true
                log("Connected; OTA channel ready")
            } else {
                binding.txtStatus.text = getString(R.string.not_connected)
                val reason = (connection.state.value as? TransportState.Failed)?.message
                    ?: "unknown error"
                log("Connection failed: $reason")
                log(getString(R.string.connect_failed_hint))
                if (transport === connection) transport = null
                connection.close()
            }
        }
    }

    // ------------------------------------------------------------ image picking

    private fun loadImage(uri: Uri) {
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) { decodeSampled(uri, MAX_SOURCE_SIDE) }
            if (bitmap == null) {
                toast(getString(R.string.image_failed))
                return@launch
            }
            val previous = selectedBitmap
            selectedBitmap = bitmap
            binding.imgPreview.setImageBitmap(bitmap)
            previous?.recycle()
            log("Image loaded: ${bitmap.width}x${bitmap.height}")
        }
    }

    private fun decodeSampled(uri: Uri, maxSide: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null
            }

            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > maxSide) {
                sample *= 2
            }
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            }
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    // ----------------------------------------------------------------- upload

    private fun startUpload() {
        if (uploading) return

        val connection = transport
        if (connection == null || connection.state.value !is TransportState.Connected) {
            toast(getString(R.string.connect_first))
            return
        }
        val source = selectedBitmap ?: run {
            toast(getString(R.string.choose_first))
            return
        }

        val width = binding.edtWidth.text.toString().toIntOrNull() ?: 0
        val height = binding.edtHeight.text.toString().toIntOrNull() ?: 0
        if (width !in 32..1023 || height !in 32..1023) {
            toast(getString(R.string.invalid_size))
            return
        }
        val pixelType = binding.spPixelType.selectedItemPosition.coerceIn(0, 2)
        savePrefs(width, height, pixelType)

        uploading = true
        binding.btnScan.isEnabled = false
        binding.btnPickImage.isEnabled = false
        binding.btnUpload.isEnabled = false
        binding.progress.visibility = View.VISIBLE
        binding.progress.progress = 0
        binding.txtProgress.visibility = View.VISIBLE
        binding.txtProgress.text = getString(R.string.percent, 0)
        log("Building ${width}x${height} face (pixelType $pixelType)")

        lifecycleScope.launch {
            val face = try {
                withContext(Dispatchers.IO) {
                    val layers = FaceComposer.compose(source, width, height, pixelType)
                    DialBuilder.build(
                        screenWidth = width,
                        screenHeight = height,
                        background = layers.background,
                        preview = layers.preview,
                        hour = layers.hour,
                        minute = layers.minute,
                        second = layers.second,
                        pixelType = pixelType,
                        timestampMillis = System.currentTimeMillis(),
                    )
                }
            } catch (e: Exception) {
                finishUpload(getString(R.string.build_failed, e.message ?: e.javaClass.simpleName))
                return@launch
            }

            log(
                "Built ${face.size} bytes, CRC 0x%04X".format(
                    Crc16.value(face, face.size, skip4 = true),
                ),
            )

            val result = try {
                withContext(Dispatchers.IO) {
                    OtaSession(connection).upload(face) { percent ->
                        runOnUiThread {
                            binding.progress.progress = percent
                            binding.txtProgress.text = getString(R.string.percent, percent)
                        }
                    }
                }
            } catch (e: Exception) {
                OtaResult.Failed(e.message ?: e.javaClass.simpleName)
            }

            if (isFinishing || isDestroyed) return@launch

            when (result) {
                is OtaResult.Success -> {
                    binding.progress.progress = 100
                    binding.txtProgress.text = getString(R.string.percent, 100)
                    log("Upload complete")
                    toast(getString(R.string.upload_success))
                    uploading = false
                    restoreButtons(connection)
                }

                is OtaResult.Rejected -> {
                    finishUpload(getString(R.string.upload_rejected, result.status.name))
                }

                is OtaResult.Failed -> {
                    finishUpload(getString(R.string.upload_failed, result.message))
                }
            }
        }
    }

    private fun finishUpload(message: String) {
        log(message)
        toast(message)
        uploading = false
        binding.progress.visibility = View.GONE
        binding.txtProgress.visibility = View.GONE
        transport?.let { restoreButtons(it) }
    }

    private fun restoreButtons(connection: ApexBleTransport) {
        binding.btnScan.isEnabled = true
        binding.btnPickImage.isEnabled = true
        binding.btnUpload.isEnabled = connection.state.value is TransportState.Connected
    }

    // ------------------------------------------------------------- preferences

    private fun loadPrefs() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        binding.edtWidth.setText(prefs.getInt(KEY_WIDTH, 240).toString())
        binding.edtHeight.setText(prefs.getInt(KEY_HEIGHT, 240).toString())
        binding.spPixelType.setSelection(prefs.getInt(KEY_PIXEL_TYPE, 0).coerceIn(0, 2))
    }

    private fun savePrefs(width: Int, height: Int, pixelType: Int) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putInt(KEY_WIDTH, width)
            .putInt(KEY_HEIGHT, height)
            .putInt(KEY_PIXEL_TYPE, pixelType)
            .apply()
    }

    // ------------------------------------------------------------------ utils

    private fun hasBlePermissions(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_SCAN,
            ) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.BLUETOOTH_CONNECT,
                ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
        }

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun log(message: String) {
        if (!::binding.isInitialized) return
        logBuilder.append(timeFormat.format(Date())).append("  ").append(message).append('\n')
        if (logBuilder.length > MAX_LOG_CHARS) {
            logBuilder.delete(0, logBuilder.length - MAX_LOG_CHARS)
        }
        binding.txtLog.text = logBuilder
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /**
     * Summarises what a scan record advertised. The watch may list its GATT
     * services here even before we connect, which helps identify the stack
     * when a connection later fails to expose 0x9900.
     */
    private fun describeAdvertisement(found: FoundDevice): String {
        val builder = StringBuilder()
        if (found.advertisedServices.isNotEmpty()) {
            builder.append("\nadv: ")
            builder.append(found.advertisedServices.joinToString(", ") { shortUuid(it) })
        }
        if (found.manufacturerIds.isNotEmpty()) {
            builder.append("\nmfr: ")
            builder.append(found.manufacturerIds.joinToString(", ") { "0x%04X".format(it) })
        }
        return builder.toString()
    }

    private fun shortUuid(uuid: String): String {
        val lower = uuid.lowercase(Locale.US)
        if (lower.length == 36 && lower.startsWith("0000") && lower.endsWith("-0000-1000-8000-00805f9b34fb")) {
            return "0x" + lower.substring(4, 8)
        }
        return lower
    }

    private fun copyLog() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        if (clipboard == null) {
            toast(getString(R.string.copy_failed))
            return
        }
        clipboard.setPrimaryClip(
            android.content.ClipData.newPlainText("OpenBoat log", logBuilder.toString()),
        )
        toast(getString(R.string.copied_log))
    }

    private companion object {
        const val PREFS = "openboat"
        const val KEY_WIDTH = "width"
        const val KEY_HEIGHT = "height"
        const val KEY_PIXEL_TYPE = "pixel_type"
        const val SCAN_TIMEOUT_MS = 12_000L
        const val MAX_SOURCE_SIDE = 2048
        const val MAX_LOG_CHARS = 20_000
    }
}