package org.oceanlive.nova.car

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import java.io.File
import java.time.ZoneId

/** One private database per install. Only completed records enter it. The detector's open
 * checkpoint stays separate. The start timestamp is the same identity used for charge edits. */
internal class EnergyArchive(context: Context) : SQLiteOpenHelper(context, "energy.db", null, 1) {
    init { setWriteAheadLoggingEnabled(true) }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE records(
            kind TEXT NOT NULL, stamp INTEGER NOT NULL, payload TEXT NOT NULL,
            identityKey TEXT NOT NULL DEFAULT '',
            day TEXT, km REAL, measured REAL, net REAL, added REAL, cost REAL, capacity REAL,
            PRIMARY KEY(kind,stamp,identityKey))""")
        db.execSQL("CREATE INDEX byDay ON records(day)")
        db.execSQL("CREATE TABLE state(name TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL("""CREATE VIEW daily AS SELECT day, sum(km) km, sum(measured) measured,
            sum(net) net, sum(added) added, sum(cost) cost, count(added) charges, count(cost) priced
            FROM records WHERE day IS NOT NULL GROUP BY day""")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = error("Unknown energy archive version")

    fun <T> write(block: SQLiteDatabase.() -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val answer = db.block()
            db.setTransactionSuccessful()
            return answer
        } finally { db.endTransaction() }
    }

    /** Returns true when some history could not be imported. Retire the source
     * only after the database commits. Never delete a partial import on a retry. */
    fun migrate(file: File, checkpoint: File): Boolean {
        val partial = write {
            if (rawQuery("SELECT 1 FROM state WHERE name='imported'", null).use { it.moveToFirst() }) return@write null
            var skipped = false
            if (file.exists()) {
                val legacy = ArchiveFormat.readLegacy(file)
                skipped = legacy.partial
                val data = legacy.data
                if (!checkpoint.exists() && data.open != null && !TripStore.saveOpen(checkpoint, data.open)) skipped = true
                // INSERT OR IGNORE preserves existing edits. If any row collided,
                // keep the original for recovery rather than losing a different value.
                fun count() = rawQuery("SELECT count(*) FROM records", null).use { it.moveToFirst(); it.getLong(0) }
                val before = count()
                data.trips.forEach { putDrive(it, false) }
                data.charges.forEach { putCharge(it, false) }
                if (count() - before != (data.trips.size + data.charges.size).toLong()) skipped = true
            }
            execSQL("INSERT INTO state VALUES ('imported','1')")
            skipped
        } ?: return false
        if (partial) {
            val original = recoveryFile(file)
            if (!original.exists()) file.renameTo(original) // on failure leave the source in place
        } else file.delete()
        return partial
    }

    companion object {
        fun recoveryFile(file: File) = File(file.parentFile, file.name + ".unimported")
    }

    /** The recorder, route fitter and CoastPlay provider keep their previous windows. Only
     * an open history page requests older rows. No large cursor is decoded on the UI thread. */
    fun history(recent: Boolean = true): TripStore.Data {
        fun <T> read(kind: String, max: Int, decode: (TripStore.Data) -> T): List<T> {
            val limit = if (recent) " LIMIT $max" else ""
            val rows = ArrayList<T>()
            readableDatabase.rawQuery("SELECT payload FROM records WHERE kind=? ORDER BY stamp DESC$limit",arrayOf(kind)).use {
                while (it.moveToNext()) rows.add(decode(TripStore.decode(it.getString(0))))
            }
            return rows
        }
        return TripStore.Data(read("drive",TripStore.MAX_TRIPS) { it.trips.single() },
            read("charge",TripStore.MAX_CHARGES) { it.charges.single() })
    }

    fun charge(start: Long): ChargeSession? =
        readableDatabase.rawQuery("SELECT payload FROM records WHERE kind='charge' AND stamp=?",arrayOf(start.toString())).use {
            if (it.moveToFirst()) TripStore.decode(it.getString(0)).charges.single() else null
        }

    fun save(drives: Collection<Trip>, charges: Collection<ChargeSession>, clear: Boolean) = write {
        if (clear) execSQL("DELETE FROM records")
        drives.forEach { putDrive(it, true) }
        charges.forEach { putCharge(it, true) }
    }

    fun periods(years: Boolean): List<EnergyPeriod> {
        val len = if (years) 4 else 7
        val rows = mutableListOf<EnergyPeriod>()
        val capacities = mutableMapOf<String,MutableList<Double>>()
        readableDatabase.rawQuery("SELECT substr(day,1,$len),capacity FROM records WHERE capacity IS NOT NULL",null).use {
            while (it.moveToNext()) capacities.getOrPut(it.getString(0)) { mutableListOf() }.add(it.getDouble(1))
        }
        readableDatabase.rawQuery("""SELECT substr(day,1,$len),sum(km),sum(measured),sum(net),
            sum(added),sum(cost),sum(charges),sum(priced) FROM daily GROUP BY 1 ORDER BY 1 DESC""",null).use {
            while (it.moveToNext()) {
                val key = it.getString(0)
                val samples = capacities[key]?.sorted().orEmpty()
                rows.add(EnergyPeriod(key,it.getDouble(1),it.getDouble(2),it.getDouble(3),it.getDouble(4),
                    if (it.isNull(5)) null else it.getDouble(5),it.getInt(6),it.getInt(7),
                    if (samples.size >= 2) samples[samples.size / 2] else null))
            }
        }
        return rows
    }
}

internal data class EnergyPeriod(val label: String, val km: Double, val measured: Double, val net: Double,
    val charged: Double, val cost: Double?, val charges: Int, val priced: Int, val capacity: Double?) {
    val efficiency get() = if (measured > 0) net / measured else null
}

private fun conflict(replace: Boolean) = if (replace) "REPLACE" else "IGNORE"

internal fun SQLiteDatabase.putDrive(t: Trip, replace: Boolean) {
    val data = TripStore.encode(TripStore.Data(trips = listOf(t)))
    execSQL("""INSERT OR ${conflict(replace)} INTO records(kind,stamp,payload,day,km,measured,net,identityKey)
        VALUES('drive',?,?,?,?,?,?,?)""", arrayOf(t.start,data,t.start.tripDay(ZoneId.systemDefault()).toString(),
        t.distanceKm,t.distanceKm.takeIf { t.hasPower },t.netKwh.takeIf { t.hasPower }, data))
}

internal fun SQLiteDatabase.putCharge(c: ChargeSession, replace: Boolean) {
    val data = TripStore.encode(TripStore.Data(charges = listOf(c)))
    execSQL("""INSERT OR ${conflict(replace)} INTO records(kind,stamp,payload,day,added,cost,capacity)
        VALUES('charge',?,?,?,?,?,?)""", arrayOf(c.start,data,c.start.tripDay(ZoneId.systemDefault()).toString(),
        c.addedKwh,c.cost,measuredCapacity(c)))
}

internal fun SQLiteDatabase.point(kind: String, stamp: Long, value: String, replace: Boolean = true) {
    execSQL("INSERT OR ${conflict(replace)} INTO records(kind,stamp,payload) VALUES(?,?,?)", arrayOf(kind,stamp,value))
}

// SQLiteOpenHelper did not implement AutoCloseable on the Android 8.1 ICC.
internal inline fun <T> EnergyArchive.closing(block: (EnergyArchive) -> T): T =
    try { block(this) } finally { close() }
