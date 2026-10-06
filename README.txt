CamSure - Install on another Windows PC

1. Install OBS Studio (64-bit) and the .NET 10 Runtime (Windows x64).
   Tested OBS version: 32.2.2. No development tools are needed.

2. Close OBS before installing the plugin.

3. On this PC, copy the entire obs-camsure folder from:
   E:\Game Development\Apps\CamSure\plugins\obs-camsure\stage\obs-camsure
   You can transfer it using a USB drive or ZIP file.

4. On the other PC, place that folder here:
   C:\ProgramData\obs-studio\plugins\obs-camsure

   The plugin DLL must end up here:
   C:\ProgramData\obs-studio\plugins\obs-camsure\bin\64bit\obs-camsure.dll

   Keep all files in bin and data, including the receiver and runtime DLLs.

5. Open OBS. Select Sources > + > CamSure Camera.

6. In the source properties:
   - Enable Real camera video.
   - Enable Manage receiver in OBS (no PowerShell).
   - Select Wireless and the PC's network adapter/IPv4.
   - Use port 5004 for the first camera.
   - Click Start receiver.

7. Connect the Android phone to the same local network as the PC.
   Use the CamSure Android app version matched to the plugin package.
   In CamSure Settings, use Find PCs and select the new PC.
   Return to the camera screen and press Start.

If no video appears:
- Allow the CamSure receiver through Windows Firewall on the local network.
- Check that the phone selected the new PC and the correct media port.
- Confirm the receiver is running in OBS.
- Check OBS Help > Log Files > View Current Log for CamSure messages.

Internet is not needed during camera operation.
This is a manual development package; test video on the new PC before use.
