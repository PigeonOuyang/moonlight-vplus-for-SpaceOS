[CmdletBinding()]
param(
    [string]$Avd = 'Moonlight_Spatial_Test',
    [string]$EmulatorDir = (
        Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'PICO/sdk/6.3/emulator'
    )
)

$ErrorActionPreference = 'Stop'
$executable = Join-Path $EmulatorDir 'emulator.exe'
$systemImages = Join-Path $EmulatorDir 'system-images/system-images'
$avdRoot = Join-Path ([Environment]::GetFolderPath('UserProfile')) '.pico/avd'
if (-not (Test-Path -LiteralPath $executable)) {
    throw 'Install the emulator with: pico-cli emulator install --yes'
}
if (-not (Test-Path -LiteralPath (Join-Path $systemImages 'system.img'))) {
    throw "PICO system image is missing: $systemImages"
}
if (-not (Test-Path -LiteralPath (Join-Path $avdRoot "$Avd.ini"))) {
    & pico-cli emulator create --avd $Avd --yes
    if ($LASTEXITCODE) { throw "Could not create AVD: $Avd" }
}

# The current pico-cli passes bundle 6.3.0 to a launcher that selects SDK 6.3.1.
# Invoke the same installed official binary with its existing AVD explicitly.
$env:ANDROID_AVD_HOME = $avdRoot
$env:ANDROID_SDK_ROOT = Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'Android/Sdk'
$env:ANDROID_HOME = $env:ANDROID_SDK_ROOT
$env:AEMU_TEST_SERVER_UI_CONTROL = '1'
$env:AEMU_TEST_SERVER_PORT = '20178'
$env:ANGLE_DEFAULT_PLATFORM = 'vulkan'
Start-Process -FilePath $executable -WorkingDirectory $EmulatorDir -ArgumentList @(
    '-avd', $Avd,
    '-sysdir', ('"' + $systemImages + '"'),
    '-no-snapshot'
) -Wait
