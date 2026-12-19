import Foundation

final class DiagnosticsLog: ObservableObject {
    @Published private(set) var lines: [String] = []
    private let maxLines = 250
    private let formatter: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "HH:mm:ss.SSS"
        return f
    }()

    func log(_ message: String) {
        let stamp = formatter.string(from: Date())
        let entry = "[\(stamp)] \(message)"
        DispatchQueue.main.async {
            self.lines.append(entry)
            if self.lines.count > self.maxLines {
                self.lines.removeFirst(self.lines.count - self.maxLines)
            }
        }
    }

    func exportText(extraSummary: String = "") -> String {
        var header = "CamSure iOS Diagnostics\n"
        if !extraSummary.isEmpty {
            header += extraSummary + "\n"
        }
        header += "----------------------------------------\n"
        return header + lines.joined(separator: "\n")
    }
}
