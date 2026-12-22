package org.oceanlive.nova.send

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.webkit.MimeTypeMap
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.ui.OpenApp

/** One received file as the Send to car screen lists it. */
data class ReceivedFile(val path: String, val name: String, val size: Long, val at: Long) {
    val apk: Boolean get() = SendNames.isApk(name)
    val parkOnly: Boolean get() = SendNames.isParkOnly(name)
}

/** Pure: the list of received files kept in Driftwood's preferences (path and time), newest first, at most [MAX]. */
object ReceivedList {
    const val MAX = 50

    fun decode(json: String?): List<Pair<String, Long>> = runCatching {
        val a = JSONArray(json ?: "[]")
        (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { o -> o.optString("p").takeIf { it.isNotEmpty() }?.let { it to o.optLong("t") } } }
    }.getOrDefault(emptyList())

    fun encode(items: List<Pair<String, Long>>): String =
        JSONArray().apply { items.forEach { (p, t) -> put(JSONObject().put("p", p).put("t", t)) } }.toString()

    /** Pure: [items] with [path] added at the front (once), trimmed to [MAX]. */
    fun add(items: List<Pair<String, Long>>, path: String, at: Long): List<Pair<String, Long>> =
        (listOf(path to at) + items.filter { it.first != path }).take(MAX)

    fun remove(items: List<Pair<String, Long>>, path: String): List<Pair<String, Long>> = items.filter { it.first != path }
}

/**
 * Where Send to car puts files, and what it has received. Files go to the car's public Downloads (/sdcard/Download)
 * when Driftwood may write there (Android 8.1 asks for the storage permission once), otherwise to Driftwood's own
 * Downloads folder (Android/data/org.oceanlive.nova/files/Download). Only files Send to car itself received are listed,
 * opened or deleted: never anything else in Downloads. Nothing is opened or run by itself.
 */
object ReceivedFiles {
    private const val PREFS = "nova"
    private const val KEY = "sendToCarFiles"
    private val _files = MutableStateFlow<List<ReceivedFile>>(emptyList())
    val files: StateFlow<List<ReceivedFile>> = _files.asStateFlow()

    /** Whether the public Downloads folder can be written (Android 8.1/9 with the storage permission). */
    fun publicWritable(context: Context): Boolean = Build.VERSION.SDK_INT <= 28 &&
        context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun dir(context: Context): File {
        if (publicWritable(context)) runCatching {
            val d = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if ((d.isDirectory || d.mkdirs()) && d.canWrite()) return d
        }
        return context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(context.filesDir, "Download")
    }

    private fun items(context: Context) = ReceivedList.decode(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))
    private fun save(context: Context, items: List<Pair<String, Long>>) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, ReceivedList.encode(items)).apply()

    /** Whether a file that isn't there is really gone (not just out of sight: no storage permission, or not mounted). */
    private fun storageVisible(context: Context): Boolean =
        Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED && (Build.VERSION.SDK_INT > 28 || publicWritable(context))

    /** Reads the list again (files deleted elsewhere drop out). One at a time with [received] and [delete].
     *  Looks at each file: off the main thread. */
    @Synchronized fun refresh(context: Context) {
        val all = items(context)
        val live = all.filter { File(it.first).isFile }
        if (live.size != all.size && storageVisible(context)) save(context, live)
        _files.value = live.map { (p, t) -> File(p).let { ReceivedFile(p, it.name, it.length(), t) } }
    }

    /** Deletes what interrupted transfers left behind, in every folder files may have gone to. Blocking. */
    fun cleanParts(context: Context) {
        for (d in setOfNotNull(dir(context), context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS))) runCatching { SendParts.clean(d) }
    }

    /** A file arrived (local or via the server): listed, and a short "Received <name>" shown. Never opened. */
    @Synchronized fun received(context: Context, f: File) {
        val app = context.applicationContext
        save(app, ReceivedList.add(items(app), f.path, System.currentTimeMillis()))
        refresh(app)
        scan(app, f)
        Handler(Looper.getMainLooper()).post { runCatching { Toast.makeText(app, "Received ${f.name}", Toast.LENGTH_SHORT).show() } }
    }

    private fun known(context: Context, f: ReceivedFile) = items(context).any { it.first == f.path }

    /** Deletes a file Send to car received (only those). */
    @Synchronized fun delete(context: Context, f: ReceivedFile): Boolean {
        if (!known(context, f)) return false
        val ok = File(f.path).let { !it.exists() || it.delete() }
        save(context, ReceivedList.remove(items(context), f.path))
        refresh(context)
        scan(context.applicationContext, File(f.path))   // a gone file drops out of the media index
        return ok
    }

    /**
     * Tells Android's media index about [f] (added or deleted), so a received photo, video, song or PDF shows in the
     * gallery, the music player and the Files app's recent/media views, not only under Internal storage > Download.
     */
    private fun scan(app: Context, f: File) {
        runCatching { android.media.MediaScannerConnection.scanFile(app, arrayOf(f.path), null, null) }
    }

    /** A content:// link to a received file (Send to car's own FileProvider, read-only, for one app at a time). */
    fun uri(context: Context, f: ReceivedFile): android.net.Uri =
        androidx.core.content.FileProvider.getUriForFile(context, SendFileProvider.AUTHORITY, File(f.path))

    /**
     * Opens a received file with the app Android picks, when the owner taps Open. Null when it opened, else the words to
     * show: photos, films and web pages wait for Park, and so does an app that isn't for driving (OpenApp, car/Driving.kt).
     */
    fun open(context: Context, f: ReceivedFile): String? {
        val failed = "No app on the car opens ${f.name}."
        if (!known(context, f) || f.apk) return failed
        if (f.parkOnly && !Driving.parked(Hub.state.value.vehicle)) return "${f.name} opens in Park." +
            if (Driving.gearRead(Hub.state.value.vehicle)) "" else " ${Driving.NO_GEAR}"
        val ext = f.name.substringAfterLast('.', "").lowercase()
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        val uri = runCatching { uri(context, f) }.getOrNull() ?: return "Can't read ${f.name}."
        return OpenApp.view(context, Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), failed)
    }
}

/** Send to car's own FileProvider: only the Downloads folders it writes to (res/xml/send_paths.xml). */
class SendFileProvider : androidx.core.content.FileProvider() {
    companion object { const val AUTHORITY = "org.oceanlive.nova.sendfiles" }
}
