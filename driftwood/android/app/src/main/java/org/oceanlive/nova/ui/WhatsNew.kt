package org.oceanlive.nova.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.oceanlive.nova.BuildConfigInfo

/**
 * What this Driftwood brings (assets/help/whats_new.txt), in every look: a button in Settings, Updates, and after an update
 * one line on Home (ui/HomeNow.kt), in Park, until it was read or the car was driven with it there. Once for a version, and
 * never after a first install, where everything is new. A beta has a note of its own on top (what changed, what to test, how
 * to go back; tools/icc-release/beta_note.py), and as betas can share a version, each one is told of.
 */
internal object WhatsNew {
    private const val SEEN = "whatsNewSeen"
    private val now = MutableStateFlow<String?>(null)
    /** The version Home still has to tell of; null: nothing. */
    val waiting: StateFlow<String?> get() = now
    @Volatile private var shown = false
    /** What [SEEN] says once this build was told of ([mark]); null: not looked yet. */
    @Volatile private var mark: String? = null

    /** Looked at once, at the service's start. */
    fun start(context: Context) {
        val c = context.applicationContext
        kotlin.concurrent.thread(name = "whats-new", isDaemon = true) {
            runCatching {
                val version = BuildConfigInfo.version(c)
                val build = mark(version, BuildConfigInfo.versionCode(c), betaNote(c) != null)
                mark = build
                val p = c.packageManager.getPackageInfo(c.packageName, 0)
                if (due(prefs(c).getString(SEEN, null), build, updated = p.lastUpdateTime > p.firstInstallTime) && notes(c, version) != null) now.value = version
                else seen(c)
            }
        }
    }

    /** Pure: whether [version] is still to be told of: another was [seen] last, or none yet and this one came as an update. */
    fun due(seen: String?, version: String, updated: Boolean): Boolean = version != seen && (seen != null || updated)

    /** Pure: a build as [SEEN] keeps it: its version, a beta with its versionCode too. */
    fun mark(version: String, code: Long, beta: Boolean): String = if (beta) "$version beta $code" else version

    /** Its line stands on Home. */
    fun shown() { shown = true }
    /** The car is driven: who saw the line has had the time for it. */
    fun driven(context: Context) { if (shown && now.value != null) seen(context) }
    /** It was read. */
    fun seen(context: Context) {
        now.value = null
        prefs(context).edit().putString(SEEN, mark ?: BuildConfigInfo.version(context)).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    /** The notes of [version]; null: there are none. A file: not on the main thread. */
    fun notes(c: Context, version: String): String? =
        runCatching {
            fun file(name: String) = runCatching { c.assets.open("help/$name").bufferedReader().use { it.readText() } }.getOrNull()
            val own = Lang.code().takeIf { it != Lang.EN }?.let { file("whats_new.$it.txt") }
            withBeta(betaNote(c), notes(own, file("whats_new.txt"), version))
        }.getOrNull()

    /** Pure: [version]'s notes in the driver's language ([own]), else in [english]: a translation can lag behind. */
    fun notes(own: String?, english: String?, version: String): String? =
        own?.let { StockVersion.notes(it, version) } ?: english?.let { StockVersion.notes(it, version) }

    /** The note of the beta this is; null: it is no beta. */
    private fun betaNote(c: Context): String? =
        runCatching { c.assets.open("help/beta_note.txt").bufferedReader().use { it.readText() }.trim().ifEmpty { null } }.getOrNull()

    /** Pure: a beta's own note first, then its version's. */
    fun withBeta(beta: String?, notes: String?): String? = listOfNotNull(beta, notes).joinToString("\n\n").ifEmpty { null }

    internal fun showForPreview(version: String?) { now.value = version }
}

/** The notes of the Driftwood that is installed; null: there are none, or they are still being read. */
@Composable
internal fun rememberWhatsNew(): String? {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    fun read() = WhatsNew.notes(context, BuildConfigInfo.version(context))
    val notes by produceState(remember { if (preview) read() else null }) { value = withContext(Dispatchers.IO) { read() } }
    return notes
}

/** "What's new" in Settings, Updates. */
@Composable
internal fun WhatsNewButton() {
    val notes = rememberWhatsNew() ?: return
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true; WhatsNew.seen(context) }, modifier = Modifier.padding(top = 8.dp)) { RowTitle("What's new") }
    if (open) LongTextDialog(notes) { open = false }
}

/** A long text to read whole, in the look that is on. */
@Composable
internal fun LongTextDialog(text: String, onClose: () -> Unit) = NovaDialog(onDismissRequest = onClose) { AsRead {
    if (Stock.on) Column(Modifier.background(Stock.colours.body, RoundedCornerShape(20.dp)).padding(36.dp).heightIn(max = 900.dp)) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { StockLine(text) }
        StockButton("Close", Modifier.padding(top = 24.dp), filled = false, onClick = onClose)
    } else Column(Modifier.widthIn(max = 640.dp).background(NovaColors.Panel.copy(alpha = 1f), rounded(24.dp)).padding(24.dp).heightIn(max = 900.dp)) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { Text(text, color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Body, lineHeight = NovaType.Body * 1.4f) }
        Button(onClick = onClose, modifier = Modifier.padding(top = 18.dp)) { Text("Close") }
    }
} }
