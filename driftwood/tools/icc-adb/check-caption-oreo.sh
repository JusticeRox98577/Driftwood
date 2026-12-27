#!/bin/bash
# Run the packaged Kotlin parser on Android's regex engine, without launching
# the app or executing any of the window commands it returns.
set -eu
apk=${1:?Provide the local ICC APK}
serial=${2:-emulator-5562}
[[ "$serial" == emulator-* ]] || exit 1
device() { adb -s "$serial" "$@"; }
[[ "$(device shell getprop ro.build.version.sdk | tr -d '\r')" == 27 ]] || exit 1
work=$(mktemp -d)
remote="/data/local/tmp/dw-caption-${work##*/}"
device shell mkdir "$remote"
cleanup() {
    device shell "rm -f $remote/test.jar $remote/local.apk $remote/oat/*/*.odex $remote/oat/*/*.vdex; rmdir $remote/oat/* $remote/oat 2>/dev/null; rmdir $remote"
    rm -f "$work"/{CaptionCheck.java,CaptionCheck.class,test.jar}
    rmdir "$work"
}
trap cleanup EXIT
cat > "$work/CaptionCheck.java" <<'JAVA'
public class CaptionCheck {
    public static void main(String[] args) {
        try { check(); } catch (Throwable t) { t.printStackTrace(); System.exit(1); }
    }
    static void check() throws Exception {
        String player = "com.coastplay/com.shilapi.xcertplay.CarPlayHostActivity";
        String home = "org.oceanlive.nova/org.oceanlive.nova.ui.MainActivity";
        String data = "Stack id=2 bounds=[0,0][1080,1920] displayId=0 userId=0\n"
            + " taskId=440: " + home + " bounds=[0,0][1080,1920] userId=0 visible=true\n"
            + " taskId=429: " + player + " bounds=[19,80][1061,873] userId=0 visible=true\n"
            + " * Hist #0: ActivityRecord{50f9dc7 u0 " + player + " t429}\n"
            + "ACTIVITY " + player + " 50f9dc7 pid=8101\n"
            + "android.widget.FrameLayout{d8a8853 V.E...... ........ 0,0-1042,746 #1020002 android:id/content}\n"
            + "android.widget.LinearLayout{31c651 V.E...... ........ 0,0-1042,47 #10201ed android:id/caption}\n"
            + "mCurrentFocus=Window{5098df1 u0 " + player + "}";
        Class<?> c = Class.forName("org.oceanlive.nova.ui.OreoPanel");
        Object panel = c.getField("INSTANCE").get(null);
        Object task = c.getMethod("runningPlayer", String.class, String.class).invoke(panel, data, data);
        java.lang.reflect.Method parse = c.getMethod("captionCommand$app_iccLocal", String.class, int.class, task.getClass());
        String expected = "am stack move-task 429 1 true && (sleep 0.25; am stack move-task 429 2 true && am task resize 429 19 80 1061 873)";
        for (int height : new int[]{34,47,64}) {
            String sample = data.replace(",47 ", ","+height+" ").replace(",746 ", ","+(793-height)+" ");
            if (!expected.equals(parse.invoke(panel,sample,440,task))) throw new AssertionError("caption "+height);
        }
        if (parse.invoke(panel,data.replace("31c651 V","31c651 G"),440,task)!=null) throw new AssertionError("hidden");
        System.out.println("PASS Android 8.1 initialization and visible/hidden caption handling");
    }
}
JAVA
javac -Xlint:-options --release 8 "$work/CaptionCheck.java"
d8 --min-api 27 --output "$work/test.jar" "$work/CaptionCheck.class"
device push "$work/test.jar" "$remote/test.jar"
device push "$apk" "$remote/local.apk"
device shell "CLASSPATH=$remote/test.jar:$remote/local.apk app_process /system/bin CaptionCheck"
