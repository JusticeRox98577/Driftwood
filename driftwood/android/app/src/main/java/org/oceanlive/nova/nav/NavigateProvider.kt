package org.oceanlive.nova.nav

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.oceanlive.nova.Demo
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.UpdateBridge

/**
 * "Navigate to" from CoastPlay (a place shared from a phone): planned on the Navigate tab, where it waits for the driver's
 * tap on Start. It never replaces a trip under way, a route the driver has open or one still being planned
 * ([NavHandoff.offer]).
 *
 *   contentResolver.call(Uri.parse("content://org.oceanlive.nova.navigate"), "navigate", null, extras)
 *     extras: name (String), address (String), lat and lon (Double, degrees, both or neither)
 *     -> status: ok | failed, reason. failed: nothing was done, CoastPlay's window stays ([refusal]).
 *
 * A provider's call() because Android names its caller (Binder.getCallingUid), which it doesn't for an activity or a
 * broadcast: only CoastPlay signed with its maintainer's certificate gets in, anything else gets a SecurityException. What
 * it sends is still cleaned and cut ([Destination]). The destination is never logged.
 */
class NavigateProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: throw SecurityException("no context")
        UpdateBridge.callerPackage(ctx.packageManager, Binder.getCallingUid())
            ?: throw SecurityException("Driftwood takes destinations from CoastPlay only")
        if (method != METHOD) throw IllegalArgumentException("unknown method")
        val to = Destination.of(extras?.getString("name"), extras?.getString("address"),
            extras?.get("lat") as? Double, extras?.get("lon") as? Double) ?: return answer("failed", "no destination")
        refusal(NavHandoff.inDock(ctx, Demo.hardwarePresent(ctx)), NavApi.signedIn(ctx), Driving.knownDriving(Hub.state.value.vehicle))
            ?.let { return answer("failed", it) }
        // planning and Driftwood's coming to the front belong on the main thread; the caller doesn't wait for them
        val app = ctx.applicationContext ?: ctx
        Handler(Looper.getMainLooper()).post {
            runCatching {
                if (!NavHandoff.offer(app, to.label, to.lat, to.lon, to.query, externalUri = null, externalApp = null, autoStart = false))
                    NavHandoff.show(app)          // not signed in, and not driving: the tab says so
            }.onFailure { Log.w(TAG, "navigate failed: ${it.javaClass.simpleName}") }
        }
        return answer("ok")
    }

    private fun answer(status: String, reason: String = "") = Bundle().apply { putString("status", status); putString("reason", reason) }
        .also { Log.i(TAG, "navigate: $status $reason") }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int = throw UnsupportedOperationException()

    companion object {
        private const val TAG = "NovaNavigate"
        const val METHOD = "navigate"

        /**
         * Pure: why a destination isn't taken now, or null. Without Navigate in the dock ([inDock]) there is nowhere to show
         * it. Signed out, the tab says so, but not in place of CoastPlay's directions while driving.
         */
        internal fun refusal(inDock: Boolean, signedIn: Boolean, driving: Boolean): String? = when {
            !inDock -> "Navigate isn't in Driftwood's dock"
            !signedIn && driving -> "Sign in to Ocean Live in Driftwood"
            else -> null
        }
    }
}

/** A destination another app handed over, cleaned: a position ([lat], [lon]) or a text to search ([query]), never both. */
internal data class Destination(val label: String, val lat: Double?, val lon: Double?, val query: String?) {
    companion object {
        const val MAX_NAME = 80
        const val MAX_ADDRESS = 200
        /** The whole text is one coordinate pair: "12, 34 Main St" is an address. */
        private val PAIR = Regex("""(-?\d{1,3}(?:\.\d{1,15})?)\s?,\s?(-?\d{1,3}(?:\.\d{1,15})?)""")

        /** Pure: null when there is nowhere to go. A position counts only when it is a real one (not 0,0). */
        fun of(name: String?, address: String?, lat: Double?, lon: Double?): Destination? {
            val n = clean(name, MAX_NAME); val a = clean(address, MAX_ADDRESS)
            val at = position(lat, lon) ?: PAIR.matchEntire(a)?.let { m -> position(m.groupValues[1].toDoubleOrNull(), m.groupValues[2].toDoubleOrNull()) }
            val label = n.ifEmpty { clean(a, MAX_NAME) }
            if (at != null) return Destination(label.ifEmpty { "Destination" }, at.first, at.second, null)
            val query = a.ifEmpty { n }
            return if (query.isEmpty()) null else Destination(label, null, null, query)
        }

        private fun position(lat: Double?, lon: Double?): Pair<Double, Double>? =
            if (lat == null || lon == null || !(lat in -90.0..90.0) || !(lon in -180.0..180.0) || (lat == 0.0 && lon == 0.0)) null else lat to lon

        /** Pure: [text] on one line without control and invisible formatting characters, at most [max] characters. */
        fun clean(text: String?, max: Int): String {
            val out = StringBuilder()
            for (c in text.orEmpty().take(max * 4)) {
                val t = Character.getType(c).toByte()
                when {
                    c.isWhitespace() || t == Character.CONTROL || t == Character.LINE_SEPARATOR || t == Character.PARAGRAPH_SEPARATOR ->
                        if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
                    t == Character.FORMAT || t == Character.PRIVATE_USE || t == Character.UNASSIGNED -> {}
                    else -> out.append(c)
                }
            }
            var s = out.toString().trim()
            if (s.length > max) s = s.take(if (s[max - 1].isHighSurrogate()) max - 1 else max).trim()
            return s
        }
    }
}
