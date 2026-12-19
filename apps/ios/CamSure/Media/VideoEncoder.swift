import CoreMedia
import CoreVideo
import Foundation
import VideoToolbox

struct EncodedAccessUnit {
    let nalUnits: [[UInt8]]
    let parameterSets: [[UInt8]]
    let ptsUs: Int64
    let isKeyFrame: Bool
    let codec: VideoCodecId
}

/// Hardware low-latency VideoToolbox H.264 / HEVC encoder (zero B-frames, real-time mode).
final class VideoEncoder {
    private let queue = DispatchQueue(label: "com.camsure.video.encoder", qos: .userInteractive)
    private var session: VTCompressionSession?
    private var codec: VideoCodecId = .h264
    private var width: Int32 = 1920
    private var height: Int32 = 1080
    private var fps: Int = 30
    private var bitrateBps: Int = 8_000_000
    private var forceNextKeyframe = false
    private var started = false

    var onEncodedUnit: ((EncodedAccessUnit) -> Void)?
    var onLog: ((String) -> Void)?

    func start(codec: VideoCodecId, width: Int, height: Int, fps: Int, bitrateBps: Int) {
        queue.async { [weak self] in
            guard let self else { return }
            self.stopLocked()
            self.codec = codec
            self.width = Int32(width)
            self.height = Int32(height)
            self.fps = fps
            self.bitrateBps = bitrateBps
            self.createSessionLocked()
        }
    }

    func stop() {
        queue.async { [weak self] in
            self?.stopLocked()
        }
    }

    func requestKeyframe() {
        queue.async { [weak self] in
            self?.forceNextKeyframe = true
        }
    }

    func updateBitrate(_ newBps: Int) {
        queue.async { [weak self] in
            guard let self, let session = self.session else { return }
            self.bitrateBps = newBps
            VTSessionSetProperty(session, key: kVTCompressionPropertyKey_AverageBitRate, value: NSNumber(value: newBps))
            let bytesPerSec = max(1, newBps / 8)
            let limit = [NSNumber(value: Int(Double(bytesPerSec) * 1.35)), NSNumber(value: 1)] as CFArray
            VTSessionSetProperty(session, key: kVTCompressionPropertyKey_DataRateLimits, value: limit)
        }
    }

    func encode(sampleBuffer: CMSampleBuffer) {
        guard let imageBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let pts = CMSampleBufferGetPresentationTimeStamp(sampleBuffer)
        let duration = CMSampleBufferGetDuration(sampleBuffer)

        queue.async { [weak self] in
            guard let self, self.started, let session = self.session else { return }
            var frameProps: [CFString: Any] = [:]
            if self.forceNextKeyframe {
                frameProps[kVTEncodeFrameOptionKey_ForceKeyFrame] = kCFBooleanTrue
                self.forceNextKeyframe = false
            }
            let propsDict = frameProps.isEmpty ? nil : (frameProps as CFDictionary)
            let status = VTCompressionSessionEncodeFrame(
                session,
                imageBuffer: imageBuffer,
                presentationTimeStamp: pts,
                duration: duration,
                frameProperties: propsDict,
                sourceFrameRefcon: nil,
                infoFlagsOut: nil
            )
            if status != noErr {
                self.onLog?("VTCompressionSessionEncodeFrame error: \(status)")
            }
        }
    }

    private func createSessionLocked() {
        let codecType: CMVideoCodecType = (codec == .hevc) ? kCMVideoCodecType_HEVC : kCMVideoCodecType_H264
        var created: VTCompressionSession?
        let status = VTCompressionSessionCreate(
            allocator: kCFAllocatorDefault,
            width: width,
            height: height,
            codecType: codecType,
            encoderSpecification: nil,
            imageBufferAttributes: nil,
            compressedDataAllocator: nil,
            outputCallback: { refcon, _, status, _, sampleBuffer in
                guard status == noErr, let refcon, let sampleBuffer else { return }
                let encoder = Unmanaged<VideoEncoder>.fromOpaque(refcon).takeUnretainedValue()
                encoder.handleEncodedSampleBuffer(sampleBuffer)
            },
            refcon: Unmanaged.passUnretained(self).toOpaque(),
            compressionSessionOut: &created
        )
        guard status == noErr, let session = created else {
            onLog?("Failed to create VideoToolbox session: \(status)")
            return
        }

        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_RealTime, value: kCFBooleanTrue)
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_AllowFrameReordering, value: kCFBooleanFalse)
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_AverageBitRate, value: NSNumber(value: bitrateBps))
        let bytesPerSec = max(1, bitrateBps / 8)
        let limit = [NSNumber(value: Int(Double(bytesPerSec) * 1.35)), NSNumber(value: 1)] as CFArray
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_DataRateLimits, value: limit)
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_MaxKeyFrameInterval, value: NSNumber(value: fps))
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, value: NSNumber(value: 1.0))
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_ExpectedFrameRate, value: NSNumber(value: fps))
        if codec == .h264 {
            VTSessionSetProperty(session, key: kVTCompressionPropertyKey_ProfileLevel, value: kVTProfileLevel_H264_High_AutoLevel)
        } else {
            VTSessionSetProperty(session, key: kVTCompressionPropertyKey_ProfileLevel, value: kVTProfileLevel_HEVC_Main_AutoLevel)
        }

        VTCompressionSessionPrepareToEncodeFrames(session)
        self.session = session
        self.started = true
        self.forceNextKeyframe = true
        onLog?("VideoToolbox \(codec.label) started \(width)x\(height) @ \(fps)fps, \(bitrateBps / 1_000_000) Mbps")
    }

    private func stopLocked() {
        started = false
        if let session {
            VTCompressionSessionInvalidate(session)
            self.session = nil
        }
    }

    private func handleEncodedSampleBuffer(_ sampleBuffer: CMSampleBuffer) {
        guard CMSampleBufferDataIsReady(sampleBuffer),
              let dataBuffer = CMSampleBufferGetDataBuffer(sampleBuffer) else { return }

        var isKeyFrame = false
        if let attachments = CMSampleBufferGetSampleAttachmentsArray(sampleBuffer, createIfNecessary: false) as? [[CFString: Any]],
           let first = attachments.first {
            let notSync = (first[kCMSampleAttachmentKey_NotSync] as? Bool) ?? false
            isKeyFrame = !notSync
        }

        var parameterSets: [[UInt8]] = []
        if isKeyFrame, let formatDesc = CMSampleBufferGetFormatDescription(sampleBuffer) {
            parameterSets = extractParameterSets(formatDescription: formatDesc, codec: codec)
        }

        var totalLength = 0
        var dataPointer: UnsafeMutablePointer<Int8>?
        let status = CMBlockBufferGetDataPointer(
            dataBuffer,
            atOffset: 0,
            lengthAtOffsetOut: nil,
            totalLengthOut: &totalLength,
            dataPointerOut: &dataPointer
        )
        guard status == kCMBlockBufferNoErr, let dataPointer, totalLength > 4 else { return }

        let raw = UnsafeBufferPointer(start: UnsafeRawPointer(dataPointer).assumingMemoryBound(to: UInt8.self), count: totalLength)
        var nalUnits: [[UInt8]] = []
        var offset = 0
        while offset + 4 <= totalLength {
            let nalLen = (Int(raw[offset]) << 24) |
                         (Int(raw[offset + 1]) << 16) |
                         (Int(raw[offset + 2]) << 8) |
                         Int(raw[offset + 3])
            offset += 4
            guard nalLen > 0, offset + nalLen <= totalLength else { break }
            let nal = Array(raw[offset..<(offset + nalLen)])
            nalUnits.append(nal)
            offset += nalLen
        }

        guard !nalUnits.isEmpty else { return }
        let pts = CMSampleBufferGetPresentationTimeStamp(sampleBuffer)
        let ptsUs = Int64((pts.seconds * 1_000_000.0).rounded())
        onEncodedUnit?(EncodedAccessUnit(
            nalUnits: nalUnits,
            parameterSets: parameterSets,
            ptsUs: max(0, ptsUs),
            isKeyFrame: isKeyFrame,
            codec: codec
        ))
    }

    private func extractParameterSets(formatDescription: CMFormatDescription, codec: VideoCodecId) -> [[UInt8]] {
        var result: [[UInt8]] = []
        var count = 0
        if codec == .h264 {
            CMVideoFormatDescriptionGetH264ParameterSetAtIndex(formatDescription, parameterSetIndex: 0, parameterSetPointerOut: nil, parameterSetSizeOut: nil, parameterSetCountOut: &count, nalUnitHeaderLengthOut: nil)
            for i in 0..<count {
                var ptr: UnsafePointer<UInt8>?
                var size = 0
                let st = CMVideoFormatDescriptionGetH264ParameterSetAtIndex(formatDescription, parameterSetIndex: i, parameterSetPointerOut: &ptr, parameterSetSizeOut: &size, parameterSetCountOut: nil, nalUnitHeaderLengthOut: nil)
                if st == noErr, let ptr, size > 0 {
                    result.append(Array(UnsafeBufferPointer(start: ptr, count: size)))
                }
            }
        } else {
            CMVideoFormatDescriptionGetHEVCParameterSetAtIndex(formatDescription, parameterSetIndex: 0, parameterSetPointerOut: nil, parameterSetSizeOut: nil, parameterSetCountOut: &count, nalUnitHeaderLengthOut: nil)
            for i in 0..<count {
                var ptr: UnsafePointer<UInt8>?
                var size = 0
                let st = CMVideoFormatDescriptionGetHEVCParameterSetAtIndex(formatDescription, parameterSetIndex: i, parameterSetPointerOut: &ptr, parameterSetSizeOut: &size, parameterSetCountOut: nil, nalUnitHeaderLengthOut: nil)
                if st == noErr, let ptr, size > 0 {
                    result.append(Array(UnsafeBufferPointer(start: ptr, count: size)))
                }
            }
        }
        return result
    }
}
