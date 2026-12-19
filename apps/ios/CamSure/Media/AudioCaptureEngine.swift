import AVFoundation
import Darwin
import Foundation

/// Captures 48 kHz mono 16-bit PCM via AVAudioEngine and streams 992-byte CSAP packets over UDP
/// with Wi-Fi staggered N-1 redundancy and instant mute clearing.
final class AudioCaptureEngine {
    private let engine = AVAudioEngine()
    private let sendQueue = DispatchQueue(label: "com.camsure.audio.send", qos: .userInteractive)
    private let redundancy = StaggeredAudioRedundancy()
    private var sockFd: Int32 = -1
    private var destAddr = sockaddr_in()
    private var videoSsrc: UInt32 = 0
    private var sequence: Int32 = 0
    private var sampleBuffer: [Int16] = []
    private var running = false
    private(set) var muted = false

    var onMeter: ((Float, Bool) -> Void)?
    var onLog: ((String) -> Void)?

    func setMuted(_ value: Bool) {
        muted = value
        if value {
            sendQueue.async { [weak self] in
                self?.redundancy.clear()
            }
        }
    }

    func start(endpoint: FixedReceiverEndpoint, videoSsrc: UInt32, initiallyMuted: Bool) {
        stop()
        self.videoSsrc = videoSsrc
        self.muted = initiallyMuted
        self.sequence = 0
        self.sampleBuffer.removeAll(keepingCapacity: true)

        let fd = Darwin.socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
        guard fd >= 0 else {
            onLog?("Audio UDP socket open failed")
            return
        }
        var tos: Int32 = 0xB8 // DSCP EF
        setsockopt(fd, IPPROTO_IP, IP_TOS, &tos, socklen_t(MemoryLayout<Int32>.size))
        self.sockFd = fd

        var addr = sockaddr_in()
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = endpoint.port.bigEndian
        _ = endpoint.host.withCString { Darwin.inet_pton(AF_INET, $0, &addr.sin_addr) }
        self.destAddr = addr

        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playAndRecord, mode: .measurement, options: [.defaultToSpeaker, .allowBluetooth])
            try session.setPreferredSampleRate(48_000)
            try session.setPreferredIOBufferDuration(0.01)
            try session.setActive(true)
        } catch {
            onLog?("AVAudioSession setup warning: \(error.localizedDescription)")
        }

        let inputNode = engine.inputNode
        let inputFormat = inputNode.outputFormat(forBus: 0)
        guard let targetFormat = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 48_000, channels: 1, interleaved: true) else {
            onLog?("Failed to create 48 kHz Int16 audio format")
            return
        }
        let converter = AVAudioConverter(from: inputFormat, to: targetFormat)

        inputNode.removeTap(onBus: 0)
        inputNode.installTap(onBus: 0, bufferSize: 512, format: inputFormat) { [weak self] buffer, _ in
            guard let self, self.running else { return }
            self.processInputBuffer(buffer, converter: converter, targetFormat: targetFormat)
        }

        do {
            try engine.start()
            running = true
            onLog?("Microphone CSAP 48 kHz stream started -> \(endpoint.display)")
        } catch {
            onLog?("AVAudioEngine start failed: \(error.localizedDescription)")
            stop()
        }
    }

    func stop() {
        running = false
        engine.inputNode.removeTap(onBus: 0)
        if engine.isRunning {
            engine.stop()
        }
        sendQueue.async { [weak self] in
            guard let self else { return }
            self.redundancy.clear()
            if self.sockFd >= 0 {
                Darwin.close(self.sockFd)
                self.sockFd = -1
            }
        }
    }

    private func processInputBuffer(_ buffer: AVAudioPCMBuffer, converter: AVAudioConverter?, targetFormat: AVAudioFormat) {
        guard let converter else { return }
        let ratio = 48_000.0 / max(1.0, buffer.format.sampleRate)
        let outCap = AVAudioFrameCount(Double(buffer.frameLength) * ratio + 64)
        guard let converted = AVAudioPCMBuffer(pcmFormat: targetFormat, frameCapacity: outCap) else { return }

        var provided = false
        var error: NSError?
        converter.convert(to: converted, error: &error) { _, outStatus in
            if provided {
                outStatus.pointee = .noDataNow
                return nil
            }
            provided = true
            outStatus.pointee = .haveData
            return buffer
        }
        guard error == nil, let ptr = converted.int16ChannelData?[0] else { return }
        let count = Int(converted.frameLength)
        let chunk = UnsafeBufferPointer(start: ptr, count: count)

        let isMuted = self.muted
        var peak: Int32 = 0
        if !isMuted {
            for s in chunk {
                let a = abs(Int32(s))
                if a > peak { peak = a }
            }
        }
        let normalized = min(1.0, Float(peak) / 32768.0)
        let clipped = peak >= 32000
        onMeter?(isMuted ? 0 : normalized, isMuted ? false : clipped)

        sendQueue.async { [weak self] in
            guard let self, self.running, self.sockFd >= 0 else { return }
            self.sampleBuffer.append(contentsOf: chunk)
            while self.sampleBuffer.count >= CsapPacketProtocol.samplesPerPacket {
                let block = Array(self.sampleBuffer.prefix(CsapPacketProtocol.samplesPerPacket))
                self.sampleBuffer.removeFirst(CsapPacketProtocol.samplesPerPacket)
                let ptsUs = BinaryCoding.monotonicMicros()
                let seq = self.sequence
                self.sequence &+= 1
                let packet = CsapPacketProtocol.encode(
                    videoSsrc: self.videoSsrc,
                    sequence: seq,
                    ptsUs: ptsUs,
                    muted: self.muted,
                    samples: block
                )
                self.sendDatagram(packet)
                if let repeatPacket = self.redundancy.onSend(currentPacket: packet, muted: self.muted, enabled: true) {
                    self.sendDatagram(repeatPacket)
                }
            }
        }
    }

    private func sendDatagram(_ bytes: [UInt8]) {
        guard sockFd >= 0 else { return }
        bytes.withUnsafeBytes { raw in
            var target = destAddr
            withUnsafePointer(to: &target) { addrPtr in
                addrPtr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sockPtr in
                    _ = Darwin.sendto(sockFd, raw.baseAddress, raw.count, 0, sockPtr, socklen_t(MemoryLayout<sockaddr_in>.size))
                }
            }
        }
    }
}
