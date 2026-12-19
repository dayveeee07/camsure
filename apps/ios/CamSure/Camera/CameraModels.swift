import Foundation

enum ExposureMode: String, CaseIterable, Identifiable {
    case auto = "auto"
    case manual = "manual"
    var id: String { rawValue }
    var label: String { self == .auto ? "AUTO" : "MAN" }
}

enum WhiteBalanceMode: String, CaseIterable, Identifiable {
    case auto = "auto"
    case incandescent = "incandescent"
    case fluorescent = "fluorescent"
    case warmFluorescent = "warm_fluorescent"
    case daylight = "daylight"
    case cloudy = "cloudy"
    case shade = "shade"
    case manual = "manual"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .auto: return "Auto"
        case .incandescent: return "Bulbs"
        case .fluorescent: return "Fluorescent"
        case .warmFluorescent: return "Warm Fluo"
        case .daylight: return "Daylight"
        case .cloudy: return "Cloudy"
        case .shade: return "Shade"
        case .manual: return "Kelvin"
        }
    }

    var kelvinValue: Int? {
        switch self {
        case .auto, .manual: return nil
        case .incandescent: return 2800
        case .fluorescent: return 4200
        case .warmFluorescent: return 3200
        case .daylight: return 5500
        case .cloudy: return 6500
        case .shade: return 7500
        }
    }

    static func snapKelvin(_ kelvin: Int) -> Int {
        let clamped = min(max(kelvin, 2500), 8000)
        let steps = Int((Double(clamped - 2500) / 100.0).rounded())
        return min(max(2500 + steps * 100, 2500), 8000)
    }
}

enum AntiBandingMode: String, CaseIterable, Identifiable {
    case auto = "auto"
    case hz50 = "50hz"
    case hz60 = "60hz"
    case off = "off"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .auto: return "Auto"
        case .hz50: return "50 Hz"
        case .hz60: return "60 Hz"
        case .off: return "Off"
        }
    }
}

enum StabilizationChoice: String, CaseIterable, Identifiable {
    case `default` = "default"
    case on = "on"
    case off = "off"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .default: return "Auto"
        case .on: return "On"
        case .off: return "Off"
        }
    }
}

enum FramingGuideMode: String, CaseIterable, Identifiable {
    case off = "Off"
    case thirds = "Thirds"
    case crosshair = "Center"
    case both = "Both"
    var id: String { rawValue }
}

struct CameraControlCapabilities: Equatable {
    var autofocus = false
    var focusLock = false
    var maximumFocus: Float? = nil
    var evMin: Int? = nil
    var evMax: Int? = nil
    var evStep: Float = 0.3333
    var aeLock = false
    var manualExposureSupported = false
    var isoMin: Int = 50
    var isoMax: Int = 3200
    var exposureTimeMinNs: Int64 = 100_000
    var exposureTimeMaxNs: Int64 = 33_333_333
    var awbLock = false
    var wbPresets: [WhiteBalanceMode] = [.auto]
    var wbManualKelvin = false
    var opticalStabilizationSupported = false
    var videoStabilizationSupported = false
    var antiBandingModes: [AntiBandingMode] = []
    var torchSupported = false
    var minZoom: Float = 1.0
    var maxZoom: Float = 1.0
}

struct CameraControlValues: Equatable {
    var focusDistance: Float? = nil
    var focusLocked = false
    var exposureStepIndex = 0
    var exposureMode: ExposureMode = .auto
    var iso: Int? = nil
    var exposureTimeNs: Int64? = nil
    var aeLock = false
    var awbLock = false
    var torch = false
    var wbMode: WhiteBalanceMode = .auto
    var wbKelvin = 4500
    var antiBanding: AntiBandingMode = .auto
    var opticalStabilization: StabilizationChoice = .default
    var videoStabilization: StabilizationChoice = .default
    var zoom: Float = 1.0
}

extension ControlProtocolV2 {
    static func applyRemoteCommand(
        cmd: String,
        value: String,
        capabilities: CameraControlCapabilities,
        current: CameraControlValues
    ) -> CameraControlValues? {
        var next = current
        switch cmd {
        case "af_trigger":
            guard capabilities.autofocus else { return nil }
            next.focusDistance = nil
            next.focusLocked = false
        case "focus_lock":
            guard capabilities.focusLock else { return nil }
            guard value == "1" || value == "0" else { return nil }
            next.focusDistance = nil
            next.focusLocked = (value == "1")
        case "focus_dist":
            if value == "auto" {
                guard capabilities.autofocus || capabilities.maximumFocus != nil else { return nil }
                next.focusDistance = nil
                next.focusLocked = false
            } else {
                guard let maxFocus = capabilities.maximumFocus,
                      let diopters = Float(value), diopters.isFinite else { return nil }
                next.focusDistance = min(max(diopters, 0), maxFocus)
                next.focusLocked = false
            }
        case "ev":
            guard let evMin = capabilities.evMin, let evMax = capabilities.evMax,
                  let ev = Int(value) else { return nil }
            next.exposureMode = .auto
            next.exposureStepIndex = min(max(ev, evMin), evMax)
        case "ae_lock":
            guard capabilities.aeLock, value == "1" || value == "0" else { return nil }
            next.exposureMode = .auto
            next.aeLock = (value == "1")
        case "exp_mode":
            guard capabilities.manualExposureSupported else { return nil }
            if value == "manual" { next.exposureMode = .manual }
            else if value == "auto" { next.exposureMode = .auto }
            else { return nil }
        case "iso":
            guard capabilities.manualExposureSupported, let iso = Int(value) else { return nil }
            next.exposureMode = .manual
            next.iso = min(max(iso, capabilities.isoMin), capabilities.isoMax)
        case "shutter_ns":
            guard capabilities.manualExposureSupported, let ns = Int64(value) else { return nil }
            next.exposureMode = .manual
            next.exposureTimeNs = min(max(ns, capabilities.exposureTimeMinNs), capabilities.exposureTimeMaxNs)
        case "awb_lock":
            guard capabilities.awbLock, value == "1" || value == "0" else { return nil }
            next.wbMode = .auto
            next.awbLock = (value == "1")
        case "wb_mode":
            guard let mode = WhiteBalanceMode(rawValue: value) else { return nil }
            let supported = (mode == .manual) ? capabilities.wbManualKelvin : capabilities.wbPresets.contains(mode)
            guard supported else { return nil }
            next.wbMode = mode
        case "wb_kelvin":
            guard capabilities.wbManualKelvin, let kelvin = Int(value) else { return nil }
            next.wbMode = .manual
            next.wbKelvin = WhiteBalanceMode.snapKelvin(kelvin)
        case "ois":
            guard capabilities.opticalStabilizationSupported,
                  let choice = StabilizationChoice(rawValue: value) else { return nil }
            next.opticalStabilization = choice
        case "eis":
            guard capabilities.videoStabilizationSupported,
                  let choice = StabilizationChoice(rawValue: value) else { return nil }
            next.videoStabilization = choice
        case "antibanding":
            guard let mode = AntiBandingMode(rawValue: value),
                  capabilities.antiBandingModes.contains(mode) else { return nil }
            next.antiBanding = mode
        case "torch":
            guard capabilities.torchSupported, value == "1" || value == "0" else { return nil }
            next.torch = (value == "1")
        default:
            return nil
        }
        return next
    }
}
