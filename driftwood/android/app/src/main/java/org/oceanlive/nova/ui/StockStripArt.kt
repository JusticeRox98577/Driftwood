package org.oceanlive.nova.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.oceanlive.nova.R
import kotlin.concurrent.thread

/**
 * The pictures of the Stock look's climate strip (icc/StockStripPages.kt), [w] x [h] pixels of the lower screen. [car]: the
 * car's own one, in its lit state or not ([on]); null: always our drawing. [own]: the page on the center screen has no place
 * for it, so a build's own backup drawings (ui/BackupDrawings.kt) are asked for it by this name, and before the car is.
 */
enum class StripPic(val w: Int, val h: Int, internal val car: StockPic?, internal val on: Boolean = false, internal val own: Boolean = false,
                    /** How far ours may reach over its place's upper edge. */ internal val above: Int = 2) {
    FAN(68, 68, StockPic.STRIP_FAN, on = true), FAN_OFF(68, 68, StockPic.STRIP_FAN),
    FRONT(68, 68, StockPic.STRIP_FRONT), REAR(68, 68, StockPic.STRIP_REAR),
    SPEAKER(68, 68, StockPic.STRIP_SOUND, on = true), MUTED(68, 68, StockPic.STRIP_SOUND),
    LINK(48, 68, StockPic.STRIP_LINK),
    WHEEL(40, 42, null, own = true), RECIRC(50, 34, StockPic.RECIRC),
    AIR_FACE(41, 34, StockPic.AIR_FACE), AIR_FACE_FLOOR(41, 34, StockPic.AIR_FACE_FLOOR), AIR_FLOOR(41, 34, StockPic.AIR_FLOOR),
    // the windshield stands over the head
    AIR_FLOOR_WINDOW(41, 34, StockPic.AIR_FLOOR_WINDOW, above = 10), AIR_WINDOW(41, 34, StockPic.AIR_WINDOW, own = true, above = 10),
    /** The car hasn't said where its air goes. */
    AIR_NONE(41, 34, null, own = true),
    SEAT_LEFT_0(56, 56, StockPic.SEAT_LEFT_0), SEAT_LEFT_1(56, 56, StockPic.SEAT_LEFT_1), SEAT_LEFT_2(56, 56, StockPic.SEAT_LEFT_2), SEAT_LEFT_3(56, 56, StockPic.SEAT_LEFT_3),
    SEAT_RIGHT_0(56, 56, StockPic.SEAT_RIGHT_0), SEAT_RIGHT_1(56, 56, StockPic.SEAT_RIGHT_1), SEAT_RIGHT_2(56, 56, StockPic.SEAT_RIGHT_2), SEAT_RIGHT_3(56, 56, StockPic.SEAT_RIGHT_3);

    companion object {
        /** So many, from the start, are the strip's first view. */
        internal const val FIRST = 7

        /** Pure: a seat's key with its [level] (0..3) in dots, for the seat on the [left] or the right of the car. */
        fun seat(left: Boolean, level: Int): StripPic = entries[(if (left) SEAT_LEFT_0 else SEAT_RIGHT_0).ordinal + level.coerceIn(0, 3)]

        /** Pure: the picture of an air direction as the car reads it (1..5). */
        fun air(mode: Int?): StripPic = when (mode) { 1 -> AIR_FACE; 2 -> AIR_FACE_FLOOR; 3 -> AIR_FLOOR; 4 -> AIR_FLOOR_WINDOW; 5 -> AIR_WINDOW; else -> AIR_NONE }
    }
}

/** Where the strip's pictures and its font come from (replaceable in tests). Whatever is handed over comes on the main thread. */
internal interface StripPictures {
    /** All of them at once, where nothing has to be read for them; else null: [load]. */
    fun now(context: Context): StripArt?
    /** Ours, for the time the car's take. Drawn off the main thread, which has enough to do as Driftwood starts; null: not even they can be drawn. */
    fun ours(context: Context, done: (StripArt?) -> Unit)
    /** Reads the car's off the main thread: [done] gets those of the first view as soon as they are there, then all; null: something went wrong that not even our own drawings survived. */
    fun load(context: Context, done: (StripArt?) -> Unit)
}

/**
 * [StripPic]s ready to draw on a plain canvas, and the font: the car's own where they can be read (ui/StockArt.kt),
 * each picture ours where it can't. Kept by the strip while it shows, so nothing is read or drawn anew while it slides.
 */
internal open class StripArt(private val pics: Map<StripPic, Ready>, open val face: Typeface) {
    /** A picture to draw at [dx], [dy] of its place. */
    class Ready(val image: Bitmap, val dx: Float, val dy: Float)

    operator fun get(p: StripPic): Ready? = pics[p]
    /** Nothing more comes. */
    val whole: Boolean get() = pics.size == StripPic.entries.size

    companion object : StripPictures {
        private fun key(p: StripPic, car: StockPic) = StockArt.Key(car, p.w, p.h, p.on, day = false)
        /** What the car is asked for; null: nothing, it is ours. */
        private fun asked(p: StripPic): StockPic? = p.car?.takeUnless { p.own && BackupDrawings.own != null }

        override fun now(context: Context): StripArt? =
            if (!StockArt.atOnce) null else with(StripPic.entries.associateWith { p -> made(p, asked(p)?.let { StockArt.ready(context, key(p, it)) }) }, context)

        override fun ours(context: Context, done: (StripArt?) -> Unit) {
            thread(name = "strip-art", isDaemon = true, priority = Thread.NORM_PRIORITY - 1) { hand(runCatching { with(StripPic.entries.associateWith { ours(it) }, context) }.getOrNull(), done) }
        }

        /** One picture at a time on the pictures' own thread, each at the end of its line: what the page on the main screen waits for gets its turn in between. */
        override fun load(context: Context, done: (StripArt?) -> Unit) {
            val got = HashMap<StripPic, Ready>()                              // that thread's alone
            val main = Handler(Looper.getMainLooper())                        // one for both, so the whole never comes before the first of it
            fun next(i: Int): Unit = StockArt.later {
                // another look by now: the car's launcher isn't opened again for a strip that has gone
                if (!Stock.on) return@later
                val last = i == StripPic.entries.lastIndex
                val r = runCatching {
                    val p = StripPic.entries[i]
                    got[p] = made(p, asked(p)?.let { StockArt.read(context, key(p, it)) })
                    if (last || i == StripPic.FIRST - 1) with(HashMap(got), context) else null
                }
                if (r.isFailure || r.getOrNull() != null) hand(r.getOrNull(), done, main)
                if (r.isSuccess && !last) next(i + 1)
            }
            next(0)
        }

        private fun hand(art: StripArt?, done: (StripArt?) -> Unit, main: Handler = Handler(Looper.getMainLooper())) { main.post { done(art) } }

        private fun made(p: StripPic, got: Any?): Ready = if (got is StockArt.Art) Ready(got.image.asAndroidBitmap(), got.dx, got.dy) else ours(p)

        private fun ours(p: StripPic): Ready {
            val b = Bitmap.createBitmap(p.w + 2 * ROOM, p.h + ROOM + p.above, Bitmap.Config.ARGB_8888)
            val c = Canvas(b.asImageBitmap()).apply { translate(ROOM.toFloat(), p.above.toFloat()) }
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, c, Size(p.w.toFloat(), p.h.toFloat())) {
                stripDrawing(p)
            }
            return Ready(b, -ROOM.toFloat(), -p.above.toFloat())
        }
        /** Round ends of a line may stand a little over the edge of their place. */
        private const val ROOM = 2

        /** Ours for running text on this look, in the weight of the car's; made once, on the thread that first needs it. */
        @Volatile private var inter: Typeface? = null
        private fun inter(context: Context): Typeface = inter ?: synchronized(this) {
            inter ?: (runCatching { context.resources.getFont(R.font.inter) }.getOrNull()
                // a paint makes the font in the weight that is asked of it
                ?.let { f -> Paint().apply { typeface = f; fontVariationSettings = "'wght' 500" }.typeface } ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)).also { inter = it }
        }

        private fun with(pics: Map<StripPic, Ready>, context: Context) = StripArt(pics, StockArt.medium ?: inter(context))
    }
}
