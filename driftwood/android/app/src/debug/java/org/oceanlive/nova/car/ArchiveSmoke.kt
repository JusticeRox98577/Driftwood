package org.oceanlive.nova.car

import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import java.io.File
import org.json.JSONObject

// For app_process on an Android 8.1 emulator. No installed app or vehicle data.
object ArchiveSmoke {
    @JvmStatic fun main(args: Array<String>) { try { runTest(args) } catch (e: Throwable) { e.printStackTrace(System.out); kotlin.system.exitProcess(1) } }
    fun runTest(args: Array<String>) {
        val dir = File(args.single())
        check(dir.mkdir())
        val ctx = object : ContextWrapper(null) {
            override fun getDatabasePath(name: String) = File(dir,name)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?,
                handler: DatabaseErrorHandler?) = SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path,factory,handler)
        }
        val legacy = File(dir,"trips.json")
        val open = File(dir,"open.json")
        val start = 1789900000000L
        fun drive(i: Int) = Trip(start+i*21600000L,start+i*21600000L+600000,12.0,true,3.0,0.3)
        fun charge(i: Int) = ChargeSession(start+i*86400000L,start+i*86400000L+3600000,40.0,false,
            25.0,65.0,50.0,List(120){7.5f},cost=5.0)
        EnergyArchive(ctx).closing { db ->
            legacy.writeText("incomplete")
            check(runCatching { db.migrate(legacy, open) }.isFailure && legacy.exists())
            val old = TripStore.Data(List(500,::drive),List(200,::charge), JSONObject().put("rest",true))
            legacy.writeText(TripStore.encode(old))
            db.migrate(legacy,open)
            db.migrate(legacy,open)
            check(!legacy.exists() && open.exists())
            check(db.history().trips.size == 500)
            db.save((500 until 14600).map(::drive),(200 until 1560).map(::charge),false)
            db.save(emptyList(),listOf(charge(0).copy(cost=8.0)),false)
            val before = System.currentTimeMillis()
            check(db.history().trips.size == 500 && db.history().charges.size == 200)
            val all = db.history(false)
            val after = System.currentTimeMillis()
            check(all.trips.size == 14600 && all.charges.size == 1560 && all.charges.last().cost == 8.0)
            val years = db.periods(true)
            check(years.sumOf { it.km } == 14600*12.0 && years.sumOf { it.cost ?: 0.0 } == 7803.0)
            check(db.periods(false).sumOf { it.charges } == 1560)
            println("Full history read ${after-before} ms, summaries ${System.currentTimeMillis()-after} ms, ${ctx.getDatabasePath("energy.db").length()} bytes")
            val file = File(dir,"archive.gz")
            file.outputStream().use { out ->
                ArchiveFormat.save(out, JSONObject()) { emit ->
                    db.readableDatabase.rawQuery("SELECT kind,stamp,payload FROM records",null).use { cursor ->
                        while (cursor.moveToNext()) emit(ArchiveFormat.Row(cursor.getString(0),cursor.getLong(1),cursor.getString(2)))
                    }
                }
            }
            println("Compressed snapshot: ${file.length()} bytes")
            db.save(emptyList(),emptyList(),true)
            check(db.history().trips.isEmpty())
            db.save(emptyList(),listOf(charge(0).copy(cost=9.0)),false)
            fun restore() = db.write { file.inputStream().use { input -> ArchiveFormat.read(input) { importRow(it) } } }
            restore()
            check(db.history(false).trips.size == 14600 && db.charge(start)?.cost == 9.0)
            db.save(emptyList(),emptyList(),true)
            java.io.RandomAccessFile(file,"rw").use { it.setLength(it.length()-10) }
            check(runCatching { restore() }.isFailure)
            check(db.history().trips.isEmpty() && db.periods(true).isEmpty())
            db.save(listOf(drive(0),drive(0),drive(0).copy(distanceKm=14.0)),emptyList(),false)
            check(db.history().trips.size == 2)
        }
        dir.deleteRecursively()
        println("PASS")
    }
}
