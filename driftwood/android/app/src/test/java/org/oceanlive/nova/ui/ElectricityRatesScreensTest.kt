package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.*
import org.junit.Assert.*
import org.oceanlive.nova.Hub
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.car.*
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.icc.ChargeStartStop
import org.oceanlive.nova.icc.OffPeak
import org.oceanlive.nova.icc.OffPeakRunner
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle
import java.io.File
import java.time.LocalDate

/** Pictures of the home plan, its hours, the choice of a utility, and the charge schedule by it: in every look, by day and night. */
class ElectricityRatesScreensTest {
    private fun tall(w: Int, h: Int) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = 128, ydpi = 128, density = Density.create(128))
    @get:Rule val screen = Paparazzi(deviceConfig = tall(953, 1500), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)
    @Before fun parked() { Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(Gear.P, 0, true))) }
    @After fun back() { OffPeakRunner.forgetForTest(); Hub.setState(NovaState()); Lang.loadJson("{}", translated = false); Themes.setForPreview(NovaLooks.Ocean, night = false) }

    private val today = LocalDate.of(2027, 1, 1)
    private val book = File("src/main/assets/${RateBook.FILE}")
    private val all = book.bufferedReader().use(RateBook::utilities)
    private fun plans(u: RateBook.Utility) = book.bufferedReader().use { RateBook.plans(it, u) }
    private val sample = Tariff(listOf(.41, .29, .11), Tariff.hoursOf("aaaaabbbbbaa|c0b360a960b1260/c0b840a960b1260;c0b360c600b840a960b1260/c0b840a960b1260", 3)!!.first,
        Tariff.hoursOf("aaaaabbbbbaa|c0;b0", 3)!!.second, setOf(Holiday.NEW_YEAR, Holiday.CHRISTMAS), true, "Coast Electric Co", "EV time of use", LocalDate.of(2026, 6, 1), LocalDate.of(2026, 7, 1), tiered = true)
    private val looks = NovaLooks.all.flatMap { l -> listOfNotNull(l to true, (l to false).takeIf { l.stock || l.nightPalette != null }) }

    private fun shot(name: String, look: NovaLook, night: Boolean, rates: RatePreview?, content: @Composable () -> Unit) {
        Themes.setForPreview(look, hour = if (night) 20f else 12f, night = night)
        screen.snapshot("rates-$name-${look.name}-${if (night) "night" else "day"}") {
            CompositionLocalProvider(LocalInspectionMode provides true, LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalRatePreview provides rates, LocalPlanPreview provides sample) {
                NovaTheme { Box(Modifier.fillMaxSize()) { Backdrop(); EnergyNumberHost { Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() } } } }
            }
        }
    }
    private fun rates(view: PlanView, home: Tariff = sample, typed: String = "", u: List<RateBook.Utility> = all, now: Tariff? = null): Pair<RatePreview, @Composable () -> Unit> =
        RatePreview(view, typed, u, if (view == PlanView.PLANS) plans(u.first()) else emptyList(), today, now = now) to { RateSettings(ChargeRates(home, .34, .49, ChargeSource.Home)) {} }
    private fun one(name: String, look: NovaLook, night: Boolean, r: Pair<RatePreview, @Composable () -> Unit>) = shot(name, look, night, r.first, r.second)

    @Test fun planInEveryLook() { for ((l, n) in looks) one("plan", l, n, rates(PlanView.PLAN)) }

    @Test fun hoursAndPicker() {
        screen.unsafeUpdateConfig(tall(953, 2400))
        for (l in listOf(NovaLooks.Stock, NovaLooks.Driftwood)) for (n in listOf(true, false)) one("hours", l, n, rates(PlanView.HOURS))
        screen.unsafeUpdateConfig(tall(953, 1500))
        val old = all.filter { it.updated!!.year < 2018 && it.plans > 2 }.take(1)
        for ((l, n) in listOf(NovaLooks.Stock to true, NovaLooks.Driftwood to false)) {
            one("find", l, n, rates(PlanView.UTILITIES, typed = "pow")); one("none", l, n, rates(PlanView.UTILITIES, typed = "qqq"))
            one("plans", l, n, rates(PlanView.PLANS, u = RateBook.find(all, "pge"))); one("plansOld", l, n, rates(PlanView.PLANS, u = old))
            one("old", l, n, rates(PlanView.PLAN, plans(RateBook.find(all, "pge").first()).first { it.tariff.prices.size > 4 }.tariff.copy(updated = LocalDate.of(2015, 1, 1))))
            // picked as it is listed; one whose prices changed since; and one the driver changed, which is offered nothing
            val ev = plans(RateBook.find(all, "sdge").first()).first { it.name.startsWith("EV-TOU-5") }.tariff
            val before = ev.withPrice(0, .6).let { it.copy(listed = it.terms, checked = false, since = LocalDate.of(2026, 6, 1), updated = LocalDate.of(2026, 7, 1)) }
            one("checked", l, n, rates(PlanView.PLAN, ev, now = ev)); one("new", l, n, rates(PlanView.PLAN, before, now = ev)); one("changed", l, n, rates(PlanView.PLAN, before.withPrice(1, .5), now = ev))
            val month = plans(RateBook.find(all, "hawaiian").first { it.checked != null }); one("month", l, n, rates(PlanView.PLAN, month.first { it.tariff.changes != null }.tariff)); one("months", l, n, rates(PlanView.PLANS, u = listOf(RateBook.find(all, "peco").first())))
            one("saturday", l, n, rates(PlanView.HOURS, plans(RateBook.find(all, "seattle").first()).first { it.tariff.workSaturday }.tariff))
            one("own", l, n, rates(PlanView.PLAN, Tariff.simple(.3, .12)))
        }
        screen.unsafeUpdateConfig(tall(640, 1900)); one("narrow", NovaLooks.Stock, true, rates(PlanView.HOURS))
    }

    /** German has the longest words, Arabic runs from the right. */
    @Test fun inOtherLanguages() {
        for (code in listOf("de", "ar")) { Lang.loadJson(File("src/main/assets/lang/$code.json").readText(), code = code); screen.unsafeUpdateConfig(tall(953, 2400)); one("hours-$code", NovaLooks.Stock, true, rates(PlanView.HOURS)); one("saturday-$code", NovaLooks.Stock, true, rates(PlanView.HOURS, sample.copy(workSaturday = true)))
            val ev = plans(RateBook.find(all, "sdge").first()).first { it.name.startsWith("EV-TOU-5") }.tariff; one("new-$code", NovaLooks.Stock, true, rates(PlanView.PLAN, ev.withPrice(0, .6).let { it.copy(listed = it.terms) }, now = ev))
            schedule("-$code", NovaLooks.Stock, true) }
    }

    /** Every picture decodes and shows something, on dark and on light, and fills no more than its place. */
    @Test fun everyUtilityPicture() {
        val c = screen.context; val px = 48; val dots = IntArray(px * px)
        for (u in all.distinctBy { it.number }) for (dark in listOf(true, false)) {
            val icon = UtilityIcons.of(c, u.number); val made = UtilityIcons.make(c, UtilityIcons.Want(u.number, dark, px)).bitmap
            assertEquals(u.name, icon == null, made == null); if (made == null) continue
            assertEquals(u.name, px to px, made.width to made.height); made.getPixels(dots, 0, px, 0, 0, px, px)
            assertTrue("${u.name} $dark", dots.count { it ushr 24 > 127 } > 20)
        }
    }

    /** Marks that vanish on dark or on light, with their edges, and one without a picture; the list of a search; the chosen utility; and a list from the right. */
    @Test fun utilityPictures() {
        val sizes = listOf("memphis", "brunswick", "jacksonville electric", "duquesne", "lake mills", "avista", "detroit edison", "seattle", "eugene", "pacific gas", "southern california edison", "orlando", "austin", "breese", "inland", "seguin", "zeeland")
            .mapNotNull { t -> RateBook.find(all, t).firstOrNull() }
        val day = LocalDate.of(2026, 12, 1); val kept = sizes.map { RateBook.Utility(it.place, it.name, it.plans, day, it.number) }
        val long = all.sortedByDescending { it.name.length }.take(9)
        screen.unsafeUpdateConfig(tall(1080, 1920))
        fun one(name: String, l: NovaLook, n: Boolean, r: Pair<RatePreview, @Composable () -> Unit>) = shot(name, l, n, r.first) { AsRead(r.second) }
        fun set(tag: String) { for ((l, n) in listOf(NovaLooks.Driftwood to true, NovaLooks.Driftwood to false, NovaLooks.Stock to true, NovaLooks.Stock to false, NovaLooks.Ocean to true)) {
            one("icons$tag", l, n, rates(PlanView.UTILITIES, u = kept)); one("icons-search$tag", l, n, rates(PlanView.UTILITIES, typed = "pacific"))
            val u = RateBook.find(all, "sdge").first(); one("icons-plans$tag", l, n, rates(PlanView.PLANS, u = listOf(u)))
            one("icons-chosen$tag", l, n, rates(PlanView.PLAN, plans(u).first().tariff))
        } }
        set("")
        // long names end before the years, also where it is narrow
        screen.unsafeUpdateConfig(tall(480, 1000)); for (n in listOf(true, false)) one("icons-long", NovaLooks.Stock, n, rates(PlanView.UTILITIES, u = long)); screen.unsafeUpdateConfig(tall(1080, 1920))
        one("icons-rest", NovaLooks.Driftwood, true, rates(PlanView.UTILITIES, u = kept.drop(8))); one("icons-rest", NovaLooks.Driftwood, false, rates(PlanView.UTILITIES, u = kept.drop(8)))
        // laid out from the right, as the settings' pages are
        Lang.loadJson(File("src/main/assets/lang/ar.json").readText(), code = "ar"); set("-ar")
    }

    /** A ZIP code typed, one near a state's border, one that isn't there, those near a place (Denver), and the key where the place isn't known. */
    @Test fun utilitiesOfAPlace() {
        val areas = File("src/main/assets/${UtilityAreas.FILE}").inputStream().use(UtilityAreas::read)
        screen.unsafeUpdateConfig(tall(1080, 1920))
        fun set(tag: String) { for ((l, n) in listOf(NovaLooks.Driftwood to true, NovaLooks.Driftwood to false, NovaLooks.Stock to true, NovaLooks.Stock to false)) {
            fun page(name: String, typed: String = "", at: LatLon? = null, note: String? = null) =
                RatePreview(PlanView.UTILITIES, typed, all, today = today, areas = areas, at = at, note = note).let { shot("zip-$name$tag", l, n, it) { AsRead { RateSettings(ChargeRates(sample, .34, .49, ChargeSource.Home)) {} } } }
            page("typed", "60134"); page("houston", "77002"); page("none", "99999"); page("states", "37402"); page("near", at = LatLon(39.74, -104.99)); page("key"); page("refused", note = "Driftwood doesn't have location access.")
        } }
        set("")
        Lang.loadJson(File("src/main/assets/lang/ar.json").readText(), code = "ar"); set("-ar")
    }

    private fun schedule(name: String, l: NovaLook, n: Boolean) {
        val car = ChargeStartStop.State(-1.1, 2, 1, null)
        val own = OffPeak.Want(true, week = listOf(OffPeak.Settings(true, 0, 360), OffPeak.Settings(true, 600, 840)), weekend = listOf(OffPeak.Settings(true, 0, 840)))
        for ((what, w) in listOf("cheapest" to OffPeak.Want(true, cheapest = true), "own" to own)) {
            OffPeakRunner.setForPreview(OffPeak.State(w, OffPeak.Settings(true, 0, 360)))
            shot("schedule-$what$name", l, n, null) { Column(if (Stock.on) Modifier.fillMaxWidth() else tile) { OffPeakControls(car) } }
        }
    }
    @Test fun scheduleInEveryLook() { for ((l, n) in looks) schedule("", l, n) }
}
