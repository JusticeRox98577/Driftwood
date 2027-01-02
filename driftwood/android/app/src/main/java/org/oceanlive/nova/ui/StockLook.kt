package org.oceanlive.nova.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The Stock look's own colours, sizes and controls (Theme.kt: [NovaLooks.Stock]; it follows the launcher the car came
 * with), for the Ocean's 1080 x 1920 screen: 1 dp is .8 px on it.
 *
 * Everything here is drawn only while the look is Stock ([Stock.on]).
 */
data class StockColours(
    /** Behind everything, and the pills: black at night, white by day. */
    val ground: Color,
    /** The map, the pages and the media bar; the climate header. */
    val card: Color,
    /** The climate page's body, the settings' list of names, and a card on a page. */
    val body: Color,
    /** The climate page's foot. */
    val footer: Color,
    /** The fill of seats, wheel, knobs and square keys. */
    val control: Color,
    /** What is on: the power circle, a chosen bubble, the rear lock. */
    val on: Color,
    /** The same on Home's climate card. */
    val homeOn: Color,
    /** The ground of the lit menu key. */
    val key: Color,
    /** Words and icons on [on] and [key]. */
    val onKey: Color,
    val ink: Color,
    /** Quiet words. */
    val quiet: Color,
    /** Too faint for small words (4:1 on a card): for lines and icons only. */
    val faint: Color,
    val divider: Color, val dotOff: Color,
    /** The bubble of a switch that is off. */
    val switchOff: Color,
    /** The fill of a second, less important button. */
    val secondary: Color,
    val knobRing: Color,
    /** What is left of a song, a slider's rest. */
    val track: Color,
    val heat: Color, val amber: Color,
    /** Light, as by day. */
    val day: Boolean = false,
) {
    /** Words on a switch's bubble while it is off: white at night; the day's pale bubble takes black. */
    val onSwitchOff: Color get() = ink
    /** Words on [secondary]. */
    val onSecondary: Color get() = ink
}

/** The Stock look: whether it is on, its colours by day and night, and the climate glow's colour for a temperature. */
object Stock {
    /** The look on screen is Stock (Compose state: what reads it follows a change of look). */
    val on: Boolean get() = Themes.current.stock

    val Night = StockColours(
        ground = Color(0xFF000000), card = Color(0xFF232426), body = Color(0xFF2F3033), footer = Color(0xFF232426),
        control = Color(0xFF434546),
        on = Color(0xFF7174A7), homeOn = Color(0xFF5A5D8A), key = Color(0xFF5A5D8A), onKey = Color(0xFFFFFFFF),
        ink = Color(0xFFFFFFFF), quiet = Color(0xFF999B9E), faint = Color(0xFF808285),
        divider = Color(0xFF808285), dotOff = Color(0xFF808285), switchOff = Color(0xFF808285),
        secondary = Color(0xFF535658), knobRing = Color(0xFFB5B6BD), track = Color(0xFF434546),
        heat = Color(0xFFFF6914), amber = Color(0xFFFFB200),
    )

    val Day = StockColours(
        ground = Color(0xFFFFFFFF), card = Color(0xFFEAEAEE), body = Color(0xFFD6D7DC), footer = Color(0xFFD6D7DC),
        control = Color(0xFFEAEAEE),
        on = Color(0xFF8187BF), homeOn = Color(0xFF8187BF), key = Color(0xFF8187BF), onKey = Color(0xFFFFFFFF),
        ink = Color(0xFF000000), quiet = Color(0xFF434546), faint = Color(0xFF808285),
        divider = Color(0xFF808285), dotOff = Color(0xFF999B9E), switchOff = Color(0xFFB5B6BD),
        secondary = Color(0xFFB5B6BD), knobRing = Color(0xFF808285), track = Color(0xFFB5B6BD),
        heat = Color(0xFFFF6914), amber = Color(0xFFFFB200), day = true,
    )

    /** Pure. */
    fun colours(day: Boolean): StockColours = if (day) Day else Night

    /** [look]'s: the car's greys, or the driver's own colours (ui/MyColors.kt). */
    fun colours(look: NovaLook): StockColours = look.stockColours ?: colours(look.palette.light)

    val colours: StockColours get() = colours(Themes.current)

    /** A chip of the app's own pages (Media's sources, a page's parts): lit like every bubble, else the grey of a control. */
    fun chip(on: Boolean): Color = colours.let { if (on) it.on else if (it.day) it.body else it.control }

    /** The car's set temperatures the colours run over: 17.5 °C is coldest, 32.5 °C hottest. */
    const val COLDEST = 17.5
    const val HOTTEST = 32.5

    private val COOL = Color(0xFF345EF3)
    private val MIDDLE_NIGHT = Color(0xFFEAEAEE)
    private val MIDDLE_DAY = Color(0xFF808285)
    private val WARM = Color(0xFFF67E73)
    private val HOT = Color(0xFFDB4536)
    private val GLOW_NIGHT = listOf(COOL, MIDDLE_NIGHT, WARM, HOT)
    private val GLOW_DAY = listOf(COOL, MIDDLE_DAY, WARM, HOT)
    private val RINGS = GLOW_DAY

    /** Pure: the foot and windshield glow at a set temperature. */
    fun glow(celsius: Double, day: Boolean): Color = ramp(celsius, if (day) GLOW_DAY else GLOW_NIGHT)

    /** Pure: the rings between a vent and its knob. */
    fun ring(celsius: Double): Color = ramp(celsius, RINGS)

    /** The glow's colour while the car's temperature isn't known: the middle stop, neither cold nor hot. */
    fun glowUnknown(day: Boolean): Color = if (day) MIDDLE_DAY else MIDDLE_NIGHT
    val ringUnknown: Color get() = MIDDLE_DAY

    /** Pure: [stops] at even steps over the car's range, straight lines between them (no NaN gets through: the middle). */
    private fun ramp(celsius: Double, stops: List<Color>): Color {
        if (celsius.isNaN()) return stops[1]
        val f = ((celsius - COLDEST) / (HOTTEST - COLDEST)).coerceIn(0.0, 1.0) * (stops.size - 1)
        val i = f.toInt().coerceAtMost(stops.size - 2)
        return mix(stops[i], stops[i + 1], (f - i).toFloat())
    }

    /** Red, green and blue each on a straight line (Compose's own lerp goes through Oklab, and past other shades on the way). */
    private fun mix(a: Color, b: Color, t: Float) =
        Color(a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t)
}

/** The look's text sizes. */
object StockType {
    val Small = 18.sp
    /** 18 of the Ocean's pixels, as the car's own words are: a part of a pixel more or less sets the letters unevenly there. */
    val Body = 22.5.sp
    val Title = 25.sp
    /** "Nothing is playing". */
    val Idle = 27.5.sp
    val Section = 30.sp
    val Page = 40.sp
    /** The open name of Settings over its page; on a small screen. */
    val PageTitle = 54.sp
    val PageSmall = 38.sp
    val Temp = 90.sp
}

/**
 * A heading's size: as it is in the car's own font, a tenth smaller in Sora (our stand-in runs that much wider, so the
 * words take the same room on both).
 */
fun stockHeading(size: TextUnit): TextUnit = if (AppFonts.heading(NovaLooks.Stock) !== Sora) size else size * .9f

private val PILL_INSET = 5.dp

/** A tap without Material's ripple: the look has none. */
@Composable
internal fun Modifier.stockTap(enabled: Boolean = true, role: Role = Role.Button, label: String? = null, onClick: () -> Unit): Modifier =
    clickable(remember { MutableInteractionSource() }, indication = null, enabled = enabled, role = role, onClickLabel = label, onClick = onClick)

/** A bubble's words. */
@Composable
internal fun StockWord(text: String, color: Color, size: TextUnit = StockType.Body, modifier: Modifier = Modifier, lines: Int = 1, font: FontFamily = Body) {
    Text(text, modifier, color = color, fontFamily = font, fontSize = size, fontWeight = FontWeight.Normal, textAlign = TextAlign.Center,
        maxLines = lines, softWrap = lines > 1, overflow = if (lines > 1) TextOverflow.Ellipsis else TextOverflow.Clip)
}

/**
 * Pure: a tab wide enough for its words at the stock body size: an average letter is about 11.5 dp in both fonts, with
 * 20 dp free on each side ([air]: both). Never narrower than [least].
 */
internal fun stockTabWidth(items: List<String>, least: Dp, air: Float = 40f): Dp =
    maxOf(least, ((items.maxOfOrNull { it.length } ?: 0) * 11.5f + air).dp)

/**
 * The look's choice: a black pill (white by day) with one bubble per choice, the chosen one periwinkle.
 * [selected] null: none is lit. As wide as [modifier] makes it; without a width, [minTab] a choice. When the choices
 * don't fit, the pill scrolls sideways.
 */
@Composable
fun StockSegments(
    items: List<String>, selected: Int?, modifier: Modifier = Modifier, height: Dp = 70.dp, minTab: Dp = 155.dp, onPick: (Int) -> Unit,
) = StockTabs(items, selected, modifier, height, minTab, Role.Tab, true, onPick)

@Composable
internal fun StockTabs(
    items: List<String>, selected: Int?, modifier: Modifier, height: Dp, minTab: Dp, role: Role, enabled: Boolean, onPick: (Int) -> Unit,
) {
    val c = Stock.colours
    val shape = RoundedCornerShape(height / 2)
    val least = remember(items, minTab) { stockTabWidth(items, minTab) }
    BoxWithConstraints(modifier) {
        val n = items.size.coerceAtLeast(1)
        val room = if (constraints.hasBoundedWidth) maxWidth else least * n
        // told how wide to be: the tabs share it; else just as wide as they need
        val tab = if (constraints.hasFixedWidth) maxOf(room / n, least) else least
        val scrolls = tab * n > room + 1.dp
        Box(Modifier.width(if (scrolls) room else tab * n).height(height).background(c.ground, shape)) {
            // clipped only while it scrolls: the moving words must not run over the round ends (one small pill)
            Row(if (scrolls) Modifier.fillMaxSize().clip(shape).horizontalScroll(rememberScrollState()) else Modifier.fillMaxSize()) {
                items.forEachIndexed { i, text -> StockBubble(text, i == selected, Modifier.width(tab).fillMaxHeight(), role, enabled) { onPick(i) } }
            }
        }
    }
}

/** One choice in a black pill: the whole tab takes the tap, the bubble sits 5 dp inside it. */
@Composable
internal fun StockBubble(text: String, on: Boolean, modifier: Modifier, role: Role, enabled: Boolean = true, font: FontFamily = Body, sign: Sign? = null, onClick: () -> Unit) {
    val c = Stock.colours
    Box(modifier.stockTap(enabled, role, onClick = onClick).semantics { selected = on }
        .drawBehind {
            if (on) {
                val g = PILL_INSET.toPx()
                val h = size.height - 2 * g
                drawRoundRect(c.on, Offset(g, g), Size(size.width - 2 * g, h), CornerRadius(h / 2))
            }
        }.padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
        val ink = if (on) c.onKey else c.ink.copy(alpha = if (enabled) 1f else .45f)
        if (sign == null) StockWord(text, ink, font = font) else Signed(sign, ink, BUBBLE_SIGN) { StockWord(text, ink, font = font) }
    }
}

private val BUBBLE_SIGN = 26.dp

/**
 * A choice in Settings: one black pill while its words fit ([StockTabs]), else the same bubbles in two rows (or as
 * many as it takes) in one black box. [selected] is empty when nothing is chosen, and may hold several.
 * [fills]: as wide as its place, where something under or over it ends on the same line. [fonts]: each word in its own.
 * [icons]: a sign before each word, where they have room ([RoomForSigns]).
 */
@Composable
fun StockChoices(
    items: List<String>, selected: Set<Int>, modifier: Modifier = Modifier, enabled: Boolean = true, many: Boolean = false, fills: Boolean = false,
    fonts: List<FontFamily>? = null, icons: List<Sign?>? = null, onPick: (Int) -> Unit,
) {
    if (icons == null) StockBubbles(items, selected, modifier, enabled, many, fills, fonts, onPick)
    else RoomForSigns(modifier) { signs ->
        if (signs) SignedBubbles(items, icons, selected, enabled, many, fonts, onPick) else StockBubbles(items, selected, Modifier, enabled, many, fills, fonts, onPick)
    }
}

/**
 * The same pill with a sign before each word: as wide as it is without them (its least width), each bubble by its own words, so a
 * short one gives its room to a long one. Only wider when the words need it; always one row.
 */
@Composable
private fun SignedBubbles(items: List<String>, signs: List<Sign?>, selected: Set<Int>, enabled: Boolean, many: Boolean, fonts: List<FontFamily>?, onPick: (Int) -> Unit) {
    val c = Stock.colours
    val height = if (LocalStockCompact.current) 60.dp else 70.dp
    androidx.compose.ui.layout.Layout({
        items.forEachIndexed { k, text ->
            StockBubble(text, k in selected, Modifier, if (many) Role.Checkbox else Role.RadioButton, enabled, fonts?.get(k) ?: Body, signs[k]) { onPick(k) }
        }
    }, Modifier.background(c.ground, RoundedCornerShape(height / 2))) { m, k ->
        val h = height.roundToPx()
        val own = m.map { it.maxIntrinsicWidth(h) + 16.dp.roundToPx() }
        val w = maxOf(k.minWidth, own.sum())
        val spare = (w - own.sum()) / m.size
        val tabs = m.mapIndexed { i, t -> t.measure(androidx.compose.ui.unit.Constraints.fixed(own[i] + spare, h)) }
        layout(w, h) { var x = 0; for (t in tabs) { t.placeRelative(x, 0); x += t.width } }
    }
}

@Composable
private fun StockBubbles(items: List<String>, selected: Set<Int>, modifier: Modifier, enabled: Boolean, many: Boolean, fills: Boolean, fonts: List<FontFamily>?, onPick: (Int) -> Unit) {
    val c = Stock.colours
    val role = if (many) Role.Checkbox else Role.RadioButton
    val small = LocalStockCompact.current
    BoxWithConstraints(if (fills) modifier.fillMaxWidth() else modifier.widthIn(max = 750.dp)) {
        val rows = if (small) stockRows(items, maxWidth, SMALL_AIR, 6) else stockRows(items, maxWidth)
        val across = rows.maxOf { it.size }
        val height = if (small) 60.dp else 70.dp
        // the pill is as wide as its place, or as its bubbles want, whichever is less (two short words stay a short pill, and so does one beside its name)
        val tab = if (fills) maxWidth / across else if (small) minOf(maxWidth / across, stockTabWidth(items, 88.dp, SMALL_AIR))
            else minOf(maxWidth / across, maxOf(stockTabWidth(items, 155.dp, 48f), if (items.size >= 3 && !LocalBeside.current) maxWidth / across else 0.dp))
        Column(Modifier.width(tab * across).background(c.ground, RoundedCornerShape(height / 2))) {
            var at = 0
            for (row in rows) {
                val first = at
                Row(Modifier.height(height)) {
                    row.forEachIndexed { i, text ->
                        val k = first + i
                        StockBubble(text, k in selected, Modifier.width(tab).fillMaxHeight(), role, enabled, fonts?.get(k) ?: Body) { onPick(k) }
                    }
                }
                at += row.size
            }
        }
    }
}

/** The air round a word in the one list of settings, where a choice shares its row with its name. */
private const val SMALL_AIR = 30f

/** Pure: the rows a choice of [items] is laid out in: up to four ([most]) side by side while their words fit [width], else fewer. */
internal fun stockRows(items: List<String>, width: Dp, air: Float = 40f, most: Int = 4): List<List<String>> {
    if (items.isEmpty()) return listOf(emptyList())
    val fits = (width / stockTabWidth(items, 0.dp, air)).toInt().coerceIn(1, most)
    if (items.size <= fits) return listOf(items)
    // even rows: five choices are three and two, not four and one
    val rows = (items.size + fits - 1) / fits
    val across = (items.size + rows - 1) / rows
    return items.chunked(across)
}

/**
 * The look's button: a periwinkle pill; [filled] false is the grey one beside it (Cancel, Back). [slim]: as
 * wide as its words, for a row of several or a single sign.
 */
@Composable
fun StockButton(text: String, modifier: Modifier = Modifier, filled: Boolean = true, slim: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) =
    StockPill(onClick, modifier, filled, enabled, slim) { StockWord(text, LocalContentColor.current) }

/** [StockButton] with any content (the app's own buttons, [NovaButton], bring their own words). The same periwinkle as the bubbles. */
@Composable
internal fun StockPill(onClick: () -> Unit, modifier: Modifier = Modifier, filled: Boolean = true, enabled: Boolean = true, slim: Boolean = false, content: @Composable RowScope.() -> Unit) {
    val c = Stock.colours
    val small = LocalStockCompact.current
    Row(modifier.press(enabled = enabled, onClick = onClick).alpha(if (enabled) 1f else .45f).heightIn(min = if (small) 60.dp else 70.dp).widthIn(min = if (slim) 70.dp else if (small) 100.dp else 120.dp)
        .background(if (filled) c.on else c.secondary, RoundedCornerShape(35.dp)).padding(horizontal = if (slim) 22.dp else if (small) 26.dp else 34.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        CompositionLocalProvider(LocalContentColor provides if (filled) c.onKey else c.onSecondary,
            LocalTextStyle provides TextStyle(fontFamily = Body, fontSize = StockType.Body, fontWeight = FontWeight.Normal, textAlign = TextAlign.Center)) {
            InButton { content() }
        }
    }
}

/** A bubble that is on or off by itself: a black pill of its own, the bubble in it while it is on. */
@Composable
internal fun StockChipBox(on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    val c = Stock.colours
    Box(modifier.padding(vertical = 8.dp).stockTap(enabled, Role.Checkbox, onClick = onClick).semantics { selected = on }.alpha(if (enabled) 1f else .45f)
        .height(70.dp).widthIn(min = 120.dp).background(c.ground, RoundedCornerShape(35.dp)).padding(PILL_INSET)
        .then(if (on) Modifier.background(c.on, RoundedCornerShape(30.dp)) else Modifier).padding(horizontal = 26.dp), contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalContentColor provides if (on) c.onKey else c.ink,
            LocalTextStyle provides TextStyle(fontFamily = Body, fontSize = StockType.Body, fontWeight = FontWeight.Normal)) { content() }
    }
}

/** Pure: the size of the switch's word. A long one ("Désactivé", "Zapnuto") is smaller, so that it stays in the bubble. */
internal fun switchWord(letters: Int, small: Boolean): TextUnit {
    val room = if (small) 5f else 6.5f
    return if (letters <= room) StockType.Body else StockType.Body * (room / letters)
}

/**
 * The stock switch: a black pill (white by day), 180 x 70, with one bubble that carries the word: grey "Off" at the
 * left, periwinkle "On" at the right. The bubble slides over; what moves is read while drawing only.
 */
@Composable
fun StockSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = Stock.colours
    val at = animateFloatAsState(if (checked) 1f else 0f, tween(180), label = "stock switch")
    val toggle = if (onCheckedChange == null) Modifier
        else Modifier.toggleable(checked, remember { MutableInteractionSource() }, indication = null, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
    val small = LocalStockCompact.current
    Box(modifier.then(toggle).alpha(if (enabled) 1f else .45f).size(if (small) 150.dp else 180.dp, if (small) 60.dp else 70.dp).background(c.ground, RoundedCornerShape(35.dp)).padding(PILL_INSET)) {
        Box(Modifier.size(if (small) 80.dp else 100.dp, if (small) 50.dp else 60.dp).graphicsLayer { translationX = at.value * (if (small) 60.dp else 70.dp).toPx() }
            .drawBehind { drawRoundRect(lerp(c.switchOff, c.on, at.value), cornerRadius = CornerRadius(size.height / 2)) },
            contentAlignment = Alignment.Center) {
            // the word belongs to TalkBack's "on" / "off" already
            val word = if (checked) "On" else "Off"
            StockWord(word, if (checked) c.onKey else c.onSwitchOff, switchWord(Lang.t(word).length, small))
        }
    }
}

/**
 * Where one types what to look for, on every page the same: the black pill (white by day), its [hint] in the quiet
 * colour until something stands there. [onSearch]: the keyboard's own search key. [onClear]: a cross at its end empties it.
 */
@Composable
fun StockSearch(value: String, onValueChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClear: (() -> Unit)? = null, onSearch: () -> Unit = {}) {
    val c = Stock.colours
    BasicTextField(value, onValueChange, modifier.height(70.dp).background(c.ground, RoundedCornerShape(35.dp)).semantics { contentDescription = hint }, enabled = enabled, singleLine = true,
        textStyle = TextStyle(color = c.ink, fontFamily = Body, fontSize = StockType.Body), cursorBrush = SolidColor(c.ink),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        decorationBox = { field ->
            val clear = onClear?.takeIf { value.isNotEmpty() }
            Box(Modifier.fillMaxSize().padding(start = 30.dp, end = if (clear != null) 0.dp else 30.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(hint, color = c.quiet, fontFamily = Body, fontSize = StockType.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box(Modifier.padding(end = if (clear != null) 70.dp else 0.dp)) { field() }
                if (clear != null) Box(Modifier.align(Alignment.CenterEnd).size(70.dp).stockTap(onClick = clear).semantics { contentDescription = "Clear" }.drawBehind {
                    val r = 9.dp.toPx(); val m = Offset(size.width / 2 - 4.dp.toPx(), size.height / 2)
                    for (d in listOf(1f, -1f)) drawLine(c.ink, Offset(m.x - r, m.y - r * d), Offset(m.x + r, m.y + r * d), 3.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
                })
            }
        })
}

/**
 * A number in the stock shape: the black pill with a minus and a plus bubble and the value between them, grey as an "Off"
 * bubble (periwinkle is for what is on or chosen). A side with nothing further that way is darker and does nothing.
 * [widest]: values that are words; the pill has room for each, so it keeps its width.
 */
@Composable
fun StockStepper(value: String, modifier: Modifier = Modifier, less: String = "Less", more: String = "More", canLess: Boolean = true, canMore: Boolean = true, widest: List<String> = emptyList(), onStep: (Boolean) -> Unit) {
    val c = Stock.colours
    val small = LocalStockCompact.current
    Row(modifier.background(c.ground, RoundedCornerShape(35.dp)).height(if (small) 60.dp else 70.dp).padding(PILL_INSET), verticalAlignment = Alignment.CenterVertically) {
        StepBubble(false, less, canLess) { onStep(false) }
        val room = Modifier.widthIn(min = if (small) 110.dp else 130.dp).padding(horizontal = 12.dp)
        OneWidth(widest, word = { StockWord(it, c.ink, modifier = room) }) { StockWord(value, c.ink, modifier = room) }
        StepBubble(true, more, canMore) { onStep(true) }
    }
}

@Composable
private fun StepBubble(plus: Boolean, label: String, can: Boolean, onClick: () -> Unit) {
    val c = Stock.colours
    val fill = if (can) c.switchOff else if (!c.day) c.secondary else c.body
    val small = LocalStockCompact.current
    Box(Modifier.press(enabled = can, onClick = onClick).size(if (small) 80.dp else 100.dp, if (small) 50.dp else 60.dp).background(fill, RoundedCornerShape(30.dp))
        .semantics { contentDescription = label }
        .drawBehind {
            // drawn, not a letter: the fonts sit their signs at different heights
            val w = 3.dp.toPx(); val r = 10.dp.toPx(); val m = Offset(size.width / 2, size.height / 2)
            val ink = if (can) c.onSwitchOff else c.ink.copy(alpha = .5f)
            drawRoundRect(ink, Offset(m.x - r, m.y - w / 2), Size(2 * r, w), CornerRadius(w / 2))
            if (plus) drawRoundRect(ink, Offset(m.x - w / 2, m.y - r), Size(w, 2 * r), CornerRadius(w / 2))
        }) { Spacer(Modifier) }
}

/** A settings page on a small screen (not the Ocean's own): its options' names are one step smaller. */
internal val LocalStockNarrow = androidx.compose.runtime.staticCompositionLocalOf { false }

/** An option's name, as the stock pages write it: big and bold ([page]: the settings page's 40, else a page's 30). */
@Composable
internal fun StockHeading(text: String, modifier: Modifier = Modifier, page: Boolean = false, color: Color = Stock.colours.ink, align: TextAlign? = null) {
    val large = page && !LocalStockNarrow.current && !LocalStockCompact.current
    Text(text, modifier, color = color, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = stockHeading(if (large) StockType.Page else if (LocalStockCompact.current) StockType.Title else StockType.Section),
        lineHeight = if (large) 48.sp else 38.sp, textAlign = align)
}

/** The short plain line under an option's name. [small]: as in the one list of settings. */
@Composable
internal fun StockLine(text: String, modifier: Modifier = Modifier, color: Color = Stock.colours.ink, align: TextAlign? = null, small: Boolean = false) =
    StockLine(androidx.compose.ui.text.AnnotatedString(text), modifier, color, align, small)

/** The same with numbers that change while it is there (LiveNumbers.kt). */
@Composable
internal fun StockLine(text: androidx.compose.ui.text.AnnotatedString, modifier: Modifier = Modifier, color: Color = Stock.colours.ink, align: TextAlign? = null, small: Boolean = false) {
    Text(text, modifier, color = color, fontFamily = Body, fontSize = if (small) StockType.Small else StockType.Body, lineHeight = if (small) 24.sp else 28.sp, textAlign = align)
}

/** The room under an option; a page with many of them gives less (ui/StockPages.kt, StockSpread). */
internal val StockAir = 44.dp
internal val LocalStockAir = androidx.compose.runtime.staticCompositionLocalOf { StockAir }
/** Set round an option that has a whole row to itself: its control stands at the row's middle, beside the words. */
internal val LocalStockFlat = androidx.compose.runtime.staticCompositionLocalOf { false }

/**
 * One option as the stock pages lay it out: its name as a big heading, one short plain line, then its control (whose
 * pill starts 10 dp further left than the words, as there). Settings has its own: [StockSettingAs].
 */
@Composable
fun StockOption(title: String, line: String?, modifier: Modifier = Modifier, control: (@Composable () -> Unit)? = null) {
    if (control != null && LocalStockFlat.current) {
        Row(modifier.fillMaxWidth().padding(bottom = LocalStockAir.current), horizontalArrangement = Arrangement.spacedBy(30.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                StockHeading(title)
                if (!line.isNullOrBlank()) StockLine(line, Modifier.padding(top = 8.dp))
            }
            Box(Modifier.weight(1f)) { control() }
        }
        return
    }
    Column(modifier.padding(bottom = LocalStockAir.current).settingsRow(title)) {
        StockHeading(title, Modifier.padding(start = 10.dp))
        if (!line.isNullOrBlank()) StockLine(line, Modifier.padding(start = 10.dp, top = 8.dp))
        if (control != null) Box(Modifier.padding(top = 18.dp)) { control() }
    }
}
