package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.FiskerClimateOpen

/** The dock's climate strip: the shortcut catalog, saving and reading the owner's choice, Park-only rules and sizes. */
class DockStripLogicTest {
    private val car = ShortcutPlace(fisker = true)
    private val carDev = ShortcutPlace(fisker = true, devMode = true)
    private val box = ShortcutPlace(fisker = false)

    @Test fun catalogFollowsTheScreen() {
        val onCar = DockShortcuts.available(car)
        assertTrue(ShortcutId.CLIMATE_AUTO in onCar && ShortcutId.FIPILOT in onCar && ShortcutId.FISKER in onCar)
        assertFalse(ShortcutId.DASHCAM in onCar)                          // a test feature: Developer options only
        assertTrue(ShortcutId.DASHCAM in DockShortcuts.available(carDev))
        // away from the Ocean's screen nothing that needs Fisker's app is offered
        val off = DockShortcuts.available(box)
        assertTrue(off.none { it.fisker || it == ShortcutId.FISKER || it == ShortcutId.DRIVER_DISPLAY })
        assertTrue(ShortcutId.LOOK in off && ShortcutId.SETTINGS in off && ShortcutId.APP in off)
    }

    @Test fun fiskerCameraViewsOnTheOceanOnlyAndParkOnly() {
        assertTrue(ShortcutId.SURROUND_VIEW in DockShortcuts.available(car) && ShortcutId.VIEW_3D in DockShortcuts.available(car))
        assertFalse(ShortcutId.SURROUND_VIEW in DockShortcuts.available(box) || ShortcutId.VIEW_3D in DockShortcuts.available(box))
        assertEquals(StripGate.PARK_ONLY, StripRules.gate(ShortcutId.SURROUND_VIEW, parked = false))
        assertEquals(StripGate.PARK_ONLY, StripRules.gate(ShortcutId.VIEW_3D, parked = false))
        assertEquals(StripGate.RUN, StripRules.gate(ShortcutId.VIEW_3D, parked = true))
        // saved keys (never renamed)
        assertEquals("surround_view,view_3d", DockShortcuts.encode(listOf(Shortcut(ShortcutId.SURROUND_VIEW), Shortcut(ShortcutId.VIEW_3D))))
        assertEquals(listOf(ShortcutId.SURROUND_VIEW, ShortcutId.VIEW_3D), DockShortcuts.parse("surround_view,view_3d", car).map { it.id })
        assertEquals(emptyList<ShortcutId>(), DockShortcuts.parse("surround_view,view_3d", box).map { it.id })
    }

    @Test fun keysAreUniqueAndQuickSettingsTilesAreShared() {
        assertEquals(ShortcutId.entries.size, ShortcutId.entries.map { it.key }.toSet().size)
        assertEquals(QsTileId.DND, ShortcutId.DND.qsTile)
        assertEquals(QsTileId.LOOK, ShortcutId.LOOK.qsTile)
        assertEquals(QsTileId.DRIVER_DISPLAY, ShortcutId.DRIVER_DISPLAY.qsTile)
        assertEquals(QsTileId.SETTINGS, ShortcutId.SETTINGS.qsTile)
        // only AUTO, FiPilot and the camera views are Park-only Fisker actions
        assertEquals(setOf(ShortcutId.CLIMATE_AUTO, ShortcutId.FIPILOT, ShortcutId.SURROUND_VIEW, ShortcutId.VIEW_3D,
                ShortcutId.LEFT_CAMERA, ShortcutId.RIGHT_CAMERA),
            ShortcutId.entries.filter { it.fisker }.toSet())
    }

    @Test fun defaults() {
        val d = DockShortcuts.defaults(car).map { it.id }
        assertEquals(listOf(ShortcutId.FIPILOT, ShortcutId.DRIVER_DISPLAY, ShortcutId.LOOK, ShortcutId.SETTINGS), d)
        assertFalse(ShortcutId.CLIMATE_AUTO in d)                            // AUTO is on the Climate page already
        assertTrue(DockShortcuts.defaults(box).all { it.id in DockShortcuts.available(box) })
        assertTrue(DockShortcuts.defaults(box).isNotEmpty())
        // never chosen: the defaults
        assertEquals(DockShortcuts.defaults(car), DockShortcuts.parse(null, car))
    }

    @Test fun savesAndReadsBack() {
        val list = listOf(Shortcut(ShortcutId.LOOK), Shortcut(ShortcutId.APP, "com.spotify.music"), Shortcut(ShortcutId.FIPILOT))
        val s = DockShortcuts.encode(list)
        assertEquals("look,app:com.spotify.music,fipilot", s)
        assertEquals(list, DockShortcuts.parse(s, car))
        // an empty page stays empty (the owner took them all off)
        assertEquals(emptyList<Shortcut>(), DockShortcuts.parse("", car))
    }

    @Test fun brokenSavedTextIsCleanedUp() {
        val parsed = DockShortcuts.parse(" look , nonsense,look,app:,app:not a package,settings:x,dnd,fisker,settings,fipilot", car)
        // unknown, broken and repeated entries dropped, and never more than MAX
        assertEquals(listOf(ShortcutId.LOOK, ShortcutId.DND, ShortcutId.FISKER, ShortcutId.SETTINGS), parsed.map { it.id })
        assertEquals(DockShortcuts.MAX, parsed.size)
        assertNull(DockShortcuts.decode("app"))
        assertNull(DockShortcuts.decode("app:"))
        assertNull(DockShortcuts.decode("look:extra"))
        assertEquals(Shortcut(ShortcutId.APP, "com.waze"), DockShortcuts.decode("app:com.waze"))
        // two different apps are two shortcuts; the same app twice is one
        assertEquals(2, DockShortcuts.parse("app:com.waze,app:com.spotify.music,app:com.waze", car).size)
    }

    @Test fun shortcutsThisScreenDoesNotOfferAreLeftOut() {
        // the dashcam with Developer options off, and Fisker's own shortcuts away from the Ocean's screen
        assertEquals(listOf(ShortcutId.LOOK), DockShortcuts.parse("dashcam,look", car).map { it.id })
        assertEquals(listOf(ShortcutId.DASHCAM, ShortcutId.LOOK), DockShortcuts.parse("dashcam,look", carDev).map { it.id })
        assertEquals(listOf(ShortcutId.SETTINGS), DockShortcuts.parse("auto,fipilot,fisker,settings", box).map { it.id })
    }

    @Test fun pickerAddsRemovesAndMoves() {
        var l = emptyList<Shortcut>()
        for (id in listOf(ShortcutId.LOOK, ShortcutId.DND, ShortcutId.SETTINGS, ShortcutId.FISKER, ShortcutId.FIPILOT)) l = DockShortcuts.toggle(l, Shortcut(id))
        assertEquals(listOf(ShortcutId.LOOK, ShortcutId.DND, ShortcutId.SETTINGS, ShortcutId.FISKER), l.map { it.id })   // full at MAX
        l = DockShortcuts.toggle(l, Shortcut(ShortcutId.DND))
        assertEquals(listOf(ShortcutId.LOOK, ShortcutId.SETTINGS, ShortcutId.FISKER), l.map { it.id })
        l = DockShortcuts.move(l, 2, up = true)
        assertEquals(listOf(ShortcutId.LOOK, ShortcutId.FISKER, ShortcutId.SETTINGS), l.map { it.id })
        assertEquals(l, DockShortcuts.move(l, 0, up = true))                  // the first can't go further up
        assertEquals(l, DockShortcuts.move(l, 2, up = false))
        assertEquals(l, DockShortcuts.move(l, 7, up = false))
        assertEquals(2, DockShortcuts.shown(l, 2).size)
        assertEquals(3, DockShortcuts.shown(l, 4).size)
    }

    @Test fun fiskerShortcutsAreParkOnly() {
        // AUTO and FiPilot tap through Fisker's screens: Park only (an unknown gear is not Park)
        assertEquals(StripGate.PARK_ONLY, StripRules.gate(ShortcutId.CLIMATE_AUTO, parked = false))
        assertEquals(StripGate.PARK_ONLY, StripRules.gate(ShortcutId.FIPILOT, parked = false))
        assertEquals(StripGate.RUN, StripRules.gate(ShortcutId.FIPILOT, parked = true))
        // the rest work any time
        for (id in ShortcutId.entries.filter { !it.fisker }) assertEquals(id.name, StripGate.RUN, StripRules.gate(id, parked = false))
    }

    @Test fun autoNeedsParkAndTeaching() {
        assertEquals(StripRules.Auto.PARK_ONLY, StripRules.auto(parked = false, learned = true))
        assertEquals(StripRules.Auto.PARK_ONLY, StripRules.auto(parked = false, learned = false))
        assertEquals(StripRules.Auto.TEACH, StripRules.auto(parked = true, learned = false))
        assertEquals(StripRules.Auto.RUN, StripRules.auto(parked = true, learned = true))
    }

    @Test fun climateOpensWithoutTappingWhileDriving() {
        assertEquals(StripRules.ClimateOpen.TAP_MENU, StripRules.climateOpen(fisker = true, parked = true))
        assertEquals(StripRules.ClimateOpen.APP_ONLY, StripRules.climateOpen(fisker = true, parked = false))
        assertEquals(StripRules.ClimateOpen.DRIFTWOOD, StripRules.climateOpen(fisker = false, parked = true))
        assertTrue(StripRules.mayCustomise(parked = true))
        assertFalse(StripRules.mayCustomise(parked = false))
    }

    @Test fun climateOpenRunTapsOnceInParkOnly() {
        fun step(parked: Boolean = true, front: Boolean = true, panel: Boolean = false, menu: Boolean = true, tapped: Boolean = false, late: Boolean = false) =
            FiskerClimateOpen.step(parked, front, panel, menu, tapped, late)
        assertEquals(FiskerClimateOpen.Step.TAP_MENU, step())
        assertEquals(FiskerClimateOpen.Step.STOP, step(parked = false))          // out of Park: stop, never tap
        assertEquals(FiskerClimateOpen.Step.WAIT, step(tapped = true))           // one tap only
        assertEquals(FiskerClimateOpen.Step.WAIT, step(front = false))           // not Fisker's app in front: wait
        assertEquals(FiskerClimateOpen.Step.DONE, step(panel = true))
        assertEquals(FiskerClimateOpen.Step.STOP, step(menu = false, late = true))
    }

    @Test fun barFitsTheStrip() {
        // the car turned upright (720 dp, less the page's and bar's padding): the whole Climate page
        val car = BarSizes.of(652f, 5)
        assertEquals(3, car.slots)
        for (w in listOf(400f, 480f, 600f, 652f, 800f, 1000f, 1200f)) {
            val z = BarSizes.of(w, 5)
            val key = (w - z.strip - BarSizes.KEY_GAP * 5) / 5
            assertTrue("bar at $w dp: keys of $key dp", key >= 56f || z.slots == 1)
            assertTrue(z.button >= 56f)
            assertTrue(z.slots in 1..DockShortcuts.MAX)
        }
        assertEquals(4, BarSizes.of(1200f, 5).slots)
    }

    @Test fun harborTemperatureFitsTheClimatePage() {
        // once Driftwood Harbor sends the temperature, − number + replaces the Climate page's buttons
        assertTrue(RailSizes.pageRoom(RailSizes.of(690f, 5).slots) >= RailSizes.TEMP)
        assertEquals(RailSizes.foot(3), RailSizes.STRIP_PAD + RailSizes.SWITCH + 3 * (RailSizes.BUTTON + RailSizes.STRIP_GAP), 0.01f)
    }

    @Test fun pickingAnAppAlreadyOnTheDockKeepsIt() {
        val spotify = Shortcut(ShortcutId.APP, "com.spotify.music")
        val l = listOf(Shortcut(ShortcutId.LOOK), spotify)
        assertEquals(l, DockShortcuts.add(l, spotify))
        assertEquals(l + Shortcut(ShortcutId.APP, "com.example.radio"), DockShortcuts.add(l, Shortcut(ShortcutId.APP, "com.example.radio")))
        val full = List(DockShortcuts.MAX) { Shortcut(ShortcutId.APP, "com.example.a$it") }
        assertEquals(full, DockShortcuts.add(full, spotify))
    }

    @Test fun savingKeepsShortcutsThisScreenDoesNotOfferNow() {
        val devOff = ShortcutPlace(fisker = true, devMode = false)
        val stored = "dashcam,fipilot,driver_display"
        val shown = DockShortcuts.parse(stored, devOff)
        assertEquals(listOf(ShortcutId.FIPILOT, ShortcutId.DRIVER_DISPLAY), shown.map { it.id })
        // the owner swaps the two visible ones: the dashcam is still saved, and back once Developer options are on
        val saved = DockShortcuts.encode(DockShortcuts.merge(stored, DockShortcuts.move(shown, 0, up = false), devOff))
        assertEquals("driver_display,fipilot,dashcam", saved)
        assertEquals(listOf(ShortcutId.DRIVER_DISPLAY, ShortcutId.FIPILOT, ShortcutId.DASHCAM),
            DockShortcuts.parse(saved, ShortcutPlace(fisker = true, devMode = true)).map { it.id })
        // the owner's own choice wins when there's no room; never chosen: nothing hidden to keep
        val four = listOf(ShortcutId.FIPILOT, ShortcutId.DRIVER_DISPLAY, ShortcutId.LOOK, ShortcutId.DND).map { Shortcut(it) }
        assertEquals(four, DockShortcuts.merge(stored, four, devOff))
        assertEquals(four, DockShortcuts.merge(null, four, devOff))
    }

    @Test fun theFloatingWindowChoosesShortcutsInSettings() {
        assertEquals(StripRules.Customise.PICKER, StripRules.customise(parked = true, dialogs = true))
        assertEquals(StripRules.Customise.SETTINGS, StripRules.customise(parked = true, dialogs = false))
        assertEquals(StripRules.Customise.PARK_ONLY, StripRules.customise(parked = false, dialogs = true))
        assertEquals(StripRules.Customise.PARK_ONLY, StripRules.customise(parked = false, dialogs = false))
    }

    @Test fun climatePageFitsAndNeedsFiskerForAutoAndDefrost() {
        val c = StripRules.ClimateButton.CLIMATE
        val a = StripRules.ClimateButton.AUTO
        val d = StripRules.ClimateButton.DEFROST
        assertEquals(listOf(c, a, d), StripRules.climatePage(fisker = true, slots = 3))
        assertEquals(listOf(c, a, d), StripRules.climatePage(fisker = true, slots = 4))
        assertEquals(listOf(c, a), StripRules.climatePage(fisker = true, slots = 2))
        assertEquals(listOf(c), StripRules.climatePage(fisker = true, slots = 1))
        // an AI box or a phone: no Fisker app, so no AUTO or defrost button; Climate is Driftwood's own page
        assertEquals(listOf(c), StripRules.climatePage(fisker = false, slots = 3))
        assertEquals(listOf(c), StripRules.climatePage(fisker = false, slots = 0))
    }
}
