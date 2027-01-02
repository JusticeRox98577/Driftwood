package org.oceanlive.nova.car

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Runs independently of the two-second vehicle sampler. Never grants broad file access. */
internal object EnergyBackup {
    private const val PERIOD = 30 * 60_000L
    private const val CURRENCY = "energyCurrency"
    private val PRICES = setOf("price", "rates", "gal")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** One at a time; what the driver asked for waits for the one before it, and isn't dropped. */
    private val turn = Mutex()
    private val jobs = AtomicInteger()
    private val changed = AtomicBoolean()
    private var next = 0L
    private var lastCapture = 0L
    val status = MutableStateFlow("")
    val busy = MutableStateFlow(false)
    val automatic = MutableStateFlow(false)
    private fun prefs(c: Context) = c.getSharedPreferences("energyBackup", Context.MODE_PRIVATE)
    private fun tree(c: Context) = prefs(c).getString("folder", null)?.let(Uri::parse)
    fun changed() { changed.set(true) }

    /** Counts the clears: a capture that read the stores before one writes nothing after it. */
    private val clears = AtomicInteger()
    private fun wakes(c: Context) = V12Store.decode(c.getSharedPreferences("battery12v",0).getString("points",null))
    private fun wakeStamp(p: V12Point) = p.time / 1000 * 1000

    /** The rolling stores are empty now, and the archive is next. The 12 V guard keeps its own points: those it has by now stay out, told by which they are (the clock may be set back). */
    fun clearing(c: Context) {
        prefs(c).edit().putStringSet("clearedWakes", wakes(c).map { wakeStamp(it).toString() }.toSet()).apply()
        clears.incrementAndGet()
    }

    fun cleared(c: Context) {
        changed.set(false)
        disable(c)
        val old = prefs(c).getStringSet("clearedWakes",null).orEmpty().toSet()
        prefs(c).edit().clear().putStringSet("clearedWakes",old).apply()
        automatic.value = false
        status.value = "History cleared. Automatic backup off. Delete any exported files separately."
    }

    fun tick(c: Context, now: Long) {
        if (jobs.get() > 0 || now < next && !changed.get()) return
        val save = changed.getAndSet(false)
        next = now + PERIOD
        if (!job("Could not update archive or backup. Check the folder and free space.", wait = false) {
            val folder = tree(c)
            automatic.value = folder != null
            capture(c)
            // Bound shared writes while idle. A completed record or edit gets its own backup.
            val elapsed = System.currentTimeMillis() - prefs(c).getLong("saved", 0)
            if (folder != null && (save || elapsed !in 0 until 6 * 3600_000L)) backup(c, folder)
        }) {
            if (save) changed.set(true)
            next = now
        }
    }

    private class Refused(message: String) : Exception(message)
    private fun job(failed: String, wait: Boolean = true, block: () -> Unit): Boolean {
        // the count and what the page goes by change together: else the end of one job could hide the next
        synchronized(jobs) {
            if (!wait && jobs.get() > 0) return false
            jobs.incrementAndGet()
            busy.value = true
        }
        scope.launch {
            try { turn.withLock { block() } }
            catch (e: Refused) { status.value = e.message!! }
            catch (e: Exception) { status.value = failed }
            finally { synchronized(jobs) { if (jobs.decrementAndGet() == 0) busy.value = false } }
        }
        return true
    }

    fun disable(c: Context) {
        val uri = tree(c)
        prefs(c).edit().remove("folder").apply()
        if (uri != null) release(c, uri)
        automatic.value = false
        status.value = "Automatic backup off. Existing files remain."
    }

    private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private fun release(c: Context, uri: Uri) {
        runCatching { c.contentResolver.releasePersistableUriPermission(uri, ACCESS) }
    }

    fun enable(c: Context, folder: Uri) = job("Could not save to this folder. Choose a writable folder.") {
        c.contentResolver.takePersistableUriPermission(folder, ACCESS)
        val old = tree(c)
        if (folder != old) {
            prefs(c).edit().remove("previous").remove("latest").remove("saved").putString("folder",folder.toString()).apply()
            if (old != null) release(c, old)
        }
        automatic.value = true
        capture(c)
        backup(c,folder)
    }

    fun saveNow(c: Context) = job("Backup failed. Check the folder and free space.") {
        capture(c)
        backup(c, requireNotNull(tree(c)))
    }

    /** Copy the rolling stores before their display/alert windows expire. Keep the original
     * windows small. The 12 V guard never grades a restored sample. */
    private fun capture(c: Context) {
        val round = clears.get()      // before the stores are read
        fun text(file: String, key: String) = c.getSharedPreferences(file,0).getString(key,null)
        val points = wakes(c)
        val aux = text("energyAux","history")?.split('|')?.getOrNull(2).orEmpty()
        val park = text("nova_trips","energyParking").orEmpty()
        val now = System.currentTimeMillis()
        val solar = JSONObject(SolarHistory.snapshotForBackup(c)).getJSONObject("hours")
        val zone = ZoneId.systemDefault()
        val since = if (lastCapture > now) 0L else lastCapture
        val old = prefs(c).getStringSet("clearedWakes",null).orEmpty()
        TripLog.archive.write {
            if (clears.get() != round) return@write
            for (p in points) {
                val stamp = wakeStamp(p)
                if (stamp >= since && stamp.toString() !in old) point("wake", stamp, V12Store.encode(listOf(p)), false)
            }
            for (entry in aux.split(';')) {
                val at = entry.substringBefore(',').toLongOrNull() ?: continue
                if (at >= since) point("voltage", at / AuxHistory.BUCKET * AuxHistory.BUCKET, entry)
            }
            for (entry in park.split(';')) {
                val parts = entry.split(',')
                val end = parts[0].toLongOrNull() ?: continue
                if (end >= since) point("park", parts.getOrNull(3)?.toLongOrNull() ?: (end - parts[1].toLong()), entry)
            }
            for (date in solar.keys()) {
                val day = LocalDate.parse(date)
                val hours = solar.getJSONObject(date)
                for (hour in hours.keys()) {
                    val at = day.atTime(hour.toInt(),0).atZone(zone).toInstant().toEpochMilli()
                    if (at >= since) point("solar", at, hours.getJSONArray(hour).toString())
                }
            }
            // Do not age out measurements on the strength of an unverified boot clock.
            val latest = aux.substringAfterLast(';').substringBefore(',').toLongOrNull()
            if (latest != null && latest >= HistoryClock.EARLIEST && now - latest in 0..PERIOD)
                execSQL("DELETE FROM records WHERE kind='voltage' AND stamp < ?",arrayOf(latest - 365L * 86400000))
        }
        lastCapture = if (now >= HistoryClock.EARLIEST && (since == 0L || now - since in 0..86400000L))
            now - 2 * 3600_000L else 0L
    }

    private fun settings(c: Context) = JSONObject().apply {
        for ((file,keys) in ArchiveFormat.settings) {
            val values = c.getSharedPreferences(file,0).all
            put(file, JSONObject().apply {
                for (key in keys) putOpt(key,values[key])
                // the one the costs are in, also where none was chosen
                if (file == "nova_trips") put(CURRENCY, org.oceanlive.nova.ui.EnergyMoney(values[CURRENCY] as? String).code)
                if (file == "solar-history") put("v1",SolarHistory.snapshotForBackup(c))
            })
        }
    }

    /** All a restore would take; returns how many it wouldn't. */
    private fun soundRows(visit: (ArchiveFormat.Row) -> Unit): Int {
        var left = 0
        rows { if (ArchiveFormat.sound(it)) visit(it) else left++ }
        return left
    }

    private fun rows(visit: (ArchiveFormat.Row) -> Unit) {
        TripLog.archive.readableDatabase.rawQuery("SELECT kind,stamp,payload FROM records ORDER BY kind,stamp", null).use {
            while (it.moveToNext()) visit(ArchiveFormat.Row(it.getString(0), it.getLong(1), it.getString(2)))
        }
    }

    /** Never rewrite the last known good document. Check the new stream before pruning
     * only the older document URI that this install itself created. */
    private fun backup(c: Context, folder: Uri) {
        val resolver = c.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(folder,DocumentsContract.getTreeDocumentId(folder))
        val now = System.currentTimeMillis()
        val uri = requireNotNull(DocumentsContract.createDocument(resolver,parent,"application/gzip","Driftwood-Energy-$now.gz"))
        var left = 0
        try {
            requireNotNull(resolver.openOutputStream(uri,"wt")).use { ArchiveFormat.save(it,settings(c)) { visit -> left = soundRows(visit) } }
            requireNotNull(resolver.openInputStream(uri)).use { ArchiveFormat.read(it) { row -> check(ArchiveFormat.sound(row)) } }
            check(tree(c) == folder)
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver,uri) }
            throw e
        }
        val p = prefs(c)
        val discard = p.getString("previous",null)
        val last = p.getString("latest",null)
        check(p.edit().putString("previous",last).putString("latest",uri.toString()).putLong("saved",now).commit())
        if (discard != null && discard != last && discard != uri.toString())
            runCatching { DocumentsContract.deleteDocument(resolver,Uri.parse(discard)) }
        status.value = verified(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(now)), left)
    }
    fun verified(time: String, left: Int) = "Backup verified · $time" + if (left > 0) " · $left damaged records left out" else ""

    fun csv(c: Context, uri: Uri) = job("CSV export failed. Check free space.") {
        capture(c)
        requireNotNull(c.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use { out ->
            out.appendLine(ArchiveFormat.CSV)
            soundRows { out.appendLine(ArchiveFormat.csv(it)) }
        }
        status.value = "CSV exported. Distances in km, energy in kWh, times in epoch ms."
    }

    fun restore(c: Context, uri: Uri) = job("Restore failed. Check the file or try the previous backup.") {
        // Never hold the recorder's database lock while waiting on a USB or remote document provider.
        val temp = File.createTempFile("restore", ".gz", c.cacheDir)
        try {
            requireNotNull(c.contentResolver.openInputStream(uri)).use { input ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(32768)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= 128L * 1024 * 1024)
                        out.write(buffer,0,n)
                    }
                }
            }
            var mine: String? = null
            val settings = TripLog.archive.write {
                // a cost is a bare number: never one history in two currencies
                val here = rawQuery("SELECT 1 FROM records WHERE kind='charge' AND cost IS NOT NULL LIMIT 1", null).use { it.moveToFirst() }
                val chosen = c.getSharedPreferences("nova_trips",0).getString(CURRENCY,null)
                mine = if (chosen != null || here || ArchiveFormat.amounts(ChargeRates.read(c), c.getSharedPreferences("energyTrips",0).getString("gal",null),
                        c.getSharedPreferences("nova_trips",0).getFloat("price",-1f))) org.oceanlive.nova.ui.EnergyMoney(chosen).code else null
                var priced = false
                temp.inputStream().use { input -> ArchiveFormat.read(input) { row ->
                    if (row.kind == "charge" && !priced) priced = ArchiveFormat.legacy(row.payload).charges.single().cost != null
                    importRow(row)
                } }.also { found ->
                    ArchiveFormat.otherCurrency(found.optJSONObject("nova_trips")?.optString(CURRENCY)?.ifEmpty { null }, mine, priced)?.let { throw Refused(it) }
                }
            }
            // Merge missing preferences only. Never import a permission or a sharing choice.
            for ((file,keys) in ArchiveFormat.settings) {
                val values = settings.optJSONObject(file) ?: continue
                if (file == "solar-history") {
                    SolarHistory.merge(c, values.optString("v1"))
                    continue
                }
                val p = c.getSharedPreferences(file,0)
                val editor = p.edit()
                // prices of another currency say nothing here, and what is here keeps its own
                val foreign = mine != null && settings.optJSONObject("nova_trips")?.optString(CURRENCY) != mine
                for (key in keys) if (!p.contains(key) && values.has(key) && !(key == CURRENCY && mine != null) && !(foreign && key in PRICES)) {
                    when (key) {
                        "price" -> values.optDouble(key).takeIf { it.isFinite() && it >= 0 && it < 100000 }?.let { editor.putFloat(key,it.toFloat()) }
                        "gal","mpg" -> values.optString(key).takeIf(ArchiveFormat::amount)?.let { editor.putString(key,it) }
                        "Trip A","Trip B" -> editor.putLong(key,values.optLong(key))
                        else -> (values.opt(key) as? String)?.let { editor.putString(key,it) }
                    }
                }
                editor.apply()
            }
            ChargeRates.reread()
            TripLog.restored.set(true)
            status.value = "History merged. Existing records and settings take priority."
        } finally { temp.delete() }
    }
}

internal fun SQLiteDatabase.importRow(row: ArchiveFormat.Row) {
    require(ArchiveFormat.sound(row))
    when (row.kind) {
        "drive" -> putDrive(ArchiveFormat.legacy(row.payload).trips.single(),false)
        "charge" -> putCharge(ArchiveFormat.legacy(row.payload).charges.single(),false)
        else -> point(row.kind,row.stamp,row.payload,false)
    }
}
