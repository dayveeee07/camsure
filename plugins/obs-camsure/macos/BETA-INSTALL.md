# CamSure Intel Mac Wi-Fi test build

1. Unzip this folder and quit OBS.
2. In Finder, choose **Go → Go to Folder** and enter
   `~/Library/Application Support/obs-studio/plugins`. If the plugins folder
   is missing, open `~/Library/Application Support/obs-studio` and create it.
3. Copy `obs-camsure.plugin` into the plugins folder. Open Intel OBS Studio
   33.0.3 and add **CamSure Camera** under **Sources**. Name it **Cam A**.
4. Put the phone and Mac on the same Wi-Fi. In the existing CamSure Android
   app, select **Cam A** under the wireless camera slots and tap **Start**.

Open **Docks → CamSure** for the camera's connection, tally, phone health,
**Identify**, and remote controls supported by its active lens. Use a recent
CamSure Android build for these features and faster keyframe recovery.

To use the phone microphone, enable **Receive phone microphone** in the
**CamSure Camera** source properties. On Android, enable **Send microphone
to OBS**, grant permission, and start streaming. Use the CamSure source's
channel in the OBS Audio Mixer for level, mute, monitoring, and sync offset.
The OBS receive toggle can be changed while video is live.

This is an ad-hoc-signed test build. If OBS reports that macOS quarantined
the downloaded plugin, first confirm the ZIP came from your CamSure GitHub
Actions run. Then quit OBS and run this command in Terminal to clear the
download marker from the installed test plugin:

```sh
xattr -dr com.apple.quarantine "$HOME/Library/Application Support/obs-studio/plugins/obs-camsure.plugin"
```

Try 720p/30, then select 1080p/30 on a phone that offers it. At each
resolution, record ten minutes and check motion, drops and recovery after a
brief Wi-Fi interruption. In the dock, check Identify and at least one control
the phone supports. Save the recording and OBS log if anything fails.
With the microphone enabled, record a visible clap to check sync. Toggle
reception off and back on during the recording to check that video continues.
