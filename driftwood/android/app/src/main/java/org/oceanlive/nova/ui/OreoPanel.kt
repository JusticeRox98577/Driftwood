package org.oceanlive.nova.ui

import android.graphics.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.icc.DriveLog
import org.oceanlive.nova.icc.LocalAdb
import org.oceanlive.nova.icc.LiveCamera
import org.oceanlive.nova.link.Gear

/** Only touch the two named tasks, after an explicit panel launch in the local test build. */
internal object OreoPanel {
    enum class Entry { PANEL, STANDARD, BLOCKED }

    fun entry(gear: Gear?, camera: Boolean): Entry = when {
        camera || gear == Gear.R -> Entry.BLOCKED
        // The panel stays while driving. Only an unread gear falls back to CoastPlay's own window.
        gear == Gear.P || gear == Gear.D || gear == Gear.N -> Entry.PANEL
        else -> Entry.STANDARD
    }

    fun entry(): Entry {
        val vehicle = Hub.state.value.vehicle
        return entry(vehicle?.gear, LiveCamera.open.value || org.oceanlive.nova.car.Driving.reversing(vehicle))
    }

    /** So long Driftwood's own screen may take to come up for the window; the floating one waits a little longer (DriveOverlay.PANEL_WAIT_MS). */
    internal const val HANDOFF_MS = 7_000L
    internal fun acceptHandoff(ageMs: Long, entry: Entry) = ageMs in 0L..HANDOFF_MS && entry == Entry.PANEL

    /** The window may be opened, sized and returned to: a gear is read, not Reverse, no camera open. */
    fun usable() = entry() == Entry.PANEL

    /** [usable], and Driftwood's own screen, which holds the window, is there ([host]) or can come up. */
    fun reachable(host: Any?) = movable() && (host != null || parked() || org.oceanlive.nova.icc.BackButtonService.appsShow())

    /** [usable], and really in Park: not a P still read as the car's lock comes up. For what may take the focus or pass through the full screen stack. */
    fun parked() = usable() && org.oceanlive.nova.car.Driving.parked(Hub.state.value.vehicle) && !org.oceanlive.nova.icc.BackButtonService.lockJustCame()

    /** [usable], and the car's lock isn't up: no window is moved under it, one could end up over it. (In Park it is on its way out.) */
    fun movable() = usable() && !carShowsCamera() && !org.oceanlive.nova.icc.BackButtonService.lockJustCame() &&
        (parked() && !org.oceanlive.nova.car.Driving.knownDriving(Hub.state.value.vehicle) || !org.oceanlive.nova.icc.BackButtonService.lockShowing())

    /** Pure: whether Driftwood's page may come in front of CoastPlay, also with the gear unread: never in Reverse, over a camera or under the car's lock. */
    internal fun pageMayCome(entry: Entry, lock: Boolean) = entry != Entry.BLOCKED && !lock

    /**
     * Whether the car itself shows a camera, or did when it was last read: a gear that isn't read says nothing of Reverse, and
     * the readings often stop together. A car that never said so doesn't count: the way back would be gone with its gear.
     */
    fun carShowsCamera() = showsCamera(org.oceanlive.nova.icc.CarButtonsRunner.viewSent(VIEW_KEPT_MS))
    internal fun showsCamera(view: Int?) = (view ?: 0) != 0
    private const val VIEW_KEPT_MS = 30_000L

    /** The gear can be unread for a moment. Reverse or a camera ends the placement. */
    internal fun parkUnread(entry: Entry, gear: Gear?) =
        entry == Entry.STANDARD && (gear == null || gear == Gear.UNKNOWN)

    /** One line in the kept log. No task dump, only what was being done and why it ended. */
    internal fun note(text: String) {
        android.util.Log.w("DWPanel", text)
        DriveLog.add("CoastPlay panel: $text")
    }

    /** [movable], and nothing of the car's own is on the screen: its page may come in front of CoastPlay. Asked right before it does. */
    fun mayFocus() = movable() && !carShowsCamera() && !org.oceanlive.nova.icc.BackButtonService.lockShowing()

    data class Task(val stack: Int, val id: Int, val area: String)
    private val stackPattern = Regex("""^Stack id=(\d+) bounds=\S+ displayId=(\d+) userId=(\d+)(?: |$)""")
    private val taskPattern = Regex("""^taskId=(\d+): (\S+) bounds=(\S+)(?: displayId=0)? userId=0(?: |$)""")
    fun task(list: String, component: String, taskId: Int? = null, stackId: Int? = null): Task? {
        var stack = -1
        val matches = mutableListOf<Task>()
        for (raw in list.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("Stack ")) {
                // On the Fisker ICC only the stack header identifies the display.
                // Require primary display/owner there, and reject any conflicting task field.
                val header = stackPattern.find(line)?.groupValues
                stack = if (header != null && header[2] == "0" && header[3] == "0")
                    header[1].toIntOrNull() ?: -1 else -1
                continue
            }
            val row = taskPattern.find(line)?.groupValues ?: continue
            if (row[2] != component || stack !in 0..2) continue
            val id = row[1].toIntOrNull()?.takeIf { it > 0 } ?: continue
            if (taskId != null && id != taskId || stackId != null && stack != stackId) continue
            matches.add(Task(stack, id, row[3]))
        }
        return matches.singleOrNull()
    }

    private const val HOME = "org.oceanlive.nova/org.oceanlive.nova.ui.MainActivity"
    private const val PLAYER = "com.coastplay/com.shilapi.xcertplay.CarPlayHostActivity"

    // Oreo retains old task records in "am stack list" after an ICC restart.
    // Match a running activity first, then verify its component, user and display in the stack.
    private val playerRecord = Regex("""Hist #\d+: ActivityRecord\{\S+ u0 \Qcom.coastplay/com.shilapi.xcertplay.CarPlayHostActivity\E t(\d+)\}""")
    fun runningPlayer(list: String, history: String): Task? {
        val ids = playerRecord.findAll(history).toList().map {
            it.groupValues[1].toIntOrNull() ?: return null
        }
        if (ids.isEmpty() || ids.distinct().size != ids.size) return null
        val players = ids.map { id ->
            task(list, PLAYER, taskId = id)?.takeIf { it.stack == 1 || it.stack == 2 } ?: return null
        }
        if (players.size == 1) return players.single()
        // A reconnect can leave a hidden player in freeform while a new one is fullscreen.
        // Only trust an explicit visibility flag for every matching task on this display.
        return players.filter { player ->
            val line = list.lineSequence().map { it.trim() }.singleOrNull {
                it.startsWith("taskId=${player.id}: $PLAYER ")
            } ?: return null
            when (line.split(' ').singleOrNull { it.startsWith("visible=") }) {
                "visible=true" -> true
                "visible=false" -> false
                else -> return null
            }
        }.singleOrNull()
    }

    // Oreo applies a small default rectangle immediately on entering stack 2.
    // That can dispose the Home panel and cancel its coroutine before the next pass.
    // Submit both operations in one shell request, and repair Home before reading slot bounds.
    internal fun homeCommand(home: Task): String? {
        require(home.id > 0 && home.stack in 0..2)
        val resize = "am task resize ${home.id} 0 0 1080 1920"
        return when {
            home.stack != 2 -> "am stack move-task ${home.id} 2 false && $resize"
            home.area != "[0,0][1080,1920]" -> resize
            else -> null
        }
    }

    // A launcher restart can create a second task after the fit coroutine has gone.
    // Only repair Oreo's centered half-width default for this activity and display.
    internal fun defaultHomeCommand(list: String, homeId: Int): String? {
        val home = task(list, HOME, taskId = homeId, stackId = 2) ?: return null
        return if (defaultArea(home.area)) homeCommand(home) else null
    }

    internal fun defaultArea(area: String): Boolean {
        val match = Regex("""\[270,(\d+)\]\[810,(\d+)\]""").matchEntire(area) ?: return false
        val top = match.groupValues[1].toIntOrNull() ?: return false
        val bottom = match.groupValues[2].toIntOrNull() ?: return false
        return top in 400..480 && bottom in 1200..1440 && kotlin.math.abs(bottom - 3 * top) <= 2
    }

    // "am stack list" shows the window's bounds, but Android 8.1 drops a resize equal to the
    // bounds its activity manager holds, which can already be ours while the window has the
    // default ones. One pixel short first, so that one of the two always moves the window.
    internal fun sizeCommand(player: Task, left: Int, top: Int, right: Int, bottom: Int): String {
        val resize = "am task resize ${player.id} $left $top $right"
        return if (defaultArea(player.area)) "$resize ${bottom - 1} && $resize $bottom" else "$resize $bottom"
    }

    internal fun leftInDefault(list: String): Boolean =
        runningPlayer(list, list)?.let { it.stack == 2 && defaultArea(it.area) } == true

    /** Whether CoastPlay stands in Android's default window. Null: no answer. */
    suspend fun leftInDefault(): Boolean? = withContext(Dispatchers.IO) {
        try {
            leftInDefault(LocalAdb.exec(INSPECT, timeoutMs = 1800, limit = 32768, waitMs = 200, retry = false))
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }

    /** CoastPlay out of the panel, into Android's ordinary full-screen stack. Null: nothing of it stands in the panel's. */
    internal fun fullCommand(list: String): String? =
        runningPlayer(list, list)?.takeIf { it.stack == 2 }?.let { "am stack move-task ${it.id} 1 true" }

    /** False: CoastPlay has no window to enlarge, so it is opened as an app. What went wrong is in the kept log. */
    suspend fun enlarge(): Boolean = withContext(Dispatchers.IO) {
        try {
            val list = LocalAdb.exec(INSPECT, timeoutMs = 3500, limit = 32768, waitMs = 500, retry = false)
            val command = fullCommand(list) ?: return@withContext false
            ensureActive()
            if (parked()) LocalAdb.exec(command, timeoutMs = 3500, waitMs = 500, retry = false)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            note("full screen · ${e.javaClass.simpleName}")
        }
        true
    }

    /** Whether CoastPlay's player still runs. Null: no answer. */
    suspend fun running(): Boolean? = withContext(Dispatchers.IO) {
        try {
            val list = LocalAdb.exec(INSPECT, timeoutMs = 1800, limit = 32768, waitMs = 200, retry = false)
            if ("Stack id=" in list) playerRecord.containsMatchIn(list) else null
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }

    /** Pure: whether [list] shows CoastPlay's player ended, or in the ordinary full-screen stack. Null: it doesn't say. */
    internal fun gone(list: String): Boolean? = when {
        "Stack id=" !in list -> null
        !playerRecord.containsMatchIn(list) -> true
        else -> runningPlayer(list, list)?.let { it.stack == 1 }
    }

    suspend fun gone(): Boolean? = withContext(Dispatchers.IO) {
        try {
            gone(LocalAdb.exec(INSPECT, timeoutMs = 1800, limit = 32768, waitMs = 200, retry = false))
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }

    /** Pure: brings Driftwood, in front, over into the stack that CoastPlay's window stands in; null: it is there, or isn't found. */
    internal fun besideCommand(list: String, homeId: Int): String? {
        val home = task(list, HOME, taskId = homeId)?.takeIf { it.stack != 2 } ?: return null
        // (as large as it is there: the screen can lie on its side)
        val (x, y, w, h) = areaPattern.matchEntire(home.area)?.destructured ?: return null
        if (x != "0" || y != "0") return null
        return "am stack move-task ${home.id} 2 true && am task resize ${home.id} 0 0 $w $h"
    }

    /**
     * Driftwood ready beside CoastPlay before that comes: moved over while it is in front it stays awake (tried on Android 8.1, 2027-01-01). Moved
     * behind a CoastPlay that is there already it sleeps, and the floating Driftwood came up over the two. In Park. False: it wasn't moved.
     */
    suspend fun standBeside(homeId: Int): Boolean = withContext(Dispatchers.IO) {
        fun may() = parked() && mayFocus()
        if (homeId <= 0 || !may()) return@withContext false
        try {
            val command = besideCommand(LocalAdb.exec("am stack list", timeoutMs = 3500, limit = 32768, waitMs = 500, retry = false), homeId) ?: return@withContext false
            ensureActive()
            LocalAdb.exec(command, timeoutMs = 3500, waitMs = 500, retry = false, before = { ensureActive(); check(may()) })
            true
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            android.util.Log.w("DWPanel", "Not ready beside CoastPlay: ${e.javaClass.simpleName}")
            false
        }
    }

    suspend fun recoverDefault(homeId: Int) = withContext(Dispatchers.IO) {
        if (homeId <= 0 || !parked()) return@withContext
        try {
            val list = LocalAdb.exec("am stack list", timeoutMs = 3500, limit = 32768, waitMs = 500, retry = false)
            val command = defaultHomeCommand(list, homeId) ?: return@withContext
            ensureActive()
            if (parked()) LocalAdb.exec(command, timeoutMs = 3500, waitMs = 500, retry = false, before = { check(parked()) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("DWPanel", "Home resize failed: ${e.javaClass.simpleName}")
        }
    }

    fun area(rect: Rect) = "[${rect.left},${rect.top}][${rect.right},${rect.bottom}]"

    private fun valid(rect: Rect) = rect.left >= 0 && rect.top >= 0 && rect.width() >= 400 &&
        rect.height() >= 200 && rect.right <= 1080 && rect.bottom <= 1920

    data class Result(val bounds: Rect? = null, val reason: String = "")

    // Only return window metadata for the two activities. A single shell round trip also
    // avoids pairing one launch's cached task ID with the next launch's stack listing.
    private const val INSPECT = "am stack list | grep -E '^Stack id=|taskId=.*: (org.oceanlive.nova/|com.coastplay/)'; " +
        "dumpsys activity activities | grep 'Hist #.*com.coastplay/'"

    /** A rotation can resize only our existing pair in freeform. Focus must belong to one of them. */
    internal fun rotationPair(list: String, homeId: Int): Pair<Task, Task>? {
        val focus = list.lineSequence().map { it.trim() }.singleOrNull { it.startsWith("mCurrentFocus=") } ?: return null
        if (!focus.endsWith(" u0 $PLAYER}") && !focus.endsWith(" u0 $HOME}")) return null
        val home = task(list, HOME, homeId, 2) ?: return null
        val player = runningPlayer(list, list)?.takeIf { it.stack == 2 } ?: return null
        if (list.lineSequence().any { it.trim().startsWith("taskId=${player.id}: ") && "visible=false" in it }) return null
        return home to player
    }

    /** Full screen on a screen that lies on its side: both windows into the freeform stack, Driftwood's as large as the screen, CoastPlay's in its place. */
    suspend fun wide(homeId: Int, bounds: () -> Rect): Result = withContext(Dispatchers.IO) {
        var issue = "Window list unavailable"
        fun run(command: String): String {
            ensureActive()
            check(movable() && !carShowsCamera())
            return LocalAdb.exec(command, timeoutMs = 3500, limit = 32768, waitMs = 500, retry = false, before = { ensureActive(); check(movable() && !carShowsCamera()) })
        }
        for (pass in 0 until 16) {
            delay(if (pass == 0) 200 else 350)
            try {
                val step = wideStep(run(INSPECT), homeId, withContext(Dispatchers.Main) { bounds() }.let { Area(it.left, it.top, it.right, it.bottom) })
                if (step.done) return@withContext Result(withContext(Dispatchers.Main) { bounds() })
                issue = step.issue
                step.command?.let { run(it) }
            } catch (e: CancellationException) { throw e } catch (_: IllegalStateException) { issue = "Close the camera and try again" } catch (e: Exception) { issue = e.javaClass.simpleName }
        }
        note("full screen, turned · $issue")
        Result(reason = issue)
    }
    internal data class Area(val left: Int, val top: Int, val right: Int, val bottom: Int) { override fun toString() = "[$left,$top][$right,$bottom]" }
    internal class WideStep(val command: String? = null, val issue: String = "", val done: Boolean = false)
    /** Pure: the next thing [wide] does, from Android's [list] of windows. */
    internal fun wideStep(list: String, homeId: Int, place: Area): WideStep {
        val home = task(list, HOME, taskId = homeId) ?: return WideStep(issue = "Driftwood task not found")
        val resize = "am task resize ${home.id} 0 0 1920 1080"
        if (home.stack != 2) return WideStep("am stack move-task ${home.id} 2 false && $resize", "Android did not finish moving Driftwood")
        if (home.area != "[0,0][1920,1080]") return WideStep(resize, "Android did not finish sizing Driftwood")
        val player = runningPlayer(list, list) ?: return WideStep(issue = "No unique running CoastPlay window")
        if (player.stack == 1) return WideStep("am stack move-task ${player.id} 2 true", "Android did not finish moving CoastPlay")
        if (place.left < 0 || place.top < 0 || place.right > 1920 || place.bottom > 1080 || place.right - place.left < 1700 || place.bottom - place.top < 800) return WideStep(issue = "Panel outside display")
        if (player.area == "$place") return WideStep(done = true)
        return WideStep(sizeCommand(player, place.left, place.top, place.right, place.bottom), "Android did not finish sizing CoastPlay")
    }

    /** Size Home to the physical display first. In portrait the measured slot includes the climate clearance. */
    suspend fun rotate(homeId: Int, wide: Boolean, top: Int, bounds: () -> Rect): Rect? = withContext(Dispatchers.IO) {
        val w = if (wide) 1920 else 1080
        val h = if (wide) 1080 else 1920
        fun safe() = movable() && !carShowsCamera() && PanelShortcut.ours(true,
            org.oceanlive.nova.icc.BackButtonService.frontPackage, "org.oceanlive.nova")
        fun run(command: String): String {
            ensureActive()
            check(safe())
            return LocalAdb.exec(command, timeoutMs = 2000, limit = 32768, waitMs = 200, retry = false,
                before = { ensureActive(); check(safe()) })
        }
        try {
            repeat(5) { pass ->
                if (pass > 0) delay(100)
                if (!safe()) return@withContext null
                val list = run("$INSPECT; dumpsys window windows | grep mCurrentFocus")
                val (home, player) = rotationPair(list, homeId) ?: return@withContext null
                if (home.area != "[0,0][$w,$h]") {
                    if (pass < 2) run("am task resize ${home.id} 0 0 $w $h")
                    return@repeat
                }
                val r = withContext(Dispatchers.Main) { bounds() }
                if (r.width() < w - 160 || r.height() < h / 2 || r.left < 0 || r.top < top ||
                    r.bottom > h || r.right > w || (r.width() > r.height()) != wide) return@repeat
                if (player.area == area(r)) return@withContext r
                if (pass < 4) run(sizeCommand(player, r.left, r.top, r.right, r.bottom))
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { return@withContext null }
        null
    }

    // Allow one late layout pass after a fullscreen handoff. Never collect
    // text, poll the player, or assume the caption is a fixed number of pixels.
    internal const val CAPTION_INSPECT = INSPECT +
        "; dumpsys activity com.coastplay | grep -E 'ACTIVITY |android:id/(caption|content)}'" +
        "; dumpsys window windows | grep mCurrentFocus"

    // Android 8.1's ICU rejects bare closing braces accepted by the desktop JVM.
    // Keep optional parsing out of panel initialization and inside clearCaption's guard.
    private val areaPattern by lazy { Regex("""\[(\d+),(\d+)\]\[(\d+),(\d+)\]""") }
    private val contentPattern by lazy {
        Regex("""FrameLayout\{\S+ V\.\S+ \S+ 0,(\d+)-(\d+),(\d+) #\w+ android:id/content\}""")
    }
    private val captionPattern by lazy {
        Regex("""LinearLayout\{\S+ V\.\S+ \S+ 0,0-(\d+),(\d+) #\w+ android:id/caption\}""")
    }

    // CoastPlay's video view is taller than the panel on purpose. Oreo cuts it at the window's
    // surface, which surfaceInsets makes larger than the window to hold the freeform shadow.
    // Only read geometry and idle flags.
    internal const val OVERHANG_INSPECT = INSPECT +
        "; dumpsys activity com.coastplay | grep -E 'ACTIVITY |android:id/content}|android[.]view[.]SurfaceView[{]'" +
        "; dumpsys window windows | grep -E 'Window #|surfaceInsets=|mCurrentFocus'" +
        "; dumpsys input | grep -E '^[ ]*(TouchStates:|PendingEvent:|InboundQueue:)'"

    private val videoPattern by lazy {
        Regex("""^android\.view\.SurfaceView\{\S+ V\.\S+ \S+ 0,0-(\d+),(\d+)\}$""")
    }

    private val insetsPattern by lazy { Regex("""surfaceInsets=Rect\((\d+), (\d+) - (\d+), (\d+)\)""") }

    /** How far the focused window's surface reaches below the window. Android leaves insets of zero out. */
    internal fun shadowBelow(lines: List<String>): Int {
        val window = lines.singleOrNull { it.startsWith("mCurrentFocus=") }?.substringAfter('=') ?: return 0
        val start = lines.indices.singleOrNull { lines[it].startsWith("Window #") && lines[it].endsWith(" $window:") } ?: return 0
        val own = lines.drop(start + 1).takeWhile { !it.startsWith("Window #") && !it.startsWith("mCurrentFocus=") }
        return own.firstNotNullOfOrNull { insetsPattern.find(it) }?.groupValues?.get(4)?.toIntOrNull() ?: 0
    }

    internal fun overhang(info: String, homeId: Int, area: String): Boolean {
        if (!matches(info, homeId, area) || !canAdopt(info, homeId, area, dismissed = true)) return false
        val (left, top, right, bottom) = areaPattern.matchEntire(area)?.groupValues?.drop(1)
            ?.map { it.toIntOrNull() ?: return false } ?: return false
        val height = bottom - top
        if (left != 0 || top <= 0 || right != 1080 || bottom > 1920 || height !in 200 until 960) return false
        val lines = info.lines().map { it.trim() }
        fun unique(prefix: String) = lines.singleOrNull { it.startsWith(prefix) }
        if (unique("ACTIVITY ")?.startsWith("ACTIVITY $PLAYER ") != true ||
            unique("mCurrentFocus=")?.endsWith(" u0 $PLAYER}") != true ||
            unique("TouchStates:") != "TouchStates: <no displays touched>" ||
            unique("PendingEvent:") != "PendingEvent: <none>" ||
            unique("InboundQueue:") != "InboundQueue: <empty>" || shadowBelow(lines) == 0) return false
        val content = lines.singleOrNull { it.endsWith("android:id/content}") } ?: return false
        val frame = contentPattern.find(content)?.groupValues ?: return false
        if (frame.drop(1) != listOf("0", right.toString(), height.toString())) return false
        val surface = unique("android.view.SurfaceView{") ?: return false
        val video = videoPattern.matchEntire(surface)?.groupValues ?: return false
        return video[1].toIntOrNull() == right && video[2].toIntOrNull() == 1920 - top
    }

    suspend fun hasOverhang(homeId: Int, target: Rect): Boolean = withContext(Dispatchers.IO) {
        if (!movable() || !valid(target)) return@withContext false
        val area = "[${target.left},${target.top}][${target.right},${target.bottom}]"
        try {
            val info = LocalAdb.exec(OVERHANG_INSPECT, timeoutMs = 2500, limit = 32768, waitMs = 200, retry = false)
            overhang(info, homeId, area)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    }

    internal fun captionCommand(info: String, homeId: Int, expected: Task): String? {
        if (expected.stack != 2 || runningPlayer(info, info) != expected ||
            !matches(info, homeId, expected.area)) return null
        val lines = info.lines().map { it.trim() }
        val player = lines.singleOrNull { it.startsWith("ACTIVITY ") } ?: return null
        if (!player.startsWith("ACTIVITY $PLAYER ")) return null
        val focus = lines.singleOrNull { it.startsWith("mCurrentFocus=") } ?: return null
        if (!focus.endsWith(" u0 $PLAYER}") && !focus.endsWith(" u0 $HOME}")) return null
        if (lines.none { it.startsWith("taskId=${expected.id}: $PLAYER ") && " visible=true" in it }) return null
        val area = areaPattern.matchEntire(expected.area) ?: return null
        val (x, y, right, bottom) = area.groupValues.drop(1).map { it.toIntOrNull() ?: return null }
        if (right > 1080 || bottom > 1920 || right - x < 400 || bottom - y < 200) return null
        fun dimensions(suffix: String, pattern: Regex): Pair<Int, Int>? {
            val row = lines.singleOrNull { it.endsWith("android:id/$suffix}") } ?: return null
            val groups = pattern.find(row)?.groupValues ?: return null
            val top = if (suffix == "content") groups[1].toIntOrNull() ?: return null else 0
            val w = groups[groups.lastIndex - 1].toIntOrNull() ?: return null
            val end = groups.last().toIntOrNull() ?: return null
            if (top != 0 && end != bottom - y) return null
            return w to (end - top)
        }
        val (width, height) = dimensions("content", contentPattern) ?: return null
        val (barWidth, barHeight) = dimensions("caption", captionPattern) ?: return null
        if (width != right - x || barWidth != width || barHeight !in 1..80 ||
            bottom - y - height != barHeight) return null
        // Keep the return and resize in the same request even if Home loses focus.
        val id = expected.id
        return "am stack move-task $id 1 true && (sleep 0.25; am stack move-task $id 2 true && " +
            "am task resize $id $x $y $right $bottom)"
    }

    private val refreshing = kotlinx.coroutines.sync.Mutex()

    private suspend fun clearCaption(homeId: Int, player: Task, bounds: () -> Rect, target: Rect) {
        if (!refreshing.tryLock()) return
        try {
            if (!parked()) return
            fun inspect() = LocalAdb.exec(CAPTION_INSPECT, timeoutMs = 2500, limit = 32768, waitMs = 200, retry = false)
            // The stack resize may be visible before Oreo has relaid out its decor.
            // Re-read metadata once, never repeat the fullscreen transition.
            val command = captionCommand(inspect(), homeId, player) ?: run {
                delay(450)
                if (!parked() || !withContext(Dispatchers.Main) { bounds() == target }) return
                captionCommand(inspect(), homeId, player) ?: return
            }
            if (!withContext(Dispatchers.Main) { bounds() == target } || !parked()) return
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val response = LocalAdb.exec(command, timeoutMs = 4000, waitMs = 200, retry = false, before = { check(parked() && movable()) })
            if (response.isNotBlank()) android.util.Log.w("DWPanel", "Caption refresh returned a message")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Optional decoration fix. A missing view dump must not close a working panel.
            android.util.Log.w("DWPanel", "Caption refresh skipped: ${e.javaClass.simpleName}")
        } finally {
            refreshing.unlock()
        }
    }

    /** Restore only an existing, correctly sized player. No launch, resize or focus request. */
    fun matches(list: String, homeId: Int, area: String): Boolean {
        val home = task(list, HOME, homeId, 2) ?: return false
        val player = runningPlayer(list, list) ?: return false
        return home.area == "[0,0][1080,1920]" && player.stack == 2 && player.area == area
    }

    // A replacement launcher can still be in stack 1. Only adjust our UI here,
    // never use this relaxed check to issue a task or caption command.
    internal fun canAdopt(list: String, homeId: Int, area: String, dismissed: Boolean): Boolean {
        val home = task(list, HOME, homeId) ?: return false
        if (home.area != "[0,0][1080,1920]") return false
        val player = runningPlayer(list, list) ?: return false
        if (player.stack != 2 || player.area != area) return false
        val lines = list.lineSequence().map { it.trim() }
        fun visible(id: Int, component: String) = lines.any {
            it.startsWith("taskId=$id: $component ") && " visible=true" in it
        }
        if (!visible(homeId, HOME) || !visible(player.id, PLAYER)) return false
        return !dismissed || lines.any { it.startsWith("mCurrentFocus=") && it.endsWith(" u0 $PLAYER}") }
    }

    suspend fun visiblePanel(homeId: Int, target: Rect, dismissed: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!valid(target) || entry() == Entry.BLOCKED) return@withContext false
        val area = "[${target.left},${target.top}][${target.right},${target.bottom}]"
        // Avoid an activity dump on ordinary Home screens with no player in this slot.
        val command = "am stack list | grep -E '^Stack id=|taskId=.*: (org.oceanlive.nova/|com.coastplay/)'"
        try {
            val list = LocalAdb.exec(command, timeoutMs = 1200, limit = 32768, waitMs = 200, retry = false)
            if (list.lineSequence().none { "$PLAYER bounds=$area " in it && " visible=true" in it })
                return@withContext false
            val inspect = if (dismissed) "$INSPECT; dumpsys window windows | grep mCurrentFocus" else INSPECT
            val verified = LocalAdb.exec(inspect, timeoutMs = 1800, limit = 32768, waitMs = 200, retry = false)
            canAdopt(verified, homeId, area, dismissed)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    }

    suspend fun ready(homeId: Int, target: Rect): Boolean = withContext(Dispatchers.IO) {
        if (!valid(target) || entry() == Entry.BLOCKED) return@withContext false
        val list = try {
            LocalAdb.exec(INSPECT, timeoutMs = 1200, limit = 32768, waitMs = 200, retry = false)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { return@withContext false }
        val player = runningPlayer(list, list) ?: return@withContext false
        if (list.lineSequence().map { it.trim() }.none {
                it.startsWith("taskId=${player.id}: $PLAYER ") && " visible=true" in it
            }) return@withContext false
        matches(list, homeId, "[${target.left},${target.top}][${target.right},${target.bottom}]")
    }

    // Oreo may reapply its default portrait bounds after a successful resize.
    // Retry a resize once on fresh task evidence, never repeat a stack transfer.
    // Kept for one launch, also when Home's screen is replaced before it is finished.
    internal class FitAttempts(launched: String? = null) {
        private val sent = java.util.concurrent.ConcurrentHashMap<String, Int>()
        private val areas = java.util.Collections.synchronizedSet(setOfNotNull(launched).toMutableSet())
        @Volatile private var asked = false
        /** CoastPlay was seen in the freeform stack: out of it again, somebody enlarged it. */
        @Volatile var joined = false
        @Volatile var resumed = false
            private set

        /** The one later try: its resizes count anew, stack moves never do. */
        fun resume() {
            resumed = true
            sent.keys.removeAll { it.startsWith("am task resize ") }
        }

        /** Asked Android for [slot] while the window was at [from]. */
        fun placing(from: String, slot: String) { asked = true; areas.add(from); areas.add(slot) }

        /** Once a size was asked for, a window that is anywhere else was put there by hand. */
        fun mayPlace(area: String): Boolean = defaultArea(area) || area in areas || !resumed && !asked

        fun allow(command: String): Boolean {
            val count = sent[command] ?: 0
            if (count >= (if (command.startsWith("am task resize ")) 2 else 1)) return false
            sent[command] = count + 1
            return true
        }
    }

    /** Pure: whether the player's page stands lower or shorter than its window [area]: the caption's height was kept ([ReturnRefresh]). */
    internal fun insetKept(info: String, area: String): Boolean {
        val (_, top, _, bottom) = areaPattern.matchEntire(area)?.groupValues?.drop(1)?.map { it.toIntOrNull() ?: return false } ?: return false
        val content = info.lineSequence().map { it.trim() }.filter { it.endsWith("android:id/content}") }.singleOrNull() ?: return false
        val (from, _, to) = contentPattern.find(content)?.groupValues?.drop(1)?.map { it.toIntOrNull() ?: return false } ?: return false
        return from != 0 || to != bottom - top
    }

    /**
     * After a return from the tall view, with Driftwood on screen again: Oreo's caption and what it leaves behind, where they are
     * there at all. They took three seconds before the page was shown, and moved the picture each time (recorded in a car, 2026-12-30).
     */
    suspend fun tidy(homeId: Int, target: Rect, still: () -> Boolean) = withContext(Dispatchers.IO) {
        fun inspect() = LocalAdb.exec(CAPTION_INSPECT, timeoutMs = 2500, limit = 32768, waitMs = 200, retry = false)
        suspend fun there() = movable() && withContext(Dispatchers.Main) { still() }
        try {
            delay(700)
            if (!there()) return@withContext
            val player = inspect().let { runningPlayer(it, it) }?.takeIf { it.stack == 2 && it.area == area(target) } ?: return@withContext
            clearCaption(homeId, player, { if (still()) target else Rect() }, target)
            val info = inspect()
            if (!insetKept(info, player.area) || !there()) return@withContext
            note("return · the caption's height was kept, refreshed")
            ReturnRefresh(true).command(info, homeId, player)?.let { LocalAdb.exec(it, timeoutMs = 3500, waitMs = 500, retry = false, before = { check(movable()) }) }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            android.util.Log.w("DWPanel", "Return tidy skipped: ${e.javaClass.simpleName}")
        }
    }

    // The player can retain the caption-height inset after its decor is hidden.
    // Refresh only the live task on a deliberate return. Keep shrink and restore
    // in one shell request so disposing the Compose screen cannot strand it.
    internal class ReturnRefresh(private val requested: Boolean) {
        private var sent = false
        fun command(info: String, homeId: Int, player: Task): String? {
            if (!requested || sent || !matches(info, homeId, player.area) ||
                runningPlayer(info, info) != player) return null
            val lines = info.lineSequence().map { it.trim() }
            val focus = lines.singleOrNull { it.startsWith("mCurrentFocus=") } ?: return null
            if (!focus.endsWith(" u0 $HOME}") && !focus.endsWith(" u0 $PLAYER}")) return null
            if (lines.none { it.startsWith("taskId=${player.id}: $PLAYER ") && " visible=true" in it }) return null
            val area = areaPattern.matchEntire(player.area) ?: return null
            val (x, y, right, bottom) = area.groupValues.drop(1).map { it.toIntOrNull() ?: return null }
            if (right > 1080 || bottom > 1920 || right - x < 400 || bottom - y < 208) return null
            sent = true
            val resize = "am task resize ${player.id} $x $y $right"
            return "trap '$resize $bottom' EXIT; $resize ${bottom - 8} && sleep 0.4; $resize $bottom && trap - EXIT"
        }
    }

    // A slow start or a slow answer gets more passes, all within FIT_MS.
    private val FIT_WAITS = listOf(250L, 350L, 500L, 600L, 700L, 800L, 400L, 400L, 350L, 350L)
    /** To the tall view and back ([quick]): both windows are there, and the driver looks at it. */
    private val QUICK_WAITS = listOf(0L, 120L, 200L, 300L)
    private const val FIT_MORE = 12
    private const val FIT_MS = 12_000L

    /** [placed] (main thread): CoastPlay has its place, what is left is only looked at: the page may come in front of its overhang. */
    suspend fun fit(homeId: Int, windowed: Boolean, quick: Boolean = false, attempted: FitAttempts = FitAttempts(), placed: (Rect) -> Unit = {},
                    bounds: () -> Rect): Result = withContext(Dispatchers.IO) {
        var stage = "checking the panel"
        fun failure(reason: String): Result {
            note("$stage · $reason")
            return Result(reason = reason)
        }
        if (homeId <= 0) return@withContext failure("No Driftwood task ID")
        if (!valid(withContext(Dispatchers.Main) { bounds() })) return@withContext failure("Panel outside display")
        fun run(cmd: String): String {
            ensureActive()
            check(movable())
            return LocalAdb.exec(cmd, timeoutMs = 3500, limit = 32768, waitMs = 500, retry = false, before = { ensureActive(); check(movable()) })
        }
        var issue = "Window list unavailable"
        val until = android.os.SystemClock.elapsedRealtime() + FIT_MS
        var captionChecked = false
        fun change(label: String, command: String) {
            stage = label
            issue = "Android did not finish $label"
            // Not counted as sent if run() would refuse it.
            ensureActive()
            check(movable())
            if (!attempted.allow(command)) return
            val response = run(command)
            if (response.isNotBlank()) android.util.Log.w("DWPanel", "$label returned a message")
        }
        try {
            for (pass in 0 until FIT_WAITS.size + FIT_MORE) {
                delay(if (quick) QUICK_WAITS.getOrElse(pass) { FIT_WAITS.getOrElse(pass) { 500L } } else FIT_WAITS.getOrElse(pass) { 500L })
                if (android.os.SystemClock.elapsedRealtime() >= until) break
                if (!movable()) {
                    issue = if (usable()) "The car's lock is up" else "Close the camera and try again"
                    if (!usable() && !parkUnread(entry(), Hub.state.value.vehicle?.gear)) break
                    continue
                }
                try {
                    stage = "reading windows"
                    val list = run(INSPECT)
                    val dw = task(list, HOME, taskId = homeId)
                    if (dw == null) {
                        issue = if ("Stack id=" in list) "Driftwood task not found" else "Window list unavailable"
                        continue
                    }
                    val restoreHome = homeCommand(dw)
                    if (dw.stack == 2 && restoreHome != null) {
                        change("sizing Driftwood", restoreHome)
                        continue
                    }
                    val cp = runningPlayer(list, list)
                    if (cp == null) {
                        issue = "No unique running CoastPlay window"
                        if (pass >= FIT_WAITS.lastIndex) break
                        continue
                    }
                    android.util.Log.i("DWPanel", "Home $dw Player $cp")
                    if (cp.stack == 1) {
                        if (!captionChecked && (attempted.joined || attempted.resumed))
                            return@withContext failure("CoastPlay was enlarged")
                        change("moving CoastPlay", "am stack move-task ${cp.id} 2 true")
                        continue
                    }
                    attempted.joined = true
                    if (restoreHome != null) {
                        change("moving and sizing Driftwood", restoreHome)
                        continue
                    }
                    val rect = withContext(Dispatchers.Main) { bounds() }
                    if (!valid(rect)) return@withContext failure("Resized panel outside display")
                    val slot = "[${rect.left},${rect.top}][${rect.right},${rect.bottom}]"
                    if (cp.area == slot) {
                        if (windowed && !quick && !captionChecked) {     // (a return: [tidy], once it is seen)
                            captionChecked = true
                            withContext(Dispatchers.Main) { placed(rect) }
                            clearCaption(homeId, cp, bounds, rect)
                            issue = "CoastPlay bounds not confirmed after caption refresh"
                            continue
                        }
                        return@withContext Result(rect)
                    }
                    if (!attempted.mayPlace(cp.area)) return@withContext failure("CoastPlay was moved")
                    attempted.placing(cp.area, slot)
                    change("sizing CoastPlay", sizeCommand(cp, rect.left, rect.top, rect.right, rect.bottom))
                } catch (e: java.io.IOException) {
                    // Not final: the next pass reads the windows again before it sends anything.
                    issue = when (e) {
                        is LocalAdb.StreamTimeout, is java.net.SocketTimeoutException -> "Timeout $stage"
                        is java.net.ConnectException -> "Local ADB unavailable"
                        else -> "$stage · ${e.javaClass.simpleName}"
                    }
                } catch (e: IllegalStateException) {
                    if (e is CancellationException || movable()) throw e
                    issue = if (usable()) "The car's lock is up" else "Close the camera and try again"
                }
            }
            failure(issue)
        } catch (e: CancellationException) {
            note("$stage · interrupted, Home's screen changed")
            throw e
        } catch (e: Exception) {
            failure(if (!usable()) "Close the camera and try again" else e.javaClass.simpleName)
        }
    }
}
