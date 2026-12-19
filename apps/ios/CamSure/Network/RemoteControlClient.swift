import Darwin
import Foundation

/// Outbound TCP control/tally/crew client speaking CSC2 v1 with automatic CSZ1 legacy fallback.
final class RemoteControlClient {
    private let endpoint: FixedReceiverEndpoint
    private let ssrc: UInt32
    private let queue = DispatchQueue(label: "com.camsure.control.tcp", qos: .userInitiated)
    private var sockFd: Int32 = -1
    private var stopped = false
    private let crew: CrewMessages

    var stateProvider: (Int, UInt32, Int64) -> ZoomMessage
    var healthProvider: () -> PhoneHealthTelemetry
    var extraStateProvider: () -> [String: String]
    var onZoomCommand: (Float, @escaping (Bool) -> Void) -> Void
    var onControlCommand: (String, String, @escaping (Bool) -> Void) -> Void
    var onTallyChanged: (Int) -> Void
    var onIdentify: (String) -> Void
    var onStatus: (String) -> Void

    init(
        endpoint: FixedReceiverEndpoint,
        ssrc: UInt32,
        onCrewChanged: @escaping (CrewSnapshot) -> Void
    ) {
        self.endpoint = endpoint
        self.ssrc = ssrc
        self.crew = CrewMessages(changed: onCrewChanged)
        self.stateProvider = { type, req, nonce in ZoomMessage(type: type, ssrc: ssrc, request: req, nonce: nonce) }
        self.healthProvider = { PhoneHealthTelemetry() }
        self.extraStateProvider = { [:] }
        self.onZoomCommand = { _, done in done(false) }
        self.onControlCommand = { _, _, done in done(false) }
        self.onTallyChanged = { _ in }
        self.onIdentify = { _ in }
        self.onStatus = { _ in }
    }

    func start() {
        queue.async { [weak self] in
            self?.runLoop()
        }
    }

    func stop() {
        stopped = true
        let fd = sockFd
        sockFd = -1
        if fd >= 0 {
            Darwin.close(fd)
        }
    }

    func sendCrewReply(expected: CrewSnapshot, reply: CameraReply) -> Bool {
        guard !stopped else { return false }
        return crew.reply(expected: expected, response: reply)
    }

    private func runLoop() {
        var preferV2 = true
        var lastTally = ControlProtocolV2.tallyUnknown
        var lastIdentifySeq: UInt64 = 0

        func notifyTally(_ value: Int) {
            let clamped = (ControlProtocolV2.tallyIdle...ControlProtocolV2.tallyProgram).contains(value)
                ? value : ControlProtocolV2.tallyUnknown
            if clamped != lastTally {
                lastTally = clamped
                onTallyChanged(clamped)
            }
        }

        while !stopped {
            var gotAnyV2 = false
            let fd = connectTcp(endpoint: endpoint)
            if fd < 0 {
                onStatus("Remote control waiting for receiver…")
                Thread.sleep(forTimeInterval: 1.0)
                continue
            }
            self.sockFd = fd
            var noDelay: Int32 = 1
            setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &noDelay, socklen_t(MemoryLayout<Int32>.size))
            var tv = timeval(tv_sec: 2, tv_usec: 0)
            setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

            let nonce = {
                let n = Int64.random(in: Int64.min...Int64.max)
                return n == 0 ? 1 : n
            }()

            if preferV2 {
                var hello = ControlProtocolV2.statusFields(zoom: stateProvider(1, 0, nonce), health: healthProvider())
                for (k, v) in extraStateProvider() { hello[k] = v }
                for (k, v) in crew.statusFields() { hello[k] = v }
                if let frame = ControlProtocolV2.encodeFrame(type: ControlProtocolV2.typeHello, ssrc: ssrc, fields: hello),
                   writeAll(fd: fd, bytes: frame) {
                    var lastReq: UInt32 = 0
                    while !stopped {
                        guard let frame = readCsc2Frame(fd: fd) else { break }
                        gotAnyV2 = true
                        guard frame.ssrc == ssrc,
                              frame.type == ControlProtocolV2.typeCommand || frame.type == ControlProtocolV2.typePoll,
                              let frameNonceRaw = frame.fields["nonce"],
                              let frameNonceU = UInt64(frameNonceRaw),
                              Int64(bitPattern: frameNonceU) == nonce else { break }

                        let tally = frame.fields["tally"].flatMap(Int.init) ?? ControlProtocolV2.tallyUnknown
                        notifyTally(tally)
                        if (ControlProtocolV2.tallyIdle...ControlProtocolV2.tallyProgram).contains(tally) && frame.fields["crew_ui"] == "1" {
                            crew.update(session: nonce, cue: ShotCue.decode(frame.fields["cue"]))
                        } else {
                            crew.update(session: 0, cue: nil)
                        }

                        if let idSeqStr = frame.fields["idseq"], let idSeq = UInt64(idSeqStr), idSeq > lastIdentifySeq {
                            lastIdentifySeq = idSeq
                            onIdentify(frame.fields["idname"] ?? "")
                        }

                        let reqId = frame.fields["req"].flatMap(UInt32.init) ?? 0
                        var accepted = true
                        if frame.type == ControlProtocolV2.typeCommand,
                           let zReqStr = frame.fields["zreq"], let zReq = Float(zReqStr), zReq.isFinite,
                           reqId > lastReq, reqId != 0 {
                            lastReq = reqId
                            let sem = DispatchSemaphore(value: 0)
                            accepted = false
                            onZoomCommand(zReq) { ok in accepted = ok; sem.signal() }
                            _ = sem.wait(timeout: .now() + 1.0)
                        } else if frame.type == ControlProtocolV2.typeCommand,
                                  let cmd = frame.fields["cmd"], !cmd.isEmpty,
                                  reqId > lastReq, reqId != 0 {
                            lastReq = reqId
                            let value = frame.fields["val"] ?? ""
                            let sem = DispatchSemaphore(value: 0)
                            accepted = false
                            onControlCommand(cmd, value) { ok in accepted = ok; sem.signal() }
                            _ = sem.wait(timeout: .now() + 1.0)
                        }

                        let replyType = frame.type == ControlProtocolV2.typeCommand ? ControlProtocolV2.typeAck : ControlProtocolV2.typeStatus
                        let zoomReply = stateProvider(frame.type == ControlProtocolV2.typeCommand ? 4 : 2, reqId, nonce)
                        var replyFields = ControlProtocolV2.statusFields(zoom: zoomReply, health: healthProvider(), statusOverride: accepted ? zoomReply.status : 2)
                        for (k, v) in extraStateProvider() { replyFields[k] = v }
                        for (k, v) in crew.statusFields() { replyFields[k] = v }
                        guard let replyBytes = ControlProtocolV2.encodeFrame(type: replyType, ssrc: ssrc, fields: replyFields),
                              writeAll(fd: fd, bytes: replyBytes) else { break }
                        onStatus("Remote control connected")
                    }
                }
                if !gotAnyV2 { preferV2 = false }
            } else {
                // Legacy CSZ1 fallback
                let hello = stateProvider(1, 0, nonce).encode()
                if writeAll(fd: fd, bytes: hello) {
                    var lastReq: UInt32 = 0
                    while !stopped {
                        guard let bytes = readExact(fd: fd, count: ZoomMessage.size),
                              let cmd = ZoomMessage.decode(bytes),
                              cmd.ssrc == ssrc, cmd.nonce == nonce,
                              cmd.type == 3 || cmd.type == 5 else { break }
                        var accepted = true
                        if cmd.type == 3 && cmd.request > lastReq && cmd.request != 0 {
                            lastReq = cmd.request
                            let sem = DispatchSemaphore(value: 0)
                            accepted = false
                            onZoomCommand(cmd.requested) { ok in accepted = ok; sem.signal() }
                            _ = sem.wait(timeout: .now() + 1.0)
                        }
                        var reply = stateProvider(cmd.type == 3 ? 4 : 2, cmd.request, nonce)
                        if !accepted { reply.status = 2 }
                        guard writeAll(fd: fd, bytes: reply.encode()) else { break }
                        onStatus("Remote zoom connected (legacy)")
                    }
                }
                preferV2 = true
            }

            Darwin.close(fd)
            if self.sockFd == fd { self.sockFd = -1 }
            notifyTally(ControlProtocolV2.tallyUnknown)
            crew.update(session: 0, cue: nil)
            if !stopped {
                Thread.sleep(forTimeInterval: 1.0)
            }
        }
    }

    private func connectTcp(endpoint: FixedReceiverEndpoint) -> Int32 {
        let fd = Darwin.socket(AF_INET, SOCK_STREAM, IPPROTO_TCP)
        guard fd >= 0 else { return -1 }
        var addr = sockaddr_in()
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = endpoint.port.bigEndian
        guard endpoint.host.withCString({ Darwin.inet_pton(AF_INET, $0, &addr.sin_addr) }) == 1 else {
            Darwin.close(fd)
            return -1
        }
        let rc = withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sockPtr in
                Darwin.connect(fd, sockPtr, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        if rc != 0 {
            Darwin.close(fd)
            return -1
        }
        return fd
    }

    private func readCsc2Frame(fd: Int32) -> ControlFrameV2? {
        guard let header = readExact(fd: fd, count: ControlProtocolV2.headerSize) else { return nil }
        guard BinaryCoding.readBE32(header, at: 0) == ControlProtocolV2.magic else { return nil }
        let length = Int(BinaryCoding.readBE32(header, at: 12))
        guard (0...ControlProtocolV2.maxPayload).contains(length) else { return nil }
        guard let payload = length == 0 ? [] : readExact(fd: fd, count: length) else { return nil }
        return ControlProtocolV2.decodeFrame(header + payload)
    }

    private func readExact(fd: Int32, count: Int) -> [UInt8]? {
        var bytes = [UInt8](repeating: 0, count: count)
        var offset = 0
        while offset < count {
            let n = bytes.withUnsafeMutableBytes { raw -> Int in
                Darwin.recv(fd, raw.baseAddress!.advanced(by: offset), count - offset, 0)
            }
            if n <= 0 { return nil }
            offset += n
        }
        return bytes
    }

    private func writeAll(fd: Int32, bytes: [UInt8]) -> Bool {
        var offset = 0
        while offset < bytes.count {
            let n = bytes.withUnsafeBytes { raw -> Int in
                Darwin.send(fd, raw.baseAddress!.advanced(by: offset), bytes.count - offset, 0)
            }
            if n <= 0 { return false }
            offset += n
        }
        return true
    }
}
