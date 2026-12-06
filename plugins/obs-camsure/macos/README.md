# CamSure Wi-Fi for Intel Macs

This is the CamSure OBS source for Intel macOS Ventura 13 and later. First
acceptance targets are one Android camera at 720p/30 and 1080p/30 on Wi-Fi.
Use the existing
Android build with Automatic Wireless camera slots. The Mac build handles video,
discovery and the CamSure dock, including tally and two-way crew cues.

## Build and install on the Mac

1. Put the [Intel build of OBS Studio](https://obsproject.com/download) in
   Applications and open it once. Then quit OBS.
2. If the Apple command-line tools are missing, run `xcode-select --install`
   in Terminal and complete the installer. Install
   [CMake 3.28 or newer](https://cmake.org/download/) by moving CMake.app into
   Applications. Get the Qt build dependencies matching your OBS release.
   For OBS 33.0.3, use the Intel Qt archive in the
   [2026-10-23 OBS dependencies release](https://github.com/obsproject/obs-deps/releases/tag/2026-10-23).
   Extract it and find the directory containing `Qt6Config.cmake`.
3. Open Terminal in this folder, the one with `CMakeLists.txt`, then run:

   ```sh
   /Applications/CMake.app/Contents/bin/cmake -S . -B build-intel -DCMAKE_BUILD_TYPE=Release \
     -DCAMSURE_MAC_ENABLE_DOCK=ON -DQt6_DIR="/path/to/Qt6"
   /Applications/CMake.app/Contents/bin/cmake --build build-intel --parallel
   /Applications/CMake.app/Contents/bin/ctest --test-dir build-intel --output-on-failure
   /Applications/CMake.app/Contents/bin/cmake --install build-intel --prefix "$HOME/Library/Application Support/obs-studio/plugins"
   ```

   Run the commands in order and stop if any reports an error. If building from
   the standalone `CamSure-Mac-Intel-WiFi-build-kit.zip`, keep the unpacked
   `macos/` and `src/` sibling folders together and open Terminal inside
   `macos/` (the folder with `CMakeLists.txt`). The first step
   downloads headers for the installed OBS release. Set
   `-DCAMSURE_OBS_APP=/path/to/OBS.app` when OBS is elsewhere or
   `-DCAMSURE_OBS_SOURCE=/path/to/obs-studio` to use a matching source checkout.
   The resulting `obs-camsure.plugin` is signed locally for development and
   installed for the current user.

## Test with a phone

1. Open OBS. In **Sources**, add **CamSure Camera** and name it **Cam A**.
2. Connect the Mac and Android phone to the same Wi-Fi. In the CamSure Android
   app, choose **Cam A** under the wireless camera slots, choose 720p/30,
   and press **Start**. OBS should show live video.
3. Open **Tools → CamSure Camera Cues** (or **Docks → CamSure**) and use
   **Send cue** on a camera row to verify tally, shot cues, and phone replies
   following `docs/TESTING.md`.
4. Record for ten minutes. Repeat at 1080p/30 if the phone offers that mode.
   Check motion, orientation, and whether the image
   stays live. Turn the phone's Wi-Fi off briefly and back on while CamSure is
   open. Check whether the same slot and feed recover. Also try Stop and Start
   in the OBS source properties.
5. Save the recording and the OBS log via **Help → Log Files → Show Log Files**.
   Record the OBS version, phone model, video settings and recovery time.

To uninstall, quit OBS and move `obs-camsure.plugin` out of
`~/Library/Application Support/obs-studio/plugins`.
