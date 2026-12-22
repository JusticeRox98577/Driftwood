# Windows version of start.sh: boots "icc-sim" and sets it up (density, time zone, the two 1280x400 overlay
# displays, debug.nova.icc_sim=1, the simulator app, adb forward of the bridge port). See start.sh for details.
#
#   powershell -ExecutionPolicy Bypass -File scripts\start.ps1 [-Tz UTC] [-NoBoot] [-Wipe] [-Apk path\to\app.apk]
#
# When icc-sim is already running it is set up again as it is. -NoBoot: never start one (just set up the running one;
# $env:ANDROID_SERIAL picks one of several).
param(
    [string]$Tz = "UTC",
    [switch]$NoBoot,
    [switch]$Wipe,
    [string]$Apk = ""
)
$ErrorActionPreference = "Stop"
$Kit = Split-Path -Parent $PSScriptRoot
$Name = "icc-sim"

$Sdk = $env:ANDROID_HOME
if (-not $Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (-not $Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$AdbExe = Join-Path $Sdk "platform-tools\adb.exe"
$Emulator = Join-Path $Sdk "emulator\emulator.exe"
if (-not (Test-Path $AdbExe)) { throw "adb not found under $Sdk" }
$env:ANDROID_HOME = $Sdk        # Gradle needs it below

# Every adb call names the emulator (-s), so a phone that is plugged in too is never changed.
$Serial = ""

# A native program's error doesn't stop PowerShell by itself, so this checks the exit code.
function Invoke-Adb {
    & $AdbExe -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "adb $($args -join ' ') failed (exit code $LASTEXITCODE)" }
}

# One adb command's first line of output; "" when it fails (for example while the emulator is still starting).
function Read-Adb([string]$device, [string[]]$command) {
    $ErrorActionPreference = "Continue"     # only in this function: adb's error text is expected here
    $out = & $AdbExe -s $device @command 2>$null
    return "$($out | Select-Object -First 1)".Trim()
}

function Get-Emulators {
    & $AdbExe devices | ForEach-Object { if ($_ -match '^(emulator-\d+|127\.0\.0\.1:19250)\s+device\b') { $Matches[1] } }
}

# The running "icc-sim" emulator's serials (127.0.0.1:19250 is that one too: start.sh --adb-tcp makes it).
function Get-IccSim {
    Get-Emulators | Where-Object { $_ -eq "127.0.0.1:19250" -or (Read-Adb $_ @("emu", "avd", "name")) -eq $Name }
}

$Proc = $null
$open = @()
if (-not $NoBoot) { $open = @(Get-IccSim) }
if ($open.Count -gt 0) {
    # the same AVD can't run twice: use the one that is open
    if ($Wipe) { throw "$Name is already running: close it first, then run this with -Wipe again." }
    Write-Host "$Name is already running: using it."
    $Serial = $open[0]
} elseif ($NoBoot) {
    if ($env:ANDROID_SERIAL) {
        $Serial = $env:ANDROID_SERIAL
        $qemu = (Read-Adb $Serial @("shell", "getprop", "ro.kernel.qemu")) + (Read-Adb $Serial @("shell", "getprop", "ro.boot.qemu"))
        if ($qemu -notmatch "1") { throw "ANDROID_SERIAL=$Serial is not a running emulator: nothing done." }
    } else {
        $running = @(Get-Emulators)
        $ours = @(Get-IccSim)
        if ($ours.Count -gt 0) { $Serial = $ours[0] }
        elseif ($running.Count -eq 1) { $Serial = $running[0] }
        else { throw "No running $Name emulator found (or several others): start it, or set ANDROID_SERIAL to one from ""adb devices""." }
    }
} else {
    if (-not (Test-Path $Emulator)) { throw "emulator not found under $Sdk (sdkmanager --install emulator)" }
    # a console port of its own, so its serial is known (another emulator may be running)
    $listed = (& $AdbExe devices) -join "`n"
    $port = 5554
    while ($listed -match "emulator-$port\b") { $port += 2; if ($port -gt 5584) { throw "Too many emulators are running." } }
    $Serial = "emulator-$port"
    $emuArgs = @("-avd", $Name, "-port", "$port", "-timezone", $Tz, "-no-snapshot-save", "-no-boot-anim")
    if ($Wipe) { $emuArgs += "-wipe-data" }
    $Proc = Start-Process -FilePath $Emulator -ArgumentList $emuArgs -WindowStyle Minimized -PassThru
}
Write-Host "Device: $Serial"

Write-Host "Waiting for the emulator to finish starting (5 minutes at most)..."
$booted = $false
for ($i = 0; $i -lt 150; $i++) {
    if ($Proc -and $Proc.HasExited) { throw "The emulator stopped. To see why, run: ""$Emulator"" -avd $Name" }
    if ((Read-Adb $Serial @("shell", "getprop", "sys.boot_completed")) -eq "1") { $booted = $true; break }
    Start-Sleep -Seconds 2
}
if (-not $booted) { throw "The emulator didn't finish starting in 5 minutes. If it is only slow, wait for it and run this again with -NoBoot." }
Start-Sleep -Seconds 3

Invoke-Adb shell wm density 128
Invoke-Adb shell settings put system accelerometer_rotation 0
# -timezone above sets the zone at boot; this also covers -NoBoot (needs root on "default" images, ignored otherwise)
$null = Read-Adb $Serial @("root")
Start-Sleep -Seconds 3
$null = Read-Adb $Serial @("wait-for-device")
$null = Read-Adb $Serial @("shell", "setprop", "persist.sys.timezone", $Tz)
# The backslash keeps the device shell from reading ";" as the end of the command (works in PowerShell 5.1 and 7)
Invoke-Adb shell settings put global overlay_display_devices '1280x400/128\;1280x400/128'
Invoke-Adb shell setprop debug.nova.icc_sim 1

# always built (quick when nothing changed), so the emulator never keeps an app older than this folder
$SimApk = Join-Path $Kit "sim-app\build\outputs\apk\debug\icc-sim-debug.apk"
Write-Host "Building the simulator app..."
Push-Location (Join-Path $Kit "sim-app")
try {
    & .\gradlew.bat assembleDebug -q
    if ($LASTEXITCODE -ne 0) { throw "The simulator app didn't build (see above). It needs a JDK 17 to 27: set JAVA_HOME to it, for example Android Studio's jbr folder." }
} finally { Pop-Location }
Invoke-Adb install -r -g $SimApk
Invoke-Adb shell am start -n org.oceanlive.iccsim/.ControlActivity
Invoke-Adb forward tcp:8899 tcp:8899
if ($Apk) { Invoke-Adb install -r -g $Apk }

# One question to the bridge through the forward: its reply line, or "" when there is none.
function Read-Bridge([string]$line) {
    try {
        $c = New-Object System.Net.Sockets.TcpClient("127.0.0.1", 8899)
        try {
            $stream = $c.GetStream()
            $stream.ReadTimeout = 3000
            $bytes = [Text.Encoding]::ASCII.GetBytes("$line`n")
            $stream.Write($bytes, 0, $bytes.Length)
            return "$((New-Object IO.StreamReader($stream)).ReadLine())"
        } finally { $c.Close() }
    } catch { return "" }
}
$reply = ""
for ($i = 0; $i -lt 10; $i++) {
    $reply = Read-Bridge "GETI 557844999"
    if ($reply) { break }
    Start-Sleep -Seconds 2
}
if ($reply -notlike "OK*") {
    throw "Set up, but the bridge gives no good reply ($reply). Open the ICC simulator app in the emulator and look at its ""bridge"" line."
}

Write-Host ""
Write-Host "Ready. Bridge: 127.0.0.1:8899 inside the emulator, forwarded to this computer ($reply)."
