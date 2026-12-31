#requires -Version 7.0
# Read JobScheduler diagnostics only. This does not start the app or change jobs.
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string]$Serial,
    [ValidateRange(1,3600)][int]$Seconds = 120,
    [ValidateRange(2,60)][int]$Poll = 5
)
$ErrorActionPreference = 'Stop'
$package = 'io.github.baltowolf.freebookreader'
$until = [DateTime]::UtcNow.AddSeconds($Seconds)
$previous = ''
do {
    $jobs = adb -s $Serial shell dumpsys jobscheduler $package 2>$null
    if ($LASTEXITCODE) {
        if ($previous -and !(adb devices | Select-String "^$Serial\s+device$")) {
            "$([DateTime]::UtcNow.ToString('u')) $Serial disconnected"
            break
        }
        throw "Cannot read JobScheduler on $Serial"
    }
    $foreground = adb -s $Serial shell dumpsys window | Select-String 'mCurrentFocus='
    $visible = if (!$foreground -or $foreground -match 'mCurrentFocus=null') { 'unknown' }
               elseif ($foreground -match [regex]::Escape("$package/")) { 'reader' }
               else { 'other' }
    $events = @()
    $constraints = @()
    $current = $null
    foreach ($line in $jobs) {
        if ($line -match '^\s*JOB #\S+/(71|72|73|74|75): \S+ io\.github\.baltowolf\.freebookreader/\.Sync') {
            $current = $Matches[1]
        } elseif ($current -and $line -match '^\s*Unsatisfied constraints:\s*([A-Z_ ]*)') {
            $constraints += "$current $($Matches[1].Trim())".Trim()
            $current = $null
        } elseif ($line -match '\s(START(?:-P)?|STOP(?:-P)?): #\S+/(71|72|73|74|75) io\.github\.baltowolf\.freebookreader/\.Sync') {
            $events += "$($Matches[2]) $($Matches[1])"
        }
    }
    $state = "foreground=$visible | pending: $($constraints -join ', ') | recent: $(($events | Select-Object -Last 8) -join ', ')"
    if ($state -ne $previous) {
        "$([DateTime]::UtcNow.ToString('u')) $Serial $state"
        $previous = $state
    }
    $left = ($until - [DateTime]::UtcNow).TotalSeconds
    if ($left -gt 0) { Start-Sleep -Seconds ([math]::Min($left,$Poll)) }
} while ([DateTime]::UtcNow -lt $until)
