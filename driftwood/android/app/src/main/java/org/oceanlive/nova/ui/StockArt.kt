package org.oceanlive.nova.ui

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableContainer
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.LayerDrawable
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.oceanlive.nova.R

private fun l(vararg names: String): List<String> = names.asList()

/**
 * Every picture of the Stock look, with the names the car's own launcher has it under: at night, by day (none: the one
 * for both), and when it is on (none: the same one, asked for its "selected" state). Of several names the first one that
 * works counts. Whatever can't be had is drawn by us instead, that one picture alone (ui/StockDrawings.kt,
 * stockFallback). Some are always ours and have no name here: [HOME], the menu's Home key, is Driftwood's own mark, [PHONE] a
 * handset, [CAR_TOP] a picture of our own (res/drawable-nodpi/car_top.webp) in the car's paint ([CarPaint]), [WHEEL_HEAT] the Ocean's own wheel, and the four keys of a song: the ones the
 * launcher has by such names have sharp corners, those on its media bar round ones.
 *
 * Only names are here. The files stay on the car: nothing of the launcher's is in Driftwood, its tests or its logs.
 */
enum class StockPic(
    val night: List<String>, val day: List<String> = emptyList(), val nightOn: List<String> = emptyList(), val dayOn: List<String> = emptyList(),
) {
    /** Only drawn for the open page's key. */
    MENU_KEY(l("menu_item_background"), l("menu_item_background_light")),
    HOME(emptyList()), NAV("menu_item_nav"), MUSIC("menu_item_music"), PHONE(emptyList()), CAR_FRONT(emptyList()), CAR("menu_item_car"), APPS("menu_item_apps"),
    COASTPLAY(l("frs_car_play_dark"), l("frs_car_play_light"), dayOn = l("frs_car_play_dark")),
    CLIMATE("menu_item_climate"), SETTINGS("menu_item_settings"),

    PROFILE(l("fisker_icon_profile")),
    WIFI_0(l("fisker_icon_wifi_0"), l("fisker_icon_wifi_0_light")), WIFI_1(l("fisker_icon_wifi_1"), l("fisker_icon_wifi_1_light")),
    WIFI_2(l("fisker_icon_wifi_2"), l("fisker_icon_wifi_2_light")), WIFI_3(l("fisker_icon_wifi_3"), l("fisker_icon_wifi_3_light")),
    WIFI_FULL(l("fisker_icon_wifi_full"), l("fisker_icon_wifi_full_light")),
    SIGNAL_0(l("fisker_ic_signal_0"), l("fisker_ic_signal_0_light")), SIGNAL_2(l("fisker_ic_signal_2"), l("fisker_ic_signal_2_light")),
    SIGNAL_3(l("fisker_ic_signal_3"), l("fisker_ic_signal_3_light")), SIGNAL_4(l("fisker_ic_signal_4"), l("fisker_ic_signal_4_light")),
    BLUETOOTH(l("fisker_icon_bluetooth")), BLUETOOTH_ON(l("fisker_icon_bluetooth_on")),
    AIRBAG_OFF(l("fisker_icon_passenger_airbag_off"), l("fisker_icon_passenger_airbag_off_light")),
    AIRBAG_ON(l("fisker_icon_passenger_airbag_on"), l("fisker_icon_passenger_airbag_on_light")),

    POWER(l("fisker_hvac_icon_power_off"), nightOn = l("fisker_hvac_icon_power_on")),
    RECIRC(l("fisker_hvac_icon_air_circulation")),
    WHEEL_HEAT(emptyList()),
    AIR_FLOOR(l("fisker_hvac_icon_fan_direction_floor_selector", "fisker_hvac_icon_fan_direction_floor")),
    AIR_FACE(l("fisker_hvac_icon_fan_direction_face_selector", "fisker_hvac_icon_fan_direction_face")),
    AIR_FACE_FLOOR(l("fisker_hvac_icon_fan_direction_face_floor_selector", "fisker_hvac_icon_fan_direction_face_floor")),
    AIR_FLOOR_WINDOW(l("fisker_hvac_icon_fan_direction_floor_window_selector", "fisker_hvac_icon_fan_direction_floor_window")),
    /** The windshield alone: only the lower screen has a place for it (ui/StockStripArt.kt). */
    AIR_WINDOW(l("fisker_hvac_icon_fan_direction_window")),
    DEFROST(l("fisker_hvac_vent_defrost")),
    DASH(l("dash_dark"), l("dash_light")),
    SEATS(l("hvac_front_seats_dark"), l("hvac_front_seats_light")),
    /** The glows are asked for in their [StockPicture] tint; one still, the fullest. */
    GLOW_WINDOW(l("airflow_defrost_split_00015")),
    GLOW_LEFT(l("airflow_floor_driver_split_00015")), GLOW_RIGHT(l("airflow_floor_passenger_split_00015")),
    /** On: the vent is open. */
    KNOB(l("ic_climate_handle_off"), nightOn = l("ic_climate_handle_on")),
    SEAT_LEFT_0(l("fisker_hvac_heated_seat_left_0")), SEAT_LEFT_1(l("fisker_hvac_heated_seat_left_1")),
    SEAT_LEFT_2(l("fisker_hvac_heated_seat_left_2")), SEAT_LEFT_3(l("fisker_hvac_heated_seat_left_3")),
    SEAT_RIGHT_0(l("fisker_hvac_heated_seat_0")), SEAT_RIGHT_1(l("fisker_hvac_heated_seat_1")),
    SEAT_RIGHT_2(l("fisker_hvac_heated_seat_2")), SEAT_RIGHT_3(l("fisker_hvac_heated_seat_3")),
    REAR_LOCK(l("ic_rear_lock_climate")), REAR_UNLOCK(l("ic_rear_unlock_climate")),
    /** The lower screen's climate strip (ui/StockStripArt.kt). On: the fan runs; the sound can be heard. */
    STRIP_FAN(l("ic_fan_off"), nightOn = l("ic_fan_on")), STRIP_FRONT(l("ic_defroster_front")), STRIP_REAR(l("ic_defroster_rear")),
    STRIP_SOUND(l("ic_volume_offmute"), nightOn = l("ic_volume_on")), STRIP_LINK(l("ic_sync")),

    CAR_TOP(emptyList()),
    /** Home's climate card: the cabin from above. */
    HOME_SEATS(l("seats_climate_dark"), l("seats_climate_light")),
    /** Behind Home's temperatures once; no page asks for them now, a build's own drawings may still name them. */
    HOME_GLOW_LEFT(l("hvac_home_left_glow")), HOME_GLOW_RIGHT(l("hvac_home_right_glow")),
    PREV(emptyList()), PLAY(emptyList()), PAUSE(emptyList()), NEXT(emptyList()),
    ART_EMPTY(l("default_album_image"));

    /** A menu icon: a selector for its two states, or the plain icon (white on the lit key, by day too). */
    constructor(item: String) : this(l("${item}_selector", item), l("${item}_selector_light", "${item}_light"), dayOn = l("${item}_selector_light", item))

    /** Pure: the names to try, the best first. By day never a night one while the picture has day ones: white on white. */
    fun names(on: Boolean, day: Boolean): List<String> = when {
        day && on && dayOn.isNotEmpty() -> dayOn
        day && this.day.isNotEmpty() -> this.day
        on && nightOn.isNotEmpty() -> nightOn
        else -> night
    }
}

/** How a loaded picture goes into its place. */
internal enum class StockFit {
    /** What is visible of it, without its own clear edge, gets the place's own size ([StockPlace.inkW], [StockPlace.inkH]), in the middle. */
    INK,
    /** All of it, as big as fits. */
    WHOLE,
    /** Stretched over the place. */
    FILL,
}

/**
 * A picture's place, [w] x [h] dp, and the size of what is visible in it. [like]: the size and the middle are taken from
 * this one of its family, so that a sign doesn't grow because it has fewer arcs. [seen]: also where the size doesn't come
 * from what is visible, one with nothing to see in it counts as missing. [sharp]: one of too few pixels for its place
 * ([stockEnough]) counts as missing too; not for the soft glows and the grounds something stands on, which take being stretched.
 */
internal class StockPlace(
    val w: Float, val h: Float, val fit: StockFit = StockFit.INK, val inkW: Float = w, val inkH: Float = h, val like: String? = null,
    val seen: Boolean = fit == StockFit.INK, val sharp: Boolean = fit != StockFit.FILL,
)
/** The least part of the pixels its place has that a picture brings itself: with fewer, a drawing is sharper. */
internal const val SHARP_FROM = .85f
/** With fewer than this there is nothing left to enlarge. */
internal const val ENLARGE_FROM = .3f
/** Pure: what a picture has to bring here: a build with backup drawings of its [own] has the sharper ones, every other takes the car's picture as long as it can be enlarged ([stockEnlarge]). */
internal fun stockEnough(own: Boolean): Float = if (own) SHARP_FROM else ENLARGE_FROM

/**
 * The pictures that stand side by side, or that take each other's place as something changes: their lines have to match. So
 * where one of a set has too few pixels, all of the set are ours. One that is in none is a set of its own two states.
 * Made when it is first asked for: [StockPic] needs this file for its names, so made with the file it would hold nothing
 * wherever a picture was named first, and each picture would be a set of its own.
 */
private val SETS: List<List<StockPic>> by lazy { listOf(
    // (not the handset: it is always ours, and one key in our lines is no reason to draw them all)
    listOf(StockPic.NAV, StockPic.MUSIC, StockPic.CAR, StockPic.APPS, StockPic.COASTPLAY, StockPic.CLIMATE, StockPic.SETTINGS),
    listOf(StockPic.WIFI_0, StockPic.WIFI_1, StockPic.WIFI_2, StockPic.WIFI_3, StockPic.WIFI_FULL),
    listOf(StockPic.SIGNAL_0, StockPic.SIGNAL_2, StockPic.SIGNAL_3, StockPic.SIGNAL_4),
    listOf(StockPic.BLUETOOTH, StockPic.BLUETOOTH_ON), listOf(StockPic.AIRBAG_OFF, StockPic.AIRBAG_ON),
    listOf(StockPic.AIR_FLOOR, StockPic.AIR_FACE, StockPic.AIR_FACE_FLOOR, StockPic.AIR_FLOOR_WINDOW),
    listOf(StockPic.SEAT_LEFT_0, StockPic.SEAT_LEFT_1, StockPic.SEAT_LEFT_2, StockPic.SEAT_LEFT_3,
        StockPic.SEAT_RIGHT_0, StockPic.SEAT_RIGHT_1, StockPic.SEAT_RIGHT_2, StockPic.SEAT_RIGHT_3),
    listOf(StockPic.REAR_LOCK, StockPic.REAR_UNLOCK),
    listOf(StockPic.STRIP_FAN, StockPic.STRIP_FRONT, StockPic.STRIP_REAR, StockPic.STRIP_SOUND, StockPic.STRIP_LINK),
) }
/** Pure: the set of [pic], itself among them. */
internal fun stockSet(pic: StockPic): List<StockPic> = SETS.firstOrNull { pic in it } ?: listOf(pic)

/** Pure: the place of each on the Ocean's 1080 x 1920 screen, in dp. */
internal fun stockPlace(pic: StockPic): StockPlace {
    fun key(w: Float, h: Float) = StockPlace(110f, 140f, inkW = w, inkH = h)
    return when (pic) {
        StockPic.MENU_KEY -> StockPlace(110f, 140f, StockFit.FILL)
        StockPic.HOME -> key(50f, 50f)
        StockPic.NAV -> key(40f, 59f)
        StockPic.MUSIC -> key(45f, 42f)
        StockPic.PHONE -> key(45f, 45f)
        StockPic.CAR_FRONT -> key(48f, 36f)
        StockPic.CAR -> key(55f, 30f)
        StockPic.APPS -> key(45f, 45f)
        StockPic.COASTPLAY -> key(65f, 45f)
        StockPic.CLIMATE -> key(45f, 45f)
        StockPic.SETTINGS -> key(49f, 49f)
        StockPic.PROFILE -> StockPlace(40f, 40f)
        StockPic.WIFI_0, StockPic.WIFI_1, StockPic.WIFI_2, StockPic.WIFI_3, StockPic.WIFI_FULL -> StockPlace(50f, 40f, like = "fisker_icon_wifi_full")
        StockPic.SIGNAL_0, StockPic.SIGNAL_2, StockPic.SIGNAL_3, StockPic.SIGNAL_4 -> StockPlace(44f, 34f, inkH = 32.5f, like = "fisker_ic_signal_4")
        StockPic.BLUETOOTH, StockPic.BLUETOOTH_ON -> StockPlace(24f, 38f, like = "fisker_icon_bluetooth")
        StockPic.AIRBAG_OFF, StockPic.AIRBAG_ON -> StockPlace(126f, 30f)
        StockPic.POWER -> StockPlace(80f, 80f)
        StockPic.RECIRC -> StockPlace(44f, 30f)
        StockPic.WHEEL_HEAT -> StockPlace(141f, 70f, StockFit.FILL, sharp = true)
        StockPic.AIR_FLOOR, StockPic.AIR_FACE, StockPic.AIR_FACE_FLOOR, StockPic.AIR_FLOOR_WINDOW ->
            StockPlace(40f, 33f, like = "fisker_hvac_icon_fan_direction_face_floor")
        StockPic.AIR_WINDOW -> StockPlace(40f, 33f)
        StockPic.DEFROST -> StockPlace(60f, 48f)
        // the page's ground, with the seats and the glows
        StockPic.DASH -> StockPlace(1045f, 336f, StockFit.WHOLE, sharp = false)
        StockPic.SEATS -> StockPlace(1151f, 388f, StockFit.FILL)
        StockPic.GLOW_WINDOW -> StockPlace(1172f, 388f, StockFit.FILL)
        StockPic.GLOW_LEFT, StockPic.GLOW_RIGHT -> StockPlace(535f, 408f, StockFit.FILL)
        StockPic.KNOB -> StockPlace(100f, 100f, like = "ic_climate_handle_on")
        StockPic.SEAT_LEFT_0, StockPic.SEAT_LEFT_1, StockPic.SEAT_LEFT_2, StockPic.SEAT_LEFT_3,
        StockPic.SEAT_RIGHT_0, StockPic.SEAT_RIGHT_1, StockPic.SEAT_RIGHT_2, StockPic.SEAT_RIGHT_3 -> StockPlace(100f, 100f, StockFit.WHOLE)
        StockPic.REAR_LOCK, StockPic.REAR_UNLOCK -> StockPlace(30f, 30f, like = "ic_rear_lock_climate")
        // each with the clear edge it has on the strip, which puts it in its place there
        StockPic.STRIP_FAN, StockPic.STRIP_FRONT, StockPic.STRIP_REAR, StockPic.STRIP_SOUND -> StockPlace(68f, 68f, StockFit.WHOLE, seen = true)
        StockPic.STRIP_LINK -> StockPlace(48f, 68f, StockFit.WHOLE, seen = true)
        StockPic.CAR_TOP -> StockPlace(137.5f, 307.5f, StockFit.WHOLE)
        StockPic.HOME_SEATS -> StockPlace(StockHomeClimate.SEATS_W, StockHomeClimate.SEATS_H, StockFit.WHOLE, sharp = false)
        StockPic.HOME_GLOW_LEFT, StockPic.HOME_GLOW_RIGHT -> StockPlace(240f, 260f, StockFit.FILL)
        StockPic.PREV, StockPic.NEXT -> StockPlace(48f, 48f, inkW = 22.5f, inkH = 35f)
        StockPic.PLAY -> StockPlace(48f, 48f, inkW = 34f, inkH = 45f)
        StockPic.PAUSE -> StockPlace(48f, 48f, inkW = 25f, inkH = 45f)
        StockPic.ART_EMPTY -> StockPlace(88f, 88f, StockFit.FILL, sharp = true)
    }
}

/**
 * What is visible of a picture, as parts of its width and height (0..1). [dark], [light]: whether something in it can be
 * seen on a white ground, and on a black one.
 */
internal class StockInk(val left: Float, val top: Float, val right: Float, val bottom: Float, val dark: Boolean = true, val light: Boolean = true) {
    val w: Float get() = right - left
    val h: Float get() = bottom - top
    val cx: Float get() = (left + right) / 2
    val cy: Float get() = (top + bottom) / 2

    companion object {
        /** Pure: the part of [argb] ([w] wide) that can be seen at all, or that is at least [from] of 255 there; null: nothing. */
        fun of(argb: IntArray, w: Int, from: Int = 9): StockInk? {
            val h = argb.size / w
            var l = w; var t = h; var r = -1; var b = -1
            var dark = false; var light = false
            for (y in 0 until h) for (x in 0 until w) {
                val c = argb[y * w + x]
                if (c ushr 24 < from) continue
                if (x < l) l = x
                if (x > r) r = x
                if (y < t) t = y
                b = y
                if (c ushr 24 > 128) {
                    val grey = ((c shr 16 and 255) * 30 + (c shr 8 and 255) * 59 + (c and 255) * 11) / 100
                    if (grey < 165) dark = true
                    if (grey > 90) light = true
                }
            }
            return if (r < 0) null else StockInk(l / w.toFloat(), t / h.toFloat(), (r + 1f) / w, (b + 1f) / h, dark, light)
        }
    }
}

/**
 * Pure: where a picture [ownW] x [ownH] goes in a place of [boxW] x [boxH] pixels: left, top, right, bottom. [ink] is the
 * visible part of the picture that sets the size, [likeW] x [likeH] ([StockPlace.like]; else the picture itself).
 */
internal fun stockRect(p: StockPlace, boxW: Int, boxH: Int, ownW: Float, ownH: Float, ink: StockInk?, likeW: Float = ownW, likeH: Float = ownH): FloatArray? {
    if (p.fit == StockFit.FILL) return floatArrayOf(0f, 0f, boxW.toFloat(), boxH.toFloat())
    if (ownW <= 0f || ownH <= 0f) return null
    val cx = boxW / 2f; val cy = boxH / 2f
    if (p.fit == StockFit.WHOLE) {
        val k = min(boxW / ownW, boxH / ownH)
        return floatArrayOf(cx - ownW * k / 2, cy - ownH * k / 2, cx + ownW * k / 2, cy + ownH * k / 2)
    }
    if (ink == null || ink.w <= 0f || ink.h <= 0f || likeW <= 0f || likeH <= 0f) return null
    val u = min(boxW / p.w, boxH / p.h)
    val k = min(p.inkW * u / (ink.w * likeW), p.inkH * u / (ink.h * likeH))
    // the middle of what is visible lies in the middle of the place; the picture's own middle beside it
    val mx = cx - (ink.cx - .5f) * likeW * k; val my = cy - (ink.cy - .5f) * likeH * k
    return floatArrayOf(mx - ownW * k / 2, my - ownH * k / 2, mx + ownW * k / 2, my + ownH * k / 2)
}

/**
 * The pictures and the font of the launcher the car came with, read from that launcher on the car itself while the look
 * is Stock: its file is on every Ocean, also when the launcher is hidden. Each picture is drawn once at the size asked
 * for, on one thread of its own, and kept in a small cache; another look drops it all ([drop], from Themes).
 *
 * Whatever goes wrong with a picture (no such name, a file it can't draw, no memory) makes that one picture ours and
 * nothing else, and its name isn't tried again. A small bitmap for a larger place, as some versions of the launcher have
 * them, is enlarged along smooth curves ([stockEnlarge]). A build with backup drawings of its own (ui/BackupDrawings.kt)
 * takes those instead, for the whole set ([stockSet]), lit or not: two kinds of lines side by side look wrong. No such
 * launcher (an AI box, a PC): nobody is asked, all are ours.
 */
object StockArt {
    private const val PACKAGE = "com.tomtom.ivi.fisker.product.fiskerapp"
    private const val APK = "/system/priv-app/FiskerHome/FiskerHome.apk"
    /** How long a place stays empty for its picture before ours is drawn: no flash of two drawings. */
    internal const val WAIT_MS = 300L
    private const val CACHE_BYTES = 12 * 1024 * 1024

    /** The launcher's own font, in regular and bold; null: the look's stand-ins are used. */
    private var font by mutableStateOf<CarFonts?>(null)
    val heading: FontFamily? get() = font?.family
    val body: FontFamily? get() = font?.family
    /** The weight between the two, for the climate strip, which is no Compose; null like [heading], or when that one isn't there. */
    internal val medium: Typeface? get() = font?.medium

    /** Whether the font of this look has figures that are all equally wide (the stand-in has; ui/LiveNumbers.kt). */
    val evenFigures: Boolean get() = font?.even ?: true
    /** The car's font: regular and bold at least. [even]: all its figures are equally wide, in both. */
    internal class CarFonts(val regular: Typeface, val medium: Typeface?, val bold: Typeface) {
        val family = FontFamily(CarFont(regular, FontWeight.Normal), CarFont(bold, FontWeight.Bold))
        val even: Boolean = runCatching { even(regular) && even(bold) }.getOrDefault(false)
    }
    private fun even(face: Typeface): Boolean {
        val p = android.graphics.Paint().apply { typeface = face; textSize = 200f; fontFeatureSettings = "tnum" }
        return ('0'..'9').map { p.measureText(it.toString()) }.let { w -> w.max() - w.min() < 1f }
    }

    /** [paint]: the colour of the car from above ([CarPaint]); null: the picture as it is. [glass]: its roof is plain glass. */
    internal data class Key(val pic: StockPic, val w: Int, val h: Int, val on: Boolean, val day: Boolean, val paint: Int? = null, val glass: Boolean = false)
    /** A picture ready to draw at [dx], [dy] of its place; it may reach over the edge (the dots beside the Bluetooth sign). */
    internal class Art(val image: ImageBitmap, val dx: Float, val dy: Float) {
        val bytes: Int get() = image.width * image.height * 4
    }
    /** In place of an [Art]: this one is ours to draw. */
    internal val OURS = Any()

    /** One picture as it was read, not yet at its size. [w] and [h] 0: it has none of its own (a plain shape). */
    internal abstract class Raw(val w: Float, val h: Float) {
        /** Draws it over [to]. [stretch]: laid out anew for that size, as a background is; else its own layout, made bigger or smaller as a whole. */
        abstract fun draw(c: Canvas, to: RectF, stretch: Boolean = false)
        /** The least pixels of its own it brings for each one of [to], as [draw] would lay it out; null: it is drawn anew at every size (lines and shapes). */
        open fun grain(to: RectF, stretch: Boolean): Float? = null
        /** It was read smaller than it is. */
        open val halved: Boolean get() = false
        /** The same name may look otherwise when it is on. */
        open val states: Boolean get() = false
        /** All of it is pixels: no part would be sharper drawn anew at a larger size. */
        open val pixels: Boolean get() = false
        open fun close() {}
    }
    /** Where the pictures come from. */
    internal interface Source {
        /** The picture called [name], as sharp as [want] pixels on its longer side need; null: there is none. */
        fun open(name: String, on: Boolean, day: Boolean, want: Int): Raw?
        fun has(name: String): Boolean
        fun font(name: String): Typeface?
    }

    private val lock = Any()
    private val cache = object : LruCache<Key, Art>(CACHE_BYTES) {
        override fun sizeOf(key: Key, value: Art) = value.bytes
    }
    /** Names that didn't work ([tag]), for the whole run of the process. */
    private val failed = java.util.Collections.synchronizedSet(HashSet<String>())
    /** A set of pictures at one size: [first] stands for the set ([stockSet]), [w] x [h] is the place of the one asked for. */
    private data class SetKey(val first: StockPic, val w: Int, val h: Int, val day: Boolean)
    private fun setKey(k: Key) = SetKey(stockSet(k.pic).first(), k.w, k.h, k.day)
    /** Whether the car has one of the set only smaller than its place at this size ([StockPlace.sharp]); in smaller places the same pictures may do. */
    private val coarse = java.util.concurrent.ConcurrentHashMap<SetKey, Boolean>()
    @Volatile private var coarseSaid = false
    private var source: Source? = null
    private var opened = false
    /** Counts the [drop]s: what an earlier look's loading still brings is thrown away. */
    @Volatile private var turn = 0
    private fun tag(name: String, on: Boolean, day: Boolean) = "$name $on $day"
    private val inks = HashMap<String, Pair<StockInk, Raw>?>()

    private val onCar: Boolean by lazy { File(APK).exists() }
    /** A test's own pictures, in place of a launcher's. */
    @Volatile private var given: Source? = null

    private val worker by lazy {
        ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { r -> Thread(r, "stock-art").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
            .apply { allowCoreThreadTimeOut(true) }.asCoroutineDispatcher()
    }

    /** Another look: the pictures, the font and the launcher's file are let go. */
    fun drop() {
        synchronized(lock) {
            turn++                                            // also what is being read right now is no longer wanted
            cache.evictAll(); inks.clear()
            source = null; opened = false
        }
        font = null
    }

    /** Whether no picture has to be read first, because this isn't the car (or the pictures are a test's): [ready] answers for each. */
    internal val atOnce: Boolean get() = given != null || !onCar

    /** What is known about [k] without waiting: its [Art], [OURS], or null: it has to be [load]ed first. */
    internal fun ready(context: Context, k: Key): Any? {
        cache.get(k)?.let { return it }
        if (k.pic == StockPic.CAR_TOP) return if (k.paint == null && !k.glass || atOnce) own(context, k) ?: OURS else null
        if (given != null) return make(context, k)                             // a test's are drawn at once
        if (!onCar || coarse[setKey(k)] == true || k.pic.names(k.on, k.day).all { tag(it, k.on, k.day) in failed }) return OURS
        return null
    }

    /** Reads [k] off the main thread. */
    internal suspend fun load(context: Context, k: Key): Any = withContext(worker) { read(context, k) }
    /** The same at once, for what is already on the pictures' own thread ([later]). */
    internal fun read(context: Context, k: Key): Any = cache.get(k) ?: if (k.pic == StockPic.CAR_TOP) own(context, k) ?: OURS else make(context, k)
    /** [job] on the pictures' own thread. */
    internal fun later(job: () -> Unit) = worker.executor.execute(job)

    private fun make(context: Context, k: Key): Any {
        if (coarse[setKey(k)] == true) return OURS
        val mine = turn
        val small = ArrayList<String>()
        val art = runCatching { source(context) }.getOrNull()?.let { s ->
            if (tooSmall(s, k)) null else k.pic.names(k.on, k.day).firstNotNullOfOrNull { n ->
                val t = tag(n, k.on, k.day)
                if (t in failed) null
                // everything counts as "can't be drawn", running out of memory too
                else when (val got = runCatching { draw(s, n, k) }.getOrNull()) {
                    null -> { failed += t; if (s.has(n)) say(s); null }
                    COARSE -> { small += t; null }
                    else -> got as Art
                }
            }
        }
        if (art == null) {
            // the better name can't be seen and the other one is small, which [look] doesn't tell: this one alone, for good
            if (small.isNotEmpty()) { failed += small; sayCoarse() }
            return OURS
        }
        synchronized(lock) { if (mine == turn) cache.put(k, art) }
        return art
    }

    /** Whether one of [k]'s set, lit or not, has too few pixels at this size ([stockEnough]): looked at once, before the first of them is drawn. */
    private fun tooSmall(s: Source, k: Key): Boolean {
        val mine = stockPlace(k.pic)
        if (!mine.sharp) return false
        return coarse.getOrPut(setKey(k)) {
            stockSet(k.pic).any { p ->
                val at = stockPlace(p)
                val off = Key(p, (k.w * at.w / mine.w).roundToInt(), (k.h * at.h / mine.h).roundToInt(), on = false, day = k.day)
                when (look(s, off)) {
                    Look.SMALL -> true
                    Look.ALIKE -> p.names(on = true, day = k.day) != p.names(on = false, day = k.day) && look(s, off.copy(on = true)) == Look.SMALL
                    Look.OTHER -> look(s, off.copy(on = true)) == Look.SMALL
                }
            }.also { if (it) sayCoarse() }
        }
    }
    /** What a picture comes to without being drawn: no name of it has the pixels; or it has them (or can't be had), and is the same when on, or may be another. */
    private enum class Look { SMALL, ALIKE, OTHER }
    private fun look(s: Source, k: Key): Look {
        var small = false
        for (n in k.pic.names(k.on, k.day)) if (tag(n, k.on, k.day) !in failed)
            when (val got = runCatching { laidOut(s, n, k, looking = true) { raw, _, _ -> if (raw.states) Look.OTHER else Look.ALIKE } }.getOrNull()) {
                null -> {}
                COARSE -> small = true
                else -> return got as Look
            }
        return if (small) Look.SMALL else Look.OTHER
    }

    private fun source(context: Context): Source? {
        synchronized(lock) { if (opened) return source }
        val mine = turn
        val s = runCatching { given ?: if (onCar) openLauncher(context) else null }.getOrNull()
        synchronized(lock) { if (mine == turn) { source = s; opened = true } }
        if (s != null) {
            say(s)
            val f = runCatching { fonts(s) }.getOrNull()
            if (mine == turn) font = f
        }
        return s
    }

    /** One line for the log: how many of the pictures are the launcher's own. No names, no paths. */
    private fun say(s: Source) {
        val ours = StockPic.entries.count { p -> p.night.none { tag(it, on = false, day = false) !in failed && s.has(it) } }
        runCatching { android.util.Log.i("StockArt", "stock art: ${StockPic.entries.size - ours} of ${StockPic.entries.size}") }
    }

    /** One line, once: the car's pictures are smaller here than their places. No names. */
    private fun sayCoarse() {
        if (coarseSaid) return
        coarseSaid = true
        runCatching { android.util.Log.i("StockArt", "stock art: too few pixels in some of the car's own, drawn by Driftwood instead") }
    }

    private fun fonts(s: Source): CarFonts? {
        fun one(names: List<String>) = names.firstNotNullOfOrNull { n -> runCatching { s.font(n) }.getOrNull() }
        return CarFonts(one(FONT_REGULAR) ?: return null, one(FONT_MEDIUM), one(FONT_BOLD) ?: return null)
    }
    /** The car's font for any look (ui/AppFonts.kt), read off the main thread; it stays when the pictures go ([drop]). */
    internal fun carFonts(context: Context): CarFonts? = runCatching { (given ?: if (onCar) openLauncher(context) else null)?.let { fonts(it) } }.getOrNull()
    internal val FONT_REGULAR = l("fiskerplateexpanded_regular", "fpe_regular")
    internal val FONT_MEDIUM = l("fiskerplateexpanded_medium", "fpe_medium")
    internal val FONT_BOLD = l("fiskerplateexpanded_bold", "fpe_bold")

    /** A font that is loaded already, with its weight, so that a family of two can be made of them. */
    private class CarFont(val face: Typeface, override val weight: FontWeight) : AndroidFont(FontLoadingStrategy.Blocking, Loader, FontVariation.Settings()) {
        override val style: FontStyle get() = FontStyle.Normal
        private object Loader : TypefaceLoader {
            override fun loadBlocking(context: Context, font: AndroidFont): Typeface? = (font as? CarFont)?.face
            override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface? = loadBlocking(context, font)
        }
    }

    // ---- drawing one picture at its size ----

    /** In place of an [Art]: it has too few pixels for this place. */
    private val COARSE = Any()

    /** The [Art] of [name] for [k]; [COARSE], or null: it can't be drawn at all. */
    private fun draw(s: Source, name: String, k: Key): Any? = laidOut(s, name, k) { raw, own, to ->
        // only what is visible gets a bitmap: a key is mostly empty
        val l = floor(to.left + (own?.left ?: 0f) * to.width()).toInt() - 1
        val t = floor(to.top + (own?.top ?: 0f) * to.height()).toInt() - 1
        val r = ceil(to.left + (own?.right ?: 1f) * to.width()).toInt() + 1
        val b = ceil(to.top + (own?.bottom ?: 1f) * to.height()).toInt() + 1
        val img = Bitmap.createBitmap(r - l, b - t, Bitmap.Config.ARGB_8888)
        to.offset(-l.toFloat(), -t.toFloat())
        val p = stockPlace(k.pic); val stretch = p.fit == StockFit.FILL
        if (!p.sharp || !enlarged(raw, to, stretch, img)) smooth(img) { raw.draw(it, to, stretch) }
        // its lines in the look's own ink, where they can't be seen in the colour they came in
        if (unseen(own, k)) Canvas(img).drawColor((if (k.day) Stock.Day else Stock.Night).ink.toArgb(), PorterDuff.Mode.SRC_IN)
        img.prepareToDraw()
        Art(img.asImageBitmap(), l.toFloat(), t.toFloat())
    }

    /**
     * What [use] makes of [name], read and laid out for [k], with what is visible of it (where that counts); or [COARSE], or
     * null: it can't be drawn at all. [want]: how sharp it is read. [looking]: only its sharpness is asked, so lines and
     * shapes aren't looked at any closer.
     */
    private fun laidOut(s: Source, name: String, k: Key, want: Int = max(k.w, k.h) * (if (stockPlace(k.pic).fit == StockFit.INK) 2 else 1), looking: Boolean = false,
                        use: (Raw, StockInk?, RectF) -> Any): Any? {
        val p = stockPlace(k.pic)
        val raw = s.open(name, k.on, k.day, want) ?: return null
        try {
            if (looking && raw.grain(RectF(0f, 0f, k.w.toFloat(), k.h.toFloat()), p.fit == StockFit.FILL) == null) return use(raw, null, RectF())
            val own = if (p.seen) ink(raw) ?: return null else null
            if (unseen(own, k) && BackupDrawings.own != null) return null
            val like = if (own != null && p.like != null && p.like != name) family(s, p.like) else null
            val at = stockRect(p, k.w, k.h, raw.w, raw.h, like?.first ?: own, like?.second?.w ?: raw.w, like?.second?.h ?: raw.h) ?: return null
            val to = RectF(at[0], at[1], at[2], at[3])
            if (p.sharp && (raw.grain(to, p.fit == StockFit.FILL) ?: 1f) < stockEnough(BackupDrawings.own != null))
                // most of it is its clear edge: once more as large as it is
                return if (raw.halved) laidOut(s, name, k, Int.MAX_VALUE, looking, use) else COARSE
            return use(raw, own, to)
        } finally { raw.close() }
    }

    /** White on the day's white, or black on black (a colour that wasn't found, or one the launcher gives it on its page). Lit, it stands on a colour. */
    private fun unseen(own: StockInk?, k: Key): Boolean = own != null && !k.on && !(if (k.day) own.dark else own.light)

    /** Draws [raw] over [to] of [img] larger than it is ([stockEnlarge]), if it is much too small for it and nothing but pixels; false: it is not. */
    private fun enlarged(raw: Raw, to: RectF, stretch: Boolean, img: Bitmap): Boolean {
        val g = raw.grain(to, stretch) ?: return false
        if (g >= SHARP_FROM || !raw.pixels) return false
        val w = (to.width() * g).roundToInt().coerceAtLeast(1); val h = (to.height() * g).roundToInt().coerceAtLeast(1)
        val small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            raw.draw(Canvas(small), RectF(0f, 0f, w.toFloat(), h.toFloat()), stretch)
            val px = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
            img.setPixels(stockEnlarge(px, w, h, floatArrayOf(to.left, to.top, to.right, to.bottom), img.width, img.height), 0, img.width, 0, 0, img.width, img.height)
        } finally { small.recycle() }
        return true
    }

    /**
     * Draws into [img] with several points for each of its pixels ([stockFine]) and takes their mean. Android 8 keeps a line
     * drawing as a picture of whole pixels and fits that into its place by leaving some out: thin lines came out as steps, a
     * straight one with a jump in it.
     */
    private fun smooth(img: Bitmap, draw: (Canvas) -> Unit) {
        var n = stockFine(img.width, img.height)
        if (n == 1) { draw(Canvas(img)); return }
        var big = Bitmap.createBitmap(img.width * n, img.height * n, Bitmap.Config.ARGB_8888)
        try {
            draw(Canvas(big).apply { scale(n.toFloat(), n.toFloat()) })
            // each step halves it: a point is then exactly the mean of four
            while (n > 1) {
                n /= 2
                val half = if (n == 1) img else Bitmap.createBitmap(img.width * n, img.height * n, Bitmap.Config.ARGB_8888)
                Canvas(half).drawBitmap(big, null, android.graphics.Rect(0, 0, half.width, half.height), Paint(Paint.FILTER_BITMAP_FLAG))
                big.recycle(); big = half
            }
        } finally { if (big !== img) big.recycle() }
    }

    /** The visible part of the family's own measure, read once; null: there is none, the picture goes by itself. */
    private fun family(s: Source, name: String): Pair<StockInk, Raw>? {
        synchronized(lock) { if (name in inks) return inks[name] }
        val got = runCatching {
            s.open(name, on = true, day = false, want = MEASURE)?.let { r -> try { ink(r)?.let { it to Size(r.w, r.h) } } finally { r.close() } }
        }.getOrNull()
        synchronized(lock) { inks[name] = got }
        return got
    }
    private class Size(w: Float, h: Float) : Raw(w, h) { override fun draw(c: Canvas, to: RectF, stretch: Boolean) {} }

    private const val MEASURE = 256
    /** Where a soft edge's line is, of 255. */
    private const val SOFT = 96
    private fun ink(raw: Raw): StockInk? {
        if (raw.w <= 0f || raw.h <= 0f) return null
        val k = MEASURE / max(raw.w, raw.h)
        val w = (raw.w * k).roundToInt().coerceAtLeast(1); val h = (raw.h * k).roundToInt().coerceAtLeast(1)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            raw.draw(Canvas(b), RectF(0f, 0f, w.toFloat(), h.toFloat()))
            val px = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
            // what is going to be enlarged has a wide soft edge here, which would count as part of it and make it small in its place
            val soft = BackupDrawings.own == null && raw.pixels && (raw.grain(RectF(0f, 0f, w.toFloat(), h.toFloat()), false) ?: 1f) < SHARP_FROM
            return if (soft) StockInk.of(px, w, SOFT) else StockInk.of(px, w)
        } finally { b.recycle() }
    }

    private class Picture(private val b: Bitmap, override val halved: Boolean) : Raw(b.width.toFloat(), b.height.toFloat()) {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        override fun draw(c: Canvas, to: RectF, stretch: Boolean) = c.drawBitmap(b, null, to, paint)
        override fun grain(to: RectF, stretch: Boolean) = min(b.width / to.width(), b.height / to.height())
        override val pixels: Boolean get() = true
        override fun close() = b.recycle()
    }
    internal class Drawn(private val d: Drawable) : Raw(d.intrinsicWidth.coerceAtLeast(0).toFloat(), d.intrinsicHeight.coerceAtLeast(0).toFloat()) {
        override val states: Boolean get() = d.isStateful
        override val pixels: Boolean get() = allPixels(d)
        override fun draw(c: Canvas, to: RectF, stretch: Boolean) {
            // a drawable takes whole pixels: drawn from 0, 0 and moved there
            c.save(); c.translate(to.left, to.top)
            if (stretch || w <= 0f || h <= 0f) d.setBounds(0, 0, ceil(to.width()).toInt().coerceAtLeast(1), ceil(to.height()).toInt().coerceAtLeast(1))
            else {
                // Its parts may have places and sizes of their own (a disc of a fixed size, a sign in the middle of the whole).
                // They only fit together at its own size, so it is drawn at that and the canvas does the rest.
                c.scale(to.width() / w, to.height() / h)
                d.setBounds(0, 0, d.intrinsicWidth, d.intrinsicHeight)
            }
            d.draw(c); c.restore()
        }

        override fun grain(to: RectF, stretch: Boolean): Float? {
            val own = !stretch && w > 0f && h > 0f
            // the parts take their places with the bounds, as in [draw]
            if (own) d.setBounds(0, 0, d.intrinsicWidth, d.intrinsicHeight) else d.setBounds(0, 0, ceil(to.width()).toInt().coerceAtLeast(1), ceil(to.height()).toInt().coerceAtLeast(1))
            return bitmapGrain(d, if (own) to.width() / w else 1f, if (own) to.height() / h else 1f)
        }
    }

    /**
     * The least pixels any bitmap in [d] has for each one it is drawn on, with [d] laid out and then made [kx], [ky] times
     * as large; null: there is none in it. Looks into the state that shows, the layers of a list and what an inset, a
     * turned or a scaled one holds. One that is made to stretch (a nine-patch, a tile) has no size to miss.
     */
    private fun bitmapGrain(d: Drawable?, kx: Float, ky: Float): Float? = when (d) {
        is BitmapDrawable -> d.bitmap?.takeIf { d.tileModeX == null && d.tileModeY == null }?.let { b ->
            val at = Rect()
            Gravity.apply(d.gravity, d.intrinsicWidth, d.intrinsicHeight, d.bounds, at)
            if (at.isEmpty) null else min(b.width / (at.width() * kx), b.height / (at.height() * ky))
        }
        is DrawableContainer -> bitmapGrain(d.current, kx, ky)
        is LayerDrawable -> (0 until d.numberOfLayers).mapNotNull { bitmapGrain(d.getDrawable(it), kx, ky) }.minOrNull()
        is DrawableWrapper -> bitmapGrain(d.drawable, kx, ky)
        else -> null
    }

    /** Whether what shows of [d] is bitmaps and nothing else. */
    private fun allPixels(d: Drawable?): Boolean = when (d) {
        is BitmapDrawable -> true
        is DrawableContainer -> allPixels(d.current)
        is LayerDrawable -> (0 until d.numberOfLayers).all { allPixels(d.getDrawable(it)) }
        is DrawableWrapper -> allPixels(d.drawable)
        else -> false
    }

    /** Decodes with [read] (called twice: the size first), halved while it stays at least [want] pixels on its longer side. */
    internal fun decode(want: Int, read: (BitmapFactory.Options) -> Bitmap?): Raw? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true; inScaled = false }
        read(o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        o.inJustDecodeBounds = false
        o.inSampleSize = stockSample(o.outWidth, o.outHeight, want)
        return read(o)?.let { Picture(it, halved = o.inSampleSize > 1) }
    }

    // ---- where they come from ----

    /** Our own picture of the car from above, at its size and in its paint. */
    private fun own(context: Context, k: Key): Art? = runCatching {
        val raw = if (k.paint != null || k.glass) painted(context, k, max(k.w, k.h))
            else decode(max(k.w, k.h)) { BitmapFactory.decodeResource(context.resources, R.drawable.car_top, it) } ?: return null
        try {
            val at = stockRect(stockPlace(k.pic), k.w, k.h, raw.w, raw.h, null) ?: return null
            val img = Bitmap.createBitmap(ceil(at[2] - at[0]).toInt(), ceil(at[3] - at[1]).toInt(), Bitmap.Config.ARGB_8888)
            raw.draw(Canvas(img), RectF(0f, 0f, at[2] - at[0], at[3] - at[1]))
            // it fits its place: a hair less than 0 is only the rounding
            Art(img.asImageBitmap(), at[0].coerceAtLeast(0f), at[1].coerceAtLeast(0f))
        } finally { raw.close() }
    }.getOrNull()?.also { cache.put(k, it) }

    /** The car in its paint and with its roof, halved as [decode] does it; a copy, so that closing it leaves [CarTop]'s own. */
    private fun painted(context: Context, k: Key, want: Int): Raw {
        val all = CarTop.picture(context, CarTop.Key(k.paint, glass = k.glass))
        val n = stockSample(all.width, all.height, want)
        return Picture(if (n > 1) CarTop.picture(context, CarTop.Key(k.paint, small = n.coerceAtMost(4), glass = k.glass)).copy(Bitmap.Config.ARGB_8888, false) else all.copy(Bitmap.Config.ARGB_8888, false), halved = n > 1)
    }

    /** The launcher's resources: by its package, which works while it is hidden or removed for this user; else from its file. */
    private fun openLauncher(context: Context): Source? {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val res = runCatching { pm.getResourcesForApplication(pm.getApplicationInfo(PACKAGE, PackageManager.MATCH_UNINSTALLED_PACKAGES)) }.getOrNull()
            ?: runCatching {
                val info: ApplicationInfo = pm.getPackageArchiveInfo(APK, 0)!!.applicationInfo!!
                info.sourceDir = APK; info.publicSourceDir = APK
                pm.getResourcesForApplication(info)
            }.getOrNull() ?: return null
        return LauncherSource(res)
    }

    private class LauncherSource(private val res: Resources) : Source {
        private val night by lazy { theme("FiskerThemeColorDark") }
        private val day by lazy { theme("FiskerThemeColorLight") }

        /** The launcher's own styles, so that the colours its pictures name ("?attr") are found. */
        private fun theme(colours: String): Resources.Theme = res.newTheme().apply {
            for (n in listOf(colours, "FiskerThemeIcon", "FiskerThemeIconSizeMedium", "FiskerThemeSizeMedium", "FiskerThemeSpacingMedium"))
                res.getIdentifier(n, "style", PACKAGE).takeIf { it != 0 }?.let { applyStyle(it, true) }
        }

        override fun has(name: String) = res.getIdentifier(name, "drawable", PACKAGE) != 0

        override fun open(name: String, on: Boolean, day: Boolean, want: Int): Raw? {
            val id = res.getIdentifier(name, "drawable", PACKAGE)
            if (id == 0) return null
            val v = TypedValue().also { res.getValue(id, it, true) }
            val file = v.string?.toString().orEmpty()
            if (file.endsWith(".png") || file.endsWith(".webp") || file.endsWith(".jpg"))
                return decode(want) { o -> res.openRawResource(id).use { BitmapFactory.decodeStream(it, null, o) } }
            val d = res.getDrawable(id, if (day) this.day else night)?.mutate() ?: return null
            d.state = if (on) ON else OFF
            d.jumpToCurrentState()                            // not the first step of a change
            return Drawn(d)
        }

        override fun font(name: String): Typeface? = res.getIdentifier(name, "font", PACKAGE).takeIf { it != 0 }?.let { res.getFont(it) }
    }
    private val ON = intArrayOf(android.R.attr.state_enabled, android.R.attr.state_selected, android.R.attr.state_activated, android.R.attr.state_checked)
    private val OFF = intArrayOf(android.R.attr.state_enabled)

    /** Tests: as at the start of the process. */
    internal fun resetForTest() { given = null; drop(); failed.clear(); coarse.clear(); coarseSaid = false }
    /** Tests: the pictures come from [s], in place of a launcher, until [resetForTest]; null: there is none any more. */
    internal fun readFromForTest(s: Source?) { given = s; drop() }
}

/** Pure: how many points each way one pixel of a picture of [w] x [h] is drawn with: 4 for signs, 2 for the big ones, never more than about 8 MB at a time. */
internal fun stockFine(w: Int, h: Int): Int = when {
    max(w, h) <= 256 -> 4
    w.toLong() * h <= 500_000 -> 2
    else -> 1
}

/**
 * Pure: the picture [px] of [w] x [h] pixels drawn larger, over [at] (left, top, right, bottom) of a field of [toW] x [toH].
 * Between its pixels it follows smooth curves (Catmull and Rom's) instead of straight lines, which would show each pixel as a
 * step; and its edges, which come out as wide as the picture was enlarged, are drawn together again by half of that.
 */
internal fun stockEnlarge(px: IntArray, w: Int, h: Int, at: FloatArray, toW: Int, toH: Int): IntArray {
    fun curve(d: Float): Float = abs(d).let { x -> if (x < 1f) (1.5f * x - 2.5f) * x * x + 1f else if (x < 2f) ((-.5f * x + 2.5f) * x - 4f) * x + 2f else 0f }
    val wide = at[2] - at[0]; val high = at[3] - at[1]
    val firm = 1f + (min(wide / w, high / h) - 1f).coerceAtLeast(0f) / 2
    // colours count by how much of them is seen: a clear pixel's black must not get into the edge
    val from = FloatArray(px.size * 4)
    for (i in px.indices) { val a = px[i] ushr 24; from[4 * i] = a / 255f; for (n in 1..3) from[4 * i + n] = (px[i] ushr (24 - 8 * n) and 255) / 255f * (a / 255f) }
    // across first, then down; what lies outside the picture is clear
    val rows = FloatArray(toW * h * 4)
    for (x in 0 until toW) {
        val s = (x + .5f - at[0]) / wide * w - .5f; val first = floor(s).toInt() - 1
        for (k in first..first + 3) if (k in 0 until w) { val c = curve(s - k); for (y in 0 until h) for (n in 0..3) rows[4 * (y * toW + x) + n] += c * from[4 * (y * w + k) + n] }
    }
    val out = IntArray(toW * toH); val sum = FloatArray(4)
    for (y in 0 until toH) {
        val s = (y + .5f - at[1]) / high * h - .5f; val first = floor(s).toInt() - 1
        for (x in 0 until toW) {
            sum.fill(0f)
            for (k in first..first + 3) if (k in 0 until h) { val c = curve(s - k); for (n in 0..3) sum[n] += c * rows[4 * (k * toW + x) + n] }
            if (sum[0] < .002f) continue
            var c = (((sum[0].coerceAtMost(1f) - .5f) * firm + .5f).coerceIn(0f, 1f) * 255).roundToInt() shl 24
            for (n in 1..3) c = c or ((sum[n] / sum[0]).coerceIn(0f, 1f) * 255).roundToInt().shl(24 - 8 * n)
            out[y * toW + x] = c
        }
    }
    return out
}

/** Pure: by how much a picture of [w] x [h] is halved while it is read, so that [want] pixels are still there. */
internal fun stockSample(w: Int, h: Int, want: Int): Int {
    var s = 1
    while (max(w, h) / (s * 2) >= max(want, 1)) s *= 2
    return s
}

/**
 * [pic] in its place of [width] x [height] ([stockPlace] has the size of each): the car's own picture when
 * it can be read there, else ours. [on]: its lit state. [tint]: colours it, for the glows only. [white]: it stands on a lit
 * key, where it is white by day too. [mirror]: turned round, for a car with the wheel on the right. Nothing shows for the first [StockArt.WAIT_MS] while it is being read; the other
 * state's picture stays until the new one is there.
 */
@Composable
fun StockPicture(
    pic: StockPic, width: Dp, height: Dp, modifier: Modifier = Modifier, on: Boolean = false, tint: Color? = null, white: Boolean = false, mirror: Boolean = false, description: String? = null,
) {
    val c = if (white) Stock.Night else Stock.colours
    val light = Themes.current.palette.light
    val day = light && !white
    val density = LocalDensity.current
    val paint = if (pic == StockPic.CAR_TOP) rememberCarPaint() else null
    val glass = pic == StockPic.CAR_TOP && rememberGlassRoof()
    val key = remember(pic, width, height, on, day, density, paint, glass) {
        with(density) { StockArt.Key(pic, width.roundToPx().coerceAtLeast(1), height.roundToPx().coerceAtLeast(1), on, day, paint, glass) }
    }
    // a build's own drawing is as white as it has to be there
    val lit = stockLit(pic, on, Stock.colours)
    val art = if (white && light && BackupDrawings.own != null || lit == StockLit.OURS) StockArt.OURS else rememberArt(key)
    val word = if (lit == StockLit.WORD) Stock.colours.onKey else null
    val filter = remember(tint, word) { word?.let { ColorFilter.tint(it) } ?: tint?.let { ColorFilter.tint(it, BlendMode.Modulate) } }
    val says = if (description == null) Modifier else Modifier.semantics { contentDescription = description; role = Role.Image }
    Spacer(modifier.then(says).size(width, height).drawBehind {
        if (art == null) return@drawBehind
        val draw: DrawScope.() -> Unit = {
            if (art is StockArt.Art) drawImage(art.image, Offset(art.dx, art.dy), colorFilter = filter) else stockFallback(pic, on, c, tint)
        }
        if (mirror) scale(-1f, 1f, block = draw) else draw()
    })
}

/** What the driver's own accent (ui/MyColors.kt) asks of a lit picture; the car's own are made for its purple. */
internal enum class StockLit { AS_IS, /** Its ground is that purple: drawn here, in the accent. */ OURS, /** It stands on the accent: in the color of its words. */ WORD }

/** Pure. */
internal fun stockLit(pic: StockPic, on: Boolean, c: StockColours): StockLit = if (!on || c.key == Stock.colours(c.day).key) StockLit.AS_IS else when (pic) {
    StockPic.MENU_KEY, StockPic.POWER -> StockLit.OURS
    StockPic.HOME, StockPic.NAV, StockPic.MUSIC, StockPic.PHONE, StockPic.CAR_FRONT, StockPic.CAR, StockPic.APPS, StockPic.COASTPLAY, StockPic.CLIMATE, StockPic.SETTINGS,
    StockPic.AIR_FACE, StockPic.AIR_FACE_FLOOR, StockPic.AIR_FLOOR, StockPic.AIR_FLOOR_WINDOW, StockPic.AIR_WINDOW, StockPic.DEFROST, StockPic.REAR_LOCK -> StockLit.WORD
    else -> StockLit.AS_IS
}

/** The [StockArt.Art] of [key], [StockArt.OURS], or null while nothing is to be shown yet. */
@Composable
private fun rememberArt(key: StockArt.Key): Any? {
    val context = LocalContext.current
    var got by remember(key) { mutableStateOf(StockArt.ready(context, key)) }
    var last by remember(key.pic) { mutableStateOf<Any?>(null) }
    var late by remember(key) { mutableStateOf(false) }
    if (got == null) LaunchedEffect(key) {
        launch { delay(StockArt.WAIT_MS); late = true }
        got = StockArt.load(context, key)
    }
    SideEffect { if (got != null) last = got }
    return got ?: last ?: if (late) StockArt.OURS else null
}

/** Whether the car's own [pic] can be had at [w] x [h] dp; null: not known yet (it is being read). */
@Composable
internal fun rememberCarsOwn(pic: StockPic, w: Float, h: Float): Boolean? {
    val context = LocalContext.current
    val density = LocalDensity.current
    val day = Themes.current.palette.light
    val key = remember(pic, w, h, day, density) { with(density) { StockArt.Key(pic, w.dp.roundToPx(), h.dp.roundToPx(), on = false, day = day) } }
    var got by remember(key) { mutableStateOf(StockArt.ready(context, key)) }
    if (got == null) LaunchedEffect(key) { got = StockArt.load(context, key) }
    return got?.let { it is StockArt.Art }
}
