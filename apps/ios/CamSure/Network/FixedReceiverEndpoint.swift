import Foundation

struct FixedReceiverEndpoint: Equatable, Hashable {
    static let defaultPort: UInt16 = 5004

    let host: String
    let port: UInt16

    var display: String { "\(host):\(port)" }

    static func parseIPv4(_ value: String, port: UInt16 = defaultPort) -> FixedReceiverEndpoint? {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        let parts = trimmed.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4 else { return nil }
        var octets: [Int] = []
        for part in parts {
            guard !part.isEmpty, part.count <= 3, part.allSatisfy(\.isNumber),
                  let octet = Int(part), (0...255).contains(octet) else {
                return nil
            }
            octets.append(octet)
        }
        if octets.allSatisfy({ $0 == 0 }) { return nil }
        if (224...239).contains(octets[0]) { return nil }
        return FixedReceiverEndpoint(host: octets.map(String.init).joined(separator: "."), port: port)
    }
}

struct DiscoveredReceiver: Identifiable, Equatable, Hashable {
    let serviceName: String
    let endpoint: FixedReceiverEndpoint
    let slotId: String?
    let cameraName: String
    let pcName: String
    let availability: Int?
    let supportsOpus: Bool
    let supportsHevc: Bool

    var id: String {
        if let slotId { return "\(pcName)/\(slotId)" }
        return serviceName
    }

    var displayName: String {
        guard slotId != nil else { return serviceName }
        let stateText: String
        switch availability {
        case 0: stateText = "Available"
        case 2: stateText = "In use"
        default: stateText = "Unavailable"
        }
        return "\(pcName) · \(cameraName) · \(stateText)"
    }
}
