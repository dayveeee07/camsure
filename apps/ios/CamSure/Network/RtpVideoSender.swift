import Darwin
import Foundation

/// High-performance UDP RTP sender with RFC 8285 extensions, CSKF keyframe feedback,
/// CSNK selective NACK retransmission, and live FPS/bitrate/loss telemetry.
final class RtpVideoSender {
    let ssrc: UInt32
    private let sendQueue = DispatchQueue(label: "com.camsure.rtp.send", qos: .userInteractive)
    private let feedbackQueue = DispatchQueue(label: "com.camsure.rtp.feedback", qos: .userInitiated)
    private let retransmissionBuffer = RtpRetransmissionBuffer()
    private let keyframeLimiter = KeyframeRequestLimiter()

    private var sockFd: Int32 = -1
    private var destAddr = sockaddr_in()
    private var sequence: UInt16 = UInt16.random(in: 0...UInt16.max)
    private var timestampBase: UInt32 = UInt32.random(in: 0...UInt32.max)
    private var timestampOriginPtsUs: Int64?
    private var running = false

    private var rateWindowStartNs: UInt64 = BinaryCoding.monotonicNanos()
    private var rateWindowFrames = 0
    private var rateWindowBytes = 0
    private(set) var currentFps: Float = 0
    private(set) var currentBitrateKbps: Int = 0
    private(set) var receiverLossPermille: Int = 0
    private(set) var packetsSent: Int64 = 0
    private(set) var retransmittedPackets: Int64 = 0

    var onKeyframeRequested: (() -> Void)?
    var onLossFeedback: ((Int, UInt64) -> Void)?
    var onLog: ((String) -> Void)?

    init(ssrc: UInt32 = UInt32.random(in: 1...UInt32.max)) {
        self.ssrc = ssrc
    }

    func start(endpoint: FixedReceiverEndpoint) -> Bool {
        stop()
        let fd = Darwin.socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
        guard fd >= 0 else {
            onLog?("RTP socket open failed")
            return false
        }
        var sendBuf: Int32 = 512 * 1024
        setsockopt(fd, SOL_SOCKET, SO_SNDBUF, &sendBuf, socklen_t(MemoryLayout<Int32>.size))
        var tv = timeval(tv_sec: 0, tv_usec: 200_000)
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

        var addr = sockaddr_in()
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = endpoint.port.bigEndian
        guard endpoint.host.withCString({ Darwin.inet_pton(AF_INET, $0, &addr.sin_addr) }) == 1 else {
            Darwin.close(fd)
            return false
        }

        self.sockFd = fd
        self.destAddr = addr
        self.timestampOriginPtsUs = nil
        self.running = true
        self.rateWindowStartNs = BinaryCoding.monotonicNanos()
        self.rateWindowFrames = 0
        self.rateWindowBytes = 0

        startFeedbackLoop()
        onLog?("RTP sender ready -> \(endpoint.display) (SSRC \(String(format: "%08X", ssrc)))")
        return true
    }

    func stop() {
        running = false
        let fd = sockFd
        sockFd = -1
        if fd >= 0 {
            Darwin.close(fd)
        }
    }

    func sendAccessUnit(_ unit: EncodedAccessUnit) {
        sendQueue.async { [weak self] in
            guard let self, self.running, self.sockFd >= 0 else { return }
            let origin = self.timestampOriginPtsUs ?? unit.ptsUs
            self.timestampOriginPtsUs = origin
            let deltaTicks = Int64((Double(unit.ptsUs - origin) * Double(RtpConstants.clockHz) / 1_000_000.0).rounded())
            let rtpTimestamp = self.timestampBase &+ UInt32(truncatingIfNeeded: deltaTicks)

            var allNals: [[UInt8]] = []
            if unit.isKeyFrame {
                allNals.append(contentsOf: unit.parameterSets)
            }
            allNals.append(contentsOf: unit.nalUnits)
            guard !allNals.isEmpty else { return }

            let extFlags: UInt8 = (unit.isKeyFrame ? RtpConstants.flagKeyFrame : 0) |
                (unit.isKeyFrame && !unit.parameterSets.isEmpty ? RtpConstants.flagCodecConfigurationIncluded : 0)
            let codecFlags: UInt32 = unit.isKeyFrame ? 1 : 0

            var frameBytes = 0
            for (index, nal) in allNals.enumerated() {
                let isLastNal = (index == allNals.count - 1)
                let emitChunk: ([UInt8], Bool, Int) -> Void = { payload, marker, _ in
                    var packet = [UInt8](repeating: 0, count: RtpConstants.headerBytes + payload.count)
                    let seq = self.sequence
                    self.sequence &+= 1
                    RtpConstants.writeHeader(
                        into: &packet,
                        payloadType: unit.codec.rtpPayloadType,
                        marker: marker,
                        sequence: seq,
                        rtpTimestamp: rtpTimestamp,
                        ssrc: self.ssrc,
                        ptsUs: unit.ptsUs,
                        codecFlags: codecFlags,
                        extensionFlags: extFlags
                    )
                    packet.replaceSubrange(RtpConstants.headerBytes..<packet.count, with: payload)
                    self.retransmissionBuffer.recordSent(packet, length: packet.count, sequence: Int(seq), nowNs: BinaryCoding.monotonicNanos())
                    self.sendDatagram(packet)
                    self.packetsSent += 1
                    frameBytes += packet.count
                }
                if unit.codec == .hevc {
                    HevcRtpPacketizer.packetizeNal(nal, payloadCapacity: RtpConstants.payloadCapacity, finalNal: isLastNal, emit: emitChunk)
                } else {
                    H264RtpPacketizer.packetizeNal(nal, payloadCapacity: RtpConstants.payloadCapacity, finalNal: isLastNal, emit: emitChunk)
                }
            }

            self.rateWindowFrames += 1
            self.rateWindowBytes += frameBytes
            let now = BinaryCoding.monotonicNanos()
            let elapsed = now >= self.rateWindowStartNs ? (now - self.rateWindowStartNs) : 0
            if elapsed >= 1_000_000_000 {
                let sec = Double(elapsed) / 1_000_000_000.0
                self.currentFps = Float(Double(self.rateWindowFrames) / sec)
                self.currentBitrateKbps = Int((Double(self.rateWindowBytes) * 8.0 / sec / 1000.0).rounded())
                self.rateWindowStartNs = now
                self.rateWindowFrames = 0
                self.rateWindowBytes = 0
            }
        }
    }

    private func startFeedbackLoop() {
        feedbackQueue.async { [weak self] in
            var buffer = [UInt8](repeating: 0, count: 64)
            var retransmitScratch = [UInt8](repeating: 0, count: RtpConstants.maxPacketBytes)
            while let self, self.running {
                let fd = self.sockFd
                guard fd >= 0 else { break }
                let n = buffer.withUnsafeMutableBytes { raw -> Int in
                    Darwin.recv(fd, raw.baseAddress, raw.count, 0)
                }
                if n == KeyframeFeedbackProtocol.size {
                    let slice = Array(buffer[0..<n])
                    if let kf = KeyframeFeedbackProtocol.decode(slice), kf.ssrc == self.ssrc {
                        if self.keyframeLimiter.allow(nowNs: BinaryCoding.monotonicNanos()) {
                            self.onKeyframeRequested?()
                        }
                        continue
                    }
                    if let nack = NackFeedbackProtocol.decode(slice), nack.ssrc == self.ssrc {
                        let now = BinaryCoding.monotonicNanos()
                        self.receiverLossPermille = nack.lossPermille
                        self.onLossFeedback?(nack.lossPermille, now)
                        if !nack.missingSequences.isEmpty {
                            self.sendQueue.async { [weak self] in
                                guard let self, self.running else { return }
                                for seq in nack.missingSequences {
                                    let len = self.retransmissionBuffer.copyForRetransmit(sequence: seq, nowNs: now, into: &retransmitScratch)
                                    if len > 0 {
                                        self.sendDatagram(Array(retransmitScratch[0..<len]))
                                        self.retransmittedPackets += 1
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private func sendDatagram(_ bytes: [UInt8]) {
        let fd = sockFd
        guard fd >= 0 else { return }
        bytes.withUnsafeBytes { raw in
            var target = destAddr
            withUnsafePointer(to: &target) { addrPtr in
                addrPtr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sockPtr in
                    _ = Darwin.sendto(fd, raw.baseAddress, raw.count, 0, sockPtr, socklen_t(MemoryLayout<sockaddr_in>.size))
                }
            }
        }
    }
}
