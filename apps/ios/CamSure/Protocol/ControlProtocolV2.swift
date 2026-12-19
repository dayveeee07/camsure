import Foundation

struct PhoneHealthTelemetry: Equatable {
    var batteryPercent: Int = -1
    var charging: Bool = false
    var batteryTempC: Float = -1
    var thermalLevel: Int = -1
    var fps: Float = 0
    var bitrateKbps: Int = 0
    var lens: String = ""
    var wifiRssiDbm: Int = 0
    var wifiLinkMbps: Int = 0
    var wifiFreqMhz: Int = 0
}

struct RemoteLensOption: Equatable, Hashable, Identifiable {
    let key: String
    let label: String
    var id: String { key }
}

struct ControlFrameV2: Equatable {
    let type: Int
    let ssrc: UInt32
    let fields: [String: String]
}

/// Bounded framed v1 control/tally/telemetry protocol ("CSC2").
enum ControlProtocolV2 {
    static let magic: UInt32 = 0x4353_4332 // "CSC2"
    static let version = 1
    static let headerSize = 16
    static let maxPayload = 1024

    static let typeHello = 1
    static let typeStatus = 2
    static let typeCommand = 3
    static let typeAck = 4
    static let typePoll = 5

    static let tallyUnknown = -1
    static let tallyIdle = 0
    static let tallyPreview = 1
    static let tallyProgram = 2

    static func sanitizeValue(_ raw: String, maxBytes: Int) -> String {
        guard maxBytes > 0, !raw.isEmpty else { return "" }
        var scalars = String.UnicodeScalarView()
        for scalar in raw.unicodeScalars {
            let v = scalar.value
            if v == 0x0d || v == 0x0a || v == 0x3d || v < 0x20 || v == 0x7f { continue }
            scalars.append(scalar)
        }
        let clean = String(scalars).trimmingCharacters(in: .whitespacesAndNewlines)
        if clean.utf8.count <= maxBytes { return clean }
        var end = clean.endIndex
        while end > clean.startIndex && clean[..<end].utf8.count > maxBytes {
            end = clean.index(before: end)
        }
        return String(clean[..<end])
    }

    static func sanitizeToken(_ raw: String, maxBytes: Int) -> String {
        let replaced = raw.replacingOccurrences(of: "|", with: " ")
            .replacingOccurrences(of: ";", with: " ")
        return sanitizeValue(replaced, maxBytes: maxBytes)
    }

    private static func isValidKey(_ key: String) -> Bool {
        guard !key.isEmpty else { return false }
        return key.utf8.allSatisfy { b in
            (b >= 0x61 && b <= 0x7a) || (b >= 0x30 && b <= 0x39) || b == 0x5f
        }
    }

    static func encodePayload(_ fields: [String: String]) -> [UInt8]? {
        var text = ""
        for key in fields.keys.sorted() {
            guard isValidKey(key), let value = fields[key] else { return nil }
            let clean = sanitizeValue(value, maxBytes: maxPayload)
            text.append(key)
            text.append("=")
            text.append(clean)
            text.append("\n")
        }
        let bytes = Array(text.utf8)
        guard bytes.count <= maxPayload else { return nil }
        return bytes
    }

    static func decodePayload(_ bytes: [UInt8]) -> [String: String]? {
        guard bytes.count <= maxPayload else { return nil }
        guard let text = String(bytes: bytes, encoding: .utf8) else { return nil }
        var result: [String: String] = [:]
        for line in text.split(separator: "\n", omittingEmptySubsequences: true) {
            guard let eq = line.firstIndex(of: "="), eq > line.startIndex else { return nil }
            let key = String(line[..<eq])
            guard isValidKey(key) else { return nil }
            let valueStart = line.index(after: eq)
            result[key] = String(line[valueStart...])
        }
        return result
    }

    static func encodeFrame(type: Int, ssrc: UInt32, fields: [String: String]) -> [UInt8]? {
        guard (typeHello...typePoll).contains(type) else { return nil }
        guard let payload = encodePayload(fields) else { return nil }
        var out = [UInt8](repeating: 0, count: headerSize + payload.count)
        BinaryCoding.putBE32(magic, into: &out, at: 0)
        BinaryCoding.putBE16(UInt16(version), into: &out, at: 4)
        BinaryCoding.putBE16(UInt16(type), into: &out, at: 6)
        BinaryCoding.putBE32(ssrc, into: &out, at: 8)
        BinaryCoding.putBE32(UInt32(payload.count), into: &out, at: 12)
        if !payload.isEmpty {
            out.replaceSubrange(headerSize..<(headerSize + payload.count), with: payload)
        }
        return out
    }

    static func decodeFrame(_ bytes: [UInt8]) -> ControlFrameV2? {
        guard bytes.count >= headerSize else { return nil }
        guard BinaryCoding.readBE32(bytes, at: 0) == magic else { return nil }
        let ver = Int(BinaryCoding.readBE16(bytes, at: 4))
        let type = Int(BinaryCoding.readBE16(bytes, at: 6))
        let ssrc = BinaryCoding.readBE32(bytes, at: 8)
        let length = Int(BinaryCoding.readBE32(bytes, at: 12))
        guard ver == version, (typeHello...typePoll).contains(type), (0...maxPayload).contains(length) else {
            return nil
        }
        guard bytes.count == headerSize + length else { return nil }
        let payload = Array(bytes[headerSize..<(headerSize + length)])
        guard let fields = decodePayload(payload) else { return nil }
        return ControlFrameV2(type: type, ssrc: ssrc, fields: fields)
    }

    static func statusFields(
        zoom: ZoomMessage,
        health: PhoneHealthTelemetry,
        statusOverride: Int? = nil
    ) -> [String: String] {
        var map: [String: String] = [:]
        map["nonce"] = String(UInt64(bitPattern: zoom.nonce))
        map["req"] = String(zoom.request)
        map["zmin"] = String(format: "%.4f", locale: Locale(identifier: "en_US_POSIX"), zoom.minimum)
        map["zmax"] = String(format: "%.4f", locale: Locale(identifier: "en_US_POSIX"), zoom.maximum)
        map["zreq"] = String(format: "%.4f", locale: Locale(identifier: "en_US_POSIX"), zoom.requested)
        map["zsub"] = String(format: "%.4f", locale: Locale(identifier: "en_US_POSIX"), zoom.submitted)
        map["zrep"] = zoom.reported.isNaN
            ? "nan"
            : String(format: "%.4f", locale: Locale(identifier: "en_US_POSIX"), zoom.reported)
        map["zst"] = String(statusOverride ?? zoom.status)
        map["bat"] = String(min(max(health.batteryPercent, -1), 100))
        map["chg"] = health.charging ? "1" : "0"
        map["temp"] = (health.batteryTempC.isFinite && health.batteryTempC >= 0)
            ? String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), health.batteryTempC)
            : "-1"
        map["therm"] = String(min(max(health.thermalLevel, -1), 4))
        map["fps"] = (health.fps.isFinite && health.fps >= 0)
            ? String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), health.fps)
            : "0.0"
        map["kbps"] = String(max(health.bitrateKbps, 0))
        let cleanLens = sanitizeValue(health.lens, maxBytes: 32)
        if !cleanLens.isEmpty { map["lens"] = cleanLens }
        if (-126 ... -1).contains(health.wifiRssiDbm) { map["wrssi"] = String(health.wifiRssiDbm) }
        if (1...10000).contains(health.wifiLinkMbps) { map["wlink"] = String(health.wifiLinkMbps) }
        if (2000...7200).contains(health.wifiFreqMhz) { map["wfreq"] = String(health.wifiFreqMhz) }
        return map
    }

    static func controlFields(
        capabilities: CameraControlCapabilities,
        values: CameraControlValues,
        screenSaverLevel: Int,
        currentRouteKey: String,
        lensOptions: [RemoteLensOption]
    ) -> [String: String] {
        var map: [String: String] = [:]
        map["caf"] = capabilities.autofocus ? "1" : "0"
        map["cflock"] = capabilities.focusLock ? "1" : "0"
        map["cfmax"] = capabilities.maximumFocus.map {
            String(format: "%.2f", locale: Locale(identifier: "en_US_POSIX"), $0)
        } ?? "0"
        if let evMin = capabilities.evMin, let evMax = capabilities.evMax {
            map["cevmin"] = String(evMin)
            map["cevmax"] = String(evMax)
            map["cevstep"] = String(format: "%.4f", locale: Locale(identifier: "en_US_POSIX"), capabilities.evStep)
        }
        map["caelock"] = capabilities.aeLock ? "1" : "0"
        if capabilities.manualExposureSupported {
            map["cme"] = "1"
            map["cisomin"] = String(capabilities.isoMin)
            map["cisomax"] = String(capabilities.isoMax)
            map["ctmin"] = String(capabilities.exposureTimeMinNs)
            map["ctmax"] = String(capabilities.exposureTimeMaxNs)
        } else {
            map["cme"] = "0"
        }
        map["cawblock"] = capabilities.awbLock ? "1" : "0"
        var wbIds = capabilities.wbPresets.map(\.rawValue)
        if capabilities.wbManualKelvin { wbIds.append(WhiteBalanceMode.manual.rawValue) }
        if !wbIds.isEmpty { map["cwbm"] = wbIds.joined(separator: ",") }
        map["cois"] = capabilities.opticalStabilizationSupported ? "1" : "0"
        map["ceis"] = capabilities.videoStabilizationSupported ? "1" : "0"
        if !capabilities.antiBandingModes.isEmpty {
            map["cab"] = capabilities.antiBandingModes.map(\.rawValue).joined(separator: ",")
        }
        map["ctorch"] = capabilities.torchSupported ? "1" : "0"
        map["czsm"] = "1"

        if !lensOptions.isEmpty {
            var encoded = ""
            for option in lensOptions {
                let entry = "\(sanitizeToken(option.key, maxBytes: 16))|\(sanitizeToken(option.label, maxBytes: 24))"
                let sep = encoded.isEmpty ? "" : ";"
                if encoded.count + sep.count + entry.count > 160 { break }
                encoded += sep + entry
            }
            if !encoded.isEmpty { map["clens"] = encoded }
        }

        map["flk"] = values.focusLocked ? "1" : "0"
        map["fdist"] = values.focusDistance.map {
            String(format: "%.2f", locale: Locale(identifier: "en_US_POSIX"), $0)
        } ?? "-1"
        map["ev"] = String(values.exposureStepIndex)
        map["ael"] = values.aeLock ? "1" : "0"
        map["em"] = values.exposureMode == .manual ? "1" : "0"
        if let iso = values.iso { map["iso"] = String(iso) }
        if let sh = values.exposureTimeNs { map["sh"] = String(sh) }
        map["wbm"] = values.wbMode.rawValue
        map["wbk"] = String(values.wbKelvin)
        map["awbl"] = values.awbLock ? "1" : "0"
        map["ois"] = values.opticalStabilization.rawValue
        map["eis"] = values.videoStabilization.rawValue
        map["ab"] = values.antiBanding.rawValue
        map["torch"] = values.torch ? "1" : "0"
        map["dim"] = String(min(max(screenSaverLevel, 0), 2))
        let cleanKey = sanitizeToken(currentRouteKey, maxBytes: 24)
        if !cleanKey.isEmpty { map["clkey"] = cleanKey }
        return map
    }
}
