[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('1920x1080', '2560x1440', '5120x1440')]
    [string]$Resolution,
    [string]$Device = 'emulator-5554',
    [Parameter(Mandatory)]
    [string]$EvidencePrefix
)

$ErrorActionPreference = 'Stop'
$package = 'com.limelight.spatial.vplus_debug'
$step = 0

function Invoke-PicoJson([string[]]$CliArguments) {
    $status = & pico-cli emulator status --adb-device $Device --format json |
        ConvertFrom-Json
    if ($status.tool_status -ne 'SUCCESS' -or -not $status.data.adbOnline) {
        throw "Emulator $Device is offline"
    }
    $script:step++
    $lines = & pico-cli @CliArguments 2>&1
    $exitCode = $LASTEXITCODE
    $lines | Set-Content -LiteralPath "$EvidencePrefix-$script:step.json" -Encoding utf8
    $result = ($lines -join [Environment]::NewLine) | ConvertFrom-Json
    if ($exitCode -ne 0 -or $result.tool_status -ne 'SUCCESS') {
        throw "pico-cli failed at step $script:step"
    }
    return $result
}

function Open-Control([string]$Text, [string]$Role) {
    $query = Invoke-PicoJson @('interact', 'query', '--package', $package,
        '--text', $Text, '--device', $Device, '--format', 'json', '--compact')
    $controls = @($query.data.controls | Where-Object {
        $_.role -eq $Role -and @($_.actions | Where-Object id -eq 16).Count -gt 0
    })
    if ($controls.Count -ne 1) {
        throw "Expected one $Role for $Text, found $($controls.Count)"
    }
    $result = Invoke-PicoJson @('interact', 'perform', '--package', $package,
        '--node', $controls[0].node, '--action-id', '16', '--device', $Device,
        '--format', 'json', '--compact')
    if (-not $result.data.performed) { throw "Click did not reach $Text" }
}

Open-Control '打开串流菜单' 'ImageButton'
Open-Control '分辨率' 'Button'
Open-Control ($Resolution.Replace('x', '×')) 'RadioButton'
Write-Output "Selected $Resolution through the live stream menu. Evidence: $EvidencePrefix"
