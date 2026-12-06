package com.camsure.profiler.phase3

import android.media.MediaFormat

enum class VideoCodecId(val mimeType: String, val rtpPayloadType: Int, val label: String) {
    H264(MediaFormat.MIMETYPE_VIDEO_AVC, 96, "H.264"),
    HEVC(MediaFormat.MIMETYPE_VIDEO_HEVC, 97, "HEVC")
}

enum class VideoCodecPreference(val id: String, val label: String) {
    AUTO("auto", "Auto (H.264 · HEVC for 4K / HDR)"),
    H264("h264", "H.264 (AVC)"),
    HEVC("hevc", "HEVC (H.265)");

    companion object {
        fun fromId(id: String?): VideoCodecPreference =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: AUTO
    }
}

enum class VideoDynamicRange(val id: String, val label: String) {
    SDR("sdr", "SDR (8-bit Rec. 709)"),
    HLG10("hlg10", "HDR (10-bit HLG)")
}

internal fun resolveEffectiveCodecAndRange(
    preference: VideoCodecPreference,
    width: Int,
    height: Int,
    hdrRequested: Boolean,
    phoneSupportsHevc: Boolean,
    phoneSupportsHlg10: Boolean,
    receiverSupportsHevc: Boolean
): Pair<VideoCodecId, VideoDynamicRange> {
    val canUseHevc = phoneSupportsHevc && receiverSupportsHevc
    if (hdrRequested && phoneSupportsHlg10 && canUseHevc) {
        return VideoCodecId.HEVC to VideoDynamicRange.HLG10
    }
    val codec = when (preference) {
        VideoCodecPreference.H264 -> VideoCodecId.H264
        VideoCodecPreference.HEVC -> if (canUseHevc) VideoCodecId.HEVC else VideoCodecId.H264
        VideoCodecPreference.AUTO ->
            if ((width > 1920 || height > 1080) && canUseHevc) VideoCodecId.HEVC else VideoCodecId.H264
    }
    return codec to VideoDynamicRange.SDR
}
