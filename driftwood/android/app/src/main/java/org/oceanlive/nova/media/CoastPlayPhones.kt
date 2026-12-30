package org.oceanlive.nova.media

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.CoastPlaySwap
import org.oceanlive.nova.icc.CoastPlayUpdateAsk

/**
 * What CoastPlay knows about the paired phones it has met: which kind each is, and its model and version.
 *
 *   content://com.coastplay.nova/phones, selectionArgs: the addresses -> a row for each one it knows: address, kind
 *   ("iphone" or "android"), label ("iPhone 17 Pro · iOS 27.2", or nothing)
 *
 * No CoastPlay, an older one (no answer) or one that doesn't let this build ask: nothing is known, and nothing is said
 * about it. Asked when a list is shown or its phones change. Kept nowhere, and no address or name stands in a log.
 */
internal object CoastPlayPhones {
    /** [kind] null: a word this Driftwood doesn't know. */
    data class Known(val kind: BtKind?, val label: String)

    private const val PATH = "phones"
    /** The most addresses it takes at once. */
    const val MOST = 32

    /** Pure: the addresses to ask for. */
    fun asked(addresses: Collection<String>): List<String> = addresses.filter { it.isNotBlank() }.distinct().take(MOST)

    /** Pure: one row of the answer; null: it says nothing. */
    fun known(kind: String?, label: String?): Known? {
        val k = when (kind) { "iphone" -> BtKind.IPHONE; "android" -> BtKind.ANDROID; else -> null }
        val words = label.orEmpty().filterNot { it.isISOControl() }.trim().take(60)
        return if (k == null && words.isEmpty()) null else Known(k, words)
    }

    /** What is known about [addresses], by address. */
    suspend fun ask(c: Context, addresses: Collection<String>): Map<String, Known> {
        val list = asked(addresses)
        return if (list.isEmpty()) emptyMap() else withContext(Dispatchers.IO) { runCatching { read(c.applicationContext, list) }.getOrDefault(emptyMap()) }
    }

    private fun read(c: Context, addresses: List<String>): Map<String, Known> {
        val pkg = CoastPlaySwap.installed(c.packageManager)?.takeIf { CoastPlayUpdateAsk.hasProvider(c.packageManager, it) } ?: return emptyMap()
        val uri = Uri.parse("content://${CoastPlayUpdateAsk.authority(pkg)}/$PATH")
        val client = c.contentResolver.acquireUnstableContentProviderClient(uri) ?: return emptyMap()
        val out = HashMap<String, Known>()
        client.use { it.query(uri, null, null, addresses.toTypedArray(), null) }?.use { r ->
            val a = r.getColumnIndex("address"); val k = r.getColumnIndex("kind"); val l = r.getColumnIndex("label")
            while (a >= 0 && r.moveToNext()) {
                val at = r.getString(a) ?: continue
                known(if (k < 0) null else r.getString(k), if (l < 0) null else r.getString(l))?.let { out[at] = it }
            }
        }
        return out
    }
}
