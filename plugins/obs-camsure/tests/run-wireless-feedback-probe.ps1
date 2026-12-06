# Synthetic host integration. The probe owns the receiver process it interrupts.
param([Parameter(Mandatory)][string]$PluginPackage)
$ErrorActionPreference = 'Stop'
$package = (Resolve-Path -LiteralPath $PluginPackage).Path
$build = Join-Path (Split-Path -Parent $PSScriptRoot) 'build_vs2026'
$obsBin = 'C:/Program Files/obs-studio/bin/64bit'
$receiver = (Resolve-Path -LiteralPath (Join-Path $package 'data/receiver/CamSure.RtpReceiver.exe')).Path
$fixture = Join-Path $build 'synthetic.au'
$log = Join-Path $build 'wireless-feedback-probe.log'
$errors = Join-Path $build 'wireless-feedback-errors.log'
$oldPath = $env:PATH
$probe = $null

function Wait-Receiver([int]$PreviousId) {
    $deadline = [Diagnostics.Stopwatch]::StartNew()
    while ($deadline.Elapsed.TotalSeconds -lt 12 -and !$probe.HasExited) {
        $child = Get-CimInstance Win32_Process -Filter "ParentProcessId = $($probe.Id) AND Name = 'CamSure.RtpReceiver.exe'" |
            Where-Object { $_.ProcessId -ne $PreviousId -and $_.ExecutablePath -eq $receiver } | Select-Object -First 1
        if ($child -and $child.CommandLine -match '--slot-id ([0-9a-f]{32})') {
            $slot = $Matches[1]
            $endpoint = Get-NetUDPEndpoint -OwningProcess $child.ProcessId -ErrorAction SilentlyContinue |
                Where-Object { $_.LocalAddress -eq '0.0.0.0' -and $_.LocalPort -ne 5353 } | Select-Object -First 1
            if ($endpoint) { return @{ Id = $child.ProcessId; Slot = $slot; Port = $endpoint.LocalPort } }
        }
        Start-Sleep -Milliseconds 150
    }
    throw 'The isolated OBS receiver did not reach its media port.'
}

try {
    & "$build/RelWithDebInfo/camsure-decoder-test.exe" $fixture
    if ($LASTEXITCODE -ne 0) { throw 'Synthetic video fixture generation failed.' }
    $env:PATH = "$obsBin;$oldPath"
    $probe = Start-Process -FilePath "$build/RelWithDebInfo/camsure-lifecycle-test.exe" -ArgumentList @(
        "`"$package/bin/64bit/obs-camsure.dll`"", "`"$package/data`"", '--wireless-feedback'
    ) -WorkingDirectory $obsBin -WindowStyle Hidden -PassThru -RedirectStandardOutput $log -RedirectStandardError $errors
    $first = Wait-Receiver 0
    & $receiver --replay-wireless-feedback-test $fixture $first.Port $first.Slot
    if ($LASTEXITCODE -ne 0) { throw 'First feedback replay failed.' }
    $owned = Get-CimInstance Win32_Process -Filter "ProcessId = $($first.Id) AND ParentProcessId = $($probe.Id)"
    if (!$owned -or $owned.ExecutablePath -ne $receiver) { throw 'The original test helper is no longer owned by the probe.' }
    Stop-Process -Id $owned.ProcessId
    $second = Wait-Receiver $first.Id
    if ($second.Slot -ne $first.Slot) { throw 'Recovery changed the OBS slot identity.' }
    & $receiver --replay-wireless-feedback-test $fixture $second.Port $second.Slot
    if ($LASTEXITCODE -ne 0) { throw 'Recovered receiver feedback replay failed.' }
    if (!$probe.WaitForExit(15000) -or $probe.ExitCode -ne 0) { throw 'OBS source recovery probe failed.' }
    Select-String -LiteralPath $log -Pattern 'PASS:'
} finally {
    if ($probe -and !$probe.HasExited) { Stop-Process -Id $probe.Id }
    if (Test-Path -LiteralPath $errors) { Get-Content -LiteralPath $errors }
    $env:PATH = $oldPath
}
