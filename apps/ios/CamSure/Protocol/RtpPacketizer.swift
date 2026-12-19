import Foundation

enum RtpConstants {
    static let clockHz = 90_000
    static let maxPacketBytes = 1_200
    static let fixedHeaderBytes = 12
    static let extensionHeaderBytes = 4
    static let headerBytes = 32
    static let payloadCapacity = maxPacketBytes - headerBytes // 1168
    static let versionAndExtension: UInt8 = 0x90
    static let rfc8285OneByteProfile: UInt16 = 0xbede
    static let extensionWords: UInt16 = 4
    static let extPtsHeader: UInt8 = 0x17
    static let extCodecFlagsHeader: UInt8 = 0x23
    static let extUnitFlagsHeader: UInt8 = 0x30
    static let flagKeyFrame: UInt8 = 0x01
    static let flagCodecConfigurationIncluded: UInt8 = 0x02

    static func writeHeader(
        into packet: inout [UInt8],
        payloadType: Int,
        marker: Bool,
        sequence: UInt16,
        rtpTimestamp: UInt32,
        ssrc: UInt32,
        ptsUs: Int64,
        codecFlags: UInt32,
        extensionFlags: UInt8
    ) {
        packet[0] = versionAndExtension
        packet[1] = UInt8(payloadType | (marker ? 0x80 : 0))
        BinaryCoding.putBE16(sequence, into: &packet, at: 2)
        BinaryCoding.putBE32(rtpTimestamp, into: &packet, at: 4)
        BinaryCoding.putBE32(ssrc, into: &packet, at: 8)
        BinaryCoding.putBE16(rfc8285OneByteProfile, into: &packet, at: 12)
        BinaryCoding.putBE16(extensionWords, into: &packet, at: 14)
        var ext = fixedHeaderBytes + extensionHeaderBytes
        packet[ext] = extPtsHeader
        ext += 1
        BinaryCoding.putBE64(UInt64(bitPattern: ptsUs), into: &packet, at: ext)
        ext += 8
        packet[ext] = extCodecFlagsHeader
        ext += 1
        BinaryCoding.putBE32(codecFlags, into: &packet, at: ext)
        ext += 4
        packet[ext] = extUnitFlagsHeader
        ext += 1
        packet[ext] = extensionFlags
    }
}

enum H264RtpPacketizer {
    static let nalSps: UInt8 = 7
    static let nalPps: UInt8 = 8
    static let nalIdr: UInt8 = 5
    private static let nalFuA: UInt8 = 28
    private static let fuStart: UInt8 = 0x80
    private static let fuEnd: UInt8 = 0x40

    static func packetizeNal(
        _ nal: [UInt8],
        payloadCapacity: Int = RtpConstants.payloadCapacity,
        finalNal: Bool = true,
        emit: (_ payload: [UInt8], _ marker: Bool, _ fragmentIndex: Int) -> Void
    ) {
        guard !nal.isEmpty else { return }
        if nal.count <= payloadCapacity {
            emit(nal, finalNal, 0)
            return
        }
        guard nal.count >= 2 else { return }
        let header = nal[0]
        let nri = header & 0x60
        let nalType = header & 0x1f
        let fuIndicator = nri | nalFuA
        let fragmentCapacity = payloadCapacity - 2
        var consumed = 1
        var first = true
        var index = 0
        while consumed < nal.count {
            let chunkLen = min(fragmentCapacity, nal.count - consumed)
            let last = (consumed + chunkLen) == nal.count
            var out = [UInt8](repeating: 0, count: chunkLen + 2)
            out[0] = fuIndicator
            out[1] = (first ? fuStart : 0) | (last ? fuEnd : 0) | nalType
            out.replaceSubrange(2..<(2 + chunkLen), with: nal[consumed..<(consumed + chunkLen)])
            emit(out, finalNal && last, index)
            consumed += chunkLen
            first = false
            index += 1
        }
    }
}

enum HevcRtpPacketizer {
    static let nalVps: UInt8 = 32
    static let nalSps: UInt8 = 33
    static let nalPps: UInt8 = 34
    private static let nalFu: UInt8 = 49
    private static let fuStart: UInt8 = 0x80
    private static let fuEnd: UInt8 = 0x40

    static func nalType(_ nal: [UInt8]) -> UInt8? {
        guard let first = nal.first else { return nil }
        return (first >> 1) & 0x3f
    }

    static func isIrap(_ nalType: UInt8) -> Bool {
        (16...23).contains(nalType)
    }

    static func packetizeNal(
        _ nal: [UInt8],
        payloadCapacity: Int = RtpConstants.payloadCapacity,
        finalNal: Bool = true,
        emit: (_ payload: [UInt8], _ marker: Bool, _ fragmentIndex: Int) -> Void
    ) {
        guard !nal.isEmpty else { return }
        if nal.count <= payloadCapacity {
            emit(nal, finalNal, 0)
            return
        }
        guard nal.count >= 3 else { return }
        let b0 = nal[0]
        let b1 = nal[1]
        let type = (b0 >> 1) & 0x3f
        let fuHdr0 = (b0 & 0x81) | (nalFu << 1)
        let fuHdr1 = b1
        let fragmentCapacity = payloadCapacity - 3
        var consumed = 2
        var first = true
        var index = 0
        while consumed < nal.count {
            let chunkLen = min(fragmentCapacity, nal.count - consumed)
            let last = (consumed + chunkLen) == nal.count
            var out = [UInt8](repeating: 0, count: chunkLen + 3)
            out[0] = fuHdr0
            out[1] = fuHdr1
            out[2] = (first ? fuStart : 0) | (last ? fuEnd : 0) | type
            out.replaceSubrange(3..<(3 + chunkLen), with: nal[consumed..<(consumed + chunkLen)])
            emit(out, finalNal && last, index)
            consumed += chunkLen
            first = false
            index += 1
        }
    }
}
