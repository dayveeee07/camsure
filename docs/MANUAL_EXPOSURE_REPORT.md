# Manual Exposure Foundation — 2026-10-06

Status: COMPLETE WITH LIMITATIONS. Implementation and host checks are separate
from the physical acceptance gate, which remains NOT RUN / OPEN.

## UI follow-up — independent selection (2026-10-06)

The combined Exposure editor described below is superseded at the control surface:
EV, ISO and Shutter now have independent selector tabs and individual editors.
EV selects AUTO; ISO/Shutter select MANUAL through the existing CameraControls.mode.
Switching ISO ↔ Shutter performs no mode command and preserves both values. The
backend, range validation, diagnostics, media paths and route policy remain unchanged.
Source/host verification is recorded in PROGRESS.md; physical acceptance remains OPEN.

## Implemented and exposure model

The existing Exposure editor now switches AUTO / MANUAL on supported routes.
AUTO retains EV compensation and AE lock, clears sensitivity, exposure-time and
frame-duration overrides, and restores AE ON. MANUAL sets AE OFF, submits ISO,
exact nanosecond exposure time and the selected frame period; EV is submitted as
zero and AE lock as false. Remembered AUTO EV/lock preferences return on AUTO.
WB, focus, torch and zoom remain independently owned by the existing controls.

ISO uses the actual sensitivity range. Shutter uses the intersection of the
sensor range and the selected frame period (33,333,333 ns at 30 fps). This avoids
offering long sensor exposures that would intentionally slow live video. The
full advertised sensor range remains in diagnostics. Both controls use the
existing ruler, with 1,001 logarithmic positions including exact endpoints;
integer ISO and exact selected nanoseconds are retained, with rounded reciprocal
shutter labels for presentation. These labels are not claims of exact sensor
timing. The driver can quantize the requested exposure and extend frame duration.

AUTO → MANUAL copies the latest capture result ISO/time pair, clamped to the
active limits. Missing/nonpositive ISO falls back to the advertised minimum;
missing/nonpositive time falls back to 16,666,667 ns clamped to the active range.
This minimizes brightness changes where results exist, without promising a
seamless transition. Tapping the already selected mode does not reseed values.

## Audit and runtime path

MainActivity.changeCameraControls → CameraControls.request/validate → the owner's
single pending 50 ms task → CameraControls.apply → setRepeatingRequest on the
existing capture session → captureCallback → ExperimentSnapshot → existing
RuntimeExperimentReportJson export. No parallel control architecture was added.

Before this slice, session setup in CameraToEncoderExperiment selected AE ON and
the plan FPS range; CameraControls applied EV/AE lock; captureCallback sampled
SENSOR_SENSITIVITY and SENSOR_EXPOSURE_TIME every 30 frames. Route-key changes in
MainActivity already reset selectedControls. Those ownership boundaries remain.
The result ISO/time pair is now refreshed every frame for transition seeding;
diagnostic snapshots remain sampled every 30 frames.

Updates change the existing builder/repeating request, with unchanged encoder,
transport, receiver and OBS ownership. No manual-exposure update invokes camera
session or codec recreation. Control inputs, successful repeating submissions,
failures and maximum submission duration are exported alongside existing cadence,
drops, capture failures and transport metrics. These are instrumentation for
physical stream-stability comparison, not a measured performance pass.

Closed/stopping owners reject inputs; UI is disabled while preparing/stopping.
Submission failures retain an explicit error and restore the previous builder
values without an automatic restart. Restoration itself is guarded against
exceptions. Requested state may differ from active state after rejection; inspect
the submitted keys and sensor result rather than relying on the requested label.

## Capability gating and Camera2 keys

Manual exposure requires a logical/standalone route, MANUAL_SENSOR capability,
AE OFF and ON modes, valid positive sensitivity/time ranges, and available
request keys for AE mode, sensitivity, exposure time and frame duration.
Missing characteristics/ranges/keys or a range incompatible with the selected
frame period fails closed to AUTO. Physical-output routes still receive no
control characteristics; metadata alone does not enable their controls.

Characteristics: REQUEST_AVAILABLE_CAPABILITIES,
CONTROL_AE_AVAILABLE_MODES, SENSOR_INFO_SENSITIVITY_RANGE,
SENSOR_INFO_EXPOSURE_TIME_RANGE, availableCaptureRequestKeys; existing
CONTROL_AE_COMPENSATION_RANGE/STEP and CONTROL_AE_LOCK_AVAILABLE remain.

Requests/results: CONTROL_AE_MODE, SENSOR_SENSITIVITY, SENSOR_EXPOSURE_TIME,
SENSOR_FRAME_DURATION, CONTROL_AE_EXPOSURE_COMPENSATION and CONTROL_AE_LOCK.
CONTROL_MODE remains AUTO so existing AF/AWB ownership is preserved.
See the official [Camera2 request reference](https://developer.android.com/reference/android/hardware/camera2/CaptureRequest).

## Requested / submitted / result telemetry

- lastSampledRequestedCameraControls: validated requested exposureMode, iso,
  exposureTimeNs and existing controls. Requested values are clamped intent,
  not the unvalidated raw slider input.
- lastSampledSubmittedExposure: keys from the exact CaptureRequest associated
  with the sampled result (AE mode uses the Camera2 numeric enum, 0=OFF/1=ON).
  This correlates submission/result even when newer intent is queued.
- lastSampledReportedCameraControls: result AE mode, ISO, exposure time, frame
  duration, EV and lock, with existing focus/WB/flash results.
- Existing lastSampledSensorSensitivityIso / lastSampledSensorExposureTimeNs
  preserve independently reported numeric sensor values.
- exposureCapability: manual limits and full sensor ISO/time ranges.
- cameraControlInputs / cameraControlSubmissions / cameraControlFailures /
  cameraControlSubmissionMaxNs: counters and maximum submission timing.

Successful repeating submission is not proof of sensor application. Reports are
latest samples, not a full per-adjustment history; use separate exports/logs for
recorded checkpoints. Missing camera reports remain null, not fabricated values.

## Route/lens behavior

An explicit route-key change resets controls to AUTO before the next owner.
The new owner queries its route and validates state before the first request.
Same-route preview/stream transitions may retain manual intent; it is revalidated
against the new owner's ranges/frame period. Unsupported routes clear sensor
values and fall back to AUTO. Session AE/AWB locks and torch retain their existing
reset policy. A live lens change retains the existing intentional pipeline
handoff/interruption; that is distinct from uninterrupted ISO/shutter updates.

## Changed files

- apps/android/app/src/main/java/com/camsure/profiler/control/Exposure.kt:
  pure capability, validation, transitions, request plan and slider formatting.
- apps/android/app/src/main/java/com/camsure/profiler/control/CameraControls.kt:
  authoritative exposure mode/values, active-route discovery and Camera2 keys.
- apps/android/app/src/main/java/com/camsure/profiler/phase3/CameraToEncoderExperiment.kt:
  selected frame-period constraint, result seeding, correlated telemetry/counters.
- apps/android/app/src/main/java/com/camsure/profiler/ui/MainActivity.kt:
  existing Exposure editor/readout extended with mode, ISO and shutter rulers.
- apps/android/app/src/test/java/com/camsure/profiler/control/ExposureTest.kt:
  capability/missing/invalid ranges, bounds, transitions, request ownership,
  cross-route validation, fallback and slider/label tests.
- apps/android/REPORT_SCHEMA.md: additive diagnostic field descriptions.
- docs/DECISIONS.md, docs/ARCHITECTURE.md, docs/PROGRESS.md, docs/TESTING.md:
  narrow implementation policy/status and physical acceptance procedure.
- docs/MANUAL_EXPOSURE_REPORT.md and docs/evidence/2026-10-06-manual-exposure-build-tests.log:
  this report and verification evidence.

Existing unrelated dirty files were preserved; no commit, push or device install.

## Verification and limitations

Source/build: assembleDebug and lintDebug PASS. Host/unit: all 30 tests PASS,
including 12 ExposureTest cases, zero failures/errors. Final run: 1m14s, offline
Gradle. Evidence: evidence/2026-10-06-manual-exposure-build-tests.log.
Existing deprecation warnings remain; no lint errors. PROGRESS.md records the result.
Host tests validate pure control logic; they cannot prove device Camera2 behavior.
Physical Samsung SM-X115 and Xiaomi 2406APNFAG testing remains NOT RUN, including
preview readability, visible exposure response, restored AE, focus/zoom/WB/torch
regression, LAN/USB video/audio continuity and cadence/thermal comparison.
Follow the manual-exposure checklist in TESTING.md before closing acceptance.

The older 2026-09-27 capability exports advertise manual sensor ranges on both
phones' logical cameras. Samsung rear/front ISO: 100–1600 / 100–800;
Xiaomi rear/front ISO: 72–12800 / 50–3200. These older metadata reports do not
prove today's request-key gate or manual application. Runtime discovery governs.
Physical-output routes remain unqualified; other OEMs and API26–35 remain open.
No remote ISO/shutter/mode commands, generic protocol, priority modes, Android16
hybrid AE, histogram, zebra, false color, 4K/HDR or exposure algorithm was added.

Regressions: none established by host checks; physical regressions are untested.
Next: complete this device checklist, then Correlated Telemetry + Two-Camera
Reliability Qualification, before expanding remote exposure controls. Do not
automatically implement that next slice.
