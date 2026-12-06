package com.camsure.profiler.control

import android.hardware.camera2.CaptureRequest
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

enum class WhiteBalanceMode(
    val id: String,
    val label: String,
    val shortLabel: String,
    val camera2Mode: Int
) {
    AUTO("auto", "Auto", "AUTO", CaptureRequest.CONTROL_AWB_MODE_AUTO),
    INCANDESCENT("incandescent", "Bulbs", "BULB", CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT),
    FLUORESCENT("fluorescent", "Fluorescent", "FLUO", CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT),
    WARM_FLUORESCENT("warm_fluorescent", "Warm Fluo", "WFLUO", CaptureRequest.CONTROL_AWB_MODE_WARM_FLUORESCENT),
    DAYLIGHT("daylight", "Daylight", "DAY", CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT),
    CLOUDY("cloudy", "Cloudy", "CLDY", CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
    SHADE("shade", "Shade", "SHAD", CaptureRequest.CONTROL_AWB_MODE_SHADE),
    MANUAL("manual", "Kelvin", "K", CaptureRequest.CONTROL_AWB_MODE_OFF);

    companion object {
        fun fromId(id: String?): WhiteBalanceMode = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

data class WhiteBalanceCapability(
    val presets: List<WhiteBalanceMode>,
    val manualKelvin: Boolean,
    val awbLock: Boolean
) {
    val hasAny: Boolean get() = presets.size > 1 || manualKelvin || awbLock

    companion object {
        fun discover(
            availableAwbModes: IntArray,
            requestKeysPresent: Boolean,
            manualPostProcessing: Boolean,
            colorCorrectionKeysPresent: Boolean,
            awbLockAvailable: Boolean
        ): WhiteBalanceCapability {
            val presets = if (!requestKeysPresent) {
                emptyList()
            } else {
                WhiteBalanceMode.entries.filter {
                    it != WhiteBalanceMode.MANUAL && availableAwbModes.contains(it.camera2Mode)
                }
            }
            val manualKelvin = requestKeysPresent &&
                manualPostProcessing &&
                colorCorrectionKeysPresent &&
                availableAwbModes.contains(CaptureRequest.CONTROL_AWB_MODE_OFF)
            return WhiteBalanceCapability(
                presets = presets,
                manualKelvin = manualKelvin,
                awbLock = awbLockAvailable
            )
        }
    }
}

object WhiteBalance {
    const val MIN_KELVIN = 2500
    const val MAX_KELVIN = 8000
    const val STEP_KELVIN = 100
    const val DEFAULT_KELVIN = 4500

    fun snapKelvin(kelvin: Int): Int {
        val clamped = kelvin.coerceIn(MIN_KELVIN, MAX_KELVIN)
        val steps = ((clamped - MIN_KELVIN).toFloat() / STEP_KELVIN).roundToInt()
        return (MIN_KELVIN + steps * STEP_KELVIN).coerceIn(MIN_KELVIN, MAX_KELVIN)
    }

    /**
     * Converts target scene color temperature (Kelvin) into Camera2 RGGB sensor gains.
     * Warm bulbs (~2700K) need stronger blue gain to neutralize orange cast; cool shade (~7500K)
     * needs stronger red gain. Green channels stay at 1.0f.
     */
    fun kelvinToRggbGains(kelvin: Int): FloatArray {
        val temp = snapKelvin(kelvin) / 100.0
        val rIllum = if (temp <= 66.0) {
            255.0
        } else {
            (329.698727446 * (temp - 60.0).pow(-0.1332047592)).coerceIn(1.0, 255.0)
        }
        val gIllum = if (temp <= 66.0) {
            (99.4708025861 * ln(temp) - 161.1195681661).coerceIn(1.0, 255.0)
        } else {
            (288.1221695283 * (temp - 60.0).pow(-0.0755148492)).coerceIn(1.0, 255.0)
        }
        val bIllum = if (temp >= 66.0) {
            255.0
        } else if (temp <= 19.0) {
            1.0
        } else {
            (138.5177312231 * ln(temp - 10.0) - 305.0447927307).coerceIn(1.0, 255.0)
        }
        val rGain = (gIllum / rIllum).toFloat().coerceIn(0.5f, 4.0f)
        val bGain = (gIllum / bIllum).toFloat().coerceIn(0.5f, 4.0f)
        return floatArrayOf(rGain, 1.0f, 1.0f, bGain)
    }
}
