[CmdletBinding()]
param(
    [string[]]$Tasks = @(':app:assembleSpatialDebug', ':app:assembleSpatialDebugAndroidTest'),
    [ValidateSet('spatial', 'nonRoot')][string]$Flavor = 'spatial',
    [string]$ValidationRoot = (Join-Path $env:TEMP 'moonlight-performance-validation'),
    [string]$ValidationSuffix = '.vplus_debug.perfcheck'
)

$ErrorActionPreference = 'Stop'
$ValidationRoot = [IO.Path]::GetFullPath($ValidationRoot)
New-Item -ItemType Directory -Path $ValidationRoot -Force | Out-Null
$projectRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
# Use the established Windows build strategy, with isolated outputs/package.
# Native libraries in this validation directory must come from a built spatial APK.
$shortRoot = (New-Object -ComObject Scripting.FileSystemObject).GetFolder($projectRoot).ShortPath
$shortWorkspace = (New-Object -ComObject Scripting.FileSystemObject).GetFolder(
    [IO.Path]::GetDirectoryName($projectRoot)).ShortPath
$sdkDir = Join-Path $shortRoot '.deps/android-sdk'
$compiler = Join-Path $sdkDir 'build-tools/36.0.0/aidl.exe'
$framework = Join-Path $sdkDir 'platforms/android-36.1/framework.aidl'
if (-not (Test-Path $compiler) -or -not (Test-Path $framework)) {
    throw 'Install the project Android SDK before running validation.'
}
Push-Location $projectRoot
try {
    # All arguments written into generated Java comments are ASCII. Do not
    # reuse AGP's failed AIDL output with GBK absolute paths in those comments.
    $aidlOutput = Join-Path $ValidationRoot "build/app/generated/aidl_source_output_dir/${Flavor}Debug/out"
    $minSdk = if ($Flavor -eq 'spatial') { 35 } else { 22 }
    foreach ($source in Get-ChildItem app/src/main/aidl -Recurse -Filter '*.aidl') {
        $inputPath = [IO.Path]::GetRelativePath($projectRoot, $source.FullName)
        & $compiler --lang=java "--min_sdk_version=$minSdk" -I 'app\src\main\aidl' -p $framework -o $aidlOutput $inputPath
        if ($LASTEXITCODE -ne 0) { throw "AIDL generation failed: $inputPath" }
    }
    $gradleArgs = @(
        '-Pkotlin.compiler.execution.strategy=in-process', '--no-daemon', '--console=plain',
        '--project-cache-dir', (Join-Path $ValidationRoot 'cache'),
        '-I', 'tools/spatial/performance-validation.gradle',
        "-PmoonlightValidationShortWorkspace=$shortWorkspace",
        "-PmoonlightValidationRoot=$ValidationRoot",
        "-PmoonlightValidationSuffix=$ValidationSuffix",
        '-x', ":app:compile$($Flavor.Substring(0, 1).ToUpperInvariant() + $Flavor.Substring(1))DebugAidl"
    ) + $Tasks
    & ./gradlew.bat @gradleArgs
    if ($LASTEXITCODE -ne 0) { throw "Validation build failed with exit code $LASTEXITCODE" }
} finally {
    Pop-Location
}
