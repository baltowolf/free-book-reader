param([Parameter(Mandatory)][string]$Serial, [string]$Samples)
$ErrorActionPreference = 'Stop'
if ($Serial -notmatch '^emulator-\d+$') { throw 'Use an isolated Android emulator. This test resets the debug library.' }
$env:ANDROID_SERIAL=$Serial
$package='io.github.baltowolf.freebookreader'
Push-Location (Split-Path $PSScriptRoot)
try {
    & .\gradlew.bat assembleDebug assembleDebugAndroidTest
    if ($LASTEXITCODE) {throw 'Build failed'}
    adb install -r app/build/outputs/apk/debug/app-debug.apk
    if ($LASTEXITCODE) {throw 'Install failed'}
    adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    if ($LASTEXITCODE) {throw 'Install failed'}
    if ($Samples) {
        adb shell run-as "$package.debug" mkdir -p files/books
        foreach ($ext in 'djvu','doc','chm','azw3','mobi','cbr','rar') {
            $sample=Join-Path $Samples "extra.$ext"
            if (!(Test-Path -LiteralPath $sample)) {continue}
            adb push "$sample" "/data/local/tmp/fbr-extra.$ext"
            adb shell run-as "$package.debug" cp "/data/local/tmp/fbr-extra.$ext" "files/books/extra.$ext"
            if ($LASTEXITCODE) {throw "Cannot stage $ext"}
        }
    }
    $result=adb shell am instrument -w "$package.debug.test/$package.DeviceTest"
    $result
    if (($result -join ' ') -notmatch 'PASS') {throw 'Instrumented tests failed'}
} finally { Pop-Location }
