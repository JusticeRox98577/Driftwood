package org.oceanlive.iccsim.core

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The simulated car's behaviour, written for this simulator. Everything it drives is found through the catalog's
 * roles ("climate.ac" -> a property name), so a private catalog can point the roles at other properties.
 *
 * - Gear and speed: set from the control panel (or "SIM GEAR"/"SIM SPEED"); speed is 0 unless the gear is D or R.
 * - Battery: drains while driving, charges while plugged in and charging in P, up to the charge limit.
 * - Outside temperature: drifts toward the panel's target.
 * - Climate: a press counts only when the climate marker was written just before it (within markerWindowMs);
 *   toggles flip their status, the fan takes a level, seat heat a code (4 off .. 1 high). Temperatures apply directly. Mute needs no marker.
 * - Windows: move toward their target over windowTravelSeconds; positions use the catalog's raw scales.
 * - Locks: from the panel. Body requests (windows, locks, California mode) only act when bodyRequestsAct is on:
 *   on the real car they are accepted but nothing happens, which is the default here too.
 * - Settings without a role: the value written is kept, and copied to the setting's feedback properties.
 */
class CarSim(private val store: VehicleStore, private val clock: () -> Long) {
    private val cat = store.catalog
    private val sim = cat.sim
    private val lock = Any()

    enum class Gear { P, R, N, D }

    /** The windows the simulator moves: role prefix and which raw scale it uses. */
    enum class Window(val key: String, val scale: String) {
        FL("fl", "door"), FR("fr", "door"), RL("rl", "door"), RR("rr", "door"),
        QL("ql", "quarter"), QR("qr", "quarter"), TAILGATE("tailgate", "tailgate");

        companion object {
            fun of(s: String): Window? = entries.firstOrNull { it.key.equals(s, true) || it.name.equals(s, true) }
        }
    }

    // ---- state (fractions: 0 = closed, 1 = fully open) ----
    var gear = Gear.P; private set
    /** The speed asked for (km/h); the car only moves in D or R. */
    var targetSpeedKmh = 0.0; private set
    var speedKmh = 0.0; private set
    var soc = 60.0; private set
    var plugged = false; private set
    var charging = false; private set
    var outsideTargetC = 12.0; private set
    var outsideC = 12.0; private set
    var locked = true; private set
    /** Written from bridge threads and the UI thread, read under [lock] on others. */
    @Volatile var bodyRequestsAct = sim.bodyRequestsAct
    private val windowPos = HashMap<Window, Double>()
    private val windowTarget = HashMap<Window, Double>()
    private var markerAt: Long? = null
    private var odometerKm = 0.0
    /** The Road view demo ("SIM ROAD 1"): a few cars around ours while in D. Off by default. */
    var roadDemo = false; private set
    private var roadT = 0.0

    init { loadDefaults() }

    /**
     * Everything back to how it starts, the store's values too. All under [lock]: a tick in between would publish the
     * old state over the defaults, and the car would start from those.
     */
    fun reset() = synchronized(lock) {
        store.reset()
        gear = Gear.P; targetSpeedKmh = 0.0; speedKmh = 0.0
        roadDemo = false; roadT = 0.0
        soc = 60.0; plugged = false; charging = false
        outsideTargetC = 12.0; outsideC = 12.0; locked = true; odometerKm = 0.0
        bodyRequestsAct = sim.bodyRequestsAct
        markerAt = null
        windowPos.clear(); windowTarget.clear()
        loadDefaults()
    }

    private fun loadDefaults() {
        store.number(cat.roles["battery.socUsable"])?.let { soc = it }
        store.number(cat.roles["climate.outsideC"])?.let { outsideC = it; outsideTargetC = it }
        store.number(cat.roles["drive.odometerKm"])?.let { odometerKm = it }
        store.number(cat.roles["lock.central"])?.let { locked = it.toInt() == (sim.lockStatusCodes["locked"] ?: 1) }
        for (w in Window.entries) {
            val f = rawToFraction(w, store.number(cat.roles["window.${w.key}.pos"]))
            windowPos[w] = f; windowTarget[w] = f
        }
        publishAll()
    }

    // ---- control panel ----

    fun setGear(g: Gear) = synchronized(lock) { gear = g; if (g == Gear.P || g == Gear.N) speedKmh = 0.0; if (g != Gear.P) charging = false; publishDrive() }
    fun setSpeed(kmh: Double) = synchronized(lock) { targetSpeedKmh = kmh.coerceIn(0.0, 250.0); publishDrive() }
    fun setSoc(pct: Double) = synchronized(lock) { soc = pct.coerceIn(0.0, 100.0); publishBattery(0.0) }
    fun setPlugged(on: Boolean) = synchronized(lock) { plugged = on; if (!on) charging = false; publishBattery(0.0) }
    fun setCharging(on: Boolean) = synchronized(lock) { if (on) plugged = true; charging = on && gear == Gear.P; publishBattery(0.0) }
    fun setOutsideTarget(c: Double) = synchronized(lock) { outsideTargetC = c.coerceIn(-40.0, 60.0) }
    fun setOutsideNow(c: Double) = synchronized(lock) { outsideTargetC = c.coerceIn(-40.0, 60.0); outsideC = outsideTargetC; publishOutside() }
    fun setLocked(on: Boolean) = synchronized(lock) { locked = on; publishLock() }
    /** Driftwood's Road view demo: moving cars, lanes and the cruise gap while in D; off puts every value back to 0. */
    fun setRoadDemo(on: Boolean) = synchronized(lock) {
        roadDemo = on
        if (on) { roadT = 0.0; if (gear == Gear.D) publishRoad() } else clearRoad()
    }
    /** Moves [w] toward [openPct] % open (0 closed, 100 fully open). */
    fun setWindow(w: Window, openPct: Double) = synchronized(lock) { windowTarget[w] = (openPct / 100.0).coerceIn(0.0, 1.0) }
    fun windowOpenPct(w: Window): Double = synchronized(lock) { (windowPos[w] ?: 0.0) * 100.0 }
    /** Where [w] is moving to (its position when it isn't moving), % open. */
    fun windowTargetPct(w: Window): Double = synchronized(lock) { (windowTarget[w] ?: windowPos[w] ?: 0.0) * 100.0 }

    // ---- writes from the bridge ----

    /**
     * After the bridge stored a write of [v] to [p]: what the car does about it. The written value itself is always
     * kept (a setting reads back what was written).
     */
    fun onWrite(p: PropDef, v: Value) = synchronized(lock) {
        val now = clock()
        val n = v.number() ?: 0.0
        val role = roleOf(p.name)
        when {
            role == "climate.marker" -> { markerAt = now; setRole("climate.on", 1.0) }
            role != null && role.startsWith("climate.req.") -> climatePress(role.removePrefix("climate.req."), n, now)
            role == "audio.req.mute" -> setRole("audio.mute", if (n != 0.0) 1.0 else 0.0)
            role != null && role.startsWith("window.") && role.endsWith(".req") -> windowRequest(role, n.toInt())
            role == "lock.req" -> lockRequest(n.toInt())
            role == "california.req" -> if (bodyRequestsAct && n != 0.0) setRole("california.mode", if ((store.number(cat.roles["california.mode"]) ?: 0.0) == 0.0) 1.0 else 0.0)
            else -> copyToFeedback(p, v)
        }
    }

    private fun climatePress(control: String, n: Double, now: Long) {
        // temperatures apply without the marker
        when (control) {
            "driverTemp" -> { setRole("climate.driverTempC", n); return }
            "passengerTemp" -> { setRole("climate.passengerTempC", n); return }
        }
        val m = markerAt
        if (m == null || now - m > sim.markerWindowMs) return     // no marker just before: the car ignores the press
        markerAt = null
        fun toggle(status: String) { if (n.toInt() == 1) setRole(status, if ((roleNumber(status) ?: 0.0) != 0.0) 0.0 else 1.0) }
        when (control) {
            "ac" -> toggle("climate.ac")
            "auto" -> toggle("climate.auto")
            "recirc" -> toggle("climate.recirc")
            "frontDefrost" -> toggle("climate.frontDefrost")
            "rearDefrost" -> toggle("climate.rearDefrost")
            "wheelHeat" -> toggle("climate.wheelHeat")
            "driverSeatHeat" -> seatHeat("climate.driverSeatHeat", n.toInt())
            "passengerSeatHeat" -> seatHeat("climate.passengerSeatHeat", n.toInt())
            "fan" -> {
                val level = n.toInt().coerceIn(0, 7)
                setRole("climate.fan", level.toDouble())
                if (level > 0) setRole("climate.on", 1.0)
                setRole("climate.auto", 0.0)      // a manual fan level takes the climate out of AUTO
            }
        }
    }

    /** The request takes the status reading's own codes: 4 off, 3 low, 2 middle, 1 high; anything else does nothing. */
    private fun seatHeat(status: String, code: Int) {
        if (code !in 1..4) return
        setRole(status, code.toDouble())
    }

    private fun windowRequest(role: String, code: Int) {
        if (!bodyRequestsAct) return
        val w = Window.of(role.removePrefix("window.").removeSuffix(".req")) ?: return
        when (code) {
            sim.windowRequestCodes["down"] -> windowTarget[w] = 1.0
            sim.windowRequestCodes["up"] -> windowTarget[w] = 0.0
            sim.windowRequestCodes["stop"] -> windowTarget[w] = windowPos[w] ?: 0.0
        }
    }

    private fun lockRequest(code: Int) {
        if (!bodyRequestsAct) return
        when (code) {
            sim.lockRequestCodes["lock"] -> { locked = true; publishLock() }
            sim.lockRequestCodes["unlock"] -> { locked = false; publishLock() }
        }
    }

    /** A setting the simulator has no model for: its feedback properties show what was written. */
    private fun copyToFeedback(p: PropDef, v: Value) {
        for (name in p.feedback) {
            val f = cat.byName[name] ?: continue
            if (f.type == v.type) store.set(f, v) else v.number()?.let { store.set(f, Value.of(f.type, it)) }
        }
    }

    // Lab controls are confined to this simulated car. Positive power charges the pack.
    private var chargeRate = sim.chargePowerKw
    private var packOverride: Double? = null
    private var solarWh = 0.0
    private var chargerKwh = 0.0
    private val counters = DoubleArray(12)
    private var oceanWindows = false
    fun oceanWindows(enabled: Boolean) = synchronized(lock) { oceanWindows = enabled; publishWindows() }
    fun labReset() = synchronized(lock) {
        chargeRate = sim.chargePowerKw
        packOverride = null
        solarWh = 0.0
        chargerKwh = 0.0
        counters.fill(0.0)
        reset()
    }
    fun labSpeed(kmh: Double) = synchronized(lock) {
        setSpeed(kmh)
        speedKmh = if (gear == Gear.D || gear == Gear.R) targetSpeedKmh else 0.0
        publishDrive()
    }
    fun labOdo(km: Double) = synchronized(lock) { odometerKm = km; publishDrive() }
    fun labSolar(wh: Double) = synchronized(lock) { solarWh = wh }
    fun labRate(kw: Double) = synchronized(lock) { chargeRate = kw.coerceIn(0.0, 250.0) }
    fun labPack(kw: Double?) = synchronized(lock) { packOverride = kw?.coerceIn(-500.0, 300.0) }

    // ---- time ----

    /** Advances the simulation by [dtMs] (the app calls it every 200 ms). */
    fun tick(dtMs: Long) = synchronized(lock) {
        val dt = dtMs / 1000.0
        // speed eases toward the target (about 10 km/h per second) in D or R; 0 otherwise
        val want = if (gear == Gear.D || gear == Gear.R) targetSpeedKmh else 0.0
        val step = 10.0 * dt
        speedKmh = if (abs(want - speedKmh) <= step) want else speedKmh + step * Math.signum(want - speedKmh)
        odometerKm += speedKmh * dt / 3600.0

        // battery
        if (charging && soc >= chargeLimit()) charging = false
        val active = charging && plugged && gear == Gear.P
        val hours = dt / 3600.0
        val roof = store.number("FISKER_BUS1_BMS_PVIU_ACTPOWER") ?: 0.0
        solarWh += roof * hours
        store.setNumber("FISKER_BUS1_BMS_PVIU_ENERGYOVERALL", solarWh)
        val traction = sim.drivingKwhPer100Km * speedKmh / 100.0
        val climate = if (roleNumber("climate.on") == 1.0) (roleNumber("climate.fan") ?: 0.0) * 0.18 else 0.0
        val conditioning = if ((store.number("FISKER_BUS1_BMS_BATTAVRGT") ?: 22.0) !in 5.0..40.0 && (active || speedKmh > 0)) 1.2 else 0.0
        val aux = if (speedKmh > 0 || active) 0.3 else 0.0
        val powerKw = if (active) chargeRate else if (plugged && gear == Gear.P) 0.0 else packOverride ?: (roof / 1000 - traction - climate - conditioning - aux)
        soc = (soc + powerKw * hours / sim.batteryCapacityKwh * 100).coerceIn(0.0, if (active) chargeLimit() else 100.0)
        if (charging && soc >= chargeLimit()) charging = false
        fun count(i: Int, kw: Double) {
            counters[i] += kw * hours
            cat.byId[559940000+i]?.let { store.setNumber(it.name, counters[i]) }
        }
        if (active) {
            val loss = chargeRate * 0.08
            count(7,climate); count(8,chargeRate); count(9,conditioning); count(10,aux); count(11,loss)
            chargerKwh += (chargeRate + loss + climate + conditioning + aux) * hours
            store.setNumber("FISKER_BUS1_VCU_CHRGMODVEHTOTCHRGEGY", chargerKwh)
        } else if (speedKmh > 0) {
            count(1,climate); count(2,max(0.0,-powerKw-climate-conditioning-aux))
            count(3,conditioning); count(5,aux); count(6,max(0.0,-powerKw))
        }

        // outside temperature
        val drift = sim.outsideDriftCPerMinute * dt / 60.0
        outsideC = if (abs(outsideTargetC - outsideC) <= drift) outsideTargetC else outsideC + drift * Math.signum(outsideTargetC - outsideC)

        // windows
        val wstep = if (sim.windowTravelSeconds <= 0) 1.0 else dt / sim.windowTravelSeconds
        for (w in Window.entries) {
            val pos = windowPos[w] ?: 0.0
            val target = windowTarget[w] ?: pos
            windowPos[w] = if (abs(target - pos) <= wstep) target else pos + wstep * Math.signum(target - pos)
        }

        publishDrive(); publishBattery(powerKw); publishOutside(); publishWindows(); publishClock()

        // the Road view demo moves only while driving
        if (roadDemo && gear == Gear.D) { roadT += dt; publishRoad() }
    }

    fun chargeLimit(): Double = (store.number(cat.roles["charge.limitPct"]) ?: 100.0).coerceIn(1.0, 100.0)

    // ---- publishing state to properties ----

    private fun publishAll() { publishDrive(); publishBattery(0.0); publishOutside(); publishWindows(); publishLock(); publishClock() }

    private fun publishDrive() {
        sim.gearCodes[gear.name]?.let { setRole("drive.gear", it.toDouble()) }
        setRole("drive.gearValid", 1.0)
        setRole("drive.speedKmh", speedKmh)
        setRole("drive.speedValid", 1.0)
        setRole("drive.odometerKm", odometerKm)
    }

    private fun publishBattery(powerKw: Double) {
        setRole("battery.socUsable", soc)
        setRole("battery.socShown", soc)
        setRole("battery.capacityKwh", sim.batteryCapacityKwh)
        val kwh = soc / 100.0 * sim.batteryCapacityKwh
        setRole("battery.energyKwh", kwh)
        setRole("battery.rangeKm", kwh * sim.kmPerKwh)
        setRole("battery.rangeValid", 1.0)
        setRole("battery.packKw", powerKw)
        val volts = roleNumber("battery.packVolts")?.takeIf { it > 0 } ?: 380.0
        setRole("battery.packAmps", powerKw * 1000.0 / volts)
        setRole("charge.plugged", if (plugged) 2.0 else 1.0)     // the car's codes: 2 = cable in, 1 = not
        // Driftwood ChargeCodes. The lab uses power above 22 kW to model DC.
        setRole("charge.state", if (charging) (if (chargeRate > 22) 3.0 else 2.0) else if (plugged) 1.0 else 0.0)
        setRole("charge.powerKw", if (charging) powerKw else 0.0)
        store.setNumber("FISKER_BUS2_VCU_VEHCHRGDCHGMOD", if (!plugged) 0.0 else if (chargeRate > 22) 1.0 else 4.0)
    }

    private fun publishOutside() {
        setRole("climate.outsideC", Math.round(outsideC * 2) / 2.0)
        setRole("climate.outsideValid", 1.0)
    }

    private fun publishWindows() {
        for (w in Window.entries) {
            val f = windowPos[w] ?: 0.0
            setRole("window.${w.key}.pos", if (oceanWindows && w.scale == "quarter") 92.5 * f else fractionToRaw(w, f))
            val code = if (f <= 0.0001) sim.windowStatusCodes["closed"] else sim.windowStatusCodes["open"]
            code?.let { setRole("window.${w.key}.sts", it.toDouble()) }
        }
    }

    private fun publishLock() {
        val code = if (locked) sim.lockStatusCodes["locked"] else sim.lockStatusCodes["unlocked"]
        code?.let { setRole("lock.central", it.toDouble()); setRole("lock.driverDoor", it.toDouble()) }
    }

    private fun publishClock() {
        val c = Calendar.getInstance(TimeZone.getDefault()).apply { timeInMillis = System.currentTimeMillis() }
        setRole("clock.hour", c.get(Calendar.HOUR_OF_DAY).toDouble())
        setRole("clock.minute", c.get(Calendar.MINUTE).toDouble())
        setRole("clock.day", c.get(Calendar.DAY_OF_MONTH).toDouble())
        setRole("clock.month", (c.get(Calendar.MONTH) + 1).toDouble())
        setRole("clock.year", (c.get(Calendar.YEAR) % 100).toDouble())
    }

    // ---- the Road view demo ----
    //
    // The codes below mirror Driftwood's road/RoadDecode.kt, whose encodings are NOT yet confirmed on a car (each one
    // there is marked ASSUMPTION): distances in metres as magnitudes with a sign code (0 = +, 1 = -), lateral + = left,
    // CLASSIFICATION 1 car / 2 truck, CONF in %, brake light 1 = on, lane types 1 solid / 2 dashed, lane widths as
    // half-widths, LANECRVT signed 16-bit at 1e-5 1/m per step, TIGAPSET_ACC 2 = the second gap. Change both together.

    private class DemoCar(val slot: Int, val id: Int, val lane: Double, val base: Double, val amp: Double,
                          val periodS: Double, val phase: Double, val length: Double, val width: Double,
                          val height: Double, val cls: Int, val changesLane: Boolean = false)

    private val demoCars = listOf(
        DemoCar(1, 101, 0.0, 32.0, 14.0, 26.0, 0.0, 4.6, 1.85, 1.5, 1),                      // the car ahead, braking now and then
        DemoCar(2, 102, 3.6, 55.0, 30.0, 40.0, 1.3, 11.0, 2.5, 3.4, 2),                      // a truck in the left lane
        DemoCar(3, 103, -3.6, 18.0, 22.0, 34.0, 2.6, 4.7, 1.9, 1.6, 1, changesLane = true),  // the right lane, moves over now and then
        DemoCar(4, 104, -3.6, 80.0, 25.0, 50.0, 4.0, 4.4, 1.8, 1.5, 1),
    )

    private fun adas(name: String, n: Double) { store.setNumber("FISKER_BUS2_ADAS_$name", n) }

    private fun publishRoad() {
        val t = roadT
        adas("OBJNR", demoCars.size.toDouble())
        for (c in demoCars) {
            val w = 2 * Math.PI / c.periodS
            val long = (c.base + c.amp * Math.sin(w * t + c.phase)).coerceIn(5.0, 120.0)
            val relSpeed = c.amp * w * Math.cos(w * t + c.phase)          // m/s, + = pulling away
            // a lane change every 20 s, taking 4 s (smoothstep), to the ego lane and back
            var lat = c.lane
            if (c.changesLane) {
                val k = (t % 40.0)
                val f = when { k < 20 -> 0.0; k < 24 -> smooth((k - 20) / 4); k < 36 -> 1.0; else -> 1 - smooth((k - 36) / 4) }
                lat = c.lane * (1 - f)
            }
            val n = c.slot
            adas("OBJ${n}_LONGDIST", Math.abs(long)); adas("OBJ${n}_LONGDISTSIGN", if (long < 0) 1.0 else 0.0)
            adas("OBJ${n}_LATDIST", Math.abs(lat)); adas("OBJ${n}_LATDISTSIGN", if (lat < 0) 1.0 else 0.0)
            adas("OBJ${n}_WIDTH", c.width); adas("OBJ${n}_LENGTH", c.length); adas("OBJ${n}_HEIGHT", c.height)
            adas("OBJ${n}_CLASSIFICATION", c.cls.toDouble()); adas("OBJ${n}_CONF", 90.0); adas("OBJ${n}_CLASSCONF", 90.0)
            adas("OBJ${n}_ID", c.id.toDouble())
            adas("VVP_ICC_OBJ${n}BRKLGHT", if (relSpeed < -1.5) 1.0 else 0.0)
            adas("VVP_ICC_OBJ${n}HDNG", 0.0)
        }
        for (n in demoCars.size + 1..8) clearSlot(n)
        adas("LEFTLANETYPE", 2.0); adas("RIGHTLANETYPE", 1.0)
        adas("LEFTLANEWIDTH", 1.8); adas("RIGHTLANEWIDTH", 1.8); adas("REALLANEWIDTH", 3.6)
        val crvt = Math.round(0.0008 * Math.sin(t / 20.0) / 1e-5).toInt()
        adas("LANECRVT", (if (crvt < 0) crvt + 65536 else crvt).toDouble())
        adas("TIGAPSET_ACC", 2.0)
    }

    private fun smooth(x: Double) = x * x * (3 - 2 * x)

    private fun clearSlot(n: Int) {
        for (p in listOf("LONGDIST", "LATDIST", "LONGDISTSIGN", "LATDISTSIGN", "WIDTH", "LENGTH", "HEIGHT", "CLASSIFICATION",
                "CONF", "CLASSCONF", "ID")) adas("OBJ${n}_$p", 0.0)
        adas("VVP_ICC_OBJ${n}BRKLGHT", 0.0); adas("VVP_ICC_OBJ${n}HDNG", 0.0)
    }

    private fun clearRoad() {
        for (n in 1..8) clearSlot(n)
        for (p in listOf("OBJNR", "LEFTLANETYPE", "RIGHTLANETYPE", "LEFTLANEWIDTH", "RIGHTLANEWIDTH", "REALLANEWIDTH",
                "LANECRVT", "TIGAPSET_ACC")) adas(p, 0.0)
    }

    // ---- helpers ----

    private fun scale(w: Window): Pair<Double, Double> = sim.windowScales[w.scale] ?: (0.0 to 100.0)
    fun fractionToRaw(w: Window, f: Double): Double { val (c, o) = scale(w); return c + (o - c) * f }
    fun rawToFraction(w: Window, raw: Double?): Double {
        raw ?: return 0.0
        val (c, o) = scale(w)
        return if (o == c) 0.0 else ((raw - c) / (o - c)).coerceIn(0.0, 1.0) + 0.0   // + 0.0: no "-0" on reversed scales
    }

    private val roleByName: Map<String, String> = cat.roles.entries.associate { (k, v) -> v to k }
    private fun roleOf(name: String): String? = roleByName[name]
    private fun setRole(role: String, n: Double) { store.setNumber(cat.roles[role], n) }
    private fun roleNumber(role: String): Double? = store.number(cat.roles[role])

    /** One line for the panel and "SIM STATE". */
    fun summary(): String = synchronized(lock) {
        // Locale.ROOT: scripts read this line, so always "60.5", never "60,5"
        fun f(decimals: Int, n: Double) = String.format(Locale.ROOT, "%.${decimals}f", n)
        "gear=${gear.name} speed=${f(0, speedKmh)} soc=${f(1, soc)} plugged=${if (plugged) 1 else 0} " +
            "charging=${if (charging) 1 else 0} outside=${f(1, outsideC)} locked=${if (locked) 1 else 0} " +
            "body=${if (bodyRequestsAct) 1 else 0} road=${if (roadDemo) 1 else 0} windows=" +
            Window.entries.joinToString(",") { "${it.key}:${f(0, (windowPos[it] ?: 0.0) * 100)}" }
    }
}
