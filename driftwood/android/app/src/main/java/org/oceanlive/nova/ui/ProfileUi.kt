package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.oceanlive.nova.profile.PickerPolicy
import org.oceanlive.nova.profile.Profile
import org.oceanlive.nova.profile.ProfileColours
import org.oceanlive.nova.profile.ProfileIcon
import org.oceanlive.nova.profile.ProfilePicture
import org.oceanlive.nova.profile.ProfileSync
import org.oceanlive.nova.profile.Profiles
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.OutlinedButton
import org.oceanlive.nova.ui.kit.SecondButton

fun profileColour(p: Profile): Color = Color(ProfileColours.ARGB[p.colour.coerceIn(0, ProfileColours.COUNT - 1)])

/** Whether this screen has a picture for an emoji (an older Android lacks the newer ones). Tests replace it. */
internal var emojiDrawn: (String) -> Boolean = { e -> runCatching { android.graphics.Paint().hasGlyph(e) }.getOrDefault(false) }
private val PICTURE_INK = Color(0xFF0B1220)

/** A driver's picture on their colour: the letters, icon or emoji they chose, else (and for an emoji this screen can't draw) the first letter of the name. */
@Composable
fun ProfileInitial(p: Profile, size: Dp) {
    val picture = remember(p.picture) { ProfilePicture.of(p.picture).takeIf { it !is ProfilePicture.Emoji || emojiDrawn(it.text) } }
    Box(Modifier.size(size).clip(CircleShape).background(profileColour(p)), contentAlignment = Alignment.Center) {
        when (picture) {
            is ProfilePicture.Icon -> ProfileIconLines(picture.icon, size * .58f, PICTURE_INK)
            is ProfilePicture.Emoji -> Text(picture.text, fontSize = (size.value * .5f).sp, maxLines = 1, softWrap = false)
            else -> {
                val text = (picture as? ProfilePicture.Letters)?.text ?: p.initial
                Text(text, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = (size.value * if (text.length > 1) .37f else .46f).sp, color = PICTURE_INK,
                    maxLines = 1, softWrap = false)
            }
        }
    }
}

/** The top bar's driver bubble: who is driving; a tap opens "Who's driving?". */
@Composable
fun ProfileBubble() {
    val s by Profiles.state.collectAsState()
    val p = s.current ?: return
    Box(Modifier.size(48.dp).press { Profiles.showPicker() }.semantics { contentDescription = "Driver: ${p.name}. Tap to change." },
        contentAlignment = Alignment.Center) {
        ProfileInitial(p, 36.dp)
    }
}

/**
 * "Who's driving?": full screen, big tiles, one tap each (fine while driving: nothing to type). Untouched, it carries
 * on with the last driver after 15 s. "Manage drivers" opens the drivers' own page in Settings, to add or rename one.
 */
@Composable
fun ProfilePickerHost() {
    val s by Profiles.state.collectAsState()
    if (!s.picker || s.profiles.isEmpty()) return
    val context = LocalContext.current
    val openTab = LocalOpenTab.current
    val hub by org.oceanlive.nova.Hub.state.collectAsState()
    // Nova asked by itself (start, wake, also a restart mid-drive) and the car is driving: no full-screen picker over
    // the road; it carries on with the driver it had. The driver button still opens it any time.
    if (s.pickerAuto && org.oceanlive.nova.car.Driving.knownDriving(hub.vehicle)) {
        LaunchedEffect(s.pickerSince) { Profiles.hidePicker() }
        return
    }
    var left by remember(s.pickerSince) { mutableStateOf(PickerPolicy.secondsLeft(s.pickerSince, android.os.SystemClock.elapsedRealtime())) }
    LaunchedEffect(s.pickerSince) {
        while (true) {
            val now = android.os.SystemClock.elapsedRealtime()
            left = PickerPolicy.secondsLeft(s.pickerSince, now)
            if (PickerPolicy.timedOut(s.pickerSince, now)) {
                val id = Profiles.state.value.carriesOn
                if (id != null && id != Profiles.state.value.active) Profiles.carryOn(context, id) else Profiles.hidePicker()
                break
            }
            kotlinx.coroutines.delay(250)
        }
    }
    val carryOn = s.profiles.firstOrNull { it.id == s.carriesOn } ?: s.profiles.first()
    val tiles = s.profiles + (s.guest ?: Profile.guest(stock = true))
    Box(Modifier.fillMaxSize().overPanel().background(NovaColors.Deep.copy(alpha = 0.96f))
        // touches behind the tiles don't reach the screen underneath
        .clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) { }) {
        Backdrop()
        BoxWithConstraints(Modifier.fillMaxSize().padding(32.dp)) {
            val landscape = maxWidth > maxHeight
            val cols = when { tiles.size <= 2 -> tiles.size; landscape -> minOf(4, tiles.size); else -> 2 }
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text("Who's driving?", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 40.sp, color = NovaColors.Ink)
                Spacer(Modifier.height(28.dp))
                tiles.chunked(cols).forEach { row ->
                    Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        row.forEach { p -> PickerTile(p, p.id == s.active) { Profiles.choose(context, p.id) } }
                    }
                }
                Spacer(Modifier.height(24.dp))
                Text(androidx.compose.ui.text.AnnotatedString("Carrying on as ${carryOn.name} in ") + liveNumbers("$left s"), fontSize = 20.sp, color = NovaColors.Muted)
                Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    OutlinedButton(onClick = { if (s.active == carryOn.id) Profiles.closePicker() else Profiles.choose(context, carryOn.id) }, modifier = Modifier.height(56.dp)) { Text("Continue as ${carryOn.name}", fontSize = 18.sp) }
                    OutlinedButton(onClick = {
                        Profiles.closePicker()
                        SettingsFocus.request("Profiles", option = StockFirst.DRIVER.name); openTab(Tab.SETTINGS)
                    }, modifier = Modifier.height(56.dp)) {
                        Text("Manage drivers", fontSize = 18.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerTile(p: Profile, current: Boolean, onPick: () -> Unit) {
    val shape = rounded(28.dp)
    Column(
        Modifier.width(200.dp).height(220.dp).glass(shape, if (current) LitFill else CardFill).litEdge(current, shape)
            .press(onClick = onPick).semantics { contentDescription = "${p.name} is driving" }.padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        ProfileInitial(p, 104.dp)
        Spacer(Modifier.height(16.dp))
        androidx.compose.material3.Text(if (p.isGuest) Lang.t(p.name) else p.name, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, color = NovaColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (p.isGuest) Text("Default settings. Nothing is saved", fontSize = NovaType.Secondary, color = NovaColors.Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (p.linked) Text("Ocean Live", fontSize = NovaType.Secondary, color = NovaColors.Muted)
    }
}

/**
 * Settings, Profiles: the drivers on this car; add, rename, delete; link to an Ocean Live account (email code)
 * or unlink; and "Ask who's driving at start".
 */
@Composable
fun ProfileSettings() {
    val context = LocalContext.current
    val s by Profiles.state.collectAsState()
    Column(Modifier.fillMaxWidth()) {
        SettingNote("Each driver's look and dock, floating buttons, map day/night, units, places, route planner settings and media " +
            "source. Voice and copilot settings stay with the car. A profile linked to an Ocean Live account is saved there " +
            "and follows the driver to another Ocean with Driftwood; others stay on this car.", line = "Saved in this car, or in a linked Ocean Live account")
        // by driver, not by place in the list: an open row or an armed Delete never moves to the next driver
        s.profiles.forEach { p -> androidx.compose.runtime.key(p.id) { ProfileRow(p, p.id == s.active, s.profiles.size > 1, s.problems[p.id], shut = s.active == Profile.GUEST) } }
        GuestRow(s.active == Profile.GUEST)
        var adding by remember { mutableStateOf(false) }
        var name by remember { mutableStateOf("") }
        if (!adding) OutlinedButton(onClick = { adding = true }, modifier = Modifier.padding(top = 12.dp)) { RowTitle("Add a driver") }
        else Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = name, onValueChange = { name = it.take(Profile.MAX_NAME) }, singleLine = true, label = { Text("Name") },
                modifier = Modifier.weight(1f))
            Button(onClick = { Profiles.add(name); name = ""; adding = false }, modifier = Modifier.padding(start = 10.dp)) { Text("Add") }
        }
        OnFirst(StockFirst.ASK) { SettingSwitch("Ask who's driving at start", "Off: Driftwood carries on with the last driver when it starts or the car wakes. The driver button at the top still switches.",
            s.askAtStart, { Profiles.setAskAtStart(it) }, Modifier.padding(top = 14.dp), line = "Off carries on with the last driver", size = NovaType.Lead, end = 12.dp) }
        if (s.active != Profile.GUEST) KnowsYou(s.profiles)
        // on Stock its first view has it
        if (!Stock.on && Tab.CLIMATE in LocalTabs.current) {
            val openTab = LocalOpenTab.current
            MyClimate(onAll = { openTab(Tab.CLIMATE) }) { line, buttons ->
                SettingTitle("My climate", Modifier.padding(top = 18.dp), size = NovaType.Lead)
                SettingNote(line)
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { buttons() }
            }
        }
        if (Stock.on) StockDriverKeeps()
    }
}

/** Under the drivers: somebody else for once. */
@Composable
private fun GuestRow(current: Boolean) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).glass(rounded(18.dp), CardFill).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        ProfileInitial(Profile.guest(stock = true), 40.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            androidx.compose.material3.Text(Lang.t("Guest") + if (current) Lang.t("  (driving)") else "", color = NovaColors.Ink, fontSize = 18.sp)
            Text("Default settings. Nothing is saved", color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        if (!current) OutlinedButton(onClick = { Profiles.choose(context, Profile.GUEST) }) { Text("Drive") }
    }
}

@Composable
internal fun ProfileRow(p: Profile, current: Boolean, canDelete: Boolean, problem: String?, opened: Boolean = false, changing: Boolean = false, shut: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(opened) }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).glass(rounded(18.dp), CardFill).padding(14.dp)) {
        // (a guest can only hand the wheel back: nobody's account, address or Delete)
        Row(Modifier.fillMaxWidth().then(if (shut) Modifier else Modifier.press { open = !open }), verticalAlignment = Alignment.CenterVertically) {
            ProfileInitial(p, 40.dp)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                androidx.compose.material3.Text(p.name + if (current) Lang.t("  (driving)") else "", color = NovaColors.Ink, fontSize = 18.sp)
                if (!shut) Text(when {
                    p.needsSignIn -> "Linked to ${p.email}: sign in again"
                    p.linked -> "Linked to ${p.email}"
                    else -> "On this car only"
                }, color = NovaColors.Muted, fontSize = NovaType.Secondary)
            }
            if (!current) OnFirst(StockFirst.DRIVER) { OutlinedButton(onClick = { Profiles.choose(context, p.id) }) { Text("Drive") } }
        }
        if (shut) return@Column
        val sync by Profiles.state.collectAsState()
        if (problem != null) Text(problem, color = NovaColors.Warn, fontSize = NovaType.Label, modifier = Modifier.padding(top = 6.dp))
        else if (p.syncing) {
            if (p.dirty || p.id in sync.saving) Text("Saving…", color = NovaColors.Muted)
            else sync.savedAt[p.id]?.let { at ->
                val time = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(at))
                Text("Saved to your account · $time", color = NovaColors.Ink)
            }
        }
        if (!open) return@Column
        var name by remember(p.id) { mutableStateOf(p.name) }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = name, onValueChange = { name = it.take(Profile.MAX_NAME) }, singleLine = true, label = { Text("Name") },
                modifier = Modifier.weight(1f))
            OutlinedButton(enabled = Profile.cleanName(name) != null && name.trim() != p.name, onClick = { Profiles.rename(p.id, name) },
                modifier = Modifier.padding(start = 10.dp)) { Text("Rename") }
        }
        var picking by remember(p.id) { mutableStateOf(changing) }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            ProfileInitial(p, 56.dp)
            Text("Picture", color = NovaColors.Ink, fontSize = 18.sp, modifier = Modifier.weight(1f).padding(start = 14.dp))
            OutlinedButton(onClick = { picking = true }) { Text("Change") }
        }
        if (picking) ProfilePictureDialog(p) { picking = false }
        if (current) OutlinedButton(onClick = { Profiles.syncNow(context, p.id) }, enabled = p.id !in sync.saving) { Text("Save now") }
        if (p.linked && !p.needsSignIn) {
            var sureRemove by remember(p.id) { mutableStateOf(false) }
            var busy by remember(p.id) { mutableStateOf(false) }
            var unlinkProblem by remember(p.id) { mutableStateOf<String?>(null) }
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(enabled = !busy, onClick = {
                    busy = true; unlinkProblem = null
                    scope.launch { unlinkProblem = Profiles.unlink(context, p.id, removeFromAccount = false); busy = false }
                }) { Text("Unlink") }
                // two taps, as Delete: this removes the driver's copy from the account for every car
                OutlinedButton(enabled = !busy, onClick = {
                    if (!sureRemove) { sureRemove = true; return@OutlinedButton }
                    busy = true; unlinkProblem = null; sureRemove = false
                    scope.launch { unlinkProblem = Profiles.unlink(context, p.id, removeFromAccount = true); busy = false }
                }) { Text(if (busy) "Removing…" else if (sureRemove) "Tap again to remove from the account" else "Unlink and remove from account") }
            }
            if (sureRemove) Text("The profile stays on this car. Other cars still linked to it stop saving it to the account the next time they check.",
                color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 6.dp))
            unlinkProblem?.let { Text(it, color = NovaColors.Warn, fontSize = NovaType.Label, modifier = Modifier.padding(top = 6.dp)) }
        } else LinkAccount(p)
        if (canDelete) {
            var sure by remember { mutableStateOf(false) }
            androidx.compose.runtime.LaunchedEffect(sure) { if (sure) { kotlinx.coroutines.delay(5_000); sure = false } }
            OutlinedButton(onClick = { if (sure) { sure = false; Profiles.delete(context, p.id) } else sure = true }, modifier = Modifier.padding(top = 10.dp)) {
                Text(if (sure) "Tap again to delete ${p.name}" + if (p.linked) " (stays on the account)" else "" else "Delete")
            }
        }
    }
}

/**
 * What "Change" beside a driver's picture opens. It belongs under the row with that button, not in it: where Driftwood is a
 * window over other apps there are no dialogs, and the card is drawn right where this is called.
 */
@Composable
internal fun ProfilePictureDialog(p: Profile, onDone: () -> Unit) = NovaDialog(onDismissRequest = onDone) { ProfilePictureCard(p, onDone) }

/** What a driver can be shown by: letters of their own, one of our icons, an emoji, and the color under it. Each tap counts at once. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ProfilePictureCard(p: Profile, onDone: () -> Unit) {
    val now = ProfilePicture.of(p.picture)
    var typed by remember(p.id) { mutableStateOf((now as? ProfilePicture.Letters)?.text.orEmpty()) }
    val emojis = remember { ProfilePicture.EMOJIS.filter { emojiDrawn(it) } }
    val gap = Arrangement.spacedBy(8.dp)
    fun pick(to: ProfilePicture) { typed = ""; Profiles.show(p.id, picture = to.encode()) }
    Column(Modifier.widthIn(max = 640.dp).background(if (Stock.on) Stock.colours.body else NovaColors.Panel.copy(alpha = 1f), rounded(24.dp))
        .padding(24.dp).verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ProfileInitial(p, 84.dp)
            androidx.compose.material3.Text(p.name, Modifier.weight(1f).padding(horizontal = 18.dp), color = NovaColors.Ink, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 26.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Button(onClick = onDone) { Text("Done") }
        }
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = typed, singleLine = true, label = { Text("One or two letters") }, modifier = Modifier.width(210.dp).padding(end = 12.dp),
                onValueChange = { v ->
                    typed = ProfilePicture.letters(v).orEmpty()
                    Profiles.show(p.id, picture = typed.takeIf { it.isNotEmpty() }?.let { ProfilePicture.Letters(it).encode() }.orEmpty())
                })
            SecondButton(enabled = p.picture.isNotEmpty(), onClick = { typed = ""; Profiles.show(p.id, picture = "") }) { Text("First letter of the name") }
        }
        PictureTitle("Icons")
        FlowRow(horizontalArrangement = gap, verticalArrangement = gap) {
            for (i in ProfileIcon.entries) PictureTile(i.label, now == ProfilePicture.Icon(i), { pick(ProfilePicture.Icon(i)) }) { ProfileIconLines(i, 32.dp, NovaColors.Ink) }
        }
        if (emojis.isNotEmpty()) {
            PictureTitle("Emoji")
            FlowRow(horizontalArrangement = gap, verticalArrangement = gap) {
                for (e in emojis) PictureTile(e, now == ProfilePicture.Emoji(e), { pick(ProfilePicture.Emoji(e)) }) { Text(e, fontSize = 30.sp) }
            }
        }
        PictureTitle("Color")
        FlowRow(horizontalArrangement = gap, verticalArrangement = gap) {
            ProfileColours.ARGB.forEachIndexed { i, argb ->
                PictureTile("Color ${i + 1}", i == p.colour, { Profiles.show(p.id, colour = i) }) { Box(Modifier.size(38.dp).background(Color(argb), CircleShape)) }
            }
        }
    }
}

@Composable
private fun PictureTitle(text: String) = Text(text, color = NovaColors.Muted, fontSize = NovaType.Body, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))

/** One picture to choose, 60 dp for the finger; the chosen one has a ring. */
@Composable
private fun PictureTile(label: String, on: Boolean, onPick: () -> Unit, content: @Composable () -> Unit) {
    val shape = rounded(18.dp)
    val ring = if (Stock.on) Stock.colours.on else NovaColors.Cyan
    Box(Modifier.press(role = androidx.compose.ui.semantics.Role.RadioButton, onClick = onPick).size(60.dp)
        .background(if (Stock.on) Stock.colours.control else NovaColors.Ink.copy(alpha = .08f), shape).then(if (on) Modifier.edge(3.dp, ring, shape) else Modifier)
        .semantics { contentDescription = label; selected = on }, contentAlignment = Alignment.Center) { content() }
}

/** Email code sign-in for one profile (the copilot's own sign-in is not touched). */
@Composable
private fun LinkAccount(p: Profile) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val copilot by org.oceanlive.nova.copilot.Copilot.status.collectAsState()
    var email by remember(p.id) { mutableStateOf(p.email.orEmpty()) }
    var code by remember { mutableStateOf("") }
    var sent by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Text("Link to an Ocean Live account: the profile is saved there and comes back after a reinstall or in another Ocean. " +
            "A 6-digit code is emailed to you.", color = NovaColors.Ink, fontSize = NovaType.Body)
        if (copilot.signedIn && copilot.email != null && !p.needsSignIn) OutlinedButton(enabled = !busy, modifier = Modifier.padding(top = 8.dp), onClick = {
            busy = true; problem = null
            scope.launch { problem = Profiles.linkWithCopilot(context, p.id); busy = false }
        }) { Text("Use the copilot's account (${copilot.email})") }
        if (copilot.signedIn && copilot.email != null && !p.needsSignIn) Text("Shares the copilot's sign-in: signing the copilot out asks this " +
            "profile to sign in again. An emailed code gives the profile its own sign-in.", color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 4.dp))
        OutlinedTextField(value = email, onValueChange = { email = it.trim(); sent = false }, label = { Text("Email") }, singleLine = true,
            enabled = !busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        if (!sent) {
            Button(enabled = !busy && email.contains('@'), modifier = Modifier.padding(top = 8.dp), onClick = {
                busy = true; problem = null
                scope.launch { problem = ProfileSync.startEmail(context, email); sent = problem == null; busy = false }
            }) { Text(if (busy) "Sending…" else "Email me a code") }
        } else {
            OutlinedTextField(value = code, onValueChange = { v -> code = v.filter { it.isDigit() }.take(8) }, label = { Text("Code") }, singleLine = true,
                enabled = !busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(enabled = !busy && code.length >= 6, onClick = {
                    busy = true; problem = null
                    scope.launch {
                        problem = ProfileSync.verifyEmail(context, email, code).fold({ Profiles.link(context, p.id, it) }, { it.message ?: "Sign-in failed. Try again." })
                        if (problem == null) { code = ""; sent = false }
                        busy = false
                    }
                }) { Text(if (busy) "Checking…" else "Link") }
                OutlinedButton(enabled = !busy, onClick = { sent = false; code = "" }) { Text("New code") }
            }
        }
        problem?.let { Text(it, color = NovaColors.Warn, fontSize = NovaType.Body, modifier = Modifier.padding(top = 6.dp)) }
    }
}
