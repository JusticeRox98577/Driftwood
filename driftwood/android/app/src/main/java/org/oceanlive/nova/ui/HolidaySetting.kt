package org.oceanlive.nova.ui

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.icc.CoastPlaySwap
import org.oceanlive.nova.icc.CoastPlayUpdateAsk
import org.oceanlive.nova.ui.kit.OutlinedButton

/**
 * CoastPlay's holiday effect (its Display, "Holiday"): snow, hearts, fireworks over the screen, with "Everywhere" over
 * Driftwood too. CoastPlay draws it and keeps the choice; Driftwood shows and changes that same choice and keeps nothing.
 *
 *   content://com.coastplay.nova/holiday -> rows: setting ("theme", "where", "access"), value, label (English), emoji, chosen ("1" or "0")
 *   call(content://com.coastplay.nova, "set_holiday", theme and / or where) -> status: ok | unknown
 *
 * CoastPlay lets only apps signed with Driftwood's release keys do either, and tells the uri's observers when it changes.
 * Without a CoastPlay that knows it there is no such setting.
 */
internal object CoastHoliday {
    private const val TAG = "CoastHoliday"
    private const val PATH = "holiday"
    private const val SET = "set_holiday"
    const val THEME = "theme"
    const val WHERE = "where"
    const val EVERYWHERE = "all_apps"

    data class Choice(val value: String, val label: String, val emoji: String = "")
    /** [allowed]: CoastPlay may draw over other apps, without which Everywhere is only in CoastPlay. */
    data class Said(val themes: List<Choice>, val theme: String, val places: List<Choice>, val where: String, val allowed: Boolean) {
        val waits get() = where == EVERYWHERE && !allowed
    }

    private val flow = MutableStateFlow<Said?>(null)
    val said: StateFlow<Said?> get() = flow
    /** One after the other: a choice and the answer to it never overtake each other. */
    private val work by lazy { Executors.newSingleThreadExecutor { Thread(it, "coastplay-holiday").apply { isDaemon = true } } }
    private var observed: String? = null

    private fun pkg(c: Context) = CoastPlaySwap.installed(c.packageManager)?.takeIf { CoastPlayUpdateAsk.hasProvider(c.packageManager, it) }

    /** Asks CoastPlay in the background. No answer at all (it is being replaced, say): the last one stays. */
    fun refresh(c: Context) {
        val app = c.applicationContext ?: c
        work.execute { runCatching { flow.value = read(app) }.onFailure { Log.w(TAG, "not asked: ${it.javaClass.simpleName}") } }
    }

    /** Sets [setting] in CoastPlay; what it then says is what is shown. */
    fun set(c: Context, setting: String, value: String) {
        flow.value = flow.value?.let { if (setting == THEME) it.copy(theme = value) else it.copy(where = value) }
        val app = c.applicationContext ?: c
        work.execute {
            runCatching {
                val uri = Uri.parse("content://${CoastPlayUpdateAsk.authority(pkg(app) ?: return@runCatching)}")
                app.contentResolver.acquireUnstableContentProviderClient(uri)?.use { it.call(SET, null, Bundle().apply { putString(setting, value) }) }
            }.onFailure { Log.w(TAG, "not set: ${it.javaClass.simpleName}") }
            runCatching { flow.value = read(app) }
        }
    }

    /** Null: no CoastPlay, or one that doesn't have it. Throws when it can't be asked now. */
    private fun read(c: Context): Said? {
        val pkg = pkg(c) ?: return null
        val uri = Uri.parse("content://${CoastPlayUpdateAsk.authority(pkg)}/$PATH")
        if (observed != pkg) {
            c.contentResolver.registerContentObserver(uri, false, object : ContentObserver(null) { override fun onChange(selfChange: Boolean) = refresh(c) })
            observed = pkg
        }
        val client = c.contentResolver.acquireUnstableContentProviderClient(uri) ?: error("CoastPlay didn't start")
        return try { client.use { it.query(uri, null, null, null, null)?.use(::said) } } catch (_: SecurityException) { null }      // (a build CoastPlay doesn't know, such as a debug one)
    }

    /** What CoastPlay's rows say; null when a choice is missing in them. */
    internal fun said(r: Cursor): Said? {
        val (s, v, l, e, on) = listOf("setting", "value", "label", "emoji", "chosen").map { r.getColumnIndex(it).also { i -> if (i < 0) return null } }
        val themes = ArrayList<Choice>(); val places = ArrayList<Choice>()
        var theme: String? = null; var where: String? = null; var allowed = true
        while (r.moveToNext()) {
            val value = r.getString(v) ?: continue
            val chosen = r.getString(on) == "1"
            when (r.getString(s)) {
                THEME -> { themes += Choice(value, r.getString(l).orEmpty(), r.getString(e).orEmpty()); if (chosen) theme = value }
                WHERE -> { places += Choice(value, r.getString(l).orEmpty()); if (chosen) where = value }
                "access" -> allowed = value == "1"
            }
        }
        return Said(themes, theme ?: return null, places, where ?: return null, allowed)
    }

    /** Android's page where CoastPlay is allowed to draw over other apps: the driver decides there. */
    fun openAccess(c: Context): Boolean = runCatching {
        c.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${pkg(c) ?: return false}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    internal fun setForPreview(said: Said?) { flow.value = said }
}

/** Settings, Theme: CoastPlay's holiday effect and where it shows, in one line. [page]: on OV Oops' first view of Display. */
@Composable
internal fun HolidaySetting(page: Boolean = false) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val preview = LocalInspectionMode.current         // a picture has no CoastPlay to ask
    OnResume { if (!preview) CoastHoliday.refresh(context) }
    val now = CoastHoliday.said.collectAsState().value ?: return
    val control: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DropButton("Holiday", now.themes.map { t -> if (t.emoji.isEmpty()) t.label else "${t.emoji} ${Lang.t(t.label)}" }, now.themes.indexOfFirst { it.value == now.theme }) { CoastHoliday.set(context, CoastHoliday.THEME, now.themes[it].value) }
            DropButton("Shows on", now.places.map { it.label }, now.places.indexOfFirst { it.value == now.where }) { CoastHoliday.set(context, CoastHoliday.WHERE, now.places[it].value) }
        }
    }
    val waits: @Composable () -> Unit = {
        if (now.waits) Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            SettingStatus("Only in CoastPlay until it may display over other apps.", Modifier.weight(1f))
            OutlinedButton(onClick = { if (!CoastHoliday.openAccess(context)) toast("This screen has no page for that.") }) { Text("Allow") }
        }
    }
    if (Stock.on) StockSettingAs("Holiday", "Holiday", line = "The same setting as in CoastPlay", page = page, under = waits, control = control)
    else { OneLine("Holiday", Modifier.padding(top = 18.dp), control = control); waits() }
}
