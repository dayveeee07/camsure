import Foundation

/// Setup-only 96-byte "CSWS" v1 wireless slot lease protocol.
/// Bytes 24..55 are a stable ASCII hex OBS slot UUID.
enum WirelessSlotProtocol {
    static let size = 96
    static let version: UInt8 = 1
    static let opProbe = 1
    static let opAcquire = 2
    static let opRenew = 3
    static let opRelease = 4
    static let opRenewWithVideo = 5

    static let statusAvailable = 0
    static let statusGranted = 1
    static let statusBusy = 2
    static let statusReleased = 3
    static let statusDenied = 4
    static let statusLiveVideo = 5

    static func validId(_ value: String) -> Bool {
        guard value.count == 32 else { return false }
        return value.utf8.allSatisfy { b in
            (b >= 0x30 && b <= 0x39) || (b >= 0x61 && b <= 0x66)
        }
    }

    static func request(
        operation: Int,
        slotId: String,
        token: [UInt8],
        installId: UUID,
        ssrc: UInt32
    ) -> [UInt8] {
        precondition((1...opRenewWithVideo).contains(operation))
        precondition(validId(slotId))
        precondition(token.count == 16)

        var bytes = [UInt8](repeating: 0, count: size)
        bytes[0] = 0x43 // 'C'
        bytes[1] = 0x53 // 'S'
        bytes[2] = 0x57 // 'W'
        bytes[3] = 0x53 // 'S'
        bytes[4] = version
        bytes[5] = UInt8(operation)

        let nonce = BinaryCoding.randomBytes(count: 16)
        bytes.replaceSubrange(8..<24, with: nonce)

        let idBytes = Array(slotId.utf8)
        bytes.replaceSubrange(24..<56, with: idBytes)
        bytes.replaceSubrange(56..<72, with: token)

        withUnsafeBytes(of: installId.uuid) { raw in
            for i in 0..<16 {
                bytes[72 + i] = raw[i]
            }
        }
        BinaryCoding.putBE32(ssrc, into: &bytes, at: 88)
        return bytes
    }

    static func responseStatus(reply: [UInt8], request: [UInt8]) -> Int? {
        guard reply.count >= size, request.count == size else { return nil }
        guard reply[0..<5] == request[0..<5] else { return nil }
        guard reply[5] == (request[5] | 0x80) else { return nil }
        guard reply[7] == 0 else { return nil }
        guard reply[8..<96] == request[8..<96] else { return nil }
        let status = Int(reply[6])
        if (0...4).contains(status) { return status }
        if Int(request[5]) == opRenewWithVideo && status == statusLiveVideo { return status }
        return nil
    }
}

struct WirelessSlotIdentity: Equatable, Hashable {
    let id: String
    let installId: UUID
}
