import AVFoundation
import Foundation
import SwiftUI
import UIKit

final class CamSureSession: ObservableObject {
    let cameraEngine = CameraCaptureEngine()
    let encoder = VideoEncoder()
    let audioEngine = AudioCaptureEngine()
    let discovery = BonjourReceiverDiscovery()
    let diagnostics = DiagnosticsLog()

    private var rtpSender: RtpVideoSender?
    private var controlClient: RemoteControlClient?
    private var slotLease: WirelessSlotLease?
    private var abrController: AdaptiveBitrateController?
    private var telemetryTimer: Timer?
    private let installId: UUID = {
        let key = "com.camsure.installId"
        if let saved = UserDefaults.standard.string(forKey: key), let uuid = UUID(uuidString: saved) {
            return uuid
        }
        let created = UUID()
        UserDefaults.standard.set(created.uuidString, forKey: key)
        return created
    }()

    @Published var isStreaming = false
    @Published var statusText = "Ready"
    @Published var controlStatusText = "Disconnected"
    @Published var tallyState: Int = ControlProtocolV2.tallyUnknown
    @Published var identifyBanner: String? = nil
    @Published var crewSnapshot = CrewSnapshot()

    @Published var selectedReceiver: DiscoveredReceiver? = nil
    @Published var manualIpText: String = UserDefaults.standard.string(forKey: "camsure.manualIp") ?? ""
    @Published var resolution: ResolutionPreset = .p1080
    @Published var fps: Int = 30
    @Published var codecPreference: VideoCodecPreference = .auto
    @Published var bitratePreset: BitratePreset = .auto
    @Published var micEnabled = true
    @Published var micMuted = false
    @Published var audioMeterLevel: Float = 0
    @Published var audioClipped = false

    @Published var framingGuide: FramingGuideMode = .off
    @Published var screenSaverLevel: Int = 0 // 0=off, 1=dim, 2=black
    @Published var activeCodec: VideoCodecId = .h264
    @Published var liveFps: Float = 0
    @Published var liveBitrateKbps: Int = 0
    @Published var liveLossPermille: Int = 0
    @Published var packetsSent: Int64 = 0
    @Published var retransmittedPackets: Int64 = 0

    @Published var capabilities = CameraControlCapabilities()
    @Published var controls = CameraControlValues()
    @Published var lensOptions: [RemoteLensOption] = []
    @Published var currentRouteKey: String = ""

    init() {
        UIDevice.current.isBatteryMonitoringEnabled = true
        wireCallbacks()
    }

    func onAppear() {
        requestPermissionsAndStartPreview()
        discovery.start()
        startTelemetryTimer()
    }

    func onDisappear() {
        stopStreaming()
        discovery.stop()
        cameraEngine.stop()
        telemetryTimer?.invalidate()
        telemetryTimer = nil
    }

    func toggleStream() {
        if isStreaming {
            stopStreaming()
        } else {
            startStreaming()
        }
    }

    func startStreaming() {
        guard !isStreaming else { return }
        guard let targetEndpoint = activeEndpoint() else {
            statusText = "Select a receiver or enter a valid IPv4 address"
            diagnostics.log("Start blocked: no valid receiver endpoint")
            return
        }
        UserDefaults.standard.set(manualIpText, forKey: "camsure.manualIp")

        let receiverHevc = selectedReceiver?.supportsHevc ?? true
        let codec = resolveEffectiveCodec(
            preference: codecPreference,
            width: resolution.width,
            height: resolution.height,
            receiverSupportsHevc: receiverHevc
        )
        let targetBitrate = BitratePreset.resolveBitrateBps(
            preset: bitratePreset,
            width: resolution.width,
            height: resolution.height,
            codec: codec
        )

        activeCodec = codec
        let sender = RtpVideoSender()
        sender.onLog = { [weak self] msg in self?.diagnostics.log(msg) }
        sender.onKeyframeRequested = { [weak self] in
            self?.encoder.requestKeyframe()
        }
        sender.onLossFeedback = { [weak self] lossPermille, nowNs in
            guard let self, let abr = self.abrController else { return }
            if let nextBps = abr.update(lossPermille: lossPermille, nowNs: nowNs) {
                self.encoder.updateBitrate(nextBps)
                self.diagnostics.log("ABR adjusted bitrate -> \(nextBps / 1000) kbps (loss \(lossPermille)‰)")
            }
        }

        // Acquire CSWS lease if targeting a discovered wireless slot
        if let slotId = selectedReceiver?.slotId {
            let lease = WirelessSlotLease(
                endpoint: targetEndpoint,
                identity: WirelessSlotIdentity(id: slotId, installId: installId),
                ssrc: sender.ssrc
            )
            statusText = "Acquiring camera slot…"
            DispatchQueue.global(qos: .userInitiated).async { [weak self] in
                guard let self else { return }
                let ok = lease.acquire()
                DispatchQueue.main.async {
                    if !ok {
                        self.statusText = "Slot busy or unavailable"
                        self.diagnostics.log("CSWS slot acquire failed for \(slotId)")
                        return
                    }
                    self.slotLease = lease
                    lease.startHeartbeat { [weak self] reason in
                        DispatchQueue.main.async {
                            self?.diagnostics.log(reason)
                            self?.statusText = reason
                            self?.stopStreaming()
                        }
                    }
                    self.beginMediaPipelines(sender: sender, endpoint: targetEndpoint, codec: codec, targetBitrate: targetBitrate)
                }
            }
        } else {
            beginMediaPipelines(sender: sender, endpoint: targetEndpoint, codec: codec, targetBitrate: targetBitrate)
        }
    }

    func stopStreaming() {
        let wasStreaming = isStreaming
        isStreaming = false
        encoder.stop()
        audioEngine.stop()
        controlClient?.stop()
        controlClient = nil
        rtpSender?.stop()
        rtpSender = nil
        slotLease?.close()
        slotLease = nil
        abrController = nil
        tallyState = ControlProtocolV2.tallyUnknown
        crewSnapshot = CrewSnapshot()
        controlStatusText = "Disconnected"
        if wasStreaming {
            statusText = "Stopped"
            diagnostics.log("Streaming stopped")
        }
    }

    func setMicMuted(_ muted: Bool) {
        micMuted = muted
        audioEngine.setMuted(muted)
    }

    func sendCrewReply(_ reply: CameraReply) {
        guard let controlClient else { return }
        if controlClient.sendCrewReply(expected: crewSnapshot, reply: reply) {
            diagnostics.log("Crew reply sent: \(reply.label)")
        }
    }

    func switchLens(_ key: String) {
        cameraEngine.switchLens(key: key)
    }

    func applyControl(_ values: CameraControlValues) {
        cameraEngine.applyValues(values)
    }

    func setZoom(_ factor: Float) {
        cameraEngine.setZoom(factor)
    }

    func exportDiagnosticsText() -> String {
        let capJson = CapabilityProfiler.buildReportJSON(
            lensOptions: lensOptions,
            activeLens: currentRouteKey,
            capabilities: capabilities,
            codec: activeCodec,
            resolution: resolution,
            fps: fps
        )
        let summary = "Endpoint: \(activeEndpoint()?.display ?? "none")\nStreaming: \(isStreaming)\nCodec: \(activeCodec.label) \(resolution.label) @ \(fps)fps\nCapabilities:\n\(capJson)"
        return diagnostics.exportText(extraSummary: summary)
    }

    func activeEndpoint() -> FixedReceiverEndpoint? {
        if let selected = selectedReceiver {
            return selected.endpoint
        }
        return FixedReceiverEndpoint.parseIPv4(manualIpText)
    }

    // MARK: - Private

    private func beginMediaPipelines(sender: RtpVideoSender, endpoint: FixedReceiverEndpoint, codec: VideoCodecId, targetBitrate: Int) {
        guard sender.start(endpoint: endpoint) else {
            statusText = "Failed to open RTP socket"
            slotLease?.close()
            slotLease = nil
            return
        }
        rtpSender = sender
        abrController = AdaptiveBitrateController(baseBps: targetBitrate)
        cameraEngine.configure(resolution: resolution, fps: fps)
        encoder.start(codec: codec, width: resolution.width, height: resolution.height, fps: fps, bitrateBps: targetBitrate)

        if micEnabled {
            audioEngine.start(endpoint: endpoint, videoSsrc: sender.ssrc, initiallyMuted: micMuted)
        }

        let control = RemoteControlClient(endpoint: endpoint, ssrc: sender.ssrc) { [weak self] snapshot in
            DispatchQueue.main.async { self?.crewSnapshot = snapshot }
        }
        control.stateProvider = { [weak self] type, req, nonce in
            guard let self else { return ZoomMessage(type: type, ssrc: sender.ssrc, request: req, nonce: nonce) }
            let reported = self.cameraEngine.reportedZoom()
            return ZoomMessage(
                type: type,
                ssrc: sender.ssrc,
                request: req,
                nonce: nonce,
                minimum: self.capabilities.minZoom,
                maximum: self.capabilities.maxZoom,
                requested: self.controls.zoom,
                submitted: self.controls.zoom,
                reported: reported,
                status: 0
            )
        }
        control.healthProvider = { [weak self] in
            self?.currentHealth() ?? PhoneHealthTelemetry()
        }
        control.extraStateProvider = { [weak self] in
            guard let self else { return [:] }
            return ControlProtocolV2.controlFields(
                capabilities: self.capabilities,
                values: self.controls,
                screenSaverLevel: self.screenSaverLevel,
                currentRouteKey: self.currentRouteKey,
                lensOptions: self.lensOptions
            )
        }
        control.onZoomCommand = { [weak self] factor, done in
            self?.cameraEngine.setZoom(factor) { ok, _ in done(ok) }
        }
        control.onControlCommand = { [weak self] cmd, value, done in
            guard let self else { done(false); return }
            if cmd == "lens" {
                self.cameraEngine.switchLens(key: value, completion: done)
                return
            }
            if cmd == "dim", let level = Int(value), (0...2).contains(level) {
                DispatchQueue.main.async { self.screenSaverLevel = level }
                done(true)
                return
            }
            guard let updated = ControlProtocolV2.applyRemoteCommand(
                cmd: cmd,
                value: value,
                capabilities: self.capabilities,
                current: self.controls
            ) else {
                done(false)
                return
            }
            self.cameraEngine.applyValues(updated, completion: done)
        }
        control.onTallyChanged = { [weak self] state in
            DispatchQueue.main.async { self?.tallyState = state }
        }
        control.onIdentify = { [weak self] name in
            DispatchQueue.main.async {
                self?.identifyBanner = name.isEmpty ? "THIS CAMERA" : name
                DispatchQueue.main.asyncAfter(deadline: .now() + 3.0) {
                    self?.identifyBanner = nil
                }
            }
        }
        control.onStatus = { [weak self] text in
            DispatchQueue.main.async { self?.controlStatusText = text }
        }
        control.start()
        controlClient = control

        isStreaming = true
        statusText = "Streaming \(codec.label) \(resolution.label) @ \(fps)fps -> \(endpoint.display)"
        diagnostics.log(statusText)
    }

    private func wireCallbacks() {
        cameraEngine.onLog = { [weak self] msg in self?.diagnostics.log(msg) }
        encoder.onLog = { [weak self] msg in self?.diagnostics.log(msg) }
        audioEngine.onLog = { [weak self] msg in self?.diagnostics.log(msg) }

        cameraEngine.onSampleBuffer = { [weak self] sampleBuffer in
            guard let self, self.isStreaming else { return }
            self.encoder.encode(sampleBuffer: sampleBuffer)
        }
        encoder.onEncodedUnit = { [weak self] unit in
            self?.rtpSender?.sendAccessUnit(unit)
        }
        audioEngine.onMeter = { [weak self] level, clipped in
            DispatchQueue.main.async {
                self?.audioMeterLevel = level
                self?.audioClipped = clipped
            }
        }
        cameraEngine.onStateChanged = { [weak self] caps, values, lenses, routeKey in
            DispatchQueue.main.async {
                self?.capabilities = caps
                self?.controls = values
                self?.lensOptions = lenses
                self?.currentRouteKey = routeKey
            }
        }
    }

    private func currentHealth() -> PhoneHealthTelemetry {
        let level = UIDevice.current.batteryLevel
        let batteryPct = level >= 0 ? Int((level * 100.0).rounded()) : -1
        let charging = UIDevice.current.batteryState == .charging || UIDevice.current.batteryState == .full
        let thermal: Int
        switch ProcessInfo.processInfo.thermalState {
        case .nominal: thermal = 0
        case .fair: thermal = 1
        case .serious: thermal = 2
        case .critical: thermal = 3
        @unknown default: thermal = -1
        }
        return PhoneHealthTelemetry(
            batteryPercent: batteryPct,
            charging: charging,
            batteryTempC: -1,
            thermalLevel: thermal,
            fps: liveFps,
            bitrateKbps: liveBitrateKbps,
            lens: currentRouteKey
        )
    }

    private func startTelemetryTimer() {
        telemetryTimer?.invalidate()
        telemetryTimer = Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { [weak self] _ in
            guard let self, let sender = self.rtpSender else { return }
            self.liveFps = sender.currentFps
            self.liveBitrateKbps = sender.currentBitrateKbps
            self.liveLossPermille = sender.receiverLossPermille
            self.packetsSent = sender.packetsSent
            self.retransmittedPackets = sender.retransmittedPackets
        }
    }

    private func requestPermissionsAndStartPreview() {
        AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
            guard let self else { return }
            self.diagnostics.log("Camera permission: \(granted ? "granted" : "denied")")
            if granted {
                self.cameraEngine.configure(resolution: self.resolution, fps: self.fps)
                self.cameraEngine.start()
            } else {
                DispatchQueue.main.async { self.statusText = "Camera permission required" }
            }
        }
        AVCaptureDevice.requestAccess(for: .audio) { [weak self] granted in
            self?.diagnostics.log("Microphone permission: \(granted ? "granted" : "denied")")
        }
    }
}
