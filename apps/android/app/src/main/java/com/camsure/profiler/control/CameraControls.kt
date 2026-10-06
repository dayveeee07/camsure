package com.camsure.profiler.control

import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CaptureRequest as R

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
    val torch: Boolean = false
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
    val sensorIsoRange = info?.get(C.SENSOR_INFO_SENSITIVITY_RANGE)
    val sensorTimeRange = info?.get(C.SENSOR_INFO_EXPOSURE_TIME_RANGE)
    val manualExposure = ExposureCapability.discover(
        info?.get(C.REQUEST_AVAILABLE_CAPABILITIES)?.contains(C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true,
        info?.get(C.CONTROL_AE_AVAILABLE_MODES)?.contains(R.CONTROL_AE_MODE_OFF) == true &&
            info?.get(C.CONTROL_AE_AVAILABLE_MODES)?.contains(R.CONTROL_AE_MODE_ON) == true,
        listOf(R.CONTROL_AE_MODE, R.SENSOR_SENSITIVITY, R.SENSOR_EXPOSURE_TIME, R.SENSOR_FRAME_DURATION).all { keys.contains(it) },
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
        return validateExposure(value, manualExposure).copy(
            focusDistance = value.focusDistance?.takeIf { it.isFinite() && maximumFocus != null }?.coerceIn(0f, maximumFocus ?: 0f),
            focusLocked = value.focusLocked && focusLock && value.focusDistance == null,
            exposure = exposureRange?.clamp(value.exposure) ?: 0,
            aeLock = value.aeLock && aeLock,
            awbLock = value.awbLock && awbLock,
            torch = value.torch && torch
        )
    }
    fun request(value: CameraControlValues) { requested = validate(value) }

    fun apply(builder: R.Builder, value: CameraControlValues = requested) {
        if (autofocus || maximumFocus != null) {
            val mode = if (value.focusDistance != null) R.CONTROL_AF_MODE_OFF
                else if (value.focusLocked) R.CONTROL_AF_MODE_AUTO else autoMode ?: R.CONTROL_AF_MODE_OFF
            builder.set(R.CONTROL_AF_MODE, mode)
            value.focusDistance?.let { builder.set(R.LENS_FOCUS_DISTANCE, it) }
        }
        val safe = exposureRequest(validate(value), manualExposure, framePeriodNs)
        if (manualExposure != null) {
            val manual = safe.manual
            builder.set(R.CONTROL_AE_MODE, if (manual) R.CONTROL_AE_MODE_OFF else R.CONTROL_AE_MODE_ON)
            builder.set(R.SENSOR_SENSITIVITY, if (manual) safe.iso else null)
            builder.set(R.SENSOR_EXPOSURE_TIME, if (manual) safe.timeNs else null)
            builder.set(R.SENSOR_FRAME_DURATION, safe.frameNs)
        }
        exposureRange?.let { builder.set(R.CONTROL_AE_EXPOSURE_COMPENSATION, safe.ev) }
        if (aeLock) builder.set(R.CONTROL_AE_LOCK, safe.aeLock)
        if (awbLock) builder.set(R.CONTROL_AWB_LOCK, value.awbLock)
        if (torch) builder.set(R.FLASH_MODE, if (value.torch) R.FLASH_MODE_TORCH else R.FLASH_MODE_OFF)
    }
}
