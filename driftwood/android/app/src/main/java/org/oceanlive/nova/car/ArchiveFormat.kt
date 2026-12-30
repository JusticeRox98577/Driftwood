package org.oceanlive.nova.car

import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.json.JSONArray
import org.json.JSONObject

/** No paths, database files, vehicle identifiers or route samples cross the backup boundary. */
internal object ArchiveFormat {
    val settings = mapOf(
        "nova_trips" to setOf("price","cruise","recentEnergy","energyParking"),
        "energyTrips" to setOf("meters","Trip A","Trip B","mpg","gal"),
        "energyAux" to setOf("history"),
        "solar-history" to setOf("v1"),
        "chargePricing" to setOf("rates")
    )

    fun legacy(text: String): TripStore.Data {
        val json = JSONObject(text)
        require(json.optInt("v", 1) == 1)
        val data = TripStore.decode(text)
        // The legacy reader skips damaged rows. Never retire a file after a partial import.
        require(data.trips.size == json.getJSONArray("trips").length())
        require(data.charges.size == json.getJSONArray("charges").length())
        return data
    }

    data class Row(val kind: String, val stamp: Long, val payload: String)
    private const val HEADER = "Driftwood Energy 1"
    private const val LINE_LIMIT = 2 * 1024 * 1024
    private const val LIMIT = 128L * 1024 * 1024

    private val kinds = setOf("drive","charge","solar","wake","voltage","park")

    fun save(output: OutputStream, prefs: JSONObject, rows: ((Row) -> Unit) -> Unit) {
        GZIPOutputStream(output.buffered()).bufferedWriter().use { writer ->
            var size = 0L
            fun line(text: String) {
                size += text.length + 1
                require(text.length <= LINE_LIMIT && size <= LIMIT)
                writer.write(text)
                writer.newLine()
            }
            line(HEADER)
            line(prefs.toString())
            var count = 0
            rows {
                line(JSONArray().put(it.kind).put(it.stamp).put(it.payload).toString())
                count++
            }
            line("end $count")
        }
    }

    /** Consume through EOF (including gzip CRC) inside the caller's transaction. */
    fun read(input: InputStream, visit: (Row) -> Unit): JSONObject {
        GZIPInputStream(input.buffered()).bufferedReader().use { reader ->
            var remaining = LIMIT
            fun line(): String {
                val text = StringBuilder()
                while (true) {
                    val c = reader.read()
                    require(c >= 0 && --remaining >= 0)
                    if (c == 10) return text.toString()
                    require(text.length < LINE_LIMIT)
                    text.append(c.toChar())
                }
            }
            require(line() == HEADER)
            val prefs = JSONObject(line())
            var count = 0
            while (true) {
                val text = line()
                if (text == "end $count") break
                val a = JSONArray(text)
                val row = Row(a.getString(0),a.getLong(1),a.getString(2))
                require(row.kind in kinds)
                require(row.stamp > 0 && row.payload.length <= 65536)
                visit(row)
                count++
            }
            require(reader.read() == -1)
            return prefs
        }
    }

    const val CSV = "type,start_epoch_ms,end_epoch_ms,distance_km,draw_kWh,regen_kWh,added_kWh,charger_kWh,cost,estimated,volts,rest_V,dip_V,solar_average_W,parked_kWh"
    fun csv(row: Row): String {
        require(row.kind in kinds)
        val fields = arrayOfNulls<Number>(14)
        fields[0] = row.stamp
        when (row.kind) {
            "drive" -> TripStore.decode(row.payload).trips.single().let {
                fields[1] = it.end
                fields[2] = it.distanceKm
                if (it.hasPower) { fields[3] = it.usedKwh; fields[4] = it.regenKwh }
            }
            "charge" -> TripStore.decode(row.payload).charges.single().let {
                fields[1] = it.end
                fields[5] = it.addedKwh
                fields[6] = it.takenKwh
                fields[7] = it.cost
                fields[8] = if (it.estimated || it.unseen) 1 else 0
            }
            "voltage" -> fields[9] = row.payload.split(',')[1].toDouble() / 100
            "wake" -> V12Store.decode(row.payload).single().let { fields[10] = it.rest; fields[11] = it.dip }
            "solar" -> {
                val hour = JSONArray(row.payload)
                fields[12] = hour.getDouble(0) / hour.getInt(1)
            }
            "park" -> {
                val p = row.payload.split(',')
                fields[1] = p[0].toLong()
                fields[13] = p[2].toDouble()
            }
        }
        return row.kind + "," + fields.joinToString(",") { it?.toString().orEmpty() }
    }
}
