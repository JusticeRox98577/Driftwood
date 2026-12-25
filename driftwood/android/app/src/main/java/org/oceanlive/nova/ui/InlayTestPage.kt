package org.oceanlive.nova.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.InlayCard
import org.oceanlive.nova.icc.InlaySession
import org.oceanlive.nova.icc.InlayTest
import org.oceanlive.nova.icc.InlayTestRules
import org.oceanlive.nova.icc.InlayTestRules.Look
import org.oceanlive.nova.icc.InlayTestRules.Seen

/** The driver display test over all of Driftwood while it is open, in the app and in its floating window (icc/InlayTest.kt does the work). */
@Composable
fun InlayTestHost() {
    if (LocalInspectionMode.current) return
    val open by InlayTest.open.collectAsState()
    if (!open) return
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val me = Any()
        val watch = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_START) InlayTest.on(me) else if (e == Lifecycle.Event.ON_STOP) InlayTest.off(me)
        }
        lifecycle.addObserver(watch)                            // (says ON_START at once when it is started already)
        onDispose { lifecycle.removeObserver(watch); InlayTest.off(me) }
    }
    // the screen stays on while the driver looks at the other one
    val window = LocalView.current
    DisposableEffect(window) { val was = window.keepScreenOn; window.keepScreenOn = true; onDispose { window.keepScreenOn = was } }
    // nothing of Driftwood's over the car's rear camera
    val reversing = Driving.reversing(Hub.state.collectAsState().value.vehicle)
    LaunchedEffect(reversing) { if (reversing) InlayTest.leave() }
    val tab by OpenTab.flow.collectAsState()
    val openedOn = remember { tab }
    LaunchedEffect(tab) { if (tab != openedOn) InlayTest.leave() }
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { InlayTest.leave() }
    val st by InlayTest.state.collectAsState()
    val lift by DockLift.flow(context).collectAsState()
    InlayTestScreen(st, lift) { act ->
        when (act) {
            is InlayAct.Pick -> InlayTest.pick(act.look)
            InlayAct.Tick -> InlayTest.tickBox()
            InlayAct.Start -> InlayTest.start()
            InlayAct.Stop -> InlayTest.stop()
            is InlayAct.Field -> InlayTest.tapped(act.name)
            InlayAct.Nothing -> InlayTest.nothing()
            is InlayAct.Clear -> InlayTest.clear(act.yes)
            InlayAct.Send -> InlayTest.send()
            InlayAct.Over -> InlayTest.over()
            InlayAct.Close -> InlayTest.leave()
        }
    }
}

/** What a tap on the page does. */
internal sealed interface InlayAct {
    data class Pick(val look: Look) : InlayAct
    data object Tick : InlayAct
    data object Start : InlayAct
    data object Stop : InlayAct
    data class Field(val name: String) : InlayAct
    data object Nothing : InlayAct
    data class Clear(val yes: Boolean) : InlayAct
    data object Send : InlayAct
    data object Over : InlayAct
    data object Close : InlayAct
}

/** Read at arm's length, and the same in every look. */
private object TestType {
    val Count = 60.sp
    val Name = 46.sp
    val Key = 40.sp
    val Words = 33.sp
    val Small = 29.sp
}

/** Pure: what stands over the fields: which look they are tapped for, while the card is [up] or after it. */
internal fun inlayFieldsTitle(l: Look, up: Boolean): String = "${l.label}: tap every field you ${if (up) "see" else "saw"} on the driver display"

/** Pure: the one thing to do next, for a driver who is alone with this page. */
internal fun inlayNext(st: InlaySession.State): String {
    val seen = st.seen[st.look]
    return when {
        st.looking -> "One moment"
        st.up -> if (seen?.said == true) "Seen it all? Press Stop" else "Look at the driver display"
        !st.begun -> "A card with the fields A1 to H3 comes up there. You may see none of it"
        st.goes == 0 -> "Try again, or send the result"
        seen?.said != true -> "Now tap what you saw, or none of it"
        seen.clear == null -> "Now answer the question under the fields"
        !st.done -> "Now send the result"
        // what was sent stays, and the next look goes out together with it
        st.seen[Look.CHARGING]?.said != true -> "All sent. Run it once more while charging"
        else -> "All sent"
    }
}

/**
 * From the top down in the order it is done. Turned, in two columns: Stop has to be in sight without scrolling while the card
 * is up. [lift]: as for the Cameras page: how much of the foot is behind the climate strip's housing.
 */
@Composable
internal fun InlayTestScreen(st: InlaySession.State, lift: Int = DockLift.DEFAULT, act: (InlayAct) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(NovaColors.Deep).pointerInput(Unit) { }, contentAlignment = Alignment.TopCenter) {   // takes the touches: nothing under it is tapped
        val turned = maxWidth > maxHeight
        val gap = Arrangement.spacedBy(if (turned) 16.dp else 24.dp)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 40.dp, end = 40.dp, top = 24.dp, bottom = (lift + 20).dp).then(if (turned) Modifier else Modifier.widthIn(max = 1270.dp)), verticalArrangement = gap) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Driver display test", Modifier.weight(1f), fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = TestType.Name, color = NovaColors.Ink, maxLines = 1)
                TestKey("Close", Modifier.widthIn(min = 230.dp), small = true) { act(InlayAct.Close) }
            }
            if (turned) Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = gap) { Warnings(); LookPart(st, act); GoPart(st, act) }
                Column(Modifier.weight(1f), verticalArrangement = gap) { FieldsPart(st, act); ClearPart(st, act); SendPart(st, act) }
            } else { Warnings(); LookPart(st, act); GoPart(st, act); FieldsPart(st, act); ClearPart(st, act); SendPart(st, act) }
        }
    }
}

@Composable
private fun Warnings() = Column(Modifier.fillMaxWidth().background(tile(), rounded(24.dp)).padding(horizontal = 32.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Words("Only in Park. Watch the driver display.")
    Words("If it looks wrong, press Stop. Still wrong: lock the car and let it sleep.")
    Words("Don't drive before it looks normal.")
    Words("${InlayTestRules.LASTS_MS / 1000} seconds at most: Android's picture there is 40 lines too high.")
}

/** The looks the driver display can have, each with what was tapped for it. */
@Composable
private fun LookPart(st: InlaySession.State, act: (InlayAct) -> Unit) = Part {
    Words("What does the driver display show now?", bold = true)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        for (l in Look.entries) TestKey(l.label, Modifier.weight(1f), lit = l == st.look, small = true, line = (st.seen[l] ?: Seen()).short) { act(InlayAct.Pick(l)) }
    }
    Under("Run it once more with a trip running.  Run it once more while charging.")
}

/** Start, and Stop in the same place: the largest key of the page. */
private val GO_HIGH = 172.dp

/** The driver's own tick and Start; while the card is up, in their place, the countdown and Stop. */
@Composable
private fun GoPart(st: InlaySession.State, act: (InlayAct) -> Unit) = Part {
    if (st.up || st.looking) {
        Row(Modifier.fillMaxWidth().heightIn(min = 104.dp).background(tile(), rounded(24.dp)).padding(horizontal = 32.dp), verticalAlignment = Alignment.CenterVertically) {
            if (st.up) Text("${st.left} s", Modifier.widthIn(min = 170.dp), fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = TestType.Count, color = NovaColors.Ink, maxLines = 1)
            Text(inlayNext(st), Modifier.weight(1f), fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = TestType.Key, lineHeight = TestType.Name, color = NovaColors.Cyan)
        }
        TestKey("Stop", Modifier.fillMaxWidth().heightIn(min = GO_HIGH), lit = true) { act(InlayAct.Stop) }
        Under(st.picture ?: " ")                                   // (always a line: nothing under it moves)
    } else {
        val may = st.blocked == null && !st.sending
        Tick("I am in Park and looking at the driver display", st.ticked, enabled = may) { act(InlayAct.Tick) }
        TestKey(if (st.goes > 0) "Start again" else "Start", Modifier.fillMaxWidth().heightIn(min = GO_HIGH), lit = true, enabled = may && st.ticked) { act(InlayAct.Start) }
        if (st.blocked != null) Under(st.blocked, warn = true) else Under(listOfNotNull(st.note, inlayNext(st)).joinToString(". "), warn = st.warn)
    }
}

@Composable
private fun FieldsPart(st: InlaySession.State, act: (InlayAct) -> Unit) = Part {
    Words(inlayFieldsTitle(st.look, st.up), bold = true)
    val seen = st.seen[st.look] ?: Seen()
    Fields(seen, enabled = st.goes > 0) { act(InlayAct.Field(it)) }
    TestKey("I see none of it", Modifier.fillMaxWidth(), lit = seen.none, enabled = st.goes > 0, small = true) { act(InlayAct.Nothing) }
}

@Composable
private fun ClearPart(st: InlaySession.State, act: (InlayAct) -> Unit) = Part {
    val clear = st.seen[st.look]?.clear
    Words("Are speed, gear, lights and turn signals as clear as before?", bold = true)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        TestKey("Yes", Modifier.weight(1f), lit = clear == true, enabled = st.goes > 0, small = true) { act(InlayAct.Clear(true)) }
        TestKey("No", Modifier.weight(1f), lit = clear == false, enabled = st.goes > 0, small = true) { act(InlayAct.Clear(false)) }
    }
    if (clear == false) Under("Lock the car and let it sleep. Don't drive before it looks normal", warn = true)
}

/** Sending, and beside it the way back to nothing, which asks once more. */
@Composable
private fun SendPart(st: InlaySession.State, act: (InlayAct) -> Unit) = Part {
    val busy = st.up || st.looking
    var sure by remember(st.goes, st.seen, st.sending) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        TestKey(if (st.sending) "Sending…" else "Send the result", Modifier.weight(2f), lit = !st.done, enabled = st.begun && !busy && !st.sending && !st.done) { act(InlayAct.Send) }
        TestKey(if (sure) "Really? Tap again" else "Start over", Modifier.weight(1f).heightIn(min = 132.dp), enabled = st.begun && !busy && !st.sending, small = true) { if (sure) act(InlayAct.Over); sure = !sure }
    }
    val sent = st.sent
    when {
        sure -> Under("Start over throws away everything you tapped", warn = true)
        sent != null -> Under(sent, warn = !st.done, good = st.done)
        busy -> Under("Press Stop first")
        else -> Under("To Ocean Live: everything you tapped so far, and what Android says")
    }
}

/** A key with its line, or a question with its keys. */
@Composable
private fun Part(content: @Composable () -> Unit) = Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }

/** A key that isn't lit, and the box with the words. */
@Composable
private fun tile(): Color = if (Stock.on) Stock.colours.card else NovaColors.Panel

@Composable
private fun Words(text: String, bold: Boolean = false) =
    Text(text, Modifier.fillMaxWidth(), fontFamily = Body, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, fontSize = TestType.Words, lineHeight = TestType.Name, color = NovaColors.Ink)

/** One line under a key. */
@Composable
private fun Under(text: String, warn: Boolean = false, good: Boolean = false) =
    Text(text, Modifier.fillMaxWidth(), fontFamily = Body, textAlign = TextAlign.Center, fontWeight = if (warn || good) FontWeight.Bold else FontWeight.Normal, fontSize = TestType.Small,
        lineHeight = TestType.Key, color = if (warn) NovaColors.Warn else if (good) NovaColors.Good else NovaColors.Muted)

@Composable
private fun TestKey(text: String, modifier: Modifier, lit: Boolean = false, enabled: Boolean = true, small: Boolean = false, line: String? = null, onClick: () -> Unit) {
    val stock = Stock.on
    val fill = if (lit) (if (stock) Stock.colours.on else NovaColors.Cyan) else if (stock) Stock.colours.secondary else NovaColors.Panel
    val ink = if (lit) (if (stock) Stock.colours.onKey else NovaColors.OnCyan) else NovaColors.Ink
    Box(modifier.press(enabled = enabled, onClick = onClick).alpha(if (enabled) 1f else .45f).heightIn(min = if (small) 104.dp else 132.dp).background(fill, rounded(24.dp))
        .semantics { selected = lit }.padding(horizontal = 20.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = if (small) TestType.Words else TestType.Key, lineHeight = TestType.Name, textAlign = TextAlign.Center, color = ink)
            if (line != null) Text(line, fontFamily = Body, fontSize = TestType.Small, textAlign = TextAlign.Center, color = ink, maxLines = 1)
        }
    }
}

/** A line with a box the driver ticks. */
@Composable
private fun Tick(text: String, on: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val ink = NovaColors.Ink
    val lit = if (Stock.on) Stock.colours.on else NovaColors.Cyan
    val onLit = if (Stock.on) Stock.colours.onKey else NovaColors.OnCyan
    Row(Modifier.fillMaxWidth().press(enabled = enabled, role = Role.Checkbox, onClick = onClick).alpha(if (enabled) 1f else .45f).heightIn(min = 104.dp).background(tile(), rounded(24.dp))
        .semantics { selected = on }.padding(horizontal = 32.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.padding(end = 28.dp).size(54.dp)) {
            val w = 4.dp.toPx()
            if (on) drawRoundRect(lit, cornerRadius = CornerRadius(10.dp.toPx())) else drawRoundRect(ink, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(10.dp.toPx()), Stroke(w))
            if (on) drawPath(Path().apply { moveTo(size.width * .24f, size.height * .52f); lineTo(size.width * .43f, size.height * .70f); lineTo(size.width * .77f, size.height * .31f) }, onLit, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        Text(text, Modifier.weight(1f), fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = TestType.Words, lineHeight = TestType.Name, color = ink)
    }
}

/** The card's own grid, as black as the card in every look; what was tapped is lit. */
@Composable
private fun Fields(seen: Seen, enabled: Boolean, onTap: (String) -> Unit) {
    val line = Color(InlayCard.LINE); val letter = Color(InlayCard.LETTER)
    val lit = if (Stock.on) Stock.colours.on else NovaColors.Cyan
    val onLit = if (Stock.on) Stock.colours.onKey else NovaColors.OnCyan
    Column(Modifier.fillMaxWidth().alpha(if (enabled) 1f else .45f).background(Color.Black).border(2.dp, letter, RectangleShape)) {
        for (r in 0 until InlayTestRules.ROWS) Row(Modifier.fillMaxWidth()) {
            for (c in 0 until InlayTestRules.COLUMNS) {
                val name = InlayTestRules.field(c, r); val on = name in seen.fields
                Box(Modifier.weight(1f).aspectRatio(InlayCard.FIELD_W / InlayCard.FIELD_H).press(enabled = enabled, role = Role.Checkbox) { onTap(name) }
                    .background(if (on) lit else Color.Black).border(1.dp, line, RectangleShape).semantics { selected = on }, contentAlignment = Alignment.Center) {
                    Text(name, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = TestType.Key, color = if (on) onLit else letter, maxLines = 1)
                }
            }
        }
    }
}
