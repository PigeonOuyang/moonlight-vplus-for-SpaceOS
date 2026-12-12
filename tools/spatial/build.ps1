[CmdletBinding()]
param(
    [ValidateSet('Debug', 'Release')]
    [string]$BuildType = 'Debug',
    [ValidateSet('spatial', 'nonRoot', 'root')]
    [string]$Flavor = 'spatial',
    [string[]]$Tasks,
    [string]$SdkDir,
    [string]$AudioHapticsSdkDir
)

$ErrorActionPreference = 'Stop'
$projectRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$variant = $Flavor + $BuildType
$taskVariant = $Flavor.Substring(0, 1).ToUpperInvariant() + $Flavor.Substring(1) + $BuildType
if (-not $Tasks) { $Tasks = @(":app:assemble$taskVariant") }

function Read-LocalProperty([string]$Key) {
    $properties = Join-Path $projectRoot 'local.properties'
    if (-not (Test-Path $properties)) { return $null }
    foreach ($line in Get-Content -LiteralPath $properties) {
        if ($line -match ('^\s*' + [regex]::Escape($Key) + '\s*=(.*)$')) {
            $value = [regex]::Replace($Matches[1].Trim(), '\\u([0-9a-fA-F]{4})', {
                param($match)
                [string][char][Convert]::ToInt32($match.Groups[1].Value, 16)
            })
            return $value.Replace('\:', ':').Replace('\\', '\')
        }
    }
    return $null
}

$gradleArgs = @($Tasks) + @(
    '-Pkotlin.compiler.execution.strategy=in-process',
    '--no-daemon', '--console=plain'
)
if ($AudioHapticsSdkDir) {
    $gradleArgs += "-PaudioHapticsSdkDir=$AudioHapticsSdkDir"
}

Push-Location $projectRoot
try {
    if ($IsWindows -and $projectRoot -match '[^\x00-\x7F]') {
        $shortProjectRoot = (New-Object -ComObject Scripting.FileSystemObject).GetFolder($projectRoot).ShortPath
        if ($shortProjectRoot -notmatch '[^\x00-\x7F]') {
            $gradleArgs += @(
                '-I', (Join-Path $PSScriptRoot 'windows-tests.gradle'),
                "-PmoonlightShortProjectRoot=$shortProjectRoot"
            )
        }
        $gradleArgs += @('-I', (Join-Path $PSScriptRoot 'windows-native.gradle'))
        # AGP reads the AIDL dependency file as UTF-8, but the Windows AIDL
        # compiler writes non-ASCII absolute paths using the system code page.
        # Compile the same interface with relative native paths and no .d file.
        if (-not $SdkDir) { $SdkDir = Read-LocalProperty 'sdk.dir' }
        if (-not $SdkDir) { $SdkDir = $env:ANDROID_HOME }
        if (-not $SdkDir) { throw 'Set sdk.dir in local.properties or pass -SdkDir.' }
        $compiler = Join-Path $SdkDir 'build-tools/36.0.0/aidl.exe'
        $framework = Join-Path $SdkDir 'platforms/android-36.1/framework.aidl'
        if (-not (Test-Path $compiler) -or -not (Test-Path $framework)) {
            throw 'Install build-tools;36.0.0 and platforms;android-36.1.'
        }
        $aidlRoot = 'app\src\main\aidl'
        $output = "app\build\generated\aidl_source_output_dir\$variant\out"
        $minSdk = if ($Flavor -eq 'spatial') { 35 } else { 22 }
        foreach ($source in Get-ChildItem -LiteralPath $aidlRoot -Recurse -Filter '*.aidl') {
            $inputPath = [IO.Path]::GetRelativePath($projectRoot, $source.FullName)
            & $compiler --lang=java "--min_sdk_version=$minSdk" -I $aidlRoot -p $framework -o $output $inputPath
            if ($LASTEXITCODE -ne 0) { throw "AIDL compilation failed: $inputPath" }
        }
        $gradleArgs += @('-x', ":app:compile${taskVariant}Aidl")
    }
    & .\gradlew.bat @gradleArgs
    if ($LASTEXITCODE -ne 0) { throw "Gradle failed with exit code $LASTEXITCODE" }
} finally {
    Pop-Location
}
