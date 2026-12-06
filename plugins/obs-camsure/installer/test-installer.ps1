# Exercise a separately compiled, non-elevated installer confined to build-installer.
# Does not write ProgramData, Apps registration, OBS scenes or firewall rules.
#requires -Version 7.0
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$pluginRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$testRoot = Join-Path $pluginRoot 'build-installer'
$installDir = Join-Path $testRoot 'test-install'
$setup = Join-Path $pluginRoot 'dist/CamSure-Setup-test.exe'
if (-not (Test-Path -LiteralPath $setup)) { throw 'Run build-installer.ps1 -TestPackage first.' }
if (Get-Process obs64,obs32,CamSure.RtpReceiver -ErrorAction SilentlyContinue) { throw 'Close OBS and receiver before this test.' }
if (Test-Path -LiteralPath $installDir) { throw 'Test directory already exists; inspect it before starting a fresh acceptance run.' }

function Run-Setup([string]$Label, [string[]]$Extra = @(), [bool]$ExpectSuccess = $true) {
    $log = Join-Path $testRoot "test-$Label.log"
    $arguments = @('/VERYSILENT','/SUPPRESSMSGBOXES','/NORESTART','/SP-',('/LOG="'+$log+'"')) + $Extra
    $process = Start-Process -FilePath $setup -ArgumentList $arguments -Wait -PassThru -WindowStyle Hidden
    if (($process.ExitCode -eq 0) -ne $ExpectSuccess) { throw "$Label unexpected exit code $($process.ExitCode); see $log" }
    Write-Output "$Label PASS (exit $($process.ExitCode))"
}

function Assert-Payload {
    $manifest = Get-Content (Join-Path $installDir 'package-manifest.json') -Raw | ConvertFrom-Json
    foreach ($file in $manifest.files) {
        $installedFile = Join-Path $installDir $file.path
        if (-not (Test-Path -LiteralPath $installedFile) -or
            (Get-FileHash -LiteralPath $installedFile -Algorithm SHA256).Hash -ne $file.sha256) {
            throw "Installed file differs: $($file.path)"
        }
    }
    Write-Output "Payload hashes PASS ($($manifest.files.Count) files)"
}

$mockObs = Join-Path $testRoot 'obs64.exe'
Copy-Item -LiteralPath "$env:SystemRoot/System32/ping.exe" -Destination $mockObs
$busy = Start-Process -FilePath $mockObs -ArgumentList @('-t','127.0.0.1') -PassThru -WindowStyle Hidden
try {
    Run-Setup -Label 'obs-running-blocked' -ExpectSuccess $false
    if (Test-Path -LiteralPath $installDir) { throw 'Blocked install wrote payload.' }
} finally {
    if (-not $busy.HasExited) { Stop-Process -Id $busy.Id }
}
$wrongDir = Join-Path $testRoot 'wrong-target'
Run-Setup -Label 'wrong-location-blocked' -Extra @(('/DIR="'+$wrongDir+'"')) -ExpectSuccess $false
if (Test-Path -LiteralPath $wrongDir) { throw 'Wrong install location was written.' }
Run-Setup -Label 'fresh-install'
Assert-Payload

# The private runtime must launch even when global .NET discovery is disabled.
$savedRoot = $env:DOTNET_ROOT
$savedRootX64 = $env:DOTNET_ROOT_X64
$savedLookup = $env:DOTNET_MULTILEVEL_LOOKUP
try {
    $env:DOTNET_ROOT = Join-Path $testRoot 'no-global-dotnet'
    $env:DOTNET_ROOT_X64 = $env:DOTNET_ROOT
    $env:DOTNET_MULTILEVEL_LOOKUP = '0'
    & (Join-Path $installDir 'data/receiver/CamSure.RtpReceiver.exe') --self-test
    if ($LASTEXITCODE -ne 0) { throw 'Installed self-contained receiver failed.' }
} finally {
    $env:DOTNET_ROOT = $savedRoot
    $env:DOTNET_ROOT_X64 = $savedRootX64
    $env:DOTNET_MULTILEVEL_LOOKUP = $savedLookup
}
$sentinel = Join-Path $installDir 'unrelated-user-file.txt'
Set-Content -LiteralPath $sentinel -Value 'Preserve this file'
Set-Content -LiteralPath (Join-Path $installDir 'INSTALL.txt') -Value 'Old packaged file'
Run-Setup -Label 'upgrade'
Assert-Payload
if ((Get-Content -LiteralPath $sentinel -Raw).Trim() -ne 'Preserve this file') { throw 'Upgrade changed unrelated file.' }
$uninstaller = Join-Path $installDir 'uninstall/unins000.exe'
$busy = Start-Process -FilePath $mockObs -ArgumentList @('-t','127.0.0.1') -PassThru -WindowStyle Hidden
try {
    $blocked = Start-Process -FilePath $uninstaller -ArgumentList @('/VERYSILENT','/SUPPRESSMSGBOXES','/NORESTART') -Wait -PassThru -WindowStyle Hidden
    if ($blocked.ExitCode -eq 0 -or -not (Test-Path -LiteralPath (Join-Path $installDir 'bin/64bit/obs-camsure.dll'))) {
        throw 'Uninstall was not blocked while OBS was running.'
    }
    Write-Output 'OBS-running uninstall block PASS'
} finally {
    if (-not $busy.HasExited) { Stop-Process -Id $busy.Id }
}
$uninstallLog = Join-Path $testRoot 'test-uninstall.log'
$removed = Start-Process -FilePath $uninstaller -ArgumentList @('/VERYSILENT','/SUPPRESSMSGBOXES','/NORESTART',('/LOG="'+$uninstallLog+'"')) -Wait -PassThru -WindowStyle Hidden
if ($removed.ExitCode -ne 0) { throw "Uninstall failed: $($removed.ExitCode)" }
$deadline = [DateTime]::UtcNow.AddSeconds(15)
while ((Test-Path -LiteralPath $uninstaller) -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 200 }
$remaining = @(Get-ChildItem -LiteralPath $installDir -Recurse -File)
if ($remaining.Count -ne 1 -or $remaining[0].FullName -ne $sentinel) { throw 'Uninstall left package files or removed unrelated file.' }
Write-Output 'Uninstall and unrelated-file preservation PASS'
Write-Output 'Installer acceptance PASS; production install and new-PC real camera test remain separate.'
