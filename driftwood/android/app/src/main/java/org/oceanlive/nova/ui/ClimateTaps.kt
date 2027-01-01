package org.oceanlive.nova.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.oceanlive.nova.icc.ClimatePages.Held
import org.oceanlive.nova.icc.ClimatePages.Readings
import org.oceanlive.nova.icc.ClimatePages.Slot
import org.oceanlive.nova.icc.ClimatePages
import org.oceanlive.nova.icc.StockStripPages
import org.oceanlive.nova.icc.StripFeedback

/**
 * What was just tapped on the climate page (ui/ClimatePanel.kt), shown at once in place of the car's reading, which takes a
 * moment to follow: the same rules as the climate strip's (icc/StripFeedback.kt, ClimatePages.stepped). Display only: nothing
 * is sent from here. Each tap is shown until [drop]: once the car has had its time, or when it didn't go out. Main thread only.
 */
internal class ClimateTaps {
    /** One tap's hold; a newer one on the same control takes its place. */
    sealed interface Tap
    private class Press(val change: StripFeedback.Change) : Tap
    private class Step(val held: Set<Held>) : Tap

    private val feedback = StripFeedback()
    private var stepped = Readings()
    private val steps = HashMap<Held, Step>()
    /** A new one with each change, for Compose. */
    private var turn by mutableStateOf(Any())

    /** The car's reading [read], with what was just tapped in it. */
    fun shown(read: Readings): Readings {
        turn
        val r = ClimatePages.held(read, stepped, steps.keys)
        return feedback.shown(if (Held.FAN in steps) r.copy(fanOff = stepped.fanOff) else r)
    }

    /** A tap on [s] that sends [command]; null: this control shows only what the car says (both defrosts, or one not read yet). */
    fun press(s: Slot, command: Int, read: Readings, now: Long): Tap? {
        val value = feedback.previewValue(s, command, read) ?: return null
        return Press(feedback.begin(StockStripPages.Act.Press(s), value, now)).also { turn = Any() }
    }

    /** "+" or "−" on a temperature (both sides while they are linked) or the fan. */
    fun step(s: Slot, dir: Int, read: Readings, fahrenheit: Boolean): Tap? {
        val own = ClimatePages.heldFor(s) ?: return null
        val linked = s is Slot.Temp && read.sync == true
        // linked, both sides get the driver's, one step on, whichever was tapped (CarButtons.tempTargets)
        val next = ClimatePages.stepped(shown(read), if (linked) Slot.Temp(true) else s, dir, fahrenheit)
        stepped = if (linked) next.copy(passengerT = next.driverT) else next
        val tap = Step(if (linked) setOf(Held.DRIVER_T, Held.PASSENGER_T) else setOf(own))
        for (h in tap.held) steps[h] = tap
        turn = Any()
        return tap
    }

    /** [tap] is over: the car's reading again, unless a newer tap took its place. */
    fun drop(tap: Tap) {
        when (tap) {
            is Press -> feedback.finish(tap.change)
            is Step -> for (h in tap.held) steps.remove(h, tap)
        }
        turn = Any()
    }
}
