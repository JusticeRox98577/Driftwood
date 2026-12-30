package org.oceanlive.iccsim.core

/**
 * The bridge's text protocol: one command line in, one reply line out ("OK", "OK <value>" or "ERR <message>").
 * It behaves the way the bridge was observed to behave on a car:
 *
 *   GETI/GETF <id>            read a global property (an area word after a global property is an error)
 *   GETI/GETF <id> <area>     read a zoned property
 *   GETBY <id> (or GETB)      read a bytes property, printed as hex
 *   GETG <type> <id> [area]   typed read; the type letter (I, F, B, V) is required
 *   SETI/SETF <id> <value>    write; the third word is the value, so "SETI <id> 0 <v>" writes 0 (as on the car)
 *   SETB <id> <hex>           write a bytes property
 *   SETG <type> <id> <value>  typed write
 *   LIST                      every property to the log (tag VHALBRIDGE); "OK listed N to logcat"
 *   WATCH [<id>|ALL]          log each change of that property (or all) as "event <id> <hex> area=<a> = <v>"
 *   UNWATCH [<id>|ALL]
 *
 * Write-only (command) properties refuse reads with an error that names InvocationTargetException, as on the car.
 * The error texts are the simulator's own (only their "ERR" start and those class names matter to clients).
 *
 * Simulator-only commands (the real bridge has none of these), for scripts on a computer:
 *   SIM STATE | SIM GEAR P|R|N|D | SIM SPEED <km/h> | SIM SOC <pct> | SIM PLUG 0|1 | SIM CHARGE 0|1
 *   SIM OUTSIDE <C> | SIM WINDOW <fl|fr|rl|rr|ql|qr|tailgate> <pct open> | SIM LOCK 0|1 | SIM BODY 0|1 | SIM RESET
 *
 * The LIST line format and the WATCH event format are the simulator's own; neither has been compared with the car.
 */
class BridgeProtocol(
    private val store: VehicleStore,
    private val sim: CarSim,
    /** Writes one line to the system log under [tag] (Log.i on Android). */
    private val log: (tag: String, line: String) -> Unit,
) {
    @Volatile private var outageUntil = 0L
    @Volatile private var replay: Map<Int, String> = emptyMap()
    private val cat = store.catalog
    private val watched = HashSet<Int>()
    @Volatile private var watchAll = false
    private val lock = Any()

    init {
        store.onChange = { p, area, v -> if (watchAll || synchronized(lock) { p.id in watched }) log(TAG, event(p, area, v)) }
    }

    /** Handles one command line; returns the reply line (without the newline). */
    fun handle(line: String): String = try {
        handleOrThrow(line)
    } catch (e: BridgeError) {
        "ERR ${e.message}"
    } catch (e: Exception) {
        // anything unexpected still gets a reply line, so a client never waits for nothing
        "ERR ${e.javaClass.name}: ${e.message}"
    }

    private class BridgeError(message: String) : Exception(message)

    private fun err(msg: String): Nothing = throw BridgeError(msg)

    private fun handleOrThrow(line: String): String {
        val w = line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (w.isEmpty()) err("empty command")
        val cmd = w[0].uppercase()
        if (cmd != "SIM" && System.nanoTime() < outageUntil) return "ERR simulated bridge offline"
        return when (cmd) {
            "GETI" -> get(w, 1, PType.INT32)
            "GETF" -> get(w, 1, PType.FLOAT)
            "GETB", "GETBY" -> get(w, 1, PType.BYTES)
            "GETG" -> get(w, 2, typeLetter(w))
            "SETI" -> set(w, 1, PType.INT32)
            "SETF" -> set(w, 1, PType.FLOAT)
            "SETB", "SETBY" -> set(w, 1, PType.BYTES)
            "SETG" -> set(w, 2, typeLetter(w))
            "LIST" -> list()
            "WATCH" -> watch(w, true)
            "UNWATCH" -> watch(w, false)
            "SIM" -> simCommand(w)
            else -> err("unknown command $cmd")
        }
    }

    /** Word [i] of [w]; a missing word fails the way indexing past the end of a Java array does. */
    private fun word(w: List<String>, i: Int): String =
        w.getOrNull(i) ?: err("java.lang.ArrayIndexOutOfBoundsException: length=${w.size}; index=$i")

    /** The type letter of GETG/SETG (word 1). Without it ("GETG <id>") the id word is missing: an index error. */
    private fun typeLetter(w: List<String>): PType {
        val s = word(w, 1)
        if (s.toIntOrNull() != null && w.size <= 2) word(w, 2)
        return when (s.uppercase()) {
            "I" -> PType.INT32; "F" -> PType.FLOAT; "B", "BY" -> PType.BYTES; "V", "IA" -> PType.INT32_VEC
            else -> err("java.lang.IllegalArgumentException: type letter must be I, F, B or V, got \"$s\"")
        }
    }

    private fun parseInt(s: String): Int =
        s.toIntOrNull() ?: err("java.lang.NumberFormatException: For input string: \"$s\"")

    private fun prop(s: String): PropDef {
        val id = parseInt(s)
        return cat.byId[id] ?: err("java.lang.IllegalArgumentException: property 0x%08x not supported".format(id))
    }

    private fun checkType(p: PropDef, want: PType) {
        if (p.type != want) err("java.lang.IllegalArgumentException: ${p.name} is ${p.type}, not $want")
    }

    /** "GET? <id> [area]" with the id at word [at]. */
    private fun get(w: List<String>, at: Int, type: PType): String {
        val p = prop(word(w, at))
        val areaWord = w.getOrNull(at + 1)
        if (p.global && areaWord != null)
            err("java.lang.IllegalArgumentException: ${p.name} is a global property; send it without an area")
        val area = areaWord?.let { parseInt(it) } ?: 0
        checkType(p, type)
        if (!p.access.readable) err("java.lang.reflect.InvocationTargetException (${p.name} is write-only)")
        val text = replay[p.id] ?: store.get(p, area).text()
        return if (text.isEmpty()) "OK" else "OK $text"
    }

    /** "SET? <id> <value> [area]" with the id at word [at]; the value is always the word after the id. */
    private fun set(w: List<String>, at: Int, type: PType): String {
        val p = prop(word(w, at))
        val raw = word(w, at + 1)
        checkType(p, type)
        // a fourth word: the area of a zoned property; after a global one it is ignored (so "SETI <id> 0 5" writes 0)
        val area = if (!p.global) w.getOrNull(at + 2)?.let { parseInt(it) } ?: 0 else 0
        if (!p.access.writable) err("java.lang.reflect.InvocationTargetException (${p.name} is read-only)")
        val v: Value = when (type) {
            PType.INT32 -> Value.I(parseInt(raw))
            PType.FLOAT -> Value.F(raw.toFloatOrNull()?.takeIf { it.isFinite() }
                ?: err("java.lang.NumberFormatException: For input string: \"$raw\""))
            PType.BYTES -> Value.B(Value.parseHex(raw) ?: err("bad hex: $raw"))
            PType.INT32_VEC -> Value.V(raw.split(',').map { parseInt(it.trim()) }.toIntArray())
        }
        store.set(p, v, area)
        sim.onWrite(p, v)
        return "OK"
    }

    private fun list(): String {
        for (p in cat.props) {
            log(TAG, "${p.id} ${p.hex} ${p.name} type=${p.type} area=${if (p.global) "GLOBAL" else "ZONE"} access=${p.access.name.lowercase()}")
        }
        return "OK listed ${cat.props.size} to logcat"
    }

    private fun watch(w: List<String>, on: Boolean): String {
        val target = w.getOrNull(1)
        synchronized(lock) {
            if (target == null || target.equals("ALL", true)) {
                watchAll = on
                if (!on) watched.clear()
            } else {
                val p = prop(target)
                if (on) watched += p.id else watched -= p.id
            }
        }
        return "OK"
    }

    private fun simCommand(w: List<String>): String {
        val what = word(w, 1).uppercase()
        fun num(i: Int): Double = word(w, i).let { s -> s.toDoubleOrNull()?.takeIf { it.isFinite() } ?: err("not a number: $s") }
        fun flag(i: Int): Boolean = num(i) != 0.0
        when (what) {
            "STATE" -> return "OK " + sim.summary()
            "GEAR" -> sim.setGear(runCatching { CarSim.Gear.valueOf(word(w, 2).uppercase()) }.getOrNull() ?: err("gear is P, R, N or D"))
            "SPEED" -> sim.setSpeed(num(2))
            "SOC" -> sim.setSoc(num(2))
            "PLUG" -> sim.setPlugged(flag(2))
            "CHARGE" -> sim.setCharging(flag(2))
            "OUTSIDE" -> sim.setOutsideNow(num(2))
            "WINDOW" -> sim.setWindow(CarSim.Window.of(word(w, 2)) ?: err("window is fl, fr, rl, rr, ql, qr or tailgate"), num(3))
            "LOCK" -> sim.setLocked(flag(2))
            "BODY" -> sim.bodyRequestsAct = flag(2)
            "ROAD" -> sim.setRoadDemo(flag(2))
            "LAB" -> return "OK ocean-lab-1"
            "OUTAGE" -> outageUntil = System.nanoTime() + (num(2).coerceIn(0.0,120.0)*1e9).toLong()
            "QUARTER" -> sim.oceanWindows(flag(2))
            "RATE" -> sim.labRate(num(2))
            "PACK" -> sim.labPack(if (word(w,2) == "auto") null else num(2))
            "VELOCITY" -> sim.labSpeed(num(2))
            "ODO" -> sim.labOdo(num(2).coerceIn(0.0, 2e6))
            "SOLARWH" -> sim.labSolar(num(2).coerceIn(0.0, 1.6e7))
            "VALUE" -> {
                val p = prop(word(w,2))
                if (!p.access.readable || p.type !in listOf(PType.FLOAT,PType.INT32)) err("numeric sensors only")
                store.setNumber(p.name, num(3))
            }
            "FRAME" -> {
                replay = w.drop(2).associate { part ->
                    val p = prop(part.substringBefore(':'))
                    val n = part.substringAfter(':').toDoubleOrNull()?.takeIf { it.isFinite() } ?: err("bad sample")
                    if (!p.access.readable || p.type !in listOf(PType.FLOAT,PType.INT32)) err("numeric sensors only")
                    p.id to Value.of(p.type,n).text()
                }
            }
            "RESET" -> { replay = emptyMap(); outageUntil = 0L; sim.labReset() }
            else -> err("unknown SIM command $what")
        }
        return "OK"
    }

    companion object {
        const val TAG = "VHALBRIDGE"

        /** The line WATCH logs for a change (the simulator's own format; not yet compared with the car). */
        fun event(p: PropDef, area: Int, v: Value) = "event ${p.id} ${p.hex} area=$area = ${v.text()}"
    }
}
