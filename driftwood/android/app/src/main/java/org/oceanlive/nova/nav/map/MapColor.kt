package org.oceanlive.nova.nav.map

import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Colour maths for the map recolour (pure, no Android): parsing the colour strings a MapLibre style uses, OKLCH (a
 * perceptual space, so "the theme's hue at lightness 0.26" means the same on every theme) and WCAG contrast.
 * Colours are ARGB ints, like Android's.
 */
object MapColor {
    /** A colour in OKLCH: lightness 0..1, chroma (0 grey .. ~0.37), hue in degrees, plus alpha 0..1. */
    data class Lch(val l: Double, val c: Double, val h: Double, val a: Double = 1.0)

    fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a.coerceIn(0, 255) shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    fun alpha(c: Int) = (c ushr 24) and 0xFF
    fun red(c: Int) = (c shr 16) and 0xFF
    fun green(c: Int) = (c shr 8) and 0xFF
    fun blue(c: Int) = c and 0xFF
    fun opaque(c: Int) = c or (0xFF shl 24)
    fun withAlpha(c: Int, a: Double) = (c and 0xFFFFFF) or ((a * 255).roundToInt().coerceIn(0, 255) shl 24)

    private val NAMED = mapOf(
        "white" to 0xFFFFFFFF.toInt(), "black" to 0xFF000000.toInt(), "transparent" to 0x00000000,
        "red" to 0xFFFF0000.toInt(), "green" to 0xFF008000.toInt(), "blue" to 0xFF0000FF.toInt(),
        "gray" to 0xFF808080.toInt(), "grey" to 0xFF808080.toInt(), "yellow" to 0xFFFFFF00.toInt(),
        "orange" to 0xFFFFA500.toInt(), "silver" to 0xFFC0C0C0.toInt(), "navy" to 0xFF000080.toInt(),
    )
    private val FUNC = Regex("^(rgba?|hsla?)\\(([^)]*)\\)$")

    /** A style colour string (#rgb, #rgba, #rrggbb, #rrggbbaa, rgb(), rgba(), hsl(), hsla(), a few names), or null. */
    fun parse(s: String): Int? {
        val t = s.trim().lowercase()
        if (t.startsWith("#")) {
            val h = t.substring(1)
            if (h.any { it !in "0123456789abcdef" }) return null
            fun x(i: Int) = h[i].digitToInt(16)
            return when (h.length) {
                3 -> argb(255, x(0) * 17, x(1) * 17, x(2) * 17)
                4 -> argb(x(3) * 17, x(0) * 17, x(1) * 17, x(2) * 17)
                6 -> argb(255, h.substring(0, 2).toInt(16), h.substring(2, 4).toInt(16), h.substring(4, 6).toInt(16))
                8 -> argb(h.substring(6, 8).toInt(16), h.substring(0, 2).toInt(16), h.substring(2, 4).toInt(16), h.substring(4, 6).toInt(16))
                else -> null
            }
        }
        NAMED[t]?.let { return it }
        val m = FUNC.matchEntire(t) ?: return null
        val parts = m.groupValues[2].split(',', '/', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size !in 3..4) return null
        fun num(p: String, scale: Double): Double? =
            if (p.endsWith("%")) p.dropLast(1).toDoubleOrNull()?.let { it / 100.0 * scale } else p.toDoubleOrNull()
        val a = if (parts.size == 4) num(parts[3], 1.0) ?: return null else 1.0
        val ai = (a.coerceIn(0.0, 1.0) * 255).roundToInt()
        return if (m.groupValues[1].startsWith("rgb")) {
            val r = num(parts[0], 255.0) ?: return null; val g = num(parts[1], 255.0) ?: return null; val b = num(parts[2], 255.0) ?: return null
            argb(ai, r.roundToInt(), g.roundToInt(), b.roundToInt())
        } else {
            val h = parts[0].removeSuffix("deg").toDoubleOrNull() ?: return null
            val sat = num(parts[1], 1.0) ?: return null; val li = num(parts[2], 1.0) ?: return null
            withAlpha(hsl(h, sat, li), a)
        }
    }

    private fun hsl(h: Double, s: Double, l: Double): Int {
        val c = (1 - kotlin.math.abs(2 * l - 1)) * s
        val hp = ((h % 360 + 360) % 360) / 60.0
        val x = c * (1 - kotlin.math.abs(hp % 2 - 1))
        val (r, g, b) = when (hp.toInt()) {
            0 -> Triple(c, x, 0.0); 1 -> Triple(x, c, 0.0); 2 -> Triple(0.0, c, x)
            3 -> Triple(0.0, x, c); 4 -> Triple(x, 0.0, c); else -> Triple(c, 0.0, x)
        }
        val m = l - c / 2
        return argb(255, ((r + m) * 255).roundToInt(), ((g + m) * 255).roundToInt(), ((b + m) * 255).roundToInt())
    }

    /** How the recoloured style writes a colour: #rrggbb when opaque, else rgba(r, g, b, a). */
    fun format(c: Int): String {
        val a = alpha(c)
        return if (a == 255) String.format(java.util.Locale.US, "#%02X%02X%02X", red(c), green(c), blue(c))
        else String.format(java.util.Locale.US, "rgba(%d, %d, %d, %s)", red(c), green(c), blue(c), trimNum(a / 255.0))
    }

    private fun trimNum(v: Double): String = String.format(java.util.Locale.US, "%.3f", v).trimEnd('0').trimEnd('.').ifEmpty { "0" }

    private fun lin(v: Int): Double { val x = v / 255.0; return if (x <= 0.04045) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4) }
    private fun gam(x: Double): Double = if (x <= 0.0031308) 12.92 * x else 1.055 * x.pow(1 / 2.4) - 0.055

    /** WCAG relative luminance (alpha ignored). */
    fun luminance(c: Int): Double = 0.2126 * lin(red(c)) + 0.7152 * lin(green(c)) + 0.0722 * lin(blue(c))

    /** WCAG contrast ratio, 1..21. */
    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a); val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    fun toLch(c: Int): Lch {
        val r = lin(red(c)); val g = lin(green(c)); val b = lin(blue(c))
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        val L = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s
        val A = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s
        val B = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
        val h = Math.toDegrees(atan2(B, A)).let { if (it < 0) it + 360 else it }
        return Lch(L, hypot(A, B), h, alpha(c) / 255.0)
    }

    private fun lchToLinear(l: Double, c: Double, h: Double): DoubleArray {
        val A = c * cos(Math.toRadians(h)); val B = c * sin(Math.toRadians(h))
        val l_ = (l + 0.3963377774 * A + 0.2158037573 * B).pow(3)
        val m_ = (l - 0.1055613458 * A - 0.0638541728 * B).pow(3)
        val s_ = (l - 0.0894841775 * A - 1.2914855480 * B).pow(3)
        return doubleArrayOf(
            4.0767416621 * l_ - 3.3077115913 * m_ + 0.2309699292 * s_,
            -1.2684380046 * l_ + 2.6097574011 * m_ - 0.3413193965 * s_,
            -0.0041960863 * l_ - 0.7034186147 * m_ + 1.7076147010 * s_)
    }

    /** OKLCH to sRGB; out-of-gamut colours keep their lightness and hue and lose chroma until they fit. */
    fun fromLch(x: Lch): Int {
        val l = x.l.coerceIn(0.0, 1.0)
        fun fits(c: Double) = lchToLinear(l, c, x.h).all { it in -1e-4..1.0001 }
        var c = maxOf(0.0, x.c)
        if (!fits(c)) {
            var lo = 0.0; var hi = c
            repeat(24) { val mid = (lo + hi) / 2; if (fits(mid)) lo = mid else hi = mid }
            c = lo
        }
        val rgb = lchToLinear(l, c, x.h)
        fun ch(v: Double) = (gam(v.coerceIn(0.0, 1.0)) * 255).roundToInt()
        return argb((x.a.coerceIn(0.0, 1.0) * 255).roundToInt(), ch(rgb[0]), ch(rgb[1]), ch(rgb[2]))
    }

    fun lch(l: Double, c: Double, h: Double, a: Double = 1.0): Int = fromLch(Lch(l, c, h, a))

    /** The hue [t] of the way from [a] to [b], the short way round. */
    fun blendHue(a: Double, b: Double, t: Double): Double {
        var d = (b - a) % 360; if (d > 180) d -= 360; if (d < -180) d += 360
        return ((a + d * t) % 360 + 360) % 360
    }

    /** Hue distance in degrees, 0..180. */
    fun hueDistance(a: Double, b: Double): Double { val d = kotlin.math.abs(a - b) % 360; return if (d > 180) 360 - d else d }

    /** Straight sRGB mix (for small steps between colours that are already close). */
    fun mix(a: Int, b: Int, t: Double): Int {
        fun m(x: Int, y: Int) = (x + (y - x) * t).roundToInt()
        return argb(m(alpha(a), alpha(b)), m(red(a), red(b)), m(green(a), green(b)), m(blue(a), blue(b)))
    }

    /** [fg] with alpha drawn over the opaque [bg]. */
    fun over(fg: Int, bg: Int): Int = opaque(mix(opaque(bg), opaque(fg), alpha(fg) / 255.0))
}
