package com.camsure.profiler.control

enum class ExposureMode { AUTO, MANUAL }

fun validateExposure(value: CameraControlValues, capability: ExposureCapability?): CameraControlValues {
    if (value.exposureMode != ExposureMode.MANUAL || capability == null)
        return value.copy(exposureMode = ExposureMode.AUTO, iso = null, exposureTimeNs = null)
    return value.copy(iso = capability.iso(value.iso ?: capability.isoMin),
        exposureTimeNs = capability.time(value.exposureTimeNs ?: 16_666_667L))
}

/** AUTO retains remembered EV/lock, but never submits sensor overrides. */
data class ExposureRequest(val manual: Boolean, val iso: Int?, val timeNs: Long?,
                           val frameNs: Long?, val ev: Int, val aeLock: Boolean)

fun exposureRequest(value: CameraControlValues, capability: ExposureCapability?, framePeriodNs: Long): ExposureRequest {
    val safe = validateExposure(value, capability)
    val manual = safe.exposureMode == ExposureMode.MANUAL
    return ExposureRequest(manual, safe.iso, safe.exposureTimeNs, if (manual) framePeriodNs else null,
        if (manual) 0 else safe.exposure, !manual && safe.aeLock)
}

/** Pure range/transition logic. Sensor range and video-safe range remain distinct. */
data class ExposureCapability(val isoMin: Int, val isoMax: Int, val timeMinNs: Long, val timeMaxNs: Long) {
    fun iso(value: Int) = value.coerceIn(isoMin, isoMax)
    fun time(value: Long) = value.coerceIn(timeMinNs, timeMaxNs)
    companion object {
        fun discover(manualSensor: Boolean, aeOff: Boolean, requestKeys: Boolean,
                     isoMin: Int?, isoMax: Int?, timeMin: Long?, timeMax: Long?, framePeriod: Long): ExposureCapability? {
            if (!manualSensor || !aeOff || !requestKeys || isoMin == null || isoMax == null ||
                timeMin == null || timeMax == null || isoMin <= 0 || isoMax < isoMin || timeMin <= 0 ||
                timeMax < timeMin || framePeriod < timeMin) return null
            return ExposureCapability(isoMin, isoMax, timeMin, minOf(timeMax, framePeriod))
        }
    }
}

fun exposureTransition(value: CameraControlValues, mode: ExposureMode, capability: ExposureCapability?,
                       reportedIso: Int?, reportedTime: Long?): CameraControlValues {
    if (mode == ExposureMode.AUTO || capability == null)
        return value.copy(exposureMode = ExposureMode.AUTO, iso = null, exposureTimeNs = null)
    return value.copy(exposureMode = ExposureMode.MANUAL,
        iso = capability.iso(reportedIso?.takeIf { it > 0 } ?: capability.isoMin),
        exposureTimeNs = capability.time(reportedTime?.takeIf { it > 0 } ?: minOf(16_666_667L, capability.timeMaxNs)))
}

fun shutterLabel(ns: Long): String = if (ns < 1_000_000_000L)
    "1/${kotlin.math.round(1_000_000_000.0 / ns).toLong()} s" else
    String.format(java.util.Locale.US, "%.2f s", ns / 1_000_000_000.0)

fun exposureSliderValue(position: Int, minimum: Long, maximum: Long): Long =
    if (position <= 0) minimum else if (position >= 1000) maximum else kotlin.math.exp(kotlin.math.ln(minimum.toDouble()) + position / 1000.0 *
        kotlin.math.ln(maximum.toDouble() / minimum)).toLong().coerceIn(minimum, maximum)

fun exposureSliderPosition(value: Long, minimum: Long, maximum: Long): Int =
    if (minimum == maximum) 0 else (1000 * kotlin.math.ln(value.coerceIn(minimum, maximum).toDouble() / minimum) /
        kotlin.math.ln(maximum.toDouble() / minimum)).toInt().coerceIn(0, 1000)

private val CANONICAL_SHUTTER_NS = listOf(
    33_333_333L,
    20_000_000L,
    16_666_667L,
    10_000_000L,
    8_333_333L,
    4_000_000L,
    2_000_000L
)

fun shutterDetents(minNs: Long, maxNs: Long): List<Long> =
    CANONICAL_SHUTTER_NS.filter { it in minNs..maxNs }
