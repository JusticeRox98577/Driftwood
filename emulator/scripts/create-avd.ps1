# Creates the Android emulator "icc-sim" on Windows: Android 8.1 (API 27), x86_64, a 1080x1920 portrait screen.
#
#   powershell -ExecutionPolicy Bypass -File scripts\create-avd.ps1 [-GoogleApis] [-Force]
#
# Needs the Android SDK command-line tools and the emulator; set ANDROID_HOME to your SDK folder
# (Android Studio's default is %LOCALAPPDATA%\Android\Sdk). See create-avd.sh for the density note.
param(
    [switch]$GoogleApis,
    [switch]$Force
)
$ErrorActionPreference = "Stop"

$Name = "icc-sim"
$Variant = if ($GoogleApis) { "google_apis" } else { "default" }

$Sdk = $env:ANDROID_HOME
if (-not $Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (-not $Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
if (-not (Test-Path $Sdk)) { throw "Set ANDROID_HOME to your Android SDK folder." }
$env:ANDROID_HOME = $Sdk
$env:ANDROID_SDK_ROOT = $Sdk

function Find-Tool([string]$tool) {
    $dirs = @((Join-Path $Sdk "cmdline-tools\latest\bin"), (Join-Path $Sdk "tools\bin"))
    $dirs += Get-ChildItem -Directory (Join-Path $Sdk "cmdline-tools") -ErrorAction SilentlyContinue |
        ForEach-Object { Join-Path $_.FullName "bin" }
    foreach ($d in $dirs) {
        $p = Join-Path $d "$tool.bat"
        if (Test-Path $p) { return $p }
    }
    throw "$tool not found: install the Android SDK command-line tools."
}
$SdkManager = Find-Tool "sdkmanager"
$AvdManager = Find-Tool "avdmanager"

# Google publishes the API 27 google_apis image only as 32-bit x86, not x86_64
$Abi = if ($GoogleApis) { "x86" } else { "x86_64" }
if ($GoogleApis) { Write-Host "Note: the google_apis image is 32-bit x86 only: an app with x86_64 libraries alone won't install on it." }
$Image = "system-images;android-27;$Variant;$Abi"
Write-Host "Installing (if needed): emulator, platform-tools, $Image"
"y`ny`ny`ny`ny`ny`ny`n" | & $SdkManager --licenses | Out-Null
& $SdkManager --install "emulator" "platform-tools" $Image
if ($LASTEXITCODE -ne 0) { throw "sdkmanager couldn't install $Image (see above)." }

$AvdHome = if ($env:ANDROID_AVD_HOME) { $env:ANDROID_AVD_HOME } else { Join-Path $env:USERPROFILE ".android\avd" }
$AvdDir = Join-Path $AvdHome "$Name.avd"
if (Test-Path $AvdDir) {
    if ($Force) {
        & $AvdManager delete avd -n $Name
        if ($LASTEXITCODE -ne 0) { throw "avdmanager couldn't delete the old AVD $Name (is the emulator still running?)." }
    }
    else { Write-Host "AVD $Name already exists (use -Force to make it again)."; exit 0 }
}

"no" | & $AvdManager create avd -n $Name -k $Image --force
if ($LASTEXITCODE -ne 0) { throw "avdmanager couldn't create the AVD $Name (see above)." }

$Cfg = Join-Path $AvdDir "config.ini"
if (-not (Test-Path $Cfg)) { throw "AVD config not found at $Cfg" }
$settings = [ordered]@{
    "hw.lcd.width" = "1080"; "hw.lcd.height" = "1920"; "hw.lcd.density" = "120"
    "hw.initialOrientation" = "portrait"; "hw.cpu.ncore" = "4"; "hw.ramSize" = "4096"
    "disk.dataPartition.size" = "6G"; "hw.keyboard" = "yes"; "hw.gpu.enabled" = "yes"; "hw.gpu.mode" = "auto"
    "showDeviceFrame" = "no"; "skin.dynamic" = "yes"
}
$lines = Get-Content $Cfg | Where-Object { $key = ($_ -split "=", 2)[0].Trim(); -not $settings.Contains($key) }
foreach ($k in $settings.Keys) { $lines += "$k=$($settings[$k])" }
Set-Content -Path $Cfg -Value $lines -Encoding ASCII

Write-Host ""
Write-Host "Made AVD $Name ($Image, 1080x1920). Next: scripts\start.ps1 (or scripts/start.sh in Git Bash / WSL)."
