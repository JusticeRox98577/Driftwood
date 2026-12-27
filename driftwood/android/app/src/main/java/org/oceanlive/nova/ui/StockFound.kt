package org.oceanlive.nova.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/*
 * The settings search (ui/SettingsSearch.kt) in OV Oops: where each thing stands under its nine names, on a first view,
 * behind "More" or in the one list, and the search's own key, field and results in this look's shape and type.
 */

/**
 * What an option of the first views says under its name, and other words for it. [door]: it is only the way to its section,
 * or to the row [to] in it, which the search has itself: then this is one more name for that one, and no result of its own.
 * [own]: its line on the page changes with the car ("3 saved"), so this one is only the search's and says what the option is.
 */
internal class OptionSaid(val line: String, val words: String = "", val door: Boolean = false, val to: String? = null, val own: Boolean = false)

internal object StockFound {
    /** Every option of the first views (SettingsSearchTest: none is missing, and each line is the one on the page). */
    val OPTIONS: Map<StockFirst, OptionSaid> by lazy {
        mapOf(
            StockFirst.SIDE to OptionSaid("Puts the menu and the controls on your side", "left right hand rhd lhd steering wheel"),
            StockFirst.QUICK to OptionSaid("Swipe down from the top for quick buttons", "control center shade pull down"),
            StockFirst.UNITS to OptionSaid("For distance and speed, everywhere", "miles kilometers km mi mph metric imperial"),
            StockFirst.CLOSE to OptionSaid("Closes apps you have left", "kill recent memory ram"),
            StockFirst.MOTION to OptionSaid("Moving glow and animations", "slow fast performance"),
            StockFirst.START to OptionSaid("Opens your apps by itself when you get in", "autostart", door = true),
            StockFirst.BUTTONS to OptionSaid("Give a button another job", "", door = true),
            StockFirst.LIGHTS to OptionSaid("Light behind the floating buttons", "brightness backlight"),
            StockFirst.AMBIENT to OptionSaid("The coloured light in the cabin", "interior lamps colored"),

            StockFirst.WARN to OptionSaid("Turn off the ISA chime and the other alert-only driver warnings", "isa speed limit adas blind spot cross traffic driver attention warning chime tsr", door = true),
            StockFirst.STAY to OptionSaid("Keeps your pages usable out of Park", "drive overlay lock"),
            StockFirst.TURN to OptionSaid("Signal below 14 km/h (9 mph) and that side's camera opens", "cameras blinker indicator blind spot parking"),
            StockFirst.LIMIT to OptionSaid("Charging stops here. In Park only", "charging percent soc maximum target battery"),
            StockFirst.RESERVE to OptionSaid("Battery left at the end of a trip", "arrival reserve percent route planner"),
            StockFirst.MIN_KW to OptionSaid("The slowest charger a trip may use", "kw power fast route planner"),
            StockFirst.PRICE to OptionSaid("For one kWh, to say what charging costs", "price per kwh cost money tariff"),
            StockFirst.ROAD to OptionSaid("The lanes and cars around you, on the home page", "adas radar driver assist"),
            StockFirst.STOPS to OptionSaid("Battery left when you get to a charger", "charging stops percent route planner"),
            StockFirst.HISTORY to OptionSaid("Trips and charges are kept here by themselves", "trips log journeys drives charges"),

            StockFirst.FROM to OptionSaid("The apps on this screen, or your phone", "media source bluetooth audio songs"),
            StockFirst.COVER to OptionSaid("Finds a song's picture; artist and title go to Apple", "album artwork"),
            StockFirst.KARAOKE to OptionSaid("The words of the song in place of its cover", "lyrics sing text"),
            StockFirst.PAUSE to OptionSaid("Stops for a voice command, then carries on", "listening microphone duck"),
            StockFirst.KEYS to OptionSaid("Volume, temperature, fan, Home and the scroll wheel", "steering wheel knob roller hardware"),
            StockFirst.AUTOKIT to OptionSaid("The car's keys work while AutoKit is in front", "dongle carplay"),
            StockFirst.SOUND to OptionSaid("Equalizer, and where it plays", "bass treble surround", door = true),
            StockFirst.PLAYING to OptionSaid("Lets Driftwood see the song and its keys", "notification access media song allow", own = true),

            StockFirst.WIFI to OptionSaid("Your phone's hotspot, or the network at home", "", door = true),
            StockFirst.BLUETOOTH to OptionSaid("Your phone, for music", "pair phone connect audio"),
            StockFirst.PHONE_TRIPS to OptionSaid("A trip you send starts by itself", "send destination account sync"),
            StockFirst.COASTPLAY to OptionSaid("CarPlay and Android Auto", "carplay apple iphone android auto install update"),
            StockFirst.ABRP to OptionSaid("Battery and speed for A Better Routeplanner", "telemetry a better route planner iternio token"),
            StockFirst.SEND to OptionSaid("Sends a file from your phone to this screen", "upload transfer apk photo document"),

            StockFirst.THEME to OptionSaid("How your screen looks", "look skin appearance ov oops driftwood ocean"),
            StockFirst.DAY_NIGHT to OptionSaid("Follows the sun, or stays how you like it", "dark mode light bright automatic"),
            StockFirst.BRIGHTNESS to OptionSaid("The center screen follows the light outside", "bright dim auto light sensor", own = true),
            StockFirst.LAYOUT to OptionSaid("Nine pages, or all in one list to scroll", "layout one list pages long scroll"),
            StockFirst.DIRECTIONS to OptionSaid("Your next turn behind the wheel", "driver display cluster navigation turns arrows"),
            StockFirst.SCREEN to OptionSaid("Which way it stands", "landscape portrait rotate turn orientation"),
            StockFirst.SLEEP to OptionSaid("How long the center screen stays ready after you leave", "timeout standby awake off"),
            StockFirst.STRIP to OptionSaid("Driftwood's looks like the car's own. Slide it sideways for more", "climate strip temperature fan display fisker"),
            StockFirst.PAGES to OptionSaid("Hide what you don't use", "menu tabs", door = true),
            StockFirst.SHORTCUTS to OptionSaid("Up to four of your own, on Home behind More", "", door = true),

            StockFirst.DRIVER to OptionSaid("Who is driving now", "profile switch user person change"),
            StockFirst.ASK to OptionSaid("When the car starts", "profile question who"),
            StockFirst.PICTURE to OptionSaid("Letters, an icon or an emoji, in your color", "photo avatar initials profile"),
            StockFirst.ADD to OptionSaid("Own theme, places and settings", "", door = true, to = "Add a driver"),
            StockFirst.MY_CLIMATE to OptionSaid("The air the way you like it, saved for you", "temperature saved own profile seat heat", own = true),
            StockFirst.PLACES to OptionSaid("The places you gave a star", "home and work address favourites saved star navigate", own = true),
            StockFirst.ACCOUNT to OptionSaid("For maps, trips from your phone and the copilot", "login email code", door = true),

            StockFirst.COMMANDS to OptionSaid("Tap the microphone and talk", "speech speak assistant"),
            StockFirst.WAKE to OptionSaid("Start by saying it, no tap needed", "wake word hands free listen"),
            StockFirst.REPLIES to OptionSaid("Says the answer out loud", "talk aloud tts"),
            StockFirst.NATURAL to OptionSaid("A more human voice; replies go online to be spoken", "online speaker ai"),
            StockFirst.COPILOT to OptionSaid("Answers your questions about the trip and the car", "ai assistant chat claude"),
            StockFirst.MODEL to OptionSaid("Needed for voice commands, downloaded once", "", door = true, to = "Voice model"),
            StockFirst.MICROPHONE to OptionSaid("Checks it in a few seconds", "", door = true, to = "Microphone"),
            StockFirst.SAY to OptionSaid("Every voice command, in words", "help examples list phrases"),

            StockFirst.VERSION to OptionSaid("Your version, what's new, and Check now", "version number build what's new notes update check now", own = true),
            StockFirst.AUTO_UPDATE to OptionSaid("Gets new versions for you, in Park", "automatic install"),
            StockFirst.BETA to OptionSaid("New things early, less tested", "channel test early"),
            StockFirst.BRIDGE to OptionSaid("The small app that reads the car: its version, and Update now", "vehicle data vhal injector update install restart", own = true),
            StockFirst.HELP to OptionSaid("Every page and setting explained", "guide manual questions how"),
            StockFirst.TOUR to OptionSaid("The first steps again", "tutorial welcome introduction"),
            StockFirst.LAUNCHER to OptionSaid("Hides Fisker's own home app, or brings it back", "", door = true),
            StockFirst.CHARGER_KEY to OptionSaid("From Open Charge Map, free: which chargers work", "charger status", door = true, to = "Open Charge Map key"),
            StockFirst.DEVELOPER to OptionSaid("Tools for testing", "", door = true, to = "Developer options"),

            StockFirst.V12 to OptionSaid("Tells you when it gets weak", "12v small starter low voltage alert"),
            StockFirst.SEATS to OptionSaid("Warms your seat when it is cold outside", "seat heat heater winter"),
            StockFirst.TIRES to OptionSaid("Use this after filling your tires. In Park only", "tire pressures", door = true),
            StockFirst.CAMPING to OptionSaid("For a night in the car. In Park only", "", door = true),
            StockFirst.CAR_DATA to OptionSaid("Where Driftwood gets the car's numbers from", "source obd bluetooth adapter sample demo", own = true),
            StockFirst.AUTO_CLIMATE to OptionSaid("Presses AUTO on Fisker's climate page once, in Park", "ac air conditioning hvac"),
            StockFirst.CODES to OptionSaid("What a code means", "fault codes", door = true),
            StockFirst.FISKER to OptionSaid("Lights, doors and the rest", "car locks mirrors factory"),
        )
    }

    /** Pure: the options there are [here]: those of the first views, in the one list the ones it has besides its sections. */
    fun options(here: SettingsHere): List<StockFirst> {
        val sections = SettingsIndex.entries.filter { it.row == null && !it.dev && it.page == null && it.offered(here) }.map { it.section }
        return StockName.entries.flatMap { n -> StockFirst.of(n, here.icc, here.pages) { g -> sections.any { it.equals(g, ignoreCase = true) } } }
            .filter { !here.list || it in StockFirst.TOP || it in StockFirst.END }
    }

    /**
     * Pure: what there is to find in OV Oops' Settings, each thing once and where it really stands. A row that a first view
     * already has is that option, and its other words go to it; a section that is whole on a first view likewise; and an
     * option that only leads to a section is one more name for that section.
     */
    fun entries(here: SettingsHere): List<SettingsEntry> =
        last?.takeIf { it.first == here }?.second ?: made(here).also { last = here to it }
    /** Kept while it stays the same car and page: with every letter typed the search asks again. */
    @Volatile private var last: Pair<SettingsHere, List<SettingsEntry>>? = null

    private fun made(here: SettingsHere): List<SettingsEntry> {
        val options = options(here)
        val more = HashMap<Any, MutableList<String>>()          // other words, by option or by section and row
        fun also(key: Any, vararg words: String) { more.getOrPut(key) { ArrayList() } += words }
        fun key(section: String, row: String?) = section.lowercase() to row
        val out = ArrayList<SettingsEntry>()

        val rows = SettingsIndex.entries.filter { it.offered(here) }
        for (e in rows) if (!e.dev && e.page == null) {
            val o = e.oops
            val whole = options.firstOrNull { it.whole && it.group.equals(e.section, ignoreCase = true) }
            val title = o?.title ?: e.row
            val first = (o?.first ?: whole?.takeIf { e.row == null || title.equals(it.title, ignoreCase = true) })?.takeIf { it in options }
            when {
                first != null -> {
                    also(first, e.title, e.words)
                    o?.rest?.let { out += e.there(here, first.title, it) }
                }
                e.row != null && title.equals(e.section, ignoreCase = true) -> also(key(e.section, null), e.title, e.words)
                // beside an option of the same name it says what else is there
                else -> out += e.there(here, title, o?.tells?.takeIf { options.any { f -> f.title == (title ?: e.section) } } ?: o?.line ?: stockLine(e.about), (o?.within ?: whole)?.takeIf { it in options })
            }
        }
        for (o in options) {
            val said = OPTIONS.getValue(o)
            if (said.door) also(key(o.group!!, said.to), o.title, said.words)
            else out += SettingsEntry(o.group ?: o.title, o.title, said.line, said.words, null, false, where = o.under.label, first = o) { true }
        }
        val order = StockName.entries.map { it.label }
        // in the order of the names; the first views' options (each before what stands in it) before what is behind "More"
        val sorted = out.sortedWith(compareBy({ e -> e.first == null }, { e -> order.indexOf(e.place.substringBefore(STEP)) }, { it.first != null && it.first.title != it.row }))
        return sorted.map { e -> (more[e.first?.takeIf { it.title == e.row } ?: key(e.section, e.row)])?.let { w -> e.with(w.joinToString(" ")) } ?: e } +
            // these are in no name of Settings; some are behind another page's "More"
            rows.filter { it.page != null }.map { e -> if (e.page!!.part != StockMore.MORE) e else e.with("", e.place + STEP + MORE) } + rows.filter { it.dev }
    }

    /** This one as OV Oops has it: [title] with [line], in the first view's option [first] or in its section. */
    private fun SettingsEntry.there(here: SettingsHere, title: String?, line: String, first: StockFirst? = null): SettingsEntry {
        val name = StockName.of(outer ?: section).label
        val where = if (first != null) listOf(first.under.label, first.title) else listOfNotNull(name, MORE.takeIf { !here.list }, outer, section.takeIf { title != null })
        return SettingsEntry(section, title, line, words, outer, false, also = row.orEmpty(), where = where.joinToString(STEP), first = first) { true }
    }

    private fun SettingsEntry.with(also: String, where: String = place) = SettingsEntry(section, row, about, words, outer, false, page, also = also, where = where, first = first) { true }

    private const val MORE = "More"
    const val STEP = " › "
}

/** The strip at a settings page's top that the search's key stands in. */
internal val StockFindStrip = 92.dp
/** The same on a small screen, where the page begins under it. */
internal val StockFindStripSmall = 66.dp

/** The search's key: the magnifier on a square of the stock shape, at the right of a page's top. */
@Composable
internal fun StockFindKey(modifier: Modifier = Modifier, small: Boolean = false, onClick: () -> Unit) {
    val c = Stock.colours
    // by day a key on the light card is a shade darker, as the names' column is
    Box(modifier.press(onClick = onClick).size(if (small) 50.dp else 64.dp).background(if (c === Stock.Night) c.control else c.body, RoundedCornerShape(if (small) 14.dp else 18.dp)).semantics { contentDescription = "Search settings" }
        .drawBehind {
            // drawn as thick as the chevrons and the dots of "More"
            val w = 4.dp.toPx(); val r = size.width * .17f; val m = Offset(size.width * .455f, size.height * .455f); val k = r * .7071f
            drawCircle(c.ink, r, m, style = Stroke(w))
            drawLine(c.ink, Offset(m.x + k + w * .35f, m.y + k + w * .35f), Offset(size.width * .7f, size.height * .7f), w, StrokeCap.Round)
        })
}

/**
 * The strip with the search's key over a page that scrolls under it: nothing of it shows while the page stands at its top,
 * where its first heading is beside the key; [gone] (0 to 1) of the way down it is the card's own colour, so that no control
 * ever lies under the key. A drag on it goes on to the page ([drags]).
 */
@Composable
internal fun BoxScope.StockFindOver(gone: () -> Float, drags: ScrollableState, onClick: () -> Unit) {
    val card = Stock.colours.card
    val away by remember(gone) { derivedStateOf { gone() >= 1f } }
    val small = LocalStockNarrow.current
    val high = if (small) StockFindStripSmall else StockFindStrip
    Box(Modifier.align(Alignment.TopStart).padding(end = 14.dp).fillMaxWidth().height(high).graphicsLayer { alpha = if (small) 1f else gone().coerceIn(0f, 1f) }.background(card)
        // what lies under it can't be seen, so it isn't tapped either
        .then(if (away || small) Modifier.scrollable(drags, Orientation.Vertical, reverseDirection = true) else Modifier))
    StockFindKey(Modifier.align(Alignment.TopEnd).padding(top = if (small) 8.dp else 14.dp, end = if (small) 14.dp else 24.dp), small, onClick)
}

/** How far a page's top has gone under the strip. (Of the list's first heading, which stands in it, only a hair is left as a row: the next one counts too.) */
internal fun ScrollState.goneUnder(px: Float): Float = value / px
internal fun LazyListState.goneUnder(px: Float): Float = layoutInfo.visibleItemsInfo.firstOrNull()?.takeIf { it.index <= 1 }?.let { -it.offset / px } ?: if (firstVisibleItemIndex > 1) 1f else 0f

/** The results in OV Oops: the option's name as its page writes it, over it where that is, under it its line. */
@Composable
internal fun StockFoundList(query: String, hits: List<SettingsEntry>?, modifier: Modifier = Modifier, onPick: (SettingsEntry) -> Unit) {
    val c = Stock.colours
    LazyColumn(modifier.fillMaxWidth()) {
        if (query.length < 2) item(key = "hint") { StockLine("Type a word, like heat, camera or dark", Modifier.padding(start = 10.dp, top = 26.dp), NovaColors.Muted) }
        else if (hits?.isEmpty() == true) item(key = "none") { StockLine("Nothing found for \"$query\". Try a shorter word", Modifier.padding(start = 10.dp, top = 26.dp)) }
        if (query.length >= 2) items(hits.orEmpty()) { e ->
            Row(Modifier.fillMaxWidth().padding(top = 12.dp).stockTap { onPick(e) }.background(c.body, RoundedCornerShape(20.dp)).padding(start = 24.dp, end = 26.dp, top = 15.dp, bottom = 17.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(e.place, color = NovaColors.Muted, fontFamily = Body, fontSize = StockType.Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(e.title, Modifier.padding(top = 2.dp), color = c.ink, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = stockHeading(StockType.Title), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (e.about.isNotEmpty()) Text(e.about, Modifier.padding(top = 3.dp), color = c.ink, fontFamily = Body, fontSize = StockType.Small, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Box(Modifier.padding(start = 20.dp).size(10.dp, 20.dp).drawBehind {
                    val p = Path().apply { moveTo(0f, 0f); lineTo(size.width, size.height / 2); lineTo(0f, size.height) }
                    drawPath(p, c.ink, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                })
            }
        }
        item(key = "end") { Spacer(Modifier.height(40.dp)) }
    }
}

/** Developer tools and what else is a page of its own in Settings: the car's header with the way back, the search's key at its right, the sections under it. */
@Composable
internal fun StockToolsPage(title: String, search: SettingsSearchState, here: () -> SettingsHere, toDev: (Boolean) -> Unit, onBack: () -> Unit, content: @Composable () -> Unit) {
    val c = Stock.colours
    BoxWithConstraints(Modifier.fillMaxSize().background(c.body, RoundedCornerShape(20.dp))) {
        val tall = maxHeight >= 560.dp
        Column(Modifier.fillMaxSize()) {
            StockBackHeader(title, tall = tall, end = { StockFindKey(Modifier.padding(end = if (tall) 24.dp else 14.dp), !tall) { search.show() } }, onBack = onBack)
            content()
        }
        if (search.open) StockFindPage(search, here, toDev, wide = maxWidth >= 900.dp)
    }
}

/** The open search over a page: the field where the key was, and the results. [beside]: the names stay at its left, so only its right corners are round. */
@Composable
internal fun StockFindPage(search: SettingsSearchState, here: () -> SettingsHere, toDev: (Boolean) -> Unit, wide: Boolean = true, beside: Boolean = false) {
    val left = if (beside) 0.dp else 20.dp
    // the page under it isn't there for a finger meanwhile
    Column(Modifier.fillMaxSize().background(Stock.colours.card, RoundedCornerShape(topStart = left, bottomStart = left, topEnd = 20.dp, bottomEnd = 20.dp)).pointerInput(Unit) {}.padding(start = if (wide) 30.dp else 12.dp, end = if (wide) 24.dp else 12.dp)) {
        SearchPane(search, here(), toDev = toDev)
    }
}
