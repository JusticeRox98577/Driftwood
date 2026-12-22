#!/bin/sh
# ICC ADB collector (Mac/Linux). Read-only: it only lists and reads, it changes nothing on the ICC.
# Serial numbers, the VIN, MAC addresses, coordinates and similar are taken out of the text files before you send them
# (mask, below). It can't catch everything in the car's log, so send the result privately, never to a public issue.
command -v adb >/dev/null || { echo "adb not found: put this file in the platform-tools folder and run it from there."; exit 1; }
command -v perl >/dev/null || { echo "perl not found: it is needed to take personal data out of the files."; exit 1; }
STATE="$(adb get-state 2>&1)" || case "$STATE" in
  *"more than one"*)
    echo "More than one ADB device (an emulator or a phone counts). Unplug or close the others, or pick the car's:"
    adb devices -l; echo "  ANDROID_SERIAL=<the serial in the first column> $0"; exit 1 ;;
  *) echo "No ADB device. Check cable, Device mode, and the car screen for an 'Allow USB debugging' prompt."; exit 1 ;;
esac
OUT="icc-adb-$(date +%Y%m%d-%H%M%S)"; mkdir -p "$OUT" || exit 1
mask() {
  perl -pe '
    s/^(\[[^\]]*(?:vin|serial|f18c|f190|iccid|imei|imsi|msisdn|bdaddr|macaddr|mac_addr)[^\]]*\]: )\[.*\]/$1\[<removed>\]/i;
    s/^(\S*(?:android_id|bluetooth_name|bluetooth_address|device_name|owner_info|serial|vin|account|email|phone|token|secret|password|ssid)\S*=).*/$1<removed>/i;
    s/^(Serial\s*: ).*/$1<removed>/;  s/(serialno=)\S+/$1<removed>/gi;
    s/^\S+(\s+(?:device|recovery)\s.*transport_id:)/<serial>$1/;
    s/(SSID\s*[:=]?\s*)(?:"[^"]*"|\x27.*\x27)/$1<removed>/gi;
    s/(SSID\s*[:=](?>\s*))(?!<removed>)(?:[^\r\n]+?(?=, BSSID)|[^,;\r\n]+)/$1<removed>/gi;
    s/(extra: )"[^"]*"/$1<removed>/gi;  s/"[^"]*"(?=-?(?:WPA|WEP|SAE|NONE))/<removed>/g;
    s/(?<![A-Za-z0-9])[A-HJ-NPR-Z0-9]{17}(?![A-Za-z0-9])/<17 characters>/g;
    s/(?<![0-9A-Fa-f:])(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}(?![0-9A-Fa-f:])/<mac>/g;  s/(inet6 )\S+/$1<removed>/g;
    s/-?\d{1,3}\.\d{4,}(\s*,\s*|\s+)-?\d{1,3}\.\d{4,}/<coordinates>/g;  s/((?:lat|lon|lng)(?:itude|gitude)?["=: ]{1,4})-?\d+\.\d+/$1<removed>/gi;
    s/[\w.%+-]+@[A-Za-z0-9-]+\.[A-Za-z0-9.-]*[A-Za-z]/<email>/g'
}
adb devices -l | mask | tee "$OUT/00-devices.txt"
run() { echo "  $1"; adb shell "$2" 2>&1 | mask > "$OUT/$1.txt"; }
run 01-props "getprop"
run 02-id "id; uname -a; cat /proc/version; cat /proc/cpuinfo | head -40; cat /proc/meminfo | head -5"
run 03-packages "pm list packages -f -U --show-versioncode"
run 04-features "pm list features; pm list libraries"
run 05-users "pm list users; settings list global; settings list system; settings list secure"
run 06-mounts "mount; df -h; cat /proc/partitions; ls -l /dev/block/by-name /dev/block/platform/*/by-name 2>/dev/null"
run 07-services "service list"
run 08-processes "ps -A -o USER,PID,PPID,NAME,ARGS"
run 09-network "ip addr; ip route; netstat -tlnup 2>/dev/null || ss -tlnup"
run 10-usb "ls -lR /sys/class/udc /config/usb_gadget 2>/dev/null; getprop | grep -i usb"
run 11-dirs "ls -la / /system /system/app /system/priv-app /vendor /vendor/app /product/app /product/priv-app /data/local/tmp /sdcard 2>&1"
run 12-security "getenforce; getprop ro.boot.verifiedbootstate; getprop ro.boot.flash.locked; getprop ro.debuggable; getprop ro.secure; getprop ro.build.type; getprop ro.build.tags; su -c id 2>&1; which su"
run 13-activities "dumpsys package | grep -iE 'engineer|debug|update|swdl|ota|usb|harman|fisker|tomtom|indigo' | head -400"
run 14-car "dumpsys car_service 2>/dev/null | head -400"
run 15-display "dumpsys display | head -200; dumpsys SurfaceFlinger --display-id"
run 16-logcat "logcat -d -v time"
run 17-dmesg "dmesg 2>&1 | tail -2000"
adb exec-out screencap -p > "$OUT/18-screen.png"
echo "Done. Look through $OUT first (18-screen.png is a picture of the car's screen, 16-logcat.txt is its log), then zip it"
echo "and send it privately: never attach it to a public issue."
