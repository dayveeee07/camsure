package com.camsure.profiler.phase3

import kotlin.math.roundToLong

enum class BitratePreset(val bitrateBps: Int, val label: String) {
    AUTO(0, "Auto (8 Mbps at 1080p)"),
    MBPS_4(4_000_000, "4 Mbps (multi-cam Wi-Fi)"),
    MBPS_6(6_000_000, "6 Mbps"),
    MBPS_8(8_000_000, "8 Mbps"),
    MBPS_12(12_000_000, "12 Mbps"),
    MBPS_16(16_000_000, "16 Mbps (wired / studio)"),
    MBPS_20(20_000_000, "20 Mbps (4K HEVC)"),
    MBPS_28(28_000_000, "28 Mbps (4K)"),
    MBPS_35(35_000_000, "35 Mbps (4K wired)");

    companion object {
        fun fromBitrateBps(bitrateBps: Int): BitratePreset =
            entries.firstOrNull { it.bitrateBps == bitrateBps } ?: AUTO
    }
}

fun resolveBitrateBps(
    presetBps: Int,
    width: Int,
    height: Int,
    minSupportedBps: Int,
    maxSupportedBps: Int,
    codec: VideoCodecId = VideoCodecId.H264
): Int {
    val desired = if (presetBps <= 0) {
        var scaled = 8_000_000.0 * width * height / (1920.0 * 1080.0)
        if (codec == VideoCodecId.HEVC) scaled *= 0.70
        scaled
            .roundToLong()
            .toInt()
            .coerceAtLeast(1_500_000)
    } else {
        presetBps
    }
    return desired.coerceIn(minSupportedBps, maxSupportedBps)
}
