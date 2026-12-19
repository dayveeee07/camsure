import SwiftUI

struct TallyOverlayView: View {
    let tallyState: Int

    var body: some View {
        if tallyState == ControlProtocolV2.tallyProgram || tallyState == ControlProtocolV2.tallyPreview {
            let color: Color = tallyState == ControlProtocolV2.tallyProgram ? .red : .green
            let label = tallyState == ControlProtocolV2.tallyProgram ? "ON AIR" : "PREVIEW"
            ZStack(alignment: .top) {
                Rectangle()
                    .strokeBorder(color, lineWidth: 6)
                    .ignoresSafeArea()
                Text(label)
                    .font(.caption.weight(.black))
                    .tracking(1.4)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 4)
                    .background(color)
                    .foregroundColor(.white)
                    .clipShape(Capsule())
                    .padding(.top, 10)
            }
            .allowsHitTesting(false)
        }
    }
}

struct FramingOverlayView: View {
    let mode: FramingGuideMode

    var body: some View {
        if mode != .off {
            Canvas { context, size in
                let lineColor = Color.white.opacity(0.45)
                if mode == .thirds || mode == .both {
                    var path = Path()
                    let x1 = size.width / 3
                    let x2 = size.width * 2 / 3
                    let y1 = size.height / 3
                    let y2 = size.height * 2 / 3
                    path.move(to: CGPoint(x: x1, y: 0)); path.addLine(to: CGPoint(x: x1, y: size.height))
                    path.move(to: CGPoint(x: x2, y: 0)); path.addLine(to: CGPoint(x: x2, y: size.height))
                    path.move(to: CGPoint(x: 0, y: y1)); path.addLine(to: CGPoint(x: size.width, y: y1))
                    path.move(to: CGPoint(x: 0, y: y2)); path.addLine(to: CGPoint(x: size.width, y: y2))
                    context.stroke(path, with: .color(lineColor), lineWidth: 1)
                }
                if mode == .crosshair || mode == .both {
                    var path = Path()
                    let cx = size.width / 2
                    let cy = size.height / 2
                    path.move(to: CGPoint(x: cx - 18, y: cy)); path.addLine(to: CGPoint(x: cx + 18, y: cy))
                    path.move(to: CGPoint(x: cx, y: cy - 18)); path.addLine(to: CGPoint(x: cx, y: cy + 18))
                    context.stroke(path, with: .color(Color.white.opacity(0.7)), lineWidth: 1.2)
                }
            }
            .ignoresSafeArea()
            .allowsHitTesting(false)
        }
    }
}

struct ScreenSaverOverlay: View {
    let level: Int
    let onTapWake: () -> Void

    var body: some View {
        if level > 0 {
            Color.black
                .opacity(level == 1 ? 0.85 : 1.0)
                .ignoresSafeArea()
                .overlay(
                    Text(level == 2 ? "Screen dimmed · Tap to wake" : "Dim mode · Tap to wake")
                        .font(.caption)
                        .foregroundColor(.white.opacity(0.35))
                )
                .onTapGesture(perform: onTapWake)
        }
    }
}
