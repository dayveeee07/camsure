import Darwin
import Foundation

/// Manages CSWS v1 wireless slot lease acquire, renew, probe, and release over UDP.
final class WirelessSlotLease {
    let endpoint: FixedReceiverEndpoint
    let identity: WirelessSlotIdentity
    let ssrc: UInt32
    private let token: [UInt8]
    private var timer: DispatchSourceTimer?
    private let queue = DispatchQueue(label: "com.camsure.slot.lease")
    private var closed = false

    init(endpoint: FixedReceiverEndpoint, identity: WirelessSlotIdentity, ssrc: UInt32) {
        self.endpoint = endpoint
        self.identity = identity
        self.ssrc = ssrc
        self.token = BinaryCoding.randomBytes(count: 16)
    }

    static func probe(endpoint: FixedReceiverEndpoint, slotId: String, timeoutMs: Int32 = 350) -> Int? {
        guard WirelessSlotProtocol.validId(slotId) else { return nil }
        let req = WirelessSlotProtocol.request(
            operation: WirelessSlotProtocol.opProbe,
            slotId: slotId,
            token: [UInt8](repeating: 0, count: 16),
            installId: UUID(),
            ssrc: 0
        )
        return exchange(endpoint: endpoint, request: req, timeoutMs: timeoutMs)
    }

    func acquire() -> Bool {
        let req = WirelessSlotProtocol.request(
            operation: WirelessSlotProtocol.opAcquire,
            slotId: identity.id,
            token: token,
            installId: identity.installId,
            ssrc: ssrc
        )
        let status = Self.exchange(endpoint: endpoint, request: req, timeoutMs: 800)
        return status == WirelessSlotProtocol.statusGranted || status == WirelessSlotProtocol.statusAvailable
    }

    func startHeartbeat(onLost: @escaping (String) -> Void) {
        queue.async { [weak self] in
            guard let self, !self.closed else { return }
            let timer = DispatchSource.makeTimerSource(queue: self.queue)
            timer.schedule(deadline: .now() + 2.0, repeating: 2.0)
            timer.setEventHandler { [weak self] in
                guard let self, !self.closed else { return }
                let req = WirelessSlotProtocol.request(
                    operation: WirelessSlotProtocol.opRenewWithVideo,
                    slotId: self.identity.id,
                    token: self.token,
                    installId: self.identity.installId,
                    ssrc: self.ssrc
                )
                let status = Self.exchange(endpoint: self.endpoint, request: req, timeoutMs: 600)
                if status == WirelessSlotProtocol.statusDenied || status == WirelessSlotProtocol.statusBusy {
                    onLost("Wireless slot reclaimed by receiver (status \(status ?? -1))")
                }
            }
            self.timer = timer
            timer.resume()
        }
    }

    func close() {
        queue.async { [weak self] in
            guard let self, !self.closed else { return }
            self.closed = true
            self.timer?.cancel()
            self.timer = nil
            let req = WirelessSlotProtocol.request(
                operation: WirelessSlotProtocol.opRelease,
                slotId: self.identity.id,
                token: self.token,
                installId: self.identity.installId,
                ssrc: self.ssrc
            )
            _ = Self.exchange(endpoint: self.endpoint, request: req, timeoutMs: 250)
        }
    }

    private static func exchange(endpoint: FixedReceiverEndpoint, request: [UInt8], timeoutMs: Int32) -> Int? {
        let fd = Darwin.socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
        guard fd >= 0 else { return nil }
        defer { Darwin.close(fd) }

        var tv = timeval(tv_sec: Int(timeoutMs / 1000), tv_usec: __darwin_suseconds_t((timeoutMs % 1000) * 1000))
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

        var addr = sockaddr_in()
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = endpoint.port.bigEndian
        let pton = endpoint.host.withCString { Darwin.inet_pton(AF_INET, $0, &addr.sin_addr) }
        guard pton == 1 else { return nil }

        let sent = request.withUnsafeBytes { raw -> Int in
            var target = addr
            return withUnsafePointer(to: &target) { addrPtr in
                addrPtr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sockPtr in
                    Darwin.sendto(fd, raw.baseAddress, raw.count, 0, sockPtr, socklen_t(MemoryLayout<sockaddr_in>.size))
                }
            }
        }
        guard sent == request.count else { return nil }

        var reply = [UInt8](repeating: 0, count: WirelessSlotProtocol.size)
        let received = reply.withUnsafeMutableBytes { raw -> Int in
            Darwin.recv(fd, raw.baseAddress, raw.count, 0)
        }
        guard received == WirelessSlotProtocol.size else { return nil }
        return WirelessSlotProtocol.responseStatus(reply: reply, request: request)
    }
}
