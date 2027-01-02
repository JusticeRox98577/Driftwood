package org.oceanlive.nova.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File

/**
 * The themes made in this car (ui/MyLook.kt), in prefs "nova" beside the look's name. They are the car's: every driver finds
 * them in the picker, and which one is on is each driver's own (Themes.MINE_KEY, profile/Profiles.kt). They never leave the car.
 */
object MyLooks {
    const val KEY = "myLooks"
    const val MAX = 12

    /** All of them, in the order they were made (Compose state: the picker follows). */
    var all: List<MyLook> by mutableStateOf(emptyList())
        private set
    private var loaded = false

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    /** Pure: what was saved. One that can't be read is left out, the others stay. */
    fun read(json: String?): List<MyLook> {
        val a = runCatching { JSONArray(json ?: return emptyList()) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { o -> runCatching { MyLook.fromJson(o) }.getOrNull() } }.distinctBy { it.id }.take(MAX)
    }

    fun write(looks: List<MyLook>): String = JSONArray(looks.map { it.toJson() }).toString()

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        all = read(prefs(context).getString(KEY, null))
    }

    /** For tests and previews: nothing is saved. */
    internal fun setForPreview(looks: List<MyLook>) { loaded = true; all = looks }

    fun find(id: String?): MyLook? = id?.let { i -> all.firstOrNull { it.id == i } }

    private fun save(context: Context, looks: List<MyLook>) {
        all = looks
        prefs(context).edit().putString(KEY, write(looks)).apply()
    }

    /** Pure: a name that none of [looks] has: "My theme", "My theme 2" and on, or [of] with a number. */
    fun newTitle(looks: List<MyLook>, of: String = "My theme"): String {
        val taken = looks.map { it.title }.toSet()
        val stem = of.replace(Regex(" \\d+$"), "").ifBlank { "My theme" }
        return (listOf(stem) + (2..MAX + 1).map { "${stem.take(MyLook.MAX_TITLE - 3)} $it" }).first { it !in taken }
    }

    /** A new one from the ready-made look that is on, or that the one that is on started from; [copy]: the one that is on as it is. Put on at once. Null: there are [MAX] already. */
    fun make(context: Context, copy: Boolean = false): MyLook? {
        load(context)
        if (all.size >= MAX) return null
        val id = java.lang.Long.toString(System.currentTimeMillis(), 36)
        val from = find(Themes.chosenMine)
        // a copy shares no picture's file with the first one: either can be deleted by itself
        val new = from?.takeIf { copy }?.copy(id = id, title = newTitle(all, from.title), art = from.art.takeIf { it != MyArt.PICTURE }, picture = null)
            ?: MyLook(id, newTitle(all), (from?.start() ?: NovaLooks.byName(Themes.chosenName)).let { if (it.stock) NovaLooks.Driftwood else it }.name)
                .let { if (Stock.on) it.copy(accent = MyColors.accent, ground = MyColors.ground) else it }
        save(context, all + new)
        Themes.set(context, new.look())
        return new
    }

    /** [look] from the driver's account, new here or as it was changed in another car. False: there are [MAX] already. */
    fun bring(context: Context, look: MyLook): Boolean {
        load(context)
        if (find(look.id) != null) change(context, look)
        else if (all.size >= MAX) return false
        else save(context, all + look)
        return true
    }

    /** [look] as it is now, and on the screen when it is the one that is on. */
    fun change(context: Context, look: MyLook) {
        val old = find(look.id) ?: return
        if (old == look) return
        save(context, all.map { if (it.id == look.id) look else it })
        if (old.picture != look.picture) Wallpaper.delete(context, old.picture)
        if (Themes.chosenMine == look.id) Themes.changed(look.look())
    }

    /** Gone, its picture too; if it was on, the look it started from comes back. */
    fun delete(context: Context, id: String) {
        val old = find(id) ?: return
        if (Themes.chosenMine == id) Themes.set(context, old.start())
        save(context, all.filter { it.id != id })
        Wallpaper.delete(context, old.picture)
    }
}

/**
 * The picture behind a theme (BackgroundStyle.PICTURE): a copy the size of the screen in the app's own folder, so that it is
 * there without the USB stick or the card it came from. Only the one on the screen is in memory.
 */
object Wallpaper {
    /** The car's screen is 1080 x 1920 and turns: the longer side of the copy. */
    private const val LONGEST = 1920

    private var shown: Pair<String, ImageBitmap>? by mutableStateOf(null)

    /** The picture [name] when it is in memory (read while drawing: the background is drawn again when it comes). */
    fun of(name: String?): ImageBitmap? = shown?.takeIf { it.first == name }?.second

    private fun file(c: Context, name: String) = File(File(c.filesDir, "looks"), name)

    /** Reads [name] for the look that is on, or lets go of the one before. A picture that can't be read is the plain ground. */
    suspend fun follow(context: Context, name: String?) {
        if (shown?.first == name) return
        if (name == null || !MyLook.validPicture(name)) { shown = null; return }
        val b = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(file(context, name).path)?.asImageBitmap() }.getOrNull() }
        shown = b?.let { name to it }
    }

    fun delete(context: Context, name: String?) {
        if (name != null && MyLook.validPicture(name)) runCatching { file(context, name).delete() }
    }

    /** Copies the picked picture for the theme [id], no larger than the screen and the right way up. Its file's name, or null when it isn't a picture. Off the main thread. */
    fun copy(context: Context, uri: Uri, id: String): String? = runCatching {
        val r = context.contentResolver
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        r.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, size) }
        if (size.outWidth <= 0 || size.outHeight <= 0) return null
        // by halves while reading, so that a camera's picture never stands in memory whole
        val o = BitmapFactory.Options().apply { inSampleSize = 1 }
        while (maxOf(size.outWidth, size.outHeight) / (o.inSampleSize * 2) >= LONGEST) o.inSampleSize *= 2
        val read = r.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) } ?: return null
        val turn = runCatching { r.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } }.getOrNull()
        val k = (LONGEST / maxOf(read.width, read.height).toFloat()).coerceAtMost(1f)
        val m = Matrix().apply {
            postScale(k, k)
            when (turn) { ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f); ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f); ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f) }
        }
        val out = Bitmap.createBitmap(read, 0, 0, read.width, read.height, m, true)
        val name = "$id-${java.lang.Long.toString(System.currentTimeMillis(), 36)}.jpg"
        val f = file(context, name).also { it.parentFile?.mkdirs() }
        val done = f.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        if (done) name else { f.delete(); null }
    }.getOrNull()
}
