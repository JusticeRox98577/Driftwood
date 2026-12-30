package org.oceanlive.nova.ui

import android.content.Context
import android.content.res.Configuration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.util.Locale

/**
 * A language Driftwood's screens have. [country]: where it goes by when the car names none. Its words are in
 * assets/lang/<code>.json; its Help and What's new in assets/help, English where there is none yet.
 */
enum class Tongue(val code: String, val label: String, val country: String) {
    ENGLISH("en", "🇺🇸 English", "US"),
    UKRAINIAN("uk", "🇺🇦 Українська", "UA"),
    SPANISH("es", "🇪🇸 Español", "ES"),
    FRENCH("fr", "🇫🇷 Français", "FR"),
    GERMAN("de", "🇩🇪 Deutsch", "DE"),
    NORWEGIAN("nb", "🇳🇴 Norsk", "NO"),
    DUTCH("nl", "🇳🇱 Nederlands", "NL"),
    SWEDISH("sv", "🇸🇪 Svenska", "SE"),
    DANISH("da", "🇩🇰 Dansk", "DK"),
    ITALIAN("it", "🇮🇹 Italiano", "IT"),
    PORTUGUESE("pt", "🇵🇹 Português", "PT"),
    CHINESE("zh", "🇨🇳 简体中文", "CN"),
    JAPANESE("ja", "🇯🇵 日本語", "JP"),
    KOREAN("ko", "🇰🇷 한국어", "KR");

    companion object {
        /** The one for a language code of Android's: Norwegian has three. Null: Driftwood hasn't got it. */
        fun of(code: String): Tongue? = (if (code == "no" || code == "nn") "nb" else code).let { c -> entries.firstOrNull { it.code == c } }
    }
}

/**
 * Driftwood's language: English, or another ([Tongue]) when the car or the owner asks for it (ui/LanguageSettings.kt).
 * The screens keep their English words in the code; [t] looks each one up as it is drawn, so tests that read
 * the English stay as they are. Missing lines stay in English.
 */
object Lang {
    const val PREF = "language"
    const val SYSTEM = "system"
    const val EN = "en"

    private val choiceFlow = MutableStateFlow(SYSTEM)
    val choice: StateFlow<String> get() = choiceFlow

    /** The language is another than English. */
    @Volatile private var on = false
    /** The language whose table is in [map]. */
    @Volatile private var read = ""
    @Volatile private var map: Map<String, String> = emptyMap()
    @Volatile private var templates: List<Template> = emptyList()

    /** The car's own language and country, from before Driftwood changed anything: the units, the voice and the dates go by them. */
    private val own: Locale = Locale.getDefault()
    @Volatile private var changed = false

    /** The last lines looked up by a pattern, also those that have none: the driver display draws the same few many times a second. */
    private const val KEEP = 400
    private val found = object : LinkedHashMap<String, String>(KEEP, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > KEEP
    }

    val translated: Boolean get() = on

    fun load(context: Context) {
        val saved = context.getSharedPreferences("nova", Context.MODE_PRIVATE).getString(PREF, SYSTEM) ?: SYSTEM
        choiceFlow.value = saved
        apply(context)
    }

    /** Tests: load a translation table without assets. */
    internal fun loadJson(json: String, translated: Boolean = true) {
        on = translated; read = ""
        readJson(json)
    }

    fun set(context: Context, value: String) {
        val v = Tongue.of(value)?.code ?: SYSTEM
        context.getSharedPreferences("nova", Context.MODE_PRIVATE).edit().putString(PREF, v).apply()
        choiceFlow.value = v
        apply(context)
        locale()
        HelpReload.bump()
    }

    /** The language now ([Tongue.code]). */
    fun code(): String = pick(choiceFlow.value, own)

    /** Pure: the language for the driver's [choice] in a car set to [car]. */
    internal fun pick(choice: String, car: Locale): String = (Tongue.of(choice) ?: Tongue.of(car.language) ?: Tongue.ENGLISH).code

    /**
     * Pure: the locale to set for [lang] in a car set to [car], or null to leave everything alone, as for everybody with
     * English or the car's own language. The country stays the car's: another language makes nobody's miles kilometres.
     */
    internal fun localeFor(lang: String, car: Locale): Locale? = Tongue.of(lang).let { t ->
        if (t == null || t == Tongue.ENGLISH || Tongue.of(car.language) == t) null
        else Locale.Builder().setLanguage(t.code).setRegion(car.country.takeIf { it.length == 2 } ?: t.country).build()
    }

    /** The process' locale follows [localeFor], and goes back to the car's own when that is null. */
    private fun locale(): Locale? {
        val l = localeFor(code(), own)
        if (l != null) { Locale.setDefault(l); changed = true } else if (changed) { Locale.setDefault(own); changed = false }
        return l
    }

    /** [base] itself, or with another language one that differs from it in the language alone (an empty configuration: size, turn and night stay live). */
    fun wrap(base: Context): Context {
        val l = locale() ?: return base
        return base.createConfigurationContext(Configuration().apply { setLocale(l) })
    }

    private const val STEP = " › "

    /** [en] in the current language. */
    fun t(en: String): String {
        if (!on || en.isEmpty()) return en
        map[en]?.let { return it }
        if (en.none { it.isLetter() }) return en
        synchronized(found) { found[en] }?.let { return it }
        // where a setting is, "General › More › Driving side": each step by itself, as its own page writes it
        val said = if (STEP in en) en.split(STEP).joinToString(STEP) { t(it) } else matchTemplate(en) ?: en
        return said.also { synchronized(found) { found[en] = it } }
    }

    fun t(en: CharSequence): CharSequence = t(en.toString())

    /** The table is read only for those who want it: it is half a megabyte, at the very start. */
    private fun apply(context: Context) {
        val code = code()
        if (code != EN && read != code) {
            readJson(runCatching { context.assets.open("lang/$code.json").bufferedReader().use { it.readText() } }.getOrDefault("{}"))
            read = code
        }
        on = code != EN
    }

    private fun readJson(json: String) {
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return
        val exact = HashMap<String, String>(obj.length())
        val temps = ArrayList<Template>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.optString(k)
            if (k.isEmpty() || v.isEmpty()) continue
            exact[k] = v
            if ('{' in k && '}' in k) Template.of(k, v)?.let { temps += it }
        }
        map = exact
        templates = temps.sortedByDescending { it.literal }
        synchronized(found) { found.clear() }
    }

    private fun matchTemplate(en: String, nested: Boolean = false): String? {
        for (t in templates) t.fill(en, nested)?.let { return it }
        return null
    }

    private class Template(val regex: Regex, val words: String, val literal: Int) {
        /** [nested]: a captured word may itself be a short template, such as "24 h" inside a longer line. */
        fun fill(en: String, nested: Boolean = false): String? {
            val m = regex.matchEntire(en) ?: return null
            val groups = m.groupValues.drop(1)
            // Short keys such as "Open {0}" or "{0} of {1}" must not eat a whole English sentence.
            if (!groupsFit(en, groups)) return null
            var out = words
            groups.forEachIndexed { i, g ->
                val word = map[g] ?: if (nested) null else matchTemplate(g, nested = true)
                out = out.replace("{$i}", word ?: g)
            }
            return out
        }

        private fun groupsFit(en: String, groups: List<String>): Boolean {
            if (literal >= 12) return true
            if (en.length > 42) return false
            for (g in groups) {
                if (g.length > 28) return false
                val words = g.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (words.size >= 4) return false
                val padded = " ${g.lowercase()} "
                if (STOP.any { it in padded }) return false
            }
            return true
        }

        companion object {
            private val STOP = listOf(
                " the ", " your ", " when ", " with ", " and ", " that ", " this ",
                " you ", " from ", " into ", " then ", " of ", " for ",
            )

            fun of(en: String, words: String): Template? {
                val parts = Regex("\\{\\d+\\}").split(en)
                val marks = Regex("\\{\\d+\\}").findAll(en).map { it.value }.toList()
                if (marks.isEmpty()) return null
                val pattern = StringBuilder("^")
                var literal = 0
                for (i in parts.indices) {
                    pattern.append(Regex.escape(parts[i]))
                    literal += parts[i].length
                    if (i < marks.size) pattern.append("(.+?)")
                }
                pattern.append("$")
                return Template(Regex(pattern.toString()), words, literal)
            }
        }
    }
}

/** Help and What's new read their files again after a language change. */
internal object HelpReload {
    private val n = MutableStateFlow(0)
    val flow: StateFlow<Int> get() = n
    fun bump() { n.value = n.value + 1; HelpContent.forget() }
}
