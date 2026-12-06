package com.camsure.profiler.control

import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CaptureRequest as R
import android.hardware.camera2.params.RggbChannelVector

/** Requested values, independent of capture-result confirmation. Locks and torch are session-only. */
data class CameraControlValues(
    val focusDistance: Float? = null,
    val focusLocked: Boolean = false,
    val exposure: Int = 0,
    val exposureMode: ExposureMode = ExposureMode.AUTO,
    val iso: Int? = null,
    val exposureTimeNs: Long? = null,
    val aeLock: Boolean = false,
    val awbLock: Boolean = false,
    val torch: Boolean = false,
    val wbMode: WhiteBalanceMode = WhiteBalanceMode.AUTO,
    val wbKelvin: Int = WhiteBalance.DEFAULT_KELVIN,
    val antiBanding: AntiBandingMode = AntiBandingMode.AUTO,
    val opticalStabilization: StabilizationChoice = StabilizationChoice.DEFAULT,
    val videoStabilization: StabilizationChoice = StabilizationChoice.DEFAULT
)

class CameraControls(info: C?, initial: CameraControlValues, val framePeriodNs: Long = 33_333_333L) {
    private val keys = info?.availableCaptureRequestKeys.orEmpty()
    private val modes = info?.get(C.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
    val autoMode = when {
        modes.contains(R.CONTROL_AF_MODE_CONTINUOUS_VIDEO) -> R.CONTROL_AF_MODE_CONTINUOUS_VIDEO
        modes.contains(R.CONTROL_AF_MODE_AUTO) -> R.CONTROL_AF_MODE_AUTO
        else -> null
    }
    val autofocus = autoMode != null && keys.contains(R.CONTROL_AF_MODE) && keys.contains(R.CONTROL_AF_TRIGGER)
    val tapFocus = autofocus && keys.contains(R.CONTROL_AF_REGIONS) && (info?.get(C.CONTROL_MAX_REGIONS_AF) ?: 0) > 0
    val focusLock = autofocus && modes.contains(R.CONTROL_AF_MODE_AUTO)
    val maximumFocus = info?.get(C.LENS_INFO_MINIMUM_FOCUS_DISTANCE)?.takeIf {
        it.isFinite() && it > 0 && modes.contains(R.CONTROL_AF_MODE_OFF) && keys.contains(R.LENS_FOCUS_DISTANCE) && keys.contains(R.CONTROL_AF_MODE)
    }
    val exposureRange = info?.get(C.CONTROL_AE_COMPENSATION_RANGE)?.takeIf {
        it.upper > it.lower && keys.contains(R.CONTROL_AE_EXPOSURE_COMPENSATION)
    }
    val exposureStep = info?.get(C.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f
    val aeLock = info?.get(C.CONTROL_AE_LOCK_AVAILABLE) == true && keys.contains(R.CONTROL_AE_LOCK)
    val awbLock = info?.get(C.CONTROL_AWB_LOCK_AVAILABLE) == true && keys.contains(R.CONTROL_AWB_LOCK)
    val torch = info?.get(C.FLASH_INFO_AVAILABLE) == true && keys.contains(R.FLASH_MODE)
    val wb = WhiteBalanceCapability.discover(
        availableAwbModes = info?.get(C.CONTROL_AWB_AVAILABLE_MODES) ?: intArrayOf(),
        requestKeysPresent = keys.contains(R.CONTROL_AWB_MODE),
        manualPostProcessing = info?.get(C.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING) == true,
        colorCorrectionKeysPresent = keys.contains(R.COLOR_CORRECTION_MODE) && keys.contains(R.COLOR_CORRECTION_GAINS),
        awbLockAvailable = awbLock
    )
    private val availableAntiBanding = info?.get(C.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES) ?: intArrayOf()
    val antiBandingModes: List<AntiBandingMode> = if (keys.contains(R.CONTROL_AE_ANTIBANDING_MODE)) {
        AntiBandingMode.entries.filter { availableAntiBanding.contains(it.camera2Mode) }
    } else emptyList()
    private val availableOisModes = info?.get(C.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: intArrayOf()
    val opticalStabilizationSupported = keys.contains(R.LENS_OPTICAL_STABILIZATION_MODE) &&
        availableOisModes.contains(R.LENS_OPTICAL_STABILIZATION_MODE_ON) &&
        availableOisModes.contains(R.LENS_OPTICAL_STABILIZATION_MODE_OFF)
    private val availableVideoStabModes = info?.get(C.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: intArrayOf()
    val videoStabilizationSupported = keys.contains(R.CONTROL_VIDEO_STABILIZATION_MODE) &&
        availableVideoStabModes.contains(R.CONTROL_VIDEO_STABILIZATION_MODE_ON) &&
        availableVideoStabModes.contains(R.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
    val sensorIsoRange = info?.get(C.SENSOR_INFO_SENSITIVITY_RANGE)
    val sensorTimeRange = info?.get(C.SENSOR_INFO_EXPOSURE_TIME_RANGE)
    val manualExposure = ExposureCapability.discover(
        info?.get(C.REQUEST_AVAILABLE_CAPABILITIES)?.contains(C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true,
        info?.get(C.CONTROL_AE_AVAILABLE_MODES)?.contains(R.CONTROL_AE_MODE_OFF) == true &&
            info?.get(C.CONTROL_AE_AVAILABLE_MODES)?.contains(R.CONTROL_AE_MODE_ON) == true,
        keys.isNotEmpty() && keys.contains(R.CONTROL_AE_MODE) && keys.contains(R.SENSOR_SENSITIVITY) &&
            keys.contains(R.SENSOR_EXPOSURE_TIME) && keys.contains(R.SENSOR_FRAME_DURATION),
        sensorIsoRange?.lower, sensorIsoRange?.upper, sensorTimeRange?.lower, sensorTimeRange?.upper, framePeriodNs)
    data class SensorReading(val iso: Int?, val timeNs: Long?)
    @Volatile var reading = SensorReading(null, null)
    val resultIso get() = reading.iso
    val resultTimeNs get() = reading.timeNs
    fun mode(mode: ExposureMode): CameraControlValues {
        val current = requested
        val result = reading
        return if (mode == current.exposureMode) current else
            exposureTransition(current, mode, manualExposure, result.iso, result.timeNs)
    }
    @Volatile var requested = validate(initial.copy(torch = false, aeLock = false, awbLock = false))
        private set
    @Volatile var error: String? = null
    @Volatile var reported = "Waiting for camera results"

    fun validate(value: CameraControlValues): CameraControlValues {
        val safeWbMode = when {
            value.wbMode == WhiteBalanceMode.MANUAL && wb.manualKelvin -> WhiteBalanceMode.MANUAL
            wb.presets.contains(value.wbMode) -> value.wbMode
            wb.presets.contains(WhiteBalanceMode.AUTO) -> WhiteBalanceMode.AUTO
            else -> wb.presets.firstOrNull() ?: WhiteBalanceMode.AUTO
        }
        val safeAntiBanding = when {
            antiBandingModes.contains(value.antiBanding) -> value.antiBanding
            antiBandingModes.contains(AntiBandingMode.AUTO) -> AntiBandingMode.AUTO
            else -> antiBandingModes.firstOrNull() ?: AntiBandingMode.AUTO
        }
        return validateExposure(value, manualExposure).copy(
            focusDistance = value.focusDistance?.takeIf { it.isFinite() && maximumFocus != null }?.coerceIn(0f, maximumFocus ?: 0f),
            focusLocked = value.focusLocked && focusLock && value.focusDistance == null,
            exposure = exposureRange?.clamp(value.exposure) ?: 0,
            aeLock = value.aeLock && aeLock,
            awbLock = value.awbLock && awbLock && safeWbMode == WhiteBalanceMode.AUTO,
            torch = value.torch && torch,
            wbMode = safeWbMode,
            wbKelvin = WhiteBalance.snapKelvin(value.wbKelvin),
            antiBanding = safeAntiBanding,
            opticalStabilization = if (opticalStabilizationSupported) value.opticalStabilization else StabilizationChoice.DEFAULT,
            videoStabilization = if (videoStabilizationSupported) value.videoStabilization else StabilizationChoice.DEFAULT
        )
    }
    fun request(value: CameraControlValues) { requested = validate(value) }

    fun apply(builder: R.Builder, value: CameraControlValues = requested) {
        val validated = validate(value)
        if (autofocus || maximumFocus != null) {
            val mode = if (validated.focusDistance != null) R.CONTROL_AF_MODE_OFF
                else if (validated.focusLocked) R.CONTROL_AF_MODE_AUTO else autoMode ?: R.CONTROL_AF_MODE_OFF
            builder.set(R.CONTROL_AF_MODE, mode)
            validated.focusDistance?.let { builder.set(R.LENS_FOCUS_DISTANCE, it) }
        }
        val safe = exposureRequest(validated, manualExposure, framePeriodNs)
        if (manualExposure != null) {
            val manual = safe.manual
            builder.set(R.CONTROL_AE_MODE, if (manual) R.CONTROL_AE_MODE_OFF else R.CONTROL_AE_MODE_ON)
            builder.set(R.SENSOR_SENSITIVITY, if (manual) safe.iso else null)
            builder.set(R.SENSOR_EXPOSURE_TIME, if (manual) safe.timeNs else null)
            builder.set(R.SENSOR_FRAME_DURATION, safe.frameNs)
        }
        exposureRange?.let { builder.set(R.CONTROL_AE_EXPOSURE_COMPENSATION, safe.ev) }
        if (aeLock) builder.set(R.CONTROL_AE_LOCK, safe.aeLock)
        if (validated.wbMode == WhiteBalanceMode.MANUAL && wb.manualKelvin) {
            builder.set(R.CONTROL_AWB_MODE, R.CONTROL_AWB_MODE_OFF)
            builder.set(R.COLOR_CORRECTION_MODE, R.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            val gains = WhiteBalance.kelvinToRggbGains(validated.wbKelvin)
            builder.set(R.COLOR_CORRECTION_GAINS, RggbChannelVector(gains[0], gains[1], gains[2], gains[3]))
            if (awbLock) builder.set(R.CONTROL_AWB_LOCK, false)
        } else if (wb.presets.contains(validated.wbMode)) {
            builder.set(R.CONTROL_AWB_MODE, validated.wbMode.camera2Mode)
            if (wb.manualKelvin) {
                builder.set(R.COLOR_CORRECTION_MODE, R.COLOR_CORRECTION_MODE_FAST)
                builder.set(R.COLOR_CORRECTION_GAINS, null)
            }
            if (awbLock) builder.set(R.CONTROL_AWB_LOCK, validated.awbLock && validated.wbMode == WhiteBalanceMode.AUTO)
        } else if (awbLock) {
            builder.set(R.CONTROL_AWB_LOCK, validated.awbLock)
        }
        if (antiBandingModes.contains(validated.antiBanding)) {
            builder.set(R.CONTROL_AE_ANTIBANDING_MODE, validated.antiBanding.camera2Mode)
        }
        if (opticalStabilizationSupported) {
            validated.opticalStabilization.enabled?.let { enabled ->
                builder.set(R.LENS_OPTICAL_STABILIZATION_MODE,
                    if (enabled) R.LENS_OPTICAL_STABILIZATION_MODE_ON else R.LENS_OPTICAL_STABILIZATION_MODE_OFF)
            }
        }
        if (videoStabilizationSupported) {
            validated.videoStabilization.enabled?.let { enabled ->
                builder.set(R.CONTROL_VIDEO_STABILIZATION_MODE,
                    if (enabled) R.CONTROL_VIDEO_STABILIZATION_MODE_ON else R.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            }
        }
        if (torch) builder.set(R.FLASH_MODE, if (validated.torch) R.FLASH_MODE_TORCH else R.FLASH_MODE_OFF)
    }
}
