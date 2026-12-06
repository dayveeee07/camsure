# PROGRESS.md

## 2026-12-07 — Slice 4: Generic 4K, HEVC (H.265), Opt-In 10-bit HLG HDR & Ethernet Priority (`D-050`)

- **Summary of changes:**
  - **Android Codec, HDR, 4K & Ethernet Priority ([VideoCodecConfig.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/phase3/VideoCodecConfig.kt), [BitratePreset.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/phase3/BitratePreset.kt), [EncodedAccessUnitSink.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/phase4/EncodedAccessUnitSink.kt), [SenderPolicy.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/phase4/SenderPolicy.kt), [RtpH264Sender.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/phase4/RtpH264Sender.kt), [NsdReceiverDiscovery.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/phase4/NsdReceiverDiscovery.kt), [CameraToEncoderExperiment.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/phase3/CameraToEncoderExperiment.kt), [MainActivity.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/ui/MainActivity.kt), [HevcRtpAndConfigTest.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/test/java/com/camsure/profiler/phase4/HevcRtpAndConfigTest.kt)):** Added `VideoCodecId` (`PT=96` H.264 / `PT=97` HEVC), `VideoCodecPreference` (`Auto`/`H.264`/`HEVC`), `VideoDynamicRange` (`SDR`/`HLG10`), `20/28/35 Mbps` 4K bitrate presets + `0.70×` Auto scaling for HEVC, `HevcNalUnits` + `HevcRtpPacketizer` (RFC 7798 single NAL / `FU=49`, `VPS+SPS+PPS`), generic 4K resolution discovery (defaulting unset resolution cleanly to `1920×1080`), API 33+ `HLG10` (`DynamicRangeProfiles` concurrent `STANDARD` preview check + `HEVCProfileMain10` `BT.2020/HLG`), and `rankLanTransport` Ethernet-over-Wi-Fi priority.
  - **Windows RTP Receiver ([EncodedVideoAccessUnit.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/EncodedVideoAccessUnit.cs), [DnsSdReceiverAdvertisement.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/DnsSdReceiverAdvertisement.cs), [WirelessSlot.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/WirelessSlot.cs), [RtpReorderBuffer.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/RtpReorderBuffer.cs), [EncodedAuPipe.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/EncodedAuPipe.cs), [Program.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/Program.cs), [WirelessSlotSelfTest.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/WirelessSlotSelfTest.cs), [ReceiverSelfTest.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/ReceiverSelfTest.cs)):** Added `video=hevc,h264` DNS-SD TXT, `PT=97` slot/reorder/NACK handling, RFC 7798 single/AP/FU reassembly with `VPS+SPS+PPS` tracking, `4 MiB` AU ceiling (`8 MiB` IPC buffer, header `flags` bit 2 = HEVC), and HEVC unit tests.
  - **Windows OBS Plugin ([video-decoder.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/video-decoder.hpp), [video-decoder.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/video-decoder.cpp), [video-session.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/video-session.cpp), [CMakeLists.txt](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/CMakeLists.txt), [hevc-fixtures.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/tests/hevc-fixtures.hpp), [decoder.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/tests/decoder.cpp)):** Replaced `H264Decoder` with `FfmpegVideoDecoder` supporting `H.264` + `HEVC`, `NV12`/`I420`/`P010`/`I010`, and `BT709`/`BT601`/`BT2020_HLG`/`BT2020_PQ`, and upgraded `VideoSession::present` to `obs_source_output_video2` + `video_format_get_parameters_for_format`.
  - **macOS OBS Plugin ([wireless-video.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-video.hpp), [wireless-video.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-video.cpp), [macos-camera.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/macos-camera.cpp), [wireless-video-test.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-video-test.cpp)):** Added `video=hevc,h264` TXT advertisement, RFC 7798 `PT=97` reassembly/NACK, `CMVideoFormatDescriptionCreateFromHEVCParameterSets`, 10-bit `P010` VideoToolbox decode, and `obs_source_output_video2` (`VIDEO_CS_2100_HLG`/`PQ`).
- **Verification & Artifacts:**
  - **Android:** `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug assembleRelease` passed (**83** unit tests across **20** suites, `0` failures, `0` skipped, `0` lint errors).
    - Signed Release APK: [app-release.apk](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/build/outputs/apk/release/app-release.apk) (`1,015,060` bytes, SHA-256 `1A84D23DED1E716A221827CA6954778A5048FA2FEECAC2E3773595D33A57ACA9`).
    - Debug APK: [app-debug.apk](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/build/outputs/apk/debug/app-debug.apk) (`1,553,100` bytes, SHA-256 `475B3581EBB510FA0958E23FAF4AD89DE7E57A99DA237E361E6515DAA5FFCB9B`).
  - **Windows C# Receiver & Native OBS Plugin:** `dotnet build -c Release` (`0` warnings/`0` errors), `--self-test` (**8** suites passed), `camsure-decoder-test.exe` passed under both D3D11VA (`HEVC 8-bit SDR NV12`, `HEVC 10-bit HLG P010 BT2020_HLG`, H.264 720p/1080p/4K + 4×1080p concurrent + HEVC→H.264 switch) and `CAMSURE_FORCE_SOFTWARE=1` (`I010 BT2020_HLG`), all 6 remaining native unit tests passed, `run-video-probe.ps1 -Audio -Wireless` (**157** distinct frames) passed, and `--zoom-obs-test` passed.
    - Windows Installer: [CamSure-Setup-1.0.0-x64.exe](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/dist/CamSure-Setup-1.0.0-x64.exe) (`39,488,185` bytes, SHA-256 `0A5E90872B8C8ABE1BAA7195327D0BA8CDC39BB8262904894EBAAAA58D4D718F`, bundled self-contained `win-x64` receiver passed `--self-test`).
  - **macOS Portable Probe & Build Kit:** [CamSure-Mac-Intel-WiFi-build-kit.zip](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/dist/CamSure-Mac-Intel-WiFi-build-kit.zip) (`90,956` bytes, SHA-256 `284171EFD04BF6D87E3EC958C78B031AADA993A150CF3B2732CCB14D17010731`) extracted cleanly and passed `camsure-mac-wireless` **1/1**.
- **Open / Next:** Physical-device qualification for 4K/HEVC (`Xiaomi 14T`, `Samsung Galaxy A53`), API 33+ `HLG10` HDR capture + OBS tone-mapping, and USB-C Gigabit/PoE Ethernet priority (`TRANSPORT_ETHERNET` while Wi-Fi is up) remains open until tested on real hardware.

## 2026-12-07 — Audio-Only Companion Source: CamSure Audio Feed (`D-049`)

- **Summary of changes:**
  - **Portable Fan-Out Bus ([audio-feed-bus.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/audio-feed-bus.hpp)):** Added C++17 `AudioFeedBus` & RAII `AudioFeedSubscription` keyed by parent camera UUID with lock-safe unsubscribe (`reset()` waits for any in-flight callback) and zero-allocation fast path when unsubscribed.
  - **Shared OBS Source ([audio-feed-source.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/audio-feed-source.hpp), [audio-feed-source.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/audio-feed-source.cpp), [camera-dock.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/camera-dock.hpp)):** Implemented `camsure_audio_feed` (`OBS_SOURCE_AUDIO` only, `OBS_ICON_TYPE_AUDIO_INPUT`, zero video footprint, excluded from `camera_source_id` Dock/tally/override tracking) with camera picker sorted by `effective_camera_label`, live status polling, **Enable microphone on selected camera** button, and double-audio mixer guidance.
  - **Windows & macOS Wiring ([audio-session.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/audio-session.hpp), [audio-session.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/audio-session.cpp), [plugin-main.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/plugin-main.cpp), [en-US.ini](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/data/locale/en-US.ini), [CMakeLists.txt](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/CMakeLists.txt), [macos-camera.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/macos-camera.cpp), [macos/CMakeLists.txt](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/CMakeLists.txt)):** Published mono/stereo audio blocks from Windows `AudioSession` and macOS `Receiver::present_audio`, and registered `CamSure Audio Feed` on both platforms.
  - **Tests ([audio-feed-bus.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/tests/audio-feed-bus.cpp), [lifecycle.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/tests/lifecycle.cpp), [wireless-video-test.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-video-test.cpp)):** Added unit isolation/fan-out/concurrency tests plus real `libobs` audio-feed mirroring, hot pause/resume, and re-target checks.
- **Verification:**
  - **Windows C++ / Qt6 / `libobs` (`build_vs2026`, `RelWithDebInfo`, `/WX`):** `obs-camsure.dll` compiled cleanly (`0` warnings/`0` errors); `camsure-audio-feed-bus-test.exe`, `camsure-audio-clock-test.exe`, `camsure-audio-converter-test.exe`, `camsure-opus-audio-test.exe`, `camsure-dock-model-test.exe`, and `camsure-scene-overrides-test.exe` all passed.
  - **Real `libobs` Wireless Audio Probes:** `run-video-probe.ps1 -Audio -Wireless` passed (`157` distinct frames, `blocks=591`, `feed-blocks=591`, `feed-isolated-blocks=0`); `run-video-probe.ps1 -AudioHot -Wireless` passed (`178` distinct frames, `blocks=374`, `feed-blocks=374`, `feed-isolated-blocks=0`).
  - **macOS Portable Probe & Build Kit:** `camsure-mac-wireless` **1/1** passed including `audio_feed_bus()`; refreshed [CamSure-Mac-Intel-WiFi-build-kit.zip](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/dist/CamSure-Mac-Intel-WiFi-build-kit.zip) (`23` forward-slash entries) extracted cleanly and passed `camsure-mac-wireless` **1/1**.
  - **Windows Installer:** Rebuilt [CamSure-Setup-1.0.0-x64.exe](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/dist/CamSure-Setup-1.0.0-x64.exe) (`39,488,287` bytes, SHA256 `670A5C8A73640E7A90861B0FC138AF3E5CA69152B99264872E933EA326D01578`) via `build-installer.ps1` with self-contained `win-x64` `CamSure.RtpReceiver.exe --self-test` passing and `AudioFeedSourceName` verified in staged `data/locale/en-US.ini`.
- **Open / Next:** Physical live OBS Studio verification (two phones, audio-only scene + nested "Phone Mics" scene + tally `Idle` check) remains open.

## 2026-12-07 — Slice 3: Multi-Scene Overrides & Smooth Servo Zoom (`D-048`)

- **Summary of changes:**
  - **Android Smooth Servo Zoom ([ZoomRamp.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/control/ZoomRamp.kt), [ControlProtocolV2.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/control/ControlProtocolV2.kt), [CameraToEncoderExperiment.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/phase3/CameraToEncoderExperiment.kt), [ZoomRampTest.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/test/java/com/camsure/profiler/control/ZoomRampTest.kt), [ControlProtocolV2Test.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/test/java/com/camsure/profiler/control/ControlProtocolV2Test.kt)):** Advertised `czsm=1` capability and added thread-safe `SmoothZoomController` (`60 Hz` handler ticks, smoothstep logarithmic zoom interpolation over `0..10,000 ms`, seamless mid-ramp retargeting, immediate manual-drag cancellation).
  - **Multi-Command Queue & `czsm` Forwarding ([ZoomControl.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/ZoomControl.cs), [ZoomControlSelfTest.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/ZoomControlSelfTest.cs), [camera-dock-types.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/camera-dock-types.hpp), [zoom-control.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/zoom-control.hpp), [zoom-control.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/zoom-control.cpp), [control-v2.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/control-v2.cpp)):** Forwarded `czsm` across Windows/macOS receivers and upgraded Windows command queues to a 16-entry bounded FIFO (`1500 ms` TTL) draining back-to-back scene override bursts without idle sleeps.
  - **Scene Override Engine & UI ([scene-overrides.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/scene-overrides.hpp), [camera-dock.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/camera-dock.cpp), [scene-overrides.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/tests/scene-overrides.cpp), [CMakeLists.txt](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/CMakeLists.txt), [wireless-video-test.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-video-test.cpp)):** Built portable `SceneOverrideStore`, capability-gated `plan_override_actions`, and `should_fire_override` (Preview On-Air interlock + Program fallback + smooth/instant fallback); added per-camera zoom speed selector (`Instant`/`0.4s`/`1.2s`/`2.5s`) + `1×`/`1.5×`/`2×`/`3×` presets, active scene-rule chips, **Scene Overrides** editor (**Capture Current Look**, partial field checkboxes, Program vs Preview preload trigger), **Overrides: On/Paused** overview toggle, and OBS scene collection persistence (`obs_frontend_add_save_callback`).
- **Verification:**
  - **Android:** `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` passed (**75** unit tests across **18** suites, `0` failures, `0` skipped, `0` lint errors, APK assembled).
  - **Windows Receiver:** `dotnet build -c Release` (`0` warnings, `0` errors), `--self-test` (**8** suites passed), and `package-receiver.ps1` staged `plugins/obs-camsure/data/receiver/`.
  - **Windows C++ / Qt6 / `libobs`:** `cmake --build build_vs2026 --config RelWithDebInfo` (`/WX`, `0` errors); `camsure-scene-overrides-test.exe`, `camsure-dock-model-test.exe`, `camsure-audio-clock-test.exe`, `camsure-audio-converter-test.exe`, `camsure-opus-audio-test.exe`, `camsure-decoder-test.exe`, `camsure-receiver-process-test.exe`, `run-video-probe.ps1 -Audio -Wireless` (**157** distinct frames), and `--zoom-obs-test` all passed.
  - **macOS Portable Probe & Build Kit:** `camsure-mac-wireless` **1/1** passed; refreshed [CamSure-Mac-Intel-WiFi-build-kit.zip](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/dist/CamSure-Mac-Intel-WiFi-build-kit.zip) (`20` forward-slash entries including `src/scene-overrides.hpp`) extracted and passed `camsure-mac-wireless` **1/1**.
- **Open / Next:** Physical live OBS smooth-zoom & multi-scene testing remains open; Slices 1–3 are now complete and **Slice 4 (4K / HEVC wireless support)** is unblocked for whenever requested.

## 2026-12-06 — Slice 2: Multi-Cam OBS Dock Overhaul (`D-047`)

- **Summary of changes:**
  - **Portable Dock Model & Interface ([camera-dock-model.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/camera-dock-model.hpp), [camera-dock.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/camera-dock.hpp)):** Added C++17 role sanitization/auto-fallback (`effective_camera_label`), parameter chip formatting (`4K`/`1440p`/`1080p`/`720p`, Mbps/kbps, profile labels), fleet summarization (`FleetSummary`), and sorting (`TallyFirst`, `NameAsc`), plus `CameraDockStatus` telemetry/parameter fields and dock setter hooks (`camera_dock_set_role_name`, `camera_dock_set_audio_enabled`, `camera_dock_set_latency_profile`, `camera_dock_set_receiver_running`).
  - **Windows & macOS Hooks ([video-session.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/video-session.hpp), [video-session.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/video-session.cpp), [plugin-main.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/plugin-main.cpp), [macos-camera.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/macos-camera.cpp)):** Tracked live frame dimensions and decoder backend (`D3D11VA`/`Software`/`VideoToolbox`), added persisted optional `role_name` (blank = auto-assigned from OBS source name) without disrupting active Windows video sessions, updated **Identify** and slot advertisements to use effective labels, and wired audio/latency/receiver dock controls.
  - **Multi-Cam Dock UI ([camera-dock.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/camera-dock.cpp)):** Added a pinned fleet overview header (`Cameras · Live · ON AIR · PVW`, alert pill, persisted `Compact` toggle, `Sort: Tally first` / `Name A–Z`, and `Fleet` batch actions) above per-camera cards featuring optional **Role** editing, live stream/backend/lens/battery/thermal/drop chips, inline **Mic On/Off**, **Latency Profile**, and **Start/Stop** buttons while preserving crew cues, reply pills, zoom, and the capability-gated Controls drawer.
  - **Tests & Build Kit ([dock-model.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/tests/dock-model.cpp), [CMakeLists.txt](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/CMakeLists.txt), [wireless-video-test.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-video-test.cpp)):** Added `camsure-dock-model-test` and macOS `dock_model()` coverage.
- **Verification:**
  - **Windows OBS Plugin (`RelWithDebInfo`, `/WX`):** Built cleanly with `0` warnings/errors; passed `camsure-dock-model-test.exe`, `camsure-audio-clock-test.exe`, `camsure-audio-converter-test.exe`, `camsure-opus-audio-test.exe`, `camsure-decoder-test.exe`, `camsure-receiver-process-test.exe`, `run-video-probe.ps1 -Audio -Wireless` (`158` distinct frames), and `--zoom-obs-test`.
  - **macOS Portable Probe & Build Kit:** `camsure-mac-wireless` **1/1** passed; refreshed [CamSure-Mac-Intel-WiFi-build-kit.zip](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/dist/CamSure-Mac-Intel-WiFi-build-kit.zip) (`19` forward-slash entries) extracted and passed `camsure-mac-wireless` **1/1**.
- **Open / Next:** Physical OBS multi-camera Qt dock visual/interaction check remains open; **Slice 3 (Multi-Scene Overrides)** is next (Slice 4 HEVC/4K held until Slice 3 completes).

## 2026-12-06 — Slice 1: Wireless resilience, ABR, latency profiles, and `CSAO` Opus + FEC audio (`D-046`)

- **Summary of changes:**
  - **Android ([SenderPolicy.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/phase4/SenderPolicy.kt), [NackFeedbackProtocol.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/phase4/NackFeedbackProtocol.kt), [RtpH264Sender.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/phase4/RtpH264Sender.kt), [AdaptiveBitrateController.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/phase3/AdaptiveBitrateController.kt), [CameraToEncoderExperiment.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/phase3/CameraToEncoderExperiment.kt)):** Added Wi-Fi packet burst pacing (`wifiBurstPackets` 12/24), `512 KiB`/`1 MiB` `SO_SNDBUF`, DSCP CS4 (`0x80`), 24-byte `CSNK` v1 selective NACK + 256-slot `RtpRetransmissionBuffer` with single-writer `sendLoop` drain, and live `PARAMETER_KEY_VIDEO_BITRATE` Adaptive Bitrate (`AdaptiveBitrateController`).
  - **Android Opus & UI ([OpusTransportProtocol.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/audio/OpusTransportProtocol.kt), [OpusAudioEncoder.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/audio/OpusAudioEncoder.kt), [NsdReceiverDiscovery.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/phase4/NsdReceiverDiscovery.kt), [MicrophoneStream.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/audio/MicrophoneStream.kt), [MainActivity.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/ui/MainActivity.kt)):** Added API 29+ `MediaCodec` 48 kHz Opus (mono 64 kbps / stereo 96 kbps, 20 ms / `960` samples) over `CSAO` v1 with piggybacked `N-1` FEC, `audio=opus,pcm` mDNS negotiation with automatic `CSAP` fallback, and stream-locked UI controls (`adaptiveBitrateSwitch`, `microphoneCodecSpinner`, `microphoneStereo`) + diagnostics.
  - **Windows Receiver ([LatencyProfile.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/LatencyProfile.cs), [NackFeedback.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/NackFeedback.cs), [RtpReorderBuffer.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/RtpReorderBuffer.cs), [PcmAudioPipe.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/PcmAudioPipe.cs), [Program.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/Program.cs), [DnsSdReceiverAdvertisement.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/DnsSdReceiverAdvertisement.cs), [WirelessSlot.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/WirelessSlot.cs)):** Added `ultra-low`/`balanced`/`stable` profiles (`--latency-profile`), `2 MiB` LAN `SO_RCVBUF`, `CSNK` v1 NACK & telemetry, bounded `RtpReorderBuffer` (0-ms fast path, expiry fallback to `CSKF`), `audio=opus,pcm` TXT advertisement, and `CSAO` v1 + `N-1` FEC IPC (`0x4F415343`) forwarding.
  - **Windows OBS Plugin ([opus-decoder.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/opus-decoder.hpp), [opus-decoder.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/opus-decoder.cpp), [audio-converter.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/audio-converter.hpp), [audio-session.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/audio-session.cpp), [receiver-process.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/receiver-process.cpp), [plugin-main.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/plugin-main.cpp), [opus-audio.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/tests/opus-audio.cpp)):** Added FFmpeg `AV_CODEC_ID_OPUS` decoder + `PlanarAudioConverter`, stereo/mono planar float OBS submission, and **Wireless latency profile** source property.
  - **macOS OBS Plugin ([CMakeLists.txt](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/CMakeLists.txt), [wireless-video.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-video.hpp), [wireless-video.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-video.cpp), [wireless-audio.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-audio.hpp), [wireless-audio.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-audio.cpp), [macos-camera.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/macos-camera.cpp), [wireless-video-test.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-video-test.cpp)):** Added `AudioToolbox` `kAudioFormatOpus` decoder (`MacOpusDecoder`), `audio=opus,pcm` Bonjour TXT, `2 MiB` `SO_RCVBUF`, `RtpReorderBuffer` + `CSNK`, `CSAO` v1 + `N-1` FEC + `take_planar`, **Wireless latency profile** source property, and unit tests.
- **Verification:**
  - **Android:** `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` passed (**72** unit tests passed including `NackFeedbackProtocolTest`, `AdaptiveBitrateControllerTest`, and `OpusTransportProtocolTest`; `0` lint errors; debug APK built).
  - **Windows Receiver:** `dotnet build -c Release` (`0` warnings, `0` errors), `--self-test` (all **8** `PASS` results including `CSNK` NACK reorder/expiry and `CSAO` FEC), and `package-receiver.ps1` staged `plugins/obs-camsure/data/receiver/`.
  - **Windows OBS Plugin:** `cmake --build build_vs2026 --config RelWithDebInfo` (`/WX`, `0` errors); `camsure-audio-clock-test.exe`, `camsure-audio-converter-test.exe`, `camsure-opus-audio-test.exe` (`rmsL=0.350 rmsR=0.177`), `camsure-decoder-test.exe`, `camsure-receiver-process-test.exe`, `run-video-probe.ps1 -Audio -Wireless` (`127` distinct frames), `run-video-probe.ps1 -AudioHot -Wireless` (`179` distinct frames), and `--zoom-obs-test` (`PASS: native OBS zoom integration...`) all passed.
  - **macOS Portable Probe & Kit:** Repo `camsure-mac-wireless` **1/1** passed; refreshed `plugins/obs-camsure/dist/CamSure-Mac-Intel-WiFi-build-kit.zip` (`18` forward-slash entries) extracted and passed `camsure-mac-wireless` **1/1**.
- **Open / Next:** Intel macOS OBS build/physical load check and physical Android-to-Windows/macOS 5 GHz soak remain open; **Slice 2** (Multi-Cam OBS Dock overhaul) and **Slice 3** (Multi-Scene overrides) are next (Slice 4 HEVC/4K held until Slices 1–3 complete).

## 2026-12-06 — Wi-Fi & long-service audio resilience (`D-045`)

- **Root causes addressed:**
  - Tight 30 ms reorder / 100 ms max-age/skew bounds across Android, Windows, and macOS left minimal headroom for 5 GHz Wi-Fi jitter in crowded church rooms.
  - Uncompressed single-shot `CSAP` v1 UDP audio packets had no QoS priority or redundancy behind H.264 video bursts, and any single transient `IOException` on Android killed `MicrophoneStream` permanently for the rest of the stream.
  - Un-reanchored phone-to-PC crystal clock drift crossed the 100 ms skew cliff during long services (continuous drops on Windows; full queue clear on macOS).
  - Gaps >= 15 ms dropped abruptly to `0.0f` silence, and macOS drained only one UDP datagram per `poll()` wakeup alongside synchronous VideoToolbox decoding (`256 KiB` `SO_RCVBUF`).
- **Changes (backward-compatible `CSAP` v1 992-byte wire format unchanged):**
  - **Android ([AudioTransportResilience.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/audio/AudioTransportResilience.kt), [MicrophoneStream.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/audio/MicrophoneStream.kt)):** Added `AudioTransportPolicy` (Wi-Fi: 24-block queue, 250 ms age limit, 64 KiB `SO_SNDBUF`, DSCP EF `0xB8` / WMM Voice, 10 ms staggered previous-packet redundancy cleared immediately on mute/error, 5-second transient `IOException` send-error budget; USB: 15-block queue, 100 ms age limit, no redundancy, immediate fail-fast stop), `THREAD_PRIORITY_URGENT_AUDIO` capture with 15,360-byte `AudioRecord` ring, `THREAD_PRIORITY_AUDIO` send, and `redundantSent`/`sendErrors` diagnostics. Added unit tests in [MicrophoneStreamPolicyTest.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/test/java/com/camsure/profiler/audio/MicrophoneStreamPolicyTest.kt).
  - **Windows Receiver ([PcmAudioPipe.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/PcmAudioPipe.cs), [Program.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/Program.cs), [PcmAudioSelfTest.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/PcmAudioSelfTest.cs)):** Added transport-aware buffering (`30` blocks / `60 ms` reorder / `250 ms` max age on LAN; `15` / `30 ms` / `150 ms` on `--transport usb`), newest-beats-oldest overflow eviction, and staggered duplicate/overflow coverage in `PcmAudioSelfTest`.
  - **Shared Converter & Windows OBS ([audio-converter.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/audio-converter.hpp), [stream-clock.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/stream-clock.hpp), [audio-session.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/audio-session.cpp), [audio-clock.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/tests/audio-clock.cpp), [audio-converter.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/tests/audio-converter.cpp)):** Added 144-sample (3 ms) `AudioConverter::conceal_gap()` fade-out and `arm_fade_in()` recovery, raised `AudioSession` limits to `250 ms` age/gap and `300 ms` skew, added `StreamClock::reanchor_drift()` after 5 consecutive out-of-window blocks without letting video decoder resets shift `anchor()`, and logged `reanchors=`.
  - **macOS OBS ([wireless-audio.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-audio.hpp), [wireless-audio.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-audio.cpp), [macos-camera.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/macos-camera.cpp), [wireless-video-test.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-video-test.cpp)):** Raised `SO_RCVBUF` to `1 MiB`, drained up to 64 UDP datagrams per `poll()` iteration before VideoToolbox decode (clearing queued units on lease changes), raised `WirelessAudio` to `30` blocks / `60 ms` reorder / `250 ms` age / `300 ms` skew with `reanchor_clock()` preserving fresh queued blocks on >= 300 ms drift, added smooth gap concealment, and logged `audio-dup`/`audio-exp`/`audio-skew`/`audio-concealed`.
- **Verification:**
  - **Android:** `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` passed (**63/63** unit tests across 14 suites including `MicrophoneStreamPolicyTest`, 0 skipped, 0 lint errors, debug APK built).
  - **Windows Receiver:** `dotnet build` (0 warnings, 0 errors), `--self-test` (**8/8** suites passed), and `package-receiver.ps1` staged `plugins/obs-camsure/data/receiver/`.
  - **Windows OBS Plugin:** `cmake --build plugins\obs-camsure\build_vs2026 --config RelWithDebInfo` (0 warnings, 0 errors); `camsure-audio-clock-test.exe`, `camsure-audio-converter-test.exe`, `camsure-decoder-test.exe`, `camsure-receiver-process-test.exe`, `run-video-probe.ps1 -Audio -Wireless` (`156` distinct frames), `run-video-probe.ps1 -AudioHot -Wireless` (`176` distinct frames), and `run-video-probe.ps1 -Audio` (`156` distinct frames, `audio blocks=590 tone=492 silence=98 drift-adjusted=3 shared-timeline-samples=154 isolated-source-blocks=0`) all passed.
  - **macOS Portable Probe:** Repo `camsure-mac-wireless` **1/1** passed; refreshed `plugins/obs-camsure/dist/CamSure-Mac-Intel-WiFi-build-kit.zip` (`58,540` bytes) extracted and passed `camsure-mac-wireless` **1/1**.
- **Open:** Physical Android-to-Windows/macOS live-service soak (verifying rebuilt APK + Windows/macOS OBS plugins over a full service on 5 GHz Wi-Fi).

## 2026-12-06 — Fix macOS CSC2 control/tally/dock startup race and dock styling

- **Root cause:** On macOS
  ([macos-camera.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/macos-camera.cpp)),
  `Receiver::receive()` required an already-received RTP video packet
  (`has_media_peer` / `media_ssrc`) before accepting `CSC2` `HELLO`, and
  Android's `RemoteZoomClient` started immediately on camera session
  configuration before the first encoded RTP packet arrived. Rejecting that
  initial `HELLO` caused `RemoteZoomClient` to fall back permanently to `CSZ1`
  for the rest of the stream, leaving `control_active == false`, all dock cue
  and camera controls unusable on macOS, and the Android tally pill stuck on
  **OBS STATUS UNKNOWN**.
- **Changes:**
  - Added portable `ControlHandshake` in
    [control-v2.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/control-v2.hpp)
    and
    [control-v2.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/control-v2.cpp)
    (with unit coverage in `control_handshake_with_slot()` in
    [wireless-video-test.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-video-test.cpp))
    to authorize `CSC2` against the `CSWS` slot lease (`slot.owns_stream(...)`)
    and defer an early `HELLO` up to 1500 ms until the lease claim completes.
  - Updated
    [macos-camera.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/macos-camera.cpp)
    to pass initial OBS tally into `Receiver`, retry paired ephemeral UDP+TCP
    binds up to 8 times, set `SO_NOSIGPIPE` on accepted control sockets, sync
    leases before TCP handling while preserving matching unestablished clients,
    enforce pre-`HELLO` / reply timeouts, and log `CSC2` connect/reject/close
    events.
  - Updated
    [camera-dock.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/camera-dock.cpp)
    so `CameraRow::apply_reply_visuals()` updates row border styling through
    `sync_row_style()` instead of wiping `row_frame_style()` on 500 ms
    refreshes, null-guards `obs_source_get_uuid()` in tally lookups, and falls
    back to `dock->parentWidget()` when resolving the `QDockWidget`.
  - Updated
    [RemoteZoomClient.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/control/RemoteZoomClient.kt)
    so an unconfirmed `CSZ1` fallback retries `CSC2` instead of latching
    `CSZ1` permanently after a transient early close, verified by
    `recoversCsc2AfterEarlyCloseAndRejectedCsz1Fallback` in
    [ControlProtocolV2Test.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/test/java/com/camsure/profiler/control/ControlProtocolV2Test.kt).
- **Verification:**
  - macOS portable protocol probe (`CAMSURE_MAC_PROTOCOL_TEST_ONLY=ON`):
    `camsure-mac-wireless` **1/1** passed.
  - Windows OBS plugin (`RelWithDebInfo` `/WX`): built `obs-camsure.dll` with 0
    warnings/errors; `CamSure.RtpReceiver.dll --zoom-obs-test` against real
    `libobs`, `camsure-audio-clock-test.exe`,
    `camsure-audio-converter-test.exe`, and `camsure-receiver-process-test.exe`
    all passed.
  - Android: `.\gradlew.bat testDebugUnitTest lintDebug` passed (**60/60** unit
    tests across 13 suites, 0 skipped, 0 lint errors).
  - Refreshed `plugins/obs-camsure/dist/CamSure-Mac-Intel-WiFi-build-kit.zip`
    (`57,220` bytes, including `src/audio-converter.hpp`); extracted archive
    built and passed `camsure-mac-wireless` **1/1**.
  - **GitHub Actions macOS build (`codex/macos-wifi-build`):** Pushed fixes to
    `codex/macos-wifi-build` (final commit `647bcc1968d568e995212c075fdfc23f90b571cb`).
    Workflow run `47609913234` (`https://github.com/dayveeee07/camsure/actions/runs/47609913234`)
    passed all 3 jobs (`Intel`, `AppleSilicon`, and `Publish macOS Release`),
    updating GitHub Release `v1.0.0-macos`:
    - `CamSure-Mac-Intel-v1.0.0.zip` (`140,180` bytes)
    - `CamSure-Mac-AppleSilicon-v1.0.0.zip` (`132,879` bytes)
- **Open:** Physical Mac OBS (`obs-camsure.plugin` from `v1.0.0-macos`) +
  Android phone rehearsal for dock cues, camera controls, and live tally
  transitions remains open.

## 2026-12-06 — Camera cue discoverability and smaller Android tally

- The installed Windows plugin matched the earlier cue build. The OBS log
  confirmed dock registration, and the user found the CamSure dock.
- Added **Tools → CamSure Camera Cues** as a second way to open the shared
  dock. Each camera row now places **Send cue** directly below its name and
  tally. Source properties point to the Tools shortcut on both platforms.
- Android uses a compact tally badge and speech-bubble button near the top
  edge. The reply menu opens from the bubble. Active cues show in a compact
  banner and the full-preview border is removed.
- Windows plugin build and macOS portable protocol probe passed. Android
  assembled the debug APK, passed lint and passed all 59 unit tests using
  the available cached AAPT2 binary. Built
  `CamSure-Setup-Crew-Cues-UI-x64.exe` with the verified self-contained
  receiver from the preceding installer. Physical phone layout acceptance
  remains open.
- Added immediate cue-change transmit parity in
  [macos-camera.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/macos-camera.cpp),
  updated [BETA-INSTALL.md](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/BETA-INSTALL.md)
  and [README.md](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/README.md)
  to match **Tools → CamSure Camera Cues** / **Send cue** and the compact
  Android reply UI, and refreshed
  `plugins/obs-camsure/dist/CamSure-Mac-Intel-WiFi-build-kit.zip` (including
  shared `src/` dock/cue files). Both the repo portable probe and the extracted
  standalone build-kit probe passed `camsure-mac-wireless` (**1/1**). Native
  Intel macOS `.plugin` compilation, OBS load, and physical phone/OBS rehearsal
  remain open.
- Upgraded dock camera replies in
  [camera-dock.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/camera-dock.cpp)
  to a dedicated color-coded pill (`✓ READY`, `● NEED A MOMENT`,
  `✕ CAN’T GET SHOT`, `▲ NEED HELP`) with a 3-second arrival border pulse,
  urgent row left-border accent (`Can’t get shot` / `Need help`), and
  click-to-acknowledge dismissal. Rebuilt the Windows plugin (0 warnings,
  0 errors; `camsure-lifecycle-test` 4-source D3D11 + `--zoom-obs-test`,
  `camsure-audio-clock-test`, `camsure-audio-converter-test`,
  `camsure-receiver-process-test`, and staged `CamSure.RtpReceiver --self-test`
  8/8 all passed), rebuilt `CamSure-Setup-Crew-Cues-UI-x64.exe` (`39,089,386`
  bytes, SHA256
  `F16F03F8ADABA0BA3E27F0F2D7F98AD09B16958A24CFCB284F836A3F193061AA`), and
  refreshed `CamSure-Mac-Intel-WiFi-build-kit.zip` (`48,911` bytes, verified
  1/1 with the repo and extracted portable probes). Physical OBS visual and
  live two-phone acceptance remain open.

## 2026-12-06 — Camera tally and two-way crew cues

- Implemented **ON AIR**, **PREVIEW**, **OFF AIR** and **OBS STATUS UNKNOWN**
  on the Android camera screen. Tally follows OBS Program and the selected
  Studio Mode preview. The cue overlay and replies also work when the phone
  screen saver is active.
- The shared Windows/macOS dock sends **Stand by**, **Hold shot**, or a
  saved/custom **Next shot** or **Move now** to one camera. Android sends
  **Ready**, **Need a moment**, **Can’t get shot** and **Need help** to its
  own row. Move-now cues expire after 15 seconds. A replaced cue or control
  reconnect cannot receive a reply left over from the previous cue/session.
- Host verification passed. Android assembled the debug APK, ran 59 unit
  tests and passed lint. Windows built the OBS plugin and receiver; receiver
  self-tests covered two-source cue isolation, stale nonce rejection, the
  reply round trip and unknown tally after OBS disconnect. The native
  libobs zoom/lifecycle probe also passed. The portable macOS protocol probe
  passed on Windows.
- Built the Windows manual-install ZIP with the matching self-contained
  receiver. The staged receiver passed the same self-test suite.
- Built `CamSure-Setup-Crew-Cues-x64.exe` with the standard Windows installation
  location and app ID. The isolated upgrade replaced older plugin and receiver
  DLLs, matched all 210 packaged file hashes and preserved an unrelated file.
- macOS build configuration enables the shared dock and the Intel workflow
  uses the matching OBS Qt dependencies. Native macOS build/load, physical
  two-phone OBS Studio Mode switching, screen visibility and operator practice
  remain open. Follow [the rehearsal in TESTING.md](TESTING.md#camera-tally-and-two-way-cues--2026-12-06).

## 2026-12-01 — Phase E: Windows All-Resolution D3D11VA Decode, Zero-Extra-Copy Native `NV12`, & 4-Camera Stress Proof (`D-043`)
- **Implemented:**
  - Updated [video-decoder.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/video-decoder.hpp) and [video-decoder.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/video-decoder.cpp) to enable `D3D11VA` across 720p/1080p/4K, pass ref-counted native `NV12` (or software `I420`) `AVFrame` planes with zero extra CPU copy, distinguish `HardwareDecodeError` from up to 2 transient corrupt-packet resets, and preserve the `CAMSURE_FORCE_SOFTWARE` escape hatch.
  - Updated [video-session.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/video-session.cpp) to submit native `VIDEO_FORMAT_NV12` / `VIDEO_FORMAT_I420` to OBS, log `backend`/`format`, and throttle periodic stats logs to 10 s after the initial 10 s window.
  - Updated [decoder.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/tests/decoder.cpp) and [lifecycle.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/tests/lifecycle.cpp) with NV12/I420 ownership/pixel validation, single corrupt-AU recovery without losing `D3D11VA`, a 4-thread concurrent `1080p` decoder test, and `--video-4cam` live 4-source `libobs` stress test; fixed Windows PowerShell 5.1 `Start-Process` handle caching in [run-video-probe.ps1](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/tests/run-video-probe.ps1).
- **Automated Verification (current workspace, RTX 3060 host):**
  - **OBS plugin build (`/WX`):** `cmake --build plugins\obs-camsure\build_vs2026 --config RelWithDebInfo` succeeded (0 warnings, 0 errors).
  - **Decoder suite (`camsure-decoder-test.exe`):**
    - `D3D11VA` (`NV12`): 720p (`convert-avg=0.002ms`), 1080p (`convert-avg=0.003ms`), 4K (`convert-avg=0.014ms`), transient corrupt-AU recovery preserving `D3D11VA`, and 4 concurrent 1080p decoders (`420` frames total, `xfer-avg=4.890ms`, `convert-avg=0.002ms`) all passed.
    - `CAMSURE_FORCE_SOFTWARE=1` (`software` + `I420`): 720p, 1080p, 4K, and 4 concurrent 1080p decoders (`420` frames total) all passed (`convert-avg=0.001ms`).
  - **Real `libobs` integration probes:**
    - `run-video-probe.ps1` (1080p): **PASS** (`D3D11VA` + `NV12`, `148` distinct frames, exit code `0`).
    - 4K UHD (`--video-4k`): **PASS** (`D3D11VA` + `NV12`, `pixel-copy-convert-avg/max=0.003/0.014ms`, `125` distinct frames).
    - 1080p + Audio (`--video-audio`): **PASS** (`D3D11VA` + `NV12`, `audio blocks=590`, `shared-timeline-samples=126`, `126` distinct frames). *(Note: an earlier `--video-audio` run failed once on the 10-iteration idle-pipe teardown loop at `Partial reader test pipe connection`, then passed on retry.)*
    - 4 Concurrent 1080p OBS Sources (`--video-4cam`): **PASS** (`D3D11VA` + `NV12`, `frames=[42,41,42,40]`, `pixel-copy-convert-avg=0.002–0.003ms`, clean shutdown).
  - **Regressions:** `--zoom-obs-test`, `camsure-audio-clock-test.exe`, `camsure-audio-converter-test.exe`, `camsure-receiver-process-test.exe`, and `CamSure.RtpReceiver --self-test` (8/8) all passed.
- **Open Physical Checks:** Live multi-camera rehearsal/soak in OBS Studio with physical Android phones (`1–4` cameras at 30 fps) to verify GPU load, zero-flicker bulb exposure/WB, remote OBS Dock controls, and multi-hour stability.

## 2026-12-01 — Phase D: Capability-Gated Remote Camera Controls in OBS Dock (`D-042`)
- **Implemented:**
  - **Android:** Extended [ControlProtocolV2.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/control/ControlProtocolV2.kt), [RemoteZoomClient.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/control/RemoteZoomClient.kt), [ScreenSaver.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/ui/ScreenSaver.kt), [CameraToEncoderExperiment.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/phase3/CameraToEncoderExperiment.kt), and [MainActivity.kt](file:///e:/Game%20Development/Apps/CamSure/apps/android/app/src/main/java/com/camsure/profiler/ui/MainActivity.kt) with active-route capability manifests, state sync, fail-closed `applyRemoteControlCommand`, remote screen-saver `0`/`1`/`2` switching, and remote lens switching; guarded `CameraControls` capability discovery against null JVM framework keys.
  - **Windows Receiver:** Updated [ZoomControl.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/ZoomControl.cs) and [ZoomControlSelfTest.cs](file:///e:/Game%20Development/Apps/CamSure/tools/windows-rtp-receiver/ZoomControlSelfTest.cs) to forward all `CSC2` capability/state fields and queue validated `cmd`/`val` commands by `(ssrc, nonce)`.
  - **Windows OBS Plugin & Shared Dock:** Added [camera-dock-types.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/camera-dock-types.hpp); updated [camera-dock.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/camera-dock.hpp), [camera-dock.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/camera-dock.cpp), [zoom-control.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/zoom-control.hpp), [zoom-control.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/zoom-control.cpp), and [plugin-main.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/src/plugin-main.cpp) with per-camera **Dim** button and collapsible **Controls** drawer (Focus, Auto/Manual Exposure, WB/Kelvin/Locks, Lens switch, OIS/EIS, Anti-flicker, Torch).
  - **macOS Plugin:** Updated [control-v2.hpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/control-v2.hpp), [control-v2.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/control-v2.cpp), [macos-camera.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/macos-camera.cpp), [CMakeLists.txt](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/CMakeLists.txt), and [wireless-video-test.cpp](file:///e:/Game%20Development/Apps/CamSure/plugins/obs-camsure/macos/wireless-video-test.cpp) for `CSC2` remote capabilities/commands and optional shared Dock compilation (`CAMSURE_MAC_ENABLE_DOCK`).
- **Automated Verification (current workspace):**
  - Android: `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` passed (**57/57** unit tests passing, 0 lint errors, debug APK built at `apps/android/app/build/outputs/apk/debug/app-debug.apk`).
  - Windows receiver: `dotnet build` (0 warnings, 0 errors), `--self-test` (**8/8** checks PASS including end-to-end `CSC2` `wb_mode=incandescent` over IPC + TCP and two-source isolation), and `package-receiver.ps1` passed.
  - Windows OBS plugin (`/WX`): `cmake --build plugins\obs-camsure\build_vs2026 --config RelWithDebInfo` built `obs-camsure.dll` cleanly; `--zoom-obs-test` passed against real `libobs`; all 4 native unit executables (`camsure-audio-clock-test.exe`, `camsure-audio-converter-test.exe`, `camsure-decoder-test.exe`, `camsure-receiver-process-test.exe`) passed.
  - macOS portable probe: `cmake` + `ctest --test-dir plugins\obs-camsure\macos\build_probe -C RelWithDebInfo --output-on-failure` passed (**1/1** `camsure-mac-wireless`).
- **Open Physical Checks:** Real phone + Windows OBS Studio (and Intel macOS `CAMSURE_MAC_ENABLE_DOCK=ON` build) end-to-end verification of remote focus/exposure/WB/lens/torch/dim controls and confirm macOS plugin Dock UI.

## 2026-12-01 — Phase C: Live On-Air Tally, Identify & Phone Health Telemetry (`CSC2` v1)

Status: implemented across Android, Windows receiver, Windows OBS plugin/dock,
and macOS protocol/receiver; automated unit, self-test, native `libobs`, and
portable MSVC probe checks pass. Physical phone + OBS Studio Mode / Dock checks
and Intel macOS `.plugin` compilation remain open.

- **Android (`ControlProtocolV2.kt`, `RemoteZoomClient.kt`, `TallyOverlayView.kt`,
  `ScreenSaver.kt`, `CameraToEncoderExperiment.kt`, `MainActivity.kt`):**
  - Added `CSC2` v1 framed protocol with automatic `CSZ1` fallback for legacy
    receivers and lock-free cached `PhoneHealthTelemetry` (battery %, charging,
    battery temp °C, API 29+ thermal level, FPS, bitrate, lens label).
  - Added `TallyOverlayView` showing Red (`LIVE`) / Green (`PREVIEW`) borders in
    normal preview, low-luminance corner dots during ScreenSaver Dim/Black mode,
    and a 3-second **IDENTIFY CAMERA** card on demand.
- **Windows Receiver (`ControlV2.cs`, `ZoomControl.cs`, `Program.cs`, `ZoomControlSelfTest.cs`):**
  - Multiplexed `CSC2` v1 alongside `CSZ1` on both the TCP media port and
    `<pipe>-zoom` duplex pipe with immediate wakeups on Tally/Identify/Zoom
    changes and forwarding of receiver `gaps` and `kfreq` stats.
- **Windows OBS Plugin & Dock (`zoom-control.hpp`, `zoom-control.cpp`, `plugin-main.cpp`,
  `camera-dock.hpp`, `camera-dock.cpp`):**
  - Added `TallyState` (`Idle`/`Preview`/`Program`), `PhoneTelemetry`, and
    `trigger_identify()` on `ZoomControl`, with automatic `CSZ1` fallback on
    legacy receivers.
  - Upgraded `CameraRow` in the **CamSure** OBS Dock with `LIVE` / `PVW` / `IDLE`
    badges, **Identify** button, and amber/red warning highlights for battery and
    thermal telemetry.
- **macOS Receiver (`control-v2.hpp`, `control-v2.cpp`, `macos-camera.cpp`,
  `CMakeLists.txt`, `wireless-video-test.cpp`):**
  - Added non-blocking in-process `CSC2` TCP listener on the source media port,
    driving live Tally + **Identify camera** + `PhoneHealth` status in source
    properties.
- **Verification:**
  - Android: `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` passed
    (**56 / 56** JVM unit tests across 13 suites including `ControlProtocolV2Test`;
    0 lint errors; built `apps/android/app/build/outputs/apk/debug/app-debug.apk`).
  - Windows Receiver: `dotnet build` (0 warnings/errors), `--self-test` passed
    all 8 suites including new `CSC2` tally/identify/telemetry and two-source
    isolation tests; staged via `package-receiver.ps1`.
  - Windows OBS Plugin: `cmake --build plugins\obs-camsure\build_vs2026 --config RelWithDebInfo`
    succeeded with `/WX` (`obs-camsure.dll`); `--zoom-obs-test` passed against real
    `libobs` (`camsure-lifecycle-test.exe`), verifying `CSC2`→`CSZ1` compatibility
    and two-source isolation.
  - macOS Portable Probe: `camsure-mac-wireless` CTest passed **1 / 1** on
    Windows MSVC including `control_v2` tests.

## 2026-11-30 — Phase B: Stage image quality & framing assists (Android)

Status: implemented, unit-tested, lint-clean, and packaged into debug APK.
Physical stage-lighting, OIS/EIS, and audio-meter tests remain open.

- **White Balance (`WhiteBalance.kt`, `CameraControls.kt`, `MainActivity.kt`):**
  - Added capability-gated Camera2 WB presets (`Auto`, `Bulbs`, `Fluorescent`,
    `Warm Fluo`, `Daylight`, `Cloudy`, `Shade`) plus manual Kelvin (`2500K–8000K`
    in 100K steps via `RggbChannelVector`) when `MANUAL_POST_PROCESSING` and
    color-correction keys are exposed.
  - Expanded the `"wb"` bottom editor with preset chips, Kelvin ruler (when
    manual), and existing AWB Lock (when in Auto).
- **Anti-Flicker, Stabilization & Shutter Detents (`StageControls.kt`, `Exposure.kt`, `CameraControls.kt`, `MainActivity.kt`):**
  - Added capability-gated Settings selectors for **Anti-flicker** (`Auto`,
    `50 Hz`, `60 Hz`, `Off`), **Optical stabilization (OIS)**, and **Digital
    stabilization (EIS)** (`Camera default`, `On`, `Off`), applied live without
    restarting the camera/encoder session.
  - Added canonical flicker-safe shutter detent chips (`1/30`, `1/50`, `1/60`,
    `1/100`, `1/120`, `1/250`, `1/500`) clamped to active sensor/30 fps bounds
    inside the `"shutter"` editor.
- **Framing Guides & Live Mic Meter (`FramingOverlayView.kt`, `MicrophoneStream.kt`, `CameraToEncoderExperiment.kt`, `MainActivity.kt`):**
  - Added touch-transparent `FramingOverlayView` aligned to
    `PreviewGeometry.Frame` with **Off**, **Rule of thirds**, and **Thirds +
    lyrics safe area** modes persisted in Settings (**Framing grid**).
  - Exposed normalized block peak and 1-second clip state from
    `MicrophoneStream.meterReading()` and rendered a compact live `MIC` bar on
    the preview while microphone streaming is active.
- **Verification:**
  - `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` passed: **52 / 52**
    JVM unit tests across 12 suites (including new `WhiteBalanceTest` and
    expanded `ExposureTest` shutter-detent checks), 0 lint errors, and built
    `apps/android/app/build/outputs/apk/debug/app-debug.apk`.

## 2026-11-30 — Phase A: Wi-Fi glitch recovery (`CSKF` v1) and 30 fps bitrate control

Status: implemented, host-tested across Android, Windows receiver, and macOS
protocol probe, and staged for Windows receiver. Physical phone-to-OBS Wi-Fi
packet-drop recovery timing and encoder bitrate comparisons remain open.

- **Android (`KeyframeFeedbackProtocol.kt`, `BitratePreset.kt`, `RtpH264Sender.kt`,
  `CameraToEncoderExperiment.kt`, `MainActivity.kt`):**
  - Added 24-byte `CSKF` v1 parser and 250 ms `KeyframeRequestLimiter`.
  - Added a daemon feedback reader on `RtpH264Sender`'s existing `DatagramSocket`
    validating peer endpoint and SSRC, triggering `MediaCodec` sync frames
    (`PARAMETER_KEY_REQUEST_SYNC_FRAME`) on the camera handler, and reporting
    `keyframeRequestsReceived` / `keyframeRequestsApplied` in transport diagnostics.
  - Kept 30 fps as the production target and added a persisted Settings
    **Video bitrate** selector (`Auto`, `4`, `6`, `8`, `12`, `16` Mbps), locked
    while streaming and passed through to live lens handoffs.
  - Added `KEY_PRIORITY = 0` and API 29+ `KEY_MAX_B_FRAMES = 0` encoder hints
    with automatic fallback retry if `MediaCodec.configure()` rejects them.
- **Windows Receiver (`KeyframeFeedback.cs`, `WirelessSlot.cs`, `Program.cs`,
  `ReceiverSelfTest.cs`):**
  - Emits rate-limited (250 ms) `CSKF` v1 requests back to the active RTP sender
    on sequence gaps, out-of-order discontinuity, incomplete/stale AUs, clearing
    on IDR completion and resetting on stream/slot changes; logs `kf-req=...`.
- **macOS Receiver (`wireless-video.hpp`, `wireless-video.cpp`, `macos-camera.cpp`,
  `wireless-video-test.cpp`):**
  - Emits rate-limited (250 ms) `CSKF` v1 requests on RTP loss or VideoToolbox
    decode resets (`reason=2`), cleared on IDR recovery; logs `kf-req=...`.
- **Verification:**
  - Android: `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` passed
    (48/48 unit tests across 11 suites including `KeyframeFeedbackProtocolTest`
    and `BitratePresetTest`; `lintDebug` passed with 0 errors; built
    `apps/android/app/build/outputs/apk/debug/app-debug.apk`).
  - Windows Receiver: `dotnet build` (0 warnings, 0 errors) and
    `dotnet run --project tools\windows-rtp-receiver --no-build -- --self-test`
    passed all 8 self-test suites including `CSKF` gap/cooldown/IDR-clear checks;
    staged to `plugins/obs-camsure/data/receiver/` via `package-receiver.ps1`.
  - macOS Protocol Probe: `camsure-mac-wireless` CTest passed 1/1 on Windows
    MSVC (`CAMSURE_MAC_PROTOCOL_TEST_ONLY=ON`). Intel macOS `.plugin` build and
    live OBS run remain open on the Mac host.

## 2026-11-30 — Intel macOS Wi-Fi video

Status: implementation prepared and portable protocol probe passed on Windows
with MSVC. The Intel Ventura build, OBS load, and real-phone acceptance are open.

- Added the macOS OBS source, Bonjour discovery and existing wireless slot
  lease exchanges, bounded H.264 reassembly, and VideoToolbox decoding.
- Verified lease claim, busy, renewal, video feedback, release, expiry and
  peer/SSRC filtering. The probe also checked exact PTS, clock and sequence
  wrap, FU-A, STAP-A, stale fragments and recovery after loss or malformed RTP.
- The separate Windows receiver self-test timed out in USB broadcast discovery
  on this host. The macOS build uses a separate target and the Windows receiver
  source was left untouched by this slice.
- The [Mac build guide](../plugins/obs-camsure/macos/README.md) covers locally
  building against Intel OBS without paid Apple credentials. Next evidence is
  ten-minute recordings at 720p/30 and 1080p/30 and Wi-Fi recovery on the
  Ventura Mac.
- Added a workflow for an Intel Ventura plugin ZIP on
  `codex/macos-wifi-build`. [GitHub Actions run 46317692062](https://github.com/dayveeee07/camsure/actions/runs/46317692062)
  stopped before runner startup because the repository owner's account was
  locked over a billing issue. macOS compilation and the ZIP are still open.

## 2026-11-30 — CamSure controls in the OBS Docks menu

The Windows plugin registers **Docks > CamSure**. The dock lists each CamSure
source in the current scene collection with its connection status, microphone
status, and zoom slider. A slider follows the phone's reported range and
addresses the source UUID and current zoom session. Setup remains in source
properties. The dock stops polling when hidden.

Portable OBS 32.2.2 confirmed registration. A Qt widget probe with libobs
fixture sources passed empty, two-source, rename, removal, separate status and
zoom, disconnect, hide/show, and teardown checks. Standalone libobs and local
IPC/TCP tests also passed four-source lifecycle and two-source zoom isolation.
The updated Windows installer built and all eight packaged receiver self-tests
passed. Interactive OBS inspection and physical phone zoom remain open. Identify
is a follow-up dock feature.

## 2026-11-29 — Android preview framing and camera gestures

Status: implemented and packaged. The camera screen saves a choice between
**Fit to stream** and the default **Full screen**. The toggle adjusts the local
preview without reopening the camera or encoder. Pinch uses the normal zoom
range and ruler. Tapping the preview temporarily requests autofocus at that
point on supported lenses in automatic focus mode. Manual focus and focus lock
take precedence.

The Android debug APK built, all 42 unit tests passed, and lint reported zero
errors and 41 warnings. An API 36 emulator with a virtual camera showed the
expected full-screen crop and fitted viewport in portrait. It retained Fit after
relaunch and switched back to Full screen. Physical gesture behavior and a
framing comparison with live OBS video remain open.

## 2026-11-29 — Setup and microphone UI cleanup

Status: implemented, host-verified, and packaged. Android Settings now uses the
same active-stream check as the camera screen. Connection type, slot, lens,
resolution, and capture options stay locked between retry attempts. The **Stop
reconnecting** action cancels recovery from Settings. Android microphone copy
shows permission, mute, readiness, or the actual input of recently sent audio.
Capture counters and clock details remain in Diagnostics. OBS labels reception
off, waiting for video, waiting for the phone microphone, and receiving audio.
README-SETUP.md and the quickstart now lead with the same automatic wireless setup.

Validation passed Android debug assembly, 39 unit tests, and lint with zero
errors and 41 warnings. The Windows installer built and its packaged receiver
self-tests passed. The managed OBS probe verified waiting/off status and the
wireless hot-audio probe verified receiving/off status, monotonic video, and audio
pause/resume. The latter observed 177 video frames, 344 audio blocks, and zero
audio blocks on the isolated source. No host regressions observed. Physical
phone UI and listening remain open. The next UI pass can address camera control
labels and OBS Advanced grouping. Builds were produced in the workspace.

## 2026-11-29 — Automatic wireless reconnect on Android and OBS

Status: implemented, host-verified, and packaged. Android shows Sending,
Live in OBS, and Reconnecting for managed wireless slots. After a link failure,
it retries the same PC/source slot for up to 20 seconds while foregrounded.
Stop, backgrounding, and surface loss cancel that intent. Each new attempt uses
a fresh camera/encoder run and SSRC. OBS confirms only recent video submitted
for the active receiver epoch and reserved SSRC. It restarts an unexpectedly
exited automatic receiver up to three times and honors explicit Stop. Legacy
wireless renewal, manually configured sources, and USB retain compatibility.

Validation passed Android debug APK assembly, 39 unit tests, and lint with zero
errors and 44 warnings. The native build and self-contained receiver self-tests
passed. A real libobs/D3D11 probe confirmed Sending then Live for two stream
epochs, interrupted its own helper, confirmed the same slot through two more
epochs with the replacement helper, and verified explicit Stop. This final run
followed correction of the feedback mapping handle's lifetime. Automatic and
manual managed source lifecycle regressions passed. The wireless A/V replay
observed 110 distinct video frames and 592 audio blocks, with zero audio on the
unrelated source. Host logs are under `plugins/obs-camsure/build_vs2026`.

The matching debug APK and `CamSure-Setup-0.1.0-x64.exe` are built in the workspace.
The Windows package includes the earlier PCM reorder fix. Installer SHA256 is
`940D7C08529C5352C91F052E190F768D51B60B29BA46F5CA60054F50B7CFBEBB`.
The artifacts were not deployed. Physical phone rediscovery and recovery across
a real Wi-Fi or OBS interruption remain open under WIRELESS_CONNECTION_TESTING.md.

## 2026-11-29 — Windows microphone reorder deadline

Status: implemented and host-verified. The existing PCM receiver releases
timestamp predecessors when a queued block reaches the 30 ms reorder deadline.
This removes the extra hold a newly arrived predecessor could impose on already
buffered audio. The worker sleeps when the queue is empty. The 10-block capacity,
100 ms freshness guard, packet and pipe formats, and native A/V clock are retained.
Receiver reports now distinguish late, duplicate, overflow, expired, queue-cleared,
and failed-write blocks. Skipped source sequence numbers measure missing blocks
at release and can include both sender and receiver drops.

Validation passed the receiver build and self-tests, including real pipe order,
sequence wrap/gaps, and epoch reset. A same-host comparison of 24 synthetic pairs
per build reduced the median additional wait for an already 25 ms-old block
behind a late predecessor from 31.5 ms to 15.6 ms. The single-block comparison
measured 15.5 ms before and 15.6 ms after. Synthetic wireless A/V through libobs
passed with 159 video frames and 591 audio blocks, and the hot-toggle probe passed
with 175 video frames and 329 audio blocks. Both saw zero audio on the unrelated
source. No host regressions observed. The affected second-PC symptom remains
unconfirmed. The next audio slice can use the drop counters to distinguish
transport gaps from receiver or pipe drops.

## 2026-10-25 — Double-click Windows OBS plugin installer

Status: IMPLEMENTED, production EXE built; isolated installation/update/uninstall
and packaged libobs/receiver host tests PASS. Interactive elevation/Apps registration
and clean destination-PC real-camera acceptance NOT RUN. User authorized replacing
manual copying with easy setup; D-034 changes packaging only.

Added plugins/obs-camsure/build-installer.ps1 and installer/camsure.iss. The script
builds the existing native target, stages a fresh private complete payload, publishes
the receiver self-contained for win-x64, bundles exact .NET 10.0.5 license/notices,
checks required DLL/data/runtime files and records 210 payload SHA256 hashes.
Manual data/receiver and stage remain framework-dependent. No runtime pipeline,
Android, transport, audio or camera behavior changed. Production setup installs
to the fixed ProgramData plugin root, provides a stable Windows Apps uninstall
identity, and blocks install/update/uninstall while OBS or receiver is running.
It does not kill processes, write OBS core DLLs/scenes/profiles or change firewall
rules. Updated simple README/setup and developer instructions; preserved prior
dirty changes. No commit/push or installation over the existing plugin.

Artifact: plugins/obs-camsure/dist/CamSure-Setup-0.1.0-x64.exe, 38,442,234 bytes
(36.7 MiB), SHA256 D72646C3490EE83DA4A33D4F232A0C156326508586AC992D3305AD672DDB67E0.
Compiled using the officially signed Pyrsys B.V. Inno Setup 6.7.3 compiler,
downloaded to the ignored build folder in portable mode. CamSure EXE is unsigned.

Validation PASS: native rebuild; private packaged receiver full host self-tests;
separate test installer (fixed workspace destination, no elevation/Apps registry)
rejects running OBS and redirected install path with exit 7 before payload writes;
fresh install and update both match all 210 payload hashes; update restores a
changed packaged file and preserves an unrelated sentinel; installed receiver
self-tests pass with global .NET discovery disabled; uninstall blocks while OBS
runs, then removes all package files and preserves sentinel. Packaged native
DLL/data/private receiver pass real libobs/D3D11 four-source diagnostic lifecycle,
automatic wireless and managed Start/Stop/save-load/cleanup probes. PowerShell
parser and scoped whitespace checks pass. Initial receiver UDP readiness test
failed inside restricted sandbox; full tests pass outside sandbox without source
changes. Evidence: evidence/2026-10-25-installer-{build,acceptance,native-diagnostic,
native-wireless-auto,native-managed}.log, installer-manifest.json and installer-sha256.txt.

Next: run production setup on a destination PC with OBS x64 installed; verify
administrator prompt, Apps registration/update/uninstall and matching-APK named-slot
discovery, real image, optional audio and recovery. Firewall prompt/managed network
policy remain environment-specific. Signing and exact corresponding-source public
release compliance remain open; no public release or new physical qualification claimed.

## 2026-10-24 — Live OBS microphone reception toggle installed

Status: IMPLEMENTED, host-tested, staged and installed; physical listening/video
cadence acceptance OPEN. User authorized changing microphone reception during
streaming. D-033 supersedes the old pre-Start audio setting restriction only.

The OBS microphone checkbox remains editable while reception runs. An audio-only
update preserves the video session, receiver, zoom, pipe identity and shared
clock. Video-only startup now anchors that clock from the start, allowing audio
to join later without rebasing timestamps. Audio allocates lazily on first enable;
disable pauses/cancels/disconnects only its pipe worker and sleeps on a condition
variable without a video-thread join. Re-enable gets fresh local audio/converter
state against the continuing video clock. Full teardown still joins normally.
Phone capture/permissions/input selection, PCM framing, conversion algorithm,
receiver media queues and OBS mixer gain/mute/monitoring are unchanged. A short
in-flight/OBS-buffered tail may finish after disable; mixer mute remains separate.
No new APK is required. Receiver edits are host replay-test dispatch only.

Validation PASS: native build; live managed checkbox/toggle/receiver preservation;
automatic wireless lifecycle; shared-clock and converter clean-tone/jitter/drift
tests. Real libobs/D3D11 reserved-wireless hot-toggle probe: disabled startup,
late enable, two pause/resume cycles, silent off intervals with advancing video,
monotonic video timestamps, resumed/shared-timeline audio, twenty rapid toggles,
isolated-source silence and paused/partial-reader teardown. Observed 154 distinct
video frames and 315 audio blocks (255 tone/60 silence), 88 shared-timeline samples.
Separate unchanged induced-loss/SSRC-restart A/V regression passes: 128 distinct
video frames, 591 audio blocks, three drift-adjusted blocks, 127 shared-timeline
samples and zero isolated-source audio blocks. These are host results, not proof
of audible transitions or phone performance. Initial test assertions combined
intentional packet-loss recovery with the toggle window and required a settled
slow drift estimator across short audio segments; separated the two tests so
both behaviors retain their independent acceptance checks. Initial video/error
logs are preserved. No production video/queue/resampling workaround was added.

User closed OBS normally for installation. Backed up the installed package under
plugins/obs-camsure/build_vs2026/install-backups/20261024-045858-before-live-microphone.
All twenty installed package files match stage; actual installed libobs managed
test passes editable microphone and receiver-preserving on/off. Evidence:
evidence/2026-10-24-live-microphone-{native-build,hot-av,hot-obs,av-regression,
installed-obs}.log and installed-hashes.json. OBS left closed, scenes/profiles
untouched, prior dirty work/raw evidence preserved; no commit/push.

Next: reopen OBS, leave phone microphone enabled, toggle Receive this camera's
microphone during actual streaming and follow AUDIO_TESTING.md. Physical sound,
clicks/tail duration, video continuity, USB/LAN and long-run A/V remain OPEN.

## 2026-10-24 — Wireless discovery installation mismatch corrected

User reports phone detects nothing and confirms the new APK is installed.
Live PC checks found OBS running the older installed plugin/receiver: installed
native SHA256 B2E3F50B4CEAD762691863729D0167FD0B01628B6677BDCEFB2DE3FCF1225FAE
and receiver 05F8E766E20864BFB2662091BCC9AD729C5533EBCB6B99DB46031B3BF891C4CE
did not match the staged wireless pair. No receiver process was running. The
current OBS log showed old source startup and zero input video; no phone was
attached over ADB. This establishes a deployment mismatch, not a firewall fault.

User closed OBS normally. Rechecked processes, backed up the old bin/data under
plugins/obs-camsure/build_vs2026/install-backups/20261024-044525-before-automatic-wireless,
then copied the complete staged package to ProgramData/obs-studio/plugins/obs-camsure.
All twenty installed files match stage; evidence/2026-10-24-wireless-installed-hashes.json.
The actual installed DLL/data/receiver passes isolated libobs --wireless-auto:
independent automatic named sources, hidden adapter/port setup, legacy preservation,
duplicate/Stop/rename/save-load/cleanup. Evidence: 2026-10-24-wireless-installed-obs-tests.log.
No OBS scene/profile files were edited and OBS was left closed.

Read-only scene inspection found the saved DAVE collection's CamSure Camera has
live_video=true but no managed_receiver/wireless_auto settings. Compatibility
therefore retains its legacy external mode. One-time activation: reopen OBS,
rename the desired source Cam A if wanted, enable Manage receiver in OBS, retain
Automatic wireless; the receiver should start automatically without adapter/port
selection. Alternatively create a fresh CamSure source. User-confirmed actual
phone discovery/image after this activation remains OPEN. No code change,
firewall modification, phone install, commit or push in this correction.

## 2026-10-23 — Automatic wireless camera slots

Status: IMPLEMENTED, host-tested and staged; physical phone/frontend acceptance
OPEN. User authorized proceeding after agreeing that wireless operation should
require no adapter, address or port entry. D-032 records the bounded change.

New pristine CamSure sources explicitly become managed automatic LAN sources;
existing configured external/diagnostic sources, including implicit external
settings, retain their behavior. New/saved automatic sources start independent
receivers with UUID pipes and OS-assigned UDP ports. Named DNS-SD advertisements
span eligible Ethernet/Wi-Fi interfaces and refresh links, including initially
absent links. Source UUID and PC name identify the role across address/label
changes; source rename updates its advertisement on next receiver Start/load.
Source Stop stays stopped until Start or another source/OBS load. No scene edits.

Android starts foreground discovery automatically, displays PC/camera names and
availability, probes eligible local routes, deduplicates slots, remembers the role,
and keeps manual address/port under Advanced. A missing remembered slot is never
silently replaced. Normal Start requires an available choice; capture-only timed
Diagnostics remains possible. CSWS v1 query/claim/renew/release reserves exact
installation/token/peer/SSRC before media starts. Heartbeats run separately from
media/Camera2; five-second expiry and three failed-renewal termination prevent
stale ownership. Endpoint-bound Android sockets keep optional microphone and zoom
on the selected wireless network. Existing RTP/PCM, queues, AU/decoder/timing and
image/audio conversion are unchanged. USB retains explicit setup and binding.

Validation PASS: Android assembleDebug/testDebugUnitTest/lintDebug, 38 tests with
zero failures/errors; lint 0 errors/43 warnings. Native build; receiver self-tests
including real automatic port/status/claim/busy/renew/release; staged real process
readiness/collision/Stop/restart/automatic two-owner tests; staged libobs automatic
Cam A/B startup without adapter/port, legacy external preservation, hidden Advanced
fields, duplicate identity, Stop isolation, rename/restart, saved identity/autostart
and teardown. Existing manual/managed-pair/diagnostic lifecycle regressions pass.
Synthetic reserved wireless RTP + optional PCM -> AU -> decoder -> real libobs/
D3D11 passes with 159 distinct observed frames, induced loss, SSRC restart,
stop-cleared output, audio tone/mute/drift/isolation and ten idle/partial removals.
These are host measurements, not phone cadence/latency or multicast delivery proof.

Evidence: `evidence/2026-10-23-wireless-*.log` and artifact hashes. Initial checks
exposed compile/API26 issues, sandbox compiler/socket restrictions and external
test fixtures inheriting new defaults; corrected before final passing checks.
No known host regressions remain. Real phone discovery, AP/firewall/OEM behavior,
dual-adapter routing, older-API NSD, ten-minute actual video/audio and sustained
multicamera performance remain unqualified. Reservation does not assert decoded
OBS output; phone streaming still says check OBS. Sustained link/receiver loss
or backgrounding requires fresh Start; automatic capture restart is not added.

Matching APK: apps/android/app/build/outputs/apk/debug/app-debug.apk. Complete
plugin package: plugins/obs-camsure/stage/obs-camsure. Not installed or committed/
pushed. Pre-existing dirty files and raw evidence preserved. Next: install the
matched pair with OBS closed and follow WIRELESS_CONNECTION_TESTING.md on the
actual phone/PC setup; no additional feature slice started.

## 2026-10-18 — Phone and second-laptop setup guide

Documentation complete: added root README-SETUP.md covering the existing debug
APK, direct phone installation, Windows plugin folder layout, runtime requirements,
LAN setup, optional USB tethering, troubleshooting and new-laptop acceptance checks.
Extended existing README.txt with APK instructions and a pointer to the full guide.
Verified APK/output metadata and staged native dependency filenames exist; checked
steps against Android/plugin READMEs and OBS connection instructions. No rebuild,
installation or physical new-laptop test performed. Existing dirty changes retained.
Next: transfer the prepared APK/plugin and run the ten-minute/recovery check on the
target phone/laptop; package compatibility and runtime operation remain unverified there.

## 2026-10-08 — Camera-screen manual Dim shortcut

Added compact transparent Dim beside top-right Settings/dots. It activates Dim
immediately during streaming without changing saved mode or idle delay. Double-tap
and Back restore the existing saver. Utilities hide during manual editing;
portrait Start/Stop and landscape selector reservations account for the new button.
Camera surface/session, stream quality, transport and audio remain unchanged.
Physical layout/touch/OBS continuity acceptance OPEN; no install or commit/push.
assembleDebug/lintDebug PASS (1m7s); scoped diff check PASS. Updated debug APK
available under apps/android/app/build/outputs/apk/debug/app-debug.apk.
Next: manual Dim matrix in TESTING.md.


## 2026-10-07 — Foreground Dim / Black screen saving

Implementation present; physical acceptance and measured savings OPEN.
Added Settings > Screen saving: Normal/Dim/Black, idle Off/30s/1m/2m and
Activate now. Defaults preserve normal display. Choices persist; active saving
does not. Dedicated ScreenSaver overlays the attached preview, consumes touches,
lowers only app-window brightness and hides system bars. Double-tap/Back restores;
Settings, background, stop/failure cancel timing and restore previous brightness.
Accessibility click restores with touch exploration. Streaming ownership, preview
target, resolution/FPS/bitrate, transport and audio are unchanged.
No physical OBS/phone test or battery/thermal measurement performed. Actual
screen-off streaming and preview suppression remain separate future work.
Final assembleDebug and lintDebug PASS (50s); lint reports 0 errors/42 existing
warnings, with none in ScreenSaver. Scoped git diff --check PASS. APK rebuilt at
apps/android/app/build/outputs/apk/debug/app-debug.apk. Not installed; no commit/push.
Unrelated untracked evidence is preserved. Next: TESTING.md screen-saving physical
matrix and matched battery runs.


## 2026-10-07 — Top-right utilities hidden during manual editing

User approved returning Settings/dots to top-right and hiding them while any
control editor is open. Implemented in both orientations using existing activeTool
state; repeat selection or Back clears the editor and restores utilities. Invisible
views retain placement but have no interactive target. Manual readouts stay available
for switching controls. Landscape reserves the right editor or utility width as
appropriate and removes bottom-left button space. Slider/control/backend unchanged.
Files: MainActivity.kt, ARCHITECTURE.md, TESTING.md, PROGRESS.md and
 evidence/2026-10-07-contextual-top-right-utilities-build.log.
assembleDebug and lintDebug PASS (1m7s), recorded in evidence log; physical hide/restore/touch/rotation and actual
streaming acceptance OPEN. No new tests, commit/push/install. Next: device UI retest.

## 2026-10-07 — Match Zoom ruler style and use vertical range space

Removed the Zoom-only absolute track and reused the common moving-ruler style.
Vertical ruler origin now shifts near min/max so EV near a limit does not leave
half the track blank; tick spacing can expand to fill taller viewports and drawing
covers the whole height. Removed center-bottom status reservation from right-side
editor height, keeping safe bars, measured headings/actions and short-window
scrolling. Lens stays separate in manual controls/right editor. No backend change.
Files: CameraRulerSlider.kt, MainActivity.kt, ARCHITECTURE.md, TESTING.md,
PROGRESS.md and evidence/2026-10-07-unified-full-height-rulers-build.log.
assembleDebug and lintDebug PASS; final verification of tick coverage recorded in evidence log (1m). Physical EV/Zoom endpoint/touch/layout and
streaming retest OPEN. No new tests, commit/push/install. Next: device ruler retest.

## 2026-10-07 — Lens manual selector and right-side choices

User clarified Lens selection belongs with manual controls, with lens choices on
the right where sliders appear. Restored Lens to the manual readout strip in both
orientations; removed bottom-left utility placement. Landscape Lens opens a
vertical scrollable route list in the safe right rail. Zoom stays independent and
full-height; selecting either replaces the visible editor, not the other control's
state. Portrait retains horizontal bottom lens choices. Existing backend and
handoff behavior unchanged. Files: MainActivity.kt, ARCHITECTURE.md, TESTING.md,
PROGRESS.md and evidence/2026-10-07-lens-selector-right-editor-build.log.
assembleDebug and lintDebug PASS (1m7s), recorded in evidence log; physical right-list/rotation/lens/stream checks
OPEN. No new tests, commit/push/install. Next: device manual-selector retest.

## 2026-10-07 — Correct unintended Lens/Zoom merge

User clarified the request was to relocate Lens independently and maximize Zoom
height. Restored separate Lens button/editor: landscape bottom-left beside the
utility buttons, portrait top strip. Removed lens choices from Zoom, which retains
full safe height and fixed bottom-min/top-max track. The prior shared-editor change
is SUPERSEDED and was based on an incorrect interpretation, not requested behavior.
No camera/zoom/lens backend change. Files: MainActivity.kt, ARCHITECTURE.md,
TESTING.md, PROGRESS.md and evidence/2026-10-07-restore-separate-lens-build.log.
assembleDebug and lintDebug PASS (1m15s), recorded in evidence log; physical visual/touch/stream acceptance OPEN.
No new tests, commit/push/install. Next: separate Lens/Zoom device retest.

## 2026-10-07 — Lens selection integrated into Zoom editor

User clarified Lens should share the slider area, not utility-button space.
Moved the existing scrollable lens-choice row beneath the Zoom slider, in the
landscape right rail and portrait bottom editor. Removed separate Lens button;
Settings/dots remain bottom-left in landscape. Zoom editor remains available for
lens selection on routes without adjustable zoom, hiding the unsupported slider.
Reuses chooseLens and existing route validation/handoff; no combined automatic
lens/zoom switching or backend change. Live lens switches still briefly interrupt
video/audio; zoom adjustments remain repeating-request updates.
Files: MainActivity.kt, ARCHITECTURE.md, TESTING.md, PROGRESS.md and
 evidence/2026-10-07-lens-in-zoom-editor-build.log.
assembleDebug and lintDebug PASS (1m8s), recorded in evidence log; physical layout/lens/gesture/stream checks OPEN.
No new tests, commit/push/install. Next: shared editor device retest per TESTING.md.

## 2026-10-07 — Full-range landscape Zoom and Lens relocation

Implemented; physical gesture/layout/stream acceptance OPEN. Landscape Zoom uses
full safe ruler height with minimum at bottom, maximum at top and requested-value
marker, rather than fixed center-pointer behavior. Touch selects the absolute
vertical position; endpoint/quarter labels show the route-derived range. Other
rulers and portrait keep prior behavior. Landscape Lens moves to bottom-left
beside Settings/dots; portrait restores it first in the top strip. Same camera
control/routing views and callbacks, no zoom backend or remote protocol change.
Files: CameraRulerSlider.kt, MainActivity.kt, ARCHITECTURE.md, TESTING.md,
PROGRESS.md and evidence/2026-10-07-full-range-zoom-lens-build.log.
assembleDebug and lintDebug PASS (1m18s), recorded in evidence log; device minimum placement, touch/rotation,
Lens menu, safe-inset and actual preview/OBS checks remain OPEN. No new tests or
physical measurements; no commit/push/install. Next: physical UI/control retest.

## 2026-10-07 — Use full landscape ruler height

User screenshot confirms unused lower space under the landscape EV editor. Removed
only the 240dp rail-height cap; the narrow 132dp rail now takes full safe available
height, subtracting fixed value/actions/errors before allocating ruler height.
Safe bars/cutouts and status clearance remain. Portrait and all control/backend
behavior are unchanged. Files: MainActivity.kt, ARCHITECTURE.md, TESTING.md,
PROGRESS.md and evidence/2026-10-07-full-height-ruler-build.log.
assembleDebug and lintDebug PASS (1m24s), recorded in the evidence log; physical replacement visual/touch
acceptance OPEN. No new tests for this layout constant removal, no commit/push/install.
Next: retest both landscapes, portrait, short windows and lock/button reachability.

## 2026-10-06 — Landscape utility relocation

Implemented; physical layout/touch/streaming acceptance OPEN. Settings and tools
menu move to bottom-left in landscape, above status with safe margins. Start/Stop
stays top-left; the top selector reserves right rail width. The compact vertical
slider starts at safe top+8dp rather than 80dp. Non-ruler bottom editors reserve
utility-button space; portrait keeps its original top-right utilities. Reuses the
same views/actions without camera, exposure, encoder, audio or transport changes.
Files: MainActivity.kt, ARCHITECTURE.md, TESTING.md, PROGRESS.md and
 evidence/2026-10-06-landscape-utility-placement-build.log.
assembleDebug and lintDebug PASS (1m52s), recorded in that log; no new unit tests for layout-only changes.
No regressions found in source checks. Device safe-inset/large-font/rotation,
Settings/menu touch and preview/OBS continuity checks remain OPEN per TESTING.md.
No commit/push/device install. Next: physical landscape/portrait layout review.

## 2026-10-06 — Compact camera controls

Implementation present; physical screenshot/touch acceptance OPEN.
Reduced the landscape rail from 168 to 132 dp wide and capped it at 240 dp tall,
within existing safe bounds. Top readout values are 12sp with 48dp minimum-width
and 48dp-height hit targets; scroll overflow remains. Editor headings use compact
single values, removing visible ISO/shutter range summaries. Ranges remain in
accessibility descriptions and diagnostics. Routine sensor-result status is hidden;
errors and lens guidance remain. Exposure values, ranges, transitions and all
camera/encoder/audio/transport/OBS backends are unchanged.
Files: MainActivity.kt, ARCHITECTURE.md, TESTING.md, PROGRESS.md and
 evidence/2026-10-06-compact-camera-controls-build.log.
assembleDebug and lintDebug PASS (4m13s), recorded in that log; no new unit tests for this layout/copy
change. Existing previous 34-test result is not a new physical/visual pass.
Regressions: none found in source checks; physical readability, cutouts, large
fonts, scrolling and touch behavior remain unverified. Next: device visual review
and preview/OBS continuity checklist; no commit/push/device install.

## 2026-10-06 — Right-side vertical landscape rulers

Status: implemented; physical layout/touch/streaming acceptance OPEN.
Landscape Zoom/Focus/EV/ISO/Shutter editors move to a safe right rail beneath the
top toolbar. CameraRulerSlider now draws upright labels/ticks vertically and maps
upward drag/tap/DPAD to increased values. Portrait keeps horizontal bottom rulers;
Lens/WB/torch remain bottom editors. Reparenting retains the same views, values and
control callbacks without camera/session/encoder/transport changes. Layout
accounts for system bars/cutouts, toolbar/status and short-window scrolling.
Files: MainActivity.kt, ui/CameraRulerSlider.kt, ARCHITECTURE.md, TESTING.md,
PROGRESS.md and evidence/2026-10-06-landscape-vertical-rulers-build.log.
Verification: assembleDebug, lintDebug and all34 existing unit tests PASS, zero
failures/errors. Offline build1m19s; existing deprecation warnings remain. No
new device/touch evidence or timing measurements; no host regressions found.
Next: both-landscape/portrait rotation, safe-inset/large-font/scrolling/accessibility
checks and preview/OBS LAN/USB audio/video continuity per TESTING.md.
No commit/push/device install. Existing camera-control/backend acceptance remains open.

## 2026-10-06 — Independent ISO and Shutter selection

Status: COMPLETE WITH LIMITATIONS; physical UI/media acceptance NOT RUN / OPEN.
Split the existing camera readout selector into EV, ISO and Shutter, each with one
bottom editor. EV requests AUTO through the existing CameraControls.mode;
ISO/Shutter request MANUAL only when mode differs. Switching ISO ↔ Shutter does
not submit a mode command or reset either value. Removed the nested AUTO/MANUAL
buttons from the former combined Exposure editor. Existing capability gating,
ranges, route/lens reset, EV/AE lock, Camera2 application and diagnostics are reused.
No backend, encoder, audio, transport, OBS or remote-control changes.

Files: MainActivity.kt (tabs/editors), ui/ExposureToolSelection.kt (UI dispatch),
ui/ExposureToolSelectionTest.kt (four selection/transition/unsupported-owner cases),
ARCHITECTURE.md / TESTING.md / MANUAL_EXPOSURE_REPORT.md (current UI/checklist),
PROGRESS.md and evidence/2026-10-06-independent-exposure-build-tests.log.
Host/unit: 34 tests PASS, zero failures/errors; including all 12 existing exposure
cases and four new UI-selection cases. assembleDebug / lintDebug PASS; final
offline Gradle run 1m50s, evidence log linked above. Existing deprecation warnings
remain; no lint errors.
No host regressions found. Physical readability, route-refresh behavior and actual
preview/LAN/USB/audio continuity remain unverified; follow TESTING.md. A missing UI
helper import was corrected during verification. No commit/push/device install.
Next: physical control-selection/exposure acceptance, then the previously proposed
Correlated Telemetry + Two-Camera Reliability Qualification; no new slice started.

## 2026-10-06 — Manual Exposure Foundation

Status: COMPLETE WITH LIMITATIONS; physical acceptance NOT RUN / OPEN.
Extended the existing CameraControls and 50 ms coalesced Camera2 request path with
AUTO/MANUAL, capability-driven ISO/shutter, sensor-result starting values, exact
nanoseconds, frame-period-safe shutter limits and mode-specific phone UI. AUTO
restores EV/AE lock and clears sensor overrides; route changes reset AUTO and new
owners validate before submission. Physical-output gating and existing lens
handoff policy remain. Added correlated request/result exposure telemetry and
control-input/submission/failure/max-duration counters to the existing JSON path.
No encoder/transport/receiver/OBS rebuild for ordinary adjustments. No remote
exposure commands or protocol change. See MANUAL_EXPOSURE_REPORT.md for audit,
files, keys, fallback and limitations; TESTING.md contains the physical checklist.

Source/build: assembleDebug and lintDebug PASS. Host/unit: 30 tests PASS, including
12 ExposureTest cases, zero failures/errors. Final offline Gradle run completed in
1m14s; evidence/2026-10-06-manual-exposure-build-tests.log. Existing deprecation
warnings remain. A development compile failure in the counter export was fixed
by carrying counters through ExperimentSnapshot before the successful final run.
Physical: NOT RUN on Samsung SM-X115 / Xiaomi 2406APNFAG; no sensor application,
brightness response, uninterrupted OBS audio/video, cadence or thermal proof.
Measured results are host verification only; control submission timing is now
observable but no physical timing measurements were collected. Regressions: none
found by host checks; physical control/transport regressions remain untested.
Existing unrelated dirty files preserved; no commit/push/device install.
Next: physical exposure checklist, then Correlated Telemetry + Two-Camera
Reliability Qualification before remote exposure expansion; not implemented here.

## 2026-10-05 — Shorter settings copy

Shortened connection instructions, microphone/permission notices, resolution
hints, receiver placeholders and diagnostic trial labels. Retained setup steps,
external-mic routing caution, trial limitations and stopped-stream requirement.
Copy-only change; build evidence `evidence/2026-10-05-settings-copy-build.log`.
Physical readability acceptance OPEN.


## 2026-10-05 — Remove residual dropdown visuals

Screenshot exposed native dropdown arrows beside drill-down chevrons. Hidden
selection owners now use explicit INVISIBLE state, no background, and no click or
long-click target; only the public row opens the selection page. Kept their small
attached layout and existing programmatic selection handlers. Device visual retest
OPEN; build/lint evidence `evidence/2026-10-05-settings-chevron-fix-build.log`.


## 2026-10-05 — Grouped settings rows and selection pages

Implemented; device UI acceptance OPEN. Removed Settings/Done text. Section titles
now sit above always-open charcoal cards. Selection rows show a label, current
value and chevron; connection type, lens, resolution, receivers, tethering address
and microphone input open an in-activity selection page with a selected checkmark.
Back returns to the retained settings list; selecting uses existing handlers and
autosave. Native switches replace visible on/off checkboxes. Diagnostics has a
separate page. No new Activity/camera owner or transport policy is introduced.
Current choices and stream locks are revalidated before accepting a selection.
Theme changes repaint both pages; navigation preserves existing camera ownership.
Validation: build/lint evidence `evidence/2026-10-05-settings-drilldown-build.log`.
Next: physical touch/TalkBack, large text/landscape, inventory changes, persistence,
permission responses, theme switching and Settings/OBS streaming continuity.


## 2026-10-05 — Independent settings cards

Removed the shared settings panel surface/padding. Connection, Camera & video,
Microphone and Diagnostics each own a rounded card with independent expansion
and page spacing. Two-column fields and charcoal/system appearance are retained;
card colors update in place on theme changes. APK/lint evidence:
`evidence/2026-10-05-settings-cards-build.log`. Physical visual acceptance OPEN:
check card separation, expansion, dropdown widths, dark/light and Diagnostics.


## 2026-10-05 — Independent manual control cards

Each manual readout, including LENS, now has its own transparent rounded outline
and 6 dp separation rather than an undifferentiated strip. Selected/pressed cards
have a brighter white outline; no shared panel fill or colored card background.
Landscape order and bottom transparent editors remain. Build/lint evidence:
`evidence/2026-10-05-independent-control-cards-build.log`. Physical visual acceptance
OPEN: spacing, selected state, horizontal overflow and portrait/landscape fit.


## 2026-10-05 — Two-column settings and charcoal dark theme

Implemented; device visual acceptance OPEN. Settings fields use 35 percent label /
65 percent control rows, including manual address. Connection uses a Wireless/USB
dropdown on the existing transport toggle; stream locks and selections are retained.
Dark colors are neutral charcoal with gray accents, removing green tint.
Validation: APK/lint evidence in `evidence/2026-10-05-settings-columns-build.log`.
Next: verify narrow screens/large fonts, dropdowns, transport switching, active-stream
lock and day/night appearance on device.


## 2026-10-05 — Settings sections and system appearance

Implemented; physical UI acceptance OPEN. Connection opens by default; Camera &
video and Microphone expand independently with accessible 56 dp section buttons.
Microphone details appear only when enabled. Existing selections, autosave,
discovery, stream locks and Diagnostics remain on their existing handlers.
Native day/night themes and resource colors follow the device. uiMode changes
refresh settings and system bars in place without recreating camera ownership.
Validation: assembleDebug and lintDebug passed; final evidence in
`evidence/2026-10-05-settings-theme-build.log`. No physical theme/OBS test yet.
Next: check dark/light switching, dropdown contrast, portrait/landscape, audio
visibility, saved values and Settings navigation while streaming.


## 2026-10-04 — Single-row landscape toolbar

Landscape top row now orders Play/Stop → manual readouts → Settings → tools dots.
Play occupies the safe left edge; the horizontal manual strip fills the space
between it and the two right-side actions. Overflow readouts remain scrollable.
Portrait keeps its existing arrangement. Bottom editors reclaim the removed second
row's height; rotation/insets update positions without restarting camera ownership.
Build/lint evidence: `evidence/2026-10-04-landscape-toolbar-build.log`.
Physical UI acceptance OPEN: rotate while previewing/streaming, verify all readouts
and actions, small-width overflow, cutouts and expanded bottom editors.


## 2026-10-04 — Red stream icon beside Settings

Moved the stream action to the top row immediately before Settings. Removed the
circle; play/stop glyphs are red with a dim disabled state and transparent hit area.
The 56 dp touch target, accessible labels, explicit start/stop behavior and bottom
editor space are retained. Build/lint evidence: `evidence/2026-10-04-red-play-build.log`.
Physical UI check OPEN: top-row alignment, safe insets, rotation and disabled state.


## 2026-10-04 — Lens picker icons

Replaced picker tick/triangle characters with a 20 dp native vector lens icon below
each mm/route label. Selected lens is bright white with bold labels; others dim.
Transparent layout, 72×64 dp touch targets and idle/live handoff are retained.
Build/lint evidence: `evidence/2026-10-04-lens-icon-build.log`. Physical visual
acceptance OPEN: check icon/label fit and selection readability on phone.


## 2026-10-04 — Stream action placement

Moved Start/Stop out of the bottom editor row to a 56 dp transparent outlined
circle at the right edge, vertically centered in the safe window. Play/stop icons
retain streaming/permission behavior, accessible labels and long-press tooltips.
Bottom rulers/lens selection are centered and no longer reserve 120 dp for the
stream button. No automatic streaming or ownership change. Build/lint evidence:
`evidence/2026-10-04-stream-button-placement-build.log`. Physical UI acceptance
OPEN; next check thumb reach, cutouts, landscape and every bottom editor.


## 2026-10-04 — Transparent lens picker

Replaced the phone lens popup with a transparent horizontal picker in the existing
bottom editor. Actual-mm labels, short route identities and a white selection mark
match the compact ruler controls without a colored panel. Scroll only browses;
explicit taps invoke existing idle/live selection, avoiding camera restarts on drag.
Native buttons retain accessible descriptions and 72×64 dp minimum hit areas.
Switching disables selection until handoff completes; live interruption feedback
is shown in the editor. Build/lint evidence:
`evidence/2026-10-04-transparent-lens-build.log`. Physical visual/touch acceptance
OPEN; next verify crowded routes, portrait/landscape and live/idle switching.


## 2026-10-04 — Idle preview lens selection

Fixed the camera-screen idle lens path to apply the selected route directly rather
than relying on the hidden Settings Spinner's layout/selection callback. The same
helper serves Settings; duplicate selection callbacks do not restart the preview
or overwrite its pending teardown continuation. Preview releases before opening
the selected lens, with no receiver/streaming requirement. Live handoff is retained.
Validation: build, existing unit tests and lint in
`evidence/2026-10-04-idle-lens-build.log`. Physical acceptance OPEN; next check idle
switching without visiting Settings, then Start on the selected lens.


## 2026-10-04 — Millimeter lens labels

IMPLEMENTED; device UI acceptance OPEN. Phone LENS readout and popup now use
Camera2's advertised focal lengths in actual millimeters, trimming trailing zeros.
Multiple advertised values display a range, not a claim of the active lens.
Popup retains route identity to distinguish duplicate focal lengths. Missing or
invalid metadata falls back to route labels; API 28 physical outputs do not borrow
the logical camera's focal length. No estimated 35mm equivalents or zoom multiplier.
Build/lint evidence: `evidence/2026-10-04-lens-mm-build.log`.
Next: verify displayed values and compact sizing on real rear/front/physical routes.


## 2026-10-04 — Live phone lens handoff

User authorized live lens switching. IMPLEMENTED; physical acceptance OPEN.
The lens popup permits continuous running streams to switch routes that advertise
the current resolution at 30 fps. Preflight rejection leaves the stream intact.
The old owner drains/releases before a single new owner starts; destination and
resolution stay selected, while SSRC/audio clock/remote zoom connections restart.
Background, explicit Stop or old-owner failure cancel the pending handoff.
New-owner failure remains visible without retry. No receiver/native changes.
Validation: Android build/unit tests/lint recorded in
`evidence/2026-10-04-live-lens-final-build.log`; physical checks NOT RUN. Next: measure
LAN/USB visible interruption and audio/remote-control recovery with two sources.


## 2026-10-04 — Camera-screen Lens selector

User authorized a lens switcher for camera UX. A compact LENS readout now opens
the discovered Camera2 logical/standalone/physical-output routes, marks current
selection and uses existing Settings spinner/persistence/release-before-open preview
flow. Labels retain actual camera/physical IDs rather than invented zoom-equivalent
lens names. Multiple routes enable selection; active streaming shows Stop streaming
to switch lenses and disables route changes. No seamless live lens-switch or
automatic stream restart is introduced. assembleDebug/lintDebug and scoped diff
check PASS; evidence: evidence/2026-10-04-lens-selector-build.log. Physical preview,
route availability/mode support, controls reset, persistence and lifecycle checks
remain OPEN. No camera/encoder/transport implementation changes; no commit/push.

## 2026-10-04 — Compact bottom ruler and Start/Stop

User requested the ruler at the bottom and consistent sizing. Active editor moves
from the top readouts to a transparent bottom row beside Start/Stop. Start/Stop is
right-aligned with a reserved 80 x 48 dp target, including when no editor is open.
Ruler maximum width decreases from 360 to 280 dp, height from 88 to 64 dp, tick text
from 14 to 12 sp, spacing from 64 to 48 dp and current value from 28 to 20 sp.
Editor actions/Start use 14 sp. Measured safe bounds reserve the top readout row
and status; constrained screens scroll the editor. Closing/hiding tools also hides
the independent bottom editor. Camera/session/control behavior is unchanged.
Final assembleDebug/lintDebug and scoped diff check PASS; evidence:
evidence/2026-10-04-bottom-ruler-final-build.log. Physical sizing, reachability, rotation and streaming remain
OPEN. No commit/push.

## 2026-10-04 — Smaller control selection row

User requested a more compact control selector. Readout titles decrease from
10 to 9 sp, values from 16 to 14 sp, minimum width from 76 to 60 dp and row height
from 60 to 48 dp. Horizontal padding drops from 10 to 6 dp. Editor height calculation
tracks the shorter row; ruler sliders and camera controls are unchanged. Tap targets
remain at least 48 dp high. assembleDebug/lintDebug and scoped diff check PASS;
evidence: evidence/2026-10-04-compact-control-selection-build.log. Physical layout/readability
and touch acceptance remain OPEN. No commit/push.

## 2026-10-04 — Transparent ruler sliders

User supplied a ruler-style camera slider reference and requested no colored
background. Zoom/manual-focus/exposure editors now use CameraRulerSlider: native
SeekBar range/keyboard/accessibility semantics with custom white ticks/labels,
fixed center pointer, relative scale dragging and tap-to-select marks. Values stay
clamped to existing camera ranges/EV steps and use the existing coalesced requests.
Large requested-value readouts sit above the scale; accessibility names retain
requested semantics and camera-result/rejection feedback remains separate below.
Removed the editor scrim/background. assembleDebug/lintDebug (1m 1s) and scoped
diff check PASS; evidence: evidence/2026-10-04-ruler-controls-build.log. Physical gesture,
TalkBack/keyboard, bright/dark visibility, edge clamps, rotation, scroll and streaming
checks remain OPEN; no device performance or visual acceptance claimed. No commit/push.

## 2026-10-04 — Compact camera control readouts

User supplied Blackmagic Camera screenshot as a UI reference. Replaced the long
slider/action list and landscape columns with a compact top readout strip: Zoom,
Focus, Exposure, WB and Torch, gated by current camera capabilities. Requested
values appear under small labels; selected control is blue. Tap opens only that
editor, tap again closes it; Back closes the editor, then hides the strip.
Tools initially show readouts only and can be hidden with the tools icon.
Settings has a separate always-reachable shortcut. Shorter actions retain lock,
auto/manual and torch behavior. One compact editor uses a light scrim for contrast,
with camera-result/rejection feedback separate from requested readouts.
Horizontal scrolling and measured editor bounds support narrow/landscape windows,
safe insets and the Start/Stop footer. No camera/transport/control semantics change.
Validation PASS: assembleDebug/lintDebug (1m 9s) and scoped diff check.
Evidence: evidence/2026-10-04-camera-readouts-build.log. APK SHA256
4B8EC98E85AD1E2B0119FFCC476F8AB480CE9034F426C1268DB6417D38DAFD09.
No new unit tests for this UI-only change. Physical layout, bright/dark readability, touch/scroll,
rotation and real OBS continuity remain OPEN. No commit/push. Next: install APK,
tap each advertised readout, compare its requested setting and real camera effects.

## 2026-10-04 — Landscape-friendly phone controls

User reports portrait/rotation makes landscape controls difficult. Manifest had
no explicit portrait lock; fullSensor now requests all sensor orientations even
when the phone's user rotation setting is locked. Existing configuration-change
ownership retains preview/streaming; rotation requests fresh window insets.
Camera tools use two columns for wide windows and a vertical layout for tall ones.
Panel width follows actual window size; scroll height excludes safe insets and
the measured Start/Stop footer. Layout changes recalculate bounds without replacing
camera/session objects. Device acceptance
OPEN: rotate both landscape directions with system rotation locked/unlocked, while
previewing/streaming, and verify every slider/button, Settings and Start/Stop.
No measured camera/video regression or physical acceptance claimed; no commit/push.
Reference: https://developer.android.com/guide/topics/manifest/activity-element

Validation PASS: final assembleDebug/lintDebug (1m 9s) and scoped diff check.
Evidence: evidence/2026-10-04-landscape-controls-final-build.log. APK SHA256
7977483DAC58AD1EAB04BD79865481321FB1A318B5EAA0EB54470812B6EFA15A.
No new unit tests for this layout/manifest-only change; physical checks NOT RUN.

## 2026-10-04 — Phone focus, exposure and camera tools

**Status: IMPLEMENTED; physical acceptance OPEN.** User selected phone controls
first. Existing expandable tools now include supported autofocus/focus lock,
manual focus, exposure compensation, AE lock, AWB lock and torch alongside zoom.
Capability/request-key gating hides unsupported controls and defers physical-output
routes. Scrollable tools retain transparent preview overlays and adapt to rotation.
One pending 50 ms camera-handler update coalesces input without restarting capture,
encoder or stream. AF uses CANCEL/START one-shot requests with IDLE repeats;
results distinguish focused-lock versus failed-lock. Same-route manual focus/EV
survive owner transitions; focus lock reacquires. AE/AWB locks and torch reset with
new sessions. Route changes reset values. JSON records requested and reported
values/error separately; no remote focus/exposure protocol or ISO/shutter changes.

Validation: final assembleDebug, all 18 existing unit tests (zero failures/errors),
lintDebug and scoped diff check PASS. Full forced task rerun completed in 1m 21s;
evidence: evidence/2026-10-04-camera-controls-final-build.log. A preceding incremental
run built the APK but failed existing test references; a forced rebuild passed
without changing those tests. Stale/concurrent outputs are suspected, not confirmed.
APK SHA256: D5FB2A350B3125E65DF487C81BA2D0C0E637321447688699DBBF808F650C23B0.
Physical effects, camera-service rejection, LAN/USB cadence, near/far focus and
torch/lock behavior are NOT RUN. No measured latency/performance improvement or
absence of device regressions is claimed. Existing unrelated dirty changes remain;
no commit/push. Next: install the new APK and follow TESTING.md phone-controls gate
on supported rear/front routes while comparing the real OBS image. D-027 records
scope and ARCHITECTURE.md records ownership.

## 2026-10-04 — User confirms corrected audio sounds good

After installing the continuous-phase converter correction, user reports
"audio is now good." This confirms improved audible quality on the current
physical setup. Exact listening content, duration and external microphone routing
were not specified; do not infer sustained church/music, long-run A/V sync,
external-input or multicamera qualification. Retain the current converter and
all prior evidence. No additional runtime changes, commit or push.

## 2026-10-04 — Continuous audio conversion correction installed

User authorized converter correction. AudioConverter preserves interpolation phase
across 480-sample blocks, estimates rate over 100-block/roughly one-second windows,
and limits estimated drift to +/-2,000 ppm and rate changes to 20 ppm per window.
Each source advances a continuous 48 kHz output timeline anchored to its shared
video clock. Session changes, stale/invalid input and loss reset phase/timeline;
short-loss concealment remains bounded at 100 ms. Existing 100 ms freshness and
timeline-skew checks remain. No Android/transport-format or queue-size changes.

Actual C++ fidelity test: clean 1 kHz PCM preserved exactly under alternating
500 us timestamp error; +/-200 ppm drift over 120 s has 2.000/-1.979 ms output
duration error, with bounded blocks and finite samples; mute and reset pass.
Shared A/V clock regression passes. Real libobs A/V integration passes source
isolation, tone/silence, drift adjustment, induced packet loss, stream restart,
157 distinct video frames, and idle/partial read removal/shutdown. Native build
and diff checks pass. These are host proofs, not device fidelity or long-run sync.

Complete staged package installed with OBS verified closed, prior install backed
up under build_vs2026/install-backups/20261004-continuous-audio-d2cb0126, and all
staged/installed file hashes matched. Evidence: 2026-10-04-continuous-audio-*.
Next: reopen OBS and record isolated CamSure speech/keyboard using current APK
and Music mode; actual clean sound and church acceptance remain OPEN. Original
evidence retained; no commit/push.

## 2026-10-04 — Distorted OBS recording and resampler fidelity audit

Resumed user-requested investigation. Original MP4 preserved; decoded 24.5547 s
stereo AAC recording into local evidence PCM. Peak -6.483 dBFS, no full-scale
samples, no NaN/Inf; no pronounced fixed-480-sample derivative concentration
(phase maximum/median 1.114). These do not exclude earlier analog/OEM distortion,
other sample periodicity or AAC/mixer effects. Numerical inspection is not listening.
Left/right differ; current saved OBS scene has additional unmuted sources, but
their contribution during the recording is unconfirmed. No filters saved on the
primary CamSure source. Current scene configuration is not historical recording proof.

Offline model of the exact current per-block conversion on clean 1 kHz PCM:
zero timestamp jitter gives fitted-tone residual -93.75 dB; alternating 100 us
timestamp error gives -16.34 dB; 500 us gives +1.67 dB. This establishes conversion
jitter sensitivity, not measured device jitter or the recording's distortion cause.
Fixtures/results: evidence/2026-10-04-resampler-fidelity.py and matching JSON.
Recording analysis: evidence/2026-10-03-distorted-obs-audio.analysis.json.

Next correction must preserve continuous resampling phase and estimate slow sample
clock drift across multiple blocks instead of stretching each block from noisy PTS.
Add before/after PCM evidence and timestamp-jitter/drift/music-fidelity regressions
alongside existing bounded loss/session/lifecycle checks. Actual distortion location,
physical clean sound and church acceptance remain OPEN. No production edits or
package installation in this audit; no commit/push.

## 2026-10-03 — Audio fidelity failure in speech and instruments

User reports distortion in speech and especially music/instruments; church use
requires clean capture. 171837 Xiaomi USB report: 52.04 s, SSRC 2808141428,
VOICE_RECOGNITION music fallback because raw capability unsupported. Peak 26,173
of 32,768, near-full-scale samples zero; 5,126 audio blocks sent with no sender,
queue or clock drops. This does not exclude analog/OEM distortion or OBS gain.
Current OBS log 2026-10-03 17-08-49 shows native audio dropped counter stable at
96 and concealment zero over 17:17:43–17:18:32 on the active automatic pipe;
counters are lifetime, not uniquely tagged by SSRC. No new native drop evidence.

Music mode has NOT resolved user-reported distortion. Native AudioSession currently
performs independent linear resampling of each 480-sample block from adjacent PTS
differences; continuity/spectral fidelity under timestamp jitter is not tested.
Next investigate signal integrity with captured input/output PCM, sustained tones,
and jitter/drift regression before replacing conversion. A short distorted OBS
recording is needed to characterize actual sound; counters alone cannot do that.
No runtime changes, commit or push. Church audio acceptance remains OPEN.

## 2026-10-03 — USB discovery OBS package installed

User reported old OBS USB help and receiver exit 2 (peer subnet validation).
Installed DLL/receiver hashes differed from the staged update. User closed OBS;
the staged bin/data package was copied to ProgramData/obs-studio/plugins/obs-camsure.
Installed native DLL, receiver DLL and apphost hashes match the staged artifacts.
Reopen OBS, choose the actual tethering adapter, disable Advanced manual settings
for automatic peer resolution (legacy saved manual peers are preserved), and use
the updated Android APK. Physical discovery/video acceptance remains OPEN.
## 2026-10-03 — USB connection without manual IP entry

Authorized USB setup simplification implemented under D-026. Android automatically
probes candidate tethering links when USB is selected or foreground resumes; Find PC
refreshes named choices. One receiver selects automatically; multiple receivers
require selection. Normal USB address/port fields move behind Advanced. OBS retains
explicit adapter selection by name and resolves the phone from a validated unique
gateway; legacy saved manual peers remain supported. Windows responds to a separate
nonce-correlated UDP 5003 discovery query with receiver name/media port, filtering
interface and peer. No media/codec/buffering/audio path changes or firewall edits.

Validation PASS: Android assembleDebug, all 16 unit tests and lintDebug; receiver
publish/self-tests including host broadcast and simultaneous receiver replies;
native build; real receiver process lifecycle/collision tests; managed OBS properties
Start/Stop/locks/Advanced visibility/save-load tests; isolated synthetic RTP-to-OBS
regression with 135 distinct frames, stop-clear/restart and ten idle/partial teardown
cycles. First synthetic attempt failed its distinct observed-frame threshold despite
130 decoded/submitted frames; preserved separately. Its cause is UNCONFIRMED; the
isolated rerun passes without media changes. Package staged locally and artifact
hashes recorded in evidence/2026-10-03-usb-discovery-artifact-hashes.txt. Host discovery tests use the
PC as both endpoints and do not prove Android tethering behavior. Physical UI,
firewall/OEM discovery, USB ten-minute regression, cable recovery and LAN regression
remain OPEN. Next slice: install the prepared APK/package and run the simplified
USB physical checklist. Unrelated pre-existing working-tree changes preserved.
No commit/push and no system installation performed.


## 2026-10-02 — Music microphone capture option

User reports speech sounds fine but keyboard through a separate speaker distorts;
OBS monitoring is off. Acoustic overload, processing and conversion are not yet
isolated. Authorized capture-path correction adds persisted Music capture option,
locked during streaming. Default existing MIC path remains available. Music uses
UNPROCESSED only when Android reports support, otherwise explicitly reports
VOICE_RECOGNITION fallback, following official Android media guidance. No automatic
retry to another source on setup failure and no assumption of OEM raw fidelity.
Capture report names processing source plus peak PCM magnitude and near-full-scale
sample count (>=32700), which indicates possible clipping, not proof of its cause.
PCM format, routing, timestamps, transport and OBS conversion are unchanged.
Android build, 13 existing unit tests, lint and diff checks passed. Keyboard
listening/music fidelity remains unverified; no commit/push.
Reference: https://developer.android.com/media/platform/mediarecorder

## 2026-10-02 — USB audio route-cadence physical retest

User supplied 062115 export after cadence correction. Xiaomi rear 1080p30/8 Mbps,
mic ON, 291.56 seconds (4 min 52 s), SSRC 1602449795. CPU average 58.14%, peak
70.43%, versus prior ON average 85.00%/peak 90.81%. All 8,738 completed video AUs
sent; zero in-flight stale, queue overflow/expiry, recovery-flush and keyframe-wait
drops, zero send failures. Capture/encoder each estimate one missing frame; about
30.00 fps. Audio sent 29,066 blocks with zero overflow/expiry/invalid-clock drops.
Maximum socket call 17.474 ms (previous 40.447), AU work 80.372 ms (101.712),
dequeued age 41.334 ms (50.475). Inter-packet maximum 216.532 ms includes normal
idle/production delay and cannot alone locate a displayed stutter.

This run supports reduced sender pressure after the scoped correction; it does not
prove receiver delivery, audible continuity or absence of OBS stutters. Receiver
counters absent; user's viewing/listening observations pending. Different initial
temperature/run duration limit strict causal comparison. No commit/push; original
exports untouched. Summary: evidence/2026-10-02-usb-audio-route-cadence-retest.json.

## 2026-10-02 — Bounded audio USB route validation

User authorized audio sender route-check cadence correction. Validate the explicit
USB link before binding, then run full interface/route checks at 100 ms intervals
on the audio sender, including idle polls, matching video's established cadence.
Loss still stops audio; sockets stay bound to the selected link/peer without fallback.
Checks are subject to worker scheduling and are not a hard real-time loss deadline.
Capture, timestamps, transport framing and queue limits are unchanged. This reduces
repeated enumeration; CPU/stutter improvement remains a physical hypothesis.
Retest one 4-minute USB mic-on run at the same 1080p30/8 Mbps settings and preserve
phone export plus receiver/OBS details. Android build, 13 existing unit tests, lint
and diff checks passed. Existing evidence retained; no commit/push.

## 2026-10-02 — Paired USB microphone OFF/ON evidence

User identifies 060618 export as OFF, 061054 as ON. Both Xiaomi rear 1080p30,
8 Mbps VBR with preview. OFF: 177.44 s, CPU average 50.07%, 5,315 AUs all sent,
zero capture estimates/stale/recovery drops; max socket 10.241 ms, AU work
50.224 ms, dequeued age 22.567 ms. ON: 259.84 s, CPU 85.00%, 7,786 AUs
completed/7,756 sent, one capture estimate, one in-flight stale drop, two recovery
flushes, 27 keyframe-wait drops; socket 40.447 ms, AU work 101.712 ms, dequeued
age 50.475 ms. Audio sent 25,889 blocks with zero overflow/expiry/clock drops.
No receiver evidence; no delivery or audible-sync claim. ON is longer and warmer,
so the association does not isolate causation. Max inter-packet gap 888.619 ms
includes recovery waiting, not a pure scheduling measurement.

Inspection finds audio runs full USB interface/route enumeration on each roughly
10 ms sender iteration, unlike bounded video checks. Next bounded correction:
use the established periodic validation cadence for audio while preserving explicit
binding, no fallback and fail-closed loss detection; then repeat matched duration.
No code changes in this comparison. Evidence preserved in
evidence/2026-10-02-usb-mic-off-on-comparison.json; no commit/push.

## 2026-10-02 — Paired USB delay diagnostics prepared

User authorized targeted microphone OFF/ON investigation. Android export adds
senderTiming: socket-call maximum/calls over 10 ms, AU work maximum, dequeued age
maximum and inter-packet gap maximum, using per-session bounded atomic counters.
Audio report splits overflowDrops and expiredDrops from invalidClockBlocks.
Packet format, queue limits, video recovery and transport selection are unchanged.
Wall durations include descheduling; inter-packet gaps include normal idle periods.
No causal claim or runtime optimization is made. AUDIO_TESTING.md gives two-minute
OFF/ON runs, identical settings, SSRC correlation and receiver/OBS evidence guidance.
Android build, 13 existing unit tests, lint and diff checks passed. Physical paired
runs remain pending; local evidence preserved, no commit/push.

## 2026-10-02 — USB retest with reported drops

User export camsure-usb-network-20261002-055523.json: 76.88 seconds, SSRC
167184987. Audio ended normally, 7,478 blocks sent, 122 dropped, zero invalid-clock
blocks, measured capture 47,999.48 Hz. These drops reflect queue overflow or expiry
(not split by the current counters); 122 blocks represent 1.22 seconds of PCM,
without identifying their distribution or OBS audible duration. Prior clock-stop
did not recur in this run; this does not establish long-run recovery qualification.

Video: 2,296 completed AUs, 2,240 sent, two capture/encoded missing-frame estimates,
three in-flight stale drops, 11 queued recovery flushes and 42 keyframe-wait drops.
Sender queue high-water age 99 ms at its 100 ms limit; send failures zero. These
establish local sender freshness/recovery pressure, not USB packet loss or an exact
OBS stutter count. Receiver evidence absent. User noticed video stutters; audible
audio gaps are uncertain. Next: split audio overflow/expiry counters and correlate with
receiver/native evidence for this SSRC. No runtime changes, commit or push.
See evidence/2026-10-02-usb-audio-video-drops-summary.json.

## 2026-10-02 — Physical audio confirmation and USB capture-clock stop

User confirmed microphone sound after requesting SENSOR encoder timestamps.
Subsequent Xiaomi USB export (05:48:45 local) reports audio stopped for invalid
microphone clock, 2,003 blocks sent, zero sender queue drops, captureHz 47,950.08.
Video continued: 39.50-second run, 1,176 AUs, zero sender failures; receiver evidence
is absent. Sender counters do not establish when sound stopped at OBS. The combined
clock check cannot distinguish backward PTS from excessive boot-clock age in this
export. No USB packet-loss diagnosis is justified.

Capture now discards invalid timestamp blocks, permits at most two consecutive
seconds of invalid clock before stopping, and reports PTS delta, age, hardware frame
position and read count on failure. Valid PTS/age requirements and bounded queues
remain; no timestamps are fabricated. Physical recovery/USB listening and long-run
sync require retest. Android build, 13 existing tests, lint and diff checks passed.
See evidence/2026-10-02-usb-audio-stop-summary.json. No commit/push.

## 2026-10-02 — Explicit encoder timestamp domain for audio

Phone screenshot reports 0/8 matches and encoder age 48,250,436 ms. Permission and
REALTIME sensor-source checks passed. Android documents default encoder outputs as
MONOTONIC, which cannot match REALTIME sensor metadata directly; the earlier audio
gate incorrectly assumed that match. Audio-enabled encoder outputs now request
TIMESTAMP_BASE_SENSOR on API 33+, retaining all runtime checks and unchanged
video-only configuration. Android build, 13 existing unit tests and lint passed.
Older APIs keep existing behavior and fail closed if
unqualified. Physical audio/sync remains open; no claim that silence is fixed yet.
Reference: https://developer.android.com/reference/android/hardware/camera2/params/OutputConfiguration

## 2026-10-02 — Audio startup rejection diagnosis

User reports silence with the combined camera/encoder-clock-or-permission rejection.
Cause on the phone remains unconfirmed. Qualification now reconciles bounded camera
and encoder timestamp histories in either callback order, avoiding permanently lost
matches when capture-result delivery follows output. Existing REALTIME, eight-match,
2 us and 500 ms gates remain. Android reports each failed condition separately,
including permission, source, match count and encoder age. Physical retest required;
this does not establish audible audio or synchronization. Android build, 13 existing
unit regressions, lint and diff checks passed. No commit/push.

## 2026-10-02 — Simplified microphone picker

Built-in endpoints appear as one Phone microphone option. Virtual/non-microphone
input types are hidden; detected external inputs remain separate. Auto uses Android
default recording routing and verifies the actual route each block. Explicit external
choices retain exact-route checks; absent or ambiguous saved inputs require selection.
Old built-in fingerprints migrate to Phone microphone. Capture status names the route.
Android build, 13 existing unit tests and lint passed; physical picker/routing/listening
acceptance remains open. No commit/push; local evidence preserved.

## 2026-10-01 — Optional per-camera microphone into OBS

**Status: IMPLEMENTED / HOST VERIFIED / INSTALLED; physical audio acceptance OPEN.**
User authorized the proposed audio slice on `main` at `57afffb` after recommending audio
within each CamSure Camera source. No commit/push. Existing local logs, JSON and
captures were preserved. Visible two-camera video drops remain unresolved; Wi-Fi
band is unconfirmed and no packet-loss or sustained multicamera claim is added.

Android adds optional detected microphone selection, runtime permission, persisted
enable/mute and unique capability-fingerprint restoration, actual route checking,
live mute and audio-specific errors. Foreground run owns 48 kHz mono PCM capture
and a separate bounded sender. Camera REALTIME metadata and repeated sensor/encoder
PTS matches qualify the audio clock before AudioRecord starts. BOOTTIME timestamp/
sample-position pairs preserve sample origin; read-completion time is not substituted.
Audio failure keeps video running; Stop ends audio before encoder drain. Worker
joins have bounded fallback release and report cleanup failure explicitly.

Receiver demultiplexes audio on the existing per-source UDP port, checks active
video SSRC and peer IP, and starts its separate PCM bridge only on valid audio.
Queue is 10 blocks / 100 ms with a 30 ms jitter wait. Native per-source audio pipe and shared
clock preserve timing across video decoder recovery; IPC/session changes re-anchor.
Bounded PCM duration conversion compensates sample-clock drift; loss conceals silence.
OBS gets audio within the existing native source with its normal mixer controls.
Audio is off by default on both ends; H.264 packet/AU v1 and audio-disabled video
timing remain compatible. D-025/ARCHITECTURE.md describe ownership and bounds.

**Verification:** Android assembleDebug, all 13 existing unit tests and lintDebug
PASS (0 lint errors, 30 localization/deprecation warnings); diff check PASS. Receiver
build/self-tests PASS exact PTS/epoch, owned PCM, malformed/foreign-source rejection,
real-pipe reorder/duplicate/late/stale handling, cancellation, and previous USB/H.264
checks. Native build and shared-clock tests PASS. Final synthetic A/V probe captures
592 blocks: 494 tone / 98 silence, 55 sample-duration adjustments under 200 ppm simulated drift,
157 shared-timeline samples and 0 blocks in an unrelated source; 159 distinct video frames.
Native audio reports 86 drops across the deliberate startup/restart scenario and 2401
concealed samples; no zero-drop or physical sound claim. Video-only probe passes 159
frames. Receiver lifecycle, concurrent managed-source isolation and four-source
diagnostic/GPU/save-load regressions PASS. Audio partial-header removal is covered.
The fixture was corrected for Windows sleep granularity and asynchronous callback
ordering; stricter playback-age limits were retained. Short synthetic timing checks
are not calibrated A/V or long-running device-drift measurements.

**Evidence:** evidence/2026-10-01-audio-android-build-tests.log,
audio-native-build.log, audio-native-av-probe.log, audio-video-only-regression.log,
audio-receiver-self-test.log, audio-clock-tests.log, audio-receiver-lifecycle.log,
audio-managed-pair-regression.log and audio-diagnostic-regression.log (all prefixed
2026-10-01- in evidence/). Updated receiver publish and complete package stage pass.

**Installation:** OBS verified closed; previous package backed up under
plugins/obs-camsure/build_vs2026/install-backups/20261001-audio-0d9e00cb/.
Installed complete CamSure package in C:/ProgramData/obs-studio/plugins/obs-camsure;
every installed file matches stage. Hash evidence:
evidence/2026-10-01-audio-installed-package-hashes.txt. No OBS core DLL, scene or
profile changed. APK SHA256 B82ACFCAAFB8AB1E28CDD3648A9A363D82CDDE248324DEBB84A52DD2707923AA.
No ADB device is attached, so APK installation and microphone operation are NOT RUN.

**Next:** Follow AUDIO_TESTING.md: install APK, enable microphone on both ends,
listen/record built-in and supported detected external input, test permission,
mute/hot-plug/foreground/restart, record 30 min clap/lip-sync drift, and independently
test two-phone audio. Unknown camera clock sources, Bluetooth, stereo/alternate
rates, long-run drift, real LAN/USB audio and listening remain unqualified.

## 2026-10-01 — OBS connection usability / managed receiver

**Status: implemented; source/build/host tests PASS; physical/frontend acceptance OPEN.**
CamSure source now offers opt-in receiver ownership, Wireless/USB selection, explicit
PC adapter/address, media port, USB phone peer, Start/Stop and clear readiness/video/
failure status. OBS settings persist; restart requires explicit Start. Active fields
are locked, detailed output stays in Diagnostics, and old external receiver commands
remain available. Direct hidden process launch, graceful events, bounded output,
selected-link monitoring and kill-on-close jobs clean up per source. Managed LAN
advertises only the selected bind address. USB preserves fail-closed selection and
the measured trial's 256 KiB receive buffer. No new pipeline or remote controls.

Native MSVC build/.NET Release publish pass. Real process tests pass readiness,
collision isolation, graceful Stop, five cleanup/restart cycles and invalid settings.
Real libobs/D3D11 tests pass three managed Start/Stop cycles, field locks, USB/LAN
visibility, save/load and removal cleanup; original four-source diagnostics pass.
Existing receiver tests pass. Shared video regression passes 720p/1080p exact PTS,
142 distinct synthetic OBS frames, loss/restart and idle/partial-read removal x10.
Synthetic 4K decoder output still does not qualify real 4K. Logs: evidence/2026-10-01-obs-*.

The staged package includes its receiver under data/receiver and requires Windows
x64 .NET 10 runtime. OBS frontend layout, real phone Wireless/USB, link-loss, sustained
smoothness/latency and application restart remain separate physical checks in
[OBS connection checklist](OBS_CONNECTION_TESTING.md). No commits/push in this slice.

This file tracks verified implementation status.

## 2026-10-01: Transparent camera controls

Removed the dark footer panel and default filled button backgrounds from the
camera screen. Settings and compact Start/Stop actions now float directly over
the full-window preview. Status uses centered white text with a small shadow;
controls retain inset-safe placement, touch targets and disabled-state feedback.
The separate Settings/Diagnostics page and camera/encoder lifecycle are unchanged.
Build/lint evidence: evidence/2026-10-01-transparent-controls-build-lint.log.
Physical visual acceptance remains OPEN: check controls on bright/dark scenes,
portrait/landscape and during streaming, with camera visible behind every action.

## 2026-10-01: Full-screen preview and portrait orientation correction

User physical feedback: camera preview did not fill the screen and appeared
sideways in portrait. The prior local transform applied SENSOR_ORIENTATION a
second time despite TextureView's camera-producer sensor transform. It also
letterboxed inside a padded layout with separate control rows.

Replaced the layout with a full-window preview and inset-safe Settings / status /
Start-Stop overlays. Local center-crop fills the viewport without image stretch;
edge cropping is display-only, not a change to encoded framing/resolution. Undo
TextureView's default stretch using the sensor-oriented buffer dimensions, then
apply uniform fill and only inverse display rotation. Removed the additional
front flip; retain the camera producer's orientation/mirroring. Display-change
notifications cover 180-degree changes that do not resize the view. No camera,
encoder, transport, queue or OBS configuration changes in this correction.

Added geometry regression tests for portrait, both landscape directions, reverse
portrait and natural-landscape sensors; all sensor/display quarter-turns across
four viewport shapes must cover the screen with uniform image scaling.
assembleDebug, all 13 unit tests and lintDebug pass; git diff --check passes.
Build/test/lint evidence: evidence/2026-10-01-preview-layout-build-tests.log.
Geometry test XML: evidence/2026-10-01-preview-geometry-tests.xml (4 tests).
Physical corrected-build acceptance remains OPEN: retest upright rear/front
preview, full-screen coverage and streaming rotation on the affected phone.
Reference: https://developer.android.com/media/camera/camera2/camera-preview
(TextureView already rotates sensor buffers; app handles display rotation/scaling).

## 2026-10-01: Preview-first Android UI and continuous streaming

**Status: IMPLEMENTED / HOST VERIFIED; physical acceptance OPEN.** Based on
main bb9a7b0. No commit or push. Existing untracked evidence files were preserved.

Main screen now contains a permission-gated camera preview, connection state,
one Start/Stop action and Settings. Settings is a separate in-activity page;
its overlay keeps the TextureView attached and does not stop a stream. Camera,
resolution, endpoint, transport and USB inventory edits are locked while active.
Diagnostics contains profiling, JSON export and the existing five-minute
capture-only / ten-minute RTP validations. Diagnostics keeps the original
encoder-only capture target, enabling a preview/no-preview comparison.

One CameraToEncoderExperiment owner handles idle preview or camera/encoder
streaming. Preview adds a camera output Surface; it adds no ImageReader, raw
pixel copy or second camera session while streaming. Idle preview stops/releases
before starting the encoder. Continuous use has no timer; timed diagnostics
retain their deadlines. Timestamp/failure/keyframe sample collections are bounded.
Stop/background/failure release camera, codec and sender; foreground return
reopens preview and requires an explicit stream restart. Rotation keeps the
activity/session and changes only the local preview transform. Camera/service
interruptions and USB loss retain explicit errors; LAN selected-network loss or
change fails the session and requires restart. UDP has no receiver acknowledgement:
"sender active" is not PC connection/OBS reception proof.

Valid route/resolution, Wireless/USB, IPv4/port and explicit USB interface/address/
prefix/index selection persist locally. Missing/changed USB selections are not
replaced by another candidate; route/bind checks still run at Start. Discovery
selection is saved as a manual endpoint fallback, including its advertised port.
720p and supported 1080p are selectable; exact-1080p metadata override remains
explicit opt-in. 4K remains experimental, without optimization or band inference.
Prior Xiaomi USB1080 matched ten-minute totals and the 5 GHz1080 / 2.4 GHz720
visual observations remain device/setup-specific; 2.4 GHz1080 visible drops and
4K grain/drops remain unresolved. No Windows receiver/native OBS changes.

Host verification: assembleDebug, testDebugUnitTest and lintDebug pass; nine
unit tests (six existing transport/bounds tests plus three run-policy/identity
restoration tests), zero failures/errors. Lint passes with existing-style
localization warnings. Evidence: evidence/2026-10-01-android-ui-build-tests.log.
New runtime JSON run fields distinguish continuous/timed validation and preview.
Physical checks: NOT RUN. adb devices returned no connected device. Preview
orientation, permissions, persistent selection, navigation/rotation, lifecycle,
LAN/USB loss and accepted 720p/1080p visual/performance regression remain OPEN.
Follow ANDROID_UI_TESTING.md; do not mark this slice physically accepted on build
proof. Next slice is this device acceptance gate, without audio/controls/multicamera.

## 2026-10-01: Xiaomi wireless band comparison checkpoint

User identifies phase4-lan-20261001-072330 as 5 GHz and 072503 as 2.4 GHz.
Both actually encode 1920x1080 at approximately 30 FPS with zero capture
failures, estimated frame drops or sender queue/send failures. The 5 GHz run
lasts 318.717 s, sends all 9557 frames at 7.895 Mbps, and is user-observed
smooth in OBS. The 2.4 GHz run lasts 57.763 s, sends all 1725 frames at
8.098 Mbps, but the user observes OBS drops. No matching receiver counters
were supplied, so network loss versus downstream timing is unresolved.
The 2.4 GHz 720p follow-up, phase4-lan-20261001-073121, lasts 47.996 s:
actual 1280x720 at 30.008 FPS, 3.608 Mbps, all 1432 frames sent and zero
capture/encoder estimates, queue drops or send failures. User says it seems
fine in OBS. This is short single-device visual evidence, not multi-phone
or service-duration qualification. Current operator preference is 1080p
USB/5 GHz and 720p on this 2.4 GHz setup; defaults remain unchanged.
Next proposed slice: preview-first UI/settings and simpler connection setup.
That UI and continuous service mode have not been implemented in this checkpoint.

## 2026-10-01: Xiaomi 1080p USB ten-minute sender/receiver baseline

Report camsure-usb-network-20261001-071629.json completed 600.1087 s,
SSRC 467604331. Actual output 1920×1080/full crop, approximately 30.006 FPS,
17999 encoded/sent AUs and 517565 packets. Receiver totals match exactly:
17999 complete AUs and 517565 packets, zero incomplete/sequence gaps,
stale/oversized AUs or PTS-map mismatches, no SSRC restart. Phone zero capture
failures/estimated frame drops, queue/oversized/stale/recovery drops and send
failures. Bridge 17969 written/29 dropped/one connection-error, including
startup; presentation replacements previously recorded remain a separate
nonzero counter. User earlier reports smooth five-minute movement testing;
full-run visible-result confirmation is separate from matched transport proof.
Last sampled ISO 269 and exposure ~9.997 ms, not a full exposure history.
USB baseline is now demonstrated for this Xiaomi/PC at 1080p for ten minutes.
Separate 1080p LAN run, other phones, long service/battery and visual quality
qualification remain open. Metadata rejection does not invalidate this
specific runtime proof or justify unconditional overrides on other devices.

## 2026-10-01: Early real 1080p USB/OBS movement result

User reports five minutes without visible drops. Current saved receiver log
at t=4:13, SSRC 467604331: 215346 packets, 7483 complete AUs, zero sequence
gaps/incomplete/stale/oversized AUs, bridge written 7453, drops 29 (startup
recovery included), one connection/error, max bridge age 18 ms. OBS
2026-10-01 07-04-10.txt at 07:10:34 confirms 1920×1080, 7465 inputs/decoded,
zero AU drops/stale frames/decode errors, 1110 decoded-frame replacements,
three cumulative resets. Replacements mean not every decoded frame is
presented; the user's no-stutter observation is distinct from zero drops
at all stages. Cumulative FPS includes pre-stream idle. Full ten-minute
sender/receiver correlation and separate LAN qualification remain pending.

## 2026-10-01: Xiaomi exact 1080p runtime proof despite metadata rejection

Report camsure-phase3-runtime-20261001-070257.json completed 300.173 s.
Rear logical route 0 and c2.mtk.avc.encoder configure/capture session succeed.
Actual output 1920×1080 with full crop 0,0–1919,1079, without padding/scaling.
8985 encoded frames, approximately 29.993 FPS, 7.868 Mbps measured, zero
capture failures and five timestamp-gap-based estimated capture/encode drops.
This contradicts any claim that advertised 16×16 alignment makes runtime
1080p impossible on this device. exactDirect1080pSupported=false is still the
metadata result, not the runtime verdict. Do not generalize bypass to all
devices or mark wired/wireless delivery qualified by this capture-only run.
Last sampled ISO 4291, exposure 29.992032 ms; grain needs separate qualification.
Next: same explicit 1080p trial over USB/OBS, then LAN independently. Retain
720p default until delivery/visible quality pass; no permanent capability
override for other phones is established.

## 2026-10-01: Explicit exact-1080p configuration trial

User authorized investigating smooth 1080p after continued 4K performance
failures. Added opt-in exact 1920×1080@30 configuration trial, restricted to
camera-advertised MediaCodec output size/FPS and hardware H.264 encoders.
This trial permits attempting actual encoder configuration despite a false
areSizeAndRateSupported result. Exact encoder metadata support remains false
in plan/runtime reporting; actual configuration/session/output fields establish
runtime results independently. No padding/scaling/crop workaround implemented.
Trial overrides high-resolution selection, never silently falls back to 720p,
and is disabled during active runs. Existing defaults remain unchanged.
The trial does not guarantee configure success or smooth 1080p. If rejected,
preserve error JSON and investigate a correctly specified aligned/GPU path.
Physical check: install APK, prepare rear route, check 1080p configuration
trial, first short capture-only run and export JSON. If successful with actual
visible 1920×1080, qualify the same mode over USB/OBS.

## 2026-10-01: Paired 4K/720p sender and exposure reports

4K report camsure-usb-network-20261001-061218.json, SSRC 4171557510:
112.064 s, 3353 encoded/sent AUs, 30.005 FPS, 37.721 Mbps; last sampled
ISO 1263, exposure 19.994688 ms, noise/edge modes FAST/FAST (1/1).
720p report camsure-usb-network-20261001-061607.json, SSRC 808088820:
84.181 s, 2517 encoded/sent AUs, 30.004 FPS, 3.619 Mbps; last sampled
ISO 932, exposure 9.997344 ms, noise/edge modes FAST/FAST (1/1).
Both route 0, zero oversized/overflow/waiting/stale/in-flight sender drops.

This confirms sender starvation is resolved in these runs. Exposure differs,
so the comparison does not isolate resolution or denoising: both use FAST,
but identical mode names do not guarantee identical OEM processing. Single
last-sampled values cannot establish exposure throughout the runs. User
observes clean/smooth 720p versus noisy/stuttering 4K; retain both observations.
Next noise investigation requires exposure history and controlled same scene
comparison (including optional stock-camera reference), without forcing an
ISO reduction that could underexpose. Performance investigation remains
GPU readback/presentation audit; no smooth 4K acceptance.

## 2026-10-01: Real stage-timing comparison — 4K still fails, 720p smooth

User reports frequent drops and grain at 4K, then cleaner video with no visible
drops after selecting lower resolution. OBS log 2026-10-01 06-09-09.txt confirms
the lower mode is 1280×720/software. By 06:13:12 AU drops/resets remain
unchanged at 1790/77 while decoded/submitted frames advance.
4K GPU-transfer cumulative average is 21.464 ms and maximum 92.284 ms.
Max codec API call is 71.273 ms; max submit-to-decoded 101.66 ms and AU age
165.55 ms. Maxima across operations are not additive and include scheduling;
transfer includes waiting for GPU completion. Switching to software 720p
does not reset these historical maxima. Transfer/readback is a measured
significant contributor; direct GPU/native NV12 presentation needs an audit
before another architecture change. Grain cause remains unconfirmed pending
paired scene/exposure reports. Preserve 720p as the qualified fallback; no
smooth or clean 4K qualification established by this trial.

## 2026-10-01: 4K stage timings and D3D11 device reuse trial

Added decoder-thread cumulative count/average/maximum measurements for GPU
frame transfer, packed pixel allocation/copy/NV12-to-I420 conversion, and
individual FFmpeg send/receive calls. OBS logs them once per second alongside
existing AU age/presentation/bridge timings. GPU transfer includes waiting
for GPU completion; codec-call average is per API call, not per frame. These
measurements cannot be equated to end-to-end latency or device-only work.

Inspection showed decoder resets recreate D3D11 devices. One device reference
is now retained per decoder session across codec resets, released on decoder
destruction or selected hardware failure. Codec/frame pools are still freed
at reset, and software fallback, source independence and queue limits remain.
This removes repeated device creation but is not a demonstrated lag fix.

Native build, hardware/software decoder tests at 720p/1080p/4K, and the UHD
RTP/native OBS lifecycle probe pass. First instrumented synthetic run: transfer
average 9.716 ms, pixel conversion 5.051 ms, codec-call maximum 76.818 ms.
Device-reuse run: transfer average 15.656 ms (max 35.999), conversion 4.850 ms,
codec-call max 59.353 ms, 102 distinct frames presented. Runs are uncontrolled;
different results do not establish improved sustained throughput. Physical
4K correlation remains required. Camera image-processing requests unchanged.
Next: short real 4K run for stage timing, then matched same-subject 720p/4K
runtime JSONs for exposure/noise comparison; preserve lighting/framing and
capture original scene rather than a monitor feedback loop.

## 2026-10-01: Real hardware-decoded 4K trial — improved, still unqualified

Report camsure-usb-network-20261001-060204.json, SSRC 361553449, 101.145 s.
3026 encoded and sent AUs, 410596 packets; receiver matches both totals exactly,
zero gaps/incomplete AUs and zero sender drops/failures. OBS confirms D3D11VA
and 3840×2160. Receiver bridge written=2889, dropped=136, max depth four,
age 111 ms, reconstruction-to-write 151.384 ms. OBS cumulative at 06:02:01:
2880 input, 2740 decoded, 141 AU drops, 353 replaced frames, 30 resets,
zero decode errors; max decode 101.25 ms. These maxima/cumulative counters
do not establish average end-to-end FPS or latency.

User still sees drops and grain even in a well-lit area, and observes cleaner
720p. Last sampled camera ISO 483, exposure 9997344 ns (~10 ms), noise
reduction FAST (1), edge FAST (1). These are one sampled capture result,
not complete exposure history. Noise reduction is not disabled. Grain cause
remains unconfirmed; stock-processing differences and noise visibility at
different resolutions must not be presented as proved. Next investigate
GPU-to-CPU transfer/I420 conversion/pipe backpressure timing, and controlled
same-scene 720p/4K exposure/processing comparisons before changing denoise.

## 2026-10-01: 4K hardware-decode and camera-processing diagnostics

Explicitly authorized following decoder-bound 4K trial. Shared FFmpeg decoder
prefers D3D11VA for dimensions above 1080p when offered by the decoder/device;
smaller modes retain software decoding. Hardware initialization failure
selects software; a failure after hardware selection disables hardware for
that decoder session, resets it and recovers in software at a subsequent
keyframe. This is not a seamless same-frame retry. Optional process environment
CAMSURE_FORCE_SOFTWARE bypasses hardware for diagnostic testing.
GPU frames are transferred to CPU NV12 and converted into the existing owned
I420 frame; this is not zero-copy. Dimensions/max_pixels, one latest decoded
slot, AU/queue bounds and 100 ms freshness policies are retained. OBS records
the selected backend per source when it changes.

Native build passed. 720p/1080p software and 4K D3D11VA decoder tests passed,
including exact PTS, reset/replay, distinct U/V samples and owned I420. Forced
software tests passed at all sizes, including the final distinct-chroma update.
The final colored 4K native OBS/GPU integration passed with 132 distinct frames,
loss/restart/clear-output, idle/partial teardown x10 and shutdown. Synthetic
tests do not establish real-scene 4K30 throughput or latency. Runtime GPU
failure and unavailable-device paths still need qualification.

Android now exports latest sampled capture-result ISO, exposure time, noise
reduction mode and edge mode (sampled every 30 frames, null if unreported).
Capture/processing requests are unchanged. Android build, six unit tests and
lint passed. Next: install plugin with OBS fully exited, install APK and run
real 4K USB against a well-lit subject, exporting sender JSON and correlated
receiver/OBS logs. Hardware throughput and grain diagnosis remain pending.

Installed after the user exited OBS; installed/staged DLL hashes match:
BC238199C1C4E5E3AE1A7559EC6118EE58787E5203E69F52597092943FFD2096.
Previous DLL retained at build_vs2026/pre-hardware-20261001-055748.dll.
APK SHA256: EF87B46C7CD3F3373D4D38B9698C9AFF93044D7F37F6F36B3748107E7E6F8142.

## 2026-10-01: Resolution-aware sender size/pacing correction

Following SSRC 577859424 sender starvation, user authorized the next fix.
For selected dimensions above 1920×1080, SenderPolicy now permits a 2 MiB
individual compressed AU and 4 MiB total queued bytes. Smaller modes retain
512 KiB individual/total bounds. USB retains four queued AUs and 100 ms age;
LAN retains 24 AUs/500 ms. USB higher-resolution pacing uses 32 datagrams
per minimum 1 ms batch interval versus eight for baseline modes. No idle
credit accumulates. Larger total bytes do not relax stale-frame deadlines.
The compressed assembly/receiver/decoder AU cap remains 2 MiB. Codec config
and Annex B reconstruction can add bytes; receiver oversize telemetry remains
required at the cap boundary. Throughput and packet-loss improvement need
physical proof. Native decoder is unchanged in this step and remains a known
performance constraint.

Added tests for accepting 768 KiB keyframes and dependent frames, rejecting
over-2-MiB AUs/recovery gating, 100 ms expiry, baseline policy preservation,
and 32-packet pacing. Next physical trial: same OBS plugin/readiness receiver
and 256 KiB buffer, latest APK/high-resolution USB, short movement run and
fresh JSON. Compare encoded/sent counts and oversized/waiting-keyframe drops
before assessing decoder throughput. Do not call smooth 4K fixed on build proof.

## 2026-10-01: Matched 4K sender report reveals size-limit starvation

Report camsure-usb-network-20261001-054405.json, SSRC 577859424, 94.1955 s.
Phone encodes 2817 AUs at approximately 30.0045 FPS, measured 37.5137 Mbps,
zero estimated capture/encode drops or capture failures. Only 300 AUs and
38951 packets are sent: senderQueue droppedOversized=84 and
droppedWhileWaitingForKeyFrame=2433 (300+84+2433=2817). Queue byte cap
524288, high-water bytes 511650; no overflow/stale/in-flight drops or send
failures. Temperature 41.7→42.8 C, thermal none.

This corrects the prior incomplete diagnosis: the sender cap rejects large
4K AUs, causing sustained keyframe-recovery starvation, in addition to
measured decoder lag. Zero receiver packet gaps apply only to packets sent.
Receiver log contains another prior SSRC and currently ends mid-run, so
cumulative receiver totals cannot be equated with this completed sender run.
Next bounded fix must address per-AU/total-byte limits and 4K packet pacing
together, with separate retained 720p defaults and the 100 ms freshness bound;
then qualify decoder throughput. Do not infer which exact oversized frames
were keyframes without per-AU evidence, or declare GPU decoding the sole fix.

## 2026-10-01: First real 4K USB/OBS trial — video present, performance failed

User reports severe lag. usb-4k-receiver.log at t=1:27 reports zero RTP gaps
and incomplete AUs; largest reconstructed AU 511535 bytes, age high-water
76 ms. Bridge has repeated drops/errors and reaches approximately 103.5 ms
reconstruction-to-write. Current OBS log 2026-10-01 05-37-11.txt confirms
3840×2160 decoded output. Around 05:42:52 it reports 93 input, 42 decoded,
51 AU drops, 10 resets, maximum submit-to-decoded 76.55 ms, AU age 105.11 ms.
Prior session max decode was 71.31 ms, with frames rejected after 100 ms.
These maxima do not represent average FPS; cumulative FPS includes idle time.

4K delivery and native display are demonstrated but smooth 4K30 is not.
Synthetic flat-image coverage did not establish real-scene decoding throughput.
Do not loosen freshness deadlines to hide backlog. Next investigate decoder
throughput (including hardware decode on the target PC) and USB keyframe
pacing/residence. A matching fresh phone JSON is needed to assess sender
queue drops/stale sends in this run. Retain accepted 720p service baseline.

## 2026-10-01: Shared 4K decode/native OBS trial — host passed

Explicitly authorized following Xiaomi 4K capture proof. Shared H.264 decoder
now accepts even 8-bit I420 dimensions through 3840×2160, with FFmpeg
max_pixels=3840×2160 guarding decoder allocation. One packed I420 4K frame
is 12441600 bytes; latest decoded-frame slot remains one, with bounded
in-flight decode/presentation ownership. Existing AU bounds (2 MiB), bridge
queue (4 AUs/4 MiB/100 ms), and freshness policies remain unchanged.
Removed temporary Android capture-only restriction; high-resolution mode
remains opt-in. Default selection and USB pacing/readiness remain unchanged.

Native build passed. Synthetic encoder/decoder tests pass at 720p, 1080p and
3840×2160, 35 encoded/70 decoded per size including reset/replay and exact
PTS. UHD and existing 1080p RTP-to-AU-pipe-to-OBS-I420/GPU probes each pass
with 136 distinct frames, induced loss, stop/clear/restart, idle/partial-read
removal x10 and shutdown. Fixtures are synthetic and low-complexity; this
does not qualify real phone bitrate, 4K30 throughput or end-to-end latency.
Android assembleDebug, unit tests and lint pass. Staged package installed
into the existing CamSure plugin directory while OBS was closed; prior DLL
saved at plugins/obs-camsure/build_vs2026/usb-baseline-backup/obs-camsure.dll.
Next: install latest APK, reopen OBS, use high-resolution trial with existing
USB readiness receiver and 256 KiB buffer, run a short movement test, export
runtime JSON and correlate the new receiver/OBS logs. Physical 4K pending.

## 2026-10-01: Xiaomi 14T 4K30 capture/encode proof

Supplied capability report camsure-capabilities-20261001-052951.json and runtime
report camsure-phase3-runtime-20261001-053120.json. Rear logical route 0,
3840×2160@30, c2.mtk.avc.encoder hardware H.264 configured successfully and
Camera2 capture session configured. Actual encoder output is 3840×2160 with
full visible crop 0,0–3839,2159. Run stopped after 15.7167 s, 455 encoded
frames, approximately 30.0276 FPS, zero estimated capture/encode drops and
capture failures. Requested VBR 32 Mbps, measured average 36.6603 Mbps.
Thermal status none; battery temperature 41.2 C at start/end.

Direct exact 1080p remains rejected by the reported 16×16 encoder alignment;
2160 is divisible by 16 and exact 4K30 is advertised and now demonstrated.
This proves short-run 4K Camera2/hardware encode access, not stock-camera
processing parity, sustained 4K, transport, decode or OBS display. Native
decoder still limits frames to 1080p. Next bounded slice: audit and extend
shared decoder frame bounds/buffering for 4K with synthetic coverage, then
explicitly qualify USB delivery at the measured bitrate; retain 720p fallback.

## 2026-10-01: Higher-resolution capability and capture trial

User explicitly authorized investigating Xiaomi 14T 1080p/4K. Audit found
two software limits: CameraEncoderExperimentDiscovery excluded sizes above
1920×1080 before encoder checks, and native video-decoder.cpp rejects decoded
dimensions above 1920×1080. The first does not establish phone incapability.
Added an opt-in high-resolution checkbox, expanding exact Camera2 + hardware
H.264 size/FPS planning through 3840×2160@30. Existing selection stays default.
Trial notes report camera output advertisement/minimum duration and each
hardware encoder's exact 1080p/4K30 support/alignment. Capability scan additionally
checks 4K30/60. The existing runtime experiment verifies session configuration
and actual encoder output dimensions. High-resolution streaming into the
existing OBS decoder is blocked with capture-only instructions.

Validation: Android assembleDebug, testDebugUnitTest and lintDebug pass.
No phone or 4K OBS result yet. This diagnostic does not implement a padded
1080p path, HEVC, HDR, or extend native decode. Next: user installs APK, scans
capabilities, prepares rear camera, enables high-resolution trial, examines
eligible modes and runs capture-only with USB unchecked/no receiver selected.
Export both capability and runtime JSON; if 4K is not eligible, report notes
and capture-only selected dimensions instead of claiming a 4K test.

## 2026-10-01: Xiaomi USB readiness trial — ten-minute video baseline passed

User confirms no visible drops for the completed 600.1009-second run in
camsure-usb-network-20261001-051704.json, SSRC 2359927604, 720p/30 FPS.
Android sent 17999 AUs and 241146 packets, with zero capture failures,
send failures, queue drops or in-flight stale drops. Subtract the receiver's
prior-SSRC baseline (1848 packets and 133 complete AUs) from final cumulative
242994 packets and 18132 complete AUs: exactly 241146 packets and 17999
complete AUs received. Zero gaps, incomplete, stale or oversized AUs. All 23
PTS-map mismatch counts already existed before this SSRC began; no additional
mismatches in the matched run. Bridge drop count remained 39 after startup.
Tested combination: paced APK SHA256
824CE1030AE5892203A2DF19D75999951D61521AD81D3E74444A04B25796F189,
usb-readiness receiver, explicit 256 KiB socket receive buffer.

This is one phone/PC ten-minute proof, not an isolated proof of the timeout
race hypothesis or two-hour/multiphone qualification. Battery fell 9% to 7%,
temperature 44.7 to 45 C, thermal status none. The experiment still stops at
ten minutes and requires a separate service-duration slice before two-hour
use. Receiver log terminates with Interrupted after media completion; stop
versus genuine link-loss classification requires follow-up.

## 2026-10-01: USB readiness-based receive trial

NIC capture had contiguous RTP sequences while receiver gap count increased.
To investigate loss in the Windows receive path, USB now waits for socket
readiness with Poll(25 ms), then uses a receive without SO_RCVTIMEO. This
avoids repeatedly timing out receive operations between 30 FPS bursts.
A timeout/cancellation race is a hypothesis, not a diagnosed platform defect.
Idle iterations still expire incomplete AUs at the existing 100 ms deadline;
link monitor socket closure and operator stop remain in place. LAN behavior
and selected buffer size are unchanged. Build and self-tests pass, including
idle readiness and 128 sequential loopback sends/receives. Artifact:
tools/windows-rtp-receiver/bin/usb-readiness. Physical result remains pending.

Early physical result: user reports two minutes without visible drops. At
receiver t=2:44, cumulative 62064 packets, 4584 complete AUs, zero sequence
gaps/incomplete/stale AUs. Bridge drops are 39 (including startup), with one
connection/error and two generations observed. PTS-map mismatches total 23
and require separate examination; nonmonotonic PTS remain zero. This is an
encouraging short-run result, not ten-minute or two-hour service qualification.

## 2026-10-01: First NIC ingress capture result

User reports no visible drops during the minute. Capture
usb-capture-20261001-050209.pcapng contains 24388 RTP packets for SSRC
2642161008 from 21:02:09.619782Z to 21:03:09.736135Z. Header parsing finds
zero sequence gaps, adjacent duplicates, or backwards sequences. Packet
Monitor conversion reports zero capture drops (not end-to-end delivery proof).
During the corresponding receiver interval (~t=7:48 to 8:49), receiver gaps
increase from 15 to 16, first reported at t=8:33. This points toward loss
between observed NIC ingress and receiver processing. Exact gap sequence
logging is needed to align the missing datagram directly; capture can affect
runtime timing. One visually clean minute does not establish stability.

## 2026-10-01: Windows ingress capture preparation

Added tools/windows-rtp-receiver/capture-usb.ps1 for a 60-second NIC capture
using installed Windows Packet Monitor, filtered by phone IP and UDP port.
Captures 160-byte packet headers to a bounded 128 MiB log and exports pcapng.
Preserves existing filters; any pre-existing filters can broaden capture.
Removes only its own filter and stops only a capture it successfully started.
PowerShell syntax checked. Packet Monitor requires Windows Administrator;
this session's status query returned Access denied. Capture is not yet run.
NIC ingress RTP sequences can be compared against the matched receiver log;
capture loss/duplicate observations must be considered before attribution.

## 2026-10-01: USB sender burst pacing trial — physical acceptance pending

The user reports 7–8 visible drops within one minute with the timing helper.
At receiver t=2:36 the log has 9 missing packets and 9 incomplete AUs,
maximum application service pause 2.538 ms, receive wait 39.405 ms, and
maximum observed 1 ms bucket 51600 bytes. These cumulative observations do
not isolate the kernel/driver or prove burst-induced loss.
Added USB-only sender pacing: at most eight datagrams (up to 9600 bytes) per
batch, with at least 1 ms between batch starts. Idle time accumulates no
burst credit, early wakeups are rechecked, and interruption propagates to
shutdown. Pacing executes on the sender worker, retaining the 100 ms AU
freshness checks, bounded sender queue, camera resolution/FPS and LAN path.
This is a bounded hypothesis test, not a confirmed fix. Android build/unit
tests/lint results and the physical follow-up must be recorded separately.

Validation: assembleDebug, testDebugUnitTest (four tests, zero failures/errors),
and lintDebug passed. APK SHA256:
824CE1030AE5892203A2DF19D75999951D61521AD81D3E74444A04B25796F189.
Physical follow-up: install this APK, retain the usb-timing helper and 256 KiB
receive-buffer trial, and export a fresh phone JSON after the movement run.

Physical result: report camsure-usb-network-20261001-045621.json, SSRC
4099601097, duration 101.854 s, 3048 encoded/sent AUs, 41217 successfully sent
packets. Receiver has 41209 packets, 3040 complete plus 8 incomplete AUs,
8 sequence gaps, no restart. Sender queue drops, send failures, in-flight stale
drops and capture failures are zero. Observed 1 ms receive bucket maximum
fell to 19200 bytes, but packet loss persists (approximately 4.7 packets/minute
versus 4.4/minute in the preceding matched 162.47 s buffer trial). The user
reports under five visible drops per minute. Different movement/run lengths
prevent a controlled comparison; no packet-loss improvement is established.
Next: paired packet capture at sender/Windows ingress, or Windows ingress
capture plus receive counters, to isolate loss before further tuning.

## 2026-10-01: Receiver timing diagnostics — implemented, host tested

Added constant-space receive timing counters: maximum service pause between
a successful receive and the next receive call, maximum blocking receive wait,
and maximum bytes observed in a one-millisecond bucket starting on receipt.
These are application observations, not kernel arrival timestamps or proof of
socket overflow. Timeout idle periods are excluded from service pauses.
Build and receiver self-tests, including deterministic service/burst/idle
accounting, pass. Artifact: tools/windows-rtp-receiver/bin/usb-timing.
Physical correlation remains pending. Resolution, FPS, buffer defaults,
freshness deadlines, sender behavior, and decoder behavior remain unchanged.

## 2026-10-01: USB receive burst-buffer trial — physical result pending

The refined single-phone run still stutters. At receiver t=4:24, SSRC
1581680764 reports 22 packet gaps, 22 incomplete AUs, 313 bridge drops,
no stream restart, and a largest reconstructed AU of 122348 bytes versus a
65536-byte effective Windows receive buffer. Burst overflow is a hypothesis;
receiver gaps cannot distinguish sender loss from OS loss.
Added explicit USB-only `--receive-buffer-kib` (64–256, default 64) for a
bounded 256 KiB comparison. LAN defaults, application AU deadline (100 ms),
and decoder/OBS behavior remain unchanged. Build and receiver self-tests pass.
Physical improvement and end-to-end latency remain unverified.
Trial artifact: tools/windows-rtp-receiver/bin/usb-buffer-trial.

Physical follow-up: Xiaomi SSRC 2001963800 ran 162.47 seconds, sending 4867
AUs and 65868 packets with zero sender queue drops, stale drops, or send
failures. After subtracting the preceding SSRC, Windows received 65856 packets,
4855 complete AUs and 12 incomplete AUs, with 12 missing packets. The user
reports slight improvement but two visible drops in under 30 seconds. The
buffer trial is not a fix; loss remains between socket send acceptance and
Windows receipt. See evidence/2026-10-01-usb-buffer-trial-analysis.md.

Do not use it as a wishlist.

---

## Current Status

**2026-09-30 newest slice:** USB Network Mode implementation and host coverage
are delivered; STATUS PARTIAL pending physical qualification deferred by user.
LAN remains the default and the native decoder/OBS path is unchanged. See
[USB report](USB_NETWORK_REPORT.md) and [physical setup/checklist](USB_NETWORK_TESTING.md).
The following accepted decode baseline remains valid historical LAN evidence.

**2026-09-30 current slice:** Transport-Neutral Decode → OBS is ACCEPTED WITH
LIMITATIONS on the Samsung one-camera baseline.
AU publication/IPC, FFmpeg H.264 decode, latest-frame handoff and native OBS
async I420 are implemented. Exact PTS, 720p/1080p synthetic decode and actual
libobs/D3D11 GPU output, induced loss, stream restart and worker teardown pass.
Installed plugin matches the staged DLL. The user supplied a real-camera OBS
screenshot, paired ten-minute sender/receiver evidence and confirmed acceptable
delay with no freezes; stream restart, source re-add and OBS reopen worked.
Physical decoder metrics, memory trend and calibrated latency remain unmeasured.
See [completion report](DECODE_OBS_REPORT.md) and TESTING.md section 19.

**Phase:** Phase 0 PASS; Phase 1 PASS (user-confirmed 2026-09-27); Phase 2
PASS WITH LIMITATIONS; Phase 3 direct Camera2-to-hardware-H.264 baselines PASS
WITH LIMITATIONS on Samsung and Xiaomi. Phase 4 fixed-address RTP delivery has
a user-supplied PASS baseline. Q-007's browse/answer and discovery-to-RTP path
are demonstrated on one LAN run; WAN-offline and reconnect acceptance remain
open, as does the Phase 4 exit gate.

**Earlier Phase 4 implementation summary (superseded for decoder/OBS by the
2026-09-30 entry):** The Windows diagnostic OBS source remains intact. The
Android app retains the Phase 2 profiler and opt-in Phase 3 experiment, with an
optional Phase 4 RTP sender and Android NSD receiver selection. The Windows
counter receiver advertises its media endpoint with DNS-SD. Seven user-supplied
Phase 3 reports cover the Samsung 1080p30 and Xiaomi 720p30
logical/physical-output routes. A user-supplied fixed-address Phase 4 run now
has paired sender/receiver evidence. A live Android browse/Windows answer and a
follow-up RTP run were reported after selecting the discovered receiver; the
Windows log shows complete access units and no observed loss during the sample.
Decode and OBS ingest remain unevidenced.

**Primary next slice:** Physical USB Network Mode qualification using the
prepared build and USB_NETWORK_TESTING.md; implementation is now authorized
and delivered. Existing Phase 4 follow-ups remain separate:
[Phase 4 Q-007 discovery procedure](TESTING.md#18-phase-4--rtph264-over-lan-and-q-007-local-discovery)
on the Samsung SM-X115 with WAN disconnected; capture firewall, receiver
restart, and network reconnect behavior. Separately perform the Q-001 protocol
trade-off and induced-loss/recovery trial. Keep Xiaomi aligned 1080p and
independent camera opens as separate follow-ups; they do not block the tested
baseline modes.

## 2026-09-30 — Transport-Neutral H.264 Decode → OBS

**Acceptance update (after the implementation snapshot below):** ACCEPTED WITH
LIMITATIONS. Samsung SM-X115 rear 1080p30 real video is visible in OBS. The user
supplied a screenshot and a completed 600.161-second run: 30.0036 encoded FPS,
17,997 AUs, 525,111 RTP packets, zero capture failures, sender drops/send failures,
receiver gaps/incomplete AUs or timestamp mismatches. Matching SSRC 4011457692;
receiver cumulative totals include an earlier 301-AU/8,822-packet short stream.
Bridge maximum queue age 34 ms/depth 3; reconstruction-to-write maximum 46.284 ms,
not glass-to-glass latency. Startup/restart bridge drops are separate from network
loss. User reports acceptable delay and no freezes, and confirmed stop/start,
source removal/re-add and normal OBS close/reopen all worked. See TESTING section
19 for evidence. Physical OBS decoder metrics, memory trend, calibrated latency,
separate color/detail inspection and induced LAN-loss trial remain unqualified.
Next candidate: USB Transport Foundation; no USB implementation authorized here.

The remaining entry preserves the earlier implementation-time snapshot.

**Status:** PARTIAL. Implemented, built, host-tested and installed. The user
explicitly deferred physical validation; no real-camera OBS or ten-minute
acceptance is claimed.

**Changes:** Complete owned AU publication from existing C# RTP reassembly;
SPS/PPS/session/discontinuity metadata; bounded local named-pipe AU adapter;
native per-source software FFmpeg H.264 decoder; exact source packet/frame PTS;
I420 output with actual crop/dimensions/color parameters; single latest decoded
frame; OBS async unbuffered source; preserved diagnostic mode/settings; safe
worker/pipe shutdown and local-stage timing/drop/depth/error telemetry. Android
capture, encoder and transport behavior remain unchanged.

**Choice/evidence:** Existing OBS pinned dependencies contain FFmpeg n7.1.1.
The MF decoder probe returned regenerated PTS beginning at zero and failed the
exact timestamp gate. FFmpeg passes exact packet/frame PTS and avoids guessing
output timestamps. D-021 records the choice and combined GPLv3 runtime package.

**Tests:** .NET 10 build has zero warnings/errors. Native x64 RelWithDebInfo
build/stage pass with warnings as errors; SDK OBS 31.1.1, runtime OBS 32.2.2.
Receiver self-test passes owned-buffer/SPS/PPS/FU-A/loss/restart isolation.
Synthetic encoder/decoder tests each produce 35 frames and 70 decoded outputs
including reset/replay at 720p and 1080p, with exact ordered PTS. Real libobs
GPU readback differs from blank. Paired host RTP/pipe/decoder/OBS test passes
induced loss, output clear, resumed video and ten source removals including
partial-header reads; diagnostic four-source GPU/save-load regression passes
against the installed package. No actual OBS frontend/phone was operated.

**Measurements (synthetic only):** Receiver 2,975 packets, 208 complete / 2
incomplete AUs, one deliberately induced gap, no malformed/PTS mismatches.
Native decoder input/decoded/OBS submitted = 160/160/160; probe polled 139 unique
frames, not monitor presentation count. Bridge drops 47 during startup/loss/
connection recovery; native decoder errors zero, resets five including startup.
Maximum AU queue depth one of four, age 16 ms; reconstruction→submit 16.74 ms,
submit→decoded 4.46 ms, decoded→video tick 29.58 ms, OBS copy 0.76 ms. FPS logs
include deliberate idle/recovery. CPU/GPU/glass-to-glass not measured.

**Evidence:** The three 2026-09-30 decode-obs logs under `docs/evidence/` and
[completion report](DECODE_OBS_REPORT.md). Real ten-minute run remains open.

**Installation:** Existing ProgramData plugin package updated with OBS closed,
prior files backed up under ignored `build_vs2026/installed-backup`. DLL SHA256
`5939C9DEE0020E681117422632D372BA0F334ABDB3041A3E08F1062D82FA814E` matches
stage. Matching FFmpeg/transitive DLLs/notices included; OBS scene/profile files
and OBS's own libraries untouched. Receiver was started on 192.168.0.146:5004
for the offered physical test; the user chose to test later.

**Regressions/limits:** Diagnostic native regression passes after async timing
adjustment. Physical smoothness/color/corruption/latency and ten-minute memory/
shutdown/reconnect tests are not proven. Software decode/owned I420 copies,
one development receiver/source mapping and no hardware acceleration. Q-001/
Q-007 physical offline/loss/reconnect qualification remains separately open.
No USB/audio/control/multicamera implementation or Git commit/push.

**Next:** Finish the current physical one-camera acceptance gate; only after
that passes evaluate CamSure USB Transport Foundation as the next candidate.

---

## Confirmed Product Requirements

- Native OBS integration
- Android companion app
- Local-network operation
- Internet not required
- Up to 4 simultaneous phone cameras
- Independent OBS source instances
- Low latency
- High image quality
- Hardware encoding on Android
- Remote camera controls in OBS
- Capability-driven camera support
- Future USB transport
- Stable device identity/friendly names
- Live-production focus

---

## Known Architectural Risks

### Android Camera Variability

Different phones may expose different:

- lenses
- camera controls
- frame rates
- stabilization
- HDR modes
- codec capabilities

Mitigation:

Capability profiling is an early phase.

### Hidden Buffering

Latency can accumulate in:

- camera capture
- encoder
- transport
- network receive
- decode
- frame queue
- OBS render

Mitigation:

Timestamp and instrument every stage.

### Four-Camera Decode Load

Four 1080p60 streams may stress software decode depending on codec, bitrate, CPU, and OBS workload.

Mitigation:

Prove function first, then evaluate hardware decoding using measurements.

### OEM Feature Restrictions

Third-party Android camera apps may not receive the exact same computational-video pipeline as the stock camera app.

Mitigation:

Expose real available capabilities and avoid unsupported parity claims.

### Wi-Fi Reliability

Raw bandwidth is not expected to be the primary problem.

More important:

- packet loss
- interference
- jitter
- congestion
- access-point quality

Mitigation:

OBS PC should preferably use Ethernet; transport must have bounded queues and observable packet loss.

---

## Progress Entry Template

Copy this section for every meaningful slice.

### YYYY-MM-DD — Slice Name

**Status:** NOT STARTED / IN PROGRESS / PASS / PASS WITH LIMITATIONS / BLOCKED / REJECTED

**Goal**

Describe exactly what the slice was intended to prove.

**Changes**

- ...

**Tests**

- ...

**Measurements**

```text
Resolution:
FPS:
Bitrate:
Capture -> Encode:
Transport:
Decode:
OBS:
Estimated glass-to-glass:
Packet loss:
Dropped frames:
CPU:
GPU:
RAM:
```

**Result**

...

**Regressions**

- None / ...

**Open Issues**

- ...

**Decision Impact**

- No decision changes
- or reference updated decision IDs

**Next Recommended Slice**

...

---

## 2026-09-26 — Phase 0 / Phase 1 Implementation Report

Historical report at build time; installation and primary acceptance status are superseded by the 2026-09-27 entry below.

**Status:** BLOCKED on manual frontend acceptance; implementation/build/native probe pass.
Phase 0 foundation is established. Phase 1 is explicitly NOT COMPLETE.

**Goal**

Create a Windows-native CamSure OBS source with four independent diagnostic
instances and safe ownership before any Android/streaming work.

**Changes**

- Read all eight existing handrails under docs before implementation.
- Resolved the old undecided product-name decision to CamSure (D-017).
- Initialized local Git main without committing, staging, or adding a remote.
- Added apps/android and shared placeholders, root entry documents and ignore rules.
- Added plugins/obs-camsure using the official template CMake foundation.
- Added native CamSure Camera type, generated diagnostic texture, instance ID,
  friendly name, resolution, 30/60 FPS marker cadence and pattern properties.
- Each source owns settings, texture, clock and mutex; no worker threads.
- Added real libobs/D3D11 lifecycle probe and staged installable package.
- Updated architecture, decisions, test gate and unresolved frontend acceptance.
- No Android, capture, networking, decoder, audio, USB or control implementation.

**Build environment**

Windows 11 build 26200; Visual Studio Community 2026 18.9.1; MSVC 19.51.36256;
Windows SDK 10.0.26100.0; CMake 4.3.2; x64 RelWithDebInfo.
Official template commit: 3e7d7ac3b5342cd7d9b88890b9c70b472d1520fc.
SDK baseline: OBS 31.1.1, obs-deps/Qt bundle 2025-07-11, template SHA256 pins.
Installed runtime used by probe: OBS 32.2.2. Ryzen 5 3600, RTX 3060.
Configure, build with warnings treated as errors, and stage install passed.
VS 2022 preset supplied but not independently tested on this machine.

**Manual tests**

NOT RUN. Native desktop UI controls are unavailable in this agent session.
No installation into the user's OBS or change to existing collections was made.
The exact operator procedure is TESTING.md section 15.

**Four-source test result**

Automated PASS against installed libobs and D3D11. Four source objects coexist
and produce distinct GPU readbacks. CAM 2 name changes leave CAM 1/3/4 unchanged;
CAM 3 resolution/FPS/pattern changes leave CAM 1/2/4 unchanged.
Deleting CAM 2 leaves CAM 1/3/4 rendering correctly; recreation succeeds.
Duplicate/edit isolation, source rename, enable cycle, save/load of dimensions,
friendly names, FPS/pattern, and shutdown passed. All 10 created diagnostic
instances have matching destruction entries in the saved probe log.

Evidence: evidence/2026-09-26-lifecycle.log.
Manual four-source frontend/restart result: PENDING, not inferred from the probe.
The probe does not validate scene switching, disk persistence, animation timing,
human-readable visual layout, or long-running memory behavior.

**Observed issues**

- Sandbox denied CMake-generated writes/downloads; approved command execution
  completed configuration, build and staging.
- Probe initially supplied a bare D3D11 module name; an absolute installed DLL
  path fixed loading.
- Runtime probe logs HAGS/GPU-priority notices and failure to load the optional
  libobs-winrt module. D3D11 diagnostics pass despite those runtime notices.
- Template SDK configuration emitted Detours-version and empty virtual-camera
  GUID warnings. CamSure neither implements a virtual webcam nor uses those features.
- Minimal diagnostic font uses uppercase ASCII, substitutes unsupported glyphs,
  and clips the displayed name at 32 characters.
- No leak soak or effective-FPS measurement has been performed.

**Regressions**

No pre-existing implementation existed. No cross-instance regression was observed
in the native probe. Frontend regressions remain unassessed.

**Architecture/decision impacts**

D-017 fixes branding; D-018 records the diagnostic source boundary; D-019 records
the official scaffold/SDK pins and GPL-2.0-or-later plugin licensing direction.
Future Android and decoder licensing remain open. The future session architecture
is preserved without speculative session/transport/decoder classes.

**Next recommended slice**

Install the staged plugin and complete the Phase 1 frontend four-source lifecycle,
scene-switching and save/restart gate. Only after that passes proceed to Phase 2,
Android Camera Capability Profiler.

## 2026-09-27 — Installation and Primary Manual Acceptance

**Status:** PASS WITH LIMITATIONS. Phase 0 and the requested Phase 1 primary
four-source acceptance test pass. Extended frontend checklist items remain
separately unconfirmed; this is not a claim that every TESTING.md step was run.

**Goal:** Confirm independent diagnostic sources in the actual OBS frontend,
including persistence across an OBS restart.

**Changes:** Corrected installation from the undiscovered nested folder under
Program Files/obs-studio/obs-plugins to ProgramData/obs-studio/plugins/obs-camsure.
Verified installed DLL SHA256 matches the tested artifact in
evidence/2026-09-26-build.md. No runtime code changes or rebuild were needed.

**Build environment:** Existing 0.1.0 x64 RelWithDebInfo artifact; OBS 32.2.2,
Windows 11, Ryzen 5 3600 / RTX 3060. Build evidence remains unchanged.

**Manual tests / four-source result:** User first confirmed "now working" after
installation correction, then reported "all passed" in response to this checklist:

- Create four separate CamSure Camera sources with Create new.
- Change CAM 2's Friendly Name; the other sources remain unchanged.
- Change CAM 3's resolution; the other sources remain unchanged.
- Delete and recreate CAM 2; the other sources continue.
- Save the scene collection, restart OBS, and verify all settings restore.

This is user-reported frontend evidence, distinct from the earlier automated
libobs/D3D11 test. No post-test log or screenshot was supplied or inferred.

**Observed issues:** Plugin discovery issue resolved by correct installation.
Extended frontend duplication, hide/show, rename, scene-switching and memory-soak
results were not separately reported. Related API-level tests remain recorded
in the native probe; they do not imply frontend coverage or leak-free operation.

**Regressions:** None reported in the primary manual test.

**Architecture/decision impacts:** No changes. Independent ownership and OBS
settings persistence are supported by both native and user-reported evidence.

**Next recommended slice:** Close the remaining extended frontend checklist,
then Phase 2 — Android Camera Capability Profiler. No Phase 2 work is authorized
or started by this acceptance update.

## 2026-09-27 — Phase 1 Final Acceptance

**Status:** PASS. Supersedes the earlier partial manual-acceptance status above.

**Goal:** Close the remaining diagnostic-source lifecycle validation.

**Changes:** Documentation only; no runtime changes or rebuild.

**Build environment:** Same tested and installed CamSure 0.1.0 artifact and OBS
32.2.2 environment recorded above.

**Manual tests:** After the primary test passed, the user confirmed "already done"
in response to the remaining checks: duplicate/edit isolation, rename, hide/show,
scene switching, and a 10-minute four-source run with repeated deletion/recreation
while watching for crashes or steadily increasing memory. Recorded as user-confirmed
acceptance, not an agent-observed test or an instrumented memory measurement.

**Four-source test result:** PASS, combining the native libobs/D3D11 probe with
the user's primary and extended frontend validation.

**Observed issues / regressions:** None reported in these checks. No numerical
memory/FPS measurements were provided; no general leak-free or performance claim
is made beyond this diagnostic-source acceptance.

**Architecture/decision impacts:** None. Per-instance ownership remains the
foundation for future independent sessions.

**Next recommended slice:** Phase 2 — Android Camera Capability Profiler.
At the time of this Phase 1 acceptance entry, Phase 2 had not started. Phase 1
tests need not be repeated unless a relevant change or regression warrants it.

## 2026-09-27 — Phase 2 Android Profiler Implementation

**Date:** 2026-09-27 (Asia/Manila).

**Slice:** Phase 2 — Android Camera Capability Profiler.

**Status:** PASS WITH LIMITATIONS for implementation/build/lint and one tablet
scan/export. The Phase 2 exit gate is still OPEN pending a second physical
device report and cross-device comparison.

**Goal:** Implement a local Android app that reports Camera2 and H.264/HEVC
encoder metadata without opening a camera or running an encoder.

**Changes:** Added a Kotlin Android app with permission-on-scan UI, bounded
Camera2 and MediaCodec metadata collectors, typed status-bearing capability
fields, a single background scan session, rotation-safe Activity attachment,
versioned JSON export through the system document picker, and a minimal report
display. Added the Phase 2 architecture/decision/testing documentation, app
build guide, and a schema guide in the Android project. The camera and encoder
inventories remain separate and the report explicitly says capture/encoding
were not runtime-tested. The native OBS diagnostic source was not changed.

**Build environment:** Windows PowerShell; Microsoft OpenJDK 17.0.16.8; Android
SDK Platform 36; Build Tools 36.0.0; Android Gradle Plugin 8.13.2; Kotlin
Gradle plugin 2.2.20; Gradle Wrapper 8.14.5 with verified distribution SHA-256
`6f74b601422d6d6fc4e1f9a1ab6522f642c2fdcbc15ae33ebd30ba3d7198e854`; min SDK
26, compile/target SDK 36.

**Devices tested:** One user-tested Android tablet, Samsung SM-X115, Android 16
(API 36), app 1.0.0. This evidence is user-supplied via the exported report;
the agent did not operate the tablet directly.

**Automated checks:** `:app:assembleDebug` PASS and `:app:lintDebug` PASS with
`No issues found.` on Gradle 8.14.5. The resulting debug APK is
`apps/android/app/build/outputs/apk/debug/app-debug.apk` (1,018,537 bytes),
SHA-256 `154E0BE93BC42B6053C230EA41B1C1990A40C7BA4125A6EEDEABC3653C87AC6A`.
No unit/instrumentation test task was run.

**Manual tests:** The report artifact confirms a metadata scan completed and
JSON export succeeded on the tablet. No separate observations were supplied for
launch permission timing, denied/retry behavior, rescan, or rotation during a
scan; those checks remain unverified.

**Exported report results:** Parsed `docs/evidence/2026-09-27-samsung-sm-x115-capabilities.json`
(schema 1.0.0, collected `2026-09-27T05:15:18.338324Z`, 184,968 bytes,
SHA-256 `426FAEF002C27C97A41C135C34E20BF6CC9A974293A9A12DBB6202C27DDA5D43`).
It contains two advertised camera profiles and seven H.264/HEVC encoder entries;
top-level and per-camera/encoder collection issue lists are empty. The report
contains no serial number, account data, or persistent device identifier.

Rear camera `0` and front camera `1` both report hardware level 3 and manual
sensor capability. Neither advertises logical/physical camera IDs. The rear
profile lists 1080p and 720p in PRIVATE and YUV_420_888 outputs; the front lists
720p but no 1080p in those formats. Both advertise AE ranges only up to 30 FPS,
no constrained high-speed modes, and no dynamic-range profile values. Reported
manual sensor ranges are ISO 100–1600 rear / 100–800 front, exposure time
100,000–400,000,000 ns on both, and exposure compensation −2.0 to +2.0 EV in
0.1 EV steps.

The report lists MediaTek hardware H.264 and HEVC encoders (including aliases).
Their metadata point queries report 720p30 and 1080p30 supported and 1080p60
unsupported. Software encoder entries are also present. These are advertised
constraints only; no camera capture, encode, or end-to-end pairing was tested.

**Cross-device comparison:** Not run; only one physical-device report is
available. The Phase 2 exit gate remains open.

**Observed issues:** No build, Android Lint, or collection issues were reported.
The tablet's advertised metadata includes no dynamic-range profiles or
constrained high-speed modes and no 1080p60 point support on the listed hardware
encoders. This is a capability result for this tablet, not a profiler failure.
Runtime capture/encoding behavior and OEM metadata quirks remain unverified.

**Regressions:** None known. Existing Phase 1 OBS files and native validation
were not modified or rerun.

**Architecture/decision impacts:** D-020 records the metadata-only Android
profiler boundary. Q-003 (future capture engine choice) remains open; Q-015
tracks the outstanding physical-device comparison.

**At the time of this implementation entry:** The multi-device comparison was
still open. See the following Phase 2 acceptance update for the later reports.

## 2026-09-27 — Phase 2 Multi-device Metadata Comparison

**Date:** 2026-09-27 (Asia/Manila).

**Slice:** Phase 2 — compare exported profiler reports from two Android devices.

**Status:** PASS WITH LIMITATIONS. The Phase 2 export-and-compare exit gate is
met using two user-supplied device reports. This does not validate runtime
capture/encoding or unreported permission, retry, rescan, and rotation flows.

**Goal:** Confirm the profiler exports useful device-specific capability data
and compare camera/encoder metadata across distinct devices.

**Changes:** Preserved the Xiaomi report under `docs/evidence/` and updated this
record, the test procedure, Phase 2 roadmap acceptance, and Q-015. No application
source changed in this comparison update.

**Build environment:** No build was run for this evidence-only update. The prior
Phase 2 `assembleDebug` and `lintDebug` pass remains the implementation build
evidence.

**Devices tested:** User-supplied reports from Samsung SM-X115 and Xiaomi
2406APNFAG, both reporting Android 16/API 36 and app 1.0.0. The report artifacts
are user-run evidence; the agent did not operate either device directly.

**Automated checks:** Both files parse as schema 1.0.0. Samsung report SHA-256:
`426FAEF002C27C97A41C135C34E20BF6CC9A974293A9A12DBB6202C27DDA5D43`.
Xiaomi report SHA-256:
`12AEF5230BD809FECBA96F6D77C971AC67CFC15E0ABE3B3A7443CA47D6BCEA91`.
Each report has two camera profiles, seven encoder entries, and zero collection
issues at the top level and in its camera/encoder profiles.

**Manual tests:** A completed scan and JSON export are evidenced for each
device. The reports do not establish that launch permission timing,
denial/retry, rescanning, or rotation during a scan was tested.

**Exported report results:** Both devices report back and front level-3 cameras
and manual sensor capability. Samsung reports no logical/physical camera
metadata, no constrained high-speed modes, and no dynamic-range profile values.
Its rear video-relevant outputs include 720p and 1080p; its front outputs include
720p but not 1080p. Xiaomi reports a logical rear camera with physical IDs 3 and
6, two constrained high-speed sizes per camera, and advertised dynamic-range
profiles (including standard, HLG10, HDR10, and HDR10+). Both have 30 FPS as the
maximum listed AE range and use the same API level, so this comparison does not
exercise API-version differences.

Both reports list MediaTek hardware H.264/HEVC encoders and software entries.
The Samsung hardware encoder point checks report 720p30 and 1080p30 supported;
the Xiaomi checks report 720p30 supported but 1080p30 unsupported. Both report
1080p60 unsupported. Xiaomi reports 16x16 encoder alignment, so the exact
1920x1080 point fails the height alignment requirement (1080 is not divisible
by 16); Samsung reports 2x2 alignment. The broad width/height ranges do not
override alignment. Camera stream sizes and encoder point checks remain
independent metadata; no compatible camera/encoder pair was run.

**Cross-device comparison:** PASS for the Phase 2 metadata gate. The distinct
manufacturer/model reports show meaningful differences in logical/physical
cameras, stream formats, high-speed/dynamic-range metadata, and 1080p30 encoder
constraints. API-level comparison remains open because both devices report API
36.

**Observed issues:** No profiler collection issues are present in either report.
Xiaomi's camera profiles advertise 1080p output sizes while its encoder
1080p30 point checks are unsupported. The reported 16x16 encoder alignment
explains the exact-size rejection because 1080 is not aligned to 16; Xiaomi's
camera can still advertise a 1080p output. This confirms that camera and encoder
metadata must not be combined into a runtime support claim. This is an advertised
constraint finding, not a runtime failure.

**Regressions:** None. No application source changed.

**Architecture/decision impacts:** Q-015 is resolved for the two-device
metadata comparison. Q-003 (future capture-engine choice) remains open. Runtime
camera/encoder compatibility remains for Phase 3.

**Next recommended slice:** Follow [the Phase 3 handoff](PHASE_3_HANDOFF.md):
exercise a rear-camera 1080p30 H.264 path on the Samsung SM-X115, whose report
advertises that camera size and encoder point check. Treat it as a candidate
until actual session configuration and encoding are verified; use Xiaomi
720p30 as another metadata-supported baseline.

## 2026-09-27 — Phase 3 Direct Camera2-to-Encoder Experiment

**Date:** 2026-09-27 (Asia/Manila).

**Slice:** Phase 3 — one camera to a hardware H.264 encoder.

**Status:** Direct Camera2-to-hardware-encoder baselines PASS WITH LIMITATIONS.
The Samsung SM-X115 1080p30 baseline has two completed runs, and the Xiaomi
2406APNFAG 720p30 baseline has three. Phase 3 follow-up investigations remain
open for Xiaomi aligned 1080p and independent opens of physical camera IDs.

**Goal:** Create a controlled Camera2 repeating capture path into a hardware
MediaCodec input Surface, with instrumentation that distinguishes advertised
metadata from measured camera/encoder behavior.

**Changes:**

- Added permission-gated Camera2 route discovery for logical and standalone
  camera IDs, plus physical output routes where the platform reports them.
- Added exact direct PRIVATE-output/H.264 hardware encoder mode matching at
  30 fps, selecting the largest exact mode up to 1920×1080 for the chosen route.
  Hardware codec aliases and software-only entries are excluded.
- Added a five-minute Camera2 repeating capture to the encoder input Surface,
  with manual stop, foreground lifecycle stop, and screen-awake behavior.
- Added live telemetry and versioned local JSON export for sensor/encoded
  timestamps, cadence, keyframes, drop estimates, capture failures, codec
  output format/crop/profile/level, bitrate, EOS, CPU, thermal, and battery.
- Preserved the Phase 2 scan/export workflow. The OBS plugin, transport, and
  unrelated app behavior were not changed.

**Build environment:** Windows PowerShell, JDK 17, Android SDK Platform 36,
Build Tools 36.0.0, AGP 8.13.2, Kotlin 2.2.20, and the cached Gradle 8.14.5
distribution. The Gradle wrapper could not download in the restricted shell;
the same checksum-pinned cached Gradle distribution was invoked directly.

**Host checks:** The debug APK assemble and Android Lint tasks passed. No unit
or instrumentation tests were added or run.

**Build artifact:** apps/android/app/build/outputs/apk/debug/app-debug.apk,
1,129,847 bytes, SHA-256
EFC422C622A97769650DE20C832A533E6E2E4D9D495AA4A0427C4CF79CC9FD84. This
build includes `measurements.endOfStreamSeen` in the runtime JSON export.

**Physical-device tests:** The user supplied two Samsung SM-X115 (Samsung A9)
rear 1920×1080@30 H.264 reports, three Xiaomi 2406APNFAG (Xiaomi 14T) logical
rear 1280×720@30 H.264 reports, and one run for each Xiaomi logical-camera
physical output ID 3 and 6 at 1280×720@30. All seven report completed
five-minute Camera2-to-MediaCodec Surface runs on Android 16/API 36, app 1.0.0.
The artifacts are recorded in `docs/evidence/`; these are user-supplied device
reports, not independently operated sessions.

**Runtime results:** Samsung configured hardware `c2.mtk.avc.encoder` at exact
1920×1080 with a full-frame crop in both runs. Capture/encoded rates were
30.0036/30.0036 and 30.0003/30.0003 FPS; measured bitrates were 7.989 and
7.990 Mbps. Run 1 reported zero drop estimates; run 2 reported one capture and
one encoded dropped-frame estimate. Both reported zero capture failures and
zero non-monotonic timestamps. The second run explicitly recorded
`endOfStreamSeen: true`.

The three Xiaomi reports configured the same hardware encoder at exact
1280×720 with a full-frame crop. Capture/encoded rates were 30.0099, 30.0078,
and 30.0044 FPS; measured bitrate stayed near 3.625 Mbps. The first two runs
reported zero drop estimates; run 3 reported one capture and one encoded
dropped-frame estimate. All three reported zero capture failures and zero
non-monotonic timestamps. Run 3 explicitly recorded `endOfStreamSeen: true`.
Thermal state remained `none` in the Xiaomi runs with EOS evidence and `light`
across the Samsung runs. The Xiaomi reports continue to state that exact direct
1080p is rejected by 16×16 encoder alignment.

The Xiaomi physical output 3 and 6 reports each selected `Camera 0 · physical
output N` through `logical_camera_physical_output`; neither opened camera ID 3
or 6 as an independent camera. Both configured hardware `c2.mtk.avc.encoder`
at 1280×720 with a full-frame crop. Output 3 reported 30.0082 capture/encoded
FPS and output 6 reported 30.0068 capture/encoded FPS. Both had 300 keyframes,
zero estimated drops, zero capture failures, monotonic timestamps, and
`endOfStreamSeen: true`. Their measured bitrates were 3.624 and 3.625 Mbps.
Thermal status stayed `none` during both runs.

**Evidence limitation:** The initial three exports did not serialize
`measurements.endOfStreamSeen`. The exporter was fixed, and the follow-up
Samsung, Xiaomi logical-baseline, and Xiaomi physical-output reports all
contain `endOfStreamSeen: true`; the user confirmed the two follow-up baseline
runs used the newly installed APK with this exporter fix. The JSON app version
remains 1.0.0. The original reports are preserved unchanged. The app-reported
path declares direct
Camera2-to-encoder Surface output with app queue depth zero; the experiment
does not save a bitstream, so encoded-file playback and visual quality are not
established. No logcat was supplied.

**Mode-specific evidence boundary:** Repeatable direct 1080p30 operation is
demonstrated on Samsung, and direct 720p30 operation is demonstrated on the
Xiaomi logical rear route and physical output IDs 3 and 6. Independent opens of
IDs 3 and 6 have not been tested. Xiaomi 1920×1088 padding, a visible 1080-line
crop, or another GPU path is not implemented or tested.

**Observed issues:** The latest Samsung and Xiaomi logical-baseline runs each
report one estimated gap in both capture and encoded timelines. The physical
output 3 and 6 runs report zero estimated gaps. All have approximately 30 FPS
cadence and no capture failures. The estimates are reported separately and do
not establish the number of unique lost frames. The public API path does not
expose GPU load or the encoder's internal queue depth. Process CPU is sampled
at one-second intervals. Timestamp streams remain separate because their
clock bases have not been qualified.

**Regressions:** No setup/configuration errors or capture failures appear in
the supplied runtime artifacts. Encoded bitstream playback and visual quality
were not tested.

**Architecture/decision impacts:** Multi-device reports now demonstrate the
direct Camera2 baseline on both devices, but do not compare CameraX or Camera2
interop; Q-003 remains open for that architecture decision. Phase 4 transport
and later slices remain unstarted.

**Next recommended slice:** Begin the Phase 4 LAN transport prototype with one
of the tested direct baseline modes. Preserve encoded timestamps and keyframe
metadata, keep queues bounded, and make loss observable. Xiaomi aligned 1080p
and independent physical-camera opens remain separate follow-ups.

## 2026-09-27 — Phase 4 Fixed-Endpoint RTP/H.264 Prototype (initial report)

**Status:** IN PROGRESS. Android Kotlin compilation and the Windows receiver
project build pass. Physical LAN acceptance remains unverified.

**Goal:** Add a nonblocking compressed access-unit seam to the existing
Camera2-to-MediaCodec session and feed one stream to a fixed IPv4 RTP/H.264
Windows counter receiver.

**Changes:** Added a MediaCodec output sink that honors offset/size, codec
configuration buffers, output-format CSD, partial-frame flags, PTS, and
keyframe flags. It copies compressed bytes into pooled storage, caps a complete
access unit at 2 MiB, and enqueues complete units without socket work on the
camera/encoder handler. The sender queue is capped at 512 KiB, 24 units, and
500 ms; overflow/age drops flush complete queued units and wait for a keyframe.
The RTP worker emits H.264 single-NAL/FU-A packets to a fixed IPv4 address on
UDP 5004, maps source PTS to the 90 kHz RTP clock, carries exact PTS and flags
in documented RTP header extensions, and prepends cached SPS/PPS on keyframes.
Keyframe recovery also recognizes IDR NALs when the codec keyframe flag is
absent. The Android UI leaves transport optional and runs ten minutes when a
receiver address is entered. Added a standalone Windows receiver with a 2 MiB /
500 ms bounded access-unit reassembly buffer and live packet/AU/timestamp
counters. Updated architecture, build/use, and Phase 4 test documentation.
Q-001, Q-002, and Q-007 remain open; this is not a permanent protocol decision.

**Build checks:** `:app:compileDebugKotlin` passed with Gradle 8.14.5, Android
SDK Platform 36, AGP 8.13.2, and Kotlin 2.2.20. The full APK assemble and
Android Lint were not run for this slice. The actual
`CamSure.RtpReceiver.csproj` project built with .NET 10, zero warnings, and zero
errors using an empty NuGet source; it has no external package dependencies.
No automated tests were added or run.

**Physical LAN evidence:** None. No Samsung or Xiaomi run has used the sender,
and no Windows packet was received. Source counters do not establish delivery.
The local discovery step, interruption/recovery observations, measured sender
and receiver high-water marks, and queue-age trend remain open.

**Regressions:** No device runtime check was performed, so runtime regressions
remain unassessed. The capture-only path is still configured without an
access-unit sink when no receiver address is set.

**Next recommended slice:** Run the fixed-address Samsung 1080p30 test with the
Windows receiver and record phone/receiver evidence. Add local discovery only
after fixed-address delivery and counters are verified. Do not close Phase 4
or Q-001 from source inspection/build evidence alone.

## 2026-09-28 — Phase 4 Fixed-Address Evidence and Q-007 Discovery

**Status:** PASS WITH LIMITATIONS for the user-supplied fixed-address run.
Q-007 implementation is present, but its Android LAN acceptance remains open.
The overall Phase 4 exit gate and Q-001 remain open.

**Goal:** Preserve the verified Samsung/Windows RTP run, correct the exported
full-run last encoded PTS summary, and add local Windows DNS-SD advertisement
and Android NSD discovery/resolution without changing the RTP media path.

**Changes:**

- Added a Windows IPv4 mDNS/DNS-SD advertiser for
  `_camsure-rtp._udp.local.`. It advertises the actual receiver port, responds
  to browse/resolve queries, refreshes interface records, and sends a goodbye
  when stopped. Advertisement failure leaves fixed-address RTP available.
- Added Android NSD discovery/resolution and a receiver selector. It shows the
  resolved IPv4 address and port, tracks service loss/reappearance while
  foregrounded, uses the multicast lock where needed, and stops discovery with
  the Activity. Manual IPv4 entry remains as fallback.
- Updated the Phase 3/4 exporter to use full-run capture/encoded timestamp
  counters instead of the bounded 10,000-sample arrays for last-value summaries.
- Added the supplied Android JSON and paired Windows log under `docs/evidence/`.
  The preserved JSON copy changes only `encodedLastPresentationTimeUs` to the
  full-run transport counter value, 66,518,352,971; the capped sample tail
  remains 66,251,818,420.
- Updated `docs/TESTING.md`, Android usage notes, and Windows receiver notes with
  the paired run, discovery workflow, firewall requirements, and open reconnect
  and loss/recovery checks.

**Build and host checks:** `:app:compileDebugKotlin :app:lintDebug` and
`:app:assembleDebug` passed with Android SDK Platform 36. The resulting
`app-debug.apk` is 1,084,867 bytes (SHA-256
`6E64F78EF36B81EFDB1BB1B664F44512B79C07F2175D04127CED28749EE182DB`). The
Windows receiver project built with .NET 10 with zero warnings and errors. The
receiver started on UDP 5006 and logged the DNS-SD service and Ethernet address
`192.168.0.146`. An earlier host-only UDP 5353 capture saw no packet. The user
then supplied a live Android LAN result: the app reported “receiver detected,”
and the receiver logged three browse queries from `192.168.0.233:5353`,
answering each with one record plus three additional records. This confirms live
browse/advertiser response. The full user-supplied [discovery receiver log](evidence/2026-09-28-camsure-dnssd-discovery-receiver.log)
and [live-run receiver log](evidence/2026-09-28-camsure-phase4-receiver-live-run-partial.log)
are preserved, along with a transcribed [console excerpt](evidence/2026-09-28-camsure-dnssd-discovery-console-excerpt.txt).
The discovery-only log stays at zero RTP through 3:54. The later log receives
RTP by t=5:18 and at t=6:40 reports 34,356 packets, 2,463 complete AUs, SSRC
1748780090, zero gaps/incomplete AUs/malformed packets/PTS mismatches, and
234,545 bytes / 34 ms reassembly high-water. It has no final counters and
contains about 1:22 of media. This is enough to demonstrate the core
discovery-to-RTP behavior; the ten-minute soak is a separate acceptance gate.
The user supplied the run after being directed to select the discovered
receiver, though the receiver log itself does not encode the UI selection
source. `adb devices -l` had no device attached to the agent host, so the
Android screen was not independently inspected. No automated tests were added.

**Fixed-address measurements:** Samsung SM-X115, Android 16/API 36, rear camera
0, hardware `c2.mtk.avc.encoder`, 1920×1080@30 H.264, 600.16 seconds, destination
`192.168.0.146:5004`. Android sent 17,996 access units / 299,793 RTP packets
with SSRC 604953840 and zero send failures. Receiver evidence reports the same
SSRC, 17,996 complete AUs, 299,793 packets / 347,882,535 bytes, zero gaps,
incomplete AUs, out-of-order packets, malformed/oversized packets, PTS-map
mismatches, non-monotonic PTS, or key-flag mismatches. Sender queue high-water
was 231,729 bytes / 14 ms; receiver reassembly high-water was 231,762 bytes /
32 ms. The run reported 600 keyframes, 4.50 Mbps average bitrate, one estimated
capture and encoded drop, no capture failures, and EOS.

**Firewall and device acceptance:** Windows reports all firewall profiles on,
default inbound block / outbound allow, and local rules controlled by Group
Policy (`LocalFirewallRules: N/A`). The Android browse query reached the
receiver, proving UDP 5353 passage for this trial, though its effective
firewall profile/rule was not identified. RTP also reached UDP 5004, confirming
the media path in this trial. No firewall policy was changed by the agent.
WAN-disconnected discovery, receiver restart, and network reconnect remain
unverified; the partial counters do not close the separate ten-minute soak.
The clean fixed-address run is not an induced-loss/recovery test and does not
settle the Q-001 protocol trade-off.

**Evidence files:** Raw supplied JSON SHA-256
`AF40D17FD643D226B09A5316741872D6C369F3A104482AA1872EB5EC232FB5B1`; corrected
Android report SHA-256
`463C0164179FC83BA93CE4F9F037E2D482CDDB5AC521209A8C4116B2DC91F970`; paired
Windows console log SHA-256
`4CD3489C209478846066DFBE8E43108AA049EA08CB7A9E7203AA061DE48CF698`; DNS-SD
receiver log SHA-256
`DFCAFE6632F595727D43CCB58F5CBF09AAF1CEECFA703997165AA71E4FD95116`; partial
live-run receiver log SHA-256
`1F2DF64B1EDA1131F36BF06C939E0F0248316216E6DBAA9156852A1958E45B40`.
The original external JSON remains unchanged.

**Next recommended slice:** Test the same discovery flow with the WAN
disconnected, then restart the receiver and restore the phone's network while
discovery is active. Record firewall profile/rule and rediscovery behavior.
The current run already demonstrates the basic discovery-to-RTP path; a longer
soak can supply separate duration evidence. Run the distinct Q-001 protocol
trade-off and loss/recovery test afterward. Do not close Q-001 or the Phase 4
exit gate based on a clean short run.

## 2026-09-30 - USB Network Mode implementation

**Status:** PARTIAL; user explicitly deferred physical testing. Added explicit
Android USB selection/local bind, bounded USB queue and independent link monitor;
Windows adapter/address/peer selection, exact bind, pre-parser peer isolation,
100 ms reassembly and session/retired-SSRC handling. Reuses existing RTP/AU/pipe/
decoder/OBS; native runtime code unchanged. Manual tethering, no ADB/debugging
requirement. LAN defaults preserved. No audio/controls/multicamera added.

**Tests:** Android assemble/lint and focused subnet/queue/stall/abort/LAN-default
unit tests pass; .NET build and USB plus existing RTP self-tests pass. Shared
synthetic native pipeline passes 720p/1080p exact PTS, induced loss/restart,
132 distinct OBS GPU frames, stop-clear and idle/partial-read teardown x10.
These are host/simulated results. USB route/OBS/600 s/latency/ten cable cycles/
consumer stall/frontend lifecycle and physical LAN regression are NOT RUN.
No USB throughput, FPS, recovery or glass-to-glass values are claimed.

**Limitations/next:** Operator must confirm candidate USB hardware; polling/OEM
visibility and route need physical qualification. Complete the prepared A-H
checklist before evaluating Camera Manual Controls Foundation. See
[report](USB_NETWORK_REPORT.md) for limits, telemetry and files.

**2026-10-01 final build handoff:** Prepared APK and isolated Windows helper;
see the report for artifact hashes and final Android build/unit/lint evidence.
Physical acceptance remains deferred by the user.

## 2026-10-01 - USB receive-loop scheduling refinement

User reports drops persist with only one CamSure source. Latest receiver log
still records packet gaps; duplicated source pipes are not the entire cause.
The Xiaomi ten-minute report had zero sender queue/send drops. Receiver console
output (including Tee-Object backpressure) and adapter enumeration ran inline
with UDP reception. These are plausible local receive stalls, not proven USB
packet-loss attribution. Move console reports to one bounded latest snapshot
worker and adapter polling to a separate cancelable task that closes the socket
on link loss. Keep USB socket/reassembly/AU limits and decoder/OBS unchanged.
Build/self-tests pass, including a blocked telemetry sink with 1,000 publications
and one pending snapshot. Physical retest is required; this is not a fixed claim.
Prepared helper: tools/windows-rtp-receiver/bin/usb-refinement/CamSure.RtpReceiver.dll.
No Android APK change is required for this refinement.
# Settings usability follow-up — 2026-10-01

Settings now groups Connection and Camera, with Wireless/USB Network radio choices,
mode-specific help and fields, labelled lens/resolution choices, automatic-save
feedback, and inline IPv4/USB-port validation. Trials and timed tests remain under
Diagnostics. Active-session locks explain how to change settings. Physical UX
acceptance remains open; no receiver/native OBS changes.

Settings follow-up source proof: assembleDebug, 13 unit tests and lintDebug passed; evidence/2026-10-01-settings-ux-build-tests.log. Physical checks remain separate and open.

## Installed package proof — 2026-10-01

Installed with OBS closed at C:/ProgramData/obs-studio/plugins/obs-camsure/.
All installed files match stage; evidence/2026-10-01-obs-connection-install-hashes.txt.
Native DLL SHA256: 68E06847E6940D137B2CFBE3719BE719F96126648063540C5A04744F7AC3DEF3.
Receiver DLL SHA256: 12AB2D1A1C8FFD19A6ACE5CC8CBB842C7C40999F82EA30ABDC936F7CDB1C7409.
Prior package backup: plugins/obs-camsure/build_vs2026/install-backups/20261001-connection-setup/.
The actual installed DLL/data package passed the managed libobs source probe:
evidence/2026-10-01-obs-installed-managed-source-tests.log. No receiver process
remained after tests. .NET 10.0.5 x64 runtime is installed. OBS frontend/physical
phone acceptance remains OPEN; no scene collection/profile was changed.

## 2026-10-01 — Compact camera overlay and expandable tools

Camera screen status no longer exposes receiver IP or raw connection setup details.
It retains Start/Stop and a transparent, accessible tools icon. Tap the icon to
reveal Settings; tap again or press Back to collapse. Opening Settings collapses
tools and preserves the stream. Connection/address fields and actionable errors
remain on Settings. Streaming status says to check OBS, preserving the distinction
between sender activity and PC reception. Tools currently contains Settings only;
zoom, torch and camera-switch controls on Android/OBS are the next slice.

Build/device proof is recorded separately. Physical checks: expand/collapse over
bright/dark scenes, Back behavior, tools/Settings navigation during streaming,
Start/Stop, no IP on main, visible setup failures in Settings, and unchanged
accepted 720p/1080p OBS framing/smoothness. No camera/encoder/transport changes.

Compact tools APK SHA256: 3719634888E9790AFA016B6AC6F1FBEC1989AC54267C13E5F486E4AE45572DFB. assembleDebug, all 13 unit tests and lintDebug passed. Log: docs/evidence/2026-10-01-camera-tools-ui-build-tests.log. Physical UI/streaming acceptance remains OPEN.

## 2026-10-01 — Second managed OBS source startup fix

Confirmed current OBS log (2026-10-01 19-05-58.txt, errors from 19:50:18 onward):
"AU pipe unavailable (another source may own this name)". Saved CamSure Camera 2
has a separate media port (5010), but both sources lack an explicit au_pipe setting
and inherit camsure-camera-1. The decoder pipe conflict blocks the second source.

Managed Start now assigns and saves camsure-auto-<OBS source UUID> when the pipe
is inherited or already automatic. A duplicated automatic source derives its own
UUID-based pipe; a saved/restored source retains its identity. Explicit custom pipe
settings and external receiver defaults remain intact. Media ports must still be
unique on the same PC adapter; no automatic retargeting or scene-file editing.

Native build/stage and real concurrent-receiver libobs test pass: two independent
owners, separate automatic pipes, Stop/restart isolation, duplicate isolation,
save/load and cleanup. Existing explicit-pipe managed-source test passes. See
2026-10-01-obs-managed-pair-regression.log and related fix logs in docs/evidence.
This is host ownership proof; simultaneous real-phone quality/latency remains OPEN.
The corrected package is staged pending replacement with OBS closed. No commit/push.

Installed second-source fix with OBS verified closed (2026-10-01).
All package hashes match stage; native DLL SHA256:
C8268C6A1A7F95CD4F2BC5C7F0D1EED6381B82F81C270E7A558802A77DB37B81.
Proof: evidence/2026-10-01-obs-default-pipe-fix-install-hashes.txt.
Backup: plugins/obs-camsure/build_vs2026/install-backups/20261001-default-pipe-fix/.
Shared synthetic video regression passes with 157 distinct frames; explicit-pipe
managed regression remains passing. No OBS scene/profile edits. Physical retest:
start both saved sources (ports 5004 and 5010), select the matching discovered
endpoint on each phone, verify independent images and Stop/restart isolation.

2026-10-01 user follow-up: "now working!" after installing the managed pipe fix.
Record this as user-reported functional success for the second-source startup.
Phone/tablet rear resolution selections differ (phone offers 720p, tablet 1080p);
current metadata filtering and opt-in exact-1080p path remain in place. No paired
multi-phone counters, duration, latency or sustained independence measurements
were supplied; broader multicamera qualification remains open.

2026-10-01 two-source visible-drop follow-up: user supplied Xiaomi continuous LAN
720p30 preview-inclusive837.385s report. Capture/encoder approximately30.0069fps,
25119AUs/335621packets sent, zero reported capture/encode/sender drops or failures.
Matching720p OBS pipe decoded22692 and submitted16227; at least6456 latest-slot
replacements and126 recovery resets, with zero native decode errors/stale drops.
Visible smoothness acceptance FAIL/user-observed drops; source startup success
remains separate. Wi-Fi band UNCONFIRMED (user guesses2.4GHz). Missing receiver
SSRC/gap/bridge counters prevent assigning all discrepancies to packet loss.
See evidence/2026-10-01-two-camera-visible-drops-analysis.md and preserved JSON/
CamSure-only OBS excerpt. Isolate verified5GHz single-device versus two-device
runs before changing buffering or adding controls. No implementation change here.

## 2026-10-04 — Phone zoom control

Implemented; physical acceptance OPEN. Expand camera tools for zoom slider and
requested ratio. Uses selected camera advertised ratio on API30+ or crop fallback;
physical-output routes explicitly unavailable pending qualification. Live repeating
request updates coalesce without camera/encoder restart. Same-route Stop/Start
retains request; route change resets. Request rejection is visible without failing
video. JSON samples requested/reported ratio and crop. Existing dirty work preserved.
Android build/unit tests/lint passed; final telemetry rebuild recorded in
evidence/2026-10-04-zoom-build-tests.log. Physical UI/Camera2/OBS zoom and cadence
regression NOT RUN; next gate is TESTING.md phone zoom qualification.

## 2026-10-04 — OBS-side zoom installed

**Status: IMPLEMENTED and host-tested; physical acceptance OPEN.** User explicitly
authorized OBS zoom. Each CamSure source now exposes capability-derived Camera
zoom, Reset zoom and requested/submitted/reported status. Phone-initiated TCP on
the selected numeric media port is routed through a separate per-source local
duplex pipe; peer/SSRC/epoch/connection nonce isolate commands. One latest pending
value and bounded I/O keep controls separate from media. Saved scene zoom never
replays on startup/reconnect. Unsupported routes disable zoom; failures leave
video/audio running. D-028/ARCHITECTURE.md/TESTING.md document bounds and scope.

Validation PASS: fresh Android assembleDebug, 18 unit tests (including 2 shared
wire/malformed zoom tests), lintDebug (0 errors, 35 warnings); receiver self-tests
with real local TCP/IPC, ACK/rejection, wrong-session/range/NaN rejection, partial
read cleanup and reconnect without replay; actual libobs zoom slider/range/scene
initialization/ACK/two-source/destruction test; managed receiver pair startup/
Stop/restart/duplicate/save-load/cleanup; synthetic video/audio regression with
133 distinct GPU-observed frames, induced RTP loss, restart and ten idle/partial
source removals. Android first checks hit a primitive-array helper compile issue
in concurrent camera-control edits, then stale incremental test classpaths; the
final full no-cache/non-incremental build passes. No physical regression result
or response-latency measurement is claimed.

Updated receiver published, plugin staged and copied into the existing ProgramData
CamSure plugin folder while OBS was closed. Installed plugin, receiver and five
DLL dependency hashes match stage. Matched Android APK remains at
apps/android/app/build/outputs/apk/debug/app-debug.apk. Evidence: 2026-10-04-remote-
zoom-{android-build,receiver-tests,native-build,obs-test,managed-pair,av-regression,
receiver-publish,stage}.log and remote-zoom-installed-hashes.txt under evidence/.
Existing focus/exposure/audio and other dirty work preserved; no commit/push.

Next: install the matched APK, start OBS receiver/phone and qualify actual framing,
LAN/USB TCP firewall behavior, older-API crop fallback, visible cadence/audio and
two-phone isolation using TESTING.md. No firewall rule was changed, and remote
focus/exposure/dock implementation remains a separate slice.
