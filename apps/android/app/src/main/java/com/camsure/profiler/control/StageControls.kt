package com.camsure.profiler.control

import android.hardware.camera2.CaptureRequest

enum class AntiBandingMode(val id: String, val label: String, val camera2Mode: Int) {
    AUTO("auto", "Auto", CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO),
    HZ_50("50hz", "50 Hz", CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_50HZ),
    HZ_60("60hz", "60 Hz", CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_60HZ),
    OFF("off", "Off", CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_OFF);

    companion object {
        fun fromId(id: String?): AntiBandingMode = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

enum class StabilizationChoice(val id: String, val label: String, val enabled: Boolean?) {
    DEFAULT("default", "Camera default", null),
    ON("on", "On", true),
    OFF("off", "Off", false);

    companion object {
        fun fromId(id: String?): StabilizationChoice = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}
