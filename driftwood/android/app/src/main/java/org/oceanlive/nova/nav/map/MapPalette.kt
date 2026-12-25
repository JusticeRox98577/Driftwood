package org.oceanlive.nova.nav.map

import org.oceanlive.nova.nav.map.MapColor.Lch

/**
 * The map's colours, worked out from the active Nova look's colour tokens (pure, so it's unit-tested for every look).
 * Nothing is hard-coded per look: the land takes the look's surface hue (purple for Synthwave, navy for Ocean, warm
 * brown for Ember...), water and parks keep a recognisable blue and green bent toward that hue, and lightness rules
 * (OKLCH) plus WCAG checks keep it readable on any look:
 *  - night: a deep theme-tinted land (never black), darker water, roads lighter than the land by >= 3:1, near-white
 *    labels on dark theme halos (>= 7:1), buildings a step above the land
 *  - day: a soft theme-tinted light land (lavender-grey on a purple look), roads darker than it by >= 3:1, dark
 *    theme labels on light halos (>= 7:1)
 *  - the route is the look's accent on a casing (white at night, the look's dark by day); the car arrow is the accent
 */
data class MapPalette(
    val night: Boolean,
    val background: Int,
    val land: Int,
    /** Built-up / institutional areas (hospital, school, industry): a step off the land. */
    val landAlt: Int,
    val park: Int,
    val sand: Int,
    val ice: Int,
    val water: Int,
    /** Rivers and streams (water drawn as lines): a step brighter than water areas by night, so a thin river shows. */
    val waterway: Int,
    val building: Int,
    val casing: Int,
    val roadMinor: Int,
    val roadMajor: Int,
    val roadHighway: Int,
    /** Paths, piers, runways: like minor roads, a little closer to the land. */
    val roadPath: Int,
    val rail: Int,
    val boundary: Int,
    val label: Int,
    val labelSoft: Int,
    val halo: Int,
    val waterLabel: Int,
    val waterHalo: Int,
    val routeLine: Int,
    val routeCasing: Int,
    val puck: Int,
) {
    /** Every colour the recolour may write (the coverage test checks nothing else is left in a style). */
    val all: Set<Int> get() = setOf(background, land, landAlt, park, sand, ice, water, waterway, building, casing, roadMinor, roadMajor,
        roadHighway, roadPath, rail, boundary, label, labelSoft, halo, waterLabel, waterHalo)

    /**
     * The same map for the driver display, where it is seen from the corner of the eye: at night a darker land with streets only a
     * little lighter than it, by day paler streets, no casing that shines, so that the route and the road's name are what stands
     * out. The route by [ROUTE_CONTRAST], names by [LABEL_CONTRAST], the bigger streets still by more than the small ones.
     * [own]: the look's own colour for the route here, where it has one; by day the car's arrow takes it too.
     */
    fun calm(own: Int? = null): MapPalette {
        val black = 0xFF000000.toInt()
        val land = if (night) MapColor.mix(land, black, .38) else land
        fun toward(c: Int, t: Double) = MapColor.mix(land, c, t)
        val minor = if (night) .26 else .3; val major = if (night) .38 else .48
        val route = ensure(own ?: routeLine, land, ROUTE_CONTRAST, lighter = night)
        return copy(
            background = if (night) MapColor.mix(background, black, .38) else background, land = land, landAlt = toward(landAlt, .7),
            park = if (night) MapColor.mix(park, black, .3) else toward(park, .8), sand = toward(sand, .5), ice = toward(ice, .5),
            water = if (night) toward(waterway, .4) else toward(water, .8), waterway = toward(waterway, .6),
            building = toward(building, .3), casing = land,
            roadMinor = toward(roadMinor, minor), roadMajor = toward(roadMajor, major), roadHighway = toward(roadHighway, major + .06),
            roadPath = toward(roadPath, minor * .7), rail = toward(rail, .25), boundary = toward(boundary, .4),
            labelSoft = label, routeLine = route, routeCasing = land, puck = if (night) 0xFFFFFFFF.toInt() else if (own != null) route else puck,
        )
    }

    /**
     * The colour tokens of a Nova look, as ARGB ints (from NovaColors: Deep, Navy, Panel, Ink, Muted, Cyan). [routeNight] and
     * [routeDay]: the look's own route on the driver display, null where it is worked out from the accent.
     */
    data class Tokens(val background: Int, val surface: Int, val panel: Int, val ink: Int, val muted: Int, val accent: Int, val routeNight: Int? = null, val routeDay: Int? = null)

    companion object {
        const val ROAD_CONTRAST = 3.0
        const val LABEL_CONTRAST = 7.0
        /** The route on the driver display's quiet map ([calm]). */
        const val ROUTE_CONTRAST = 4.5
        private const val BLUE = 250.0
        private const val GREEN = 145.0
        private const val SAND = 85.0
        /** How far water bends toward the look's hue (0: plain blue, 1: the look's hue). */
        private const val BEND = 0.35
        /** Parks and sand bend less: halfway round the hue circle from green to purple is cyan, not a park colour. */
        private const val BEND_LAND = 0.12

        /** The quiet map of the driver display ([calm]) in the look of [t]. */
        fun forDriver(t: Tokens, night: Boolean): MapPalette = from(t, night).calm(if (night) t.routeNight else t.routeDay)

        fun from(t: Tokens, night: Boolean): MapPalette {
            // the look's hue: its surfaces' (Panel, else Navy); a near-grey look (Midnight, Graphite) takes the accent's
            // hue at a whisper of chroma, so the map still feels like that look
            val panel = MapColor.toLch(MapColor.opaque(t.panel))
            val surf = MapColor.toLch(MapColor.opaque(t.surface))
            val acc = MapColor.toLch(MapColor.opaque(t.accent))
            val muted = MapColor.toLch(MapColor.opaque(t.muted))
            val src = if (panel.c >= 0.012) panel else if (surf.c >= 0.012) surf else null
            val hue = src?.h ?: acc.h
            val chroma = (src?.c ?: 0.008).coerceIn(0.008, 0.07)
            val waterHue = bend(BLUE, hue, BEND)
            val greenHue = bend(GREEN, hue, BEND_LAND)
            val sandHue = bend(SAND, hue, BEND_LAND)
            val accent = MapColor.opaque(t.accent)
            fun c(l: Double, ch: Double, h: Double = hue) = MapColor.lch(l, ch, h)
            return if (night) {
                val land = c(0.27, chroma * 0.85)
                val minor = ensure(c(0.62, chroma * 0.55), land, ROAD_CONTRAST + 0.2, lighter = true)
                val halo = c(0.15, chroma * 0.8)
                val label = ensure(MapColor.opaque(t.ink).let { if (MapColor.toLch(it).l < 0.92) c(0.96, chroma * 0.25) else it }, halo, LABEL_CONTRAST + 1, lighter = true)
                val water = c(0.19, 0.045, waterHue)
                val waterHalo = c(0.13, 0.035, waterHue)
                MapPalette(
                    night = true,
                    background = c(0.24, chroma * 0.8),
                    land = land,
                    landAlt = c(0.295, chroma * 0.75),
                    park = c(0.29, 0.042, greenHue),
                    sand = c(0.31, 0.03, sandHue),
                    ice = c(0.36, 0.02, waterHue),
                    water = water,
                    waterway = c(0.36, 0.07, waterHue),
                    building = c(0.345, chroma * 0.9),
                    casing = c(0.17, chroma * 0.8),
                    roadMinor = minor,
                    roadMajor = ensure(c(0.76, chroma * 0.6), land, ROAD_CONTRAST + 1.5, lighter = true),
                    roadHighway = ensure(c(0.86, minOf(muted.c, 0.075), muted.h), land, ROAD_CONTRAST + 3, lighter = true),
                    roadPath = ensure(c(0.52, chroma * 0.5), land, 2.2, lighter = true),
                    rail = c(0.5, chroma * 0.4),
                    boundary = c(0.66, minOf(muted.c, 0.06), muted.h),
                    label = label,
                    labelSoft = ensure(c(0.86, chroma * 0.4), halo, LABEL_CONTRAST + 0.5, lighter = true),
                    halo = halo,
                    waterLabel = ensure(c(0.84, 0.06, waterHue), waterHalo, LABEL_CONTRAST + 0.5, lighter = true),
                    waterHalo = waterHalo,
                    routeLine = accent,
                    routeCasing = 0xFFFFFFFF.toInt(),
                    puck = accent,
                )
            } else {
                val land = c(0.955, minOf(chroma * 0.4, 0.022))
                val minor = ensure(c(0.6, chroma * 0.5), land, ROAD_CONTRAST + 0.2, lighter = false)
                val halo = c(0.99, minOf(chroma * 0.15, 0.008))
                val label = ensure(c(0.25, minOf(chroma * 0.9, 0.06)), halo, LABEL_CONTRAST + 2, lighter = false)
                val waterHalo = c(0.86, 0.05, waterHue)
                MapPalette(
                    night = false,
                    background = c(0.925, minOf(chroma * 0.45, 0.025)),
                    land = land,
                    landAlt = c(0.935, minOf(chroma * 0.45, 0.025)),
                    park = c(0.905, 0.05, greenHue),
                    sand = c(0.935, 0.035, sandHue),
                    ice = c(0.975, 0.01, waterHue),
                    water = c(0.82, 0.065, waterHue),
                    waterway = c(0.76, 0.08, waterHue),
                    building = c(0.895, minOf(chroma * 0.5, 0.028)),
                    casing = c(0.995, 0.004),
                    roadMinor = minor,
                    roadMajor = ensure(c(0.5, minOf(chroma * 1.0, 0.07)), land, ROAD_CONTRAST + 1.5, lighter = false),
                    roadHighway = ensure(c(0.42, minOf(maxOf(chroma * 1.4, 0.06), 0.11)), land, ROAD_CONTRAST + 3, lighter = false),
                    roadPath = ensure(c(0.7, chroma * 0.4), land, 2.0, lighter = false),
                    rail = c(0.62, chroma * 0.3),
                    boundary = c(0.55, minOf(muted.c * 1.5, 0.08), muted.h),
                    label = label,
                    labelSoft = ensure(c(0.38, minOf(chroma * 0.8, 0.05)), halo, LABEL_CONTRAST + 0.5, lighter = false),
                    halo = halo,
                    waterLabel = ensure(c(0.38, 0.08, waterHue), waterHalo, LABEL_CONTRAST - 1.5, lighter = false),
                    waterHalo = waterHalo,
                    routeLine = accent,
                    routeCasing = c(0.2, chroma * 0.9),
                    puck = accent,
                )
            }
        }

        /**
         * [base] bent toward the look's [hue] by up to [t], less the further apart they are (none from 150 degrees): a
         * purple look gives a violet-blue water, a warm one leaves water plain blue rather than bending it to purple.
         */
        fun bend(base: Double, hue: Double, t: Double): Double =
            MapColor.blendHue(base, hue, t * maxOf(0.0, 1.0 - MapColor.hueDistance(base, hue) / 150.0))

        /** [fg], made lighter (or darker) in steps until it contrasts with [bg] by [ratio]. */
        fun ensure(fg: Int, bg: Int, ratio: Double, lighter: Boolean): Int {
            var x = MapColor.toLch(fg)
            var out = fg
            var n = 0
            while (MapColor.contrast(out, bg) < ratio && n++ < 60) {
                x = Lch((x.l + if (lighter) 0.01 else -0.01).coerceIn(0.0, 1.0), x.c, x.h)
                out = MapColor.fromLch(x)
                if (x.l <= 0.0 || x.l >= 1.0) break
            }
            return out
        }
    }
}
