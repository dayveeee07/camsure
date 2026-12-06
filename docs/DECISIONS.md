# DECISIONS.md

## D-050 — Slice 4: Generic 4K, HEVC (H.265) End-to-End, Opt-In 10-bit HLG HDR & Wired Ethernet Priority (2026-12-07)

- **Context:** Multi-camera and 4K productions benefit from HEVC bitrate efficiency, direct `3840×2160` discovery without a hidden Diagnostics gate, optional 10-bit HLG capture on HDR-capable Android 13+ phones (`HLG10`), and deterministic wired USB-C/PoE Ethernet routing when Wi-Fi is also active on the phone, while preserving 100% compatibility with legacy H.264/8-bit devices (e.g., Galaxy A53).
- **Decision:**
  - **RTP Payload Type & RFC 7798 HEVC Transport:** Keep `PT = 96` (`H.264`, RFC 6184) unchanged; add `PT = 97` (`HEVC`, RFC 7798 single NAL `0..47`, `AP = 48`, `FU = 49`) on the same 90 kHz clock and `0xBEDE` extensions. Parameter sets `VPS(32)+SPS(33)+PPS(34)` are cached and prepended on IRAP (`16..21`) keyframes. Raise max access unit ceiling from `2 MiB` to `4 MiB` across Android (`6 MiB` UHD sender queue), Windows receiver/IPC (`8 MiB` pipe queue, header `flags` bit 2 = `HEVC`), Windows plugin, and macOS receiver (`4 MiB`).
  - **DNS-SD Video Capability & Backward Fallback:** Keep `protocol=rtp-h264` and add `video=hevc,h264` to Windows (`DnsSdReceiverAdvertisement.cs`) and macOS (`macos-camera.cpp`) service TXT records. Android checks both phone encoder capabilities and `supportsHevc`, falling back cleanly to `H.264` (`SDR`) for legacy receivers.
  - **Generic 4K & Codec/Bitrate Selection:** Discover `3840×2160` generically alongside `1080p`/`720p` in main camera settings (using exact or aligned encoder surface dimensions without device-specific hardcoding) and default unset selections to `1920×1080` when available. Add `Video codec` (`Auto` = H.264 up to 1080p / HEVC for 4K or HDR, `H.264`, `HEVC`), `20/28/35 Mbps` 4K bitrate presets, and `0.70×` Auto bitrate scaling for HEVC (keeping H.264 scaling intact).
  - **Opt-In 10-bit HLG HDR (`HLG10`):** Probe `CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES` on API 33+ for `HLG10` with concurrent `STANDARD` preview constraint support plus `HEVCProfileMain10`. Configure `MediaFormat` (`BT.2020`, `HLG`, `Limited Range`) and `OutputConfiguration.setDynamicRangeProfile(HLG10)`. Windows (`FfmpegVideoDecoder` D3D11VA `P010` / software `I010`) and macOS (`VideoToolbox` `P010`) output frames via `obs_source_output_video2()` + `video_format_get_parameters_for_format()` (`VIDEO_CS_2100_HLG`/`PQ`, `VIDEO_TRC_HLG`/`PQ`).
  - **Wired Ethernet Priority:** Rank `TRANSPORT_ETHERNET` strictly ahead of `TRANSPORT_WIFI` (`rankLanTransport`, excluding VPNs) in Android NSD route selection and LAN link monitoring so multi-homed phones prefer wired USB-C/PoE Ethernet automatically.

## D-049 — Audio-Only Companion Source (CamSure Audio Feed) (2026-12-07)

- **Context:** Multi-camera church productions often run two or more active phones across scenes where a given scene (e.g., Slides, Lyrics, or another full-screen camera) excludes one phone's video while still needing that phone's microphone audio. Re-adding the `CamSure Camera` source behind opaque layers triggers false `LIVE` tally and `PreviewIfOffAir` scene-override locks, and exposes the camera to accidental reveal.
- **Decision:** Add a companion `OBS_SOURCE_AUDIO`-only input source, **CamSure Audio Feed** (`camsure_audio_feed`), shared across Windows and macOS (`audio-feed-bus.hpp`, `audio-feed-source.hpp`, `audio-feed-source.cpp`) with no Android or receiver protocol changes:
  - **In-process per-camera audio fan-out (`AudioFeedBus`):** Windows (`AudioSession`) and macOS (`Receiver::present_audio`) publish decoded, clock-mapped mono (`AUDIO_FORMAT_FLOAT`) or planar stereo (`AUDIO_FORMAT_FLOAT_PLANAR`) audio blocks keyed by the parent `CamSure Camera` source UUID. Unsubscribed cameras take a zero-allocation fast path.
  - **Strict `OBS_SOURCE_AUDIO`-only lifecycle & tally isolation:** `camsure_audio_feed` registers with `output_flags = OBS_SOURCE_AUDIO` (`OBS_ICON_TYPE_AUDIO_INPUT`) and zero canvas footprint. It is ignored by `camera-dock.cpp` tally/override enumerations (`camera_source_id` only), so using a phone's Audio Feed in a scene never marks its camera `LIVE` on Program.
  - **Self-healing status & mixer hygiene:** Properties enumerate live `camsure_camera` sources by `role_name` + OBS name, preserve missing UUID selections, report live audio/mic-off/removed status, offer an **Enable microphone on selected camera** shortcut, and remind operators to mute the parent camera in the OBS Audio Mixer if both sources appear in the same scene.

## D-048 — Multi-Scene Overrides & Smooth Servo Zoom (Slice 3) (2026-12-07)

- **Context:** Reusing one CamSure phone across multiple OBS scenes previously left zoom, mic, exposure, white balance, focus, screen saver, and torch static across scene switches unless adjusted manually on air, and discrete zoom steps jumped abruptly when changing framing.
- **Decision:** Add partial, scene-collection-scoped overrides and on-device logarithmic smooth servo zoom across Android, Windows, and macOS:
  - **On-device Smooth Servo Zoom (`zoom_smooth`):** Android advertises `czsm=1` in `CSC2` control manifests (`ControlProtocolV2.kt`) and handles `zoom_smooth=<target>|<durationMs>` (`ZoomRamp.kt`, `CameraToEncoderExperiment.kt`) using a 60 Hz (`16 ms`) Camera2 handler ramp with smoothstep-eased logarithmic zoom interpolation (`0..10,000 ms`) that retargets seamlessly mid-motion and yields immediately to manual slider drags (`setZoom` / `applyRemoteZoom`). Legacy phones without `czsm=1` fall back automatically to normal zoom.
  - **Multi-command FIFO drain (`ZoomControl`):** Windows `ZoomControl.cs` and `zoom-control.cpp` retain up to 16 queued `CSC2` commands (`1500 ms` expiry, coalescing matching command names for slider hygiene) and drain queued scene-override bursts without the 20–100 ms idle poll sleep between back-to-back commands.
  - **Multi-Scene Override Rules (`scene-overrides.hpp`, `camera-dock.cpp`):** Operators save partial per-`(camera_uuid, scene_uuid)` rules via the Dock's **Scene Overrides** dialog (**Capture Current Look**, checkboxes for Zoom + Speed, Mic On/Off, Exposure, WB/Kelvin, Focus, Screen Saver, Torch; lens switching stays excluded to avoid stream restarts per `D-029`). Each rule selects **On scene switch (Program)** or **Preload in Preview (if camera off air)**; Preview preloading enforces a hard On-Air interlock (`tally != Program`) and deduplicates by `(scene_uuid, session_nonce)` so Preview-applied looks do not double-fire when cutting to Program. Rules persist in the OBS scene collection via `obs_frontend_add_save_callback` (`camsure_scene_overrides`), paired with a persisted **Overrides: On / Paused** master toggle in the overview header and speed presets (`Instant`, `Fast 0.4s`, `Smooth 1.2s`, `Slow 2.5s`) under each camera's zoom bar.

## D-047 — Multi-Cam OBS Dock Overhaul & Optional Live Role Naming (Slice 2) (2026-12-06)

- **Context:** Multi-camera church productions need at-a-glance visibility into all connected phones, optional human-friendly camera role names (e.g., `Pulpit`, `Choir`, `Stage Wide`) without breaking the existing automatic connection/slot naming derived from OBS source names, quick OBS parameter toggles directly in the dock, and compact density for smaller screens.
- **Decision:** Keep blank `role_name` auto-assigned from the live OBS source name (`effective_camera_label`) and add a unified multi-camera overview across Windows and macOS (`camera-dock-model.hpp`, `camera-dock.hpp`, `camera-dock.cpp`):
  - **Optional live `role_name`:** Persisted OBS string setting `role_name` (up to 48 UTF-8 bytes, whitespace/control-char normalized via `sanitize_role_name`). Blank restores the auto-assigned OBS source name; non-empty overrides the Dock row header, **Identify** label, next-start Windows slot advertisement, and live macOS Bonjour TXT advertisement without resetting an active Windows video/receiver session.
  - **Pinned Multi-Cam Fleet Overview:** Displays aggregate counts (`X Cameras · Y Live · Z ON AIR · W PVW`), a combined thermal/battery/urgent-reply alert pill, persisted **Compact/Full** density toggle, persisted **Sort (`Tally first` vs `Name A–Z`)**, and **Fleet** batch actions (`Identify all live`, `All Dim`, `All Black`, `All Screen Normal`, `Stand by all`).
  - **Live Parameter Chips & Quick Controls:** Each camera card shows compact transport, resolution/FPS/bitrate/decoder backend (`4K`/`1440p`/`1080p`/`720p`, `D3D11VA`/`Software`/`VideoToolbox`), active lens, color-coded battery/thermal, and drop chips, plus inline **Role**, **Mic On/Off** hot-toggle, **Latency Profile** selector (editable when idle on Windows, live on macOS), **Identify**, **Dim**, **Send cue**, and **Start/Stop** receiver controls alongside the capability-gated Controls drawer.

## D-046 — Wireless connection resilience, adaptive bitrate, latency profiles, and Opus + FEC audio (Slice 1) (2026-12-06)

- **Context:** While `D-045` hardened `CSAP` PCM audio resilience, wireless video still sent unpaced IDR/slice bursts over UDP without selective retransmission (`CSKF` forced expensive IDR drops on single reordered/lost packets), encoder bitrate remained static on congested Wi-Fi, uncompressed `96 kB/s` `CSAP` PCM lacked in-packet redundancy, and operators had no latency/stability trade-off preset.
- **Decision:** Introduce Slice 1 wireless video and audio improvements while keeping backward compatibility with legacy (`CSZ1` / `CSKF` / `CSAP` / USB) peers:
  - **Video pacing, DSCP & larger socket buffers:** Enable Wi-Fi packet burst pacing (`UsbPacketPacer`: `12` packets for 720p/1080p, `24` for UHD), `512 KiB` (`1 MiB` UHD) `SO_SNDBUF`, and DSCP CS4 (`0x80` / WMM Video) on Android `RtpH264Sender`; raise LAN receiver `SO_RCVBUF` to `2 MiB` on Windows (`Program.cs`) and macOS (`macos-camera.cpp`).
  - **Bounded RTP reorder & `CSNK` v1 selective NACK before `CSKF`:** Windows (`RtpReorderBuffer.cs` + `NackFeedback.cs`) and macOS (`RtpReorderBuffer` + `CSNK` in `wireless-video.*`) send an initial `CSNK` v1 24-byte LE greeting/telemetry datagram (loss permille + RFC 3550 jitter us) and request selective retransmission for gaps aged >= 2 ms before timing out to `CSKF` IDR fallback. Android `RtpH264Sender` maintains a 256-slot zero-allocation `RtpRetransmissionBuffer` (8 ms cooldown, 150 ms expiry) drained exclusively on `sendLoop` (between bursts and every 8 FU-A fragments) to avoid concurrent `DatagramSocket.send` races.
  - **Live Adaptive Bitrate (`AdaptiveBitrateController`):** When `CSNK` feedback shows congestion (NACK bursts, packet loss, or high jitter), `CameraToEncoderExperiment` lowers target bitrate dynamically via `MediaCodec.PARAMETER_KEY_VIDEO_BITRATE` between active floor/ceiling bounds, stepping back up conservatively on sustained clean windows. Controlled via the persisted **Adaptive bitrate (Wi-Fi)** setting on Android (`MainActivity`).
  - **Operator `latency_profile` selector:** Windows (`plugin-main.cpp`, `receiver-process.*`, `audio-session.*`, `LatencyProfile.cs`) and macOS (`macos-camera.cpp`, `wireless-video.*`, `wireless-audio.*`) expose **Wireless latency profile** (`ultra-low`: 8 ms video / 30 ms audio; `balanced`: 22 ms video / 60 ms audio [default]; `stable`: 45 ms video / 100 ms audio).
  - **`CSAO` v1 48 kHz Opus + piggybacked `N-1` FEC with automatic `CSAP` fallback:** Receivers advertise `audio=opus,pcm` in `_camsure-rtp._udp` DNS-SD/Bonjour TXT records (`DnsSdReceiverAdvertisement.cs`, `macos-camera.cpp`). On API 29+ Wi-Fi streams with an `opus`-capable peer and Opus preference selected (`Auto (Opus + PCM fallback)` or `Opus`), Android `OpusAudioEncoder` (`MediaCodec` `audio/opus`, 48 kHz, 20 ms / 960 samples, mono 64 kbps or optional stereo 96 kbps) sends 40-byte LE `CSAO` v1 packets piggybacking the previous (`N-1`) unmuted frame, clearing redundancy immediately on mute. Windows (`PcmAudioPipe.cs` -> `OpusAudioDecoder` FFmpeg `AV_CODEC_ID_OPUS` + `PlanarAudioConverter`) and macOS (`WirelessAudio::push_opus` -> `AudioToolbox` `kAudioFormatOpus` + `take_planar`) recover dropped frames transparently from redundant payloads and output mono (`SPEAKERS_MONO`) or stereo (`SPEAKERS_STEREO` / `AUDIO_FORMAT_FLOAT_PLANAR`). USB, API <29, and legacy peers continue using `CSAP` v1 uncompressed PCM automatically.

## D-045 — Wi-Fi & long-service audio resilience (`CSAP` v1 compatible) (2026-12-06)

- **Context:** Live church services on 5 GHz Wi-Fi experienced intermittent audio dropouts from tight 30 ms reorder / 100 ms age/skew bounds, uncompressed single-shot UDP packets behind H.264 video bursts, transient Android `DatagramSocket.send` exceptions terminating `MicrophoneStream` permanently, un-reanchored phone-to-PC clock drift crossing 100 ms over multi-minute services, and macOS single-datagram-per-poll socket contention with synchronous VideoToolbox decoding.
- **Decision:** Keep the `CSAP` v1 992-byte UDP wire format and `flags` (`0|1`) unchanged for full backward compatibility, and apply bounded per-transport resilience across all three endpoints:
  - **Android (`MicrophoneStream.kt`, `AudioTransportResilience.kt`):** Separate Wi-Fi vs USB `AudioTransportPolicy`: Wi-Fi uses a 24-block bounded queue, 250 ms age limit, 64 KiB `SO_SNDBUF`, DSCP EF (`0xB8` / WMM Voice) traffic class, 10 ms staggered previous-packet redundancy (cleared immediately on mute/error so muted transitions never leak prior audio), and a 5-second consecutive `IOException` send-error budget; USB preserves 100 ms age, no redundancy, and immediate stop on link/send failure. Capture runs at `THREAD_PRIORITY_URGENT_AUDIO` with a 15,360-byte `AudioRecord` buffer, and send runs at `THREAD_PRIORITY_AUDIO`.
  - **Windows Receiver (`PcmAudioPipe.cs`, `Program.cs`):** LAN/Wi-Fi uses 30-block capacity with newest-beats-oldest overflow eviction, a 60 ms reorder window, and a 250 ms max block age; `--transport usb` uses 15-block capacity, 30 ms reorder window, and 150 ms max block age.
  - **Shared `AudioConverter` & Windows OBS (`audio-converter.hpp`, `stream-clock.hpp`, `audio-session.cpp`):** Replace hard jumps into `0.0f` silence on gaps >= 15 ms with a bounded 144-sample (3 ms at 48 kHz) linear fade-out (`AudioConverter::conceal_gap`) and fade-in (`AudioConverter::arm_fade_in`). Windows `AudioSession` applies a 250 ms age/gap ceiling and 300 ms skew ceiling, using `StreamClock::reanchor_drift()` after 5 consecutive out-of-window blocks to absorb slow phone-to-PC crystal drift across multi-hour services without wiping the stream or allowing video decoder resets to shift `anchor()`.
  - **macOS OBS (`wireless-audio.*`, `macos-camera.cpp`):** Raise `SO_RCVBUF` to 1 MiB, drain up to 64 UDP datagrams per `poll()` wakeup before running synchronous VideoToolbox decoding (clearing queued frames on lease changes), expand `WirelessAudio` to 30-block capacity / 60 ms reorder / 250 ms age / 300 ms skew with `reanchor_clock()` preserving fresh queued blocks on drift >= 300 ms, and log audio duplicate/expiry/skew/concealment counters.

## D-044 — Camera tally and two-way crew cues (2026-12-06)

Use the same CamSure OBS dock on Windows and macOS to send a cue to a selected
phone. Saved shot presets are local to the OBS computer. **Next shot** asks the
camera operator to wait until off air when already on Program. **Move now**
is explicit and expires after 15 seconds. **Stand by** and **Hold shot** are
direct crew cues. A phone can reply to the current cue or send a preset update
without a cue. Replies have no effect on OBS switching.

Extend the existing CSC2 fields with camera capability, one current cue, cue
receipt and the latest phone reply. Bind cues to the current phone connection
and replies to the displayed cue ID. Reconnect starts without a pending cue.
Use the OBS final mix for **On Air**, the selected Studio Mode preview for
**Preview**, and **Off Air** when a valid tally says neither. Use **OBS Status
Unknown** when the phone loses tally updates.

## D-043 — Windows all-resolution D3D11VA hardware decode and zero-extra-copy native `NV12` submission (2026-12-01)
- **Context:** Previously `H264Decoder` only attempted `D3D11VA` above `1920x1080`, forcing CPU decode for 720p/1080p church camera feeds and executing a per-frame CPU loop converting `NV12` planes into tight `I420` vectors before calling `obs_source_output_video` (which then copied planes again into OBS). At 4 cameras simultaneously, that extra CPU decode + planar conversion wastes CPU headroom.
- **Decision:**
  - Enable `D3D11VA` (`AV_PIX_FMT_D3D11`) across all even-sized H.264 resolutions through `3840x2160` (720p, 1080p, 4K) unless `CAMSURE_FORCE_SOFTWARE` is set to a non-empty value other than `"0"` (`D-021`/`1080p` software escape hatch preserved).
  - Replace the tight `I420` `std::vector<uint8_t>` copy loop in `DecodedVideoFrame` with native `PixelFormat::NV12` / `PixelFormat::I420` plane pointers (`data[3]`, `linesize[3]`) backed by an opaque ref-counted `std::shared_ptr<const void>` owner wrapping the `av_hwframe_transfer_data` / software `AVFrame`. `VideoSession::present()` passes `VIDEO_FORMAT_NV12` (or `VIDEO_FORMAT_I420` on software fallback) straight to `obs_source_output_video`.
  - Distinguish hard GPU/readback failures (`HardwareDecodeError` -> immediate `software-fallback`) from transient Wi-Fi bitstream corruption (`consecutive_hw_errors` threshold of `3` before disabling `D3D11VA`), so a single corrupt packet recovers on the next IDR without permanently downgrading a GPU decoder to CPU.
  - Throttle periodic `[CamSure] Video` and `[CamSure] Decoder timing` OBS logs to 1 s for the first 10 s of a session and 10 s thereafter for multi-hour church stream hygiene.

## D-042 — Full capability-gated remote camera controls in OBS Dock (2026-12-01)
- **Context:** Phase C established `CSC2` v1 telemetry, tally, and identify signals, while operators still had to walk up to mounted phones during a church service to adjust focus, exposure/ISO/shutter, white balance/Kelvin, OIS/EIS, anti-flicker, torch, screen saver, or lens selection.
- **Decision:** Extend `CSC2` v1 frames (`TYPE_HELLO`, `TYPE_STATUS`, `TYPE_ACK`, and `TYPE_COMMAND` `cmd`/`val`) to carry an active-route capability manifest (`caf`, `cflock`, `cfmax`, `cevmin`/`cevmax`/`cevstep`, `caelock`, `cme`/`cisomin`..`ctmax`, `cawblock`, `cwbm`, `cois`, `ceis`, `cab`, `ctorch`, `clens`) and live control state (`flk`, `fdist`, `ev`, `ael`, `em`, `iso`, `sh`, `wbm`, `wbk`, `awbl`, `ois`, `eis`, `ab`, `torch`, `dim`, `clkey`).
- **Fail-closed capability gating & session binding:**
  - Every UI section in the shared Qt Dock (`plugins/obs-camsure/src/camera-dock.cpp`, typed via `camera-dock-types.hpp`) is populated and enabled exclusively from active-route phone capabilities, never from saved scene data (`D-028`).
  - Commands require matching live `(ssrc, session_nonce)` across the Dock, Windows receiver (`ZoomControl.cs`), macOS receiver (`macos-camera.cpp` / `control-v2.*`), and Android (`RemoteZoomClient` / `CameraToEncoderExperiment`), coalescing high-frequency slider drags (`focus_dist`, `wb_kelvin`, `ev`, `iso`, `shutter_ns`) and clamping `clens` payloads to fit the 1024-byte `CSC2` frame ceiling.
  - On Android, `ControlProtocolV2.applyRemoteControlCommand` fails closed (returns `null`) whenever the active `CameraControls` lacks the requested capability, while `screen_saver` (`0`/`1`/`2`) and `lens_switch` route safely to `ScreenSaver` and `MainActivity`.
  - macOS OBS builds can compile the shared Dock via `-DCAMSURE_MAC_ENABLE_DOCK=ON` alongside `macos-camera.cpp` `camsure::camera_dock_*` hooks.

## D-041 — Live OBS tally, identify, and phone health telemetry (`CSC2` v1) (2026-12-01)

**Status:** ACTIVE implementation; physical phone/OBS Studio Mode and Dock checks OPEN.
See D-044 for the updated tally labels and Studio Mode preview selection.

Extend per-source control with a bounded framed v1 protocol (`CSC2`, 16-byte
big-endian header + flat `key=value` UTF-8 payload <= 1024 bytes) multiplexed
on the existing TCP media port and Windows `<pipe>-zoom` duplex pipe alongside
legacy 64-byte `CSZ1` frames. Android initiates `CSC2` `HELLO` with session
nonce/SSRC and falls back automatically to `CSZ1` if a legacy receiver closes
before a `CSC2` reply; Windows OBS and receiver similarly fall back to `CSZ1`
when paired with legacy peers.

OBS publishes core `libobs` tally (`obs_source_active()` = `Program` / LIVE,
`obs_source_showing()` = `Preview`, else `Idle`) and monotonic one-shot
**Identify** pulses (`idseq` + sanitized OBS source name) without blocking the
video tick. Android renders Red/Green borders + badges in normal preview and a
low-luminance corner dot during ScreenSaver Dim/Black mode, plus a 3-second
Identify card. Android reports cached battery %, charging state, battery temp,
thermal level, FPS, bitrate, and lens label; Windows receiver appends packet
gaps and keyframe request counts for the **CamSure** OBS Dock. Intel macOS
runs the same `CSC2` protocol in-process on its source media port.

## D-040 — Stage white balance, anti-flicker, stabilization and framing guides (2026-11-30)

**Status:** ACTIVE implementation; physical sanctuary-lighting and OIS/EIS checks OPEN.

Extend Android `CameraControls` with capability-gated white balance presets
(`CONTROL_AWB_MODE`) and manual Kelvin (`2500K–8000K` via `COLOR_CORRECTION_GAINS`
only where `MANUAL_POST_PROCESSING` and color-correction keys are advertised),
anti-flicker (`CONTROL_AE_ANTIBANDING_MODE`: Auto, 50 Hz, 60 Hz, Off),
independent optical/electronic stabilization (`LENS_OPTICAL_STABILIZATION_MODE`,
`CONTROL_VIDEO_STABILIZATION_MODE`), and canonical shutter stop chips (`1/30` to
`1/500`) clamped to the active sensor and 30 fps frame period.

White balance mode resets to `AUTO` on camera route changes; anti-flicker and
OIS/EIS preferences persist in Settings and stay editable live. Display-only
`FramingOverlayView` adds rule-of-thirds, crosshair, 90% title-safe / lower-third
lyrics guides aligned to `PreviewGeometry.Frame`, and a compact live microphone
peak/clipping meter when microphone streaming is active, without modifying
Camera2/MediaCodec targets or touch handling.

## D-039 — UDP keyframe recovery (`CSKF` v1) and selectable 30 fps bitrate (2026-11-30)

**Status:** ACTIVE implementation; physical Wi-Fi drop/bitrate qualification OPEN.

Receivers (Windows `CamSure.RtpReceiver` and macOS `obs-camsure`) send a 24-byte
big-endian `CSKF` v1 UDP keyframe request back to the active RTP sender socket
on packet loss, incomplete/stale access units, or decoder recovery. Both the
receiver emission and Android `RtpH264Sender` consumption enforce a minimum
250 ms cooldown per stream to prevent keyframe storms. Android validates the
sender IP/port and SSRC before calling `MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME`.
Older clients and receivers ignore or omit `CSKF` without compatibility loss.

Android remains at 30 fps (`TARGET_FPS = 30`) and adds a persisted Settings
**Video bitrate** preset (`Auto`, `4`, `6`, `8`, `12`, `16` Mbps, clamped to the
encoder's advertised `bitrateRange`), locked while streaming. Encoder setup tries
`KEY_PRIORITY = 0` and (API 29+) `KEY_MAX_B_FRAMES = 0`, automatically falling
back to the base `MediaFormat` if an encoder rejects those hints.

## D-038 — Intel macOS Wi-Fi video (2026-11-30)

Target Ventura 13 and Intel OBS for the initial physical Wi-Fi qualification.
Use an in-process native receiver for macOS because Ventura is outside the
supported OS set for the existing Windows receiver's .NET 10 runtime. Keep the
Android wire format. Use Bonjour for slot advertisement and VideoToolbox for
H.264 output. Each source owns an independent UDP socket, lease, decoder and
latest-frame slot. Qualify one stream at 720p/30 and 1080p/30 with the existing
Android app on a phone that supports both modes.

## D-037 — Native OBS camera dock (2026-11-29)

The Windows build registers **CamSure** through the OBS frontend API.
Each row follows the OBS source UUID and displays its name, connection and
microphone status, and available zoom range. The dock refreshes while visible
and releases source references after each refresh. Zoom uses the existing
per-source control path and requires the same session nonce and SSRC the row
displayed. Source properties continue to handle connection setup and diagnostics.
The dock requires the OBS frontend and Qt build options. Source-only builds
retain the native camera source and its properties.

## D-036 — Android stream framing and preview gestures (2026-11-29)

Keep immersive Fill as the existing preview default. **Fit to stream** is a saved
display preference that fits a 16:9 stream-shaped viewport. It uses the current
TextureView surface and preview buffer, including during streaming. Camera and
encoder session ownership stays with the current route.

Pinch uses the existing zoom request path and lens range. Tap-to-focus uses one
temporary Camera2 AF region on routes that expose regional autofocus. It honors
manual focus and focus lock. Return to the route's prior autofocus behavior 1.5
seconds after a tap. The on-screen indicator denotes an autofocus request.

## D-035 — Automatic wireless reconnect and OBS frame confirmation (2026-11-29)

User authorized the recovery flow on Android and OBS. A foreground stream started
by the user can rediscover and reclaim the same PC/source identity for 20 seconds
after a wireless link failure. A retry reopens the existing capture pipeline and
uses a new stream identity. Stop, surface loss, and backgrounding cancel it.
Temporary loss of fresh frames can resolve on the current lease before restarting.
Camera/permission failures end the attempt. Manual wireless and USB retain their
existing workflows.

The managed OBS source publishes the latest submitted video epoch and time to
its own receiver through a local mapping. A feedback-capable lease renewal can
report Live only for a fresh frame in the current receiver epoch and reserved
SSRC. Older clients retain normal lease renewal and older receivers fall back
to sender-only status. OBS can restart an unexpectedly exited automatic helper
up to three times before reporting failure. Explicit Stop cancels that behavior.
This supersedes D-032's automatic wireless transport-failure and status policy.

## D-034 — Offline Windows OBS plugin setup (2026-10-25)

User authorized a double-click installer to replace manual folder copying.
Build a local Inno Setup package installing the complete native plugin/dependencies
to ProgramData/obs-studio/plugins/obs-camsure, with a private self-contained win-x64
.NET receiver and its exact runtime notices. This supersedes D-024's separately
installed .NET prerequisite only for the setup EXE; manual framework-dependent
staging remains supported. Do not change receiver, camera or transport behavior.
Require OBS/receiver shutdown before setup/update/uninstall; never kill them.
Use one stable application ID for upgrades and Windows Apps uninstall. No OBS core
DLL, profile, scene or firewall changes. Keep runtime downloads out of setup.
Unsigned development packaging and host acceptance do not close public signing,
exact corresponding-source compliance or destination-PC physical camera gates.

## D-033 — Live OBS microphone reception toggle (2026-10-24)

User authorized enabling/disabling Receive this camera's microphone while video
streams. This supersedes only D-025's pre-Start reception-setting restriction.
OBS reception is independent from Android capture/permission/input selection.
Keep the existing video/receiver/zoom owner and continuously anchored shared
StreamClock on an audio-only settings update, including a video-only startup.
Create the audio worker lazily on first enable; disable pauses its own pipe and
waits without joining on the video thread. Re-enable reconnects with fresh bounded
audio/converter state against the unchanged video clock. Full source teardown
still cancels/joins both owners. One in-flight/OBS-buffered audio tail may finish;
use the normal OBS mixer mute for an immediate output mute. No gain/mute/monitoring
reset, phone capture command, wire-format/resampler/queue change or new audio port.
Other restart-dependent settings remain locked. Physical listening/cadence and
long-run A/V qualification remain open; see AUDIO_TESTING.md.

## D-032 — Automatic wireless camera slots (2026-10-23)

User authorized automatic wireless setup: OBS source presence makes reception
ready; the phone chooses a named camera slot and presses Start. New sources
default to OBS-managed automatic LAN reception, including after save/load.
Existing explicitly unmanaged external receivers remain unmanaged. Explicit
Stop stays stopped for that source lifetime; a fresh OBS/source load starts
automatic slots again. This supersedes D-024's explicit startup and adapter/port
requirements only for automatic wireless. USB retains its existing setup.

Each source keeps its OBS UUID and independent pipe/receiver. Automatic LAN binds
wildcard IPv4 with an OS-assigned media port; DNS-SD publishes source name, PC,
UUID and up to sixteen Ethernet/Wi-Fi addresses. Phone discovery runs in the
foreground, merges by PC/source identity, probes reachable local routes, remembers
the chosen role and never silently substitutes another missing remembered slot.
Bound the automatic phone sockets to the probed Android network, including
existing optional microphone/zoom sockets, without process-wide network binding.
No IP/adapter/port entry in normal use. Advanced manual paths remain available.

A nonce-correlated 96-byte CSWS v1 handshake on the existing UDP media port
reserves one installation/token/IP/SSRC for five seconds. Renew once per second
on an independent phone worker; after three missed renewals stop the run. Stop
releases; crash expires. Reject other peers/SSRCs before the unchanged RTP/PCM
adapters. This is trusted-LAN session ownership, not authenticated pairing.
Discovery, reachability, reservation and OBS-decoded video remain distinct states.
The phone retains 'check OBS' while streaming; reservation is not decode proof.
Transport/camera failure or backgrounding still requires fresh Start. No automatic
camera restart or bitrate/codec/queue changes. Source rename preserves identity;
its advertised label refreshes on the next receiver Start/load. Physical gates
remain open; see WIRELESS_CONNECTION_TESTING.md.

## D-031 — Foreground screen saving (2026-10-07)

User authorized Normal/Dim/Black, optional idle delay and double-tap restoration.
Default Normal with idle Off; persist configuration, never persist active blackout.
Use per-window brightness, an input-blocking overlay and immersive system bars
only while streaming in the foreground camera view. Preserve the TextureView,
camera/encoder session, output quality, transport and optional audio. Double-tap,
Back, Settings, stop/failure and background restore prior window brightness/bars.
Black is an awake display, not lock-screen/background streaming. No preview
suppression, foreground service, global brightness permission or wake lock.
Battery/thermal savings and actual OBS continuity require physical measurements.


## D-030 — Local manual exposure foundation (2026-10-06)

User authorized extending the existing phone CameraControls/repeating-request path
with AUTO/MANUAL, ISO and shutter. This supersedes only D-027's manual ISO/shutter
deferral and automatic-exposure-only constraint. Require MANUAL_SENSOR, AE OFF/ON,
valid ranges and request keys; retain physical-output gating. AUTO restores AE,
EV/lock and clears sensor overrides. MANUAL neutralizes EV/lock and controls ISO,
exposure time and selected frame duration. Clamp shutter to the sensor range and
frame period for live video; keep the full sensor range observable. Route changes
reset to AUTO, same-route ownership revalidates values. No remote exposure or new
transport/protocol. Physical acceptance remains OPEN. See MANUAL_EXPOSURE_REPORT.md.

## D-029 — User-requested live lens handoff (2026-10-04)

The user authorized selecting another camera route during continuous streaming.
Preserve the selected resolution at 30 fps and reject unsupported target routes
before stopping the current owner. Release/drain before reopening, with one
intentional restart to the selected endpoint, a new SSRC and requalified optional
audio. This is a brief interruption, not seamless physical-lens switching.
Background/surface loss, explicit Stop and failure cancel pending handoff; no
retry or implicit resolution fallback. D-026's no-automatic-restart rule remains
for transport/discovery recovery; this exception is an explicit lens command.
Physical LAN/USB/OBS recovery and interruption measurements remain OPEN.


## D-027 — Phone camera controls first (2026-10-04)

User authorized camera management and explicitly chose phone controls first.
Extend existing tools/Camera2 ownership with capability-gated autofocus/focus lock,
manual focus, exposure compensation, AE/AWB locks and torch. Hide unsupported
controls; physical-output controls await per-physical request qualification.
Coalesce changes without session restart. Retain automatic exposure/FPS ownership;
manual ISO/shutter and focus-point mapping remain future qualification slices.
Requested values and camera results are distinct. AE/AWB locks and torch are
session-only. This does not close Phase 6 remote acceptance or Q-002/Q-009.
Reference: https://developer.android.com/reference/android/hardware/camera2/CaptureRequest

## D-027 — Phone camera controls first (2026-10-04)

User authorized camera management and explicitly chose phone controls first.
Extend existing tools/Camera2 ownership with capability-gated autofocus/focus lock,
manual focus, exposure compensation, AE/AWB locks and torch. Hide unsupported
controls; physical-output controls await per-physical request qualification.
Coalesce changes without session restart. Retain automatic exposure/FPS ownership;
manual ISO/shutter and focus-point mapping remain future qualification slices.
Requested values and camera results are distinct. AE/AWB locks and torch are
session-only. This does not close Phase 6 remote acceptance or Q-002/Q-009.
Reference: https://developer.android.com/reference/android/hardware/camera2/CaptureRequest

## D-026 — USB endpoint discovery without address entry (2026-10-03)

User authorized automatic setup on the existing tethered USB Network transport.
This supersedes D-022's mandatory manual endpoint entry only: explicit OBS adapter
selection, tethering enabled by the operator, subnet/ambiguity validation, bound
media sockets, peer filtering and fail-closed teardown remain required.

OBS defaults to the selected adapter's unique usable on-subnet gateway as phone
peer, rejecting overlapping adapter routes. Existing saved manual phone peers
remain manual; Advanced offers a manual override. Android broadcasts a versioned,
nonce-correlated request on candidate downstream interfaces to UDP 5003 and
accepts only a matching response with a valid media port and exclusive peer route.
Discovery is separate from RTP/audio/decoder/OBS delivery and is not authentication
or physical USB attestation. One discovered receiver selects automatically; multiple
receivers require a named choice. Media port 5003 is reserved. LAN is unchanged.
Physical/OEM/firewall qualification remains OPEN. No automatic tethering toggle,
ADB, direct USB protocol or automatic stream restart is added.


## D-025 — Optional microphone within each CamSure Camera source

**Status: implementation; physical audio/A-V qualification OPEN (2026-10-01).**

User authorized the bounded audio slice after accepting the recommendation for
one audio mixer channel within each camera source. Audio defaults off on Android
and OBS. Discover Android input capabilities and verify the actual AudioRecord
route; no implicit external-device support or fallback to another microphone.
Request RECORD_AUDIO only for explicit microphone use. Permission/route/clock
failure stops audio while preserving video. Foreground ownership is retained.

First format is 48 kHz mono signed 16-bit PCM, 480 samples/10 ms, approximately
0.77 Mbps before headers. A versioned PCM datagram shares the selected video UDP
port and carries video SSRC, exact BOOTTIME sample PTS and mute. It is a CamSure
audio adapter, not a claim of standard RTP audio interoperability. H.264 packet
and AU-pipe v1 compatibility remain unchanged. Audio has independent bounded
capture/send, jitter and local pipe ownership; no microphone network work runs
on the camera handler. USB uses the existing explicit link/peer without fallback.

Qualify camera REALTIME metadata and repeated exact sensor-to-encoder PTS matches
before audio capture. On API 33+, audio-enabled encoder outputs explicitly request
TIMESTAMP_BASE_SENSOR, avoiding Android's default MONOTONIC encoder timebase.
Older APIs retain fail-closed runtime qualification; audio support is not assumed.
Capture AudioRecord BOOTTIME timestamp/frame-position pairs;
do not timestamp samples by read completion. Native per-source shared clock anchors
to video and survives same-epoch decoder recovery. New session/IPC connection
re-anchors both tracks. Bounded linear PCM conversion corrects sample duration
against that common timeline; long-run device drift remains physically unqualified.
2026-10-04 correction: retain continuous interpolation phase, estimate slow rate
over 100-block windows and advance output timestamps by sample count. Do not
stretch each block independently from noisy adjacent PTS. Drift/slew limits are
2,000 ppm / 20 ppm per window; loss/session changes reset conversion. Host tone,
jitter and drift tests complement transport tests; physical music remains open.
OBS receives float mono via obs_source_output_audio on the same async-video source.
An OBS mixer channel is visible even with microphone reception disabled because
source capabilities are registered statically; disabled sources submit no audio.

2026-11-29 audio reorder update. The oldest eligible arrival sets the release
deadline for timestamp-ordered audio. A newly arrived predecessor inherits that
deadline. Retain the 30 ms reorder window, 10-block capacity, 100 ms age cap,
PCM packet format, and OBS timestamp mapping. Measure skipped source sequence
numbers at release, with a fresh baseline on epoch changes and pipe reconnect.

See AUDIO_TESTING.md for bounds, compatibility and physical acceptance. This
explicitly advances audio ahead of remaining roadmap qualification, without
closing the unresolved visible video-drop or sustained multicamera gates.

## D-024 — Per-source OBS ownership of the existing Windows receiver

**Status: ACTIVE implementation; physical/frontend acceptance OPEN (2026-10-01).**

Keep the existing receiver executable and transport-neutral AU/decoder boundary.
Managed reception is an opt-in source setting so existing external receiver scenes
retain their behavior. Start launches the packaged executable directly, hidden,
without a shell. Each source owns its worker, ready/stop events, restricted inherited
I/O handles and kill-on-close job; source destruction/OBS exit cleans its receiver.
Stop requests graceful teardown with a three-second forced-cleanup fallback.
No shared global camera/receiver and no automatic startup after scene load.

Persist explicit adapter/address/prefix, mode, port and USB peer in OBS settings.
Validate selection against live inventory at Start; never substitute an absent
adapter. USB retains existing subnet/peer filtering and tested 256 KiB receive
buffer; selected-link loss ends the epoch without fallback. Managed LAN advertises
only its selected bind endpoint. Bounded diagnostics and recent decoded-video
timestamps distinguish waiting from streaming; stale video alone is not proof of
network failure. Existing CLI defaults/timed tests remain compatible. A Windows
x64 .NET 10 runtime is required by this framework-dependent local package.
No remote camera controls, audio, new decoder or multicamera qualification.

2026-10-01 follow-up: after real Xiaomi 4K encode proof, the user authorized
extending shared native decode through 3840×2160 for a USB-to-OBS trial.
Normal mode defaults remain unchanged; this is not production qualification.

2026-10-01 scope clarification: the user authorized a bounded higher-resolution
camera/encoder diagnostic and capture-only trial through 4K30. Normal mode
selection and the accepted USB baseline remain unchanged. This is not approval
or qualification of 4K/HDR production delivery; D-012's delivery priority and
the native decoder's then-current 1080p bound were retained for that capture-only
step. The authorized shared 4K decoder trial above subsequently expanded the bound.

This file records decisions that should not drift silently.

## D-023 — Preview-first Android operation using the existing camera owner

**Status: ACTIVE implementation; physical acceptance OPEN (2026-10-01).**

Reuse CameraToEncoderExperiment for preview-only and camera-to-encoder sessions.
Normal streaming adds a bounded-size TextureView Surface to the same Camera2
session as the unchanged encoder target. No second camera pipeline or CPU raw
frame queue. Encoder-only Diagnostics retains the old five/ten-minute runs;
operator Start has no automatic deadline. Settings navigation is an in-activity
overlay retaining the preview Surface; restart-dependent edits stay disabled
through teardown. Backgrounding stops capture/streaming; return opens preview
but requires explicit Start. Rotation retains the session.

Save capability-validated camera/mode choices and valid endpoint selections.
Restore a USB selection only by exact interface/address/prefix/index identity;
always repeat presence/exclusive-route/bind validation. No inferred USB identity,
Wi-Fi band, automatic resolution or metadata-wide bypass. Exact 1080p remains
an explicit trial, 4K experimental. Receiver command and transport-neutral native
OBS boundary remain unchanged. UDP sender state cannot attest PC reception.

This supersedes only D-020's historical launch-permission/no-preview UI behavior;
its metadata profiler and evidence rules are retained. Physical session-combination,
orientation, lifecycle and performance qualification remains open.

Status values:

- `ACTIVE`
- `PROVISIONAL`
- `SUPERSEDED`
- `REJECTED`

---

## D-001 — Native OBS Integration

**Status:** ACTIVE

The desktop side will be a native OBS plugin/source rather than a browser source or virtual webcam.

### Reason

The project is specifically intended for OBS live production and should avoid unnecessary intermediate layers.

---

## D-002 — Multi-Camera From the Architecture Level

**Status:** ACTIVE

The system must be designed for multiple independent camera sessions from the beginning.

Initial target is up to 4 simultaneous Android phones.

### Reason

Retrofitting multi-camera support after building a singleton pipeline risks shared-state and lifecycle problems.

---

## D-003 — Local-First Transport

**Status:** ACTIVE

Video transport should work entirely on the local network.

The internet is not required.

### Reason

The target use case is local live production. Internet routing would add unnecessary latency and failure modes.

---

## D-004 — OBS PC Preferably Wired

**Status:** ACTIVE

For Wi-Fi camera operation, the recommended topology is:

```text
Phone(s) -> Wi-Fi AP -> Ethernet -> OBS PC
```

### Reason

This removes the second wireless hop and reduces contention, jitter, and packet loss.

---

## D-005 — Hardware Encoding on the Phone

**Status:** ACTIVE

The phone should hardware-encode video using Android platform codec APIs.

H.264 is the initial codec.

HEVC/HDR may be added later.

### Reason

Raw video would require excessive bandwidth and memory transfer.

---

## D-006 — Capability-Driven Camera Engine

**Status:** ACTIVE

The Android application will query the actual capabilities of each phone and physical camera.

The UI and OBS controls should adapt to what the device exposes.

### Reason

Android camera capabilities vary greatly by manufacturer, model, lens, resolution, and capture mode.

---

## D-007 — Direct Camera Control Is a Core Feature

**Status:** ACTIVE

Remote camera controls in OBS are a core requirement, not an optional afterthought.

A dedicated OBS dock is preferred for operational controls.

### Expected Controls

- lens selection
- zoom
- focus / focus point
- exposure compensation
- AE lock
- AWB lock
- manual focus when available
- ISO/shutter when available
- torch
- stabilization
- stream mode

---

## D-008 — Full OEM Camera-App Parity Is Not Assumed

**Status:** ACTIVE

The project should use as much of the hardware and Android camera pipeline as the device exposes, but must not assume access to all proprietary OEM computational-video features.

### Reason

Manufacturer camera applications may use private processing pipelines unavailable to third-party applications.

---

## D-009 — Newest Frame Beats Old Frames

**Status:** ACTIVE

For low-latency live production, stale frames should be dropped instead of allowing unbounded queues to accumulate.

### Reason

Maintaining chronological completeness at the expense of increasing latency is undesirable for a live camera.

---

## D-010 — Transport Abstraction

**Status:** ACTIVE

The camera session should not be tightly coupled to Wi-Fi or USB.

Conceptual interface:

```text
Transport
 ├─ NetworkTransport
 └─ UsbTransport
```

### Reason

USB support should be addable later without duplicating the entire application architecture.

---

## D-011 — LAN Before Native USB

**Status:** ACTIVE

The first working end-to-end implementation should use the local network.

Native USB transport is deferred until the camera, encoding, decoding, OBS, and control architecture is proven.

### Reason

Custom USB work can consume significant development effort without proving the core product.

---

## D-012 — 1080p Before 4K/HDR

**Status:** ACTIVE

Initial performance work should focus on reliable 1080p30 and then 1080p60.

4K, HEVC, 10-bit, and HDR are later milestones.

### Reason

The first risk is architecture and latency, not headline resolution.

---

## D-013 — One Plugin, Multiple Source Instances

**Status:** ACTIVE

OBS loads one plugin implementation.

Users can create multiple source instances, each mapped to a different camera session.

### Example

```text
CamSure Camera - Main
CamSure Camera - Wide
CamSure Camera - Keys
CamSure Camera - Drums
```

---

## D-014 — Persistent Device Identity

**Status:** ACTIVE

Each Android installation/device should expose a persistent identity and a human-readable camera name.

OBS mappings should survive reconnects and enumeration-order changes.

### Reason

Live operators need stable assignments such as "Pulpit", "Wide", and "Keyboard".

---

## D-015 — Camera Synchronization Is a Later Feature

**Status:** PROVISIONAL

The system should preserve timestamps needed for future multi-camera synchronization.

Automatic delay alignment is not required for the first working version.

### Reason

Timestamp preservation is cheap to design in early; full synchronization logic can be added after stable multi-camera streaming exists.

---

## D-016 — Clean-Room Implementation

**Status:** ACTIVE

External open-source camera/OBS projects can be studied for architecture and behavior.

Do not copy code with incompatible licensing into this project.

---

## D-017 — Product Name: CamSure

**Status:** ACTIVE

CamSure is the official product name, confirmed 2026-09-26. Use CamSure in user-facing branding.

Keep future protocol/schema identifiers neutral where useful; do not rename unrelated technical concepts for branding.

---

## D-018 — Phase 1 Native Diagnostic Source

**Status:** SUPERSEDED for rendering by D-021; retained as Phase 1 history.

Register one stable OBS type, camsure_camera, displayed as CamSure Camera.
Every create callback allocates independent settings, texture, and animation state.
The only mutable global is a process-local diagnostic ID allocator. IDs are not
persistent device identities and may change after reload or duplication.

Use a synchronous custom-draw source and a generated 640x360 diagnostic texture,
scaled to 720p or 1080p. The 30/60 FPS setting controls marker cadence, capped by
OBS's video cadence. It is not a camera capture rate. No worker threads, transport,
decoder, manager, dock, or protocol classes are needed for this slice.

## D-019 — Plugin Scaffolding and Licensing

**Status:** ACTIVE

Use the official obsproject/obs-plugintemplate CMake foundation at commit
3e7d7ac3b5342cd7d9b88890b9c70b472d1520fc, retaining its hash-pinned
OBS 31.1.1 and obs-deps 2025-07-11 baseline. Current installed runtime validation
targets OBS 32.2.2 x64. SDK baseline and installed runtime are distinct.

Native plugin and its tests use GPL-2.0-or-later, matching the template's source
license direction. Preserve the upstream license and attribution. This decision
does not choose a license for the future Android app or future decoder dependencies.
Windows is the only supported build target in this slice.

---

## D-020 — Phase 2 Android Capability Profiler

**Status:** ACTIVE

Implement Phase 2 as an Android-native, metadata-only profiler using Camera2
characteristics and `MediaCodecList`. Support Android API 26+ and represent
newer fields as `unavailable_on_api_level` when their required API is absent.
Each reported field carries a status; missing or failed values are not coerced
to zero or treated as unsupported. Keep camera stream metadata and encoder
constraints separate, and label representative codec size/rate checks as
metadata queries rather than runtime tests.

The app requests Camera permission only when the user starts a scan, runs
collection off the UI thread, and exports a versioned JSON report locally via
the system document picker. The report omits persistent device identifiers and
is not uploaded. Do not open a preview, capture session, or encoder in this
phase. This decision does not select Camera2 or CameraX for the future capture
engine; Q-003 remains open pending device and runtime evidence.

## D-021 — Transport-Neutral H.264 Decode and OBS Async Video

**Status:** ACTIVE; Samsung physical baseline ACCEPTED WITH LIMITATIONS
(2026-09-30). See TESTING section 19 for user-observed video/recovery evidence.

Complete owned H.264 Annex-B AUs, exact source PTS, session generation, SPS/PPS
and discontinuity form the decoder input. RTP remains an adapter. The existing
C# receiver passes these over a local bounded named pipe to a per-source native
session; decoder code has no sockets, RTP, discovery, USB or CLI dependency.

Choose FFmpeg n7.1.1 from the pinned OBS dependency bundle, software H.264 with
two slice workers, exact packet/frame PTS and I420 output. The tested direct
Media Foundation decoder returned regenerated timestamps beginning at zero,
failing the preservation gate despite valid decoded pixels. FFmpeg passes the
strengthened timing test; do not map frames to guessed FIFO timestamps.

Use OBS_SOURCE_ASYNC_VIDEO, unbuffered output and a single latest owned decoded
frame, submitted on the OBS video tick. Diagnostic mode retains its independent
settings/marker using async RGBA. Width/height come from the output frames.
The 2026-10-01 authorized high-resolution trial attempts D3D11VA above 1080p,
with CPU readback/conversion and software recovery on a fresh IDR. Lower modes
retain software decode. Zero-copy remains future work; real 4K stutter remains
unresolved and this extension is not production qualification.

AU queue: four / 4 MiB including configuration / 100 ms. Decoder/session has one
in-flight AU and at most 16 pending PTS entries. Decoded handoff: one / 100 ms.
Overflow, stale input or loss flushes dependent work and waits for SPS/PPS+IDR.
All worker teardown cancels/completes pipe I/O and joins before source release.

The FFmpeg build enables GPL/version3. CamSure's GPL-2.0-or-later source remains
compatible; combined runtime distribution is GPL-3.0-or-later. Package matching
decoder/transitive DLLs and notices beside the plugin, never overwrite OBS's
own DLLs. Public distribution needs exact corresponding-source/build compliance.

See [completion report](DECODE_OBS_REPORT.md) for evaluated alternatives,
ownership, timing, measurements and limits. Synthetic tests are not real-phone
OBS acceptance. USB, audio, controls and multicamera are outside this slice.

## D-022 — USB Network Mode via Android USB Tethering

**Status:** ACTIVE implementation choice; physical acceptance OPEN (2026-09-30).

Reuse the LAN RTP/H.264 stream and transport-neutral AU/decoder/OBS path over
manually enabled USB tethering. LAN stays default. Require explicit local
address/adapter and peer selection, subnet/ambiguity checks, socket binding and
fail-closed link/session teardown; no route fallback. USB queue/reassembly age
is 100 ms and requested socket buffers are 64 KiB. No native USB bulk, UVC,
AOA, WinUSB, ADB forwarding or debugging transport is implemented. ADB is not
required for operation. Custom AOA/native USB is only a possible future fallback.
Manual confirmation/capture establishes physical USB identity; interface names
and subnets alone do not. See USB_NETWORK_REPORT.md and USB_NETWORK_TESTING.md.

Platform binding uses the public [Android DatagramSocket API](https://developer.android.com/reference/java/net/DatagramSocket).
API 36 exposes [tethered-interface callbacks](https://developer.android.com/reference/android/net/TetheringManager.TetheringEventCallback);
this API 26+ slice uses operator selection and interface monitoring throughout.

D-024 clarification (2026-10-01): managed Start assigns a UUID-based pipe for inherited or automatic settings; source duplication re-identifies that automatic pipe. Explicit custom pipes and external receiver defaults remain supported. This closes the demonstrated default-pipe collision, not physical multicamera qualification.

## D-028 — Per-source remote zoom (2026-10-04)

User explicitly authorized OBS-side zoom after phone zoom. This bounded control
channel uses TCP on the selected receiver's existing numeric media port (UDP
remains video/audio). The phone initiates one outbound connection per streaming
session. The receiver matches its peer IP and SSRC to recently completed video
AUs, assigns requests monotonic IDs and rejects stale connection nonces. This is
session correlation on a trusted local link, not cryptographic authentication.
A separate current-user-only duplex <AU-pipe>-zoom connects each OBS source to
its receiver. No command runs in a video/audio callback or queue. Fixed 64-byte
versioned frames and one pending latest command keep memory/work bounded.

OBS source properties derive zoom limits from the connected phone and expose
Camera zoom, Reset zoom and request/result status. Unsupported/absent phones
disable zoom. Saved slider values never replay on source/scene startup or new
phone sessions. Command failure leaves video/audio active. An ACK means a
Camera2 repeating request was submitted; it does not prove optical zoom or
visible framing. Physical-output routes remain unavailable. TCP firewall/OEM/
API qualification is OPEN; no automatic firewall changes, focus/exposure remote
controls or management dock in this slice. Q-002 is provisional for zoom only;
Phase 6 acceptance remains OPEN.
