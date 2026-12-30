package org.oceanlive.nova.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.ClimateColours
import org.oceanlive.nova.icc.ClimateControl
import org.oceanlive.nova.icc.ClimatePages
import org.oceanlive.nova.icc.StripDesign
import org.oceanlive.nova.icc.StripPainter
import org.oceanlive.nova.ui.kit.OutlinedButton
import org.oceanlive.nova.ui.kit.Slider

/** Colours to start from; the sliders and the code make any other. */
private val ACCENTS = listOf(0x5CE1E6, 0x4DA3FF, 0x8AB4F8, 0x9B8CFF, 0xC792FF, 0xFF5FD7, 0xFF8FD0, 0xFF4343, 0xFF9A52, 0xF2C14E, 0x7FF0C2, 0xF4F4F5)
private val BARS = listOf(0x0B4F6C, 0x14507A, 0x2A2A7A, 0x4A2A7A, 0x7A1F68, 0x7A1414, 0x7A3A14, 0x5A4A14, 0x14603A, 0x0E6A5E, 0x3A3A40, 0x18181A)
private val GROUNDS = listOf(0x000000, 0x111213, 0x050F22, 0x0E0820, 0x1A1024, 0x07140F, 0x02111A, 0x1C0A0A, 0x151210, 0xFFFFFF, 0xFBF4E6, 0xE9F1FA)

/** The two screens a theme is for: the big one, and the climate bar under it. */
internal enum class ThemePart(val title: String, val line: String) {
    MAIN("Main display", "Colors, background, cards and text"), CLIMATE("Climate bar", "The small screen under it");
}

/** What a theme's page is folded into, under the part it belongs to. [rows]: the settings in it, by the names the search has for them. */
internal enum class ThemeFold(val part: ThemePart, val title: String, val line: String, val rows: List<String>) {
    COLORS(ThemePart.MAIN, "Colors", "Accent and background, by day and at night",
        listOf("Accent color", "Background color", "Other colors at night", "Accent color at night", "Background color at night")),
    BACKGROUND(ThemePart.MAIN, "Background", "Artwork, or a picture of your own", listOf("Background artwork", "Background picture")),
    SHAPES(ThemePart.MAIN, "Cards and buttons", "Style, glow, corners and the dock",
        listOf("Cards", "Glow around cards", "Round corners", "Pixel corners", "Round buttons", "Dock style")),
    WORDS(ThemePart.MAIN, "Text", "Fonts and size", listOf("Heading font", "Text font", "Text size")),
    BAR_DESIGN(ThemePart.CLIMATE, "Design", "How the bar is drawn, and how it shows what is on", listOf("Bar design")),
    BAR_COLORS(ThemePart.CLIMATE, "Colors", "The bar, what is on, and its icons", listOf("Bar fill", "Bar color", "Highlight", "Icon color")),
    BAR_TEXT(ThemePart.CLIMATE, "Text", "Font, color and size", listOf("Bar font", "Bar text color", "Bar text size")),
    BAR_SHAPE(ThemePart.CLIMATE, "Shape", "Corners and a rim of light", listOf("Bar corners", "Rim of light"));

    companion object { fun of(row: String?): ThemeFold? = entries.firstOrNull { row in it.rows } }
}

/** Which part and which fold of it are open. Kept outside the page: every change of a theme draws the whole app again. */
internal object ThemePage {
    var part by mutableStateOf(ThemePart.MAIN)
    /** One at a time, so that a page stays short; null: all closed. */
    var open: ThemeFold? by mutableStateOf(ThemeFold.COLORS)

    fun show(p: ThemePart) { if (part != p) { part = p; open = ThemeFold.entries.first { it.part == p } } }
    fun show(f: ThemeFold) { part = f.part; open = f }
}

/**
 * Settings, Theme, "Make your own theme": the driver's own themes and nothing else, and under them the page of the one that is
 * on. A ready-made theme is as it is: while one is on there is nothing to change here.
 */
@Composable
internal fun MyThemes() {
    val context = LocalContext.current
    val toast = LocalToast.current
    Themes.current                                     // read: another look may have been picked
    val mine = MyLooks.all
    val on = MyLooks.find(Themes.chosenMine)
    val shape = rounded(24.dp)
    Column(Modifier.fillMaxWidth().padding(top = 28.dp).background(NovaColors.haze(0x0D), shape).edge(1.dp, NovaColors.Edge, shape).padding(20.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.weight(1f)) {
                RowTitle("Make your own theme", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Lead, color = NovaColors.Ink)
                Text("Start from the theme that is on, then change its colors, background, cards, corners and fonts.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
            }
            OutlinedButton(onClick = {
                val stock = Stock.on
                if (MyLooks.make(context) == null) toast("That's ${MyLooks.MAX} themes. Delete one to make another.")
                // OV Oops has a Settings page of its own, which closes with it: the theme's opens instead
                else { ThemePage.show(ThemeFold.COLORS); if (stock) SettingsFocus.request("Theme") }
            }) { Text("New theme") }
        }
        if (mine.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 14.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            for (m in mine) androidx.compose.runtime.key(m.id) {
                val whole = remember(m) { m.look() }
                LookTile(whole.at(Themes.hour).after(Themes.night), m.id == Themes.chosenMine) { Themes.set(context, whole) }
            }
        }
        // in OV Oops none of them is on, so its Settings (and their search) have the tiles alone
        if (!Stock.on && on != null) MyLookEditor(on)
        else if (mine.isNotEmpty()) Text("${Themes.chosenTitle} is ready-made and stays as it is. Tap one of yours to use it and change it.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 10.dp))
    }
}

/**
 * The page of the theme that is on: its name, the two screens it is for, and what can be changed for the one that is picked.
 * What is tapped is there at once; a slider changes the small picture as it moves and the screen when it is let go, since the
 * whole app is drawn again then. Not while the car is driving.
 */
@Composable
private fun MyLookEditor(saved: MyLook) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val car by Hub.state.collectAsState()
    if (Driving.knownDriving(car.vehicle)) {
        SettingStatus("Your theme can be changed when the car has stopped.", Modifier.padding(top = 18.dp))
        return
    }
    // the search found something that is folded away
    LaunchedEffect(SettingsFound.target) { ThemeFold.of(SettingsFound.target?.takeIf { it.section == "Theme" }?.row)?.let { ThemePage.show(it) } }
    var draft by remember(saved) { mutableStateOf(saved) }
    val change: (MyLook) -> Unit = { draft = it; MyLooks.change(context, it) }
    val look = remember(draft) { draft.look() }.after(Themes.night)
    val start = remember(draft.base) { draft.start() }

    var name by rememberDraft(saved.title)
    OutlinedTextField(value = name, onValueChange = { name = MyLook.title(it); if (name.isNotBlank()) change(draft.copy(title = name)) }, singleLine = true,
        label = { Text("Theme name") }, modifier = Modifier.fillMaxWidth().padding(top = 18.dp).settingsRow("Theme name"))
    SettingNote("Starts from ${start.title}. Whatever you don't change stays as it is there. Every change is saved as you make it.", Modifier.padding(top = 6.dp))

    // ---- the two screens
    Text("What do you want to change?", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, color = NovaColors.Ink, modifier = Modifier.padding(top = 20.dp))
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        PartCard(ThemePart.MAIN, Modifier.weight(1f)) {
            val whole = remember(draft) { draft.look() }
            val frame = rounded(18.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeMiniature(whole, Modifier.width(196.dp).height(PREVIEW).edge(1.dp, NovaColors.Edge, frame))
                // by day and at night, when they differ
                if (whole.nightPalette != null) ThemeMiniature(whole.after(true), Modifier.width(196.dp).height(PREVIEW).edge(1.dp, NovaColors.Edge, frame))
            }
        }
        PartCard(ThemePart.CLIMATE, Modifier.weight(1f)) { ClimateBarPicture(draft, look) }
    }

    // ---- the main display
    ThemeFolded(ThemeFold.COLORS) {
        SettingTitle("Accent color", Modifier.padding(top = 4.dp))
        ColorEdit(draft.accent ?: start.palette.accent.rgb(), ACCENTS, { draft = draft.copy(accent = it) }) { change(draft.copy(accent = it)) }
        MyPalette.mistaken(look.palette)?.let { SettingStatus("Close to the color Driftwood uses for $it. Another one is easier to tell apart at a glance.", Modifier.padding(top = 6.dp), NovaColors.Warn) }
        SettingTitle("Background color", Modifier.padding(top = 20.dp))
        ColorEdit(draft.ground ?: start.palette.deep.rgb(), GROUNDS, { draft = draft.copy(ground = it) }) { change(draft.copy(ground = it)) }
        SettingNote("Dark ones are made dark enough and light ones light enough, so that every word can be read.", Modifier.padding(top = 6.dp))
        if (draft.accent != null || draft.ground != null) OutlinedButton(onClick = { change(draft.copy(accent = null, ground = null)) }, modifier = Modifier.padding(top = 8.dp)) {
            Text("${start.title}'s own colors")
        }
        SettingSwitch("Other colors at night", "After sunset, by the same sun as the map (Settings, Map: Auto, Day or Night).", draft.night,
            { change(draft.copy(night = it)) }, Modifier.padding(top = 20.dp))
        if (draft.night) {
            val dark = start.nightPalette ?: start.palette
            SettingTitle("Accent color at night", Modifier.padding(top = 14.dp))
            ColorEdit(draft.nightAccent ?: draft.accent ?: dark.accent.rgb(), ACCENTS, { draft = draft.copy(nightAccent = it) }) { change(draft.copy(nightAccent = it)) }
            SettingTitle("Background color at night", Modifier.padding(top = 14.dp))
            ColorEdit(draft.nightGround ?: draft.ground.takeIf { start.nightPalette == null } ?: dark.deep.rgb(), GROUNDS, { draft = draft.copy(nightGround = it) }) { change(draft.copy(nightGround = it)) }
        }
    }
    ThemeFolded(ThemeFold.BACKGROUND) {
        val light = draft.look().let { it.palette.light || it.nightPalette?.light == true }
        val arts = MyArt.entries.filter { it != MyArt.PICTURE && (it.onLight || !light) }
        SettingPick("Background artwork", arts.map { it.label }, arts.indexOf(MyArt.of(look.background)).takeIf { it >= 0 }, Modifier.padding(top = 4.dp), lay = ChoiceRow.FLOW) {
            // the picture stays with the theme until another one is picked or it is removed
            change(draft.copy(art = arts[it]))
        }
        PictureEdit(draft, { draft = it }, change) { change(draft) }
    }
    ThemeFolded(ThemeFold.SHAPES) {
        SettingPick("Cards", SurfaceStyle.entries.map { it.label }, look.surfaces.style.ordinal, Modifier.padding(top = 4.dp), lay = ChoiceRow.FLOW) { change(draft.copy(cards = SurfaceStyle.entries[it])) }
        SettingTitle("Glow around cards", Modifier.padding(top = 20.dp))
        Slide(look.surfaces.glow, 0f..MyLook.MAX_GLOW, { draft = draft.copy(glow = it) }) { change(draft) }
        SettingTitle("Round corners", Modifier.padding(top = 20.dp))
        Slide(look.cornerScale, 0f..MyLook.MAX_CORNERS, { draft = draft.copy(corners = it) }) { change(draft) }
        SettingSwitch("Pixel corners", "Corners in steps, as on an 8-bit screen.", look.corners == CornerStyle.PIXEL, { change(draft.copy(pixel = it)) }, Modifier.padding(top = 14.dp))
        SettingSwitch("Round buttons", "Off: buttons and switches get the corners of the cards.", look.roundPills, { change(draft.copy(pills = it)) }, Modifier.padding(top = 14.dp))
        SettingPick("Dock style", listOf("Standard") + DockStyle.entries.map { it.label }, (draft.dock?.ordinal ?: -1) + 1, Modifier.padding(top = 20.dp), lay = ChoiceRow.FLOW) {
            change(draft.copy(dock = DockStyle.entries.getOrNull(it - 1)))
        }
    }
    ThemeFolded(ThemeFold.WORDS) {
        SettingPick("Heading font", MyFont.entries.map { it.label }, MyFont.of(look.heading)?.ordinal, Modifier.padding(top = 4.dp), lay = ChoiceRow.FLOW) { change(draft.copy(heading = MyFont.entries[it])) }
        val texts = MyFont.entries.filter { it.forText }
        SettingPick("Text font", texts.map { it.label }, texts.indexOf(MyFont.of(look.body)).takeIf { it >= 0 }, Modifier.padding(top = 20.dp), lay = ChoiceRow.FLOW) { change(draft.copy(body = texts[it])) }
        SettingPick("Text size", MyText.entries.map { it.label }, MyText.of(look.type)?.ordinal, Modifier.padding(top = 20.dp), lay = ChoiceRow.FLOW) { change(draft.copy(text = MyText.entries[it])) }
    }

    // ---- the climate bar under it (icc/ClimateOverlay.kt); the bar itself follows as soon as a slider is let go
    if (ThemePage.part == ThemePart.CLIMATE)
        SettingNote("For Driftwood's bar, not Fisker's. It stays dark enough for its words and icons to be read, and the climate page has its colors too.", Modifier.padding(top = 14.dp))
    ThemeFolded(ThemeFold.BAR_DESIGN) {
        SettingTitle("Bar design", Modifier.padding(top = 4.dp))
        SettingNote("Another design comes in its own colors and shape, in place of those you picked. You can change them below.", Modifier.padding(top = 4.dp))
        for (two in StripDesign.entries.chunked(2)) Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (d in two) DesignTile(d, draft, Modifier.weight(1f)) { change(draft.withStrip(d)) }
        }
    }
    ThemeFolded(ThemeFold.BAR_COLORS) {
        val c = remember(look) { org.oceanlive.nova.icc.ClimateColours.of(look) }
        SettingPick("Bar fill", StripFill.entries.map { it.label }, draft.stripFill.ordinal, Modifier.padding(top = 4.dp), lay = ChoiceRow.FLOW) { change(draft.copy(stripFill = StripFill.entries[it])) }
        if (draft.stripFill != StripFill.BLACK) {
            SettingTitle("Bar color", Modifier.padding(top = 16.dp))
            ColorEdit(draft.strip ?: c.mid.rgb(), BARS, { draft = draft.copy(strip = it) }) { change(draft.copy(strip = it)) }
        }
        SettingTitle("Highlight", Modifier.padding(top = 16.dp))
        ColorEdit(draft.stripLit ?: draft.stripDesign.lit ?: look.palette.accent.rgb(), ACCENTS, { draft = draft.copy(stripLit = it) }) { change(draft.copy(stripLit = it)) }
        SettingTitle("Icon color", Modifier.padding(top = 16.dp))
        ColorEdit(draft.stripInk ?: draft.stripDesign.ink ?: 0xFFFFFF, listOf(0xFFFFFF) + ACCENTS.dropLast(1), { draft = draft.copy(stripInk = it) }) { change(draft.copy(stripInk = it)) }
        if (draft.strip != null || draft.stripLit != null || draft.stripInk != null) OutlinedButton(
            onClick = { change(draft.copy(strip = null, stripLit = null, stripInk = null)) }, modifier = Modifier.padding(top = 10.dp)) { Text(if (draft.stripDesign == StripDesign.STANDARD) "Colors from the theme" else "${draft.stripDesign.title}'s own colors") }
    }
    ThemeFolded(ThemeFold.BAR_TEXT) {
        val own = draft.stripDesign.title
        val fonts = MyFont.entries.filter { it.forBar }
        SettingTitle("Bar font", Modifier.padding(top = 4.dp))
        SettingChoices(listOf("$own's own") + fonts.map { it.label }, fonts.indexOf(draft.stripFont) + 1, lay = ChoiceRow.FLOW,
            fonts = listOf(draft.stripDesign.font?.family ?: androidx.compose.ui.text.font.FontFamily.Default) + fonts.map { it.family }) { change(draft.copy(stripFont = fonts.getOrNull(it - 1))) }
        SettingTitle("Bar text color", Modifier.padding(top = 20.dp))
        ColorEdit(draft.stripText ?: draft.stripDesign.ink ?: 0xFFFFFF, listOf(0xFFFFFF) + ACCENTS.dropLast(1), { draft = draft.copy(stripText = it) }) { change(draft.copy(stripText = it)) }
        if (draft.stripText != null) OutlinedButton(onClick = { change(draft.copy(stripText = null)) }, modifier = Modifier.padding(top = 10.dp)) { Text("$own's own color") }
        SettingPick("Bar text size", BarText.entries.map { it.label }, draft.stripSize.ordinal, Modifier.padding(top = 20.dp), lay = ChoiceRow.FLOW) { change(draft.copy(stripSize = BarText.entries[it])) }
        SettingNote("Text gets smaller by itself where there is no room for it between the − and the +.", Modifier.padding(top = 6.dp))
    }
    ThemeFolded(ThemeFold.BAR_SHAPE) {
        SettingTitle("Bar corners", Modifier.padding(top = 4.dp))
        Slide(draft.stripCorners, 0f..1f, { draft = draft.copy(stripCorners = it) }) { change(draft) }
        SettingSwitch("Rim of light", "A thin glowing line in the highlight's color.", draft.stripRim, { change(draft.copy(stripRim = it)) }, Modifier.padding(top = 14.dp))
    }

    // ---- the theme as a whole
    var sure by remember(saved.id) { mutableStateOf(false) }
    LaunchedEffect(sure) { if (sure) { kotlinx.coroutines.delay(5_000); sure = false } }
    Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = { if (MyLooks.make(context, copy = true) == null) toast("That's ${MyLooks.MAX} themes. Delete one to make another.") }) { Text("Duplicate this theme") }
        OutlinedButton(onClick = { if (sure) MyLooks.delete(context, saved.id) else sure = true }) { Text(if (sure) "Tap again to delete" else "Delete this theme") }
    }
}

private val PREVIEW = 116.dp

/** One of the two screens, with a picture of it as the theme makes it. */
@Composable
private fun PartCard(part: ThemePart, modifier: Modifier, picture: @Composable () -> Unit) {
    val on = ThemePage.part == part
    val shape = rounded(20.dp)
    Column(modifier.press(role = Role.Tab) { ThemePage.show(part) }.background(if (on) NovaColors.CyanSoft else NovaColors.haze(0x0F), shape)
        .edge(if (on) 3.dp else 1.dp, if (on) NovaColors.Cyan else NovaColors.Edge, shape).semantics { selected = on }.padding(16.dp)) {
        Box(Modifier.fillMaxWidth().height(PREVIEW), contentAlignment = Alignment.CenterStart) { picture() }
        Text(part.title, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Lead, color = NovaColors.Ink, modifier = Modifier.padding(top = 12.dp))
        Text(part.line, color = NovaColors.Muted, fontSize = NovaType.Secondary)
    }
}

/** A group of settings that opens under its name; only there while its part is picked. */
@Composable
private fun ThemeFolded(fold: ThemeFold, content: @Composable () -> Unit) {
    if (ThemePage.part != fold.part) return
    val open = ThemePage.open == fold
    val shape = rounded(18.dp)
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).background(NovaColors.haze(0x0F), shape)) {
        Row(Modifier.fillMaxWidth().press { ThemePage.open = if (open) null else fold }.semantics { stateDescription = if (open) "Open" else "Closed" }.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(fold.title, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Lead, color = NovaColors.Ink)
                Text(fold.line, color = NovaColors.Muted, fontSize = NovaType.Secondary)
            }
            Text(if (open) "−" else "+", color = NovaColors.Muted, fontSize = NovaType.Lead, fontWeight = FontWeight.Bold)
        }
        if (open) Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 18.dp)) { content() }
    }
}

/** One of the climate bar's designs, as it comes, or for the one that is on as the driver has made it. */
@Composable
private fun DesignTile(d: StripDesign, draft: MyLook, modifier: Modifier, onPick: () -> Unit) {
    val on = d == draft.stripDesign
    val shape = rounded(18.dp)
    val shown = remember(d, draft) { draft.withStrip(d) }
    val look = remember(shown) { shown.look() }.after(Themes.night)
    Column(modifier.press(role = Role.RadioButton, onClick = onPick).background(if (on) NovaColors.CyanSoft else NovaColors.haze(0x0F), shape)
        .edge(if (on) 3.dp else 1.dp, if (on) NovaColors.Cyan else NovaColors.Edge, shape).semantics { selected = on }.padding(14.dp)) {
        ClimateBarPicture(shown, look)
        Text(d.title, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, color = NovaColors.Ink, modifier = Modifier.padding(top = 10.dp))
        Text(d.line, color = NovaColors.Muted, fontSize = NovaType.Secondary)
    }
}

/** Part of the bar as the theme makes it, drawn by what draws the bar itself: the fan, the A/C on, a seat at 2 of 3, a temperature. */
@Composable
private fun ClimateBarPicture(draft: MyLook, look: NovaLook) {
    val corners = draft.stripCorners; val rim = draft.stripRim
    val context = LocalContext.current
    val painter = remember(look) { StripPainter(context).apply { wear(look.strip ?: StripStyle(), ClimateColours.of(look)) } }
    val c = remember(look) { ClimateColours.of(look) }
    val shape = androidx.compose.foundation.shape.RoundedCornerShape((28 * corners).dp)
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(56.dp).background(androidx.compose.ui.graphics.Brush.horizontalGradient(0f to c.end, .5f to c.mid, 1f to c.end), shape)
        .edge(if (rim) 3.dp else 1.dp, if (rim) c.onFill else NovaColors.Edge, shape).clip(shape)) {
        // the bar's own height fills the picture; as many of the places as there is room for
        val k = size.height / ClimatePages.Sizes.STRIP_H
        val shown = SAMPLE.take((size.width / k / PLACE).toInt().coerceIn(1, SAMPLE.size))
        val w = size.width / k / shown.size
        drawIntoCanvas { canvas ->
            val cv = canvas.nativeCanvas
            cv.save(); cv.scale(k, k)
            val bar = android.graphics.RectF(0f, 0f, size.width / k, ClimatePages.Sizes.STRIP_H.toFloat())
            painter.ground(cv, bar)
            for ((i, s) in shown.withIndex()) painter.place(cv, bar, s, ClimatePages.look(s, SAMPLED, false), SAMPLED, w * (i + .5f), w, rhd = false)
            cv.restore()
        }
    }
}
private val SAMPLE = listOf(ClimatePages.Slot.Fan, ClimatePages.Slot.Toggle(ClimateControl.Control.AC), ClimatePages.Slot.Seat(true), ClimatePages.Slot.Temp(true))
/** A place is at least this wide in the picture, in the bar's own pixels: nearly as wide as on the bar. */
private const val PLACE = 140f
private val SAMPLED = ClimatePages.Readings(driverT = 21.0, fan = 3, toggles = mapOf(ClimateControl.Control.AC to true), seats = mapOf(true to 2))

/** The driver's own picture behind everything, and how much of the background color lies over it. */
@Composable
private fun PictureEdit(draft: MyLook, onDraft: (MyLook) -> Unit, change: (MyLook) -> Unit, onEnd: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var said by remember { mutableStateOf("") }
    val on = draft.art == MyArt.PICTURE && draft.picture != null
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        said = "Copying the picture…"
        scope.launch {
            val name = withContext(Dispatchers.IO) { Wallpaper.copy(context.applicationContext, uri, draft.id) }
            said = if (name == null) "That file couldn't be read as a picture." else ""
            // the theme as it is by now: something else may have been changed while it was read
            if (name != null) MyLooks.find(draft.id)?.let { change(it.copy(art = MyArt.PICTURE, picture = name)) } ?: Wallpaper.delete(context, name)
        }
    }
    SettingTitle("Background picture", Modifier.padding(top = 20.dp))
    SettingNote("A photo of your own from a USB stick or this screen's storage. It's copied to Driftwood and stays in this car.")
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = {
            runCatching { pick.launch(arrayOf("image/*")) }.onFailure { said = "This screen has no app to pick a file with." }
        }) { Text(if (draft.picture == null) "Pick a picture" else "Pick another") }
        if (draft.picture != null && !on) OutlinedButton(onClick = { change(draft.copy(art = MyArt.PICTURE)) }) { Text("Use the picture") }
        if (draft.picture != null) OutlinedButton(onClick = { change(draft.copy(art = draft.art.takeIf { it != MyArt.PICTURE }, picture = null)) }) { Text("Remove it") }
    }
    if (said.isNotEmpty()) SettingStatus(said, Modifier.padding(top = 6.dp))
    if (on) {
        val dim = draft.look().dim
        Text("How much it is dimmed", color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 10.dp))
        Slide(dim, .5f..1f, { onDraft(draft.copy(dim = it)) }, onEnd)
        SettingNote("It never gets so bright that the words on it can't be read.")
    }
}

/** A slider that says what it is at while it moves, and once more when it is let go. */
@Composable
private fun Slide(value: Float, range: ClosedFloatingPointRange<Float>, onMove: (Float) -> Unit, onEnd: () -> Unit) {
    val end by androidx.compose.runtime.rememberUpdatedState(onEnd)
    Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onMove, modifier = Modifier.fillMaxWidth(), valueRange = range, onValueChangeFinished = { end() })
}

/** A colour: ready ones, and behind "Other" the sliders for hue, strength and brightness and its code. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorEdit(now: Int, ready: List<Int>, onDraft: (Int) -> Unit, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (c in ready) Box(Modifier.size(52.dp).press(role = Role.RadioButton) { onPick(c) }
            .semantics { contentDescription = "Color ${hex(c)}"; selected = c == now }
            .edge(if (c == now) 3.dp else 1.dp, if (c == now) NovaColors.Cyan else NovaColors.Dim, CircleShape).padding(6.dp).background(rgb(c), CircleShape))
        ChoiceChip("Other", open || now !in ready) { open = !open }
    }
    if (!open) return
    // hue and strength are kept here: black and white have none of their own to go back to
    var at by remember { mutableStateOf(Hsv.of(now)) }
    LaunchedEffect(now) { if (at.rgb() != now) at = Hsv.of(now) }
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        Box(Modifier.size(72.dp).background(rgb(at.rgb()), rounded(18.dp)).edge(1.dp, NovaColors.Dim, rounded(18.dp)))
        Column(Modifier.weight(1f)) {
            val move: (Hsv) -> Unit = { at = it; onDraft(it.rgb()) }
            val end = { onPick(at.rgb()) }
            Named("Hue", "${at.h.roundToInt()}°") { Slide(at.h, 0f..359f, { move(at.copy(h = it)) }, end) }
            Named("Strength", "${(at.s * 100).roundToInt()}%") { Slide(at.s, 0f..1f, { move(at.copy(s = it)) }, end) }
            Named("Brightness", "${(at.v * 100).roundToInt()}%") { Slide(at.v, 0f..1f, { move(at.copy(v = it)) }, end) }
        }
    }
    var code by remember(now) { mutableStateOf(hex(now)) }
    OutlinedTextField(value = code, onValueChange = { v -> code = v.take(7); parseHex(code)?.let { if (it != now) onPick(it) } }, singleLine = true,
        label = { Text("Color code, as #5CE1E6") }, modifier = Modifier.padding(top = 6.dp).width(260.dp))
}

@Composable
private fun Named(name: String, value: String, control: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth()) {
        Text(name, color = NovaColors.Muted, fontSize = NovaType.Label, modifier = Modifier.weight(1f))
        Text(value, color = NovaColors.Ink, fontSize = NovaType.Label)
    }
    control()
}
