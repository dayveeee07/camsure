package com.camsure.profiler

import com.camsure.profiler.ui.selectExposureTool
import com.camsure.profiler.ui.CameraRulerSlider

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.ScrollView
import android.widget.TextView
import android.text.InputType
import com.camsure.profiler.model.CameraProfile
import com.camsure.profiler.model.CapabilityReport
import com.camsure.profiler.model.CapabilityValue
import com.camsure.profiler.model.EncoderProfile
import com.camsure.profiler.model.FieldStatus
import com.camsure.profiler.model.HighSpeedModeProfile
import com.camsure.profiler.model.NumericRange
import com.camsure.profiler.phase3.CameraEncoderExperimentDiscovery
import com.camsure.profiler.phase3.CameraRoute
import com.camsure.profiler.phase3.CameraToEncoderExperiment
import com.camsure.profiler.phase3.DirectModePlan
import com.camsure.profiler.phase3.ExperimentSnapshot
import com.camsure.profiler.phase3.RuntimeExperimentReportJson
import com.camsure.profiler.phase4.DiscoveredReceiver
import com.camsure.profiler.phase4.FixedReceiverEndpoint
import com.camsure.profiler.phase4.NsdReceiverDiscovery
import com.camsure.profiler.session.ProfilerSession
import com.camsure.profiler.session.ProfilerSnapshot
import java.io.OutputStreamWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class MainActivity : Activity() {
    private lateinit var scanButton: Button
    private lateinit var exportButton: Button
    private lateinit var settingsButton: Button
    private lateinit var statusText: TextView
    private lateinit var reportText: TextView
    private lateinit var content: LinearLayout
    private lateinit var phase3Routes: Spinner
    private lateinit var highResolutionTrial: android.widget.CompoundButton
    private lateinit var exact1080Trial: android.widget.CompoundButton
    private lateinit var phase4DiscoveredReceivers: Spinner
    private lateinit var phase4ReceiverIp: EditText
    private lateinit var phase4DiscoveryButton: Button
    private lateinit var phase4DiscoveryStatus: TextView
    private lateinit var preparePhase3Button: Button
    private lateinit var startPhase3Button: Button
    private lateinit var stopPhase3Button: Button
    private lateinit var exportPhase3Button: Button
    private lateinit var phase3StatusText: TextView
    private lateinit var phase3ReportText: TextView
    private var permissionMessage: String? = null
    private var permanentlyDenied = false
    private var pendingCameraAction = CameraAction.SCAN
    private var cameraRoutes: List<CameraRoute> = emptyList()
    private var directModePlans: List<DirectModePlan> = emptyList()
    private var selectedCameraRoute: CameraRoute? = null
    private var phase3Experiment: CameraToEncoderExperiment? = null
    private var phase3Snapshot = ExperimentSnapshot()
    private var phase3PlanMessage = "Prepare camera routes to inspect direct modes."
    private var runtimeReportExported = false
    private var activityDestroyed = false
    private lateinit var usbMode: android.widget.CheckBox
    private lateinit var usbAddresses: Spinner
    private lateinit var usbPort: EditText
    private lateinit var usbRefreshButton: Button
    private lateinit var usbStatus: TextView
    private var usbCandidates = emptyList<com.camsure.profiler.phase4.UsbNetworkLink>()
    private var receiverDiscovery: NsdReceiverDiscovery? = null
    private var usbDiscovery: com.camsure.profiler.phase4.UsbReceiverDiscovery? = null
    private var usbReceivers = emptyList<com.camsure.profiler.phase4.UsbReceiver>()
    private lateinit var usbPc: Spinner
    private lateinit var usbManual: android.widget.CompoundButton
    private lateinit var usbAdvanced: LinearLayout
    private lateinit var manualAddress: LinearLayout
    private var discoveredReceivers: List<DiscoveredReceiver> = emptyList()
    private var selectedDiscoveredReceiver: DiscoveredReceiver? = null
    private lateinit var phase4ReceiverChoices: ArrayAdapter<ReceiverChoice>

    private lateinit var preview: android.view.TextureView
    private var previewSurface: android.view.Surface? = null
    private var previewRun: CameraToEncoderExperiment? = null
    private var previewStopping = false
    private var afterPreviewStop: (() -> Unit)? = null
    private var foreground = false
    private var normalRun = false
    private lateinit var homeStatus: TextView
    private lateinit var cameraTools: LinearLayout
    private lateinit var cameraToolsButton: Button
    private lateinit var zoomSlider: CameraRulerSlider
    private lateinit var zoomLabel: TextView
    private var selectedZoom = 1f
    private var selectedControls = com.camsure.profiler.control.CameraControlValues()
    private lateinit var focusLabel: TextView
    private lateinit var focusSlider: CameraRulerSlider
    private lateinit var autoFocusButton: Button
    private lateinit var focusLockButton: Button
    private lateinit var isoLabel: TextView
    private lateinit var isoSlider: CameraRulerSlider
    private lateinit var shutterText: TextView
    private lateinit var shutterSlider: CameraRulerSlider
    private lateinit var exposureLabel: TextView
    private lateinit var exposureSlider: CameraRulerSlider
    private lateinit var exposureLockButton: Button
    private lateinit var whiteBalanceLockButton: Button
    private lateinit var torchButton: Button
    private lateinit var controlStatus: TextView
    private lateinit var lensButton: Button
    private lateinit var lensChoices: LinearLayout
    private var renderedLensRoutes: List<CameraRoute> = emptyList()
    private var pendingLiveLens: CameraRoute? = null
    private fun showLensChoices() {
        if (!foreground || activityDestroyed || cameraRoutes.isEmpty()) return
        activeTool = if (activeTool == "lens") null else "lens"
        renderToolReadouts()
    }

    private fun chooseLens(route: CameraRoute) {
        if (!foreground || activityDestroyed || previewStopping || pendingLiveLens != null || route == selectedCameraRoute) return
        if (isStreamActive()) {
            if (normalRun && phase3Snapshot.state == "running") switchLiveLens(route)
        } else {
            phase3Routes.setSelection(cameraRoutes.indexOf(route))
            selectIdleCameraRoute(route)
        }
    }

    private fun renderLensChoices() {
        if (!::lensChoices.isInitialized) return
        if (renderedLensRoutes != cameraRoutes) {
            renderedLensRoutes = cameraRoutes.toList()
            lensChoices.removeAllViews()
            cameraRoutes.forEach { route ->
                val identity = if (route.physicalCameraId != null) "P${route.physicalCameraId}"
                    else if (route.label.contains(" · front")) "Front ${route.cameraId}"
                    else if (route.label.contains(" · rear")) "Rear ${route.cameraId}" else route.cameraId
                lensChoices.addView(overlayButton("") { chooseLens(route) }.apply {
                    tag = route
                    textSize = 12f
                    isAllCaps = false
                    minWidth = dp(72); minimumWidth = dp(72)
                    setPadding(dp(8), 0, dp(8), 0)
                    text = "${route.focalLengthLabel ?: identity}\n$identity"
                    setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, R.drawable.ic_camera_lens)
                    compoundDrawablePadding = dp(3)
                }, LinearLayout.LayoutParams(-2, dp(64)))
            }
        }
        val live = isStreamActive()
        for (index in 0 until lensChoices.childCount) {
            val button = lensChoices.getChildAt(index) as Button
            val route = button.tag as CameraRoute
            val selected = route == selectedCameraRoute
            button.isEnabled = !previewStopping && pendingLiveLens == null &&
                (!live || (normalRun && phase3Snapshot.state == "running"))
            button.isSelected = selected
            button.compoundDrawables[3]?.mutate()?.alpha = if (selected) 255 else 100
            button.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            button.setTextColor(if (selected) android.graphics.Color.WHITE else 0x99FFFFFF.toInt())
            button.contentDescription = "${route.focalLengthLabel ?: "Focal length unavailable"}, ${route.label}" +
                if (selected) ", selected" else ", tap to select"
        }
    }

    private fun selectIdleCameraRoute(route: CameraRoute?) {
        if (isStreamActive()) return
        val changed = route != selectedCameraRoute
        if (changed) {
            refreshPhase3Plans(route)
            stopPreview { ensurePreview() }
        } else ensurePreview()
        renderPhase3()
        saveSettings()
    }

    private fun switchLiveLens(route: CameraRoute) {
        // Reject unsupported modes before interrupting the working stream.
        val supported = try {
            CameraEncoderExperimentDiscovery.discoverDirectModes(this, route,
                include4k = highResolutionTrial.isChecked && !exact1080Trial.isChecked,
                trial1080 = exact1080Trial.isChecked).any {
                it.width == phase3Snapshot.width && it.height == phase3Snapshot.height
            }
        } catch (_: Exception) { false }
        if (!supported) {
            android.widget.Toast.makeText(this, "This lens cannot stream the current resolution. Stop and choose a supported mode in Settings.", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        pendingLiveLens = route
        phase3Experiment?.stopByUser()
        phase3Snapshot = phase3Snapshot.copy(state = "stopping", message = "Switching lens…")
        renderPhase3()
    }
    private val toolTabs = linkedMapOf<String, Button>()
    private val toolEditors = linkedMapOf<String, LinearLayout>()
    private var activeTool: String? = null
    private lateinit var toolEditorScroll: ScrollView
    private var resizeTools: (() -> Unit)? = null
    private var zoomRoute: String? = null
    private fun cameraOwner() = if (isStreamActive()) phase3Experiment else previewRun
    private fun zoomForRoute(): Float {
        val key = selectedCameraRoute?.let { "${it.cameraId}/${it.physicalCameraId}" }
        if (key != zoomRoute) { zoomRoute = key; selectedZoom = 1f; selectedControls = com.camsure.profiler.control.CameraControlValues() }
        return selectedZoom
    }
    private fun renderZoom() {
        if (!::zoomSlider.isInitialized) return
        val owner = cameraOwner()
        val range = owner?.zoomRange
        if (owner?.current()?.state == "running" && !previewStopping) selectedZoom = owner.zoom
        if (owner?.current()?.state == "running" && !previewStopping) selectedZoom = owner.zoom
        if (owner?.current()?.state == "running" && !previewStopping) selectedZoom = owner.zoom
        zoomSlider.isEnabled = range != null && range.upper > range.lower &&
            owner.current().state == "running" && !previewStopping
        zoomSlider.visibility = View.VISIBLE
        zoomLabel.text = if (range == null) "Unavailable" else
            String.format(java.util.Locale.US, "%.2f×", owner.zoom)
        zoomLabel.contentDescription = "Requested zoom ${zoomLabel.text}"
        if (range != null && range.upper > range.lower && !zoomSlider.isPressed) {
            zoomSlider.progress = ((owner.zoom - range.lower) / (range.upper - range.lower) * 1000).toInt()
        }
        if (range != null) zoomSlider.labelForProgress = {
            String.format(java.util.Locale.US, "%.1f×", range.lower + (range.upper - range.lower) * it / 1000f)
        }
        renderCameraControls()
    }
    private fun changeCameraControls(change: (com.camsure.profiler.control.CameraControlValues) -> com.camsure.profiler.control.CameraControlValues) {
        val owner = cameraOwner() ?: return
        owner.setCameraControls(change(owner.controls.requested))
        selectedControls = owner.controls.requested
        renderCameraControls()
    }
    private fun renderCameraControls() {
        if (!::focusSlider.isInitialized) return
        val owner = cameraOwner()
        val controls = owner?.controls
        val active = owner?.current()?.state == "running" && !previewStopping
        val value = controls?.requested ?: selectedControls
        if (controls != null) selectedControls = value
        fun show(view: View, supported: Boolean) {
            view.visibility = if (supported) View.VISIBLE else View.GONE
            view.isEnabled = active
        }
        show(autoFocusButton, controls?.autofocus == true)
        show(focusLockButton, controls?.focusLock == true)
        show(focusSlider, controls?.maximumFocus != null)
        show(focusLabel, controls?.autofocus == true || controls?.maximumFocus != null)
        autoFocusButton.text = "Auto"
        focusLockButton.text = if (value.focusLocked) "Unlock focus" else "Focus & lock"
        focusLabel.text = value.focusDistance?.let { String.format(java.util.Locale.US, "%.2f D", it) }
            ?: if (value.focusLocked) "LOCK" else "AUTO"
        focusLabel.contentDescription = "Requested focus ${focusLabel.text}"
        controls?.maximumFocus?.let {
            if (!focusSlider.isPressed) focusSlider.progress = ((value.focusDistance ?: 0f) / it * 1000).toInt()
            val maximum = it
            focusSlider.labelForProgress = { position -> String.format(java.util.Locale.US, "%.1f D", maximum * position / 1000f) }
        }
        val manual = value.exposureMode == com.camsure.profiler.control.ExposureMode.MANUAL
        show(isoLabel, manual && controls?.manualExposure != null)
        show(isoSlider, manual && controls?.manualExposure != null)
        show(shutterText, manual && controls?.manualExposure != null)
        show(shutterSlider, manual && controls?.manualExposure != null)
        controls?.manualExposure?.let { cap ->
            isoLabel.text = "ISO ${value.iso ?: cap.isoMin}"
            isoLabel.contentDescription = "Requested ${isoLabel.text}; range ${cap.isoMin} to ${cap.isoMax}"
            val ns = value.exposureTimeNs ?: cap.timeMinNs
            shutterText.text = "Shutter ${com.camsure.profiler.control.shutterLabel(ns)}"
            shutterText.contentDescription = "Requested ${shutterText.text}; range ${com.camsure.profiler.control.shutterLabel(cap.timeMinNs)} to ${com.camsure.profiler.control.shutterLabel(cap.timeMaxNs)}"
            if (!isoSlider.isPressed) isoSlider.progress = com.camsure.profiler.control.exposureSliderPosition((value.iso ?: cap.isoMin).toLong(), cap.isoMin.toLong(), cap.isoMax.toLong())
            if (!shutterSlider.isPressed) shutterSlider.progress = com.camsure.profiler.control.exposureSliderPosition(ns, cap.timeMinNs, cap.timeMaxNs)
            isoSlider.labelForProgress = { com.camsure.profiler.control.exposureSliderValue(it, cap.isoMin.toLong(), cap.isoMax.toLong()).toString() }
            shutterSlider.labelForProgress = { com.camsure.profiler.control.shutterLabel(com.camsure.profiler.control.exposureSliderValue(it, cap.timeMinNs, cap.timeMaxNs)) }
        }
        show(exposureLabel, !manual && controls?.exposureRange != null)
        show(exposureSlider, !manual && controls?.exposureRange != null)
        exposureLabel.text = String.format(java.util.Locale.US, "%+.2f EV", value.exposure * (controls?.exposureStep ?: 0f))
        exposureLabel.contentDescription = "Requested exposure ${exposureLabel.text}"
        controls?.exposureRange?.let {
            exposureSlider.max = it.upper - it.lower
            if (!exposureSlider.isPressed) exposureSlider.progress = value.exposure - it.lower
            val lower = it.lower
            exposureSlider.labelForProgress = { position -> String.format(java.util.Locale.US, "%+.1f", (lower + position) * controls.exposureStep) }
        }
        show(exposureLockButton, !manual && controls?.aeLock == true)
        show(whiteBalanceLockButton, controls?.awbLock == true)
        show(torchButton, controls?.torch == true)
        exposureLockButton.text = if (value.aeLock) "Unlock exposure" else "Lock exposure"
        whiteBalanceLockButton.text = if (value.awbLock) "Unlock white balance" else "Lock white balance"
        torchButton.text = if (value.torch) "Turn torch off" else "Turn torch on"
        controlStatus.text = controls?.error ?: ""
        renderToolReadouts()
    }
    private fun renderToolReadouts() {
        if (!::toolEditorScroll.isInitialized) return
        val owner = cameraOwner()
        val controls = owner?.controls
        val value = controls?.requested ?: selectedControls
        val running = owner?.current()?.state == "running" && !previewStopping
        val route = selectedCameraRoute
        val lens = route?.focalLengthLabel ?: route?.let {
            if (it.physicalCameraId != null) "P${it.physicalCameraId}" else it.cameraId
        } ?: "—"
        lensButton.visibility = if (cameraRoutes.isNotEmpty()) View.VISIBLE else View.GONE
        lensButton.isEnabled = cameraRoutes.size > 1 && !previewStopping
        lensButton.text = android.text.SpannableString("LENS\n$lens").apply {
            setSpan(android.text.style.AbsoluteSizeSpan(9, true), 0, 4, 0)
            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 5, length, 0)
        }
        lensButton.contentDescription = "Lens ${route?.focalLengthLabel ?: "Focal length unavailable"}, ${route?.label ?: "unavailable"}. " +
            if (isStreamActive()) "Tap to switch lenses; video briefly pauses." else "Tap to switch camera routes."
        lensButton.isSelected = activeTool == "lens"
        lensButton.setTextColor(android.graphics.Color.WHITE)
        renderLensChoices()
        val supports = mapOf(
            "lens" to cameraRoutes.isNotEmpty(),
            "zoom" to (owner?.zoomRange?.let { it.upper > it.lower } == true),
            "focus" to (controls?.autofocus == true || controls?.maximumFocus != null),
            "ev" to (controls?.exposureRange != null || controls?.aeLock == true),
            "iso" to (controls?.manualExposure != null),
            "shutter" to (controls?.manualExposure != null),
            "wb" to (controls?.awbLock == true), "torch" to (controls?.torch == true)
        )
        val values = mapOf(
            "zoom" to String.format(java.util.Locale.US, "%.2f×", owner?.zoom ?: selectedZoom),
            "focus" to (value.focusDistance?.let { String.format(java.util.Locale.US, "%.1f D", it) }
                ?: if (value.focusLocked) "LOCK" else "AUTO"),
            "ev" to (if (value.exposureMode == com.camsure.profiler.control.ExposureMode.AUTO)
                String.format(java.util.Locale.US, "%+.1f EV", value.exposure * (controls?.exposureStep ?: 0f)) + if (value.aeLock) " · L" else "" else "AUTO"),
            "iso" to (if (value.exposureMode == com.camsure.profiler.control.ExposureMode.MANUAL) "${value.iso}" else "M"),
            "shutter" to (if (value.exposureMode == com.camsure.profiler.control.ExposureMode.MANUAL)
                com.camsure.profiler.control.shutterLabel(value.exposureTimeNs ?: 1L).removeSuffix(" s") else "M"),
            "wb" to if (value.awbLock) "LOCK" else "AUTO",
            "torch" to if (value.torch) "ON" else "OFF"
        )
        if (supports[activeTool] != true) activeTool = null
        toolTabs.forEach { (key, button) ->
            button.visibility = if (supports[key] == true) View.VISIBLE else View.GONE
            button.isEnabled = running
            val title = when (key) { "wb" -> "WB"; else -> key.uppercase(java.util.Locale.US) }
            val text = "$title\n${values[key]}"
            button.text = android.text.SpannableString(text).apply {
                setSpan(android.text.style.AbsoluteSizeSpan(9, true), 0, title.length, 0)
                setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), title.length + 1, length, 0)
            }
            button.contentDescription = "$title, ${values[key]} requested. Tap to adjust."
            button.setTextColor(if (key == activeTool) 0xFF59B9FF.toInt() else if (running) android.graphics.Color.WHITE else 0x80FFFFFF.toInt())
            button.isSelected = key == activeTool
        }
        toolEditors.forEach { (key, view) -> view.visibility = if (key == activeTool) View.VISIBLE else View.GONE }
        val error = controls?.error ?: owner?.zoomError
        if (error != null) controlStatus.text = error
        else if (activeTool == "lens") controlStatus.text = if (pendingLiveLens != null) "Switching lens…"
            else if (isStreamActive()) "Lens changes briefly pause video and audio" else "Tap a lens to switch preview"
        controlStatus.visibility = if (error != null || activeTool == "lens") View.VISIBLE else View.GONE
        toolEditorScroll.visibility = if (cameraTools.visibility == View.VISIBLE && (activeTool != null || error != null)) View.VISIBLE else View.GONE
        cameraTools.post { resizeTools?.invoke() }
    }
    private lateinit var homeStart: Button
    private lateinit var settingsPage: ScrollView
    private lateinit var modes: Spinner
    private lateinit var diagnostics: LinearLayout
    private lateinit var connectionModes: Spinner
    private lateinit var wirelessSettings: LinearLayout
    private lateinit var usbSettings: LinearLayout
    private lateinit var settingsNotice: TextView
    private lateinit var pcAddressLabel: TextView
    private lateinit var resolutionHint: TextView
    private var settingsOpen = false
    private var settingsLoaded = false
    private var previewSize = android.util.Size(1280, 720)
    private var lanMonitor: android.net.ConnectivityManager.NetworkCallback? = null
    private val previewDisplayListener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (::preview.isInitialized && preview.display?.displayId == displayId) preview.post { transformPreview() }
        }
    }
    private var backCallback: android.window.OnBackInvokedCallback? = null
    private val prefs by lazy { getSharedPreferences("camera-settings", MODE_PRIVATE) }
    private lateinit var microphoneEnabled: android.widget.CompoundButton
    private lateinit var microphoneMuted: android.widget.CompoundButton
    private lateinit var microphoneInputs: Spinner
    private lateinit var microphoneMusic: android.widget.CompoundButton
    private lateinit var microphoneNotice: TextView
    private var inputChoices = emptyList<com.camsure.profiler.audio.MicrophoneInput>()
    private val audioManager by lazy { getSystemService(android.media.AudioManager::class.java) }
    private val audioDevices = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(devices: Array<out android.media.AudioDeviceInfo>) { refreshMicrophones() }
        override fun onAudioDevicesRemoved(devices: Array<out android.media.AudioDeviceInfo>) { refreshMicrophones() }
    }

    private val snapshotListener: (ProfilerSnapshot) -> Unit = { snapshot -> render(snapshot) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false) else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        buildUi()
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = android.window.OnBackInvokedCallback { leaveSettingsOrFinish() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback!!)
        }
        requestCameraPermission(CameraAction.PREPARE_PHASE3)
    }

    override fun onStart() {
        super.onStart()
        foreground = true
        getSystemService(android.hardware.display.DisplayManager::class.java)
            .registerDisplayListener(previewDisplayListener, android.os.Handler(mainLooper))
        ProfilerSession.attach(snapshotListener)
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            permissionMessage = null
            permanentlyDenied = false
            if (cameraRoutes.isEmpty()) preparePhase3Routes() else ensurePreview()
        }
        if (usbMode.isChecked && !isStreamActive()) refreshUsbNetworks()
        if (phase4ReceiverIp.text.isBlank() && selectedDiscoveredReceiver == null) phase4ReceiverIp.setText(prefs.getString("address", ""))
    }

    override fun onStop() {
        foreground = false
        pendingLiveLens = null
        getSystemService(android.hardware.display.DisplayManager::class.java).unregisterDisplayListener(previewDisplayListener)
        saveSettings()
        stopLanMonitor()
        stopPreview()
        stopReceiverDiscovery()
        if (!phase3Snapshot.isTerminal) phase3Experiment?.stopForBackground()
        ProfilerSession.detach(snapshotListener)
        super.onStop()
    }

    override fun onDestroy() {
        audioManager.unregisterAudioDeviceCallback(audioDevices)
        activityDestroyed = true
        stopLanMonitor()
        stopPreview()
        if (Build.VERSION.SDK_INT >= 33) backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        stopReceiverDiscovery()
        if (!phase3Snapshot.isTerminal) phase3Experiment?.stopForBackground()
        if (previewRun == null && !isStreamActive()) { previewSurface?.release(); previewSurface = null }
        super.onDestroy()
    }

    private fun buildUi() {
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scanButton = actionButton("Scan capabilities") { requestCameraPermissionOrScan() }
        exportButton = actionButton("Export JSON") { openDocumentPicker() }
        exportButton.isEnabled = false
        settingsButton = actionButton("Open app settings") { openAppSettings() }
        settingsButton.visibility = View.GONE
        content.addView(scanButton, matchWrap())
        content.addView(exportButton, matchWrap(dp(8)))
        content.addView(settingsButton, matchWrap(dp(8)))

        statusText = TextView(this).apply {
            textSize = 13f
            settingsText(this, com.camsure.profiler.R.color.settings_secondary)
            setPadding(dp(2), dp(10), dp(2), dp(12))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        content.addView(statusText, matchWrap())

        reportText = TextView(this).apply {
            textSize = 13f
            settingsText(this, com.camsure.profiler.R.color.settings_text)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            settingsBackground(this, com.camsure.profiler.R.color.settings_surface)
            text = getString(R.string.scan_explanation)
        }
        content.addView(reportText, matchWrap())
        content.addView(buildPhase3Panel(), matchWrap(dp(18)))

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        val frame = FrameLayout(this)
        val home = FrameLayout(this).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        val gear = overlayButton("⚙") { showSettings(true) }.apply {
            contentDescription = "Settings"
            textSize = 28f
            setPadding(0, 0, 0, 0)
        }
        zoomLabel = TextView(this).apply {
            textSize = 16f
            setTextColor(android.graphics.Color.WHITE)
            gravity = Gravity.CENTER
            setShadowLayer(2f, 0f, 1f, android.graphics.Color.BLACK)
        }
        zoomSlider = CameraRulerSlider(this).apply {
            max = 1000
            contentDescription = "Camera zoom"
            onUserProgress = { progress ->
                val owner = cameraOwner()
                val range = owner?.zoomRange
                if (owner != null && range != null) {
                    selectedZoom = range.lower + (range.upper - range.lower) * progress / 1000f
                    owner.setZoom(selectedZoom)
                    renderZoom()
                }
            }
        }
        cameraTools = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.VISIBLE
        }
        fun toolLabel() = TextView(this).apply {
            textSize = 16f
            setTextColor(android.graphics.Color.WHITE)
            gravity = Gravity.CENTER
            setShadowLayer(2f, 0f, 1f, android.graphics.Color.BLACK)
        }
        fun toolSlider(description: String, update: (Int) -> Unit) = CameraRulerSlider(this).apply {
            max = 1000
            contentDescription = description
            onUserProgress = update
        }
        focusLabel = toolLabel()
        focusSlider = toolSlider("Manual focus from infinity to near") { progress ->
            cameraOwner()?.controls?.maximumFocus?.let { maximum ->
                changeCameraControls { it.copy(focusDistance = maximum * progress / 1000f, focusLocked = false) }
            }
        }
        autoFocusButton = overlayButton("Auto focus") { changeCameraControls { it.copy(focusDistance = null, focusLocked = false) } }
        focusLockButton = overlayButton("Focus & lock") { changeCameraControls { it.copy(focusDistance = null, focusLocked = !it.focusLocked) } }
        isoLabel = toolLabel()
        isoSlider = toolSlider("Manual ISO") { position ->
            cameraOwner()?.controls?.manualExposure?.let { cap -> changeCameraControls { it.copy(iso = com.camsure.profiler.control.exposureSliderValue(position, cap.isoMin.toLong(), cap.isoMax.toLong()).toInt()) } }
        }
        shutterText = toolLabel().apply { textSize = 14f }
        shutterSlider = toolSlider("Manual shutter") { position ->
            cameraOwner()?.controls?.manualExposure?.let { cap -> changeCameraControls { it.copy(exposureTimeNs = com.camsure.profiler.control.exposureSliderValue(position, cap.timeMinNs, cap.timeMaxNs)) } }
        }
        exposureLabel = toolLabel()
        exposureSlider = toolSlider("Exposure compensation") { progress ->
            cameraOwner()?.controls?.exposureRange?.let { range -> changeCameraControls { it.copy(exposure = range.lower + progress) } }
        }
        exposureLockButton = overlayButton("Exposure lock") { changeCameraControls { it.copy(aeLock = !it.aeLock) } }
        whiteBalanceLockButton = overlayButton("WB lock") { changeCameraControls { it.copy(awbLock = !it.awbLock) } }
        torchButton = overlayButton("Torch") { changeCameraControls { it.copy(torch = !it.torch) } }
        controlStatus = toolLabel().apply { textSize = 11f }
        listOf(autoFocusButton, focusLockButton, exposureLockButton, whiteBalanceLockButton, torchButton).forEach {
            it.textSize = 14f
            it.setPadding(dp(4), dp(2), dp(4), dp(2))
        }
        val toolsContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val readouts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun cardParams() = LinearLayout.LayoutParams(-2, dp(48)).apply {
            marginStart = dp(3); marginEnd = dp(3)
        }
        lensButton = overlayButton("LENS") { showLensChoices() }.apply {
            textSize = 12f
            isAllCaps = false
            setPadding(dp(4), dp(2), dp(4), dp(2))
            minWidth = dp(48); minimumWidth = dp(48)
            setSingleLine(false)
        }
        readouts.addView(lensButton, cardParams())
        toolTabs.clear()
        toolEditors.clear()
        lensChoices = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        renderedLensRoutes = emptyList()
        val lensScroller = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(lensChoices)
        }
        val lensEditor = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(lensScroller, LinearLayout.LayoutParams(-1, dp(64)))
        }
        toolEditors["lens"] = lensEditor
        toolsContent.addView(lensEditor, LinearLayout.LayoutParams(-1, -2))
        fun editor(key: String, vararg views: View) {
            val column = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                setPadding(dp(8), dp(4), dp(8), dp(4))
                views.forEach { addView(it, LinearLayout.LayoutParams(-1, if (it is CameraRulerSlider) dp(64) else if (it is Button) dp(48) else -2)) }
            }
            toolEditors[key] = column
            toolsContent.addView(column, LinearLayout.LayoutParams(-1, -2))
            val tab = overlayButton(key) {
                val owner = cameraOwner()
                if (!selectExposureTool(key, owner?.controls?.requested?.exposureMode,
                        owner?.controls?.manualExposure != null) { mode ->
                        owner?.controls?.let { controls -> changeCameraControls { controls.mode(mode) } }
                    }) return@overlayButton
                activeTool = if (activeTool == key) null else key
                renderCameraControls()
            }.apply {
                textSize = 12f
                isAllCaps = false
                setPadding(dp(4), dp(2), dp(4), dp(2))
                minWidth = dp(48)
                minimumWidth = dp(48)
                setSingleLine(false)
            }
            toolTabs[key] = tab
            readouts.addView(tab, cardParams())
        }
        val focusActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(autoFocusButton, LinearLayout.LayoutParams(0, dp(48), 1f))
            addView(focusLockButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        editor("zoom", zoomLabel, zoomSlider)
        editor("focus", focusLabel, focusSlider, focusActions)
        editor("ev", exposureLabel, exposureSlider, exposureLockButton)
        editor("iso", isoLabel, isoSlider)
        editor("shutter", shutterText, shutterSlider)
        editor("wb", whiteBalanceLockButton)
        editor("torch", torchButton)

        cameraTools.addView(android.widget.HorizontalScrollView(this).apply {
            addView(readouts)
            isHorizontalScrollBarEnabled = false
        }, LinearLayout.LayoutParams(-1, dp(48)))
        toolsContent.addView(controlStatus, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(4), dp(12), dp(8)) })
        toolEditorScroll = ScrollView(this).apply {
            addView(toolsContent)
            isVerticalScrollBarEnabled = false
            visibility = View.GONE

        }

        cameraToolsButton = overlayButton("⋮") {
            val show = cameraTools.visibility != View.VISIBLE
            activeTool = null
            cameraTools.visibility = if (show) View.VISIBLE else View.GONE
            cameraToolsButton.contentDescription = if (show) "Hide camera tools" else "Show camera tools"
            renderToolReadouts()
        }.apply {
            textSize = 32f
            contentDescription = "Hide camera tools"
            setPadding(0, 0, 0, 0)
        }
        preview = android.view.TextureView(this).apply {
            surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(texture: android.graphics.SurfaceTexture, width: Int, height: Int) { ensurePreview() }
                override fun onSurfaceTextureSizeChanged(texture: android.graphics.SurfaceTexture, width: Int, height: Int) { transformPreview() }
                override fun onSurfaceTextureUpdated(texture: android.graphics.SurfaceTexture) {}
                override fun onSurfaceTextureDestroyed(texture: android.graphics.SurfaceTexture): Boolean {
                    pendingLiveLens = null
                    stopPreview()
                    if (isStreamActive()) phase3Experiment?.stopForBackground()
                    return true
                }
            }
        }
        home.addView(preview, FrameLayout.LayoutParams(-1, -1))
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        homeStatus = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), android.graphics.Color.BLACK)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        footer.addView(homeStatus, matchWrap())
        homeStart = overlayButton("Start") {
            if (isStreamActive()) stopPhase3Experiment()
            else if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                if (permanentlyDenied) openAppSettings() else requestCameraPermission(CameraAction.PREPARE_PHASE3)
            } else {
                normalRun = true
                runtimeReportExported = true
                stopPreview { startPhase3Experiment() }
            }
        }
        homeStart.textSize = 24f
        homeStart.setPadding(0, 0, 0, 0)
        homeStart.background = null
        homeStart.setTextColor(android.content.res.ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(0x80FF3B30.toInt(), 0xFFFF3B30.toInt())
        ))
        val bottomControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(toolEditorScroll, LinearLayout.LayoutParams(dp(280), -2))
        }
        footer.addView(bottomControls, LinearLayout.LayoutParams(-1, -2))
        home.addView(cameraToolsButton, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.TOP or Gravity.END))
        home.addView(gear, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.TOP or Gravity.END))
        home.addView(cameraTools, FrameLayout.LayoutParams(dp(220), -2, Gravity.TOP or Gravity.END))
        home.addView(footer, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        home.addView(homeStart, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.TOP or Gravity.END))
        var toolsSafeTop = 0
        var toolsSafeBottom = 0
        var toolsSafeLeft = 0
        var toolsSafeRight = 0
        fun layoutCameraTools() {
            if (home.width == 0 || home.height == 0) return
            val targetWidth = (home.width - toolsSafeLeft - toolsSafeRight - dp(24)).coerceAtLeast(1)
            val landscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            val editorOpen = activeTool != null
            gear.visibility = if (editorOpen) View.INVISIBLE else View.VISIBLE
            cameraToolsButton.visibility = if (editorOpen) View.INVISIBLE else View.VISIBLE
            val panelWidth = if (landscape) (targetWidth - dp(if (editorOpen) 188 else 168)).coerceAtLeast(1) else targetWidth
            val panelTop = toolsSafeTop + dp(if (landscape) 12 else 64)
            val panelEnd = toolsSafeRight + dp(if (landscape) { if (editorOpen) 144 else 124 } else 12)
            val panelParams = cameraTools.layoutParams as FrameLayout.LayoutParams
            if (panelParams.width != panelWidth || panelParams.topMargin != panelTop || panelParams.marginEnd != panelEnd) {
                panelParams.width = panelWidth
                panelParams.topMargin = panelTop
                panelParams.marginEnd = panelEnd
                cameraTools.layoutParams = panelParams
            }
            val playParams = homeStart.layoutParams as FrameLayout.LayoutParams
            val playGravity = Gravity.TOP or if (landscape) Gravity.START else Gravity.END
            val playStart = if (landscape) toolsSafeLeft + dp(12) else 0
            val playEnd = if (landscape) 0 else toolsSafeRight + dp(124)
            val playTop = toolsSafeTop + dp(8)
            if (playParams.gravity != playGravity || playParams.marginStart != playStart ||
                playParams.marginEnd != playEnd || playParams.topMargin != playTop) {
                playParams.gravity = playGravity
                playParams.marginStart = playStart
                playParams.marginEnd = playEnd
                playParams.topMargin = playTop
                homeStart.layoutParams = playParams
            }
            fun placeUtility(button: Button, offset: Int) {
                val params = button.layoutParams as FrameLayout.LayoutParams
                val top = toolsSafeTop + dp(8)
                val end = toolsSafeRight + dp(offset)
                val gravity = Gravity.TOP or Gravity.END
                if (params.gravity != gravity || params.marginStart != 0 || params.marginEnd != end ||
                    params.topMargin != top || params.bottomMargin != 0) {
                    params.gravity = gravity; params.marginStart = 0; params.marginEnd = end
                    params.topMargin = top; params.bottomMargin = 0
                    button.layoutParams = params
                }
            }
            placeUtility(gear, 68)
            placeUtility(cameraToolsButton, 12)
            // Lens stays in the manual selector; only its choices use the side editor.
            val lensChoicesParent = if (landscape) lensEditor else lensScroller
            if (lensChoices.parent !== lensChoicesParent) {
                (lensChoices.parent as? android.view.ViewGroup)?.removeView(lensChoices)
                if (landscape) lensEditor.addView(lensChoices, LinearLayout.LayoutParams(-1, -2))
                else lensScroller.addView(lensChoices)
            }
            lensScroller.visibility = if (landscape) View.GONE else View.VISIBLE
            lensChoices.orientation = if (landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            for (index in 0 until lensChoices.childCount) {
                val choice = lensChoices.getChildAt(index)
                val params = choice.layoutParams as LinearLayout.LayoutParams
                val choiceWidth = if (landscape) -1 else -2
                if (params.width != choiceWidth) { params.width = choiceWidth; choice.layoutParams = params }
            }
            if (bottomControls.paddingLeft != 0) bottomControls.setPadding(0, 0, 0, 0)
            // Landscape rulers live in the safe right rail; other editors retain the footer.
            val sideEditor = landscape && activeTool in setOf("lens", "zoom", "focus", "ev", "iso", "shutter")
            val vertical = sideEditor && activeTool != "lens"
            val sliders = listOf(zoomSlider, focusSlider, exposureSlider, isoSlider, shutterSlider)
            sliders.forEach { it.vertical = vertical }
            val expectedParent = if (sideEditor) home else bottomControls
            if (toolEditorScroll.parent !== expectedParent) {
                (toolEditorScroll.parent as? android.view.ViewGroup)?.removeView(toolEditorScroll)
                if (sideEditor) home.addView(toolEditorScroll, FrameLayout.LayoutParams(dp(132), -2, Gravity.TOP or Gravity.END))
                else bottomControls.addView(toolEditorScroll, LinearLayout.LayoutParams(dp(280), -2))
            }
            val available = (home.height - toolsSafeTop - toolsSafeBottom - dp(if (sideEditor) 16 else if (landscape) 88 else 144) - if (sideEditor) 0 else homeStatus.height).coerceAtLeast(1)
            val editorWidth = if (sideEditor) dp(132).coerceAtMost(targetWidth / 2)
                else dp(280).coerceAtMost((targetWidth - dp(24)).coerceAtLeast(1))
            // Measure fixed labels/actions first, then give the active ruler the remaining height.
            sliders.forEach { slider ->
                val params = slider.layoutParams as LinearLayout.LayoutParams
                if (!vertical && params.height != dp(64)) { params.height = dp(64); slider.layoutParams = params }
            }
            toolsContent.measure(View.MeasureSpec.makeMeasureSpec(editorWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            if (sideEditor) {
                val railHeight = available
                val slider = when (activeTool) {
                    "zoom" -> zoomSlider; "focus" -> focusSlider; "ev" -> exposureSlider
                    "iso" -> isoSlider; "shutter" -> shutterSlider; else -> null
                }
                if (slider != null) {
                val fixedHeight = toolsContent.measuredHeight - if (slider.visibility == View.VISIBLE) slider.measuredHeight else 0
                val rulerHeight = (railHeight - fixedHeight).coerceAtLeast(dp(80))
                val rulerParams = slider.layoutParams as LinearLayout.LayoutParams
                if (rulerParams.height != rulerHeight) { rulerParams.height = rulerHeight; slider.layoutParams = rulerParams }
                }
                val railParams = toolEditorScroll.layoutParams as FrameLayout.LayoutParams
                val railTop = toolsSafeTop + dp(8)
                val railEnd = toolsSafeRight + dp(12)
                val railBottom = toolsSafeBottom + dp(8)
                if (railParams.width != editorWidth || railParams.height != railHeight || railParams.topMargin != railTop ||
                    railParams.marginEnd != railEnd || railParams.bottomMargin != railBottom) {
                    railParams.width = editorWidth; railParams.height = railHeight
                    railParams.topMargin = railTop; railParams.marginEnd = railEnd; railParams.bottomMargin = railBottom
                    toolEditorScroll.layoutParams = railParams
                }
            } else {
                val editorHeight = toolsContent.measuredHeight.coerceAtMost(available)
                val scrollParams = toolEditorScroll.layoutParams as LinearLayout.LayoutParams
                if (scrollParams.height != editorHeight || scrollParams.width != editorWidth) {
                    scrollParams.height = editorHeight; scrollParams.width = editorWidth
                    toolEditorScroll.layoutParams = scrollParams
                }
            }
        }
        resizeTools = { layoutCameraTools() }
        home.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutCameraTools() }
        footer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutCameraTools() }
        home.setOnApplyWindowInsetsListener { _, insets ->
            val left: Int; val top: Int; val right: Int; val bottom: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val safe = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                left = safe.left; top = safe.top; right = safe.right; bottom = safe.bottom
            } else {
                @Suppress("DEPRECATION")
                val safe = android.graphics.Rect(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                left = safe.left; top = safe.top; right = safe.right; bottom = safe.bottom
            }
            toolsSafeTop = top; toolsSafeBottom = bottom; toolsSafeLeft = left; toolsSafeRight = right
            footer.layoutParams = (footer.layoutParams as FrameLayout.LayoutParams).apply {
                leftMargin = left + dp(12); rightMargin = right + dp(12); bottomMargin = bottom + dp(8)
            }
            home.post { layoutCameraTools() }
            insets
        }
        frame.addView(home)
        settingsPage = scroll.apply { settingsBackground(this, com.camsure.profiler.R.color.settings_background); visibility = View.GONE }
        settingsPage.setOnApplyWindowInsetsListener { view, insets ->
            @Suppress("DEPRECATION")
            view.setPadding(dp(16), dp(8) + insets.systemWindowInsetTop, dp(16), dp(8) + insets.systemWindowInsetBottom)
            insets
        }
        content.addView(actionButton("‹") { leaveSettingsOrFinish() }.apply {
            contentDescription = "Back"
            background = null
            textSize = 28f
        }, 0, LinearLayout.LayoutParams(dp(48), dp(48)))
        frame.addView(settingsPage)
        setContentView(frame)
        applySettingsTheme()
        phase4ReceiverIp.setText(prefs.getString("address", ""))
        usbPort.setText(prefs.getString("port", "5004"))
        highResolutionTrial.isChecked = prefs.getBoolean("experimental4k", false)
        exact1080Trial.isChecked = prefs.getBoolean("exact1080", false)
        usbMode.isChecked = prefs.getBoolean("usb", false)
        settingsLoaded = true
        val saveText = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { validateSettingsInputs(); saveSettings() }
        }
        phase4ReceiverIp.addTextChangedListener(saveText)
        usbPort.addTextChangedListener(saveText)
        val saveSelection = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { saveSettings() }
        }
        modes.onItemSelectedListener = saveSelection
        usbAddresses.onItemSelectedListener = saveSelection
        renderHome()
    }

    private fun requestCameraPermissionOrScan() {
        requestCameraPermission(CameraAction.SCAN)
    }

    private fun requestCameraPermission(action: CameraAction) {
        pendingCameraAction = action
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            permissionMessage = null
            permanentlyDenied = false
            executePendingCameraAction()
            return
        }

        val preferences = getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
        val askedBefore = preferences.getBoolean(KEY_ASKED_CAMERA_PERMISSION, false)
        permanentlyDenied = askedBefore && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
        preferences.edit().putBoolean(KEY_ASKED_CAMERA_PERMISSION, true).apply()
        val actionMessage = if (action == CameraAction.PREPARE_PHASE3) {
            "Allow Camera to show the preview and stream."
        } else {
            "Camera permission is needed only when scanning Camera2 metadata. Grant it to continue."
        }
        permissionMessage = if (permanentlyDenied) {
            "Camera permission is blocked. Open app settings, allow Camera, then retry the selected action."
        } else {
            actionMessage
        }
        render(ProfilerSession.current())
        renderHome()
        requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA_PERMISSION)
    }

    @Deprecated("Uses the platform runtime permission callback for the minimum SDK.")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 4401) {
            if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
                microphoneEnabled.isChecked = false
                microphoneNotice.text = "Mic permission denied. Retry or allow it in Android settings. Video still works."
            } else microphoneNotice.text = "Select a mic, then Start."
            saveSettings(); return
        }
        if (requestCode != REQUEST_CAMERA_PERMISSION) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            permissionMessage = null
            permanentlyDenied = false
            executePendingCameraAction()
        } else {
            val askedBefore = getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
                .getBoolean(KEY_ASKED_CAMERA_PERMISSION, false)
            permanentlyDenied = askedBefore && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
            permissionMessage = if (permanentlyDenied) {
                "Camera permission is blocked. Open app settings, allow Camera, then retry the selected action."
            } else {
                if (pendingCameraAction == CameraAction.PREPARE_PHASE3) {
                    "Camera permission was denied. Tap Allow Camera to retry."
                } else {
                    "Camera permission was denied. Tap Scan capabilities to retry."
                }
            }
            render(ProfilerSession.current())
            renderHome()
        }
    }

    private fun executePendingCameraAction() {
        when (pendingCameraAction) {
            CameraAction.SCAN -> ProfilerSession.start(applicationContext)
            CameraAction.PREPARE_PHASE3 -> preparePhase3Routes()
        }
    }

    private fun preparePhase3Routes() {
        try {
            cameraRoutes = CameraEncoderExperimentDiscovery.discoverRoutes(this)
            val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, cameraRoutes)
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            phase3Routes.adapter = adapter
            phase3Routes.isEnabled = cameraRoutes.isNotEmpty()
            if (cameraRoutes.isEmpty()) {
                selectedCameraRoute = null
                directModePlans = emptyList()
                phase3PlanMessage = "Camera2 returned no camera routes."
                if (phase3Snapshot.finishedAt == null) {
                    phase3Snapshot = ExperimentSnapshot(state = "ready", message = phase3PlanMessage)
                }
            } else {
                val defaultIndex = cameraRoutes.indexOfFirst { it.cameraId + ":" + it.physicalCameraId == prefs.getString("route", "") }
                    .takeIf { it >= 0 } ?: cameraRoutes.indexOfFirst { it.physicalCameraId == null }.coerceAtLeast(0)
                phase3Routes.setSelection(defaultIndex)
                selectedCameraRoute = cameraRoutes[defaultIndex]
                refreshPhase3Plans(selectedCameraRoute)
            }
        } catch (error: Exception) {
            cameraRoutes = emptyList()
            directModePlans = emptyList()
            phase3PlanMessage = "Camera route query failed (" + error.javaClass.simpleName + "): " + error.message
            if (phase3Snapshot.finishedAt == null) {
                phase3Snapshot = ExperimentSnapshot(
                    state = "failed",
                    message = phase3PlanMessage,
                    error = error.message
                )
            }
        }
        renderPhase3()
        ensurePreview()
    }

    private fun refreshPhase3Plans(route: CameraRoute?) {
        if (isStreamActive()) return
        selectedCameraRoute = route
        if (route == null) {
            directModePlans = emptyList()
            phase3PlanMessage = "Select a Camera2 route."
            return
        }
        try {
            directModePlans = CameraEncoderExperimentDiscovery.discoverDirectModes(this, route,
                include4k = highResolutionTrial.isChecked && !exact1080Trial.isChecked,
                trial1080 = exact1080Trial.isChecked)
            val choices = directModePlans.distinctBy { it.width to it.height }
            modes.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
                choices.map { "${it.width}×${it.height} · 30 fps" + if (it.width > 1920) " · Experimental" else "" })
            modes.setSelection(choices.indexOfFirst { "${it.width}x${it.height}" == prefs.getString("resolution", "") }.coerceAtLeast(0))
            val summary = directModePlans
                .distinctBy { it.width to it.height }
                .joinToString { it.width.toString() + "×" + it.height + "@30" }
            val notes = directModePlans.firstOrNull()?.diagnosticNotes.orEmpty()
            phase3PlanMessage = if (summary.isBlank()) {
                    CameraEncoderExperimentDiscovery.noDirectModeNotes(this, route).joinToString("\n")
                } else {
                    "Direct hardware H.264 modes for this route: " + summary +
                        if (notes.isEmpty()) "" else "\n" + notes.joinToString("\n")
                }
            if (phase3Snapshot.finishedAt == null) {
                phase3Snapshot = ExperimentSnapshot(
                    state = "ready",
                    message = phase3PlanMessage,
                    appVersionName = BuildConfig.VERSION_NAME,
                    routeLabel = route.label,
                    cameraId = route.cameraId,
                    physicalCameraId = route.physicalCameraId,
                    planNotes = notes
                )
            }
        } catch (error: Exception) {
            directModePlans = emptyList()
            phase3PlanMessage = "Camera/encoder mode query failed (" + error.javaClass.simpleName + "): " + error.message
            if (phase3Snapshot.finishedAt == null) {
                phase3Snapshot = ExperimentSnapshot(
                    state = "failed",
                    message = phase3PlanMessage,
                    appVersionName = BuildConfig.VERSION_NAME,
                    routeLabel = route.label,
                    cameraId = route.cameraId,
                    physicalCameraId = route.physicalCameraId,
                    error = error.message
                )
            }
        }
    }

    private fun startPhase3Experiment() {
        if (!foreground || isStreamActive()) return
        if (microphoneEnabled.isChecked && inputChoices.getOrNull(microphoneInputs.selectedItemPosition - 1) == null) {
            microphoneNotice.text = "Choose a mic or disable audio."
            showSettings(true); return
        }
        if (microphoneEnabled.isChecked && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 4401)
            return
        }
        saveSettings()
        val route = selectedCameraRoute ?: run {
            phase3Snapshot = phase3Snapshot.copy(state = "failed", message = "No camera route is available. Allow Camera or retry in Diagnostics.")
            renderPhase3(); return
        }
        if (normalRun && previewSurface == null) {
            phase3Snapshot = phase3Snapshot.copy(state = "failed", message = "Preview is not ready. Return to the camera and retry.")
            renderPhase3(); return
        }
        val automaticUsb = usbMode.isChecked && !usbManual.isChecked
        val discoveredUsb = if (automaticUsb) usbReceivers.getOrNull(usbPc.selectedItemPosition - 1) else null
        if (automaticUsb && discoveredUsb == null) {
            phase3PlanMessage = "USB not ready: find your PC in Settings, start its USB receiver in OBS, then retry."
            refreshUsbNetworks(); renderPhase3(); ensurePreview(); return
        }
        val receiverText = if (automaticUsb) "" else phase4ReceiverIp.text?.toString()?.trim().orEmpty()
        var receiverEndpoint = if (receiverText.isBlank()) {
            discoveredUsb?.endpoint ?: selectedDiscoveredReceiver?.endpoint
        } else {
            FixedReceiverEndpoint.parseIPv4(receiverText)
        }
        if (receiverText.isNotBlank() && receiverEndpoint == null) {
            phase3PlanMessage = "Enter a numeric IPv4 address for the fixed receiver on UDP port 5004, or leave it blank for capture only."
            renderPhase3()
            return
        }
        if (usbMode.isChecked && !automaticUsb) {
            val port = usbPort.text.toString().toIntOrNull()
            if (port == null || port !in 1..65535) { phase3PlanMessage = "Enter a USB media port from 1 to 65535."; renderPhase3(); return }
            receiverEndpoint = receiverEndpoint?.copy(port = port)
        }
        if (!usbMode.isChecked && receiverText.isNotBlank() && receiverText == prefs.getString("discoveredAddress", null)) {
            receiverEndpoint = receiverEndpoint?.copy(port = prefs.getInt("discoveredPort", 5004))
        }
        val selectedUsb = if (automaticUsb) discoveredUsb?.link else if (usbMode.isChecked) usbCandidates.getOrNull(usbAddresses.selectedItemPosition - 1) else null
        if (usbMode.isChecked && (selectedUsb == null || !selectedUsb.isPresent() || receiverEndpoint == null || !selectedUsb.hasExclusivePeerRoute(receiverEndpoint.address))) {
            phase3PlanMessage = "USB not ready: enable USB tethering, refresh and explicitly select its local address, then enter the PC address on that link."
            renderPhase3(); return
        }
        if (normalRun && receiverEndpoint == null) {
            phase3Snapshot = phase3Snapshot.copy(state = "failed", message = "Select a PC in Settings or enter its IPv4 address.")
            renderPhase3(); ensurePreview(); return
        }
        val plan = directModePlans.distinctBy { it.width to it.height }.getOrNull(modes.selectedItemPosition)
        if (plan == null) {
            phase3PlanMessage = "No direct hardware H.264 mode is available for this camera route. Review the plan notes."
            if (phase3Snapshot.finishedAt == null) {
                phase3Snapshot = phase3Snapshot.copy(
                    state = "failed",
                    message = phase3PlanMessage,
                    error = "No exact camera output and hardware H.264 encoder mode at 30 fps."
                )
            }
            renderPhase3()
            return
        }
        if (!normalRun && phase3Snapshot.finishedAt != null && !runtimeReportExported) {
            phase3PlanMessage = "Export the previous runtime JSON before starting another run."
            renderPhase3()
            return
        }
        phase3Experiment?.stopByUser()
        runtimeReportExported = false
        phase3PlanMessage = "Starting the selected route."
        phase3Snapshot = ExperimentSnapshot(
            state = "preparing",
            message = "Preparing " + route.label + " at " + plan.width + "×" + plan.height + "@30.",
            appVersionName = BuildConfig.VERSION_NAME,
            routeLabel = route.label,
            cameraId = route.cameraId,
            physicalCameraId = route.physicalCameraId,
            width = plan.width,
            height = plan.height,
            encoderName = plan.encoderName,
            hardwareAccelerated = true,
            encoderConfigurationSucceeded = null,
            captureSessionConfigured = null,
            encoderWidthAlignmentPixels = plan.widthAlignment,
            encoderHeightAlignmentPixels = plan.heightAlignment,
            cameraAdvertises1080p = plan.cameraAdvertises1080p,
            exactDirect1080pSupported = plan.direct1080pSupported,
            requestedBitrateBps = plan.bitrateBps,
            requestedBitrateMode = plan.bitrateModeName,
            cameraAeFpsRange = plan.fpsRange.lower.toString() + "–" + plan.fpsRange.upper,
            planNotes = plan.diagnosticNotes
        )
        phase3Experiment = CameraToEncoderExperiment(
            context = this,
            route = route,
            plan = plan,
            onSnapshot = { snapshot ->
            phase3Snapshot = snapshot
            phase3PlanMessage = when (snapshot.state) {
                "running" -> if (normalRun) "Continuous streaming; stop when finished." else if (snapshot.transport != null) {
                    "The ten-minute RTP/H.264 run is active for " + snapshot.transport.destination + "."
                } else "The five-minute direct-surface run is active."
                "stopping" -> "The encoder is draining final output."
                "completed", "stopped", "failed" -> "Export the runtime JSON before starting another run."
                else -> snapshot.message
            }
            renderPhase3()
            if (snapshot.isTerminal) {
                stopLanMonitor()
                val nextLens = pendingLiveLens
                pendingLiveLens = null
                if (activityDestroyed) { previewSurface?.release(); previewSurface = null }
                else if (nextLens != null && foreground && snapshot.state == "stopped") {
                    val width = snapshot.width; val height = snapshot.height
                    refreshPhase3Plans(nextLens)
                    val mode = directModePlans.distinctBy { it.width to it.height }
                        .indexOfFirst { it.width == width && it.height == height }
                    if (mode >= 0) {
                        modes.setSelection(mode)
                        phase3Routes.setSelection(cameraRoutes.indexOf(nextLens))
                        transformPreview()
                        startPhase3Experiment()
                    } else {
                        phase3Snapshot = snapshot.copy(state = "failed", message = "Lens mode unavailable; choose a mode in Settings.")
                        renderPhase3(); ensurePreview()
                    }
                } else ensurePreview()
            }
            },
            receiverEndpoint = receiverEndpoint,
            usbLink = selectedUsb,
            previewSurface = if (normalRun) previewSurface else null,
            continuous = normalRun,
            microphoneInputId = if (microphoneEnabled.isChecked) inputChoices.getOrNull(microphoneInputs.selectedItemPosition - 1)?.id else null,
            microphoneInitiallyMuted = microphoneMuted.isChecked,
            microphoneMusicMode = microphoneMusic.isChecked,
            initialZoom = zoomForRoute(), initialControls = selectedControls
        ).also { it.start() }
        if (receiverEndpoint != null && selectedUsb == null) startLanMonitor(receiverEndpoint)
        renderPhase3()
    }

    private fun stopPhase3Experiment() {
        pendingLiveLens = null
        phase3Experiment?.let { selectedZoom = it.zoom }
        phase3Experiment?.stopByUser()
        phase3Snapshot = phase3Snapshot.copy(state = "stopping", message = "Stopping and draining the encoder…")
        renderPhase3()
    }

    private fun openRuntimeReportPicker() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, runtimeReportFileName())
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, CREATE_RUNTIME_REPORT_REQUEST)
    }

    private fun exportRuntimeReport(uri: Uri) {
        val snapshot = phase3Snapshot
        Thread({
            val message = try {
                val output = contentResolver.openOutputStream(uri, "wt")
                    ?: throw IllegalStateException("The selected document cannot be opened for writing.")
                OutputStreamWriter(output, Charsets.UTF_8).use {
                    it.write(RuntimeExperimentReportJson.encode(snapshot))
                }
                "Runtime JSON exported."
            } catch (error: Exception) {
                "Runtime report export failed (" + error.javaClass.simpleName + ")."
            }
            runOnUiThread {
                if (message == "Runtime JSON exported.") runtimeReportExported = true
                phase3PlanMessage = message
                renderPhase3()
            }
        }, "camsure-phase3-report-export").start()
    }

    private fun buildPhase3Panel(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        panel.addView(TextView(this).apply {
            text = "Camera and connection settings"
            textSize = 17f
            settingsText(this, com.camsure.profiler.R.color.settings_text)
            typeface = Typeface.DEFAULT_BOLD
        }, matchWrap())
        panel.addView(TextView(this).apply {
            text = "Stop streaming to change camera, resolution or connection. USB: connect a cable and manually enable USB tethering in Android Settings. USB debugging is not required."
            textSize = 13f
            settingsText(this, com.camsure.profiler.R.color.settings_secondary)
            setPadding(0, dp(4), 0, dp(8))
        }, matchWrap())
        phase3Routes = Spinner(this).apply { isEnabled = false }
        panel.addView(phase3Routes, matchWrap())
        modes = Spinner(this)
        panel.addView(modes, matchWrap())
        highResolutionTrial = android.widget.Switch(this).apply {
            text = "Experimental 4K · may stutter"
            setOnCheckedChangeListener { _, _ -> refreshPhase3Plans(selectedCameraRoute); renderPhase3(); saveSettings() }
        }
        panel.addView(highResolutionTrial, matchWrap())
        exact1080Trial = android.widget.Switch(this).apply {
            text = "Try unverified 1080p"
            setOnCheckedChangeListener { _, _ -> refreshPhase3Plans(selectedCameraRoute); renderPhase3(); saveSettings() }
        }
        panel.addView(exact1080Trial, matchWrap())
        phase4ReceiverChoices = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            mutableListOf(ReceiverChoice(null))
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        phase4DiscoveredReceivers = Spinner(this).apply {
            adapter = phase4ReceiverChoices
            isEnabled = false
        }
        panel.addView(phase4DiscoveredReceivers, matchWrap(dp(6)))
        phase4DiscoveryButton = actionButton("Find receivers on local network") {
            toggleReceiverDiscovery()
        }
        panel.addView(phase4DiscoveryButton, matchWrap(dp(6)))
        phase4DiscoveryStatus = TextView(this).apply {
            text = "Search is off."
            textSize = 12f
            settingsText(this, com.camsure.profiler.R.color.settings_secondary)
            setPadding(dp(2), dp(4), dp(2), dp(6))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        panel.addView(phase4DiscoveryStatus, matchWrap())
        usbMode = android.widget.CheckBox(this).apply {
            text = "USB Network Mode (off = Wireless)"
            setOnCheckedChangeListener { _, checked ->
                stopReceiverDiscovery(); selectedDiscoveredReceiver = null
                usbStatus.text = if (checked) "Enable USB tethering manually. Refresh and confirm its local address; enter the Windows USB adapter IPv4 below." else "LAN / Wi-Fi selected."
                renderPhase3()
                saveSettings()
                if (checked && ::usbPc.isInitialized) refreshUsbNetworks()
            }
        }
        panel.addView(usbMode, matchWrap())
        usbAddresses = Spinner(this)
        usbAddresses.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("Select USB local address"))
        panel.addView(usbAddresses, matchWrap())
        usbStatus = TextView(this).apply { text = "LAN / Wi-Fi selected."; textSize = 12f }
        panel.addView(usbStatus, matchWrap())
        usbPort = EditText(this).apply { hint = "USB media port"; setText("5004"); inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine(true) }
        panel.addView(usbPort, matchWrap())
        usbRefreshButton = actionButton("Refresh USB network addresses") { refreshUsbNetworks() }
        panel.addView(usbRefreshButton, matchWrap())
        phase4ReceiverIp = EditText(this).apply {
            hint = "Optional fixed receiver IPv4 · blank = selected receiver or capture only"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            textSize = 14f
            setPadding(dp(10), dp(8), dp(10), dp(8))
            settingsBackground(this, com.camsure.profiler.R.color.settings_background)
        }
        panel.addView(phase4ReceiverIp, matchWrap(dp(6)))
        preparePhase3Button = actionButton("Prepare camera routes") {
            requestCameraPermission(CameraAction.PREPARE_PHASE3)
        }
        startPhase3Button = actionButton("Run timed test · capture 5 min / stream 10 min") {
            normalRun = false
            stopPreview { startPhase3Experiment() }
        }.apply { isEnabled = false }
        stopPhase3Button = actionButton("Stop camera run") {
            stopPhase3Experiment()
        }.apply { isEnabled = false }
        exportPhase3Button = actionButton("Export runtime JSON") {
            openRuntimeReportPicker()
        }.apply { isEnabled = false }
        diagnostics = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        panel.addView(actionButton("Diagnostics") { diagnostics.visibility = if (diagnostics.visibility == View.VISIBLE) View.GONE else View.VISIBLE }, matchWrap())
        panel.addView(diagnostics, matchWrap())
        for (v in listOf(scanButton, exportButton, settingsButton, statusText, reportText)) {
            (v.parent as? android.view.ViewGroup)?.removeView(v)
            diagnostics.addView(v, matchWrap())
        }
        diagnostics.addView(preparePhase3Button, matchWrap())
        diagnostics.addView(startPhase3Button, matchWrap(dp(6)))
        diagnostics.addView(stopPhase3Button, matchWrap(dp(6)))
        diagnostics.addView(exportPhase3Button, matchWrap(dp(6)))
        phase3StatusText = TextView(this).apply {
            textSize = 13f
            settingsText(this, com.camsure.profiler.R.color.settings_secondary)
            setPadding(dp(2), dp(9), dp(2), dp(6))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        diagnostics.addView(phase3StatusText, matchWrap())
        phase3ReportText = TextView(this).apply {
            textSize = 12f
            settingsText(this, com.camsure.profiler.R.color.settings_text)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            settingsBackground(this, com.camsure.profiler.R.color.settings_background)
        }
        diagnostics.addView(phase3ReportText, matchWrap())
        phase3Routes.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {
                refreshPhase3Plans(null)
                renderPhase3()
            }

            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val route = parent?.getItemAtPosition(position) as? CameraRoute
                selectIdleCameraRoute(route)
            }
        }
        phase4DiscoveredReceivers.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {
                selectedDiscoveredReceiver = null
            }

            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val choice = parent?.getItemAtPosition(position) as? ReceiverChoice
                selectedDiscoveredReceiver = choice?.receiver
                if (selectedDiscoveredReceiver != null && phase4ReceiverIp.text.isNotBlank()) {
                    phase4ReceiverIp.text.clear()
                }
                renderPhase3()
                saveSettings()
            }
        }
        arrangeSettings(panel)
        renderPhase3()
        return panel
    }

    private fun settingsSection(parent: LinearLayout, title: String): LinearLayout {
        parent.addView(settingsLabel(title.uppercase(java.util.Locale.ROOT)).apply {
            setPadding(dp(16), dp(16), 0, dp(8))
        }, matchWrap(dp(8)))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(getColor(com.camsure.profiler.R.color.settings_surface))
            }
        }
        settingsCards.add(card)
        parent.addView(card, matchWrap())
        return card
    }

    private lateinit var microphoneOptions: LinearLayout
    private fun arrangeSettings(panel: LinearLayout) {
        // Reuse the existing controls/listeners; only their presentation changes.
        panel.removeAllViews()
        settingsNotice = settingsLabel("Changes are saved automatically.")
        panel.addView(settingsNotice, matchWrap(dp(6)))
        val connection = settingsSection(panel, "Connection")
        connectionModes = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Wireless", "USB"))
            minimumHeight = dp(48)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    val selectedUsb = position == 1
                    if (usbMode.isChecked != selectedUsb) usbMode.isChecked = selectedUsb
                }
            }
        }
        addSettingsField(connection, "Connection Type", connectionModes)

        wirelessSettings = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wirelessSettings.addView(settingsLabel("Same network. Start the OBS receiver, then Find PCs."), matchWrap(dp(6)))
        addSettingsField(wirelessSettings, "OBS PC", phase4DiscoveredReceivers)
        (phase4DiscoveryButton.parent as? android.view.ViewGroup)?.removeView(phase4DiscoveryButton)
        wirelessSettings.addView(phase4DiscoveryButton, matchWrap(dp(6)))
        (phase4DiscoveryStatus.parent as? android.view.ViewGroup)?.removeView(phase4DiscoveryStatus)
        wirelessSettings.addView(phase4DiscoveryStatus, matchWrap())
        connection.addView(wirelessSettings, matchWrap())

        usbSettings = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        usbSettings.addView(settingsLabel("Enable USB tethering. Start the OBS USB receiver, then Find PC."), matchWrap(dp(6)))
        usbPc = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Find your OBS PC"))
        }
        addSettingsField(usbSettings, "OBS PC / camera", usbPc)
        usbRefreshButton.text = "Find PC"
        usbSettings.addView(usbRefreshButton, matchWrap(dp(6)))
        usbSettings.addView(usbStatus, matchWrap())
        usbManual = android.widget.Switch(this).apply {
            text = "Manual setup"
            setOnCheckedChangeListener { _, _ -> renderPhase3() }
        }
        addSettingsSwitch(usbSettings, usbManual)
        usbAdvanced = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        addSettingsField(usbAdvanced, "Phone address", usbAddresses)
        addSettingsField(usbAdvanced, "Port", usbPort)
        usbSettings.addView(usbAdvanced, matchWrap())
        connection.addView(usbSettings, matchWrap())

        phase4ReceiverIp.hint = "e.g. 192.168.1.10"
        manualAddress = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pcAddressLabel = addSettingsField(manualAddress, "PC address", phase4ReceiverIp)
        connection.addView(manualAddress, matchWrap())

        val camera = settingsSection(panel, "Camera & video")
        addSettingsField(camera, "Camera / lens", phase3Routes)
        addSettingsField(camera, "Resolution · 30 fps", modes)
        resolutionHint = settingsLabel("Supported modes only.")
        camera.addView(resolutionHint, matchWrap(dp(6)))
        val microphone = settingsSection(panel, "Microphone")
        microphoneOptions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        microphoneNotice = settingsLabel("48 kHz mono. Check external mic routing before use.")
        microphoneEnabled = android.widget.Switch(this).apply {
            text = "Enable microphone"; isChecked = prefs.getBoolean("microphoneEnabled", false)
            setOnCheckedChangeListener { _, enabled ->
                if (enabled && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 4401)
                microphoneOptions.visibility = if (enabled) View.VISIBLE else View.GONE
                saveSettings()
            }
        }
        microphoneInputs = Spinner(this)
        microphoneMusic = android.widget.Switch(this).apply {
            text = "Music mode"
            isChecked = prefs.getBoolean("microphoneMusic", false)
            setOnCheckedChangeListener { _, _ -> saveSettings() }
        }
        microphoneMuted = android.widget.Switch(this).apply {
            text = "Mute microphone"; isChecked = prefs.getBoolean("microphoneMuted", false)
            setOnCheckedChangeListener { _, muted -> phase3Experiment?.muteMicrophone(muted); saveSettings() }
        }
        addSettingsSwitch(microphone, microphoneEnabled)
        addSettingsField(microphoneOptions, "Input", microphoneInputs)
        addSettingsSwitch(microphoneOptions, microphoneMusic)
        addSettingsSwitch(microphoneOptions, microphoneMuted)
        microphoneOptions.addView(microphoneNotice, matchWrap())
        microphoneOptions.visibility = if (microphoneEnabled.isChecked) View.VISIBLE else View.GONE
        microphone.addView(microphoneOptions, matchWrap())
        refreshMicrophones()
        microphoneInputs.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { saveSettings() }
        }
        audioManager.registerAudioDeviceCallback(audioDevices, android.os.Handler(mainLooper))

        // Trials remain opt-in, beneath the existing Diagnostics entry point.
        diagnostics.addView(highResolutionTrial, 0, matchWrap())
        diagnostics.addView(exact1080Trial, 1, matchWrap())
        diagnostics.addView(settingsLabel("Experimental modes may fail. 4K is unqualified; exact 1080p applies only to 1080p. Leave the PC unset for capture-only tests."), 2, matchWrap(dp(6)))
        val diagnosticsCard = settingsSection(panel, "Diagnostics")
        (diagnostics.parent as? android.view.ViewGroup)?.removeView(diagnostics)
        diagnostics.visibility = View.VISIBLE
        diagnosticsCard.addView(actionButton("Diagnostics  ›") {
            val page = openSettingsDetail("Diagnostics")
            (diagnostics.parent as? android.view.ViewGroup)?.removeView(diagnostics)
            page.addView(diagnostics, matchWrap())
            applySettingsTheme()
        }.apply { background = null; gravity = Gravity.START or Gravity.CENTER_VERTICAL; minHeight = dp(56) }, matchWrap())
    }

    private val settingsCards = mutableListOf<View>()
    private val settingsTextColors = mutableMapOf<TextView, Int>()
    private val settingsBackgroundColors = mutableMapOf<View, Int>()
    private fun settingsText(view: TextView, color: Int) { settingsTextColors[view] = color; view.setTextColor(getColor(color)) }
    private fun settingsBackground(view: View, color: Int) { settingsBackgroundColors[view] = color; view.setBackgroundColor(getColor(color)) }
    private fun applySettingsTheme() {
        theme.applyStyle(com.camsure.profiler.R.style.AppTheme, true)
        settingsCards.forEach { card ->
            (card.background as? android.graphics.drawable.GradientDrawable)?.setColor(getColor(com.camsure.profiler.R.color.settings_surface))
        }
        settingsTextColors.forEach { (view, color) -> view.setTextColor(getColor(color)) }
        settingsBackgroundColors.forEach { (view, color) -> view.setBackgroundColor(getColor(color)) }
        val accent = android.content.res.ColorStateList.valueOf(getColor(com.camsure.profiler.R.color.settings_accent))
        val textColors = android.content.res.ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(getColor(com.camsure.profiler.R.color.settings_secondary), getColor(com.camsure.profiler.R.color.settings_text)))
        fun refresh(view: View) {
            if (view is TextView && view !in settingsTextColors) view.setTextColor(textColors)
            if (view is android.widget.CompoundButton) view.buttonTintList = accent
            if (view is android.widget.Switch) {
                view.thumbTintList = accent
                view.trackTintList = android.content.res.ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(getColor(com.camsure.profiler.R.color.settings_accent), getColor(com.camsure.profiler.R.color.settings_secondary)))
            }
            if (view is EditText) view.backgroundTintList = accent
            if (view is Button && view !is android.widget.CompoundButton)
                view.backgroundTintList = android.content.res.ColorStateList.valueOf(getColor(com.camsure.profiler.R.color.settings_surface))
            if (view is Spinner) (view.adapter as? ArrayAdapter<*>)?.notifyDataSetChanged()
            if (view is android.view.ViewGroup) for (index in 0 until view.childCount) refresh(view.getChildAt(index))
        }
        refresh(settingsPage)
        detailPage?.let { refresh(it) }
        window.statusBarColor = getColor(com.camsure.profiler.R.color.settings_background)
        window.navigationBarColor = getColor(com.camsure.profiler.R.color.settings_background)
        val dark = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.setSystemBarsAppearance(
            if (dark) 0 else android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        else {
            @Suppress("DEPRECATION")
            val mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or if (Build.VERSION.SDK_INT >= 27) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (window.decorView.systemUiVisibility and mask.inv()) or if (dark) 0 else mask
        }
    }

    private fun settingsLabel(label: String, heading: Boolean = false) = TextView(this).apply {
        text = label
        textSize = if (heading) 18f else 13f
        settingsText(this, if (heading) com.camsure.profiler.R.color.settings_text else com.camsure.profiler.R.color.settings_secondary)
        if (heading) typeface = Typeface.DEFAULT_BOLD
    }

    private fun refreshMicrophones() {
        if (!::microphoneInputs.isInitialized || isStreamActive()) return
        val selectedKey = inputChoices.getOrNull(microphoneInputs.selectedItemPosition - 1)?.key
            ?: prefs.getString("microphoneInput", null)
        val key = if (selectedKey?.startsWith("15|") == true) "phone" else selectedKey ?: "auto"
        inputChoices = com.camsure.profiler.audio.MicrophoneStream.inputs(this)
        if (inputChoices.count { it.key == key } != 1) {
            inputChoices = inputChoices.filterNot { it.key == key } +
                com.camsure.profiler.audio.MicrophoneInput(-3, key, "Mic unavailable · choose another")
        }
        microphoneInputs.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            listOf("Select mic") + inputChoices.map { it.label })
        microphoneInputs.setSelection(inputChoices.indexOfFirst { it.key == key } + 1)
        refreshSelectionRows()
    }

    private data class SelectionRow(val source: Spinner, val row: View, val value: TextView)
    private val selectionRows = mutableListOf<SelectionRow>()
    private var detailPage: ScrollView? = null
    private var detailBody: LinearLayout? = null
    private var detailSource: Spinner? = null
    private var detailSignature: String? = null

    private fun addSettingsDivider(parent: LinearLayout) {
        if (parent.childCount == 0) return
        parent.addView(View(this).apply {
            settingsBackground(this, com.camsure.profiler.R.color.settings_secondary)
            alpha = 0.2f
        }, LinearLayout.LayoutParams(-1, dp(1)))
    }

    private fun addSettingsSwitch(parent: LinearLayout, control: android.widget.CompoundButton) {
        addSettingsDivider(parent)
        control.minHeight = dp(56)
        control.textSize = 15f
        control.setPadding(0, dp(8), 0, dp(8))
        parent.addView(control, matchWrap())
    }

    private fun addSettingsField(parent: LinearLayout, label: String, field: View): TextView {
        (field.parent as? android.view.ViewGroup)?.removeView(field)
        if (field.id == View.NO_ID) field.id = View.generateViewId()
        val labelView = settingsLabel(label).apply {
            textSize = 15f
            labelFor = field.id
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), dp(12), dp(12))
        }
        addSettingsDivider(parent)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            addView(labelView, LinearLayout.LayoutParams(0, -2, 0.45f))
        }
        if (field is Spinner) {
            val value = settingsLabel("").apply {
                textSize = 15f
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setPadding(0, dp(12), 0, dp(12))
            }
            row.addView(value, LinearLayout.LayoutParams(0, -2, 0.55f))
            // Keep the existing selection owner attached so platform callbacks and
            // programmatic selections still work; the public row opens our page.
            field.visibility = View.INVISIBLE
            field.background = null
            field.alpha = 0f
            field.isClickable = false
            field.isLongClickable = false
            field.isFocusable = false
            field.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            row.addView(field, LinearLayout.LayoutParams(1, 1))
            row.isFocusable = true
            row.setOnClickListener { if (field.isEnabled) showSelectionPage(labelView.text.toString(), field) }
            selectionRows.add(SelectionRow(field, row, value))
        } else row.addView(field, LinearLayout.LayoutParams(0, -2, 0.55f))
        parent.addView(row, matchWrap())
        refreshSelectionRows()
        return labelView
    }

    private fun refreshSelectionRows() {
        selectionRows.forEach { binding ->
            val selected = binding.source.selectedItem?.toString() ?: "Choose"
            binding.value.text = "$selected  ›"
            binding.row.isEnabled = binding.source.isEnabled
            binding.row.alpha = if (binding.source.isEnabled) 1f else 0.45f
            binding.row.contentDescription = "${(binding.row as LinearLayout).getChildAt(0).let { (it as TextView).text }}, $selected"
            binding.row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            for (i in 0 until binding.row.childCount) binding.row.getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        detailSource?.let { refreshSelectionPage(it) }
    }

    private fun openSettingsDetail(title: String): LinearLayout {
        closeSettingsDetail()
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(actionButton("‹") { closeSettingsDetail() }.apply {
                contentDescription = "Back"
                background = null
                textSize = 28f
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(settingsLabel(title, heading = true), LinearLayout.LayoutParams(0, -2, 1f))
        }
        val page = ScrollView(this).apply {
            isFillViewport = true
            settingsBackground(this, com.camsure.profiler.R.color.settings_background)
            setOnApplyWindowInsetsListener { view, insets ->
                @Suppress("DEPRECATION")
                view.setPadding(dp(16), dp(8) + insets.systemWindowInsetTop, dp(16), dp(8) + insets.systemWindowInsetBottom)
                insets
            }
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(header, matchWrap())
                addView(body, matchWrap(dp(16)))
            })
        }
        detailPage = page
        detailBody = body
        (settingsPage.parent as FrameLayout).addView(page, FrameLayout.LayoutParams(-1, -1))
        settingsPage.visibility = View.GONE
        page.requestApplyInsets()
        applySettingsTheme()
        header.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        return body
    }

    private fun showSelectionPage(title: String, source: Spinner) {
        openSettingsDetail(title)
        detailSource = source
        refreshSelectionPage(source)
    }

    private fun refreshSelectionPage(source: Spinner) {
        val adapter = source.adapter ?: return
        val choices = (0 until adapter.count).map { adapter.getItem(it) }
        val signature = "${source.isEnabled}|${source.selectedItemPosition}|${choices.joinToString()}"
        if (signature == detailSignature) return
        detailSignature = signature
        val body = detailBody ?: return
        // Forget the previous choice views before replacing an updated inventory.
        fun forget(view: View) {
            settingsTextColors.remove(view)
            settingsBackgroundColors.remove(view)
            settingsCards.remove(view)
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) forget(view.getChildAt(i))
        }
        forget(body)
        body.removeAllViews()
        val card = settingsSection(body, "Choose an option")
        if (choices.isEmpty()) card.addView(settingsLabel("No available options"), matchWrap())
        choices.forEachIndexed { index, choice ->
            addSettingsDivider(card)
            card.addView(actionButton("${if (index == source.selectedItemPosition) "✓" else "　"}  $choice") {
                if (!source.isEnabled || source.adapter !== adapter || index >= adapter.count || adapter.getItem(index) != choice) {
                    detailSignature = null
                    refreshSelectionPage(source)
                    return@actionButton
                }
                source.setSelection(index)
                // A hidden native selection can defer its callback until layout;
                // invoke the same existing handler now. Route handlers are idempotent.
                source.onItemSelectedListener?.onItemSelected(source, null, index, adapter.getItemId(index))
                closeSettingsDetail()
                refreshSelectionRows()
            }.apply {
                background = null
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                textSize = 16f
                minHeight = dp(56)
                isEnabled = source.isEnabled
                contentDescription = "$choice${if (index == source.selectedItemPosition) ", selected" else ""}"
            }, matchWrap())
        }
        applySettingsTheme()
    }

    private fun closeSettingsDetail() {
        val page = detailPage ?: return
        if (diagnostics.parent != null && isDescendantOf(diagnostics, page)) (diagnostics.parent as android.view.ViewGroup).removeView(diagnostics)
        fun forget(view: View) {
            settingsTextColors.remove(view)
            settingsBackgroundColors.remove(view)
            settingsCards.remove(view)
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) forget(view.getChildAt(i))
        }
        forget(page)
        (page.parent as? android.view.ViewGroup)?.removeView(page)
        detailPage = null
        detailBody = null
        detailSource = null
        detailSignature = null
        settingsPage.visibility = if (settingsOpen) View.VISIBLE else View.GONE
    }

    private fun isDescendantOf(view: View, ancestor: View): Boolean {
        var parent = view.parent
        while (parent is View) { if (parent === ancestor) return true; parent = parent.parent }
        return false
    }

    private fun validateSettingsInputs() {
        val address = phase4ReceiverIp.text.toString().trim()
        phase4ReceiverIp.error = if (address.isNotEmpty() && FixedReceiverEndpoint.parseIPv4(address) == null)
            "Enter a numeric IPv4 address, such as 192.168.1.10." else null
        val port = usbPort.text.toString().toIntOrNull()
        usbPort.error = if (usbMode.isChecked && (port == null || port !in 1..65535)) "Use a port from 1 to 65535." else null
    }

    private fun toggleReceiverDiscovery() {
        if (usbMode.isChecked) { usbStatus.text = "USB mode uses explicit PC address selection."; return }
        if (receiverDiscovery?.isRunning == true) {
            stopReceiverDiscovery()
            return
        }
        receiverDiscovery?.close()
        receiverDiscovery = null
        try {
            receiverDiscovery = NsdReceiverDiscovery(this) { receivers, message ->
                updateDiscoveredReceivers(receivers, message)
            }.also { it.start() }
            phase4DiscoveryStatus.text = "Searching for PCs…"
        } catch (error: Exception) {
            receiverDiscovery = null
            phase4DiscoveryStatus.text = "Receiver discovery is unavailable (${error.javaClass.simpleName})."
        }
        renderPhase3()
    }

    private fun stopReceiverDiscovery() {
        usbDiscovery?.close()
        usbDiscovery = null
        receiverDiscovery?.close()
        receiverDiscovery = null
        if (!::phase4ReceiverChoices.isInitialized || activityDestroyed) return
        selectedDiscoveredReceiver?.let { if (phase4ReceiverIp.text.isBlank()) phase4ReceiverIp.setText(it.endpoint.address.hostAddress) }
        discoveredReceivers = emptyList()
        selectedDiscoveredReceiver = null
        setReceiverChoices(emptyList(), null)
        phase4DiscoveryStatus.text = "Search stopped."
        renderPhase3()
    }

    private fun updateDiscoveredReceivers(receivers: List<DiscoveredReceiver>, message: String) {
        if (activityDestroyed || !::phase4ReceiverChoices.isInitialized) return
        val previous = selectedDiscoveredReceiver
        val previousName = previous?.serviceName
        discoveredReceivers = receivers
        selectedDiscoveredReceiver = receivers.firstOrNull { it.serviceName == previousName }
        if (previous != null && selectedDiscoveredReceiver == null && phase4ReceiverIp.text.isBlank()) {
            phase4ReceiverIp.setText(previous.endpoint.address.hostAddress)
        }
        setReceiverChoices(receivers, selectedDiscoveredReceiver)
        phase4DiscoveryStatus.text = message
        renderPhase3()
    }

    private fun setReceiverChoices(receivers: List<DiscoveredReceiver>, selected: DiscoveredReceiver?) {
        phase4ReceiverChoices.clear()
        phase4ReceiverChoices.add(ReceiverChoice(null))
        receivers.forEach { phase4ReceiverChoices.add(ReceiverChoice(it)) }
        val selectedPosition = selected?.let { receiver ->
            receivers.indexOfFirst { it.serviceName == receiver.serviceName }.takeIf { it >= 0 }?.plus(1)
        } ?: 0
        phase4DiscoveredReceivers.setSelection(selectedPosition)
    }

    private fun renderPhase3() {
        if (activityDestroyed || !::phase3StatusText.isInitialized) return
        val active = phase3Snapshot.state == "preparing" ||
            phase3Snapshot.state == "opening_camera" ||
            phase3Snapshot.state == "running" ||
            phase3Snapshot.state == "stopping"
        phase3Routes.isEnabled = !active && cameraRoutes.isNotEmpty()
        highResolutionTrial.isEnabled = !active
        exact1080Trial.isEnabled = !active
        phase4DiscoveredReceivers.isEnabled = !active && discoveredReceivers.isNotEmpty()
        phase4DiscoveryButton.text = if (receiverDiscovery?.isRunning == true) {
            "Stop searching"
        } else {
            "Find PCs"
        }
        usbPort.isEnabled = !active && usbMode.isChecked
        usbRefreshButton.isEnabled = !active && usbMode.isChecked
        phase4DiscoveryButton.isEnabled = !active && !usbMode.isChecked
        usbMode.isEnabled = !active
        usbAddresses.isEnabled = !active && usbMode.isChecked
        phase4ReceiverIp.isEnabled = !active
        preparePhase3Button.isEnabled = !active
        startPhase3Button.isEnabled = !active && selectedCameraRoute != null &&
            directModePlans.isNotEmpty() &&
            (phase3Snapshot.finishedAt == null || runtimeReportExported)
        stopPhase3Button.isEnabled = phase3Snapshot.state == "preparing" ||
            phase3Snapshot.state == "opening_camera" || phase3Snapshot.state == "running"
        exportPhase3Button.isEnabled = phase3Snapshot.isTerminal && phase3Snapshot.finishedAt != null
        if (active) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val exportReminder = if (phase3Snapshot.finishedAt != null && !runtimeReportExported) {
            "Export this run before starting another."
        } else ""
        phase3StatusText.text = listOf(phase3Snapshot.message, phase3PlanMessage, exportReminder)
            .filter { it.isNotBlank() }.distinct().joinToString("\n")
        modes.isEnabled = !active
        if (::microphoneEnabled.isInitialized) {
            microphoneEnabled.isEnabled = !active
            microphoneMusic.isEnabled = !active
            microphoneInputs.isEnabled = !active
            microphoneMuted.isEnabled = true
            if (active) microphoneNotice.text = phase3Experiment?.audioReport() ?: "Microphone off"
        }
        if (::connectionModes.isInitialized) {
            connectionModes.isEnabled = !active
            val connectionSelection = if (usbMode.isChecked) 1 else 0
            if (connectionModes.selectedItemPosition != connectionSelection) connectionModes.setSelection(connectionSelection)
            wirelessSettings.visibility = if (usbMode.isChecked) View.GONE else View.VISIBLE
            usbSettings.visibility = if (usbMode.isChecked) View.VISIBLE else View.GONE
            usbAdvanced.visibility = if (usbManual.isChecked) View.VISIBLE else View.GONE
            manualAddress.visibility = if (!usbMode.isChecked || usbManual.isChecked) View.VISIBLE else View.GONE
            usbPc.isEnabled = !active && !usbManual.isChecked
            usbManual.isEnabled = !active
            pcAddressLabel.text = if (usbMode.isChecked) "PC USB address" else "PC address"
            settingsNotice.text = if (active) "Stop streaming to change these options." else ""
            settingsNotice.visibility = if (active || phase3Snapshot.state == "failed" || phase3PlanMessage.startsWith("Enter") || phase3PlanMessage.startsWith("USB not ready") || phase3PlanMessage.startsWith("No direct")) View.VISIBLE else View.GONE
            if (phase3Snapshot.state == "failed") settingsNotice.append("\n${phase3Snapshot.message}")
            else if (phase3PlanMessage.startsWith("Enter") || phase3PlanMessage.startsWith("USB not ready") || phase3PlanMessage.startsWith("No direct"))
                settingsNotice.append("\n$phase3PlanMessage")
            resolutionHint.text = if (directModePlans.isEmpty()) "No supported modes. Check Diagnostics."
                else if (directModePlans.first().cameraAdvertises1080p && directModePlans.none { it.width == 1920 && it.height == 1080 })
                    "1080p lacks encoder support. Trial in Diagnostics."
                else "Experimental modes are in Diagnostics."
        }
        refreshSelectionRows()
        phase3ReportText.text = renderPhase3Snapshot(phase3Snapshot, directModePlans)
        renderHome()
        ensurePreview()
    }

    private fun renderPhase3Snapshot(snapshot: ExperimentSnapshot, plans: List<DirectModePlan>): String = buildString {
        appendLine(phase3Experiment?.audioReport() ?: "Microphone off")
        appendLine("DEVICE")
        appendLine("  " + snapshot.deviceManufacturer + " " + snapshot.deviceModel +
            " · Android " + snapshot.androidVersion + " (API " + snapshot.apiLevel + ")")
        appendLine("  Build " + snapshot.buildId + " · app " + snapshot.appVersionName)
        appendLine()
        appendLine("DIRECT CAMERA → HARDWARE H.264")
        appendLine("  State: " + snapshot.state)
        appendLine("  Route: " + (snapshot.routeLabel ?: selectedCameraRoute?.label ?: "not prepared"))
        appendLine("  Encoder configured: " + (snapshot.encoderConfigurationSucceeded?.toString() ?: "pending") +
            " · capture session configured: " + (snapshot.captureSessionConfigured?.toString() ?: "pending"))
        appendLine("  Encoder alignment: " +
            (snapshot.encoderWidthAlignmentPixels?.toString() ?: "—") + "×" +
            (snapshot.encoderHeightAlignmentPixels?.toString() ?: "—") +
            " · camera 1080p advertised " + (snapshot.cameraAdvertises1080p?.toString() ?: "unknown") +
            " · exact direct 1080p supported " + (snapshot.exactDirect1080pSupported?.toString() ?: "unknown"))
        if (snapshot.width != null && snapshot.height != null) {
            appendLine("  Requested: " + snapshot.width + "×" + snapshot.height + " @ " + snapshot.requestedFps +
                " fps · AE range " + (snapshot.cameraAeFpsRange ?: "not selected") +
                " · " + (snapshot.encoderName ?: "encoder not started") +
                " · " + (snapshot.requestedBitrateMode ?: "bitrate mode pending") +
                " · " + (snapshot.requestedBitrateBps?.let { (it / 1000).toString() + " kbps requested" } ?: "bitrate pending"))
        }
        appendLine("  Capture: " + snapshot.captureFrames + " frames · " + number(snapshot.captureFps) + " fps · dropped estimate " + snapshot.captureDroppedEstimate)
        appendLine("  Encoded: " + snapshot.encodedFrames + " frames · " + number(snapshot.encodedFps) + " fps · dropped estimate " + snapshot.encodedDroppedEstimate)
        appendLine("  Capture failures: " + snapshot.captureFailureCount)
        appendLine("  Keyframes: " + snapshot.keyframes + " · average interval " + number(snapshot.averageKeyframeIntervalSeconds) + " s")
        appendLine("  Encoded average bitrate: " + (snapshot.measuredBitrateBps?.let { (it / 1000).toString() + " kbps" } ?: "not available"))
        appendLine("  Encoder output: " + (snapshot.outputWidth?.toString() ?: "—") + "×" + (snapshot.outputHeight?.toString() ?: "—") +
            " · visible crop " + (snapshot.visibleCrop ?: "pending"))
        appendLine("  Profile/level: " + (snapshot.outputProfile?.toString() ?: "not reported") + "/" + (snapshot.outputLevel?.toString() ?: "not reported"))
        appendLine("  Timestamp order errors: capture " + snapshot.nonMonotonicCaptureTimestamps +
            " · encoder " + snapshot.nonMonotonicEncodedTimestamps)
        appendLine("  End of stream: " + (snapshot.endOfStreamSeen?.toString() ?: "pending") +
            " · app frame queue " + snapshot.appFrameQueueDepth +
            " · codec queue " + snapshot.codecInternalQueueDepth)
        appendLine("  Process CPU: avg " + number(snapshot.processCpuAveragePercent) + "% / peak " +
            number(snapshot.processCpuPeakPercent) + "% · thermal " +
            (snapshot.thermalStatusEnd ?: "not available"))
        appendLine("  Battery: " + (snapshot.batteryPercentEnd?.toString() ?: "—") + "% · " +
            (snapshot.batteryTemperatureCEnd?.let { number(it) + " °C" } ?: "temperature unavailable") +
            " · charging " + (snapshot.chargingEnd?.toString() ?: "unknown"))
        appendLine("  Duration: " + number(snapshot.durationSeconds) + " s")
        snapshot.transport?.let { transport ->
            appendLine()
            appendLine("PHASE 4 · RTP/H.264 UDP")
            appendLine("  Transport: " + transport.transportMode + " · link " + transport.linkState + " · local " + transport.localInterface + " / " + transport.localAddress + " · effective send buffer " + transport.effectiveSendBufferBytes)
            appendLine("  State: " + transport.state + " · receiver " + transport.destination +
                " · payload type " + transport.payloadType + " · packetization mode " + transport.packetizationMode)
            appendLine("  SSRC: " + transport.ssrc + " · RTP clock " + transport.timestampClockHz + " Hz · datagram cap " + transport.rtpDatagramLimitBytes + " bytes")
            appendLine("  Sent: " + transport.accessUnitsSent + " access units / " + transport.packetsSent + " packets · send errors " + transport.sendFailures + " · stale in-flight " + transport.inFlightStaleDrops)
            appendLine("  Current sender: " + transport.currentSenderFps + " FPS · RTP bitrate " + transport.currentRtpBitrateBps + " bps (includes RTP headers)")
            appendLine("  Source PTS: origin " + (transport.timestampOriginPresentationTimeUs?.toString() ?: "pending") +
                " µs · latest " + (transport.lastSentPresentationTimeUs?.toString() ?: "pending") + " µs")
            appendLine("  Sender queue: " + transport.queue.depth + " units / " + transport.queue.currentBytes + " bytes · high water " +
                transport.queue.highWaterDepth + " units / " + transport.queue.highWaterBytes + " bytes · oldest " +
                transport.queue.oldestItemAgeMs + " ms · age high water " + transport.queue.highWaterAgeMs +
                " ms / max " + transport.queue.maxQueueAgeMs + " ms")
            appendLine("  Sender drops: overflow " + transport.queue.droppedForOverflow + " · stale " + transport.queue.droppedAsStale +
                " · awaiting keyframe " + transport.queue.droppedWhileWaitingForKeyFrame + " · oversized " + transport.queue.droppedOversized +
                " · recovery flush " + transport.queue.recoveryFlushUnits)
            appendLine("  Sink: " + transport.sink.completedAccessUnits + " complete access units · incomplete " +
                transport.sink.incompleteUnitsDropped + " · oversized " + transport.sink.oversizedUnitsDropped +
                " · malformed " + transport.sink.malformedOutputDropped)
            appendLine("  Codec config: version " + transport.sink.codecConfigurationVersion + " · SPS " +
                transport.sink.codecConfigurationSpsCount + " / PPS " + transport.sink.codecConfigurationPpsCount +
                " · missing-config drops " + transport.missingCodecConfigurationDrops)
            appendLine("  Receiver delivery counters are reported by the Windows receiver; sender counters do not prove packet receipt.")
        }
        if (plans.isNotEmpty()) {
            appendLine()
            appendLine("Exact direct 30 fps modes for " +
                (selectedCameraRoute?.label ?: "selected route") + ": " +
                plans.distinctBy { it.width to it.height }
                    .joinToString { it.width.toString() + "×" + it.height + " " + "H.264" })
        }
        if (snapshot.planNotes.isNotEmpty()) {
            appendLine()
            appendLine("PLAN NOTES")
            snapshot.planNotes.forEach { appendLine("  " + it) }
        }
        appendLine()
        appendLine(snapshot.pathDescription)
        appendLine(snapshot.timestampCaveat)
        if (snapshot.error != null) appendLine("Error: " + snapshot.error)
        appendLine("GPU utilization is not exposed by the public app APIs used here.")
    }

    private fun isStreamActive() = phase3Experiment != null && com.camsure.profiler.session.CameraRunPolicy.active(phase3Snapshot.state)

    private fun showSettings(show: Boolean) {
        closeSettingsDetail()
        hideCameraTools()
        settingsOpen = show
        settingsPage.visibility = if (show) View.VISIBLE else View.GONE
    }

    @Deprecated("Platform back navigation for API 26")
    @android.annotation.SuppressLint("GestureBackNavigation") // API 33+ uses the registered platform callback.
    override fun onBackPressed() {
        leaveSettingsOrFinish()
    }

    private fun leaveSettingsOrFinish() {
        if (detailPage != null) { closeSettingsDetail(); return }
        if (settingsOpen) { saveSettings(); showSettings(false); ensurePreview() }
        else if (cameraTools.visibility == View.VISIBLE && activeTool != null) { activeTool = null; renderToolReadouts() }
        else if (cameraTools.visibility == View.VISIBLE) hideCameraTools()
        else finish()
    }

    private fun hideCameraTools() {
        activeTool = null
        toolEditorScroll.visibility = View.GONE
        cameraTools.visibility = View.GONE
        cameraToolsButton.contentDescription = "Show camera tools"
    }

    private fun saveSettings() {
        refreshSelectionRows()
        if (!settingsLoaded || !::modes.isInitialized) return
        val address = phase4ReceiverIp.text.toString().trim()
        val editor = prefs.edit().putBoolean("usb", usbMode.isChecked)
            .putBoolean("microphoneEnabled", microphoneEnabled.isChecked)
            .putBoolean("microphoneMuted", microphoneMuted.isChecked)
            .putBoolean("microphoneMusic", microphoneMusic.isChecked)
            .putBoolean("experimental4k", highResolutionTrial.isChecked).putBoolean("exact1080", exact1080Trial.isChecked)
        inputChoices.getOrNull(microphoneInputs.selectedItemPosition - 1)?.let { editor.putString("microphoneInput", it.key) }
        if (address.isBlank() || FixedReceiverEndpoint.parseIPv4(address) != null) editor.putString("address", address)
        usbPort.text.toString().toIntOrNull()?.takeIf { it in 1..65535 }?.let { editor.putString("port", it.toString()) }
        selectedCameraRoute?.let { editor.putString("route", it.cameraId + ":" + it.physicalCameraId) }
        directModePlans.distinctBy { it.width to it.height }.getOrNull(modes.selectedItemPosition)?.let {
            editor.putString("resolution", "${it.width}x${it.height}")
        }
        selectedDiscoveredReceiver?.let {
            editor.putString("address", it.endpoint.address.hostAddress)
            editor.putString("discoveredAddress", it.endpoint.address.hostAddress)
            editor.putInt("discoveredPort", it.endpoint.port)
        }
        usbCandidates.getOrNull(usbAddresses.selectedItemPosition - 1)?.let { editor.putString("usbLocal", it.toString() + ":" + it.interfaceIndex) }
        editor.apply()
    }

    private fun renderHome() {
        if (!::homeStatus.isInitialized) return
        renderZoom()
        val active = isStreamActive()
        homeStart.text = if (active) "■" else "▶"
        homeStart.contentDescription = if (active) "Stop streaming to OBS" else if (permissionMessage != null) "Allow camera access" else "Start streaming to OBS"
        homeStart.tooltipText = if (active) "Stop streaming" else "Start streaming"
        homeStart.isEnabled = phase3Snapshot.state != "stopping" && !previewStopping
        homeStatus.text = permissionMessage ?: when {
            phase3Snapshot.state == "failed" -> "Connection failed · check Settings"
            phase3Snapshot.transport?.state == "send_error" -> "Connection failed · stop and check Settings"
            phase3Snapshot.state == "running" && phase3Snapshot.transport == null -> "Timed camera test · preview resumes when stopped."
            phase3Snapshot.state == "running" && phase3Snapshot.encodedFrames > 0 -> "Streaming · ${if (usbMode.isChecked) "USB" else "Wireless"} · check OBS"
            active -> if (pendingLiveLens != null) "Switching lens…" else if (phase3Snapshot.state == "stopping") "Stopping…" else "Connecting…"
            else -> "Stopped · ${if (usbMode.isChecked) "USB Network Mode" else "Wireless"}" +
                if (phase3PlanMessage.startsWith("Enter") || phase3PlanMessage.startsWith("USB not ready") || phase3PlanMessage.startsWith("No direct")) " · check Settings" else ""
        }
    }

    private fun stopPreview(then: (() -> Unit)? = null) {
        previewRun?.let { selectedZoom = it.zoom }
        if (previewRun == null && !previewStopping) { then?.invoke(); return }
        afterPreviewStop = then
        if (!previewStopping) { previewStopping = true; previewRun?.stopByUser() }
        renderHome()
    }

    private fun ensurePreview() {
        if (!foreground || activityDestroyed || !::preview.isInitialized || !preview.isAvailable ||
            previewRun != null || previewStopping || isStreamActive() ||
            checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        val route = selectedCameraRoute ?: return
        try {
            val manager = getSystemService(android.hardware.camera2.CameraManager::class.java)
            val info = manager.getCameraCharacteristics(route.characteristicsCameraId)
            val sizes = info.get(android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(android.graphics.SurfaceTexture::class.java).orEmpty()
            previewSize = sizes.filter { it.width <= 1280 && it.height <= 720 }.maxByOrNull { it.width * it.height }
                ?: sizes.minByOrNull { it.width * it.height } ?: return
            preview.surfaceTexture?.setDefaultBufferSize(previewSize.width, previewSize.height)
            previewSurface?.release()
            previewSurface = android.view.Surface(preview.surfaceTexture)
            transformPreview()
            val ranges = info.get(android.hardware.camera2.CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
            val fps = ranges.firstOrNull { it.upper == 30 } ?: ranges.firstOrNull() ?: return
            val plan = DirectModePlan(previewSize.width, previewSize.height, "preview", 1, 1, 0, "preview", 0, fps, false, false, emptyList())
            previewRun = CameraToEncoderExperiment(this, route, plan, { snapshot ->
                renderZoom()
                if (snapshot.isTerminal) {
                    previewRun = null; previewStopping = false
                    val continuation = afterPreviewStop; afterPreviewStop = null
                    renderHome()
                    if (snapshot.state == "failed") homeStatus.text = "Preview unavailable: ${snapshot.message}"
                    if (activityDestroyed) { previewSurface?.release(); previewSurface = null }
                    if (continuation != null) continuation() else if (snapshot.state != "failed") ensurePreview()
                }
            }, previewSurface = previewSurface, previewOnly = true, initialZoom = zoomForRoute(), initialControls = selectedControls)
            previewRun?.start()
        } catch (error: Exception) { homeStatus.text = "Preview unavailable: ${error.message}" }
    }

    private fun transformPreview() {
        val route = selectedCameraRoute ?: return
        val info = getSystemService(android.hardware.camera2.CameraManager::class.java).getCameraCharacteristics(route.characteristicsCameraId)
        val sensor = info.get(android.hardware.camera2.CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        @Suppress("DEPRECATION")
        val rotation = windowManager.defaultDisplay.rotation * 90
        if (preview.width == 0 || preview.height == 0) return
        val geometry = PreviewGeometry.centerCrop(preview.width, preview.height,
            previewSize.width, previewSize.height, sensor, rotation)
        val centerX = preview.width / 2f; val centerY = preview.height / 2f
        val matrix = android.graphics.Matrix()
        matrix.setScale(geometry.scaleX, geometry.scaleY, centerX, centerY)
        matrix.postRotate(geometry.rotationDegrees, centerX, centerY)
        preview.setTransform(matrix)
    }

    @Suppress("DEPRECATION") // API 26+ inventory includes local Wi-Fi without internet validation.
    private fun startLanMonitor(endpoint: FixedReceiverEndpoint) {
        stopLanMonitor()
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val selected = cm.allNetworks.firstOrNull { network ->
            val caps = cm.getNetworkCapabilities(network)
            caps != null && (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) &&
                cm.getLinkProperties(network)?.routes?.any { it.matches(endpoint.address) } == true
        }
        val owner = phase3Experiment
        if (selected == null) { owner?.stopForLinkLoss(); return }
        val localAddresses = cm.getLinkProperties(selected)?.linkAddresses
        lanMonitor = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onLost(network: android.net.Network) {
                if (network == selected) runOnUiThread { owner?.stopForLinkLoss() }
            }
            override fun onLinkPropertiesChanged(network: android.net.Network, properties: android.net.LinkProperties) {
                if (network == selected && (properties.linkAddresses != localAddresses || properties.routes.none { it.matches(endpoint.address) }))
                    runOnUiThread { owner?.stopForLinkLoss() }
            }
        }.also { callback ->
            val wifi = cm.getNetworkCapabilities(selected)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
            try {
                cm.registerNetworkCallback(android.net.NetworkRequest.Builder().addTransportType(
                    if (wifi) android.net.NetworkCapabilities.TRANSPORT_WIFI else android.net.NetworkCapabilities.TRANSPORT_ETHERNET
                ).build(), callback)
            } catch (_: Exception) { owner?.stopForLinkLoss() }
        }
    }

    private fun stopLanMonitor() {
        lanMonitor?.let { callback ->
            try { getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(callback) } catch (_: Exception) {}
        }
        lanMonitor = null
    }

    private fun refreshUsbNetworks() {
        if (isStreamActive()) return
        try {
            usbCandidates = com.camsure.profiler.phase4.UsbNetworkLink.candidates(this)
            usbAddresses.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
                listOf("Select USB local address") + usbCandidates.map { it.toString() })
            val restored = com.camsure.profiler.session.CameraRunPolicy.restoredIndex(
                usbCandidates.map { it.toString() + ":" + it.interfaceIndex }, prefs.getString("usbLocal", null))
            usbAddresses.setSelection(restored?.plus(1) ?: 0)
            usbStatus.text = if (usbCandidates.isEmpty()) "Connect the PC and enable USB tethering."
                else "Confirm the phone address. Reselect if it changes."
            if (::usbPc.isInitialized && !usbManual.isChecked) {
                usbDiscovery?.close()
                usbReceivers = emptyList()
                usbPc.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("Searching for OBS PC…"))
                usbStatus.text = "Searching for PC…"
                usbDiscovery = com.camsure.profiler.phase4.UsbReceiverDiscovery(usbCandidates) { receivers, message ->
                    if (!activityDestroyed && foreground && usbMode.isChecked && !isStreamActive()) {
                        usbReceivers = receivers
                        usbPc.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
                            listOf("Select OBS PC / camera") + receivers.map { it.name })
                        if (receivers.size == 1) usbPc.setSelection(1)
                        usbStatus.text = message
                        renderPhase3()
                    }
                }.also { it.start() }
            }
        } catch (error: Exception) { usbStatus.text = "Network inventory failed: ${error.javaClass.simpleName}" }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        applySettingsTheme()
        window.decorView.requestApplyInsets()
        preview.post { transformPreview() }
    }

    private fun number(value: Double?): String = value?.let { String.format("%.2f", it) } ?: "—"

    private data class ReceiverChoice(val receiver: DiscoveredReceiver?) {
        override fun toString(): String = receiver?.displayName ?: "Select PC"
    }

    private fun runtimeReportFileName(): String {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val prefix = if (phase3Snapshot.transport?.transportMode == "USB_NETWORK") "camsure-usb-network-" else if (phase3Snapshot.transport != null) "camsure-phase4-lan-" else "camsure-phase3-runtime-"
        return prefix + stamp + ".json"
    }

    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        startActivity(intent)
    }

    private fun openDocumentPicker() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, reportFileName())
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, CREATE_REPORT_REQUEST)
    }

    @Deprecated("Uses the platform document picker result callback without an AndroidX dependency.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == CREATE_RUNTIME_REPORT_REQUEST) {
            exportRuntimeReport(uri)
            return
        }
        if (requestCode == CREATE_REPORT_REQUEST) {
            val report = ProfilerSession.current().report
            if (report == null) {
                statusText.text = getString(R.string.export_no_report)
                return
            }
            ProfilerSession.export(applicationContext, uri, report)
        }
    }

    private fun render(snapshot: ProfilerSnapshot) {
        if (activityDestroyed || !::statusText.isInitialized) return
        scanButton.isEnabled = !snapshot.scanning
        scanButton.text = if (snapshot.scanning) "Scanning…" else if (snapshot.report == null) "Scan capabilities" else "Rescan capabilities"
        exportButton.isEnabled = snapshot.report != null && !snapshot.scanning && !snapshot.exporting
        exportButton.text = if (snapshot.exporting) "Exporting…" else "Export JSON"
        settingsButton.visibility = if (permanentlyDenied) View.VISIBLE else View.GONE

        val statusParts = listOfNotNull(
            permissionMessage,
            snapshot.error,
            snapshot.progress.takeIf { it.isNotBlank() },
            snapshot.exportMessage
        )
        statusText.text = statusParts.joinToString("\n")
        snapshot.report?.let { reportText.text = renderReport(it) }
        renderPhase3()
    }

    private fun renderReport(report: CapabilityReport): String = buildString {
        appendLine("DEVICE")
        appendLine("  ${report.device.manufacturer} ${report.device.model}")
        appendLine("  Android ${report.device.androidVersion} (API ${report.device.apiLevel})")
        appendLine("  App ${report.device.appVersionName}  •  ${report.collectionTime}")
        appendLine()

        val cameras = report.cameras.value.orEmpty()
        appendLine("CAMERAS — ${cameras.size} (${statusLabel(report.cameras.status)})")
        cameras.forEachIndexed { index, camera ->
            appendCamera(index + 1, camera)
        }
        if (cameras.isEmpty()) {
            appendLine("  ${describe(report.cameras) { it.toString() }}")
        }
        appendLine()

        val encoders = report.videoEncoders.value.orEmpty()
        appendLine("H.264 / HEVC ENCODERS — ${encoders.size} (${statusLabel(report.videoEncoders.status)})")
        encoders.forEachIndexed { index, encoder ->
            appendEncoder(index + 1, encoder)
        }
        if (encoders.isEmpty()) appendLine("  ${describe(report.videoEncoders) { it.toString() }}")

        if (report.issues.isNotEmpty()) {
            appendLine()
            appendLine("COLLECTION ISSUES")
            report.issues.take(MAX_UI_ISSUES).forEach { issue ->
                append("  ${statusLabel(issue.status)} · ${issue.scope}")
                issue.subject?.let { append(" · $it") }
                appendLine(": ${issue.message}")
            }
            if (report.issues.size > MAX_UI_ISSUES) appendLine("  … ${report.issues.size - MAX_UI_ISSUES} more in JSON.")
        }

        appendLine()
        appendLine("Metadata is not a capture test. Camera and encoder lists do not prove a compatible end-to-end mode.")
    }

    private fun StringBuilder.appendCamera(index: Int, camera: CameraProfile) {
        appendLine("  [$index] Camera ${camera.cameraId} · ${describe(camera.lensFacing) { it }} · ${describe(camera.hardwareSupportLevel) { it }}")
        appendLine("      Logical: ${describe(camera.logicalCamera) { it.toString() }} · physical IDs: ${describe(camera.physicalCameras.ids) { it.joinToString() }}")
        camera.physicalCameras.cameras.forEach { physical ->
            appendLine("      Physical ${physical.cameraId}: facing ${describe(physical.lensFacing) { it }}, focal ${describe(physical.focalLengthsMm) { it.joinToString() + " mm" }}")
        }
        appendLine("      Focal lengths: ${describe(camera.focalLengthsMm) { it.joinToString { value -> "$value mm" } }}")
        appendLine("      Apertures: ${describe(camera.aperturesFNumber) { it.joinToString { value -> "f/$value" } }}")
        appendLine("      Sensor: ${describe(camera.sensorSizeMm) { "${it.width} × ${it.height} mm" }} · orientation ${describe(camera.sensorOrientationDegrees) { "$it°" }}")
        appendLine("      Capabilities: ${describe(camera.advertisedCapabilities) { it.joinToString() }}")
        appendLine("      AE FPS ranges: ${describe(camera.aeTargetFpsRanges) { formatRanges(it) }}")
        appendLine("      AF: ${describe(camera.controls.autofocusModes) { it.joinToString() }} · min focus ${describe(camera.controls.minimumFocusDistanceDiopters) { "$it D" }}")
        appendLine("      Exposure steps: ${describe(camera.controls.exposureCompensationSteps) { formatRange(it) }}; step ${describe(camera.controls.exposureCompensationStepEv) { "${it.decimal} EV" }}")
        appendLine("      AE lock ${describe(camera.controls.aeLockAvailable) { it.toString() }}; modes ${describe(camera.controls.aeModes) { it.joinToString() }}")
        appendLine("      AWB lock ${describe(camera.controls.awbLockAvailable) { it.toString() }}; modes ${describe(camera.controls.awbModes) { it.joinToString() }}")
        appendLine("      Manual sensor ${describe(camera.controls.manualSensorCapability) { it.toString() }}; ISO ${describe(camera.controls.isoSensitivityRange) { formatRange(it) }}; exposure ${describe(camera.controls.exposureTimeRangeNs) { formatRange(it) + " ns" }}")
        appendLine("      Zoom: ${describe(camera.controls.zoom.effectiveRange) { formatRange(it) }} via ${camera.controls.zoom.effectiveRangeSource ?: statusLabel(camera.controls.zoom.effectiveRange.status)}")
        appendLine("      Flash ${describe(camera.controls.flashUnitAvailable) { it.toString() }}; torch ${describe(camera.controls.torchAvailable) { it.toString() }}")
        appendLine("      OIS ${describe(camera.controls.opticalStabilizationModes) { it.joinToString() }}; video stabilization ${describe(camera.controls.videoStabilizationModes) { it.joinToString() }}")
        appendLine("      Dynamic range: ${describe(camera.dynamicRangeProfiles) { it.joinToString { profile -> profile.second } }}")

        val formats = camera.streamFormats.value.orEmpty()
        if (formats.isEmpty()) {
            appendLine("      Stream formats: ${describe(camera.streamFormats) { it.toString() }}")
        } else {
            appendLine("      Stream formats (${formats.size}):")
            formats.forEach { format ->
                val allSizes = format.sizes.value.orEmpty()
                val sizes = allSizes.take(MAX_UI_STREAM_SIZES)
                append("        ${format.formatName} code ${format.formatCode}${if (format.relevantToVideoCapture) " · video-relevant" else ""}: ")
                if (sizes.isEmpty()) append(statusLabel(format.sizes.status))
                else append(sizes.joinToString { streamSize ->
                    val size = "${streamSize.size.width}×${streamSize.size.height}"
                    val duration = streamSize.minimumFrameDurationNs.value?.let { ", min ${it} ns" }.orEmpty()
                    val stall = streamSize.stallDurationNs.value?.let { ", stall ${it} ns" }.orEmpty()
                    "$size$duration$stall"
                })
                if (allSizes.size > sizes.size) append(" … +${allSizes.size - sizes.size} sizes in JSON")
                appendLine()
            }
        }
        val highSpeed = camera.constrainedHighSpeedModes.value.orEmpty()
        appendLine("      Constrained high speed: ${if (highSpeed.isEmpty()) describe(camera.constrainedHighSpeedModes) { it.toString() } else highSpeed.joinToString { formatHighSpeed(it) }}")
        if (camera.issues.isNotEmpty()) appendLine("      Collection issues: ${camera.issues.size} (details in JSON)")
    }

    private fun StringBuilder.appendEncoder(index: Int, encoder: EncoderProfile) {
        appendLine("  [$index] ${encoder.codecName} · ${encoder.mimeType}")
        appendLine("      Hardware ${describe(encoder.hardwareAccelerated) { it.toString() }}; software ${describe(encoder.softwareOnly) { it.toString() }}; vendor ${describe(encoder.vendorCodec) { it.toString() }}; alias ${describe(encoder.alias) { it.toString() }}")
        appendLine("      Profiles/levels: ${describe(encoder.profileLevels) { values -> values.joinToString { "${it.profileName}/${it.levelName}" } }}")
        val constraints = encoder.videoConstraints.value
        if (constraints == null) {
            appendLine("      Video constraints: ${statusLabel(encoder.videoConstraints.status)}")
            return
        }
        appendLine("      Width ${describe(constraints.widthRange) { formatRange(it) }} px; height ${describe(constraints.heightRange) { formatRange(it) }} px")
        appendLine("      Alignment ${describe(constraints.widthAlignmentPixels) { "$it" }}×${describe(constraints.heightAlignmentPixels) { "$it" }} px; bitrate ${describe(constraints.bitrateRangeBps) { formatRange(it) + " bps" }}")
        appendLine("      Frame-rate range ${describe(constraints.frameRateRangeFps) { formatRange(it) + " fps" }}; bitrate modes ${describe(constraints.bitrateModes) { values -> values.joinToString { "${it.name}=${describe(it.supported) { flag -> flag.toString() }}" } }}")
        appendLine("      Exact point checks: ${describe(constraints.representativeModeChecks) { values -> values.joinToString { check -> "${check.size.width}×${check.size.height}@${check.frameRate}=${describe(check.supported) { it.toString() }}" } }}")
        if (encoder.issues.isNotEmpty()) appendLine("      Collection issues: ${encoder.issues.size} (details in JSON)")
    }

    private fun <T> describe(field: CapabilityValue<T>, format: (T) -> String): String {
        val value = field.value?.let(format)
        val status = statusLabel(field.status)
        return when {
            value.isNullOrBlank() -> field.note?.let { "$status — $it" } ?: status
            field.status == FieldStatus.ADVERTISED -> value
            else -> "$value ($status)"
        }
    }

    private fun statusLabel(status: FieldStatus): String = status.wireValue.replace('_', ' ')

    private fun formatRanges(values: List<NumericRange<Int>>): String = values.joinToString { formatRange(it) }

    private fun <T : Number> formatRange(value: NumericRange<T>): String = "${value.lower}–${value.upper}"

    private fun formatHighSpeed(mode: HighSpeedModeProfile): String =
        "${mode.size.width}×${mode.size.height} ${describe(mode.fpsRanges) { formatRanges(it) }} fps"

    private fun reportFileName(): String {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        return "camsure-capabilities-$stamp.json"
    }

    private fun actionButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setOnClickListener { action() }
    }

    private fun overlayButton(label: String, action: () -> Unit) = actionButton(label, action).apply {
        background = null
        stateListAnimator = null
        elevation = 0f
        minWidth = dp(48)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setTextColor(android.content.res.ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(0x80FFFFFF.toInt(), android.graphics.Color.WHITE)
        ))
        setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), android.graphics.Color.BLACK)
    }

    private fun matchWrap(topMargin: Int = 0) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply {
        if (topMargin > 0) setMargins(0, topMargin, 0, 0)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        private const val REQUEST_CAMERA_PERMISSION = 4101
        private const val CREATE_REPORT_REQUEST = 4102
        private const val CREATE_RUNTIME_REPORT_REQUEST = 4103
        private const val PREFERENCES_NAME = "camsure_profiler_preferences"
        private const val KEY_ASKED_CAMERA_PERMISSION = "asked_camera_permission"
        private const val MAX_UI_ISSUES = 16
        private const val MAX_UI_STREAM_SIZES = 12
    }

    private enum class CameraAction {
        SCAN,
        PREPARE_PHASE3
    }
}
