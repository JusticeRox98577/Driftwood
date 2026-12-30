package org.oceanlive.nova.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.ui.kit.OutlinedButton
import org.oceanlive.nova.ui.kit.Slider

/** Colours to start from; the sliders and the code make any other. */
private val ACCENTS = listOf(0x5CE1E6, 0x4DA3FF, 0x8AB4F8, 0x9B8CFF, 0xC792FF, 0xFF5FD7, 0xFF8FD0, 0xFF4343, 0xFF9A52, 0xF2C14E, 0x7FF0C2, 0xF4F4F5)
private val BARS = listOf(0x0B4F6C, 0x14507A, 0x2A2A7A, 0x4A2A7A, 0x7A1F68, 0x7A1414, 0x7A3A14, 0x5A4A14, 0x14603A, 0x0E6A5E, 0x3A3A40, 0x18181A)
private val GROUNDS = listOf(0x000000, 0x111213, 0x050F22, 0x0E0820, 0x1A1024, 0x07140F, 0x02111A, 0x1C0A0A, 0x151210, 0xFFFFFF, 0xFBF4E6, 0xE9F1FA)

/**
 * Settings, Theme, under the picker while one of the driver's own themes is on: everything it is made of. What is tapped is
 * there at once; a slider changes the small picture as it moves and the screen when it is let go, since the whole app is
 * drawn again then. Not while the car is driving.
 */
@Composable
internal fun MyLookEditor() {
    val context = LocalContext.current
    Themes.current                                     // read: another look may have been picked
    val saved = MyLooks.find(Themes.chosenMine) ?: return
    val car by Hub.state.collectAsState()
    if (Driving.knownDriving(car.vehicle)) {
        SettingStatus("Your theme can be changed when the car has stopped.", Modifier.padding(top = 18.dp))
        return
    }
    var draft by remember(saved) { mutableStateOf(saved) }
    val change: (MyLook) -> Unit = { draft = it; MyLooks.change(context, it) }
    val look = remember(draft) { draft.look() }.after(Themes.night)
    val start = remember(draft.base) { draft.start() }

    Text("Your theme", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Lead, color = NovaColors.Ink, modifier = Modifier.padding(top = 26.dp))
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        val whole = remember(draft) { draft.look() }
        ThemeMiniature(whole, Modifier.width(196.dp).height(116.dp).edge(1.dp, NovaColors.Edge, rounded(18.dp)))
        // by day and at night, when they differ
        if (whole.nightPalette != null) ThemeMiniature(whole.after(true), Modifier.width(196.dp).height(116.dp).edge(1.dp, NovaColors.Edge, rounded(18.dp)))
        Column(Modifier.weight(1f)) {
            var name by rememberDraft(saved.title)
            OutlinedTextField(value = name, onValueChange = { name = MyLook.title(it); if (name.isNotBlank()) change(draft.copy(title = name)) }, singleLine = true,
                label = { Text("Theme name") }, modifier = Modifier.fillMaxWidth().settingsRow("Theme name"))
            SettingNote("Starts from ${start.title}. Whatever you don't change stays as it is there. Every change is saved as you make it.", Modifier.padding(top = 6.dp))
        }
    }

    // ---- colours
    SettingTitle("Accent color", Modifier.padding(top = 20.dp))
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

    // ---- the background
    val light = draft.look().let { it.palette.light || it.nightPalette?.light == true }
    val arts = MyArt.entries.filter { it != MyArt.PICTURE && (it.onLight || !light) }
    SettingPick("Background artwork", arts.map { it.label }, arts.indexOf(MyArt.of(look.background)).takeIf { it >= 0 }, Modifier.padding(top = 20.dp), lay = ChoiceRow.FLOW) {
        // the picture stays with the theme until another one is picked or it is removed
        change(draft.copy(art = arts[it]))
    }
    PictureEdit(draft, { draft = it }, change) { change(draft) }

    // ---- the shapes
    SettingPick("Cards", SurfaceStyle.entries.map { it.label }, look.surfaces.style.ordinal, Modifier.padding(top = 20.dp), lay = ChoiceRow.FLOW) { change(draft.copy(cards = SurfaceStyle.entries[it])) }
    SettingTitle("Glow around cards", Modifier.padding(top = 20.dp))
    Slide(look.surfaces.glow, 0f..MyLook.MAX_GLOW, { draft = draft.copy(glow = it) }) { change(draft) }
    SettingTitle("Round corners", Modifier.padding(top = 20.dp))
    Slide(look.cornerScale, 0f..MyLook.MAX_CORNERS, { draft = draft.copy(corners = it) }) { change(draft) }
    SettingSwitch("Pixel corners", "Corners in steps, as on an 8-bit screen.", look.corners == CornerStyle.PIXEL, { change(draft.copy(pixel = it)) }, Modifier.padding(top = 14.dp))
    SettingSwitch("Round buttons", "Off: buttons and switches get the corners of the cards.", look.roundPills, { change(draft.copy(pills = it)) }, Modifier.padding(top = 14.dp))
    SettingPick("Dock style", DockStyle.entries.map { it.label }, look.dock.ordinal, Modifier.padding(top = 20.dp), lay = ChoiceRow.FLOW) { change(draft.copy(dock = DockStyle.entries[it])) }
    SettingPick("Light line", LightBarStyle.entries.map { it.label }, look.lightBar.ordinal, Modifier.padding(top = 20.dp), lay = ChoiceRow.FLOW) { change(draft.copy(bar = LightBarStyle.entries[it])) }

    // ---- the words
    SettingPick("Heading font", MyFont.entries.map { it.label }, MyFont.of(look.heading)?.ordinal, Modifier.padding(top = 20.dp), lay = ChoiceRow.FLOW) { change(draft.copy(heading = MyFont.entries[it])) }
    val texts = MyFont.entries.filter { it.forText }
    SettingPick("Text font", texts.map { it.label }, texts.indexOf(MyFont.of(look.body)).takeIf { it >= 0 }, Modifier.padding(top = 20.dp), lay = ChoiceRow.FLOW) { change(draft.copy(body = texts[it])) }
    SettingPick("Text size", MyText.entries.map { it.label }, MyText.of(look.type)?.ordinal, Modifier.padding(top = 20.dp), lay = ChoiceRow.FLOW) { change(draft.copy(text = MyText.entries[it])) }

    // ---- the climate bar under the screen
    ClimateBarEdit(draft, look, { draft = it }, change) { change(draft) }

    // ---- away with it
    var sure by remember(saved.id) { mutableStateOf(false) }
    LaunchedEffect(sure) { if (sure) { kotlinx.coroutines.delay(5_000); sure = false } }
    OutlinedButton(onClick = { if (sure) MyLooks.delete(context, saved.id) else sure = true }, modifier = Modifier.padding(top = 24.dp)) {
        Text(if (sure) "Tap again to delete" else "Delete this theme")
    }
}

/** The small screen under the big one: Driftwood's climate bar in this theme (icc/ClimateOverlay.kt). The bar itself follows as soon as a slider is let go. */
@Composable
private fun ClimateBarEdit(draft: MyLook, look: NovaLook, onDraft: (MyLook) -> Unit, change: (MyLook) -> Unit, onEnd: () -> Unit) {
    val c = remember(look) { org.oceanlive.nova.icc.ClimateColours.of(look) }
    Text("Climate bar colors", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Lead, color = NovaColors.Ink, modifier = Modifier.padding(top = 26.dp))
    SettingNote("The small screen under this one, while it shows Driftwood's bar and not Fisker's. It stays dark enough for its words and icons to be read, and the climate page has its colors too.")
    // a picture of it: two temperatures, something that is on, and something that is off
    val shape = androidx.compose.foundation.shape.RoundedCornerShape((28 * draft.stripCorners).dp)
    Row(Modifier.fillMaxWidth().padding(top = 10.dp).height(56.dp)
        .background(androidx.compose.ui.graphics.Brush.horizontalGradient(0f to c.end, .5f to c.mid, 1f to c.end), shape)
        .edge(if (draft.stripRim) 3.dp else 1.dp, if (draft.stripRim) c.onFill else NovaColors.Edge, shape),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
        for ((word, on) in listOf("21°" to false, "A/C" to true, "3" to false, "AUTO" to true, "21°" to false))
            Box(Modifier.background(if (on) c.onFill.copy(alpha = org.oceanlive.nova.icc.ClimateColours.GLOW_ALPHA / 255f) else androidx.compose.ui.graphics.Color.Transparent, CircleShape)
                .padding(horizontal = 18.dp, vertical = 8.dp)) { Text(word, color = c.ink, fontWeight = FontWeight.Bold, fontSize = NovaType.Lead) }
    }
    SettingPick("Climate bar fill", StripFill.entries.map { it.label }, draft.stripFill.ordinal, Modifier.padding(top = 16.dp), lay = ChoiceRow.FLOW) { change(draft.copy(stripFill = StripFill.entries[it])) }
    if (draft.stripFill != StripFill.BLACK) {
        SettingTitle("Climate bar color", Modifier.padding(top = 16.dp))
        ColorEdit(draft.strip ?: c.mid.rgb(), BARS, { onDraft(draft.copy(strip = it)) }) { change(draft.copy(strip = it)) }
    }
    SettingTitle("Climate bar highlight", Modifier.padding(top = 16.dp))
    ColorEdit(draft.stripLit ?: look.palette.accent.rgb(), ACCENTS, { onDraft(draft.copy(stripLit = it)) }) { change(draft.copy(stripLit = it)) }
    SettingTitle("Climate bar words and icons", Modifier.padding(top = 16.dp))
    ColorEdit(draft.stripInk ?: 0xFFFFFF, listOf(0xFFFFFF) + ACCENTS.dropLast(1), { onDraft(draft.copy(stripInk = it)) }) { change(draft.copy(stripInk = it)) }
    SettingTitle("Climate bar corners", Modifier.padding(top = 16.dp))
    Slide(draft.stripCorners, 0f..1f, { onDraft(draft.copy(stripCorners = it)) }, onEnd)
    SettingSwitch("Light around the climate bar", "A thin glowing line in the highlight's color.", draft.stripRim, { change(draft.copy(stripRim = it)) }, Modifier.padding(top = 14.dp))
    if (draft.strip != null || draft.stripLit != null || draft.stripInk != null) OutlinedButton(
        onClick = { change(draft.copy(strip = null, stripLit = null, stripInk = null)) }, modifier = Modifier.padding(top = 10.dp)) { Text("Climate bar colors from the theme") }
}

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
