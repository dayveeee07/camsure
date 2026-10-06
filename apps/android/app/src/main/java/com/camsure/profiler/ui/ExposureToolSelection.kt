package com.camsure.profiler.ui

import com.camsure.profiler.control.ExposureMode

/** UI selection only; the existing controller owns all exposure transitions. */
internal fun selectExposureTool(tool: String, currentMode: ExposureMode?, manualSupported: Boolean,
                                changeMode: (ExposureMode) -> Unit): Boolean {
    val target = when (tool) {
        "ev" -> ExposureMode.AUTO
        "iso", "shutter" -> ExposureMode.MANUAL
        else -> return true
    }
    if (currentMode == null || (target == ExposureMode.MANUAL && !manualSupported)) return false
    if (target != currentMode) changeMode(target)
    return true
}
