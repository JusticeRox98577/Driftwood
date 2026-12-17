package org.oceanlive.nova.icc

import kotlin.concurrent.thread

/**
 * Presses the climate strip's touch buttons (the strip under the Ocean's screen: link, A/C, front and rear
 * defrost, mute, passenger unlink) the way a finger does: a touch written to the strip's own touch device
 * (/dev/input/event1, "Atmel maXTouch", 1280 wide) through the car's ADB, whose shell user may write it
 * (group input). Fisker's strip app then acts as for a finger. Positions from the owner's recorded taps.
 * Temperature and fan are physical buttons that go straight to the car, so they aren't here.
 */
object ClimateStrip {
    const val DEVICE = "/dev/input/event1"

    enum class Button(val label: String, val x: Int) {
        LINK("Link / unlink", 31),
        AC("A/C", 340),
        FRONT_DEFROST("Front defrost", 563),
        REAR_DEFROST("Rear defrost", 755),
        MUTE("Mute", 988),
        PASSENGER_UNLINK("Passenger unlink", 1274),
    }

    private var tracking = 1000

    /** Pure: the sendevent commands for one tap at [x] on the strip (multi-touch slot 0, then lift). */
    fun tapCommands(x: Int, id: Int, device: String = DEVICE): String {
        val c = x.coerceIn(0, 1280)
        return listOf(
            "3 47 0", "3 57 $id", "3 53 $c", "3 54 30", "3 0 $c", "3 1 30", "1 330 1", "0 0 0",
            "3 57 4294967295", "1 330 0", "0 0 0",
        ).joinToString("; ") { "sendevent $device $it" }.let { taps ->
            // a short hold between press and lift, like a finger
            taps.replace("sendevent $device 0 0 0; sendevent $device 3 57", "sendevent $device 0 0 0; sleep 0.08; sendevent $device 3 57")
        }
    }

    /** Taps [b] in the background; [done] gets "" on success or the error. */
    fun press(b: Button, done: (String) -> Unit = {}) {
        val id = ++tracking
        thread(name = "climate-tap", isDaemon = true) {
            val r = runCatching { LocalAdb.exec(tapCommands(DriveSide.tapX(b, DriveSide.rhd), id), 10_000) }
            done(r.fold({ out -> if (out.contains("denied", true) || out.contains("failed", true)) out.trim() else "" }, { it.message ?: "failed" }))
        }
    }
}
