package org.oceanlive.nova.car

import android.content.Context
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Who delivers electricity where in the US: assets/rates/us_zips.dat, made by tools/energy-rates/make_zips.py (which says what is in it and
 * what it is worth: a choice to offer, never the answer). Only utilities RateBook has plans for. Read only while the driver looks for a
 * utility, off the main thread; the place asked for stays here.
 */
class UtilityAreas private constructor(private val names: List<String>, private val sets: List<IntArray>, private val zips: IntArray, private val who: IntArray,
                                       private val lats: FloatArray, private val lons: FloatArray) {
    /** The names, as RateBook has them, of who may deliver in a ZIP code of five digits, likeliest first. */
    fun at(zip: String): List<String> {
        val i = zips.binarySearch(zip.toIntOrNull() ?: return emptyList())
        return if (i < 0) emptyList() else sets[who[i]].map(names::get)
    }

    /**
     * The [most] nearest to a place, within [MILES]: a utility is as near as the middle of its nearest ZIP code area, and those of the area the
     * place itself is in (the one with the nearest middle) come first; equally near
     * ones in the order of the file, likeliest first. Nothing outside the US.
     */
    fun near(lat: Double, lon: Double, most: Int = 10): List<String> {
        val best = FloatArray(names.size) { Float.MAX_VALUE }
        val rank = IntArray(names.size)
        fun nearer(set: IntArray, miles: Float) { for (k in set.indices) if (miles < best[set[k]]) { best[set[k]] = miles; rank[set[k]] = k } }
        val narrow = cos(Math.toRadians(lat)).toFloat()
        var here = -1; var nearest = MILES
        for (i in zips.indices) {
            if (lats[i] <= -90f) continue       // its middle isn't known
            val up = abs(lats[i] - lat.toFloat()) * DEGREE
            if (up >= MILES) continue
            val miles = hypot(up, abs(lons[i] - lon.toFloat()) * narrow * DEGREE)
            if (miles < nearest) { nearest = miles; here = i }
            if (miles < MILES) nearer(sets[who[i]], miles)
        }
        if (here < 0) return emptyList()
        nearer(sets[who[here]], -1f)
        return names.indices.filter { best[it] < MILES }.sortedWith(compareBy({ best[it] }, { rank[it] }, { it })).take(most).map(names::get)
    }

    companion object {
        const val FILE = "rates/us_zips.dat"
        private const val MILES = 100f
        private const val DEGREE = 69.09f       // miles a degree of latitude

        fun read(context: Context): UtilityAreas? = runCatching { context.applicationContext.assets.open(FILE).use(::read) }.getOrNull()

        internal fun read(from: InputStream): UtilityAreas {
            val b = from.readBytes()
            var at = 0
            fun line(): String { val start = at; while (b[at] != '\n'.code.toByte()) at++; return String(b, start, at++ - start) }
            val head = line().split(' ')
            require(head[0] == "driftwood-zips" && head[1] == "1")
            val (names, sets, zips) = head.drop(2).map { it.toInt() }
            val called = List(names) { line() }
            val served = List(sets) { line().let { l -> if (l.isEmpty()) IntArray(0) else l.split(' ').map { it.toInt() }.toIntArray() } }
            fun column(c: Int, i: Int) = ((b[at + 2 * c * zips + i].toInt() and 255) shl 8) or (b[at + (2 * c + 1) * zips + i].toInt() and 255)
            val codes = IntArray(zips); var z = 0
            for (i in 0 until zips) { z += column(0, i); codes[i] = z }
            return UtilityAreas(called, served, codes, IntArray(zips) { column(1, it) }, FloatArray(zips) { column(2, it) / 100f - 90 }, FloatArray(zips) { column(3, it) / 100f - 180 })
        }

        /** Pure: the ZIP code in what was typed ("80202", "80202-1234"), or null. */
        fun zip(typed: String): String? = Regex("""(\d{5})(-?\d{0,4})""").matchEntire(typed.trim())?.groupValues?.get(1)
        /** Pure: the beginning of a ZIP code, which is no name to look for yet. */
        fun zipBegun(typed: String): Boolean = typed.trim().let { it.length in 1..4 && it.all(Char::isDigit) }
    }
}
