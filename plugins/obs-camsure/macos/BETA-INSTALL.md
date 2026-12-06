# CamSure v1.0.0 — macOS Wi-Fi OBS Plugin

1. Unzip this folder and quit OBS.
2. In Finder, choose **Go → Go to Folder** and enter
   `~/Library/Application Support/obs-studio/plugins`. If the plugins folder
   is missing, open `~/Library/Application Support/obs-studio` and create it.
3. Copy `obs-camsure.plugin` into the plugins folder. Open Intel OBS Studio
   33.0.3 and add **CamSure Camera** under **Sources**. Name it **Cam A**.
4. Put the phone and Mac on the same Wi-Fi. In the updated CamSure Android
   app, select **Cam A** under the wireless camera slots and tap **Start**.
5. Open **Tools → CamSure Camera Cues** (or **Docks → CamSure**) in OBS. Use
   **Send cue** below a camera row to send a quick instruction or shot
   request. The phone shows its compact OBS tally badge with a speech-bubble
   reply button in the bottom HUD bar, and camera replies appear beside the cue
   in the dock.

Note: macOS v1.0.0 supports Wi-Fi H.264 video (VideoToolbox), wireless phone
microphone audio (enable **Send microphone to OBS** on the phone and **Receive
phone microphone** in the OBS source properties), Bonjour discovery, OBS tally,
crew cues, OBS dock, and remote camera controls.

This is an ad-hoc-signed test build. If OBS reports that macOS quarantined
the downloaded plugin, first confirm the ZIP came from your CamSure GitHub
Actions run. Then quit OBS and run this command in Terminal to clear the
download marker from the installed test plugin:

```sh
xattr -dr com.apple.quarantine "$HOME/Library/Application Support/obs-studio/plugins/obs-camsure.plugin"
```

Try 720p/30, then select 1080p/30 on a phone that offers it. At each
resolution, record ten minutes and check motion, drops and recovery after a
brief Wi-Fi interruption. Save the recording and OBS log if anything fails.
