import SwiftUI

struct AudioLevelMeter: View {
    let level: Float
    let clipped: Bool
    let muted: Bool

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule()
                    .fill(Color.white.opacity(0.18))
                Capsule()
                    .fill(muted ? Color.gray : (clipped ? Color.red : Color.green))
                    .frame(width: max(2, geo.size.width * CGFloat(muted ? 0 : min(max(level, 0), 1))))
            }
        }
        .frame(width: 56, height: 6)
    }
}

struct CrewBannerView: View {
    let snapshot: CrewSnapshot
    let onReply: (CameraReply) -> Void

    var body: some View {
        if let cue = snapshot.cue {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 8) {
                    Text(cue.timing.label)
                        .font(.caption2.weight(.black))
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(cue.timing == .moveNow ? Color.orange : Color.blue)
                        .foregroundColor(.white)
                        .clipShape(RoundedRectangle(cornerRadius: 4))
                    Text(cue.text)
                        .font(.subheadline.weight(.semibold))
                        .foregroundColor(.white)
                }
                HStack(spacing: 6) {
                    ForEach(CameraReply.allCases) { reply in
                        Button(reply.label) {
                            onReply(reply)
                        }
                        .font(.caption2.weight(.semibold))
                        .padding(.horizontal, 8)
                        .padding(.vertical, 5)
                        .background(snapshot.reply == reply ? Color.green : Color.white.opacity(0.16))
                        .foregroundColor(.white)
                        .clipShape(Capsule())
                    }
                }
            }
            .padding(10)
            .background(.ultraThinMaterial)
            .environment(\.colorScheme, .dark)
            .clipShape(RoundedRectangle(cornerRadius: 12))
        }
    }
}
