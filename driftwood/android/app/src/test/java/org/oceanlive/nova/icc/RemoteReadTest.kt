package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Remote diagnostics outside Park: only what surely just reads, by a list of what is allowed. */
class RemoteReadTest {
    @Test fun whatOnlyReadsRuns() {
        for (c in listOf(
            "getprop", "getprop ro.build.version.release", "date", "date +%s", "date \"+%H:%M:%S\"", "uptime", "df", "df -h", "df -k -h", "ps", "ps -A", "ps -ef", "ps -A -o PID,NAME", "ps -p 1234 -T",
            "logcat -d", "logcat -d -t 500", "logcat -v time -d", "logcat -d -v time -s ethernetapp:V", "logcat -d -b main,system -T \"01-05 10:20:00.000\"", "logcat -d -e 'gear|speed' \"*:E\"", "logcat -d -b crash",
            "dumpsys display", "dumpsys SurfaceFlinger", "dumpsys window", "dumpsys window displays", "dumpsys window windows", "dumpsys media_session", "dumpsys meminfo", "dumpsys meminfo org.oceanlive.nova", "dumpsys cpuinfo",
            "dumpsys clusterproxyservice", "dumpsys activity activities", "dumpsys activity services", "dumpsys activity service com.harman.car.cluster", "dumpsys activity service com.x.y/.Main",
            "dumpsys display | grep -E \"mDisplayId=|DisplayDeviceInfo\" | cut -c1-220", "logcat -d -v time -s ethernetapp:V | grep -iE \"map|view|SOME/IP|source|media info\" | tail -n 40", "dumpsys SurfaceFlinger | grep -A 12 \"Display 2 HWC layers\"",
            "ps -A | grep -v 'root' | sort -k 5 -n -r | head -20", "getprop | cut -d: -f1 | sort -u | wc -l", "dumpsys window | tr -d '[]' | tr a-z A-Z", "getprop | tr -s ' ' | uniq -c | sort -rn | head -n 5",
            "date; uptime && df -h; ps -A | wc -l", "date;uptime", "date  ;  uptime", "dumpsys activity services | grep -c -e ServiceRecord", "dumpsys window | grep -m 1 offset", "dump\"sys\" 'display'", "getprop | grep 'a;b|c&d'",
        )) assertTrue(c, RemoteRead.allowed(c))
    }

    @Test fun everythingElseWaitsForPark() {
        for (c in listOf(
            // nothing, and halves of something
            "", " ", ";", "|", "&&", "date;", ";date", "date;;uptime", "date | ", "| grep x", "date && ", "date \"", "date '", "getprop | | grep x",
            // what changes or opens something
            "reboot", "am start -n a/b", "am broadcast -a x", "input tap 1 1", "settings put global x 1", "settings get global x", "setprop a b", "svc wifi disable", "pm clear x", "rm x", "cat /proc/cmdline", "id", "echo ok", "sleep 5",
            "service call window 1", "cmd statusbar expand", "nova-vhal set 1 2", "toybox date", "sh -c date", "su", "top", "ls", "stop", "start", "kill 1", "screencap -p", "uiautomator dump",
            "date; reboot", "date && reboot", "date | reboot", "getprop | grep x | sh", "date & reboot", "date || reboot", "date |& grep x", "date &", "date &&& uptime", "! date", "x=1 date", "time date", "exec date", "eval date", "/system/bin/date",
            // the shell's own ways to do more, in quotes too
            "date > /sdcard/x", "date >> x", "logcat -d < x", "date `reboot`", "date \$(reboot)", "getprop \"\$(reboot)\"", "getprop '`reboot`'", "getprop \$HOME", "date\nreboot", "date\rreboot", "date\treboot", "date \\; reboot", "(date)", "{ date; }", "date # x", "getprop ~",
            "getprop ro.*", "getprop ro.?", "getprop [a]", "dumpsys {display,window}", "getprop\u0000", "getprop \u00a0x", "dаte",
            // readers with something that isn't reading
            "getprop a b", "getprop -T", "getprop -Z x", "date 12251200", "date -s 1", "date -u", "date + x", "date +", "uptime -p", "df /data", "df -h /data", "ps -Z", "ps x", "ps -o NAME=x", "ps -p", "ps --help",
            "logcat", "logcat -v time", "logcat -c", "logcat -d -c", "logcat -dc", "logcat -cd", "logcat -d --clear", "logcat -d -f /sdcard/x", "logcat -d -f/sdcard/x", "logcat -d -G 1M", "logcat -d -P ''", "logcat -d -S", "logcat -d -g", "logcat -d -r 1 -n 2",
            "logcat -v -d", "logcat -d -v", "logcat -d -v -c", "logcat -d -e -c", "logcat -t 5", "logcat -d *:S", "logcat -d x", "logcat -d -D", "logcat -d -L", "logcat -d -b main -c", "logcat -d --file=x", "logcat -d -- -c",
            // dumpsys: other services, and words after one that's allowed
            "dumpsys", "dumpsys -l", "dumpsys -t 5 display", "dumpsys battery", "dumpsys battery set level 5", "dumpsys battery reset", "dumpsys package x", "dumpsys deviceidle force-idle", "dumpsys activity", "dumpsys activity service", "dumpsys activity service a b",
            "dumpsys activity broadcasts", "dumpsys activity service com.x.setup", "dumpsys activity service com.x --reset", "dumpsys SurfaceFlinger --latency-clear", "dumpsys SurfaceFlinger --latency x", "dumpsys SurfaceFlinger --static-screen", "dumpsys display x",
            "dumpsys window -a", "dumpsys window tokens", "dumpsys meminfo --package x", "dumpsys meminfo a b", "dumpsys media_session --reset", "dumpsys clusterproxyservice x", "dumpsys activity service com.x.EnableIt", "dumpsys gfxinfo x reset", "dumpsys wifi", "dumpsys cpuinfo -a",
            // filters: at the start, with a file, writing one, or without an end
            "grep x", "grep x /data/x", "head -5", "date; sort", "date && wc -l", "getprop | grep x /data/x", "getprop | grep", "getprop | grep -r x", "getprop | grep -R x", "getprop | grep -f x", "getprop | grep -e x y", "getprop | grep -e x -e y", "getprop | grep -A x y", "getprop | grep --include=x y",
            "getprop | tail -f", "getprop | tail -n 5 x", "getprop | tail -n", "getprop | head x", "getprop | head -c 5", "getprop | head -n -5", "getprop | sort -o /sdcard/x", "getprop | sort -o/sdcard/x", "getprop | sort x", "getprop | sort -no x", "getprop | sort -T /sdcard",
            "getprop | uniq a b", "getprop | uniq a", "getprop | wc x", "getprop | cut -c1-5 x", "getprop | cut -f x", "getprop | tr a b c", "getprop | tr", "getprop | tr -d", "getprop | sed s/a/b/", "getprop | awk 1", "getprop | xargs reboot", "getprop | tee x", "getprop | dumpsys display", "getprop | cat",
            "getprop " + "x".repeat(1_100),
        )) assertFalse(c, RemoteRead.allowed(c))
    }

    /** None of what may change something can hide in a name that is on the list itself. */
    @Test fun whoMayRunWhat() {
        assertNull("in Park everything", RemoteRead.refusal("reboot", parked = true, owners = true, gear = "P")); assertNull(RemoteRead.refusal("reboot", parked = true, owners = false, gear = "P"))
        assertNull(RemoteRead.refusal(" dumpsys display \n", parked = false, owners = true, gear = "D"))
        assertEquals("a tester's car", "(refused: shell commands run only in Park, gear D)", RemoteRead.refusal("dumpsys display", parked = false, owners = false, gear = "D"))
        for (g in listOf("D", "R", "not read")) RemoteRead.refusal("am start x", parked = false, owners = true, gear = g)!!.let { assertTrue(it, it.startsWith("(refused: outside Park") && "gear $g" in it && "dumpsys" in it) }
    }

    /** On the road nothing shows on the screen, whatever the command is, and the same look at the gear decides whether it runs. */
    @Test fun nothingDrawsTheDriversEye() {
        val base = File("src/main/java/org/oceanlive/nova")
        val job = File(base, "icc/RemoteDiag.kt").readText().substringAfter("val n = job.getString").substringBefore("204 -> Unit")
        assertEquals(1, Regex("say\\(").findAll(job).count()); assertTrue("if (fresh && parked) say(" in job)
        assertEquals("looked at once", 1, Regex("Driving\\.parked\\(").findAll(job).count()); assertEquals(1, Regex("RemoteRead\\.refusal\\(cmd, parked, org\\.oceanlive\\.nova\\.OwnerPreview\\.untriedCommands,").findAll(job).count())
        assertTrue("LocalAdb.exec(cmd.trim(), 20_000, totalMs = ROAD_MS)" in job); assertTrue("DriveLog.add(" in job)
        val page = File(base, "ui/AdbScreen.kt").readText()
        for (words in listOf("While driving only those run that just read", "while driving nothing shows", "All of them are in the Drive log")) assertTrue(words, words in page)
    }
}
