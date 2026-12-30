#requires -Version 7.0
# Read clocks only. Use once before creating bookmarks and again after receipt.
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string]$First,
    [Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string]$Second
)
$ErrorActionPreference = 'Stop'
if ($First -eq $Second) { throw 'Choose two different emulators' }
function Measure-ReaderClock([string]$Serial) {
    $samples = foreach ($i in 1..5) {
        $start = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
        $value = adb -s $Serial shell date +%s%3N
        $end = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
        if ($LASTEXITCODE -or $value -notmatch '^\d{13}$') { throw "Cannot read clock on $Serial" }
        [pscustomobject]@{
            RttMs = $end - $start
            OffsetMs = [long]$value - ($start + $end) / 2
        }
    }
    $samples | Sort-Object RttMs | Select-Object -First 1
}
$a = Measure-ReaderClock $First
$b = Measure-ReaderClock $Second
[pscustomobject]@{
    Utc = [DateTimeOffset]::UtcNow.ToString('u')
    First = $First
    Second = $Second
    SecondMinusFirstMs = $b.OffsetMs - $a.OffsetMs
    HalfCombinedRttMs = ($a.RttMs + $b.RttMs) / 2
}
