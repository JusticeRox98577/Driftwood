package org.oceanlive.nova.icc

import org.oceanlive.nova.link.Gear

/**
 * Quick settings, "Restart screen" (the Ocean's ICC only): restarts the center screen through the car's own ADB, as the
 * shell user, no root (seen to work on one car: its ADB answers again about 50 s later). Only in Park as the head unit itself reads
 * it (VhalBridge.writeGear: fresh, standing still, never Demo's; unread is not Park), and a second tap
 * ([org.oceanlive.nova.ui.QsConfirm]), as the sheet can be opened anywhere. The gear is asked again right before the
 * command goes out, which is sent once and never repeated.
 */
object ScreenPower {
    enum class Action(
        /** What the car's ADB runs. */
        val command: String,
        /** The tile while nothing runs, and the line under the sheet while the car works on it. */
        val idle: String, val working: String,
        val failed: String,
    ) {
        RESTART("reboot", "Takes about a minute", "Restarting the screen…", "The screen didn't restart"),
        POWER_OFF("reboot -p", "Until the car wakes", "Powering off the screen…", "The screen didn't power off"),
    }

    /** "Power off screen" isn't offered: it isn't proven yet that the screen comes back by itself the next time the car wakes. */
    const val POWER_OFF_PROVEN = false

    const val PARK_FIRST = "Put the car in Park first"
    const val NO_ADB = "The car's ADB didn't answer."

    /** A screen still on this long after the command isn't going to restart. */
    const val WATCH_MS = 15_000L
    /** A command that had to wait longer than this behind another one isn't sent any more: nobody expects it by then. */
    const val STALE_MS = 5_000L

    /** Pure: whether the sheet offers [a]. [gear]: the head unit's own, null when not read; [adb]: the car's ADB answers. */
    fun offered(a: Action, icc: Boolean, gear: Gear?, adb: Boolean, demo: Boolean): Boolean =
        icc && adb && !demo && gear == Gear.P && (a != Action.POWER_OFF || POWER_OFF_PROVEN)

    /** [offered] now, from what is already known: never asks the car, never blocks. */
    fun offeredNow(a: Action, icc: Boolean): Boolean =
        offered(a, icc, VhalBridge.gear(), LocalAdb.answering, org.oceanlive.nova.Demo.on.value)

    /** Not sent: [message] says why. */
    private class NotSent(message: String) : RuntimeException(message)

    /**
     * Sends [a] once and waits for the screen to go dark. Returns the line for the driver: why it didn't, or still
     * [Action.working] when the car's ADB dropped the link, which is how a restart begins. Blocking, off the main thread. [exec]: LocalAdb.exec, which runs its second argument right before it sends
     * (it may have waited behind another command).
     */
    fun send(
        a: Action,
        gear: () -> Gear? = { VhalBridge.gear() },
        now: () -> Long = { android.os.SystemClock.elapsedRealtime() },
        sleep: (Long) -> Unit = { Thread.sleep(it) },
        log: (String) -> Unit = { DriveLog.add(it) },
        exec: (String, () -> Unit) -> String = { c, before -> LocalAdb.exec(c, WATCH_MS.toInt(), waitMs = 1_500, retry = false, totalMs = WATCH_MS, before = before) },
    ): String {
        val asked = now()
        val said = try {
            val out = exec("${a.command} 2>&1; echo rc=$?") {
                if (gear() != Gear.P) throw NotSent(PARK_FIRST)
                if (now() - asked > STALE_MS) throw NotSent(a.failed)
                log("Screen: ${a.command}")
            }.trim()
            // taken: Android shuts down in its own time
            if (out.endsWith("rc=0")) sleep(WATCH_MS)
            log("Screen: still on after ${a.command}: ${out.take(200)}")
            a.failed
        } catch (e: NotSent) {
            e.message!!
        } catch (e: LocalAdb.StreamTimeout) {
            log("Screen: still on after ${a.command}: ${e.partial.take(200)}")
            a.failed
        } catch (e: java.net.ConnectException) {
            NO_ADB
        } catch (e: java.net.SocketTimeoutException) {
            NO_ADB                                              // no hello: it never went out
        } catch (e: java.io.IOException) {
            // cut off once it was sent: that is the screen shutting down, not a failure
            sleep(WATCH_MS)
            a.working
        } catch (e: IllegalStateException) {
            NO_ADB                                              // it wants a key
        }
        return said
    }
}
