# CamSure native OBS plugin

The [macOS Wi-Fi build guide](macos/README.md) covers the Intel Ventura
development build and real-phone acceptance.

## Easy Windows installation

Close OBS and run `dist/CamSure-Setup-0.1.0-x64.exe`. Accept the Windows
administrator prompt, select Install, then Finish. Open OBS and add **CamSure
Camera**. Setup installs the complete plugin in ProgramData and bundles a private
.NET runtime; a separate .NET installation and manual folder copying are unnecessary.
Windows Settings > Apps > Installed apps > **CamSure OBS Plugin** provides uninstall.
Setup/update/uninstall block while OBS or a CamSure receiver runs. Scenes/profiles
and other plugins are untouched. The installer is an unsigned development build;
new-PC real-camera acceptance and public-release signing/source compliance remain open.

Developer build (existing native CMake preset must already be configured):

~~~powershell
./build-installer.ps1 -IsccPath 'C:/path/to/Inno Setup 6/ISCC.exe'
~~~

Requires PowerShell 7, Inno Setup 6.7+ and the existing native/.NET build tools. The script builds
the current native plugin, stages all decoder dependencies/notices, publishes a
self-contained win-x64 receiver, copies that exact runtime's license/notices,
runs receiver self-tests and records SHA256 hashes in `package-manifest.json`.
Each build uses a fresh ignored `build-installer/package-*` directory, leaving
the manual stage/data receiver and installed plugin intact. Output is under `dist/`.
No runtime download or firewall changes occur during setup. If Windows prompts,
allow the receiver on the appropriate private local network.

For isolated acceptance, build with `-TestPackage`, then run
`./installer/test-installer.ps1`. This separate executable installs only to
`build-installer/test-install`, without elevation or Apps registration. It exercises
OBS-running blocks, fixed destination, payload hashes, private receiver launch,
update and uninstall while preserving an unrelated file. Inspect/remove the
leftover test sentinel before another run. Never distribute the test executable.

## Connection setup inside OBS

New CamSure Camera sources default to automatic wireless reception. Name the
sources **Cam A**, **Cam B**, etc.; saved automatic sources also start with OBS.
On Android select the named camera slot and press Start. No adapter/IP/port entry.
Stop receiver remains stopped until Start or the next source/OBS load. Disable
Automatic wireless while stopped for Advanced manual adapter/port operation.
Existing explicitly unmanaged sources retain their external receiver workflow.
USB Network retains explicit tethering adapter selection and Start receiver.
USB resolves the phone address automatically; Advanced retains manual peer and port setup.
Existing saved manual USB peers and external receiver scenes remain compatible. Detailed setup and separate
physical acceptance: ../../docs/WIRELESS_CONNECTION_TESTING.md and ../../docs/OBS_CONNECTION_TESTING.md.

Open **Docks > CamSure** to see connection and microphone status for each
CamSure source in the current scene collection. Adjust zoom there when the
connected camera supports it. Open the source properties for setup and diagnostics.

Before native build/stage, run `./package-receiver.ps1` from this directory to
publish the existing receiver into `data/receiver`. The manual stage needs Windows x64
.NET 10 runtime, but no SDK or PowerShell. Install the entire staged folder with
OBS closed. The setup executable above includes its own private runtime instead.

Registers **CamSure Camera**, with independent per-instance diagnostic output.
The optional **Real camera video** mode receives transport-neutral H.264 access
units through a local named pipe, decodes with FFmpeg, and submits owned I420
frames through native OBS async video. Host synthetic tests and the user-observed
Samsung ten-minute real-video/recovery baseline pass with limitations. See
../../docs/DECODE_OBS_REPORT.md and ../../docs/TESTING.md, section 19.

## Windows prerequisites

- Windows x64 and OBS Studio x64. Tested runtime: OBS 32.2.2.
- Visual Studio 2022 with Desktop development with C++, MSVC, and Windows SDK
  10.0.20348 or newer; or the tested Visual Studio 2026 preset.
- CMake 3.30.5 or newer for VS 2022. VS 2026 requires a CMake version
  supporting that generator; tested with 4.3.2.
- Internet for the first configure. Runtime diagnostics operate offline.

The official template bootstraps hash-pinned OBS 31.1.1 sources and obs-deps
2025-07-11 into .deps, then builds/installs SDK development artifacts locally.
The standard Windows presets build the dock against the SDK's Qt and OBS frontend
API. The installed plugin uses the Qt and frontend libraries provided by OBS.
Reconfigure an existing build with the preset to enable the dock. For a source-only
build, pass `-DENABLE_FRONTEND_API=OFF -DENABLE_QT=OFF` during configure.
Do not install the SDK's obs.dll into your OBS runtime.

## Configure / build / stage

From this directory in PowerShell:

~~~powershell
cmake --preset windows-vs2026-x64 -DCAMSURE_BUILD_TESTS=ON
cmake --build --preset windows-vs2026-x64
cmake --install build_vs2026 --config RelWithDebInfo --prefix stage
~~~

For Visual Studio 2022 use windows-x64 and build_x64 instead.
Do not reuse a build directory across different generators.

Outputs:

~~~text
build_vs2026/RelWithDebInfo/obs-camsure.dll
build_vs2026/RelWithDebInfo/obs-camsure.pdb
stage/obs-camsure/bin/64bit/obs-camsure.dll
stage/obs-camsure/bin/64bit/obs-camsure.pdb
stage/obs-camsure/data/locale/en-US.ini
~~~

The stage tree is the installable package, not an OBS installation. Generated
builds, SDK downloads, stage files, and local build numbers are ignored by Git.
No commit or remote is created by the build.

## Install for manual testing

Close OBS normally first. Copy the staged **obs-camsure** folder into:

~~~text
C:/ProgramData/obs-studio/plugins/obs-camsure/
~~~

The final DLL path must be:

~~~text
C:/ProgramData/obs-studio/plugins/obs-camsure/bin/64bit/obs-camsure.dll
~~~

And the locale must be:

~~~text
C:/ProgramData/obs-studio/plugins/obs-camsure/data/locale/en-US.ini
~~~

A copy to ProgramData may require elevated permission. Keep the PDB for diagnosis.
Do not replace OBS core DLLs. Start OBS and check Help > Log Files > View Current Log
for "[CamSure] Plugin loaded (0.1.0)". Add a source using Sources > + > CamSure Camera.
Use **Create new** four times; Add Existing intentionally shares an existing source.

Use a dedicated test scene collection and follow ../../docs/TESTING.md, section 15.
To uninstall, close OBS and remove only the installed obs-camsure folder.
Installed at this path on 2026-09-27; the user confirmed plugin loading and the primary four-source/save/restart test passed. See ../../docs/PROGRESS.md.

## Native lifecycle probe

This console test uses real installed libobs and D3D11 GPU output/readback.
It does not automate the OBS frontend or touch profiles/scene collections.
Run from this plugin directory:

~~~powershell
$pluginRoot = (Get-Location).Path
$obsBin = 'C:/Program Files/obs-studio/bin/64bit'
$oldPath = $env:PATH
$env:PATH = "$obsBin;$oldPath"
Push-Location $obsBin
try {
    & "$pluginRoot/build_vs2026/RelWithDebInfo/camsure-lifecycle-test.exe" "$pluginRoot/build_vs2026/RelWithDebInfo/obs-camsure.dll" "$pluginRoot/data"
    if ($LASTEXITCODE -ne 0) { throw "CamSure lifecycle probe failed: $LASTEXITCODE" }
} finally {
    Pop-Location
    $env:PATH = $oldPath
}
~~~

Checks: four distinct GPU-rendered diagnostics, name/resolution isolation,
FPS/pattern save/load, independent duplication, rename, enable cycle, deletion with
surviving sources, recreation, and clean shutdown. The probe excludes the animated
marker from image comparisons. It does not measure effective FPS, validate visual
layout, perform a memory soak, switch frontend scenes, or restart OBS.

## Ownership and limitations

Each source owns its settings, mutex, bounded animation clock, diagnostic image,
and optional pipe/decoder session. Decoded output keeps at most one latest frame.
Only the diagnostic ID allocator is shared. OBS owns source lifetime and settings
persistence. See ../../docs/ARCHITECTURE.md for callback execution paths.

Test resolutions describe source dimensions; the diagnostic image is generated
at 640x360 and scaled. FPS sets marker cadence, capped by OBS FPS.
Names persist exactly in OBS; diagnostics display the first 32 ASCII characters
in uppercase, substituting unsupported glyphs. Process-local instance IDs are
not persistent device identities.

## Upstream provenance

CMake foundation and .clang-format come from the official
[OBS Plugin Template](https://github.com/obsproject/obs-plugintemplate/tree/3e7d7ac3b5342cd7d9b88890b9c70b472d1520fc).
Platform helper files are retained unchanged; this does not establish Linux/macOS
support. Changes are limited to metadata, Windows presets, source targets and tests.

Plugin and tests use GPL-2.0-or-later; see LICENSE and D-019. The bundled FFmpeg
runtime is GPL-3.0-or-later; see data/licenses/README.md and D-021 for distribution
requirements. Install the entire staged folder, including its five runtime DLLs
and license notices. Runtime code and
bitmap glyphs are original CamSure implementation. No camera-project code was copied.
Official API references:
[Source API](https://docs.obsproject.com/reference-sources),
[Graphics](https://docs.obsproject.com/graphics).

## Real video and host regression

In OBS, enable **Real camera video** and set **Local AU pipe** to
`camsure-camera-1`. From the repository root, build the receiver and run:

```powershell
dotnet run --project tools/windows-rtp-receiver/CamSure.RtpReceiver.csproj -- --port 5004 --obs-pipe camsure-camera-1
```

Start the Android LAN camera experiment against this PC. Follow TESTING section
19 for visual, timing, stop/restart, and ten-minute acceptance. The installed
build was refreshed on 2026-09-30; the user subsequently confirmed the Samsung
real-video, ten-minute and stream/source/OBS recovery tests passed.

For the synthetic encoder/RTP/pipe/decoder/native OBS GPU regression, run from
the repository root after building both projects with native tests enabled:

```powershell
./plugins/obs-camsure/tests/run-video-probe.ps1
```

This probe includes induced loss, sender restart, pipe teardown, and source
removal. Its synthetic result does not close physical camera acceptance.

## Remote zoom (2026-10-04)

Use the matched updated Android APK and receiver/plugin package. Start reception
and the phone stream, then open the CamSure Camera source properties. Camera zoom
uses the phone's advertised range; Reset zoom returns to clamped 1x. Status shows
requested, submitted and reported ratios separately. Physical-output routes are
currently unavailable. Zoom is per source, including external receivers with the
matching AU pipe. TCP on the selected media port must be permitted by the relevant
firewall profile. UDP video/audio remain independent; failed zoom does not stop
video. Scene load/reconnect never sends saved zoom. See TESTING.md physical gate.
