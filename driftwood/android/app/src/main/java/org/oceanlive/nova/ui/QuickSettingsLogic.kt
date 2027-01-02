package org.oceanlive.nova.ui

/*
 * Quick settings (the swipe down from the top, like Android's own shade, which the Ocean's ICC doesn't have): the pure
 * parts, tested without Android. The gesture that opens it ([QsGesture]), which tiles show and what they say
 * ([QsTiles]), how many columns ([QsTiles.columns]) and which notifications are listed ([QsNotes]).
 * The sheet itself is ui/QuickSettings.kt; over other apps on the ICC, icc/QuickStrip.kt.
 */

/**
 * The swipe down from the top edge, as a small state machine in dp and milliseconds. A touch that starts in the top
 * [zoneDp] and moves down more than [slopDp] (more down than sideways) is the sheet's; anything else (a tap, a long
 * press, a sideways or upward swipe) is let through to whatever is underneath. On release a pull of [openDp] or a quick
 * flick ([flickDpPerMs]) opens the sheet, a shorter one lets it fall back.
 */
class QsGesture(
    val zoneDp: Float = ZONE_DP,
    val slopDp: Float = SLOP_DP,
    val openDp: Float = OPEN_DP,
    val flickDpPerMs: Float = FLICK_DP_PER_MS,
    val holdMs: Long = HOLD_MS,
) {
    enum class Phase { IDLE, WAITING, DRAGGING, PASS }
    enum class Release { OPEN, FALL_BACK, PASS }

    var phase = Phase.IDLE
        private set
    private var downAt = 0L
    /** How far down the finger is from where it went down (dp), while [Phase.DRAGGING]. */
    var pullDp = 0f
        private set
    private var lastDy = 0f
    private var lastAt = 0L
    private var speed = 0f

    /** The finger went down [yDp] from the top of the screen. True when the gesture is watched (in the zone). */
    fun down(yDp: Float, atMs: Long): Boolean {
        downAt = atMs; lastAt = atMs; lastDy = 0f; pullDp = 0f; speed = 0f
        phase = if (yDp in 0f..zoneDp) Phase.WAITING else Phase.PASS
        return phase == Phase.WAITING
    }

    /** The finger is [dxDp], [dyDp] from where it went down. */
    fun move(dxDp: Float, dyDp: Float, atMs: Long): Phase {
        when (phase) {
            Phase.WAITING -> {
                val ax = kotlin.math.abs(dxDp)
                phase = when {
                    dyDp > slopDp && dyDp > ax * 1.2f -> Phase.DRAGGING
                    ax > slopDp || dyDp < -slopDp -> Phase.PASS
                    // held still: a long press for the app underneath
                    atMs - downAt >= holdMs && ax <= slopDp && dyDp <= slopDp -> Phase.PASS
                    else -> Phase.WAITING
                }
            }
            else -> {}
        }
        if (phase == Phase.DRAGGING) {
            val dt = (atMs - lastAt).coerceAtLeast(1L)
            if (atMs > lastAt) speed = (dyDp - lastDy) / dt
            lastDy = dyDp; lastAt = atMs
            pullDp = (dyDp - slopDp).coerceAtLeast(0f)
        }
        return phase
    }

    /** The finger came up. */
    fun up(atMs: Long): Release {
        val p = phase
        phase = Phase.IDLE
        if (p != Phase.DRAGGING) return Release.PASS
        val recent = atMs - lastAt <= 100
        return if (pullDp >= openDp || (recent && speed >= flickDpPerMs)) Release.OPEN else Release.FALL_BACK
    }

    /** The touch was taken away (another window, the system). */
    fun cancel(): Release { val p = phase; phase = Phase.IDLE; return if (p == Phase.DRAGGING) Release.FALL_BACK else Release.PASS }

    companion object {
        /** The top band that starts the swipe: thin, so taps near the top of apps still land. */
        const val ZONE_DP = 20f
        const val SLOP_DP = 12f
        const val OPEN_DP = 72f
        const val FLICK_DP_PER_MS = .55f
        const val HOLD_MS = 450L

        /** Pure: how much of a [sheetDp] tall sheet shows for a pull of [pullDp] (0..1). */
        fun fraction(pullDp: Float, sheetDp: Float): Float = if (sheetDp <= 0f) 0f else (pullDp / sheetDp).coerceIn(0f, 1f)

        /**
         * Pure: whether an open sheet closes when the finger lets go after dragging it up by [upDp] (positive = up) at
         * [speedDpPerMs] (positive = up): a quarter of its height, or a flick up.
         */
        fun closes(upDp: Float, sheetDp: Float, speedDpPerMs: Float): Boolean =
            upDp >= sheetDp * .25f || (upDp > SLOP_DP && speedDpPerMs >= FLICK_DP_PER_MS)
    }
}

/** Day, night or by the sun: the look's (and the Navigate map's) setting. Mirrors nav.map.MapTheme.Mode. */
enum class QsLook(val label: String) { AUTO("Auto"), DAY("Day"), NIGHT("Night");
    /** The next one on a tap: Auto, Day, Night, Auto. */
    fun next(): QsLook = entries[(ordinal + 1) % entries.size]
}

/** The tiles a sheet can show (the sliders, clock and notifications aside). */
enum class QsTileId { WIFI, BLUETOOTH, DND, LOOK, CAR_DATA, DRIVER_DISPLAY, CLIMATE_BAR, SETTINGS, HOME, SEND_TO_CAR, STOP_CHARGING, RESTART_SCREEN, POWER_OFF_SCREEN }

/**
 * What the tiles are made from. A null means the thing isn't there on this screen (no Wi-Fi, no Bluetooth, no
 * notification-policy access, not the ICC): its tile is left out rather than shown greyed.
 */
data class QsInputs(
    val wifiOn: Boolean? = null,
    /** The screen is the car's hotspot now: Wi-Fi is off meanwhile, and turning it on ends the hotspot. */
    val hotspot: Boolean = false,
    val wifiNetwork: String? = null,
    /** Online over the car's modem, not over this Wi-Fi (icc/WayOnline.kt). */
    val throughCar: Boolean = false,
    val bluetoothOn: Boolean? = null,
    val bluetoothDevice: String? = null,
    val dndOn: Boolean? = null,
    val look: QsLook = QsLook.AUTO,
    /** The car data source's name ("Car's own", "OBD", "Both", "Demo"), or null to leave the tile out. */
    val carData: String? = null,
    /** Directions on the car's driver display (the ICC's setting), or null where there's no such setting. */
    val driverDisplay: Boolean? = null,
    /**
     * Which bar the climate display shows, Driftwood's or Fisker's (icc/ClimateBar.kt), or null to leave the tile out
     * (not the ICC, or no climate display).
     */
    val climateBar: org.oceanlive.nova.icc.ClimateBar.Decision? = null,
    /** Show the "Send to car" tile (ui/SendToCarActivity.kt): the sheet sets it; off by default. */
    val sendToCar: Boolean = false,
    /**
     * "Stop charging" (icc/ChargeStartStop.kt): what the car's charging reads ("Charging, 7.2 kW"), only while it
     * charges in Park and not in Demo (ChargeStartStop.showStopTile); null leaves the tile out.
     */
    val stopCharging: String? = null,
    /** "Restart screen" and "Power off screen" (icc/ScreenPower.kt): what the tile says, or null to leave it out (ScreenPower.offered). */
    val restartScreen: String? = null,
    val powerOffScreen: String? = null,
)

/**
 * One tile: its [label] in plain words, its [state] under it, and [on] for the toggles (lit when true; null for the
 * ones that only show something or open a page). [more]: a long press opens more (Wi-Fi's and Bluetooth's panels).
 */
data class QsTile(val id: QsTileId, val label: String, val state: String, val on: Boolean?, val more: Boolean = false) {
    /** What a screen reader says. */
    val spoken: String get() = "$label, $state"
}

object QsTiles {
    /**
     * Pure: the tiles to show for [i], in order. [armed]: the tile waiting for its second tap to turn off ([QsConfirm]),
     * which says so in place of its state.
     */
    fun build(i: QsInputs, armed: QsTileId? = null): List<QsTile> = buildList {
        // first while it shows: it is there to be found quickly, and only while the car charges
        i.stopCharging?.let { add(QsTile(QsTileId.STOP_CHARGING, "Stop charging", it, null)) }
        i.wifiOn?.let { on ->
            add(QsTile(QsTileId.WIFI, "Wi-Fi", when { armed == QsTileId.WIFI && (on || i.hotspot) -> if (on) QsConfirm.AGAIN else QsConfirm.AGAIN_ON
                !on -> org.oceanlive.nova.icc.Wifi.offWords(i.hotspot)
                else -> org.oceanlive.nova.icc.WayOnline.words(i.wifiNetwork, i.throughCar, "On, not connected") }, on, more = true))
        }
        i.bluetoothOn?.let { on ->
            add(QsTile(QsTileId.BLUETOOTH, "Bluetooth", when { !on -> "Off"; armed == QsTileId.BLUETOOTH -> QsConfirm.AGAIN
                i.bluetoothDevice != null -> i.bluetoothDevice; else -> "On" }, on, more = true))
        }
        i.dndOn?.let { on -> add(QsTile(QsTileId.DND, "Do not disturb", if (on) "On" else "Off", on)) }
        add(QsTile(QsTileId.LOOK, "Appearance", when (i.look) {
            QsLook.AUTO -> "Auto (by the sun)"; QsLook.DAY -> "Always day"; QsLook.NIGHT -> "Always night" }, null))
        i.driverDisplay?.let { on -> add(QsTile(QsTileId.DRIVER_DISPLAY, "Driver display", if (on) "Directions on" else "Directions off", on)) }
        i.climateBar?.let { d -> add(QsTile(QsTileId.CLIMATE_BAR, "Climate bar", org.oceanlive.nova.icc.ClimateBar.tileState(d), null, more = true)) }
        i.carData?.let { add(QsTile(QsTileId.CAR_DATA, "Car data", it, null)) }
        if (i.sendToCar) add(QsTile(QsTileId.SEND_TO_CAR, "Send to car", "From your phone", null))
        add(QsTile(QsTileId.SETTINGS, "Settings", "All settings", null))
        add(QsTile(QsTileId.HOME, "Driftwood", "Home", null))
        // last, so no other tile moves under a finger when the car goes into or out of Park
        i.restartScreen?.let { add(QsTile(QsTileId.RESTART_SCREEN, "Restart screen", if (armed == QsTileId.RESTART_SCREEN) QsConfirm.AGAIN_RESTART else it, null)) }
        i.powerOffScreen?.let { add(QsTile(QsTileId.POWER_OFF_SCREEN, "Power off screen", if (armed == QsTileId.POWER_OFF_SCREEN) QsConfirm.AGAIN_POWER_OFF else it, null)) }
    }

    /**
     * Pure: the tile columns for [widthDp] of room for tiles (the sheet's width less its side padding): 2 to 4, each
     * tile at least ~230 dp wide so "Do not disturb" and "Auto (by the sun)" fit next to the icon at 18 sp (a tile
     * spends 94 dp on its padding, icon and gap).
     */
    fun columns(widthDp: Float): Int = when {
        widthDp >= 960f -> 4
        widthDp >= 720f -> 3
        else -> 2
    }

    /** A slider card less its track: padding 36, icon 26, label ~120, percent 56 and three 12 dp gaps. */
    const val SLIDER_PARTS_DP = 274f
    /** A slider track narrower than this is hard to set while driving. */
    const val MIN_TRACK_DP = 240f

    /** Pure: brightness and volume side by side in [widthDp] of room (16 dp apart) only when each track stays usable. */
    fun slidersSideBySide(widthDp: Float): Boolean = (widthDp - 16f) / 2f - SLIDER_PARTS_DP >= MIN_TRACK_DP

    /** Pure: a slider's 0..1 from an Android level [v] out of [max] (volume steps, brightness 0..255). */
    fun level(v: Int, max: Int): Float = if (max <= 0) 0f else (v.toFloat() / max).coerceIn(0f, 1f)

    /** Pure: back from a slider's 0..1 to a level out of [max], rounded. */
    fun toLevel(f: Float, max: Int): Int = Math.round(f.coerceIn(0f, 1f) * max)

    /** Pure: the step of 0 to [max] a slider at [f] stands for: as much room for the first and the last as for any other. */
    fun toStep(f: Float, max: Int): Int = (f.coerceIn(0f, 1f) * (max + 1)).toInt().coerceAtMost(max)

    /** Pure: "45 %" for a slider. */
    fun percent(f: Float): String = "${Math.round(f.coerceIn(0f, 1f) * 100)} %"
}

/**
 * Turning Wi-Fi or Bluetooth off from the sheet takes a second tap: on the ICC Bluetooth carries calls, phone audio and
 * the phone's internet, and Wi-Fi the phone hotspot that maps, CoastPlay and wireless CarPlay use, so one stray touch
 * from a moving car must not cut them. Turning on stays one tap, unless that ends the car's hotspot. Restarting the screen
 * or powering it off ([ALWAYS]) takes the second tap every time. Pure; times in ms.
 */
class QsConfirm(val windowMs: Long = WINDOW_MS) {
    enum class Do { SWITCH, ASK }

    /** The tile waiting for its second tap, or null. */
    var armed: QsTileId? = null
        private set
    private var armedAt = 0L

    /** A tap on [id], which is [on] now. [SWITCH]: switch it; [ASK]: say "tap again" and wait. [cuts]: turning it on ends something too. */
    fun tap(id: QsTileId, on: Boolean, atMs: Long, cuts: Boolean = false): Do {
        if (!(on || cuts || id in ALWAYS) || id !in GUARDED) { armed = null; return Do.SWITCH }
        if (armed == id && atMs - armedAt in 0..windowMs) { armed = null; return Do.SWITCH }
        armed = id; armedAt = atMs
        return Do.ASK
    }

    /** The sheet closed: nothing waits. */
    fun reset() { armed = null }

    /** Time passed: the wait ends after [windowMs]. True when that changed anything. */
    fun expire(atMs: Long): Boolean {
        if (armed == null || atMs - armedAt <= windowMs) return false
        armed = null; return true
    }

    companion object {
        const val WINDOW_MS = 4_000L
        /** These have no "on": every first tap asks. */
        val ALWAYS = setOf(QsTileId.RESTART_SCREEN, QsTileId.POWER_OFF_SCREEN)
        val GUARDED = setOf(QsTileId.WIFI, QsTileId.BLUETOOTH) + ALWAYS
        /** What the armed tile says. */
        const val AGAIN = "Tap again to turn off"
        const val AGAIN_ON = "Tap again to turn on"
        const val AGAIN_RESTART = "Tap again to restart"
        const val AGAIN_POWER_OFF = "Tap again to power off"

        /** Pure: the line under the sheet while [id] waits for its second tap. */
        fun hint(id: QsTileId, on: Boolean = true): String = when (id) {
            QsTileId.RESTART_SCREEN -> "The screen goes dark for about a minute; music and calls stop."
            QsTileId.POWER_OFF_SCREEN -> "The screen stays dark until the car wakes again; music and calls stop."
            QsTileId.BLUETOOTH -> "Tap Bluetooth again to turn it off. Calls and phone audio in the car stop."
            QsTileId.WIFI -> if (!on) "Tap Wi-Fi again to turn it on. This stops the car's hotspot." else "Tap Wi-Fi again to turn it off. Internet over Wi-Fi or the phone hotspot stops."
            else -> ""
        }
    }
}

/** A notification as the sheet lists it. [key] is Android's own (for opening and dismissing it). */
data class QsNote(val key: String, val app: String, val title: String, val text: String, val postedAt: Long)

object QsNotes {
    const val MAX = 4
    /** About how tall one listed notification is (64-80 dp) with the gap under it. */
    const val ROW_DP = 88f

    /**
     * Pure: how many notifications to list when [leftDp] of the sheet's height is left after the clock, tiles and
     * sliders: fewer on short screens, never more than [MAX], and always the newest one (the middle of the sheet scrolls).
     */
    fun fit(leftDp: Float): Int = (leftDp / ROW_DP).toInt().coerceIn(1, MAX)

    /** Pure: the newest [max] first, the ones with nothing to show left out. */
    fun visible(all: Collection<QsNote>, max: Int = MAX): List<QsNote> =
        all.filter { it.title.isNotBlank() || it.text.isNotBlank() }.sortedByDescending { it.postedAt }.take(max)

    /** Pure: the line under the title: the text, or nothing while driving (the app and title only, at a glance). */
    fun line(n: QsNote, driving: Boolean): String? = if (driving) null else n.text.takeIf { it.isNotBlank() }

    /** Pure: "10:42" style age: "now", "5 min", "2 h", or "1 d". */
    fun age(postedAt: Long, now: Long): String {
        val m = ((now - postedAt) / 60_000L).coerceAtLeast(0)
        return when { m < 1 -> "now"; m < 60 -> "$m min"; m < 24 * 60 -> "${m / 60} h"; else -> "${m / (24 * 60)} d" }
    }
}
