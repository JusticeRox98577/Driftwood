package org.oceanlive.nova.ui

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.BuildConfig
import org.oceanlive.nova.Platform
import org.oceanlive.nova.SafeStart
import org.oceanlive.nova.icc.LocalAdb

/** What stands at the map's place on an upright Home. The saved word is the entry's name. */
internal enum class HomeMap(val label: String) { OPENSTREETMAP("OpenStreetMap"), COASTPLAY("CoastPlay"), AUTOMATIC("Automatic") }

/** Whether CoastPlay may stand in a window of its own over Driftwood (ui/HomeProjection.kt), on the ICC's Android 8.1. */
internal object CoastPlayWindowSetting {
    private const val FREEFORM = "enable_freeform_support"
    private const val KEY = "homeMap"
    /** Before there was "Automatic": on or off. */
    private const val WAS_ON = "enabled"
    /** The boot in which Driftwood wrote [FREEFORM]. */
    private const val WRITTEN_IN = "freeformBoot"
    private fun prefs(c: Context) = c.getSharedPreferences("coastplay_window", Context.MODE_PRIVATE)
    fun eligible(sdk: Int, icc: Boolean, build: String) = sdk == 27 && icc &&
        (build == "iccPublic" || build == "iccTester" || build == "iccFast" || build == "iccLocal")
    /** Whether this build has the setting at all: the page and the search ask the same. */
    fun offered(icc: Boolean) = eligible(Build.VERSION.SDK_INT, icc, BuildConfig.BUILD_TYPE)
    fun supported(c: Context) = offered(Platform.isIcc(c))
    fun defaultOn(build: String) = build == "iccLocal"

    /** Pure: the choice from the [word] saved, else from the switch there [was] before, else this build's own. */
    fun choice(word: String?, was: Boolean?, build: String): HomeMap = HomeMap.entries.firstOrNull { it.name == word }
        ?: if (was ?: defaultOn(build)) HomeMap.COASTPLAY else HomeMap.OPENSTREETMAP

    private var known: HomeMap? by mutableStateOf(null)
    fun saved(c: Context): HomeMap = known ?: prefs(c).let { p ->
        choice(p.getString(KEY, null), if (p.contains(WAS_ON)) p.getBoolean(WAS_ON, false) else null, BuildConfig.BUILD_TYPE) }
    /** What "Automatic" did so far; it starts again when it is chosen. */
    var auto = HomeMapAuto()
        private set
    fun freeform(c: Context) = Build.VERSION.SDK_INT == 27 &&
        Settings.Global.getInt(c.contentResolver, FREEFORM, 0) == 1

    /** Pure: Android reads [FREEFORM] at boot only, so one written in this very [boot] does nothing yet (-1: not known). */
    fun waitsForBoot(writtenIn: Int, boot: Int) = writtenIn >= 0 && writtenIn == boot
    private fun boot(c: Context) = Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1)

    // Window transparency is chosen before setContent. Keep the host, overlay
    // and every theme on the same mode until the process next starts.
    // Not in a safe start: after repeated crashes Driftwood comes up as an ordinary screen.
    private var startup: Boolean? = null
    val running get() = startup == true
    fun active(c: Context) = startup ?: (supported(c) && saved(c) != HomeMap.OPENSTREETMAP && freeform(c) &&
        !waitsForBoot(prefs(c).getInt(WRITTEN_IN, -1), boot(c)) && !SafeStart.paused).also { startup = it }

    /** Saves the choice, in any gear and with the gear not read yet: only the window itself waits for Park. Null: done, else why not. */
    suspend fun save(c: Context, want: HomeMap): String? = withContext(Dispatchers.IO) {
        if (!supported(c)) return@withContext "Android didn't allow windows. Try again."
        val edit = prefs(c).edit().putString(KEY, want.name).remove(WAS_ON)
        if (want != HomeMap.OPENSTREETMAP && !freeform(c)) {
            // Never disable a shared system feature when the owner turns off only Driftwood's use of it.
            try {
                LocalAdb.exec("settings put global $FREEFORM 1", timeoutMs = 3000, waitMs = 300, retry = false)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { return@withContext "This car's ADB didn't answer. Try again." }
            if (!freeform(c)) return@withContext "Android didn't allow windows. Try again."
            edit.putInt(WRITTEN_IN, boot(c))
        }
        if (!edit.commit()) return@withContext "Couldn't save the setting."
        auto = HomeMapAuto()
        known = want
        null
    }
}

/** Changes the setting off the main thread, and the one line under it: only when something is wrong or still to do. */
internal class CoastPlayWindowChoice(val map: HomeMap, val busy: Boolean, val status: String?, val wrong: Boolean, val set: (HomeMap) -> Unit)

@Composable
internal fun rememberCoastPlayWindowChoice(context: Context): CoastPlayWindowChoice {
    val setting = CoastPlayWindowSetting
    val scope = rememberCoroutineScope()
    val map = setting.saved(context)
    val on = map != HomeMap.OPENSTREETMAP
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val off = on && !setting.freeform(context)
    val old = map == HomeMap.AUTOMATIC && CoastPlaySession.said.collectAsState().value?.old == true
    if (map == HomeMap.AUTOMATIC) FollowCoastPlaySession()
    val status = error ?: when {
        busy -> "Saving…"
        off -> "Android's windows are off. Choose ${map.label} again."
        old -> "CoastPlay needs an update for Automatic"
        // (Driftwood has no button that restarts the whole screen)
        on != setting.active(context) && !SafeStart.paused -> "Restart the screen to finish"
        else -> null
    }
    return CoastPlayWindowChoice(map, busy, status, error != null || (off || old) && !busy) { want ->
        if (!busy) {
            busy = true
            scope.launch {
                try {
                    error = setting.save(context.applicationContext, want)
                } finally { busy = false }
            }
        }
    }
}

/** In the order of [HomeMap]. */
private val MAP_SIGNS = listOf(Sign.Line(NovaIcon.MAP), Sign.CoastPlay, Sign.Line(NovaIcon.AUTO))

/**
 * Settings, Map: what stands at the top of an upright Driftwood, its own map as ever, CoastPlay in a window of its own, or
 * CoastPlay only while a phone runs in it (ui/HomeMapAuto.kt).
 * Only with CoastPlay here (or still chosen, so that it can be taken back).
 */
@Composable
internal fun HomeMapSetting(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    if (!CoastPlayWindowSetting.supported(context)) return
    val choice = rememberCoastPlayWindowChoice(context)
    if (rememberCoastPlay() == null && choice.map == HomeMap.OPENSTREETMAP) return
    SettingPick("Home map", HomeMap.entries.map { it.label }, choice.map.ordinal, modifier, 18.sp,
        line = "Experimental · CoastPlay in its own window, in Park", enabled = !choice.busy, icons = MAP_SIGNS) { choice.set(HomeMap.entries[it]) }
    choice.status?.let { SettingStatus(it, color = if (choice.wrong) NovaColors.Warn else NovaColors.Muted) }
}
