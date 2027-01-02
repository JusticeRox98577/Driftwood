package org.oceanlive.nova.profile

import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.ui.AppOrder
import org.oceanlive.nova.ui.MyArt
import org.oceanlive.nova.ui.MyLook

/**
 * What a driver has beside the app's plain settings ([ProfileSections.OWN]), between the fields of their [Profile] and their
 * account: OV Oops or not, their own theme, the order of the apps, the music apps and the sound. In a section of its own, so that
 * an older Driftwood in another car takes no notice. A theme goes without its picture, which is a file of this car. Pure.
 */
internal object ProfileOwn {
    /** The server takes 4 KB for a section it doesn't know, and refuses the whole profile over one that is larger. */
    const val MOST = 3_900

    /** [theme]: the one of their own that is on ([Profile.mine]). */
    fun of(p: Profile, theme: MyLook?): JSONObject {
        val o = JSONObject().put("oops", p.stock)
        if (p.apps.first.isNotEmpty()) o.put("first", JSONArray(p.apps.first))
        if (p.apps.hidden.isNotEmpty()) o.put("hidden", JSONArray(p.apps.hidden.sorted()))
        p.music?.let { o.put("music", JSONArray(it)) }
        p.sound?.let { o.put("sound", it) }
        theme?.takeIf { it.id == p.mine }?.let { o.put("theme", plain(it).toJson()) }
        for (k in listOf("hidden", "theme", "music", "first")) if (o.toString().toByteArray().size > MOST) o.remove(k)
        return o
    }

    /**
     * [now], as this car has it, with what only [before] has because it is missing here ([missing]): an app the other car has, and a
     * theme there was no room for ([themeWaits]). Not having it isn't the driver's choice, so the account keeps it.
     */
    fun keep(before: JSONObject, now: JSONObject, themeWaits: Boolean, missing: (String) -> Boolean): JSONObject = now.apply {
        fun list(o: JSONObject, k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } }
        for (k in listOf("first", "hidden", "music")) {
            val was = list(before, k) ?: continue
            val has = list(this, k) ?: if (k == "music") continue else emptyList()
            val away = was.filter { it !in has && missing(it) }
            if (away.isNotEmpty()) put(k, JSONArray(if (was - away.toSet() == has) was else has + away))
        }
        if (themeWaits && !has("theme")) before.optJSONObject("theme")?.let { put("theme", it) }
        for (k in listOf("hidden", "theme", "music", "first")) if (toString().toByteArray().size > MOST) remove(k)
    }

    private fun plain(t: MyLook) = t.copy(picture = null, art = t.art.takeIf { it != MyArt.PICTURE })

    /** The driver's own theme in [section], with the picture that [here] (the same theme in this car) has; null: none. */
    fun theme(section: JSONObject, here: (String) -> MyLook?): MyLook? = section.optJSONObject("theme")?.let { o -> runCatching { MyLook.fromJson(o) }.getOrNull() }?.let { t ->
        here(t.id)?.takeIf { it.picture != null }?.let { t.copy(picture = it.picture, art = t.art ?: it.art) } ?: t
    }

    /** [p] with what [section] says; [theme]: the id of their own theme, once it is in this car. */
    fun into(p: Profile, section: JSONObject, theme: String?): Profile {
        fun list(k: String) = section.optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) } }
        return p.copy(stock = section.optBoolean("oops", p.stock), mine = theme, music = list("music"), sound = section.optString("sound").takeIf { it.isNotEmpty() },
            apps = AppOrder.Arranged(list("first").orEmpty(), list("hidden").orEmpty().filterNot(AppOrder::stays).toSet()))
    }
}
