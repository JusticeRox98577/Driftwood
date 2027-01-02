package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Settings' start page: one row for each category, which opens on a page of its own. OV Oops has none: its nine names
 * always stand beside the open page (StockName, ui/StockSettings.kt). Which page is open is one saved word, the title of the
 * first section on it (null: the start page), so that it stays the same page when another look is chosen on it.
 */

/** The pages of Settings in every look but OV Oops, and which section is on which, in the order they stand there. SettingsStartTest fails when a section isn't on exactly one. */
enum class SettingsCategory(val label: String, val icon: NovaIcon, vararg val groups: String) {
    LOOK("Look, screen and sound", NovaIcon.LOOK, "Theme", "Language", "Roof", "Motion effects", "Screen sleep time", "Road view", "Media", "Sound"),
    DOCK("Dock and car buttons", NovaIcon.DOCK, "Car buttons", "Quick settings", "Driving side", "Steering wheel", "Dock position", "Dock tabs", "Dock shortcuts"),
    CLIMATE("Climate and comfort", NovaIcon.SEAT, "Automatic heated seats", "Camping mode"),
    DRIVING("Driving and start-up", NovaIcon.WHEEL, "Screen", "Driftwood while driving", "Driver warnings", "Regenerative braking", "Turn signal camera", "Start with the car",
        "Close background apps", "Fisker's launcher"),
    NAVIGATION("Navigation and charging", NovaIcon.ROUTE_CHARGE, "Map", "Driver display", "Charging", "ABRP live data", "Trips", "Chargers", "Route planner"),
    VOICE("Voice and copilot", NovaIcon.VOICE, "Voice", "Copilot"),
    DRIVERS("Drivers", NovaIcon.PERSON, "Profiles"),
    CAR("Car and connections", NovaIcon.CAR_SIGNAL, "Demo", "Driftwood link", "This Driftwood", "Car data", "Fault code descriptions", "Tires", "Show on the car's screen",
        "Wi-Fi", "Car's internet", "Phone", "12 V battery", "Car health", "Tell me what's open", "Dashcam (test)"),
    UPDATES("Updates and about", NovaIcon.UPDATE, "Updates", "About", "Developer tools");

    companion object {
        /** Pure: the page a section is on (one nobody listed yet: with the car, so it is never lost). */
        fun of(group: String): SettingsCategory = entries.firstOrNull { c -> c.groups.any { it.equals(group, ignoreCase = true) } } ?: CAR

        /** Pure: the open page's word for a link to a section: the first section there, as a tap on its row has it. */
        fun asked(r: SettingsFocus.Request): String = of(r.outer ?: r.group).groups.first()

        /** Pure: the pages with something on them [here]. */
        fun listed(here: SettingsHere): List<SettingsCategory> {
            val there = SettingsIndex.entries.filter { it.row == null && it.outer == null && !it.dev && it.page == null && it.offered(here) }.mapTo(HashSet()) { of(it.section) }
            return entries.filter { it in there }
        }
    }
}

/** The page of Settings being drawn: a [Group] of another one isn't built. Null in OV Oops, on Developer tools and outside Settings. */
internal val LocalSettingsCategory = staticCompositionLocalOf<SettingsCategory?> { null }

/** One row of the start page: a picture and a name. */
internal class StartRow(val icon: NovaIcon, val title: String, val onClick: () -> Unit)

/** The rows: one card, on a wide screen two, read down the first one and then the second. */
@Composable
internal fun SettingsStart(rows: List<StartRow>) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val two = maxWidth >= 1400.dp
    val small = maxWidth < 900.dp
    Row(Modifier.padding(top = if (small) 6.dp else 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (part in if (two) rows.chunked((rows.size + 1) / 2) else listOf(rows)) Column(Modifier.weight(1f).glass(rounded(22.dp), CardFill)) {
            part.forEachIndexed { i, r ->
                if (i > 0) Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(1.dp).background(NovaColors.Edge))
                Row(Modifier.fillMaxWidth().press(onClick = r.onClick).height(if (small) 72.dp else 124.dp).padding(horizontal = if (small) 16.dp else 26.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (small) 16.dp else 28.dp)) {
                    Box(Modifier.size(if (small) 48.dp else 80.dp).background(NovaColors.CyanSoft, rounded(if (small) 16.dp else 26.dp)), contentAlignment = Alignment.Center) {
                        Icon(r.icon, NovaColors.Cyan, if (small) 26.dp else 42.dp)
                    }
                    Text(r.title, Modifier.weight(1f), fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = if (small) 20.sp else 30.sp, color = NovaColors.Ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(NovaIcon.CHEVRON_RIGHT, NovaColors.Cyan, if (small) 20.dp else 30.dp, Modifier.asRead())
                }
            }
        }
    }
}

/**
 * The way into the search, the same on every page of Settings in every look: a field at the page's top, as wide as the page,
 * where the open search has its own ([SearchPane]). A page scrolls under its lower edge, never behind it.
 */
@Composable
internal fun SettingsSearchField(modifier: Modifier = Modifier, small: Boolean = false, onClick: () -> Unit) {
    val stock = Stock.on
    val c = Stock.colours
    val tap = if (stock) Modifier.stockTap(onClick = onClick).background(c.ground, RoundedCornerShape(35.dp)) else Modifier.press(onClick = onClick).background(NovaColors.CyanSoft, rounded(20.dp)).edge(1.dp, NovaColors.Cyan, rounded(20.dp))
    Row(modifier.fillMaxWidth().then(tap).height(if (small) 50.dp else 70.dp).padding(horizontal = if (small) 18.dp else 26.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (small) 12.dp else 18.dp)) {
        Icon(NovaIcon.SEARCH, if (stock) c.ink else NovaColors.Cyan, if (small) 24.dp else 32.dp)
        Text("Search settings", color = if (stock) c.ink else NovaColors.Ink, fontFamily = Body, fontSize = if (small) StockType.Small else StockType.Body, maxLines = 1)
    }
}
