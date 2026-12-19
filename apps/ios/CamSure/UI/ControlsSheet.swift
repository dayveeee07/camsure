import SwiftUI

struct ControlsSheet: View {
    @ObservedObject var session: CamSureSession
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                if !session.lensOptions.isEmpty {
                    Section("Lens") {
                        Picker("Active Lens", selection: Binding(
                            get: { session.currentRouteKey },
                            set: { session.switchLens($0) }
                        )) {
                            ForEach(session.lensOptions) { lens in
                                Text(lens.label).tag(lens.key)
                            }
                        }
                    }
                }

                Section("Zoom") {
                    HStack {
                        Text(String(format: "%.2fx", session.controls.zoom))
                            .monospacedDigit()
                            .frame(width: 56, alignment: .leading)
                        Slider(
                            value: Binding(
                                get: { Double(session.controls.zoom) },
                                set: { session.setZoom(Float($0)) }
                            ),
                            in: Double(session.capabilities.minZoom)...Double(max(session.capabilities.maxZoom, session.capabilities.minZoom + 0.1))
                        )
                    }
                }

                Section("Focus") {
                    Toggle("Lock Focus (AF-L)", isOn: Binding(
                        get: { session.controls.focusLocked },
                        set: { lock in
                            var v = session.controls
                            v.focusLocked = lock
                            v.focusDistance = nil
                            session.applyControl(v)
                        }
                    ))
                    .disabled(!session.capabilities.focusLock)

                    if let maxFocus = session.capabilities.maximumFocus {
                        HStack {
                            Text("Manual")
                            Slider(
                                value: Binding(
                                    get: { Double(session.controls.focusDistance ?? 0) },
                                    set: { val in
                                        var v = session.controls
                                        v.focusDistance = Float(val)
                                        v.focusLocked = false
                                        session.applyControl(v)
                                    }
                                ),
                                in: 0...Double(maxFocus)
                            )
                            Button("Auto") {
                                var v = session.controls
                                v.focusDistance = nil
                                v.focusLocked = false
                                session.applyControl(v)
                            }
                        }
                    }
                }

                Section("Exposure") {
                    Picker("Mode", selection: Binding(
                        get: { session.controls.exposureMode },
                        set: { mode in
                            var v = session.controls
                            v.exposureMode = mode
                            session.applyControl(v)
                        }
                    )) {
                        ForEach(ExposureMode.allCases) { mode in
                            Text(mode.label).tag(mode)
                        }
                    }
                    .pickerStyle(.segmented)
                    .disabled(!session.capabilities.manualExposureSupported)

                    if session.controls.exposureMode == .auto {
                        Toggle("AE Lock", isOn: Binding(
                            get: { session.controls.aeLock },
                            set: { lock in
                                var v = session.controls
                                v.aeLock = lock
                                session.applyControl(v)
                            }
                        ))
                        .disabled(!session.capabilities.aeLock)

                        if let minEv = session.capabilities.evMin, let maxEv = session.capabilities.evMax {
                            Stepper(
                                "EV: \(String(format: "%+.2f", Float(session.controls.exposureStepIndex) * session.capabilities.evStep))",
                                value: Binding(
                                    get: { session.controls.exposureStepIndex },
                                    set: { step in
                                        var v = session.controls
                                        v.exposureStepIndex = min(max(step, minEv), maxEv)
                                        session.applyControl(v)
                                    }
                                ),
                                in: minEv...maxEv
                            )
                        }
                    } else {
                        HStack {
                            Text("ISO \(session.controls.iso ?? session.capabilities.isoMin)")
                                .monospacedDigit()
                                .frame(width: 90, alignment: .leading)
                            Slider(
                                value: Binding(
                                    get: { Double(session.controls.iso ?? session.capabilities.isoMin) },
                                    set: { iso in
                                        var v = session.controls
                                        v.iso = Int(iso.rounded())
                                        session.applyControl(v)
                                    }
                                ),
                                in: Double(session.capabilities.isoMin)...Double(max(session.capabilities.isoMax, session.capabilities.isoMin + 1))
                            )
                        }
                        let currentShutterNs = session.controls.exposureTimeNs ?? 16_666_666
                        let denom = max(1, Int((1_000_000_000.0 / Double(currentShutterNs)).rounded()))
                        HStack {
                            Text("1/\(denom)s")
                                .monospacedDigit()
                                .frame(width: 90, alignment: .leading)
                            Slider(
                                value: Binding(
                                    get: { Double(currentShutterNs) },
                                    set: { ns in
                                        var v = session.controls
                                        v.exposureTimeNs = Int64(ns)
                                        session.applyControl(v)
                                    }
                                ),
                                in: Double(session.capabilities.exposureTimeMinNs)...Double(max(session.capabilities.exposureTimeMaxNs, session.capabilities.exposureTimeMinNs + 1000))
                            )
                        }
                    }
                }

                Section("White Balance") {
                    Picker("WB Mode", selection: Binding(
                        get: { session.controls.wbMode },
                        set: { mode in
                            var v = session.controls
                            v.wbMode = mode
                            session.applyControl(v)
                        }
                    )) {
                        ForEach(session.capabilities.wbPresets + (session.capabilities.wbManualKelvin ? [.manual] : [])) { mode in
                            Text(mode.label).tag(mode)
                        }
                    }
                    if session.controls.wbMode == .manual && session.capabilities.wbManualKelvin {
                        HStack {
                            Text("\(session.controls.wbKelvin) K")
                                .monospacedDigit()
                                .frame(width: 72, alignment: .leading)
                            Slider(
                                value: Binding(
                                    get: { Double(session.controls.wbKelvin) },
                                    set: { k in
                                        var v = session.controls
                                        v.wbKelvin = WhiteBalanceMode.snapKelvin(Int(k))
                                        session.applyControl(v)
                                    }
                                ),
                                in: 2500...8000,
                                step: 100
                            )
                        }
                    }
                    Toggle("AWB Lock", isOn: Binding(
                        get: { session.controls.awbLock },
                        set: { lock in
                            var v = session.controls
                            v.awbLock = lock
                            session.applyControl(v)
                        }
                    ))
                    .disabled(!session.capabilities.awbLock)
                }

                Section("Utilities") {
                    if session.capabilities.torchSupported {
                        Toggle("Torch / Light", isOn: Binding(
                            get: { session.controls.torch },
                            set: { on in
                                var v = session.controls
                                v.torch = on
                                session.applyControl(v)
                            }
                        ))
                    }
                    if session.capabilities.videoStabilizationSupported {
                        Picker("Stabilization", selection: Binding(
                            get: { session.controls.videoStabilization },
                            set: { choice in
                                var v = session.controls
                                v.videoStabilization = choice
                                session.applyControl(v)
                            }
                        )) {
                            ForEach(StabilizationChoice.allCases) { choice in
                                Text(choice.label).tag(choice)
                            }
                        }
                    }
                    Picker("Framing Guide", selection: $session.framingGuide) {
                        ForEach(FramingGuideMode.allCases) { guide in
                            Text(guide.rawValue).tag(guide)
                        }
                    }
                    Picker("Screen Dim", selection: $session.screenSaverLevel) {
                        Text("Off").tag(0)
                        Text("Dim").tag(1)
                        Text("Blackout").tag(2)
                    }
                }
            }
            .navigationTitle("Camera Controls")
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }
}
