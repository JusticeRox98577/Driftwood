# Windows version of start.sh: boots "icc-sim" and sets it up (density, time zone, the two 1280x400 overlay
# displays, debug.nova.icc_sim=1, the simulator app, adb forward of the bridge port). See start.sh for details.
#
#   powershell -ExecutionPolicy Bypass -File scripts\start.ps1 [-Tz UTC] [-NoBoot] [-Wipe] [-Apk path\to\app.apk]
param(
    [string]$Tz = "UTC",
    [switch]$NoBoot,
    [switch]$Wipe,
    [string]$Apk = ""
)
$ErrorActionPreference = "Stop"
$Kit = Split-Path -Parent $PSScriptRoot

$Sdk = $env:ANDROID_HOME
if (-not $Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (-not $Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$Adb = Join-Path $Sdk "platform-tools\adb.exe"
$Emulator = Join-Path $Sdk "emulator\emulator.exe"
if (-not (Test-Path $Adb)) { throw "adb not found under $Sdk" }

if (-not $NoBoot) {
    $emuArgs = @("-avd", "icc-sim", "-timezone", $Tz, "-no-snapshot-save", "-no-boot-anim")
    if ($Wipe) { $emuArgs += "-wipe-data" }
    Start-Process -FilePath $Emulator -ArgumentList $emuArgs -WindowStyle Minimized
}

Write-Host "Waiting for the emulator..."
& $Adb wait-for-device
do { Start-Sleep -Seconds 2; $b = (& $Adb shell getprop sys.boot_completed) } until ($b -match "1")
Start-Sleep -Seconds 3

& $Adb shell wm density 128
& $Adb shell settings put system accelerometer_rotation 0
# The backslash keeps the device shell from reading ";" as the end of the command (works in PowerShell 5.1 and 7)
& $Adb shell settings put global overlay_display_devices '1280x400/128\;1280x400/128'
& $Adb shell setprop debug.nova.icc_sim 1

$SimApk = Join-Path $Kit "sim-app\build\outputs\apk\debug\icc-sim-debug.apk"
if (-not (Test-Path $SimApk)) {
    Push-Location (Join-Path $Kit "sim-app"); & .\gradlew.bat assembleDebug -q; Pop-Location
}
& $Adb install -r -g $SimApk
& $Adb shell am start -n org.oceanlive.iccsim/.ControlActivity
& $Adb forward tcp:8899 tcp:8899
if ($Apk) { & $Adb install -r -g $Apk }

Write-Host ""
Write-Host "Ready. Bridge: 127.0.0.1:8899 inside the emulator, forwarded to this computer."
