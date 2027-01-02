package org.oceanlive.nova.car

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.json.JSONArray
import org.json.JSONObject

/** No paths, database files, vehicle identifiers or route samples cross the backup boundary. */
internal object ArchiveFormat {
    val settings = mapOf(
        "nova_trips" to setOf("price","energyCurrency","cruise","recentEnergy","energyParking"),
        "energyTrips" to setOf("meters","Trip A","Trip B","mpg","gal"),
        "energyAux" to setOf("history"),
        "solar-history" to setOf("v1"),
        "chargePricing" to setOf("rates")
    )

    data class Legacy(val data: TripStore.Data, val partial: Boolean)

    // Upgrading in place must tolerate damaged history. Restoring a portable backup
    // still requires every record to be valid, or the whole restore rolls back.
    fun readLegacy(file: File): Legacy = try {
        decodeLegacy(file.readText())
    } catch (_: Exception) {
        Legacy(TripStore.Data(), partial = true)
    }

    fun legacy(text: String): TripStore.Data {
        val result = decodeLegacy(text)
        require(!result.partial)
        return result.data
    }

    private fun decodeLegacy(text: String): Legacy {
        val json = JSONObject(text)
        require(json.optInt("v", 1) == 1)
        val decoded = TripStore.decode(text)
        // Old files are newest first. Charge edits use the start as their key.
        // Numeric strings such as "NaN" can decode but fail when rounded for storage.
        val data = decoded.copy(
            open = decoded.open?.takeIf(TripStore::readableOpen),
            trips = decoded.trips.filter(::sound),
            charges = decoded.charges.filter(::sound).distinctBy { it.start }
        )
        val partial = data.trips.size != json.optJSONArray("trips")?.length() ||
            data.charges.size != json.optJSONArray("charges")?.length() ||
            (json.has("open") && data.open == null)
        return Legacy(data, partial)
    }

    /** The one rule for a record: what the archive takes from the old file, what a backup holds and what a restore accepts. */
    fun sound(t: Trip) = t.start > 0 && t.end >= t.start && t.distanceKm.isFinite() && t.distanceKm >= 0 && t.usedKwh.isFinite() && t.regenKwh.isFinite()
    fun sound(c: ChargeSession) = c.start > 0 && c.end >= c.start && c.addedKwh.isFinite() && c.peakKw.isFinite() &&
        c.curveKw.size <= TripDetector.CURVE_POINTS && c.curveKw.all { it.isFinite() }

    data class Row(val kind: String, val stamp: Long, val payload: String)
    private const val PAYLOAD_LIMIT = 65536

    /** Whether a restore would take [row]. One that it wouldn't stays out of a backup: it would undo the whole restore. */
    fun sound(row: Row): Boolean = runCatching {
        require(row.kind in kinds && row.stamp > 0 && row.payload.length <= PAYLOAD_LIMIT)
        when (row.kind) {
            "drive" -> legacy(row.payload).trips.single().start == row.stamp
            "charge" -> legacy(row.payload).charges.single().start == row.stamp
            else -> { csv(row); true }
        }
    }.getOrDefault(false)

    fun amount(text: String?): Boolean = text?.toDoubleOrNull()?.let { it.isFinite() && it > 0 } == true

    /** Pure: whether the driver has typed any price here, all of them in the currency here: the [rates], the gas price [gal], or the one rate [old] from before the home plan. */
    fun amounts(rates: ChargeRates, gal: String?, old: Float): Boolean = rates.anyPrice || amount(gal) || old.isFinite() && old >= 0f

    /** Pure: why a backup in [theirs] can't be merged into a history in [mine] (null: it has no prices yet, and takes theirs); null: it can. */
    fun otherCurrency(theirs: String?, mine: String?, priced: Boolean): String? =
        when {
            !priced || theirs != null && (mine == null || theirs == mine) -> null
            theirs == null -> "This backup doesn't say which currency its costs are in. Nothing was restored."
            else -> "This backup's costs are in $theirs, and this car's are in $mine. Nothing was restored, so that they don't mix."
        }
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
                require(row.stamp > 0 && row.payload.length <= PAYLOAD_LIMIT)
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
                // (the row goes by its first start; the clock may have been set since)
                fields[0] = p[0].toLong() - p[1].toLong()
                fields[1] = p[0].toLong()
                fields[13] = p[2].toDouble()
            }
        }
        return row.kind + "," + fields.joinToString(",") { it?.toString().orEmpty() }
    }
}
