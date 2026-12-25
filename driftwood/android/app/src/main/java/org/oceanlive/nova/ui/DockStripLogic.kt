package org.oceanlive.nova.ui

/*
 * The dock's climate strip (the foot of the landscape dock, the end of the portrait bar): the pure parts, tested
 * without Android. On the car the same shortcuts are on the climate display strip's second page (icc/ClimatePages.kt),
 * and the dock's strip is off unless the owner turns it on. Two pages: Climate (Fisker's climate screen, AUTO, defrost; the cabin temperature − / + again once
 * Driftwood Harbor can send it) and Shortcuts, chosen by the owner from one catalog ([ShortcutId]) that the quick
 * settings sheet shares ([ShortcutId.qsTile]). The strip itself is ui/DockStrip.kt.
 */

/**
 * Every shortcut the owner can put on the strip's second page. [key] is what is saved (never rename it), [label] the
 * plain name in the picker and for TalkBack, [short] the word on a small dock button. [fisker]: it taps through
 * Fisker's screens with the Driftwood back button, so it works in Park only. [qsTile]: the quick settings tile that
 * does the same thing (the sheet's own action is used, not a copy of it).
 */
enum class ShortcutId(val key: String, val label: String, val short: String, val fisker: Boolean = false, val qsTile: QsTileId? = null) {
    CLIMATE_AUTO("auto", "Climate AUTO", "AUTO", fisker = true),
    FIPILOT("fipilot", "FiPilot speed warning", "Speed", fisker = true),
    DRIVER_DISPLAY("driver_display", "Driver display directions", "Directions", qsTile = QsTileId.DRIVER_DISPLAY),
    LOOK("look", "Day or night", "Day/night", qsTile = QsTileId.LOOK),
    DND("dnd", "Do not disturb", "Quiet", qsTile = QsTileId.DND),
    DASHCAM("dashcam", "Dashcam", "Dashcam"),
    FISKER("fisker", "Fisker's screen", "Fisker"),
    /** Fisker's own surround view (the camera button on its home screen, tapped by Driftwood: icc/FiskerCameraTap.kt). */
    SURROUND_VIEW("surround_view", "Surround view", "Surround", fisker = true),
    /** Fisker's own 3D car view (the circular arrows button under the camera one). */
    VIEW_3D("view_3d", "3D view", "3D", fisker = true),
    /** Driftwood's own Cameras page on that side at once (icc/LiveCamera.kt): any gear but reverse, at parking speed. */
    LEFT_CAMERA("left_camera", "Left camera", "Left"),
    RIGHT_CAMERA("right_camera", "Right camera", "Right"),
    /** The same page, on the side used last. */
    CAMERAS("cameras", "Cameras", "Cameras"),
    SETTINGS("settings", "Driftwood Settings", "Settings", qsTile = QsTileId.SETTINGS),
    APP("app", "A favourite app", "App");

    companion object {
        fun ofKey(k: String): ShortcutId? = entries.firstOrNull { it.key == k }
    }
}

/** One shortcut on the strip: [pkg] is the app for [ShortcutId.APP] (null for the rest). */
data class Shortcut(val id: ShortcutId, val pkg: String? = null) {
    /** As saved: "fipilot", or "app:com.example" for an app. */
    val code: String get() = if (id == ShortcutId.APP) "${id.key}:${pkg.orEmpty()}" else id.key
}

/** What this screen offers (a null-free view of the platform, for [DockShortcuts.available]). */
data class ShortcutPlace(
    /** Fisker's app is here (the Ocean's center screen). */
    val fisker: Boolean,
    /** Developer options on: the dashcam (a test feature) may be offered. */
    val devMode: Boolean = false,
    /** The Ocean's own screen, with or without Fisker's app. */
    val car: Boolean = fisker,
)

/** Pure: whether Fisker's app is on this screen for the dock's Fisker-only shortcuts and climate routing. */
object FiskerPlace {
    /**
     * The Ocean's own screen ([icc], not Driftwood hardware) with Fisker's app there: not when its launcher is known
     * hidden, uninstalled or disabled ([launcher]), nor when it has no launch entry ([openable] false). Unknown or not read yet
     * counts as there, as before.
     */
    fun here(icc: Boolean, hardware: Boolean, launcher: org.oceanlive.nova.icc.FiskerLauncher.State?, openable: Boolean?): Boolean =
        icc && !hardware && openable != false &&
            launcher != org.oceanlive.nova.icc.FiskerLauncher.State.REMOVED && launcher != org.oceanlive.nova.icc.FiskerLauncher.State.UNINSTALLED &&
            launcher != org.oceanlive.nova.icc.FiskerLauncher.State.DISABLED
}

object DockShortcuts {
    /** The preference ("nova" preferences) that holds the owner's choice, in order. */
    const val KEY = "dockShortcuts"
    /** The most a page can show: the dock fits 3 on the car, 4 on taller screens. */
    const val MAX = 4

    /** Pure: the catalog on this screen, in the picker's order. */
    fun available(p: ShortcutPlace): List<ShortcutId> = ShortcutId.entries.filter { id ->
        when (id) {
            ShortcutId.CLIMATE_AUTO, ShortcutId.FIPILOT, ShortcutId.DRIVER_DISPLAY, ShortcutId.FISKER,
            ShortcutId.SURROUND_VIEW, ShortcutId.VIEW_3D -> p.fisker
            ShortcutId.DASHCAM -> p.fisker && p.devMode
            ShortcutId.LEFT_CAMERA, ShortcutId.RIGHT_CAMERA, ShortcutId.CAMERAS -> p.car
            ShortcutId.LOOK, ShortcutId.DND, ShortcutId.SETTINGS, ShortcutId.APP -> true
        }
    }

    /** Pure: the shortcuts before the owner chooses (AUTO is on the Climate page already, so it isn't repeated). */
    fun defaults(p: ShortcutPlace): List<Shortcut> =
        (if (p.fisker) listOf(ShortcutId.FIPILOT, ShortcutId.DRIVER_DISPLAY, ShortcutId.LOOK, ShortcutId.SETTINGS)
         else listOf(ShortcutId.LOOK, ShortcutId.DND, ShortcutId.SETTINGS))
            .filter { it in available(p) }.map { Shortcut(it) }

    /** Pure: the saved text for [list] (at most [MAX], no repeats). */
    fun encode(list: List<Shortcut>): String = clean(list).joinToString(",") { it.code }

    /**
     * Pure: the owner's shortcuts from the saved text [s]; null (never chosen) gives [defaults]. Unknown or broken
     * entries, apps without a package, repeats and anything past [MAX] are dropped; an empty text is an empty page.
     * Shortcuts this screen doesn't offer now (the dashcam with Developer options off) are left out, not forgotten:
     * a save goes through [merge], which keeps them.
     */
    fun parse(s: String?, p: ShortcutPlace): List<Shortcut> {
        if (s == null) return defaults(p)
        val offered = available(p)
        return clean(s.split(',').mapNotNull { decode(it.trim()) }).filter { it.id in offered }
    }

    /** Pure: one saved entry back ("app:com.example", "look"), or null. */
    fun decode(code: String): Shortcut? {
        if (code.isEmpty()) return null
        val key = code.substringBefore(':')
        val id = ShortcutId.ofKey(key) ?: return null
        if (id != ShortcutId.APP) return if (code.contains(':')) null else Shortcut(id)
        val pkg = code.substringAfter(':', "").trim()
        return if (pkg.isEmpty() || !PKG.matches(pkg)) null else Shortcut(id, pkg)
    }

    private val PKG = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")

    private fun clean(list: List<Shortcut>): List<Shortcut> =
        list.filter { it.id != ShortcutId.APP || !it.pkg.isNullOrBlank() }.distinctBy { it.code }.take(MAX)

    /**
     * Pure: what to save when the owner changed the shortcuts this screen shows to [chosen]: [chosen], then the saved
     * ones ([stored]) this screen doesn't offer now (the dashcam with Developer options off), so they come back when
     * it does. The owner's [chosen] ones come first: a hidden one is kept only while there is room ([MAX]).
     */
    fun merge(stored: String?, chosen: List<Shortcut>, p: ShortcutPlace): List<Shortcut> {
        if (stored == null) return clean(chosen)
        val offered = available(p)
        val hidden = stored.split(',').mapNotNull { decode(it.trim()) }.filter { it.id !in offered }
        return clean(chosen + hidden)
    }

    /** Pure: [list] with [s] added at the end, if there's room and it isn't there already (never taken out). */
    fun add(list: List<Shortcut>, s: Shortcut): List<Shortcut> =
        if (list.any { it.code == s.code } || list.size >= MAX) list else list + s

    /** Pure: [list] with [s] added at the end (if there's room and it isn't there) or taken out. */
    fun toggle(list: List<Shortcut>, s: Shortcut): List<Shortcut> =
        if (list.any { it.code == s.code }) list.filterNot { it.code == s.code }
        else if (list.size >= MAX) list else list + s

    /** Pure: [list] with the shortcut at [index] moved one place [up] (towards the start) or down. */
    fun move(list: List<Shortcut>, index: Int, up: Boolean): List<Shortcut> {
        val to = if (up) index - 1 else index + 1
        if (index !in list.indices || to !in list.indices) return list
        return list.toMutableList().apply { add(to, removeAt(index)) }
    }

    /** Pure: what a page with room for [slots] buttons shows of the owner's [list]. */
    fun shown(list: List<Shortcut>, slots: Int): List<Shortcut> = list.take(slots.coerceIn(0, MAX))
}

/** What a tap on a strip button does, decided before anything touches Fisker's app. */
enum class StripGate {
    /** Go ahead. */
    RUN,
    /** It taps through Fisker's screens and the car isn't known to be in Park: shown as "Park only", does nothing. */
    PARK_ONLY,
}

object StripRules {
    /**
     * Pure: a shortcut that taps through Fisker's screens ([ShortcutId.fisker]) runs only with gear P known; an
     * unknown gear is not Park. Everything else works any time (the app shortcut follows Driving.mayOpen: video, games and browsers only in Park).
     */
    fun gate(id: ShortcutId, parked: Boolean): StripGate = if (id.fisker && !parked) StripGate.PARK_ONLY else StripGate.RUN

    /** Pure: a shortcut that brings Fisker's screen to the front. */
    fun opensFisker(id: ShortcutId): Boolean = id.fisker || id == ShortcutId.FISKER

    /** What the Climate page's AUTO button does. */
    enum class Auto { PARK_ONLY, TEACH, RUN }

    /** Pure: AUTO presses Fisker's AUTO only in Park, and only once the owner taught Driftwood to read it. */
    fun auto(parked: Boolean, learned: Boolean): Auto = when {
        !parked -> Auto.PARK_ONLY
        !learned -> Auto.TEACH
        else -> Auto.RUN
    }

    /** How the Climate and Defrost buttons bring up Fisker's climate screen. */
    enum class ClimateOpen {
        /** In Park: Fisker's app opens and Driftwood taps its Climate button (one tap, nothing else). */
        TAP_MENU,
        /** Not in Park: Fisker's app opens and the driver taps Climate; Driftwood taps nothing in Fisker's app. */
        APP_ONLY,
        /** No Fisker app on this screen: Driftwood's own Climate page. */
        DRIFTWOOD,
    }

    fun climateOpen(fisker: Boolean, parked: Boolean): ClimateOpen = when {
        !fisker -> ClimateOpen.DRIFTWOOD
        parked -> ClimateOpen.TAP_MENU
        else -> ClimateOpen.APP_ONLY
    }

    /** Pure: a long press opens the shortcut picker in Park only (Settings has it any time). */
    fun mayCustomise(parked: Boolean): Boolean = parked

    /** Where a long press on the strip chooses the shortcuts. */
    enum class Customise {
        /** The picker over the dock (Driftwood's own window). */
        PICKER,
        /** Settings, Dock shortcuts: the floating Driftwood window can't show a dialog (no activity behind it). */
        SETTINGS,
        /** Not in Park: nothing, a note says where to change them. */
        PARK_ONLY,
    }

    /** Pure: [dialogs] is false in the floating Driftwood window (an overlay, where a dialog window can't open). */
    fun customise(parked: Boolean, dialogs: Boolean): Customise = when {
        !mayCustomise(parked) -> Customise.PARK_ONLY
        dialogs -> Customise.PICKER
        else -> Customise.SETTINGS
    }

    /** The Climate page's buttons. */
    enum class ClimateButton { CLIMATE, AUTO, DEFROST }

    /**
     * Pure: the Climate page's buttons for a page of [slots]. With Fisker's app (the ICC): Climate, AUTO, Defrost,
     * as many as fit (Defrost is also on Fisker's climate screen that Climate opens). Without it (an AI box, a
     * phone): only Climate, Driftwood's own Climate page; AUTO and defrost there need Fisker's app.
     */
    fun climatePage(fisker: Boolean, slots: Int): List<ClimateButton> =
        (if (fisker) listOf(ClimateButton.CLIMATE, ClimateButton.AUTO, ClimateButton.DEFROST) else listOf(ClimateButton.CLIMATE))
            .take(slots.coerceAtLeast(1))
}

/**
 * The landscape dock's sizes for a height in dp: [key] (each space's key), [gap] between keys, [icon] size, the
 * Driftwood [logo] on top, and [slots]: how many 56 dp buttons each page of the climate strip at the foot shows. The
 * strip is [STRIP_PAD] of padding, a 56 dp page switch (the page's name and dots; tap it or swipe the strip), then
 * [slots] buttons of 56 dp, [STRIP_GAP] apart. The keys share what is left, never under 56 dp.
 */
internal data class RailSizes(val key: Float, val gap: Float, val icon: Float, val logo: Boolean, val slots: Int) {
    /** The strip's height in dp (none when the dock shows no strip: [slots] 0). */
    val foot: Float get() = if (slots == 0) 0f else foot(slots)
    /** The labels on top of the page switch fit (taller docks). */
    val tall: Boolean get() = gap >= 10f

    companion object {
        /** The logo (44 dp) and the space under it (14 dp). */
        const val LOGO = 58f
        const val BUTTON = 56f
        const val SWITCH = 56f
        const val STRIP_GAP = 4f
        const val STRIP_PAD = 8f
        const val MIN_KEY = 56f
        /** The cabin temperature's − number + stack (Driftwood Harbor), which needs a page of at least 3 slots. */
        const val TEMP = 150f

        /** Pure: the strip's height with [slots] buttons a page. */
        fun foot(slots: Int): Float = STRIP_PAD + SWITCH + slots * (BUTTON + STRIP_GAP)

        /** Pure: the room a page has for its buttons (the temperature stack needs [TEMP]). */
        fun pageRoom(slots: Int): Float = slots * (BUTTON + STRIP_GAP) - STRIP_GAP

        /** Above the keys: the logo's padding and the logo, or just the padding. */
        fun top(logo: Boolean): Float = if (logo) 36f + LOGO else 16f

        /**
         * Pure: the sizes for a dock [height] dp tall with [spaces] keys. [strip] false: no climate strip at the foot
         * (Settings, Dock shortcuts; off by default on the car while the climate display strip is on): [slots] 0, the
         * keys share the room.
         */
        fun of(height: Float, spaces: Int, strip: Boolean = true): RailSizes {
            val n = spaces.coerceAtLeast(1)
            val (gap, icon, maxKey) = when {
                height >= 780f -> Triple(10f, 30f, 84f)
                height >= 600f -> Triple(8f, 28f, 72f)
                else -> Triple(6f, 24f, 64f)
            }
            if (!strip) {
                fun bare(logo: Boolean) = (height - top(logo) - gap * (n - 1)) / n
                val logo = height >= 600f && bare(true) >= MIN_KEY
                return RailSizes(bare(logo).coerceIn(MIN_KEY, maxKey), gap, icon, logo, 0)
            }
            fun keyFor(logo: Boolean, slots: Int) = (height - top(logo) - foot(slots) - gap * (n - 1)) / n
            // the choices in order: a 4th shortcut only with roomy keys; 3 (the Climate page whole) before the logo;
            // fewer only on very short screens
            val logoOk = height >= 600f
            val tries = buildList {
                if (logoOk) { add(Triple(true, 4, 72f)); add(Triple(true, 3, MIN_KEY)) }
                add(Triple(false, 3, MIN_KEY))
                add(Triple(false, 2, MIN_KEY))
            }
            for ((logo, slots, need) in tries) {
                val k = keyFor(logo, slots)
                if (k >= need) return RailSizes(k.coerceAtMost(maxKey), gap, icon, logo, slots)
            }
            return RailSizes(keyFor(false, 1).coerceIn(MIN_KEY, maxKey), gap, icon, false, 1)
        }
    }
}

/**
 * The portrait bar's climate strip: a 56 dp page switch then [slots] buttons [button] dp wide, beside the space keys.
 * [width] is the bar's inside width (less its padding).
 */
internal data class BarSizes(val slots: Int, val button: Float) {
    /** The strip's width in dp (none when the bar shows no strip: [slots] 0). */
    val strip: Float get() = if (slots == 0) 0f else strip(slots, button)

    companion object {
        const val SWITCH = 56f
        const val GAP = 4f
        const val PAD = 8f
        /** The space keys' gap in the bar. */
        const val KEY_GAP = 8f
        const val MIN_KEY = 56f

        fun strip(slots: Int, button: Float): Float = PAD + SWITCH + slots * (button + GAP)

        /** Pure: the most buttons (3 at least where it fits, a 4th only with keys of 64 dp or more). */
        fun of(width: Float, spaces: Int, strip: Boolean = true): BarSizes {
            if (!strip) return BarSizes(0, 0f)
            val n = spaces.coerceAtLeast(1)
            fun key(slots: Int, button: Float) = (width - strip(slots, button) - KEY_GAP * n) / n
            for ((slots, button, need) in listOf(Triple(4, 68f, 64f), Triple(3, 68f, MIN_KEY), Triple(3, 56f, MIN_KEY), Triple(2, 56f, MIN_KEY))) {
                if (key(slots, button) >= need) return BarSizes(slots, button)
            }
            return BarSizes(1, 56f)
        }
    }
}
