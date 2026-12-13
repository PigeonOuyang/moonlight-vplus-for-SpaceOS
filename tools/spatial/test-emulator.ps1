[CmdletBinding()]
param(
    [string]$Device = 'emulator-5554',
    [string[]]$TestClasses = @(
        'com.limelight.spatial.SpaceOsResizeTest',
        'com.limelight.SpaceOsInputTest',
        'com.limelight.spatial.SpaceOsBrowseTest'
    ),
    [int]$ExpectedTests = 22,
    [string]$ReportName = 'spatial-emulator',
    [switch]$SkipInstall
)

$ErrorActionPreference = 'Stop'
$projectRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$reportDir = Join-Path $projectRoot "app/build/reports/$ReportName"
New-Item -ItemType Directory -Path $reportDir -Force | Out-Null

function Invoke-PicoJson([string]$LogName, [string[]]$CliArguments) {
    $statusLines = & pico-cli emulator status --adb-device $Device --format json 2>&1
    $statusExit = $LASTEXITCODE
    $statusLines | Set-Content -LiteralPath (Join-Path $reportDir "status-$LogName") -Encoding utf8
    $status = ($statusLines -join [Environment]::NewLine) | ConvertFrom-Json
    if ($statusExit -ne 0 -or $status.tool_status -ne 'SUCCESS' -or
        $status.data.adbOnline -ne $true) {
        throw "Emulator $Device is not online; inspect $reportDir"
    }
    $lines = & pico-cli @CliArguments 2>&1
    $exitCode = $LASTEXITCODE
    $logPath = Join-Path $reportDir $LogName
    $lines | Set-Content -LiteralPath $logPath -Encoding utf8
    $result = ($lines -join [Environment]::NewLine) | ConvertFrom-Json
    if ($exitCode -ne 0 -or $result.tool_status -ne 'SUCCESS') {
        throw "pico-cli failed; inspect $logPath"
    }
    return $result
}

$app = Join-Path $projectRoot 'app/build/outputs/apk/spatial/debug/app-spatial-debug.apk'
$tests = Join-Path $projectRoot 'app/build/outputs/apk/androidTest/spatial/debug/app-spatial-debug-androidTest.apk'
if (-not (Test-Path -LiteralPath $app) -or -not (Test-Path -LiteralPath $tests)) {
    throw 'Build assembleSpatialDebug and assembleSpatialDebugAndroidTest first.'
}

if (-not $SkipInstall) {
    Invoke-PicoJson 'install-app.json' @(
        'app', 'install', $app, '--replace', '--device', $Device, '--format', 'json'
    ) | Out-Null
    Invoke-PicoJson 'install-tests.json' @(
        'app', 'install', $tests, '--replace', '--test', '--device', $Device, '--format', 'json'
    ) | Out-Null
}

$result = Invoke-PicoJson 'instrumentation.json' @(
    'device', 'shell', '--device', $Device, '--format', 'json',
    '--command-timeout', '600', '--timeout', '11m', '--',
    'am', 'instrument', '-w', '-r', '-e', 'class',
    ($TestClasses -join ','),
    'com.limelight.spatial.vplus_debug.test/androidx.test.runner.AndroidJUnitRunner'
)
$stdout = [string]$result.data.stdout
$stdout | Set-Content -LiteralPath (Join-Path $reportDir 'instrumentation.txt') -Encoding utf8
Write-Output $stdout
# adb can exit successfully even when an instrumentation assertion fails.
if ($result.data.exitCode -ne 0 -or
    $stdout -notmatch ("OK \(" + $ExpectedTests + " tests?\)") -or
    $stdout -match 'INSTRUMENTATION_STATUS_CODE: -[234]' -or
    $stdout -match 'FAILURES!!!|INSTRUMENTATION_FAILED') {
    throw "Spatial instrumentation did not pass all $ExpectedTests tests; inspect $reportDir"
}
Write-Output "All $ExpectedTests tests passed. Evidence: $reportDir"
