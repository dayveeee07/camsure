import Foundation

struct KeyframeRequest: Equatable {
    let reason: Int
    let ssrc: UInt32
    let sequence: UInt32
}

/// Fixed 24-byte big-endian UDP feedback message ("CSKF" v1).
enum KeyframeFeedbackProtocol {
    static let size = 24
    static let magic: UInt32 = 0x4353_4B46 // "CSKF"
    static let version: UInt8 = 1
    static let reasonPacketLoss = 1
    static let reasonDecoderReset = 2
    static let minIntervalNs: UInt64 = 250_000_000

    static func encode(ssrc: UInt32, sequence: UInt32, reason: Int = reasonPacketLoss) -> [UInt8] {
        precondition((reasonPacketLoss...reasonDecoderReset).contains(reason))
        precondition(sequence >= 1)
        var bytes = [UInt8](repeating: 0, count: size)
        BinaryCoding.putBE32(magic, into: &bytes, at: 0)
        bytes[4] = version
        bytes[5] = UInt8(reason)
        BinaryCoding.putBE16(0, into: &bytes, at: 6)
        BinaryCoding.putBE32(ssrc, into: &bytes, at: 8)
        BinaryCoding.putBE32(sequence, into: &bytes, at: 12)
        BinaryCoding.putBE64(0, into: &bytes, at: 16)
        return bytes
    }

    static func decode(_ bytes: [UInt8]) -> KeyframeRequest? {
        guard bytes.count == size else { return nil }
        guard BinaryCoding.readBE32(bytes, at: 0) == magic else { return nil }
        let version = bytes[4]
        let reason = Int(bytes[5])
        let reservedShort = BinaryCoding.readBE16(bytes, at: 6)
        let ssrc = BinaryCoding.readBE32(bytes, at: 8)
        let sequence = BinaryCoding.readBE32(bytes, at: 12)
        let reservedLong = BinaryCoding.readBE64(bytes, at: 16)
        guard version == Self.version,
              (reasonPacketLoss...reasonDecoderReset).contains(reason),
              reservedShort == 0,
              reservedLong == 0,
              sequence != 0 else {
            return nil
        }
        return KeyframeRequest(reason: reason, ssrc: ssrc, sequence: sequence)
    }
}

final class KeyframeRequestLimiter {
    private let lock = NSLock()
    private let minIntervalNs: UInt64
    private var hasApplied = false
    private var lastAppliedNs: UInt64 = 0

    init(minIntervalNs: UInt64 = KeyframeFeedbackProtocol.minIntervalNs) {
        self.minIntervalNs = minIntervalNs
    }

    func allow(nowNs: UInt64) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        if hasApplied && nowNs >= lastAppliedNs && (nowNs - lastAppliedNs) < minIntervalNs {
            return false
        }
        hasApplied = true
        lastAppliedNs = nowNs
        return true
    }
}
