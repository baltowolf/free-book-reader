#requires -Version 7.0
# Read-only companion to watch-sync.ps1. No screen, network or job changes.
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string]$Serial,
    [ValidateRange(1,7200)][int]$Seconds = 960,
    [ValidateRange(2,120)][int]$Poll = 30
)
$ErrorActionPreference = 'Stop'
$package = 'io.github.baltowolf.freebookreader'
function Read-ReaderDiagnostic {
    $out = adb -s $Serial shell @args
    if ($LASTEXITCODE) {throw "ADB failed on $Serial"}
    $out -join "`n"
}
$timer = [Diagnostics.Stopwatch]::StartNew()
do {
    $idle = Read-ReaderDiagnostic dumpsys deviceidle
    $power = Read-ReaderDiagnostic dumpsys power
    $window = Read-ReaderDiagnostic dumpsys window
    $jobs = Read-ReaderDiagnostic dumpsys jobscheduler $package
    $state = [regex]::Match($idle, '\bmState=(\w+)').Groups[1].Value
    $screen = [regex]::Match($power, '\bmWakefulness=(\w+)').Groups[1].Value
    $charged = [regex]::Match($idle, '\bmCharging=(\w+)').Groups[1].Value
    $focus = [regex]::Match($window, 'mCurrentFocus=([^\r\n]+)').Groups[1].Value
    $app = if (!$focus -or $focus -eq 'null') {'unknown'} elseif ($focus.Contains("$package/")) {'reader'} else {'other'}
    $pending = [regex]::Matches($jobs,'(?m)^\s*JOB #\S+/(7[1-5]): \S+ io\.github\.baltowolf\.freebookreader/\.Sync') |
        ForEach-Object {$_.Groups[1].Value}
    $events = [regex]::Matches($jobs,'\s(START(?:-P)?|STOP(?:-P)?): #\S+/(7[1-5]) io\.github\.baltowolf\.freebookreader/\.Sync') |
        Select-Object -Last 4 | ForEach-Object {"$($_.Groups[2].Value) $($_.Groups[1].Value)"}
    "$([DateTime]::UtcNow.ToString('u')) $Serial idle=$state power=$screen charging=$charged focus=$app pending=$($pending -join ',') recent=$($events -join ',')"
    $left = $Seconds - $timer.Elapsed.TotalSeconds
    if ($left -le 0) {break}
    Start-Sleep -Seconds ([math]::Min($left,$Poll))
} while ($true)
