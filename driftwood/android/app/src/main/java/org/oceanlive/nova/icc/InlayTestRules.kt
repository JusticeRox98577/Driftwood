package org.oceanlive.nova.icc

import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle
import kotlin.math.abs

/**
 * The rules of the driver display test (icc/InlayTest.kt), all pure: when its card may come up and when it goes, the fields
 * on it, the looks of the driver display they are tapped for, what Android says about the card, what is kept until the
 * driver starts over, and the report.
 */
object InlayTestRules {
    /**
     * The card goes by itself after this long. Short: Android's picture there is 40 lines higher than the driver display,
     * and nobody can say that this does it no harm.
     */
    const val LASTS_MS = 20_000L
    /** Android has this long to say which display is which before the card comes up. */
    const val WHICH_MS = 6_000L
    /** How old the head unit's own gear and speed may be (they are read twice a second). */
    const val FRESH_MS = 3_000L

    // ---- Park, and standing ----

    /** What the car says now. Null (and a gear that is UNKNOWN): not known. [bridge]: whether there is anything to go by at all. */
    data class Car(val gear: Gear?, val speedKmh: Double?, val bridge: Boolean = true)

    /**
     * The car, for whoever shows something on the driver display. Park and the standstill come only from the car's own signals
     * through the vehicle-data [bridge], two seconds old at most (BridgeGear.fresh): the head unit's own [vehicle] and the car
     * service's last [speed] (0.01 km/h; both with when they were looked at) can be older than they look, so they only ever
     * add a reason to stop, a gear that isn't Park or a speed. [without]: this car has no bridge, and the head unit's own
     * word has to do (icc/ScreenTest.kt, which other cars have too).
     */
    fun car(bridge: BridgeGear.Reading?, vehicle: Vehicle?, vehicleAt: Long?, speed: Pair<Int, Long>?, now: Long, without: Boolean = false): Car {
        fun fresh(at: Long?) = at != null && now - at in 0..FRESH_MS
        val gear = vehicle?.gear?.takeIf { fresh(vehicleAt) }
        val service = speed?.takeIf { fresh(it.second) }?.let { it.first / 100.0 }
        if (bridge == null) return if (without) Car(gear, service) else Car(null, null, bridge = false)
        val own = HeadUnit.bridgeGear(bridge)
        // standing still this one may read a little over 0, as for everything else that waits for a car that stands
        val rolls = bridge.takeIf { it.speedValid == GatedWrites.VALID }?.speedKmh?.takeIf { !it.isNaN() }?.let { v -> abs(v).takeIf { it >= GatedWrites.STATIONARY_KMH } ?: 0.0 }
        return Car(if (own == Gear.P && gear != null) gear else own, listOfNotNull(rolls, service?.takeIf { it > 0.0 }).maxOrNull())
    }

    /** Why the card goes. */
    enum class End(val words: String) {
        STOP("The card is gone"),
        GEAR("Stopped: the car left Park"),
        NO_GEAR("Stopped: Driftwood can't read the gear"),
        MOVES("Stopped: the car moved"),
        NO_SPEED("Stopped: Driftwood can't read the speed"),
        NO_BRIDGE("Stopped: the vehicle-data bridge doesn't answer"),
        TIME("The ${LASTS_MS / 1000} seconds are over"),
        PAGE("Stopped: the page was left"),
        GONE("Stopped: the card or its display went away"),
        DISPLAY("Stopped: the card came up on the wrong display"),
    }

    /** What a driver can try when a car that is plugged in, or has stood for long, says nothing. */
    private const val TRY = "Press the brake once and wait ten seconds"

    /** Why the card may not come up in this car now, and what the driver can do; null: it may. */
    fun whyNot(c: Car): String? = when (endOf(c)) {
        null -> null
        End.GEAR -> "Put the car in Park first"
        End.NO_GEAR -> "Driftwood can't read the gear now. $TRY"
        End.MOVES -> "The car has to stand still"
        End.NO_BRIDGE -> "The vehicle-data bridge doesn't answer. Wait a minute"
        else -> "Driftwood can't read the speed now. $TRY"
    }

    /** Why a card that is up for [upMs] has to go; null: it stays. */
    fun end(c: Car, upMs: Long): End? = endOf(c) ?: End.TIME.takeIf { upMs !in 0 until LASTS_MS }

    private fun endOf(c: Car): End? = when {
        !c.bridge -> End.NO_BRIDGE
        c.gear == null || c.gear == Gear.UNKNOWN -> End.NO_GEAR
        c.gear != Gear.P -> End.GEAR
        c.speedKmh == null || c.speedKmh.isNaN() -> End.NO_SPEED
        c.speedKmh > 0.0 -> End.MOVES
        else -> null
    }

    /** The seconds left, as a countdown shows them: 20 at first, 1 in the last second. */
    fun secondsLeft(upMs: Long): Int = ((LASTS_MS - upMs + 999) / 1000).toInt().coerceIn(0, (LASTS_MS / 1000).toInt())

    // ---- the looks ----

    /** What the driver display shows. It changes its look by itself; Driftwood can't ask it for another one. */
    enum class Look(val label: String) { NORMAL("Normal"), TRIP("Trip running"), CHARGING("Charging") }

    /** The look as far as Driftwood knows: whether the car charges ([charging], CarKeys.CHARGING), and whether a [trip] of Driftwood's runs. */
    fun lookOf(charging: Double?, trip: Boolean): Look = if (charging == 1.0) Look.CHARGING else if (trip) Look.TRIP else Look.NORMAL

    // ---- the fields ----

    const val COLUMNS = 8
    const val ROWS = 3
    /** A field's name: A1 is at the top left, H3 at the bottom right. */
    fun field(column: Int, row: Int): String = "${'A' + column}${row + 1}"
    val FIELDS: List<String> = (0 until ROWS).flatMap { r -> (0 until COLUMNS).map { c -> field(c, r) } }

    /**
     * What the driver saw in one look: these [fields], or [none]; neither: not said yet. [clear]: whether speed, gear, lights
     * and turn signals were as clear as before.
     */
    data class Seen(val fields: Set<String> = emptySet(), val none: Boolean = false, val clear: Boolean? = null) {
        fun tapped(field: String): Seen = copy(fields = if (field in fields) fields - field else fields + field, none = false)
        fun nothing(): Seen = copy(fields = emptySet(), none = !none)
        val said: Boolean get() = none || fields.isNotEmpty()
        val words: String get() = if (none) "none of it" else if (fields.isEmpty()) "not said" else FIELDS.filter { it in fields }.joinToString(" ")
        /** For the page: how many. */
        val short: String get() = if (none) "none of it" else if (fields.isEmpty()) "not yet" else if (fields.size == 1) "1 field" else "${fields.size} fields"
    }

    // ---- what Android says ----

    /** The card's window has this name in Android's lists. */
    const val TITLE = "DriftwoodDisplayTest"
    /** Asked before the card comes up: which number the driver display has today. */
    const val WHICH = """dumpsys SurfaceFlinger | grep "hwcId=2""""
    /** The three that only read: the displays, what the driver display asked the car for, and what lies on display 2. */
    const val DISPLAYS = """dumpsys display | grep -E "mDisplayId=|DisplayDeviceInfo" | cut -c1-220"""
    const val ASKED = """logcat -d -v time -s ethernetapp:V | grep -iE "map|view|SOME/IP|source|media info" | tail -n 40"""
    const val LAYERS = """dumpsys SurfaceFlinger | grep -A 12 "Display 2 HWC layers""""
    /** Where the card is, if it isn't among [LAYERS]: under any number. */
    const val CARD_LAYER = """dumpsys SurfaceFlinger | grep -E -A 1 "HWC layers|$TITLE""""
    /** A moment after the card: whether display 2 is empty again (its numLayers). */
    const val AFTER = """dumpsys SurfaceFlinger | grep -A 3 "DisplayDevice: HDMI Screen 2""""

    private val STACK = Regex("""hwcId=2,\s*layerStack=(\d+)""")
    /** The number Android gives the driver display, in what [WHICH] printed; null: it doesn't say. */
    fun stack(text: String): Int? = STACK.find(text)?.groupValues?.get(1)?.toIntOrNull()

    /**
     * The card as Android puts it out. [byAndroid]: painted into a picture as large as the whole display, not a layer of its
     * own. [display]: the number it is listed under; null: the list doesn't say.
     */
    data class Layer(val type: String, val left: Int, val top: Int, val right: Int, val bottom: Int, val display: Int? = null) {
        val byAndroid: Boolean get() = type == "Client"
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        val words: String get() = "$width x $height at $left, $top, $type"
        /** The size of the picture that really goes to the driver display, which Android takes to be [on]. */
        fun picture(on: InlayDisplay.Info): String = if (byAndroid) "${on.width} x ${on.height}" else "$width x $height"
    }

    private val LIST_LINE = Regex("""Display (\d+) HWC layers""")
    private val LAYER_LINE = Regex("""\|\s*(\w+)\s*\|\s*(-?\d+)\s+(-?\d+)\s+(-?\d+)\s+(-?\d+)\s*\|""")

    /** The card in what [LAYERS] or [CARD_LAYER] printed: the line under its name, and the display's number from the heading above; null: not in there. */
    fun layer(text: String): Layer? {
        var under: Int? = null
        val lines = text.lines()
        for ((i, name) in lines.withIndex()) {
            LIST_LINE.find(name)?.let { under = it.groupValues[1].toIntOrNull() }
            if (TITLE !in name) continue
            val (t, l, u, r, b) = LAYER_LINE.find(lines.getOrNull(i + 1).orEmpty())?.destructured ?: continue
            Layer(t, l.toInt(), u.toInt(), r.toInt(), b.toInt(), under).takeIf { it.width > 0 && it.height > 0 }?.let { return it }
        }
        return null
    }

    // ---- what is kept ----

    /** One reading, for the [go]: the [command], [what] was up and when it was taken ([at]), and what came out. */
    data class Read(val go: Int, val what: String, val at: String, val command: String, val output: String)

    /**
     * Everything until "Start over", also over a car that slept: the look at each go ([goes]), what was seen in each, how the
     * card came out ([size]) on the [display], what happened ([events], one line each), and the readings. [sent]: just so.
     */
    data class Kept(
        val goes: List<Look> = emptyList(), val seen: Map<Look, Seen> = emptyMap(), val display: String = "", val size: String = NOT_READ,
        val events: List<String> = emptyList(), val reads: List<Read> = emptyList(), val sent: Boolean = false,
    )
    const val NOT_READ = "its size couldn't be read"

    fun save(k: Kept): String = JSONObject()
        .put("goes", JSONArray(k.goes.map { it.name })).put("display", k.display).put("size", k.size).put("events", JSONArray(k.events)).put("sent", k.sent)
        .put("seen", JSONObject().also { all -> for ((l, s) in k.seen) all.put(l.name, JSONObject().put("fields", JSONArray(s.fields.toList())).put("none", s.none).also { o -> s.clear?.let { o.put("clear", it) } }) })
        .put("reads", JSONArray().also { all -> for (r in k.reads) all.put(JSONObject().put("go", r.go).put("what", r.what).put("at", r.at).put("command", r.command).put("output", r.output)) })
        .toString()

    /** What [save] wrote; nothing where that can't be read (another version's). */
    fun load(text: String?): Kept = runCatching {
        val o = JSONObject(text ?: return Kept())
        fun look(name: String) = Look.entries.first { it.name == name }
        fun strings(a: JSONArray) = (0 until a.length()).map { a.getString(it) }
        val seen = o.getJSONObject("seen"); val reads = o.getJSONArray("reads")
        Kept(strings(o.getJSONArray("goes")).map(::look),
            seen.keys().asSequence().associate { n -> seen.getJSONObject(n).let { look(n) to Seen(strings(it.getJSONArray("fields")).filter { f -> f in FIELDS }.toSet(), it.getBoolean("none"), if (it.has("clear")) it.getBoolean("clear") else null) } },
            o.getString("display"), o.getString("size"), strings(o.getJSONArray("events")),
            (0 until reads.length()).map { i -> reads.getJSONObject(i).let { Read(it.getInt("go"), it.getString("what"), it.getString("at"), it.getString("command"), it.getString("output")) } },
            o.getBoolean("sent"))
    }.getOrDefault(Kept())

    // ---- the report ----

    /** Everything so far, by [version]. */
    fun report(k: Kept, version: String): String = buildString {
        append("Nova Car Probe report (driver display test)\n")
        append(version).append('\n')
        append("Display 2: ${k.display.ifEmpty { "no card was up" }}\n")
        append("The card: ${k.size}\n")
        append("Shown ${k.goes.size} times${k.goes.withIndex().joinToString("") { (i, l) -> (if (i == 0) ": " else ", ") + "${i + 1} ${l.label}" }}\n")
        for (l in Look.entries) {
            val seen = k.seen[l] ?: Seen()
            append("\n${l.label}\nSeen: ${seen.words}\n")
            if (seen.fields.isNotEmpty()) for (r in 0 until ROWS) append((0 until COLUMNS).joinToString(" ", postfix = "\n") { c -> field(c, r).let { if (it in seen.fields) it else "--" } })
            append("Speed, gear, lights and turn signals as clear as before: ${when (seen.clear) { true -> "yes"; false -> "NO"; null -> "not answered" }}\n")
        }
        append("\nWhat happened\n")
        k.events.forEach { append(it).append('\n') }
        for (r in k.reads) append("\n$ ${r.command}   (go ${r.go}, ${r.what}, ${r.at})\n").append(r.output.trimEnd().ifEmpty { "(nothing)" }).append('\n')
    }

    /** What the page says about how the upload went ([result]: icc/CarProbe.kt's own words), at this time of day ([clock]). */
    fun sent(result: String, clock: String): String {
        val id = result.substringAfter("Uploaded: ", "").trim()
        if (result.startsWith("Uploaded")) return "Sent at $clock" + if (id.isEmpty() || id == "ok") "" else ". Its number: $id"
        val why = when {
            listOf("UnknownHost", "ConnectException", "NoRouteToHost", "SocketException").any { it in result } -> "no internet"
            "Timeout" in result -> "the internet is too slow"
            "HTTP " in result -> "the server said no (${Regex("HTTP (\\d+)").find(result)?.groupValues?.get(1) ?: "?"})"
            else -> result.substringAfter("failed: ").take(80)
        }
        return "Not sent: $why. What you tapped is kept. Try again"
    }
}
