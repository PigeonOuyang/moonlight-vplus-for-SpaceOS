[CmdletBinding()]
param(
    [string]$Device = 'emulator-5554',
    [string]$AppApk,
    [string]$TestApk,
    [string]$Runner = 'com.limelight.spatial.vplus_debug.test/androidx.test.runner.AndroidJUnitRunner',
    [string[]]$TestClasses = @('com.limelight.spatial.SpaceOsPerformanceOverlayTest'),
    [string]$ReportName = 'spatial-performance',
    [string]$ReportRoot,
    [switch]$SkipInstall
)

$ErrorActionPreference = 'Stop'
$projectRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
if (-not $ReportRoot) { $ReportRoot = Join-Path $env:TEMP 'moonlight-performance-validation/reports' }
$reportDir = Join-Path ([IO.Path]::GetFullPath($ReportRoot)) $ReportName
New-Item -ItemType Directory -Path $reportDir -Force | Out-Null
if (-not $AppApk) { $AppApk = Join-Path $projectRoot 'app/build/outputs/apk/spatial/debug/app-spatial-debug.apk' }
if (-not $TestApk) { $TestApk = Join-Path $projectRoot 'app/build/outputs/apk/androidTest/spatial/debug/app-spatial-debug-androidTest.apk' }

if (-not $SkipInstall) {
    foreach ($apk in @($AppApk, $TestApk)) {
        if (-not (Test-Path -LiteralPath $apk)) { throw "Missing APK: $apk" }
    }
    foreach ($item in @(@($AppApk, 'install-app.txt'), @($TestApk, 'install-tests.txt'))) {
        & adb -s $Device install -r -t $item[0] *> (Join-Path $reportDir $item[1])
        if ($LASTEXITCODE -ne 0) { throw "Installation failed; inspect $reportDir" }
    }
}

$failed = @()
foreach ($testClass in $TestClasses) {
    $name = $testClass.Split('.')[-1]
    $log = Join-Path $reportDir "$name.txt"
    & adb -s $Device shell am instrument -w -r -e class $testClass $Runner *> $log
    $exitCode = $LASTEXITCODE
    $text = Get-Content -LiteralPath $log -Raw
    if ($exitCode -ne 0 -or $text -notmatch 'OK \(\d+ tests?\)' -or
        $text -match 'INSTRUMENTATION_STATUS_CODE: -[234]|FAILURES!!!|INSTRUMENTATION_FAILED') {
        $failed += $testClass
    }
    Write-Output "$name evidence: $log"
}
& adb -s $Device logcat -d -v threadtime *> (Join-Path $reportDir 'logcat.txt')
& adb -s $Device shell dumpsys spatial_container *> (Join-Path $reportDir 'spatial-containers.txt')
& adb -s $Device shell dumpsys activity activities *> (Join-Path $reportDir 'activities.txt')
& adb -s $Device shell dumpsys window windows *> (Join-Path $reportDir 'windows.txt')
if ($failed) { throw "Instrumentation failed: $($failed -join ', '). Inspect $reportDir" }
Write-Output "All selected classes passed. Evidence: $reportDir"
