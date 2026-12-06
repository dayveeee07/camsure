; Build through ../build-installer.ps1. Payload contains the complete native package.
#ifndef PayloadDir
  #error PayloadDir is required
#endif
#ifndef AppVersion
  #define AppVersion "1.0.0"
#endif

[Setup]
AppId={{CD913535-C9F8-4C7A-BC63-37EE35D91A0B}
AppName=CamSure OBS Plugin
AppVersion={#AppVersion}
AppPublisher=CamSure contributors
UninstallDisplayName=CamSure OBS Plugin
#ifdef TestInstallDir
DefaultDirName={#TestInstallDir}
PrivilegesRequired=lowest
CreateUninstallRegKey=no
OutputBaseFilename=CamSure-Setup-test
#else
DefaultDirName={commonappdata}\obs-studio\plugins\obs-camsure
PrivilegesRequired=admin
OutputBaseFilename=CamSure-Setup-{#AppVersion}-x64
#endif
UsePreviousAppDir=no
DisableDirPage=yes
DisableProgramGroupPage=yes
ArchitecturesAllowed=x64os
ArchitecturesInstallIn64BitMode=x64os
MinVersion=10.0
WizardStyle=modern
Compression=lzma2
SolidCompression=yes
CloseApplications=no
RestartApplications=no
SetupLogging=yes
UninstallFilesDir={app}\uninstall
LicenseFile={#PayloadDir}\data\licenses\FFmpeg\COPYING.GPLv3
InfoBeforeFile=install-notes.txt
OutputDir=..\dist

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Files]
Source: "{#PayloadDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Code]
function BusyMessage(): String;
var
  Locator, Services, Processes: Variant;
begin
  Result := '';
  try
    Locator := CreateOleObject('WbemScripting.SWbemLocator');
    Services := Locator.ConnectServer('', 'root\CIMV2');
    Processes := Services.ExecQuery('SELECT ProcessId FROM Win32_Process WHERE ' +
      'Name="obs64.exe" OR Name="obs32.exe" OR Name="CamSure.RtpReceiver.exe"');
    if Processes.Count > 0 then
      Result := 'Close OBS Studio and any CamSure receiver, then try again. ' +
        'CamSure will not stop these applications or replace files while they are running.';
  except
    Result := 'Windows could not check whether OBS is running. Restart Windows and try again.';
  end;
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
#ifdef TestInstallDir
  if CompareText(ExpandConstant('{app}'), '{#TestInstallDir}') <> 0 then
#else
  if CompareText(ExpandConstant('{app}'),
      ExpandConstant('{commonappdata}\obs-studio\plugins\obs-camsure')) <> 0 then
#endif
  begin
    Result := 'The CamSure plugin install location cannot be changed.';
    exit;
  end;
  Result := BusyMessage();
end;

function InitializeUninstall(): Boolean;
var
  Reason: String;
begin
  Reason := BusyMessage();
  Result := Reason = '';
  if not Result then
    SuppressibleMsgBox(Reason, mbError, MB_OK, IDOK);
end;
