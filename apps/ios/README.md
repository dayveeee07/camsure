# CamSure for iOS (Experimental Sideload Build)

Native Swift/SwiftUI iOS sender targeting the existing CamSure wire protocols
(`_camsure-rtp._udp`, `CSWS`, `RTP` H.264/HEVC with RFC 8285 extensions, `CSKF`,
`CSNK`, `CSC2` / `CSZ1`, `CSAP` 48 kHz PCM audio, and `CSAO` Opus wire framing).

> **Note:** This build is generated via GitHub Actions `macos-*` CI as an
> **unsigned `.ipa`** for sideloading. Because it has not yet been tested on
> physical iOS hardware, treat it as an experimental build until qualified on a
> real iPhone and local network with OBS.

## Build on CI
Trigger the **CamSure iOS Sideload** workflow in GitHub Actions
(`.github/workflows/ios-sideload.yml`) or push to a branch matching
`codex/ios-*`. It will:
1. Generate the Xcode project with XcodeGen (`project.yml`).
2. Run the `CamSureTests` protocol unit test suite on an iOS Simulator.
3. Compile the app unsigned for `iphoneos` (arm64).
4. Package `Payload/CamSure.app` into `CamSure-iOS-unsigned.ipa` and upload it
   as a workflow artifact.

## Sideloading Options (Free Apple ID)
- **AltStore / SideStore / Sideloadly:** Import `CamSure-iOS-unsigned.ipa` and
  sign it with your own Apple ID. Free Apple ID builds expire every 7 days and
  can be refreshed automatically (AltStore/SideStore) or re-signed.
- On first launch, allow **Camera**, **Microphone**, and **Local Network**
  permissions.

## Known Differences vs Android
- **Audio codec:** Live audio currently transmits uncompressed 48 kHz 16-bit
  PCM (`CSAP`, 992-byte packets with Wi-Fi staggered redundancy), which Windows
  and macOS CamSure receivers support natively. `CsaoPacketProtocol` (`CSAO`
  Opus framing) is ported and unit-tested, ready for a future `libopus` SPM
  integration.
- **USB transport:** Android-specific USB tethering discovery is omitted; use
  Wi-Fi/LAN (or iOS Personal Hotspot over USB where exposed as a local IPv4
  subnet).
- **Manual white balance:** Mapped via `AVCaptureDevice` temperature/tint gains
  when the active lens supports `locked` white balance.
