# ARCHITECTURE.md

## Intel Mac Wi-Fi microphone

The Mac source receives CSAP v1 mono PCM on the camera's existing UDP port.
Admission follows the current camera lease's IP and SSRC. The OBS setting
starts off and can be changed during video. Toggling discards buffered audio
and preserves the video clock, receiver, and decoder.

Each source holds up to ten 10 ms blocks, has a 30 ms reorder deadline and
drops blocks older than 100 ms. The audio timeline uses the video PTS anchor,
the shared PCM rate converter, and bounded silence for short gaps. A new lease
or a video clock rebase clears the audio timeline. OBS exposes the source's
native mixer channel.

## Contextual top-right utilities — 2026-10-07

Settings and tools dots return to safe top-right in both orientations. They become
INVISIBLE while any manual editor (including Lens/WB/Torch) is selected and restore
when activeTool clears via repeat tap, Back or unavailable-control refresh. The
manual selector remains available for switching/closing editors. Landscape reserves
right rail width while an editor is open and utility width otherwise. Removed
bottom-left utility reservations; no camera/control/backend change.

## Unified landscape rulers without endpoint dead space — 2026-10-07

Zoom again uses the same moving ruler and relative gestures as Focus/EV/ISO/Shutter;
the Zoom-only absolute track is removed. Vertical rulers center the current value
where possible, shifting the marker toward bottom/top near advertised range limits
instead of leaving a half-empty viewport. Tick spacing expands for tall viewports
when needed, and drawing covers the full visible height. Right editors use safe
height without reserving the unrelated center-bottom status line; value/actions
still receive measured space. Lens remains a separate manual selector/right editor.
Portrait and camera-control validation/backend remain unchanged.

## Lens stays in manual selector; choices use right rail — 2026-10-07

Lens is again beside Zoom/Focus/EV/ISO/Shutter in the manual readout selector, not
beside Settings. Selecting Lens uses the landscape right rail for a vertically
scrollable list of existing route choices. Zoom remains a separate full-height
slider editor in that same rail; only one editor is visible. Portrait Lens keeps
its horizontal bottom choice row. Existing lens callbacks, route validation,
selected indicators and intended handoff interruption remain unchanged. This
supersedes bottom-left Lens placement; Settings/dots alone remain there.

## Separate Lens and full-height Zoom restored — 2026-10-07

User clarified that Lens must remain separate; the shared Zoom/Lens editor above
is SUPERSEDED. Lens again has its own selector/editor, relocated to bottom-left
beside Settings/dots in landscape and restored to the top strip in portrait.
Zoom alone occupies the full-height right rail, with fixed minimum at bottom and
maximum at top. No lens-choice row consumes its ruler height. Backend and existing
lens handoff/zoom request behavior are unchanged.

## Lens choices inside Zoom editor — 2026-10-07

Zoom is the shared framing editor. Existing horizontally scrollable route/lens
choices sit beneath its slider in both orientations; the separate Lens selector
is removed. Landscape uses the existing right rail, portrait the bottom editor.
Routes without adjustable zoom still expose lens choices and hide the unavailable
zoom slider. Same route selection/validation/handoff callbacks remain; discrete
lens switches retain their intentional pipeline interruption, while numeric zoom
remains a live request update. Settings and dots alone occupy landscape bottom-left.

## Full-range landscape Zoom and relocated Lens — 2026-10-07

Landscape Zoom now uses a fixed full-range vertical track: active-route minimum
at bottom, maximum at top, with a marker at requested zoom. Touch maps directly to
the track position; fixed endpoint/quarter labels remain upright. This replaces the
moving center-pointer ruler for landscape Zoom only. Portrait Zoom and other
rulers retain their existing gesture behavior. Lens moves beside Settings/dots at
bottom-left in landscape; portrait restores it first in the top selector. The same
Lens view/action is reused and non-ruler footer editors reserve utility space.
Camera routing, zoom validation, coalescing and remote zoom are unchanged.

## Full-height landscape ruler — 2026-10-07

The landscape right rail retains its narrow 132dp width but now uses the full safe
available height. This supersedes the compact 240dp height cap, which the user's
device screenshot showed wasting space. Fixed value/action/error content is
measured first; the ruler receives remaining height. Safe top/bottom bars and
bottom status clearance remain, with short-window scrolling. No control logic change.

## Landscape utility placement — 2026-10-06

Landscape Settings and tools dots now sit side by side at bottom-left, above the
bottom status and inside safe cutout/system-bar margins. Start/Stop remains at
top-left. The top readout strip reserves the right-side rail width; the vertical
ruler rail starts at safe top+8dp, reclaiming the former toolbar clearance while
retaining its compact 240dp height cap. Bottom non-ruler editors reserve space for
the utility buttons. Portrait restores the original top-right utilities. The same
views/actions remain; rotation performs layout only, with no camera ownership change.

## Compact camera controls — 2026-10-06

Camera readouts use smaller 12sp values and 48dp minimum-width touch targets, with
unchanged 48dp height and scroll overflow. Landscape ruler rail is 132dp wide and
at most 240dp tall, further bounded by safe available height. Editors use compact
single value headings; ISO/shutter range summaries are removed from visible copy
and retained in accessibility descriptions, range controls and diagnostics.
Routine focus/AE/WB/nanosecond result sentences are hidden on the camera overlay;
errors and lens-operation guidance remain. Camera2/control/backend is unchanged.

## Landscape vertical rulers — 2026-10-06

In landscape, the active Zoom/Focus/EV/ISO/Shutter editor moves to a safe right-side
rail below the top toolbar; its existing CameraRulerSlider draws a vertical ruler
with upright labels. Upward drag/tap/DPAD increases values; native range and
accessibility behavior remains. Portrait retains the horizontal bottom editor.
Lens/WB/torch keep their existing bottom editors. The same views are reparented
only when needed, preserving selected values and the existing control callbacks.
Layout accounts for safe bars/cutouts, top toolbar and bottom status; short windows
allow editor scrolling. No camera/session/encoder/transport changes.

## Independent exposure selections — 2026-10-06

The existing horizontal camera selector now has EV, ISO and Shutter, each with its
own bottom editor. EV selects AUTO through CameraControls.mode; ISO/Shutter select
MANUAL through that same controller only when mode differs. ISO ↔ Shutter merely
selects the editor and does not submit a request or reseed either value. Existing
manual capability gating hides both tabs on unsupported/physical-output routes.
Ranges and route reset policy are unchanged. This supersedes the combined Exposure
editor's AUTO/MANUAL buttons; the Manual Exposure Foundation backend is unchanged.

## Manual exposure foundation — 2026-10-06

D-030 extends the existing control model with one AUTO/MANUAL mode. Pure Exposure
logic owns range validation/transitions/request planning; CameraControls discovers
active-route metadata and applies those values to the retained Camera2 builder.
The existing 50 ms coalesced task updates repeating requests without rebuilding
camera/encoder/transport. AUTO clears ISO/time/frame overrides and restores EV/lock;
MANUAL submits AE OFF, ISO/time/frame period and neutral EV/lock. Shutter is bounded
by sensor range plus selected frame period. Result seeding uses a per-owner atomic
ISO/time pair. Route-key changes reset AUTO; new owners validate before requests.
Physical-output safety gating persists. The existing JSON path distinguishes
validated intent, exact result-associated request keys and camera results, with
control submission timing/counters. Physical stream-stability proof remains OPEN.
See MANUAL_EXPOSURE_REPORT.md and TESTING.md; remote exposure remains deferred.

Manual readouts use individual transparent rounded cards with separate outlines
and spacing. Shared parents only arrange/scroll them; there is no shared visual
panel. Selected/pressed outlines brighten; bottom ruler/lens editors stay transparent.


Landscape toolbar uses one safe top row: Play/Stop at START, horizontal manual
readouts between it and Settings/tools dots at END. Width reserves three 56 dp
actions; readout overflow scrolls. Portrait retains its two rows. Configuration
and safe-inset layout updates retain camera ownership and bottom editor state.


Stream action is now a red play/stop glyph without a circle, immediately before
Settings in the safe top row, superseding the right-edge centered outlined control.
Its transparent 56 dp hit area and explicit streaming behavior are unchanged.


Lens picker selection uses a native 20 dp vector lens icon (bright selected, dim
otherwise) with bold selected labels, superseding tick/triangle selection marks.


Stream action placement supersedes the bottom Start/Stop row: a separate 56 dp
transparent outlined play/stop button sits at the safe right edge and vertical
center. Bottom tool editors remain centered with no stream-button width reserve.
Streaming stays an explicit action independent of preview/lens selection.


Transparent phone lens picker supersedes the popup: LENS toggles the shared bottom
editor containing horizontally scrollable native buttons with focal-length/route
labels and a white selection mark. Scrolling issues no camera command; taps use
the existing idle or live handoff. No colored background or new camera owner.


Idle lens taps invoke the shared route-selection helper directly, synchronizing
Settings without awaiting the hidden Spinner callback. Repeated same-route
callbacks preserve the release-before-open preview continuation; live owners
ignore idle selection callbacks.


Lens labels use per-route LENS_INFO_AVAILABLE_FOCAL_LENGTHS in actual millimeters.
Values are discovery metadata, not sampled active focal length or 35mm equivalents.
Physical-output metadata is queried separately on API 29+; unavailable values use
route identity. Lens popup retains full route labels alongside the millimeter value.


Lens selector (2026-10-04): idle changes use the Settings/preview flow. User-authorized
live changes preflight the current resolution at 30 fps on the target route, then
drain/release the existing owner before opening a new continuous stream to the
selected endpoint. Unsupported modes preserve the working stream. The new owner
has a new SSRC, clock epoch and remote-control connection; video/audio briefly
pause. Only an intentional stopped terminal result permits the single handoff;
failure/background/explicit Stop cancel it. No automatic retry or resolution
downgrade. Physical gap, receiver recovery and microphone routing remain open.

Bottom ruler layout (2026-10-04): the top strip selects an independent bottom
editor beside Start/Stop. Safe-window sizing reserves both action width and top
readouts; closing the tools explicitly hides the editor. Camera ownership is unchanged.

Transparent ruler editors (2026-10-04): CameraRulerSlider draws ticks around a
fixed pointer and maps relative drags/taps to existing integer SeekBar progress.
Native keyboard/accessibility range actions use the same user-update callback;
programmatic refreshes do not issue camera commands. Editors have no scrim/fill.

Camera readout UI (2026-10-04): top capability-gated parameter buttons select
one local editor at a time; requested values do not represent confirmed capture
results. Settings remains independent. The compact editor is measured against
window/inset/footer bounds; rotation retains selected editor and camera ownership.
This supersedes the earlier landscape two-column tools layout below.

Landscape UI (2026-10-04): fullSensor orientation retains the existing
configuration-change camera ownership. Tools arrange in two columns in wide
windows; measured window/inset/footer bounds size their scroll viewport.
Rotation reapplies insets and preview transform without a camera restart.

## Phone camera controls — 2026-10-04

CameraControls queries request keys/characteristics of the independently owned
logical/standalone camera. Physical-output controls remain unavailable pending
per-physical qualification. Expandable phone tools expose supported autofocus and
focus lock, manual focus in diopters, exposure compensation, AE/AWB locks and torch.
One pending 50 ms task coalesces values on the existing camera handler. Focus changes
cancel old AF; focus lock uses AUTO plus one START capture, then IDLE repeating
requests. Existing preview/encoder targets and session remain. Same-route manual
focus/exposure survive owner transitions; route changes reset values. AE/AWB locks
and torch reset each session; focus lock reacquires. Requested values, rejection
errors and sampled results are distinct. Existing remote zoom is unchanged.

## Phone camera controls — 2026-10-04

CameraControls queries request keys/characteristics of the independently owned
logical/standalone camera. Physical-output controls remain unavailable pending
per-physical qualification. Expandable phone tools expose supported autofocus and
focus lock, manual focus in diopters, exposure compensation, AE/AWB locks and torch.
One pending 50 ms task coalesces values on the existing camera handler. Focus changes
cancel old AF; focus lock uses AUTO plus one START capture, then IDLE repeating
requests. Existing preview/encoder targets and session remain. Same-route manual
focus/exposure survive owner transitions; route changes reset values. AE/AWB locks
and torch reset each session; focus lock reacquires. Requested values, rejection
errors and sampled results are distinct. Existing remote zoom is unchanged.

## USB connection simplification — 2026-10-03

UsbReceiverDiscovery is a separate bounded foreground Android probe: at most 16
candidate links, three rounds, approximately 700 ms per round (socket scheduling
can extend this), at most 32 results, 512-byte replies and a fresh 32-hex nonce.
Each socket binds a candidate local address and uses its subnet-directed broadcast.
Responses provide a named receiver and actual media port; source IP plus exclusive
route validation identifies the media endpoint. Start revalidates the selected link.
Leaving the foreground or switching transport closes probes and suppresses late UI
callbacks. Discovery failure leaves explicit Advanced setup available.

Each Windows USB receiver owns a reusable UDP 5003 listener and reply socket bound
to its selected adapter IPv4. Packet-information interface index and expected phone
peer filter queries before a response. Multiple source receivers can answer a shared
broadcast with separate media ports. Disposal closes/joins the listener. Failure to
start discovery logs a diagnostic and leaves manually configured media reception
available. Automatic peer resolution uses the selected adapter's unique gateway;
ambiguous/off-subnet/overlapping routes fail. Existing media socket bind, queue limits,
link monitor, audio, AU pipe, decoder and OBS output remain unchanged. D-026 updates
the older mandatory manual endpoint descriptions below.


## Optional audio ownership (2026-10-01)

CameraToEncoderExperiment optionally owns MicrophoneStream after camera/encoder
clock qualification. AudioRecord owns capture on its own worker; a second worker
sends immutable 480-frame PCM blocks through a 10-block/100 ms queue. Stop ends
microphone capture before encoder EOS draining. Route/permission/capture errors
stop only audio. Mute submits silence with advancing capture timestamps. Android
capability callbacks refresh idle input inventory; active capture verifies actual
routing on each block. Saved route fingerprints are restored only on a unique
current match; runtime audio device IDs are not persisted.

Optional Music capture selects UNPROCESSED only with Android's reported raw-source
support, otherwise VOICE_RECOGNITION with explicit fallback status. Standard MIC
remains selectable. Peak magnitude and near-full-scale sample counters observe
input PCM before mute/transport. Neither source capability nor counters prove
absence of OEM/acoustic distortion; music listening qualification remains open.

USB audio validates the explicit link before socket binding and periodically on its
sender at 100 ms intervals, including idle polls, rather than every PCM block.
Route loss/ambiguity stops audio without fallback. The polling interval is subject
to worker scheduling; physical disconnect and CPU/stutter retests remain required.

Windows receiver demultiplexes a 992-byte PCM datagram before RTP parsing. Magic
CSAP/version1, video SSRC, sequence, exact PTS, 480 frames and mute flag are followed
by 960 little-endian PCM bytes. Accept only the active video's SSRC and peer IP.
The video AU IPC envelope stays v1. Per-receiver audio bridge starts only upon valid
audio and owns a 10-block sorted PTS jitter queue, 30 ms wait, 100 ms age cap and
cancelable 100 ms pipe writes to <source-AU-pipe>-audio. No new network port is used.
Queue overflow/late/duplicate/stale audio is discarded independently of video.

Each OBS Source optionally owns AudioSession and StreamClock alongside VideoSession
and ReceiverProcess. The audio IPC header is 48 bytes: CSAP/version1, receiver epoch,
signed exact PTS, reconstruction QPC, frame count and mute flag; then fixed PCM.
One pending block plus one current block supplies continuous phase interpolation.
Sample-rate drift is estimated over 100-block windows, bounded to 2,000 ppm with
20 ppm rate slew per window. Output PTS advances with actual output sample count
from the shared video anchor; per-block timestamp noise never sets block stretch.
Loss, stale input and epoch changes reset conversion and output timeline.
At most 100 ms/4800 output samples may be produced per block. Brief loss inserts
silence; longer gaps discard pending audio. A 100 ms mapped playback-age/future
guard rejects stale/unqualified output. Data is converted to float mono48k and
submitted directly to OBS audio, never from the video tick. Worker teardown
cancels/completes overlapped I/O and joins before source release.

The shared clock anchors both tracks to the same video epoch and does not move on
ordinary decoder resets. New IPC connections invalidate it until qualified video
arrives. Audio-disabled sources retain the existing video timestamp mapping and
latest-frame policy. Source PTS mapping is not synchronized one-way latency proof.
Host probes validate short-run invariants; physical mic/listening/30-min drift and
two-device independence remain OPEN. See D-025 and AUDIO_TESTING.md.

## OBS connection ownership (2026-10-01)

Each native Source may opt into ReceiverProcess alongside its existing VideoSession.
The source stores OBS-persisted connection selections and Start/Stop intent. A
dedicated receiver worker validates current adapter identity, launches the packaged
Windows executable without a console/shell, consumes stdout/stderr into at most
one 512-character diagnostic line plus one 512-character parsing fragment, and
polls its owned process/readiness/selected-link state. Per-cycle parsing is bounded
to 16 KiB. Video tick does not enumerate adapters or read process output.

Named local ready/stop events supplement, rather than replace, CLI Ctrl+C/timers.
The native owner restricts inherited handles to child stdin/output, starts suspended,
assigns a kill-on-close job, then resumes. Stop requests receiver disposal of UDP,
advertisement, AU bridge and monitor; after three seconds the job is terminated.
Source destruction joins before release. Properties navigation/visibility leaves
the receiver active. OBS restore retains selections but requires explicit Start.

PC adapter/address/prefix is selected explicitly and revalidated without fallback.
USB passes the same explicit adapter/bind/peer/256 KiB configuration as the accepted
single-device trial; LAN uses selected IPv4 binding and discovery restricted to that
endpoint. RTP reassembly, shared AU pipe, timestamps, decoder and bounded newest-frame
handoff are reused. Recent OBS-submitted video supports Streaming status; a two-second
absence shows no recent video and preserves the existing keyframe recovery path.
Full pipe failure or selected-adapter loss stops the managed owner. Settings that
need restart stay disabled until cleanup. Native host tests are distinct from
physical frontend/phone acceptance; see OBS_CONNECTION_TESTING.md and D-024.

## System Overview

2026-10-01 experimental extension: shared H.264 decode accepts even-sized
8-bit frames through 3840x2160. Above 1080p it attempts FFmpeg D3D11VA,
retains one hardware device per decoder, transfers GPU frames to CPU and
converts NV12 to owned I420. This is not zero-copy. Software recovery waits
for a fresh IDR after hardware failure. Stage timing is cumulative per decoder.
Android high-resolution trials use a bounded 4 MiB queue / 2 MiB individual
AU limit and USB bursts of 32 packets per minimum millisecond; lower modes
retain 512 KiB and eight-packet bursts. Existing unit-count/age limits remain.
4K real output still stutters and is grainy; it is not production-qualified.
Exact 1080p configuration is an explicit opt-in metadata override trial,
with actual configure/session/output proof reported separately.

Current implementation (2026-09-30): Camera2/MediaCodec and RTP delivery are
implemented with prior physical evidence. The transport-neutral AU/FFmpeg/OBS
bridge is implemented and host-tested. Samsung real phone output, ten-minute
stability and stream/source/OBS recovery are user-confirmed, with measurement
limitations. The following overview includes later manager/control/multicamera
targets; see [the actual Decode → OBS path](DECODE_OBS_REPORT.md#2-final-runtime-architecture).

```text
┌──────────────────────┐
│ Android Camera A     │
│ Camera + Encoder     │
└──────────┬───────────┘
           │
┌──────────▼───────────┐
│ Transport A          │
└──────────┬───────────┘
           │
           │
┌──────────▼───────────────────────────────────────────┐
│                  OBS Plugin                          │
│                                                     │
│ Device Manager                                      │
│  ├─ CameraSession A -> Decoder -> OBS Source A       │
│  ├─ CameraSession B -> Decoder -> OBS Source B       │
│  ├─ CameraSession C -> Decoder -> OBS Source C       │
│  └─ CameraSession D -> Decoder -> OBS Source D       │
│                                                     │
│ Camera Control Dock                                 │
│ Telemetry / Discovery / Reconnect                   │
└─────────────────────────────────────────────────────┘
```

## Android Responsibilities

### Current Android UI/session boundary (2026-10-01)

MainActivity owns navigation and persisted selections, a retained TextureView
Surface and one active camera owner at a time. CameraToEncoderExperiment reuses
Camera2 session setup/physical routing for idle preview (no codec/transport), or
normal streaming (encoder Surface plus preview Surface). Preview is bounded to
a camera-advertised size at or below 1280x720 where available; if none exists,
the smallest advertised TextureView size is used. Texture rotation/aspect/mirror
is local display state and never changes encoded dimensions or source PTS.
Settings overlays the still-attached preview; it does not recreate the session.
Restart-dependent controls are locked while preparing/running/stopping.

Preview-layout correction (2026-10-01): TextureView now fills the entire window
with inset-safe controls overlaid. PreviewGeometry undoes texture stretch, applies
uniform center-crop and inverse display rotation around the viewport center.
The camera producer already handles sensor orientation/mirroring; app does not
apply them again. Sensor orientation determines natural buffer dimensions only.
DisplayManager notifications update the transform even when rotation does not
resize the view. Cropping affects local preview only, never the encoder target.

Continuous sessions omit the timer; Diagnostics retains encoder-only five/ten
minute runs. Stop closes capture and camera, drains codec EOS with the existing
three-second fallback, releases codec/input Surface, closes/joins transport
workers and quits the camera handler. Preview reopens only after terminal cleanup.
Background stops both owners; no foreground service/background capture is added.
Selected local LAN network loss/address change and USB explicit-link failure require a fresh
Start; decoder SPS/PPS+IDR recovery and bounded queues remain unchanged.
Silent remote UDP receiver loss remains unobservable at the sender.
New JSON run.mode and run.previewIncluded label comparison evidence. Actual
preview/session support and accepted streaming performance require device tests.

The Android application owns:

```text
Camera discovery
Physical/logical lens discovery
Capability profiling
Capture configuration
Camera lifecycle
Hardware video encoding
Stream timestamps
Network transport
Control-command receiver
Telemetry reporting
Reconnect behavior
```

## OBS Plugin Responsibilities

The OBS plugin owns:

```text
Device discovery
Device identity mapping
Camera-session lifecycle
Transport reception
Packet/frame reconstruction
Decode
Frame queueing
OBS source output
Camera control UI
Telemetry display
Reconnect behavior
Diagnostics
```

## Camera Capability Profile

Every device should expose a structured capability description.

Conceptually:

```text
Device
  identity
  name

Logical Camera
  id
  facing
  physical cameras[]

Physical Camera
  id
  focal lengths
  apertures
  sensor info
  focus capabilities
  stabilization capabilities

Stream Modes
  width
  height
  fps
  pixel format
  dynamic range
  codec compatibility

Manual Controls
  ISO range
  exposure range
  focus range
  AE/AWB locks
  exposure compensation
```

The protocol does not need to exactly match this shape, but the information model should remain capability-driven.

## Camera Session

A camera session represents one connected phone stream.

Conceptually:

```text
CameraSession
  DeviceIdentity
  CapabilityProfile
  Transport
  ControlChannel
  Decoder
  FrameQueue
  StreamClock
  Telemetry
  ConnectionState
```

No global state should assume that only one session exists.

## Video Data Path

Initial target:

```text
Android Camera
   ↓
Android camera/ISP pipeline
   ↓
MediaCodec hardware encoder
   ↓
H.264
   ↓
Local network
   ↓
OBS plugin receiver
   ↓
Decoder
   ↓
Bounded frame queue
   ↓
OBS source
```

## Control Path

```text
OBS Camera Control Dock
   ↓
CameraSession
   ↓
Control Channel
   ↓
Android
   ↓
Camera2 / device control
```

Examples:

```text
set zoom
select lens
trigger autofocus
set focus point
set exposure compensation
lock AE
lock AWB
set manual focus
set ISO
set shutter
toggle torch
change stream mode
request keyframe
```

The Android side must validate every command against the active camera mode and capability profile.

## Telemetry Path

```text
Android
   ↓
Telemetry
   ↓
OBS Plugin
   ↓
Camera Control Dock
```

Possible telemetry:

```text
capture FPS
encoder FPS
bitrate
queue depth
dropped frames
network packet loss
jitter
round-trip time
phone temperature
battery
charging state
current lens
current exposure
focus state
```

## Discovery

LAN discovery should avoid requiring operators to manually type IP addresses.

Discovery must not be the transport itself.

Discovery finds a device; the camera session then establishes explicit transport/control connections.

## Network Transport

Requirements:

- local-only operation
- bounded buffering
- timestamps
- frame identifiers
- packet ordering information
- keyframe identification
- stream restart handling
- packet-loss visibility
- independent streams per camera

Protocol details remain open until tested.

## Decoding

The current bridge uses FFmpeg/libavcodec software H.264 decode, with exact
source packet/frame PTS and I420 output. Input is an owned transport-neutral AU,
not an RTP packet. D-021 records the decision and the failed Media Foundation
timestamp-preservation probe.

Later optimization may move to platform hardware decoding and GPU-friendly texture handling.

Important:

Do not prematurely make zero-copy hardware decoding a prerequisite for proving the architecture.

## OBS Source Model

The plugin registers one source type.

Users may create multiple instances.

Example:

```text
Source type: CamSure Camera

Instance:
  device = Pulpit
  session_id = ...
  video settings = ...
```

The management dock should coordinate connected devices but should not become a required video hop.

## OBS Camera Control Dock

Operational design target:

```text
CAM 1 | CAM 2 | CAM 3 | CAM 4

Lens
Zoom
Focus
Exposure
White Balance
ISO/Shutter if available
Torch
Stabilization

Status:
resolution
FPS
bitrate
latency
packet loss
battery
temperature
```

Setup parameters and live camera controls should remain conceptually separate.

## Timing

Every encoded frame should preserve a capture-origin timestamp or the closest reliable equivalent.

The architecture should make future camera synchronization possible.

## Failure Handling

Expected failures:

```text
phone leaves Wi-Fi
phone app restarts
camera service restarts
encoder restarts
OBS reloads plugin/source
router changes IP
packet loss burst
decoder loses reference frame
phone overheats
```

Recovery should be per-camera whenever possible.

One failed phone should not disrupt the other three.

## Implemented Phase 1 Boundary (2026-09-26)

Historical Phase 1 snapshot: only the native diagnostic source existed then.
One Source object belongs exclusively to each OBS source create/destroy
pair. It owns settings, one GPU texture, a dirty/failure flag, a mutex, and a bounded
animation clock. No source owns or depends on another source. Future independent
CameraSession ownership can attach here without introducing a global current camera.

A 640x360 RGBA texture is generated only on first render or settings changes.
The selected source dimensions are 1280x720 or 1920x1080. A GPU-drawn moving marker
uses each instance's clock. There is no frame queue or full-resolution CPU upload.
Friendly names persist through OBS settings; the minimal bitmap font displays ASCII
in uppercase and clips after 32 characters. OBS source names remain independently
renameable. Diagnostic IDs/colors are process-local, not persisted camera identities.

### Callback / ownership audit

- create/get_defaults/get_properties: invoked by the OBS caller; assume no graphics
  context or fixed UI thread. create performs CPU-only initialization.
- update: OBS 31.1.1 libobs/obs-source.c defers video-source updates to video_tick.
  Initial create calls the same CPU-only updater directly. A per-instance mutex
  also protects dimension queries and settings against other caller paths.
- video_tick: OBS video execution path; advances only the instance's clock.
- video_render: graphics execution path, with OBS graphics context active; creates,
  replaces, and draws the instance texture.
- destroy: OBS destruction queue, after OBS waits for outstanding context use;
  explicitly enters/leaves the graphics context to destroy the texture. CPU state
  is released with the Source object. No callbacks, workers, or references survive.
- hide/activate/deactivate: no resources depend on these transitions; hiding a scene
  does not destroy its source. OBS may retain a source referenced from another scene.
- settings are persisted by OBS; no custom save callback or global settings exists.
  Duplicate creates a new object; “Add Existing” intentionally references the same
  OBS source and is not an independent camera.

Future receive/control threads must hand off bounded data to session-owned state.
They must not call graphics APIs or mutate OBS/UI state under an assumed thread
affinity. Define thread ownership explicitly in the future transport slice.

## Implemented Phase 2 Boundary (2026-09-27)

`apps/android` contains a native Kotlin capability profiler with four small
responsibilities: Camera2 metadata collection, MediaCodec metadata collection,
typed report assembly, and local UI/export. A single background executor owns a
scan; the Activity attaches to session state and does not own collector work.
Camera permission is requested only after the user starts a scan. JSON export
uses Android's document picker and does not upload data.

The profiler queries advertised camera IDs, logical/physical camera metadata,
stream formats and sizes, duration metadata, FPS ranges, high-speed modes,
controls, stabilization and dynamic-range profiles where supported, plus H.264
and HEVC encoder constraints. Values carry per-field statuses and units. Bounded
inventories are marked partial when truncated. Camera and encoder metadata remain
separate and do not imply that their modes are compatible.

This phase does not open a camera device or capture session, create a preview,
instantiate a MediaCodec encoder, or test thermal/performance behavior. Keep the
future camera engine decision in Q-003 open until device and end-to-end evidence
supports a choice. The Phase 2 exit gate still requires exported reports from
multiple physical phones and a comparison; a successful build does not close it.

## Phase 3 Runtime Experiment Boundary (2026-09-27)

The Android app now includes an opt-in one-camera Camera2-to-H.264 experiment.
It discovers direct 30 fps mode intersections between each selected Camera2
route's PRIVATE outputs and non-alias hardware H.264 encoders. It prefers the
largest exact mode up to 1920×1080, so mode selection remains device-specific.
The selected codec is instantiated by its exact reported name and must configure
and start before the Camera2 session is opened.

Each run owns its CameraDevice, one CameraCaptureSession, one MediaCodec, the
encoder input Surface, a handler thread, and its measurements. The repeating
Camera2 request targets only the encoder Surface. The run has no preview,
ImageReader, CPU pixel-frame queue, transport, OBS receiver, or shared camera
object. Logical rear routes are the default; physical output routes are available
for logical multi-camera devices, and IDs listed independently by Camera2 can be
attempted as standalone routes. The screen stops the run when the app leaves the
foreground and caps a run at five minutes.

The experiment records capture sensor timestamp samples, encoded presentation
timestamp samples, capture/encoder cadence, dropped-frame estimates, Camera2
capture failures, keyframe cadence, codec output dimensions/crop/profile/level,
bitrate, CPU, thermal status, and battery state. The application frame queue is
zero because output is consumed directly from the encoder callback and released;
the internal MediaCodec queue depth and GPU utilization are not exposed by the
public APIs used here. Timestamp streams remain separate because their clock
bases have not been qualified for latency subtraction.

This is a measurement harness, not a lasting choice between Camera2 and CameraX.
Repeated runtime evidence now validates direct Camera2 at Samsung 1080p30 and
Xiaomi 720p30, including logical-camera physical outputs 3 and 6. Q-003 remains
open because no CameraX or Camera2-interop comparison has been run. The Phase 4
prototype can use this working direct path behind a narrow capture boundary
without making it the permanent capture-layer decision. The Xiaomi 1920×1088
backing/crop or other GPU alignment hypothesis is not implemented or proven.
LAN transport is the next product slice; OBS ingest, controls, audio, and
multi-camera operation remain later slices.

## Phase 4 Fixed-Endpoint Prototype Boundary (2026-09-27)

The one-camera Phase 3 session can optionally create one `EncodedAccessUnitSink`
and one `RtpH264Sender`. The sink copies only compressed MediaCodec output into
pooled storage, assembles callback fragments into complete access units, keeps
PTS/keyframe flags, and updates codec configuration from codec-config buffers
and output-format CSD. It enqueues without socket I/O on the camera/encoder
handler. A run owns the sink, queue, socket, sender thread, stream SSRC, and
counters; no singleton camera or shared stream state is introduced.

The sender uses a 512 KiB / 500 ms / 24-unit queue and 2 MiB per-access-unit
limit. Overflow or an encoder configuration change flushes queued access units
and waits for a keyframe. Recovery sends the cached SPS/PPS before the next IDR.
RTP/UDP, H.264 packetization, timestamp mapping, and the fixed IPv4 endpoint are
isolated from capture ownership and from discovery/control.

`tools/windows-rtp-receiver` is a standalone counter-only development receiver.
It validates one RTP stream, reassembles the Phase 4 H.264 packetization subset,
and keeps one 2 MiB / 500 ms in-progress access-unit buffer. Its receive loop is
synchronous and has no additional managed packet queue. It does not call OBS,
decode, or display video. Discovery, reconnect signaling, multi-camera state,
and a permanent protocol decision remain outside this prototype boundary.

## Phase 5 Transport-Neutral Decode → OBS Boundary (2026-09-30)

The earlier Phase 1/4 boundaries above are historical snapshots. The C# RTP
receiver now publishes complete owned `EncodedVideoAccessUnit` snapshots,
caches SPS/PPS and signals discontinuity/session generation. Its optional
`EncodedAuPipe` is bounded to four AUs / 4 MiB / 100 ms and isolates IPC writes
from the network receive loop. Counter-only mode remains available.

Each native source owns a `VideoSession`, one cancelable pipe/decode worker,
`VideoDecoder` and a single latest owned `DecodedVideoFrame`. Source destruction
joins the worker; no decoder thread retains receive/reassembly buffers or OBS
GPU objects. Input is H.264 Annex-B plus owned configuration and exact PTS. Output
is cropped 8-bit I420 with explicit color range/matrix and exact source PTS.

The stable `camsure_camera` type uses OBS async unbuffered video. Its video tick
submits the latest frame via `obs_source_output_video`; actual dimensions come
from that frame, not diagnostic resolution properties. Diagnostic mode uses
async RGBA and remains independent per instance. Local PTS epochs map by an
offset plus microseconds-to-nanoseconds conversion, without claiming wall-clock
synchronization. No USB or audio is implemented.

The required standalone receiver is a development transport process, not a
preview hop. A USB adapter can publish the same local AU envelope without
changing decoder or OBS frame code. See [the detailed boundaries](DECODE_OBS_REPORT.md)
and TESTING.md section 19. Samsung one-phone OBS baseline is accepted with
limitations; physical decoder metrics and calibrated latency remain unmeasured.

## USB Network Mode Boundary (2026-09-30)

USB Network Mode is implemented with physical qualification pending. Existing
Camera2/MediaCodec -> compressed sink -> RTP packetizer uses an explicitly bound
local IPv4 DatagramSocket over manually enabled Android USB tethering. Windows
helper binds the selected adapter IPv4 and rejects foreign peer addresses before
RTP parsing. Both modes publish the unchanged EncodedVideoAccessUnit into the
shared pipe/VideoSession/decoder/native OBS path. LAN defaults are retained.
Each USB run owns its socket, bounded queue, sender and link-monitor worker.
Address/index/prefix loss or ambiguous peer route aborts the run. Windows helper
terminates on adapter loss; reconnect requires reselection and fresh helper/phone
stream, SSRC/generation/configuration/IDR. No second media pipeline, privileged
tether activation, ADB/debugging or native USB protocol is introduced. Actual
limits, ownership, telemetry and polling/OEM limitations are in
[completion report](USB_NETWORK_REPORT.md).

Camera overlay follow-up (2026-10-01): the main tools icon toggles an attached transparent Settings shortcut. Back collapses tools before exiting. Endpoints and setup-error details live in Settings; the overlay does not create, stop or replace a camera/transport owner. Future zoom/torch/switch controls can extend this tools container.

Managed-source pipe correction (2026-10-01): inherited pipe defaults are replaced on Start with a persisted camsure-auto-<OBS source UUID> identity. Automatic duplicates derive a new UUID pipe; restored sources retain theirs. Explicit custom pipes/external receiver defaults stay compatible. Distinct media ports remain required.

## Phone zoom — 2026-10-04

Existing camera owner retains its repeating builder. Phone slider changes are
clamped to advertised API30+ zoom ratio or active-array center crop fallback.
One pending 50ms update coalesces input on the camera handler; no session restart.
Physical-output routes remain unavailable pending per-physical qualification.
Zoom survives same-route preview/stream transitions and resets on route change.
Requested/reported ratio and crop are sampled in JSON; Q-002 remains open.

## OBS remote zoom — 2026-10-04

Source owns native ZoomControl alongside VideoSession/AudioSession. Its worker
polls the receiver's dedicated duplex named pipe, retaining one current state
and one pending value. Properties submit only user changes; property refresh
and scene settings do not replay zoom. Destruction cancels/joins overlapped I/O.

Receiver ZoomControl owns a TCP listener bound to the selected media address/
port and a current-user-only local IPC server. ObserveVideo updates at most
once per 200ms plus epoch changes, only after complete video AUs. IP/SSRC/epoch
and fresh connection nonce isolate phones. Fixed-size lockstep exchanges run
on independent tasks at about 10Hz. One pending command expires after 500ms;
network reads/writes time out at 2s/1s. Media/control state becomes unavailable
after 1.5s without activity. No old command replays after reconnect.

Android RemoteZoomClient opens outbound TCP only during streaming, binding and
revalidating the explicit USB link for USB mode. It reports advertised limits,
requested/submitted/reported ratios and errors. Camera handler validates the
request and a one-second connection/deadline guard before applying the existing
repeating builder. Stop/failure/background closes control independently of media.
Phone tools follow remote requests and retain the same-route value on Stop.
The H.264 AU envelope, decoder, audio and OBS frame boundary remain unchanged.
