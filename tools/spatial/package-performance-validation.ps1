[CmdletBinding()]
param(
    [string]$AndroidApk,
    [string]$NativeApk,
    [string]$Output,
    [string]$ValidationRoot = (Join-Path $env:TEMP 'moonlight-performance-validation')
)

$ErrorActionPreference = 'Stop'
$projectRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$workspace = [IO.Path]::GetDirectoryName($projectRoot)
$validation = [IO.Path]::GetFullPath($ValidationRoot)
New-Item -ItemType Directory -Path $validation -Force | Out-Null
if (-not $AndroidApk) {
    $AndroidApk = Join-Path $validation 'build/app/outputs/apk/spatial/debug/app-spatial-debug.apk'
}
if (-not $NativeApk) { $NativeApk = Join-Path $workspace 'performance-validation/native-source.apk' }
if (-not $Output) {
    $Output = Join-Path $workspace 'Moonlight-Spatial-Performance-DragDrop-debug.apk'
}
foreach ($path in @($AndroidApk, $NativeApk)) {
    if (-not (Test-Path -LiteralPath $path)) { throw "Missing built APK: $path" }
}
$tools = Join-Path $projectRoot '.deps/android-sdk/build-tools/36.0.0'
$keystore = Join-Path $env:USERPROFILE '.android/debug.keystore'
if (-not (Test-Path -LiteralPath $keystore)) { throw 'Create the Android debug keystore first.' }
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$prefix = Join-Path $validation "layout-drag-package-$stamp"
$unsigned = "$prefix-unsigned.apk"
$aligned = "$prefix-aligned.apk"
$signed = "$prefix.apk"

& python (Join-Path $PSScriptRoot 'package-performance-test-apk.py') `
    --android-apk $AndroidApk --spatial-apk $NativeApk --output $unsigned *> "$prefix-copy.log"
if ($LASTEXITCODE -ne 0) { throw "Native packaging failed: $prefix-copy.log" }
& (Join-Path $tools 'zipalign.exe') -P 16 -f 4 $unsigned $aligned *> "$prefix-align.log"
if ($LASTEXITCODE -ne 0) { throw "APK alignment failed: $prefix-align.log" }
& (Join-Path $tools 'apksigner.bat') sign --ks $keystore --ks-pass pass:android `
    --key-pass pass:android --out $signed $aligned *> "$prefix-sign.log"
if ($LASTEXITCODE -ne 0) { throw "Debug signing failed: $prefix-sign.log" }
& (Join-Path $tools 'apksigner.bat') verify --verbose --print-certs $signed *> "$prefix-verify.log"
if ($LASTEXITCODE -ne 0) { throw "APK verification failed: $prefix-verify.log" }
Copy-Item -LiteralPath $signed -Destination $Output -Force
Get-FileHash -LiteralPath $Output -Algorithm SHA256 | Format-List
Write-Output "Signed validation APK: $Output"
Write-Output "Packaging evidence: $prefix"
