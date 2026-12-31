#requires -Version 7.0
# Dedicated test emulator only. Run on a clean library screen without a signed-in account.
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string]$Serial,
    [ValidateRange(1,10)][int]$Cycles = 3
)
$ErrorActionPreference = 'Stop'
$package = 'io.github.baltowolf.freebookreader'
function Invoke-ReaderShell {
    $out = adb -s $Serial shell @args
    if ($LASTEXITCODE) { throw "ADB failed on $Serial" }
    return $out
}
function Test-ReaderVisible {
    return ((Invoke-ReaderShell dumpsys window | Select-String 'mCurrentFocus=' | Out-String) -match [regex]::Escape("$package/"))
}
if (!(Test-ReaderVisible)) { throw 'Open the signed reader on a dedicated test emulator' }
foreach ($trial in 1..$Cycles) {
    if (!(Test-ReaderVisible)) { throw 'Another window is in focus' }
    # Android can retain the previous COMPLETE level across resume.
    # Start a fresh process for each pair of increasing trim signals.
    Invoke-ReaderShell am start -S -W -n "$package/.Main" | Select-String 'Status:'
    Start-Sleep -Milliseconds 3000
    $original = Invoke-ReaderShell pidof $package
    if (!$original -or !(Test-ReaderVisible)) { throw 'Reader did not start' }
    Invoke-ReaderShell input keyevent 3
    Start-Sleep -Milliseconds 1800
    if (Test-ReaderVisible) { throw 'Reader did not move to the background' }
    foreach ($level in 'BACKGROUND','COMPLETE') {
        Invoke-ReaderShell am send-trim-memory $package $level
        Start-Sleep -Milliseconds 650
        if ((Invoke-ReaderShell pidof $package) -ne $original) { throw "Process changed at $trial $level" }
        "Cycle $trial, $level, PID $original stable"
    }
    Invoke-ReaderShell am start -W -n "$package/.Main" | Select-String 'Status:'
    Start-Sleep -Milliseconds 2500
    if (!(Test-ReaderVisible) -or (Invoke-ReaderShell pidof $package) -ne $original) {
        throw 'Reader did not resume in the same process'
    }
}
