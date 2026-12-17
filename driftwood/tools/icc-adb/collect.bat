@echo off
rem ICC ADB collector (Windows). Read-only: it only lists and reads, it changes nothing on the ICC.
rem Put this file next to adb.exe (the platform-tools folder) and double-click it.
setlocal
set OUT=icc-adb-%DATE:~-4%%DATE:~4,2%%DATE:~7,2%-%RANDOM%
mkdir %OUT%
echo Looking for the ICC...
adb devices -l > %OUT%\00-devices.txt
type %OUT%\00-devices.txt
adb get-state 1>nul 2>nul || (echo. & echo No ADB device. Check the cable, Device mode, and look on the car screen for an "Allow USB debugging" prompt. & echo Also send a screenshot of Device Manager. & pause & exit /b)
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
adb exec-out screencap -p > %OUT%\18-screen.png
echo.
echo Done. Zip the folder %OUT% and send it.
pause
exit /b
:run
echo   %~1
adb shell "%~2" > %OUT%\%~1.txt 2>&1
exit /b
