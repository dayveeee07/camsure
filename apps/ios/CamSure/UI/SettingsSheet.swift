import SwiftUI

struct SettingsSheet: View {
    @ObservedObject var session: CamSureSession
    @Environment(\.dismiss) private var dismiss
    @State private var copiedDiagnostics = false

    var body: some View {
        NavigationStack {
            Form {
                Section("Receiver") {
                    if !session.discovery.receivers.isEmpty {
                        Picker("Discovered Slot", selection: $session.selectedReceiver) {
                            Text("Manual IP").tag(Optional<DiscoveredReceiver>.none)
                            ForEach(session.discovery.receivers) { receiver in
                                Text(receiver.displayName).tag(Optional(receiver))
                            }
                        }
                    } else {
                        Text(session.discovery.statusText)
                            .font(.caption)
                            .foregroundColor(.secondary)
                    }
                    TextField("Manual OBS PC IPv4 (e.g. 192.168.1.100)", text: $session.manualIpText)
                        .keyboardType(.decimalPad)
                        .autocorrectionDisabled()
                }

                Section("Video") {
                    Picker("Resolution", selection: $session.resolution) {
                        ForEach(ResolutionPreset.allCases) { res in
                            Text(res.label).tag(res)
                        }
                    }
                    Picker("Frame Rate", selection: $session.fps) {
                        Text("30 fps").tag(30)
                        Text("60 fps").tag(60)
                    }
                    Picker("Codec", selection: $session.codecPreference) {
                        ForEach(VideoCodecPreference.allCases) { codec in
                            Text(codec.label).tag(codec)
                        }
                    }
                    Picker("Bitrate", selection: $session.bitratePreset) {
                        ForEach(BitratePreset.allCases) { preset in
                            Text(preset.label).tag(preset)
                        }
                    }
                }

                Section("Audio") {
                    Toggle("Send Microphone (48 kHz PCM)", isOn: $session.micEnabled)
                    Toggle("Mute", isOn: Binding(
                        get: { session.micMuted },
                        set: { session.setMicMuted($0) }
                    ))
                    .disabled(!session.micEnabled)
                }

                Section("Diagnostics") {
                    HStack {
                        Text("Packets Sent")
                        Spacer()
                        Text("\(session.packetsSent)").monospacedDigit()
                    }
                    HStack {
                        Text("Retransmitted (NACK)")
                        Spacer()
                        Text("\(session.retransmittedPackets)").monospacedDigit()
                    }
                    HStack {
                        Text("Loss")
                        Spacer()
                        Text(String(format: "%.1f%%", Double(session.liveLossPermille) / 10.0)).monospacedDigit()
                    }
                    ShareLink(item: session.exportDiagnosticsText()) {
                        Label("Export Diagnostic Report", systemImage: "square.and.arrow.up")
                    }
                    Button {
                        UIPasteboard.general.string = session.exportDiagnosticsText()
                        copiedDiagnostics = true
                    } label: {
                        Label(copiedDiagnostics ? "Copied to Clipboard" : "Copy Report", systemImage: "doc.on.doc")
                    }
                }

                if !session.diagnostics.lines.isEmpty {
                    Section("Recent Logs") {
                        ForEach(session.diagnostics.lines.suffix(20).reversed(), id: \.self) { line in
                            Text(line)
                                .font(.system(.caption2, design: .monospaced))
                        }
                    }
                }
            }
            .navigationTitle("Stream Settings")
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }
}
