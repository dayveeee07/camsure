import Foundation

struct NackFeedbackMessage: Equatable {
    let missingSequences: [Int]
    let lossPermille: Int
    let ssrc: UInt32
    let feedbackSeq: UInt32
    let jitterUs: UInt32
}

/// 24-byte CSNK v1 UDP selective NACK and receiver telemetry datagram (big-endian).
enum NackFeedbackProtocol {
    static let size = 24
    static let magic: UInt32 = 0x4353_4E4B // "CSNK"
    static let version: UInt8 = 1
    static let maxMissingCount = 17
    static let maxLossPermille = 1000

    static func encode(
        ssrc: UInt32,
        feedbackSeq: UInt32,
        missingSequences: [Int] = [],
        lossPermille: Int = 0,
        jitterUs: UInt32 = 0
    ) -> [UInt8] {
        precondition(feedbackSeq >= 1)
        precondition((0...maxLossPermille).contains(lossPermille))

        var seen = Set<Int>()
        var unique: [Int] = []
        for raw in missingSequences {
            let masked = raw & 0xffff
            if seen.insert(masked).inserted {
                unique.append(masked)
            }
        }

        var missingCount = 0
        var baseSeq = 0
        var extraBitmap = 0
        if let first = unique.first {
            baseSeq = first
            missingCount = 1
            for seq in unique.dropFirst() {
                let delta = (seq - baseSeq) & 0xffff
                if (1...16).contains(delta) {
                    let bit = 1 << (delta - 1)
                    if (extraBitmap & bit) == 0 {
                        extraBitmap |= bit
                        missingCount += 1
                    }
                }
            }
        }

        var bytes = [UInt8](repeating: 0, count: size)
        BinaryCoding.putBE32(magic, into: &bytes, at: 0)
        bytes[4] = version
        bytes[5] = UInt8(missingCount)
        BinaryCoding.putBE16(UInt16(lossPermille), into: &bytes, at: 6)
        BinaryCoding.putBE32(ssrc, into: &bytes, at: 8)
        BinaryCoding.putBE32(feedbackSeq, into: &bytes, at: 12)
        BinaryCoding.putBE16(UInt16(baseSeq), into: &bytes, at: 16)
        BinaryCoding.putBE16(UInt16(extraBitmap), into: &bytes, at: 18)
        BinaryCoding.putBE32(jitterUs, into: &bytes, at: 20)
        return bytes
    }

    static func decode(_ bytes: [UInt8]) -> NackFeedbackMessage? {
        guard bytes.count == size else { return nil }
        guard BinaryCoding.readBE32(bytes, at: 0) == magic else { return nil }
        let version = bytes[4]
        let missingCount = Int(bytes[5])
        let lossPermille = Int(BinaryCoding.readBE16(bytes, at: 6))
        let ssrc = BinaryCoding.readBE32(bytes, at: 8)
        let feedbackSeq = BinaryCoding.readBE32(bytes, at: 12)
        let baseSeq = Int(BinaryCoding.readBE16(bytes, at: 16))
        let extraBitmap = Int(BinaryCoding.readBE16(bytes, at: 18))
        let jitterUs = BinaryCoding.readBE32(bytes, at: 20)

        guard version == Self.version, feedbackSeq != 0, lossPermille <= maxLossPermille else {
            return nil
        }

        var missing: [Int] = []
        if missingCount == 0 {
            guard baseSeq == 0, extraBitmap == 0 else { return nil }
        } else {
            guard missingCount <= maxMissingCount,
                  missingCount == 1 + extraBitmap.nonzeroBitCount else {
                return nil
            }
            missing.reserveCapacity(missingCount)
            missing.append(baseSeq)
            for bit in 0..<16 {
                if ((extraBitmap >> bit) & 1) != 0 {
                    missing.append((baseSeq + 1 + bit) & 0xffff)
                }
            }
        }
        return NackFeedbackMessage(
            missingSequences: missing,
            lossPermille: lossPermille,
            ssrc: ssrc,
            feedbackSeq: feedbackSeq,
            jitterUs: jitterUs
        )
    }
}

/// Fixed-slot circular RTP retransmission buffer.
final class RtpRetransmissionBuffer {
    private final class Slot {
        var bytes: [UInt8]
        var valid = false
        var sequence = 0
        var length = 0
        var firstSentAtNs: UInt64 = 0
        var lastSentAtNs: UInt64 = 0

        init(maxPacketBytes: Int) {
            bytes = [UInt8](repeating: 0, count: maxPacketBytes)
        }
    }

    private let lock = NSLock()
    private let mask: Int
    private let maxPacketBytes: Int
    private let minRetransmitIntervalNs: UInt64
    private let maxPacketAgeNs: UInt64
    private let slots: [Slot]

    init(
        capacity: Int = 256,
        maxPacketBytes: Int = 1200,
        minRetransmitIntervalNs: UInt64 = 8_000_000,
        maxPacketAgeNs: UInt64 = 150_000_000
    ) {
        precondition(capacity > 0 && (capacity & (capacity - 1)) == 0)
        self.mask = capacity - 1
        self.maxPacketBytes = maxPacketBytes
        self.minRetransmitIntervalNs = minRetransmitIntervalNs
        self.maxPacketAgeNs = maxPacketAgeNs
        self.slots = (0..<capacity).map { _ in Slot(maxPacketBytes: maxPacketBytes) }
    }

    func recordSent(_ packet: [UInt8], length: Int, sequence: Int, nowNs: UInt64) {
        guard length > 0, length <= maxPacketBytes else { return }
        let seq = sequence & 0xffff
        lock.lock()
        let slot = slots[seq & mask]
        slot.bytes.replaceSubrange(0..<length, with: packet[0..<length])
        slot.sequence = seq
        slot.length = length
        slot.firstSentAtNs = nowNs
        slot.lastSentAtNs = nowNs
        slot.valid = true
        lock.unlock()
    }

    func copyForRetransmit(sequence: Int, nowNs: UInt64, into destination: inout [UInt8]) -> Int {
        let seq = sequence & 0xffff
        lock.lock()
        defer { lock.unlock() }
        let slot = slots[seq & mask]
        guard slot.valid, slot.sequence == seq, slot.length > 0, slot.length <= destination.count else {
            return 0
        }
        guard nowNs >= slot.firstSentAtNs, (nowNs - slot.firstSentAtNs) <= maxPacketAgeNs else {
            return 0
        }
        guard nowNs >= slot.lastSentAtNs, (nowNs - slot.lastSentAtNs) >= minRetransmitIntervalNs else {
            return 0
        }
        destination.replaceSubrange(0..<slot.length, with: slot.bytes[0..<slot.length])
        slot.lastSentAtNs = nowNs
        return slot.length
    }
}
