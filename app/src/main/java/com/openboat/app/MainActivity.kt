package com.openboat.app

import android.Manifest
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.openboat.app.ble.ApexBleTransport
import com.openboat.app.ble.BleScanner
import com.openboat.app.ble.FoundDevice
import com.openboat.app.ble.TouchGuiTransport
import com.openboat.app.ble.TransportState
import com.openboat.app.databinding.ActivityMainBinding
import com.openboat.app.databinding.ItemStylePreviewBinding
import com.openboat.app.face.FaceComposer
import com.openboat.app.protocol.Crc16
import com.openboat.app.protocol.DialBuilder
import com.openboat.app.protocol.OtaResult
import com.openboat.app.protocol.OtaSession
import com.openboat.app.protocol.Rgb565
import com.openboat.app.protocol.TouchGuiProtocol
import com.openboat.app.protocol.WatchTemplate
import com.openboat.app.template.BoAtTemplateSource
import com.openboat.app.ui.AccentSwatchView
import com.openboat.app.ui.UiMotion
import com.openboat.app.ui.WatchPreviewView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val scanner by lazy { BleScanner(this) }

    private var transport: ApexBleTransport? = null
    private var touchTransport: TouchGuiTransport? = null
    private var selectedBitmap: Bitmap? = null
    private var templateBytes: ByteArray? = null

    /**
     * True when [templateBytes] is not a Variant A dial. Such a file (for
     * example an Actions/CMF scene container) is uploaded untouched.
     */
    private var rawTemplateMode = false
    private var scanJob: Job? = null
    private var uploading = false
    private var touchDevice = false
    private var connected = false
    private var touchInfo: TouchGuiProtocol.DeviceInfo? = null
    private var touchWatchName: String? = null

    private var currentTimePosition = 7
    private var currentAccent: Int = 0xFFE5484D.toInt()
    private var accentAnimator: ValueAnimator? = null
    private var currentTab = -1
    private val styleTiles = mutableListOf<Pair<Int, ItemStylePreviewBinding>>()
    private val accentSwatches = mutableListOf<Pair<Int, AccentSwatchView>>()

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

    private val templateLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) loadTemplate(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge()

        val labels = ArrayAdapter.createFromResource(
            this,
            R.array.pixel_type_labels,
            android.R.layout.simple_spinner_item,
        )
        labels.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spPixelType.adapter = labels

        loadPrefs()
        initPreview()
        setupHealth()
        setupHome()
        setupNavigation()

        binding.btnScan.setOnClickListener { ensurePermissionsThenScan() }
        binding.btnPickImage.setOnClickListener { imageLauncher.launch("image/*") }
        binding.btnPickTemplate.setOnClickListener { templateLauncher.launch(arrayOf("*/*")) }
        binding.btnBoatTemplate.setOnClickListener { importBoatTemplate() }
        binding.btnBoatVariantB.setOnClickListener { importBoatVariantB() }
        binding.btnUpload.setOnClickListener { startUpload() }
        binding.btnCopyLog.setOnClickListener { copyLog() }
        binding.btnSyncNow.setOnClickListener { syncNow() }
        binding.btnFindWatch.setOnClickListener { findWatch() }

        UiMotion.pressAll(
            binding.btnSyncNow,
            binding.btnFindWatch,
            binding.btnScan,
            binding.btnUpload,
            binding.btnPickImage,
            binding.btnPickTemplate,
            binding.btnBoatTemplate,
            binding.btnCopyLog,
        )

        log("OpenBoat ready")
    }

    /**
     * Draws behind the system bars (Android 15 enforces this) and then pads the
     * root by the real status/navigation/cutout insets. Without this the clock
     * sat under the status bar and the bottom nav under the gesture pill.
     */
    private fun applyEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    override fun onDestroy() {
        scanJob?.cancel()
        transport?.close()
        transport = null
        touchTransport?.close()
        touchTransport = null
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

        closeConnections()
        touchDevice = detectTouchGui(found)
        binding.apexOptions.visibility = if (touchDevice) View.GONE else View.VISIBLE
        binding.touchPanel.visibility = if (touchDevice) View.VISIBLE else View.GONE
        binding.btnUpload.setText(if (touchDevice) R.string.apply_to_watch else R.string.build_upload)
        log(
            "Selected stack: " +
                if (touchDevice) "TouchGUI" else "Apex/FitCloud Pro",
        )
        if (touchDevice) connectTouch(found) else connectApex(found)
    }

    private fun closeConnections() {
        transport?.close()
        transport = null
        touchTransport?.close()
        touchTransport = null
        connected = false
        touchInfo = null
        touchWatchName = null
        binding.btnUpload.isEnabled = false
    }

    /**
     * TouchGUI watches advertise `0x27f0` (and often `0x2760`) and use the
     * `0x4241` ("BA") manufacturer id. Older TouchElx models may only expose
     * the name.
     */
    private fun detectTouchGui(found: FoundDevice): Boolean {
        val services = found.advertisedServices.map { it.lowercase(Locale.US) }
        return services.any { it.endsWith("000027f0-0000-1000-8000-00805f9b34fb") } ||
            services.any { it.endsWith("00002760-0000-1000-8000-00805f9b34fb") } ||
            found.manufacturerIds.contains(0x4241) ||
            found.name?.contains("MAGMA", ignoreCase = true) == true
    }

    private fun connectApex(found: FoundDevice) {
        val connection = ApexBleTransport(this)
        transport = connection
        connection.onDiagnostic = { line -> runOnUiThread { log(line) } }
        binding.txtStatus.text = getString(R.string.connecting)
        binding.btnUpload.isEnabled = false
        log("Connecting to ${found.name ?: found.address} (${found.address})")

        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                connection.connect(found.result.device)
            }

            if (isFinishing || isDestroyed) {
                connection.close()
                return@launch
            }

            if (ok) {
                connected = true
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

    private fun connectTouch(found: FoundDevice) {
        val connection = TouchGuiTransport(this)
        touchTransport = connection
        connection.onDiagnostic = { line -> runOnUiThread { log(line) } }
        binding.txtStatus.text = getString(R.string.connecting)
        binding.btnUpload.isEnabled = false
        log("Connecting to ${found.name ?: found.address} (${found.address})")

        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                connection.connect(found.result.device)
            }

            if (isFinishing || isDestroyed) {
                connection.close()
                return@launch
            }

            if (!ok) {
                binding.txtStatus.text = getString(R.string.not_connected)
                val reason = (connection.state.value as? TransportState.Failed)?.message
                    ?: "unknown error"
                log("Connection failed: $reason")
                log(getString(R.string.connect_failed_hint))
                if (touchTransport === connection) touchTransport = null
                connection.close()
                return@launch
            }

            connected = true
            binding.txtStatus.text =
                getString(R.string.connected_to, found.name ?: found.address)
            binding.btnUpload.isEnabled = true
            log("Connected; running TouchGUI handshake")

            val info = try {
                withContext(Dispatchers.IO) { connection.initialize() }
            } catch (e: Exception) {
                log("Handshake failed: ${e.message ?: e.javaClass.simpleName}")
                toast(getString(R.string.touch_handshake_failed))
                connection.close()
                if (touchTransport === connection) touchTransport = null
                connected = false
                binding.btnUpload.isEnabled = false
                return@launch
            }

            if (isFinishing || isDestroyed) return@launch

            touchInfo = info
            touchWatchName = found.name

            val watchName = (found.name ?: getString(R.string.watch_fallback)).uppercase(Locale.US)
            binding.txtFacesWatch.text = watchName
            binding.txtHomeSynced.text = getString(R.string.home_synced_now)

            binding.touchPanel.visibility = View.VISIBLE
            binding.txtTouchInfo.text = getString(
                R.string.touch_info,
                info.screenWidth,
                info.screenHeight,
                info.protocolVersion,
            )
            binding.clockPreview.panelAspect = info.screenWidth.toFloat() / info.screenHeight
            binding.txtPanelInfo.text = getString(
                R.string.panel_info,
                info.screenWidth,
                info.screenHeight,
            )
            log(
                "Watch: id=${info.id}, platform=${info.platform}, " +
                    "protocol=${info.protocolVersion}, " +
                    "${info.screenWidth}x${info.screenHeight}",
            )

            try {
                val dials = withContext(Dispatchers.IO) { connection.listDials() }
                log(
                    "Installed dials: " + if (dials.isEmpty()) {
                        "none"
                    } else {
                        dials.joinToString { "0x%08X(flag %d)".format(it.id, it.flag) }
                    },
                )
            } catch (e: Exception) {
                log("Dial list unavailable: ${e.message ?: e.javaClass.simpleName}")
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
            binding.clockPreview.photo = bitmap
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

    // ---------------------------------------------------------------- template

    private fun loadTemplate(uri: Uri) {
        lifecycleScope.launch {
            val loaded = try {
                withContext(Dispatchers.IO) { readTemplate(uri) }
            } catch (e: Exception) {
                log("Template failed: ${e.message ?: e.javaClass.simpleName}")
                null
            }

            if (loaded == null) {
                toast(getString(R.string.template_failed))
                return@launch
            }

            applyTemplate(loaded.first, loaded.second, "file")
        }
    }

    /**
     * Pulls the matching template out of the user's own boAt Wearables
     * installation. The vendor app ships them as nested ZIPs in its APK.
     */
    private fun importBoatTemplate() {
        if (uploading) return
        val info = touchInfo ?: run {
            toast(getString(R.string.connect_first))
            return
        }
        val source = BoAtTemplateSource(this)
        if (!source.isInstalled()) {
            toast(getString(R.string.boat_not_installed))
            return
        }

        lifecycleScope.launch {
            val loaded = try {
                withContext(Dispatchers.IO) {
                    source.extract(touchWatchName, info.screenWidth, info.screenHeight)?.let {
                        Triple(
                            it.watchBytes,
                            runCatching { WatchTemplate.parse(it.watchBytes) }.getOrNull(),
                            it.project,
                        )
                    }
                }
            } catch (e: Exception) {
                log("boAt template failed: ${e.message ?: e.javaClass.simpleName}")
                null
            }

            if (isFinishing || isDestroyed) return@launch
            if (loaded == null) {
                toast(getString(R.string.boat_template_failed))
                return@launch
            }

            applyTemplate(loaded.first, loaded.second, "boAt app (${loaded.third})")
        }
    }

    /**
     * Firmware test: pull the 240x282 Variant B (Actions/CMF scene) dial out of
     * the boAt app and upload it unchanged. If the watch draws it, the Magma
     * accepts the richer scene format; if not, it is ignored.
     */
    private fun importBoatVariantB() {
        if (uploading) return
        val source = BoAtTemplateSource(this)
        if (!source.isInstalled()) {
            toast(getString(R.string.boat_not_installed))
            return
        }

        lifecycleScope.launch {
            val bytes = try {
                withContext(Dispatchers.IO) { source.extractProject(VARIANT_B_PROJECT) }
            } catch (e: Exception) {
                log("Variant B import failed: ${e.message ?: e.javaClass.simpleName}")
                null
            }

            if (isFinishing || isDestroyed) return@launch
            if (bytes == null) {
                toast(getString(R.string.boat_template_failed))
                return@launch
            }

            applyTemplate(bytes, null, "boAt app ($VARIANT_B_PROJECT, Variant B)")
            toast(getString(R.string.variant_b_warning))
        }
    }

    private fun applyTemplate(bytes: ByteArray, template: WatchTemplate?, source: String) {
        templateBytes = bytes
        rawTemplateMode = template == null
        if (template == null) {
            binding.txtTemplate.text = getString(R.string.template_raw, bytes.size)
            log("Raw template from $source: ${bytes.size} bytes (unrecognized; uploads unchanged)")
            return
        }
        binding.txtTemplate.text = getString(
            R.string.template_summary,
            template.screenWidth,
            template.screenHeight,
            template.mainImage.width,
            template.mainImage.height,
            template.images.size,
        )
        binding.clockPreview.panelAspect = template.screenWidth.toFloat() / template.screenHeight
        binding.txtPanelInfo.text = getString(
            R.string.panel_info,
            template.screenWidth,
            template.screenHeight,
        )
        selectStyle(
            if (template.style in TIME_POSITIONS) template.style else 1,
            animate = false,
        )
        log(
            "Template loaded from $source: ${template.screenWidth}x${template.screenHeight}, " +
                "${template.images.size} image(s), ${bytes.size} bytes, " +
                "style ${template.style}",
        )
    }

    // ------------------------------------------------------------ preview UI

    private fun initPreview() {
        binding.homeClock.stackedClock = true
        binding.homeClock.live = true
        binding.clockPreview.panelAspect = 240f / 282f
        binding.clockPreview.live = true
        binding.clockPreview.timePosition = currentTimePosition
        binding.clockPreview.accent = currentAccent
        buildStyleLibrary()
        buildAccentRow()
        selectStyle(currentTimePosition, animate = false)
        selectAccent(currentAccent, animate = false)
    }

    private fun buildStyleLibrary() {
        binding.styleRow.removeAllViews()
        styleTiles.clear()
        (TIME_POSITIONS + CUSTOM_STYLE_POSITIONS).forEach { position ->
            val item = ItemStylePreviewBinding.inflate(layoutInflater, binding.styleRow, false)
            item.thumbPreview.panelAspect = 240f / 282f
            item.thumbPreview.live = false
            item.thumbPreview.setFixedTime(12, 30)
            item.thumbPreview.timePosition = position
            item.thumbPreview.accent = currentAccent
            item.thumbLabel.text = styleLabel(position)
            item.thumbRoot.contentDescription =
                getString(R.string.style_description, styleLabel(position))
            item.thumbRoot.setOnClickListener { selectStyle(position) }
            binding.styleRow.addView(item.thumbRoot)
            styleTiles.add(position to item)
        }
    }

    private fun buildAccentRow() {
        binding.accentRow.removeAllViews()
        accentSwatches.clear()
        val size = dp(40)
        ACCENT_COLORS.forEach { color ->
            val swatch = AccentSwatchView(this)
            swatch.color = color
            swatch.contentDescription = String.format(Locale.US, "#%06X", color and 0xFFFFFF)
            swatch.layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginEnd = dp(18)
            }
            swatch.setOnClickListener { selectAccent(color) }
            binding.accentRow.addView(swatch)
            accentSwatches.add(color to swatch)
        }
    }

    private fun selectStyle(position: Int, animate: Boolean = true) {
        currentTimePosition = position
        styleTiles.forEach { (tilePosition, item) ->
            val tileRes = when {
                tilePosition == position -> R.drawable.bg_style_tile_selected
                tilePosition in CUSTOM_STYLE_POSITIONS -> R.drawable.bg_custom_style_tile
                else -> R.drawable.bg_style_tile
            }
            item.thumbFrame.setBackgroundResource(tileRes)
        }
        
        // Update spinner selection for real watch styles only
        if (position in TIME_POSITIONS) {
            val index = TIME_POSITIONS.indexOf(position)
            if (index >= 0) binding.spTouchStyle.setSelection(index + 1)
        }

        binding.clockPreview.animate().cancel()
        if (!animate || !ValueAnimator.areAnimatorsEnabled()) {
            binding.clockPreview.timePosition = position
            binding.clockPreview.alpha = 1f
            binding.clockPreview.scaleX = 1f
            binding.clockPreview.scaleY = 1f
            return
        }
        binding.clockPreview.animate()
            .alpha(0f)
            .scaleX(0.985f)
            .scaleY(0.985f)
            .setDuration(110L)
            .setInterpolator(UiMotion.EASE)
            .withEndAction {
                binding.clockPreview.timePosition = position
                binding.clockPreview.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(220L)
                    .setInterpolator(UiMotion.EASE)
                    .start()
            }
            .start()
    }

    private fun selectAccent(color: Int, animate: Boolean = true) {
        currentAccent = color
        accentSwatches.forEach { (swatchColor, swatch) ->
            swatch.setSelectedAnimated(swatchColor == color, animate)
        }
        binding.edtTouchColor.setText(String.format(Locale.US, "%06X", color and 0xFFFFFF))

        accentAnimator?.cancel()
        val from = binding.clockPreview.accent
        if (!animate || from == color || !ValueAnimator.areAnimatorsEnabled()) {
            applyAccent(color)
            return
        }
        accentAnimator = ValueAnimator.ofObject(ArgbEvaluator(), from, color).apply {
            duration = 240L
            interpolator = UiMotion.EASE
            addUpdateListener { applyAccent(it.animatedValue as Int) }
            start()
        }
    }

    private fun applyAccent(color: Int) {
        binding.clockPreview.accent = color
        styleTiles.forEach { (_, item) -> item.thumbPreview.accent = color }
    }

    private fun styleLabel(position: Int): String {
        return when (position) {
            in TIME_POSITIONS -> {
                val index = TIME_POSITIONS.indexOf(position).coerceAtLeast(0)
                getString(R.string.style_label, index + 1)
            }
            in CUSTOM_STYLE_POSITIONS -> {
                val index = CUSTOM_STYLE_POSITIONS.indexOf(position) + TIME_POSITIONS.size + 1
                getString(R.string.custom_style_label, index - TIME_POSITIONS.size)
            }
            else -> "Style $position"
        }
    }

    // ------------------------------------------------------------ navigation

    private fun setupNavigation() {
        binding.navHome.setOnClickListener { showTab(TAB_HOME) }
        binding.navHealth.setOnClickListener { showTab(TAB_HEALTH) }
        binding.navFaces.setOnClickListener { showTab(TAB_FACES) }
        binding.navDevice.setOnClickListener { showTab(TAB_DEVICE) }
        showTab(TAB_HOME, animate = false)
    }

    private fun showTab(tab: Int, animate: Boolean = true) {
        if (tab == currentTab) return
        val screens = listOf(
            binding.screenHome,
            binding.screenHealth,
            binding.screenFaces,
            binding.screenDevice,
        )
        val incoming = screens.getOrNull(tab) ?: return
        val outgoing = screens.getOrNull(currentTab)
        currentTab = tab
        updateNav(tab, animate)

        if (!animate || !ValueAnimator.areAnimatorsEnabled()) {
            screens.forEach { screen ->
                screen.animate().cancel()
                screen.visibility = if (screen === incoming) View.VISIBLE else View.GONE
                screen.alpha = 1f
                screen.translationY = 0f
            }
            return
        }

        outgoing?.let { UiMotion.exit(it) }
        UiMotion.enter(incoming)
    }

    private fun updateNav(tab: Int, animate: Boolean) {
        val labels = listOf(
            binding.navHome,
            binding.navHealth,
            binding.navFaces,
            binding.navDevice,
        )
        val active = ContextCompat.getColor(this, R.color.text_primary)
        val inactive = ContextCompat.getColor(this, R.color.text_secondary)
        labels.forEachIndexed { index, label ->
            val color = if (index == tab) active else inactive
            if (animate) {
                UiMotion.animateTextColor(label, color)
                label.animate().alpha(if (index == tab) 1f else 0.78f)
                    .setDuration(220L)
                    .setInterpolator(UiMotion.EASE)
                    .start()
            } else {
                label.setTextColor(color)
                label.alpha = if (index == tab) 1f else 0.78f
            }
        }

        moveIndicator(tab, animate)
    }

    private fun moveIndicator(tab: Int, animate: Boolean) {
        if (binding.navRow.width == 0) {
            binding.navRow.doOnLayout { moveIndicator(tab, animate = false) }
            return
        }
        val labels = listOf(
            binding.navHome,
            binding.navHealth,
            binding.navFaces,
            binding.navDevice,
        )
        val target = labels.getOrNull(tab) ?: return
        val targetX = target.left + target.width / 2f - binding.navIndicator.width / 2f
        if (animate) {
            binding.navIndicator.animate()
                .x(targetX)
                .setDuration(280L)
                .setInterpolator(UiMotion.EASE)
                .start()
        } else {
            binding.navIndicator.animate().cancel()
            binding.navIndicator.x = targetX
        }
    }

    // ------------------------------------------------------------ home/health

    private fun setupHome() {
        val data = HEALTH_DAY
        binding.txtHomeSteps.text = formatCount(data.steps)
        binding.txtHomeHr.text = getString(R.string.value_bpm, data.heartRate).uppercase(Locale.US)
        binding.txtHomeSleep.text = formatSleep(data.sleepMinutes).uppercase(Locale.US)
        binding.txtHomeSpo2.text = getString(R.string.value_percent, data.spo2)
        binding.txtHomeBattery.text = getString(R.string.value_percent, DEMO_BATTERY)
        binding.txtHomeDuration.text = getString(R.string.home_duration, DEMO_BATTERY_DAYS)
        binding.txtHomeSynced.text = getString(R.string.home_not_connected)
    }

    private fun setupHealth() {
        binding.txtTabDay.setOnClickListener { selectHealthTab(TAB_DAY) }
        binding.txtTabWeek.setOnClickListener { selectHealthTab(TAB_WEEK) }
        binding.txtTabMonth.setOnClickListener { selectHealthTab(TAB_MONTH) }
        selectHealthTab(TAB_WEEK)
    }

    private fun selectHealthTab(index: Int) {
        val data = when (index) {
            TAB_DAY -> HEALTH_DAY
            TAB_MONTH -> HEALTH_MONTH
            else -> HEALTH_WEEK
        }
        binding.txtHealthGoal.text = getString(R.string.health_goal, formatCount(data.goal))
        binding.healthSteps.text = formatCount(data.steps)
        binding.healthChart.values = data.chart
        binding.healthChart.highlightIndex = data.chart.size - 1
        binding.txtHealthHr.text = getString(R.string.value_bpm, data.heartRate)
        binding.txtHealthSpo2.text = getString(R.string.value_percent, data.spo2)
        binding.txtHealthSleep.text = formatSleep(data.sleepMinutes)
        binding.txtHealthStress.text = getString(R.string.health_stress_low)
        val active = ContextCompat.getColor(this, R.color.text_primary)
        val inactive = ContextCompat.getColor(this, R.color.text_secondary)
        binding.txtTabDay.setTextColor(if (index == TAB_DAY) active else inactive)
        binding.txtTabWeek.setTextColor(if (index == TAB_WEEK) active else inactive)
        binding.txtTabMonth.setTextColor(if (index == TAB_MONTH) active else inactive)
    }

    private fun formatCount(value: Int): String = String.format(Locale.US, "%,d", value)

    private fun formatSleep(minutes: Int): String =
        String.format(Locale.US, "%d:%02d h", minutes / 60, minutes % 60)

    private fun findWatch() {
        showTab(TAB_DEVICE)
        ensurePermissionsThenScan()
    }

    private fun syncNow() {
        if (connected) {
            binding.txtHomeSynced.text = getString(R.string.home_synced_now)
            toast(getString(R.string.sync_unavailable))
        } else {
            showTab(TAB_DEVICE)
            ensurePermissionsThenScan()
        }
    }

    private fun readTemplate(uri: Uri): Pair<ByteArray, WatchTemplate?>? {
        val raw = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val watch = extractWatchFile(raw) ?: raw
        val parsed = runCatching { WatchTemplate.parse(watch) }.getOrNull()
        return watch to parsed
    }

    /** Accepts a `.watch` file or a boAt-style ZIP containing `cfg_res.watch`. */
    private fun extractWatchFile(raw: ByteArray): ByteArray? {
        if (raw.size < 4 || raw[0] != 'P'.code.toByte() || raw[1] != 'K'.code.toByte()) {
            return null
        }
        ZipInputStream(ByteArrayInputStream(raw)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = entry.name.lowercase(Locale.US)
                if (name.endsWith("cfg_res.watch") || name.endsWith(".watch")) {
                    return zip.readBytes()
                }
            }
        }
        return null
    }

    // ----------------------------------------------------------------- upload

    private fun startUpload() {
        if (uploading) return
        if (touchDevice) startTouchUpload() else startApexUpload()
    }

    private fun startApexUpload() {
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
        binding.clockPreview.panelAspect = width.toFloat() / height
        binding.txtPanelInfo.text = getString(R.string.panel_info, width, height)

        beginUpload()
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
                    restoreButtons()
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

    /**
     * TouchGUI path: patch the user-supplied `.watch` template in place and
     * upload it as `cfg_res.watch` (type 19).
     */
    private fun startTouchUpload() {
        val connection = touchTransport
        if (connection == null || !connected) {
            toast(getString(R.string.connect_first))
            return
        }
        val rawTemplate = templateBytes ?: run {
            toast(getString(R.string.choose_template_first))
            return
        }
        if (rawTemplateMode) {
            beginUpload()
            log(
                "Uploading raw .watch: ${rawTemplate.size} bytes " +
                    "(no photo patch, cloud dial type)",
            )
            uploadPatchedDial(connection, rawTemplate, TouchGuiProtocol.DIAL_TYPE_CLOUD)
            return
        }
        val source = selectedBitmap ?: run {
            toast(getString(R.string.choose_first))
            return
        }
        val template = try {
            WatchTemplate.parse(rawTemplate)
        } catch (e: Exception) {
            toast(getString(R.string.template_failed))
            log("Template parse failed: ${e.message}")
            return
        }
        val style = selectedStyle(template)
        val color = try {
            parseColor(binding.edtTouchColor.text.toString())
        } catch (e: Exception) {
            toast(getString(R.string.invalid_colour))
            return
        }
        val clockOffsetX = binding.edtLayoutX.text.toString().trim()
            .toIntOrNull()?.coerceIn(-120, 120) ?: 0
        val clockOffsetY = binding.edtLayoutY.text.toString().trim()
            .toIntOrNull()?.coerceIn(-120, 120) ?: 0

        beginUpload()
        log(
            "Patching template: main ${template.mainImage.width}x" +
                "${template.mainImage.height}, style=${style ?: "keep"}, " +
                "clock offset=($clockOffsetX, $clockOffsetY)",
        )

        lifecycleScope.launch {
            val patched = try {
                withContext(Dispatchers.IO) {
                    val mainBitmap = scaleCover(
                        source,
                        template.mainImage.width,
                        template.mainImage.height,
                    )
                    val mainPixels = IntArray(mainBitmap.width * mainBitmap.height)
                    mainBitmap.getPixels(
                        mainPixels, 0, mainBitmap.width, 0, 0,
                        mainBitmap.width, mainBitmap.height,
                    )
                    mainBitmap.recycle()
                    val mainRgb = Rgb565.encode(
                        mainPixels,
                        template.mainImage.width,
                        template.mainImage.height,
                    )

                    var previewRgb: ByteArray? = null
                    template.previewImage?.let { preview ->
                        val previewBitmap = scaleCover(source, preview.width, preview.height)
                        val previewPixels = IntArray(previewBitmap.width * previewBitmap.height)
                        previewBitmap.getPixels(
                            previewPixels, 0, previewBitmap.width, 0, 0,
                            previewBitmap.width, previewBitmap.height,
                        )
                        previewBitmap.recycle()
                        previewRgb = Rgb565.encode(previewPixels, preview.width, preview.height)
                    }

                    template.patch(
                        mainRgb,
                        previewRgb,
                        style,
                        color,
                        clockOffsetX,
                        clockOffsetY,
                    )
                }
            } catch (e: Exception) {
                finishUpload(getString(R.string.build_failed, e.message ?: e.javaClass.simpleName))
                return@launch
            }

            log("Patched template: ${patched.size} bytes")
            uploadPatchedDial(connection, patched, TouchGuiProtocol.DIAL_TYPE_PHOTO)
        }
    }

    /** Uploads a finished `.watch` blob and drives the progress UI. */
    private fun uploadPatchedDial(
        connection: TouchGuiTransport,
        bytes: ByteArray,
        dialType: Int,
    ) {
        lifecycleScope.launch {
            val error = try {
                withContext(Dispatchers.IO) {
                    connection.uploadDial(bytes, dialType) { percent ->
                        runOnUiThread {
                            binding.progress.progress = percent
                            binding.txtProgress.text = getString(R.string.percent, percent)
                        }
                    }
                }
                null
            } catch (e: Exception) {
                e
            }

            if (isFinishing || isDestroyed) return@launch

            if (error == null) {
                binding.progress.progress = 100
                binding.txtProgress.text = getString(R.string.percent, 100)
                log("Dial installed")
                toast(getString(R.string.upload_success))
                uploading = false
                restoreButtons()
            } else {
                finishUpload(
                    getString(
                        R.string.upload_failed,
                        error.message ?: error.javaClass.simpleName,
                    ),
                )
            }
        }
    }

    private fun selectedStyle(template: WatchTemplate): Int? {
        val index = binding.spTouchStyle.selectedItemPosition
        if (index <= 0) return null
        return TOUCH_STYLES.getOrNull(index - 1) ?: template.style
    }

    /** Parses `RRGGBB` or `AARRGGBB`; blank means "keep the template colour". */
    private fun parseColor(text: String): Int? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        var hex = trimmed.removePrefix("#")
        if (hex.length == 6) hex = "FF$hex"
        require(hex.length == 8 && hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
            "expected RRGGBB or AARRGGBB"
        }
        return hex.toLong(16).toInt()
    }

    private fun scaleCover(source: Bitmap, width: Int, height: Int): Bitmap {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val scale = max(width.toFloat() / source.width, height.toFloat() / source.height)
        val drawWidth = source.width * scale
        val drawHeight = source.height * scale
        val left = (width - drawWidth) / 2f
        val top = (height - drawHeight) / 2f
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(
            source,
            null,
            RectF(left, top, left + drawWidth, top + drawHeight),
            paint,
        )
        return out
    }

    private fun beginUpload() {
        uploading = true
        binding.btnScan.isEnabled = false
        binding.btnPickImage.isEnabled = false
        binding.btnPickTemplate.isEnabled = false
        binding.btnBoatTemplate.isEnabled = false
        binding.btnUpload.isEnabled = false
        binding.progress.visibility = View.VISIBLE
        binding.progress.progress = 0
        binding.txtProgress.visibility = View.VISIBLE
        binding.txtProgress.text = getString(R.string.percent, 0)
    }

    private fun finishUpload(message: String) {
        log(message)
        toast(message)
        uploading = false
        binding.progress.visibility = View.GONE
        binding.txtProgress.visibility = View.GONE
        restoreButtons()
    }

    private fun restoreButtons() {
        binding.btnScan.isEnabled = true
        binding.btnPickImage.isEnabled = true
        binding.btnPickTemplate.isEnabled = true
        binding.btnBoatTemplate.isEnabled = true
        binding.btnUpload.isEnabled = connected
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
        const val TAB_HOME = 0
        const val TAB_HEALTH = 1
        const val TAB_FACES = 2
        const val TAB_DEVICE = 3

        const val TAB_DAY = 0
        const val TAB_WEEK = 1
        const val TAB_MONTH = 2

        /** boAt project that ships the 240x282 Variant B (scene) template. */
        const val VARIANT_B_PROJECT = "k602l"

        const val DEMO_BATTERY = 86
        const val DEMO_BATTERY_DAYS = 9

        class HealthData(
            val steps: Int,
            val goal: Int,
            val heartRate: Int,
            val spo2: Int,
            val sleepMinutes: Int,
            val chart: IntArray,
        )

        val HEALTH_DAY = HealthData(
            steps = 6_482,
            goal = 10_000,
            heartRate = 72,
            spo2 = 98,
            sleepMinutes = 432,
            chart = intArrayOf(3, 6, 4, 7, 5, 4, 8),
        )

        val HEALTH_WEEK = HealthData(
            steps = 44_910,
            goal = 70_000,
            heartRate = 74,
            spo2 = 97,
            sleepMinutes = 438,
            chart = intArrayOf(6, 8, 5, 9, 7, 6, 10),
        )

        val HEALTH_MONTH = HealthData(
            steps = 186_400,
            goal = 300_000,
            heartRate = 71,
            spo2 = 98,
            sleepMinutes = 441,
            chart = intArrayOf(7, 9, 8, 6, 10, 9, 11),
        )

        /** The TouchGUI time positions the watch firmware exposes. */
        val TIME_POSITIONS = intArrayOf(1, 3, 4, 5, 7)
        /** Custom watchface styles not present in the boAt app. */
        val CUSTOM_STYLE_POSITIONS = intArrayOf(9, 10, 11)
        val TOUCH_STYLES = TIME_POSITIONS
        val ACCENT_COLORS = intArrayOf(
            0xFFE5484D.toInt(),
            0xFFFFFFFF.toInt(),
            0xFF448AFF.toInt(),
            0xFF4CAF50.toInt(),
            0xFFFFA726.toInt(),
        )
    }
}
