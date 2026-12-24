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
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Where Settings is: its start page ([page] null), one category's page, or Help or the Drive check over them. One at a
 * time; Back closes the top one.
 */
@Stable
class SettingsPlace internal constructor(private val open: MutableState<String?>, private val helpShown: MutableState<Boolean>, private val driveShown: MutableState<Boolean>) {
    val page: SettingsCategory? get() = SettingsCategory.of(open.value)
    val help: Boolean get() = helpShown.value
    val driveCheck: Boolean get() = driveShown.value

    /** [c]'s page; null: the start page. */
    fun show(c: SettingsCategory?) { open.value = c?.id; helpShown.value = false; driveShown.value = false }

    /** The page [section] is on, when it is one of [pages], the categories this Nova has; otherwise the start page. */
    fun show(section: SettingsSection, dev: Boolean, pages: Collection<SettingsCategory>) =
        show(SettingsSections.page(section, dev).takeIf { it in pages })

    /** Help and the Drive check lie over the page they were opened from, and go back to it. */
    fun showHelp() { helpShown.value = true; driveShown.value = false }
    fun showDriveCheck() { driveShown.value = true; helpShown.value = false }

    /** One step back; false on the start page, where Back isn't ours. */
    fun back(): Boolean {
        when {
            help -> helpShown.value = false
            driveCheck -> driveShown.value = false
            page != null -> open.value = null
            else -> return false
        }
        return true
    }
}

/**
 * Saveable: the floating Driftwood, made again after a hide, comes back on the same page. [first]: the page a link that
 * opened Settings asks for, so the start page doesn't show for a moment before it.
 */
@Composable
fun rememberSettingsPlace(first: () -> SettingsCategory?): SettingsPlace {
    val open = rememberSaveable { mutableStateOf(first()?.id) }
    val help = rememberSaveable { mutableStateOf(false) }
    val drive = rememberSaveable { mutableStateOf(false) }
    return remember { SettingsPlace(open, help, drive) }
}

private val SettingsCategory.icon: NovaIcon get() = when (this) {
    SettingsCategory.LOOK -> NovaIcon.LOOK
    SettingsCategory.DOCK -> NovaIcon.DOCK
    SettingsCategory.CLIMATE -> NovaIcon.SEAT
    SettingsCategory.DRIVING -> NovaIcon.WHEEL
    SettingsCategory.NAVIGATION -> NovaIcon.ROUTE_CHARGE
    SettingsCategory.VOICE -> NovaIcon.VOICE
    SettingsCategory.DRIVERS -> NovaIcon.PERSON
    SettingsCategory.CAR -> NovaIcon.CAR_SIGNAL
    SettingsCategory.UPDATES -> NovaIcon.UPDATE
    SettingsCategory.DEVELOPER -> NovaIcon.WRENCH
}

/** A row's sizes. The Ocean's screen draws 0.8 px for 1 dp, so [Car]'s row is 134 px there, its title 24 px, its line 18 px. */
private class StartSize(val row: Dp, val box: Dp, val icon: Dp, val corner: Dp, val side: Dp, val gap: Dp, val title: TextUnit, val line: TextUnit) {
    companion object {
        val Car = StartSize(row = 167.dp, box = 80.dp, icon = 40.dp, corner = 28.dp, side = 28.dp, gap = 28.dp, title = 30.sp, line = 22.5.sp)
        /** The small screens of AI boxes. */
        val Small = StartSize(row = 92.dp, box = 52.dp, icon = 26.dp, corner = 18.dp, side = 18.dp, gap = 18.dp, title = 22.sp, line = 16.sp)
    }
}

/**
 * Settings' start page: Help, then a row for each of [categories] with the line that says what is in it. Two columns
 * where the page is wider than it is tall ([height]: what is seen of it) and has the room, read down the first one, then the second.
 */
@Composable
fun SettingsStart(categories: List<Pair<SettingsCategory, String>>, height: Dp, onHelp: () -> Unit, onOpen: (SettingsCategory) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val two = maxWidth >= 1000.dp && maxWidth > height
        val lists = if (two) categories.chunked((categories.size + 1) / 2) else listOf(categories)
        // the rows shrink a little before the page has to scroll (Developer tools as an eleventh row, or turned)
        val fit = (height - 40.dp) / (lists.maxOf { it.size } + 1)
        val size = if (maxWidth / lists.size >= 640.dp && fit >= 120.dp) StartSize.Car else StartSize.Small
        val row = if (size === StartSize.Car) minOf(size.row, fit) else size.row
        Column {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp).glass(rounded(22.dp), CardFill)) {
                StartRow(NovaIcon.HELP, "Help", "The guide: every tab, voice command and setting. Or say \"help\".", size, row, onHelp)
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (rows in lists)
                    Column(Modifier.weight(1f).glass(rounded(22.dp), CardFill)) {
                        rows.forEachIndexed { i, (c, says) ->
                            if (i > 0) Box(Modifier.fillMaxWidth().padding(horizontal = size.side).height(1.dp).background(NovaColors.Edge))
                            StartRow(c.icon, c.title, says, size, row) { onOpen(c) }
                        }
                    }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun StartRow(icon: NovaIcon, title: String, line: String, size: StartSize, height: Dp, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().heightIn(min = height).press(onClick = onClick).padding(horizontal = size.side, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(size.gap)) {
        Box(Modifier.size(size.box).background(NovaColors.CyanSoft, rounded(size.corner)), contentAlignment = Alignment.Center) {
            Icon(icon, NovaColors.Cyan, size.icon)
        }
        Column(Modifier.weight(1f)) {
            Text(title, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = size.title, color = NovaColors.Ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(line, fontFamily = Body, fontSize = size.line, lineHeight = size.line * 1.25f, color = NovaColors.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(NovaIcon.CHEVRON_RIGHT, NovaColors.Cyan, size.icon * .75f)
    }
