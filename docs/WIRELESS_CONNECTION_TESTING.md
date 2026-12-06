# Automatic wireless camera slots

Implementation and host checks are separate from physical phone acceptance.
Install the matching APK and complete staged OBS package with OBS closed.

## Normal operation

1. In OBS add **CamSure Camera**, named **Cam A**. Add another named **Cam B**
   if required. New sources start reception automatically; no adapter, IP or
   port selection is needed. Saved automatic sources start when OBS loads them.
2. Keep PC and phone on a reachable local network. Open CamSure on the phone.
   Settings > Connection > Camera slot lists **PC · Cam A · Available**, etc.
   Discovery starts automatically. Choose a slot and return to the camera.
3. Press Start. A single free slot can select automatically on first use; a
   remembered assignment restores by PC/source identity. Choose explicitly when
   multiple slots exist. Other phones see a reserved slot as In use.
   **Sending** shows while the phone waits for a frame to reach OBS. **Live in OBS**
   confirms a recent frame for this stream. After a failure, **Reconnecting**
   searches for the same slot for up to 20 seconds.
4. Stop releases the assignment. OBS's Stop receiver stays stopped until Start
   receiver or the next source/OBS load. To change startup/mode settings, stop
   the receiver first. Microphone reception can be toggled while streaming.
   Renaming the source keeps its assignment identity;
   restart that receiver to refresh the advertised name.

## Advanced and compatibility

Disable **Automatic wireless** in stopped OBS source properties for explicit
adapter/port operation. Android **Advanced manual connection** exposes address
and wireless port for that manual receiver. Explicitly unmanaged sources retain
external receiver behavior. USB keeps its existing tethering/adapter workflow.
Normal automatic slots require the matching phone's reservation handshake.
Existing firewall policy must allow the packaged receiver, mDNS UDP 5353, UDP
media and existing optional TCP zoom; no firewall rules are changed here.

## Physical gate — NOT RUN

- New Cam A/B and saved OBS restart: no adapter/port actions; phone discovers
  both and sees friendly source/PC names. No Internet required. Record discovery
  and image-start times independently; inspect actual OBS output and counters.
- PC wired, PC wireless, both active, and multiple local adapters: each slot
  appears once; actual reachable endpoint is selected automatically. Repeat with
  WAN disconnected and cellular enabled on the phone. Check API26-29 single-host
  NSD separately from API34+ multi-address resolution.
- Two PCs, including a copied scene collection on differently named PCs: distinct
  choices. Two phones racing for Cam A: exactly one gets video ownership and the
  other gets a visible In use/rejection. Cam B remains independent. This does not
  qualify sustained multicamera performance.
- Restart app/OBS, change DHCP addresses, rename source and restart its receiver,
  duplicate/delete sources: identity survives restore/rename; duplicates are new
  slots. A missing remembered slot must not silently select a different camera.
- Start PC with no usable network, connect it afterward; allow ten seconds for
  interface refresh plus Android discovery. Disable one PC adapter while another
  remains: fresh discovery must select the reachable address. An active stream
  stays on its selected link until loss, then retries the same slot using current
  discovery results. Confirm the new endpoint can differ in address or port.
- Stop/background/failure/crash: release immediately where possible, otherwise
  expire within five seconds after the last renewal (scheduling can add delay).
  Brief packet interruption can recover while the lease remains valid. Sustained
  loss or receiver restart should restore the same slot and return to **Live in OBS**
  within the retry window if the slot becomes available. Check expiry, busy slots,
  and recovery cancellation by phone Stop, background, and surface destruction.
  OBS Stop must leave the helper stopped until the source is started or loaded.
- Block discovery or setup messages: show unavailable/error; no false Connected
  claim or unreserved video. Verify Advanced manual setup against a manual OBS
  receiver. Confirm ten-minute 720p/1080p video, optional microphone listening/
  cadence and per-source zoom using the existing independent acceptance gates.
- Confirm timed capture-only Diagnostics, manual/external receiver and explicit
  USB workflows still work. Keep sender, receiver, native OBS and physical
  evidence separate. A reserved slot does not prove OBS decoded/presented frames.

Host regressions: receiver `--self-test`, native lifecycle `--wireless-auto`,
`--managed`, `--managed-pair`, diagnostic lifecycle, receiver-process lifecycle,
and `tests/run-video-probe.ps1 -Audio -Wireless`. Android runs assembleDebug,
testDebugUnitTest and lintDebug, including protocol rejection, real UDP claim,
heartbeat, release and busy-slot tests. See dated evidence logs in docs/evidence.
