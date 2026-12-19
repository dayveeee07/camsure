import AVFoundation
import SwiftUI
import UIKit

struct PreviewView: UIViewRepresentable {
    let session: AVCaptureSession
    var onTapFocus: ((CGPoint) -> Void)?

    func makeUIView(context: Context) -> VideoPreviewUIView {
        let view = VideoPreviewUIView()
        view.previewLayer.session = session
        view.previewLayer.videoGravity = .resizeAspectFill
        view.onTapFocus = onTapFocus
        return view
    }

    func updateUIView(_ uiView: VideoPreviewUIView, context: Context) {
        uiView.previewLayer.session = session
        uiView.onTapFocus = onTapFocus
    }
}

final class VideoPreviewUIView: UIView {
    override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }

    var previewLayer: AVCaptureVideoPreviewLayer {
        layer as! AVCaptureVideoPreviewLayer
    }

    var onTapFocus: ((CGPoint) -> Void)?
    private var focusRing: UIView?

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
        let tap = UITapGestureRecognizer(target: self, action: #selector(handleTap(_:)))
        addGestureRecognizer(tap)
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    @objc private func handleTap(_ gesture: UITapGestureRecognizer) {
        let location = gesture.location(in: self)
        let devicePoint = previewLayer.captureDevicePointConverted(fromLayerPoint: location)
        onTapFocus?(devicePoint)
        showFocusRing(at: location)
    }

    private func showFocusRing(at point: CGPoint) {
        focusRing?.removeFromSuperview()
        let ring = UIView(frame: CGRect(x: 0, y: 0, width: 64, height: 64))
        ring.center = point
        ring.layer.borderColor = UIColor.systemYellow.cgColor
        ring.layer.borderWidth = 2
        ring.layer.cornerRadius = 8
        ring.alpha = 1
        addSubview(ring)
        focusRing = ring

        UIView.animate(withDuration: 0.2, animations: {
            ring.transform = CGAffineTransform(scaleX: 0.85, y: 0.85)
        }) { _ in
            UIView.animate(withDuration: 0.4, delay: 0.6, options: [], animations: {
                ring.alpha = 0
            }) { _ in
                ring.removeFromSuperview()
            }
        }
    }
}
