package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.CoastPlaySwap

/**
 * The Stock look's menu keys, from the top, in their order. Each opens one plain page; the
 * other tabs of a key are behind that page's "More" (ui/StockMore.kt).
 */
enum class StockKey(val label: String, val pic: StockPic, val tabs: List<Tab>) {
    HOME("Home", StockPic.HOME, listOf(Tab.HOME)),
    NAV("Map", StockPic.NAV, listOf(Tab.NAVIGATE, Tab.ROUTE)),
    MUSIC("Media", StockPic.MUSIC, listOf(Tab.MEDIA, Tab.WATCH)),
    /** Only in a build that has the Phone page (phone/Calls.kt); without it the keys close up. */
    PHONE("Phone", StockPic.PHONE, listOf(Tab.PHONE)),
    /** Doors, windows, tires, health, cameras and the car's data: what the other looks have on their Car page. */
    CAR("Car", StockPic.CAR_FRONT, listOf(Tab.CAR, Tab.STATUS, Tab.ROAD)),
    ENERGY("Energy", StockPic.CAR, listOf(Tab.BATTERY, Tab.CHARGE)),
    /** The divider is above this one. */
    APPS("Apps", StockPic.APPS, listOf(Tab.APPS, Tab.STORE)),
    /** No page of Driftwood's: it opens CoastPlay, where that is installed (ui/CoastPlayKey.kt). */
    COASTPLAY("CoastPlay", StockPic.COASTPLAY, emptyList()),
    CLIMATE("Climate", StockPic.CLIMATE, listOf(Tab.CLIMATE)),
    SETTINGS("Settings", StockPic.SETTINGS, listOf(Tab.SETTINGS)),
}

/** Pure: which keys there are, what each opens, and that every page offered here can be reached. */
object StockMenu {
    private val ABOVE = setOf(StockKey.HOME, StockKey.NAV, StockKey.MUSIC, StockKey.PHONE, StockKey.CAR, StockKey.ENERGY)

    /** The key a [tab] belongs to (every tab is in exactly one): the one that is lit. */
    fun of(tab: Tab): StockKey = StockKey.entries.first { tab in it.tabs }

    /** The keys for the [tabs] offered here (the owner may have hidden some); CoastPlay's only where it is installed. */
    fun keys(tabs: Collection<Tab>, coastPlay: Boolean): List<StockKey> =
        StockKey.entries.filter { k -> if (k == StockKey.COASTPLAY) coastPlay else k.tabs.any { it in tabs } }

    /** Whether the divider line is over [key]: before the first one of the lower group, with something above it. */
    fun dividerOver(key: StockKey, keys: List<StockKey>): Boolean = key !in ABOVE && key == keys.firstOrNull { it !in ABOVE } && keys.any { it in ABOVE }

    /**
     * What a tap on [key] opens: always its plain page, never a page behind its "More" that was open last, so the
     * menu does the same thing every time. Its first tab that is offered; null for CoastPlay's key.
     */
    fun entry(key: StockKey, tabs: Collection<Tab>): Tab? = key.tabs.firstOrNull { it in tabs }

    /**
     * What is behind Home's "More": its own extras ([StockMore]), and every page that no key and no other "More" leads
     * to here. [carPicture]: the car stands over the page, and a tap on it opens Car.
     */
    fun homeExtras(tabs: Collection<Tab>, carPicture: Boolean): List<StockExtra> {
        val own = StockMore.of(Tab.HOME, tabs)
        val reached = reached(tabs, carPicture) + own.filter(::opens).map { it.tab }
        return own + tabs.filter { it !in reached }.map { StockExtra(StockMore.title(it), if (it == Tab.CAR) "Doors, windows, tires and locks" else "Opens the page", it) }
    }

    /** The tabs reached from the menu, the car's picture and the other pages' "More". */
    fun reached(tabs: Collection<Tab>, carPicture: Boolean): Set<Tab> {
        val first = StockKey.entries.mapNotNull { entry(it, tabs) } + listOfNotNull(Tab.CAR.takeIf { carPicture && it in tabs })
        // a page that is itself behind another one has no "More" of its own
        return first.toSet() + first.filter { it != Tab.HOME && StockMore.behind(it, tabs) == null }.flatMap { p -> StockMore.of(p, tabs).filter(::opens).map { it.tab } }
    }

    /** Whether an extra opens its tab: the cameras and the files from the phone have a screen of their own. */
    private fun opens(e: StockExtra): Boolean = e.page != StockMore.CAMERAS && e.page != StockMore.SEND
}

/**
 * The CoastPlay on this car ([CoastPlaySwap]); null: none, or not looked yet. Asked off the main thread, and again when an
 * app was installed or removed: the menu's key comes and goes with it.
 */
@Composable
internal fun rememberCoastPlay(): String? {
    if (LocalInspectionMode.current) return coastPlaySeen
    val context = LocalContext.current
    var apps by remember { mutableIntStateOf(0) }
    OnAppsChanged { apps++ }
    LaunchedEffect(apps) {
        coastPlaySeen = withContext(Dispatchers.IO) { runCatching { CoastPlaySwap.installed(context.packageManager) }.getOrNull() }
    }
    return coastPlaySeen
}

/**
 * The last answer, so the menu comes up whole (the driving window is made again and again), the same one for all who ask:
 * the menu's key and Settings' button change together. The picture tests set it.
 */
internal var coastPlaySeen: String? by mutableStateOf(null)

/** The menu's column: [keys] with the open one lit. Scrolls only where the screen is too low for them. */
@Composable
internal fun StockMenuColumn(keys: List<StockKey>, open: StockKey, z: StockSizes, modifier: Modifier = Modifier, onKey: (StockKey) -> Unit) {
    val divider = keys.any { StockMenu.dividerOver(it, keys) }
    Column(modifier.then(if (z.scrolls(keys.size, divider)) Modifier.verticalScroll(rememberScrollState()) else Modifier),
        verticalArrangement = if (z.menuCentered) Arrangement.Center else Arrangement.Top, horizontalAlignment = Alignment.CenterHorizontally) {
        for (k in keys) {
            if (StockMenu.dividerOver(k, keys)) Box(Modifier.padding(vertical = z.dividerGap.dp).width(z.dividerW.dp)
                .height(StockSizes.DIVIDER_LINE.dp).background(Stock.colours.divider))
            StockMenuKey(k, k == open, z) { onKey(k) }
        }
    }
}

@Composable
private fun StockMenuKey(k: StockKey, on: Boolean, z: StockSizes, onClick: () -> Unit) {
    // the whole width of the column takes the tap, the lit key is as wide as the stock one
    Box(Modifier.size(maxOf(z.menu.w, z.keyW).dp, z.keyH.dp).stockTap(role = Role.Tab, onClick = onClick)
        .semantics { contentDescription = if (k == StockKey.COASTPLAY) "Open ${k.label}" else k.label; selected = on }, contentAlignment = Alignment.Center) {
        if (on) StockPicture(StockPic.MENU_KEY, z.keyW.dp, z.keyH.dp, on = true)
        // the icons' pictures are as big as a stock key, with air round them: they may reach over a lower one
        val w = (110f * z.icon).dp; val h = (140f * z.icon).dp
        Box(Modifier.requiredSize(w, h)) { StockPicture(k.pic, w, h, on = on) }
    }
}
