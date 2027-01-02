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

/** Runs independently of the two-second vehicle sampler. Never grants broad file access. */
internal object EnergyBackup {
    private const val PERIOD = 30 * 60_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = AtomicBoolean()
    private val changed = AtomicBoolean()
    private var next = 0L
    private var lastCapture = 0L
    val status = MutableStateFlow("")
    val busy = MutableStateFlow(false)
    val automatic = MutableStateFlow(false)
    private fun prefs(c: Context) = c.getSharedPreferences("energyBackup", Context.MODE_PRIVATE)
    private fun tree(c: Context) = prefs(c).getString("folder", null)?.let(Uri::parse)
    fun changed() { changed.set(true) }

    fun cleared(c: Context) {
        changed.set(false)
        disable(c)
        prefs(c).edit().clear().putLong("cleared",System.currentTimeMillis()).apply()
        automatic.value = false
        status.value = "History cleared. Automatic backup off. Delete any exported files separately."
    }

    fun tick(c: Context, now: Long) {
        if (active.get() || now < next && !changed.get()) return
        val save = changed.getAndSet(false)
        next = now + PERIOD
        if (!job("Could not update archive or backup. Check the folder and free space.") {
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

    private fun job(failed: String, block: () -> Unit): Boolean {
        if (!active.compareAndSet(false, true)) return false
        busy.value = true
        scope.launch {
            try { block() }
            catch (e: Exception) { status.value = failed }
            finally { active.set(false); busy.value = false }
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
        fun text(file: String, key: String) = c.getSharedPreferences(file,0).getString(key,null)
        val points = V12Store.decode(text("battery12v","points"))
        val aux = text("energyAux","history")?.split('|')?.getOrNull(2).orEmpty()
        val park = text("nova_trips","energyParking").orEmpty()
        val now = System.currentTimeMillis()
        val solar = JSONObject(SolarHistory.snapshotForBackup(c)).getJSONObject("hours")
        val zone = ZoneId.systemDefault()
        val since = if (lastCapture > now) 0L else lastCapture
        val cleared = prefs(c).getLong("cleared",0L)
        TripLog.archive.write {
            for (p in points) {
                val stamp = p.time / 1000 * 1000
                if (stamp >= since && stamp > cleared) point("wake", stamp, V12Store.encode(listOf(p)), false)
            }
            for (entry in aux.split(';')) {
                val at = entry.substringBefore(',').toLongOrNull() ?: continue
                if (at >= since) point("voltage", at / AuxHistory.BUCKET * AuxHistory.BUCKET, entry)
            }
            for (entry in park.split(';')) {
                val parts = entry.split(',')
                val end = parts[0].toLongOrNull() ?: continue
                if (end >= since) point("park", end - parts[1].toLong(), entry)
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
                if (file == "solar-history") put("v1",SolarHistory.snapshotForBackup(c))
            })
        }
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
        try {
            requireNotNull(resolver.openOutputStream(uri,"wt")).use { ArchiveFormat.save(it,settings(c),::rows) }
            requireNotNull(resolver.openInputStream(uri)).use { ArchiveFormat.read(it) {} }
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
        status.value = "Backup verified · " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date(now))
    }

    fun csv(c: Context, uri: Uri) = job("CSV export failed. Check free space.") {
        capture(c)
        requireNotNull(c.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use { out ->
            out.appendLine(ArchiveFormat.CSV)
            rows { out.appendLine(ArchiveFormat.csv(it)) }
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
            val settings = TripLog.archive.write {
                temp.inputStream().use { input -> ArchiveFormat.read(input) { row -> importRow(row) } }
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
                for (key in keys) if (!p.contains(key) && values.has(key)) {
                    when (key) {
                        "price" -> values.optDouble(key).takeIf { it.isFinite() && it >= 0 && it < 100000 }?.let { editor.putFloat(key,it.toFloat()) }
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
    when (row.kind) {
        "drive" -> {
            val t = ArchiveFormat.legacy(row.payload).trips.single()
            require(t.start == row.stamp && t.end >= t.start && t.distanceKm.isFinite() && t.distanceKm >= 0)
            putDrive(t,false)
        }
        "charge" -> {
            val c = ArchiveFormat.legacy(row.payload).charges.single()
            require(c.start == row.stamp && c.end >= c.start && c.curveKw.size <= TripDetector.CURVE_POINTS)
            putCharge(c,false)
        }
        else -> {
            ArchiveFormat.csv(row) // require the archived measurements to parse before committing
            point(row.kind,row.stamp,row.payload,false)
        }
    }
}
