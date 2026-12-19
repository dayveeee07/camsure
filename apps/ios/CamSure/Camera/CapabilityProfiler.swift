import Foundation
import AVFoundation
import UIKit

enum CapabilityProfiler {
    static func buildReportJSON(
        lensOptions: [RemoteLensOption],
        activeLens: String,
        capabilities: CameraControlCapabilities,
        codec: VideoCodecId,
        resolution: ResolutionPreset,
        fps: Int
    ) -> String {
        let report: [String: Any] = [
            "platform": "ios",
            "model": UIDevice.current.model,
            "systemVersion": UIDevice.current.systemVersion,
            "activeLens": activeLens,
            "selectedCodec": codec.rawValue,
            "selectedResolution": resolution.rawValue,
            "selectedFps": fps,
            "lenses": lensOptions.map { ["key": $0.key, "label": $0.label] },
            "controls": [
                "autofocus": capabilities.autofocus,
                "focusLock": capabilities.focusLock,
                "manualFocus": capabilities.maximumFocus != nil,
                "evMin": capabilities.evMin ?? 0,
                "evMax": capabilities.evMax ?? 0,
                "aeLock": capabilities.aeLock,
                "manualExposure": capabilities.manualExposureSupported,
                "isoMin": capabilities.isoMin,
                "isoMax": capabilities.isoMax,
                "exposureTimeMinNs": capabilities.exposureTimeMinNs,
                "exposureTimeMaxNs": capabilities.exposureTimeMaxNs,
                "awbLock": capabilities.awbLock,
                "wbManualKelvin": capabilities.wbManualKelvin,
                "videoStabilization": capabilities.videoStabilizationSupported,
                "torch": capabilities.torchSupported,
                "minZoom": capabilities.minZoom,
                "maxZoom": capabilities.maxZoom
            ]
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: report, options: [.prettyPrinted, .sortedKeys]),
              let string = String(data: data, encoding: .utf8) else {
            return "{}"
        }
        return string
    }
}
