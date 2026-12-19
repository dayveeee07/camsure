import AVFoundation
import CoreMedia
import Foundation
import UIKit

final class CameraCaptureEngine: NSObject, ObservableObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    let captureSession = AVCaptureSession()

    private let sessionQueue = DispatchQueue(label: "com.camsure.camera.session", qos: .userInteractive)
    private let videoOutputQueue = DispatchQueue(label: "com.camsure.camera.output", qos: .userInteractive)
    private let videoOutput = AVCaptureVideoDataOutput()

    private var currentInput: AVCaptureDeviceInput?
    private var devicesByKey: [String: AVCaptureDevice] = [:]
    private(set) var currentDevice: AVCaptureDevice?
    private(set) var lensOptions: [RemoteLensOption] = []
    private(set) var currentRouteKey: String = ""
    private(set) var capabilities = CameraControlCapabilities()
    private(set) var currentValues = CameraControlValues()
    private var configuredResolution: ResolutionPreset = .p1080
    private var configuredFps: Int = 30

    var onSampleBuffer: ((CMSampleBuffer) -> Void)?
    var onStateChanged: ((CameraControlCapabilities, CameraControlValues, [RemoteLensOption], String) -> Void)?
    var onLog: ((String) -> Void)?

    func configure(resolution: ResolutionPreset, fps: Int) {
        sessionQueue.async { [weak self] in
            guard let self else { return }
            self.configuredResolution = resolution
            self.configuredFps = fps
            self.discoverLensesLocked()
            if self.currentDevice == nil {
                let firstKey = self.lensOptions.first?.key ?? ""
                self.configureSessionLocked(routeKey: firstKey, resolution: resolution, fps: fps)
            } else {
                self.configureSessionLocked(routeKey: self.currentRouteKey, resolution: resolution, fps: fps)
            }
        }
    }

    func start() {
        sessionQueue.async { [weak self] in
            guard let self else { return }
            if !self.captureSession.isRunning {
                self.captureSession.startRunning()
                self.onLog?("Camera capture started (\(self.currentRouteKey))")
            }
        }
    }

    func stop() {
        sessionQueue.async { [weak self] in
            guard let self else { return }
            if self.captureSession.isRunning {
                self.captureSession.stopRunning()
                self.onLog?("Camera capture stopped")
            }
        }
    }

    func switchLens(key: String, completion: ((Bool) -> Void)? = nil) {
        sessionQueue.async { [weak self] in
            guard let self, self.devicesByKey[key] != nil else {
                completion?(false)
                return
            }
            self.configureSessionLocked(routeKey: key, resolution: self.configuredResolution, fps: self.configuredFps)
            completion?(true)
        }
    }

    func applyValues(_ values: CameraControlValues, completion: ((Bool) -> Void)? = nil) {
        sessionQueue.async { [weak self] in
            guard let self, let device = self.currentDevice else {
                completion?(false)
                return
            }
            let ok = self.applyControlsLocked(device: device, values: values)
            if ok {
                self.currentValues = values
                self.publishStateLocked()
            }
            completion?(ok)
        }
    }

    func setZoom(_ factor: Float, completion: ((Bool, Float) -> Void)? = nil) {
        sessionQueue.async { [weak self] in
            guard let self, let device = self.currentDevice else {
                completion?(false, 1.0)
                return
            }
            let clamped = min(max(CGFloat(factor), device.minAvailableVideoZoomFactor), min(device.maxAvailableVideoZoomFactor, 16.0))
            do {
                try device.lockForConfiguration()
                device.videoZoomFactor = clamped
                device.unlockForConfiguration()
                self.currentValues.zoom = Float(clamped)
                self.publishStateLocked()
                completion?(true, Float(clamped))
            } catch {
                self.onLog?("Zoom failed: \(error.localizedDescription)")
                completion?(false, Float(device.videoZoomFactor))
            }
        }
    }

    func focusAt(point: CGPoint) {
        sessionQueue.async { [weak self] in
            guard let self, let device = self.currentDevice else { return }
            do {
                try device.lockForConfiguration()
                if device.isFocusPointOfInterestSupported && device.isFocusModeSupported(.autoFocus) {
                    device.focusPointOfInterest = point
                    device.focusMode = .autoFocus
                }
                if device.isExposurePointOfInterestSupported && device.isExposureModeSupported(.continuousAutoExposure) {
                    device.exposurePointOfInterest = point
                    device.exposureMode = .continuousAutoExposure
                }
                device.unlockForConfiguration()
                self.currentValues.focusLocked = false
                self.currentValues.focusDistance = nil
                self.publishStateLocked()
            } catch {
                self.onLog?("Tap focus failed: \(error.localizedDescription)")
            }
        }
    }

    func reportedZoom() -> Float {
        Float(currentDevice?.videoZoomFactor ?? 1.0)
    }

    // MARK: - Private

    private func discoverLensesLocked() {
        let types: [AVCaptureDevice.DeviceType] = [
            .builtInWideAngleCamera,
            .builtInUltraWideCamera,
            .builtInTelephotoCamera,
            .builtInTripleCamera,
            .builtInDualWideCamera,
            .builtInDualCamera
        ]
        let backDiscovery = AVCaptureDevice.DiscoverySession(deviceTypes: types, mediaType: .video, position: .back)
        let frontDiscovery = AVCaptureDevice.DiscoverySession(deviceTypes: [.builtInWideAngleCamera], mediaType: .video, position: .front)

        var map: [String: AVCaptureDevice] = [:]
        var options: [RemoteLensOption] = []

        for device in backDiscovery.devices + frontDiscovery.devices {
            let key: String
            let label: String
            if device.position == .front {
                key = "front"
                label = "Front"
            } else {
                switch device.deviceType {
                case .builtInUltraWideCamera:
                    key = "ultra"
                    label = "Ultra-wide"
                case .builtInTelephotoCamera:
                    key = "tele"
                    label = "Telephoto"
                case .builtInWideAngleCamera:
                    key = "wide"
                    label = "Wide (1x)"
                case .builtInTripleCamera:
                    key = "triple"
                    label = "Auto (Multi)"
                case .builtInDualWideCamera:
                    key = "dual_wide"
                    label = "Dual Wide"
                case .builtInDualCamera:
                    key = "dual"
                    label = "Dual"
                default:
                    key = device.uniqueID
                    label = device.localizedName
                }
            }
            if map[key] == nil {
                map[key] = device
                options.append(RemoteLensOption(key: key, label: label))
            }
        }
        devicesByKey = map
        lensOptions = options
    }

    private func configureSessionLocked(routeKey: String, resolution: ResolutionPreset, fps: Int) {
        guard let device = devicesByKey[routeKey] ?? devicesByKey.values.first else {
            onLog?("No camera device available")
            return
        }

        captureSession.beginConfiguration()
        if let old = currentInput {
            captureSession.removeInput(old)
            currentInput = nil
        }

        switch resolution {
        case .p720: captureSession.sessionPreset = .hd1280x720
        case .p1080: captureSession.sessionPreset = .hd1920x1080
        case .p4k: captureSession.sessionPreset = .hd4K3840x2160
        }

        do {
            let input = try AVCaptureDeviceInput(device: device)
            if captureSession.canAddInput(input) {
                captureSession.addInput(input)
                currentInput = input
            }
        } catch {
            onLog?("Failed to create camera input: \(error.localizedDescription)")
            captureSession.commitConfiguration()
            return
        }

        if !captureSession.outputs.contains(videoOutput) {
            videoOutput.videoSettings = [
                kCVPixelBufferPixelFormatTypeKey as String: Int(kCVPixelFormatType_420YpCbCr8BiPlanarFullRange)
            ]
            videoOutput.alwaysDiscardsLateVideoFrames = true
            videoOutput.setSampleBufferDelegate(self, queue: videoOutputQueue)
            if captureSession.canAddOutput(videoOutput) {
                captureSession.addOutput(videoOutput)
            }
        }

        if let connection = videoOutput.connection(with: .video) {
            if connection.isVideoOrientationSupported {
                connection.videoOrientation = .landscapeRight
            }
            if connection.isVideoStabilizationSupported {
                connection.preferredVideoStabilizationMode = .off
            }
        }

        captureSession.commitConfiguration()

        // Configure target frame rate
        do {
            try device.lockForConfiguration()
            let targetFps = Double(fps)
            let compatible = device.activeFormat.videoSupportedFrameRateRanges.first {
                $0.minFrameRate <= targetFps && $0.maxFrameRate >= targetFps
            }
            if compatible != nil {
                let duration = CMTime(value: 1, timescale: CMTimeScale(fps))
                device.activeVideoMinFrameDuration = duration
                device.activeVideoMaxFrameDuration = duration
            }
            device.unlockForConfiguration()
        } catch {
            onLog?("Frame rate config failed: \(error.localizedDescription)")
        }

        currentDevice = device
        currentRouteKey = routeKey
        capabilities = readCapabilities(device: device)
        currentValues.zoom = Float(device.videoZoomFactor)
        currentValues.torch = false
        currentValues.aeLock = false
        currentValues.awbLock = false
        publishStateLocked()
    }

    private func readCapabilities(device: AVCaptureDevice) -> CameraControlCapabilities {
        var caps = CameraControlCapabilities()
        caps.autofocus = device.isFocusModeSupported(.continuousAutoFocus) || device.isFocusModeSupported(.autoFocus)
        caps.focusLock = device.isFocusModeSupported(.locked)
        caps.maximumFocus = device.isLockingFocusWithCustomLensPositionSupported ? 10.0 : nil
        caps.evMin = -8
        caps.evMax = 8
        caps.evStep = 0.25
        caps.aeLock = device.isExposureModeSupported(.locked)
        caps.manualExposureSupported = device.isExposureModeSupported(.custom)
        caps.isoMin = Int(device.activeFormat.minISO.rounded())
        caps.isoMax = Int(device.activeFormat.maxISO.rounded())
        caps.exposureTimeMinNs = Int64((device.activeFormat.minExposureDuration.seconds * 1_000_000_000.0).rounded())
        caps.exposureTimeMaxNs = Int64((device.activeFormat.maxExposureDuration.seconds * 1_000_000_000.0).rounded())
        caps.awbLock = device.isWhiteBalanceModeSupported(.locked)
        caps.wbManualKelvin = device.isLockingWhiteBalanceWithCustomDeviceGainsSupported
        caps.wbPresets = caps.wbManualKelvin ? [.auto, .incandescent, .fluorescent, .warmFluorescent, .daylight, .cloudy, .shade] : [.auto]
        caps.videoStabilizationSupported = videoOutput.connection(with: .video)?.isVideoStabilizationSupported ?? false
        caps.torchSupported = device.hasTorch
        caps.minZoom = Float(device.minAvailableVideoZoomFactor)
        caps.maxZoom = Float(min(device.maxAvailableVideoZoomFactor, 16.0))
        return caps
    }

    private func applyControlsLocked(device: AVCaptureDevice, values: CameraControlValues) -> Bool {
        do {
            try device.lockForConfiguration()
            defer { device.unlockForConfiguration() }

            // Focus
            if let diopters = values.focusDistance, device.isLockingFocusWithCustomLensPositionSupported {
                let normalized = min(max(diopters / 10.0, 0.0), 1.0)
                device.setFocusModeLocked(lensPosition: normalized, completionHandler: nil)
            } else if values.focusLocked && device.isFocusModeSupported(.locked) {
                device.focusMode = .locked
            } else if device.isFocusModeSupported(.continuousAutoFocus) {
                device.focusMode = .continuousAutoFocus
            }

            // Exposure
            if values.exposureMode == .manual && device.isExposureModeSupported(.custom) {
                let targetIso = min(max(Float(values.iso ?? Int(device.iso)), device.activeFormat.minISO), device.activeFormat.maxISO)
                let minSec = device.activeFormat.minExposureDuration.seconds
                let maxSec = device.activeFormat.maxExposureDuration.seconds
                let targetSec = values.exposureTimeNs.map { Double($0) / 1_000_000_000.0 } ?? device.exposureDuration.seconds
                let clampedSec = min(max(targetSec, minSec), maxSec)
                let duration = CMTime(seconds: clampedSec, preferredTimescale: 1_000_000_000)
                device.setExposureModeCustom(duration: duration, iso: targetIso, completionHandler: nil)
            } else {
                if values.aeLock && device.isExposureModeSupported(.locked) {
                    device.exposureMode = .locked
                } else if device.isExposureModeSupported(.continuousAutoExposure) {
                    device.exposureMode = .continuousAutoExposure
                }
                let bias = min(max(Float(values.exposureStepIndex) * capabilities.evStep, device.minExposureTargetBias), device.maxExposureTargetBias)
                device.setExposureTargetBias(bias, completionHandler: nil)
            }

            // White balance
            if values.wbMode == .manual && device.isLockingWhiteBalanceWithCustomDeviceGainsSupported {
                let tempTint = AVCaptureDevice.WhiteBalanceTemperatureAndTintValues(temperature: Float(values.wbKelvin), tint: 0)
                var gains = device.deviceWhiteBalanceGains(for: tempTint)
                let maxGain = device.maxWhiteBalanceGain
                gains.redGain = min(max(gains.redGain, 1.0), maxGain)
                gains.greenGain = min(max(gains.greenGain, 1.0), maxGain)
                gains.blueGain = min(max(gains.blueGain, 1.0), maxGain)
                device.setWhiteBalanceModeLocked(with: gains, completionHandler: nil)
            } else if let presetKelvin = values.wbMode.kelvinValue, device.isLockingWhiteBalanceWithCustomDeviceGainsSupported {
                let tempTint = AVCaptureDevice.WhiteBalanceTemperatureAndTintValues(temperature: Float(presetKelvin), tint: 0)
                var gains = device.deviceWhiteBalanceGains(for: tempTint)
                let maxGain = device.maxWhiteBalanceGain
                gains.redGain = min(max(gains.redGain, 1.0), maxGain)
                gains.greenGain = min(max(gains.greenGain, 1.0), maxGain)
                gains.blueGain = min(max(gains.blueGain, 1.0), maxGain)
                device.setWhiteBalanceModeLocked(with: gains, completionHandler: nil)
            } else if values.awbLock && device.isWhiteBalanceModeSupported(.locked) {
                device.whiteBalanceMode = .locked
            } else if device.isWhiteBalanceModeSupported(.continuousAutoWhiteBalance) {
                device.whiteBalanceMode = .continuousAutoWhiteBalance
            }

            // Torch
            if device.hasTorch {
                device.torchMode = values.torch ? .on : .off
            }

            // Video stabilization
            if let connection = videoOutput.connection(with: .video), connection.isVideoStabilizationSupported {
                switch values.videoStabilization {
                case .on: connection.preferredVideoStabilizationMode = .standard
                case .off, .default: connection.preferredVideoStabilizationMode = .off
                }
            }
            return true
        } catch {
            onLog?("Failed to apply camera controls: \(error.localizedDescription)")
            return false
        }
    }

    private func publishStateLocked() {
        onStateChanged?(capabilities, currentValues, lensOptions, currentRouteKey)
    }

    // MARK: - AVCaptureVideoDataOutputSampleBufferDelegate

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        onSampleBuffer?(sampleBuffer)
    }
}
