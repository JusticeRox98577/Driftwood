@echo off
rem ICC ADB collector (Windows). Read-only: it only lists and reads, it changes nothing on the ICC.
rem Put this file next to adb.exe (the platform-tools folder) and double-click it.
rem Serial numbers, the VIN, MAC addresses, coordinates and similar are taken out of the text files at the end (the
rem PowerShell part at the bottom). It can't catch everything in the car's log, so send the result privately.
setlocal
rem the date from PowerShell: %DATE% looks different in every country (and can hold slashes and spaces)
set "STAMP="
for /f %%i in ('powershell -NoProfile -Command "Get-Date -Format yyyyMMdd-HHmmss"') do set "STAMP=%%i"
if not defined STAMP set "STAMP=%RANDOM%%RANDOM%"
set "OUT=%CD%\icc-adb-%STAMP%"
mkdir "%OUT%" || (echo Can't make the folder "%OUT%". & pause & exit /b 1)
echo Looking for the ICC...
adb devices -l > "%OUT%\00-devices.txt"
type "%OUT%\00-devices.txt"
adb get-state 2>&1 | findstr /C:"more than one" >nul && (echo. & echo More than one ADB device: an emulator or a phone counts too. Unplug or close the others and run this again, & echo or first type: set ANDROID_SERIAL=^<the serial in the first column above^> & rmdir /s /q "%OUT%" & pause & exit /b 1)
adb get-state 1>nul 2>nul || (echo. & echo No ADB device. Check the cable, Device mode, and look on the car screen for an "Allow USB debugging" prompt. & echo Also send a screenshot of Device Manager. & rmdir /s /q "%OUT%" & pause & exit /b 1)
call :run 01-props        "getprop"
call :run 02-id           "id; uname -a; cat /proc/version; cat /proc/cpuinfo | head -40; cat /proc/meminfo | head -5"
call :run 03-packages     "pm list packages -f -U --show-versioncode"
call :run 04-features     "pm list features; pm list libraries"
call :run 05-users        "pm list users; settings list global; settings list system; settings list secure"
call :run 06-mounts       "mount; df -h; cat /proc/partitions; ls -l /dev/block/by-name /dev/block/platform/*/by-name 2>/dev/null"
call :run 07-services     "service list"
call :run 08-processes    "ps -A -o USER,PID,PPID,NAME,ARGS"
call :run 09-network      "ip addr; ip route; netstat -tlnup 2>/dev/null || ss -tlnup"
call :run 10-usb          "ls -lR /sys/class/udc /config/usb_gadget 2>/dev/null; getprop | grep -i usb"
call :run 11-dirs         "ls -la / /system /system/app /system/priv-app /vendor /vendor/app /product/app /product/priv-app /data/local/tmp /sdcard 2>&1"
call :run 12-security     "getenforce; getprop ro.boot.verifiedbootstate; getprop ro.boot.flash.locked; getprop ro.debuggable; getprop ro.secure; getprop ro.build.type; getprop ro.build.tags; su -c id 2>&1; which su"
call :run 13-activities   "dumpsys package | grep -iE 'engineer|debug|update|swdl|ota|usb|harman|fisker|tomtom|indigo' | head -400"
call :run 14-car          "dumpsys car_service 2>/dev/null | head -400"
call :run 15-display      "dumpsys display | head -200; dumpsys SurfaceFlinger --display-id"
call :run 16-logcat       "logcat -d -v time"
call :run 17-dmesg        "dmesg 2>&1 | tail -2000"
echo Taking a screenshot of each screen...
adb exec-out screencap -p > "%OUT%\18-screen.png"
echo Taking personal data out of the text files...
powershell -NoProfile -ExecutionPolicy Bypass -Command "$s=[IO.File]::ReadAllText('%~f0'); iex $s.Substring($s.IndexOf('#PS'+'#'))"
if errorlevel 1 (echo. & echo That failed, so the files still hold serial numbers and the VIN: don't send "%OUT%", report this message instead. & pause & exit /b 1)
echo.
echo Done. Look through the folder first: 18-screen.png is a picture of the car's screen, 16-logcat.txt is its log.
echo Then zip "%OUT%" and send it privately: never attach it to a public issue.
pause
exit /b
:run
echo   %~1
adb shell "%~2" > "%OUT%\%~1.txt" 2>&1
exit /b

#PS#
$ErrorActionPreference = 'Stop'
try {
  $gone = '$1<removed>'
  $rules = @(
    @('(?im)^(\[[^\]\r\n]*(?:vin|serial|f18c|f190|iccid|imei|imsi|msisdn|bdaddr|macaddr|mac_addr)[^\]\r\n]*\]: )\[.*\]', '$1[<removed>]'),
    @('(?im)^(\S*(?:android_id|bluetooth_name|bluetooth_address|device_name|owner_info|serial|vin|account|email|phone|token|secret|password|ssid)\S*=)[^\r\n]*', $gone),
    @('(?m)^(Serial\s*: )[^\r\n]*', $gone),
    @('(?i)(serialno=)\S+', $gone),
    @('(?m)^\S+(\s+(?:device|recovery)\s.*transport_id:)', '<serial>$1'),
    @('(?i)(SSID[ \t]*[:=]?[ \t]*)(?:"[^"\r\n]*"|\x27[^\r\n]*\x27)', $gone),
    @('(?i)(SSID[ \t]*[:=](?>[ \t]*))(?!<removed>)(?:[^\r\n]+?(?=, BSSID)|[^,;\r\n]+)', $gone),
    @('(?i)(extra: )"[^"\r\n]*"', $gone),
    @('"[^"\r\n]*"(?=-?(?:WPA|WEP|SAE|NONE))', '<removed>'),
    @('(?<![A-Za-z0-9])[A-HJ-NPR-Z0-9]{17}(?![A-Za-z0-9])', '<17 characters>'),
    @('(?<![0-9A-Fa-f:])(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}(?![0-9A-Fa-f:])', '<mac>'),
    @('(inet6 )\S+', $gone),
    @('-?\d{1,3}\.\d{4,}([ \t]*,[ \t]*|[ \t]+)-?\d{1,3}\.\d{4,}', '<coordinates>'),
    @('(?i)((?:lat|lon|lng)(?:itude|gitude)?["=: ]{1,4})-?\d+\.\d+', $gone),
    @('[\w.%+-]+@[A-Za-z0-9-]+\.[A-Za-z0-9.-]*[A-Za-z]', '<email>')
  )
  foreach ($f in Get-ChildItem -LiteralPath $env:OUT -Filter *.txt) {
    $t = [IO.File]::ReadAllText($f.FullName)
    foreach ($r in $rules) { $t = [regex]::Replace($t, $r[0], $r[1]) }
    [IO.File]::WriteAllText($f.FullName, $t)
  }
  exit 0
} catch { Write-Host $_; exit 1 }
