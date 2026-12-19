import Foundation
import Network

/// Bonjour / DNS-SD discovery for `_camsure-rtp._udp.` receivers using Network.framework.
final class BonjourReceiverDiscovery: ObservableObject {
    static let serviceType = "_camsure-rtp._udp"

    @Published private(set) var receivers: [DiscoveredReceiver] = []
    @Published private(set) var statusText = "Idle"

    private let queue = DispatchQueue(label: "com.camsure.bonjour")
    private var browser: NWBrowser?
    private var connections: [String: NWConnection] = [:]
    private var resolved: [String: DiscoveredReceiver] = [:]
    private var running = false

    func start() {
        guard !running else { return }
        running = true
        updateStatus("Searching local network for CamSure receivers…")

        let params = NWParameters.udp
        params.includePeerToPeer = true
        let descriptor = NWBrowser.Descriptor.bonjourWithTXTRecord(type: Self.serviceType, domain: nil)
        let browser = NWBrowser(for: descriptor, using: params)

        browser.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            switch state {
            case .ready:
                self.updateStatus("Searching local network for CamSure receivers…")
            case .failed(let error):
                self.updateStatus("Discovery failed: \(error.localizedDescription)")
            default:
                break
            }
        }

        browser.browseResultsChangedHandler = { [weak self] results, _ in
            self?.handleResults(results)
        }

        self.browser = browser
        browser.start(queue: queue)
    }

    func stop() {
        running = false
        browser?.cancel()
        browser = nil
        connections.values.forEach { $0.cancel() }
        connections.removeAll()
        resolved.removeAll()
        DispatchQueue.main.async {
            self.receivers = []
            self.statusText = "Discovery stopped."
        }
    }

    private func handleResults(_ results: Set<NWBrowser.Result>) {
        var activeNames = Set<String>()
        for result in results {
            guard case let .service(name, _, _, _) = result.endpoint else { continue }
            activeNames.insert(name)
            var txt: [String: String] = [:]
            if case let .bonjour(record) = result.metadata {
                for key in record.dictionary.keys {
                    if let value = record.dictionary[key] {
                        txt[key] = value
                    }
                }
            }
            resolve(name: name, endpoint: result.endpoint, txt: txt)
        }
        resolved = resolved.filter { activeNames.contains($0.key) }
        publish()
    }

    private func resolve(name: String, endpoint: NWEndpoint, txt: [String: String]) {
        guard connections[name] == nil else { return }
        let connection = NWConnection(to: endpoint, using: .udp)
        connections[name] = connection
        connection.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            if case .ready = state {
                defer {
                    connection.cancel()
                    self.connections.removeValue(forKey: name)
                }
                guard let remote = connection.currentPath?.remoteEndpoint,
                      case let .hostPort(host, port) = remote else { return }
                let hostString: String
                switch host {
                case .ipv4(let addr): hostString = "\(addr)"
                default:
                    if let ip0 = txt["ip0"], let parsed = FixedReceiverEndpoint.parseIPv4(ip0) {
                        hostString = parsed.host
                    } else {
                        return
                    }
                }
                guard let fixed = FixedReceiverEndpoint.parseIPv4(hostString, port: port.rawValue) else { return }
                let slotFlag = txt["slot"] == "1"
                let slotId = (slotFlag ? txt["id"] : nil).flatMap { WirelessSlotProtocol.validId($0) ? $0 : nil }
                let supportsOpus = (txt["audio"] ?? "").split(separator: ",").contains {
                    $0.trimmingCharacters(in: .whitespaces).lowercased() == "opus"
                }
                let supportsHevc = (txt["video"] ?? "").split(separator: ",").contains {
                    $0.trimmingCharacters(in: .whitespaces).lowercased() == "hevc"
                }
                let availability = slotId.flatMap { WirelessSlotLease.probe(endpoint: fixed, slotId: $0) }
                let receiver = DiscoveredReceiver(
                    serviceName: name,
                    endpoint: fixed,
                    slotId: slotId,
                    cameraName: (txt["name"]?.isEmpty == false) ? txt["name"]! : "Camera",
                    pcName: txt["pc"] ?? "",
                    availability: availability,
                    supportsOpus: supportsOpus,
                    supportsHevc: supportsHevc
                )
                self.resolved[name] = receiver
                self.publish()
            } else if case .failed = state {
                connection.cancel()
                self.connections.removeValue(forKey: name)
            }
        }
        connection.start(queue: queue)
    }

    private func publish() {
        let snapshot = Array(resolved.values).sorted {
            let aRank = ($0.availability == 0) ? 0 : ($0.availability == 2 ? 1 : 2)
            let bRank = ($1.availability == 0) ? 0 : ($1.availability == 2 ? 1 : 2)
            if aRank != bRank { return aRank < bRank }
            if $0.pcName != $1.pcName { return $0.pcName < $1.pcName }
            return $0.cameraName < $1.cameraName
        }
        DispatchQueue.main.async {
            self.receivers = snapshot
            self.statusText = snapshot.isEmpty
                ? "No CamSure receiver visible yet; still searching…"
                : "Select a camera slot, then press Start."
        }
    }

    private func updateStatus(_ text: String) {
        DispatchQueue.main.async { self.statusText = text }
    }
}
