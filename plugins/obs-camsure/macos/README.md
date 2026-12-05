# CamSure Wi-Fi for Intel Macs

This is the CamSure OBS source for Intel macOS Ventura 13 and later. First
acceptance targets are one Android camera at 720p/30 and 1080p/30 on Wi-Fi.
Use the Android build with Automatic Wireless camera slots. The current
Android build also enables keyframe requests after packet loss, tally, identify,
phone health, and capability-gated controls in the optional CamSure dock.
The macOS source receives video and optional phone microphone audio over Wi-Fi.
Enable **Receive phone microphone** in OBS source properties and **Send
microphone to OBS** on Android. The mixer controls the received audio.

## Build and install on the Mac

1. Put the [Intel build of OBS Studio](https://obsproject.com/download) in
   Applications and open it once. Then quit OBS.
2. If the Apple command-line tools are missing, run `xcode-select --install`
   in Terminal and complete the installer. Install
   [CMake 3.28 or newer](https://cmake.org/download/) by moving CMake.app into
   Applications. Both are free.
3. Open Terminal in this folder, the one with `CMakeLists.txt`, then run:

   ```sh
   /Applications/CMake.app/Contents/bin/cmake -S . -B build-intel -DCMAKE_BUILD_TYPE=Release
   /Applications/CMake.app/Contents/bin/cmake --build build-intel --parallel
   /Applications/CMake.app/Contents/bin/ctest --test-dir build-intel --output-on-failure
   /Applications/CMake.app/Contents/bin/cmake --install build-intel --prefix "$HOME/Library/Application Support/obs-studio/plugins"
   ```

   Run the commands in order and stop if any reports an error. The first step
   downloads headers for the installed OBS release. Set
   `-DCAMSURE_OBS_APP=/path/to/OBS.app` when OBS is elsewhere or
   `-DCAMSURE_OBS_SOURCE=/path/to/obs-studio` to use a matching source checkout.
   The resulting `obs-camsure.plugin` is signed locally for development and
   installed for the current user.

   The GitHub build enables the dock. To enable it in a local build, configure
   with `-DCAMSURE_MAC_ENABLE_DOCK=ON` and point `CMAKE_PREFIX_PATH` at the Qt
   SDK matching the installed OBS release.

## Test with a phone

1. Open OBS. In **Sources**, add **CamSure Camera** and name it **Cam A**.
2. Connect the Mac and Android phone to the same Wi-Fi. In the CamSure Android
   app, choose **Cam A** under the wireless camera slots, choose 720p/30,
   and press **Start**. OBS should show live video.
3. Record for ten minutes. Repeat at 1080p/30 if the phone offers that mode.
   Check motion, orientation, and whether the image
   stays live. Turn the phone's Wi-Fi off briefly and back on while CamSure is
   open. Check whether the same slot and feed recover. Also try Stop and Start
   in the OBS source properties.
4. Save the recording and the OBS log via **Help → Log Files → Show Log Files**.
   Record the OBS version, phone model, video settings and recovery time.

To uninstall, quit OBS and move `obs-camsure.plugin` out of
`~/Library/Application Support/obs-studio/plugins`.
