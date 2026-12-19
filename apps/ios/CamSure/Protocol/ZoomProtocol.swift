import Foundation

/// Fixed 64-byte big-endian "CSZ1" zoom message.
struct ZoomMessage: Equatable {
    static let magic: UInt32 = 0x4353_5A31 // "CSZ1"
    static let size = 64

    let type: Int
    let ssrc: UInt32
    let request: UInt32
    let nonce: Int64
    var minimum: Float = 0
    var maximum: Float = 0
    var requested: Float = 1
    var submitted: Float = 1
    var reported: Float = .nan
    var status: Int = 0

    func encode() -> [UInt8] {
        var bytes = [UInt8](repeating: 0, count: Self.size)
        BinaryCoding.putBE32(Self.magic, into: &bytes, at: 0)
        BinaryCoding.putBE32(UInt32(type), into: &bytes, at: 4)
        BinaryCoding.putBE32(ssrc, into: &bytes, at: 8)
        BinaryCoding.putBE32(request, into: &bytes, at: 12)
        BinaryCoding.putBE64(UInt64(bitPattern: nonce), into: &bytes, at: 16)
        BinaryCoding.putBEFloat(minimum, into: &bytes, at: 24)
        BinaryCoding.putBEFloat(maximum, into: &bytes, at: 28)
        BinaryCoding.putBEFloat(requested, into: &bytes, at: 32)
        BinaryCoding.putBEFloat(submitted, into: &bytes, at: 36)
        BinaryCoding.putBEFloat(reported, into: &bytes, at: 40)
        BinaryCoding.putBE32(UInt32(status), into: &bytes, at: 44)
        return bytes
    }

    static func decode(_ bytes: [UInt8]) -> ZoomMessage? {
        guard bytes.count == size else { return nil }
        guard BinaryCoding.readBE32(bytes, at: 0) == magic else { return nil }
        let type = Int(BinaryCoding.readBE32(bytes, at: 4))
        let ssrc = BinaryCoding.readBE32(bytes, at: 8)
        let request = BinaryCoding.readBE32(bytes, at: 12)
        let nonce = Int64(bitPattern: BinaryCoding.readBE64(bytes, at: 16))
        let minimum = BinaryCoding.readBEFloat(bytes, at: 24)
        let maximum = BinaryCoding.readBEFloat(bytes, at: 28)
        let requested = BinaryCoding.readBEFloat(bytes, at: 32)
        let submitted = BinaryCoding.readBEFloat(bytes, at: 36)
        let reported = BinaryCoding.readBEFloat(bytes, at: 40)
        let status = Int(BinaryCoding.readBE32(bytes, at: 44))
        guard (1...5).contains(type), (0...4).contains(status) else { return nil }
        guard bytes[48..<64].allSatisfy({ $0 == 0 }) else { return nil }
        guard minimum.isFinite, maximum.isFinite, requested.isFinite, submitted.isFinite else { return nil }
        guard reported.isNaN || reported.isFinite else { return nil }
        return ZoomMessage(
            type: type,
            ssrc: ssrc,
            request: request,
            nonce: nonce,
            minimum: minimum,
            maximum: maximum,
            requested: requested,
            submitted: submitted,
            reported: reported,
            status: status
        )
    }

    static func == (lhs: ZoomMessage, rhs: ZoomMessage) -> Bool {
        lhs.type == rhs.type &&
        lhs.ssrc == rhs.ssrc &&
        lhs.request == rhs.request &&
        lhs.nonce == rhs.nonce &&
        lhs.minimum == rhs.minimum &&
        lhs.maximum == rhs.maximum &&
        lhs.requested == rhs.requested &&
        lhs.submitted == rhs.submitted &&
        ((lhs.reported.isNaN && rhs.reported.isNaN) || lhs.reported == rhs.reported) &&
        lhs.status == rhs.status
    }
}
