package org.oceanlive.iccsim.core

import org.json.JSONArray
import org.json.JSONObject

/** The value type of a property, as the vehicle HAL encodes it in bits 16..23 of the id. */
enum class PType(val letter: String) {
    INT32("I"), FLOAT("F"), BYTES("B"), INT32_VEC("V");

    companion object {
        fun parse(s: String): PType = when (s.trim().uppercase()) {
            "INT32", "INT", "I" -> INT32
            "FLOAT", "F" -> FLOAT
            "BYTES", "BY", "B" -> BYTES
            "INT32_VEC", "IA", "V" -> INT32_VEC
            else -> throw IllegalArgumentException("unknown property type: $s")
        }

        /** From the id bits (0x00400000 int32, 0x00410000 int32 vec, 0x00600000 float, 0x00700000 bytes). */
        fun ofId(id: Int): PType? = when (id and 0x00ff0000) {
            0x00400000 -> INT32
            0x00410000 -> INT32_VEC
            0x00600000 -> FLOAT
            0x00700000 -> BYTES
            else -> null
        }
    }
}

enum class Access {
    READ, WRITE, READ_WRITE;

    val readable: Boolean get() = this != WRITE
    val writable: Boolean get() = this != READ

    companion object {
        fun parse(s: String?): Access = when (s?.trim()?.lowercase()) {
            "write" -> WRITE
            "read_write", "readwrite", "rw" -> READ_WRITE
            else -> READ
        }
    }
}

/** One property of the catalog. [feedback]: names of the status properties a write to this one updates. */
data class PropDef(
    val id: Int,
    val name: String,
    val type: PType,
    val global: Boolean,
    val category: String,
    val direction: String,
    val access: Access,
    val feedback: List<String> = emptyList(),
    val default: Value? = null,
    val unit: String? = null,
    val label: String? = null,
) {
    val hex: String get() = "0x%08x".format(id)
}

/** The simulator's model parameters (the "sim" object of catalog.json). Codes marked guess there are not known. */
data class SimParams(
    val markerWindowMs: Long = 1000,
    val bodyRequestsAct: Boolean = false,
    val seatHeatStatusCodes: List<Int> = listOf(4, 3, 2, 1),
    val gearCodes: Map<String, Int> = mapOf("P" to 1, "N" to 2, "R" to 3, "D" to 4),
    val windowRequestCodes: Map<String, Int> = mapOf("stop" to 0, "down" to 1, "up" to 2),
    val lockRequestCodes: Map<String, Int> = mapOf("lock" to 1, "unlock" to 2),
    val lockStatusCodes: Map<String, Int> = mapOf("locked" to 1, "unlocked" to 0),
    val windowStatusCodes: Map<String, Int> = mapOf("closed" to 0, "open" to 1),
    /** "door", "quarter", "tailgate" -> raw value when closed and when fully open. */
    val windowScales: Map<String, Pair<Double, Double>> = mapOf(
        "door" to (0.0 to 96.5), "quarter" to (127.5 to 0.0), "tailgate" to (0.0 to 96.5)),
    val windowTravelSeconds: Double = 4.0,
    val batteryCapacityKwh: Double = 106.0,
    val kmPerKwh: Double = 4.5,
    val chargePowerKw: Double = 11.0,
    val drivingKwhPer100Km: Double = 20.0,
    val outsideDriftCPerMinute: Double = 0.5,
)

class Catalog(val props: List<PropDef>, val roles: Map<String, String>, val sim: SimParams) {
    val byId: Map<Int, PropDef> = props.associateBy { it.id }
    val byName: Map<String, PropDef> = props.associateBy { it.name }

    /** The property playing [role], or null when the catalog has none for it. */
    fun role(role: String): PropDef? = roles[role]?.let { byName[it] }

    companion object {
        /** Parses catalog.json. Throws [IllegalArgumentException] with the reason when it isn't one. */
        fun parse(json: String): Catalog {
            val root = try { JSONObject(json) } catch (e: Exception) {
                throw IllegalArgumentException("catalog is not JSON: ${e.message}")
            }
            val arr = root.optJSONArray("properties") ?: throw IllegalArgumentException("catalog has no \"properties\"")
            val props = ArrayList<PropDef>(arr.length())
            val seen = HashSet<Int>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val p = parseProp(o, i)
                require(seen.add(p.id)) { "property ${p.name}: id ${p.id} appears twice" }
                props += p
            }
            val roles = HashMap<String, String>()
            root.optJSONObject("roles")?.let { r -> r.keys().forEach { k -> roles[k] = r.getString(k) } }
            return Catalog(props, roles, parseSim(root.optJSONObject("sim")))
        }

        private fun parseProp(o: JSONObject, index: Int): PropDef {
            val name = o.optString("name").ifEmpty { throw IllegalArgumentException("property #$index has no name") }
            val id = when {
                o.has("id") -> o.getLong("id").toInt()
                o.has("hex") -> java.lang.Long.decode(o.getString("hex")).toInt()
                else -> throw IllegalArgumentException("property $name has no id")
            }
            val type = if (o.has("type")) PType.parse(o.getString("type"))
                else PType.ofId(id) ?: throw IllegalArgumentException("property $name: no type")
            val global = o.optString("area", "GLOBAL").uppercase() == "GLOBAL"
            val fb = o.optJSONArray("feedback")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            val default = if (o.has("default") && !o.isNull("default")) Value.fromJson(type, o.get("default")) else null
            return PropDef(
                id = id, name = name, type = type, global = global,
                category = o.optString("category", ""), direction = o.optString("direction", ""),
                access = Access.parse(o.optString("access", "read")), feedback = fb, default = default,
                unit = o.optString("unit", "").ifEmpty { null }, label = o.optString("label", "").ifEmpty { null },
            )
        }

        private fun intMap(o: JSONObject?, fallback: Map<String, Int>): Map<String, Int> {
            o ?: return fallback
            val m = LinkedHashMap<String, Int>()
            o.keys().forEach { k -> m[k] = o.getInt(k) }
            return m
        }

        private fun parseSim(o: JSONObject?): SimParams {
            val d = SimParams()
            o ?: return d
            val scales = o.optJSONObject("windowScales")?.let { s ->
                val m = LinkedHashMap(d.windowScales)
                s.keys().forEach { k -> val w = s.getJSONObject(k); m[k] = w.getDouble("closed") to w.getDouble("open") }
                m
            } ?: d.windowScales
            val seat = o.optJSONArray("seatHeatStatusCodes")?.let { a: JSONArray -> (0 until a.length()).map { a.getInt(it) } }
            return SimParams(
                markerWindowMs = o.optLong("markerWindowMs", d.markerWindowMs),
                bodyRequestsAct = o.optBoolean("bodyRequestsAct", d.bodyRequestsAct),
                seatHeatStatusCodes = seat?.takeIf { it.size == 4 } ?: d.seatHeatStatusCodes,
                gearCodes = intMap(o.optJSONObject("gearCodes"), d.gearCodes),
                windowRequestCodes = intMap(o.optJSONObject("windowRequestCodes"), d.windowRequestCodes),
                lockRequestCodes = intMap(o.optJSONObject("lockRequestCodes"), d.lockRequestCodes),
                lockStatusCodes = intMap(o.optJSONObject("lockStatusCodes"), d.lockStatusCodes),
                windowStatusCodes = intMap(o.optJSONObject("windowStatusCodes"), d.windowStatusCodes),
                windowScales = scales,
                windowTravelSeconds = o.optDouble("windowTravelSeconds", d.windowTravelSeconds),
                batteryCapacityKwh = o.optDouble("batteryCapacityKwh", d.batteryCapacityKwh),
                kmPerKwh = o.optDouble("kmPerKwh", d.kmPerKwh),
                chargePowerKw = o.optDouble("chargePowerKw", d.chargePowerKw),
                drivingKwhPer100Km = o.optDouble("drivingKwhPer100Km", d.drivingKwhPer100Km),
                outsideDriftCPerMinute = o.optDouble("outsideDriftCPerMinute", d.outsideDriftCPerMinute),
            )
        }
    }
}
