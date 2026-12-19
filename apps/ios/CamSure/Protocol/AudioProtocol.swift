import Foundation

enum AudioCodecPreference: String, CaseIterable, Identifiable {
    case auto = "auto"
    case opus = "opus"
    case pcm = "pcm"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .auto: return "Auto (PCM native on iOS)"
        case .opus: return "Opus (wire-ready)"
        case .pcm: return "Uncompressed PCM (48 kHz)"
        }
    }
}

/// 992-byte little-endian "CSAP" v1 PCM audio packet (10 ms @ 48 kHz mono = 480 samples).
enum CsapPacketProtocol {
    static let magic: UInt32 = 0x5041_5343 // "CSAP" little-endian
    static let version: UInt32 = 1
    static let headerBytes = 32
    static let samplesPerPacket = 480
    static let packetBytes = headerBytes + samplesPerPacket * 2 // 992

    static func encode(
        videoSsrc: UInt32,
        sequence: Int32,
        ptsUs: Int64,
        muted: Bool,
        samples: [Int16]
    ) -> [UInt8] {
        precondition(samples.count == samplesPerPacket)
        var out = [UInt8](repeating: 0, count: packetBytes)
        BinaryCoding.putLE32(magic, into: &out, at: 0)
        BinaryCoding.putLE32(version, into: &out, at: 4)
        BinaryCoding.putLE32(videoSsrc, into: &out, at: 8)
        BinaryCoding.putLE32(UInt32(bitPattern: sequence), into: &out, at: 12)
        BinaryCoding.putLE64(UInt64(bitPattern: ptsUs), into: &out, at: 16)
        BinaryCoding.putLE32(UInt32(samplesPerPacket), into: &out, at: 24)
        BinaryCoding.putLE32(muted ? 1 : 0, into: &out, at: 28)
        if !muted {
            for i in 0..<samplesPerPacket {
                BinaryCoding.putLE16(UInt16(bitPattern: samples[i]), into: &out, at: headerBytes + i * 2)
            }
        }
        return out
    }
}

struct CsaoPacket: Equatable {
    let videoSsrc: UInt32
    let sequence: Int32
    let ptsUs: Int64
    let frameSamples: Int
    let channels: Int
    let muted: Bool
    let primaryPayload: [UInt8]
    let redundantPayload: [UInt8]?
    let redundantPtsUs: Int64
}

/// 40-byte CSAO v1 UDP datagram (little-endian) carrying a 20 ms Opus frame + optional N-1 FEC frame.
enum CsaoPacketProtocol {
    static let magic: UInt32 = 0x4F41_5343 // "CSAO" little-endian
    static let version: UInt32 = 1
    static let headerBytes = 40
    static let frameSamples20Ms = 960
    static let maxOpusPayloadBytes = 512
    static let flagMuted: UInt8 = 0x01
    static let flagHasRedundant: UInt8 = 0x02

    static func encode(
        videoSsrc: UInt32,
        sequence: Int32,
        ptsUs: Int64,
        channels: Int,
        muted: Bool,
        primaryPayload: [UInt8],
        redundantPayload: [UInt8]? = nil,
        redundantPtsUs: Int64 = 0,
        frameSamples: Int = frameSamples20Ms
    ) -> [UInt8]? {
        guard channels == 1 || channels == 2 else { return nil }
        guard frameSamples == frameSamples20Ms else { return nil }
        guard ptsUs >= 0 && ptsUs <= Int64.max / 1000 else { return nil }

        let effectivePrimary = muted ? [] : primaryPayload
        let effectiveRedundant = muted ? nil : redundantPayload
        if !muted {
            guard (1...maxOpusPayloadBytes).contains(effectivePrimary.count) else { return nil }
            if let red = effectiveRedundant {
                guard (1...maxOpusPayloadBytes).contains(red.count), redundantPtsUs >= 0, redundantPtsUs < ptsUs else {
                    return nil
                }
            }
        }
        let flags = (muted ? flagMuted : 0) | (effectiveRedundant != nil ? flagHasRedundant : 0)
        let redLen = effectiveRedundant?.count ?? 0
        let redPts = effectiveRedundant != nil ? redundantPtsUs : 0
        var out = [UInt8](repeating: 0, count: headerBytes + effectivePrimary.count + redLen)
        BinaryCoding.putLE32(magic, into: &out, at: 0)
        BinaryCoding.putLE32(version, into: &out, at: 4)
        BinaryCoding.putLE32(videoSsrc, into: &out, at: 8)
        BinaryCoding.putLE32(UInt32(bitPattern: sequence), into: &out, at: 12)
        BinaryCoding.putLE64(UInt64(bitPattern: ptsUs), into: &out, at: 16)
        BinaryCoding.putLE16(UInt16(frameSamples), into: &out, at: 24)
        out[26] = UInt8(channels)
        out[27] = flags
        BinaryCoding.putLE16(UInt16(effectivePrimary.count), into: &out, at: 28)
        BinaryCoding.putLE16(UInt16(redLen), into: &out, at: 30)
        BinaryCoding.putLE64(UInt64(bitPattern: redPts), into: &out, at: 32)
        if !effectivePrimary.isEmpty {
            out.replaceSubrange(headerBytes..<(headerBytes + effectivePrimary.count), with: effectivePrimary)
        }
        if let red = effectiveRedundant {
            let start = headerBytes + effectivePrimary.count
            out.replaceSubrange(start..<(start + red.count), with: red)
        }
        return out
    }

    static func decode(_ bytes: [UInt8]) -> CsaoPacket? {
        guard bytes.count >= headerBytes else { return nil }
        guard BinaryCoding.readLE32(bytes, at: 0) == magic,
              BinaryCoding.readLE32(bytes, at: 4) == version else { return nil }
        let videoSsrc = BinaryCoding.readLE32(bytes, at: 8)
        let sequence = Int32(bitPattern: BinaryCoding.readLE32(bytes, at: 12))
        let ptsUs = Int64(bitPattern: BinaryCoding.readLE64(bytes, at: 16))
        let frameSamples = Int(BinaryCoding.readLE16(bytes, at: 24))
        let channels = Int(bytes[26])
        let flags = bytes[27]
        let primaryLen = Int(BinaryCoding.readLE16(bytes, at: 28))
        let redundantLen = Int(BinaryCoding.readLE16(bytes, at: 30))
        let redundantPtsUs = Int64(bitPattern: BinaryCoding.readLE64(bytes, at: 32))

        guard ptsUs >= 0, ptsUs <= Int64.max / 1000 else { return nil }
        guard frameSamples == frameSamples20Ms, channels == 1 || channels == 2 else { return nil }
        guard (flags & ~(flagMuted | flagHasRedundant)) == 0 else { return nil }
        let muted = (flags & flagMuted) != 0
        let hasRedundant = (flags & flagHasRedundant) != 0
        if muted {
            guard !hasRedundant, primaryLen == 0, redundantLen == 0, redundantPtsUs == 0 else { return nil }
        } else {
            guard (1...maxOpusPayloadBytes).contains(primaryLen) else { return nil }
            if hasRedundant {
                guard (1...maxOpusPayloadBytes).contains(redundantLen), redundantPtsUs >= 0, redundantPtsUs < ptsUs else {
                    return nil
                }
            } else if redundantLen != 0 || redundantPtsUs != 0 {
                return nil
            }
        }
        guard headerBytes + primaryLen + redundantLen == bytes.count else { return nil }
        let primary = primaryLen == 0 ? [] : Array(bytes[headerBytes..<(headerBytes + primaryLen)])
        let redundant = redundantLen == 0 ? nil : Array(bytes[(headerBytes + primaryLen)..<bytes.count])
        return CsaoPacket(
            videoSsrc: videoSsrc,
            sequence: sequence,
            ptsUs: ptsUs,
            frameSamples: frameSamples,
            channels: channels,
            muted: muted,
            primaryPayload: primary,
            redundantPayload: redundant,
            redundantPtsUs: redundantPtsUs
        )
    }
}

final class StaggeredAudioRedundancy {
    private var previousPacket: [UInt8]?

    func onSend(currentPacket: [UInt8], muted: Bool, enabled: Bool) -> [UInt8]? {
        if !enabled || muted {
            previousPacket = nil
            return nil
        }
        let repeatPacket = previousPacket
        previousPacket = currentPacket
        return repeatPacket
    }

    func clear() {
        previousPacket = nil
    }
}

final class OpusRedundancyState {
    private var prevPayload: [UInt8]?
    private var prevPtsUs: Int64 = 0

    func next(payload: [UInt8], ptsUs: Int64, muted: Bool) -> ([UInt8]?, Int64) {
        if muted {
            clear()
            return (nil, 0)
        }
        let out = (prevPayload, prevPtsUs)
        prevPayload = payload
        prevPtsUs = ptsUs
        return out
    }

    func clear() {
        prevPayload = nil
        prevPtsUs = 0
    }
}
