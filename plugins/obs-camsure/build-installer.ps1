#requires -Version 5.1
[CmdletBinding()]
param(
    [string]$IsccPath,
    [string]$Preset = 'windows-vs2026-x64',
    [string]$NativeBuildDir = 'build_vs2026',
    [switch]$TestPackage
)
$ErrorActionPreference = 'Stop'
$pluginRoot = $PSScriptRoot
$repoRoot = [IO.Path]::GetFullPath((Join-Path $pluginRoot '../..'))
if (-not $IsccPath) {
    $candidates = @(
        (Join-Path $pluginRoot 'build-installer/inno/ISCC.exe'),
        "${env:ProgramFiles(x86)}/Inno Setup 6/ISCC.exe",
        "$env:LOCALAPPDATA/Programs/Inno Setup 6/ISCC.exe"
    )
    $IsccPath = $candidates | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
}
if (-not $IsccPath -or -not (Test-Path -LiteralPath $IsccPath)) {
    throw 'Install Inno Setup 6.7 or newer, or pass -IsccPath with the path to ISCC.exe.'
}
$IsccPath = (Resolve-Path -LiteralPath $IsccPath).Path
$version = (Get-Content (Join-Path $pluginRoot 'buildspec.json') -Raw | ConvertFrom-Json).version
$work = Join-Path $pluginRoot ('build-installer/package-' + [guid]::NewGuid().ToString('N'))
$payload = Join-Path $work 'payload'
New-Item -ItemType Directory -Force -Path $payload | Out-Null

Push-Location $pluginRoot
try {
    & cmake --build --preset $Preset
    if ($LASTEXITCODE -ne 0) { throw 'Native plugin build failed.' }
    & cmake --install $NativeBuildDir --config RelWithDebInfo --prefix (Join-Path $work 'stage')
    if ($LASTEXITCODE -ne 0) { throw 'Native plugin staging failed.' }
    Copy-Item -Path (Join-Path $work 'stage/obs-camsure/*') -Destination $payload -Recurse
    # A fresh directory prevents old framework-dependent or runtime files entering a new package.
    $receiver = Join-Path $work 'receiver'
    & dotnet publish (Join-Path $repoRoot 'tools/windows-rtp-receiver/CamSure.RtpReceiver.csproj') `
        -c Release -r win-x64 --self-contained true -p:PublishSingleFile=false -o $receiver
    if ($LASTEXITCODE -ne 0) { throw 'Self-contained receiver publish failed.' }
    # CMake may stage the manual receiver. Remove only that fresh, private staging copy.
    $payloadReceiver = [IO.Path]::GetFullPath((Join-Path $payload 'data/receiver'))
    if (-not $payloadReceiver.StartsWith($work + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Receiver staging directory escaped build workspace.'
    }
    if (Test-Path -LiteralPath $payloadReceiver) { Remove-Item -LiteralPath $payloadReceiver -Recurse -Force }
    Copy-Item -LiteralPath $receiver -Destination $payloadReceiver -Recurse
    $runtimeConfig = Get-Content (Join-Path $payloadReceiver 'CamSure.RtpReceiver.runtimeconfig.json') -Raw | ConvertFrom-Json
    $runtimeVersion = ($runtimeConfig.runtimeOptions.includedFrameworks | Where-Object name -eq 'Microsoft.NETCore.App').version
    $assets = Get-Content (Join-Path $repoRoot 'tools/windows-rtp-receiver/obj/project.assets.json') -Raw | ConvertFrom-Json
    $runtimePack = $assets.packageFolders.PSObject.Properties.Name | ForEach-Object {
        Join-Path $_ "microsoft.netcore.app.runtime.win-x64/$runtimeVersion"
    } | Where-Object { Test-Path -LiteralPath (Join-Path $_ 'LICENSE.TXT') } | Select-Object -First 1
    if (-not $runtimePack) { throw 'Cannot find notices for the exact bundled .NET runtime.' }
    Copy-Item -LiteralPath (Join-Path $runtimePack 'LICENSE.TXT') -Destination (Join-Path $payloadReceiver 'LICENSE.txt')
    Copy-Item -LiteralPath (Join-Path $runtimePack 'THIRD-PARTY-NOTICES.TXT') -Destination (Join-Path $payloadReceiver 'ThirdPartyNotices.txt')
    Copy-Item -LiteralPath (Join-Path $pluginRoot 'installer/install-notes.txt') -Destination (Join-Path $payload 'INSTALL.txt')
    foreach ($relative in @('bin/64bit/obs-camsure.dll', 'bin/64bit/avcodec-61.dll',
        'bin/64bit/avutil-59.dll', 'bin/64bit/swresample-5.dll', 'bin/64bit/libx264-164.dll',
        'bin/64bit/zlib.dll', 'data/locale/en-US.ini', 'data/licenses/FFmpeg/COPYING.GPLv3',
        'data/receiver/CamSure.RtpReceiver.exe', 'data/receiver/coreclr.dll',
        'data/receiver/hostfxr.dll', 'data/receiver/LICENSE.txt', 'data/receiver/ThirdPartyNotices.txt')) {
        if (-not (Test-Path -LiteralPath (Join-Path $payload $relative))) { throw "Missing package file: $relative" }
    }
    if ($runtimeConfig.runtimeOptions.framework -or $runtimeConfig.runtimeOptions.frameworks) {
        throw 'Receiver still requires a globally installed .NET runtime.'
    }
    & (Join-Path $payloadReceiver 'CamSure.RtpReceiver.exe') --self-test
    if ($LASTEXITCODE -ne 0) { throw 'Packaged receiver self-test failed.' }
    $payloadPrefix = $payload.TrimEnd('\', '/') + [IO.Path]::DirectorySeparatorChar
    $files = Get-ChildItem -LiteralPath $payload -Recurse -File | Sort-Object FullName | ForEach-Object {
        [ordered]@{ path = $_.FullName.Substring($payloadPrefix.Length); sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash }
    }
    [ordered]@{ version = $version; runtime = "win-x64 self-contained .NET $runtimeVersion"; files = @($files) } |
        ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $payload 'package-manifest.json') -Encoding utf8
    $compilerArgs = @("/DPayloadDir=$payload", "/DAppVersion=$version")
    if ($TestPackage) {
        $testDir = Join-Path $pluginRoot 'build-installer/test-install'
        $compilerArgs += "/DTestInstallDir=$testDir"
    }
    & $IsccPath @compilerArgs (Join-Path $pluginRoot 'installer/camsure.iss')
    if ($LASTEXITCODE -ne 0) { throw 'Installer compilation failed.' }
    $name = if ($TestPackage) { 'CamSure-Setup-test.exe' } else { "CamSure-Setup-$version-x64.exe" }
    $output = Join-Path $pluginRoot "dist/$name"
    Get-FileHash -LiteralPath $output -Algorithm SHA256 | Format-List
    Write-Output "Installer: $output"
    Write-Output "Payload: $payload"
} finally {
    Pop-Location
}
