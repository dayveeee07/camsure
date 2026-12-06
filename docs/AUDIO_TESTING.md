# Optional per-camera microphone — 2026-10-01

## Opus + piggybacked FEC & wireless latency profiles (`D-046`) — 2026-12-06

Both Windows and macOS receivers advertise `audio=opus,pcm` in `_camsure-rtp._udp` DNS-SD/Bonjour TXT records and expose the OBS **Wireless latency profile** property (`ultra-low` = 30 ms reorder / 150 ms max age, `balanced` = 60 ms / 250 ms default, `stable` = 100 ms / 350 ms).

On API 29+ Android Wi-Fi streams paired with an `opus`-capable receiver (`Auto (Opus + PCM fallback)` or `Opus` in Settings), `OpusAudioEncoder` encodes 48 kHz 20 ms (`960`-sample) mono (64 kbps) or stereo (96 kbps) Opus over `CSAO` v1 (40-byte LE header) with the previous (`N-1`) unmuted frame piggybacked for zero-RTT packet loss recovery; mute clears redundancy immediately. USB, API <29, and legacy peers continue using 10 ms `CSAP` v1 PCM automatically. Windows decodes via FFmpeg `AV_CODEC_ID_OPUS` (`camsure-opus-audio-test.exe`) and macOS decodes via `AudioToolbox` `kAudioFormatOpus` (mocked FEC/stereo unit test in `camsure-mac-wireless`). Physical multi-minute Opus mono/stereo listening and 5 GHz soak remain OPEN until tested on hardware.

## Receiver reorder deadline — 2026-12-06 (updated from 2026-11-29)

Both the Windows receiver (`PcmAudioPipe`) and macOS receiver (`WirelessAudio`)
use a **60 ms reorder deadline** and **250 ms max block age / 300 ms max skew**
for LAN/Wi-Fi (`--transport usb` on Windows retains a **30 ms reorder deadline**
and **150 ms max block age**). Both receivers track `late`, `duplicate`,
`overflow` (newest-beats-oldest eviction), `expired`, and concealed samples;
Windows also logs `queue-cleared`, `write-dropped`, `sequence-skipped`, and
`reanchors` (`StreamClock::reanchor_drift` after sustained crystal drift).

On Wi-Fi, Android `MicrophoneStream` sends 10 ms `CSAP` v1 packets with DSCP EF
(`0xB8` / WMM Voice), a 10 ms staggered duplicate of the previous unmuted packet
(immediately cleared on mute), and a 5-second transient `IOException` tolerance
budget; USB retains single-shot send and immediate stop on link loss. Gaps
>= 15 ms apply a 3 ms (144-sample) smooth fade-out and fade-in rather than
abrupt steps to/from `0.0f` silence.

The receiver `--self-test` covers LAN/USB deadline inheritance, staggered
duplicate recovery, newest-first overflow eviction, stale block handling,
timestamp order, sequence wrap and gaps, and epoch reset. The normal and hot
wireless A/V probes cover playback and OBS reception toggling.

## Live OBS reception toggle — 2026-10-24

**Receive phone microphone** can be changed while streaming. Leave
microphone capture enabled on the phone; check/uncheck the OBS source option to
join/pause reception without stopping video or the receiver. The setting persists.
This does not toggle Android permission/capture/input selection. Mixer volume,
mute and monitoring remain independent. A small in-flight/OBS-buffered tail can
finish after disabling; use mixer mute when immediate output muting is needed.

Physical gate OPEN: start video with OBS reception off and phone microphone on;
enable it after video is visible. Verify actual sound and A/V sync. Disable,
wait for the short tail, re-enable ten times, including rapid changes; video,
zoom, receiver and the other camera must continue. Check saved OBS restart state,
phone stop/start, no phone audio/unsupported clock, USB/LAN, and source removal
while audio is paused or connecting. Existing music fidelity/30-minute A/V tests
remain required. Host tests do not establish absence of audible clicks or device
cadence regressions.

Host tests: `tests/run-video-probe.ps1 -AudioHot -Wireless` checks disabled startup,
late enable, two pause/resume cycles, off-period output silence, continuing
monotonic video, resumed audio/shared timestamps, rapid toggles and paused/partial
teardown. Its sender has no induced packet loss, to isolate toggle continuity.
The separate `-Audio -Wireless` regression retains induced loss, SSRC restart,
uninterrupted sample-clock drift/conversion checks and source isolation.

Status: implementation and host qualification; physical microphone/listening and
long-run A/V acceptance remain OPEN. Both the new APK and OBS package are needed.
Video drops described in the two-camera analysis remain a separate unresolved issue.

## Operator setup

1. Use the updated complete OBS package and APK. Each camera still needs a distinct
   UDP media port; audio uses that camera's existing port, with no extra firewall port.
2. In OBS CamSure Camera properties, enable **Receive phone microphone**
   before or during streaming. The source has its own normal OBS mixer volume, mute, monitoring
   and sync-offset controls. Start/Stop owns both local workers and the receiver.
   OBS distinguishes **Waiting for camera video**, **Waiting for phone microphone**,
   and **Receiving audio** based on the source's recent output.
3. On Android open Settings, enable **Send microphone to OBS**,
   grant microphone permission, and use Auto or select a detected input. Auto uses
   Android default routing; built-in endpoints share one Phone microphone choice.
   Input names identify
   phone, wired-headset, USB and Bluetooth inputs only when Android exposes them.
   Enumeration is not runtime support proof. An explicit input must actually route.
4. Start Android streaming. Settings reports permission/route/clock/capture errors
   while video remains available. Camera timestamp source must be REALTIME, at
   least eight encoder PTS values must match recent sensor timestamps within 2 us,
   and encoder PTS must be within 500 ms of Android BOOTTIME. AudioRecord must
   provide BOOTTIME capture timestamps; unsupported clocks stop audio explicitly.
   On API 33+, audio-enabled encoder output explicitly requests SENSOR timestamps
   because Android's default encoder timebase is MONOTONIC. Older API audio remains
   unqualified unless the existing runtime checks pass. Retest microphone output
   and A/V sync after this change; compilation does not establish device support.
5. Use **Mute microphone** on Android for timestamped silence; OBS mixer mute is
   independent. Monitor through headphones at the PC and record in OBS. Sender
   activity and a mixer meter alone do not establish audible sound or A/V sync.

6. **Audio-only scenes (`CamSure Audio Feed`, `D-049`):** When both phones stay connected across a show and a scene (e.g., Slides, Lyrics, or Camera 2 full) needs a phone's microphone without showing its video or triggering `LIVE` tally:
   - Keep the phone's `CamSure Camera` source active with **Receive phone microphone** enabled (either in its camera scene or in an unused background scene).
   - Add **CamSure Audio Feed** (`camsure_audio_feed`) to the audio-only scene (or to a shared nested **"Phone Mics"** scene included across scenes) and select that camera in **Source camera**.
   - If a scene contains **both** the `CamSure Camera` and its `CamSure Audio Feed` (directly or via a nested scene), mute the `CamSure Camera` in the OBS Audio Mixer so the microphone is not heard twice.

Enabled/mute settings persist. Input restoration requires a unique matching
type/product/address fingerprint from current Android inventory; device IDs are
not persisted. Ambiguous or absent inputs require selection. Capture selection
is locked while streaming; changing inputs requires Stop/Start. Background stops
audio/video, and returning requires explicit Start. No background service is added.

## Host checks

Continuous converter acceptance (2026-10-04): updated OBS package is installed;
the current Android APK is unchanged. Reopen OBS, retain Music capture on Android,
mute other audio sources for this comparison and record speech, sustained keyboard
notes/chords and transients with monitoring off. Report whether prior distortion
persists and preserve recording/export. Then check mute, Stop/Start, brief loss,
longer A/V sync and a second independent camera source. Clean synthetic tones and
bounded sample counts are host evidence, not audible church qualification.
The actual C++ converter regression covers clean tone with alternating 500 us
timestamp jitter, +/-200 ppm drift for two minutes, mute and epoch reset. Native
A/V regression checks loss/restart, shared timeline, unrelated source isolation
and worker teardown. Drift beyond 2,000 ppm is outside the estimator's range and
persistent timeline divergence is rejected by the 100 ms guard.

Music capture acceptance (2026-10-02): Stop streaming, enable Music capture in
Android Settings and Start again. Record speech, sustained keyboard notes/chords
and transients in OBS with monitoring off, compared with standard capture at the
same volume/distance. Report identifies UNPROCESSED or the explicit recognition
fallback and peak/near-full-scale input samples. Lower sound level if input clips;
OBS gain cannot restore a clipped ADC recording. Raw capability and clean counters
do not establish music fidelity; physical listening remains required.

### Paired USB sender-delay investigation (2026-10-02)

After the audio route-cadence correction, repeat the mic-ON setup for four minutes
and compare CPU/sender timing/recovery with the previous 259.84-second ON run.
Check sound as well as video. Also confirm USB disconnect stops audio with no route
fallback; 100 ms validation intervals are subject to scheduling. No buffer changes
were introduced. Treat an improvement as device evidence, not broad qualification.

Use the new APK with the currently installed OBS package. Keep one camera, the
same USB link/port, 1080p30 trial, bitrate, scene, preview and microphone input.
Keep OBS microphone reception enabled for both runs. Start each as a fresh session:

1. Android Send microphone OFF: stream for two minutes, note elapsed times of
   visible stutters, then Stop and export the USB report as the OFF run.
2. Android Send microphone ON, unmuted: repeat for two minutes and export the ON
   run. Listen through headphones; optionally record both OBS runs to locate gaps.
3. Preserve OBS current log (Help > Log Files > View Current Log) locally. Capture
   receiver details from source Properties > Diagnostics / external receiver
   immediately after stopping the phone and before stopping the OBS receiver.
   The managed receiver retains its latest console detail there, not a full log.
   Capture receiver final counters before source teardown where available; the manual
   logged receiver procedure is in USB_NETWORK_TESTING.md. Do not start a second
   receiver on an already managed port. If receiver evidence is unavailable, report
   that gap rather than inferring delivery from phone counters.

Compare each export's SSRC, inFlightStaleDrops, senderQueue recovery/wait drops,
senderTiming and audio report. senderTiming reports microsecond maxima for socket
calls, AU work and dequeued queue age, plus calls over 10 ms. Inter-packet gaps
include intentional camera/queue waits and are not pure scheduling delay. Socket
call wall time includes descheduling; maxima alone cannot establish causation or
the distribution of drops. Audio overflowDrops/expiredDrops distinguish queue
capacity from freshness rejection; invalidClockBlocks remains independent.

These are diagnostic comparisons, not sustained USB or multicamera qualification.

Timestamp recovery (2026-10-02): invalid/non-increasing or over-500-ms-age capture
blocks are discarded, never retimestamped. Capture stops if the invalid condition
persists for two seconds; diagnostics include invalidClockBlocks and precise clock
values. Retest USB audio beyond the reported 20 seconds of sender activity, and
record/listen at OBS. Sender activity alone does not prove continuous audible audio.

Picker acceptance (2026-10-02): verify one Phone microphone choice and Auto;
connect/disconnect external inputs and check the reported route and audible sound.
An absent explicit external selection must require reselection. Auto may follow
system route changes; explicit Phone microphone must stay on a built-in route.

- Android assembleDebug, all existing unit regressions, lintDebug and diff checks.
- `dotnet run --project tools/windows-rtp-receiver -- --self-test`: PCM exact PTS,
  epoch/SSRC, owned storage, malformed/wrong-source rejection and a real pipe test
  for ordering, duplicate/late/stale discard, restart and cancellation.
- Native `camsure-audio-clock-test`: shared A/V anchor, no shift after video decoder
  recovery, source isolation, epoch/IPC reset and overflow rejection.
- `plugins/obs-camsure/tests/run-video-probe.ps1 -Audio`: real libobs captured tone
  and muted silence, simulated 200 ppm capture sample-clock drift conversion,
  shared video/audio timestamp coverage, induced video/audio loss and duplicates,
  sender restart, I420/D3D11 readback, and idle/partial source destruction.
- Run the original video-only, diagnostic, receiver-process and concurrent managed
  source regressions separately. These are synthetic checks, not phone acceptance.

## Physical acceptance

Record phone/build/input type and actual route, camera mode, selected transport,
receiver port/SSRC, OBS sample rate/FPS and any configured sync offset. Save Android
runtime JSON (audio report includes counters, measured capture Hz and last PTS),
receiver final video/audio counters and CamSure OBS logs.

- Test permission denial/retry/revocation; microphone disabled must retain video.
- Listen to speech and quiet passages from the built-in microphone. Check level,
  noise, distortion, crackle, gaps and monitoring/recording independently.
- Connect a supported external input, refresh/open Settings and select it. Verify
  sound comes from that input by speaking/tapping near each microphone separately.
  Unplug/reconnect it: audio must stop visibly without switching to another mic;
  video must continue. Re-select and restart. Unsupported inputs remain unqualified.
- Exercise Android mute/unmute, OBS mute/volume/monitoring, Settings navigation,
  rotation, Stop/Start, background/return and source removal/OBS normal restart.
- Record at least 30 minutes with visible/audible claps at start, 10, 20 and 30 min.
  Measure waveform onset against clap contact frames, allowing frame-duration
  uncertainty. Proposed gate: absolute offset <=50 ms after one fixed OBS sync
  offset, change <=20 ms over the run, and no accumulating delay. Report raw values
  and measurement uncertainty; a short host probe cannot close this gate.
- Test LAN interruption and selected USB Network link loss separately. Audio
  buffering must remain bounded and recovery must not play an old backlog. USB
  microphone plus tethering requires actual phone/hub capability evidence.
- Enable two independent sources on distinct ports; use different speech/tone per
  phone. Mute/stop/unplug one and verify the other stays independent. This does not
  qualify sustained multicamera video smoothness or four-camera capacity.

Bluetooth, stereo, alternate sample rates, compressed audio, audio-only operation,
remote phone controls and cross-camera synchronization are outside this first slice.
