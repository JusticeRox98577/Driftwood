package org.oceanlive.nova.media

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The Prime Video tile's icon: the site's own icon, fetched from primevideo.com on the car the first time and kept,
 * the way a browser shows a bookmark's icon. Driftwood ships no Amazon artwork; until the icon has been fetched (or
 * when it can't be), the tile shows Driftwood's own initial badge.
 */
object PrimeIcon {
    private const val SITE = "https://www.primevideo.com/"
    private const val MAX_BYTES = 512 * 1024
    private const val MAX_HOPS = 5
    private const val RETRY_MS = 6 * 60 * 60 * 1000L   // a failed fetch is tried again after six hours

    /** Pure: the best icon address the page names: apple-touch-icon first (bigger), then icon, then /favicon.ico. */
    fun iconUrl(html: String, base: String = SITE): String {
        val links = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(html).map { it.value }.toList()
        fun attr(tag: String, name: String) =
            Regex("\\b$name\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1)
        val pick = links.firstOrNull { attr(it, "rel")?.lowercase()?.contains("apple-touch-icon") == true }
            ?: links.firstOrNull { attr(it, "rel")?.lowercase()?.split(' ')?.contains("icon") == true }
        val href = pick?.let { attr(it, "href") } ?: return URL(URL(base), "/favicon.ico").toString()
        return URL(URL(base), href.replace("&amp;", "&")).toString()
    }

    /** Pure: only https icons from Amazon's own hosts are fetched. */
    fun allowed(url: String): Boolean = runCatching {
        val u = URL(url)
        u.protocol == "https" && PrimeVideo.allowedHost(u.host)
    }.getOrDefault(false)

    private fun file(c: Context) = File(c.filesDir, "prime-icon.img")
    private fun stamp(c: Context) = File(c.filesDir, "prime-icon.failed")

    private fun load(c: Context): ImageBitmap? =
        file(c).takeIf { it.length() > 0 }?.let { f -> runCatching { BitmapFactory.decodeFile(f.path)?.asImageBitmap() }.getOrNull() }

    /** Pure: where a redirect from [url] to [location] goes, or null when that isn't an Amazon https address. */
    fun redirect(url: String, location: String?): String? = runCatching {
        URL(URL(url), location!!).toString().takeIf { allowed(it) }
    }.getOrNull()

    /** Redirects are followed by hand, so every address asked is one of Amazon's own over https. */
    private fun get(url: String): ByteArray? {
        var at = url
        repeat(MAX_HOPS) {
            if (!allowed(at)) return null
            val c = URL(at).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 15_000; c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", PrimeVideo.USER_AGENT)
            try {
                when (c.responseCode) {
                    200 -> return org.oceanlive.nova.bb.readCapped(c.inputStream, MAX_BYTES).takeIf { it.isNotEmpty() }
                    301, 302, 303, 307, 308 -> at = redirect(at, c.getHeaderField("Location")) ?: return null
                    else -> return null
                }
            } finally { c.disconnect() }
        }
        return null
    }

    /** The last try in this process: the stamp file can't be written when the storage is full. */
    @Volatile private var triedAt = 0L

    /** Fetches and keeps the icon if it isn't there yet. Blocking: call off the main thread. */
    fun fetch(c: Context): ImageBitmap? {
        load(c)?.let { return it }
        val now = System.currentTimeMillis()
        if (now - maxOf(stamp(c).lastModified(), triedAt) in 0 until RETRY_MS) return null
        triedAt = now
        return runCatching {
            val page = get(SITE)?.toString(Charsets.UTF_8) ?: error("no page")
            val url = iconUrl(page)
            check(allowed(url)) { "not an Amazon icon" }
            val bytes = get(url) ?: error("no icon")
            checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "not an image" }
            file(c).writeBytes(bytes)
            load(c)
        }.getOrElse { runCatching { stamp(c).writeText(""); stamp(c).setLastModified(System.currentTimeMillis()) }; null }
    }
}

/** The kept Prime Video icon, fetched in the background the first time; null until then (show the badge). */
@Composable
fun rememberPrimeIcon(): ImageBitmap? {
    val c = LocalContext.current.applicationContext
    var icon by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(Unit) { icon = withContext(Dispatchers.IO) { PrimeIcon.fetch(c) } }
    return icon
}
