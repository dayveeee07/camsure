# Set up CamSure

Use matching builds of `CamSure-Setup-1.0.0-x64.exe` from
`release/v1.0.0/windows/` (or `plugins/obs-camsure/dist/`) and `CamSure-v1.0.0.apk` from
`release/v1.0.0/android/` (or `app-release.apk` from
`apps/android/app/build/outputs/apk/release/`).

## Get your first picture in OBS

1. Install OBS Studio x64 on Windows. Close OBS, run the CamSure installer, and
   follow the setup prompts. The installer includes the receiver and its runtime.
2. Copy the APK to a phone running Android 8.0 or newer. Open it in the phone’s
   Files app and install it. If prompted, allow **Install unknown apps** for that
   Files app. Open CamSure and allow camera access.
3. Connect the phone and PC to the same local network. Open OBS and add
   **Sources > + > CamSure Camera**. Give it a name you’ll recognize on the phone,
   such as **Pulpit Camera**. A new source starts listening automatically.
4. On the phone, go to **Settings > Connection > Camera slot** and select your
   PC and camera. When there’s one available slot, CamSure can select it on first use.
   Return to the camera preview and tap **Start (▶)**.
5. Look for **Live in OBS** on the phone and a moving picture in OBS. Keep CamSure
   in the foreground. It can retry the same camera slot during a temporary loss.
   Tap **Stop (■)** on the phone when finished.

For another camera, add another **CamSure Camera** source and choose its name on
the second phone. Each automatic source has its own receiver.

Open **Docks > CamSure** to check each camera’s connection and microphone
status and adjust zoom on supported lenses.

## Add microphone audio

1. On the phone, open **Settings > Microphone** and turn on **Send microphone to
   OBS**. Allow microphone access and choose an input before starting the stream.
2. In that camera’s OBS properties, turn on **Receive phone microphone**. Look
   for **Receiving audio** and check the source’s meter in the OBS Audio Mixer.
3. Use **Mute microphone** on the phone to mute the sent audio, or use OBS’s mixer
   controls to mute, listen to, or adjust that camera’s audio in OBS.

## If something is missing

- **CamSure Camera is missing in OBS.** Close OBS and run the Windows setup again.
  If the source still doesn’t appear, check **Help > Log Files > View Current Log**.
- **The phone can’t find the camera.** Keep OBS open and check the CamSure source
  status. If you stopped its receiver, select **Start receiver**. Check that both
  devices share a local network. If Windows Firewall prompts, allow the packaged
  receiver on the appropriate private network.
- **The slot is in use.** Stop the other phone or select a different camera slot.
- **OBS is waiting for the phone microphone.** Check **Send microphone to OBS**,
  the selected phone input, and **Mute microphone**. The phone’s Microphone section
  shows which input is sending audio or why it’s unavailable.
- **The APK won’t install as an update.** Use a build signed with the same key.
  Uninstalling the older app clears its saved settings and local app data.

## Advanced and alternate setups

- **Use an existing external source or enter a PC address manually.** See
  [wireless connection settings](docs/WIRELESS_CONNECTION_TESTING.md#advanced-and-compatibility).
  An older source can also be converted by enabling **Manage receiver in OBS**
  and **Automatic wireless** in its properties while the receiver is stopped.
- **Connect over a USB cable.** CamSure uses Android USB tethering. Follow the
  [USB Network setup](docs/USB_NETWORK_TESTING.md).
- **Install the plugin by copying files.** Close OBS, install the .NET 10 Runtime
  for Windows x64, and copy the complete `plugins/obs-camsure/stage/obs-camsure`
  folder into
  `C:\ProgramData\obs-studio\plugins\`. Keep the `bin` and `data` folders together
  so the DLL is at `obs-camsure\bin\64bit\obs-camsure.dll`.

For Windows updates or uninstall, close OBS first. The installer’s uninstall
entry is **Windows Settings > Apps > Installed apps > CamSure OBS Plugin**.
