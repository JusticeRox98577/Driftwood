package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Settings' start page: one row for each category, which opens on a page of its own. In OV Oops the categories are its nine
 * names (StockName, ui/StockSettings.kt); in every other look they are the ones here. Which page is open is one saved word,
 * the title of the first section on it (null: the start page), so that it stays the same page when another look is chosen on it.
 */

/** The pages of Settings in every look but OV Oops, and which section is on which, in the order they stand there. SettingsStartTest fails when a section isn't on exactly one. */
enum class SettingsCategory(val label: String, val icon: NovaIcon, vararg val groups: String) {
    LOOK("Look, screen and sound", NovaIcon.LOOK, "Theme", "Motion effects", "Screen sleep time", "Road view", "Media", "Sound", "Map"),
    DOCK("Dock and car buttons", NovaIcon.DOCK, "Car buttons", "Quick settings", "Driving side", "Dock position", "Dock tabs", "Dock shortcuts"),
    CLIMATE("Climate and comfort", NovaIcon.SEAT, "Automatic heated seats", "Camping mode"),
    DRIVING("Driving and start-up", NovaIcon.WHEEL, "Screen", "Driftwood while driving", "Driver warnings", "Side camera with the turn signal", "Start with the car",
        "Close apps in the background", "Fisker's launcher"),
    NAVIGATION("Navigation and charging", NovaIcon.ROUTE_CHARGE, "Driver display", "Charging", "ABRP live data", "Trips", "Chargers", "Route planner"),
    VOICE("Voice and copilot", NovaIcon.VOICE, "Voice", "Copilot"),
    DRIVERS("Drivers", NovaIcon.PERSON, "Profiles"),
    CAR("Car and connections", NovaIcon.CAR_SIGNAL, "Demo", "Driftwood link", "This Driftwood", "Car data", "Fault code descriptions", "Tires", "Show on the car's screen",
        "Wi-Fi", "Phone", "12 V battery", "Car health", "Tell me what's open", "Dashcam (test)"),
    UPDATES("Updates and about", NovaIcon.UPDATE, "Updates", "About", "Developer tools");

    companion object {
        /** Pure: the page a section is on (one nobody listed yet: with the car, so it is never lost). */
        fun of(group: String): SettingsCategory = entries.firstOrNull { c -> c.groups.any { it.equals(group, ignoreCase = true) } } ?: CAR

        /** Pure: the open page's word for a link to a section: the first section there, as a tap on its row has it. */
        fun asked(r: SettingsFocus.Request): String = of(r.outer ?: r.group).groups.first()

        /** Pure: the pages with something on them [here], each with its sections there. */
        fun listed(here: SettingsHere): Map<SettingsCategory, List<String>> {
            val sections = SettingsIndex.entries.filter { it.row == null && it.outer == null && !it.dev && it.page == null && it.offered(here) }.map { it.section }
            return entries.associateWith { c -> c.groups.filter { it in sections } }.filterValues { it.isNotEmpty() }
        }
    }
}

/** The page of Settings being drawn: a [Group] of another one isn't built. Null in OV Oops, on Developer tools and outside Settings. */
internal val LocalSettingsCategory = staticCompositionLocalOf<SettingsCategory?> { null }

/** One row of the start page. */
internal class StartRow(val icon: NovaIcon, val title: String, val line: String, val onClick: () -> Unit)

/** Pure: the line that says what a page has: the first of [names] that fit in [most] letters, none of them cut. */
internal fun startLine(names: List<String>, most: Int): String {
    val all = names.joinToString(", ")
    if (all.length <= most) return all
    val end = ", and more"
    var n = names.size - 1
    while (n > 1 && names.take(n).joinToString(", ").length + end.length > most) n--
    return names.take(n).joinToString(", ") + end
}

internal const val DEVELOPER_LINE = "ADB tools, car checks, tests and uploads"

/** The rows as every look but OV Oops has them: one card, on a wide screen two, read down the first one and then the second. */
@Composable
internal fun SettingsStart(rows: List<StartRow>) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val two = maxWidth >= 1400.dp
    val small = maxWidth < 900.dp
    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (part in if (two) rows.chunked((rows.size + 1) / 2) else listOf(rows)) Column(Modifier.weight(1f).glass(rounded(22.dp), CardFill)) {
            part.forEachIndexed { i, r ->
                if (i > 0) Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(1.dp).background(NovaColors.Edge))
                Row(Modifier.fillMaxWidth().press(onClick = r.onClick).heightIn(min = if (small) 84.dp else 128.dp).padding(horizontal = if (small) 16.dp else 24.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (small) 16.dp else 24.dp)) {
                    Box(Modifier.size(if (small) 48.dp else 72.dp).background(NovaColors.CyanSoft, rounded(if (small) 16.dp else 24.dp)), contentAlignment = Alignment.Center) {
                        Icon(r.icon, NovaColors.Cyan, if (small) 26.dp else 38.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(r.title, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = if (small) 20.sp else 26.sp, color = NovaColors.Ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(r.line, color = NovaColors.Muted, fontSize = if (small) NovaType.Secondary else 20.sp, lineHeight = if (small) 20.sp else 26.sp)
                    }
                    Icon(NovaIcon.CHEVRON_RIGHT, NovaColors.Cyan, if (small) 20.dp else 28.dp)
                }
            }
        }
    }
}

/** The same in OV Oops: its big name over the page, and the rows in its ink and type. */
@Composable
internal fun StockSettingsStart(rows: List<StartRow>) {
    val c = Stock.colours
    val small = LocalStockNarrow.current
    StockHeading("Settings", Modifier.padding(start = 10.dp, bottom = if (small) 8.dp else 20.dp).semantics { heading() }, page = true)
    for (r in rows) Row(Modifier.fillMaxWidth().stockTap(onClick = r.onClick).heightIn(min = if (small) 64.dp else 90.dp).padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (small) 18.dp else 32.dp)) {
        Icon(r.icon, c.ink, if (small) 30.dp else 46.dp)
        Column(Modifier.weight(1f)) {
            Text(r.title, color = c.ink, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = stockHeading(if (small) StockType.Body else StockType.Title))
            StockLine(r.line, color = NovaColors.Muted, small = small)
        }
        Icon(NovaIcon.CHEVRON_RIGHT, c.ink, if (small) 22.dp else 30.dp)
    }
    Spacer(Modifier.height(10.dp))
}
