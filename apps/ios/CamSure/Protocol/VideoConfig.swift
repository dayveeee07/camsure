import Foundation

enum VideoCodecId: String, CaseIterable, Identifiable {
    case h264 = "h264"
    case hevc = "hevc"

    var id: String { rawValue }

    var rtpPayloadType: Int {
        switch self {
        case .h264: return 96
        case .hevc: return 97
        }
    }

    var label: String {
        switch self {
        case .h264: return "H.264"
        case .hevc: return "HEVC"
        }
    }
}

enum VideoCodecPreference: String, CaseIterable, Identifiable {
    case auto = "auto"
    case h264 = "h264"
    case hevc = "hevc"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .auto: return "Auto (H.264 · HEVC for 4K)"
        case .h264: return "H.264 (AVC)"
        case .hevc: return "HEVC (H.265)"
        }
    }
}

enum ResolutionPreset: String, CaseIterable, Identifiable {
    case p720 = "720p"
    case p1080 = "1080p"
    case p4k = "4k"

    var id: String { rawValue }

    var width: Int {
        switch self {
        case .p720: return 1280
        case .p1080: return 1920
        case .p4k: return 3840
        }
    }

    var height: Int {
        switch self {
        case .p720: return 720
        case .p1080: return 1080
        case .p4k: return 2160
        }
    }

    var label: String {
        switch self {
        case .p720: return "720p"
        case .p1080: return "1080p"
        case .p4k: return "4K"
        }
    }
}

enum BitratePreset: Int, CaseIterable, Identifiable {
    case auto = 0
    case mbps4 = 4_000_000
    case mbps6 = 6_000_000
    case mbps8 = 8_000_000
    case mbps12 = 12_000_000
    case mbps16 = 16_000_000
    case mbps20 = 20_000_000
    case mbps28 = 28_000_000
    case mbps35 = 35_000_000

    var id: Int { rawValue }

    var label: String {
        switch self {
        case .auto: return "Auto (8 Mbps @ 1080p)"
        case .mbps4: return "4 Mbps (multi-cam Wi-Fi)"
        case .mbps6: return "6 Mbps"
        case .mbps8: return "8 Mbps"
        case .mbps12: return "12 Mbps"
        case .mbps16: return "16 Mbps (studio)"
        case .mbps20: return "20 Mbps (4K HEVC)"
        case .mbps28: return "28 Mbps (4K)"
        case .mbps35: return "35 Mbps (4K studio)"
        }
    }

    static func resolveBitrateBps(
        preset: BitratePreset,
        width: Int,
        height: Int,
        codec: VideoCodecId
    ) -> Int {
        if preset != .auto { return preset.rawValue }
        var scaled = 8_000_000.0 * Double(width) * Double(height) / (1920.0 * 1080.0)
        if codec == .hevc { scaled *= 0.70 }
        return max(1_500_000, Int(scaled.rounded()))
    }
}

func resolveEffectiveCodec(
    preference: VideoCodecPreference,
    width: Int,
    height: Int,
    receiverSupportsHevc: Bool
) -> VideoCodecId {
    switch preference {
    case .h264: return .h264
    case .hevc: return receiverSupportsHevc ? .hevc : .h264
    case .auto: return ((width > 1920 || height > 1080) && receiverSupportsHevc) ? .hevc : .h264
    }
}

/// Simple bounded AIMD adaptive bitrate controller driven by CSNK loss/jitter feedback.
final class AdaptiveBitrateController {
    private let baseBps: Int
    private let minBps: Int
    private(set) var currentBps: Int
    private var lastChangeNs: UInt64 = 0
    private var cleanWindows = 0

    init(baseBps: Int) {
        self.baseBps = max(1_500_000, baseBps)
        self.minBps = max(1_200_000, baseBps / 3)
        self.currentBps = self.baseBps
    }

    func update(lossPermille: Int, nowNs: UInt64) -> Int? {
        guard nowNs >= lastChangeNs, (nowNs - lastChangeNs) >= 1_500_000_000 else { return nil }
        if lossPermille >= 30 {
            let next = max(minBps, Int(Double(currentBps) * 0.75))
            cleanWindows = 0
            if next != currentBps {
                currentBps = next
                lastChangeNs = nowNs
                return next
            }
        } else if lossPermille <= 5 {
            cleanWindows += 1
            if cleanWindows >= 3 && currentBps < baseBps {
                let next = min(baseBps, currentBps + max(250_000, baseBps / 10))
                cleanWindows = 0
                if next != currentBps {
                    currentBps = next
                    lastChangeNs = nowNs
                    return next
                }
            }
        } else {
            cleanWindows = 0
        }
        return nil
    }
}
