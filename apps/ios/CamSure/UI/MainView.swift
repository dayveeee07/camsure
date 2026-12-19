import SwiftUI

struct MainView: View {
    @StateObject private var session = CamSureSession()
    @State private var showControls = false
    @State private var showSettings = false

    var body: some View {
        ZStack {
            PreviewView(session: session.cameraEngine.captureSession) { point in
                session.cameraEngine.focusAt(point: point)
            }
            .ignoresSafeArea()

            FramingOverlayView(mode: session.framingGuide)
            TallyOverlayView(tallyState: session.tallyState)

            if let identify = session.identifyBanner {
                Text(identify)
                    .font(.largeTitle.weight(.black))
                    .padding(.horizontal, 28)
                    .padding(.vertical, 16)
                    .background(Color.yellow.opacity(0.92))
                    .foregroundColor(.black)
                    .clipShape(RoundedRectangle(cornerRadius: 16))
            }

            VStack(spacing: 10) {
                // Top telemetry bar
                HStack(spacing: 10) {
                    Circle()
                        .fill(session.isStreaming ? Color.red : Color.gray)
                        .frame(width: 10, height: 10)
                    Text(session.isStreaming
                         ? "\(session.activeCodec.label) \(session.resolution.label) · \(String(format: "%.1f", session.liveFps)) fps · \(session.liveBitrateKbps) kbps"
                         : session.statusText)
                        .font(.caption.weight(.semibold))
                        .foregroundColor(.white)
                        .lineLimit(1)
                    Spacer()
                    AudioLevelMeter(level: session.audioMeterLevel, clipped: session.audioClipped, muted: session.micMuted || !session.micEnabled)
                    Button {
                        session.setMicMuted(!session.micMuted)
                    } label: {
                        Image(systemName: (session.micMuted || !session.micEnabled) ? "mic.slash.fill" : "mic.fill")
                            .foregroundColor(session.micMuted ? .red : .white)
                    }
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(.ultraThinMaterial)
                .environment(\.colorScheme, .dark)
                .clipShape(Capsule())
                .padding(.horizontal, 12)
                .padding(.top, 8)

                if session.crewSnapshot.cue != nil {
                    CrewBannerView(snapshot: session.crewSnapshot) { reply in
                        session.sendCrewReply(reply)
                    }
                    .padding(.horizontal, 12)
                }

                Spacer()

                // Bottom action bar
                HStack(spacing: 16) {
                    Button {
                        showSettings = true
                    } label: {
                        VStack(spacing: 2) {
                            Image(systemName: "gearshape.fill").font(.title3)
                            Text("Setup").font(.caption2)
                        }
                        .foregroundColor(.white)
                        .frame(width: 58, height: 50)
                        .background(.ultraThinMaterial)
                        .environment(\.colorScheme, .dark)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                    }

                    Button {
                        session.toggleStream()
                    } label: {
                        Text(session.isStreaming ? "STOP" : "START")
                            .font(.headline.weight(.black))
                            .tracking(1.2)
                            .foregroundColor(.white)
                            .padding(.horizontal, 32)
                            .padding(.vertical, 14)
                            .background(session.isStreaming ? Color.red : Color.blue)
                            .clipShape(Capsule())
                    }

                    Button {
                        showControls = true
                    } label: {
                        VStack(spacing: 2) {
                            Image(systemName: "slider.horizontal.3").font(.title3)
                            Text("Controls").font(.caption2)
                        }
                        .foregroundColor(.white)
                        .frame(width: 58, height: 50)
                        .background(.ultraThinMaterial)
                        .environment(\.colorScheme, .dark)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                    }
                }
                .padding(.bottom, 16)
            }

            ScreenSaverOverlay(level: session.screenSaverLevel) {
                session.screenSaverLevel = 0
            }
        }
        .preferredColorScheme(.dark)
        .onAppear { session.onAppear() }
        .onDisappear { session.onDisappear() }
        .sheet(isPresented: $showControls) {
            ControlsSheet(session: session)
        }
        .sheet(isPresented: $showSettings) {
            SettingsSheet(session: session)
        }
    }
}
