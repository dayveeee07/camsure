package com.camsure.profiler.phase3

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import com.camsure.profiler.control.CameraReply
import com.camsure.profiler.control.CrewSnapshot
import com.camsure.profiler.phase4.AccessUnitSinkSnapshot
import com.camsure.profiler.phase4.CompletedAccessUnitSummary
import com.camsure.profiler.phase4.EncodedAccessUnitSink
import com.camsure.profiler.phase4.FixedReceiverEndpoint
import com.camsure.profiler.phase4.RtpH264Sender
import com.camsure.profiler.phase4.RtpH264TransportSnapshot
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToLong

data class CameraRoute(
    val cameraId: String,
    val physicalCameraId: String?,
    val characteristicsCameraId: String,
    val label: String,
    val focalLengthLabel: String? = null
) {
    override fun toString(): String = label
}

data class DirectModePlan(
    val width: Int,
    val height: Int,
    val encoderName: String,
    val widthAlignment: Int,
    val heightAlignment: Int,
    val bitrateMode: Int,
    val bitrateModeName: String,
    val bitrateBps: Int,
    val fpsRange: Range<Int>,
    val cameraAdvertises1080p: Boolean,
    val direct1080pSupported: Boolean,
    val diagnosticNotes: List<String>,
    val encoderAdvertisesExactMode: Boolean = true,
    val minBitrateBps: Int = 1_500_000,
    val maxBitrateBps: Int = bitrateBps,
    val encoderSupportsAlignedMode: Boolean = false,
    val codec: VideoCodecId = VideoCodecId.H264,
    val dynamicRange: VideoDynamicRange = VideoDynamicRange.SDR
)

internal fun alignedEncodeSize(
    width: Int,
    height: Int,
    widthAlignment: Int,
    heightAlignment: Int
): Pair<Int, Int>? {
    if (width <= 0 || height <= 0 || widthAlignment !in 1..64 || heightAlignment !in 1..64) return null
    val alignedW = ((width + widthAlignment - 1) / widthAlignment) * widthAlignment
    val alignedH = ((height + heightAlignment - 1) / heightAlignment) * heightAlignment
    if (alignedW == width && alignedH == height) return null
    return alignedW to alignedH
}

data class ExperimentSnapshot(
    val runMode: String = "timed_validation",
    val previewIncluded: Boolean = false,
    val state: String = "ready",
    val message: String = "Prepare camera routes before starting a run.",
    val deviceManufacturer: String = Build.MANUFACTURER.orEmpty(),
    val deviceModel: String = Build.MODEL.orEmpty(),
    val androidVersion: String = Build.VERSION.RELEASE.orEmpty(),
    val apiLevel: Int = Build.VERSION.SDK_INT,
    val buildId: String = Build.DISPLAY.orEmpty(),
    val appVersionName: String = "",
    val routeLabel: String? = null,
    val cameraId: String? = null,
    val physicalCameraId: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val encoderName: String? = null,
    val hardwareAccelerated: Boolean? = null,
    val encoderConfigurationSucceeded: Boolean? = null,
    val captureSessionConfigured: Boolean? = null,
    val encoderWidthAlignmentPixels: Int? = null,
    val encoderHeightAlignmentPixels: Int? = null,
    val cameraAdvertises1080p: Boolean? = null,
    val exactDirect1080pSupported: Boolean? = null,
    val requestedBitrateBps: Int? = null,
    val requestedBitrateMode: String? = null,
    val requestedFps: Int = 30,
    val cameraAeFpsRange: String? = null,
    val startedAt: String? = null,
    val finishedAt: String? = null,
    val durationSeconds: Double = 0.0,
    val captureFrames: Long = 0,
    val encodedFrames: Long = 0,
    val keyframes: Long = 0,
    val captureDroppedEstimate: Long = 0,
    val encodedDroppedEstimate: Long = 0,
    val captureFailureCount: Long = 0,
    val captureFailureSamples: List<String> = emptyList(),
    val nonMonotonicCaptureTimestamps: Long = 0,
    val nonMonotonicEncodedTimestamps: Long = 0,
    val captureFps: Double? = null,
    val encodedFps: Double? = null,
    val measuredBitrateBps: Long? = null,
    val averageKeyframeIntervalSeconds: Double? = null,
    val captureFirstTimestampNs: Long? = null,
    val captureLastTimestampNs: Long? = null,
    val encodedFirstPresentationTimeUs: Long? = null,
    val encodedLastPresentationTimeUs: Long? = null,
    val captureTimestampSamplesNs: List<Long> = emptyList(),
    val encodedPresentationTimeSamplesUs: List<Long> = emptyList(),
    val encoderOutputFormat: String? = null,
    val outputWidth: Int? = null,
    val outputHeight: Int? = null,
    val visibleCrop: String? = null,
    val outputProfile: Int? = null,
    val outputLevel: Int? = null,
    val endOfStreamSeen: Boolean? = null,
    val appFrameQueueDepth: Int = 0,
    val codecInternalQueueDepth: String = "unavailable through the public MediaCodec API",
    val processCpuPercent: Double? = null,
    val processCpuAveragePercent: Double? = null,
    val processCpuPeakPercent: Double? = null,
    val thermalStatusStart: String? = null,
    val thermalStatusEnd: String? = null,
    val batteryPercentStart: Int? = null,
    val batteryPercentEnd: Int? = null,
    val batteryTemperatureCStart: Double? = null,
    val batteryTemperatureCEnd: Double? = null,
    val chargingStart: Boolean? = null,
    val chargingEnd: Boolean? = null,
    val transport: RtpH264TransportSnapshot? = null,
    val audioReport: String = "Microphone off",
    val timestampCaveat: String =
        "Camera sensor timestamps and encoder presentation timestamps are recorded separately; no latency subtraction is made because the device timestamp bases have not been qualified.",
    val pathDescription: String =
        "Camera2 writes directly to the MediaCodec input Surface. No ImageReader, CPU pixel copy, or application frame queue is used.",
    val error: String? = null,
    val linkFailed: Boolean = false,
    val planNotes: List<String> = emptyList(),
    val sensorSensitivityIso: Int? = null,
    val requestedZoomRatio: Float? = null,
    val reportedZoomRatio: Float? = null,
    val reportedZoomCrop: String? = null,
    val requestedControls: com.camsure.profiler.control.CameraControlValues? = null,
    val reportedControls: String? = null,
    val controlInputCount: Long = 0,
    val controlSubmissionCount: Long = 0,
    val controlFailureCount: Long = 0,
    val controlSubmissionMaxNs: Long = 0,
    val submittedExposure: String? = null,
    val exposureCapability: String? = null,
    val controlError: String? = null,
    val sensorExposureTimeNs: Long? = null,
    val appliedNoiseReductionMode: Int? = null,
    val appliedEdgeMode: Int? = null,
    val activeTargetBitrateBps: Int? = null,
    val abrAdjustments: Long = 0L,
    val videoCodec: String = VideoCodecId.H264.label,
    val dynamicRange: String = VideoDynamicRange.SDR.label
) {
    val isTerminal: Boolean
        get() = state == "completed" || state == "stopped" || state == "failed"
}

object CameraEncoderExperimentDiscovery {
    private const val H264_MIME = MediaFormat.MIMETYPE_VIDEO_AVC
    private const val TARGET_FPS = 30
    private const val MAX_WIDTH = 1920
    private const val MAX_HEIGHT = 1080

    private fun focalLengthLabel(info: CameraCharacteristics): String? {
        val lengths = info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.filter { it.isFinite() && it > 0f }?.distinct()?.sorted().orEmpty()
        if (lengths.isEmpty()) return null
        fun number(value: Float) = String.format(java.util.Locale.US, "%.2f", value)
            .trimEnd('0').trimEnd('.')
        return if (lengths.size == 1) "${number(lengths.first())}mm"
            else "${number(lengths.first())}–${number(lengths.last())}mm"
    }

    fun discoverRoutes(context: Context): List<CameraRoute> {
        val manager = context.getSystemService(CameraManager::class.java)
            ?: throw IllegalStateException("Camera service is unavailable.")
        val routes = mutableListOf<CameraRoute>()
        manager.cameraIdList.forEach { id ->
            val characteristics = manager.getCameraCharacteristics(id)
            val facing = characteristics.get(CameraCharacteristics.LENS_FACING)
            val facingLabel = when (facing) {
                CameraCharacteristics.LENS_FACING_BACK -> "rear"
                CameraCharacteristics.LENS_FACING_FRONT -> "front"
                CameraCharacteristics.LENS_FACING_EXTERNAL -> "external"
                else -> "unknown-facing"
            }
            val logical = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                    ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true
            routes += CameraRoute(
                cameraId = id,
                physicalCameraId = null,
                characteristicsCameraId = id,
                label = "Camera " + id + " · " + facingLabel +
                    if (logical) " · logical route" else " · standalone route",
                focalLengthLabel = focalLengthLabel(characteristics)
            )
            if (logical && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                characteristics.physicalCameraIds.sorted().forEach { physicalId ->
                    routes += CameraRoute(
                        cameraId = id,
                        physicalCameraId = physicalId,
                        characteristicsCameraId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) physicalId else id,
                        label = "Camera " + id + " · physical output " + physicalId,
                        // API 28 cannot query this physical lens's characteristics separately.
                        focalLengthLabel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                            try { focalLengthLabel(manager.getCameraCharacteristics(physicalId)) }
                            catch (_: Exception) { null } else null
                    )
                }
            }
        }
        return routes.sortedWith(
            compareBy<CameraRoute> { route ->
                val facing = manager.getCameraCharacteristics(route.characteristicsCameraId)
                    .get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) 0 else 1
            }.thenBy { it.cameraId }.thenBy { it.physicalCameraId ?: "" }
        )
    }

    fun supportsCodec(codec: VideoCodecId): Boolean = hardwareEncoders(codec).isNotEmpty()

    fun supportsHlg10(context: Context, route: CameraRoute): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val manager = context.getSystemService(CameraManager::class.java) ?: return false
        val characteristics = try {
            manager.getCameraCharacteristics(route.characteristicsCameraId)
        } catch (_: Exception) {
            return false
        }
        val profiles = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
            ?: return false
        val hlgProfile = android.hardware.camera2.params.DynamicRangeProfiles.HLG10
        if (hlgProfile !in profiles.supportedProfiles) return false
        val constraints = profiles.getProfileCaptureRequestConstraints(hlgProfile)
        val previewConcurrent = constraints.isEmpty() ||
            android.hardware.camera2.params.DynamicRangeProfiles.STANDARD in constraints
        if (!previewConcurrent) return false
        return hardwareEncoders(VideoCodecId.HEVC).any { encoderSupportsMain10(it) }
    }

    private fun encoderSupportsMain10(info: MediaCodecInfo): Boolean = try {
        info.getCapabilitiesForType(VideoCodecId.HEVC.mimeType).profileLevels.any {
            it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10
        }
    } catch (_: Exception) {
        false
    }

    fun discoverDirectModes(
        context: Context,
        route: CameraRoute,
        include4k: Boolean = true,
        trial1080: Boolean = false,
        bitratePresetBps: Int = 0,
        codec: VideoCodecId = VideoCodecId.H264,
        dynamicRange: VideoDynamicRange = VideoDynamicRange.SDR
    ): List<DirectModePlan> {
        val manager = context.getSystemService(CameraManager::class.java)
            ?: throw IllegalStateException("Camera service is unavailable.")
        val characteristics = manager.getCameraCharacteristics(route.characteristicsCameraId)
        val streamMap = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return emptyList()
        val sizes = streamMap.getOutputSizes(MediaCodec::class.java)
            ?.filter { it.width <= (if (include4k) 3840 else MAX_WIDTH) && it.height <= (if (include4k) 2160 else MAX_HEIGHT) }
            ?.filter { it.width.toLong() * 9L == it.height.toLong() * 16L }
            ?.distinctBy { it.width to it.height }
            .orEmpty()
        val fpsRange = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.filter { it.lower <= TARGET_FPS && it.upper >= TARGET_FPS }
            ?.minWithOrNull(compareBy<Range<Int>> { it.upper - it.lower }.thenBy { it.lower })
            ?: return emptyList()

        val allCodecEncoders = hardwareEncoders(codec)
        val encoders = if (codec == VideoCodecId.HEVC && dynamicRange == VideoDynamicRange.HLG10) {
            allCodecEncoders.filter(::encoderSupportsMain10)
        } else {
            allCodecEncoders
        }
        val plans = mutableListOf<DirectModePlan>()
        val cameraAdvertises1080 = sizes.any { it.width == 1920 && it.height == 1080 }
        encoders.forEach { info ->
            val codecCapabilities = try {
                info.getCapabilitiesForType(codec.mimeType)
            } catch (_: Exception) {
                null
            } ?: return@forEach
            val video = codecCapabilities.videoCapabilities ?: return@forEach
            val encoderCapabilities = codecCapabilities.encoderCapabilities ?: return@forEach
            val bitrateMode = when {
                encoderCapabilities.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR) ->
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                encoderCapabilities.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) ->
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
                else -> return@forEach
            }
            sizes.forEach sizeLoop@ { size ->
                val minDuration = try {
                    streamMap.getOutputMinFrameDuration(MediaCodec::class.java, size)
                } catch (_: Exception) {
                    0L
                }
                if (minDuration > 0L && minDuration > 1_000_000_000L / TARGET_FPS) return@sizeLoop
                val supported = try {
                    video.areSizeAndRateSupported(size.width, size.height, TARGET_FPS.toDouble())
                } catch (_: Exception) {
                    false
                }
                val alignedSupported = if (supported) {
                    false
                } else {
                    alignedEncodeSize(size.width, size.height, video.widthAlignment, video.heightAlignment)
                        ?.let { (aw, ah) ->
                            try {
                                video.areSizeAndRateSupported(aw, ah, TARGET_FPS.toDouble())
                            } catch (_: Exception) {
                                false
                            }
                        } ?: false
                }
                if (supported || alignedSupported || (trial1080 && size.width == 1920 && size.height == 1080)) {
                    val bitrateBps = resolveBitrateBps(
                        presetBps = bitratePresetBps,
                        width = size.width,
                        height = size.height,
                        minSupportedBps = video.bitrateRange.lower,
                        maxSupportedBps = video.bitrateRange.upper,
                        codec = codec
                    )
                    plans += DirectModePlan(
                        width = size.width,
                        height = size.height,
                        encoderName = info.name,
                        widthAlignment = video.widthAlignment,
                        heightAlignment = video.heightAlignment,
                        bitrateMode = bitrateMode,
                        bitrateModeName = if (bitrateMode == MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR) "VBR" else "CBR",
                        bitrateBps = bitrateBps,
                        fpsRange = fpsRange,
                        cameraAdvertises1080p = cameraAdvertises1080,
                        direct1080pSupported = false,
                        diagnosticNotes = emptyList(),
                        encoderAdvertisesExactMode = supported,
                        minBitrateBps = video.bitrateRange.lower,
                        maxBitrateBps = video.bitrateRange.upper,
                        encoderSupportsAlignedMode = alignedSupported,
                        codec = codec,
                        dynamicRange = dynamicRange
                    )
                }
            }
        }

        val anyDirect1080 = plans.any {
            it.width == 1920 && it.height == 1080 && (it.encoderAdvertisesExactMode || it.encoderSupportsAlignedMode)
        }
        val alignmentNotes = mutableListOf<String>()
        if (trial1080) alignmentNotes += "Explicit 1080p configuration trial: try real 1920×1080@30 despite encoder metadata rejection. No padding, scaling or crop workaround is applied. Configuration/session/output are unverified until runtime; failure does not silently fall back to 720p."
        if (include4k) {
            val advertised = streamMap.getOutputSizes(MediaCodec::class.java).orEmpty()
            listOf(android.util.Size(1920, 1080), android.util.Size(3840, 2160)).forEach { target ->
                val cameraSize = advertised.any { it == target }
                val duration = if (cameraSize) try { streamMap.getOutputMinFrameDuration(MediaCodec::class.java, target) } catch (_: Exception) { 0L } else 0L
                alignmentNotes += "Resolution probe ${target}@30 (${codec.label} ${dynamicRange.label}): camera output advertised=$cameraSize; minimum frame duration=$duration ns (0 means unknown)."
                encoders.forEach { info ->
                    try {
                        val video = info.getCapabilitiesForType(codec.mimeType).videoCapabilities
                            ?: throw IllegalStateException("No video capabilities")
                        alignmentNotes += "${info.name}: ${target}@30 supported=${video.areSizeAndRateSupported(target.width, target.height, 30.0)}; alignment=${video.widthAlignment}×${video.heightAlignment}."
                    } catch (error: Exception) {
                        alignmentNotes += "${info.name}: ${target}@30 query failed: ${error.javaClass.simpleName}."
                    }
                }
            }
        }
        if (cameraAdvertises1080 && !anyDirect1080) {
            val details = encoders.mapNotNull { info ->
                val video = try {
                    info.getCapabilitiesForType(codec.mimeType).videoCapabilities
                } catch (_: Exception) {
                    null
                } ?: return@mapNotNull null
                val widthFits = 1920 % video.widthAlignment == 0
                val heightFits = 1080 % video.heightAlignment == 0
                if (!widthFits || !heightFits) {
                    info.name + " reports " + video.widthAlignment + "×" +
                        video.heightAlignment + " alignment; 1920×1080 fails " +
                        (if (!widthFits) "width" else "height") + " alignment."
                } else null
            }.distinct()
            alignmentNotes += "Camera advertises 1920×1080, but no non-alias hardware ${codec.label} encoder reports the exact 1920×1080@30 direct mode as supported."
            alignmentNotes += if (details.isNotEmpty()) details.joinToString(" ") else
                "The exact-size rejection is not explained by the reported alignment fields alone."
            alignmentNotes += "An aligned 1920×1088 backing surface with a visible 1080-line crop or another GPU path has not been attempted."
        }
        return plans
            .sortedWith(
                compareByDescending<DirectModePlan> { it.width.toLong() * it.height }
                    .thenByDescending { it.encoderAdvertisesExactMode }
                    .thenBy { it.encoderName }
            )
            .map { it.copy(direct1080pSupported = anyDirect1080, diagnosticNotes = alignmentNotes) }
    }

    fun noDirectModeNotes(context: Context, route: CameraRoute): List<String> {
        val manager = context.getSystemService(CameraManager::class.java)
            ?: return listOf("Camera service is unavailable.")
        val characteristics = manager.getCameraCharacteristics(route.characteristicsCameraId)
        val has1080 = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(MediaCodec::class.java)
            ?.any { it.width == 1920 && it.height == 1080 } == true
        return buildList {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                add("The platform cannot reliably classify hardware acceleration before API 29; no hardware-only run was selected.")
            }
            if (has1080) {
                add("Camera advertises 1920×1080, but no exact Camera2 + hardware H.264 30 fps pair was found for this route.")
                add("A padded 1920×1088 backing surface and GPU crop/conversion path have not been attempted.")
            }
            if (isEmpty()) add("No exact camera output and hardware H.264 encoder mode at 30 fps was found for this route.")
        }
    }

    private fun hardwareEncoders(codec: VideoCodecId): List<MediaCodecInfo> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
        return MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .asSequence()
            .filter { it.isEncoder && codec.mimeType in it.supportedTypes }
            .filter { it.isHardwareAccelerated && !it.isSoftwareOnly && !it.isAlias }
            .toList()
    }
}

class CameraToEncoderExperiment(
    context: Context,
    private val route: CameraRoute,
    private val plan: DirectModePlan,
    private val onSnapshot: (ExperimentSnapshot) -> Unit,
    private val receiverEndpoint: FixedReceiverEndpoint? = null,
    private val wirelessSlot: com.camsure.profiler.phase4.WirelessSlotIdentity? = null,
    private val usbLink: com.camsure.profiler.phase4.UsbNetworkLink? = null,
    private val previewSurface: Surface? = null,
    private val previewOnly: Boolean = false,
    private val continuous: Boolean = false,
    private val microphoneInputId: Int? = null,
    private val microphoneInitiallyMuted: Boolean = false,
    private val microphoneMusicMode: Boolean = false,
    private val microphoneCodecPreference: com.camsure.profiler.audio.AudioCodecPreference = com.camsure.profiler.audio.AudioCodecPreference.AUTO,
    private val microphoneStereo: Boolean = false,
    private val receiverSupportsOpus: Boolean = false,
    private val adaptiveBitrateEnabled: Boolean = true,
    initialZoom: Float = 1f,
    initialControls: com.camsure.profiler.control.CameraControlValues = com.camsure.profiler.control.CameraControlValues(),
    private val onTallyChanged: (Int) -> Unit = {},
    private val onIdentify: (String) -> Unit = {},
    private val onCrewChanged: (CrewSnapshot) -> Unit = {},
    private val availableLenses: List<com.camsure.profiler.control.RemoteLensOption> = emptyList(),
    private val screenSaverLevel: () -> Int = { 0 },
    private val onRemoteControlsChanged: () -> Unit = {},
    private val onRemoteScreenSaver: (Int) -> Unit = {},
    private val onRemoteLensSwitch: (String) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val cameraManager = appContext.getSystemService(CameraManager::class.java)
        ?: throw IllegalStateException("Camera service is unavailable.")
    private val worker = HandlerThread("camsure-phase3-camera-encoder").apply { start() }
    private val handler = Handler(worker.looper)
    private val mainHandler = Handler(android.os.Looper.getMainLooper())
    private val terminal = AtomicBoolean(false)
    private var codec: MediaCodec? = null
    private var streamSender: RtpH264Sender? = null
    private var abrController: AdaptiveBitrateController? = null
    private var abrPrevNacks = 0L
    private var abrPrevKf = 0L
    private var abrPrevSlowSends = 0L
    private var abrPrevQueueDrops = 0L
    private var abrAdjustmentCount = 0L
    @Volatile private var remoteZoom: com.camsure.profiler.control.RemoteZoomClient? = null
    fun sendCrewReply(expected: CrewSnapshot, reply: CameraReply): Boolean =
        remoteZoom?.sendCrewReply(expected, reply) == true

    @Volatile private var cachedHealth = com.camsure.profiler.control.PhoneHealthTelemetry()
    @Volatile private var microphone: com.camsure.profiler.audio.MicrophoneStream? = null
    private var microphoneAttempted = false
    @Volatile private var microphoneMuted = microphoneInitiallyMuted
    private val audioClockSamples = java.util.ArrayDeque<Long>()
    private val audioEncoderSamples = java.util.ArrayDeque<Long>()
    private var audioClockMatches = 0
    private var audioClockChecks = 0
    @Volatile private var microphoneStatus = "Microphone off"
    @Volatile private var microphoneUnavailable = false
    fun audioReport(): String = microphone?.report() ?: microphoneStatus
    fun operatorMicrophoneStatus(): String = microphone?.operatorStatus() ?: when {
        microphoneInputId == null -> "Mic off"
        receiverEndpoint == null -> "Microphone audio is sent when connected to OBS."
        microphoneUnavailable -> "Microphone unavailable. See Diagnostics."
        else -> "Preparing microphone..."
    }
    fun muteMicrophone(muted: Boolean) { microphoneMuted = muted; microphone?.muted = muted }
    fun audioMeter(): Pair<Float, Boolean>? = microphone?.meterReading()
    private var accessUnitSink: EncodedAccessUnitSink? = null
    private var inputSurface: Surface? = null
    private var camera: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var repeatingBuilder: CaptureRequest.Builder? = null
    val controls = com.camsure.profiler.control.CameraControls(
        if (route.physicalCameraId == null) try { characteristicsForRoute() } catch (_: Exception) { null } else null, initialControls, 1_000_000_000L / plan.fpsRange.upper)
    private var lastFocusResult: TotalCaptureResult? = null
    private val clearTapFocus = Runnable {
        val builder = repeatingBuilder ?: return@Runnable
        val session = captureSession ?: return@Runnable
        if (terminal.get() || isStopping) return@Runnable
        try {
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, null)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
            try { session.capture(builder.build(), captureCallback, handler) } finally {
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            }
            session.setRepeatingRequest(builder.build(), captureCallback, handler)
        } catch (error: Exception) {
            Log.w(TAG, "Could not restore normal autofocus after tap focus", error)
        }
    }

    fun focusAtPreview(point: com.camsure.profiler.PreviewGeometry.Point, width: Int, height: Int, onSubmitted: () -> Unit) {
        if (!controls.tapFocus) return
        handler.post {
            val builder = repeatingBuilder ?: return@post
            val session = captureSession ?: return@post
            val result = lastFocusResult ?: return@post
            val requested = controls.requested
            if (terminal.get() || isStopping || requested.focusLocked || requested.focusDistance != null) return@post
            if (Build.VERSION.SDK_INT >= 31) {
                val rotation = result.get(CaptureResult.SCALER_ROTATE_AND_CROP)
                if (rotation != null && rotation != CaptureResult.SCALER_ROTATE_AND_CROP_NONE) return@post
            }
            try {
                val info = characteristicsForRoute()
                val active = if (Build.VERSION.SDK_INT >= 28 &&
                    result.get(CaptureResult.DISTORTION_CORRECTION_MODE) == CaptureResult.DISTORTION_CORRECTION_MODE_OFF) {
                    info.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
                } else info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                val crop = result.get(CaptureResult.SCALER_CROP_REGION) ?: active ?: return@post
                if (crop.isEmpty) return@post
                val region = com.camsure.profiler.PreviewGeometry.focusRegion(point, crop.left, crop.top,
                    crop.width(), crop.height(), width, height)
                val metering = android.hardware.camera2.params.MeteringRectangle(
                    region.left, region.top, region.width, region.height,
                    android.hardware.camera2.params.MeteringRectangle.METERING_WEIGHT_MAX)

                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
                session.capture(builder.build(), captureCallback, handler)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(metering))
                session.setRepeatingRequest(builder.build(), captureCallback, handler)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                session.capture(builder.build(), captureCallback, handler)
                mainHandler.post { onSubmitted() }
            } catch (error: Exception) {
                Log.w(TAG, "Tap-to-focus request rejected", error)
            } finally {
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                handler.removeCallbacks(clearTapFocus)
                handler.postDelayed(clearTapFocus, 1_500)
            }
        }
    }
    private val controlUpdatePending = AtomicBoolean(false)
    private var submittedControls = controls.requested
    private val controlInputs = java.util.concurrent.atomic.AtomicLong(0L)
    private var controlSubmissions = 0L
    private var controlFailures = 0L
    private var controlSubmissionMaxNs = 0L
    private val controlUpdate = Runnable {
        controlUpdatePending.set(false)
        val builder = repeatingBuilder
        val session = captureSession
        if (!terminal.get() && !isStopping && builder != null && session != null) {
            val value = controls.requested
            val submissionStarted = SystemClock.elapsedRealtimeNanos()
            try {
                val focusChanged = value.focusDistance != submittedControls.focusDistance ||
                    value.focusLocked != submittedControls.focusLocked
                if (focusChanged && controls.autofocus) {
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
                    session.capture(builder.build(), captureCallback, handler)
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                }
                if (focusChanged && controls.tapFocus) {
                    handler.removeCallbacks(clearTapFocus)
                    builder.set(CaptureRequest.CONTROL_AF_REGIONS, null)
                }
                controls.apply(builder, value)
                session.setRepeatingRequest(builder.build(), captureCallback, handler)
                if (focusChanged && value.focusLocked) {
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                    session.capture(builder.build(), captureCallback, handler)
                }
                controlSubmissions++
                controlSubmissionMaxNs = maxOf(controlSubmissionMaxNs, SystemClock.elapsedRealtimeNanos() - submissionStarted)
                submittedControls = value
                controls.error = null
            } catch (error: Exception) {
                controlFailures++
                controls.error = "Camera control rejected: ${error.message}"
                Log.w(TAG, "Camera control request rejected", error)
                runCatching { controls.apply(builder, submittedControls) }
                    .onFailure { Log.w(TAG, "Camera control builder restore failed", it) }
            } finally {
                if (controls.autofocus) builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            }
        }
    }
    fun setCameraControls(value: com.camsure.profiler.control.CameraControlValues) {
        if (terminal.get() || isStopping) return
        controls.request(value)
        controlInputs.incrementAndGet()
        if (controlUpdatePending.compareAndSet(false, true)) handler.postDelayed(controlUpdate, 50)
    }
    // Physical-output routes require separate per-physical request qualification.
    val zoomRange: android.util.Range<Float>? = try {
        val info = characteristicsForRoute()
        if (route.physicalCameraId != null) null
        else if (Build.VERSION.SDK_INT >= 30 &&
            info.availableCaptureRequestKeys?.contains(CaptureRequest.CONTROL_ZOOM_RATIO) == true &&
            info.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) != null) {
            info.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        } else if (info.availableCaptureRequestKeys?.contains(CaptureRequest.SCALER_CROP_REGION) == true &&
            info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) != null) {
            info.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)?.takeIf { it > 1f }
                ?.let { android.util.Range(1f, it) }
        } else null
    } catch (_: Exception) { null }
    @Volatile var zoom: Float = zoomRange?.clamp(initialZoom) ?: 1f
        private set
    @Volatile var zoomError: String? = null
        private set
    @Volatile private var submittedZoom = zoom
    private val zoomUpdatePending = AtomicBoolean(false)
    private val smoothZoomController = com.camsure.profiler.control.SmoothZoomController()
    private val smoothZoomTick: Runnable = object : Runnable {
        override fun run() {
            if (!smoothZoomController.isActive || terminal.get() || isStopping) return
            val range = zoomRange ?: return
            val builder = repeatingBuilder ?: return
            val session = captureSession ?: return
            val (nextRaw, finished) = smoothZoomController.sample(System.nanoTime())
            val next = range.clamp(nextRaw)
            try {
                applyZoom(builder, next)
                session.setRepeatingRequest(builder.build(), captureCallback, handler)
                zoom = next
                submittedZoom = next
                zoomError = null
            } catch (error: Exception) {
                smoothZoomController.cancel()
                zoomError = "Zoom unavailable: ${error.message}"
                Log.w(TAG, "Smooth zoom step rejected", error)
                return
            }
            if (!finished && smoothZoomController.isActive) {
                handler.postDelayed(this, 16L)
            }
        }
    }
    private val zoomUpdate = Runnable {
        zoomUpdatePending.set(false)
        if (!terminal.get() && !isStopping) {
            val builder = repeatingBuilder
            val session = captureSession
            if (builder != null && session != null) {
                try {
                    val requested = zoom
                    applyZoom(builder, requested)
                    session.setRepeatingRequest(builder.build(), captureCallback, handler)
                    submittedZoom = requested
                    zoomError = null
                } catch (error: Exception) {
                    zoomError = "Zoom unavailable: ${error.message}"
                    Log.w(TAG, "Zoom request rejected", error)
                }
            }
        }
    }
    fun setZoom(value: Float) {
        if (!value.isFinite()) return
        smoothZoomController.cancel()
        handler.removeCallbacks(smoothZoomTick)
        zoom = zoomRange?.clamp(value) ?: return
        if (zoomUpdatePending.compareAndSet(false, true)) handler.postDelayed(zoomUpdate, 50)
    }
    private fun applyRemoteCommand(cmd: String, value: String, valid: () -> Boolean, reply: (Boolean) -> Unit) {
        handler.post {
            if (!valid() || terminal.get() || isStopping) { reply(false); return@post }
            when (cmd) {
                "screen_saver" -> {
                    val level = value.toIntOrNull()?.takeIf { it in 0..2 } ?: run { reply(false); return@post }
                    mainHandler.post { onRemoteScreenSaver(level) }
                    reply(true)
                }
                "lens_switch" -> {
                    if (availableLenses.none { it.key == value }) { reply(false); return@post }
                    mainHandler.post { onRemoteLensSwitch(value) }
                    reply(true)
                }
                "zoom_smooth" -> {
                    val range = zoomRange
                    val builder = repeatingBuilder
                    val session = captureSession
                    val parsed = com.camsure.profiler.control.parseSmoothZoomCommand(value)
                    if (range == null || builder == null || session == null || parsed == null) {
                        reply(false); return@post
                    }
                    val target = range.clamp(parsed.targetZoom)
                    handler.removeCallbacks(zoomUpdate)
                    zoomUpdatePending.set(false)
                    handler.removeCallbacks(smoothZoomTick)
                    smoothZoomController.cancel()
                    if (parsed.durationMs <= 0) {
                        try {
                            zoom = target
                            applyZoom(builder, target)
                            session.setRepeatingRequest(builder.build(), captureCallback, handler)
                            submittedZoom = target
                            zoomError = null
                            reply(true)
                        } catch (error: Exception) {
                            zoomError = "Zoom unavailable: ${error.message}"
                            reply(false)
                        }
                    } else {
                        smoothZoomController.start(zoom, target, System.nanoTime(), parsed.durationMs)
                        handler.post(smoothZoomTick)
                        reply(true)
                    }
                }
                else -> {
                    val updated = com.camsure.profiler.control.ControlProtocolV2.applyRemoteControlCommand(cmd, value, controls)
                        ?: run { reply(false); return@post }
                    setCameraControls(updated)
                    mainHandler.post { onRemoteControlsChanged() }
                    reply(true)
                }
            }
        }
    }

    private fun applyRemoteZoom(value: Float, valid: () -> Boolean, reply: (Boolean) -> Unit) {
        handler.post {
            val range = zoomRange
            val builder = repeatingBuilder
            val session = captureSession
            if (!valid() || terminal.get() || isStopping || range == null || builder == null || session == null ||
                !value.isFinite() || value < range.lower || value > range.upper) { reply(false); return@post }
            try {
                smoothZoomController.cancel()
                handler.removeCallbacks(smoothZoomTick)
                handler.removeCallbacks(zoomUpdate); zoomUpdatePending.set(false)
                zoom = value; applyZoom(builder, value)
                session.setRepeatingRequest(builder.build(), captureCallback, handler)
                submittedZoom = value; zoomError = null; reply(true)
            } catch (error: Exception) {
                zoomError = "Zoom unavailable: ${error.message}"; reply(false)
            }
        }
    }
    private fun applyZoom(builder: CaptureRequest.Builder, ratio: Float = zoom) {
        if (zoomRange == null) return
        val info = characteristicsForRoute()
        if (Build.VERSION.SDK_INT >= 30 &&
            info.availableCaptureRequestKeys?.contains(CaptureRequest.CONTROL_ZOOM_RATIO) == true &&
            info.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) != null) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, ratio)
        } else {
            val active = info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
            val width = (active.width() / ratio).toInt().coerceIn(1, active.width())
            val height = (active.height() / ratio).toInt().coerceIn(1, active.height())
            val left = active.left + (active.width() - width) / 2
            val top = active.top + (active.height() - height) / 2
            builder.set(CaptureRequest.SCALER_CROP_REGION, android.graphics.Rect(left, top, left + width, top + height))
        }
    }
    private var runStartedAtNs = 0L
    private var runStartedAtEpochMs = 0L
    private var cpuSampleMs = 0L
    private var elapsedSampleNs = 0L
    private var cpuPercentSum = 0.0
    private var cpuSampleCount = 0L
    private var cpuPercentPeak = 0.0
    private var captureFrames = 0L
    private var encodedFrames = 0L
    private var keyframes = 0L
    private var captureDropped = 0L
    private var encodedDropped = 0L
    private var captureFailureCount = 0L
    private val captureFailureSamples = ArrayList<String>()
    private var nonMonotonicCapture = 0L
    private var nonMonotonicEncoded = 0L
    private var encodedBytes = 0L
    private var lastCaptureTimestampNs: Long? = null
    private var lastEncodedPtsUs: Long? = null
    private var lastKeyframePtsUs: Long? = null
    private val captureSamples = ArrayList<Long>()
    private val encodedSamples = ArrayList<Long>()
    private val keyframeIntervalsUs = ArrayList<Long>()
    private var outputFormat: String? = null
    private var outputWidth: Int? = null
    private var outputHeight: Int? = null
    private var visibleCrop: String? = null
    private var outputProfile: Int? = null
    private var outputLevel: Int? = null
    private var eosSeen = false
    private var encoderReady = false
    private var captureSessionReady = false
    private var thermalAtStart: String? = null
    private var batteryAtStart = BatteryReading(null, null, null)
    private var cpuPercent: Double? = null
    private var currentState = "preparing"
    private var currentMessage = "Creating hardware encoder input surface…"
    private var currentError: String? = null
    private var linkFailed = false
    private val runDurationMinutes = if (receiverEndpoint == null) 5 else 10
    private val completedRunReason = "The " + runDurationMinutes + "-minute run completed."
    private var stopReason = completedRunReason
    private var isStopping = false

    @Volatile
    private var latestSnapshot = ExperimentSnapshot(
        runMode = if (previewOnly) "preview" else if (continuous) "continuous" else "timed_validation",
        previewIncluded = previewSurface != null,
        state = "preparing",
        message = "Preparing " + route.label + " for " + plan.width + "×" + plan.height + "@30.",
        appVersionName = com.camsure.profiler.BuildConfig.VERSION_NAME,
        routeLabel = route.label,
        cameraId = route.cameraId,
        physicalCameraId = route.physicalCameraId,
        width = plan.width,
        height = plan.height,
        encoderName = plan.encoderName,
        hardwareAccelerated = true,
        requestedBitrateBps = plan.bitrateBps,
        encoderWidthAlignmentPixels = plan.widthAlignment,
        encoderHeightAlignmentPixels = plan.heightAlignment,
        cameraAdvertises1080p = plan.cameraAdvertises1080p,
        exactDirect1080pSupported = plan.direct1080pSupported,
        requestedBitrateMode = plan.bitrateModeName,
        cameraAeFpsRange = plan.fpsRange.lower.toString() + "–" + plan.fpsRange.upper,
        planNotes = plan.diagnosticNotes,
        videoCodec = plan.codec.label,
        dynamicRange = plan.dynamicRange.label
    )

    fun start() {
        handler.post { configureCodecAndOpenCamera() }
    }

    fun current(): ExperimentSnapshot = latestSnapshot

    fun stopByUser() {
        requestStop("Stopped by user.")
    }

    fun stopForBackground() {
        requestStop("Stopped because the app left the foreground.")
    }

    fun stopForLinkLoss() {
        handler.post { failLink("Connection lost. Check the selected link.") }
    }

    private fun failLink(message: String) {
        if (terminal.get() || currentState == "stopping") return
        linkFailed = true
        fail(message, null)
    }

    private fun requestStop(reason: String) {
        handler.post {
            if (terminal.get() || isStopping) return@post
            stopReason = reason
            beginStop(completed = false)
        }
    }

    private fun requestSyncFrame() {
        if (terminal.get() || isStopping || !encoderReady) return
        try {
            codec?.setParameters(Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            })
        } catch (error: IllegalStateException) {
            Log.w(TAG, "Sync frame request ignored: " + error.message)
        }
    }

    private fun configureCodecAndOpenCamera() {
        if (terminal.get()) return
        try {
            if (receiverEndpoint != null) {
                val sender = RtpH264Sender(
                    endpoint = receiverEndpoint,
                    usbLink = usbLink,
                    width = plan.width,
                    height = plan.height,
                    wirelessSlot = wirelessSlot,
                    onKeyframeRequested = { handler.post { requestSyncFrame() } },
                    codec = plan.codec
                ) { message ->
                    handler.post { failLink(message) }
                }
                streamSender = sender
                if (adaptiveBitrateEnabled && usbLink == null && !previewOnly) {
                    abrController = AdaptiveBitrateController(plan.bitrateBps, plan.minBitrateBps, plan.maxBitrateBps)
                }
                accessUnitSink = EncodedAccessUnitSink(
                    queue = sender.queue,
                    onCodecConfiguration = sender::setCodecConfiguration,
                    onAccessUnitCompleted = ::recordCompletedAccessUnit,
                    codec = plan.codec
                )
                latestSnapshot = latestSnapshot.copy(
                    pathDescription = "Camera2 writes directly to the MediaCodec input Surface. The RTP path copies only compressed ${plan.codec.label} (${plan.dynamicRange.label}) access units into a pooled, bounded sender queue; it does not copy raw pixels or wait for network I/O.",
                    timestampCaveat = "MediaCodec PTS stays the source of truth. RTP uses a per-stream 90 kHz mapping; the prototype also carries exact source PTS in an RFC 8285 extension for receiver comparison."
                )
            }
            if (!previewOnly) {
                val created = MediaCodec.createByCodecName(plan.encoderName)
                codec = created
                created.setCallback(encoderCallback, handler)
                fun baseFormat(): MediaFormat = MediaFormat.createVideoFormat(plan.codec.mimeType, plan.width, plan.height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, plan.bitrateBps)
                    setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setInteger(MediaFormat.KEY_BITRATE_MODE, plan.bitrateMode)
                    if (plan.codec == VideoCodecId.HEVC && plan.dynamicRange == VideoDynamicRange.HLG10) {
                        setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
                        setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                        setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
                        setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                    }
                }
                val lowLatencyFormat = baseFormat().apply {
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                    }
                }
                try {
                    created.configure(lowLatencyFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                } catch (hintError: Exception) {
                    if (hintError !is IllegalArgumentException && hintError !is MediaCodec.CodecException) throw hintError
                    Log.w(TAG, "Retrying encoder configure without optional low-latency hints: " + hintError.message)
                    created.configure(baseFormat(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }
                inputSurface = created.createInputSurface()
                created.start()
                encoderReady = true
                latestSnapshot = latestSnapshot.copy(encoderConfigurationSucceeded = true)
                Log.i(
                    TAG,
                    "Hardware encoder configured: " + plan.encoderName + " " +
                        plan.width + "×" + plan.height + "@30, bitrate=" +
                        plan.bitrateBps + ", mode=" + plan.bitrateModeName +
                        ", codec=" + plan.codec.label + ", range=" + plan.dynamicRange.label
                )
            }
            update("opening_camera", "Opening Camera2 camera " + route.cameraId + "…")
            if (appContext.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                fail("Camera permission was revoked before Camera2 could open.", null)
                return
            }
            cameraManager.openCamera(route.cameraId, cameraStateCallback, handler)
        } catch (error: Exception) {
            fail("Hardware encoder or camera setup failed: " + error.javaClass.simpleName + ": " + error.message, error)
        }
    }

    private val cameraStateCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(device: CameraDevice) {
            if (terminal.get() || isStopping) {
                device.close()
                return
            }
            camera = device
            configureCaptureSession(device)
        }

        override fun onDisconnected(device: CameraDevice) {
            device.close()
            camera = null
            fail("Camera2 disconnected during the encoder run.", null)
        }

        override fun onError(device: CameraDevice, error: Int) {
            device.close()
            camera = null
            fail("Camera2 failed with error " + error + ".", null)
        }
    }

    @Suppress("DEPRECATION")
    private fun configureCaptureSession(device: CameraDevice) {
        val surface = (if (previewOnly) previewSurface else inputSurface) ?: run {
            fail("MediaCodec did not provide an input Surface.", null)
            return
        }
        try {
            val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (terminal.get() || isStopping) {
                        session.close()
                        return
                    }
                    captureSession = session
                    captureSessionReady = true
                    latestSnapshot = latestSnapshot.copy(captureSessionConfigured = true)
                    try {
                        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                            addTarget(surface)
                            if (!previewOnly) previewSurface?.let { addTarget(it) }
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, plan.fpsRange)
                            val focusModes = characteristicsForRoute().get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                            if (focusModes?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) == true) {
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                            }
                        }
                        applyZoom(builder)
                        controls.apply(builder)
                        repeatingBuilder = builder
                        val request = builder.build()
                        runStartedAtNs = SystemClock.elapsedRealtimeNanos()
                        runStartedAtEpochMs = System.currentTimeMillis()
                        cpuSampleMs = Process.getElapsedCpuTime()
                        elapsedSampleNs = runStartedAtNs
                        thermalAtStart = currentThermalStatus()
                        batteryAtStart = readBattery()
                        refreshHealthTelemetry(batteryAtStart, 0f, plan.bitrateBps / 1000)
                        update("running", if (previewOnly) "Preview active." else if (continuous) "Continuous streaming active (${plan.codec.label} · ${plan.dynamicRange.label})." else "Running direct Camera2 → hardware ${plan.codec.label} for " + runDurationMinutes + " minutes.")
                        session.setRepeatingRequest(request, captureCallback, handler)
                        // Reacquire a requested focus lock in this new session rather than carrying old lens state.
                        if (controls.requested.focusLocked) {
                            submittedControls = submittedControls.copy(focusLocked = false)
                            setCameraControls(controls.requested)
                        }
                        submittedZoom = zoom
                        if (receiverEndpoint != null && streamSender != null) {
                            val identity = streamSender!!.streamIdentity
                            remoteZoom = com.camsure.profiler.control.RemoteZoomClient(
                                endpoint = receiverEndpoint,
                                link = usbLink,
                                ssrc = identity,
                                state = { type, requestId, nonce -> com.camsure.profiler.control.ZoomMessage(type, identity, requestId, nonce,
                                    zoomRange?.lower ?: 0f, zoomRange?.upper ?: 0f, zoom, submittedZoom,
                                    latestSnapshot.reportedZoomRatio ?: Float.NaN,
                                    if (zoomRange == null || zoomRange.upper <= zoomRange.lower) 1 else if (zoomError != null) 2 else 0) },
                                apply = ::applyRemoteZoom,
                                health = { cachedHealth },
                                onTallyChanged = { tally -> mainHandler.post { onTallyChanged(tally) } },
                                onIdentify = { name -> mainHandler.post { onIdentify(name) } },
                                onCrewChanged = { crew -> mainHandler.post { onCrewChanged(crew) } },
                                extraState = {
                                    com.camsure.profiler.control.ControlProtocolV2.controlFields(
                                        controls = controls,
                                        screenSaverLevel = screenSaverLevel(),
                                        currentRouteKey = "${route.cameraId}:${route.physicalCameraId.orEmpty()}",
                                        lensOptions = availableLenses
                                    )
                                },
                                applyCommand = ::applyRemoteCommand
                            )
                        }
                        Log.i(
                            TAG,
                            "Capture session started: cameraId=" + route.cameraId +
                                ", physicalCameraId=" + route.physicalCameraId +
                                ", route=" + route.label + ", AE FPS range=" + plan.fpsRange
                        )
                        com.camsure.profiler.session.CameraRunPolicy.deadlineMs(previewOnly, continuous, receiverEndpoint != null)
                            ?.let { handler.postDelayed(autoStop, it) }
                        handler.postDelayed(metricsTick, METRICS_INTERVAL_MS)
                    } catch (error: Exception) {
                        fail("Camera capture session could not start: " + error.javaClass.simpleName + ": " + error.message, error)
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    session.close()
                    fail("Camera2 rejected the camera-to-encoder capture session configuration.", null)
                }
            }
            val output = OutputConfiguration(surface).apply {
                // Encoder targets default to MONOTONIC, unlike REALTIME sensor
                // metadata and our BOOTTIME audio timestamps. Request the sensor
                // domain explicitly for audio; runtime matching still qualifies it.
                if (!previewOnly && microphoneInputId != null && Build.VERSION.SDK_INT >= 33) {
                    setTimestampBase(OutputConfiguration.TIMESTAMP_BASE_SENSOR)
                }
                if (!previewOnly && plan.dynamicRange == VideoDynamicRange.HLG10 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    setDynamicRangeProfile(android.hardware.camera2.params.DynamicRangeProfiles.HLG10)
                }
                if (route.physicalCameraId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    setPhysicalCameraId(route.physicalCameraId)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val executor = Executor { runnable -> handler.post(runnable) }
                val config = SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    listOf(output) + if (!previewOnly && previewSurface != null) listOf(OutputConfiguration(previewSurface).apply {
                        if (plan.dynamicRange == VideoDynamicRange.HLG10 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            setDynamicRangeProfile(android.hardware.camera2.params.DynamicRangeProfiles.STANDARD)
                        }
                        route.physicalCameraId?.let { setPhysicalCameraId(it) }
                    }) else emptyList(),
                    executor,
                    callback
                )
                device.createCaptureSession(config)
            } else {
                device.createCaptureSession(listOfNotNull(surface, if (!previewOnly) previewSurface else null), callback, handler)
            }
        } catch (error: Exception) {
            fail("Camera capture session configuration failed: " + error.javaClass.simpleName + ": " + error.message, error)
        }
    }

    private fun characteristicsForRoute(): CameraCharacteristics {
        return cameraManager.getCameraCharacteristics(route.characteristicsCameraId)
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            if (runStartedAtNs == 0L || terminal.get()) return
            if (controls.tapFocus) lastFocusResult = result
            captureFrames++
            controls.reading = com.camsure.profiler.control.CameraControls.SensorReading(
                result.get(CaptureResult.SENSOR_SENSITIVITY), result.get(CaptureResult.SENSOR_EXPOSURE_TIME))
            if (captureFrames % 30L == 1L) {
                val focusState = when (result.get(CaptureResult.CONTROL_AF_STATE)) {
                    CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN, CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN -> "Focusing"
                    CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED -> "Focus locked"
                    CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> "Focus failed · locked"
                    CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED -> "Focused"
                    CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED -> "Searching focus"
                    else -> if (controls.requested.focusDistance != null) "Manual focus" else "Focus idle"
                }
                controls.reported = focusState + " · AE " +
                    (if (result.get(CaptureResult.CONTROL_AE_MODE) == CaptureResult.CONTROL_AE_MODE_OFF) "manual ISO ${controls.resultIso} � ${controls.resultTimeNs} ns" else if (result.get(CaptureResult.CONTROL_AE_LOCK) == true) "locked" else "auto") + " · WB " +
                    (if (result.get(CaptureResult.CONTROL_AWB_LOCK) == true) "locked" else "auto")
                latestSnapshot = latestSnapshot.copy(
                    controlInputCount = controlInputs.get(), controlSubmissionCount = controlSubmissions,
                    controlFailureCount = controlFailures, controlSubmissionMaxNs = controlSubmissionMaxNs,
                    requestedControls = controls.requested,
                    submittedExposure = "mode=${request.get(CaptureRequest.CONTROL_AE_MODE)}; iso=${request.get(CaptureRequest.SENSOR_SENSITIVITY)}; timeNs=${request.get(CaptureRequest.SENSOR_EXPOSURE_TIME)}; frameNs=${request.get(CaptureRequest.SENSOR_FRAME_DURATION)}; aeLock=${request.get(CaptureRequest.CONTROL_AE_LOCK)}; ev=${request.get(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION)}",
                    exposureCapability = "manual=${controls.manualExposure}; sensorIso=${controls.sensorIsoRange}; sensorTimeNs=${controls.sensorTimeRange}",
                    controlError = controls.error,
                    reportedControls = "afState=${result.get(CaptureResult.CONTROL_AF_STATE)}; " +
                        "focusDiopters=${result.get(CaptureResult.LENS_FOCUS_DISTANCE)}; " +
                        "aeMode=${result.get(CaptureResult.CONTROL_AE_MODE)}; iso=${controls.resultIso}; timeNs=${controls.resultTimeNs}; frameNs=${result.get(CaptureResult.SENSOR_FRAME_DURATION)}; exposureSteps=${result.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION)}; " +
                        "aeLock=${result.get(CaptureResult.CONTROL_AE_LOCK)}; " +
                        "awbLock=${result.get(CaptureResult.CONTROL_AWB_LOCK)}; " +
                        "flashState=${result.get(CaptureResult.FLASH_STATE)}",
                    requestedZoomRatio = zoom.takeIf { zoomRange != null },
                    reportedZoomRatio = if (Build.VERSION.SDK_INT >= 30) result.get(CaptureResult.CONTROL_ZOOM_RATIO) else null,
                    reportedZoomCrop = result.get(CaptureResult.SCALER_CROP_REGION)?.toShortString(),
                    sensorSensitivityIso = result.get(CaptureResult.SENSOR_SENSITIVITY),
                    sensorExposureTimeNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                    appliedNoiseReductionMode = result.get(CaptureResult.NOISE_REDUCTION_MODE),
                    appliedEdgeMode = result.get(CaptureResult.EDGE_MODE)
                )
            }
            val timestamp = result.get(CaptureResult.SENSOR_TIMESTAMP)
            if (timestamp != null && timestamp > 0L) {
                if (microphoneInputId != null) {
                    if (audioClockSamples.size == 64) audioClockSamples.removeFirst()
                    audioClockSamples.addLast(timestamp)
                }
                val previous = lastCaptureTimestampNs
                if (previous != null) {
                    if (timestamp <= previous) nonMonotonicCapture++
                    else captureDropped += estimateMissingFrames(timestamp - previous)
                }
                lastCaptureTimestampNs = timestamp
                if (captureSamples.size < MAX_TIMESTAMP_SAMPLES) captureSamples += timestamp
            }
        }

        override fun onCaptureFailed(
            session: CameraCaptureSession,
            request: CaptureRequest,
            failure: CaptureFailure
        ) {
            captureFailureCount++
            if (captureFailureSamples.size < MAX_FAILURE_SAMPLES) {
                captureFailureSamples += "frame=" + failure.frameNumber + ",reason=" + failure.reason
            }
            Log.w(TAG, "Camera capture failed; reason=" + failure.reason + ", frame=" + failure.frameNumber)
        }
    }

    private val encoderCallback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
            // Surface-input encoders do not use application input buffers.
        }

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            var endOfStream = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            try {
                val sink = accessUnitSink
                if (sink != null) {
                    sink.onOutputBuffer(codec.getOutputBuffer(index), info)
                } else if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                    recordCompletedAccessUnit(
                        CompletedAccessUnitSummary(
                            presentationTimeUs = info.presentationTimeUs,
                            sizeBytes = info.size,
                            mediaCodecFlags = info.flags,
                            isKeyFrame = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        )
                    )
                }
            } catch (error: Exception) {
                Log.e(TAG, "Could not inspect an encoder output buffer.", error)
            } finally {
                try {
                    codec.releaseOutputBuffer(index, false)
                } catch (error: Exception) {
                    Log.e(TAG, "Could not release an encoder output buffer.", error)
                }
            }
            if (endOfStream) {
                eosSeen = true
                finishRun(completed = stopReason == completedRunReason)
            }
        }

        override fun onError(codec: MediaCodec, error: MediaCodec.CodecException) {
            fail("MediaCodec failed: " + error.diagnosticInfo, error)
        }

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
            outputFormat = format.toString()
            Log.i(TAG, "Encoder output format: " + format)
            outputWidth = format.integerOrNull(MediaFormat.KEY_WIDTH)
            outputHeight = format.integerOrNull(MediaFormat.KEY_HEIGHT)
            outputProfile = format.integerOrNull(MediaFormat.KEY_PROFILE)
            outputLevel = format.integerOrNull(MediaFormat.KEY_LEVEL)
            val left = format.integerOrNull("crop-left")
            val top = format.integerOrNull("crop-top")
            val right = format.integerOrNull("crop-right")
            val bottom = format.integerOrNull("crop-bottom")
            visibleCrop = if (left != null && top != null && right != null && bottom != null) {
                left.toString() + "," + top + "–" + right + "," + bottom
            } else "not reported by encoder"
            accessUnitSink?.onOutputFormatChanged(format)
            postMetrics()
        }
    }

    private val metricsTick = object : Runnable {
        override fun run() {
            if (runStartedAtNs == 0L || terminal.get()) return
            val nowNs = SystemClock.elapsedRealtimeNanos()
            val cpuNowMs = Process.getElapsedCpuTime()
            val wallMs = ((nowNs - elapsedSampleNs).coerceAtLeast(1L)) / 1_000_000L
            cpuPercent = (cpuNowMs - cpuSampleMs).coerceAtLeast(0L) * 100.0 / wallMs.toDouble()
            cpuPercentSum += cpuPercent ?: 0.0
            cpuSampleCount++
            cpuPercentPeak = max(cpuPercentPeak, cpuPercent ?: 0.0)
            cpuSampleMs = cpuNowMs
            elapsedSampleNs = nowNs
            postMetrics()
            handler.postDelayed(this, METRICS_INTERVAL_MS)
        }
    }

    private val autoStop = Runnable {
        if (!terminal.get() && !isStopping) {
            stopReason = completedRunReason
            beginStop(completed = true)
        }
    }

    private fun beginStop(completed: Boolean) {
        remoteZoom?.close(); remoteZoom = null
        microphone?.let { it.close(); microphoneStatus = it.report() }; microphone = null
        if (terminal.get() || isStopping) return
        isStopping = true
        currentState = "stopping"
        currentMessage = if (completed) "$runDurationMinutes-minute run complete; draining the encoder…" else "Stopping and draining the encoder…"
        postMetrics()
        smoothZoomController.cancel()
        handler.removeCallbacks(smoothZoomTick)
        handler.removeCallbacks(zoomUpdate)
        handler.removeCallbacks(autoStop)
        handler.removeCallbacks(metricsTick)
        try { captureSession?.stopRepeating() } catch (_: Exception) {}
        try { captureSession?.abortCaptures() } catch (_: Exception) {}
        captureSession?.close()
        captureSession = null
        camera?.close()
        camera = null
        if (previewOnly || codec == null) { finishRun(completed); return }
        try {
            codec?.signalEndOfInputStream()
            handler.postDelayed({ if (!terminal.get()) finishRun(completed) }, EOS_TIMEOUT_MS)
        } catch (error: Exception) {
            Log.e(TAG, "Could not signal encoder end of input.", error)
            finishRun(completed)
        }
    }

    private fun finishRun(completed: Boolean) {
        if (!terminal.compareAndSet(false, true)) return
        accessUnitSink?.close()
        streamSender?.finishAndDrain()
        val finishedAtMs = System.currentTimeMillis()
        val finishedAtNs = SystemClock.elapsedRealtimeNanos()
        val runDurationNs = if (runStartedAtNs == 0L) 0L else (finishedAtNs - runStartedAtNs).coerceAtLeast(0L)
        val seconds = runDurationNs / 1_000_000_000.0
        val firstCapture = captureSamples.firstOrNull()
        val lastCapture = captureSamples.lastOrNull()
        val firstEncoded = encodedSamples.firstOrNull()
        val lastEncoded = encodedSamples.lastOrNull()
        val captureFps = if (firstCapture != null && lastCapture != null && lastCapture > firstCapture) {
            (captureSamples.size - 1).coerceAtLeast(0).toDouble() *
                1_000_000_000.0 / (lastCapture - firstCapture).toDouble()
        } else null
        val encodedFps = if (firstEncoded != null && lastEncoded != null && lastEncoded > firstEncoded) {
            (encodedSamples.size - 1).coerceAtLeast(0).toDouble() *
                1_000_000.0 / (lastEncoded - firstEncoded).toDouble()
        } else if (seconds > 0.0) {
            encodedFrames.toDouble() / seconds
        } else null
        val bitrate = if (seconds > 0.0) (encodedBytes * 8.0 / seconds).toLong() else null
        val meanKeyframeInterval = if (keyframeIntervalsUs.isNotEmpty()) {
            keyframeIntervalsUs.average() / 1_000_000.0
        } else null
        val battery = readBattery()
        latestSnapshot = latestSnapshot.copy(
            state = if (currentError != null) "failed" else if (completed) "completed" else "stopped",
            message = currentError ?: stopReason,
            startedAt = if (runStartedAtEpochMs > 0L) Instant.ofEpochMilli(runStartedAtEpochMs).toString() else null,
            finishedAt = Instant.ofEpochMilli(finishedAtMs).toString(),
            durationSeconds = seconds,
            captureFrames = captureFrames,
            encodedFrames = encodedFrames,
            keyframes = keyframes,
            captureDroppedEstimate = captureDropped,
            encodedDroppedEstimate = encodedDropped,
            captureFailureCount = captureFailureCount,
            captureFailureSamples = captureFailureSamples.toList(),
            nonMonotonicCaptureTimestamps = nonMonotonicCapture,
            nonMonotonicEncodedTimestamps = nonMonotonicEncoded,
            captureFps = captureFps,
            encodedFps = encodedFps,
            measuredBitrateBps = bitrate,
            averageKeyframeIntervalSeconds = meanKeyframeInterval,
            captureFirstTimestampNs = firstCapture,
            captureLastTimestampNs = lastCaptureTimestampNs,
            encodedFirstPresentationTimeUs = firstEncoded,
            encodedLastPresentationTimeUs = lastEncodedPtsUs,
            captureTimestampSamplesNs = captureSamples.toList(),
            encodedPresentationTimeSamplesUs = encodedSamples.toList(),
            encoderOutputFormat = outputFormat,
            outputWidth = outputWidth,
            outputHeight = outputHeight,
            visibleCrop = visibleCrop,
            outputProfile = outputProfile,
            outputLevel = outputLevel,
            endOfStreamSeen = eosSeen,
            encoderConfigurationSucceeded = encoderReady,
            captureSessionConfigured = captureSessionReady,
            processCpuPercent = cpuPercent,
            processCpuAveragePercent = if (cpuSampleCount > 0L) cpuPercentSum / cpuSampleCount else cpuPercent,
            processCpuPeakPercent = if (cpuSampleCount > 0L) cpuPercentPeak else cpuPercent,
            thermalStatusStart = thermalAtStart,
            thermalStatusEnd = currentThermalStatus(),
            batteryPercentStart = batteryAtStart.percent,
            batteryPercentEnd = battery.percent,
            batteryTemperatureCStart = batteryAtStart.temperatureC,
            batteryTemperatureCEnd = battery.temperatureC,
            chargingStart = batteryAtStart.charging,
            chargingEnd = battery.charging,
            transport = streamSender?.snapshot(accessUnitSink?.snapshot() ?: AccessUnitSinkSnapshot()),
            error = currentError,
            linkFailed = linkFailed
        )
        Log.i(
            TAG,
            "Run finished: state=" + latestSnapshot.state +
                ", durationSeconds=" + latestSnapshot.durationSeconds +
                ", captureFrames=" + captureFrames +
                ", encodedFrames=" + encodedFrames +
                ", keyframes=" + keyframes +
                ", captureDropEstimate=" + captureDropped +
                ", encodedDropEstimate=" + encodedDropped +
                ", captureFailures=" + captureFailureCount +
                ", encoderOutput=" + outputWidth + "×" + outputHeight
        )
        releaseResources()
        latestSnapshot = latestSnapshot.copy(audioReport = audioReport(), controlInputCount = controlInputs.get(),
            controlSubmissionCount = controlSubmissions, controlFailureCount = controlFailures,
            controlSubmissionMaxNs = controlSubmissionMaxNs)
        streamSender?.close()
        streamSender = null
        accessUnitSink = null
        publish(latestSnapshot)
        worker.quitSafely()
    }

    private fun fail(message: String, error: Throwable?) {
        if (terminal.get()) return
        currentError = message
        currentState = "failed"
        currentMessage = message
        if (error == null) Log.e(TAG, message) else Log.e(TAG, message, error)
        smoothZoomController.cancel()
        handler.removeCallbacks(smoothZoomTick)
        handler.removeCallbacks(zoomUpdate)
        handler.removeCallbacks(autoStop)
        handler.removeCallbacks(metricsTick)
        try { captureSession?.close() } catch (_: Exception) {}
        captureSession = null
        try { camera?.close() } catch (_: Exception) {}
        camera = null
        finishRun(completed = false)
    }

    private fun releaseResources() {
        remoteZoom?.close(); remoteZoom = null
        microphone?.let { it.close(); microphoneStatus = it.report() }; microphone = null
        try { captureSession?.close() } catch (_: Exception) {}
        captureSession = null
        try { camera?.close() } catch (_: Exception) {}
        camera = null
        try { codec?.stop() } catch (_: Exception) {}
        handler.removeCallbacks(clearTapFocus)
        lastFocusResult = null
        try { codec?.release() } catch (_: Exception) {}
        codec = null
        try { inputSurface?.release() } catch (_: Exception) {}
        inputSurface = null
    }

    private fun recordCompletedAccessUnit(summary: CompletedAccessUnitSummary) {
        if (microphoneInputId != null && !microphoneAttempted && receiverEndpoint != null && streamSender != null) {
            audioClockChecks++
            if (audioEncoderSamples.size == 64) audioEncoderSamples.removeFirst()
            audioEncoderSamples.addLast(summary.presentationTimeUs)
            // Capture-result delivery can follow encoder output. Reconcile the
            // bounded histories instead of permanently missing those matches.
            audioClockMatches = audioEncoderSamples.distinct().count { pts ->
                audioClockSamples.any { kotlin.math.abs(it / 1000 - pts) <= 2 }
            }
            if (audioClockChecks < 30 && audioClockMatches < 8) {
                microphoneStatus = "Validating camera/encoder clock for microphone"
            } else {
                microphoneAttempted = true
                try {
                    val characteristics = cameraManager.getCameraCharacteristics(route.physicalCameraId ?: route.cameraId)
                    val timestampSource = characteristics.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
                    val realtime = timestampSource == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
                    val clockAgeUs = SystemClock.elapsedRealtimeNanos() / 1000 - summary.presentationTimeUs
                    val sameClock = kotlin.math.abs(clockAgeUs) < 500_000
                    val permitted = appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    if (realtime && sameClock && audioClockMatches >= 8 && permitted) {
                        microphone = com.camsure.profiler.audio.MicrophoneStream(
                            context = appContext,
                            inputId = microphoneInputId,
                            endpoint = receiverEndpoint,
                            link = usbLink,
                            videoSsrc = streamSender!!.streamIdentity,
                            initiallyMuted = microphoneMuted,
                            musicMode = microphoneMusicMode,
                            codecPreference = microphoneCodecPreference,
                            stereoRequested = microphoneStereo,
                            endpointSupportsOpus = receiverSupportsOpus,
                            peerSupportsModern = { streamSender?.peerSupportsModernFeedback == true }
                        )
                    } else {
                        val reasons = mutableListOf<String>()
                        if (!permitted) reasons += "microphone permission denied"
                        if (!realtime) reasons += "camera timestamp source=$timestampSource (REALTIME required)"
                        if (audioClockMatches < 8) reasons += "camera/encoder timestamp matches=$audioClockMatches/8 after $audioClockChecks frames"
                        if (!sameClock) reasons += "encoder clock age=${clockAgeUs / 1000} ms (limit 500 ms)"
                        microphoneUnavailable = true
                        microphoneStatus = "Audio unavailable: " + reasons.joinToString("; ")
                    }
                } catch (error: Exception) {
                    microphoneStatus = "Audio setup failed: ${error.message}"
                    microphoneUnavailable = true
                }
            }
        }
        encodedFrames++
        encodedBytes += summary.sizeBytes.toLong()
        val pts = summary.presentationTimeUs
        val previousPts = lastEncodedPtsUs
        if (previousPts != null) {
            if (pts <= previousPts) nonMonotonicEncoded++
            else encodedDropped += estimateMissingFrames((pts - previousPts) * 1_000L)
        }
        lastEncodedPtsUs = pts
        if (encodedSamples.size < MAX_TIMESTAMP_SAMPLES) encodedSamples += pts
        if (summary.isKeyFrame) {
            keyframes++
            val previousKeyframe = lastKeyframePtsUs
            if (previousKeyframe != null && pts > previousKeyframe) {
                if (keyframeIntervalsUs.size < MAX_TIMESTAMP_SAMPLES) keyframeIntervalsUs += pts - previousKeyframe
            }
            lastKeyframePtsUs = pts
        }
    }

    private fun update(state: String, message: String) {
        currentState = state
        currentMessage = message
        latestSnapshot = latestSnapshot.copy(state = state, message = message)
        publish(latestSnapshot)
    }

    private fun postMetrics() {
        if (terminal.get()) return
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val durationSeconds = if (runStartedAtNs == 0L) 0.0 else (nowNs - runStartedAtNs) / 1_000_000_000.0
        val firstCapture = captureSamples.firstOrNull()
        val lastCapture = captureSamples.lastOrNull()
        val capturedFps = if (firstCapture != null && lastCapture != null && lastCapture > firstCapture) {
            (captureSamples.size - 1).coerceAtLeast(0).toDouble() *
                1_000_000_000.0 / (lastCapture - firstCapture).toDouble()
        } else if (durationSeconds > 0.0) {
            captureFrames.toDouble() / durationSeconds
        } else null
        val firstEncoded = encodedSamples.firstOrNull()
        val lastEncoded = encodedSamples.lastOrNull()
        val encodedFpsValue = if (firstEncoded != null && lastEncoded != null && lastEncoded > firstEncoded) {
            (encodedSamples.size - 1).coerceAtLeast(0).toDouble() *
                1_000_000.0 / (lastEncoded - firstEncoded).toDouble()
        } else if (durationSeconds > 0.0) {
            encodedFrames.toDouble() / durationSeconds
        } else null
        val bitrate = if (durationSeconds > 0.0) (encodedBytes * 8.0 / durationSeconds).toLong() else null
        val keyInterval = if (keyframeIntervalsUs.isNotEmpty()) keyframeIntervalsUs.average() / 1_000_000.0 else null
        val battery = readBattery()
        val transportSnapshot = streamSender?.snapshot(accessUnitSink?.snapshot() ?: AccessUnitSinkSnapshot())
        val abr = abrController
        if (abr != null && transportSnapshot != null && encoderReady && !isStopping) {
            val nacks = transportSnapshot.nackRequestsReceived
            val kfs = transportSnapshot.keyframeRequestsReceived
            val slows = transportSnapshot.slowSocketSends
            val qDrops = transportSnapshot.queue.droppedForOverflow + transportSnapshot.queue.droppedAsStale
            val nackDelta = (nacks - abrPrevNacks).coerceAtLeast(0L)
            val kfDelta = (kfs - abrPrevKf).coerceAtLeast(0L)
            val slowDelta = (slows - abrPrevSlowSends).coerceAtLeast(0L)
            val qDropDelta = (qDrops - abrPrevQueueDrops).coerceAtLeast(0L)
            abrPrevNacks = nacks
            abrPrevKf = kfs
            abrPrevSlowSends = slows
            abrPrevQueueDrops = qDrops
            val nextBitrate = abr.onMetricsTick(
                lossPermille = transportSnapshot.receiverLossPermille,
                nackDelta = nackDelta,
                kfDelta = kfDelta,
                slowSendDelta = slowDelta,
                queueDropDelta = qDropDelta
            )
            if (nextBitrate != null) {
                try {
                    codec?.setParameters(Bundle().apply {
                        putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, nextBitrate)
                    })
                    abrAdjustmentCount++
                    Log.i(TAG, "ABR adjusted bitrate -> ${nextBitrate / 1000} kbps (loss=${transportSnapshot.receiverLossPermille}‰)")
                } catch (error: Exception) {
                    Log.w(TAG, "ABR bitrate parameter update rejected: ${error.message}")
                }
            }
        }
        val healthFps = transportSnapshot?.currentSenderFps?.toFloat()?.takeIf { it > 0f } ?: encodedFpsValue?.toFloat() ?: 0f
        val healthKbps = transportSnapshot?.currentRtpBitrateBps?.let { (it / 1000.0).toInt() }?.takeIf { it > 0 } ?: ((bitrate ?: 0L) / 1000L).toInt()
        refreshHealthTelemetry(battery, healthFps, healthKbps)
        latestSnapshot = latestSnapshot.copy(
            state = currentState,
            audioReport = audioReport(),
            message = currentMessage,
            durationSeconds = durationSeconds,
            captureFrames = captureFrames,
            encodedFrames = encodedFrames,
            keyframes = keyframes,
            captureDroppedEstimate = captureDropped,
            encodedDroppedEstimate = encodedDropped,
            captureFailureCount = captureFailureCount,
            captureFailureSamples = captureFailureSamples.toList(),
            nonMonotonicCaptureTimestamps = nonMonotonicCapture,
            nonMonotonicEncodedTimestamps = nonMonotonicEncoded,
            captureFps = capturedFps,
            encodedFps = encodedFpsValue,
            measuredBitrateBps = bitrate,
            averageKeyframeIntervalSeconds = keyInterval,
            captureFirstTimestampNs = captureSamples.firstOrNull(),
            captureLastTimestampNs = lastCaptureTimestampNs,
            encodedFirstPresentationTimeUs = encodedSamples.firstOrNull(),
            encodedLastPresentationTimeUs = lastEncodedPtsUs,
            encoderOutputFormat = outputFormat,
            outputWidth = outputWidth,
            outputHeight = outputHeight,
            visibleCrop = visibleCrop,
            outputProfile = outputProfile,
            outputLevel = outputLevel,
            endOfStreamSeen = if (isStopping) eosSeen else null,
            encoderConfigurationSucceeded = if (encoderReady) true else null,
            captureSessionConfigured = if (captureSessionReady) true else null,
            processCpuPercent = cpuPercent,
            processCpuAveragePercent = if (cpuSampleCount > 0L) cpuPercentSum / cpuSampleCount else cpuPercent,
            processCpuPeakPercent = if (cpuSampleCount > 0L) cpuPercentPeak else cpuPercent,
            thermalStatusStart = thermalAtStart,
            thermalStatusEnd = currentThermalStatus(),
            batteryPercentStart = batteryAtStart.percent,
            batteryPercentEnd = battery.percent,
            batteryTemperatureCStart = batteryAtStart.temperatureC,
            batteryTemperatureCEnd = battery.temperatureC,
            chargingStart = batteryAtStart.charging,
            chargingEnd = battery.charging,
            transport = transportSnapshot,
            activeTargetBitrateBps = abr?.currentBps,
            abrAdjustments = abrAdjustmentCount
        )
        publish(latestSnapshot)
    }

    private fun refreshHealthTelemetry(battery: BatteryReading, fps: Float, bitrateKbps: Int) {
        cachedHealth = com.camsure.profiler.control.PhoneHealthTelemetry(
            batteryPercent = battery.percent ?: -1,
            charging = battery.charging == true,
            batteryTempC = battery.temperatureC?.toFloat() ?: -1f,
            thermalLevel = currentThermalLevel(),
            fps = fps,
            bitrateKbps = bitrateKbps,
            lens = route.focalLengthLabel ?: route.label
        )
    }

    private fun currentThermalLevel(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return -1
        val power = appContext.getSystemService(PowerManager::class.java) ?: return -1
        return when (power.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> 0
            PowerManager.THERMAL_STATUS_LIGHT -> 1
            PowerManager.THERMAL_STATUS_MODERATE -> 2
            PowerManager.THERMAL_STATUS_SEVERE -> 3
            PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN -> 4
            else -> -1
        }
    }

    private fun publish(snapshot: ExperimentSnapshot) {
        mainHandler.post { onSnapshot(snapshot) }
    }

    private fun estimateMissingFrames(deltaNs: Long): Long {
        val expectedNs = 1_000_000_000L / 30L
        if (deltaNs <= expectedNs * 3L / 2L) return 0L
        return max(0L, (deltaNs.toDouble() / expectedNs.toDouble()).roundToLong() - 1L)
    }

    private fun currentThermalStatus(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "unavailable before API 29"
        val power = appContext.getSystemService(PowerManager::class.java) ?: return "unavailable"
        return when (power.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "none"
            PowerManager.THERMAL_STATUS_LIGHT -> "light"
            PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
            else -> "unknown"
        }
    }

    private fun readBattery(): BatteryReading {
        val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return BatteryReading(null, null, null)
        val level = intent.getIntExtra("level", -1)
        val scale = intent.getIntExtra("scale", -1)
        val temp = intent.getIntExtra("temperature", Int.MIN_VALUE)
        val status = intent.getIntExtra("status", -1)
        return BatteryReading(
            percent = if (level >= 0 && scale > 0) level * 100 / scale else null,
            temperatureC = if (temp != Int.MIN_VALUE) temp / 10.0 else null,
            charging = when (status) {
                android.os.BatteryManager.BATTERY_STATUS_CHARGING,
                android.os.BatteryManager.BATTERY_STATUS_FULL -> true
                android.os.BatteryManager.BATTERY_STATUS_DISCHARGING,
                android.os.BatteryManager.BATTERY_STATUS_NOT_CHARGING -> false
                else -> null
            }
        )
    }

    private data class BatteryReading(
        val percent: Int?,
        val temperatureC: Double?,
        val charging: Boolean?
    )

    companion object {
        private const val TAG = "CamSurePhase3"
        private const val METRICS_INTERVAL_MS = 1000L
        private const val EOS_TIMEOUT_MS = 3000L
        private const val MAX_TIMESTAMP_SAMPLES = 10_000
        private const val MAX_FAILURE_SAMPLES = 10_000
    }
}

object RuntimeExperimentReportJson {
    fun encode(snapshot: ExperimentSnapshot): String {
        val root = JSONObject()
            .put("schemaVersion", if (snapshot.transport == null) "1.0.0" else "1.1.0")
            .put("experiment", if (snapshot.transport == null) "camera2_to_hardware_h264_surface" else "camera2_to_hardware_h264_rtp")
            .put("audio", JSONObject().put("report", snapshot.audioReport).put("sampleRateHz", 48000)
                .put("channels", 1).put("format", "pcm_s16le").put("blockFrames", 480)
                .put("senderQueueBlocks", 10).put("maxQueueAgeMs", 100).put("clock", "boottime_capture_timestamp"))
            .put("device", JSONObject()
                .put("manufacturer", snapshot.deviceManufacturer)
                .put("model", snapshot.deviceModel)
                .put("androidVersion", snapshot.androidVersion)
                .put("apiLevel", snapshot.apiLevel)
                .put("buildId", snapshot.buildId)
                .put("appVersionName", snapshot.appVersionName))
            .put("run", JSONObject()
                .put("mode", snapshot.runMode)
                .put("previewIncluded", snapshot.previewIncluded)
                .put("state", snapshot.state)
                .put("startedAt", snapshot.startedAt)
                .put("finishedAt", snapshot.finishedAt)
                .put("durationSeconds", snapshot.durationSeconds)
                .put("routeLabel", snapshot.routeLabel)
                .put("cameraId", snapshot.cameraId)
                .put("physicalCameraId", snapshot.physicalCameraId)
                .put("cameraRoute", if (snapshot.physicalCameraId == null) "camera_id" else "logical_camera_physical_output"))
            .put("requested", JSONObject()
                .put("width", snapshot.width)
                .put("height", snapshot.height)
                .put("frameRateFps", snapshot.requestedFps)
                .put("cameraAeFpsRange", snapshot.cameraAeFpsRange)
                .put("codecMime", if (snapshot.videoCodec == VideoCodecId.HEVC.label) VideoCodecId.HEVC.mimeType else VideoCodecId.H264.mimeType)
                .put("videoCodec", snapshot.videoCodec)
                .put("dynamicRange", snapshot.dynamicRange)
                .put("bitrateBps", snapshot.requestedBitrateBps)
                .put("bitrateMode", snapshot.requestedBitrateMode))
            .put("encoder", JSONObject()
                .put("name", snapshot.encoderName)
                .put("hardwareAccelerated", snapshot.hardwareAccelerated)
                .put("configurationSucceeded", snapshot.encoderConfigurationSucceeded)
                .put("captureSessionConfigured", snapshot.captureSessionConfigured)
                .put("widthAlignmentPixels", snapshot.encoderWidthAlignmentPixels)
                .put("heightAlignmentPixels", snapshot.encoderHeightAlignmentPixels)
                .put("cameraAdvertises1080p", snapshot.cameraAdvertises1080p)
                .put("exactDirect1080pSupported", snapshot.exactDirect1080pSupported)
                .put("outputWidth", snapshot.outputWidth)
                .put("outputHeight", snapshot.outputHeight)
                .put("visibleCrop", snapshot.visibleCrop)
                .put("profile", snapshot.outputProfile)
                .put("level", snapshot.outputLevel)
                .put("outputFormat", snapshot.encoderOutputFormat))
            .put("measurements", JSONObject()
                .put("lastSampledRequestedCameraControls", snapshot.requestedControls?.let { value -> JSONObject()
                    .put("exposureMode", value.exposureMode.name).put("iso", value.iso ?: JSONObject.NULL)
                    .put("exposureTimeNs", value.exposureTimeNs ?: JSONObject.NULL)
                    .put("focusDistanceDiopters", value.focusDistance ?: JSONObject.NULL)
                    .put("focusLock", value.focusLocked).put("exposureCompensationSteps", value.exposure)
                    .put("aeLock", value.aeLock).put("awbLock", value.awbLock).put("torch", value.torch)
                } ?: JSONObject.NULL)
                .put("cameraControlInputs", snapshot.controlInputCount).put("cameraControlSubmissions", snapshot.controlSubmissionCount)
                .put("cameraControlFailures", snapshot.controlFailureCount).put("cameraControlSubmissionMaxNs", snapshot.controlSubmissionMaxNs)
                .put("lastSampledSubmittedExposure", snapshot.submittedExposure ?: JSONObject.NULL)
                .put("exposureCapability", snapshot.exposureCapability ?: JSONObject.NULL)
                .put("lastSampledReportedCameraControls", snapshot.reportedControls ?: JSONObject.NULL)
                .put("lastSampledCameraControlError", snapshot.controlError ?: JSONObject.NULL)
                .put("lastSampledRequestedZoomRatio", snapshot.requestedZoomRatio ?: JSONObject.NULL)
                .put("lastSampledReportedZoomRatio", snapshot.reportedZoomRatio ?: JSONObject.NULL)
                .put("lastSampledZoomCrop", snapshot.reportedZoomCrop ?: JSONObject.NULL)
                .put("lastSampledSensorSensitivityIso", snapshot.sensorSensitivityIso ?: JSONObject.NULL)
                .put("lastSampledSensorExposureTimeNs", snapshot.sensorExposureTimeNs ?: JSONObject.NULL)
                .put("lastSampledNoiseReductionMode", snapshot.appliedNoiseReductionMode ?: JSONObject.NULL)
                .put("lastSampledEdgeMode", snapshot.appliedEdgeMode ?: JSONObject.NULL)
                .put("cameraProcessingSampleNote", "Latest sampled capture result, sampled every 30 frames; null means not reported. Requested state is validated; submitted keys belong to this result request. Sensor results are confirmation, not inferred from submission. Processing requests are unchanged.")
                .put("captureFrames", snapshot.captureFrames)
                .put("encodedFrames", snapshot.encodedFrames)
                .put("keyframes", snapshot.keyframes)
                .put("captureDroppedFrameEstimate", snapshot.captureDroppedEstimate)
                .put("encodedDroppedFrameEstimate", snapshot.encodedDroppedEstimate)
                .put("captureFailureCount", snapshot.captureFailureCount)
                .put("captureFailureSamples", JSONArray(snapshot.captureFailureSamples))
                .put("nonMonotonicCaptureTimestamps", snapshot.nonMonotonicCaptureTimestamps)
                .put("nonMonotonicEncodedTimestamps", snapshot.nonMonotonicEncodedTimestamps)
                .put("captureFps", snapshot.captureFps)
                .put("encodedFps", snapshot.encodedFps)
                .put("measuredAverageBitrateBps", snapshot.measuredBitrateBps)
                .put("averageKeyframeIntervalSeconds", snapshot.averageKeyframeIntervalSeconds)
                .put("captureFirstTimestampNs", snapshot.captureFirstTimestampNs)
                .put("captureLastTimestampNs", snapshot.captureLastTimestampNs)
                .put("encodedFirstPresentationTimeUs", snapshot.encodedFirstPresentationTimeUs)
                .put("encodedLastPresentationTimeUs", snapshot.encodedLastPresentationTimeUs)
                .put("captureTimestampSamplesNs", JSONArray(snapshot.captureTimestampSamplesNs))
                .put("encodedPresentationTimeSamplesUs", JSONArray(snapshot.encodedPresentationTimeSamplesUs))
                .put("processCpuPercentSample", snapshot.processCpuPercent)
                .put("processCpuAveragePercent", snapshot.processCpuAveragePercent)
                .put("processCpuPeakPercent", snapshot.processCpuPeakPercent)
                .put("thermalStatusStart", snapshot.thermalStatusStart)
                .put("thermalStatusEnd", snapshot.thermalStatusEnd)
                .put("batteryPercentStart", snapshot.batteryPercentStart)
                .put("batteryPercentEnd", snapshot.batteryPercentEnd)
                .put("batteryTemperatureCStart", snapshot.batteryTemperatureCStart)
                .put("batteryTemperatureCEnd", snapshot.batteryTemperatureCEnd)
                .put("chargingStart", snapshot.chargingStart)
                .put("chargingEnd", snapshot.chargingEnd)
                .put("endOfStreamSeen", snapshot.endOfStreamSeen))
            .put("queues", JSONObject()
                .put("applicationFrameQueueDepth", snapshot.appFrameQueueDepth)
                .put("outputCallbackDispatch", "serialized on the camera/encoder handler thread")
                .put("codecInternalQueueDepth", snapshot.codecInternalQueueDepth))
            .put("path", JSONObject()
                .put("description", snapshot.pathDescription)
                .put("timestampCaveat", snapshot.timestampCaveat)
                .put("gpuUsage", "not available through the public app APIs used by this experiment"))
            .put("planNotes", JSONArray(snapshot.planNotes))
            .put("error", snapshot.error)
            .put("acceptanceBoundary", "Runtime evidence is valid only when collected by running this experiment on the named physical device. Build or metadata success alone is not runtime acceptance.")
        snapshot.transport?.let { root.put("transport", transportJson(it)) }
        return root.toString(2)
    }

    private fun transportJson(transport: RtpH264TransportSnapshot): JSONObject {
        val queue = transport.queue
        val sink = transport.sink
        return JSONObject()
            .put("protocol", "RTP/UDP with RFC 6184 H.264 non-interleaved packetization mode 1")
            .put("destination", transport.destination)
            .put("transportMode", transport.transportMode)
            .put("linkState", transport.linkState)
            .put("inFlightStaleDrops", transport.inFlightStaleDrops)
            .put("senderTiming", transport.senderTiming)
            .put("currentSenderFps", transport.currentSenderFps)
            .put("currentRtpBitrateBps", transport.currentRtpBitrateBps)
            .put("localAddress", transport.localAddress)
            .put("localInterface", transport.localInterface)
            .put("effectiveSendBufferBytes", transport.effectiveSendBufferBytes)
            .put("payloadType", transport.payloadType)
            .put("packetizationMode", transport.packetizationMode)
            .put("rtpClockHz", transport.timestampClockHz)
            .put("rtpDatagramLimitBytes", transport.rtpDatagramLimitBytes)
            .put("ssrc", transport.ssrc)
            .put("state", transport.state)
            .put("accessUnitsSent", transport.accessUnitsSent)
            .put("packetsSent", transport.packetsSent)
            .put("sendFailures", transport.sendFailures)
            .put("malformedAccessUnitsDropped", transport.malformedAccessUnitsDropped)
            .put("missingCodecConfigurationDrops", transport.missingCodecConfigurationDrops)
            .put("lastSentPresentationTimeUs", transport.lastSentPresentationTimeUs)
            .put("timestampOriginPresentationTimeUs", transport.timestampOriginPresentationTimeUs)
            .put("timestampMapping", "RTP timestamp = random 32-bit base + round((MediaCodec PTS - first sent PTS) * 90000 / 1000000), modulo 2^32")
            .put("privateRtpHeaderExtensions", JSONObject()
                .put("profile", "RFC 8285 one-byte profile 0xBEDE")
                .put("id1", "64-bit original MediaCodec presentationTimeUs")
                .put("id2", "32-bit union of MediaCodec BufferInfo flags for the completed access unit")
                .put("id3", "keyframe and codec-configuration-included flags"))
            .put("sink", JSONObject()
                .put("completedAccessUnits", sink.completedAccessUnits)
                .put("incompleteUnitsDropped", sink.incompleteUnitsDropped)
                .put("oversizedUnitsDropped", sink.oversizedUnitsDropped)
                .put("malformedOutputDropped", sink.malformedOutputDropped)
                .put("codecConfigurationVersion", sink.codecConfigurationVersion)
                .put("spsCount", sink.codecConfigurationSpsCount)
                .put("ppsCount", sink.codecConfigurationPpsCount)
                .put("codecConfigurationFailures", sink.codecConfigurationFailures))
            .put("senderQueue", JSONObject()
                .put("maxQueuedBytes", queue.maxQueuedBytes)
                .put("maxQueueAgeMs", queue.maxQueueAgeMs)
                .put("maxQueuedUnits", queue.maxQueuedUnits)
                .put("depth", queue.depth)
                .put("currentBytes", queue.currentBytes)
                .put("highWaterDepth", queue.highWaterDepth)
                .put("highWaterBytes", queue.highWaterBytes)
                .put("oldestItemAgeMs", queue.oldestItemAgeMs)
                .put("highWaterAgeMs", queue.highWaterAgeMs)
                .put("queuedPresentationSpanUs", queue.queuedPresentationSpanUs)
                .put("enqueuedUnits", queue.enqueuedUnits)
                .put("droppedForOverflow", queue.droppedForOverflow)
                .put("droppedAsStale", queue.droppedAsStale)
                .put("droppedWhileWaitingForKeyFrame", queue.droppedWhileWaitingForKeyFrame)
                .put("droppedOversized", queue.droppedOversized)
                .put("droppedAfterClose", queue.droppedAfterClose)
                .put("recoveryFlushUnits", queue.recoveryFlushUnits)
                .put("waitingForKeyFrame", queue.waitingForKeyFrame))
            .put("receiverCountersAvailable", false)
            .put("receiverCountersNote", "Read receiver-side packet loss, incomplete access units, and reassembly-buffer counters from the Windows receiver console. Sender success does not prove receiver delivery.")
    }
}

private fun MediaFormat.integerOrNull(key: String): Int? =
    try {
        if (containsKey(key)) getInteger(key) else null
    } catch (_: Exception) {
        null
    }
