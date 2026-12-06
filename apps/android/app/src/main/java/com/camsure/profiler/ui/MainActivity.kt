package com.camsure.profiler

import com.camsure.profiler.ui.selectExposureTool
import com.camsure.profiler.ui.AudioMeterPillView
import com.camsure.profiler.ui.BroadcastShutterButton
import com.camsure.profiler.ui.CameraRulerSlider
import com.camsure.profiler.ui.HudColors
import com.camsure.profiler.ui.hudIconBackground
import com.camsure.profiler.ui.hudParamPillBackground
import com.camsure.profiler.ui.hudPill
import com.camsure.profiler.ui.hudToolChipBackground
import com.camsure.profiler.ui.statusDotDrawable
import com.camsure.profiler.ui.FramingGridMode
import com.camsure.profiler.ui.FramingOverlayView
import com.camsure.profiler.ui.TallyOverlayView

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
import com.camsure.profiler.control.AntiBandingMode
import com.camsure.profiler.control.StabilizationChoice
import com.camsure.profiler.control.WhiteBalance
import com.camsure.profiler.control.WhiteBalanceMode
import com.camsure.profiler.control.shutterDetents
import com.camsure.profiler.phase3.BitratePreset
import com.camsure.profiler.phase3.CameraToEncoderExperiment
import com.camsure.profiler.phase3.DirectModePlan
import com.camsure.profiler.phase3.ExperimentSnapshot
import com.camsure.profiler.phase3.RuntimeExperimentReportJson
import com.camsure.profiler.phase3.VideoCodecId
import com.camsure.profiler.phase3.VideoCodecPreference
import com.camsure.profiler.phase3.VideoDynamicRange
import com.camsure.profiler.phase3.resolveEffectiveCodecAndRange
import com.camsure.profiler.phase4.DiscoveredReceiver
import com.camsure.profiler.phase4.FixedReceiverEndpoint
import com.camsure.profiler.phase4.NsdReceiverDiscovery
import com.camsure.profiler.phase4.rankLanTransport
import com.camsure.profiler.session.ProfilerSession
import com.camsure.profiler.session.ProfilerSnapshot
import java.io.OutputStreamWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class MainActivity : Activity() {
    private lateinit var screenSaver: com.camsure.profiler.ui.ScreenSaver
    private lateinit var screenSavingMode: Spinner
    private lateinit var screenSavingDelay: Spinner
    private lateinit var screenSavingNow: Button
    private lateinit var dimButton: android.widget.ImageButton
    private val screenSavingDelays = listOf(0L, 30_000L, 60_000L, 120_000L)

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (::screenSaver.isInitialized) screenSaver.interaction()
        return super.dispatchTouchEvent(event)
    }

    private fun refreshScreenSaving() {
        if (!::screenSaver.isInitialized) return
        screenSaver.setEligible(foreground && !settingsOpen && phase3Snapshot.state == "running")
        screenSavingNow.isEnabled = phase3Snapshot.state == "running" && screenSavingMode.selectedItemPosition > 0
        dimButton.isEnabled = phase3Snapshot.state == "running"
        dimButton.alpha = if (dimButton.isEnabled) 1f else 0.45f
    }

    private fun configureScreenSaving() {
        if (!::screenSaver.isInitialized) return
        screenSaver.configure(screenSavingMode.selectedItemPosition,
            screenSavingDelays.getOrElse(screenSavingDelay.selectedItemPosition) { 0L })
        refreshScreenSaving()
    }
    private lateinit var scanButton: Button
    private lateinit var exportButton: Button
    private lateinit var settingsButton: Button
    private lateinit var statusText: TextView
    private lateinit var reportText: TextView
    private lateinit var content: LinearLayout
    private lateinit var phase3Routes: Spinner
    private lateinit var videoCodecSpinner: Spinner
    private lateinit var hdrSwitch: android.widget.Switch
    private lateinit var exact1080Trial: android.widget.CompoundButton
    private var routeSupportsHlg10 = false
    private var phoneSupportsHevc = false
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
    private lateinit var wirelessManual: android.widget.CompoundButton
    private lateinit var wirelessPort: EditText
    private lateinit var usbAdvanced: LinearLayout
    private lateinit var manualAddress: LinearLayout
    private var discoveredReceivers: List<DiscoveredReceiver> = emptyList()
    private var selectedDiscoveredReceiver: DiscoveredReceiver? = null
    private data class WirelessRecovery(val identity: String, val deadline: Long)
    private var wirelessRecovery: WirelessRecovery? = null
    private var wirelessRecoveryAllowed = false
    private var wirelessRecoveryTimedOut = false
    private val recoveryHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val retryWireless = Runnable { retryWirelessConnection() }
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
    private lateinit var cameraToolsButton: android.widget.ImageButton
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
    private lateinit var wbLabel: TextView
    private lateinit var wbPresetRow: LinearLayout
    private lateinit var wbPresetScroll: android.widget.HorizontalScrollView
    private lateinit var wbKelvinSlider: CameraRulerSlider
    private var renderedWbModes: List<WhiteBalanceMode> = emptyList()
    private lateinit var shutterDetentRow: LinearLayout
    private lateinit var shutterDetentScroll: android.widget.HorizontalScrollView
    private var renderedShutterDetents: List<Long> = emptyList()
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
                }, LinearLayout.LayoutParams(-2, dp(64)).apply { marginStart = dp(3); marginEnd = dp(3) })
            }
        }
        val live = isStreamActive()
        val d = resources.displayMetrics.density
        for (index in 0 until lensChoices.childCount) {
            val button = lensChoices.getChildAt(index) as Button
            val route = button.tag as CameraRoute
            val selected = route == selectedCameraRoute
            button.isEnabled = !previewStopping && pendingLiveLens == null && !isWirelessReconnecting() &&
                (!live || (normalRun && phase3Snapshot.state == "running"))
            button.isSelected = selected
            button.background = hudParamPillBackground(d, selected)
            button.compoundDrawables[3]?.mutate()?.apply {
                setTint(if (selected) HudColors.AMBER else android.graphics.Color.WHITE)
                alpha = if (selected) 255 else 150
            }
            button.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            button.setTextColor(if (selected) HudColors.AMBER else 0xCCF3F6FA.toInt())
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
        if (wirelessRecovery != null) return
        // Reject unsupported modes before interrupting the working stream.
        val supported = try {
            discoverPlansForRoute(route).any {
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
    private fun defaultRouteControls(): com.camsure.profiler.control.CameraControlValues =
        com.camsure.profiler.control.CameraControlValues(
            antiBanding = AntiBandingMode.fromId(prefs.getString("anti_banding_mode", AntiBandingMode.AUTO.id)),
            opticalStabilization = StabilizationChoice.fromId(prefs.getString("ois_choice", StabilizationChoice.DEFAULT.id)),
            videoStabilization = StabilizationChoice.fromId(prefs.getString("eis_choice", StabilizationChoice.DEFAULT.id))
        )

    private fun zoomForRoute(): Float {
        val key = selectedCameraRoute?.let { "${it.cameraId}/${it.physicalCameraId}" }
        if (key != zoomRoute) { zoomRoute = key; selectedZoom = 1f; selectedControls = defaultRouteControls() }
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
        autoFocusButton.contentDescription = "Auto focus"
        autoFocusButton.tooltipText = "Auto focus"
        focusLockButton.contentDescription = if (value.focusLocked) "Unlock focus" else "Lock focus"
        focusLockButton.tooltipText = focusLockButton.contentDescription
        exposureLockButton.contentDescription = if (value.aeLock) "Unlock exposure" else "Lock exposure"
        exposureLockButton.tooltipText = exposureLockButton.contentDescription
        whiteBalanceLockButton.contentDescription = if (value.awbLock) "Unlock white balance" else "Lock white balance"
        whiteBalanceLockButton.tooltipText = whiteBalanceLockButton.contentDescription
        torchButton.contentDescription = if (value.torch) "Turn torch off" else "Turn torch on"
        torchButton.tooltipText = torchButton.contentDescription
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
        val manualCap = controls?.manualExposure
        val detents = if (manual && manualCap != null) shutterDetents(manualCap.timeMinNs, manualCap.timeMaxNs) else emptyList()
        show(shutterText, manual && manualCap != null)
        show(shutterDetentScroll, manual && manualCap != null && detents.isNotEmpty())
        show(shutterSlider, manual && manualCap != null)
        manualCap?.let { cap ->
            isoLabel.text = "ISO ${value.iso ?: cap.isoMin}"
            isoLabel.contentDescription = "Requested ${isoLabel.text}; range ${cap.isoMin} to ${cap.isoMax}"
            val ns = value.exposureTimeNs ?: cap.timeMinNs
            shutterText.text = "Shutter ${com.camsure.profiler.control.shutterLabel(ns)}"
            shutterText.contentDescription = "Requested ${shutterText.text}; range ${com.camsure.profiler.control.shutterLabel(cap.timeMinNs)} to ${com.camsure.profiler.control.shutterLabel(cap.timeMaxNs)}"
            if (!isoSlider.isPressed) isoSlider.progress = com.camsure.profiler.control.exposureSliderPosition((value.iso ?: cap.isoMin).toLong(), cap.isoMin.toLong(), cap.isoMax.toLong())
            if (!shutterSlider.isPressed) shutterSlider.progress = com.camsure.profiler.control.exposureSliderPosition(ns, cap.timeMinNs, cap.timeMaxNs)
            isoSlider.labelForProgress = { com.camsure.profiler.control.exposureSliderValue(it, cap.isoMin.toLong(), cap.isoMax.toLong()).toString() }
            shutterSlider.labelForProgress = { com.camsure.profiler.control.shutterLabel(com.camsure.profiler.control.exposureSliderValue(it, cap.timeMinNs, cap.timeMaxNs)) }
            if (renderedShutterDetents != detents) {
                renderedShutterDetents = detents
                shutterDetentRow.removeAllViews()
                detents.forEach { stopNs ->
                    val stopLabel = com.camsure.profiler.control.shutterLabel(stopNs).removeSuffix(" s")
                    val chip = overlayButton(stopLabel) {
                        changeCameraControls { it.copy(exposureMode = com.camsure.profiler.control.ExposureMode.MANUAL, exposureTimeNs = stopNs) }
                    }.apply {
                        textSize = 12f
                        isAllCaps = false
                        setPadding(dp(8), dp(2), dp(8), dp(2))
                        tag = stopNs
                    }
                    shutterDetentRow.addView(chip, LinearLayout.LayoutParams(-2, dp(36)).apply { marginStart = dp(2); marginEnd = dp(2) })
                }
            }
            for (i in 0 until shutterDetentRow.childCount) {
                val chip = shutterDetentRow.getChildAt(i) as Button
                val stopNs = chip.tag as Long
                val selectedStop = kotlin.math.abs(ns - stopNs) <= kotlin.math.max(50_000L, stopNs / 50)
                chip.isEnabled = active
                chip.isSelected = selectedStop
                chip.background = hudToolChipBackground(resources.displayMetrics.density, selectedStop)
                chip.setTextColor(if (selectedStop) HudColors.AMBER else if (active) android.graphics.Color.WHITE else 0x80FFFFFF.toInt())
            }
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
        val wbCap = controls?.wb
        val wbOptions = if (wbCap != null) wbCap.presets + (if (wbCap.manualKelvin) listOf(WhiteBalanceMode.MANUAL) else emptyList()) else emptyList()
        val showWbChoices = wbCap != null && (wbCap.presets.size > 1 || wbCap.manualKelvin)
        show(wbLabel, wbCap?.hasAny == true)
        show(wbPresetScroll, showWbChoices)
        if (renderedWbModes != wbOptions) {
            renderedWbModes = wbOptions
            wbPresetRow.removeAllViews()
            wbOptions.forEach { mode ->
                val chip = overlayButton(mode.label) {
                    changeCameraControls { it.copy(wbMode = mode) }
                }.apply {
                    textSize = 12f
                    isAllCaps = false
                    setPadding(dp(8), dp(2), dp(8), dp(2))
                    tag = mode
                }
                wbPresetRow.addView(chip, LinearLayout.LayoutParams(-2, dp(40)).apply { marginStart = dp(2); marginEnd = dp(2) })
            }
        }
        for (i in 0 until wbPresetRow.childCount) {
            val chip = wbPresetRow.getChildAt(i) as Button
            val mode = chip.tag as WhiteBalanceMode
            val selectedMode = value.wbMode == mode
            chip.isEnabled = active
            chip.isSelected = selectedMode
            chip.background = hudToolChipBackground(resources.displayMetrics.density, selectedMode)
            chip.setTextColor(if (selectedMode) HudColors.AMBER else if (active) android.graphics.Color.WHITE else 0x80FFFFFF.toInt())
        }
        val showKelvin = value.wbMode == WhiteBalanceMode.MANUAL && wbCap?.manualKelvin == true
        show(wbKelvinSlider, showKelvin)
        if (showKelvin) {
            if (!wbKelvinSlider.isPressed) {
                wbKelvinSlider.progress = (WhiteBalance.snapKelvin(value.wbKelvin) - WhiteBalance.MIN_KELVIN) / WhiteBalance.STEP_KELVIN
            }
            wbKelvinSlider.labelForProgress = { progress -> "${WhiteBalance.MIN_KELVIN + progress * WhiteBalance.STEP_KELVIN}K" }
        }
        wbLabel.text = when {
            value.wbMode == WhiteBalanceMode.MANUAL -> "WB ${value.wbKelvin}K"
            value.awbLock -> "WB Locked"
            else -> "WB ${value.wbMode.label}"
        }
        show(whiteBalanceLockButton, controls?.awbLock == true && value.wbMode == WhiteBalanceMode.AUTO)
        show(torchButton, controls?.torch == true)
        val d = resources.displayMetrics.density
        fun styleIconChip(button: Button, iconRes: Int, label: String, on: Boolean) {
            val tint = if (on) HudColors.AMBER else android.graphics.Color.WHITE
            val drawable = getDrawable(iconRes)?.mutate()?.apply { setTint(tint) }
            button.background = hudToolChipBackground(d, on)
            button.setTextColor(tint)
            button.text = label
            button.compoundDrawablePadding = if (label.isEmpty()) 0 else dp(4)
            button.setCompoundDrawablesRelativeWithIntrinsicBounds(drawable, null, null, null)
        }
        styleIconChip(autoFocusButton, R.drawable.ic_hud_af, "AF", !value.focusLocked && value.focusDistance == null)
        styleIconChip(focusLockButton, if (value.focusLocked) R.drawable.ic_hud_lock else R.drawable.ic_hud_lock_open, "", value.focusLocked)
        styleIconChip(exposureLockButton, if (value.aeLock) R.drawable.ic_hud_lock else R.drawable.ic_hud_lock_open, "AE", value.aeLock)
        styleIconChip(whiteBalanceLockButton, if (value.awbLock) R.drawable.ic_hud_lock else R.drawable.ic_hud_lock_open, "AWB", value.awbLock)
        styleIconChip(torchButton, R.drawable.ic_hud_torch, if (value.torch) "ON" else "OFF", value.torch)
        controlStatus.text = controls?.error ?: ""
        renderStageSettingsControls()
        renderToolReadouts()
    }
    private fun renderToolReadouts() {
        if (!::toolEditorScroll.isInitialized || !::cameraToolsButton.isInitialized) return
        val owner = cameraOwner()
        val controls = owner?.controls
        val value = controls?.requested ?: selectedControls
        val running = owner?.current()?.state == "running" && !previewStopping
        val route = selectedCameraRoute
        val lens = route?.focalLengthLabel ?: route?.let {
            if (it.physicalCameraId != null) "P${it.physicalCameraId}" else it.cameraId
        } ?: "—"
        val d = resources.displayMetrics.density
        val lensSelected = activeTool == "lens"
        lensButton.visibility = if (cameraRoutes.isNotEmpty()) View.VISIBLE else View.GONE
        lensButton.isEnabled = cameraRoutes.size > 1 && !previewStopping && !isWirelessReconnecting()
        lensButton.text = android.text.SpannableString("LENS\n$lens").apply {
            setSpan(android.text.style.AbsoluteSizeSpan(9, true), 0, 4, 0)
            setSpan(android.text.style.ForegroundColorSpan(if (lensSelected) HudColors.AMBER else HudColors.MUTED_LABEL), 0, 4, 0)
            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 5, length, 0)
        }
        lensButton.contentDescription = "Lens ${route?.focalLengthLabel ?: "Focal length unavailable"}, ${route?.label ?: "unavailable"}. " +
            if (isStreamActive()) "Tap to switch lenses; video briefly pauses." else "Tap to switch camera routes."
        lensButton.isSelected = lensSelected
        lensButton.background = hudParamPillBackground(d, lensSelected)
        lensButton.setTextColor(if (lensSelected) HudColors.AMBER else android.graphics.Color.WHITE)
        renderLensChoices()
        val supports = mapOf(
            "lens" to cameraRoutes.isNotEmpty(),
            "zoom" to (owner?.zoomRange?.let { it.upper > it.lower } == true),
            "focus" to (controls?.autofocus == true || controls?.maximumFocus != null),
            "ev" to (controls?.exposureRange != null || controls?.aeLock == true),
            "iso" to (controls?.manualExposure != null),
            "shutter" to (controls?.manualExposure != null),
            "wb" to (controls?.wb?.hasAny == true), "torch" to (controls?.torch == true)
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
            "wb" to when {
                value.wbMode == WhiteBalanceMode.MANUAL -> "${value.wbKelvin}K"
                value.awbLock -> "LOCK"
                else -> value.wbMode.shortLabel
            },
            "torch" to if (value.torch) "ON" else "OFF"
        )
        if (supports[activeTool] != true) activeTool = null
        toolTabs.forEach { (key, button) ->
            button.visibility = if (supports[key] == true) View.VISIBLE else View.GONE
            button.isEnabled = running
            val title = when (key) { "wb" -> "WB"; else -> key.uppercase(java.util.Locale.US) }
            val selected = key == activeTool
            val text = "$title\n${values[key]}"
            button.text = android.text.SpannableString(text).apply {
                setSpan(android.text.style.AbsoluteSizeSpan(9, true), 0, title.length, 0)
                setSpan(android.text.style.ForegroundColorSpan(if (selected) HudColors.AMBER else HudColors.MUTED_LABEL), 0, title.length, 0)
                setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), title.length + 1, length, 0)
            }
            button.contentDescription = "$title, ${values[key]} requested. Tap to adjust."
            button.setTextColor(if (selected) HudColors.AMBER else if (running) android.graphics.Color.WHITE else 0x80FFFFFF.toInt())
            button.isSelected = selected
            button.background = hudParamPillBackground(d, selected)
        }
        toolEditors.forEach { (key, view) -> view.visibility = if (key == activeTool) View.VISIBLE else View.GONE }
        val error = controls?.error ?: owner?.zoomError
        if (error != null) controlStatus.text = error
        else if (activeTool == "lens") controlStatus.text = if (pendingLiveLens != null) "Switching lens…"
            else if (isStreamActive()) "Lens changes briefly pause video and audio" else "Tap a lens to switch preview"
        controlStatus.visibility = if (error != null || activeTool == "lens") View.VISIBLE else View.GONE
        val toolsOpen = cameraTools.visibility == View.VISIBLE
        cameraToolsButton.background = hudIconBackground(d, active = toolsOpen)
        if (toolsOpen) cameraToolsButton.setColorFilter(HudColors.AMBER) else cameraToolsButton.clearColorFilter()
        toolEditorScroll.visibility = if (toolsOpen && (activeTool != null || error != null)) View.VISIBLE else View.GONE
        cameraTools.post { resizeTools?.invoke() }
    }
    private lateinit var homeStart: BroadcastShutterButton
    private lateinit var settingsPage: ScrollView
    private lateinit var modes: Spinner
    private lateinit var bitrateSpinner: Spinner
    private lateinit var adaptiveBitrateSwitch: android.widget.CompoundButton
    private lateinit var framingOverlay: FramingOverlayView
    private lateinit var audioMeterPill: AudioMeterPillView
    private lateinit var statusRow: LinearLayout
    private lateinit var tallyOverlay: TallyOverlayView
    private var tallyRun = 0L
    private lateinit var framingGridSpinner: Spinner
    private lateinit var antiBandingSpinner: Spinner
    private lateinit var oisSpinner: Spinner
    private lateinit var eisSpinner: Spinner
    private var availableAntiBandingModes: List<AntiBandingMode> = emptyList()
    private var updatingStageSpinners = false
    private fun updateAudioMeterVisibility() {
        if (!::audioMeterPill.isInitialized) return
        val landscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val target = when {
            audioMeterPill.isActive() -> View.VISIBLE
            landscape -> View.INVISIBLE
            else -> View.GONE
        }
        if (audioMeterPill.visibility != target) audioMeterPill.visibility = target
    }
    private val audioMeterHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val audioMeterPoll = object : Runnable {
        override fun run() {
            if (!activityDestroyed && ::audioMeterPill.isInitialized) {
                val meter = if (foreground && isStreamActive() && ::microphoneEnabled.isInitialized && microphoneEnabled.isChecked) phase3Experiment?.audioMeter() else null
                if (meter != null) {
                    audioMeterPill.updateAudioMeter(meter.first, meter.second)
                    updateAudioMeterVisibility()
                    audioMeterHandler.postDelayed(this, 100L)
                    return
                } else {
                    audioMeterPill.updateAudioMeter(null, false)
                    updateAudioMeterVisibility()
                }
            }
        }
    }

    private fun refreshAudioMeterLoop() {
        audioMeterHandler.removeCallbacks(audioMeterPoll)
        if (!activityDestroyed && foreground && isStreamActive() && ::microphoneEnabled.isInitialized && microphoneEnabled.isChecked) {
            audioMeterHandler.post(audioMeterPoll)
        } else if (::audioMeterPill.isInitialized) {
            audioMeterPill.updateAudioMeter(null, false)
            updateAudioMeterVisibility()
        }
    }
    private lateinit var diagnostics: LinearLayout
    private lateinit var connectionModes: Spinner
    private lateinit var wirelessSettings: LinearLayout
    private lateinit var usbSettings: LinearLayout
    private lateinit var settingsNotice: TextView
    private lateinit var settingsReconnectStop: Button
    private lateinit var pcAddressLabel: TextView
    private lateinit var resolutionHint: TextView
    private var settingsOpen = false
    private var settingsLoaded = false
    private var previewSize = android.util.Size(1280, 720)
    private var previewTransform: PreviewGeometry.Transform? = null
    private var previewSensorDegrees = 0
    private var previewFrontFacing = false
    private val fitPreviewKey = "fitStreamPreview"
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
    private lateinit var microphoneCodecSpinner: Spinner
    private lateinit var microphoneStereo: android.widget.CompoundButton
    private lateinit var microphoneNotice: TextView
    private var microphonePermissionDenied = false
    private var inputChoices = emptyList<com.camsure.profiler.audio.MicrophoneInput>()
    private val audioManager by lazy { getSystemService(android.media.AudioManager::class.java) }
    private val audioDevices = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(devices: Array<out android.media.AudioDeviceInfo>) { refreshMicrophones() }
        override fun onAudioDevicesRemoved(devices: Array<out android.media.AudioDeviceInfo>) { refreshMicrophones() }
    }

    private val snapshotListener: (ProfilerSnapshot) -> Unit = { snapshot -> render(snapshot) }

    private fun updateSystemBars(immersive: Boolean) {
        if (activityDestroyed) return
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                window.setDecorFitsSystemWindows(false)
                val controller = window.insetsController ?: return
                val bars = android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.navigationBars()
                if (immersive) {
                    controller.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(bars)
                } else {
                    controller.show(bars)
                }
            } else {
                @Suppress("DEPRECATION")
                val base = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                @Suppress("DEPRECATION")
                val flags = if (immersive) base or View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY else base
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = flags
            }
        } catch (_: Exception) {
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) updateSystemBars(!(settingsOpen || detailPage != null))
    }

    override fun onResume() {
        super.onResume()
        updateSystemBars(!(settingsOpen || detailPage != null))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 30) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            window.setDecorFitsSystemWindows(false)
        } else if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        buildUi()
        window.decorView.post { updateSystemBars(!(settingsOpen || detailPage != null)) }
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
        refreshAudioMeterLoop()
        if (phase4ReceiverIp.text.isBlank() && selectedDiscoveredReceiver == null && (usbMode.isChecked || wirelessManual.isChecked)) phase4ReceiverIp.setText(prefs.getString("address", ""))
        if (!usbMode.isChecked) startReceiverDiscovery()
    }

    override fun onStop() {
        foreground = false
        cancelWirelessRecovery()
        if (::screenSaver.isInitialized) screenSaver.setEligible(false)
        pendingLiveLens = null
        getSystemService(android.hardware.display.DisplayManager::class.java).unregisterDisplayListener(previewDisplayListener)
        saveSettings()
        stopLanMonitor()
        stopPreview()
        stopReceiverDiscovery()
        refreshAudioMeterLoop()
        if (::tallyOverlay.isInitialized) tallyOverlay.clear()
        renderHome()
        if (!phase3Snapshot.isTerminal) phase3Experiment?.stopForBackground()
        ProfilerSession.detach(snapshotListener)
        super.onStop()
    }

    override fun onDestroy() {
        cancelWirelessRecovery()
        audioMeterHandler.removeCallbacks(audioMeterPoll)
        if (::screenSaver.isInitialized) screenSaver.dispose()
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
        val d = resources.displayMetrics.density
        fun hudIconButton(drawableId: Int, label: String, action: () -> Unit) = android.widget.ImageButton(this).apply {
            setImageResource(drawableId)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(11), dp(11), dp(11), dp(11))
            background = hudIconBackground(d)
            elevation = dp(4).toFloat()
            contentDescription = label
            tooltipText = label
            setOnClickListener { action() }
        }
        val gear = hudIconButton(R.drawable.ic_hud_settings, "Settings") { showSettings(true) }
        dimButton = hudIconButton(R.drawable.ic_hud_dim, "Dim screen") { screenSaver.activate(1) }.apply {
            contentDescription = "Dim screen. Double tap or Back to restore."
            isEnabled = false
            alpha = 0.45f
        }
        zoomLabel = TextView(this).apply {
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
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
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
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
        shutterDetentRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        shutterDetentScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(shutterDetentRow)
        }
        shutterSlider = toolSlider("Manual shutter") { position ->
            cameraOwner()?.controls?.manualExposure?.let { cap -> changeCameraControls { it.copy(exposureTimeNs = com.camsure.profiler.control.exposureSliderValue(position, cap.timeMinNs, cap.timeMaxNs)) } }
        }
        exposureLabel = toolLabel()
        exposureSlider = toolSlider("Exposure compensation") { progress ->
            cameraOwner()?.controls?.exposureRange?.let { range -> changeCameraControls { it.copy(exposure = range.lower + progress) } }
        }
        exposureLockButton = overlayButton("Exposure lock") { changeCameraControls { it.copy(aeLock = !it.aeLock) } }
        wbLabel = toolLabel()
        wbPresetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        wbPresetScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(wbPresetRow)
        }
        wbKelvinSlider = toolSlider("White balance Kelvin") { progress ->
            val kelvin = WhiteBalance.MIN_KELVIN + progress * WhiteBalance.STEP_KELVIN
            changeCameraControls { it.copy(wbMode = WhiteBalanceMode.MANUAL, wbKelvin = kelvin) }
        }.apply {
            max = (WhiteBalance.MAX_KELVIN - WhiteBalance.MIN_KELVIN) / WhiteBalance.STEP_KELVIN
        }
        whiteBalanceLockButton = overlayButton("WB lock") { changeCameraControls { it.copy(awbLock = !it.awbLock) } }
        torchButton = overlayButton("Torch") { changeCameraControls { it.copy(torch = !it.torch) } }
        controlStatus = toolLabel().apply { textSize = 11f }
        listOf(autoFocusButton, focusLockButton, exposureLockButton, whiteBalanceLockButton, torchButton).forEach {
            it.textSize = 11.5f
            it.typeface = Typeface.DEFAULT_BOLD
            it.minWidth = 0
            it.minimumWidth = 0
            it.minHeight = 0
            it.minimumHeight = 0
            it.setShadowLayer(0f, 0f, 0f, 0)
            it.setPadding(dp(8), 0, dp(8), 0)
        }
        val toolsContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val readouts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun cardParams() = LinearLayout.LayoutParams(-2, dp(44)).apply {
            marginStart = dp(4); marginEnd = dp(4)
        }
        lensButton = overlayButton("LENS") { showLensChoices() }.apply {
            textSize = 12f
            isAllCaps = false
            setPadding(dp(11), dp(2), dp(11), dp(2))
            setShadowLayer(0f, 0f, 0f, 0)
            minWidth = dp(54); minimumWidth = dp(54)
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
                views.forEach {
                    val lp = LinearLayout.LayoutParams(-1, if (it is CameraRulerSlider) dp(64) else if (it is Button) dp(34) else -2)
                    if (it is Button) lp.topMargin = dp(4)
                    addView(it, lp)
                }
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
                setPadding(dp(11), dp(2), dp(11), dp(2))
                setShadowLayer(0f, 0f, 0f, 0)
                minWidth = dp(54)
                minimumWidth = dp(54)
                setSingleLine(false)
            }
            toolTabs[key] = tab
            readouts.addView(tab, cardParams())
        }
        val focusActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
            addView(autoFocusButton, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(4) })
            addView(focusLockButton, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginStart = dp(4) })
        }
        editor("zoom", zoomLabel, zoomSlider)
        editor("focus", focusLabel, focusSlider, focusActions)
        editor("ev", exposureLabel, exposureSlider, exposureLockButton)
        editor("iso", isoLabel, isoSlider)
        editor("shutter", shutterText, shutterDetentScroll, shutterSlider)
        editor("wb", wbLabel, wbPresetScroll, wbKelvinSlider, whiteBalanceLockButton)
        editor("torch", torchButton)

        val stripPill = android.widget.HorizontalScrollView(this).apply {
            addView(readouts)
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        cameraTools.addView(stripPill, LinearLayout.LayoutParams(-1, dp(46)))
        toolsContent.addView(controlStatus, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(4), dp(12), dp(8)) })
        toolEditorScroll = ScrollView(this).apply {
            addView(toolsContent)
            background = hudPill(d, HudColors.GLASS_ELEVATED, HudColors.BORDER, 16f)
            setPadding(dp(4), dp(6), dp(4), dp(6))
            elevation = dp(6).toFloat()
            isVerticalScrollBarEnabled = false
            visibility = View.GONE
        }

        cameraToolsButton = hudIconButton(R.drawable.ic_hud_tools, "Hide camera tools") {
            val show = cameraTools.visibility != View.VISIBLE
            activeTool = null
            cameraTools.visibility = if (show) View.VISIBLE else View.GONE
            cameraToolsButton.contentDescription = if (show) "Hide camera tools" else "Show camera tools"
            renderToolReadouts()
        }.apply {
            background = hudIconBackground(d, active = true)
            setColorFilter(HudColors.AMBER)
        }
        preview = android.view.TextureView(this).apply {
            surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(texture: android.graphics.SurfaceTexture, width: Int, height: Int) { ensurePreview() }
                override fun onSurfaceTextureSizeChanged(texture: android.graphics.SurfaceTexture, width: Int, height: Int) { transformPreview() }
                override fun onSurfaceTextureUpdated(texture: android.graphics.SurfaceTexture) {}
                override fun onSurfaceTextureDestroyed(texture: android.graphics.SurfaceTexture): Boolean {
                    previewTransform = null
                    cancelWirelessRecovery()
                    pendingLiveLens = null
                    stopPreview()
                    if (isStreamActive()) phase3Experiment?.stopForBackground()
                    return true
                }
            }
        }
        home.addView(preview, FrameLayout.LayoutParams(-1, -1))
        framingOverlay = FramingOverlayView(this).apply {
            updateGrid(FramingGridMode.fromId(prefs.getString("framing_grid_mode", FramingGridMode.OFF.id)))
        }
        home.addView(framingOverlay, FrameLayout.LayoutParams(-1, -1))
        bindPreviewGestures(home)
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        fun previewModeLabel() = if (prefs.getBoolean(fitPreviewKey, false)) "Full screen" else "Fit to stream"
        lateinit var framing: Button
        framing = overlayButton(previewModeLabel()) {
            val fit = !prefs.getBoolean(fitPreviewKey, false)
            prefs.edit().putBoolean(fitPreviewKey, fit).apply()
            framing.text = previewModeLabel()
            transformPreview()
        }.apply {
            isAllCaps = false
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x96000000.toInt())
                setStroke(dp(1), 0x55FFFFFF.toInt())
                cornerRadius = dp(16).toFloat()
            }
            setTextColor(android.graphics.Color.WHITE)
            setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), android.graphics.Color.BLACK)
        }
        homeStatus = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            compoundDrawablePadding = dp(7)
            background = hudPill(d)
            elevation = dp(3).toFloat()
            setTextColor(android.graphics.Color.WHITE)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val statusCenter = FrameLayout(this).apply {
            addView(homeStatus, FrameLayout.LayoutParams(-2, dp(32), Gravity.CENTER))
        }
        audioMeterPill = AudioMeterPillView(this).apply { visibility = View.INVISIBLE }
        statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(framing, LinearLayout.LayoutParams(-2, dp(32)))
            addView(statusCenter, LinearLayout.LayoutParams(0, dp(32), 1f).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            })
            addView(audioMeterPill, LinearLayout.LayoutParams(dp(104), dp(32)))
        }
        homeStart = BroadcastShutterButton(this).apply {
            elevation = dp(4).toFloat()
            setOnClickListener {
                if (isStreamActive()) stopPhase3Experiment()
                else if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    if (permanentlyDenied) openAppSettings() else requestCameraPermission(CameraAction.PREPARE_PHASE3)
                } else {
                    normalRun = true
                    runtimeReportExported = true
                    stopPreview { startPhase3Experiment() }
                }
            }
        }
        val bottomControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(toolEditorScroll, LinearLayout.LayoutParams(dp(280), -2))
        }
        footer.addView(bottomControls, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        footer.addView(statusRow, LinearLayout.LayoutParams(-1, -2))
        home.addView(cameraToolsButton, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END))
        home.addView(gear, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END))
        home.addView(dimButton, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END))
        home.addView(cameraTools, FrameLayout.LayoutParams(dp(220), -2, Gravity.TOP or Gravity.END))
        home.addView(footer, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        home.addView(homeStart, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM or Gravity.END))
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
            dimButton.visibility = if (editorOpen) View.INVISIBLE else View.VISIBLE
            val panelWidth = if (landscape) (targetWidth - dp(if (editorOpen) 140 else 154)).coerceAtLeast(1) else targetWidth
            val panelTop = toolsSafeTop + dp(if (landscape) 12 else 66)
            val panelEnd = toolsSafeRight + dp(if (landscape) { if (editorOpen) 152 else 166 } else 12)
            val panelParams = cameraTools.layoutParams as FrameLayout.LayoutParams
            if (panelParams.width != panelWidth || panelParams.topMargin != panelTop || panelParams.marginEnd != panelEnd) {
                panelParams.width = panelWidth
                panelParams.topMargin = panelTop
                panelParams.marginEnd = panelEnd
                cameraTools.layoutParams = panelParams
            }
            val playParams = homeStart.layoutParams as FrameLayout.LayoutParams
            val playGravity = Gravity.BOTTOM or Gravity.END
            val playEnd = toolsSafeRight + dp(12)
            val playBottom = toolsSafeBottom + dp(10)
            if (playParams.gravity != playGravity || playParams.marginStart != 0 ||
                playParams.marginEnd != playEnd || playParams.topMargin != 0 || playParams.bottomMargin != playBottom) {
                playParams.gravity = playGravity
                playParams.marginStart = 0
                playParams.marginEnd = playEnd
                playParams.topMargin = 0
                playParams.bottomMargin = playBottom
                homeStart.layoutParams = playParams
            }
            fun placeUtility(button: android.widget.ImageButton, offset: Int) {
                val params = button.layoutParams as FrameLayout.LayoutParams
                val top = toolsSafeTop + dp(12)
                val end = toolsSafeRight + dp(offset)
                val gravity = Gravity.TOP or Gravity.END
                if (params.gravity != gravity || params.marginStart != 0 || params.marginEnd != end ||
                    params.topMargin != top || params.bottomMargin != 0) {
                    params.gravity = gravity; params.marginStart = 0; params.marginEnd = end
                    params.topMargin = top; params.bottomMargin = 0
                    button.layoutParams = params
                }
            }
            placeUtility(gear, 62)
            placeUtility(cameraToolsButton, 12)
            placeUtility(dimButton, 112)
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
            if (::tallyOverlay.isInitialized) tallyOverlay.setRightInset(dp(66))
            updateAudioMeterVisibility()
            val footerParams = footer.layoutParams as FrameLayout.LayoutParams
            val footerLeft = toolsSafeLeft + dp(12)
            val footerRight = toolsSafeRight + dp(78)
            val footerBottom = toolsSafeBottom + dp(8)
            if (footerParams.leftMargin != footerLeft || footerParams.rightMargin != footerRight || footerParams.bottomMargin != footerBottom) {
                footerParams.leftMargin = footerLeft; footerParams.rightMargin = footerRight; footerParams.bottomMargin = footerBottom
                footer.layoutParams = footerParams
            }
            val vertical = sideEditor && activeTool != "lens"
            val sliders = listOf(zoomSlider, focusSlider, exposureSlider, isoSlider, shutterSlider)
            sliders.forEach { it.vertical = vertical }
            val expectedParent = if (sideEditor) home else bottomControls
            if (toolEditorScroll.parent !== expectedParent) {
                (toolEditorScroll.parent as? android.view.ViewGroup)?.removeView(toolEditorScroll)
                if (sideEditor) home.addView(toolEditorScroll, FrameLayout.LayoutParams(dp(132), -2, Gravity.TOP or Gravity.END))
                else bottomControls.addView(toolEditorScroll, LinearLayout.LayoutParams(dp(280), -2))
            }
            val available = (home.height - toolsSafeTop - toolsSafeBottom - dp(if (sideEditor) 86 else if (landscape) 88 else 144) - if (sideEditor) 0 else statusRow.height).coerceAtLeast(dp(120))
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
                val railTop = toolsSafeTop + dp(10)
                val railEnd = toolsSafeRight + dp(12)
                val railBottom = toolsSafeBottom + dp(76)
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
            if (::tallyOverlay.isInitialized) tallyOverlay.setPadding(left + dp(8), top, right + dp(8), bottom)
            footer.layoutParams = (footer.layoutParams as FrameLayout.LayoutParams).apply {
                leftMargin = left + dp(12); rightMargin = right + dp(78); bottomMargin = bottom + dp(8)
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
        val settingsHeaderBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(8))
            addView(android.widget.ImageButton(this@MainActivity).apply {
                setImageResource(R.drawable.ic_hud_back)
                setColorFilter(getColor(com.camsure.profiler.R.color.settings_text))
                background = null
                contentDescription = "Back"
                setOnClickListener { leaveSettingsOrFinish() }
            }, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(settingsLabel("Camera Settings", heading = true).apply {
                setPadding(dp(4), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        content.addView(settingsHeaderBar, 0, matchWrap())
        frame.addView(settingsPage)
        tallyOverlay = TallyOverlayView(this, { screenSaver.restore() }) { expected, reply ->
            phase3Experiment?.sendCrewReply(expected, reply) == true
        }
        screenSaver = com.camsure.profiler.ui.ScreenSaver(this, frame) { active ->
            if (::tallyOverlay.isInitialized) {
                tallyOverlay.setDimmed(active)
                if (active) tallyOverlay.bringToFront()
            }
        }
        frame.addView(tallyOverlay, FrameLayout.LayoutParams(-1, -1))
        configureScreenSaving()
        setContentView(frame)
        applySettingsTheme()
        phase4ReceiverIp.setText(prefs.getString("address", ""))
        usbPort.setText(prefs.getString("port", "5004"))
        exact1080Trial.isChecked = prefs.getBoolean("exact1080", false)
        usbMode.isChecked = prefs.getBoolean("usb", false)
        selectedControls = defaultRouteControls()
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
        bitrateSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (settingsLoaded && !isStreamActive()) {
                    refreshPhase3Plans(selectedCameraRoute)
                    renderPhase3()
                }
                saveSettings()
            }
        }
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
            microphonePermissionDenied = grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED
            if (microphonePermissionDenied) microphoneEnabled.isChecked = false
            renderMicrophoneStatus()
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

    private fun selectedVideoCodecPreference(): VideoCodecPreference =
        if (::videoCodecSpinner.isInitialized) VideoCodecPreference.entries.getOrElse(videoCodecSpinner.selectedItemPosition) { VideoCodecPreference.AUTO }
        else VideoCodecPreference.fromId(prefs.getString("video_codec", null))

    private fun discoverPlansForRoute(route: CameraRoute): List<DirectModePlan> {
        phoneSupportsHevc = CameraEncoderExperimentDiscovery.supportsCodec(VideoCodecId.HEVC)
        routeSupportsHlg10 = CameraEncoderExperimentDiscovery.supportsHlg10(this, route)
        val receiverSupportsHevc = selectedDiscoveredReceiver?.supportsHevc ?: true
        val hdrWanted = ::hdrSwitch.isInitialized && hdrSwitch.isChecked && routeSupportsHlg10 && phoneSupportsHevc && receiverSupportsHevc
        val pref = selectedVideoCodecPreference()
        val presetBps = selectedBitratePreset().bitrateBps
        val trial1080 = ::exact1080Trial.isInitialized && exact1080Trial.isChecked
        val include4k = !trial1080

        if (hdrWanted) {
            return CameraEncoderExperimentDiscovery.discoverDirectModes(
                this, route, include4k = include4k, trial1080 = trial1080,
                bitratePresetBps = presetBps, codec = VideoCodecId.HEVC, dynamicRange = VideoDynamicRange.HLG10
            )
        }
        val h264Plans = CameraEncoderExperimentDiscovery.discoverDirectModes(
            this, route, include4k = include4k, trial1080 = trial1080,
            bitratePresetBps = presetBps, codec = VideoCodecId.H264, dynamicRange = VideoDynamicRange.SDR
        )
        if (pref == VideoCodecPreference.H264 || !phoneSupportsHevc || !receiverSupportsHevc) {
            return h264Plans
        }
        val hevcPlans = CameraEncoderExperimentDiscovery.discoverDirectModes(
            this, route, include4k = include4k, trial1080 = trial1080,
            bitratePresetBps = presetBps, codec = VideoCodecId.HEVC, dynamicRange = VideoDynamicRange.SDR
        )
        if (pref == VideoCodecPreference.HEVC) {
            return if (hevcPlans.isNotEmpty()) hevcPlans else h264Plans
        }
        val allSizes = (h264Plans + hevcPlans).distinctBy { it.width to it.height }
            .sortedByDescending { it.width.toLong() * it.height }
        return allSizes.flatMap { sizePlan ->
            val (effectiveCodec, _) = resolveEffectiveCodecAndRange(
                preference = pref,
                width = sizePlan.width,
                height = sizePlan.height,
                hdrRequested = false,
                phoneSupportsHevc = phoneSupportsHevc,
                phoneSupportsHlg10 = routeSupportsHlg10,
                receiverSupportsHevc = receiverSupportsHevc
            )
            val preferred = (if (effectiveCodec == VideoCodecId.HEVC) hevcPlans else h264Plans)
                .filter { it.width == sizePlan.width && it.height == sizePlan.height }
            if (preferred.isNotEmpty()) preferred
            else (h264Plans + hevcPlans).filter { it.width == sizePlan.width && it.height == sizePlan.height }
        }
    }

    private fun refreshPhase3Plans(route: CameraRoute?) {
        if (isStreamActive()) return
        selectedCameraRoute = route
        if (route == null) {
            directModePlans = emptyList()
            routeSupportsHlg10 = false
            phase3PlanMessage = "Select a Camera2 route."
            return
        }
        try {
            val prevSelection = directModePlans.distinctBy { it.width to it.height }.getOrNull(modes.selectedItemPosition)
            directModePlans = discoverPlansForRoute(route)
            val choices = directModePlans.distinctBy { it.width to it.height }
            modes.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
                choices.map {
                    "${it.width}×${it.height} · 30 fps · ${it.codec.label}" +
                        if (it.dynamicRange == VideoDynamicRange.HLG10) " · HDR" else ""
                })
            val preferredKey = prevSelection?.let { "${it.width}x${it.height}" }
                ?: prefs.getString("resolution", "").orEmpty()
            val selectedIndex = if (preferredKey.isNotEmpty()) {
                choices.indexOfFirst { "${it.width}x${it.height}" == preferredKey }.let {
                    if (it >= 0) it else choices.indexOfFirst { c -> c.width == 1920 && c.height == 1080 }
                }
            } else {
                choices.indexOfFirst { it.width == 1920 && it.height == 1080 }
            }.coerceAtLeast(0)
            modes.setSelection(selectedIndex)
            val summary = choices.joinToString { "${it.width}×${it.height}@30 (${it.codec.label}${if (it.dynamicRange == VideoDynamicRange.HLG10) " HDR" else ""})" }
            val notes = directModePlans.firstOrNull()?.diagnosticNotes.orEmpty()
            phase3PlanMessage = if (summary.isBlank()) {
                    CameraEncoderExperimentDiscovery.noDirectModeNotes(this, route).joinToString("\n")
                } else {
                    "Direct hardware modes for this route: " + summary +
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

    private fun startPhase3Experiment(retrySlot: DiscoveredReceiver? = null) {
        if (!foreground || isCaptureActive() || (wirelessRecovery != null && retrySlot == null)) return
        if (retrySlot == null) wirelessRecoveryTimedOut = false
        if (microphoneEnabled.isChecked && inputChoices.getOrNull(microphoneInputs.selectedItemPosition - 1) == null) {
            renderMicrophoneStatus()
            showSettings(true); return
        }
        if (microphoneEnabled.isChecked && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (retrySlot == null) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 4401)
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
        val automaticWireless = !usbMode.isChecked && !wirelessManual.isChecked
        val cameraSlot = retrySlot ?: selectedDiscoveredReceiver
        if (automaticWireless && normalRun && (cameraSlot == null || (cameraSlot.slotId != null && cameraSlot.availability != 0))) {
            phase3PlanMessage = if (cameraSlot?.availability == 2) "Wireless not ready: this camera slot is in use. Select another slot."
                else "Wireless not ready: select an available camera slot. Keep OBS open on the same network."
            startReceiverDiscovery(); showSettings(true); renderPhase3(); ensurePreview(); return
        }
        val discoveredUsb = if (automaticUsb) usbReceivers.getOrNull(usbPc.selectedItemPosition - 1) else null
        if (automaticUsb && discoveredUsb == null) {
            phase3PlanMessage = "USB not ready: find your PC in Settings, start its USB receiver in OBS, then retry."
            refreshUsbNetworks(); renderPhase3(); ensurePreview(); return
        }
        val receiverText = if (automaticUsb || automaticWireless) "" else phase4ReceiverIp.text?.toString()?.trim().orEmpty()
        var receiverEndpoint = if (receiverText.isBlank()) {
            discoveredUsb?.endpoint ?: cameraSlot?.endpoint?.takeIf { !wirelessManual.isChecked }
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
        if (!usbMode.isChecked && wirelessManual.isChecked && receiverEndpoint != null) {
            val port = wirelessPort.text.toString().toIntOrNull()
            if (port == null || port !in 1..65535) { phase3PlanMessage = "Enter a wireless media port from 1 to 65535."; renderPhase3(); return }
            receiverEndpoint = receiverEndpoint.copy(port = port)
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
        if (retrySlot != null) selectedDiscoveredReceiver = retrySlot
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
        val recoveryIdentity = cameraSlot?.takeIf { automaticWireless && normalRun && it.slotId != null }?.identity
        wirelessRecoveryAllowed = recoveryIdentity != null
        val currentTallyRun = ++tallyRun
        tallyOverlay.clear()
        if (receiverEndpoint != null) tallyOverlay.start()
        renderHome()
        phase3Experiment = CameraToEncoderExperiment(
            context = this,
            route = route,
            plan = plan,
            onSnapshot = { snapshot ->
            phase3Snapshot = snapshot
            val link = snapshot.transport?.linkState
            if (wirelessRecovery != null && !snapshot.isTerminal && (link == "live" || link == "legacy_sending"))
                clearWirelessRecovery()
            if (snapshot.isTerminal && wirelessRecoveryAllowed && snapshot.linkFailed && recoveryIdentity != null && foreground) {
                if (wirelessRecovery == null) {
                    wirelessRecovery = WirelessRecovery(recoveryIdentity, android.os.SystemClock.elapsedRealtime() + 20_000)
                    recoveryHandler.postDelayed(retryWireless, 1_000)
                }
            } else if (snapshot.isTerminal) clearWirelessRecovery()
            phase3PlanMessage = when (snapshot.state) {
                "running" -> if (normalRun) "Continuous streaming; stop when finished." else if (snapshot.transport != null) {
                    "The ten-minute RTP/${snapshot.videoCodec} run is active for " + snapshot.transport.destination + "."
                } else "The five-minute direct-surface run is active."
                "stopping" -> "The encoder is draining final output."
                "completed", "stopped", "failed" -> "Export the runtime JSON before starting another run."
                else -> snapshot.message
            }
            renderPhase3()
            if (snapshot.isTerminal) {
                if (tallyRun == currentTallyRun) tallyOverlay.clear()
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
            wirelessSlot = if (automaticWireless && cameraSlot?.slotId != null) {
                val installId = prefs.getString("wirelessInstallId", null) ?: java.util.UUID.randomUUID().toString().also {
                    prefs.edit().putString("wirelessInstallId", it).apply()
                }
                com.camsure.profiler.phase4.WirelessSlotIdentity(cameraSlot.slotId, java.util.UUID.fromString(installId))
            } else null,
            usbLink = selectedUsb,
            previewSurface = if (normalRun) previewSurface else null,
            continuous = normalRun,
            microphoneInputId = if (microphoneEnabled.isChecked) inputChoices.getOrNull(microphoneInputs.selectedItemPosition - 1)?.id else null,
            microphoneInitiallyMuted = microphoneMuted.isChecked,
            microphoneMusicMode = microphoneMusic.isChecked,
            microphoneCodecPreference = if (::microphoneCodecSpinner.isInitialized) com.camsure.profiler.audio.AudioCodecPreference.entries.getOrElse(microphoneCodecSpinner.selectedItemPosition) { com.camsure.profiler.audio.AudioCodecPreference.AUTO } else com.camsure.profiler.audio.AudioCodecPreference.AUTO,
            microphoneStereo = if (::microphoneStereo.isInitialized) microphoneStereo.isChecked else false,
            receiverSupportsOpus = cameraSlot?.supportsOpus == true,
            adaptiveBitrateEnabled = if (::adaptiveBitrateSwitch.isInitialized) adaptiveBitrateSwitch.isChecked else true,
            initialZoom = zoomForRoute(), initialControls = selectedControls,
            onTallyChanged = { tally -> if (tallyRun == currentTallyRun) tallyOverlay.updateTally(tally) },
            onIdentify = { name ->
                if (tallyRun == currentTallyRun) {
                    tallyOverlay.showIdentify(name.ifBlank { selectedDiscoveredReceiver?.cameraName ?: "CamSure" })
                }
            },
            onCrewChanged = { crew -> if (tallyRun == currentTallyRun) tallyOverlay.updateCrew(crew) },
            availableLenses = cameraRoutes.map { r ->
                com.camsure.profiler.control.RemoteLensOption(
                    key = ":",
                    label = r.focalLengthLabel ?: r.label
                )
            },
            screenSaverLevel = { if (::screenSaver.isInitialized) screenSaver.activeMode else 0 },
            onRemoteControlsChanged = {
                phase3Experiment?.controls?.requested?.let { selectedControls = it }
                renderCameraControls()
            },
            onRemoteScreenSaver = { level ->
                if (::screenSaver.isInitialized) {
                    if (level == 0) screenSaver.restore() else screenSaver.activate(level)
                }
            },
            onRemoteLensSwitch = { key ->
                cameraRoutes.firstOrNull { ":" == key }?.let { target ->
                    if (isStreamActive() && normalRun && phase3Snapshot.state == "running" && target != selectedCameraRoute) {
                        switchLiveLens(target)
                    }
                }
            }
        ).also { it.start() }
        if (receiverEndpoint != null && selectedUsb == null) startLanMonitor(receiverEndpoint)
        renderPhase3()
    }

    private fun stopPhase3Experiment() {
        cancelWirelessRecovery()
        pendingLiveLens = null
        if (::tallyOverlay.isInitialized) tallyOverlay.clear()
        renderHome()
        if (!isCaptureActive()) {
            phase3Snapshot = phase3Snapshot.copy(state = "stopped", message = "Stopped by user.", error = null)
            renderPhase3()
            return
        }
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
        bitrateSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                BitratePreset.entries.map { it.label })
            val saved = BitratePreset.fromBitrateBps(prefs.getInt("video_bitrate_bps", 0))
            setSelection(BitratePreset.entries.indexOf(saved).coerceAtLeast(0))
        }
        panel.addView(bitrateSpinner, matchWrap())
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
                if (!checked && settingsLoaded && this@MainActivity.foreground) startReceiverDiscovery()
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
                val previous = selectedDiscoveredReceiver
                selectedDiscoveredReceiver = choice?.receiver
                if (previous?.supportsHevc != selectedDiscoveredReceiver?.supportsHevc) {
                    refreshPhase3Plans(selectedCameraRoute)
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
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.08f
            setPadding(dp(16), dp(16), 0, dp(6))
        }, matchWrap(dp(6)))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(getColor(com.camsure.profiler.R.color.settings_surface))
                setStroke(dp(1), 0x1AFFFFFF)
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
        settingsReconnectStop = actionButton("Stop reconnecting") { stopPhase3Experiment() }.apply {
            visibility = View.GONE
        }
        panel.addView(settingsReconnectStop, matchWrap(dp(6)))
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
        wirelessSettings.addView(settingsLabel("Open OBS on the same network. Choose your camera slot, then Start."), matchWrap(dp(6)))
        addSettingsField(wirelessSettings, "Camera slot", phase4DiscoveredReceivers)
        (phase4DiscoveryButton.parent as? android.view.ViewGroup)?.removeView(phase4DiscoveryButton)
        wirelessSettings.addView(phase4DiscoveryButton, matchWrap(dp(6)))
        (phase4DiscoveryStatus.parent as? android.view.ViewGroup)?.removeView(phase4DiscoveryStatus)
        wirelessSettings.addView(phase4DiscoveryStatus, matchWrap())
        wirelessManual = android.widget.Switch(this).apply {
            text = "Advanced manual connection"
            isChecked = prefs.getBoolean("wirelessManual", false)
            setOnCheckedChangeListener { _, _ -> renderPhase3(); saveSettings() }
        }
        addSettingsSwitch(wirelessSettings, wirelessManual)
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
        wirelessPort = EditText(this).apply {
            setSingleLine(true); inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getString("wirelessPort", prefs.getInt("discoveredPort", 5004).toString()))
        }
        addSettingsField(manualAddress, "Wireless port", wirelessPort)
        connection.addView(manualAddress, matchWrap())

        val camera = settingsSection(panel, "Camera & video")
        addSettingsField(camera, "Camera / lens", phase3Routes)
        addSettingsField(camera, "Resolution · 30 fps", modes)
        framingGridSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                FramingGridMode.entries.map { it.label })
            val saved = FramingGridMode.fromId(prefs.getString("framing_grid_mode", FramingGridMode.OFF.id))
            setSelection(FramingGridMode.entries.indexOf(saved).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    val grid = FramingGridMode.entries.getOrElse(position) { FramingGridMode.OFF }
                    if (::framingOverlay.isInitialized) framingOverlay.updateGrid(grid)
                    saveSettings()
                }
            }
        }
        availableAntiBandingModes = AntiBandingMode.entries
        antiBandingSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                availableAntiBandingModes.map { it.label })
            val saved = AntiBandingMode.fromId(prefs.getString("anti_banding_mode", AntiBandingMode.AUTO.id))
            setSelection(availableAntiBandingModes.indexOf(saved).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (updatingStageSpinners || !settingsLoaded) return
                    val mode = availableAntiBandingModes.getOrElse(position) { AntiBandingMode.AUTO }
                    selectedControls = selectedControls.copy(antiBanding = mode)
                    changeCameraControls { it.copy(antiBanding = mode) }
                    saveSettings()
                }
            }
        }
        oisSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                StabilizationChoice.entries.map { it.label })
            val saved = StabilizationChoice.fromId(prefs.getString("ois_choice", StabilizationChoice.DEFAULT.id))
            setSelection(StabilizationChoice.entries.indexOf(saved).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (updatingStageSpinners || !settingsLoaded) return
                    val choice = StabilizationChoice.entries.getOrElse(position) { StabilizationChoice.DEFAULT }
                    selectedControls = selectedControls.copy(opticalStabilization = choice)
                    changeCameraControls { it.copy(opticalStabilization = choice) }
                    saveSettings()
                }
            }
        }
        eisSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                StabilizationChoice.entries.map { it.label })
            val saved = StabilizationChoice.fromId(prefs.getString("eis_choice", StabilizationChoice.DEFAULT.id))
            setSelection(StabilizationChoice.entries.indexOf(saved).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (updatingStageSpinners || !settingsLoaded) return
                    val choice = StabilizationChoice.entries.getOrElse(position) { StabilizationChoice.DEFAULT }
                    selectedControls = selectedControls.copy(videoStabilization = choice)
                    changeCameraControls { it.copy(videoStabilization = choice) }
                    saveSettings()
                }
            }
        }
        videoCodecSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                VideoCodecPreference.entries.map { it.label })
            val saved = VideoCodecPreference.fromId(prefs.getString("video_codec", null))
            setSelection(VideoCodecPreference.entries.indexOf(saved).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (settingsLoaded && !isStreamActive()) {
                        refreshPhase3Plans(selectedCameraRoute)
                        renderPhase3()
                    }
                    saveSettings()
                }
            }
        }
        hdrSwitch = android.widget.Switch(this).apply {
            text = "HDR (10-bit HLG · HEVC)"
            isChecked = prefs.getBoolean("video_hdr", false)
            setOnCheckedChangeListener { _, _ ->
                if (settingsLoaded && !isStreamActive()) {
                    refreshPhase3Plans(selectedCameraRoute)
                    renderPhase3()
                }
                saveSettings()
            }
        }
        addSettingsField(camera, "Video codec", videoCodecSpinner)
        addSettingsSwitch(camera, hdrSwitch)
        addSettingsField(camera, "Video bitrate", bitrateSpinner)
        adaptiveBitrateSwitch = android.widget.Switch(this).apply {
            text = "Adaptive wireless bitrate"
            isChecked = prefs.getBoolean("adaptive_bitrate", true)
            setOnCheckedChangeListener { _, _ -> saveSettings() }
        }
        addSettingsSwitch(camera, adaptiveBitrateSwitch)
        addSettingsField(camera, "Framing grid", framingGridSpinner)
        addSettingsField(camera, "Anti-flicker", antiBandingSpinner)
        addSettingsField(camera, "Optical stabilization (OIS)", oisSpinner)
        addSettingsField(camera, "Digital stabilization (EIS)", eisSpinner)
        resolutionHint = settingsLabel("Supported modes only.")
        camera.addView(resolutionHint, matchWrap(dp(6)))
        val microphone = settingsSection(panel, "Microphone")
        microphoneOptions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        microphoneNotice = settingsLabel("Mic off")
        microphoneEnabled = android.widget.Switch(this).apply {
            text = "Send microphone to OBS"; isChecked = prefs.getBoolean("microphoneEnabled", false)
            setOnCheckedChangeListener { _, enabled ->
                if (enabled) {
                    microphonePermissionDenied = false
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 4401)
                }
                microphoneOptions.visibility = if (enabled) View.VISIBLE else View.GONE
                renderMicrophoneStatus()
                saveSettings()
            }
        }
        microphoneInputs = Spinner(this)
        microphoneMusic = android.widget.Switch(this).apply {
            text = "Music mode"
            isChecked = prefs.getBoolean("microphoneMusic", false)
            setOnCheckedChangeListener { _, _ -> saveSettings() }
        }
        microphoneCodecSpinner = Spinner(this).apply {
            val entries = com.camsure.profiler.audio.AudioCodecPreference.entries
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, entries.map { it.label })
            val saved = com.camsure.profiler.audio.AudioCodecPreference.fromId(prefs.getString("microphoneCodec", null))
            setSelection(entries.indexOf(saved).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { saveSettings() }
            }
        }
        microphoneStereo = android.widget.Switch(this).apply {
            text = "Stereo capture (Opus Wi-Fi)"
            isChecked = prefs.getBoolean("microphoneStereo", false)
            setOnCheckedChangeListener { _, _ -> saveSettings() }
        }
        microphoneMuted = android.widget.Switch(this).apply {
            text = "Mute microphone"; isChecked = prefs.getBoolean("microphoneMuted", false)
            setOnCheckedChangeListener { _, muted ->
                phase3Experiment?.muteMicrophone(muted)
                renderMicrophoneStatus()
                saveSettings()
            }
        }
        addSettingsSwitch(microphone, microphoneEnabled)
        addSettingsField(microphoneOptions, "Input", microphoneInputs)
        addSettingsField(microphoneOptions, "Audio codec", microphoneCodecSpinner)
        addSettingsSwitch(microphoneOptions, microphoneStereo)
        addSettingsSwitch(microphoneOptions, microphoneMusic)
        addSettingsSwitch(microphoneOptions, microphoneMuted)
        microphoneOptions.visibility = if (microphoneEnabled.isChecked) View.VISIBLE else View.GONE
        microphone.addView(microphoneOptions, matchWrap())
        microphone.addView(microphoneNotice, matchWrap())
        refreshMicrophones()
        microphoneInputs.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                renderMicrophoneStatus()
                saveSettings()
            }
        }
        audioManager.registerAudioDeviceCallback(audioDevices, android.os.Handler(mainLooper))

        val screen = settingsSection(panel, "Screen saving")
        screenSavingMode = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Normal", "Dim", "Black"))
            setSelection(prefs.getInt("screenSavingMode", 0).coerceIn(0, 2))
        }
        screenSavingDelay = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Off", "30 seconds", "1 minute", "2 minutes"))
            setSelection(prefs.getInt("screenSavingDelay", 0).coerceIn(0, 3))
        }
        addSettingsField(screen, "Mode", screenSavingMode)
        addSettingsField(screen, "When idle", screenSavingDelay)
        screenSavingNow = actionButton("Activate now") {
            showSettings(false)
            screenSaver.activate()
        }
        screen.addView(screenSavingNow, matchWrap(dp(6)))
        screen.addView(settingsLabel("While streaming. Double-tap or Back restores controls. The display stays awake."), matchWrap(dp(6)))
        val screenSelection = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                configureScreenSaving()
                prefs.edit().putInt("screenSavingMode", screenSavingMode.selectedItemPosition)
                    .putInt("screenSavingDelay", screenSavingDelay.selectedItemPosition).apply()
                refreshSelectionRows()
            }
        }
        screenSavingMode.onItemSelectedListener = screenSelection
        screenSavingDelay.onItemSelectedListener = screenSelection

        // Trials remain opt-in, beneath the existing Diagnostics entry point.
        diagnostics.addView(exact1080Trial, 0, matchWrap())
        diagnostics.addView(settingsLabel("Experimental modes may fail. Try unverified 1080p applies only to 1080p. Leave the PC unset for capture-only tests."), 1, matchWrap(dp(6)))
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
        val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        settingsCards.forEach { card ->
            (card.background as? android.graphics.drawable.GradientDrawable)?.apply {
                setColor(getColor(com.camsure.profiler.R.color.settings_surface))
                setStroke(dp(1), if (night) 0x1AFFFFFF else 0x14000000)
            }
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
                com.camsure.profiler.audio.MicrophoneInput(com.camsure.profiler.audio.MicrophoneStream.UNAVAILABLE_INPUT,
                    key, "Mic unavailable · choose another")
        }
        microphoneInputs.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            listOf("Select mic") + inputChoices.map { it.label })
        microphoneInputs.setSelection(inputChoices.indexOfFirst { it.key == key } + 1)
        refreshSelectionRows()
        renderMicrophoneStatus()
    }

    private fun renderMicrophoneStatus() {
        if (!::microphoneInputs.isInitialized) return
        val input = inputChoices.getOrNull(microphoneInputs.selectedItemPosition - 1)
        microphoneNotice.text = when {
            microphonePermissionDenied -> "Mic off · allow microphone access in Android Settings"
            !microphoneEnabled.isChecked -> "Mic off"
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> "Allow microphone access to send audio"
            input == null -> "Choose a microphone or turn audio off"
            input.id == com.camsure.profiler.audio.MicrophoneStream.UNAVAILABLE_INPUT -> "Selected microphone unavailable · choose another input"
            phase3Snapshot.state == "stopping" -> "Stopping microphone…"
            isWirelessReconnecting() -> if (microphoneMuted.isChecked) "Muted" else "Waiting for the stream to reconnect…"
            isCaptureActive() -> phase3Experiment?.operatorMicrophoneStatus() ?: "Preparing microphone…"
            microphoneMuted.isChecked -> "Muted"
            else -> "${input.label} · ready to send"
        }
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
            setPadding(0, dp(4), 0, dp(8))
            addView(android.widget.ImageButton(this@MainActivity).apply {
                setImageResource(R.drawable.ic_hud_back)
                setColorFilter(getColor(com.camsure.profiler.R.color.settings_text))
                background = null
                contentDescription = "Back"
                setOnClickListener { closeSettingsDetail() }
            }, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(settingsLabel(title, heading = true).apply {
                setPadding(dp(4), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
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
        // Foreground automatic browse remains active; Refresh retries a failed scan.
        startReceiverDiscovery()
    }

    private fun startReceiverDiscovery() {
        if (!foreground || usbMode.isChecked || receiverDiscovery?.isRunning == true) return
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
        discoveredReceivers = emptyList()
        selectedDiscoveredReceiver = null
        setReceiverChoices(emptyList(), null)
        phase4DiscoveryStatus.text = "Search stopped."
        renderPhase3()
    }

    private fun updateDiscoveredReceivers(receivers: List<DiscoveredReceiver>, message: String) {
        if (activityDestroyed || !::phase4ReceiverChoices.isInitialized) return
        val previous = selectedDiscoveredReceiver
        val previousName = previous?.identity ?: prefs.getString("wirelessSlot", null)
        discoveredReceivers = receivers
        if (isStreamActive()) { phase4DiscoveryStatus.text = message; return }
        selectedDiscoveredReceiver = receivers.firstOrNull { it.identity == previousName }
            ?: receivers.singleOrNull()?.takeIf { previousName == null && (it.slotId == null || it.availability == 0) }
        if (previous?.supportsHevc != selectedDiscoveredReceiver?.supportsHevc) {
            refreshPhase3Plans(selectedCameraRoute)
        }
        setReceiverChoices(receivers, selectedDiscoveredReceiver)
        selectedDiscoveredReceiver?.let { prefs.edit().putString("wirelessSlot", it.identity).apply() }
        phase4DiscoveryStatus.text = message
        renderPhase3()
    }

    private fun setReceiverChoices(receivers: List<DiscoveredReceiver>, selected: DiscoveredReceiver?) {
        phase4ReceiverChoices.clear()
        phase4ReceiverChoices.add(ReceiverChoice(null))
        receivers.forEach { phase4ReceiverChoices.add(ReceiverChoice(it)) }
        val selectedPosition = selected?.let { receiver ->
            receivers.indexOfFirst { it.identity == receiver.identity }.takeIf { it >= 0 }?.plus(1)
        } ?: 0
        phase4DiscoveredReceivers.setSelection(selectedPosition)
    }

    private fun renderPhase3() {
        if (activityDestroyed || !::phase3StatusText.isInitialized) return
        val active = isStreamActive()
        val reconnecting = isWirelessReconnecting()
        phase3Routes.isEnabled = !active && cameraRoutes.isNotEmpty()
        exact1080Trial.isEnabled = !active
        phase4DiscoveredReceivers.isEnabled = !active && discoveredReceivers.isNotEmpty()
        phase4DiscoveryButton.text = if (receiverDiscovery?.isRunning == true) "Searching automatically" else "Retry search"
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
        refreshScreenSaving()
        val exportReminder = if (phase3Snapshot.finishedAt != null && !runtimeReportExported) {
            "Export this run before starting another."
        } else ""
        phase3StatusText.text = listOf(phase3Snapshot.message, phase3PlanMessage, exportReminder)
            .filter { it.isNotBlank() }.distinct().joinToString("\n")
        modes.isEnabled = !active
        if (::videoCodecSpinner.isInitialized) videoCodecSpinner.isEnabled = !active
        val receiverSupportsHevc = selectedDiscoveredReceiver?.supportsHevc ?: true
        if (::hdrSwitch.isInitialized) hdrSwitch.isEnabled = !active && routeSupportsHlg10 && phoneSupportsHevc && receiverSupportsHevc
        if (::bitrateSpinner.isInitialized) bitrateSpinner.isEnabled = !active
        if (::adaptiveBitrateSwitch.isInitialized) adaptiveBitrateSwitch.isEnabled = !active
        if (::microphoneEnabled.isInitialized) {
            microphoneEnabled.isEnabled = !active
            microphoneMusic.isEnabled = !active
            if (::microphoneCodecSpinner.isInitialized) microphoneCodecSpinner.isEnabled = !active
            if (::microphoneStereo.isInitialized) microphoneStereo.isEnabled = !active
            microphoneInputs.isEnabled = !active
            microphoneMuted.isEnabled = true
            renderMicrophoneStatus()
        }
        if (::connectionModes.isInitialized) {
            connectionModes.isEnabled = !active
            val connectionSelection = if (usbMode.isChecked) 1 else 0
            if (connectionModes.selectedItemPosition != connectionSelection) connectionModes.setSelection(connectionSelection)
            wirelessSettings.visibility = if (usbMode.isChecked) View.GONE else View.VISIBLE
            usbSettings.visibility = if (usbMode.isChecked) View.VISIBLE else View.GONE
            usbAdvanced.visibility = if (usbManual.isChecked) View.VISIBLE else View.GONE
            manualAddress.visibility = if (if (usbMode.isChecked) usbManual.isChecked else wirelessManual.isChecked) View.VISIBLE else View.GONE
            (wirelessPort.parent as View).visibility = if (!usbMode.isChecked) View.VISIBLE else View.GONE
            wirelessManual.isEnabled = !active
            wirelessPort.isEnabled = !active
            usbPc.isEnabled = !active && !usbManual.isChecked
            usbManual.isEnabled = !active
            pcAddressLabel.text = if (usbMode.isChecked) "PC USB address" else "PC address"
            settingsNotice.text = if (reconnecting) "Stop reconnecting to change connection or camera settings." else
                if (active) "Stop streaming to change these options." else ""
            settingsReconnectStop.visibility = if (reconnecting) View.VISIBLE else View.GONE
            settingsNotice.visibility = if (active || phase3Snapshot.state == "failed" || phase3PlanMessage.startsWith("Enter") || phase3PlanMessage.startsWith("USB not ready") || phase3PlanMessage.startsWith("Wireless not ready") || phase3PlanMessage.startsWith("No direct")) View.VISIBLE else View.GONE
            if (!reconnecting && phase3Snapshot.state == "failed") settingsNotice.append("\n${phase3Snapshot.message}")
            else if (!reconnecting && (phase3PlanMessage.startsWith("Enter") || phase3PlanMessage.startsWith("USB not ready") || phase3PlanMessage.startsWith("Wireless not ready") || phase3PlanMessage.startsWith("No direct")))
                settingsNotice.append("\n$phase3PlanMessage")
            val receiverHevcOk = selectedDiscoveredReceiver?.supportsHevc ?: true
            resolutionHint.text = if (directModePlans.isEmpty()) "No supported modes. Check Diagnostics."
                else if (directModePlans.first().cameraAdvertises1080p && directModePlans.none { it.width == 1920 && it.height == 1080 })
                    "1080p lacks encoder support. Trial in Diagnostics."
                else if (::hdrSwitch.isInitialized && hdrSwitch.isChecked && (!routeSupportsHlg10 || !phoneSupportsHevc))
                    "HDR (10-bit HLG) is unavailable on this camera/device; using 8-bit SDR."
                else if (!receiverHevcOk)
                    "Selected receiver advertises H.264 only; using 8-bit H.264."
                else if (routeSupportsHlg10 && phoneSupportsHevc)
                    "4K & HDR (10-bit HLG) supported by this camera."
                else "8-bit SDR modes supported (HDR unavailable on this camera)."
        }
        refreshAudioMeterLoop()
        renderStageSettingsControls()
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
            appendLine("  Sent: " + transport.accessUnitsSent + " access units / " + transport.packetsSent + " packets · send errors " + transport.sendFailures + " · stale in-flight " + transport.inFlightStaleDrops + " · KF req rx/applied " + transport.keyframeRequestsReceived + "/" + transport.keyframeRequestsApplied + " · NACK rx/tx " + transport.nackRequestsReceived + "/" + transport.packetsRetransmitted + " · loss " + transport.receiverLossPermille + "‰ · ABR " + ((snapshot.activeTargetBitrateBps ?: snapshot.requestedBitrateBps ?: 0) / 1000) + " kbps (" + snapshot.abrAdjustments + " adj)")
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

    private fun isCaptureActive() = phase3Experiment != null && com.camsure.profiler.session.CameraRunPolicy.active(phase3Snapshot.state)
    private fun isStreamActive() = isCaptureActive() || wirelessRecovery != null
    private fun isWirelessReconnecting() = wirelessRecovery != null ||
        (phase3Snapshot.state == "running" && phase3Snapshot.transport?.linkState == "reconnecting")

    private fun clearWirelessRecovery() {
        wirelessRecovery = null
        recoveryHandler.removeCallbacks(retryWireless)
    }

    private fun cancelWirelessRecovery() {
        wirelessRecoveryAllowed = false
        wirelessRecoveryTimedOut = false
        clearWirelessRecovery()
    }

    private fun retryWirelessConnection() {
        val recovery = wirelessRecovery ?: return
        if (!foreground || activityDestroyed) { cancelWirelessRecovery(); return }
        if (android.os.SystemClock.elapsedRealtime() >= recovery.deadline) {
            cancelWirelessRecovery()
            wirelessRecoveryTimedOut = true
            if (isCaptureActive()) phase3Experiment?.stopByUser()
            renderPhase3()
            return
        }
        if (!isCaptureActive() && preview.isAvailable && previewSurface != null) {
            startReceiverDiscovery()
            discoveredReceivers.firstOrNull { it.identity == recovery.identity && it.availability == 0 }
                ?.let { startPhase3Experiment(it) }
        }
        if (wirelessRecovery != null) recoveryHandler.postDelayed(retryWireless, 1_000)
    }

    private fun showSettings(show: Boolean) {
        closeSettingsDetail()
        hideCameraTools()
        settingsOpen = show
        settingsPage.visibility = if (show) View.VISIBLE else View.GONE
        updateSystemBars(!show && detailPage == null)
        if (::tallyOverlay.isInitialized) tallyOverlay.visibility = if (show) View.GONE else View.VISIBLE
        refreshScreenSaving()
    }

    @Deprecated("Platform back navigation for API 26")
    @android.annotation.SuppressLint("GestureBackNavigation") // API 33+ uses the registered platform callback.
    override fun onBackPressed() {
        leaveSettingsOrFinish()
    }

    private fun leaveSettingsOrFinish() {
        if (::screenSaver.isInitialized && screenSaver.active) { screenSaver.restore(); return }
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
            .putBoolean("wirelessManual", wirelessManual.isChecked)
            .putBoolean("microphoneEnabled", microphoneEnabled.isChecked)
            .putBoolean("microphoneMuted", microphoneMuted.isChecked)
            .putBoolean("microphoneMusic", microphoneMusic.isChecked)
            .putBoolean("exact1080", exact1080Trial.isChecked)
        if (::videoCodecSpinner.isInitialized) editor.putString("video_codec", selectedVideoCodecPreference().id)
        if (::hdrSwitch.isInitialized) editor.putBoolean("video_hdr", hdrSwitch.isChecked)
        inputChoices.getOrNull(microphoneInputs.selectedItemPosition - 1)?.let { editor.putString("microphoneInput", it.key) }
        if (address.isBlank() || FixedReceiverEndpoint.parseIPv4(address) != null) editor.putString("address", address)
        usbPort.text.toString().toIntOrNull()?.takeIf { it in 1..65535 }?.let { editor.putString("port", it.toString()) }
        selectedCameraRoute?.let { editor.putString("route", it.cameraId + ":" + it.physicalCameraId) }
        directModePlans.distinctBy { it.width to it.height }.getOrNull(modes.selectedItemPosition)?.let {
            editor.putString("resolution", "${it.width}x${it.height}")
        }
        if (::bitrateSpinner.isInitialized) editor.putInt("video_bitrate_bps", selectedBitratePreset().bitrateBps)
        if (::adaptiveBitrateSwitch.isInitialized) editor.putBoolean("adaptive_bitrate", adaptiveBitrateSwitch.isChecked)
        if (::microphoneCodecSpinner.isInitialized) {
            val pref = com.camsure.profiler.audio.AudioCodecPreference.entries.getOrElse(microphoneCodecSpinner.selectedItemPosition) { com.camsure.profiler.audio.AudioCodecPreference.AUTO }
            editor.putString("microphoneCodec", pref.id)
        }
        if (::microphoneStereo.isInitialized) editor.putBoolean("microphoneStereo", microphoneStereo.isChecked)
        if (::framingGridSpinner.isInitialized) {
            val grid = FramingGridMode.entries.getOrElse(framingGridSpinner.selectedItemPosition) { FramingGridMode.OFF }
            editor.putString("framing_grid_mode", grid.id)
        }
        if (::antiBandingSpinner.isInitialized) {
            val ab = availableAntiBandingModes.getOrNull(antiBandingSpinner.selectedItemPosition)
            if (ab != null) editor.putString("anti_banding_mode", ab.id)
        }
        if (::oisSpinner.isInitialized) {
            val ois = StabilizationChoice.entries.getOrElse(oisSpinner.selectedItemPosition) { StabilizationChoice.DEFAULT }
            editor.putString("ois_choice", ois.id)
        }
        if (::eisSpinner.isInitialized) {
            val eis = StabilizationChoice.entries.getOrElse(eisSpinner.selectedItemPosition) { StabilizationChoice.DEFAULT }
            editor.putString("eis_choice", eis.id)
        }
        selectedDiscoveredReceiver?.let {
            editor.putString("wirelessSlot", it.identity)
            editor.putString("discoveredAddress", it.endpoint.address.hostAddress)
            editor.putInt("discoveredPort", it.endpoint.port)
        }
        wirelessPort.text.toString().toIntOrNull()?.takeIf { it in 1..65535 }?.let { editor.putString("wirelessPort", it.toString()) }
        usbCandidates.getOrNull(usbAddresses.selectedItemPosition - 1)?.let { editor.putString("usbLocal", it.toString() + ":" + it.interfaceIndex) }
        editor.apply()
    }

    private fun renderStageSettingsControls() {
        if (!::antiBandingSpinner.isInitialized) return
        val controls = cameraOwner()?.controls
        updatingStageSpinners = true
        try {
            val modes = controls?.antiBandingModes ?: AntiBandingMode.entries
            if (modes != availableAntiBandingModes) {
                availableAntiBandingModes = modes
                antiBandingSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
                    if (modes.isEmpty()) listOf("Unavailable") else modes.map { it.label })
            }
            antiBandingSpinner.isEnabled = modes.isNotEmpty()
            if (modes.isNotEmpty()) {
                val target = controls?.requested?.antiBanding ?: AntiBandingMode.fromId(prefs.getString("anti_banding_mode", AntiBandingMode.AUTO.id))
                val idx = modes.indexOf(target).coerceAtLeast(0)
                if (antiBandingSpinner.selectedItemPosition != idx) antiBandingSpinner.setSelection(idx)
            }
            oisSpinner.isEnabled = controls == null || controls.opticalStabilizationSupported
            eisSpinner.isEnabled = controls == null || controls.videoStabilizationSupported
            refreshSelectionRows()
        } finally {
            updatingStageSpinners = false
        }
    }

    private fun selectedBitratePreset(): BitratePreset =
        if (::bitrateSpinner.isInitialized) BitratePreset.entries.getOrElse(bitrateSpinner.selectedItemPosition) { BitratePreset.AUTO }
        else BitratePreset.fromBitrateBps(prefs.getInt("video_bitrate_bps", 0))

    private fun renderHome() {
        if (!::homeStatus.isInitialized) return
        renderZoom()
        val active = isStreamActive()
        homeStart.streaming = active
        homeStart.contentDescription = if (active) "Stop streaming to OBS" else if (permissionMessage != null) "Allow camera access" else "Start streaming to OBS"
        homeStart.tooltipText = if (active) "Stop streaming" else "Start streaming"
        homeStart.isEnabled = phase3Snapshot.state != "stopping" && !previewStopping
        val dotColor = when {
            permissionMessage != null || wirelessRecoveryTimedOut || phase3Snapshot.state == "failed" ||
                phase3Snapshot.transport?.state == "send_error" -> HudColors.LIVE_RED
            phase3Snapshot.state == "running" && phase3Snapshot.transport?.linkState == "live" -> HudColors.LIVE_GREEN
            active || isWirelessReconnecting() -> HudColors.AMBER
            else -> HudColors.SUBTLE_GRAY
        }
        homeStatus.setCompoundDrawablesRelativeWithIntrinsicBounds(statusDotDrawable(resources.displayMetrics.density, dotColor), null, null, null)
        val showStatusPill = !(::tallyOverlay.isInitialized && tallyOverlay.isShowingTally()) ||
            permissionMessage != null || wirelessRecoveryTimedOut || isWirelessReconnecting() ||
            phase3Snapshot.state == "failed" || phase3Snapshot.transport?.state == "send_error"
        homeStatus.visibility = if (showStatusPill) View.VISIBLE else View.INVISIBLE
        homeStatus.text = permissionMessage ?: when {
            wirelessRecoveryTimedOut -> "Couldn’t reconnect · tap Start to retry"
            isWirelessReconnecting() -> "Reconnecting to OBS…"
            phase3Snapshot.state == "failed" -> "Connection failed · check Settings"
            phase3Snapshot.state == "running" && phase3Snapshot.transport?.linkState == "live" -> "Live in OBS"
            phase3Snapshot.state == "running" && phase3Snapshot.transport?.linkState == "sending" -> "Sending · waiting for OBS video"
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
        val fit = prefs.getBoolean(fitPreviewKey, false)
        val geometry = PreviewGeometry.forViewport(preview.width, preview.height,
            previewSize.width, previewSize.height, sensor, rotation, fit)
        val centerX = preview.width / 2f; val centerY = preview.height / 2f
        val matrix = android.graphics.Matrix()
        matrix.setScale(geometry.scaleX, geometry.scaleY, centerX, centerY)
        matrix.postRotate(geometry.rotationDegrees, centerX, centerY)
        val frame = geometry.frame
        preview.clipBounds = if (fit) android.graphics.Rect(
            kotlin.math.ceil(frame.left).toInt(), kotlin.math.ceil(frame.top).toInt(),
            kotlin.math.floor(frame.right).toInt(), kotlin.math.floor(frame.bottom).toInt()) else null
        preview.setTransform(matrix)
        previewTransform = geometry
        if (::framingOverlay.isInitialized) framingOverlay.updateFrame(geometry.frame)
        previewSensorDegrees = sensor
        previewFrontFacing = info.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) ==
            android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT
    }

    private fun gestureCamera(): CameraToEncoderExperiment? = cameraOwner()?.takeIf {
        foreground && !settingsOpen && !previewStopping && pendingLiveLens == null &&
            !isWirelessReconnecting() && (!::screenSaver.isInitialized || !screenSaver.active) &&
            it.current().state == "running"
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // Camera Tools provide labeled focus and zoom controls.
    private fun bindPreviewGestures(home: FrameLayout) {
        val ringSize = dp(48)
        val indicator = View(this).apply {
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setStroke(dp(2), 0xffffd36b.toInt())
                setColor(android.graphics.Color.TRANSPARENT)
            }
        }
        home.addView(indicator, FrameLayout.LayoutParams(ringSize, ringSize))
        val hideIndicator = Runnable { indicator.visibility = View.INVISIBLE }
        var multipleFingers = false
        var pinchOwner: CameraToEncoderExperiment? = null
        val pinch = android.view.ScaleGestureDetector(this, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: android.view.ScaleGestureDetector): Boolean {
                pinchOwner = gestureCamera()?.takeIf { it.zoomRange?.let { range -> range.upper > range.lower } == true }
                return pinchOwner != null && previewTransform?.frame?.contains(detector.focusX, detector.focusY) == true
            }
            override fun onScale(detector: android.view.ScaleGestureDetector): Boolean {
                val owner = pinchOwner?.takeIf { it === gestureCamera() } ?: return false
                owner.setZoom(owner.zoom * detector.scaleFactor)
                renderZoom()
                return true
            }
            override fun onScaleEnd(detector: android.view.ScaleGestureDetector) { pinchOwner = null }
        }).apply { isQuickScaleEnabled = false; isStylusScaleEnabled = false }
        val tap = android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: android.view.MotionEvent) = true
            override fun onSingleTapUp(event: android.view.MotionEvent): Boolean {
                if (multipleFingers) return false
                val owner = gestureCamera() ?: return false
                val transform = previewTransform ?: return false
                val x = event.x
                val y = event.y
                val point = PreviewGeometry.cameraPoint(x, y, preview.width, preview.height,
                    transform, previewSensorDegrees, previewFrontFacing) ?: return false
                owner.focusAtPreview(point, previewSize.width, previewSize.height) {
                    if (owner === gestureCamera() && previewTransform == transform) {
                        indicator.translationX = x - ringSize / 2f
                        indicator.translationY = y - ringSize / 2f
                        indicator.visibility = View.VISIBLE
                        indicator.removeCallbacks(hideIndicator)
                        indicator.postDelayed(hideIndicator, 1_100)
                    }
                }
                return true
            }
        })
        preview.setOnTouchListener { _, event ->
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) multipleFingers = false
            if (event.pointerCount > 1) multipleFingers = true
            pinch.onTouchEvent(event)
            tap.onTouchEvent(event)
            true
        }
    }

    @Suppress("DEPRECATION") // API 26+ inventory includes local Wi-Fi without internet validation.
    private fun startLanMonitor(endpoint: FixedReceiverEndpoint) {
        stopLanMonitor()
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val selected = endpoint.network ?: cm.allNetworks.mapNotNull { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@mapNotNull null
            val rank = rankLanTransport(
                isEthernet = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET),
                isWifi = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI),
                isVpn = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
            )
            if (rank == Int.MAX_VALUE) return@mapNotNull null
            val matched = cm.getLinkProperties(network)?.routes?.any { it.matches(endpoint.address) } == true
            if (matched) network to rank else null
        }.minByOrNull { it.second }?.first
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
        override fun toString(): String = receiver?.displayName ?: "Select camera slot"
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
